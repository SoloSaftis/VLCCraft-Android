// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import java.util.*;

/** One option of the bundled engine, read from the record that Engine.describeOptions() returns. */
final class EngineOption {
    final String name, module, type, title, help, category, section, standard;
    final double min, max;
    final String[] values, labels;

    private EngineOption(String[] f) {
        name = f[0];
        module = f[1];
        type = f[2];
        title = f[3].isEmpty() ? f[0] : f[3];
        help = f[4];
        category = f[5].isEmpty() ? "Other" : f[5];
        section = f[6].isEmpty() ? "Other" : f[6];
        standard = f[7];
        min = value(f[8], Long.MIN_VALUE);
        max = value(f[9], Long.MAX_VALUE);
        String[] choices = f[10].isEmpty() ? new String[0] : f[10].split("\u001d", -1);
        values = new String[choices.length / 2];
        labels = new String[choices.length / 2];
        for (int i = 0; i < values.length; i++) {
            values[i] = choices[2 * i];
            labels[i] = choices[2 * i + 1].isEmpty() ? values[i].isEmpty() ? "Default" : values[i] : choices[2 * i + 1];
        }
    }

    private static double value(String text, double fallback) {
        try { return Double.parseDouble(text); } catch (NumberFormatException e) { return fallback; }
    }

    /** Names shared by several modules, such as brightness, are one option of the engine. */
    static Map<String,EngineOption> parse(String records) {
        Map<String,EngineOption> result = new LinkedHashMap<>();
        for (String record : records.split("\u001e")) {
            String[] fields = record.split("\u001f", -1);
            if (fields.length < 11 || !fields[0].matches("[A-Za-z0-9_-]{2,80}")) continue;
            result.putIfAbsent(fields[0], new EngineOption(fields));
        }
        return result;
    }

    boolean bool() { return type.equals("boolean"); }
    boolean integer() { return type.equals("integer") || type.equals("color"); }
    boolean real() { return type.equals("float"); }
    boolean number() { return integer() || real(); }
    boolean secret() { return type.equals("password"); }
    boolean list() { return type.equals("module-list"); }
    /** Limits that a stepper can use. */
    boolean bounded() { return number() && min > -1e7 && max < 1e7 && max > min; }

    /** The value as it will be stored, or null when it is not valid for this option. */
    String clean(String value) {
        String v = value.trim();
        if (bool()) return v.equals("1") || v.equals("true") ? "1" : v.equals("0") || v.equals("false") ? "0" : null;
        if (!number()) return value.indexOf('\0') >= 0 || value.indexOf('\n') >= 0 || value.length() > 4000 ? null : value;
        try {
            if (integer()) {
                long n = Long.parseLong(v);
                return n < min || n > max ? null : Long.toString(n);
            }
            double d = Double.parseDouble(v);
            if (Double.isNaN(d) || Double.isInfinite(d) || d < min || d > max) return null;
            return Double.toString(d);
        } catch (NumberFormatException e) { return null; }
    }

    boolean same(String a, String b) {
        if (!number()) return a.equals(b);
        return Math.abs(value(a, 0) - value(b, 0)) < 1e-6 * Math.max(1, Math.abs(value(b, 0)));
    }

    String argument(String value) {
        if (media()) return ":" + name + "=" + value;
        return bool() ? (value.equals("1") ? "--" : "--no-") + name : "--" + name + "=" + value;
    }

    /** libvlc replaces these for the whole instance, so they are set on each file. */
    boolean media() { return name.equals("http-user-agent") || name.equals("http-referrer"); }

    String label(String value) {
        if (bool()) return value.equals("1") ? "On" : "Off";
        for (int i = 0; i < values.length; i++) if (same(values[i], value)) return labels[i];
        if (type.equals("color")) return SettingsColors.name((int) value(value, 0));
        if (secret()) return value.isEmpty() ? "Not set" : "••••••";
        if (real()) return String.format(Locale.ROOT, "%.3f", value(value, 0)).replaceAll("0+$", "").replaceAll("\\.$", "");
        return value.isEmpty() ? "Default" : value;
    }

    /** Record for an option that the engine does not report itself. */
    static String record(String name, String title, String help) {
        return String.join("\u001f", name, "core", "string", title, help, "Advanced", "Network", "", "", "", "", "") + "\u001e";
    }
}
