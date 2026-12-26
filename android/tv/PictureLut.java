// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

/**
 * Every per-pixel colour operation baked into one 3D lookup table, so tone mapping
 * and all adjustments together cost a TV GPU a single extra texture fetch.
 * Pure arithmetic. Input and output are display-referred, nonlinear RGB in 0..1.
 */
final class PictureLut {
    static final int SIZE = 33;
    /** Source transfer. PQ and HLG sources are BT.2020, SDR is treated as BT.709. */
    static final int SDR = 0, PQ = 1, HLG = 2;
    /** Tone curves, in menu order. */
    static final int BT2390 = 0, HABLE = 1, MOBIUS = 2, REINHARD = 3, CLIP = 4;
    static final double SDR_WHITE = 203; // BT.2408 reference white in nits.

    // Same meaning and neutral values as VLC's adjust filter.
    double brightness = 1, contrast = 1, saturation = 1, gamma = 1, hue;
    double sepia;            // 0..1
    boolean negate;
    int source = SDR, curve = BT2390;
    double peak = 1000;      // Source mastering or content peak in nits.
    boolean hdrOutput;       // Write PQ BT.2020 for an HDR10 surface.

    boolean neutral() {
        return source == SDR && !hdrOutput && brightness == 1 && contrast == 1 && saturation == 1
            && gamma == 1 && hue == 0 && sepia == 0 && !negate;
    }

    static double pqToNits(double e) {
        double p = Math.pow(Math.max(0, Math.min(1, e)), 32 / 2523.0);
        return 10000 * Math.pow(Math.max(0, p - 3424 / 4096.0) / (2413 / 128.0 - 2392 / 128.0 * p), 16384 / 2610.0);
    }

    static double nitsToPq(double nits) {
        double y = Math.pow(Math.max(0, Math.min(1, nits / 10000)), 2610 / 16384.0);
        return Math.pow((3424 / 4096.0 + 2413 / 128.0 * y) / (1 + 2392 / 128.0 * y), 2523 / 32.0);
    }

    /** HLG scene light, 0..1. */
    static double hlgInverse(double e) {
        final double a = .17883277, b = 1 - 4 * a, c = .5 - a * Math.log(4 * a);
        e = Math.max(0, Math.min(1, e));
        return e <= .5 ? e * e / 3 : (Math.exp((e - c) / a) + b) / 12;
    }

    /** Nits in, nits out. Never exceeds the target and is the identity well below it. */
    static double toneMap(double nits, double peak, double target, int curve) {
        if (nits <= 0) return 0;
        if (peak <= target || curve == CLIP) return Math.min(nits, target);
        double x = nits / target, w = peak / target, y;
        switch (curve) {
            case HABLE: y = hable(x) / hable(w); break;
            case REINHARD: y = x * (1 + x / (w * w)) / (1 + x); break;
            case MOBIUS: {
                final double j = .3;
                if (x <= j) { y = x; break; }
                double a = -j * j * (w - 1) / (j * j - 2 * j + w);
                double b = (j * j - 2 * j * w + w) / Math.max(1e-6, w - 1);
                y = (b * b + 2 * b * j + j * j) / (b - a) * (x + a) / (x + b);
                break;
            }
            default: { // BT.2390 EETF, applied in PQ space.
                double top = nitsToPq(peak), e = Math.min(1, nitsToPq(nits) / top), m = nitsToPq(target) / top;
                double ks = 1.5 * m - .5;
                if (e > ks && ks < 1) {
                    double t = (e - ks) / (1 - ks), t2 = t * t, t3 = t2 * t;
                    e = (2 * t3 - 3 * t2 + 1) * ks + (t3 - 2 * t2 + t) * (1 - ks) + (3 * t2 - 2 * t3) * m;
                }
                return Math.min(target, pqToNits(e * top));
            }
        }
        return target * Math.max(0, Math.min(1, y));
    }

    private static double hable(double x) {
        return (x * (.15 * x + .05) + .004) / (x * (.15 * x + .5) + .06) - .02 / .3;
    }

