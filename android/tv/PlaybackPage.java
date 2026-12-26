// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;

/** Playback behaviour that belongs to the TV player instead of the VLC engine. */
final class PlaybackPage implements SettingsPage {
    @Override public String category() { return PLAYBACK; }
    @Override public String title() { return "Play queue"; }

    static final float[] SPEEDS = {.25f, .5f, .75f, 1, 1.25f, 1.5f, 1.75f, 2, 3, 4};

    @Override public void rows(Activity a, SettingsRows rows) {
        AppSettings s = AppSettings.of(a);
        rows.choice("Continue where you left off", "What happens when you open a video that you stopped before the end.",
            new String[]{"Never", "Ask", "Always"}, s::resume, v -> s.set("resume", v), 2)
            .keywords("resume restore position qt-continue");
        rows.choice("Repeat", "How a new queue starts. You can change it for the current queue in the playback menu.",
            new String[]{"Off", "Whole queue", "One item"}, s::repeat, v -> s.set("repeat", v), 0).keywords("loop");
        rows.toggle("Shuffle", "Play the rest of a new queue in random order.", s::shuffle, v -> s.set("shuffle", v), false)
            .keywords("random");
        rows.toggle("Play the next video by itself", "Continue with the next video of the queue. Music always continues.",
            s::nextVideo, v -> s.set("next_video", v), false).keywords("autoplay continue");
        rows.toggle("Pause at the end of each item", "Hold the last frame before any queue action. Play replays the item or starts at your chosen time. Next skips ahead.",
            s::pauseEach, v -> s.set("pause_each", v), false).keywords("play-and-pause");
        rows.toggle("Stop after each item", "Return to Home at the end of every video or song.",
            s::stopAfterEach, v -> s.set("stop_each", v), false).keywords("play and stop play-and-stop");
        rows.choice("After the last item", "What to do when the queue has finished.",
            new String[]{"Return to Home", "Close VLCCraft"}, s::afterPlayback, v -> s.set("after", v), 0)
            .keywords("play and exit quit play-and-exit");
        rows.toggle("DVD film mode", "On the next DVD open, deinterlace interlaced pictures at the source frame rate using single-rate Yadif.",
            s::dvdFilm, v -> s.set("dvd_film", v), false).keywords("fps cadence");
        String[] labels = new String[SPEEDS.length];
        
        for (int i = 0; i < labels.length; i++) labels[i] = (SPEEDS[i] + "×").replace(".0×", "×");
        rows.choice("Starting speed", "The speed of every new file. Speeds other than 1× use PCM sound.", labels, () -> {
            for (int i = 0; i < SPEEDS.length; i++) if (SPEEDS[i] == s.speed()) return i;
            return -1;
        }, i -> s.set("speed", SPEEDS[i]), 3).keywords("rate");
    }

    @Override public String[] backup() { return new String[]{"app/*"}; }
}
