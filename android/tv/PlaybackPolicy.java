// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

/** Device-independent decisions. Preserve stored IDs for manual choices. */
final class PlaybackPolicy {
    /** The desktop media library's margins: a file stopped this close to its end was watched. */
    static boolean ended(boolean complete, long now, long duration) {
        if (complete || duration <= 60000) return complete;
        long hours = duration / 3600000;
        int percent = hours >= 4 ? 1 : 5 - (int)hours;
        return now > duration - duration / 100 * percent;
    }
    /** Whether a stopped file continues here next time. */
    static boolean resumable(boolean ended, long now, long duration) {
        return !ended && now >= 5000 && now < duration - 5000;
    }

    /** An optical drive is recognised by vendor:product:serial. Without a serial number another device can look the same. */
    static boolean certainDrive(String identity, java.util.Set<String> known) {
        return known.contains(identity) && !identity.endsWith(":");
    }

    static final int DIRECT = 0, GL = 1, HD = 2, AUTO = 3;

    static int hdrSetting(int value) { return value >= 0 && value <= AUTO ? value : AUTO; }
    static int audioSetting(int value) { return value >= 0 && value <= 2 ? value : 0; }

    static int hdrMode(int value, boolean hdr, boolean streamer, boolean displaySupportsSource) {
        if (!hdr) return DIRECT;
        int setting = hdrSetting(value);
        if (setting != AUTO) return setting;
        return streamer || !displaySupportsSource ? GL : DIRECT;
    }

    /**
     * Smallest offered size that holds the whole source, or the current one. sizes lists width and
     * height pairs. An upright video on a TV is fitted by height, so it keeps the current mode.
     */
    static int[] matchSize(int sourceW, int sourceH, int nowW, int nowH, int[] sizes) {
        int[] best = {nowW, nowH};
        if (sourceW <= 0 || sourceH <= 0 || sourceH > sourceW) return best;
        long area = Long.MAX_VALUE;
        for (int i = 0; i + 1 < sizes.length; i += 2) {
            int w = sizes[i], h = sizes[i+1];
            // Below 720p some receivers and TVs change picture shape, so stop there.
            if (w < sourceW || h < sourceH || h < 720 || (long)w * nowH != (long)h * nowW || (long)w * h >= area) continue;
            area = (long)w * h;
            best = new int[]{w, h};
        }
        return best;
    }

    // Exact cadence, then integer multiples. Never round 23.976 to 24 or 29.97 to 30.
    static int cadence(float fps, float hz) {
        if (!Float.isFinite(fps) || !Float.isFinite(hz) || fps < 1 || hz < 1) return 0;
        int multiple = Math.round(hz / fps);
        return multiple >= 1 && multiple <= 10 && Math.abs(hz/multiple - fps) < .01f
                ? multiple : 0;
    }
}
