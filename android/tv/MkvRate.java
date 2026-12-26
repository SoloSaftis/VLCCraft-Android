// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import java.io.IOException;

/** Exact video frame rate from a Matroska or WebM header, which Android's extractor leaves out. */
final class MkvRate {
    interface Reader { /** Bytes read at a position, or a value below 1 at the end. */ int read(long at, byte[] into, int length) throws IOException; }

    private static final long SEGMENT = 0x18538067L, TRACKS = 0x1654AE6BL, CLUSTER = 0x1F43B675L;
    private final Reader in;
    private final byte[] head = new byte[12];
    private long id, size, body;

    private MkvRate(Reader in) { this.in = in; }

    /** Frames per second, or 0 when the file does not say. */
    static float read(Reader in) {
        try { return new MkvRate(in).find(); } catch (IOException | RuntimeException damaged) { return 0; }
    }

    /** Reads one element header. */
    private boolean element(long at) throws IOException {
        int n = in.read(at, head, 12);
        if (n < 2) return false;
        int a = Integer.numberOfLeadingZeros(head[0] & 255) - 24 + 1;
        if (a > 4 || n < a + 1) return false;
        id = 0;
        for (int i = 0; i < a; i++) id = id << 8 | head[i] & 255;
        int first = head[a] & 255, b = Integer.numberOfLeadingZeros(first) - 24 + 1;
        if (b > 8 || n < a + b) return false;
        size = first & (1 << 8 - b) - 1;
        boolean unknown = size == (1 << 8 - b) - 1;
        for (int i = 1; i < b; i++) { size = size << 8 | head[a + i] & 255; unknown &= (head[a + i] & 255) == 255; }
        if (unknown) size = Long.MAX_VALUE / 4;
        body = at + a + b;
        return size >= 0;
    }

    private long number(long at, long length) throws IOException {
        if (length < 1 || length > 8) return 0;
        byte[] b = new byte[(int)length];
        if (in.read(at, b, b.length) < b.length) return 0;
        long v = 0;
        for (byte x : b) v = v << 8 | x & 255;
        return v;
    }

    private float find() throws IOException {
        if (!element(0) || id != 0x1A45DFA3L) return 0;
        if (!element(body + size) || id != SEGMENT) return 0;
        long at = body;
        // Tracks precede the pictures in ordinary files. Give up rather than search the whole file.
        for (int i = 0; i < 64 && element(at) && id != CLUSTER; i++) {
            long end = body + size;
            if (id == TRACKS) return tracks(body, end);
            at = end;
        }
        return 0;
    }

    private float tracks(long at, long end) throws IOException {
        for (int i = 0; i < 256 && at < end && element(at); i++) {
            long next = body + size;
            if (id == 0xAE) {
                long type = 0, duration = 0;
                long p = body;
                for (int j = 0; j < 256 && p < next && element(p); j++) {
                    long after = body + size;
                    if (id == 0x83) type = number(body, size);
                    if (id == 0x23E383) duration = number(body, size);
                    p = after;
                }
                if (type == 1) return duration >= 4_000_000 && duration <= 1_000_000_000 ? snap(1e9 / duration) : 0;
            }
            at = next;
        }
        return 0;
    }

    /** Durations are rounded to nanoseconds, or to a millisecond by some writers. */
    static float snap(double fps) {
        double[] known = {24000 / 1001.0, 24, 25, 30000 / 1001.0, 30, 48000 / 1001.0, 48, 50, 60000 / 1001.0, 60, 100, 120000 / 1001.0, 120};
        for (double k : known) if (Math.abs(fps - k) < k * .0002) return (float)k;
        return (float)fps;
    }
}
