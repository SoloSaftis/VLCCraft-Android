// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

/** Which scaler a GPU can afford, and when to step down. Pure arithmetic, no Android types. */
final class UpscalePolicy {
    /** Cheapest first. */
    static final int STANDARD = 0, GSR = 1, FSR = 2, BALANCED = 3, QUALITY = 4;
    static final String[] NAMES = {"Standard scaling", "GSR 1", "FSR 1", "LiveActionSR Balanced", "LiveActionSR Quality"};
    /** Stored setting. Automatic, then a fixed engine. */
    static final int AUTOMATIC = 0;

    /** Share of a frame interval the picture engine may plan for. The rest covers decoding and the UI. */
    static final double BUDGET = .6;

    /** Milliseconds per million pixels written, by engine. LiveActionSR counts source pixels. */
    static double cost(int engine, double[] perMegapixel, int sourceW, int sourceH, int outW, int outH) {
        double source = sourceW * (double)sourceH / 1e6, out = outW * (double)outH / 1e6;
        double standard = perMegapixel[STANDARD] * out;
        switch (engine) {
            case GSR: return perMegapixel[GSR] * out;
            case FSR: return perMegapixel[FSR] * out;
            case BALANCED: case QUALITY: return perMegapixel[engine] * source + standard;
            default: return standard;
        }
    }

    /** Enhanced scaling only helps an enlarged SDR picture. */
    static boolean useful(int sourceW, int sourceH, int outW, int outH, boolean hdr) {
        return !hdr && sourceW > 0 && sourceH > 0 && outW > sourceW && outH > sourceH;
    }

    static boolean fits(int engine, int sourceW, int sourceH, int maxTexture) {
        if (engine < BALANCED) return true;
        int groups = engine == QUALITY ? 8 : 4;
        return (long)sourceW * groups <= maxTexture && sourceW * 2 <= maxTexture && sourceH * 2 <= maxTexture;
    }

    /**
     * Engine and output height together. An edge-aware scaler at a lower output size beats plain
     * scaling at full size, because the display hardware does the last step either way.
     * setting -1 means upscaling is off. shareW and shareH place the picture on the panel.
     */
    static int[] plan(int setting, double[] perMegapixel, int sourceW, int sourceH, double shareW, double shareH,
                      int panelW, int panelH, int fixedHeight, double intervalMs, int maxTexture) {
        int[] heights = fixedHeight > 0 ? new int[]{Math.min(fixedHeight, panelH)} : new int[]{panelH, 1440, 1080, 720};
        int limit = setting == AUTOMATIC ? QUALITY : setting < 0 ? STANDARD : Math.min(setting, QUALITY);
        for (int engine = limit; engine >= STANDARD; engine--) {
            boolean fixed = engine == setting && engine != AUTOMATIC;
            if (!fits(engine, sourceW, sourceH, maxTexture) || !fixed && engine > STANDARD && !(perMegapixel[engine] > 0)) continue;
            int smallest = 0;
            for (int h : heights) {
                if (h > panelH) continue;
                int w = (int)Math.round(h * (double)panelW / panelH * shareW), high = (int)Math.round(h * shareH);
                if (engine > STANDARD && !useful(sourceW, sourceH, w, high, false)) break;
                if (engine > STANDARD && h < 1080 && fixedHeight == 0) break;
                smallest = h;
                if (cost(engine, perMegapixel, sourceW, sourceH, w, high) <= intervalMs * BUDGET) return new int[]{engine, h};
            }
            if (smallest > 0 && (fixed || engine == STANDARD)) return new int[]{engine, smallest};
        }
        return new int[]{STANDARD, Math.min(1080, panelH)};
    }

    /** Playback guard. Feed one sample per rendered frame. */
    static final class Governor {
        private static final int WINDOW = 24;
        private int frames, bad;
        private boolean lastBad;

        /** True when the current engine must step down. Seeks and isolated gaps are ignored. */
        boolean overloaded(double workMs, double intervalMs, boolean late) {
            if (intervalMs <= 0 || intervalMs > 250) return false;
            if (late || workMs > intervalMs * .92) bad++;
            if (++frames < WINDOW) return bad >= WINDOW / 2 && reset(true);
            boolean over = bad >= 4;
            boolean act = over && lastBad;
            lastBad = over;
            frames = bad = 0;
            return act && reset(true);
        }

        boolean reset(boolean result) { frames = bad = 0; lastBad = false; return result; }
    }
}
