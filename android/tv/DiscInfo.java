// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.regex.*;

/** What the disc page knows about a DVD or Blu-ray. Pure data, built on a worker thread. */
final class DiscInfo {
    static final int NO_MENU = 0, MENU = 1, JAVA_MENU = 2;
    private static final int SMALL = 4 << 20;
    private static final Pattern PLAYLIST = Pattern.compile("([0-9]{5})\\.mpls");
    private static final Pattern DISC_NAME = Pattern.compile("<di:name>([^<]{1,256})</di:name>");

    static final class Title {
        /** Playlist number on Blu-ray, title number on DVD. */
        final int key;
        final long ms;
        final int chapters, angles;
        final long[] marks;
        final String edition;
        String name;

        Title(int key, long ms, int chapters, int angles, long[] marks, String edition) {
            this.key = key;
            this.ms = ms;
            this.chapters = chapters;
            this.angles = Math.max(1, angles);
            this.marks = marks;
            this.edition = edition;
        }
    }

    final boolean bluray;
    /** Name printed by the disc itself, or empty. Used for the episode lookup. */
    final String label;
    /** Stable per disc. Identical for a folder, an image and the disc they came from. */
    final String id;
    final int menu;
    List<Title> titles = Collections.emptyList();
    /** Index in titles, or -1 before the scan. */
    int main = -1;

    private DiscInfo(boolean bluray, String label, String id, int menu) {
        this.bluray = bluray;
        this.label = label;
        this.id = id;
        this.menu = menu;
    }

    /** Null when the source has neither layout. Reads a handful of small files. */
    static DiscInfo open(DiscSource source, String volume) {
        byte[] index = source.read("BDMV/index.bdmv", SMALL);
        if (index != null) {
            List<String> playlists = source.list("BDMV/PLAYLIST");
            Collections.sort(playlists);
            List<byte[]> parts = new ArrayList<>();
            parts.add(index);
            parts.add(source.read("BDMV/MovieObject.bdmv", SMALL));
            parts.add(String.join("\n", playlists).getBytes(StandardCharsets.UTF_8));
            // Discs of one season can share every navigation file.
            for (int i = 0; i < Math.min(4, playlists.size()); i++)
                parts.add(source.read("BDMV/PLAYLIST/" + playlists.get(i), SMALL));
            return new DiscInfo(true, name(source, volume), hash(parts), blurayMenu(index));
        }
        byte[] ifo = source.read("VIDEO_TS/VIDEO_TS.IFO", SMALL);
        if (ifo == null) return null;
        List<byte[]> parts = new ArrayList<>();
        parts.add(ifo);
        parts.add(source.read("VIDEO_TS/VTS_01_0.IFO", SMALL));
        return new DiscInfo(false, volume, hash(parts), DvdIndex.menu(source, ifo) ? MENU : NO_MENU);
    }

    static boolean present(DiscSource source) {
        return source.read("BDMV/index.bdmv", SMALL) != null || source.read("VIDEO_TS/VIDEO_TS.IFO", SMALL) != null;
    }

    private static String name(DiscSource source, String volume) {
        List<String> files = source.list("BDMV/META/DL");
        Collections.sort(files, Comparator.comparing((String f) -> !f.equalsIgnoreCase("bdmt_eng.xml")).thenComparing(f -> f));
        for (String file : files) {
            if (!file.toLowerCase(Locale.ROOT).matches("bdmt_[a-z]{3}\\.xml")) continue;
            byte[] xml = source.read("BDMV/META/DL/" + file, 1 << 20);
            Matcher match = xml == null ? null : DISC_NAME.matcher(new String(xml, StandardCharsets.UTF_8));
            if (match == null || !match.find()) continue;
            String name = match.group(1).replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
                .replace("&apos;", "'").replace("&amp;", "&").replaceAll("\\p{Cntrl}", " ").trim();
            if (!name.isEmpty()) return name;
        }
        return volume;
    }

    /** The Top Menu entry in index.bdmv: absent, a movie object or a Java object. */
    static int blurayMenu(byte[] index) {
        if (index.length < 12) return NO_MENU;
        long start = u32(index, 8) + 4 + 12;
        if (start < 0 || start + 12 > index.length) return NO_MENU;
        int at = (int) start;
        int type = (index[at] & 0xff) >> 6;
        if (type == 2) return JAVA_MENU;
        return type == 1 && u16(index, at + 6) != 0xffff ? MENU : NO_MENU;
    }

