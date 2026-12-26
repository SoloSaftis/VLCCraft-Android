// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.StringJoiner;

/** Local PCM filter settings. The equalizer is managed independently by the player. */
final class AudioEffects {
    // VLC's ten slots also hold converters, time stretch, the EQ and channel remapping.
    private static final int MAX_ACTIVE = 4;

    private static final class Parameter {
        final String option, title, unit;
        final String[] values;

        Parameter(String option, String title, String unit, String choices) {
            this.option = option;
            this.title = title;
            this.unit = unit;
            this.values = choices.split(" ");
        }

        String label(int index) { return values[index] + unit; }
    }

    private static final class Filter {
        final String module, title;
        final Parameter[] params;
        Filter(String module, String title, Parameter... params) {
            this.module = module;
            this.title = title;
            this.params = params;
        }
    }

    private static Parameter param(String key, String title, String unit, String choices) {
        return new Parameter(key, title, unit, choices);
    }

    // First entry is the default. No automatic positive makeup gain.
    private static Filter dynamics(String module, String title, String thresholds, String ratios,
                                   String attacks, String releases, String knees) {
        return new Filter(module, title,
            param(module + "-threshold", "Threshold", " dB", thresholds),
            param(module + "-ratio", "Ratio", " ∶ 1", ratios),
            param(module + "-attack", "Attack", " ms", attacks),
            param(module + "-release", "Release", " ms", releases),
            param(module + "-knee", "Knee", " dB", knees),
            param(module + "-makeup-gain", "Makeup gain", " dB", "0 1 2 3"));
    }

    // Order is signal flow. Channel creation follows stereo processing and limiting comes last.
    private static final Filter[] FILTERS = {
        new Filter("gain", "Input headroom",
            param("gain-value", "Gain multiplier", "×", "0.8 0.7 0.5 0.25")),
        new Filter("rnnoise", "RNNoise speech cleanup"),
        new Filter("gate", "Noise gate",
            param("gate-threshold", "Threshold", " dB", "-48 -60 -54 -42 -36 -30 -24"),
            param("gate-attack", "Attack", " ms", "20 10 50 100 200"),
            param("gate-release", "Release", " ms", "300 100 200 500 800"),
            param("smoothing-time", "Smoothing", " ms", "10 5 15 20 30")),
        dynamics("expander", "Expander", "-36 -50 -42 -30 -25 -20", "2 1.5 3 4",
                 "25 5 10 50 100", "100 50 200 400", "5 1 3 8 10"),
        dynamics("compressor", "Compressor", "-15 -9 -12 -18 -21 -24 -30", "3 1.5 2 4 6 8",
                 "10 2 5 25 50 100", "150 50 100 250 400 600", "5 1 3 8 10"),
        new Filter("normvol", "Volume normalizer",
            param("norm-max-level", "Maximum level", "", "2 1 1.5 3 4 6 8"),
            param("norm-buff-size", "Averaging window", " buffers", "20 5 10 40 80")),
        new Filter("karaoke", "Karaoke  ·  Stereo vocals"),
        new Filter("scaletempo_pitch", "Pitch shift",
            param("pitch-shift", "Pitch", " semitones", "-2 -12 -7 -5 -4 -3 -1 1 2 3 4 5 7 12")),
        new Filter("chorus_flanger", "Chorus and delay",
            param("delay-time", "Delay", " ms", "20 10 35 60 100 150 250"),
            param("sweep-depth", "Sweep depth", " ms", "3 0 1 2 5 8"),
            param("sweep-rate", "Sweep rate", "", "3 0 1 2 6 9"),
            param("feedback-gain", "Feedback", "", "0.1 0 0.2 0.3"),
            param("wet-mix", "Wet mix", "", "0.15 0.05 0.1 0.2"),
            param("dry-mix", "Dry mix", "", "0.7 0.4 0.5 0.6")),
        new Filter("spatializer", "Spatializer",
            param("spatializer-roomsize", "Room size", "", "0.55 0.25 0.4 0.7 0.85 1"),
            param("spatializer-width", "Width", "", "1 0.25 0.5 0.75"),
            param("spatializer-wet", "Wet mix", "", "0.1 0.05 0.15 0.2 0.25"),
            param("spatializer-dry", "Dry mix", "", "0.4 0.25 0.3 0.35 0.45"),
            param("spatializer-damp", "Damping", "", "0.5 0.2 0.35 0.65 0.8")),
        new Filter("stereo_widen", "Stereo widener",
            param("stereowiden-delay", "Delay", " ms", "20 5 10 15 25 30"),
            param("stereowiden-feedback", "Feedback", "", "0.1 0 0.05 0.15 0.2"),
            param("stereowiden-crossfeed", "Crossfeed", "", "0.1 0 0.05 0.15 0.2"),
            param("stereowiden-dry-mix", "Dry mix", "", "0.75 0.5 0.6 0.7")),
        new Filter("stereo_pan", "Stereo pan",
            param("pan-control", "Right channel share", "", "0.5 0 0.15 0.3 0.4 0.6 0.7 0.85 1")),
        new Filter("center", "Stereo to 3.0  ·  Add centre"),
        dynamics("limiter", "Limiter", "-3 -1 -2 -4 -6 -9 -12", "20 16 12 10",
                 "1.5 3 5 10", "50 25 100 200", "1 2 3 5")
    };

    private static final String[] PRESETS = {
        "Night listening  ·  Tame loud peaks",
        "Spoken word  ·  Clean up noise",
        "Small room  ·  Soft reverb",
        "Wide stereo  ·  More space",
        "Karaoke  ·  Reduce centred vocals"
    };
    private static final String[][] CHAINS = {
        {"compressor", "limiter"}, {"rnnoise", "gate", "compressor"},
        {"spatializer", "limiter"}, {"stereo_widen", "limiter"}, {"gain", "karaoke", "limiter"}
    };

