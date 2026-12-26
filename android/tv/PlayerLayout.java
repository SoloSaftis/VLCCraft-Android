// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import java.util.*;

/** Which buttons the player shows and where. Presets are named layouts, as on the desktop. */
final class PlayerLayout {
    static final String HEADER = "header", LEFT = "left", CENTER = "center", RIGHT = "right";
    static final String[] ZONES = {HEADER, LEFT, CENTER, RIGHT};
    static final String[] ZONE_NAMES = {"Information above the timeline", "Left buttons", "Centre buttons", "Right buttons"};
    static final int NAME_LIMIT = 80;

    static final class Control {
        final String id, title, label;
        final boolean text;
        /** Key action to run, "menu:" and the start of a playback menu entry, or empty. */
        final String action;
        Control(String id, String title, String label, String action, boolean text) {
            this.id = id; this.title = title; this.label = label; this.action = action; this.text = text;
        }
    }

    static final String PIP = "Picture-in-picture";
    static final Map<String,Control> CONTROLS = new LinkedHashMap<>();
    private static void button(String id, String title, String label, String action) { CONTROLS.put(id, new Control(id, title, label, action, false)); }
    private static void info(String id, String title) { CONTROLS.put(id, new Control(id, title, "", "", true)); }

    static {
        button("play", "Play or pause", "Play", "play-pause");
        button("previous", "Previous", "Previous", "prev");
        button("next", "Next", "Next", "next");
        button("stop", "Stop", "Stop", "stop");
        button("backward10", "Backward 10 s", "−10 s", "seek:-10");
        button("forward10", "Forward 10 s", "+10 s", "seek:10");
        button("backward15", "Backward 15 s", "−15 s", "seek:-15");
        button("forward15", "Forward 15 s", "+15 s", "seek:15");
        button("replay", "Replay", "Replay", "restart");
        button("speed", "Playback speed", "Speed", "menu:Speed");
        button("abLoop", "A–B loop", "A–B", "app-ab-loop");
        button("repeat", "Repeat", "Repeat", "loop");
        button("shuffle", "Shuffle", "Shuffle", "random");
        button("record", "Record", "Record", "record");
        button("snapshot", "Snapshot", "Snapshot", "snapshot");
        button("audio", "Audio track", "Audio", "app-audio");
        button("subtitles", "Subtitles", "Subtitles", "app-subtitles");
        button("mute", "Mute", "Mute", "vol-mute");
        button("volume-", "Volume down", "Vol −", "vol-down");
        button("volume+", "Volume up", "Vol +", "vol-up");
        button("zoom", "Zoom", "Zoom", "zoom");
        button("picture", "Picture size", "Size", "menu:Picture size");
        button("chapters", "Chapters", "Chapters", "menu:Chapters");
        button("chapterPrevious", "Previous chapter", "Chapter −", "chapter-prev");
        button("chapterNext", "Next chapter", "Chapter +", "chapter-next");
        button("discMenu", "Disc menu", "Disc menu", "disc-menu");
        button("cast", "Cast to a device", "Cast", "menu:Cast");
        button("pip", "Picture in picture", "PiP", "menu:" + PIP);
        button("favorite", "Favourite", "Favourite", "menu:Add favourite|Remove favourite");
        button("bookmark", "Set bookmark", "Bookmark", "menu:Set bookmark");
        button("bookmarks", "Go to bookmark", "To bookmark", "menu:Go to bookmark");
        button("properties", "Playback statistics", "Statistics", "app-stats");
        button("goto", "Go to time", "Go to", "app-goto");
        button("sleep", "Sleep timer", "Sleep", "app-sleep");
        button("queue", "Queue", "Queue", "app-queue");
        button("library", "Home", "Home", "stop");
        button("preferences", "Settings", "Settings", "app-settings");
        button("settings", "Playback menu", "Menu", "intf-popup-menu");
        button("minimize", "Pause and leave VLCCraft", "Leave", "intf-boss");
        button("quit", "Quit VLCCraft", "Quit", "quit");
        info("fileName", "File name");
        info("folderName", "Folder name");
        info("artist", "Artist");
        info("playlistName", "Position in the queue");
        info("clock", "Time of day");
        info("ends", "Time the video ends");
        CONTROLS.put("spacer", new Control("spacer", "Space", "", "", false));
        CONTROLS.put("divider", new Control("divider", "Divider", "", "", false));
    }

