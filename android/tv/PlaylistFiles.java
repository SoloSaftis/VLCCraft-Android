// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import java.io.*;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.util.*;
import java.util.regex.*;
import javax.xml.parsers.SAXParserFactory;
import org.xml.sax.*;
import org.xml.sax.helpers.DefaultHandler;

/** M3U, PLS and XSPF text. No Android types, so the host tests can run it. */
final class PlaylistFiles {
    static final int LIMIT = 20000;
    static final class Track {
        final String uri, title;
        final long durationMs;
        Track(String uri, String title, long durationMs) {
            this.uri = uri;
            this.title = title == null ? "" : title;
            this.durationMs = Math.max(0, durationMs);
        }
    }
    static final class Listing {
        String title = "";
        final List<Track> tracks = new ArrayList<>();
    }

    private PlaylistFiles() {}

    static boolean supported(String name) {
        return name != null && name.toLowerCase(Locale.ROOT).matches(".*[.](m3u8?|pls|xspf)");
    }

    private static String text(byte[] data) {
        int skip = data.length > 2 && data[0] == (byte)0xef && data[1] == (byte)0xbb && data[2] == (byte)0xbf ? 3 : 0;
        ByteBuffer in = ByteBuffer.wrap(data, skip, data.length - skip);
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(in).toString();
        } catch (CharacterCodingException e) {
            return new String(data, StandardCharsets.ISO_8859_1);
        }
    }

    /** base is the playlist's own URI, or null when relative entries cannot be resolved. */
    static Listing read(byte[] data, String base) throws IOException {
        String body = text(data), start = body.trim();
        if (start.startsWith("<")) return xspf(data, base);
        if (start.regionMatches(true, 0, "[playlist]", 0, 10)) return pls(body, base);
        return m3u(body, base);
    }

    static String encodePath(String path) {
        StringBuilder out = new StringBuilder();
        for (byte b : path.getBytes(StandardCharsets.UTF_8)) {
            int c = b & 0xff;
            if (c < 128 && (Character.isLetterOrDigit(c) || "/-._~!$&'()*+,;=:@".indexOf(c) >= 0)) out.append((char) c);
            else out.append('%').append(String.format(Locale.ROOT, "%02X", c));
        }
        return out.toString();
    }

    static String resolve(String base, String entry) {
        String value = entry.trim();
        if (value.isEmpty()) return null;
        if (value.matches("(?i)[a-z][a-z0-9+.-]+:.*") && !value.matches("(?i)[a-z]:[\\\\/].*")) return value;
        if (value.matches("(?i)[a-z]:[\\\\/].*")) return null; // A Windows drive has no meaning here.
        value = value.replace('\\', '/');
        if (value.startsWith("//")) return "smb:" + encodePath(value);
        if (base == null) return value.startsWith("/") ? "file://" + encodePath(value) : null;
        String path = encodePath(value);
        if (value.startsWith("/")) {
            if (base.startsWith("file:")) return "file://" + path;
            Matcher root = Pattern.compile("^([a-zA-Z][a-zA-Z0-9+.-]*://[^/]*)").matcher(base);
            return root.find() ? root.group(1) + path : null;
        }
        int query = base.indexOf('?');
        String folder = query < 0 ? base : base.substring(0, query);
        folder = folder.substring(0, folder.lastIndexOf('/') + 1);
        while (path.startsWith("./")) path = path.substring(2);
        int root = folder.indexOf("://") + 3;
        root = folder.indexOf('/', Math.max(3, root));
        while (path.startsWith("../")) {
            path = path.substring(3);
            int up = folder.lastIndexOf('/', folder.length() - 2);
            if (up >= root) folder = folder.substring(0, up + 1);
        }
        return folder + path;
    }

    private static void add(Listing out, String base, String entry, String title, long ms) {
        String uri = resolve(base, entry);
        if (uri != null && out.tracks.size() < LIMIT) out.tracks.add(new Track(uri, title, ms));
    }

    private static Listing m3u(String body, String base) {
        Listing out = new Listing();
        String title = "";
        long ms = 0;
        for (String raw : body.split("\r\n|\n|\r")) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("#EXTINF:")) {
                // The title follows the first comma outside quoted attributes.
                boolean quoted = false;
                int comma = -1;
                for (int i = 8; i < line.length() && comma < 0; i++) {
                    if (line.charAt(i) == '"') quoted = !quoted;
                    else if (line.charAt(i) == ',' && !quoted) comma = i;
                }
                title = comma < 0 ? "" : line.substring(comma + 1).trim();
                Matcher seconds = Pattern.compile("^-?[0-9]+(?:\\.[0-9]+)?").matcher(line.substring(8).trim());
                ms = seconds.find() ? Math.round(Double.parseDouble(seconds.group()) * 1000) : 0;
            } else if (line.startsWith("#PLAYLIST:")) out.title = line.substring(10).trim();
            else if (!line.startsWith("#")) {
                add(out, base, line, title, ms);
                title = "";
                ms = 0;
            }
        }
        return out;
    }

    private static Listing pls(String body, String base) {
        Listing out = new Listing();
        SortedMap<Integer,String[]> rows = new TreeMap<>();
        Matcher m = Pattern.compile("(?im)^\\s*(File|Title|Length)([0-9]{1,6})\\s*=(.*)$").matcher(body);
        while (m.find()) {
            String[] row = rows.computeIfAbsent(Integer.parseInt(m.group(2)), k -> new String[3]);
            row["file".equalsIgnoreCase(m.group(1)) ? 0 : "title".equalsIgnoreCase(m.group(1)) ? 1 : 2] = m.group(3).trim();
        }
        for (String[] row : rows.values()) {
            if (row[0] == null) continue;
            long ms = 0;
            try { if (row[2] != null) ms = Long.parseLong(row[2]) * 1000; } catch (NumberFormatException ignored) {}
            add(out, base, row[0], row[1], ms);
        }
        return out;
    }

    static SAXParserFactory safeParser() throws IOException {
        SAXParserFactory factory = SAXParserFactory.newInstance();
        factory.setNamespaceAware(true);
        return factory;
    }

    /** Refuses external entities, which neither format needs. */
    static class SafeHandler extends DefaultHandler {
        @Override public InputSource resolveEntity(String id, String system) {
            return new InputSource(new StringReader(""));
        }
    }

    private static Listing xspf(byte[] data, String base) throws IOException {
        Listing out = new Listing();
        try {
            safeParser().newSAXParser().parse(new ByteArrayInputStream(data), new SafeHandler() {
                final StringBuilder value = new StringBuilder();
                boolean track;
                String location, title, creator;
                long ms;
                @Override public void startElement(String ns, String local, String name, Attributes a) {
                    value.setLength(0);
                    if (local.equals("track")) { track = true; location = title = creator = null; ms = 0; }
                }
                @Override public void characters(char[] c, int start, int n) { value.append(c, start, n); }
                @Override public void endElement(String ns, String local, String name) {
                    String v = value.toString().trim();
                    value.setLength(0);
                    switch (local) {
                        case "title": if (track) title = v; else out.title = v; break;
                        case "location": if (track && location == null) location = v; break;
                        case "creator": if (track) creator = v; break;
                        case "duration": try { ms = Long.parseLong(v); } catch (NumberFormatException ignored) {} break;
                        case "track":
                            track = false;
                            if (location != null) add(out, base, location,
                                title == null || creator == null || creator.isEmpty() ? title : title + "   ·   " + creator, ms);
                    }
                }
            });
        } catch (SAXException | javax.xml.parsers.ParserConfigurationException e) {
            throw new IOException("Invalid playlist", e);
        }
        return out;
    }

    private static String line(String s) { return s.replaceAll("[\\r\\n]+", " ").trim(); }
    private static String xml(String s) {
        // Control characters are not valid XML 1.0 even when escaped.
        return s.replaceAll("[\\x00-\\x08\\x0b\\x0c\\x0e-\\x1f]", "").replace("&", "&amp;")
            .replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    /** format is m3u8, pls or xspf. */
    static byte[] write(Listing list, String format) {
        StringBuilder s = new StringBuilder();
        int i = 0;
        switch (format) {
            case "pls":
                s.append("[playlist]\n");
                for (Track t : list.tracks) {
                    i++;
                    s.append("File").append(i).append('=').append(line(t.uri)).append('\n');
                    if (!t.title.isEmpty()) s.append("Title").append(i).append('=').append(line(t.title)).append('\n');
                    s.append("Length").append(i).append('=').append(t.durationMs > 0 ? t.durationMs / 1000 : -1).append('\n');
                }
                s.append("NumberOfEntries=").append(i).append("\nVersion=2\n");
                break;
            case "xspf":
                s.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<playlist version=\"1\" xmlns=\"http://xspf.org/ns/0/\">\n");
                if (!list.title.isEmpty()) s.append("  <title>").append(xml(list.title)).append("</title>\n");
                s.append("  <trackList>\n");
                for (Track t : list.tracks) {
                    s.append("    <track><location>").append(xml(t.uri)).append("</location>");
                    if (!t.title.isEmpty()) s.append("<title>").append(xml(t.title)).append("</title>");
                    if (t.durationMs > 0) s.append("<duration>").append(t.durationMs).append("</duration>");
                    s.append("</track>\n");
                }
                s.append("  </trackList>\n</playlist>\n");
                break;
            default:
                s.append("#EXTM3U\n");
                if (!list.title.isEmpty()) s.append("#PLAYLIST:").append(line(list.title)).append('\n');
                for (Track t : list.tracks)
                    s.append("#EXTINF:").append(t.durationMs > 0 ? t.durationMs / 1000 : -1).append(',')
                        .append(line(t.title)).append('\n').append(line(t.uri)).append('\n');
        }
        return s.toString().getBytes(StandardCharsets.UTF_8);
    }
}
