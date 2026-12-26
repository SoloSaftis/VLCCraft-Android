// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import java.util.*;
import java.util.function.*;

/** Builds the rows of a settings page. All setters run on the main thread. */
final class SettingsRows {
    static final class Row {
        final String title, help;
        String keywords = "", engine = "";
        boolean heading, note, switched;
        Supplier<String> value = () -> "";
        Consumer<SettingsScreen> open;
        Runnable reset;                             // null when there is nothing to restore
        Consumer<SettingsRows> content;             // rows of a sub-page
        String place = "";                          // where search found it
        BooleanSupplier changed = () -> false, enabled = () -> true;

        Row(String title, String help) {
            this.title = title;
            this.help = help == null ? "" : help;
        }

        /** Grey the row out, still readable, while the condition is false. */
        Row enabled(BooleanSupplier condition) { enabled = condition; return this; }
        /** Extra words that search should find. */
        Row keywords(String words) { keywords = words; return this; }
        /** The engine option behind this row, shown in its details. */
        Row engine(String name) { engine = name; return this; }

        boolean matches(String needle) {
            return !heading && !note && (title + " " + keywords + " " + engine).toLowerCase(Locale.ROOT).contains(needle);
        }
    }

    boolean searching;
    final List<Row> list = new ArrayList<>();

    private Row add(Row row) { list.add(row); return row; }

    Row heading(String title) {
        Row row = add(new Row(title, ""));
        row.heading = true;
        return row;
    }

    /** Text only, such as an explanation or an empty state. */
    Row note(String text) {
        Row row = add(new Row(text, ""));
        row.note = true;
        return row;
    }

    /** Runs something, or opens another panel. */
    Row action(String title, String help, Supplier<String> value, Runnable run) {
        Row row = add(new Row(title, help));
        if (value != null) row.value = value;
        row.open = screen -> run.run();
        return row;
    }

    /** Opens a further page. Back returns here. */
    Row page(String title, String help, Consumer<SettingsRows> content) {
        Row row = add(new Row(title, help));
        row.value = () -> "›";
        row.content = content;
        row.open = screen -> screen.push(title, content);
        return row;
    }

    Row toggle(String title, String help, BooleanSupplier get, Consumer<Boolean> set, boolean standard) {
        Row row = add(new Row(title, help));
        row.switched = true;
        row.value = () -> get.getAsBoolean() ? "On" : "Off";
        row.open = screen -> { set.accept(!get.getAsBoolean()); screen.refresh(); };
        row.changed = () -> get.getAsBoolean() != standard;
        row.reset = () -> set.accept(standard);
        return row;
    }

    /** A list of choices. get may return -1 for a value outside the list. */
    Row choice(String title, String help, String[] labels, IntSupplier get, IntConsumer set, int standard) {
        Row row = add(new Row(title, help));
        row.value = () -> {
            int i = get.getAsInt();
            return i >= 0 && i < labels.length ? labels[i] : "Custom";
        };
        row.open = screen -> screen.choose(title, labels, get.getAsInt(), i -> { set.accept(i); screen.refresh(); });
        row.changed = () -> get.getAsInt() != standard;
        row.reset = () -> set.accept(standard);
        return row;
    }

    /** A number adjusted with left and right, or typed. */
    Row number(String title, String help, DoubleSupplier get, DoubleConsumer set, double standard,
               double min, double max, double step, int decimals, String unit) {
        Row row = add(new Row(title, help));
        row.value = () -> format(get.getAsDouble(), decimals) + unit;
        row.open = screen -> screen.number(title, help, get.getAsDouble(), standard, min, max, step, decimals, unit,
            v -> { set.accept(v); screen.refresh(); });
        row.changed = () -> Math.abs(get.getAsDouble() - standard) > 1e-6 * Math.max(1, Math.abs(standard));
        row.reset = () -> set.accept(standard);
        return row;
    }

    /** Typed text. set returns an error message to keep the editor open, or null when it is saved. */
    Row text(String title, String help, Supplier<String> get, Function<String,String> set, String standard, boolean secret) {
        Row row = add(new Row(title, help));
        row.value = () -> {
            String v = get.get();
            return v.isEmpty() ? "Not set" : secret ? "••••••" : v;
        };
        row.open = screen -> screen.type(title, help, get.get(), secret, v -> {
            String error = set.apply(v);
            if (error == null) screen.refresh();
            return error;
        });
        row.changed = () -> !get.get().equals(standard);
        row.reset = () -> set.apply(standard);
        return row;
    }

    /** A 0xRRGGBB colour. */
    Row color(String title, String help, IntSupplier get, IntConsumer set, int standard) {
        Row row = add(new Row(title, help));
        row.value = () -> SettingsColors.name(get.getAsInt());
        row.open = screen -> screen.color(title, get.getAsInt(), c -> { set.accept(c); screen.refresh(); });
        row.changed = () -> get.getAsInt() != standard;
        row.reset = () -> set.accept(standard);
        return row;
    }

    void addMatches(SettingsRows from, String needle, String place, int depth) {
        String section = place;
        for (Row row : from.list) {
            if (row.heading) { section = row.title; continue; }
            if (row.matches(needle)) { row.place = section; list.add(row); }
            if (row.content != null && depth < 2) {
                SettingsRows inner = new SettingsRows();
                inner.searching = true;
                row.content.accept(inner);
                addMatches(inner, needle, row.title, depth + 1);
            }
        }
    }

    static String format(double value, int decimals) {
        String text = String.format(Locale.ROOT, "%." + decimals + "f", value);
        return text.matches("-0(\\.0*)?") ? text.substring(1) : text;
    }
}
