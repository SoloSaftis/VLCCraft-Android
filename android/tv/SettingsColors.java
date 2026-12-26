// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import java.util.Locale;

/** Named colours that are quick to choose with a remote. Any other value can be typed. */
final class SettingsColors {
    static final int[] VALUES = {0xffffff, 0xc0c0c0, 0x808080, 0x000000, 0xffff00, 0xffa500, 0xff9c48, 0xff0000,
        0x00ff00, 0x008000, 0x00ffff, 0x4aa3ff, 0x0000ff, 0x000080, 0xff00ff, 0x800080, 0xffc0cb, 0xfff4d6};
    static final String[] NAMES = {"White", "Silver", "Grey", "Black", "Yellow", "Orange", "VLCCraft orange", "Red",
        "Lime", "Green", "Cyan", "Sky blue", "Blue", "Navy", "Magenta", "Purple", "Pink", "Warm white"};

    static int index(int color) {
        for (int i = 0; i < VALUES.length; i++) if (VALUES[i] == (color & 0xffffff)) return i;
        return -1;
    }

    static String name(int color) {
        int i = index(color);
        return i < 0 ? String.format(Locale.ROOT, "#%06X", color & 0xffffff) : NAMES[i];
    }

    /** Accepts #RRGGBB, RRGGBB or RGB. Returns -1 for anything else. */
    static int parse(String text) {
        String v = text.trim();
        if (v.startsWith("#")) v = v.substring(1);
        if (v.matches("[0-9a-fA-F]{3}"))
            v = "" + v.charAt(0) + v.charAt(0) + v.charAt(1) + v.charAt(1) + v.charAt(2) + v.charAt(2);
        return v.matches("[0-9a-fA-F]{6}") ? Integer.parseInt(v, 16) : -1;
    }
}
