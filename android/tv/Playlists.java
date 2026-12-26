// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.content.*;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import android.text.TextUtils;
import java.io.*;
import java.text.DateFormat;
import java.util.*;
import org.json.*;

/**
 * Playlists of any media. The two older stores for indexed music and videos are read and edited
 * in place, so lists made in the earlier library page keep working there.
 */
final class Playlists {
    private static final String[] LEGACY = {"video_playlists", "music_playlists"};
    private final Hub hub;
    Playlists(Hub hub) { this.hub = hub; }

    static final class Saved {
        final PlaylistId id;
        Saved(PlaylistId id) { this.id = id; }
        long created, modified;
        Uri art;
        final List<Library.Entry> items = new ArrayList<>();
        final List<Long> durations = new ArrayList<>();
        void add(Library.Entry e, long ms) { items.add(e); durations.add(ms); }
        long total() { long t = 0; for (long d : durations) t += d; return t; }
    }

    private static SharedPreferences store(Context c, String name) { return c.getSharedPreferences(name, Context.MODE_PRIVATE); }

    static List<PlaylistId> names(Context c) {
        return PlaylistId.lists(store(c, "playlists").getAll().keySet(),
            store(c, LEGACY[0]).getAll().keySet(), store(c, LEGACY[1]).getAll().keySet());
    }

    private static SharedPreferences store(Context c, PlaylistId id) {
        return store(c, id.legacy < 0 ? "playlists" : LEGACY[id.legacy]);
    }

    static Saved read(Context c, PlaylistId id) {
        Saved p = new Saved(id);
        String body = store(c, id).getString(id.name, null);
        if (body == null) return p;
        if (id.legacy < 0) try {
            JSONObject o = new JSONObject(body);
            p.created = o.optLong("created");
            p.modified = o.optLong("modified");
            if (o.has("art")) p.art = Uri.parse(o.getString("art"));
            JSONArray rows = o.getJSONArray("items");
            for (int i = 0; i < rows.length(); i++) {
                JSONArray r = rows.getJSONArray(i);
                p.add(MediaActions.entry(r.getString(0), r.getString(1), r.getBoolean(2)), r.optLong(3));
            }
            return p;
        } catch (JSONException damaged) { p.items.clear(); p.durations.clear(); return p; }
        int k = id.legacy;
        Map<String,MediaIndex.Item> known = new HashMap<>();
        MediaIndex all = MediaIndex.read(c, Collections.emptySet());
        for (MediaIndex.Item i : k == 1 ? all.songs : all.videos) known.put(i.uri.toString(), i);
        for (String uri : TextUtils.split(body, "\n")) {
            MediaIndex.Item i = known.get(uri);
            p.add(i == null ? MediaActions.entry(uri, "Unavailable file", k == 1) : i.entry(), i == null ? 0 : i.duration);
        }
        return p;
    }

    static synchronized boolean write(Context c, Saved p) {
        p.modified = System.currentTimeMillis();
        boolean indexed = p.id.legacy >= 0 && p.art == null;
        for (Library.Entry e : p.items) indexed &= e.music == (p.id.legacy == 1) && "media".equals(e.uri.getAuthority());
        if (indexed) {
            List<String> ids = new ArrayList<>();
            for (Library.Entry e : p.items) ids.add(e.uri.toString());
            return store(c, LEGACY[p.id.legacy]).edit().putString(p.id.name, TextUtils.join("\n", ids)).commit();
        }
        // Moving a legacy list to the richer format must never replace another list.
        if (p.id.legacy >= 0 && store(c, "playlists").contains(p.id.name)) return false;
        try {
            JSONArray rows = new JSONArray();
            for (int i = 0; i < p.items.size(); i++) {
                Library.Entry e = p.items.get(i);
                rows.put(new JSONArray().put(e.uri.toString()).put(e.title).put(e.music).put(p.durations.get(i)));
            }
            JSONObject o = new JSONObject().put("created", p.created == 0 ? p.modified : p.created).put("modified", p.modified).put("items", rows);
            if (p.art != null) o.put("art", p.art.toString());
            if (!store(c, "playlists").edit().putString(p.id.name, o.toString()).commit()) return false;
        } catch (JSONException e) { return false; }
        if (p.id.legacy >= 0) store(c, LEGACY[p.id.legacy]).edit().remove(p.id.name).apply();
        p.id.legacy = -1;
        return true;
    }

    private static String nameError(Context c, String name, String current) {
        if (name.isEmpty()) return "Enter a name";
        if (!name.equals(current)) for (PlaylistId n : names(c)) if (n.name.equalsIgnoreCase(name)) return "This name is already in use";
        return null;
    }

