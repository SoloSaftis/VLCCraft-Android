// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.*;
import android.os.storage.*;
import io.github.solosaftis.vlccraft.core.Media;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** Folders on this device, USB storage and the network. Plays media or picks a file for another page. */
final class Browser {
    private enum Mode { PLAY, IMAGE, SUBTITLE, AUDIO, PLAYLIST, ADD }
    interface PlaylistPicked { void accept(String name, PlaylistFiles.Listing list); }

    private final Hub hub;
    private Mode mode = Mode.PLAY;
    private Consumer<Tracks.Extra> track;
    private Consumer<List<Library.Entry>> files;
    private PlaylistPicked playlist;
    private Screen first;

    Browser(Hub hub) { this.hub = hub; }

    private static SharedPreferences shares(Context c) { return c.getSharedPreferences("shares", Context.MODE_PRIVATE); }

    void pick(boolean subtitle, Consumer<Tracks.Extra> done) {
        mode = subtitle ? Mode.SUBTITLE : Mode.AUDIO;
        track = done;
        hub.open(root());
    }
    /** The same, from playback. cancelled runs when nothing was chosen. */
    void pick(boolean subtitle, Consumer<Tracks.Extra> done, Runnable cancelled) {
        mode = subtitle ? Mode.SUBTITLE : Mode.AUDIO;
        track = done;
        hub.over(root(), cancelled);
    }
    private Consumer<Uri> image;
    void image(Consumer<Uri> done) { mode = Mode.IMAGE; image = done; hub.open(root()); }
    private void selectedImage(Uri uri) { hub.unwind(first); image.accept(uri); }

    void playlist(PlaylistPicked done) { mode = Mode.PLAYLIST; playlist = done; hub.open(root()); }
    void add(Consumer<List<Library.Entry>> done) { mode = Mode.ADD; files = done; hub.open(root()); }

    private String title() {
        switch (mode) {
            case IMAGE: return "Choose artwork";
            case SUBTITLE: return "Choose a subtitle file";
            case AUDIO: return "Choose an audio file";
            case PLAYLIST: return "Choose a playlist file";
            case ADD: return "Choose files to add";
            default: return "Network and folders";
        }
    }
    private boolean wanted(String name) {
        switch (mode) {
            case IMAGE: return ArtRules.image(name);
            case SUBTITLE: return SubtitleText.subtitle(name);
            case AUDIO: return SubtitleText.audio(name);
            case PLAYLIST: return PlaylistFiles.supported(name);
            default: return SubtitleText.video(name) || SubtitleText.audio(name) || PlaylistFiles.supported(name);
        }
    }

    // First page

