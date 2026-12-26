// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import java.io.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.regex.*;
import java.util.zip.*;

/**
 * Checks and installs a KEYDB.cfg, with the rules of the desktop player's
 * modules/gui/qt/util/keydb_update.hpp. No network and no Android classes.
 */
final class KeyDatabase {
    enum Result { INSTALLED, CURRENT, INVALID, FILE_SYSTEM }

    static final long MAX_ARCHIVE = 64L << 20, MAX_DATA = 256L << 20;
    static final int MAX_LINE = 256 * 1024, MIN_ROWS = 1000;
    static final String HOST = "fvonline-db.bplaced.net";
    static final String[] CODES = "eng nor cat dan nld fin fra deu ita jpn kor por spa swe ces rus".split(" ");
    static final String[] LANGUAGES = {"English", "Norwegian", "Catalan", "Danish", "Dutch", "Finnish",
        "French", "German", "Italian", "Japanese", "Korean", "Portuguese", "Spanish", "Swedish", "Czech", "Russian"};

    static final class Info {
        final Instant created;
        final long rows;
        Info(Instant created, long rows) { this.created = created; this.rows = rows; }
    }

    static final class Entry {
        int method;
        long crc, packed, size, offset;
    }

    /** HTTPS only, one fixed host, one of the listed language editions. */
    static String address(String language) {
        return Arrays.asList(CODES).contains(language)
            ? "https://" + HOST + "/export/keydb_" + language + ".zip" : null;
    }

    static File target(File root, String language) { return new File(new File(root, language), "KEYDB.cfg"); }

    private static final Pattern STAMP = Pattern.compile("^;[^\\r\\n]*keydb\\.cfg file created on [^,\\r\\n]+, "
        + "(\\d\\d)-(\\w{3})-(\\d\\d) (\\d\\d):(\\d\\d):(\\d\\d) UTC\\s*$",
        Pattern.MULTILINE | Pattern.CASE_INSENSITIVE);
    private static final List<String> MONTHS = Arrays.asList("jan", "feb", "mar", "apr", "may", "jun",
        "jul", "aug", "sep", "oct", "nov", "dec");

    /** The creation date from the database header, or null. */
    static Instant stamp(String header) {
        Matcher m = STAMP.matcher(header);
        if (!m.find()) return null;
        try {
            return LocalDateTime.of(2000 + Integer.parseInt(m.group(3)),
                MONTHS.indexOf(m.group(2).toLowerCase(Locale.ROOT)) + 1, Integer.parseInt(m.group(1)),
                Integer.parseInt(m.group(4)), Integer.parseInt(m.group(5)), Integer.parseInt(m.group(6)))
                .toInstant(ZoneOffset.UTC);
        } catch (DateTimeException e) { return null; }
    }

    /** Checks database text as it arrives, without holding all of it in memory. */
    static final class Scanner {
        private static final int LEADING = 0, ZERO = 1, DIGITS = 2, EQUALS = 3, DONE = 4;
        private final ByteArrayOutputStream header = new ByteArrayOutputStream(2048);
        private long size, rows;
        private int line, digits, state = LEADING;
        private boolean failed;

        private static boolean space(int c) { return c == ' ' || (c >= '\t' && c <= '\r'); }

        boolean feed(byte[] data, int count) {
            if (failed) return false;
            if (header.size() < 2048) header.write(data, 0, Math.min(count, 2048 - header.size()));
            size += count;
            if (size > MAX_DATA) { failed = true; return false; }
            for (int i = 0; i < count; i++) {
                int c = data[i];
                if (c == 0 || ++line > MAX_LINE) { failed = true; return false; }
                // A key row is "0x", forty hexadecimal digits, optional white space and "=".
                switch (state) {
                    case LEADING: if (!space(c)) state = c == '0' ? ZERO : DONE; break;
                    case ZERO: state = c == 'x' || c == 'X' ? DIGITS : DONE; break;
                    case DIGITS:
                        if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F'))) state = DONE;
                        else if (++digits == 40) state = EQUALS;
                        break;
                    case EQUALS:
                        if (c == '=') rows++;
                        if (!space(c)) state = DONE;
                        break;
                    default:
                }
                if (c == '\n') { line = 0; digits = 0; state = LEADING; }
            }
            return true;
        }