    private static void ask(Hub hub, String title, String initial, String action, java.util.function.Consumer<String> done) {
        Ask.form(hub.activity, title, null, new Ask.Field[]{new Ask.Field("Playlist name", initial, Ask.TEXT)}, null, false, action,
            v -> nameError(hub.activity, v[0], action.equals("Rename") ? initial : null), (v, box) -> done.accept(v[0]), null);
    }

    static void create(Hub hub, String name, List<Library.Entry> items, List<Long> durations) {
        Saved p = new Saved(new PlaylistId(name, -1));
        for (int i = 0; i < items.size(); i++) p.add(items.get(i), durations == null ? 0 : durations.get(i));
        hub.toast(write(hub.activity, p) ? "Playlist saved   ·   " + name : "Could not save the playlist");
        if (hub.showing()) hub.reload();
    }

    private static synchronized boolean append(Context c, PlaylistId id, List<Library.Entry> items) {
        if (!store(c, id).contains(id.name)) return false;
        Saved p = read(c, id);
        for (Library.Entry e : items) p.add(e, 0);
        return write(c, p);
    }

    /** Add to playlist: a new one or an existing one. */
    static void choose(Hub hub, List<Library.Entry> items) {
        List<PlaylistId> names = names(hub.activity);
        String[] rows = new String[names.size() + 1];
        rows[0] = "New playlist…";
        for (int i = 0; i < names.size(); i++) rows[i+1] = names.get(i).label;
        Panel.show(hub.activity, "Add to playlist", rows, i -> {
            if (i == 0) { ask(hub, "New playlist", "", "Save", name -> create(hub, name, items, null)); return; }
            Screen origin = hub.top();
            PlaylistId id = names.get(i - 1);
            hub.playlistEdit(() -> {
                boolean ok = append(hub.activity, id, items);
                return () -> {
                    hub.toast(ok ? "Added to " + id.name : "Could not save the playlist");
                    if (ok && hub.showing() && hub.top() == origin) hub.reload();
                };
            });
        });
    }

    Screen list() {
        return new Screen("Playlists") {
            { empty = "Create a playlist to collect your favourite media."; }
            @Override void load() {
                for (PlaylistId name : names(hub.activity)) {
                    Saved p = read(hub.activity, name);
                    Row r = new Row(name.label, Catalog.count(p.items.size(), "item", "items") + (p.total() > 0 ? "   ·   " + Catalog.clock(p.total()) : ""),
                        () -> { hub.marks.visit("playlist", name.name); hub.open(one(name)); }).art(p.art != null ? p.art : cover(p), "≡");
                    r.menu = () -> options(name);
                    rows.add(r);
                }
                grid = hub.prefs().getBoolean("grid:playlists", false);
                tools.add(new Tool("New playlist", false, () -> ask(hub, "New playlist", "", "Save", name -> create(hub, name, Collections.emptyList(), null))));
                tools.add(new Tool("Import playlist", false, () -> new Browser(hub).playlist(Playlists.this::imported)));
                tools.add(new Tool(grid ? "List view" : "Grid view", false, () -> {
                    hub.prefs().edit().putBoolean("grid:playlists", !grid).apply();
                    hub.reload();
                }));
            }
        };
    }

    private static Uri cover(Saved p) {
        for (Library.Entry e : p.items) if ("media".equals(e.uri.getAuthority())) return e.uri;
        return null;
    }

    private void options(PlaylistId name) {
        Panel.show(hub.activity, name.label, new String[]{"Play", "Shuffle", "Add to queue", "Rename", "Properties", "Change thumbnail", "Export playlist", "Delete"}, i -> {
            if (i == 3) { rename(name); return; }
            if (i == 7) { remove(name); return; }
            hub.background(() -> {
                Saved p = read(hub.activity, name);
                return () -> {
                    List<Library.Entry> q = new ArrayList<>(p.items);
                    if (i <= 2 && q.isEmpty()) { hub.toast("This playlist is empty."); return; }
                    if (i == 1) Collections.shuffle(q);
                    if (i <= 1) hub.play(q, 0);
                    else if (i == 2) MediaActions.queue(hub, q);
                    else if (i == 4) properties(p);
                    else if (i == 5) thumbnail(p);
                    else export(hub, name.name, q, p.durations);
                };
            });
        });
    }

