// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import java.util.Locale;

final class ArtRules {
    static String group(String kind, String name) {
        return kind.equals("artists") || kind.equals("shows") ? kind + ":" + name.toLowerCase(Locale.ROOT) : null;
    }

    static boolean image(String name) {
        return name.matches("(?i).+[.](jpe?g|png|webp|bmp|gif|heic|avif)");
    }

    /** Reject invalid bounds before decoding. Cap the largest edge even for a very wide panorama. */
    static int sample(int width, int height) {
        int edge = Math.max(width, height);
        if (Math.min(width, height) <= 0 || edge > 65535) return 0;
        int sample = 1;
        while (edge > 640 * sample) sample *= 2;
        return sample;
    }
}
