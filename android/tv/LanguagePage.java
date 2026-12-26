// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;

/** Track languages, kept in the store that Home already uses. */
final class LanguagePage implements SettingsPage {
    @Override public String category() { return SUBTITLES; }
    @Override public String title() { return "Languages"; }

    @Override public void rows(Activity a, SettingsRows rows) {
        rows.action("Audio and subtitle languages", "Preferred tracks for the next video.", null,
            () -> TrackPreferences.show(a));
    }

    @Override public String[] backup() { return new String[]{"track_languages/*"}; }
}