    private void rename(PlaylistId name) {
        ask(hub, "Rename playlist", name.name, "Rename", next -> hub.background(() -> {
            if (next.equals(name.name)) return null;
            SharedPreferences prefs = store(hub.activity, name);
            String body = prefs.getString(name.name, null);
            if (body == null || prefs.contains(next) || !prefs.edit().putString(next, body).remove(name.name).commit())
                return () -> hub.toast("Could not rename the playlist");
            return () -> {
                if (hub.top() != null && hub.top().title.equals(name.label)) hub.pop(); else hub.reload();
            };
        }));
    }

    private void remove(PlaylistId name) {
        Ask.confirm(hub.activity, "Delete “" + name.label + "”?", "Your media files will stay where they are.", "Delete", () -> {
            store(hub.activity, name).edit().remove(name.name).apply();
            if (hub.top() != null && hub.top().title.equals(name.label)) hub.pop(); else hub.reload();
        });
    }

    private void properties(Saved p) {
        int audio = 0, video = 0, missing = 0, unknown = 0;
        for (int i = 0; i < p.items.size(); i++) {
            if (p.items.get(i).music) audio++; else video++;
            if (p.items.get(i).title.equals("Unavailable file")) missing++;
            if (p.durations.get(i) == 0) unknown++;
        }
        List<String> rows = new ArrayList<>(Arrays.asList("Name   ·   " + p.id.name, "Files   ·   " + p.items.size(),
            "Video files   ·   " + video, "Audio files   ·   " + audio, "Duration   ·   " + Catalog.clock(p.total())));
        if (unknown > 0) rows.add("Unknown durations   ·   " + unknown);
        if (missing > 0) rows.add("Unavailable files   ·   " + missing);
        if (p.created > 0) rows.add("Created   ·   " + DateFormat.getDateTimeInstance().format(new Date(p.created)));
        if (p.modified > 0) rows.add("Modified   ·   " + DateFormat.getDateTimeInstance().format(new Date(p.modified)));
        rows.add("Source   ·   " + (p.id.legacy >= 0 ? "Library page playlist" : "Saved in VLCCraft"));
        Panel.report(hub.activity, "Playlist details", rows.toArray(new String[0]));
    }

    private void thumbnail(Saved p) {
        List<Uri> covers = new ArrayList<>();
        List<String> names = new ArrayList<>();
        names.add("Automatic");
        for (Library.Entry e : p.items) if ("media".equals(e.uri.getAuthority()) && covers.size() < 50) { covers.add(e.uri); names.add(e.title); }
        Panel.show(hub.activity, "Use the picture of", names.toArray(new String[0]), i -> {
            p.art = i == 0 ? null : covers.get(i - 1);
            hub.toast(write(hub.activity, p) ? "Thumbnail changed" : "Could not save the playlist");
            hub.reload();
        });
    }

    Screen one(PlaylistId name) {
        return new Screen(name.label) {
            { empty = "This playlist is empty. Hold OK on media and choose Add to playlist."; }
            @Override void load() {
                Saved p = read(hub.activity, name);
                for (int i = 0; i < p.items.size(); i++) {
                    int at = i;
                    Library.Entry e = p.items.get(i);
                    rows.add(new Row(e.title, p.durations.get(i) > 0 ? Catalog.clock(p.durations.get(i)) : "", () -> hub.play(p.items, at))
                        .art("media".equals(e.uri.getAuthority()) ? e.uri : null, e.music ? "♪" : "▶").menu(() -> item(p, at)));
                }
                if (!p.items.isEmpty()) {
                    tools.add(new Tool("Play", false, () -> hub.play(p.items, 0)));
                    tools.add(new Tool("Shuffle", false, () -> { List<Library.Entry> q = new ArrayList<>(p.items); Collections.shuffle(q); hub.play(q, 0); }));
                    tools.add(new Tool("Sort", false, () -> Panel.show(hub.activity, "Sort playlist", new String[]{"Title A-Z", "Title Z-A", "Reverse order"}, i -> sort(p, i))));
                }
                tools.add(new Tool("Add files", false, () -> new Browser(hub).add(items -> hub.playlistEdit(() -> {
                    boolean ok = append(hub.activity, name, items);
                    return () -> {
                        hub.toast(ok ? Catalog.count(items.size(), "file added", "files added") : "Could not save the playlist");
                        if (ok && hub.showing() && hub.top() == this) hub.reload();
                    };
                }))));
                tools.add(new Tool("Options", false, () -> options(name)));
                status = "OK   Play     ·     Hold OK   Move or remove";
            }
        };
    }

