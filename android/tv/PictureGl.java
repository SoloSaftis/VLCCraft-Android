// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.SurfaceTexture;
import android.opengl.*;
import android.os.*;
import android.util.Log;
import android.view.Surface;
import io.github.solosaftis.vlccraft.core.PictureWindow;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Runs decoded video through PictureChain on its way to the screen. The player draws into input(),
 * so hardware decoding, seeking and subtitles stay exactly as they are without the engine.
 * One thread owns every GL object. Public methods may be called from any thread.
 */
final class PictureGl {
    private static final String TAG = "CraftPicture";
    /** What the file is, decided before playback. */
    static final class Source {
        int width, height, transfer = PictureLut.SDR;
        double peak = 1000;
        float fps;
        boolean dvd;
        /** Frames carry their presentation time. False for VLC's own OpenGL output. */
        boolean timed = true;
    }
    interface Notice {
        /** Main thread. */
        void changed(String message);
        void failed();
        /** Main thread. Ask the SurfaceHolder for this buffer size, then call resize(). */
        default void size(int width, int height) {}
    }

    private final HandlerThread thread = new HandlerThread("PictureGl", android.os.Process.THREAD_PRIORITY_DISPLAY);
    private final Handler gl;
    private final Context app;
    private final Source source;
    private final Notice notice;
    private final int[] panel;
    private boolean accepted;
    private int askedH, engineLimit = UpscalePolicy.QUALITY, heightLimit;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile PictureConfig config;
    private volatile String stats = "";
    private volatile double rectW, rectH;
    private volatile float yaw, pitch;

    // GL thread only.
    private EGLDisplay display;
    private EGLContext context;
    private EGLSurface window = EGL14.EGL_NO_SURFACE;
    private PictureChain chain;
    private SurfaceTexture texture;
    private Surface input;
    private final int[] external = new int[1];
    private final float[] matrix = new float[16];
    private int outW, outH, engine, setting = -1;
    private double[] costs;
    private boolean closed, hdrOutput, compute;
    private int pending;
    private long received, drawn, skipped, late, lastTime, startNs;
    private double interval, work;
    private long done;
    private final UpscalePolicy.Governor governor = new UpscalePolicy.Governor();
    private String drawnWith = "", fallback = "";
    private PictureConfig applied;

