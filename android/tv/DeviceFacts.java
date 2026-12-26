// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** What one device can do right now. Plain data, so decisions and the cache format can be tested on a PC. */
final class DeviceFacts {
    /** One platform video decoder for one format. */
    static final class Decoder {
        String name = "", mime = "";
        boolean hardware, secure, tunneled, adaptive;
        int maxWidth, maxHeight;
        /** Highest advertised frame rate at 1080p and 2160p, 0 when the size is unsupported. */
        int rate1080, rate2160;
        /** Guaranteed rates from Android 10 performance points, 0 when none are published. */
        int point1080, point2160;
        int megabits;
        /** Profile and highest level pairs. */
        int[] levels = new int[0];

        /** Highest level for a profile, or -1 when the profile is absent. */
        int level(int profile) {
            for (int i = 0; i + 1 < levels.length; i += 2) if (levels[i] == profile) return levels[i + 1];
            return -1;
        }
        /** Whether the picture size fits in either orientation. */
        boolean holds(int w, int h) {
            return maxWidth <= 0 || w <= 0 || Math.max(w, h) <= Math.max(maxWidth, maxHeight) && Math.min(w, h) <= Math.max(maxHeight, 1088);
        }
        int rate(int w, int h) { return Math.max(w, h) > 1920 || Math.min(w, h) > 1088 ? rate2160 : rate1080; }

        String write() {
            StringBuilder b = new StringBuilder();
            b.append(name).append('|').append(mime).append('|').append((hardware ? 1 : 0) | (secure ? 2 : 0) | (tunneled ? 4 : 0) | (adaptive ? 8 : 0));
            for (int v : new int[]{maxWidth, maxHeight, rate1080, rate2160, point1080, point2160, megabits}) b.append('|').append(v);
            for (int v : levels) b.append('|').append(v);
            return b.toString();
        }
        /** Null for anything damaged. */
        static Decoder read(String line) {
            String[] p = line.split("\\|", -1);
            if (p.length < 10 || p.length % 2 != 0) return null;
            try {
                Decoder d = new Decoder();
                d.name = p[0]; d.mime = p[1];
                int flags = Integer.parseInt(p[2]);
                d.hardware = (flags & 1) != 0; d.secure = (flags & 2) != 0; d.tunneled = (flags & 4) != 0; d.adaptive = (flags & 8) != 0;
                d.maxWidth = Integer.parseInt(p[3]); d.maxHeight = Integer.parseInt(p[4]);
                d.rate1080 = Integer.parseInt(p[5]); d.rate2160 = Integer.parseInt(p[6]);
                d.point1080 = Integer.parseInt(p[7]); d.point2160 = Integer.parseInt(p[8]);
                d.megabits = Integer.parseInt(p[9]);
                d.levels = new int[p.length - 10];
                for (int i = 0; i < d.levels.length; i++) d.levels[i] = Integer.parseInt(p[i + 10]);
                return d;
            } catch (NumberFormatException damaged) { return null; }
        }
    }

    /** One HDMI or panel mode. HDR types are Android's Display.HdrCapabilities constants. */
    static final class Mode {
        final int id, width, height;
        final float hz;
        /** Null when Android cannot report HDR per mode. */
        final int[] hdr;
        final boolean current;
        Mode(int id, int width, int height, float hz, int[] hdr, boolean current) {
            this.id = id; this.width = width; this.height = height; this.hz = hz; this.hdr = hdr; this.current = current;
        }
    }

    static final int DOLBY = 1, HDR10 = 2, HLG = 3, HDR10_PLUS = 4;
    static final int UNKNOWN = -1, NO = 0, YES = 1;

    List<Decoder> decoders = new ArrayList<>();
    List<Mode> modes = new ArrayList<>();
    /** HDR types of the display as a whole. */
    int[] hdr = new int[0];
    /** Audio encodings as bits, see HdmiRoute.CODES. Advertised comes from the sink's EDID. */
    long advertised, exposed, confirmed;
    /** Formats Android offers by name, without the generic IEC 61937 carrier. */
    long natively;
    /** False when Android cannot answer for the route in use, so exposed must not narrow anything. */
    boolean exposedKnown;
    String sink = "";
    int channels;
    boolean hdrBlack, dtsLock, hdBitstream;

    /**
     * CTA-861 short audio descriptor to an Android encoding bit, or 0. Three bytes from the EDID:
     * the format code is in bits 3 to 6 of the first.
     */
    static long edid(byte[] descriptor) {
        if (descriptor == null || descriptor.length < 1) return 0;
        switch (descriptor[0] >> 3 & 15) {
            case 2: return 1L << 5;
            case 7: return 1L << 7;
            case 10: return 1L << 6;
            case 11: return 1L << 8;
            case 12: return 1L << 14;
            default: return 0;
        }
    }
    static int edidChannels(byte[] descriptor) { return descriptor == null || descriptor.length < 1 ? 0 : (descriptor[0] & 7) + 1; }

    static String write(List<Decoder> list) {
        StringBuilder b = new StringBuilder();
        for (Decoder d : list) b.append(d.write()).append('\n');
        return b.toString();
    }
    /** Null when any line is damaged, so the caller probes again. */
    static List<Decoder> read(String text) {
        List<Decoder> list = new ArrayList<>();
        if (text == null || text.isEmpty()) return null;
        for (String line : text.split("\n")) {
            Decoder d = Decoder.read(line);
            if (d == null) return null;
            list.add(d);
        }
        return list;
    }

    static boolean has(int[] types, int type) {
        if (types != null) for (int t : types) if (t == type) return true;
        return false;
    }

    /** "3840×2160   23.976 24 25 …" with HDR types where Android reports them per mode. */
    List<String> modeRows() {
        List<String> rows = new ArrayList<>();
        List<String> seen = new ArrayList<>();
        for (Mode m : modes) {
            String size = m.width + "×" + m.height;
            if (seen.contains(size)) continue;
            seen.add(size);
            StringBuilder rates = new StringBuilder();
            int[] types = null;
            boolean mixed = false;
            for (Mode n : modes) if (n.width == m.width && n.height == m.height) {
                rates.append(rates.length() == 0 ? "" : "  ").append(String.format(Locale.ROOT, "%.3f", n.hz)).append(n.current ? " (now)" : "");
                mixed |= types != null && n.hdr != null && !java.util.Arrays.equals(types, n.hdr);
                types = n.hdr;
            }
            rows.add("Mode  ·  " + size + "  ·  " + rates + " Hz" + (types == null ? "" : mixed ? "  ·  HDR differs by rate" : "  ·  " + names(types)));
        }
        return rows;
    }

    static String names(int[] types) {
        StringBuilder b = new StringBuilder();
        if (has(types, DOLBY)) b.append(" Dolby Vision");
        if (has(types, HDR10)) b.append(" HDR10");
        if (has(types, HDR10_PLUS)) b.append(" HDR10+");
        if (has(types, HLG)) b.append(" HLG");
        return b.length() == 0 ? "SDR" : b.substring(1);
    }
}
