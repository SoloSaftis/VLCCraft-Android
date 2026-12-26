// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;
import java.util.Locale;

final class AppearancePage implements SettingsPage {
    @Override public String category() { return GENERAL; }
    @Override public String title() { return "Appearance"; }
    @Override public String[] backup() { return new String[]{"app/theme", "app/accent"}; }

    private static String hex(int rgb) { return String.format(Locale.ROOT, "#%06X", rgb); }

    @Override public void rows(Activity a, SettingsRows rows) {
        AppSettings settings = AppSettings.of(a);
        rows.choice("Theme", "System follows the TV’s light or dark setting.", new String[]{"System", "Light", "Dark"},
            () -> Theme.p.mode, i -> settings.set("theme", i), 2);
        SettingsRows.Row accent = rows.action("Accent color", "Choose a preset or enter a custom color. Brightness adjusts for readability.",
            () -> hex(Theme.p.rgb), null);
        accent.changed = () -> Theme.p.rgb != Palette.DEFAULT;
        accent.reset = () -> settings.set("accent", Palette.DEFAULT);
        accent.open = screen -> {
            String[] labels = {"Orange", "Red", "Gold", "Green", "Sky blue", "Blue", "Purple", "Pink", "Grey",
                "Custom accent color…", "Reset accent color to default"};
            int current = Palette.PRESETS.length;
            for (int i = 0; i < Palette.PRESETS.length; i++) {
                labels[i] += "   ·   " + hex(Palette.PRESETS[i]);
                if (Theme.p.rgb == Palette.PRESETS[i]) current = i;
            }
            int[] samples = java.util.Arrays.copyOf(Palette.PRESETS, Palette.PRESETS.length + 1);
            samples[Palette.PRESETS.length] = Theme.p.rgb;
            Panel.colors(a, "Accent color", labels, samples, current, i -> {
                if (i == Palette.PRESETS.length) {
                    screen.type("Custom accent color", "Enter RGB or RRGGBB, for example D37918.", hex(Theme.p.rgb), false, value -> {
                        int rgb = SettingsColors.parse(value);
                        if (rgb < 0) return "Use three or six hexadecimal digits.";
                        settings.set("accent", rgb);
                        screen.refresh();
                        return null;
                    });
                    return;
                }
                settings.set("accent", i < Palette.PRESETS.length ? Palette.PRESETS[i] : Palette.DEFAULT);
                screen.refresh();
            });
        };
    }
}
