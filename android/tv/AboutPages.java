// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;
import io.github.solosaftis.vlccraft.core.Engine;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Help, version, licences and the engine's built-in modules. */
final class AboutPages {
    static final SettingsPage ABOUT = new SettingsPage() {
        @Override public String category() { return GENERAL; }
        @Override public String title() { return "Help and about"; }
        @Override public void rows(Activity a, SettingsRows rows) {
            rows.page("Using the remote", "What every button does.", AboutPages::help).keywords("help manual");
            rows.page("About VLCCraft", "Version, engine and licences.", out -> about(a, out)).keywords("version licence credits");
        }
    };

    private static void help(SettingsRows out) {
        if (out.searching) return;
        out.heading("While playing");
        for (String line : new String[]{
            "OK   Show the controls. Press again to pause or play.",
            "Left and right   Jump back or forward. The size is set under Controls.",
            "Up   Playback statistics.",
            "Down or Menu   Playback menu with tracks, picture, speed, chapters, queue and more. With the button row on, Down moves to the buttons first.",
            "Back   Hide the controls, then stop.",
            "Subtitle and audio buttons   Choose a track, when the remote has them."}) out.note(line);
        out.heading("In settings");
        for (String line : new String[]{
            "Right or OK   Open a category or a setting. Left or Back returns.",
            "Hold OK or press Menu   Explanation, player option and reset.",
            "Search   Finds settings and every option of the player by name."}) out.note(line);
        out.heading("When something does not play");
        for (String line : new String[]{
            "Settings, All options shows changed player options. VLCCraft starts without them after two failed starts.",
            "Settings, General, Messages shows what the player reported.",
            "Home, Restore automatic playback resets picture and sound routing."}) out.note(line);
        out.heading("Buttons and keys");
        for (Actions.Action action : Actions.ALL.values()) {
            if (action.keys.isEmpty()) continue;
            List<String> keys = new ArrayList<>();
            for (String k : action.keys) keys.add(Keys.label(k));
            out.note(String.join(" or ", keys) + "   " + action.title);
        }
    }

    // Only the licence names are searchable. Read the text when the user opens it.
    private static String[] assets;

    private static void about(Activity a, SettingsRows out) {
        if (!out.searching) version(a, out);
        if (assets == null) {
            try { assets = a.getAssets().list(""); } catch (IOException ignored) {}
        }
        if (assets != null) for (String name : assets)
            if (name.matches("(COPYING.*|CREDITS.*|.*LICENSE.*|.*NOTICE.*)")) out.page(name, "", text -> asset(a, text, name));
    }

    private static void version(Activity a, SettingsRows out) {
        String version = "";
        try { version = a.getPackageManager().getPackageInfo(a.getPackageName(), 0).versionName; }
        catch (android.content.pm.PackageManager.NameNotFoundException ignored) {}
        String[] engine = Engine.about().split("\n", -1);
        out.note("VLCCraft for Android TV  " + version);
        out.note("Engine  " + engine[0] + (engine.length > 2 ? "\nRevision  " + engine[2] : ""));
        if (engine.length > 1) out.note("Compiler  " + engine[1]);
        out.note("VLCCraft is a modified version of the VLC media player by VideoLAN and is not affiliated with VideoLAN. It is free software and comes without any warranty.");
        out.note("The combined Android application is licensed under GNU GPL version 3. See COPYING.GPLv3 below. Components and artwork retain their own notices.");
        out.note("Blu-ray support uses libaacs by VideoLAN: videolan.org/developers/libaacs.html. VLCCraft includes no keys. You can choose your own key file or download one under Blu-ray disc keys. We suggest this only for science and research, with discs you own.");
        out.heading("Privacy");
        out.note("No VLCCraft account, ads or analytics. History starts on. Bookmarks and saved connections stay on this device. Optional all-files access covers subtitles, playlists, disc images and your key file. Android receives playback details. Watch Next is on by default and shares titles, resume addresses and progress with Android TV. Turn it off in the catalogue.");
        out.note("Streams, shared links, feeds and artwork can contact servers automatically. They see your IP address and requests. Shares can send logins. Discovery, casting and receiver checks contact local devices. Some protocols and optional remote control are unencrypted.");
        out.note("Online searches can send titles, IDs, languages, credentials and a media hash to subtitle or naming services. Online disc names and remote control start off. The key database website is contacted only after you accept its warning, and sees your internet address and language choice.");
        out.heading("Licences and credits");
    }

    private static void asset(Activity a, SettingsRows out, String name) {
        if (out.searching) return;
        try (BufferedReader in = new BufferedReader(new InputStreamReader(a.getAssets().open(name), StandardCharsets.UTF_8))) {
            StringBuilder block = new StringBuilder();
            for (String line; (line = in.readLine()) != null;) {
                if (line.trim().isEmpty() && block.length() > 0 || block.length() > 600) { out.note(block.toString().trim()); block.setLength(0); }
                block.append(line.trim()).append('\n');
            }
            if (block.toString().trim().length() > 0) out.note(block.toString().trim());
        } catch (IOException e) { out.note("This text is not in this build."); }
    }

    static final SettingsPage MODULES = new SettingsPage() {
        private final Map<String,List<String[]>> kinds = new TreeMap<>();
        @Override public String category() { return EXTENSIONS; }
        @Override public String title() { return "Built-in modules"; }
        @Override public void rows(Activity a, SettingsRows rows) {
            rows.note("The engine's modules are part of the app. Android does not allow apps to load others.");
            if (kinds.isEmpty()) {
                List<String[]> read = new ArrayList<>();
                for (String record : Engine.describeModules().split("\u001e")) {
                    String[] f = record.split("\u001f", -1);
                    if (f.length >= 5) read.add(f);
                }
                read.sort((x, y) -> x[1].compareToIgnoreCase(y[1]));
                for (String[] m : read) kinds.computeIfAbsent(m[2].isEmpty() ? "other" : m[2], k -> new ArrayList<>()).add(m);
            }
            for (Map.Entry<String,List<String[]>> kind : kinds.entrySet())
                rows.page(kind.getKey(), "", out -> {
                    for (String[] m : kind.getValue())
                        out.action(m[1], m[0] + ", priority " + m[3] + (m[4].isEmpty() ? "" : "\n" + m[4]), () -> m[0], () -> {}).open = null;
                }).value = () -> Integer.toString(kind.getValue().size());
        }
    };
}
