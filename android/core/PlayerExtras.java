// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft.core;

import java.nio.charset.StandardCharsets;

/** VLC player features beyond the basic transport. All are no-ops for the platform Dolby Vision player. */
public final class PlayerExtras {
    private PlayerExtras() {}

    private static native int[] shape(long handle);
    private static native long[] chapterTimes(long handle);
    private static native void previousFrame(long handle);
    private static native void marquee(long handle, byte[] text, int[] options);
    private static native void logo(long handle, byte[] file, int[] options);
    private static native boolean subtitlePair(long handle, int first, int second);
    private static native void textScale(long handle, float scale);
    private static native byte[][] videoTracks(long handle);
    private static native void chooseVideo(long handle, int index);
    private static native void look(long handle, float yaw, float pitch, float field);

    private static byte[] text(String s) { return s == null ? null : (s + "\0").getBytes(StandardCharsets.UTF_8); }

    /** Width, height, sample aspect pair, frame rate pair, orientation. Null until the track is known. */
    public static int[] shape(Player p) { synchronized (p) { long h = p.engine(); return h == 0 ? null : shape(h); } }

    /** Chapter starts of the current title in milliseconds. */
    public static long[] chapterTimes(Player p) { synchronized (p) { long h = p.engine(); return h == 0 ? new long[0] : chapterTimes(h); } }

    public static void previousFrame(Player p) { synchronized (p) { long h = p.engine(); if (h != 0) previousFrame(h); } }

    /** Options: position, x, y, size in pixels, RGB colour, opacity 0-255, timeout ms. A null text hides it. */
    public static void marquee(Player p, String text, int... options) {
        synchronized (p) { long h = p.engine(); if (h != 0) marquee(h, text(text), options); }
    }
    /** Options: position, x, y, opacity 0-255, delay ms, repeat. A null file hides it. */
    public static void logo(Player p, String file, int... options) {
        synchronized (p) { long h = p.engine(); if (h != 0) logo(h, text(file), options); }
    }
    /** Indexes from the most recent Player.tracks(true) list. */
    public static boolean subtitlePair(Player p, int first, int second) {
        synchronized (p) { long h = p.engine(); return h != 0 && subtitlePair(h, first, second); }
    }
    public static void textScale(Player p, float scale) { synchronized (p) { long h = p.engine(); if (h != 0) textScale(h, scale); } }
    public static String[] videoTracks(Player p) {
        synchronized (p) {
            long h = p.engine();
            byte[][] rows = h == 0 ? null : videoTracks(h);
            String[] names = new String[rows == null ? 0 : rows.length];
            for (int i = 0; i < names.length; i++) names[i] = new String(rows[i], StandardCharsets.UTF_8).replaceAll("[\\r\\n]", " ");
            return names;
        }
    }
    public static void chooseVideo(Player p, int index) { synchronized (p) { long h = p.engine(); if (h != 0) chooseVideo(h, index); } }
    /** Turns a 360° picture drawn by VLC's own OpenGL output. Degrees, relative. */
    public static void look(Player p, float yaw, float pitch, float field) { synchronized (p) { long h = p.engine(); if (h != 0) look(h, yaw, pitch, field); } }
}
