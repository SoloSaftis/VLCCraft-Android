// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;

/** What the player shows on screen. */
final class InterfacePage implements SettingsPage {
    @Override public String category() { return INTERFACE; }
    @Override public String title() { return "Player"; }

    @Override public void rows(Activity a, SettingsRows rows) {
        AppSettings s = AppSettings.of(a);
        rows.number("Hide the controls after", "Seconds without a button press. 0 uses the normal 3.5 seconds.",
            s::hideSeconds, v -> s.set("hide", (int) Math.round(v)), 0, 0, 30, 1, 0, " s").keywords("timeout auto hide controller");
        rows.toggle("Preview pictures while seeking", "Shows a small picture from the target position when the format allows it.",
            s::seekPreview, v -> s.set("seek_preview", v), true).keywords("thumbnail");
        rows.toggle("Audio waveform", "Show audio peaks on the timeline for supported local videos. Local music shows them automatically.",
            s::waveform, v -> s.set("waveform",v), false).keywords("seekbar");
        rows.toggle("Subtitle times", "Show the selected track’s cue times on the timeline for supported local files. Use the playback menu to zoom.",
            s::subtitleTimes, v -> s.set("subtitle_times",v), false).keywords("seekbar timeline");
        rows.toggle("Show remaining time", "Instead of the total length.", s::remaining, v -> s.set("remaining", v), false);
        rows.toggle("Show button help", "The line that explains the remote buttons.", s::keyHints, v -> s.set("hints", v), true);
        rows.toggle("Show messages", "Short notes such as the new volume or subtitle delay.", s::messages, v -> s.set("messages", v), true)
            .keywords("osd on-screen display");
        rows.toggle("Open with statistics", "Show playback statistics as soon as a file opens.", s::startStats, v -> s.set("stats", v), false);
    }
}