    /** Blocks until the engine is ready. Throws when this GPU or surface cannot run it. */
    PictureGl(Context context, Surface output, int outputW, int outputH, int[] panel, Source source, PictureConfig config, Notice notice) throws IOException {
        app = context.getApplicationContext();
        this.source = source;
        this.config = new PictureConfig(config);
        this.notice = notice;
        outW = outputW; outH = outputH;
        this.panel = panel;
        thread.start();
        gl = new Handler(thread.getLooper());
        String[] failure = {"Timed out"};
        CountDownLatch ready = new CountDownLatch(1);
        gl.post(() -> {
            try { open(output); failure[0] = null; }
            catch (RuntimeException | IOException | LinkageError e) { failure[0] = String.valueOf(e.getMessage()); shut(); }
            ready.countDown();
        });
        boolean done = false;
        try { done = ready.await(12, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        if (!done || failure[0] != null) {
            Log.w(TAG, "Picture engine unavailable: " + failure[0]);
            close();
            throw new IOException(failure[0]);
        }
    }

    Surface input() { return input; }
    String output() { return hdrOutput ? "GPU · HDR10" : "GPU · SDR"; }
    String stats() { return stats; }

    private void open(Surface output) throws IOException {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        if (!EGL14.eglInitialize(display, new int[1], 0, new int[1], 0)) throw new IOException("EGL unavailable");
        hdrOutput = config.pick("hdrout") > 0 && (source.transfer != PictureLut.SDR || config.pick("hdrout") == 2);
        EGLConfig[] cfg = new EGLConfig[1];
        int[] count = new int[1];
        for (int attempt = hdrOutput ? 0 : 1; attempt < 2 && cfg[0] == null; attempt++) {
            int bits = attempt == 0 ? 10 : 8;
            EGL14.eglChooseConfig(display, new int[]{EGL14.EGL_RENDERABLE_TYPE, 0x40, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                EGL14.EGL_RED_SIZE, bits, EGL14.EGL_GREEN_SIZE, bits, EGL14.EGL_BLUE_SIZE, bits, EGL14.EGL_NONE}, 0, cfg, 0, 1, count, 0);
            if (count[0] == 0) { cfg[0] = null; hdrOutput = false; }
        }
        if (cfg[0] == null) throw new IOException("No ES 3 window format");
        // High priority keeps the UI from delaying a frame. Ignored where unsupported.
        String extensions = EGL14.eglQueryString(display, EGL14.EGL_EXTENSIONS);
        boolean priority = extensions != null && extensions.contains("EGL_IMG_context_priority");
        for (int minor = 1; context == null && minor >= 0; minor--) {
            EGLContext c = EGL14.eglCreateContext(display, cfg[0], EGL14.EGL_NO_CONTEXT, priority
                ? new int[]{0x3098, 3, 0x30fb, minor, 0x3100, 0x3101, EGL14.EGL_NONE}
                : new int[]{0x3098, 3, 0x30fb, minor, EGL14.EGL_NONE}, 0);
            if (c != null && !c.equals(EGL14.EGL_NO_CONTEXT)) context = c;
        }
        if (context == null) throw new IOException("OpenGL ES 3 unavailable");
        window = EGL14.eglCreateWindowSurface(display, cfg[0], output, new int[]{EGL14.EGL_NONE}, 0);
        if (window == null || window.equals(EGL14.EGL_NO_SURFACE)
                || !EGL14.eglMakeCurrent(display, window, window, context)) throw new IOException("Video surface rejected");
        if (hdrOutput && !PictureWindow.hdr10(output, source.transfer == PictureLut.HLG ? 1000 : (int)source.peak)) {
            hdrOutput = false;
            Log.w(TAG, "This device cannot tag a GPU surface as HDR10");
        }
        EGL14.eglSwapInterval(display, 0); // Presentation times pace the frames.
        chain = new PictureChain();
        GLES31.glGenTextures(1, external, 0);
        GLES31.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, external[0]);
        for (int[] p : new int[][]{{GLES31.GL_TEXTURE_MIN_FILTER, GLES31.GL_LINEAR}, {GLES31.GL_TEXTURE_MAG_FILTER, GLES31.GL_LINEAR},
                {GLES31.GL_TEXTURE_WRAP_S, GLES31.GL_CLAMP_TO_EDGE}, {GLES31.GL_TEXTURE_WRAP_T, GLES31.GL_CLAMP_TO_EDGE}})
            GLES31.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, p[0], p[1]);
        compute = chain.compute && loadWeights(app, chain);
        costs = costs(app, chain, compute);
        apply();
        chain.prepareVideo(engine, applied);
        texture = new SurfaceTexture(external[0]);
        texture.setDefaultBufferSize(source.width, source.height);
        texture.setOnFrameAvailableListener(t -> { pending++; received++; frame(); }, gl);
        input = new Surface(texture);
        startNs = System.nanoTime();
    }

    private static boolean loadWeights(Context app, PictureChain chain) {
        for (int q = 0; q < 2; q++) {
            try (InputStream in = app.getAssets().open("liveaction/" + (q == 0 ? "balanced.bin" : "quality.bin"))) {
                ByteArrayOutputStream all = new ByteArrayOutputStream();
                byte[] part = new byte[16384];
                for (int n; (n = in.read(part)) > 0;) all.write(part, 0, n);
                ByteBuffer data = ByteBuffer.allocateDirect(all.size()).order(ByteOrder.nativeOrder());
                data.put(all.toByteArray()).flip();
                chain.weights(q == 1, data);
            } catch (IOException e) { return false; }
        }
        return true;
    }

    private static String speedText(double[] c) {
        StringBuilder b = new StringBuilder();
        for (int e = 0; e < c.length; e++) if (c[e] > 0)
            b.append(b.length() == 0 ? "" : ", ").append(UpscalePolicy.NAMES[e]).append(String.format(Locale.ROOT, " %.1f ms", c[e]));
        return b.length() == 0 ? "Not measured" : b + " per megapixel";
    }

