// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;

/** The desktop's most used engine settings, next to the TV player's own ones. */
final class EnginePages {
    private abstract static class Page implements SettingsPage {
        private final String category, title;
        Page(String category, String title) { this.category = category; this.title = title; }
        @Override public String category() { return category; }
        @Override public String title() { return title; }
        @Override public void rows(Activity a, SettingsRows rows) {
            if (EngineOptions.all().isEmpty()) rows.note("Reading the player's options…"); else fill(a, rows);
        }
        abstract void fill(Activity a, SettingsRows rows);
    }

    static final SettingsPage SOUND = new Page(SettingsPage.AUDIO, "Sound") {
        @Override void fill(Activity a, SettingsRows rows) {
            rows.note("Processing applies to PCM. A receiver that gets the original bitstream does its own.");
            EngineRows.number(a, rows, "gain", "Gain", "Linear gain. 1 leaves the sound unchanged.", 0, 8, .1, 1, "×");
            EngineRows.add(a, rows, "audio-replay-gain-mode", "Replay gain", "Even out loudness with the values stored in music files.");
            EngineRows.number(a, rows, "audio-replay-gain-preamp", "Replay gain preamp", null, -20, 20, .5, 1, " dB");
            EngineRows.number(a, rows, "audio-replay-gain-default", "Gain for files without a value", null, -20, 20, .5, 1, " dB");
            EngineRows.add(a, rows, "audio-replay-gain-peak-protection", "Replay gain peak protection", null);
            EngineRows.number(a, rows, "audio-desync", "Audio delay for every file", "For a TV or receiver that is always early or late.", -2000, 2000, 10, 0, " ms");
            EngineRows.add(a, rows, "audio-time-stretch", "Keep pitch at other speeds", null);
            EngineRows.add(a, rows, "stereo-mode", "Stereo mode", null);
            EngineRows.add(a, rows, "mix-mode", "Channel mix", null);
            EngineRows.add(a, rows, "force-dolby-surround", "Dolby Surround detection", null);
            EngineRows.add(a, rows, "audio-spatial", "Spatial audio", null);
            EngineRows.add(a, rows, "audio-spatial-mode", "Spatial audio for", null);
            EngineRows.add(a, rows, "headphone-dolby", "Headphone effect without Dolby decoding", null);
            EngineRows.add(a, rows, "audio-resampler", "Resampler", null);
            EngineRows.add(a, rows, "soxr-resampler-quality", "Resampling quality", null);
        }
    };

    static final SettingsPage NETWORK = new Page(SettingsPage.NETWORK, "Streams") {
        @Override void fill(Activity a, SettingsRows rows) {
            EngineRows.add(a, rows, "network-caching", "Network buffer", "Milliseconds read ahead. Raise it when a stream stutters.");
            EngineRows.add(a, rows, "live-caching", "Live buffer", null);
            EngineRows.add(a, rows, "adaptive-logic", "Adaptive quality", "How HLS and DASH streams choose a quality.");
            EngineRows.number(a, rows, "adaptive-maxheight", "Highest adaptive picture height", "0 means no limit.", 0, 4320, 120, 0, "");
            EngineRows.number(a, rows, "adaptive-bw", "Fixed adaptive bandwidth", "KiB/s for the fixed bandwidth choice.", 0, 20000, 50, 0, " KiB/s");
            EngineRows.add(a, rows, "preferred-resolution", "Preferred resolution", null);
            EngineRows.number(a, rows, "ipv4-timeout", "Connection timeout", null, 500, 60000, 500, 0, " ms");
            EngineRows.add(a, rows, "http-reconnect", "Reconnect by itself", null);
            EngineRows.add(a, rows, "rtsp-tcp", "RTSP over TCP", null);
            EngineRows.add(a, rows, "http-proxy", "HTTP proxy", null);
            EngineRows.add(a, rows, "http-proxy-pwd", "HTTP proxy password", null);
            EngineRows.add(a, rows, "http-user-agent", null, null);
            EngineRows.add(a, rows, "http-referrer", null, null);
        }
    };

    static final SettingsPage SPEED = new Page(SettingsPage.PERFORMANCE, "Decoding and buffers") {
        @Override void fill(Activity a, SettingsRows rows) {
            EngineRows.number(a, rows, "avcodec-threads", "Software decoder threads", "0 chooses by itself.", 0, 16, 1, 0, "");
            EngineRows.add(a, rows, "avcodec-hurry-up", "Hurry up", null);
            EngineRows.add(a, rows, "avcodec-skiploopfilter", "Skip the H.264 loop filter", "Faster software decoding with a softer picture.");
            EngineRows.add(a, rows, "avcodec-skip-frame", "Skip frames", null);
            EngineRows.add(a, rows, "mediacodec", "Hardware decoding", "Turn off only to work around a broken decoder.");
            EngineRows.add(a, rows, "mediacodec-dr", "Direct rendering", null);
            EngineRows.add(a, rows, "drop-late-frames", "Drop late frames", null);
            EngineRows.add(a, rows, "file-caching", "File buffer", "Milliseconds read ahead from storage.");
            EngineRows.add(a, rows, "disc-caching", "Disc buffer", null);
            EngineRows.add(a, rows, "low-delay", "Low delay", null);
            EngineRows.number(a, rows, "clock-jitter", "Clock jitter", null, 0, 10000, 100, 0, " ms");
        }
    };

    static final SettingsPage RECORDING = new Page(SettingsPage.RECORDING, "") {
        @Override void fill(Activity a, SettingsRows rows) {
            rows.note("Recordings are saved in VLCCraft's Recordings folder. Start one with a button from Controls or the button row.");
            EngineRows.add(a, rows, "input-record-native", "Record the original stream", null);
            EngineRows.add(a, rows, "sout-record-dst-prefix", "File name prefix", null);
            EngineRows.add(a, rows, "input-timeshift-granularity", "Timeshift file size", null);
        }
    };
}
