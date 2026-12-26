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
    }

    private static void clear(SettingsRows rows, String title, String help, Runnable run) {
        rows.action(title, help, null, null).open = screen -> screen.confirm(title + "?", title, () -> { run.run(); screen.toast("Done"); });
    }

    @Override public void rows(Activity a, SettingsRows rows) {
        AppSettings s = AppSettings.of(a);
        rows.toggle("Remember played files", "Keep a list of played files for Recently played. Network addresses are never kept in it.",
            s::history, v -> s.set("history", v), true).keywords("history recent save-recentplay");
        if (WatchNext.supported(a))
            rows.toggle("Show on the TV home screen", "Show unfinished videos when history is on.",
                () -> WatchNext.on(a), v -> WatchNext.set(a, v), true);
        if (EngineOptions.all().containsKey("metadata-network-access"))
            EngineRows.add(a, rows, "metadata-network-access", "Look up media information online", null);
        clear(rows, "Clear history", "Remove recent files, play counts and visits. Keep resume positions.", () -> Recent.clearHistory(a));
        clear(rows, "Forget resume positions", "Start files, discs and podcasts from the beginning.", () -> Recent.clearPositions(a));
        clear(rows, "Remove all bookmarks", "Also the numbered ones.", () -> { forget(a, "positions", "mark:"); forget(a, "bookmarks", ""); });
        rows.note("Android TV can show unfinished videos by default. See About VLCCraft for network requests and privacy. Settings backups leave out history, bookmarks, passwords and network addresses.");
    }
}
