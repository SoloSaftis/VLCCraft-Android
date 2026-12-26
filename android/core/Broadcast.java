// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft.core;

/** Call on the playback worker. Never retain a native handle across calls. */
public final class Broadcast {
    public static final int GUIDE = 1, TEXT = 2, ENABLED = 4, TRANSPARENT = 8;
    public static final int OFF = 0, ON = 1, TOGGLE = 2, INDEX = 3, RED = 4,
            GREEN = 5, YELLOW = 6, BLUE = 7;

    private static native int inspect(long handle);
    private static native long begin(long handle);
    private static native byte[] read(long snapshot);
    private static native boolean select(long handle, int id);
    private static native boolean command(long handle, int key);

    public static int status(Player p) {
        synchronized (p) { return inspect(p.engine()); }
    }
    public static byte[] schedule(Player p) {
        // Keep the player monitor free while copying potentially large tables.
        long snapshot;
        synchronized (p) { snapshot = begin(p.engine()); }
        return read(snapshot);
    }
    public static boolean tune(Player p, int id) {
        synchronized (p) { return select(p.engine(), id); }
    }
    public static boolean teletext(Player p, int key) {
        synchronized (p) { return command(p.engine(), key); }
    }
}
