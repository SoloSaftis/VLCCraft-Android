// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Locale;

/** Initial track selection for each new VLC instance. Manual selection stays available. */
final class TrackPreferences {
    private static final String AUDIO = "audio", SUBS = "subtitles";
    private static final String DEFAULT = "", SYSTEM = "system", OFF = "none";

    private static SharedPreferences settings(Context c) {
        return c.getSharedPreferences("track_languages", Context.MODE_PRIVATE);
    }

    private static Locale device(Context c) {
        return c.getResources().getConfiguration().getLocales().get(0);
    }

    private static String canonical(String code) {
        switch (code) {
            case "iw": return "he";
            case "in": return "id";
            case "ji": return "yi";
            default: return code;
        }
    }

    private static String preference(Context c, String key) {
        String code = settings(c).getString(key, DEFAULT);
        if (SYSTEM.equals(code) || (SUBS.equals(key) && OFF.equals(code))) return code;
        return code.matches("[a-z]{2}") ? canonical(code) : DEFAULT;
    }

    // src/input/es_out.c accepts comma-separated ISO 639 tags. "none" stops
    // fallback to an unrelated subtitle without disabling the entire SPU output.
    static String languageList(String code, boolean subtitles) {
        if (code.isEmpty() || OFF.equals(code)) return code;
        switch (code) {
            case "nb": case "nn": code += ",no"; break;
            case "no": code = "no,nb,nn"; break;
        }
        return subtitles ? code + ",none" : code;
    }

    static String[] arguments(Context c) {
        ArrayList<String> args = new ArrayList<>(2);
        for (String key : new String[]{AUDIO, SUBS}) {
            String value = preference(c, key);
            if (SYSTEM.equals(value)) value = canonical(device(c).getLanguage());
            if (value.isEmpty()) continue;
            boolean subs = SUBS.equals(key);
            args.add((subs ? "--sub-language=" : "--audio-language=") + languageList(value, subs));
        }
        return args.toArray(new String[0]);
    }

    private static String label(String code, Locale locale) {
        if (DEFAULT.equals(code)) return "VLC default";
        if (OFF.equals(code)) return "Off";
        if (SYSTEM.equals(code)) return "Device · " + locale.getDisplayLanguage(locale);
        return new Locale(code).getDisplayLanguage(locale);
    }

    static AlertDialog show(Activity a) {
        return show(a, 0, null, () -> {});
    }

    static AlertDialog show(Activity a, int row, Runnable back, Runnable done) {
        Locale locale = device(a);
        String[] rows = {"Audio   ·   " + label(preference(a, AUDIO), locale),
                         "Subtitles   ·   " + label(preference(a, SUBS), locale)};
        AlertDialog dialog = Panel.showAt(a, "Next VLC playback", rows, row,
                i -> choose(a, i == 1, locale, () -> show(a, i, back, done), done));
        if (back != null) dialog.setOnCancelListener(d -> back.run());
        return dialog;
    }

    private static void choose(Activity a, boolean subtitles, Locale locale, Runnable back, Runnable done) {
        String key = subtitles ? SUBS : AUDIO;
        String current = preference(a, key);
        LinkedHashSet<String> codes = new LinkedHashSet<>();
        codes.add(DEFAULT);
        codes.add(SYSTEM);
        if (subtitles) codes.add(OFF);
        // Keep the active choice near the top for quick remote access to reset.
        codes.add(current);
        HashMap<String,String> names = new HashMap<>();
        for (String lang : Locale.getISOLanguages()) {
            if (lang.length() != 2) continue;
            String code = canonical(lang);
            names.put(code, label(code, locale));
        }
        ArrayList<String> languages = new ArrayList<>(names.keySet());
        Collator order = Collator.getInstance(locale);
        Collections.sort(languages, (l,r) -> order.compare(names.get(l), names.get(r)));
        codes.addAll(languages);
        String[] values = codes.toArray(new String[0]);
        String[] labels = new String[values.length];
        for (int i = 0; i < values.length; i++) {
            String name = names.get(values[i]);
            labels[i] = (current.equals(values[i]) ? "✓  " : "")
                    + (name == null ? label(values[i], locale) : name);
        }
        Panel.show(a, subtitles ? "Subtitle language" : "Audio language", labels,
                i -> {
                    settings(a).edit().putString(key, values[i]).apply();
                    done.run();
                }).setOnCancelListener(d -> back.run());
    }
}