    Screen root() {
        Map<String,Media.Item> found = Collections.synchronizedMap(new LinkedHashMap<>());
        first = new Screen(title()) {
            boolean queued;
            int visit = -1;
            private void row(String section, String name, String detail, String symbol, Runnable open, Runnable menu) {
                Row r = new Row(name, detail, open).art(null, symbol).menu(menu);
                r.section = section;
                rows.add(r);
            }
            @Override void load() {
                for (File f : volumes()) {
                    boolean own = f.getPath().contains("/Android/data/");
                    row("This device", own ? "VLCCraft files" : f.getPath().equals(Environment.getExternalStorageDirectory().getPath()) ? "Device storage" : f.getName(),
                        f.getPath(), "▤", () -> local(f), null);
                }
                row("This device", "System file picker", "Files from Android and other apps", "▤", Browser.this::system, null);
                if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager())
                    row("This device", "Allow access to all files", "Needed for subtitles, playlists and disc images outside VLCCraft's folder", "⚿", Browser.this::allFiles, null);
                if (mode == Mode.IMAGE) return;
                Map<String,String> saved = new TreeMap<>();
                for (Map.Entry<String,?> e : shares(hub.activity).getAll().entrySet()) saved.put(e.getKey(), String.valueOf(e.getValue()));
                for (Map.Entry<String,String> s : saved.entrySet())
                    row("Saved places", s.getValue(), s.getKey(), "◫", () -> open(s.getKey(), s.getValue()), () -> savedMenu(s.getKey(), s.getValue()));
                row("Network", "Add network share", "SMB, NFS, SFTP, FTP or WebDAV", "+", Browser.this::addShare, null);
                synchronized (found) {
                    for (Media.Item i : found.values())
                        row("Found on this network", i.name, kind(i.mrl), "◫", () -> open(i.mrl, i.name), () -> foundMenu(i));
                }
                tools.add(new Tool("Search network again", false, () -> { found.clear(); visit = -1; hub.reload(); }));
                if (!Secrets.list(hub.activity).isEmpty()) tools.add(new Tool("Saved logins", false, Browser.this::logins));
                if (visit != hub.visits) {
                    visit = hub.visits;
                    Screen self = this;
                    hub.multicast(true);
                    Media media = hub.media();
                    media.stopDiscovery();
                    media.discover(i -> {
                        if (i.mrl.isEmpty() || found.put(i.mrl, i) != null) return;
                        // Servers arrive in bursts.
                        hub.main.post(() -> {
                            if (queued) return;
                            queued = true;
                            hub.main.postDelayed(() -> { queued = false; if (hub.top() == self && hub.showing()) hub.reload(); }, 700);
                        });
                    });
                }
                status = "Searching the network for media servers and shares";
            }
            @Override void closed() {
                if (mode == Mode.IMAGE) return;
                hub.multicast(false);
                hub.background(() -> { hub.media().stopDiscovery(); return null; });
            }
        };
        return first;
    }

    private static String kind(String mrl) {
        String s = Address.scheme(mrl);
        switch (s) {
            case "upnp": case "upnps": return "UPnP / DLNA media server";
            case "smb": case "cifs": return "Windows share (SMB)";
            case "nfs": return "NFS";
            case "sftp": return "SFTP";
            case "ftp": case "ftps": return "FTP";
            default: return s.toUpperCase(Locale.ROOT);
        }
    }

    private List<File> volumes() {
        Set<File> out = new LinkedHashSet<>();
        File shared = Environment.getExternalStorageDirectory();
        if (shared.canRead() && shared.listFiles() != null) out.add(shared);
        String suffix = "/Android/data/" + hub.activity.getPackageName() + "/files";
        if (Build.VERSION.SDK_INT >= 30)
            for (StorageVolume v : hub.activity.getSystemService(StorageManager.class).getStorageVolumes())
                if (v.isRemovable() && v.getDirectory() != null && v.getDirectory().canRead()) out.add(v.getDirectory());
        for (File f : hub.activity.getExternalFilesDirs(null)) {
            if (f == null) continue;
            if (Build.VERSION.SDK_INT < 30 && f.getPath().endsWith(suffix)) {
                File mount = new File(f.getPath().substring(0, f.getPath().length() - suffix.length()));
                if (mount.canRead() && mount.listFiles() != null) out.add(mount);
            }
            out.add(f);
        }
        return new ArrayList<>(out);
    }

    private void allFiles() {
        Intent i = new Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + hub.activity.getPackageName()));
        if (!hub.ask(i, data -> hub.reload()))
            hub.toast("This device has no settings page for file access. Use the system file picker or a network share.");
    }

    private void system() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        if (mode == Mode.IMAGE) i.setType("image/*");
        if (mode == Mode.ADD) i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        if (!hub.ask(i, data -> { if (data != null) document(data); })) hub.toast("This device has no system file picker.");
    }

    private void document(Intent data) {
        List<Uri> uris = new ArrayList<>();
        if (data.getClipData() != null) for (int i = 0; i < data.getClipData().getItemCount(); i++) uris.add(data.getClipData().getItemAt(i).getUri());
        else if (data.getData() != null) uris.add(data.getData());
        if (uris.isEmpty()) return;
        if (mode == Mode.IMAGE) {
            Uri u = uris.get(0);
            if (u != null && "content".equals(u.getScheme())) selectedImage(u);
            else hub.toast("Choose an image from a document provider.");
            return;
        }
        if (mode == Mode.PLAY || mode == Mode.ADD) for (Uri u : uris) {
            try { hub.activity.getContentResolver().takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION); }
            catch (SecurityException ignored) {}
        }
        hub.background(() -> {
            Uri u = uris.get(0);
            String name = MediaTitle.resolve(hub.activity, u, "File");
            if (mode == Mode.SUBTITLE || mode == Mode.AUDIO) {
                Tracks.Extra t = Tracks.copy(hub.activity, u, name, mode == Mode.SUBTITLE);
                return () -> picked(t);
            }
            if (mode == Mode.PLAYLIST || PlaylistFiles.supported(name)) {
                PlaylistFiles.Listing list = local(u, null);
                return () -> listing(name, list);
            }
            List<Library.Entry> items = new ArrayList<>();
            for (Uri each : uris) {
                String title = MediaTitle.resolve(hub.activity, each, "File"), mime = hub.activity.getContentResolver().getType(each);
                items.add(new Library.Entry(each, title, mime != null && mime.startsWith("audio/")));
            }
            return () -> chosen(items);
        });
    }

    private void picked(Tracks.Extra t) { hub.unwind(first); track.accept(t); }
    private void chosen(List<Library.Entry> items) {
        if (mode == Mode.PLAY) hub.play(items, 0);
        else { files.accept(items); }
    }
    private void listing(String name, PlaylistFiles.Listing list) {
        if (mode == Mode.PLAYLIST) { hub.unwind(first); playlist.accept(name, list); return; }
        List<Library.Entry> items = new ArrayList<>();
        for (PlaylistFiles.Track t : list.tracks) {
            Address a = Address.parse(t.uri);
            if (a != null && a.user != null) Logins.remember(a.uri, a.user, a.password);
            String uri = a == null ? t.uri : a.uri;
            items.add(MediaActions.entry(uri, t.title, SubtitleText.audio(Address.name(uri))));
        }
        if (items.isEmpty()) hub.toast("This playlist has no entries that can be opened on this device.");
        else chosen(items);
    }

    private PlaylistFiles.Listing local(Uri uri, String base) throws IOException {
        try (InputStream in = hub.activity.getContentResolver().openInputStream(uri)) {
            if (in == null) throw new Hub.Problem("Could not read this playlist.");
            return PlaylistFiles.read(Artwork.bytes(in, 16 << 20), base);
        }
    }

    // Local folders

    private void local(File folder) {
        if (mode == Mode.PLAY && (new File(folder, "VIDEO_TS").isDirectory() || new File(folder, "BDMV").isDirectory()) && hub.host.disc(folder)) return;
        // The shared storage folder itself is called 0.
        String name = folder.equals(Environment.getExternalStorageDirectory()) ? "Device storage" : folder.getName();
        hub.open(new Screen(name) {
            { empty = "No matching files in this folder. Android can hide other file types until all files access is allowed."; }
            @Override void load() throws IOException {
                File[] all = folder.listFiles();
                if (all == null) throw new Hub.Problem("VLCCraft cannot read this folder.");
                List<File> media = new ArrayList<>(), folders = new ArrayList<>();
                long bytes = 0;
                for (File f : all) {
                    if (f.isHidden()) continue;
                    if (f.isDirectory()) folders.add(f);
                    else if (wanted(f.getName())) { media.add(f); bytes += f.length(); }
                }
                int order = order(this, true);
                Comparator<File> by = Comparator.comparing(File::getName, NATURAL);
                folders.sort(by);
                media.sort(order == 1 ? by.reversed() : order == 2 ? Comparator.comparingLong(f -> -f.lastModified()) : order == 3 ? Comparator.comparingLong(f -> -f.length()) : by);
                for (File f : folders) rows.add(new Row(f.getName(), "Folder", () -> local(f)).art(null, "▤").menu(() -> placeMenu(Uri.fromFile(f).toString(), f.getName())));
                List<Library.Entry> queue = new ArrayList<>();
                for (File f : media) if (!special(f.getName())) queue.add(new Library.Entry(Uri.fromFile(f), f.getName(), SubtitleText.audio(f.getName())));
                int at = 0;
                for (File f : media) {
                    Uri uri = Uri.fromFile(f);
                    int position = special(f.getName()) ? -1 : at++;
                    Row r = new Row(f.getName(), Catalog.size(f.length()), () -> file(f, queue, position))
                        .art(SubtitleText.video(f.getName()) && !special(f.getName()) ? uri : null, symbol(f.getName())).mark(hub.marks.watched(uri.toString()));
                    if (mode == Mode.IMAGE) r.art(uri, "▧");
                    if (position >= 0 && mode == Mode.PLAY) r.menu(() -> MediaActions.media(hub, queue, position, null, null));
                    rows.add(r);
                }
                if (mode == Mode.ADD && !queue.isEmpty()) tools.add(new Tool("Add all " + queue.size(), false, () -> chosen(queue)));
                if (mode == Mode.PLAY) tools.add(new Tool("Save this place", false, () -> save(Uri.fromFile(folder).toString(), folder.getName())));
                status = Catalog.count(folders.size(), "folder", "folders") + "   ·   " + Catalog.count(media.size(), "file", "files") + "   ·   " + Catalog.size(bytes);
            }
        });
    }

    /** "Episode 10" after "Episode 9". */
    static final Comparator<String> NATURAL = (a, b) -> {
        int i = 0, j = 0;
        while (i < a.length() && j < b.length()) {
            char x = a.charAt(i), y = b.charAt(j);
            if (Character.isDigit(x) && Character.isDigit(y)) {
                int p = i, q = j;
                while (p < a.length() && a.charAt(p) == '0') p++;
                while (q < b.length() && b.charAt(q) == '0') q++;
                i = p; j = q;
                while (i < a.length() && Character.isDigit(a.charAt(i))) i++;
                while (j < b.length() && Character.isDigit(b.charAt(j))) j++;
                int c = i - p != j - q ? (i - p) - (j - q) : a.substring(p, i).compareTo(b.substring(q, j));
                if (c != 0) return c;
            } else {
                int c = Character.compare(Character.toLowerCase(x), Character.toLowerCase(y));
                if (c != 0) return c;
                i++; j++;
            }
        }
        return (a.length() - i) - (b.length() - j);
    };

    private int order(Screen s, boolean dates) {
        FolderOrder order = new FolderOrder(dates, hub.prefs().getInt("sort:files", 0));
        s.tools.add(new Screen.Tool("Sort   ·   " + order.label(), false, () ->
            Panel.showAt(hub.activity, "Sort options", order.labels(), order.selected, i -> {
                hub.prefs().edit().putInt("sort:files", order.value(i)).apply();
                hub.reloadTop();
            })));
        return order.value(order.selected);
    }
    private boolean special(String name) { return PlaylistFiles.supported(name) || name.toLowerCase(Locale.ROOT).endsWith(".iso"); }
    private static String symbol(String name) {
        return PlaylistFiles.supported(name) ? "≡" : SubtitleText.audio(name) ? "♪" : SubtitleText.subtitle(name) ? "T" : "▶";
    }

    private void file(File f, List<Library.Entry> queue, int at) {
        if (mode == Mode.IMAGE) { selectedImage(Uri.fromFile(f)); return; }
        if (mode == Mode.SUBTITLE || mode == Mode.AUDIO) {
            picked(new Tracks.Extra("file://" + PlaylistFiles.encodePath(f.getPath()), f.getName(), mode == Mode.SUBTITLE));
        } else if (PlaylistFiles.supported(f.getName())) {
            hub.background(() -> {
                PlaylistFiles.Listing list = local(Uri.fromFile(f), "file://" + PlaylistFiles.encodePath(f.getPath()));
                return () -> listing(f.getName(), list);
            });
        } else if (at < 0) {
            if (mode == Mode.ADD || !hub.host.disc(f)) chosen(Collections.singletonList(new Library.Entry(Uri.fromFile(f), f.getName(), false)));
        } else if (mode == Mode.ADD) chosen(Collections.singletonList(queue.get(at)));
        else hub.play(queue, at);
    }

    // Network folders

    /** Blocks until VLC has listed the location. */
    static Media.Result list(Hub hub, String mrl) throws IOException {
        CountDownLatch done = new CountDownLatch(1);
        Media.Result[] result = {null};
        LoginRequests.Request access = hub.logins.opening(mrl);
        hub.media().parse(mrl, -1, true, null, r -> { Logins.closed(access); result[0] = r; done.countDown(); });
        try { done.await(); }
        catch (InterruptedException e) { hub.media().cancel(); throw new InterruptedIOException(); }
        return result[0];
    }

    private void open(String mrl, String name) {
        if (mrl.startsWith("file:")) { local(new File(Uri.parse(mrl).getPath())); return; }
        hub.open(new Screen(name) {
            { empty = "No matching files in this folder."; }
            @Override void load() throws IOException {
                Media.Result r = list(hub, mrl);
                if (!r.ok && r.items.isEmpty()) throw new Hub.Problem("Could not open this location. Check the address, login and connection.");
                boolean autoSubtitles = EngineOptions.autoSubtitles(hub.activity);
                List<Media.Item> media = new ArrayList<>(), folders = new ArrayList<>(), subtitles = new ArrayList<>();
                for (Media.Item i : r.items) {
                    boolean upnp = !mrl.contains("://") || mrl.startsWith("upnp");
                    String file = upnp ? i.name : Address.name(i.mrl);
                    if (file.startsWith(".") || i.mrl.isEmpty()) continue;
                    if (i.type == Media.DIRECTORY) folders.add(i);
                    else {
                        if (autoSubtitles && SubtitleText.subtitle(file)) subtitles.add(i);
                        // Media servers list titles without file extensions.
                        if (wanted(file) || (upnp && (mode == Mode.PLAY || mode == Mode.ADD))) media.add(i);
                    }
                }
                int order = order(this, false);
                Comparator<Media.Item> by = Comparator.comparing(i -> i.name, NATURAL);
                if (!mrl.startsWith("upnp")) folders.sort(by);
                if (!mrl.startsWith("upnp") || order > 0)
                    media.sort(order == 1 ? by.reversed() : order == 3 ? Comparator.comparingLong(i -> -i.size) : by);
                for (Media.Item i : folders) rows.add(new Row(i.name, "Folder", () -> open(i.mrl, i.name)).art(picture(i), "▤").menu(() -> placeMenu(i.mrl, i.name)));
                List<Library.Entry> queue = new ArrayList<>();
                Map<String,List<String>> sidecars = new HashMap<>();
                for (Media.Item i : media) if (!PlaylistFiles.supported(i.name)) {
                    queue.add(new Library.Entry(Uri.parse(i.mrl), i.name, SubtitleText.audio(Address.name(i.mrl))));
                    for (Media.Item s : subtitles) if (SubtitleText.belongs(Address.name(i.mrl), Address.name(s.mrl)) && !s.mrl.toLowerCase(Locale.ROOT).endsWith(".idx"))
                        sidecars.computeIfAbsent(i.mrl, k -> new ArrayList<>()).add(s.mrl);
                }
                hub.main.post(() -> hub.sidecars.putAll(sidecars));
                int at = 0;
                for (Media.Item i : media) {
                    int position = PlaylistFiles.supported(i.name) ? -1 : at++;
                    long resume = hub.marks.position(i.mrl);
                    String detail = (i.durationMs > 0 ? Catalog.clock(i.durationMs) : "") + (i.size > 0 ? (i.durationMs > 0 ? "   ·   " : "") + Catalog.size(i.size) : "")
                        + (resume > 0 ? "   ·   Resume at " + Catalog.clock(resume) : "");
                    Row row = new Row(i.name, detail, () -> remote(i, queue, position)).art(picture(i), symbol(i.name)).mark(hub.marks.watched(i.mrl));
                    if (position >= 0 && mode == Mode.PLAY) row.menu(() -> MediaActions.media(hub, queue, position, null, null));
                    rows.add(row);
                }
                if (mode == Mode.ADD && !queue.isEmpty()) tools.add(new Tool("Add all " + queue.size(), false, () -> chosen(queue)));
                if (mode == Mode.PLAY && !shares(hub.activity).contains(mrl)) tools.add(new Tool("Save this place", false, () -> save(mrl, name)));
                tools.add(new Tool("Refresh", false, hub::reload));
                status = Catalog.count(folders.size(), "folder", "folders") + "   ·   " + Catalog.count(media.size(), "file", "files");
            }
        });
    }
    private static Uri picture(Media.Item i) {
        return i.artwork != null && i.artwork.matches("https?://.*") ? Uri.parse(i.artwork) : null;
    }

    private void remote(Media.Item i, List<Library.Entry> queue, int at) {
        if (mode == Mode.SUBTITLE || mode == Mode.AUDIO) picked(new Tracks.Extra(i.mrl, i.name, mode == Mode.SUBTITLE));
        else if (at < 0) hub.background(() -> {
            // VLC reads the playlist over the same connection and login.
            PlaylistFiles.Listing list = expand(hub, i.mrl);
            return () -> listing(i.name, list);
        });
        else if (mode == Mode.ADD) chosen(Collections.singletonList(queue.get(at)));
        else hub.play(queue, at);
    }

    static PlaylistFiles.Listing expand(Hub hub, String mrl) throws IOException {
        Media.Result r = list(hub, mrl);
        PlaylistFiles.Listing list = new PlaylistFiles.Listing();
        list.title = r.meta[0] == null ? "" : r.meta[0];
        for (Media.Item x : r.items) list.tracks.add(new PlaylistFiles.Track(x.mrl, x.name, x.durationMs));
        return list;
    }

    // Places

    private void save(String uri, String name) {
        Ask.text(hub.activity, "Save this place", "Name", name, Ask.TEXT, "Save", value -> {
            shares(hub.activity).edit().putString(uri, value.isEmpty() ? name : value).apply();
            hub.toast("Saved. Find it under Network and folders.");
            hub.reload();
        });
    }
    private void placeMenu(String uri, String name) {
        Panel.show(hub.activity, name, new String[]{"Open", "Save this place", "Play all", "Add to playlist"}, i -> {
            if (i == 0) open(uri, name);
            else if (i == 1) save(uri, name);
            else hub.background(() -> {
                List<Library.Entry> all = new ArrayList<>();
                gather(uri, all, 0);
                return () -> {
                    if (all.isEmpty()) hub.toast("No media files in this folder.");
                    else if (i == 2) hub.play(all, 0);
                    else Playlists.choose(hub, all);
                };
            });
        });
    }
    /** All media below a folder, bounded so that a whole NAS cannot stall the app. */
    private void gather(String uri, List<Library.Entry> out, int depth) throws IOException {
        if (depth > 6 || out.size() >= 2000) return;
        if (uri.startsWith("file:")) {
            File[] all = new File(Uri.parse(uri).getPath()).listFiles();
            if (all == null) return;
            Arrays.sort(all, Comparator.comparing(File::getName, NATURAL));
            for (File f : all) {
                if (f.isHidden()) continue;
                if (f.isDirectory()) gather(Uri.fromFile(f).toString(), out, depth + 1);
                else if (!special(f.getName()) && (SubtitleText.audio(f.getName()) || SubtitleText.video(f.getName())))
                    out.add(new Library.Entry(Uri.fromFile(f), f.getName(), SubtitleText.audio(f.getName())));
            }
            return;
        }
        List<Media.Item> items = list(hub, uri).items;
        items.sort(Comparator.comparing(i -> i.name, NATURAL));
        for (Media.Item i : items) {
            if (i.type == Media.DIRECTORY) gather(i.mrl, out, depth + 1);
            else if (uri.startsWith("upnp") || (!special(i.name) && (SubtitleText.audio(i.name) || SubtitleText.video(i.name))))
                out.add(new Library.Entry(Uri.parse(i.mrl), i.name, SubtitleText.audio(i.name)));
        }
    }

    private void foundMenu(Media.Item i) {
        Panel.show(hub.activity, i.name, new String[]{"Open", "Save this place"}, k -> { if (k == 0) open(i.mrl, i.name); else save(i.mrl, i.name); });
    }
    private void savedMenu(String uri, String name) {
        Panel.show(hub.activity, name, new String[]{"Open", "Rename", "Forget login", "Remove"}, i -> {
            switch (i) {
                case 0: open(uri, name); break;
                case 1: save(uri, name); break;
                case 2:
                    Secrets.remove(hub.activity, Address.server(uri));
                    Logins.forget(Address.server(uri));
                    hub.toast("Login removed");
                    break;
                default: shares(hub.activity).edit().remove(uri).apply(); hub.reload();
            }
        });
    }

    private void addShare() {
        String[] names = {"Windows share (SMB)", "NFS", "SFTP", "FTP", "FTP with TLS", "WebDAV", "WebDAV with TLS"};
        String[] schemes = {"smb", "nfs", "sftp", "ftp", "ftps", "webdav", "webdavs"};
        Panel.show(hub.activity, "Add network share", names, i -> Ask.form(hub.activity, names[i],
            "Enter a server name or address with an optional folder. Leave the login empty to be asked when it is needed.",
            new Ask.Field[]{new Ask.Field("Server and folder, for example nas/Movies", "", Ask.URL), new Ask.Field("Name (optional)", "", Ask.TEXT),
                new Ask.Field("User name (optional)", "", Ask.TEXT), new Ask.Field("Password (optional)", "", Ask.SECRET)},
            "Save the login on this device, encrypted", true, "Add",
            v -> Address.parse(share(schemes[i], v[0])) == null ? "Check the server name" : null,
            (v, keep) -> {
                Address a = Address.parse(share(schemes[i], v[0]));
                String user = v[2].isEmpty() ? a.user : v[2], password = v[2].isEmpty() ? a.password : v[3];
                if (user != null) {
                    Logins.remember(a.uri, user, password);
                    if (keep && !Secrets.save(hub.activity, Address.server(a.uri), user, password)) hub.toast("Could not save the login");
                }
                String name = v[1].isEmpty() ? Address.name(a.uri) : v[1];
                shares(hub.activity).edit().putString(a.uri, name).apply();
                open(a.uri, name);
            }, null));
    }
    private static String share(String scheme, String typed) {
        String t = typed.trim().replace('\\', '/').replaceFirst("^/+", "");
        return t.contains("://") ? t : scheme + "://" + t;
    }

    private void logins() {
        List<String> ids = Secrets.list(hub.activity);
        String[] names = new String[ids.size()];
        for (int i = 0; i < names.length; i++) {
            String[] v = Secrets.get(hub.activity, ids.get(i));
            names[i] = ids.get(i) + (v == null || v[0].isEmpty() ? "" : "   ·   " + v[0]);
        }
        Panel.show(hub.activity, "Choose a login to remove", names, i -> Ask.confirm(hub.activity, "Remove this login?", names[i], "Remove", () -> {
            Secrets.remove(hub.activity, ids.get(i));
            Logins.forget(ids.get(i));
            hub.reload();
        }));
    }
}
