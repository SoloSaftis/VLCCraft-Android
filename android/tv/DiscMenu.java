// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import io.github.solosaftis.vlccraft.core.VirtualDisc;

/** Home and Browse mounted discs share the same USB action. */
final class DiscMenu {
    static final String OPEN = "Open USB disc  ·  DVD / Blu-ray";

    static String label(VirtualDisc disc) {
        if (disc == null) return OPEN;
        return mounted(disc.movie, disc.video, disc.audio, disc.tracks, disc.label);
    }

    static String mounted(boolean movie, boolean video, boolean audio, int[][] tracks, String name) {
        String type = movie ? "Blu-ray" : video ? "DVD" : audio ? "DVD-Audio" :
            tracks.length == 0 ? "Disc" : tracks[0][2] == 1 ? "Video CD" : "Audio CD";
        // An unnamed CD already uses its type as the volume label.
        return type.equals(name) || name.trim().isEmpty() ? type : type + "  ·  " + name;
    }
}
