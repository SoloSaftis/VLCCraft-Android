// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft.core;

/** A scan owns only its independent read descriptor, never the active player. */
public final class TimelineScan {
    // JNI publishes immutable snapshots while decoding long files.
    private volatile int[] partial;
    public int[] partial() { return partial; }
    private volatile boolean cancelled;
    public void cancel() { cancelled = true; }
    public boolean cancelled() { return cancelled; }

    private static native byte[] selected(long handle, boolean subtitles);
    // Ordinal byte, native-order programme and stable ES IDs, then optional UTF-8 slave URI.
    public static final int HEADER = 1 + 2 * Integer.BYTES;
    public static byte[] source(Player p, boolean subtitles) {
        synchronized (p) {
            long handle = p.engine();
            return handle == 0 ? null : selected(handle, subtitles);
        }
    }

    /** PCM peaks (0..32768, -1 for unread bins) or subtitle time pairs in milliseconds. */
    public native int[] read(int fd, boolean subtitles, int ordinal, int program, int streamId, long duration);
}
