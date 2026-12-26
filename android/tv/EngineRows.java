// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;
import java.util.*;

/** Turns engine options into settings rows with the right editor. */
final class EngineRows {
    /** Adds an option by name with a friendlier title. Options this engine lacks are left out. */
    static SettingsRows.Row add(Activity a, SettingsRows rows, String name, String title, String help) {
        EngineOption option = EngineOptions.all().get(name);
        if (option == null || OptionPolicy.reason(name) != null) return null;
        SettingsRows.Row row = make(a, option, title == null ? option.title : title, help == null ? option.help : help);
        rows.list.add(row);
        return row;
    }

    /** A stepper with sensible limits, for options where the engine gives none. */
    static void number(Activity a, SettingsRows rows, String name, String title, String help,
                       double min, double max, double step, int decimals, String unit) { number(a, rows, name, title, help, min, max, step, decimals, unit, 1); }

    /** scale: engine value for one shown unit, such as 2.55 for opacity in percent. */
    static void number(Activity a, SettingsRows rows, String name, String title, String help,
                       double min, double max, double step, int decimals, String unit, double scale) {
        EngineOption o = EngineOptions.all().get(name);
        if (o == null || OptionPolicy.reason(name) != null) return;
        SettingsRows.Row row = rows.number(title, help == null ? o.help : help,
            () -> Double.parseDouble(EngineOptions.get(a, o)) / scale,
            v -> EngineOptions.set(a, o, o.real() ? Double.toString(v * scale) : Long.toString(Math.round(v * scale))),
            Double.parseDouble(o.standard) / scale, min, max, step, decimals, unit);
        row.changed = () -> EngineOptions.changed(a, o);
        row.reset = () -> EngineOptions.reset(a, o.name);
        row.engine = o.name + "  (" + o.module + ")";
        row.keywords = o.title;
    }

    static void opacity(Activity a, SettingsRows rows, String name, String title) {
        number(a, rows, name, title, "0% is invisible, 100% is solid.", 0, 100, 5, 0, "%", 2.55);
    }

    static SettingsRows.Row make(Activity a, EngineOption o, String title, String help) {
        SettingsRows rows = new SettingsRows();
        SettingsRows.Row row;
        java.util.function.Supplier<String> get = () -> EngineOptions.get(a, o);
        if (o.bool())
            row = rows.toggle(title, help, () -> get.get().equals("1"), v -> EngineOptions.set(a, o, v ? "1" : "0"), o.standard.equals("1"));
        else if (o.type.equals("color"))
            row = rows.color(title, help, () -> (int) Double.parseDouble(get.get()), v -> EngineOptions.set(a, o, Integer.toString(v)),
                (int) Double.parseDouble(o.standard));
        else if (o.type.equals("font")) row = fonts(a, rows, o, title, help);
        else if (o.list() && o.values.length > 0) row = several(a, rows, o, title, help);
        else if (o.values.length > 0)
            row = rows.choice(title, help, o.labels, () -> index(o, get.get()), i -> EngineOptions.set(a, o, o.values[i]), index(o, o.standard));
        else if (o.bounded()) {
            double range = o.max - o.min;
            double step = o.real() ? range <= 2 ? .01 : range <= 20 ? .1 : range <= 200 ? .5 : 1 : range <= 1000 ? 1 : range <= 10000 ? 10 : 50;
            row = rows.number(title, help, () -> Double.parseDouble(get.get()), v ->
                EngineOptions.set(a, o, o.real() ? Double.toString(v) : Long.toString(Math.round(v))),
                Double.parseDouble(o.standard), o.min, o.max, step, step >= 1 ? 0 : step >= .1 ? 1 : 2, "");
        } else
            row = rows.text(title, help, get, v -> EngineOptions.set(a, o, v) ? null : "Not a valid value for this option.", o.standard, o.secret());
        if (!o.type.equals("font") && !o.list()) row.value = () -> o.label(get.get());
        row.changed = () -> EngineOptions.changed(a, o);
        row.reset = () -> EngineOptions.reset(a, o.name);
        row.engine = o.name + "  (" + o.module + ")";
        row.keywords = o.title;
        return row;
    }

    private static int index(EngineOption o, String value) {
        for (int i = 0; i < o.values.length; i++) if (o.same(o.values[i], value)) return i;
        return -1;
    }

    private static SettingsRows.Row fonts(Activity a, SettingsRows rows, EngineOption o, String title, String help) {
        List<String> names = Fonts.families();
        String[] labels = new String[names.size() + 1];
        labels[0] = "Default";
        for (int i = 0; i < names.size(); i++) labels[i + 1] = names.get(i);
        SettingsRows.Row row = rows.choice(title, help, labels, () -> {
            String now = EngineOptions.get(a, o);
            return o.same(now, o.standard) ? 0 : names.indexOf(now) < 0 ? -1 : names.indexOf(now) + 1;
        }, i -> EngineOptions.set(a, o, i == 0 ? o.standard : names.get(i - 1)), 0);
        row.value = () -> EngineOptions.changed(a, o) ? EngineOptions.get(a, o) : "Default";
        return row;
    }

    /** Module lists are chains such as "adjust:sharpen". Order is the order of selection. */
    private static SettingsRows.Row several(Activity a, SettingsRows rows, EngineOption o, String title, String help) {
        SettingsRows.Row row = rows.page(title, help, out -> {
            for (int i = 0; i < o.values.length; i++) {
                String id = o.values[i];
                if (id.isEmpty()) continue;
                out.toggle(o.labels[i], id, () -> chain(a, o).contains(id), on -> {
                    Set<String> now = chain(a, o);
                    if (on) now.add(id); else now.remove(id);
                    EngineOptions.set(a, o, String.join(":", now));
                }, false).reset = null;
            }
        });
        row.content = null;     // The option itself is what search should find.
        row.value = () -> EngineOptions.get(a, o).isEmpty() ? "None" : EngineOptions.get(a, o);
        return row;
    }

    private static Set<String> chain(Activity a, EngineOption o) {
        Set<String> now = new LinkedHashSet<>(Arrays.asList(EngineOptions.get(a, o).split("[:,]")));
        now.remove("");
        return now;
    }
}
