// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import java.util.function.Consumer;

/** A requested decoder layout. Only the receiver can report the resulting HDMI signal. */
final class ObjectAudio {
    private static final String KEY = "objectChannels";
    private static final int[] CHANNELS = {0, 2, 6, 8};
    private static final String[] MODES = {"Auto", "Render stereo", "Render 5.1", "Render 7.1"};
    static final boolean AVAILABLE = load();

    private static boolean load() {
        try {
            System.loadLibrary("craftobjects");
            return true;
        } catch (UnsatisfiedLinkError | SecurityException unavailable) {
            return false;
        }
    }

    private static int index(int channels) {
        for (int i = 1; i < CHANNELS.length; i++)
            if (channels == CHANNELS[i]) return i;
        return 0;
    }

    static void reset(SharedPreferences.Editor edit) { edit.remove(KEY); }

    static int channels(SharedPreferences prefs) {
        return AVAILABLE ? CHANNELS[index(prefs.getInt(KEY, 0))] : 0;
    }

    static String label(int channels) {
        return MODES[index(channels)];
    }

    static AlertDialog show(Activity a, SharedPreferences prefs, Consumer<String> changed) {
        int selected = index(channels(prefs));
        String[] choices = MODES.clone();
        choices[0] += "   ·   Follow audio output";
        for (int i = 1; i < choices.length; ++i) choices[i] += "   ·   PCM";
        choices[selected] = "✓  " + choices[selected];
        return Panel.showAt(a,"Object audio for VLC video",choices,selected,i -> {
            prefs.edit().putInt(KEY,CHANNELS[i]).apply();
            changed.accept(i == 0
                    ? "Auto follows Audio output. With bitstream playback the receiver decodes the audio."
                    : "VLC mixes supported objects into PCM. Android may downmix. Select your audio track manually.");
        });
    }
}