    static int u16(byte[] data, int at) { return (data[at] & 0xff) << 8 | data[at + 1] & 0xff; }
    static long u32(byte[] data, int at) { return (long) u16(data, at) << 16 | u16(data, at + 2); }

    private static String hash(List<byte[]> parts) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (byte[] part : parts) {
                int size = part == null ? -1 : part.length;
                for (int shift = 24; shift >= 0; shift -= 8) digest.update((byte) (size >> shift));
                if (part != null) digest.update(part);
            }
            StringBuilder out = new StringBuilder();
            for (byte b : Arrays.copyOf(digest.digest(), 12)) out.append(String.format(Locale.ROOT, "%02x", b));
            return out.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    /** Rows from DiscImage.Scan. */
    void playlists(String[] rows) {
        List<Title> found = new ArrayList<>();
        int chosen = Integer.parseInt(rows[0].split("\t")[0]);
        Title feature = null;
        for (int i = 1; i < rows.length; i++) {
            String[] f = rows[i].split("\t", -1);
            long ms = Long.parseLong(f[1]);
            if (ms <= 0) continue;
            String[] marks = f[5].isEmpty() ? new String[0] : f[5].split(",");
            long[] times = new long[marks.length];
            for (int j = 0; j < marks.length; j++) times[j] = Long.parseLong(marks[j]);
            Title title = new Title(Integer.parseInt(f[0]), ms, Integer.parseInt(f[2]), Integer.parseInt(f[3]), times, f[4]);
            if (i - 1 == chosen) feature = title;
            found.add(title);
        }
        // libbluray follows the folder order. Episodes read better by playlist number.
        found.sort(Comparator.comparingInt(t -> t.key));
        titles = found;
        main = found.indexOf(feature);
    }

    /** Rows of flags, milliseconds and name from a running player. */
    static List<Title> playerTitles(String[] rows, boolean bluray) {
        List<Title> found = new ArrayList<>();
        for (int i = 0; i < rows.length; i++) {
            String[] f = rows[i].split("\t", 3);
            int key = key(rows[i], i, bluray);
            if (key >= 0) found.add(new Title(key, Long.parseLong(f[1]), 0, 1, new long[0], ""));
        }
        return found;
    }

    /** The disc key behind one player title, or -1 for menus and navigation entries. */
    static int key(String row, int index, boolean bluray) {
        String[] f = row.split("\t", 3);
        if (!bluray) return index == 0 || (Integer.parseInt(f[0]) & 1) != 0 ? -1 : index;
        Matcher match = PLAYLIST.matcher(f[2]);
        return match.find() ? Integer.parseInt(match.group(1)) : -1;
    }

    Title title(int key) {
        for (Title title : titles) if (title.key == key) return title;
        return null;
    }

    Title feature() { return main >= 0 && main < titles.size() ? titles.get(main) : null; }

    String file(Title title) {
        return String.format(Locale.ROOT, bluray ? "%05d.mpls" : "%02d.dvd", title.key);
    }

    /** Playlist number and whole seconds, as the desktop passes them to its helper. */
    static Map<Integer, Integer> lengths(List<Title> titles) {
        Map<Integer, Integer> out = new TreeMap<>();
        for (Title title : titles)
            if (title.ms >= 60000 && title.ms / 1000 <= 43200) out.put(title.key, (int) (title.ms / 1000));
        return out;
    }

    String display(Title title) {
        String kind;
        switch (title.edition) {
            case "main": kind = "Main feature"; break;
            case "extras": kind = "With extras"; break;
            case "alternate": kind = "Alternate edition"; break;
            case "bonus": kind = "Bonus feature"; break;
            default: kind = "";
        }
        if (title.name != null) return kind.isEmpty() || title.name.startsWith("S") ? title.name : title.name + "  ·  " + kind;
        String plain = "Title " + (bluray ? titles.indexOf(title) + 1 : title.key);
        return kind.isEmpty() ? plain : plain + "  ·  " + kind;
    }

    String details(Title title) {
        StringBuilder out = new StringBuilder(clock(title.ms));
        if (title.chapters > 1) out.append("  ·  ").append(title.chapters).append(" chapters");
        if (title.angles > 1) out.append("  ·  ").append(title.angles).append(" angles");
        if (bluray) out.append("  ·  ").append(file(title));
        return out.toString();
    }

    static String clock(long ms) {
        long sec = Math.max(0, ms / 1000);
        return String.format(Locale.ROOT, "%d:%02d:%02d", sec / 3600, sec / 60 % 60, sec % 60);
    }
}