    static boolean decoration(String id) { return id.equals("spacer") || id.equals("divider"); }

    final Map<String,List<String>> zones = new LinkedHashMap<>();

    PlayerLayout() { for (String zone : ZONES) zones.put(zone, new ArrayList<>()); }

    static PlayerLayout standard() {
        return parse("header=;left=audio,subtitles,repeat;center=previous,backward10,play,forward10,next;right=speed,queue,settings");
    }

    /** Unknown and duplicate buttons are dropped, so a layout from another version still opens. */
    static PlayerLayout parse(String text) {
        PlayerLayout layout = new PlayerLayout();
        Set<String> used = new HashSet<>();
        for (String part : text.split(";")) {
            int at = part.indexOf('=');
            List<String> zone = at < 0 ? null : layout.zones.get(part.substring(0, at));
            if (zone == null) continue;
            for (String id : part.substring(at + 1).split(",")) {
                Control control = CONTROLS.get(id);
                if (control == null || control.text != part.startsWith(HEADER + "=")) continue;
                if (zone.size() < 20 && (decoration(id) || used.add(id))) zone.add(id);
            }
        }
        return layout;
    }

    @Override public String toString() {
        StringBuilder text = new StringBuilder();
        for (Map.Entry<String,List<String>> e : zones.entrySet())
            text.append(text.length() == 0 ? "" : ";").append(e.getKey()).append('=').append(String.join(",", e.getValue()));
        return text.toString();
    }

    List<String> available(boolean header) {
        List<String> result = new ArrayList<>();
        for (Control c : CONTROLS.values()) {
            boolean used = false;
            for (List<String> zone : zones.values()) used |= zone.contains(c.id);
            if (c.text == header && (!used || decoration(c.id))) result.add(c.id);
        }
        return result;
    }

    void move(String zone, int index, int delta) {
        List<String> list = zones.get(zone);
        int to = index + delta;
        if (index >= 0 && index < list.size() && to >= 0 && to < list.size()) Collections.swap(list, index, to);
    }

    // ---- Presets: "name\tlayout" per line. The first line is always the built-in layout. ----

    static LinkedHashMap<String,String> presets(String saved) {
        LinkedHashMap<String,String> result = new LinkedHashMap<>();
        for (String line : saved.split("\n")) {
            int at = line.indexOf('\t');
            if (at > 0 && at <= NAME_LIMIT) result.put(line.substring(0, at), parse(line.substring(at + 1)).toString());
        }
        return result;
    }

    static String savePresets(Map<String,String> presets) {
        StringBuilder text = new StringBuilder();
        for (Map.Entry<String,String> e : presets.entrySet()) text.append(e.getKey()).append('\t').append(e.getValue()).append('\n');
        return text.toString();
    }

    static String free(Map<String,String> presets, String base) {
        String candidate = name(base, presets);
        for (int i = 2; candidate == null; i++) {
            String suffix = " " + i;
            int end = Math.min(base.length(), NAME_LIMIT - suffix.length());
            if (end > 0 && Character.isHighSurrogate(base.charAt(end - 1))) end--;
            candidate = name(base.substring(0, end) + suffix, presets);
        }
        return candidate;
    }

    /** A valid new name, or null. */
    static String name(String typed, Map<String,String> presets) {
        String name = typed.replaceAll("[\\p{Cntrl}]", " ").trim();
        return name.isEmpty() || name.length() > NAME_LIMIT || presets.containsKey(name) || name.equals("Standard") ? null : name;
    }
}
