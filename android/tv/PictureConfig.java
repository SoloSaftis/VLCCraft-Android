// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import java.util.Arrays;

/**
 * All picture engine settings in one table. Each has a stable preference key ("picture." + key),
 * so rows can be reordered without touching saved values. Pure Java for host tests.
 */
final class PictureConfig {
    static final class Item {
        final String key, label, section, unit;
        final float low, high, step, neutral;
        final String[] choices;
        /** 100 shows a stored fraction as a percentage. */
        final float shown;

        Item(String section, String key, String label, float low, float high, float step, float neutral, float shown, String unit) {
            this.section = section; this.key = key; this.label = label; this.low = low; this.high = high;
            this.step = step; this.neutral = neutral; this.shown = shown; this.unit = unit; choices = null;
        }
        Item(String section, String key, String label, String... choices) {
            this.section = section; this.key = key; this.label = label; this.choices = choices;
            low = 0; high = choices.length - 1; step = 1; neutral = 0; shown = 1; unit = "";
        }

        int count() { return Math.round((high - low) / step) + 1; }
        float at(int row) { return Math.min(high, low + row * step); }
        int row(float value) { return Math.max(0, Math.min(count() - 1, Math.round((value - low) / step))); }
        String text(float value) {
            if (choices != null) return choices[row(value)];
            float v = value * shown;
            String number = step * shown >= 1 ? Integer.toString(Math.round(v))
                : String.format(java.util.Locale.ROOT, step * shown >= .1f ? "%.1f" : "%.2f", v);
            return number + unit;
        }
    }

    static final String UPSCALING = "Upscaling", HDR = "HDR and display", COLOUR = "Colour",
        DETAIL = "Detail and noise", GEOMETRY = "Rotate, flip and crop", VIEW = "360° and 3D", EFFECTS = "Effects";
    static final String[] SECTIONS = {UPSCALING, HDR, COLOUR, DETAIL, GEOMETRY, VIEW, EFFECTS};

    private static final String[] OFF_ON = {"Off", "On"};
    static final Item[] ITEMS = {
        new Item(UPSCALING, "dvd", "DVD video upscaling", OFF_ON),
        new Item(UPSCALING, "other", "Other video upscaling (720p and below)", OFF_ON),
        new Item(UPSCALING, "engine", "Upscaler", "Automatic for this GPU", "GSR 1 · light", "FSR 1 · edge adaptive",
            "LiveActionSR Balanced", "LiveActionSR Quality"),
        new Item(UPSCALING, "overload", "When the GPU is too slow", "Use lighter upscaling", "Keep the chosen upscaler"),
        new Item(UPSCALING, "output", "Output size", "Automatic", "2160p", "1440p", "1080p"),
        new Item(HDR, "tone", "HDR to SDR tone mapping", "VLC default", "BT.2390", "Hable", "Mobius", "Reinhard", "Clip"),
        new Item(HDR, "hdrout", "HDR10 through the picture engine (experimental)", "Off", "HDR sources", "HDR sources and SDR to HDR"),
        new Item(HDR, "early", "Switch display mode", "After playback starts", "Before playback starts"),
        new Item(HDR, "size", "Match resolution", "Off", "On · let the TV do the scaling"),
        new Item(COLOUR, "brightness", "Brightness", 0, 2, .05f, 1, 100, "%"),
        new Item(COLOUR, "contrast", "Contrast", 0, 2, .05f, 1, 100, "%"),
        new Item(COLOUR, "saturation", "Saturation", 0, 3, .05f, 1, 100, "%"),
        new Item(COLOUR, "gamma", "Gamma", .3f, 3, .05f, 1, 100, "%"),
        new Item(COLOUR, "hue", "Hue", -180, 180, 5, 0, 1, "°"),
        new Item(DETAIL, "sharpen", "Sharpen", 0, 2, .05f, 0, 1, ""),
        new Item(DETAIL, "deband", "Banding removal radius", 0, 32, 2, 0, 1, ""),
        new Item(DETAIL, "grain", "Film grain", 0, 10, .5f, 0, 1, ""),
        new Item(DETAIL, "denoise", "Denoise", 0, 1, .1f, 0, 100, "%"),
        new Item(DETAIL, "steady", "Antiflicker", 0, 1, .1f, 0, 100, "%"),
        new Item(DETAIL, "deinterlace", "Deinterlace hardware video", "Off", "Linear", "Blend", "Edge adaptive"),
        new Item(GEOMETRY, "flip", "Flip", "None", "Horizontal", "Vertical"),
        new Item(GEOMETRY, "rotate", "Rotate", -180, 180, 5, 0, 1, "°"),
        new Item(GEOMETRY, "cropTop", "Crop top", 0, .4f, .01f, 0, 100, "%"),
        new Item(GEOMETRY, "cropBottom", "Crop bottom", 0, .4f, .01f, 0, 100, "%"),
        new Item(GEOMETRY, "cropLeft", "Crop left", 0, .4f, .01f, 0, 100, "%"),
        new Item(GEOMETRY, "cropRight", "Crop right", 0, .4f, .01f, 0, 100, "%"),
        new Item(VIEW, "projection", "360° video", "Off", "Full sphere", "Top and bottom 3D · left eye", "Side by side 3D · left eye"),
        new Item(VIEW, "field", "Field of view", 40, 120, 5, 80, 1, "°"),
        new Item(VIEW, "stereo", "3D film", "Off", "Side by side · left eye", "Top and bottom · left eye", "Side by side · red and cyan glasses"),
        new Item(EFFECTS, "sepia", "Sepia", 0, 1, .1f, 0, 100, "%"),
        new Item(EFFECTS, "negate", "Negate colours", OFF_ON),
        new Item(EFFECTS, "posterize", "Posterize levels", 0, 16, 1, 0, 1, ""),
        new Item(EFFECTS, "select", "Colour selection", "Off", "Colour threshold", "Colour extraction"),
        new Item(EFFECTS, "key", "Selected colour", "Red", "Yellow", "Green", "Cyan", "Blue", "Magenta"),
        new Item(EFFECTS, "similar", "Colour similarity", .1f, 1, .1f, .3f, 100, "%"),
        new Item(EFFECTS, "outline", "Gradient", "Off", "Edges", "Colour", "Cartoon"),
        new Item(EFFECTS, "blur", "Gaussian blur", 0, 4, .25f, 0, 1, ""),
        new Item(EFFECTS, "trail", "Motion blur", 0, .9f, .1f, 0, 100, "%"),
        new Item(EFFECTS, "motion", "Motion detection", OFF_ON),
        new Item(EFFECTS, "mirror", "Mirror", OFF_ON),
        new Item(EFFECTS, "wave", "Wave", OFF_ON),
        new Item(EFFECTS, "ripple", "Ripple", OFF_ON),
        new Item(EFFECTS, "psychedelic", "Psychedelic", OFF_ON),
    };
    static final int[] KEYS = {0xe02020, 0xe0e020, 0x20c020, 0x20d0d0, 0x2040e0, 0xd020d0};

