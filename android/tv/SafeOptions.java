// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

/**
 * Decides when changed engine options may be used. Options that have never played anything are on
 * trial: a crash or two failed starts switch them off, and the user is told. The saved text is
 * "opening failures suspended signature".
 */
final class SafeOptions {
    private boolean opening, suspended;
    private int failures;
    private String proven;

    SafeOptions(String saved) {
        String[] f = saved.split(" ", 4);
        boolean valid = f.length == 4 && f[1].matches("[0-9]{1,3}");
        opening = valid && f[0].equals("1");
        failures = valid ? Integer.parseInt(f[1]) : 0;
        suspended = valid && f[2].equals("1");
        proven = valid ? f[3] : "";
    }

    String save() { return (opening ? "1 " : "0 ") + failures + (suspended ? " 1 " : " 0 ") + proven; }

    boolean suspended() { return suspended; }

    /** Start of playback. Returns whether the options may be used. Save the state before opening. */
    boolean begin(String signature) {
        if (signature.isEmpty()) { opening = suspended = false; failures = 0; proven = ""; return true; }
        // Still marked as opening: the app went away before anything played.
        if (opening) { opening = false; fail(signature, true); }
        if (suspended) return false;
        opening = true;
        return true;
    }

    /** Playback advanced. */
    void played(String signature) {
        opening = false;
        failures = 0;
        proven = signature;
    }

    /** The user or the app ended the attempt before anything went wrong. */
    void left() { opening = false; }

    /** Playback failed without advancing. Returns true when the options were switched off now. */
    boolean failed(String signature) {
        if (!opening) return false;
        opening = false;
        return fail(signature, false);
    }

    private boolean fail(String signature, boolean crash) {
        failures++;
        // Options that worked before are rarely the cause, so allow them more.
        if (failures >= (proven.equals(signature) ? 4 : crash ? 1 : 2)) suspended = true;
        return suspended;
    }

    /** The options changed, or the user wants to try them again. */
    void retry() { suspended = opening = false; failures = 0; }
}
