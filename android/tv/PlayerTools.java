// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.content.Context;
import android.net.Uri;
import io.github.solosaftis.vlccraft.core.Media;
import io.github.solosaftis.vlccraft.core.Player;
import java.io.File;
import java.io.IOException;
import java.util.*;
import java.util.function.Consumer;

/** Library, network and casting entries of the playback menu. */
final class PlayerTools {
    /** Implemented by TV.java. */
    interface Host extends MediaActions.QueueHost {
        /** Null after playback ended. */
        Player player();
        List<Library.Entry> queue();
        int index();
        void show(String message);
        /** Opens the current item again at the same position. */
        void restart();
        /** Stops, then calls next with an action that resumes playback. */
        void leave(Consumer<Runnable> next);
    }
    private PlayerTools() {}

    static void menu(Hub hub, Host h, Map<String,Runnable> menu) {
        Library.Entry e = h.queue().isEmpty() ? null : h.queue().get(h.index());
        boolean platform = h.player().platformPlayback();
        if (e != null) {
            menu.put("Edit queue", () -> MediaActions.playing(hub, h.queue(), h.index(), h));
            if (!e.music) {
                menu.put("Add subtitle file", () -> pick(hub, h, e, true));
                menu.put("Add audio file", () -> pick(hub, h, e, false));
                if (!platform) menu.put("Find subtitles online", () -> Subtitles.search(hub, e, t -> add(hub, h, e, t)));
                if (SubtitleText.identify(Address.name(e.uri.toString())).season >= 0 || SubtitleText.identify(e.title).season >= 0)
                    menu.put("Queue other episodes", () -> episodes(hub, h, e));
            }
            menu.put("Media information", () -> info(hub, e));
        }
        if (!platform && !Cast.active()) menu.put(recording(h) ? "Stop recording" : "Record", () -> record(hub, h));
        menu.put("Cast   ·   " + Cast.label(), () -> Cast.show(hub, () -> { if (h.player() != null) h.restart(); }));
    }

    private static void keep(Hub hub, Library.Entry e, Tracks.Extra t) {
        String uri = e.uri.toString();
        if (Tracks.persistent(uri)) Tracks.add(hub.activity, uri, t);
        else hub.arguments(e.uri, ":input-slave=" + t.uri); // For this run only.
    }

    private static void add(Hub hub, Host h, Library.Entry e, Tracks.Extra t) {
        keep(hub, e, t);
        Player p = h.player();
        boolean same = p != null && !h.queue().isEmpty() && h.queue().get(h.index()) == e;
        if (same) hub.accessing(t.uri);
        h.show(!same ? "Subtitles saved" : Media.addTrack(p, t.subtitle, t.uri) ? "Subtitles added" : "Subtitles load when the video opens again");
    }

    private static void pick(Hub hub, Host h, Library.Entry e, boolean subtitle) {
        h.leave(again -> new Browser(hub).pick(subtitle, t -> { keep(hub, e, t); again.run(); }, again));
    }

    private static void info(Hub hub, Library.Entry e) {
        hub.background(() -> {
            Media.Result r = Info.read(hub, e.uri);
            List<String> rows = new ArrayList<>();
            for (int i = 0; i < r.meta.length; i++) if (i != 15 && i != 12 && r.meta[i] != null && !r.meta[i].isEmpty()) rows.add(Media.FIELDS[i] + "   ·   " + r.meta[i]);
            for (Map.Entry<String,String> x : r.extra.entrySet()) rows.add(x.getKey() + "   ·   " + x.getValue());
            int n = 0;
            for (String track : r.tracks) for (String line : track.split("\n"))
                rows.add(line.indexOf('\t') < 0 ? "Stream " + n++ + "   ·   " + line : "     " + line.replace("\t", "   ·   "));
            if (rows.isEmpty()) rows.add("No information available");
            return () -> Panel.report(hub.activity, "Media information", rows.toArray(new String[0]));
        });
    }

