// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import java.io.BufferedReader;
import java.io.IOException;
import java.util.Arrays;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class TimelineData {
    private static final String CLOCK = "((?:[0-9]{1,3}:)?[0-5][0-9]:[0-5][0-9][.,][0-9]{2,3})";
    private static final Pattern CUE = Pattern.compile("^" + CLOCK + "[ \\t]*-->[ \\t]*" + CLOCK + "(?:[ \\t].*)?$");
    private static final Pattern ASS = Pattern.compile("(?i)^Dialogue:[^,]*,[ \\t]*" + CLOCK + ",[ \\t]*" + CLOCK + ",.*$");

    private static int ms(String clock) {
        String[] parts = clock.split("[:.,]");
        int n = parts.length;
        int seconds = (n == 4 ? Integer.parseInt(parts[0]) * 3600 : 0)
            + Integer.parseInt(parts[n-3]) * 60 + Integer.parseInt(parts[n-2]);
        return seconds * 1000 + Integer.parseInt(parts[n-1]) * (parts[n-1].length() == 2 ? 10 : 1);
    }

    // SRT, WebVTT and ASS/SSA. Discard dialogue as soon as the line is parsed.
    static int[] external(BufferedReader reader, BooleanSupplier cancelled) throws IOException {
        int[] raw = new int[100000];
        int n = 0;
        String line;
        while (n < raw.length && !cancelled.getAsBoolean() && (line = reader.readLine()) != null) {
            if (line.length() > 8192) continue;
            line = line.replace("\ufeff","").trim();
            Matcher m = CUE.matcher(line);
            if (!m.matches()) {
                m = ASS.matcher(line);
                if (!m.matches()) continue;
            }
            raw[n++] = ms(m.group(1));
            raw[n++] = ms(m.group(2));
        }
        return Arrays.copyOf(raw,n);
    }

    static int[] merge(int[] raw) {
        long[] pairs = new long[raw.length / 2];
        int n = 0;
        for (int i = 0; i + 1 < raw.length; i += 2)
            if (raw[i] >= 0 && raw[i+1] > raw[i])
                pairs[n++] = ((long)raw[i] << 32) | raw[i+1];
        Arrays.sort(pairs,0,n);
        int size = 0;
        for (int i = 0; i < n; ++i) {
            int start = (int)(pairs[i] >>> 32), end = (int)pairs[i];
            if (size > 0 && start < raw[size-1]) raw[size-1] = Math.max(raw[size-1],end);
            else { raw[size++] = start; raw[size++] = end; }
        }
        return Arrays.copyOf(raw,size);
    }

    static int first(int[] cues, long time) {
        int low = 0, high = cues.length / 2;
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (cues[mid * 2 + 1] <= time) low = mid + 1;
            else high = mid;
        }
        return low * 2;
    }

    static long destination(int[] cues, long position, long delay, long duration, boolean next) {
        if (cues == null) return -1;
        int i = first(cues,position - delay);
        if (i < cues.length && cues[i] + delay <= position) i += 2;
        if (!next) {
            i -= 2;
            if (i >= 0 && cues[i] + delay >= position - 500) i -= 2;
        }
        if (i < 0 || i >= cues.length) return -1;
        long target = cues[i] + delay;
        return target >= 0 && target < duration ? target : -1;
    }

    static float bar(int[] peaks, int index, int bars) {
        int level = -1;
        for (int i = index * peaks.length / bars; i < (index + 1) * peaks.length / bars; ++i)
            level = Math.max(level, peaks[i]);
        return level < 0 ? -1 : (float)Math.sqrt(Math.min(32768,level) / 32768f);
    }

    static long left(long duration, long position, long span) {
        return Math.max(0, Math.min(duration - span, position - span / 2));
    }
}
