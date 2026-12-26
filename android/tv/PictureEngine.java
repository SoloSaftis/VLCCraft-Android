// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.view.Display;
import android.view.Surface;
import io.github.solosaftis.vlccraft.core.Player;
import java.io.IOException;

/** Connects saved picture settings with one playback's GPU pipeline. Neutral settings use no GPU at all. */
final class PictureEngine {
    private static final String STORE = "picture";
    final PictureGl gl;
    /** Size VLC should assume for the surface it draws into. */
    final int inputW, inputH;
    /** Software decoding draws through VLC's own OpenGL output rather than MediaCodec. */
    final boolean software;

    private PictureEngine(PictureGl gl, int w, int h, boolean software) {
        this.gl = gl; inputW = w; inputH = h; this.software = software;
    }

    static PictureConfig load(Context c) {
        SharedPreferences p = c.getSharedPreferences(STORE, Context.MODE_PRIVATE);
        PictureConfig config = new PictureConfig();
        for (int i = 0; i < config.values.length; i++) try {
            config.set(i, p.getFloat("picture." + PictureConfig.ITEMS[i].key, PictureConfig.ITEMS[i].neutral));
        } catch (ClassCastException damaged) { /* Keep the neutral value. */ }
        return config;
    }

    static void save(Context c, int item, float value) {
        SharedPreferences.Editor e = c.getSharedPreferences(STORE, Context.MODE_PRIVATE).edit();
        String key = "picture." + PictureConfig.ITEMS[item].key;
        if (value == PictureConfig.ITEMS[item].neutral) e.remove(key); else e.putFloat(key, value);
        e.apply();
    }

    /** Panel size in real pixels. A TV can draw its menus at 1080p and still show 4K video. */
    static int[] panel(Activity a) {
        try {
            Display.Mode m = a.getWindowManager().getDefaultDisplay().getMode();
            return new int[]{m.getPhysicalWidth(), m.getPhysicalHeight()};
        } catch (RuntimeException e) { return new int[]{1920, 1080}; }
    }

    /**
     * Worker thread. Returns null when these settings leave the picture alone or this device cannot
     * run the engine, in which case playback continues exactly as without it.
     */
    static PictureEngine open(Context c, PictureConfig config, Surface out, int w, int h, int[] panel,
                              VideoInfo info, int kind, boolean software, PictureGl.Notice notice) {
        boolean dvd = kind == Player.DVD || kind == Player.DVD_FEATURE;
        if (kind == Player.BLURAY) software = true;
        if (dvd) software = true;
        if (!config.wanted(dvd, info.width, info.height, info.hdr)) return null;
        PictureGl.Source s = new PictureGl.Source();
        s.dvd = dvd;
        s.timed = !software;
        // DVD subtitles are DVD-sized bitmaps, so the whole picture can be drawn small and upscaled
        // together. Other software video is drawn at output size to keep its text sharp.
        s.width = dvd ? 720 : software ? w : info.width > 0 ? info.width : 1920;
        s.height = dvd ? 576 : software ? h : info.height > 0 ? info.height : 1080;
        s.fps = info.fps;
        s.peak = info.peak;
        s.transfer = !info.hdr || software ? PictureLut.SDR : info.hlg() ? PictureLut.HLG : PictureLut.PQ;
        try {
            return new PictureEngine(new PictureGl(c, out, w, h, panel, s, config, notice), s.width, s.height, software);
        } catch (IOException e) {
            notice.changed("Picture engine unavailable. Standard playback used.");
            return null;
        }
    }
}
