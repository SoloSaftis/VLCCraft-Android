// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.content.ContentResolver;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import io.github.solosaftis.vlccraft.core.Player;
import io.github.solosaftis.vlccraft.core.TimelineScan;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.*;

final class TimelineReader {
    // At most one decoder across queue changes. Cancelled jobs cannot publish.
    private static final ThreadPoolExecutor WORK = new ThreadPoolExecutor(0,1,10,TimeUnit.SECONDS,
        new ArrayBlockingQueue<>(2), r -> new Thread(r,"Timeline"), new ThreadPoolExecutor.DiscardOldestPolicy());
    private final Timeline view;
    private final boolean subtitles;
    private byte[] source;
    private TimelineScan job;
    int[] data;

    TimelineReader(Timeline view, boolean subtitles) {
        this.view = view;
        this.subtitles = subtitles;
    }

    boolean pending() { return job != null; }

    void clear() {
        if (job != null) job.cancel();
        job = null;
        source = null;
        data = null;
    }

    private static boolean local(Uri uri) {
        if ("file".equals(uri.getScheme())) return uri.getPath() != null && uri.getPath().startsWith("/");
        String a = uri.getAuthority();
        return "content".equals(uri.getScheme()) && ("media".equals(a) ||
            "com.android.externalstorage.documents".equals(a) || "com.android.providers.media.documents".equals(a));
    }

    private static ParcelFileDescriptor open(ContentResolver resolver, Uri uri)
            throws IOException, android.system.ErrnoException {
        if ("file".equals(uri.getScheme()) && !OsConstants.S_ISREG(Os.stat(uri.getPath()).st_mode)) return null;
        return resolver.openFileDescriptor(uri,"r");
    }

    void update(Player player, Uri media, long duration, boolean enabled) {
        byte[] next = enabled && duration > 0 ? TimelineScan.source(player,subtitles) : null;
        if (Arrays.equals(next,source)) {
            int[] partial = job == null ? null : job.partial();
            if (partial != null && data != partial) {
                data = partial;
                view.invalidate();
            }
            return;
        }
        clear();
        view.invalidate();
        source = next;
        if (next == null || next.length < TimelineScan.HEADER) return;
        ByteBuffer ids = ByteBuffer.wrap(next).order(ByteOrder.nativeOrder());
        int ordinal = ids.get() & 255, program = ids.getInt(), streamId = ids.getInt();
        boolean external = ids.hasRemaining();
        Uri uri = external ? Uri.parse(new String(next,ids.position(),ids.remaining(),StandardCharsets.UTF_8)) : media;
        if (!local(uri)) return;
        ContentResolver resolver = view.getContext().getApplicationContext().getContentResolver();
        TimelineScan scan = job = new TimelineScan();
        WORK.execute(() -> {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
            if (scan.cancelled()) return;
            int[] result = null;
            try (ParcelFileDescriptor file = open(resolver,uri)) {
                if (file == null || scan.cancelled()) return;
                StructStat st = Os.fstat(file.getFileDescriptor());
                if (!OsConstants.S_ISREG(st.st_mode) || st.st_size <= 0) return;
                int[] raw;
                if (subtitles && external && st.st_size <= (8 << 20)) {
                    try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                            new ParcelFileDescriptor.AutoCloseInputStream(file.dup()), StandardCharsets.UTF_8))) {
                        raw = TimelineData.external(reader,scan::cancelled);
                    }
                } else raw = scan.read(file.getFd(),subtitles,ordinal,program,streamId,duration);
                if (scan.cancelled() || raw == null) return;
                result = subtitles ? TimelineData.merge(raw) : raw;
            } catch (IOException | android.system.ErrnoException | RuntimeException | OutOfMemoryError ignored) {
                // An inaccessible or malformed track leaves the normal progress bar intact.
            } finally {
                // Empty and failed subtitle scans must also unblock the waveform.
                int[] finished = result;
                if (!scan.cancelled()) view.post(() -> {
                    if (job != scan) return;
                    job = null;
                    if (finished != null && finished.length > 0) data = finished;
                    else if (!subtitles) data = scan.partial();
                    view.invalidate();
                });
            }
        });
    }
}