        Info finish() {
            Instant created = failed ? null
                : stamp(new String(header.toByteArray(), StandardCharsets.ISO_8859_1));
            return created == null || rows < MIN_ROWS ? null : new Info(created, rows);
        }
    }

    static Info inspect(File file) {
        Scanner scanner = new Scanner();
        byte[] block = new byte[256 * 1024];
        try (InputStream in = new FileInputStream(file)) {
            for (int n; (n = in.read(block)) >= 0; ) if (!scanner.feed(block, n)) return null;
        } catch (IOException e) { return null; }
        return scanner.finish();
    }

    private static int u16(byte[] b, int at) { return (b[at] & 255) | (b[at + 1] & 255) << 8; }
    private static long u32(byte[] b, int at) { return u16(b, at) | (long)u16(b, at + 2) << 16; }
    private static byte[] bytes(RandomAccessFile f, long at, int count) throws IOException {
        byte[] b = new byte[count];
        f.seek(at);
        f.readFully(b);
        return b;
    }

    /**
     * Accepts exactly one member named keydb.cfg: stored or deflated, a regular
     * file, not encrypted, no ZIP64 and no multi-part archive. Null otherwise.
     */
    static Entry entry(RandomAccessFile zip) throws IOException {
        long length = zip.length();
        if (length < 22 || length > MAX_ARCHIVE) return null;
        int tail = (int)Math.min(length, 22 + 65535);
        byte[] b = bytes(zip, length - tail, tail);
        int at = tail - 22;
        while (at >= 0 && !(u32(b, at) == 0x06054b50L && at + 22 + u16(b, at + 20) == tail)) at--;
        if (at < 0 || u16(b, at + 4) != 0 || u16(b, at + 6) != 0 || u16(b, at + 8) != 1 || u16(b, at + 10) != 1)
            return null;
        long end = length - tail + at, directory = u32(b, at + 12), central = u32(b, at + 16);
        if (directory < 46 || directory > 65536 * 3 + 46 || central + directory > end) return null;
        byte[] d = bytes(zip, central, (int)directory);
        if (u32(d, 0) != 0x02014b50L) return null;
        Entry e = new Entry();
        int flags = u16(d, 8), name = u16(d, 28);
        e.method = u16(d, 10);
        e.crc = u32(d, 16);
        e.packed = u32(d, 20);
        e.size = u32(d, 24);
        long mode = u32(d, 38) >> 16, local = u32(d, 42);
        if (46 + name + u16(d, 30) + u16(d, 32) != directory) return null;
        if (!new String(d, 46, name, StandardCharsets.ISO_8859_1).toLowerCase(Locale.ROOT).equals("keydb.cfg")) return null;
        if ((flags & 1) != 0 || (e.method != 0 && e.method != 8) || e.size > MAX_DATA) return null;
        if ((mode & 0170000) != 0 && (mode & 0170000) != 0100000) return null;
        if (e.packed == 0xffffffffL || local == 0xffffffffL || local + 30 > central) return null;
        byte[] l = bytes(zip, local, 30);
        if (u32(l, 0) != 0x04034b50L) return null;
        e.offset = local + 30 + u16(l, 26) + u16(l, 28);
        if (e.offset + e.packed > central || (e.method == 0 && e.packed != e.size)) return null;
        return e;
    }

    private static final class Damaged extends IOException {}

