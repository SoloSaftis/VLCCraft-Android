// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;

/** What VLCCraft remembers, and how to forget it. */
final class PrivacyPage implements SettingsPage {
    @Override public String category() { return PRIVACY; }
    @Override public String title() { return ""; }

    private static void forget(Activity a, String file, String... prefixes) {
        SharedPreferences p = a.getSharedPreferences(file, Context.MODE_PRIVATE);
        SharedPreferences.Editor edit = p.edit();
        for (String key : p.getAll().keySet()) for (String prefix : prefixes) if (key.startsWith(prefix)) edit.remove(key);
        edit.apply();
        if (file.equals("library") || java.util.Arrays.asList(prefixes).contains("resume:")) WatchNext.clear(a);
    }

    private static void clear(SettingsRows rows, String title, String help, Runnable run) {
        rows.action(title, help, null, null).open = screen -> screen.confirm(title + "?", title, () -> { run.run(); screen.toast("Done"); });
    }

    @Override public void rows(Activity a, SettingsRows rows) {
        AppSettings s = AppSettings.of(a);
        rows.toggle("Remember played files", "Keep a list of played files for Recently played. Network addresses are never kept in it.",
            s::history, v -> s.set("history", v), true).keywords("history recent save-recentplay");
        if (EngineOptions.all().containsKey("metadata-network-access"))
            EngineRows.add(a, rows, "metadata-network-access", "Look up media information online", null);
        clear(rows, "Clear the history", "Empties Recently played.", () -> forget(a, "library", "played", "videos", "music"));
        clear(rows, "Forget resume positions", "Every video starts from the beginning again.", () -> forget(a, "positions", "resume:"));
        clear(rows, "Remove all bookmarks", "Also the numbered ones.", () -> { forget(a, "positions", "mark:"); forget(a, "bookmarks", ""); });
        rows.note("VLCCraft collects nothing and has no accounts. Settings backups leave out history, bookmarks, passwords and network addresses.");
    }
}