    /** One colour through the whole chain. Overwrites c. */
    void apply(double[] c) {
        double r = c[0], g = c[1], b = c[2];
        if (source != SDR) {
            // Linear BT.2020 light in nits.
            if (source == PQ) { r = pqToNits(r); g = pqToNits(g); b = pqToNits(b); }
            else {
                r = hlgInverse(r); g = hlgInverse(g); b = hlgInverse(b);
                double scale = 1000 * Math.pow(Math.max(1e-9, .2627 * r + .678 * g + .0593 * b), .2);
                r *= scale; g *= scale; b *= scale;
            }
            if (!hdrOutput) {
                // Scale by the brightest channel: hue is kept and nothing clips.
                double max = Math.max(r, Math.max(g, b));
                double scale = max > 0 ? toneMap(max, source == HLG ? 1000 : peak, SDR_WHITE, curve) / max / SDR_WHITE : 0;
                r *= scale; g *= scale; b *= scale;
                double x = 1.660491 * r - .587641 * g - .07285 * b, y = -.12455 * r + 1.1329 * g - .008349 * b;
                b = -.018151 * r - .100579 * g + 1.11873 * b;
                r = encode(x); g = encode(y); b = encode(b);
            } else { r = nitsToPq(r); g = nitsToPq(g); b = nitsToPq(b); }
        } else if (hdrOutput) {
            // SDR to HDR: keep mid tones at reference white scale and lift only highlights.
            double lr = Math.pow(r, 2.4), lg = Math.pow(g, 2.4), lb = Math.pow(b, 2.4);
            double max = Math.max(lr, Math.max(lg, lb));
            double gain = SDR_WHITE * (1 + 1.5 * Math.pow(max, 3));
            r = nitsToPq(gain * (.627404 * lr + .329283 * lg + .043313 * lb));
            g = nitsToPq(gain * (.069097 * lr + .91954 * lg + .011362 * lb));
            b = nitsToPq(gain * (.016391 * lr + .088013 * lg + .895595 * lb));
        }
        double y = .2126 * r + .7152 * g + .0722 * b;
        if (brightness != 1 || contrast != 1 || saturation != 1 || gamma != 1 || hue != 0) {
            double cb = (b - y) / 1.8556, cr = (r - y) / 1.5748;
            y = clamp(brightness - 1 + .5 + contrast * (y - .5));
            if (gamma != 1) y = Math.pow(y, 1 / gamma);
            double a = Math.toRadians(hue), cos = Math.cos(a) * saturation, sin = Math.sin(a) * saturation;
            double u = cb * cos + cr * sin, v = cr * cos - cb * sin;
            r = y + 1.5748 * v;
            b = y + 1.8556 * u;
            g = (y - .2126 * r - .0722 * b) / .7152;
        }
        if (sepia > 0) {
            r += (y * 1.07 + .03 - r) * sepia;
            g += (y * .87 + .01 - g) * sepia;
            b += (y * .62 - b) * sepia;
        }
        if (negate) { r = 1 - r; g = 1 - g; b = 1 - b; }
        c[0] = clamp(r); c[1] = clamp(g); c[2] = clamp(b);
    }

    private static double encode(double v) { return Math.pow(clamp(v), 1 / 2.4); }
    private static double clamp(double v) { return Math.max(0, Math.min(1, v)); }

    /** GL_RGB10_A2 texels (UNSIGNED_INT_2_10_10_10_REV), red fastest, then green, then blue. */
    int[] build() {
        int[] out = new int[SIZE * SIZE * SIZE];
        double[] c = new double[3];
        for (int i = 0; i < out.length; i++) {
            c[0] = i % SIZE / (SIZE - 1.0);
            c[1] = i / SIZE % SIZE / (SIZE - 1.0);
            c[2] = i / SIZE / SIZE / (SIZE - 1.0);
            apply(c);
            out[i] = 3 << 30 | (int)Math.round(c[2] * 1023) << 20
                | (int)Math.round(c[1] * 1023) << 10 | (int)Math.round(c[0] * 1023);
        }
        return out;
    }
}
