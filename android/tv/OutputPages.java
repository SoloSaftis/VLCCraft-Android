// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;

/** The output choices that Home already offers, in their settings category. Same saved values. */
final class OutputPages {
    private static SharedPreferences prefs(Activity a) { return a.getSharedPreferences("positions", Context.MODE_PRIVATE); }

    static final SettingsPage PICTURE = new SettingsPage() {
        @Override public String category() { return VIDEO; }
        @Override public String title() { return "Output"; }
        @Override public void rows(Activity a, SettingsRows rows) {
            SharedPreferences p = prefs(a);
            rows.choice("Video decoder", "Software decoding of SDR video also enables picture adjustments.",
                new String[]{"Automatic", "Software for SDR"}, () -> p.getBoolean("software", false) ? 1 : 0,
                i -> p.edit().putBoolean("software", i == 1).apply(), 0);
            // The saved value 3 means automatic, as on Home.
            rows.choice("HDR video", "Automatic checks display support. Both Direct HDR choices bypass picture effects on HDR video.",
                new String[]{"Automatic", "Direct HDR", "OpenGL compatibility", "Direct HDR at 1080p"},
                () -> (PlaybackPolicy.hdrSetting(p.getInt("hdr", PlaybackPolicy.AUTO)) + 1) % 4,
                i -> p.edit().putInt("hdr", (i + 3) % 4).apply(), 0);
            rows.toggle("Match video refresh rate", "Switch the display to a rate that fits the video.",
                () -> p.getBoolean("match", true), v -> p.edit().putBoolean("match", v).apply(), true);
        }
    };

    static final SettingsPage SOUND = new SettingsPage() {
        @Override public String category() { return AUDIO; }
        @Override public String title() { return "Output"; }
        @Override public void rows(Activity a, SettingsRows rows) {
            SharedPreferences p = prefs(a);
            boolean objects = ObjectAudio.channels(p) != 0;
            rows.choice("Audio output", objects ? "Object audio is on and uses PCM. Set it to Auto to use this choice."
                    : "HDMI auto sends the original sound when the receiver accepts it.",
                new String[]{"HDMI auto", "Multichannel PCM", "Stereo"}, () -> PlaybackPolicy.audioSetting(p.getInt("audio", 0)),
                i -> p.edit().putInt("audio", i).apply(), 0).enabled(() -> ObjectAudio.channels(p) == 0).keywords("spdif passthrough bitstream");
            if (ObjectAudio.AVAILABLE)
                rows.action("Object audio", "Render object sound to more channels.", () -> ObjectAudio.label(ObjectAudio.channels(p)), null)
                    .open = screen -> ObjectAudio.show(a, p, message -> { screen.refresh(); if (!message.isEmpty()) screen.toast(message); });
            rows.choice("Dolby transport", "How Dolby bitstreams reach the receiver.", new String[]{"Android codec", "IEC 61937"},
                () -> p.getBoolean("nativeDolby", true) ? 0 : 1, i -> p.edit().putBoolean("nativeDolby", i == 0).apply(), 0);
            rows.toggle("Prefer best audio in the same language", "Choose the track with the most detail for the connected receiver.",
                () -> p.getBoolean("bestAudio", false), v -> p.edit().putBoolean("bestAudio", v).apply(), false)
                .enabled(() -> ObjectAudio.channels(p) == 0);
            rows.action("HDMI auto formats", "Formats that may be sent to the receiver unchanged.", null, () -> HdmiRoute.settings(a, p, 0));
            rows.action("Speaker test", "Play a tone on the left and right speaker.", null, () -> StereoTest.show(a));
        }
        @Override public String[] backup() {
            return new String[]{"positions/software", "positions/hdr", "positions/audio", "positions/nativeDolby", "positions/match",
                "positions/bestAudio", "positions/objectChannels", "positions/hdmi.codec.*", "positions/eq*", "audio-effects/*",
                "eq-profiles/*", "music/visualization*", "picture/picture.*", "playback/background", "playback/marquee*"};
        }
    };
}
