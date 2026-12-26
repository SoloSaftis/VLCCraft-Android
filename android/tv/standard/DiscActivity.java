// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

/** The standard variant always uses the built-in player. */
public final class DiscActivity extends android.app.Activity {
    public static boolean available() { return false; }
}