    private void sort(Saved p, int by) {
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < p.items.size(); i++) order.add(i);
        if (by < 2) order.sort(Comparator.comparing(i -> p.items.get(i).title, String.CASE_INSENSITIVE_ORDER));
        if (by > 0) Collections.reverse(order);
        List<Library.Entry> items = new ArrayList<>();
        List<Long> durations = new ArrayList<>();
        for (int i : order) { items.add(p.items.get(i)); durations.add(p.durations.get(i)); }
        p.items.clear(); p.items.addAll(items);
        p.durations.clear(); p.durations.addAll(durations);
        save(p);
    }
    private void save(Saved p) {
        if (!write(hub.activity, p)) hub.toast("Could not save the playlist");
        hub.reload();
    }

    private void item(Saved p, int at) {
        Panel.show(hub.activity, p.items.get(at).title, new String[]{"Play from here", "Move earlier", "Move later", "Move to the start", "Move to the end", "Remove from playlist", "Properties and metadata"}, i -> {
            if (i == 0) { hub.play(p.items, at); return; }
            if (i == 6) { hub.open(new Info(hub).screen(p.items.get(at))); return; }
            int selected;
            if (i == 5) { selected = QueueOps.removeSelected(p.items, at); p.durations.remove(at); }
            else {
                int to = i == 1 ? at - 1 : i == 2 ? at + 1 : i == 3 ? 0 : p.items.size();
                selected = QueueOps.move(p.items, at, at, to);
                QueueOps.move(p.durations, -1, at, to);
            }
            if (write(hub.activity, p)) hub.reloadAt(selected);
            else { hub.toast("Could not save the playlist"); hub.reload(); }
        });
    }

    // Files

    void imported(String name, PlaylistFiles.Listing list) {
        if (list.tracks.isEmpty()) { hub.toast("This playlist has no entries that can be opened on this device."); return; }
        List<Library.Entry> items = new ArrayList<>();
        List<Long> durations = new ArrayList<>();
        for (PlaylistFiles.Track t : list.tracks) {
            // Never keep a password that came with a playlist.
            Address a = Address.parse(t.uri);
            String uri = a == null ? t.uri : a.uri;
            if (a != null && a.user != null) Logins.remember(a.uri, a.user, a.password);
            items.add(MediaActions.entry(uri, t.title, SubtitleText.audio(Address.name(uri))));
            durations.add(t.durationMs);
        }
        String base = list.title.isEmpty() ? SubtitleText.base(name) : list.title, free = base;
        List<PlaylistId> used = names(hub.activity);
        for (int n = 2; ; n++) {
            boolean taken = false;
            for (PlaylistId u : used) taken |= u.name.equalsIgnoreCase(free);
            if (!taken) break;
            free = base + " " + n;
        }
        create(hub, free, items, durations);
    }

    static void export(Hub hub, String name, List<Library.Entry> items) { export(hub, name, items, null); }

    private static void export(Hub hub, String name, List<Library.Entry> items, List<Long> durations) {
        String[] formats = {"m3u8", "xspf", "pls"};
        Panel.show(hub.activity, "Export playlist", new String[]{"M3U8", "XSPF", "PLS"}, i -> hub.background(() -> {
            PlaylistFiles.Listing list = new PlaylistFiles.Listing();
            list.title = name;
            for (int k = 0; k < items.size(); k++)
                list.tracks.add(new PlaylistFiles.Track(location(hub.activity, items.get(k).uri), items.get(k).title, durations == null ? 0 : durations.get(k)));
            String file = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_") + "." + formats[i];
            String where = write(hub.activity, file, PlaylistFiles.write(list, formats[i]));
            return () -> hub.toast("Saved to " + where);
        }));
    }

    /** File paths work in other players, Android's content addresses do not. */
    private static String location(Context c, Uri uri) {
        if (!"media".equals(uri.getAuthority())) return uri.toString();
        String path = Info.path(c, uri);
        return path == null ? uri.toString() : "file://" + PlaylistFiles.encodePath(path);
    }

    private static String write(Context c, String name, byte[] body) throws IOException {
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues v = new ContentValues();
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            v.put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream");
            v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/VLCCraft");
            Uri row = c.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
            if (row == null) throw new Hub.Problem("Could not create the playlist file.");
            try (OutputStream out = c.getContentResolver().openOutputStream(row)) { out.write(body); }
            catch (IOException | RuntimeException e) { c.getContentResolver().delete(row, null, null); throw new Hub.Problem("Could not write the playlist file."); }
            return "Download/VLCCraft/" + name;
        }
        File folder = c.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS);
        if (folder == null) throw new Hub.Problem("Storage is not available.");
        try (OutputStream out = new FileOutputStream(new File(folder, name))) { out.write(body); }
        return "the app folder, Documents/" + name;
    }
}
