// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import java.util.ArrayList;
import java.util.List;

/**
 * Proven firmware faults that Android's own capability answers do not reveal. Everything else is
 * detected at run time. Add a row only with an observed failure, and say where it was observed.
 */
enum Faults {
    DTS_LOCK("DTS bitstream", "The receiver lost its lock with both native DTS and IEC 61937 DTS, so DTS is decoded to PCM.", true),
    HD_BITSTREAM("DTS-HD and TrueHD bitstream", "An eight-channel IEC 61937 request left the HDMI port as two channels and the receiver lost its lock.", false),
    MAT_CRASH("Dolby MAT output", "A direct MAT track crashed and restarted Android's audio service, although Android reports support.", false),
    HDR_BLACK("Direct HDR", "One PQ film was black through a receiver at 4K and 1080p while Android reported correct HDR metadata.", true);

    final String label, evidence;
    /** A saved user choice may switch the affected path on again. */
    final boolean optional;
    Faults(String label, String evidence, boolean optional) { this.label = label; this.evidence = evidence; this.optional = optional; }

    /** Build on which these were observed. Later builds keep the rules until someone retests them. */
    static final String STREAMER_BUILD = "UTTK.260317.003";

    static boolean streamer(String device, String model) {
        return "kirkwood".equals(device) || "Google TV Streamer".equals(model);
    }

    boolean on(String device, String model) {
        switch (this) {
            case DTS_LOCK: case HD_BITSTREAM: case MAT_CRASH: case HDR_BLACK: return streamer(device, model);
            default: return false;
        }
    }

    static List<String> rows(String device, String model, String build) {
        List<String> rows = new ArrayList<>();
        for (Faults f : values()) if (f.on(device, model))
            rows.add("Known fault  ·  " + f.label + "  ·  " + f.evidence
                + (STREAMER_BUILD.equals(build) ? "" : " Observed on build " + STREAMER_BUILD + ", not retested on this one."));
        return rows;
    }
}
