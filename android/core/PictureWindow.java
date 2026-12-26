// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft.core;

import android.view.Surface;

/** Tags a GPU-rendered surface as HDR10 where EGL offers no PQ colour space. */
public final class PictureWindow {
    static { System.loadLibrary("vlc"); System.loadLibrary("craft"); }
    private static native boolean tagHdr10(Surface surface, int peakNits);
    /** Call after eglCreateWindowSurface, which resets the tag. False before Android 9. */
    public static boolean hdr10(Surface surface, int peakNits) { return tagHdr10(surface, peakNits); }
}