    static boolean validSetting(String key, Object value) {
        for (Filter f : FILTERS) {
            if (key.equals(f.module)) return value instanceof Boolean;
            for (Parameter p : f.params) if (key.equals(p.option))
                return value instanceof Integer && (Integer) value >= 0 && (Integer) value < p.values.length;
        }
        return false;
    }

    private final boolean[] on = new boolean[FILTERS.length];
    private final int[][] choices = new int[FILTERS.length][];
    private final SharedPreferences prefs;

    private AudioEffects(Context c) {
        prefs = c.getSharedPreferences("audio-effects", Context.MODE_PRIVATE);
        int count = 0;
        for (int i = 0; i < FILTERS.length; i++) {
            Filter f = FILTERS[i];
            on[i] = count < MAX_ACTIVE && prefs.getBoolean(f.module, false);
            if (on[i]) count++;
            choices[i] = new int[f.params.length];
            for (int j = 0; j < f.params.length; j++) {
                Parameter p = f.params[j];
                int index = prefs.getInt(p.option, 0);
                if (index >= 0 && index < p.values.length) choices[i][j] = index;
            }
        }
    }

    private int count() {
        int n = 0;
        for (boolean active : on) if (active) n++;
        return n;
    }

    static boolean enabled(Context c) { return new AudioEffects(c).count() != 0; }

    static String[] arguments(Context c) { return new AudioEffects(c).args(); }

    // Nothing from a filename, label, or free-form preference reaches libVLC.
    private String[] args() {
        if (count() == 0) return new String[0];
        StringJoiner chain = new StringJoiner(":");
        ArrayList<String> options = new ArrayList<>();
        for (int i = 0; i < FILTERS.length; i++) {
            if (!on[i]) continue;
            Filter f = FILTERS[i];
            chain.add(f.module);
            for (int j = 0; j < f.params.length; j++) {
                Parameter p = f.params[j];
                options.add("--" + p.option + "=" + p.values[choices[i][j]]);
            }
        }
        options.add(0, "--audio-filter=" + chain);
        return options.toArray(new String[0]);
    }

    static void show(Activity a, Runnable changed) {
        new AudioEffects(a).menu(a, changed);
    }

    private void save(Activity a, Runnable changed) {
        boolean restart = !Arrays.equals(args(), arguments(a));
        SharedPreferences.Editor edit = prefs.edit();
        for (int i = 0; i < FILTERS.length; i++) {
            Filter f = FILTERS[i];
            edit.putBoolean(f.module, on[i]);
            for (int j = 0; j < f.params.length; j++)
                edit.putInt(f.params[j].option, choices[i][j]);
        }
        edit.apply();
        if (restart) changed.run();
    }

    private void menu(Activity a, Runnable changed) {
        String[] labels = new String[FILTERS.length + 3];
        labels[0] = "Apply changes  ·  " + count() + " of " + MAX_ACTIVE + " active";
        labels[1] = "Listening presets";
        labels[2] = "Turn off all effects";
        for (int i = 0; i < FILTERS.length; i++)
            labels[3 + i] = FILTERS[i].title + (on[i] ? "  ·  On" : "  ·  Off");
        Panel.show(a, "Audio effects  ·  PCM", labels, index -> {
            if (index == 0) save(a, changed);
            else if (index == 1) presets(a, changed);
            else if (index == 2) {
                Arrays.fill(on, false);
                save(a, changed);
            } else edit(a, changed, index - 3);
        });
    }

    private void presets(Activity a, Runnable changed) {
        Panel.show(a, "Replace effects with preset", PRESETS, index -> {
            for (int i = 0; i < FILTERS.length; i++) {
                on[i] = Arrays.asList(CHAINS[index]).contains(FILTERS[i].module);
                if (on[i]) Arrays.fill(choices[i], 0);
            }
            menu(a, changed);
        }).setOnCancelListener(d -> menu(a, changed));
    }

    private boolean enable(Activity a, int i) {
        if (!on[i] && count() >= MAX_ACTIVE) {
            Toast.makeText(a, "Turn off an effect before adding another.", Toast.LENGTH_SHORT).show();
            return false;
        }
        on[i] = true;
        return true;
    }

    private void edit(Activity a, Runnable changed, int i) {
        Filter f = FILTERS[i];
        String[] labels = new String[f.params.length + 2];
        labels[0] = on[i] ? "Turn off" : "Turn on";
        labels[1] = "Done  ·  Return to effects";
        for (int j = 0; j < f.params.length; j++) {
            Parameter p = f.params[j];
            labels[j + 2] = p.title + "  ·  " + p.label(choices[i][j]);
        }
        Panel.show(a, f.title, labels, index -> {
            if (index == 0) {
                if (on[i]) on[i] = false;
                else enable(a, i);
                menu(a, changed);
            } else if (index == 1) menu(a, changed);
            else {
                int j = index - 2;
                Parameter p = f.params[j];
                String[] values = new String[p.values.length];
                for (int k = 0; k < values.length; k++)
                    values[k] = (k == choices[i][j] ? "✓  " : "") + p.label(k);
                Panel.show(a, p.title, values, k -> {
                    if (enable(a, i)) choices[i][j] = k;
                    edit(a, changed, i);
                }).setOnCancelListener(d -> edit(a, changed, i));
            }
        }).setOnCancelListener(d -> menu(a, changed));
    }
}
