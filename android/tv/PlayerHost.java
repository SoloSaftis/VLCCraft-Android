// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;
import android.net.Uri;
import io.github.solosaftis.vlccraft.core.Player;
import java.util.List;

/** What buttons, the button row and remote control may ask of the TV activity. Main thread only. */
interface PlayerHost {
    Activity activity();
    /** null while nothing is open. */
    Player player();
    Library.Entry entry();
    List<Library.Entry> queue();
    int index();
    String title();
    int source();

    boolean paused();
    void pause(boolean value);
    void seek(int seconds);
    void jumpTo(long ms);
    /** Milliseconds. While paused, a jump that waits for the resume already counts. Only with a player. */
    long time();
    /** Move in the queue. Repeat all wraps around. */
    void move(int delta);
    /** Open a queue item at a time. */
    void open(int index, long ms);
    void play(List<Library.Entry> entries);
    /** Stop playback and return to Home. */
    void stop();
    void quit(boolean keep);

    void message(String text);
    boolean controlsShown();
    void showControls(boolean value);
    /** Open the playback menu entry that starts with this text. False when it is not available now. */
    boolean menu(String entry);
    /** Texts of the playback menu entries that are available now. */
    java.util.Set<String> menuEntries();
    void menu();
    void statistics();
    void settings();

    int repeat();
    void repeat(int mode);
    void shuffle();
    void clearQueue();
    /** Same items in another order. Playback continues. */
    void reorder(List<Library.Entry> queue, int index);
    float speed();
    boolean speed(float rate);
    /** Remember a delay that the engine changed itself. */
    void delayed(boolean subtitles, long ms);
    VideoFit fit();
    /** The picture is sized by Android views instead of by the engine. */
    boolean directPicture();
    void refit();
    String nextAudioOutput();
    void enqueue(Uri uri, String title);
    /** Another audio track was selected, so the route may change. */
    void nextAudioChanged();
}
