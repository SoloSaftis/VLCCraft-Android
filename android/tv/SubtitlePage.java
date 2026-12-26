// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;

/** Appearance of text subtitles, with the desktop's options. */
final class SubtitlePage implements SettingsPage {
    @Override public String category() { return SUBTITLES; }
    @Override public String title() { return "Appearance"; }

    @Override public void rows(Activity a, SettingsRows rows) {
        if (EngineOptions.all().isEmpty()) { rows.note("Reading the player's options…"); return; }
        EngineRows.add(a, rows, "sub-text-use-embedded-style", "Style from the subtitle file",
            "Some files set their own font, colour and position. Turn this off to use the settings below for all text subtitles.");
        EngineRows.add(a, rows, "freetype-font", "Font", "Fonts that Android provides.");
        EngineRows.add(a, rows, "sub-text-size-mode", "Size is", "Relative follows the picture height. Pixels keeps one size.");
        EngineRows.number(a, rows, "sub-text-scale", "Size", "Size relative to normal.", 25, 500, 5, 0, "%");
        EngineRows.number(a, rows, "sub-text-size-pixels", "Size in pixels", "Used when Size is set to Pixels.", 8, 200, 1, 0, " px");
        EngineRows.add(a, rows, "freetype-bold", "Bold", null);
        EngineRows.add(a, rows, "freetype-color", "Text colour", "");
        EngineRows.opacity(a, rows, "freetype-opacity", "Text opacity");
        EngineRows.add(a, rows, "freetype-outline-thickness", "Outline", "");
        EngineRows.add(a, rows, "freetype-outline-color", "Outline colour", "");
        EngineRows.opacity(a, rows, "freetype-outline-opacity", "Outline opacity");
        EngineRows.add(a, rows, "freetype-background-mode", "Background", "Automatic draws a box when the subtitle file asks for one.");
        EngineRows.add(a, rows, "freetype-background-color", "Background colour", "");
        EngineRows.opacity(a, rows, "freetype-background-opacity", "Background opacity");
        EngineRows.opacity(a, rows, "freetype-shadow-opacity", "Shadow opacity");
        EngineRows.add(a, rows, "freetype-shadow-color", "Shadow colour", "");
        EngineRows.add(a, rows, "freetype-shadow-distance", "Shadow distance", null);
        EngineRows.number(a, rows, "freetype-shadow-angle", "Shadow angle", null, -180, 180, 5, 0, "°");

        rows.heading("Position");
        EngineRows.number(a, rows, "sub-margin", "Move up", "Pixels above the normal position. Negative values move subtitles down.", -300, 700, 5, 0, " px");
        EngineRows.add(a, rows, "sub-text-vertical-position", "Vertical position", null);
        EngineRows.add(a, rows, "subsdec-align", "Justification", null);
        EngineRows.add(a, rows, "spu-fill", "Drawing area", "Use the black bars or stay inside the picture.");
        EngineRows.add(a, rows, "secondary-sub-alignment", "Second subtitle position", null);
        EngineRows.number(a, rows, "secondary-sub-margin", "Move second subtitle up", null, -300, 1000, 5, 0, " px");

        rows.heading("Text and files");
        EngineRows.add(a, rows, "subsdec-encoding", "Text encoding", "For subtitle files that show wrong characters.");
        EngineRows.add(a, rows, "subsdec-autodetect-utf8", "Detect UTF-8", null);
        EngineRows.add(a, rows, "freetype-text-direction", "Text direction", null);
        EngineRows.add(a, rows, "sub-autodetect-file", "Load subtitle files by themselves", "Finds a subtitle file next to a video in a folder that VLCCraft can read.");
        EngineRows.add(a, rows, "sub-autodetect-path", "Subtitle folders", null);
        EngineRows.add(a, rows, "captions", "Closed captions", null);
        rows.heading("Timing");
        EngineRows.number(a, rows, "sub-delay", "Subtitle delay", "Tenths of a second, for every file. The playback menu changes only the current file.", -600, 600, 1, 0, " × 0.1 s");
        EngineRows.number(a, rows, "sub-fps", "Subtitle speed", "Frame rate of the subtitle file. 0 is automatic.", 0, 60, .5, 1, " fps");
        EngineRows.add(a, rows, "subsdelay-mode", "Longer subtitles", null);
        EngineRows.add(a, rows, "subsdelay-factor", "Duration factor", null);
    }
}
