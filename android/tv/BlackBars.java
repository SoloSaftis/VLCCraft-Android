// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

/** Fractions of the original frame to keep, measured before the view transform. */
final class BlackBars {
    final double width, height;

    BlackBars(double width, double height) {
        this.width = width;
        this.height = height;
    }

    static BlackBars manual(double frame, double film) {
        return new BlackBars(Math.min(1, film / frame), Math.min(1, frame / film));
    }

    /** Skip padding drawn by a renderer. A dark frame gives no evidence either way. */
    static BlackBars measure(int[] pixels, int w, int h, double drawnW, double drawnH) {
        int left = (int)Math.round(w * (1 - drawnW) / 2);
        int top = (int)Math.round(h * (1 - drawnH) / 2);
        int cols = w - 2 * left, rows = h - 2 * top;
        if (cols < 32 || rows < 32 || left < 0 || top < 0) return null;
        int bright = 0;
        int[] column = new int[cols], row = new int[rows];
        for (int y = 0; y < rows; y++) {
            for (int x = 0; x < cols; x++) {
                int p = pixels[(top + y) * w + left + x];
                int peak = Math.max(p & 255, Math.max((p >> 8) & 255, (p >> 16) & 255));
                if (peak > 24) bright++;
                // Encoded bars are black. HDR films read back much darker than they look.
                if (peak > 10) { column[x]++; row[y]++; }
            }
        }
        if (bright < cols * rows / 25) return null;
        double width = kept(column, rows), height = kept(row, cols);
        return width == 0 || height == 0 ? null : new BlackBars(width, height);
    }

    private static double kept(int[] lines, int across) {
        int n = lines.length, weak = across / 20;
        int first = 0, last = 0, a = 0, b = 0;
        while (first < n && lines[first] == 0) first++;
        while (last < n && lines[n-1-last] == 0) last++;
        while (a < n && lines[a] < weak) a++;
        while (b < n && lines[n-1-b] < weak) b++;
        if (Math.min(first,last) < 2) return 1;
        // Bars are symmetric, so the smaller side is the safe one when a scene is dark.
        boolean start = a <= b;
        int edge = start ? a : b;
        // Compression spills a few faint lines into the bar. A longer faint run is a dark
        // picture without a clear edge, and says nothing about bars.
        if (edge > n / 4 || edge - Math.min(first,last) > Math.max(2,n/60)) return 0;
        // Leave a sample pixel for rounding.
        return 1 - 2.0 * (edge-1) / n;
    }

    static final class Samples {
        private int count;
        private double width, height;

        Samples() {}

        // On replay a single wider shot can relax the remembered crop immediately.
        Samples(BlackBars remembered) {
            width = remembered.width;
            height = remembered.height;
            count = 3;
        }

        boolean enough() { return count >= 3; }
        // Once the minimum crop is zero, further samples cannot change it.
        boolean fullFrame() { return count >= 3 && width == 1 && height == 1; }

        BlackBars add(BlackBars frame) {
            if (frame == null) return null;
            width = Math.max(width, frame.width);
            height = Math.max(height, frame.height);
            return ++count < 3 ? null : new BlackBars(width, height);
        }
    }
}
