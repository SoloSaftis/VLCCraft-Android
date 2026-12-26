// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;
import android.content.ContentResolver;
import android.graphics.Bitmap;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import java.io.FileDescriptor;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** A best-effort nearby keyframe, independent of the active player's descriptor. */
final class SeekPreview {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    // A retriever call cannot safely be interrupted. Bound all sessions together
    // to one decode and one replaceable pending request, never the playback worker.
    private static final ThreadPoolExecutor WORK = new ThreadPoolExecutor(0, 1, 10,
            TimeUnit.SECONDS, new ArrayBlockingQueue<>(1), r -> new Thread(r, "SeekPreview"),
            new ThreadPoolExecutor.DiscardOldestPolicy());

    private FrameLayout panel;
    private ImageView image;
    private TextView time;
    private Uri uri;
    private long target;
    private volatile long revision;
    private final Runnable load = this::request;
    private final Runnable hide = () -> {
        if (panel != null) {
            panel.setVisibility(View.GONE);
            image.setImageDrawable(null);
        }
    };

    private static boolean secure(Activity a) {
        return (a.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE) != 0;
    }

    void bind(Activity a, FrameLayout root, Uri source) {
        clear();
        if (Build.VERSION.SDK_INT < 27 || secure(a) || source == null) return;
        String authority = source.getAuthority();
        if (!"file".equals(source.getScheme()) && !("content".equals(source.getScheme())
                && ("media".equals(authority) || "com.android.externalstorage.documents".equals(authority)
                    || "com.android.providers.media.documents".equals(authority)))) return;
        uri = source;
        panel = new FrameLayout(a);
        panel.setVisibility(View.GONE);
        panel.setBackgroundColor(Theme.p.panel);
        float density = a.getResources().getDisplayMetrics().density;
        int pad = Math.max(1, Math.round(density * 2));
        panel.setPadding(pad,pad,pad,pad);
        int width = Math.min(Math.round(240 * density), Math.max(1, root.getWidth() / 2));
        int height = Math.min(width * 9 / 16, Math.max(1, root.getHeight() / 3));
        image = new ImageView(a);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        panel.addView(image, -1, -1);
        time = new TextView(a);
        time.setTextColor(Theme.p.text);
        time.setTextSize(14);
        time.setPadding(3*pad,pad,3*pad,pad);
        time.setBackgroundColor(Theme.p.field);
        panel.addView(time, new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(width,height,Gravity.TOP | Gravity.END);
        lp.topMargin = root.getHeight() / 12;
        lp.setMarginEnd(root.getWidth() / 30);
        root.addView(panel, lp);
    }

    void clear() {
        ++revision;
        MAIN.removeCallbacks(load);
        MAIN.removeCallbacks(hide);
        hide.run();
        android.view.View old = panel;
        // A surface can go away while Android walks through the views. Removing one then crashes.
        if (old != null) MAIN.post(() -> {
            if (old.getParent() instanceof FrameLayout) ((FrameLayout) old.getParent()).removeView(old);
        });
        panel = null;
        image = null;
        time = null;
        uri = null;
    }

    void show(long ms) {
        if (panel == null) return;
        ++revision;
        MAIN.removeCallbacks(load);
        MAIN.removeCallbacks(hide);
        hide.run();
        if (ms < 0 || ms > Long.MAX_VALUE / 1000) return;
        target = ms;
        MAIN.postDelayed(load, 120);
    }

    private void request() {
        if (panel == null || !panel.isAttachedToWindow()) return;
        long id = revision, ms = target, deadline = SystemClock.uptimeMillis() + 1500;
        Uri source = uri;
        ContentResolver resolver = panel.getContext().getApplicationContext().getContentResolver();
        WeakReference<SeekPreview> owner = new WeakReference<>(this);
        WORK.execute(() -> {
            if (!current(owner,id,deadline)) return;
            Bitmap result = decode(resolver,source,ms,owner,id,deadline);
            if (result == null) return;
            MAIN.post(() -> {
                SeekPreview preview = owner.get();
                if (preview == null || !current(owner,id,deadline) || preview.panel == null
                        || !preview.panel.isAttachedToWindow() || secure((Activity)preview.panel.getContext())) {
                    result.recycle();
                    return;
                }
                long s = ms / 1000;
                preview.time.setText(String.format(Locale.ROOT,"%d:%02d:%02d",s/3600,s/60%60,s%60));
                preview.image.setImageBitmap(result);
                preview.panel.setVisibility(View.VISIBLE);
                MAIN.postDelayed(preview.hide, 1350);
            });
        });
    }

    private static boolean current(WeakReference<SeekPreview> owner, long id, long deadline) {
        SeekPreview p = owner.get();
        return p != null && p.revision == id && SystemClock.uptimeMillis() < deadline;
    }

    private static Bitmap decode(ContentResolver resolver, Uri source, long ms,
                                 WeakReference<SeekPreview> owner, long id, long deadline) {
        if (Build.VERSION.SDK_INT < 27) return null;
        try (ParcelFileDescriptor pfd = resolver.openFileDescriptor(source, "r")) {
            if (pfd == null || !current(owner,id,deadline)) return null;
            FileDescriptor fd = pfd.getFileDescriptor();
            StructStat st = Os.fstat(fd);
            if (!OsConstants.S_ISREG(st.st_mode) || st.st_size <= 0 || !eligible(fd,ms)
                    || !current(owner,id,deadline)) return null;
            Os.lseek(fd, 0, OsConstants.SEEK_SET);
            MediaMetadataRetriever reader = new MediaMetadataRetriever();
            try {
                reader.setDataSource(fd);
                if (!current(owner,id,deadline)) return null;
                return reader.getScaledFrameAtTime(ms * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 384, 216);
            } finally {
                reader.release();
            }
        } catch (IOException | ErrnoException | RuntimeException | OutOfMemoryError ignored) {
            return null; // A thumbnail failure must never interrupt the seek.
        }
    }

    private static boolean eligible(FileDescriptor fd, long ms) throws IOException {
        MediaExtractor extractor = new MediaExtractor();
        try {
            extractor.setDataSource(fd);
            if (extractor.getDrmInitData() != null) return false;
            for (int i = 0; i < extractor.getTrackCount(); ++i) {
                MediaFormat f = extractor.getTrackFormat(i);
                String type = f.getString(MediaFormat.KEY_MIME);
                if (type == null || !type.startsWith("video/")) continue;
                int w = f.getInteger(MediaFormat.KEY_WIDTH), h = f.getInteger(MediaFormat.KEY_HEIGHT);
                if (w <= 0 || h <= 0 || Math.max(w,h) > 4096 || (long)w*h > 4096L * 2160
                        || MediaFormat.MIMETYPE_VIDEO_DOLBY_VISION.equals(type)
                        || f.containsKey(MediaFormat.KEY_HDR_STATIC_INFO)) return false;
                if (f.containsKey(MediaFormat.KEY_COLOR_TRANSFER)) {
                    int transfer = f.getInteger(MediaFormat.KEY_COLOR_TRANSFER);
                    if (transfer == MediaFormat.COLOR_TRANSFER_ST2084 || transfer == MediaFormat.COLOR_TRANSFER_HLG)
                        return false;
                }
                extractor.selectTrack(i);
                extractor.seekTo(ms * 1000, MediaExtractor.SEEK_TO_CLOSEST_SYNC);
                return extractor.getSampleTrackIndex() == i
                        && (extractor.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_ENCRYPTED) == 0;
            }
            return false;
        } finally {
            extractor.release();
        }
    }
}
