// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import java.util.*;

/** The desktop's key actions, their names on screen and their keyboard defaults as Android keys. */
final class Actions {
    static final class Action {
        final String id, title, group;
        final List<String> keys;
        final boolean repeats;
        Action(String id, String title, String group, String keys, boolean repeats) {
            this.id = id;
            this.title = title;
            this.group = group;
            this.keys = keys.isEmpty() ? Collections.emptyList() : Collections.unmodifiableList(Arrays.asList(keys.split(" ")));
            this.repeats = repeats;
        }
    }

    static final Map<String,Action> ALL = new LinkedHashMap<>();
    /** Actions without a meaning on this device, with the reason. */
    static final Map<String,String> MISSING = new LinkedHashMap<>();
    private static String group;

    private static void add(String id, String title, String keys) { ALL.put(id, new Action(id, title, group, keys, false)); }
    private static void many(String id, String title, String keys) { ALL.put(id, new Action(id, title, group, keys, true)); }

    static {
        group = "Playback";
        add("play-pause", "Play or pause", "SPACE");
        add("play", "Play", "");
        add("pause", "Pause", "");
        add("stop", "Stop", "S");
        add("next", "Next in the queue", "N");
        add("prev", "Previous in the queue", "P");
        many("frame-next", "Next frame", "E");
        many("frame-previous", "Previous frame", "SHIFT+E");
        many("faster", "Faster", "PLUS NUMPAD_ADD SHIFT+EQUALS");
        many("slower", "Slower", "MINUS NUMPAD_SUBTRACT");
        add("rate-normal", "Normal speed", "EQUALS");
        many("rate-faster-fine", "Slightly faster", "RIGHT_BRACKET");
        many("rate-slower-fine", "Slightly slower", "LEFT_BRACKET");
        add("random", "Shuffle", "R");
        add("loop", "Repeat off, all or one", "L");
        add("clear-playlist", "Clear the rest of the queue", "CTRL+W");
        add("record", "Start or stop recording", "SHIFT+R");
        add("app-ab-loop", "A–B loop", "");
        group = "Jump";
        many("jump-extrashort", "Very short jump back", "SHIFT+DPAD_LEFT");
        many("jump+extrashort", "Very short jump forward", "SHIFT+DPAD_RIGHT");
        many("jump-short", "Short jump back", "ALT+DPAD_LEFT");
        many("jump+short", "Short jump forward", "ALT+DPAD_RIGHT");
        many("jump-medium", "Medium jump back", "CTRL+DPAD_LEFT");
        many("jump+medium", "Medium jump forward", "CTRL+DPAD_RIGHT");
        many("jump-long", "Long jump back", "CTRL+ALT+DPAD_LEFT");
        many("jump+long", "Long jump forward", "CTRL+ALT+DPAD_RIGHT");
        add("app-goto", "Go to time", "CTRL+T");
        group = "Sound";
        many("vol-up", "Player volume up", "CTRL+DPAD_UP");
        many("vol-down", "Player volume down", "CTRL+DPAD_DOWN");
        add("vol-mute", "Mute the player", "M");
        add("audio-track", "Next audio track", "B");
        add("app-audio", "Audio track menu", "");
        many("audiodelay-up", "Audio later", "K");
        many("audiodelay-down", "Audio earlier", "J");
        add("audiodevice-cycle", "Next audio output", "SHIFT+A");
        group = "Subtitles";
        add("subtitle-track", "Next subtitle track", "V");
        add("subtitle-revtrack", "Previous subtitle track", "ALT+V");
        add("subtitle-toggle", "Subtitles on or off", "SHIFT+V");
        add("app-subtitles", "Subtitle menu", "");
        add("subtitle-control-secondary", "Control the second subtitle", "CTRL+SHIFT+V");
        many("subdelay-up", "Subtitles later", "H");
        many("subdelay-down", "Subtitles earlier", "G");
        many("subpos-up", "Move subtitles up", "");
        many("subpos-down", "Move subtitles down", "");
        many("subtitle-text-scale-up", "Larger subtitles", "");
        many("subtitle-text-scale-down", "Smaller subtitles", "");
        add("subtitle-text-scale-normal", "Normal subtitle size", "CTRL+0");
        add("subsync-markaudio", "Sync: mark the sound", "SHIFT+H");
        add("subsync-marksub", "Sync: mark the subtitle", "SHIFT+J");
        add("subsync-apply", "Sync: apply", "SHIFT+K");
        add("subsync-reset", "Sync: reset", "CTRL+SHIFT+K");
        group = "Picture";
        add("aspect-ratio", "Next aspect ratio", "A");
        add("crop", "Next crop", "C");
        add("toggle-autoscale", "Fit or original size", "O");
        add("zoom", "Next zoom", "Z");
        add("unzoom", "Previous zoom", "SHIFT+Z");
        many("incr-scalefactor", "Zoom in", "ALT+O");
        many("decr-scalefactor", "Zoom out", "ALT+SHIFT+O");
        add("zoom-quarter", "Zoom 25%", "ALT+1");
        add("zoom-half", "Zoom 50%", "ALT+2");
        add("zoom-original", "Zoom 100%", "ALT+3");
        add("zoom-double", "Zoom 200%", "ALT+4");
        add("deinterlace", "Deinterlace on or off", "D");
        add("deinterlace-mode", "Next deinterlace mode", "SHIFT+D");
        many("crop-top", "Crop the top", "ALT+R");
        many("uncrop-top", "Uncrop the top", "ALT+SHIFT+R");
        many("crop-left", "Crop the left", "ALT+D");
        many("uncrop-left", "Uncrop the left", "ALT+SHIFT+D");
        many("crop-bottom", "Crop the bottom", "ALT+C");
        many("uncrop-bottom", "Uncrop the bottom", "ALT+SHIFT+C");
        many("crop-right", "Crop the right", "ALT+F");
        many("uncrop-right", "Uncrop the right", "ALT+SHIFT+F");
        add("snapshot", "Save video frame", "SHIFT+S");
        add("projection-toggle", "360° projection on or off", "");
        many("viewpoint-fov-in", "360° view: closer", "PAGE_UP");
        many("viewpoint-fov-out", "360° view: wider", "PAGE_DOWN");
        many("viewpoint-roll-clock", "360° view: roll right", "");
        many("viewpoint-roll-anticlock", "360° view: roll left", "");
        group = "Disc and programme";
        add("disc-menu", "Disc menu", "SHIFT+M");
        add("title-next", "Next title", "SHIFT+B");
        add("title-prev", "Previous title", "SHIFT+O");
        add("chapter-next", "Next chapter", "SHIFT+N");
        add("chapter-prev", "Previous chapter", "SHIFT+P");
        add("program-sid-next", "Next programme", "X");
        add("program-sid-prev", "Previous programme", "SHIFT+X");
        add("nav-activate", "Disc menu: select", "");
        add("nav-up", "Disc menu: up", "");
        add("nav-down", "Disc menu: down", "");
        add("nav-left", "Disc menu: left", "");
        add("nav-right", "Disc menu: right", "");
        group = "VLCCraft";
        add("intf-show", "Show or hide the controls", "I");
        add("intf-popup-menu", "Playback menu", "");
        add("position", "Show the time", "T");
        add("app-stats", "Playback statistics", "");
        add("app-settings", "Settings", "CTRL+P");
        add("app-queue", "Queue", "");
        add("app-sleep", "Sleep timer", "");
        add("intf-boss", "Pause and leave VLCCraft", "");
        add("quit", "Quit VLCCraft", "CTRL+Q");
        group = "Bookmarks";
        for (int i = 1; i <= 10; i++) add("set-bookmark" + i, "Set bookmark " + i, "CTRL+F" + i);
        for (int i = 1; i <= 10; i++) add("play-bookmark" + i, "Play bookmark " + i, "F" + i);
        String full = "The TV player always fills the screen.";
        MISSING.put("toggle-fullscreen", full);
        MISSING.put("leave-fullscreen", full);
        MISSING.put("wallpaper", "Android does not let apps play video behind the home screen this way.");
    }

    static Map<String,List<String>> defaults() {
        Map<String,List<String>> result = new LinkedHashMap<>();
        for (Action a : ALL.values()) result.put(a.id, a.keys);
        return result;
    }
}
