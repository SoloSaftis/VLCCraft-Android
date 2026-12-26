// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.view.PixelCopy;
import android.view.SurfaceView;
import android.view.WindowManager;
import android.widget.Toast;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;

/** Capture only the local video's own surface. Never read the window or retry protected content. */
final class FrameCapture {
    private static final AtomicBoolean BUSY = new AtomicBoolean();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    // Fine enough that the line kept at each edge stays invisible.
    private static final int PROBE_W = 960, PROBE_H = 540;

    /** Read the buffer before SurfaceView scaling. Never save a probe. */
    static void probe(Activity activity, SurfaceView video, Executor worker, double width, double height,
                      java.util.function.BiConsumer<Integer,BlackBars> done) {
        if ((activity.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE) != 0) {
            done.accept(PixelCopy.ERROR_SOURCE_INVALID,null);
            return;
        }
        android.view.Surface surface = video.getHolder().getSurface();
        worker.execute(() -> {
            Bitmap frame = null;
            try {
                frame = Bitmap.createBitmap(PROBE_W,PROBE_H,Bitmap.Config.ARGB_8888);
                Bitmap target = frame;
                PixelCopy.request(surface,target,status -> {
                    if (status != PixelCopy.SUCCESS) {
                        target.recycle();
                        done.accept(status,null);
                        return;
                    }
                    try {
                        worker.execute(() -> {
                            BlackBars measured = measure(target,width,height);
                            MAIN.post(() -> done.accept(PixelCopy.SUCCESS,measured));
                        });
                    } catch (java.util.concurrent.RejectedExecutionException closed) { target.recycle(); }
                },MAIN);
            } catch (RuntimeException | OutOfMemoryError error) {
                if (frame != null) frame.recycle();
                MAIN.post(() -> done.accept(PixelCopy.ERROR_SOURCE_INVALID,null));
            }
        });
    }

    private static BlackBars measure(Bitmap frame, double width, double height) {
        try {
            int[] pixels = new int[PROBE_W * PROBE_H];
            frame.getPixels(pixels,0,PROBE_W,0,0,PROBE_W,PROBE_H);
            BlackBars result = BlackBars.measure(pixels,PROBE_W,PROBE_H,width,height);
            int peak = 0;
            for (int p : pixels) peak = Math.max(peak,Math.max(p & 255,Math.max(p >> 8 & 255,p >> 16 & 255)));
            android.util.Log.i("CraftBars","peak " + peak + (result == null ? "  too dark" : "  keeps " + result.width + " × " + result.height));
            return result;
        } catch (RuntimeException | OutOfMemoryError error) {
            return null;
        } finally {
            frame.recycle();
        }
    }

    static void save(Activity activity, SurfaceView video, Executor worker) {
        Context app = activity.getApplicationContext();
        if ((activity.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE) != 0) {
            toast(app, "Capture is disabled for protected video");
            return;
        }
        if (video == null || !video.isShown() || !video.getHolder().getSurface().isValid()) {
            toast(app, "No video frame is available");
            return;
        }
        Rect frame = video.getHolder().getSurfaceFrame();
        int w = frame.width(), h = frame.height();
        if (w <= 0 || h <= 0) {
            toast(app, "Wait for playback to start");
            return;
        }
        if (!BUSY.compareAndSet(false, true)) {
            toast(app, "Still saving the previous frame");
            return;
        }
        // Preserve the surface ratio. Bound both axes and total ARGB allocation (8 MiB).
        double scale = Math.min(1, Math.min(2560.0 / Math.max(w,h),
                Math.sqrt((1920.0 * 1080) / ((double) w * h))));
        Bitmap bitmap;
        try {
            bitmap = Bitmap.createBitmap(Math.max(1, (int)(w * scale)),
                    Math.max(1, (int)(h * scale)), Bitmap.Config.ARGB_8888);
        } catch (RuntimeException | OutOfMemoryError error) {
            BUSY.set(false);
            toast(app, "Insufficient memory for a video frame");
            return;
        }
        try {
            PixelCopy.request(video, bitmap, result -> {
                if (result != PixelCopy.SUCCESS) {
                    String reason = result == PixelCopy.ERROR_SOURCE_NO_DATA ? "Wait for the first video frame"
                            : result == PixelCopy.ERROR_SOURCE_INVALID ? "Video is protected or unavailable"
                            : result == PixelCopy.ERROR_TIMEOUT ? "Frame capture timed out"
                            : "This video surface cannot be captured";
                    finish(app, bitmap, reason);
                    return;
                }
                try {
                    worker.execute(() -> store(app, bitmap));
                } catch (RuntimeException | OutOfMemoryError error) {
                    finish(app, bitmap, "Playback ended before saving");
                }
            }, MAIN);
        } catch (RuntimeException | OutOfMemoryError error) {
            finish(app, bitmap, "Video is protected or unavailable");
        }
    }

    private static void store(Context app, Bitmap bitmap) {
        String message = "Could not save the frame. Check available storage.";
        try {
            String name = "VLCCraft-" + System.currentTimeMillis() + ".png";
            if (Build.VERSION.SDK_INT >= 29) {
                publish(app.getContentResolver(), bitmap, name);
                message = "Saved to Pictures/VLCCraft/" + name;
            } else {
                File dir = app.getExternalFilesDir(Environment.DIRECTORY_PICTURES);
                if (dir == null) throw new IOException();
                File file = new File(dir, name);
                if (!file.createNewFile()) throw new IOException();
                try {
                    write(new FileOutputStream(file), bitmap);
                } catch (IOException | RuntimeException | OutOfMemoryError error) {
                    file.delete();
                    throw error;
                }
                message = "Saved to VLCCraft’s app folder · Pictures/" + name;
            }
        } catch (IOException | RuntimeException | OutOfMemoryError error) {
            // Keep the storage error message. Never publish a partial file.
        } finally {
            finish(app, bitmap, message);
        }
    }

    private static void publish(ContentResolver resolver, Bitmap bitmap, String name) throws IOException {
        ContentValues values = new ContentValues();
        values.put(MediaStore.Images.Media.DISPLAY_NAME, name);
        values.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
        values.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/VLCCraft");
        values.put(MediaStore.Images.Media.IS_PENDING, 1);
        Uri uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
        if (uri == null) throw new IOException();
        boolean published = false;
        try {
            write(resolver.openOutputStream(uri), bitmap);
            values.clear();
            values.put(MediaStore.Images.Media.IS_PENDING, 0);
            published = resolver.update(uri, values, null, null) == 1;
            if (!published) throw new IOException();
        } finally {
            if (!published) resolver.delete(uri, null, null);
        }
    }

    private static void write(OutputStream stream, Bitmap bitmap) throws IOException {
        try (OutputStream out = stream) {
            if (out == null || !bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
                throw new IOException();
        }
    }

    private static void finish(Context app, Bitmap bitmap, String message) {
        bitmap.recycle();
        BUSY.set(false);
        toast(app, message);
    }

    private static void toast(Context app, String message) {
        MAIN.post(() -> Toast.makeText(app, message, Toast.LENGTH_LONG).show());
    }
}
