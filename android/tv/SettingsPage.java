// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;

/**
 * One group of rows in the settings screen. To add a page, implement this and add one line to
 * SettingsPages.ALL. Search, per-item reset, reset all and D-pad handling then work by themselves.
 * Pages of the same category are shown under each other, in list order, below their title.
 */
interface SettingsPage {
    // The desktop's settings categories, in its order. A page may also name a category of its own.
    String GENERAL = "General", INTERFACE = "Interface", PRIVACY = "Privacy", CONTROLS = "Controls",
        PLAYBACK = "Playback", VIDEO = "Video", AUDIO = "Audio", SUBTITLES = "Subtitles",
        LIBRARY = "Library", NETWORK = "Network", PERFORMANCE = "Performance",
        RECORDING = "Recording", EXTENSIONS = "Extensions", ADVANCED = "All options";
    String[] ORDER = {GENERAL, INTERFACE, PRIVACY, CONTROLS, PLAYBACK, VIDEO, AUDIO, SUBTITLES,
        LIBRARY, NETWORK, PERFORMANCE, RECORDING, EXTENSIONS, ADVANCED};

    String category();

    /** Heading above the rows. Empty for none. */
    String title();

    /** Called again after every change. Keep it quick: no file or network access. */
    void rows(Activity a, SettingsRows rows);

    /** Adds the rows that match a search. needle is lower case. */
    default void search(Activity a, String needle, SettingsRows found) {
        SettingsRows all = new SettingsRows();
        rows(a, all);
        found.addMatches(all, needle, title().isEmpty() ? category() : title(), 0);
    }

    /**
     * Saved values that belong in a settings backup, as "preference file/key" or
     * "preference file/prefix*". Leave out passwords, addresses, tokens and history.
     */
    default String[] backup() { return new String[0]; }
}