    /** Unpacks the member through the scanner. Damaged data throws {@link Damaged}. */
    private static void unpack(RandomAccessFile zip, Entry e, Scanner scanner, OutputStream out)
            throws IOException {
        byte[] in = new byte[256 * 1024], block = new byte[256 * 1024];
        long left = e.packed, total = 0;
        CRC32 crc = new CRC32();
        Inflater inflater = e.method == 8 ? new Inflater(true) : null;
        try {
            zip.seek(e.offset);
            while (inflater == null ? left > 0 : !inflater.finished()) {
                int n;
                byte[] from;
                if (inflater == null) {
                    n = (int)Math.min(in.length, left);
                    zip.readFully(in, 0, n);
                    left -= n;
                    from = in;
                } else {
                    if (inflater.needsInput() && left > 0) {
                        int more = (int)Math.min(in.length, left);
                        zip.readFully(in, 0, more);
                        left -= more;
                        inflater.setInput(in, 0, more);
                    }
                    n = inflater.inflate(block);
                    // Truncated data makes no progress: stop instead of waiting for more.
                    if (n == 0 && !inflater.finished() && (left == 0 || !inflater.needsInput())) throw new Damaged();
                    from = block;
                }
                total += n;
                if (total > e.size || !scanner.feed(from, n)) throw new Damaged();
                crc.update(from, 0, n);
                out.write(from, 0, n);
            }
        } catch (DataFormatException | EOFException x) {
            throw new Damaged();
        } finally {
            if (inflater != null) inflater.end();
        }
        if (total != e.size || crc.getValue() != e.crc) throw new Damaged();
    }

    /**
     * Replaces the managed copy only with a complete, newer database of at least
     * the same size. The new file is written beside the target, flushed, then
     * renamed over it, so a failure at any point keeps the existing file.
     */
    static Result install(File archive, File target) {
        File folder = target.getParentFile();
        if (Files.isSymbolicLink(target.toPath()) || (target.exists() && !target.isFile())) return Result.INVALID;
        if (Files.isSymbolicLink(folder.toPath()) || Files.isSymbolicLink(folder.getParentFile().toPath()))
            return Result.INVALID;
        Info old = null;
        if (target.exists() && (old = inspect(target)) == null) return Result.INVALID;
        if (!folder.isDirectory() && !folder.mkdirs()) return Result.FILE_SYSTEM;
        File next = new File(folder, "KEYDB.next");
        try (RandomAccessFile zip = new RandomAccessFile(archive, "r")) {
            Entry e = entry(zip);
            if (e == null) return Result.INVALID;
            Scanner scanner = new Scanner();
            try (FileOutputStream out = new FileOutputStream(next)) {
                unpack(zip, e, scanner, out);
                out.getFD().sync();
            }
            Info fresh = scanner.finish();
            if (fresh == null || (old != null && fresh.rows < old.rows)) return Result.INVALID;
            if (old != null && !fresh.created.isAfter(old.created)) return Result.CURRENT;
            Files.move(next.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE);
            return Result.INSTALLED;
        } catch (Damaged e) {
            return Result.INVALID;
        } catch (IOException e) {
            return Result.FILE_SYSTEM;
        } finally { next.delete(); }
    }

    /** Copies a file the user picked. Like the desktop, any readable text is accepted. */
    static Result importFile(InputStream in, File target) {
        File folder = target.getParentFile();
        if (!folder.isDirectory() && !folder.mkdirs()) return Result.FILE_SYSTEM;
        File next = new File(folder, "KEYDB.next");
        try {
            Scanner scanner = new Scanner();
            try (FileOutputStream out = new FileOutputStream(next)) {
                byte[] block = new byte[256 * 1024];
                for (int n; (n = in.read(block)) >= 0; ) {
                    if (!scanner.feed(block, n)) return Result.INVALID;
                    out.write(block, 0, n);
                }
                out.getFD().sync();
            }
            if (scanner.size == 0) return Result.INVALID;
            Files.move(next.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING);
            return Result.INSTALLED;
        } catch (IOException e) {
            return Result.FILE_SYSTEM;
        } finally { next.delete(); }
    }
}
