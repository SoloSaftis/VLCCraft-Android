// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import java.io.*;
import java.text.*;
import java.util.*;
import org.xml.sax.*;

/** RSS and Atom podcast feeds. No Android types, so the host tests can run it. */
final class Feed {
    static final class Episode {
        String title = "", url, summary = "", guid = "", transcript, image;
        long published, durationMs, size;
        int season = -1;
        double number = -1;
        String numberLabel() { return number == (int)number ? Integer.toString((int)number) : Double.toString(number); }
        boolean explicit, video;
    }
    String title = "", description = "", author = "", image, link;
    final List<Episode> episodes = new ArrayList<>();

    private static final String ITUNES = "http://www.itunes.com/dtds/podcast-1.0.dtd";

    static long duration(String value) {
        if (value == null || !value.matches("[0-9]{1,7}(:[0-9]{1,2}){0,2}")) return 0;
        long seconds = 0;
        for (String part : value.split(":")) seconds = seconds * 60 + Long.parseLong(part);
        return seconds * 1000;
    }

    static long date(String value) {
        for (String pattern : new String[]{"EEE, d MMM yyyy HH:mm:ss Z", "EEE, d MMM yyyy HH:mm:ss z",
                "d MMM yyyy HH:mm:ss Z", "EEE, d MMM yyyy HH:mm Z", "yyyy-MM-dd'T'HH:mm:ssXXX", "yyyy-MM-dd"}) {
            SimpleDateFormat f = new SimpleDateFormat(pattern, Locale.US);
            f.setTimeZone(TimeZone.getTimeZone("UTC"));
            Date d = f.parse(value.trim(), new ParsePosition(0));
            if (d != null) return d.getTime();
        }
        return 0;
    }

    static String plain(String html) {
        return html.replaceAll("(?is)<(script|style)[^>]*>.*?</\\1>", "").replaceAll("(?i)<br ?/?>|</p>|</li>", "\n")
            .replaceAll("<[^>]{0,2000}>", "").replace("&nbsp;", " ").replace("&quot;", "\"").replace("&#39;", "'")
            .replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")
            .replaceAll("[ \\t]+", " ").replaceAll("\\n\\s*\\n\\s*", "\n\n").trim();
    }

    private static int integer(String s) {
        return s.matches("[0-9]{1,6}") ? Integer.parseInt(s) : -1;
    }

    // One cache file so that replacing the XML also replaces the redirect destination.
    private static final int CACHE = 0x564c4301;
    static void cache(OutputStream stream, String base, byte[] body) throws IOException {
        DataOutputStream out = new DataOutputStream(stream);
        out.writeInt(CACHE);
        out.writeUTF(base);
        out.write(body);
    }

    static Feed cached(InputStream stream, String subscription) throws IOException {
        DataInputStream in = new DataInputStream(new BufferedInputStream(stream));
        in.mark(4);
        if (in.readInt() == CACHE) return read(in, in.readUTF());
        in.reset(); // Legacy plain XML.
        return read(in, subscription);
    }

    static Feed read(InputStream in, String base) throws IOException {
        Feed feed = new Feed();
        try {
            PlaylistFiles.safeParser().newSAXParser().parse(in, new PlaylistFiles.SafeHandler() {
                final StringBuilder value = new StringBuilder();
                final Deque<String> path = new ArrayDeque<>();
                Episode item;
                private String href(Attributes a, String key) {
                    String v = a.getValue(key);
                    return v == null ? null : PlaylistFiles.resolve(base, v);
                }
                private void enclosure(String url, String type, String length) {
                    if (item == null || url == null || item.url != null) return;
                    item.url = url;
                    item.video = type != null && type.startsWith("video/");
                    if (length != null && length.matches("[0-9]{1,15}")) item.size = Long.parseLong(length);
                }
                @Override public void startElement(String ns, String local, String name, Attributes a) {
                    value.setLength(0);
                    path.push(local);
                    boolean atom = ns.equals("http://www.w3.org/2005/Atom");
                    if (local.equals("item") || (atom && local.equals("entry"))) item = new Episode();
                    else if (local.equals("enclosure")) enclosure(href(a, "url"), a.getValue("type"), a.getValue("length"));
                    else if (atom && local.equals("link") && "enclosure".equals(a.getValue("rel")))
                        enclosure(href(a, "href"), a.getValue("type"), a.getValue("length"));
                    else if (ns.equals(ITUNES) && local.equals("image")) {
                        if (item != null) item.image = href(a, "href"); else feed.image = href(a, "href");
                    } else if (local.equals("transcript") && item != null && item.transcript == null)
                        item.transcript = href(a, "url");
                }
                @Override public void characters(char[] c, int start, int n) {
                    if (value.length() < 200000) value.append(c, start, n);
                }
                @Override public void endElement(String ns, String local, String name) {
                    path.pop();
                    String v = value.toString().trim(), parent = path.isEmpty() ? "" : path.peek();
                    value.setLength(0);
                    boolean itunes = ns.equals(ITUNES);
                    if (item == null) {
                        if (local.equals("title") && !parent.equals("image") && feed.title.isEmpty()) feed.title = v;
                        else if ((local.equals("description") || local.equals("subtitle")) && feed.description.isEmpty())
                            feed.description = plain(v);
                        else if (itunes && local.equals("author")) feed.author = v;
                        else if (local.equals("url") && parent.equals("image") && feed.image == null)
                            feed.image = PlaylistFiles.resolve(base, v);
                        else if (local.equals("link") && !v.isEmpty() && feed.link == null) feed.link = v;
                        return;
                    }
                    switch (local) {
                        case "title": if (!itunes || item.title.isEmpty()) item.title = v; break;
                        case "guid": case "id": item.guid = v; break;
                        case "description": case "summary": case "encoded": case "content": {
                            String text = plain(v);
                            if (text.length() > item.summary.length()) item.summary = text;
                            break;
                        }
                        case "pubDate": case "published": item.published = date(v); break;
                        case "updated": if (item.published == 0) item.published = date(v); break;
                        case "duration": item.durationMs = duration(v); break;
                        case "season": item.season = integer(v); break;
                        case "episode": item.number = v.matches("[0-9]{1,6}([.][0-9]{1,6})?") ? Double.parseDouble(v) : -1; break;
                        case "explicit": item.explicit = v.matches("(?i)yes|true|explicit"); break;
                        case "item": case "entry":
                            if (item.url != null && item.url.matches("(?i)https?://.+") && feed.episodes.size() < 5000) {
                                if (item.guid.isEmpty()) item.guid = item.url;
                                if (item.title.isEmpty()) item.title = "Episode";
                                feed.episodes.add(item);
                            }
                            item = null;
                    }
                }
            });
        } catch (SAXException | javax.xml.parsers.ParserConfigurationException e) {
            throw new IOException("Invalid podcast feed", e);
        }
        return feed;
    }
}
