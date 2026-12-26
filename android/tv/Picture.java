// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;
import android.app.AlertDialog;
import android.widget.Toast;
import io.github.solosaftis.vlccraft.core.Player;

/** Per-playback video filter controls for software-decoded pictures. */
final class Picture {
    private static final String[] NAMES = {"Brightness", "Contrast", "Hue", "Saturation", "Gamma"};
    private static final int[] LOW = {0, 0, -180, 0, 5};
    private static final int[] HIGH = {200, 200, 180, 300, 300};
    // Matches deinterlaceVideo in player.c. Automatic detects interlaced content,
    // whereas On forces processing with the default algorithm.
    private static final String[] MODES = {
        "Automatic", "Off", "On", "Blend", "Bob", "Linear", "Yadif", "Yadif 2×",
        "Discard", "Mean", "X", "Phosphor", "Inverse telecine"
    };

    private static String format(int index, int value) {
        return value + (index == 2 ? "°" : "%");
    }

    static AlertDialog show(Activity a, Player player) {
        int[] values = player.pictureValues();
        int mode = player.deinterlaceMode();
        String[] rows = new String[NAMES.length + 2];
        for (int i = 0; i < NAMES.length; ++i)
            rows[i] = NAMES[i] + "   " + format(i, values[i]);
        rows[NAMES.length] = "Deinterlace   " + MODES[mode];
        rows[NAMES.length + 1] = "Reset picture and deinterlace";
        return Panel.show(a, "Picture adjustments", rows, i -> {
            if (!player.pictureAvailable()) return;
            if (i == NAMES.length + 1) {
                report(a, player.resetPicture());
            } else if (i == NAMES.length) {
                String[] labels = MODES.clone();
                labels[mode] = "✓  " + labels[mode];
                Panel.showAt(a, "Deinterlace", labels, mode,
                        index -> report(a, player.setDeinterlace(index)));
            } else {
                int selected = (values[i] - LOW[i]) / 5;
                String[] labels = new String[(HIGH[i] - LOW[i]) / 5 + 1];
                for (int j = 0; j < labels.length; ++j) {
                    int value = LOW[i] + j * 5;
                    labels[j] = (j == selected ? "✓  " : "") + format(i, value)
                            + (value == (i == 2 ? 0 : 100) ? "   ·   Default" : "");
                }
                Panel.showAt(a, NAMES[i], labels, selected,
                        index -> report(a, player.adjustPicture(i, LOW[i] + index * 5)));
            }
        });
    }

    private static void report(Activity a, boolean accepted) {
        if (!accepted && !a.isFinishing() && !a.isDestroyed())
            Toast.makeText(a, "Picture control unavailable", Toast.LENGTH_SHORT).show();
    }
}
