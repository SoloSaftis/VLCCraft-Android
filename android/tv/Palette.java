// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

/** Opaque TV surfaces. Preserve the saved RGB, correcting only its rendered contrast. */
final class Palette {
    static final int DEFAULT = 0xd37918;
    static final int[] PRESETS = {DEFAULT, 0xe15032, 0xc49e23, 0x19a234, 0x18aad3, 0x185dd3, 0x8e42ff, 0xf052b3, 0xafafaf};
    final int mode, rgb, base, panel, field, selected, text, muted, accent, onAccent, border, error, onBlack;
    final boolean light;

    Palette(Object theme, Object color, boolean day) {
        mode = theme instanceof Integer && (int)theme >= 0 && (int)theme <= 2 ? (int)theme : 2;
        rgb = color instanceof Integer && (int)color >= 0 && (int)color <= 0xffffff ? (int)color : DEFAULT;
        light = mode == 1 || mode == 0 && day;
        base = light ? 0xffeeeeee : 0xff101114;
        panel = light ? 0xfffafafa : 0xff1b1c20;
        field = light ? 0xffe2e3e6 : 0xff292a2e;
        text = light ? 0xff16161a : 0xfffafafa;
        border = light ? 0xffafb0b4 : 0xff484950;
        error = light ? 0xff850017 : 0xffffaaa5;
        int raw = rgb | 0xff000000;
        selected = mix(field, raw, 15);
        int worst = contrast(text, selected) < contrast(text, field) ? selected : field;
        accent = readable(raw, worst, light);
        muted = readable(light ? 0xff505156 : 0xffc6c6cb, worst, light);
        onAccent = light ? 0xffffffff : 0xff000000;
        onBlack = readable(raw, 0xff000000, false);
    }

    private static final int[] LINKS = {0xffff3333,0xff20bb39,0xffffd000,0xff3388ff};

    int teletext(int key) {
        return readable(LINKS[key], selected, light);
    }

    private static int readable(int color, int surface, boolean light) {
        for (int i = 0; i < 100; i += 2) {
            int candidate = mix(color, light ? 0xff000000 : 0xffffffff, i);
            if (contrast(candidate, surface) >= 4.5) return candidate;
        }
        return light ? 0xff000000 : 0xffffffff;
    }

    private static int mix(int a, int b, int percent) {
        int result = 0xff000000;
        for (int shift = 0; shift <= 16; shift += 8)
            result |= (((a >> shift & 255) * (100 - percent) + (b >> shift & 255) * percent) / 100) << shift;
        return result;
    }

    private static double linear(int value) {
        double v = (value & 255) / 255.;
        return v <= .04045 ? v / 12.92 : Math.pow((v + .055) / 1.055, 2.4);
    }

    private static double luminance(int c) {
        return .2126 * linear(c >> 16) + .7152 * linear(c >> 8) + .0722 * linear(c);
    }

    static double contrast(int a, int b) {
        double x = luminance(a), y = luminance(b);
        return (Math.max(x, y) + .05) / (Math.min(x, y) + .05);
    }
}
