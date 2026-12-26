// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import static io.github.solosaftis.vlccraft.DiscInfo.u16;
import static io.github.solosaftis.vlccraft.DiscInfo.u32;

import java.util.*;

/** Titles, running times, chapters and angles from the IFO files. They are never encrypted. */
final class DvdIndex {
    private static final int SECTOR = 2048, LIMIT = 4 << 20;
    private DvdIndex() {}

    private static int table(byte[] ifo, int pointer) {
        long at = u32(ifo, pointer) * SECTOR;
        return at <= 0 || at + 8 > ifo.length ? -1 : (int) at;
    }

    private static byte[] titleSet(DiscSource source, int number) {
        return source.read(String.format(Locale.ROOT, "VIDEO_TS/VTS_%02d_0.IFO", number), LIMIT);
    }

    /** A menu needs its own video object and a program chain unit table. */
    static boolean menu(DiscSource source, byte[] vmg) {
        if (vmg.length > 0xcc && u32(vmg, 0xc0) != 0 && u32(vmg, 0xc8) != 0) return true;
        byte[] set = titleSet(source, 1);
        return set != null && set.length > 0xd4 && u32(set, 0xc0) != 0 && u32(set, 0xd0) != 0;
    }

    /** DVD time in milliseconds: BCD hours, minutes, seconds and frames with a rate flag. */
    static long time(byte[] data, int at) {
        int[] part = new int[4];
        for (int i = 0; i < 4; i++) {
            int value = data[at + i] & (i == 3 ? 0x3f : 0xff);
            part[i] = (value >> 4) * 10 + (value & 15);
        }
        boolean pal = (data[at + 3] & 0xc0) == 0x40;
        return (part[0] * 3600L + part[1] * 60L + part[2]) * 1000 + Math.round(part[3] * (pal ? 40 : 1001 / 30.0));
    }

    static void read(DiscSource source, DiscInfo info) {
        List<DiscInfo.Title> titles = new ArrayList<>();
        byte[] vmg = source.read("VIDEO_TS/VIDEO_TS.IFO", LIMIT);
        int table = vmg == null || vmg.length < 0xc8 ? -1 : table(vmg, 0xc4);
        int count = table < 0 ? 0 : u16(vmg, table);
        Map<Integer, byte[]> sets = new HashMap<>();
        int main = -1;
        for (int i = 0; i < Math.min(count, 99); i++) {
            int row = table + 8 + i * 12;
            if (row + 12 > vmg.length) break;
            int set = vmg[row + 6] & 0xff, number = vmg[row + 7] & 0xff;
            if (!sets.containsKey(set)) sets.put(set, titleSet(source, set));
            DiscInfo.Title title;
            try {
                title = title(i + 1, vmg[row + 1] & 0xff, u16(vmg, row + 2), sets.get(set), number);
            } catch (IndexOutOfBoundsException damaged) {
                title = null;
            }
            if (title == null) title = new DiscInfo.Title(i + 1, 0, u16(vmg, row + 2), vmg[row + 1], new long[0], "");
            // VLC also starts with the first of the longest titles.
            if (main < 0 || title.ms > titles.get(main).ms) main = titles.size();
            titles.add(title);
        }
        info.titles = titles;
        info.main = main;
    }

    private static DiscInfo.Title title(int key, int angles, int declared, byte[] ifo, int number) {
        if (ifo == null || ifo.length < 0xd0) return null;
        int parts = table(ifo, 0xc8), chains = table(ifo, 0xcc);
        if (parts < 0 || chains < 0 || number < 1 || number > u16(ifo, parts)) return null;
        int at = parts + (int) u32(ifo, parts + 8 + (number - 1) * 4);
        long end = number < u16(ifo, parts) ? parts + u32(ifo, parts + 8 + number * 4)
                                            : parts + u32(ifo, parts + 4) + 1;
        // The disc states the count twice. libdvdnav plays the smaller one.
        int chapters = (int) Math.min(declared, Math.max(0, (end - at) / 4));
        long[] marks = new long[chapters];
        long total = 0, before = 0;
        int previous = -1;
        for (int i = 0; i < chapters; i++) {
            int chain = u16(ifo, at + i * 4), program = u16(ifo, at + i * 4 + 2);
            if (chain < 1 || chain > u16(ifo, chains)) return null;
            int pgc = chains + (int) u32(ifo, chains + 8 + (chain - 1) * 8 + 4);
            if (chain != previous) {
                before = total;
                total += time(ifo, pgc + 4);
                previous = chain;
            }
            marks[i] = before + programStart(ifo, pgc, program);
        }
        return new DiscInfo.Title(key, total, chapters, angles, marks, "");
    }

    private static long programStart(byte[] ifo, int pgc, int program) {
        int programs = ifo[pgc + 2] & 0xff;
        if (program < 1 || program > programs) return 0;
        int map = pgc + u16(ifo, pgc + 0xe6), cells = pgc + u16(ifo, pgc + 0xe8);
        int first = ifo[map + program - 1] & 0xff;
        long start = 0;
        for (int cell = 0; cell < first - 1; cell++) {
            int row = cells + cell * 24;
            // Count one camera of an angle block.
            boolean angle = (ifo[row] >> 4 & 3) == 1, leading = (ifo[row] >> 6 & 3) <= 1;
            if (!angle || leading) start += time(ifo, row + 4);
        }
        return start;
    }
}
