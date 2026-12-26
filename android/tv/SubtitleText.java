// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.*;
import java.util.*;
import java.util.regex.*;

/** Subtitle files and the details used to search for them. No Android types. */
final class SubtitleText {
    static final String NAMES = "srt|ass|ssa|vtt|sub|idx|smi|sup|ttml|usf|mks|txt";
    static final String AUDIO = "mp3|m4a|aac|ac3|eac3|dts|dtshd|flac|ogg|oga|opus|wav|wma|mka|thd|mp2|aiff?|ape|wv|tta|alac|mpc|dsf|dff|amr|au|mid|midi|mod|xm|it|s3m";
    static final String VIDEO = "mkv|mp4|m4v|webm|avi|mov|ts|m2ts|mts|mpe?g|vob|wmv|asf|flv|ogv|ogm|3gp|3g2|divx|rmvb?|mxf|y4m|iso|h26[45]|hevc|m2v|dv|nut|wtv|f4v";

    private SubtitleText() {}

    static boolean subtitle(String name) { return has(name, NAMES); }
    static boolean audio(String name) { return has(name, AUDIO); }
    static boolean video(String name) { return has(name, VIDEO); }
    private static boolean has(String name, String types) {
        return name.toLowerCase(Locale.ROOT).matches("(?s).*[.](" + types + ")");
    }
    static String base(String name) {
        int dot = name.lastIndexOf('.');
        return dot <= 0 ? name : name.substring(0, dot);
    }
    /** "Film.en.srt" belongs to "Film.mkv", "Film 2.srt" does not. */
    static boolean belongs(String video, String file) {
        String v = base(video).toLowerCase(Locale.ROOT), f = file.toLowerCase(Locale.ROOT);
        return f.startsWith(v + ".") && !f.equals(video.toLowerCase(Locale.ROOT));
    }

    /** OpenSubtitles media hash: size plus the first and last 64 KiB as 64-bit words. */
    static String hash(FileChannel file) throws IOException {
        final int block = 65536;
        long size = file.size();
        if (size < block * 2) return null;
        long sum = size;
        for (long at : new long[]{0, size - block}) {
            ByteBuffer data = ByteBuffer.allocate(block).order(ByteOrder.LITTLE_ENDIAN);
            while (data.hasRemaining()) {
                int n = file.read(data, at + data.position());
                if (n < 0) throw new IOException("Short read");
            }
            data.flip();
            while (data.hasRemaining()) sum += data.getLong();
        }
        return String.format(Locale.ROOT, "%016x", sum);
    }

    static final class Identity {
        String title = "";
        int year = -1, season = -1, episode = -1;
    }
    private static final Pattern EPISODE = Pattern.compile(
        "(?i)(?:^|[ ._\\-\\[(])(?:S(?:eason)?[ ._]*([0-9]{1,2})[ ._\\-]*E(?:pisode)?[ ._]*([0-9]{1,3})|([0-9]{1,2})x([0-9]{2,3}))(?=$|[^0-9])");
    private static final Pattern YEAR = Pattern.compile("(?:^|[ ._(\\[\\-])((?:19|20)[0-9]{2})(?=$|[ ._)\\]\\-])");

    static Identity identify(String name) {
        Identity id = new Identity();
        String s = has(name, VIDEO + "|" + AUDIO) ? base(name) : name;
        int end = s.length();
        Matcher e = EPISODE.matcher(s);
        if (e.find()) {
            int g = e.group(1) == null ? 3 : 1;
            id.season = Integer.parseInt(e.group(g));
            id.episode = Integer.parseInt(e.group(g + 1));
            end = e.start();
        }
        Matcher y = YEAR.matcher(s);
        while (y.find()) {
            // A film can be named after a year, so the last one before the tags counts.
            if (y.start(1) == 0 || y.start() > end) continue;
            id.year = Integer.parseInt(y.group(1));
            if (id.season < 0) end = y.start();
            else end = Math.min(end, y.start());
            break;
        }
        String title = s.substring(0, Math.max(0, end));
        if (id.year < 0 && id.season < 0)
            title = title.replaceFirst("(?i)[ ._\\-\\[(]+(2160p|1080[pi]|720p|480p|4k|uhd|blu-?ray|bdrip|brrip|web-?dl|webrip|hdtv|dvdrip|x26[45]|h[ ._]?26[45]|hevc|remux)([ ._\\-\\])].*)?$", "");
        id.title = title.replaceAll("[._ ]+", " ").replaceAll("^[ \\-\\[(]+|[ \\-\\[(]+$", "").trim();
        return id;
    }

    /** File extension for text that really is a subtitle, otherwise null. */
    static String format(byte[] data) {
        Charset charset = StandardCharsets.UTF_8;
        if (data.length > 1 && (data[0] & 0xff) == 0xff && (data[1] & 0xff) == 0xfe) charset = StandardCharsets.UTF_16LE;
        if (data.length > 1 && (data[0] & 0xff) == 0xfe && (data[1] & 0xff) == 0xff) charset = StandardCharsets.UTF_16BE;
        String text = new String(data, 0, Math.min(data.length, 200000) & ~1, charset);
        if (text.startsWith("\ufeff")) text = text.substring(1);
        String start = text.trim();
        if (start.startsWith("WEBVTT")) return "vtt";
        if (Pattern.compile("(?m)^\\s*\\d{1,3}:[0-5]\\d:[0-5]\\d[,.]\\d{3}\\s*-->\\s*\\d{1,3}:[0-5]\\d:[0-5]\\d[,.]\\d{3}").matcher(text).find()) return "srt";
        if (start.startsWith("[Script Info]")) return text.contains("[V4+ Styles]") ? "ass" : "ssa";
        if (start.regionMatches(true, 0, "<SAMI", 0, 5)) return "smi";
        if (start.startsWith("<") && text.contains("http://www.w3.org/ns/ttml")) return "ttml";
        if (Pattern.compile("(?m)^\\{\\d+}\\{\\d+}").matcher(text).find()) return "sub";
        return null;
    }
}
