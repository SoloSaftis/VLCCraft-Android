// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Behaviour of the TV player that the VLC engine does not own. Every default keeps what the player
 * did before the settings screen existed.
 */
final class AppSettings {
    static final String FILE = "app";
    static final int RESUME_NEVER = 0, RESUME_ASK = 1, RESUME_ALWAYS = 2;
    static final int AFTER_HOME = 0, AFTER_CLOSE = 1;
    private final Context context;
    private final SharedPreferences prefs;

    private AppSettings(Context c) { context = c; prefs = c.getSharedPreferences(FILE, Context.MODE_PRIVATE); }
    static AppSettings of(Context c) { return new AppSettings(c); }

    void set(String key, int value) { prefs.edit().putInt(key, value).apply(); }
    void set(String key, boolean value) {
        prefs.edit().putBoolean(key, value).apply();
        if (key.equals("history") && !value) WatchNext.clear(context);
    }
    void set(String key, float value) { prefs.edit().putFloat(key, value).apply(); }
    void set(String key, String value) { prefs.edit().putString(key, value).apply(); }
    String get(String key) { return prefs.getString(key, ""); }

    int resume() { return prefs.getInt("resume", RESUME_ALWAYS); }
    boolean history() { return prefs.getBoolean("history", true); }
    /** Queue repeat for a new session: 0 off, 1 all, 2 one. */
    int repeat() { return prefs.getInt("repeat", 0); }
    boolean shuffle() { return prefs.getBoolean("shuffle", false); }
    boolean nextVideo() { return prefs.getBoolean("next_video", false); }
    boolean stopAfterEach() { return prefs.getBoolean("stop_each", false); }
    boolean pauseEach() { return prefs.getBoolean("pause_each", false); }
    int afterPlayback() { return prefs.getInt("after", AFTER_HOME); }
    float speed() { return prefs.getFloat("speed", 1); }
    /** Seconds for the four jump sizes, from extra short to long. */
    int jump(int size) { return prefs.getInt("jump" + size, new int[]{3, 10, 60, 300}[size]); }
    int hideSeconds() { return prefs.getInt("hide", 0); }
    long hideMs() { return hideSeconds() == 0 ? 3500 : hideSeconds() * 1000L; }
    boolean seekPreview() { return prefs.getBoolean("seek_preview", true); }
    boolean waveform() { return prefs.getBoolean("waveform", false); }
    boolean subtitleTimes() { return prefs.getBoolean("subtitle_times", false); }
    boolean dvdFilm() { return prefs.getBoolean("dvd_film", false); }
    boolean remaining() { return prefs.getBoolean("remaining", false); }
    boolean messages() { return prefs.getBoolean("messages", true); }
    boolean startStats() { return prefs.getBoolean("stats", false); }
    boolean keyHints() { return prefs.getBoolean("hints", true); }
    /** The row of buttons under the timeline. */
    boolean buttonBar() { return prefs.getBoolean("button_bar", false); }
    int logLevel() { return Math.max(0, Math.min(2, prefs.getInt("log_level", 1))); }
    boolean logFile() { return prefs.getBoolean("log_file", false); }
    boolean logHtml() { return prefs.getBoolean("log_html", false); }
    boolean welcomed() { return prefs.getBoolean("welcomed", false); }
}