    /** Worker thread. Measured shader cost, timing it off screen the first time. */
    static String speed(Context c) {
        EGLDisplay d = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        if (!EGL14.eglInitialize(d, new int[1], 0, new int[1], 0)) return "OpenGL ES unavailable";
        EGLConfig[] cfg = new EGLConfig[1];
        int[] n = new int[1];
        EGL14.eglChooseConfig(d, new int[]{EGL14.EGL_RENDERABLE_TYPE, 0x40, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE}, 0, cfg, 0, 1, n, 0);
        EGLContext x = n[0] == 0 ? null : EGL14.eglCreateContext(d, cfg[0], EGL14.EGL_NO_CONTEXT, new int[]{0x3098, 3, 0x30fb, 1, EGL14.EGL_NONE}, 0);
        if (x == null || x.equals(EGL14.EGL_NO_CONTEXT)) return "OpenGL ES 3.1 unavailable, so upscaling is off";
        EGLSurface s = EGL14.eglCreatePbufferSurface(d, cfg[0], new int[]{EGL14.EGL_WIDTH, 16, EGL14.EGL_HEIGHT, 16, EGL14.EGL_NONE}, 0);
        try {
            if (!EGL14.eglMakeCurrent(d, s, s, x)) return "OpenGL ES 3.1 unavailable, so upscaling is off";
            PictureChain chain = new PictureChain();
            boolean networks = chain.compute && loadWeights(c.getApplicationContext(), chain);
            String text = GLES31.glGetString(GLES31.GL_RENDERER) + "  ·  " + speedText(costs(c.getApplicationContext(), chain, networks));
            chain.release();
            return text;
        } finally {
            EGL14.eglMakeCurrent(d, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
            EGL14.eglDestroySurface(d, s);
            EGL14.eglDestroyContext(d, x);
            EGL14.eglReleaseThread();
        }
    }

    /** Measured once per GPU driver, then read back. */
    private static double[] costs(Context app, PictureChain chain, boolean compute) {
        SharedPreferences store = app.getSharedPreferences("gpu", Context.MODE_PRIVATE);
        String key = "cost3:" + GLES31.glGetString(GLES31.GL_RENDERER) + ":" + GLES31.glGetString(GLES31.GL_VERSION);
        String saved = store.getString(key, null);
        double[] result = new double[5];
        if (saved != null) try {
            String[] parts = saved.split(",");
            for (int i = 0; i < 5; i++) result[i] = Double.parseDouble(parts[i]);
            return result;
        } catch (RuntimeException damaged) { /* Measure again. */ }
        long t = SystemClock.elapsedRealtime();
        result = chain.measure(compute ? UpscalePolicy.QUALITY : UpscalePolicy.FSR);
        StringBuilder text = new StringBuilder();
        for (double d : result) text.append(String.format(Locale.ROOT, "%.3f,", d));
        store.edit().putString(key, text.toString()).apply();
        Log.i(TAG, "GPU cost in ms per megapixel " + text + " measured in " + (SystemClock.elapsedRealtime() - t) + " ms");
        return result;
    }

    double frameInterval() { return interval > 0 ? interval : source.fps > 1 ? 1000 / source.fps : 1000 / 30.0; }

    /** Take new settings between frames. */
    private void apply() {
        PictureConfig c = config;
        if (applied != null && applied.equals(c)) return;
        chain.lut(c.lut(source.transfer, source.peak, hdrOutput));
        int wanted = c.upscale(source.dvd, source.width, source.height) ? c.pick("engine") : -1;
        if (wanted != setting || applied == null || applied.pick("output") != c.pick("output")) {
            setting = wanted;
            fallback = "";
            engineLimit = UpscalePolicy.QUALITY;
            heightLimit = 0;
            choose();
        }
        applied = c;
    }

    private void choose() {
        double shareW = rectW > 0 ? rectW : 1, shareH = rectH > 0 ? rectH : 1;
        int want = setting >= 0 && source.transfer == PictureLut.SDR ? setting : -1;
        double[] price = costs.clone();
        // An engine that failed on this video stays out until the setting changes.
        for (int e = engineLimit + 1; e < price.length; e++) price[e] = 0;
        if (want > engineLimit) want = engineLimit == UpscalePolicy.STANDARD ? -1 : UpscalePolicy.AUTOMATIC;
        int top = heightLimit > 0 ? Math.min(heightLimit, panel[1]) : panel[1];
        int[] plan = UpscalePolicy.plan(want, price, source.width, source.height, shareW, shareH,
            (int)((long)panel[0] * top / panel[1]), top, OUTPUT[config.pick("output")], frameInterval(), chain.maxTexture);
        engine = plan[0];
        while (!chain.available(engine)) engine--;
        governor.reset(false);
        int height = plan[1];
        // Buffers change size only when the plan does, never from frame to frame.
        if (accepted && height != askedH) {
            askedH = height;
            int width = Math.round(height * panel[0] / (float)panel[1]) & ~1;
            main.post(() -> notice.size(width, height));
        }
    }
    private static final int[] OUTPUT = {0, 2160, 1440, 1080};

    void accept() {
        gl.post(() -> {
            accepted = true;
            if (closed) main.post(notice::failed);
            else choose();
        });
    }

    /** Fitted picture size in output pixels. */
    private int fitted(int axis) {
        double share = axis == 0 ? rectW : rectH;
        return (int)Math.round((share > 0 ? share : 1) * (axis == 0 ? outW : outH));
    }

    private void frame() {
        if (closed) {
            // The player may still be waiting for a free buffer. Take its pictures until it stops.
            for (; pending > 0 && texture != null; pending--)
                try { texture.updateTexImage(); } catch (RuntimeException gone) { break; }
            return;
        }
        if (pending == 0) return;
        long begin = System.nanoTime();
        try {
            // Keep only the newest picture that is due. Older ones can no longer be shown in time.
            boolean dropped = false;
            while (pending > 0) {
                texture.updateTexImage();
                pending--;
                if (pending > 0 && texture.getTimestamp() < begin) { skipped++; dropped = true; continue; }
                break;
            }
            texture.getTransformMatrix(matrix);
            long due = texture.getTimestamp();
            if (lastTime > 0 && due > lastTime) {
                double gap = (due - lastTime) / 1e6 / (dropped ? 2 : 1);
                if (gap > 5 && gap < 250) interval = interval == 0 ? gap : interval * .9 + gap * .1;
            }
            lastTime = due;
            render(due, begin);
            boolean missed = dropped || source.timed && done > due + 3_000_000 && due > startNs;
            if (missed) late++;
            if (governor.overloaded(work, frameInterval(), missed)) stepDown();
        } catch (RuntimeException e) {
            recover(e);
        }
        if (drawn % 24 == 1) report();
        if (pending > 0) gl.post(this::frame);
    }

    private void recover(RuntimeException error) {
        Log.w(TAG, "Picture pass failed: " + error.getMessage());
        if (engine > UpscalePolicy.STANDARD) {
            try {
                work = 1e6;
                stepDown();
                render(0, System.nanoTime());
                return;
            } catch (RuntimeException retry) { Log.w(TAG, "Picture retry failed: " + retry.getMessage()); }
        }
        closed = true; // Drain decoder buffers until the player releases its input.
        if (accepted) main.post(notice::failed);
    }

    private void stepDown() {
        if (config.pick("overload") == 1 && setting > 0 && work < 4 * frameInterval()) { governor.reset(false); return; }
        String old = drawnWith.isEmpty() ? UpscalePolicy.NAMES[engine] : drawnWith;
        if (engine > UpscalePolicy.STANDARD) engineLimit = engine - 1;
        else if (askedH > 1080) heightLimit = askedH > 1440 ? 1440 : 1080;
        else { governor.reset(false); return; }
        choose();
        try { chain.prepareVideo(engine, applied); }
        catch (RuntimeException e) { engineLimit = engine = UpscalePolicy.STANDARD; }
        chain.trim(engine);
        fallback = "stepped down from " + old + " at " + String.format(Locale.ROOT, "%.0f ms", work);
        work = 0;
        String message = engine > UpscalePolicy.STANDARD ? UpscalePolicy.NAMES[engine] + " replaces " + old
            : setting >= 0 ? "Standard scaling (fallback)" : "Picture drawn at " + askedH + "p to keep up";
        Log.i(TAG, old + " misses deadlines. " + message);
        main.post(() -> notice.changed(message));
    }

    private void render(long due, long begin) {
        apply();
        PictureChain.Frame f = new PictureChain.Frame();
        f.texture = external[0]; f.external = true; f.transform = matrix;
        f.w = source.width; f.h = source.height;
        f.fullW = outW; f.fullH = outH;
        f.outW = Math.max(2, fitted(0)); f.outH = Math.max(2, fitted(1));
        int turns = PictureChain.quarter(config.pick("rotate"));
        if (turns == 1 || turns == 3) {
            // A quarter turn swaps the sides. Fit the turned picture inside the screen again.
            double k = Math.min(outW / (double)f.outH, outH / (double)f.outW);
            int w = f.outW;
            f.outW = (int)Math.round(f.outH * k); f.outH = (int)Math.round(w * k);
        }
        if (config.pick("projection") > 0) { f.outW = outW; f.outH = outH; }
        f.x = (outW - f.outW) / 2; f.y = (outH - f.outH) / 2;
        f.engine = engine;
        f.hdrOutput = hdrOutput;
        f.seconds = (System.nanoTime() - startNs) / 1e9f;
        chain.yaw = yaw; chain.pitch = pitch;
        drawnWith = chain.draw(f, config);
        // The thread has nothing else to do, so waiting here measures the GPU without a timer query.
        // Before the swap: that one can also wait for a free display buffer.
        long fence = GLES31.glFenceSync(GLES31.GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
        if (fence != 0) {
            GLES31.glClientWaitSync(fence, GLES31.GL_SYNC_FLUSH_COMMANDS_BIT, 250_000_000L);
            GLES31.glDeleteSync(fence);
        }
        done = System.nanoTime();
        if (source.timed && due > done) EGLExt.eglPresentationTimeANDROID(display, window, due);
        if (!EGL14.eglSwapBuffers(display, window)) throw new PictureChain.GpuException("Video surface lost");
        double now = (done - begin) / 1e6;
        work = work == 0 ? now : work * .85 + now * .15;
        drawn++;
    }

    private void report() {
        String kind = setting < 0 ? "Picture engine" : engine > 0 ? "Upscaler" : "Scaler";
        stats = String.format(Locale.ROOT, "%s   %s%s\nPicture   %d×%d → %d×%d on %d×%d%s\nGPU   %.1f ms of %.1f ms   %d drawn   %d late   %d skipped",
            kind, drawnWith, fallback.isEmpty() ? "" : " · " + fallback, source.width, source.height, fitted(0), fitted(1), outW, outH,
            hdrOutput ? " · HDR10" : "", work, frameInterval(), drawn, late, skipped);
        if (drawn % 240 == 1) Log.i(TAG, stats.replace('\n', ' '));
    }

    /** Short label for the player badge, or empty. */
    String badge() { return engine > 0 ? UpscalePolicy.NAMES[engine] : setting >= 0 && !fallback.isEmpty() ? "Standard scaling (fallback)" : ""; }

    void config(PictureConfig c) { config = new PictureConfig(c); redraw(); }

    /** Fitted picture as a share of the output. May exceed 1 when zoomed. */
    void fit(double width, double height) {
        gl.post(() -> {
            boolean resized = Math.abs(rectW - width) + Math.abs(rectH - height) > 1e-3;
            rectW = width; rectH = height;
            if (resized && chain != null) choose();
        });
        redraw();
    }

    /** New output buffer size after SurfaceHolder.setFixedSize(). */
    void resize(int w, int h) { gl.post(() -> { outW = w; outH = h; if (chain != null) choose(); }); redraw(); }

    /** The real picture size and rate, once the demuxer knows them. Resizes VLC's drawing surface too. */
    void source(int w, int h, float fps) {
        gl.post(() -> {
            if (closed || w <= 0 || h <= 0 || w == source.width && h == source.height && Math.abs(fps - source.fps) < .01f) return;
            source.width = w; source.height = h;
            if (fps > 1) source.fps = fps;
            texture.setDefaultBufferSize(w, h);
            chain.forget();
            choose();
        });
    }

    void look(float dx, float dy) {
        yaw += dx;
        pitch = Math.max(-1.5f, Math.min(1.5f, pitch + dy));
        redraw();
    }

    /** Show changes while paused, using the picture already held. */
    private void redraw() {
        gl.post(() -> {
            if (closed || drawn == 0 || pending > 0) return;
            try { render(0, System.nanoTime()); }
            catch (RuntimeException e) { recover(e); }
        });
    }

    /** Stop touching the output surface. Returns once that is guaranteed. The input stays valid. */
    void detach() {
        CountDownLatch done = new CountDownLatch(1);
        if (!gl.post(() -> { closed = true; dropWindow(true); frame(); done.countDown(); })) return;
        try { done.await(1, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    private void dropWindow(boolean keepContext) {
        if (display == null || window.equals(EGL14.EGL_NO_SURFACE)) return;
        // Android's GLES drivers support contexts without a surface.
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, keepContext ? context : EGL14.EGL_NO_CONTEXT);
        EGL14.eglDestroySurface(display, window);
        window = EGL14.EGL_NO_SURFACE;
    }

    /** The device is overheating. Use the lightest scaling until the next video. */
    void cool() {
        gl.post(() -> {
            if (closed || chain == null || engine == UpscalePolicy.STANDARD) return;
            engineLimit = UpscalePolicy.STANDARD;
            choose();
            chain.trim(engine);
            fallback = "device is hot";
            main.post(() -> notice.changed("Device is hot. Upscaling paused."));
        });
    }

    /** After the player has released input(). */
    void close() {
        gl.post(this::shut);
        thread.quitSafely();
    }

    private void shut() {
        closed = true;
        if (texture != null) { texture.setOnFrameAvailableListener(null); }
        dropWindow(false);
        if (input != null) input.release();
        if (texture != null) texture.release();
        // Destroying the context frees its programs, textures and buffers.
        if (display != null) EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
        if (context != null) EGL14.eglDestroyContext(display, context);
        context = null; texture = null; chain = null;
        EGL14.eglReleaseThread();
    }
}
