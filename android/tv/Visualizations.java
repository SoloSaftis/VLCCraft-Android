// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import java.io.IOException;

/** Embedded album art and music-only effects from the VLC visual plugin. */
final class Visualizations {
    private static final String KEY = "visualization";
    private static final String HEIGHT = "visualization_height";
    private static final String[] IDS = {
        "none", "orbit", "neon", "silk", "vuMeter", "spectrometer",
        "scope", "spectrum", "depth", "prism", "plasma", "artwork"
    };
    private static final String[] NAMES = {
        "Off", "Orbit", "Neon Horizon", "Silk", "VU meter", "Spectrometer",
        "Scope", "Spectrum", "3D spectrum", "Prism", "Plasma", "Album art"
    };

    private Visualizations() {}

    private static SharedPreferences settings(Context c) {
        return c.getSharedPreferences("music", Context.MODE_PRIVATE);
    }

    static boolean validSetting(String key, Object value) {
        if (key.equals(KEY)) return java.util.Arrays.asList(IDS).contains(value);
        return key.equals(HEIGHT) && java.util.Arrays.asList(720, 1080, 2160).contains(value);
    }

    private static int selection(Context c) {
        String id = settings(c).getString(KEY, "none");
        for (int i = 1; i < IDS.length; i++)
            if (IDS[i].equals(id)) return i;
        return 0;
    }

    static void show(Activity a, Runnable changed) {
        int current = selection(a);
        String[] choices = NAMES.clone();
        choices[current] = "✓  " + choices[current];
        Panel.show(a, "Visualization", choices, index -> {
            if (index == current) return;
            settings(a).edit().putString(KEY, IDS[index]).apply();
            changed.run();
        });
    }

    static int height(Context c) {
        int value = settings(c).getInt(HEIGHT, 1080);
        return value == 720 || value == 2160 ? value : 1080;
    }

    static String resolution(Context c) {
        int h = height(c);
        return (h * 16 / 9) + "×" + h;
    }

    static void quality(Activity a, Runnable changed) {
        int current = height(a);
        int[] heights = {720, 1080, 2160};
        String[] choices = {
            "HD   1280×720   ·   Lower CPU load",
            "Full HD   1920×1080   ·   Default",
            "4K   3840×2160   ·   Higher GPU load"
        };
        for (int i = 0; i < heights.length; i++)
            if (heights[i] == current) choices[i] = "✓  " + choices[i];
        Panel.show(a, "Visualization resolution", choices, index -> {
            if (heights[index] == current) return;
            settings(a).edit().putInt(HEIGHT, heights[index]).apply();
            changed.run();
        });
    }

    static boolean artwork(Context c) { return "artwork".equals(IDS[selection(c)]); }

    static boolean enabled(Context c) {
        int index = selection(c);
        return index != 0 && !"artwork".equals(IDS[index]);
    }

    /** Worker only. Return null for unavailable artwork or unreadable tracks. */
    static Bitmap cover(Context c, Uri uri) {
        if (uri == null || !("content".equals(uri.getScheme()) || "file".equals(uri.getScheme())))
            return null;
        try {
            Bitmap chosen = CustomArt.playing(c, uri);
            if (chosen != null) return chosen;
            byte[] encoded;
            MediaMetadataRetriever retriever = new MediaMetadataRetriever();
            try {
                retriever.setDataSource(c, uri);
                encoded = retriever.getEmbeddedPicture();
            } finally {
                retriever.release();
            }
            if (encoded == null || encoded.length == 0) return AlbumCover.fallback(c);
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(encoded, 0, encoded.length, bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
            int edge = Math.max(bounds.outWidth, bounds.outHeight);
            // Power-of-two sampling keeps decoded memory bounded on older devices.
            int sample = 1;
            while (edge > 2048L * sample) sample *= 2;
            bounds.inJustDecodeBounds = false;
            bounds.inSampleSize = sample;
            return BitmapFactory.decodeByteArray(encoded, 0, encoded.length, bounds);
        } catch (IOException | RuntimeException | OutOfMemoryError unavailable) {
            return null;
        }
    }

    static String id(Context c) { return IDS[selection(c)]; }

    static String name(Context c) { return NAMES[selection(c)]; }

    static String[] arguments(Context c) {
        // Only pass known effect names to libVLC. The default audio-visual is none.
        int index = selection(c);
        if (index == 0 || "artwork".equals(IDS[index])) return new String[0];
        return new String[]{"--audio-visual=visual"};
    }
}
