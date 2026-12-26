// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;
import java.io.File;
import java.util.List;

/** Backup, reset and the first-run questions. */
final class GeneralPage implements SettingsPage {
    @Override public String category() { return GENERAL; }
    @Override public String title() { return "Settings"; }

    @Override public void rows(Activity a, SettingsRows rows) {
        rows.action("Set up VLCCraft", "Answer the first-run questions again. Nothing changes until you choose.", null, null).open =
            screen -> Onboarding.show(a, screen::refresh);
        rows.action("Export settings", "Save a file with your settings. History, passwords, addresses and the remote control token stay out.", null, null).open =
            screen -> screen.toast(Backup.save(a));
        rows.page("Import settings", "Read a settings file.", out -> {
            List<File> files = Backup.saved(a);
            for (File f : files) out.action(f.getName(), "Restore these settings. Settings that are not in the file stay as they are.", null, null).open =
                screen -> screen.confirm("Restore these settings?", "Restore", () -> { screen.toast(Backup.load(a, f)); screen.back(); });
            if (Backup.picker(a) != null) out.action("Choose another file…", "", null, null).open =
                screen -> Backup.pick(a, message -> { screen.toast(message); screen.refresh(); });
            else if (files.isEmpty()) out.note("No exported settings found. Files can also be copied to VLCCraft's Settings folder.");
        });
        rows.action("Reset all settings", "Every setting of every page. History, bookmarks, favourites and playlists stay.", null, null).open = screen ->
            screen.confirm("Reset all settings?", "Reset all settings", () -> { Backup.resetAll(a); screen.refresh(); screen.toast("All settings have their defaults."); });
    }
}