    /** The desktop's Episodes add-on: queue the rest of the series in order. */
    private static void episodes(Hub hub, Host h, Library.Entry e) {
        hub.background(() -> {
            String uri = e.uri.toString();
            List<Library.Entry> found = new ArrayList<>();
            List<SubtitleText.Identity> order = new ArrayList<>();
            SubtitleText.Identity own = SubtitleText.identify(e.uri.getScheme().equals("content") ? e.title : Address.name(uri));
            Map<Library.Entry,SubtitleText.Identity> ids = new HashMap<>();
            List<Library.Entry> all = new ArrayList<>();
            if ("file".equals(e.uri.getScheme())) {
                File[] files = new File(e.uri.getPath()).getParentFile().listFiles();
                if (files != null) for (File f : files) if (SubtitleText.video(f.getName())) all.add(new Library.Entry(Uri.fromFile(f), f.getName(), false));
            } else if (Address.share(uri) && Address.parent(uri) != null) {
                for (Media.Item i : Browser.list(hub, Address.parent(uri)).items)
                    if (i.type != Media.DIRECTORY && SubtitleText.video(Address.name(i.mrl))) all.add(new Library.Entry(Uri.parse(i.mrl), i.name, false));
            } else for (MediaIndex.Item i : MediaIndex.read(hub.activity, hub.marks.set("hidden")).videos) all.add(i.entry());
            for (Library.Entry x : all) {
                SubtitleText.Identity id = SubtitleText.identify(x.uri.getScheme().equals("content") ? x.title : Address.name(x.uri.toString()));
                if (id.season < 0 || !id.title.equalsIgnoreCase(own.title)) continue;
                ids.put(x, id);
                found.add(x);
            }
            found.sort(Comparator.comparingInt((Library.Entry x) -> ids.get(x).season).thenComparingInt(x -> ids.get(x).episode));
            int at = -1;
            for (int i = 0; i < found.size(); i++) if (found.get(i).uri.equals(e.uri)) at = i;
            int place = at;
            return () -> {
                if (h.player() == null || h.queue().isEmpty() || h.queue().get(h.index()) != e) return;
                if (place < 0 || found.size() < 2) { h.show("No other episodes found"); return; }
                found.set(place, e);
                h.queue().clear();
                h.queue().addAll(found);
                h.changed(place);
                h.show(found.size() - 1 + (found.size() == 2 ? " episode added" : " episodes added"));
            };
        });
    }

    // Recording

    private static File folder(Context c) {
        File base = c.getExternalFilesDir(null);
        File f = new File(base == null ? c.getFilesDir() : base, "Recordings");
        f.mkdirs();
        return f;
    }

    static final String FULL = "Less than 512 MB free. Recording not started.";
    static boolean room(File folder) { return folder.getUsableSpace() >= 512L << 20; }

    private static boolean recording(Host h) { return h.player() != null && h.player().command("recording").text.equals("1"); }

    private static void record(Hub hub, Host h) {
        boolean on = recording(h);
        if (h.player() == null) return;
        if (!on && !room(folder(hub.activity))) { h.show(FULL); return; }
        Player.Reply reply = h.player().command("record", on ? "off" : "on", folder(hub.activity).getPath());
        if (reply.status != 0) { h.show("Recording is not available for this source"); return; }
        h.show(on ? "Saving the recording…" : "Recording");
        if (on) hub.main.postDelayed(() -> { if (!recording(h)) save(hub, true); }, 1500);
    }

    /** The player closed. A recording started by any control is complete then. */
    static void ended(Hub hub) { save(hub, false); }

    private static void save(Hub hub, boolean say) {
        hub.background(() -> {
            File[] files = folder(hub.activity).listFiles(f -> f.isFile() && f.length() > 0);
            if (files == null || files.length == 0) return say ? () -> hub.toast("Nothing was recorded.") : null;
            String where = "";
            for (File f : files) {
                // Files opened through Android have a number instead of a name.
                File named = new File(f.getParentFile(), f.getName().replaceFirst("-fd_+[0-9]+-?", ""));
                if (!named.equals(f) && !named.exists() && f.renameTo(named)) f = named;
                where = Convert.publish(hub.activity, f, SubtitleText.audio(f.getName()));
            }
            String to = where;
            return () -> hub.toast("Recording saved to " + to);
        });
    }
}
