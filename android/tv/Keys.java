// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import java.util.*;

/** Remote and keyboard assignments, as text such as "CTRL+DPAD_LEFT" or "INFO*" for a held button. */
final class Keys {
    static final int HOLD_MS = 600;
    static final int SHIFT = 1, CTRL = 2, ALT = 4, META = 8;

    /** Buttons that must keep working so that nobody can lock themselves out. */
    static boolean reserved(String chord) {
        return chord.equals("BACK") || chord.equals("HOME") || chord.equals("POWER") || chord.isEmpty();
    }

    static String chord(String key, int modifiers, boolean held) {
        return ((modifiers & CTRL) != 0 ? "CTRL+" : "") + ((modifiers & ALT) != 0 ? "ALT+" : "") +
            ((modifiers & SHIFT) != 0 ? "SHIFT+" : "") + ((modifiers & META) != 0 ? "META+" : "") + key + (held ? "*" : "");
    }

    static String label(String chord) {
        if (chord.isEmpty()) return "None";
        boolean held = chord.endsWith("*");
        StringBuilder text = new StringBuilder();
        for (String part : (held ? chord.substring(0, chord.length() - 1) : chord).split("\\+")) {
            if (text.length() > 0) text.append(" + ");
            switch (part) {
                case "CTRL": text.append("Ctrl"); break;
                case "ALT": text.append("Alt"); break;
                case "SHIFT": text.append("Shift"); break;
                case "META": text.append("Meta"); break;
                case "DPAD_CENTER": text.append("OK"); break;
                case "PROG_RED": case "PROG_GREEN": case "PROG_YELLOW": case "PROG_BLUE":
                    text.append(words(part.substring(5))).append(" button"); break;
                default:
                    text.append(words(part.startsWith("DPAD_") ? part.substring(5) : part)); break;
            }
        }
        return held ? "Hold " + text : text.toString();
    }

    private static String words(String name) {
        if (name.length() == 1) return name;
        String text = name.replace('_', ' ').toLowerCase(Locale.ROOT);
        return Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }

    /** "action=chord,chord;action=…" for the actions that differ from their defaults. */
    static Map<String,List<String>> parse(String saved) {
        Map<String,List<String>> result = new LinkedHashMap<>();
        for (String entry : saved.split(";")) {
            int at = entry.indexOf('=');
            if (at <= 0 || !entry.substring(0, at).matches("[a-z0-9+-]{1,40}")) continue;
            List<String> chords = new ArrayList<>();
            for (String chord : entry.substring(at + 1).split(","))
                if (chord.matches("(CTRL\\+)?(ALT\\+)?(SHIFT\\+)?(META\\+)?[A-Z0-9_]{1,40}\\*?") &&
                    !reserved(chord) && !chords.contains(chord)) chords.add(chord);
            result.put(entry.substring(0, at), chords);
        }
        return result;
    }

    static String save(Map<String,List<String>> changes) {
        StringBuilder text = new StringBuilder();
        for (Map.Entry<String,List<String>> e : changes.entrySet())
            text.append(text.length() == 0 ? "" : ";").append(e.getKey()).append('=').append(String.join(",", e.getValue()));
        return text.toString();
    }

    /** Which action each chord starts. A changed action gives up its defaults and wins over other defaults. */
    static Map<String,String> table(Map<String,List<String>> defaults, Map<String,List<String>> changes) {
        Map<String,String> result = new HashMap<>();
        for (Map.Entry<String,List<String>> e : defaults.entrySet())
            if (!changes.containsKey(e.getKey()))
                for (String chord : e.getValue()) result.putIfAbsent(chord, e.getKey());
        for (Map.Entry<String,List<String>> e : changes.entrySet())
            for (String chord : e.getValue()) result.put(chord, e.getKey());
        return result;
    }
}
