// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;
import android.app.AlertDialog;
import io.github.solosaftis.vlccraft.core.Player;

/** Playback-local picture choices. Both surfaces use the same centered rectangle. */
final class VideoFit {
    private enum Mode {
        FIT("Fit original"),
        FILL("Fill screen · crop edges"),
        STRETCH("Stretch to screen"),
        WIDE("16:9", 16.0 / 9),
        STANDARD("4:3", 4.0 / 3),
        CINEMA("2.35:1", 2.35),
        ZOOM_110("Zoom 110%", 0, 1.10),
        ZOOM_125("Zoom 125%", 0, 1.25),
        ZOOM_150("Zoom 150%", 0, 1.50),
        ZOOM_200("Zoom 200%", 0, 2.00),
        WIDTH("Fit screen width"),
        HEIGHT("Fit screen height"),
        QUARTER("1:4 Quarter", 0, .25),
        HALF("1:2 Half", 0, .5),
        ORIGINAL("1:1 Original", 0, 1),
        DOUBLE("2:1 Double", 0, 2),
        MONITOR("16:10", 1.6),
        FLAT("1.85:1", 1.85),
        SEVENTY("2.21:1", 2.21),
        SCOPE("2.39:1", 2.39),
        MONITOR_54("5:4", 1.25),
        SQUARE("1:1 aspect", 1);

        final String label;
        final double aspect, zoom;
        Mode(String label) { this(label, 0); }
        Mode(String label, double aspect) { this(label, aspect, 1); }
        Mode(String label, double aspect, double zoom) {
            this.label = label;
            this.aspect = aspect;
            this.zoom = zoom;
        }
        /** Sizes counted in source pixels on the panel instead of relative to the fitted picture. */
        boolean exact() { return this == QUARTER || this == HALF || this == ORIGINAL || this == DOUBLE; }
    }

    private Mode mode = Mode.FIT;
    private double pixelAspect = 1;
    /** Panel pixels per window pixel. Menus often run at 1080p on a 4K panel. */
    double density = 1;
    private boolean discMenu;

    /** Disc menus keep their original framing. The chosen mode returns with the movie. */
    boolean discMenu(boolean visible) {
        boolean changed = discMenu != visible;
        discMenu = visible;
        return changed && mode != Mode.FIT;
    }

    private Mode active() { return discMenu ? Mode.FIT : mode; }

    void reset() {
        discMenu = false;
        mode = Mode.FIT;
        pixelAspect = 1;
    }

    void pixelAspect(int numerator, int denominator) {
        pixelAspect = numerator > 0 && denominator > 0 ? (double) numerator / denominator : 1;
    }

    String label() { return mode.label; }

    /** Select the choice after the current one in this list of labels, or the first. */
    void next(String... labels) {
        int now = java.util.Arrays.asList(labels).indexOf(mode.label);
        String wanted = labels[(now + 1) % labels.length];
        for (Mode m : Mode.values()) if (m.label.equals(wanted)) mode = m;
    }

    AlertDialog show(Activity activity, Runnable resize) {
        Mode[] modes = Mode.values();
        String[] labels = new String[modes.length];
        for (int i = 0; i < modes.length; i++)
            labels[i] = (mode == modes[i] ? "✓  " : "") + modes[i].label;
        return Panel.showAt(activity, "Picture size", labels, mode.ordinal(), index -> {
            mode = modes[index];
            resize.run();
        });
    }

    /** GLES renders its own letterboxing into a full-window buffer. */
    boolean apply(Player player, int windowWidth, int windowHeight) {
        if (player == null || windowWidth <= 0 || windowHeight <= 0) return false;
        int num = 0, den = 0;
        Mode mode = active();
        switch (mode) {
            case STRETCH: num = windowWidth; den = windowHeight; break;
            case WIDE: num = 16; den = 9; break;
            case STANDARD: num = 4; den = 3; break;
            case CINEMA: num = 47; den = 20; break;
            default:
                if (mode.aspect > 0) { num = (int)Math.round(mode.aspect * 100); den = 100; }
                break;
        }
        double zoom = mode.zoom;
        boolean cover = mode == Mode.FILL;
        if (mode.exact() || mode == Mode.WIDTH || mode == Mode.HEIGHT) {
            int[] s = io.github.solosaftis.vlccraft.core.PlayerExtras.shape(player);
            if (s == null) return false;
            double w = s[0] * (s[2] > 0 && s[3] > 0 ? s[2] / (double)s[3] : 1), h = s[1];
            // VLC zooms relative to the fitted picture.
            double fitted = Math.min(windowWidth / w, windowHeight / h);
            zoom = (mode == Mode.WIDTH ? windowWidth / w : mode == Mode.HEIGHT ? windowHeight / h : mode.zoom / density) / fitted;
        }
        return player.videoFit(windowWidth, windowHeight, num, den, cover, (float)zoom);
    }

    int[] size(int windowWidth, int windowHeight, int visibleWidth, int visibleHeight) {
        int w = Math.max(1, windowWidth);
        int h = Math.max(1, windowHeight);
        Mode mode = active();
        if (mode == Mode.STRETCH || visibleWidth <= 0 || visibleHeight <= 0)
            return new int[]{w, h};

        double aspect = mode.aspect > 0 ? mode.aspect : visibleWidth * pixelAspect / visibleHeight;
        // Normalize first so malformed sample aspect ratios cannot request giant surfaces.
        double x = Math.min(1, aspect);
        double y = Math.min(1, 1 / aspect);
        double fit = Math.min(w / x, h / y);
        double scale = mode == Mode.FILL ? Math.max(w / x, h / y) : fit * mode.zoom;
        if (mode == Mode.WIDTH) scale = w / x;
        if (mode == Mode.HEIGHT) scale = h / y;
        if (mode.exact()) scale = visibleHeight * mode.zoom / density / y;
        scale = Math.min(scale, 2.0 * Math.max(w, h));
        return new int[]{Math.max(1, (int) Math.round(scale * x)),
                         Math.max(1, (int) Math.round(scale * y))};
    }
}