    final float[] values = new float[ITEMS.length];

    PictureConfig() { for (int i = 0; i < values.length; i++) values[i] = ITEMS[i].neutral; }
    PictureConfig(PictureConfig other) { System.arraycopy(other.values, 0, values, 0, values.length); }

    static int index(String key) {
        for (int i = 0; i < ITEMS.length; i++) if (ITEMS[i].key.equals(key)) return i;
        throw new IllegalArgumentException(key);
    }

    /** Touch buttons stop at the limits. Remote OK cycles through the magnified views. */
    static float zoomStep(float zoom, boolean closer, boolean cycle) {
        if (cycle && closer && zoom >= 4) return 1.5f;
        return Math.max(1, Math.min(4, zoom + (closer ? .5f : -.5f)));
    }

    float get(String key) { return values[index(key)]; }
    int pick(String key) { return Math.round(get(key)); }

    /** Rejects damaged or out-of-range stored values. */
    void set(int item, float value) {
        Item it = ITEMS[item];
        values[item] = value >= it.low && value <= it.high ? value : it.neutral;
    }

    private boolean changed(String key) { return get(key) != ITEMS[index(key)].neutral; }

    boolean upscale(boolean dvd, int width, int height) {
        // Same 720p boundary as desktop, in either orientation.
        return pick(dvd ? "dvd" : "other") == 1 && (dvd || width <= 0
            || Math.max(width, height) <= 1280 && Math.min(width, height) <= 720);
    }

    /** Anything beyond the upscaling choices that needs the GPU chain. */
    boolean effects() {
        for (int i = 0; i < ITEMS.length; i++) {
            Item it = ITEMS[i];
            if (it.section.equals(UPSCALING) || it.section.equals(HDR)) continue;
            if (it.key.equals("field") || it.key.equals("key") || it.key.equals("similar")) continue;
            if (values[i] != it.neutral) return true;
        }
        return false;
    }

    /** Whether this file should run through the picture engine at all. Neutral settings never do. */
    boolean wanted(boolean dvd, int width, int height, boolean hdr) {
        return effects() || (hdr ? changed("tone") || changed("hdrout") : upscale(dvd, width, height) || pick("hdrout") == 2);
    }

    PictureLut lut(int transfer, double peak, boolean hdrOutput) {
        PictureLut l = new PictureLut();
        l.brightness = get("brightness"); l.contrast = get("contrast"); l.saturation = get("saturation");
        l.gamma = get("gamma"); l.hue = get("hue"); l.sepia = get("sepia"); l.negate = pick("negate") == 1;
        l.source = transfer; l.hdrOutput = hdrOutput; l.peak = peak > 0 ? peak : 1000;
        l.curve = Math.max(0, pick("tone") - 1);
        return l;
    }

    @Override public boolean equals(Object o) { return o instanceof PictureConfig && Arrays.equals(values, ((PictureConfig)o).values); }
    @Override public int hashCode() { return Arrays.hashCode(values); }
}
