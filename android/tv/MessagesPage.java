// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;
import io.github.solosaftis.vlccraft.core.Engine;
import java.io.*;
import java.text.SimpleDateFormat;
import java.util.*;

/** The engine's messages, for finding out why something does not play. */
final class MessagesPage implements SettingsPage {
    private static final String[] LEVELS = {"Errors", "Errors, warnings and information", "Everything, for debugging"};
    private static final String[] NAMES = {"Error", "Warning", "Info", "Debug"};
    private static final java.util.concurrent.ExecutorService logs = java.util.concurrent.Executors.newSingleThreadExecutor();
    private static volatile int filter = 3;
    private static volatile String find = "";

    @Override public String category() { return GENERAL; }
    @Override public String title() { return "Messages"; }

    /** Before playback, and after a change. */
    static void apply(android.content.Context a) {
        android.content.Context app = a.getApplicationContext();
        logs.execute(() -> configure(app));
    }

    private static void configure(android.content.Context a) {
        AppSettings s = AppSettings.of(a);
        File folder = s.logFile() ? a.getExternalFilesDir("Logs") : null;
        String path = folder == null || !folder.isDirectory() && !folder.mkdirs() ? null
            : new File(folder, s.logHtml() ? "vlccraft-log.html" : "vlccraft-log.txt").getPath();
        try { Engine.configureLog(s.logLevel(), path, s.logHtml()); } catch (LinkageError ignored) {}
    }

    @Override public void rows(Activity a, SettingsRows rows) {
        AppSettings s = AppSettings.of(a);
        rows.page("Show messages", "What the player reported since VLCCraft started.", MessagesPage::messages).keywords("log console");
        rows.choice("Detail", "Debugging makes playback slightly slower.", LEVELS, s::logLevel, v -> { s.set("log_level", v); apply(a); }, 1)
            .engine("verbose").keywords("log verbosity");
        rows.toggle("Write messages to a file", "In VLCCraft's Logs folder, up to 8 MB. Messages can hold file names and addresses.",
            s::logFile, v -> { s.set("log_file", v); apply(a); }, false).engine("file-logging").keywords("log");
        rows.choice("File format", "", new String[]{"Text", "HTML"}, () -> s.logHtml() ? 1 : 0, v -> { s.set("log_html", v == 1); apply(a); }, 0)
            .engine("logmode").enabled(s::logFile);
    }

    private static List<String[]> entries() {
        List<String[]> result = new ArrayList<>();
        String needle = find.toLowerCase(Locale.ROOT);
        for (String record : Engine.log(0).split("\u001e")) {
            String[] f = record.split("\u001f", -1);
            if (f.length < 5 || Integer.parseInt(f[2]) > filter) continue;
            if (needle.isEmpty() || (f[3] + ": " + f[4]).toLowerCase(Locale.ROOT).contains(needle)) result.add(f);
        }
        return result;
    }

    private static String line(String[] f, SimpleDateFormat time) {
        return time.format(new Date(Long.parseLong(f[1]))) + "   " + NAMES[Integer.parseInt(f[2])] + "   " + f[3] + ": " + f[4];
    }

    private static void messages(SettingsRows out) {
        List<String[]> list = out.searching ? Collections.emptyList() : entries();
        SimpleDateFormat time = new SimpleDateFormat("HH:mm:ss", Locale.ROOT);
        out.action("Refresh", "", out.searching ? null : () -> list.size() + " messages", null).open = SettingsScreen::refresh;
        out.choice("Show", "", new String[]{"Errors", "Errors and warnings", "Without debug messages", "Everything"}, () -> filter, v -> filter = v, 3).reset = null;
        out.text("Find", "Part of a message or module name.", () -> find, v -> { find = v.trim(); return null; }, "", false).reset = null;
        out.action("Save a copy", "In VLCCraft's Logs folder.", null, null).open = screen ->
            screen.file(() -> save(screen.activity, out.searching ? entries() : list), screen::toast);
        out.action("Clear", "", null, null).open = screen -> { Engine.clearLog(); screen.refresh(); };
        if (out.searching) return;
        out.heading("Newest first");
        if (list.isEmpty()) out.note("No messages. Play something first.");
        for (int i = list.size() - 1; i >= Math.max(0, list.size() - 500); i--) out.note(line(list.get(i), time));
    }

    private static String save(Activity a, List<String[]> list) {
        File folder = a.getExternalFilesDir("Logs");
        if (folder == null || !folder.isDirectory() && !folder.mkdirs()) return "Storage is not available.";
        String name = "messages-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date()) + ".txt";
        SimpleDateFormat time = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT);
        try (Writer out = new OutputStreamWriter(new FileOutputStream(new File(folder, name)), "UTF-8")) {
            for (String[] f : list) out.write(line(f, time) + "\n");
            return "Saved as " + name;
        } catch (IOException e) { return "The messages could not be saved."; }
    }
}
