// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

/** The engine holds EOF until a seek. Ignore stale paused polls after a resume. */
final class EndPause {
    private boolean enabled, held;
    private int settling;

    void open(boolean enabled) {
        this.enabled = enabled;
        settling = 0;
        held = false;
    }

    boolean held() { return held; }

    boolean observe(int state, boolean paused) {
        if (state == 2) settling = 0;
        if (!enabled || state != 3 || paused || held) return false;
        // A very short item can finish again between two 300 ms polls.
        if (settling > 0) { --settling; return false; }
        held = true;
        return true;
    }

    /** Return the position to reopen at, or -1 for an ordinary resume. */
    long resume(long target, boolean seekable) {
        settling = 2;
        if (!held) return -1;
        held = false;
        return seekable ? Math.max(0, target) : 0;
    }
}
