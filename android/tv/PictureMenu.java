// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;
import android.app.AlertDialog;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** Remote-friendly pages for every picture engine setting, on Home and during playback. */
final class PictureMenu {
    private final Activity activity;
    private final Consumer<PictureConfig> changed;
    private final Consumer<AlertDialog> shown;

    /** changed receives the complete new settings after each saved choice. */
    PictureMenu(Activity activity, Consumer<AlertDialog> shown, Consumer<PictureConfig> changed) {
        this.activity = activity; this.shown = shown; this.changed = changed;
    }

    static String summary(PictureConfig c) {
        boolean dvd = c.pick("dvd") == 1, other = c.pick("other") == 1;
        String up = dvd && other ? "Upscaling on" : dvd ? "DVD upscaling" : other ? "Video upscaling" : "";
        return up + (c.effects() ? (up.isEmpty() ? "" : " · ") + "Adjusted" : up.isEmpty() ? "Off" : "");
    }

    void open() {
        PictureConfig c = PictureEngine.load(activity);
        String[] rows = new String[PictureConfig.SECTIONS.length + 1];
        for (int i = 0; i < PictureConfig.SECTIONS.length; i++) {
            int count = 0;
            for (int j = 0; j < c.values.length; j++)
                if (PictureConfig.ITEMS[j].section.equals(PictureConfig.SECTIONS[i]) && c.values[j] != PictureConfig.ITEMS[j].neutral) count++;
            rows[i] = PictureConfig.SECTIONS[i] + (count > 0 ? "   ·   " + count + " changed" : "");
        }
        rows[rows.length - 1] = "Reset all picture settings";
        shown.accept(Panel.show(activity, "Picture and upscaling", rows, i -> {
            if (i == rows.length - 1) {
                AlertDialog confirm = Panel.show(activity, "Reset all picture settings?", new String[]{"Cancel", "Reset"}, choice -> {
                    if (choice == 1) {
                        for (int j = 0; j < c.values.length; j++) choose(c, j, PictureConfig.ITEMS[j].neutral);
                        changed.accept(c);
                    }
                    open();
                });
                confirm.setOnCancelListener(d -> open());
                shown.accept(confirm);
            } else section(PictureConfig.SECTIONS[i], 0);
        }));
    }

    private void choose(PictureConfig c, int item, float value) {
        c.values[item] = value;
        PictureEngine.save(activity, item, value);
    }

    void section(String name, int row) {
        PictureConfig c = PictureEngine.load(activity);
        List<Integer> items = new ArrayList<>();
        for (int i = 0; i < c.values.length; i++) if (PictureConfig.ITEMS[i].section.equals(name)) items.add(i);
        String[] rows = new String[items.size()];
        for (int i = 0; i < rows.length; i++) {
            PictureConfig.Item it = PictureConfig.ITEMS[items.get(i)];
            rows[i] = it.label + "   " + it.text(c.values[items.get(i)]);
        }
        AlertDialog dialog = Panel.showAt(activity, name, rows, row, i -> value(name, c, items.get(i), i));
        dialog.setOnCancelListener(d -> open());
        shown.accept(dialog);
    }

    private void value(String section, PictureConfig c, int item, int row) {
        PictureConfig.Item it = PictureConfig.ITEMS[item];
        if (it.choices != null && it.choices.length == 2) {
            choose(c, item, 1 - c.pick(it.key));
            changed.accept(c);
            section(section, row);
            return;
        }
        int selected = it.row(c.values[item]);
        String[] rows = new String[it.count()];
        for (int i = 0; i < rows.length; i++)
            rows[i] = (i == selected ? "✓  " : "") + it.text(it.at(i)) + (it.choices == null && i == it.row(it.neutral) ? "   ·   Default" : "");
        AlertDialog dialog = Panel.showAt(activity, it.label, rows, selected, i -> {
            // The neutral row must restore the exact neutral value, not a rounded step.
            choose(c, item, i == it.row(it.neutral) ? it.neutral : it.at(i));
            changed.accept(c);
            section(section, row);
        });
        dialog.setOnCancelListener(d -> section(section, row));
        shown.accept(dialog);
    }
}
