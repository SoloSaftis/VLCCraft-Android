// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.content.Context;
import android.graphics.*;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import android.util.LruCache;
import android.util.Size;
import android.widget.ImageView;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.*;

/** Small pictures for library rows. Remote pictures stay in memory only. */
final class Artwork {
    private static final Bitmap NONE = Bitmap.createBitmap(1, 1, Bitmap.Config.ALPHA_8);
    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    // Newest request first: the rows on screen matter, the ones scrolled past do not.
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(2, 2, 5, TimeUnit.SECONDS,
        new LinkedBlockingDeque<Runnable>(200) {
            @Override public boolean offer(Runnable r) { return offerFirst(r); }
            @Override public Runnable take() throws InterruptedException { return takeFirst(); }
        }, new ThreadPoolExecutor.DiscardPolicy());
    private final LruCache<Uri,Bitmap> cache = new LruCache<Uri,Bitmap>(12 << 20) {
        @Override protected int sizeOf(Uri key, Bitmap b) { return Math.max(1024, b.getByteCount()); }
    };

    Artwork(Context c) {
        context = c.getApplicationContext();
        worker.allowCoreThreadTimeOut(true);
    }

    void show(ImageView view, Uri source) {
        Uri uri = source != null && ("media".equals(source.getAuthority()) || "file".equals(source.getScheme()))
            ? CustomArt.resolve(context, source.toString(), source) : source;
        view.setTag(uri);
        Bitmap ready = uri == null ? null : cache.get(uri);
        view.setImageBitmap(ready == NONE ? null : ready);
        if (uri == null || ready != null) return;
        worker.execute(() -> {
            if (!uri.equals(view.getTag())) return;
            Bitmap made = null;
            try { made = load(uri); }
            catch (IOException | RuntimeException | OutOfMemoryError ignored) {}
            Bitmap result = made == null ? NONE : made;
            cache.put(uri, result);
            main.post(() -> { if (uri.equals(view.getTag()) && result != NONE) view.setImageBitmap(result); });
        });
    }

    static Uri album(long id) { return Uri.parse("content://media/external/audio/albumart/" + id); }

    private Bitmap load(Uri uri) throws IOException {
        String scheme = uri.getScheme();
        if ("library-art".equals(scheme)) return CustomArt.load(context, uri);
        if ("http".equals(scheme) || "https".equals(scheme)) {
            if (uri.getUserInfo() != null) return null;
            HttpURLConnection c = (HttpURLConnection) new URL(uri.toString()).openConnection();
            c.setConnectTimeout(6000);
            c.setReadTimeout(8000);
            c.setRequestProperty("User-Agent", "VLCCraft");
            try (InputStream in = c.getInputStream()) { return decode(bytes(in, 8 << 20)); }
            finally { c.disconnect(); }
        }
        boolean video = uri.toString().contains("/video/media/"), song = uri.toString().contains("/audio/media/");
        if (Build.VERSION.SDK_INT >= 29 && "content".equals(scheme)) {
            Uri source = uri;
            if (uri.toString().contains("/audio/albumart/"))
                source = Uri.parse("content://media/external/audio/albums/" + uri.getLastPathSegment());
            return context.getContentResolver().loadThumbnail(source, new Size(320, 240), null);
        }
        if (video && "content".equals(scheme))
            return MediaStore.Video.Thumbnails.getThumbnail(context.getContentResolver(),
                Long.parseLong(uri.getLastPathSegment()), MediaStore.Video.Thumbnails.MINI_KIND, null);
        if ("file".equals(scheme) && uri.getLastPathSegment() != null && ArtRules.image(uri.getLastPathSegment())) {
            try (InputStream in = context.getContentResolver().openInputStream(uri)) {
                return in == null ? null : decode(bytes(in, 16 << 20));
            }
        }
        if (song || "file".equals(scheme)) {
            MediaMetadataRetriever r = new MediaMetadataRetriever();
            try {
                r.setDataSource(context, uri);
                byte[] picture = r.getEmbeddedPicture();
                if (picture != null) return decode(picture);
                Bitmap frame = song ? null : r.getFrameAtTime(-1);
                return frame == null ? null : Bitmap.createScaledBitmap(frame, 320, Math.max(1, 320 * frame.getHeight() / frame.getWidth()), true);
            } finally { r.release(); }
        }
        try (InputStream in = context.getContentResolver().openInputStream(uri)) {
            return in == null ? null : decode(bytes(in, 8 << 20));
        }
    }

    static byte[] bytes(InputStream in, int limit) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] block = new byte[16384];
        for (int n; (n = in.read(block)) > 0; ) {
            out.write(block, 0, n);
            if (out.size() > limit) throw new IOException("Too large");
        }
        return out.toByteArray();
    }

    static Bitmap decode(byte[] data) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, o);
        o.inJustDecodeBounds = false;
        o.inSampleSize = ArtRules.sample(o.outWidth, o.outHeight);
        if (o.inSampleSize == 0) return null;
        return BitmapFactory.decodeByteArray(data, 0, data.length, o);
    }

    void close() { worker.shutdownNow(); }
}
