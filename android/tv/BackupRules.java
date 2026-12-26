// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import java.util.*;

/** Which saved values a backup may hold. Used for export and again for every imported value. */
final class BackupRules {
    /** Never, whatever a page asks for. */
    private static final String[] PRIVATE = {"resume:", "mark:", "played", "videos", "token", "bookmark"};
    private final Set<String> exact = new HashSet<>();
    private final List<String> prefixes = new ArrayList<>();

    BackupRules(Collection<String> patterns) {
        for (String p : patterns) if (p.endsWith("*")) prefixes.add(p.substring(0, p.length() - 1)); else exact.add(p);
    }

    boolean allows(String file, String key) {
        if (!file.matches("[a-z_-]{1,40}") || key.isEmpty() || key.length() > 200 ||
                file.equals("receiver") || file.equals("remote_control") || file.equals("bookmarks")) return false;
        for (String p : PRIVATE) if (key.startsWith(p)) return false;
        if (file.equals("engine") && !PORTABLE.contains(key)) return false;
        if (exact.contains(file + "/" + key)) return true;
        for (String p : prefixes) if ((file + "/" + key).startsWith(p)) return true;
        return false;
    }

    // Only portable controls. Free-form VLC strings can contain entire URLs or output chains.
    private static final Set<String> PORTABLE = new HashSet<>(Arrays.asList((
        "gain audio-replay-gain-mode audio-replay-gain-preamp audio-replay-gain-default audio-replay-gain-peak-protection " +
        "audio-desync audio-time-stretch stereo-mode mix-mode force-dolby-surround audio-spatial audio-spatial-mode " +
        "headphone-dolby audio-resampler soxr-resampler-quality network-caching live-caching adaptive-logic " +
        "adaptive-maxheight adaptive-bw preferred-resolution ipv4-timeout http-reconnect rtsp-tcp avcodec-threads " +
        "avcodec-hurry-up avcodec-skiploopfilter avcodec-skip-frame mediacodec mediacodec-dr drop-late-frames " +
        "file-caching disc-caching low-delay clock-jitter input-record-native input-timeshift-granularity " +
        "sub-text-use-embedded-style sub-text-size-mode sub-text-scale sub-text-size-pixels freetype-bold " +
        "freetype-color freetype-opacity freetype-outline-thickness freetype-outline-color freetype-outline-opacity " +
        "freetype-background-mode freetype-background-color freetype-background-opacity freetype-shadow-opacity " +
        "freetype-shadow-color freetype-shadow-distance freetype-shadow-angle sub-margin sub-text-vertical-position " +
        "subsdec-align spu-fill secondary-sub-alignment secondary-sub-margin subsdec-encoding subsdec-autodetect-utf8 " +
        "freetype-text-direction sub-autodetect-file captions sub-delay sub-fps subsdelay-mode subsdelay-factor " +
        "metadata-network-access deinterlace deinterlace-mode video osd").split(" ")));

    static boolean portable(EngineOption option, Object value) {
        if (option == null || !PORTABLE.contains(option.name) || option.secret() || !(value instanceof String)) return false;
        String clean = option.clean((String) value);
        if (clean == null || !clean.equals(value)) return false;
        if (option.values.length > 0) return Arrays.asList(option.values).contains(clean);
        return option.bool() || option.number();
    }

    private static boolean range(Object v, int low, int high) {
        return v instanceof Integer && (Integer) v >= low && (Integer) v <= high;
    }

    /** Match each reader's type and domain even on a fresh installation. */
    static boolean valid(String file, String key, Object v) {
        if (!value(v)) return false;
        switch (file) {
            case "app":
                switch (key) {
                    case "accent": return range(v, 0, 0xffffff);
                    case "theme": case "resume": case "repeat": case "log_level": return range(v, 0, 2);
                    case "after": return range(v, 0, 1);
                    case "hide": return range(v, 0, 30);
                    case "jump0": case "jump1": case "jump2": return range(v, 1, 600);
                    case "jump3": return range(v, 1, 3600);
                    case "speed":
                        for (float speed : PlaybackPage.SPEEDS) if (v.equals(speed)) return true;
                        return false;
                    case "preset": return v instanceof String && ((String) v).length() <= PlayerLayout.NAME_LIMIT;
                    case "presets": case "keys": return v instanceof String;
                    case "waveform": case "subtitle_times": case "pause_each": case "dvd_film":
                    case "history": case "shuffle": case "next_video": case "stop_each": case "seek_preview":
                    case "remaining": case "messages": case "stats": case "hints": case "button_bar":
                    case "log_file": case "log_html": case "welcomed": return v instanceof Boolean;
                    default: return false;
                }
            case "positions":
                switch (key) {
                    case "software": case "nativeDolby": case "match": case "bestAudio": return v instanceof Boolean;
                    case "hdr": return range(v, 0, 3);
                    case "audio": return range(v, 0, 2);
                    case "objectChannels": return Arrays.asList(0, 2, 6, 8).contains(v);
                    case "eq": return range(v, -2, 17);
                    default:
                        for (int code : HdmiRoute.CODES) if (key.equals("hdmi.codec." + code)) return v instanceof Boolean;
                        return key.matches("eq([0-9]|10)") && v instanceof Float && Math.abs((Float) v) <= 20;
                }
            case "playback":
                switch (key) {
                    case "background": return v instanceof Boolean;
                    case "marquee": return v instanceof String;
                    case "marqueePlace": return range(v, 0, 8);
                    case "marqueeSize": return range(v, 0, 4);
                    case "marqueeColour": return range(v, 0, 6);
                    case "marqueeOpacity": case "marqueeTimeout": return range(v, 0, 3);
                    default: return false;
                }
            case "picture":
                for (PictureConfig.Item item : PictureConfig.ITEMS)
                    if (key.equals("picture." + item.key)) return v instanceof Float && (Float) v >= item.low &&
                        (Float) v <= item.high && (item.choices == null || (Float) v == Math.round((Float) v));
                return false;
            case "music": return Visualizations.validSetting(key, v);
            case "audio-effects": return AudioEffects.validSetting(key, v);
            case "track_languages":
                return (key.equals("audio") || key.equals("subtitles")) && v instanceof String &&
                    (((String) v).matches("|system|[a-z]{2}") || key.equals("subtitles") && v.equals("none"));
            case "eq-profiles":
                if (!(v instanceof String) || key.length() > 48) return false;
                List<?> gains = Json.list(Json.parse((String) v));
                if (gains == null || gains.size() != 11) return false;
                for (Object gain : gains) if (!(gain instanceof Number) || !(Math.abs(((Number) gain).doubleValue()) <= 20)) return false;
                return true;
            case "engine": return portable(EngineOptions.forBackup(key), v);
            default: return false;
        }
    }

    /** Plain values only, of a sane size. */
    static boolean value(Object v) {
        return v instanceof Boolean || v instanceof Integer || v instanceof Long ||
            v instanceof Float && !((Float) v).isNaN() && !((Float) v).isInfinite() || v instanceof String && ((String) v).length() <= 60000;
    }
}
