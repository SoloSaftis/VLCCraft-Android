// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import java.util.*;
import java.util.function.*;

/** A few questions for a new installation. Back revisits the previous step. */
final class Onboarding {
    private static final class Step {
        final String title;
        final String[] labels;
        final IntSupplier current;
        final IntConsumer choose;
        Step(String title, String[] labels, IntSupplier current, IntConsumer choose) {
            this.title = title; this.labels = labels; this.current = current; this.choose = choose;
        }
    }

    /** Only for an installation that has saved nothing yet, and only once. */
    static boolean needed(Activity a) {
        AppSettings s = AppSettings.of(a);
        if (s.welcomed()) return false;
        s.set("welcomed", true);
        for (String file : new String[]{"positions", "library", "track_languages", "music", "audio-effects", "eq-profiles",
                "public_streams", "music_playlists", "video_playlists", "receiver", "engine"})
            if (!a.getSharedPreferences(file, Context.MODE_PRIVATE).getAll().isEmpty()) return false;
        return true;
    }

    static void show(Activity a, Runnable done) {
        Panel.show(a, "Welcome to VLCCraft", new String[]{"Set up in five steps", "Use the standard settings"}, i -> {
            if (i == 0) EngineOptions.load(() -> { if (!a.isDestroyed()) step(a, steps(a), 0, done); });
            else done.run();
        });
    }

    private static List<Step> steps(Activity a) {
        AppSettings s = AppSettings.of(a);
        SharedPreferences p = a.getSharedPreferences("positions", Context.MODE_PRIVATE);
        List<Step> steps = new ArrayList<>();
        steps.add(new Step("1 of 5  ·  Where does the sound go?", new String[]{"Receiver or soundbar over HDMI", "TV speakers or headphones, multichannel", "Stereo speakers"},
            () -> PlaybackPolicy.audioSetting(p.getInt("audio", 0)), i -> p.edit().putInt("audio", i).apply()));
        int[] sizes = {80, 100, 130, 160};
        EngineOption size = EngineOptions.all().get("sub-text-scale");
        if (size != null) steps.add(new Step("2 of 5  ·  Subtitle size", new String[]{"Small", "Normal", "Large", "Very large"}, () -> {
            for (int i = 0; i < sizes.length; i++) if (size.same(EngineOptions.get(a, size), Integer.toString(sizes[i]))) return i;
            return 1;
        }, i -> EngineOptions.set(a, size, Integer.toString(sizes[i]))));
        steps.add(new Step("3 of 5  ·  When you open an unfinished video", new String[]{"Start at the beginning", "Ask", "Continue where you left off"},
            s::resume, i -> s.set("resume", i)));
        steps.add(new Step("4 of 5  ·  Player controls", new String[]{"Timeline only. Down opens the menu", "Timeline with a row of buttons"},
            () -> s.buttonBar() ? 1 : 0, i -> s.set("button_bar", i == 1)));
        steps.add(new Step("5 of 5  ·  Remember played files", new String[]{"Yes, show them in Recently played", "No"},
            () -> s.history() ? 0 : 1, i -> s.set("history", i == 0)));
        return steps;
    }

    private static void step(Activity a, List<Step> steps, int n, Runnable done) {
        Runnable back = () -> {
            if (n == 0) show(a, done);
            else step(a, steps, n - 1, done);
        };
        if (n == steps.size()) {
            Panel.show(a, "Ready", new String[]{"Close", "Choose audio and subtitle languages"}, i -> {
                if (i == 1) TrackPreferences.show(a, 0, () -> step(a, steps, n, done), done);
                else done.run();
            }).setOnCancelListener(d -> back.run());
            return;
        }
        Step s = steps.get(n);
        String[] labels = s.labels.clone();
        int now = s.current.getAsInt();
        labels[now] = "✓  " + labels[now];
        Panel.showAt(a, s.title, labels, now, i -> { s.choose.accept(i); step(a, steps, n + 1, done); })
            .setOnCancelListener(d -> back.run());
    }
}
