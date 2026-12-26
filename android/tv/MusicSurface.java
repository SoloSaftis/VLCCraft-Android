// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;
import android.opengl.GLES20;
import android.opengl.GLSurfaceView;
import android.util.Log;
import io.github.solosaftis.vlccraft.core.Player;
import java.util.Arrays;
import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/** GL-thread rendering from the latest audio analysis. No audio work waits on GL. */
final class MusicSurface extends GLSurfaceView implements GLSurfaceView.Renderer {
    volatile Player player;
    private String id;
    private boolean reactive;
    private final float[] target = new float[90], levels = new float[90];
    private GpuCanvas canvas;
    private int width, height, frames, updates;
    private long activeNanos, lastFrame, lastAudio, reportStart, worstInterval;
    private boolean paused;

    MusicSurface(Activity a, String id, int height) {
        super(a);
        setScene(id);
        setEGLContextClientVersion(2);
        setEGLConfigChooser(8,8,8,0,0,0);
        setZOrderMediaOverlay(true);
        getHolder().setFixedSize(height*16/9,height);
        setRenderer(this);
    }

    void select(String name) {
        queueEvent(() -> { setScene(name); resetTiming(); });
        requestRender();
    }

    private void setScene(String id) {
        this.id = id;
        switch (id) {
            case "orbit": case "neon": case "silk":
            case "depth": case "prism": case "plasma": reactive = true; break;
            default: reactive = false;
        }
    }

    // Keep the current image and EGL context while playback is paused.
    // Activity teardown still uses GLSurfaceView.onPause() to release GL.
    void setPaused(boolean value) {
        queueEvent(() -> {
            paused = value;
            resetTiming();
        });
        setRenderMode(value ? RENDERMODE_WHEN_DIRTY : RENDERMODE_CONTINUOUSLY);
    }

    private void resetTiming() {
        lastFrame = 0;
        frames = updates = 0;
        worstInterval = 0;
    }

    @Override public void onSurfaceCreated(GL10 gl, EGLConfig config) {
        canvas = new GpuCanvas();
        Arrays.fill(target,0);
        Arrays.fill(levels,0);
        lastAudio = 0;
    }

    @Override public void onSurfaceChanged(GL10 gl, int w, int h) {
        width = w;
        height = h;
        GLES20.glViewport(0,0,w,h);
        resetTiming();
    }

    private void update(long now) {
        if (lastFrame == 0) reportStart = now;
        else {
            long interval = now-lastFrame;
            worstInterval = Math.max(worstInterval,interval);
            activeNanos += interval;
            frames++;
        }
        float dt = lastFrame == 0 ? 0 : Math.min(.1f,(now-lastFrame)*1e-9f);
        lastFrame = now;
        Player source = player;
        if (source != null && source.readLevels(target)) {
            updates++;
            lastAudio = now;
        }
        // Hold the last measurement across short gaps, then decay during silence.
        boolean recent = source != null && lastAudio != 0 && now-lastAudio < 140_000_000L;
        float attack = 1f-(float)Math.exp(-dt/.035f);
        float release = 1f-(float)Math.exp(-dt/.16f);
        float wave = 1f-(float)Math.exp(-dt/.022f);
        for (int i=0;i<levels.length;i++) {
            float value = recent && Float.isFinite(target[i]) ? target[i] : 0f;
            float gain = i >= 26 ? wave : value > levels[i] ? attack : release;
            levels[i] += (value-levels[i])*gain;
        }
        long elapsed = now-reportStart;
        if (elapsed >= 3_000_000_000L && frames > 0) {
            Log.i("CraftGPU",id + " viewport=" + width + "x" + height + " frames=" + frames
                    + " fps=" + Math.round(frames*1e10/elapsed)/10.0
                    + " mean=" + Math.round(elapsed/(frames*1e4))/100.0 + "ms"
                    + " max=" + Math.round(worstInterval/1e4)/100.0 + "ms levels=" + updates);
            reportStart = now;
            frames = updates = 0;
            worstInterval = 0;
        }
    }

    @Override public void onDrawFrame(GL10 gl) {
        if (!paused) update(System.nanoTime());
        float time = activeNanos*1e-9f;
        canvas.begin();
        if (reactive) ReactiveScenes.draw(canvas,id,levels,time);
        else ClassicScenes.draw(canvas,id,levels,time);
        canvas.end();
    }
}
