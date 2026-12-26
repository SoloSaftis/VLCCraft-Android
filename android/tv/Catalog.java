// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.net.Uri;
import java.util.*;
import java.util.function.Function;
import java.util.function.Predicate;

/** The media library: videos, shows, songs, artists, albums, genres, folders, history and search. */
final class Catalog {
    private static final String[] ORDER = {"Title A-Z", "Title Z-A", "Newest first", "Oldest first", "Longest first",
        "Shortest first", "Most played first", "Unwatched first", "Watched first", "Artist A-Z", "Artist Z-A",
        "Album A-Z", "Album Z-A", "Track number", "Episode order", "Reverse episode order"};
    private static final int[] VIDEO_ORDER = {0,1,2,3,4,5,6,7,8}, SONG_ORDER = {0,1,2,3,4,5,6,9,10,11,12,13}, SHOW_ORDER = {14,15,2,3,7,8};

    private final Hub hub;
    private final Marks marks;

    Catalog(Hub hub) { this.hub = hub; marks = hub.marks; }

    private MediaIndex index() { return MediaIndex.read(hub.activity, marks.set("hidden")); }

    static String clock(long ms) {
        long s = Math.max(0, ms / 1000);
        return s >= 3600 ? String.format(Locale.ROOT, "%d:%02d:%02d", s/3600, s/60%60, s%60) : String.format(Locale.ROOT, "%d:%02d", s/60, s%60);
    }
    static String count(int n, String one, String many) { return n + " " + (n == 1 ? one : many); }
    static String size(long bytes) {
        return bytes >= 1L << 30 ? String.format(Locale.ROOT, "%.1f GB", bytes / 1073741824.) : bytes >= 1 << 20
            ? String.format(Locale.ROOT, "%.0f MB", bytes / 1048576.) : bytes / 1024 + " kB";
    }
    private static String join(String... parts) {
        StringBuilder s = new StringBuilder();
        for (String p : parts) if (p != null && !p.isEmpty()) s.append(s.length() == 0 ? "" : "   ·   ").append(p);
        return s.toString();
    }
    private static <T> void sort(List<T> list, Function<T,String> name) {
        list.sort(Comparator.comparing(name, String.CASE_INSENSITIVE_ORDER));
    }

    private int percent(String uri, long duration) {
        long at = marks.position(uri);
        return at < 5000 || duration <= 0 ? 0 : (int) Math.max(1, Math.min(99, 100 * at / duration));
    }

    // Rows

    private Screen.Row row(MediaIndex.Item i, List<Library.Entry> queue, int at, Screen screen) {
        String uri = i.uri.toString(), detail;
        if (i.music) detail = join(i.artist, i.album, i.duration > 0 ? clock(i.duration) : "");
        else {
            detail = join(i.season >= 0 ? "S" + i.season + " E" + i.episode : "", i.duration > 0 ? clock(i.duration) : "",
                i.height >= 2000 || i.width >= 3800 ? "4K" : i.height >= 700 || i.width >= 1200 ? (i.height > 800 || i.width > 1800 ? "1080p" : "720p") : i.height > 0 ? i.height + "p" : "");
        }
        String title = i.title;
        String episode = i.season >= 0 ? Episodes.title(hub.activity, i.series, i.season, i.episode) : null;
        if (episode != null) title = i.episode + ". " + episode;
        boolean watched = !i.music && marks.watched(uri);
        return new Screen.Row(title, detail, () -> hub.play(queue, at)).art(i.art(), i.music ? "♪" : "▶")
            .progress(i.music ? 0 : percent(uri, i.duration)).mark(watched)
            .menu(() -> MediaActions.media(hub, queue, at, i, screen));
    }

    private void fill(Screen s, List<MediaIndex.Item> items) {
        List<Library.Entry> queue = new ArrayList<>(items.size());
        for (MediaIndex.Item i : items) queue.add(i.entry());
        for (int i = 0; i < items.size(); i++) s.rows.add(row(items.get(i), queue, i, s));
    }

    private boolean grid(String key, boolean initially) { return hub.prefs().getBoolean("grid:" + key, initially); }
    private void view(Screen s, String key, boolean initially) {
        s.grid = grid(key, initially);
        s.tools.add(new Screen.Tool(s.grid ? "List view" : "Grid view", false, () -> {
            hub.prefs().edit().putBoolean("grid:" + key, !grid(key, initially)).apply();
            hub.reload();
        }));
    }

    private int order(String key, int[] allowed) {
        int saved = hub.prefs().getInt("sort:" + key, allowed[0]);
        for (int a : allowed) if (a == saved) return saved;
        return allowed[0];
    }
    private void sorting(Screen s, String key, int[] allowed) {
        int now = order(key, allowed);
        s.tools.add(new Screen.Tool("Sort   ·   " + ORDER[now], false, () -> {
            String[] names = new String[allowed.length];
            for (int i = 0; i < names.length; i++) names[i] = (allowed[i] == now ? "✓  " : "") + ORDER[allowed[i]];
            Panel.show(hub.activity, "Sort options", names, i -> {
                hub.prefs().edit().putInt("sort:" + key, allowed[i]).apply();
                hub.reloadTop();
            });
        }));
    }
    private void arrange(List<MediaIndex.Item> items, int order) {
        Comparator<MediaIndex.Item> title = Comparator.comparing(i -> i.title, String.CASE_INSENSITIVE_ORDER);
        Comparator<MediaIndex.Item> track = Comparator.<MediaIndex.Item>comparingInt(i -> i.disc).thenComparingInt(i -> i.track).thenComparing(title);
        Comparator<MediaIndex.Item> album = Comparator.<MediaIndex.Item,String>comparing(i -> i.album, String.CASE_INSENSITIVE_ORDER).thenComparing(track);
        Comparator<MediaIndex.Item> artist = Comparator.<MediaIndex.Item,String>comparing(i -> i.artist, String.CASE_INSENSITIVE_ORDER).thenComparing(album);
        Comparator<MediaIndex.Item> episode = Comparator.<MediaIndex.Item>comparingInt(i -> i.season).thenComparingInt(i -> i.episode).thenComparing(title);
        Comparator<MediaIndex.Item> by;
        switch (order) {
            case 1: by = title.reversed(); break;
            case 2: by = Comparator.<MediaIndex.Item>comparingLong(i -> -i.added).thenComparing(title); break;
            case 3: by = Comparator.<MediaIndex.Item>comparingLong(i -> i.added).thenComparing(title); break;
            case 4: by = Comparator.<MediaIndex.Item>comparingLong(i -> -i.duration).thenComparing(title); break;
            case 5: by = Comparator.<MediaIndex.Item>comparingLong(i -> i.duration).thenComparing(title); break;
            case 6: by = Comparator.<MediaIndex.Item>comparingInt(i -> -marks.plays(i.uri.toString())).thenComparing(title); break;
            case 7: by = Comparator.<MediaIndex.Item,Boolean>comparing(i -> marks.watched(i.uri.toString())).thenComparing(title); break;
            case 8: by = Comparator.<MediaIndex.Item,Boolean>comparing(i -> !marks.watched(i.uri.toString())).thenComparing(title); break;
            case 9: by = artist; break;
            case 10: by = artist.reversed(); break;
            case 11: by = album; break;
            case 12: by = album.reversed(); break;
            case 13: by = track; break;
            case 14: by = episode; break;
            case 15: by = episode.reversed(); break;
            default: by = title;
        }
        items.sort(by);
    }

    private void shuffle(Screen s, List<MediaIndex.Item> items) {
        if (items.size() < 2) return;
        s.tools.add(new Screen.Tool("Shuffle", false, () -> {
            List<Library.Entry> queue = new ArrayList<>();
            for (MediaIndex.Item i : items) queue.add(i.entry());
            Collections.shuffle(queue);
            hub.play(queue, 0);
        }));
    }
    private void groupTools(Screen s, String name, List<MediaIndex.Item> items) {
        shuffle(s, items);
        if (items.isEmpty()) return;
        s.tools.add(new Screen.Tool("Add to queue", false, () -> MediaActions.queue(hub, entries(items))));
        s.tools.add(new Screen.Tool("Add to playlist", false, () -> Playlists.choose(hub, entries(items))));
    }
    static List<Library.Entry> entries(List<MediaIndex.Item> items) {
        List<Library.Entry> out = new ArrayList<>();
        for (MediaIndex.Item i : items) out.add(i.entry());
        return out;
    }

    /** Asks for library access where it is missing. */
    private boolean access(Screen s, boolean music) {
        if (MediaIndex.allowed(hub.activity, music)) return true;
        s.empty = "VLCCraft needs access to " + (music ? "music" : "videos") + " on this device.";
        s.tools.add(new Screen.Tool("Allow access", true, () -> hub.activity.requestPermissions(
            new String[]{MediaIndex.permission(false), MediaIndex.permission(true)}, Hub.ACCESS)));
        return false;
    }

    // Pages

    Screen home() {
        return new Screen("Library") {
            @Override void load() {
                MediaIndex all = index();
                tools.add(new Tool("Search", false, Catalog.this::search));
                tools.add(new Tool("Refresh", false, () -> { MediaIndex.invalidate(); hub.reload(); }));
                if (!MediaIndex.allowed(hub.activity, false) || !MediaIndex.allowed(hub.activity, true)) access(this, !MediaIndex.allowed(hub.activity, true));
                List<Row> resume = continuing(all);
                for (Row r : resume.subList(0, Math.min(5, resume.size()))) { r.section = "Continue watching"; rows.add(r); }
                if (resume.size() > 5) add("More to continue", count(resume.size(), "file", "files"), "…", Catalog.this::continueAll, "Continue watching");
                Set<String> shows = new TreeSet<>(String.CASE_INSENSITIVE_ORDER), artists = new HashSet<>(), albums = new HashSet<>(), genres = new HashSet<>(), folders = new HashSet<>();
                for (MediaIndex.Item i : all.videos) { if (i.series != null) shows.add(i.series); folders.add(i.folder); }
                for (MediaIndex.Item i : all.songs) { artists.add(artist(i)); albums.add(i.albumId + i.album); if (!i.genre.isEmpty()) genres.add(i.genre); folders.add(i.folder); }
                String videos = "Videos", music = "Music", more = "Collections";
                add("All videos", count(all.videos.size(), "video", "videos"), "▶", () -> hub.open(videos()), videos);
                if (!shows.isEmpty()) add("Shows", count(shows.size(), "show", "shows"), "▶", () -> hub.open(shows()), videos);
                add("Artists", count(artists.size(), "artist", "artists"), "♪", () -> hub.open(artists()), music);
                add("Albums", count(albums.size(), "album", "albums"), "♪", () -> hub.open(albums(null)), music);
                add("Songs", count(all.songs.size(), "song", "songs"), "♪", () -> hub.open(songs()), music);
                if (!genres.isEmpty()) add("Genres", count(genres.size(), "genre", "genres"), "♪", () -> hub.open(genres()), music);
                add("Favourites", "", "★", () -> hub.open(favourites()), more);
                List<PlaylistId> lists = Playlists.names(hub.activity);
                add("Playlists", count(lists.size(), "playlist", "playlists"), "≡", () -> hub.open(new Playlists(hub).list()), more);
                add("Folders", count(folders.size(), "folder", "folders"), "▤", () -> hub.open(folders()), more);
                add("Podcasts", "", "◉", () -> hub.open(new Podcasts(hub).list()), more);
                add("Recently played", "", "↺", () -> hub.open(recent()), more);
                if (!hub.pending.isEmpty()) add("Queue", count(hub.pending.size(), "item", "items"), "≡", () -> hub.open(MediaActions.pending(hub)), more);
                if (Convert.any()) add("Conversions", "", "⇄", () -> hub.open(Convert.list(hub)), more);
                frequent("artist", "Frequently listened artists", artists, name -> hub.open(artist(name)));
                frequent("folder", "Frequently visited folders", folders, name -> hub.open(folder(name)));
                // Visit counts are stored by original name, including before the stores were combined.
                int shown = 0;
                for (String name : marks.visited("playlist")) {
                    for (PlaylistId id : lists) if (id.name.equals(name)) {
                        add(id.label, "", "♪", () -> hub.open(new Playlists(hub).one(id)), "Frequently visited playlists");
                        if (++shown == 3) break;
                    }
                    if (shown == 3) break;
                }
            }
            private void add(String name, String detail, String symbol, Runnable open, String section) {
                Row r = new Row(name, detail, open);
                r.symbol = symbol;
                r.section = section;
                rows.add(r);
            }
            private void frequent(String kind, String section, Set<String> existing, java.util.function.Consumer<String> open) {
                int n = 0;
                for (String name : marks.visited(kind)) {
                    if (!existing.contains(name) || n++ == 3) { if (n > 3) break; continue; }
                    add(name, "", "folder".equals(kind) ? "▤" : "♪", () -> open.accept(name), section);
                    if ("artist".equals(kind)) rows.get(rows.size()-1).art(CustomArt.resolve(hub.activity, ArtRules.group("artists", name), null), "♪");
                }
            }
        };
    }

    /** History entries with a saved position, newest first. */
    private List<Screen.Row> continuing(MediaIndex all) {
        Map<String,MediaIndex.Item> known = new HashMap<>();
        for (MediaIndex.Item i : all.videos) known.put(i.uri.toString(), i);
        List<Screen.Row> out = new ArrayList<>();
        for (Recent.Played p : Recent.history(hub.activity)) {
            String uri = p.entry.uri.toString();
            long at = marks.position(uri);
            if (at < 5000) continue;
            MediaIndex.Item item = known.get(uri);
            if (item == null && uri.startsWith("content://media/")) continue; // Deleted, hidden or unplugged.
            List<Library.Entry> one = Collections.singletonList(p.entry);
            Screen.Row r = new Screen.Row(item == null ? p.entry.title : item.title,
                p.duration > at ? clock(p.duration - at) + " left" : "At " + clock(at), () -> hub.play(one, 0))
                .progress(p.duration > 0 ? (int) Math.max(1, Math.min(99, 100 * at / p.duration)) : 1)
                .art(item != null || uri.startsWith("file:") ? p.entry.uri : null, "▶");
            r.menu(() -> MediaActions.media(hub, one, 0, item, null));
            out.add(r);
        }
        return out;
    }
    void continueAll() {
        hub.open(new Screen("Continue watching") {
            @Override void load() {
                rows.addAll(continuing(index()));
                empty = "Nothing to continue.";
                if (WatchNext.supported(hub.activity)) tools.add(new Tool("Show on the TV home screen   ·   " + (WatchNext.on(hub.activity) ? "On" : "Off"), false, () -> {
                    WatchNext.set(hub.activity, !WatchNext.on(hub.activity));
                    hub.reload();
                }));
            }
        });
    }

    Screen recent() {
        return new Screen("Recently played") {
            { empty = "No media in your history."; }
            @Override void load() {
                for (Recent.Played p : Recent.history(hub.activity)) {
                    List<Library.Entry> one = Collections.singletonList(p.entry);
                    String uri = p.entry.uri.toString();
                    rows.add(new Row(p.entry.title, join(p.entry.music ? "Music" : "Video", p.duration > 0 ? clock(p.duration) : ""), () -> hub.play(one, 0))
                        .progress(percent(uri, p.duration)).mark(marks.watched(uri))
                        .art(Address.share(uri) ? null : p.entry.uri, p.entry.music ? "♪" : "▶").menu(() -> MediaActions.media(hub, one, 0, null, null)));
                }
            }
        };
    }

    private Screen items(String title, boolean music, String key, int[] orders, boolean grid, Predicate<MediaIndex.Item> filter) {
        return new Screen(title) {
            int total;
            @Override String heading() { return title + (total > 0 ? "   ·   " + total : ""); }
            @Override void load() {
                List<MediaIndex.Item> found = new ArrayList<>();
                if (access(this, music))
                    for (MediaIndex.Item i : music ? index().songs : index().videos) if (filter.test(i)) found.add(i);
                arrange(found, order(key, orders));
                total = found.size();
                sorting(this, key, orders);
                view(this, key, grid);
                groupTools(this, title, found);
                if (orders == SHOW_ORDER && !found.isEmpty()) tools.add(new Tool("Get episode titles", false, () -> Episodes.fetch(hub, found.get(0).series)));
                fill(this, found);
            }
        };
    }

    Screen videos() { return items("Videos", false, "videos", VIDEO_ORDER, true, i -> true); }
    Screen songs() { return items("Songs", true, "songs", SONG_ORDER, false, i -> true); }

    private static String artist(MediaIndex.Item i) {
        return !i.albumArtist.isEmpty() ? i.albumArtist : i.artist.isEmpty() ? "Unknown artist" : i.artist;
    }

    /** Name, items. Sorted by name, by newest or by size of the group. */
    private Screen groups(String title, boolean music, String key, Function<MediaIndex.Item,String> name,
                          Function<List<MediaIndex.Item>,String> detail, java.util.function.Consumer<String> open, String symbol) {
        return new Screen(title) {
            int total;
            @Override String heading() { return title + (total > 0 ? "   ·   " + total : ""); }
            @Override void load() {
                Map<String,List<MediaIndex.Item>> map = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
                if (access(this, music))
                    for (MediaIndex.Item i : music ? index().songs : index().videos) {
                        String n = name.apply(i);
                        if (n != null && !n.isEmpty()) map.computeIfAbsent(n, k -> new ArrayList<>()).add(i);
                    }
                List<String> names = new ArrayList<>(map.keySet());
                String[] orders = {"Name A-Z", "Name Z-A", "Newest first", "Most items first"};
                int by = Math.min(3, Math.max(0, hub.prefs().getInt("groups:" + key, 0)));
                if (by == 1) Collections.reverse(names);
                if (by == 2) names.sort(Comparator.comparingLong(n -> -newest(map.get(n))));
                if (by == 3) names.sort(Comparator.comparingInt(n -> -map.get(n).size()));
                total = names.size();
                tools.add(new Tool("Sort   ·   " + orders[by], false, () -> {
                    String[] labels = orders.clone();
                    labels[by] = "✓  " + labels[by];
                    Panel.show(hub.activity, "Sort options", labels, i -> {
                        hub.prefs().edit().putInt("groups:" + key, i).apply();
                        hub.reloadTop();
                    });
                }));
                view(this, key, true);
                for (String n : names) {
                    List<MediaIndex.Item> group = map.get(n);
                    String artKey = ArtRules.group(key, n);
                    rows.add(new Row(n, detail.apply(group), () -> open.accept(n)).art(CustomArt.resolve(hub.activity, artKey, group.get(0).art()), symbol)
                        .menu(() -> MediaActions.group(hub, n, entries(group), artKey)));
                }
            }
        };
    }
    private static long newest(List<MediaIndex.Item> items) {
        long t = 0;
        for (MediaIndex.Item i : items) t = Math.max(t, i.added);
        return t;
    }

    Screen shows() {
        return groups("Shows", false, "shows", i -> i.series, g -> {
            Set<Integer> seasons = new HashSet<>();
            int left = 0;
            for (MediaIndex.Item i : g) { seasons.add(i.season); if (!marks.watched(i.uri.toString())) left++; }
            return join(count(seasons.size(), "season", "seasons"), left == 0 ? "Watched" : left + " unwatched");
        }, name -> hub.open(show(name)), "▶");
    }

    Screen show(String name) {
        return new Screen(name) {
            @Override void load() {
                SortedMap<Integer,List<MediaIndex.Item>> seasons = new TreeMap<>();
                for (MediaIndex.Item i : index().videos)
                    if (name.equalsIgnoreCase(i.series)) seasons.computeIfAbsent(i.season, k -> new ArrayList<>()).add(i);
                List<MediaIndex.Item> all = new ArrayList<>();
                for (List<MediaIndex.Item> s : seasons.values()) { arrange(s, 14); all.addAll(s); }
                List<Library.Entry> queue = entries(all);
                // The first episode that is not finished.
                for (int i = 0; i < all.size(); i++) {
                    MediaIndex.Item next = all.get(i);
                    if (marks.watched(next.uri.toString())) continue;
                    int at = i;
                    Row r = row(next, queue, at, this);
                    r.section = "Next episode";
                    r.detail = join("S" + next.season + " E" + next.episode, marks.position(next.uri.toString()) > 0 ? "Resume" : "Play");
                    rows.add(r);
                    break;
                }
                String showKey = ArtRules.group("shows", name);
                for (Map.Entry<Integer,List<MediaIndex.Item>> s : seasons.entrySet()) {
                    int left = 0;
                    for (MediaIndex.Item i : s.getValue()) if (!marks.watched(i.uri.toString())) left++;
                    int season = s.getKey();
                    Row r = new Row("Season " + season, join(count(s.getValue().size(), "episode", "episodes"), left == 0 ? "Watched" : left + " unwatched"),
                        () -> hub.open(items(name + "   ·   Season " + season, false, "episodes", SHOW_ORDER, false,
                            i -> name.equalsIgnoreCase(i.series) && i.season == season)))
                        .art(CustomArt.resolve(hub.activity, showKey, s.getValue().get(0).uri), "▶")
                        .menu(() -> MediaActions.group(hub, name + " " + season, entries(s.getValue()), null));
                    r.section = "Seasons";
                    rows.add(r);
                }
                if (!all.isEmpty()) tools.add(new Tool("Play all", false, () -> hub.play(queue, 0)));
                groupTools(this, name, all);
                CustomArt.tool(hub, this, showKey);
                tools.add(new Tool("Get episode titles", false, () -> Episodes.fetch(hub, name)));
            }
        };
    }

    Screen artists() {
        return groups("Artists", true, "artists", Catalog::artist, g -> {
            Set<String> albums = new HashSet<>();
            for (MediaIndex.Item i : g) if (!i.album.isEmpty()) albums.add(i.album);
            return join(albums.isEmpty() ? "" : count(albums.size(), "album", "albums"), count(g.size(), "song", "songs"));
        }, name -> { marks.visit("artist", name); hub.open(artist(name)); }, "♪");
    }

    Screen artist(String name) {
        return new Screen(name) {
            @Override void load() {
                Map<String,List<MediaIndex.Item>> albums = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
                List<MediaIndex.Item> songs = new ArrayList<>();
                for (MediaIndex.Item i : index().songs) if (name.equalsIgnoreCase(artist(i))) {
                    songs.add(i);
                    if (!i.album.isEmpty()) albums.computeIfAbsent(i.album, k -> new ArrayList<>()).add(i);
                }
                for (Map.Entry<String,List<MediaIndex.Item>> a : albums.entrySet()) {
                    Row r = album(a.getKey(), a.getValue(), a.getValue().get(0).year > 0 ? String.valueOf(a.getValue().get(0).year) : "");
                    r.section = "Albums";
                    rows.add(r);
                }
                arrange(songs, 11);
                int first = rows.size();
                fill(this, songs);
                for (int i = first; i < rows.size(); i++) rows.get(i).section = "Songs";
                if (!songs.isEmpty()) tools.add(new Tool("Play all", false, () -> hub.play(entries(songs), 0)));
                groupTools(this, name, songs);
                CustomArt.tool(hub, this, ArtRules.group("artists", name));
            }
        };
    }

    private Screen.Row album(String name, List<MediaIndex.Item> songs, String detail) {
        long id = songs.get(0).albumId;
        return new Screen.Row(name, join(detail, count(songs.size(), "song", "songs")), () -> hub.open(album(name, id)))
            .art(Artwork.album(id), "♪").menu(() -> {
                arrange(songs, 13);
                MediaActions.group(hub, name, entries(songs), Artwork.album(id).toString());
            });
    }

    Screen albums(String unused) {
        return new Screen("Albums") {
            int total;
            @Override String heading() { return "Albums" + (total > 0 ? "   ·   " + total : ""); }
            @Override void load() {
                Map<Long,List<MediaIndex.Item>> map = new LinkedHashMap<>();
                if (access(this, true)) for (MediaIndex.Item i : index().songs) if (!i.album.isEmpty()) map.computeIfAbsent(i.albumId, k -> new ArrayList<>()).add(i);
                List<List<MediaIndex.Item>> all = new ArrayList<>(map.values());
                String[] orders = {"Album A-Z", "Album Z-A", "Artist A-Z", "Newest first", "Release year"};
                int by = Math.min(4, Math.max(0, hub.prefs().getInt("groups:albums", 0)));
                sort(all, g -> by == 2 ? artist(g.get(0)) + "\0" + g.get(0).album : g.get(0).album);
                if (by == 1) Collections.reverse(all);
                if (by == 3) all.sort(Comparator.comparingLong(g -> -newest(g)));
                if (by == 4) all.sort(Comparator.comparingInt(g -> -g.get(0).year));
                total = all.size();
                tools.add(new Tool("Sort   ·   " + orders[by], false, () -> {
                    String[] labels = orders.clone();
                    labels[by] = "✓  " + labels[by];
                    Panel.show(hub.activity, "Sort options", labels, i -> {
                        hub.prefs().edit().putInt("groups:albums", i).apply();
                        hub.reloadTop();
                    });
                }));
                view(this, "albums", true);
                for (List<MediaIndex.Item> g : all) rows.add(album(g.get(0).album, g, artist(g.get(0))));
            }
        };
    }

    Screen album(String name, long id) {
        return new Screen(name) {
            @Override void load() {
                List<MediaIndex.Item> songs = new ArrayList<>();
                for (MediaIndex.Item i : index().songs) if (i.albumId == id) songs.add(i);
                arrange(songs, 13);
                if (!songs.isEmpty()) tools.add(new Tool("Play all", false, () -> hub.play(entries(songs), 0)));
                groupTools(this, name, songs);
                CustomArt.tool(hub, this, Artwork.album(id).toString());
                fill(this, songs);
                for (int i = 0; i < songs.size(); i++) {
                    MediaIndex.Item song = songs.get(i);
                    if (song.track > 0) rows.get(i).title = song.track + ".  " + song.title;
                    if (song.disc > 1 || (song.disc == 1 && songs.get(songs.size() - 1).disc > 1)) rows.get(i).section = "Disc " + song.disc;
                }
            }
        };
    }

    Screen genres() {
        return groups("Genres", true, "genres", i -> i.genre.isEmpty() ? "Unknown genre" : i.genre, g -> count(g.size(), "song", "songs"),
            name -> hub.open(items(name, true, "genre", SONG_ORDER, false,
                i -> name.equalsIgnoreCase(i.genre) || (i.genre.isEmpty() && name.equals("Unknown genre")))), "♪");
    }

    private Screen favourites() {
        return new Screen("Favourites") {
            { empty = "Hold OK on a video or song, then choose Add to favourites."; }
            @Override void load() {
                MediaIndex all = index();
                for (boolean music : new boolean[]{false, true}) {
                    List<MediaIndex.Item> found = new ArrayList<>();
                    for (MediaIndex.Item i : music ? all.songs : all.videos) if (Library.favourite(hub.activity, i.entry())) found.add(i);
                    arrange(found, 0);
                    int first = rows.size();
                    fill(this, found);
                    for (int i = first; i < rows.size(); i++) rows.get(i).section = music ? "Songs" : "Videos";
                }
            }
        };
    }

    // Folders

    Screen folders() {
        return new Screen("Library folders") {
            @Override void load() {
                access(this, false);
                Set<String> hidden = marks.set("hidden");
                MediaIndex all = MediaIndex.read(hub.activity, Collections.emptySet());
                Map<String,int[]> counts = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
                for (MediaIndex.Item i : all.videos) counts.computeIfAbsent(i.folder, k -> new int[2])[0]++;
                for (MediaIndex.Item i : all.songs) counts.computeIfAbsent(i.folder, k -> new int[2])[1]++;
                for (Map.Entry<String,int[]> f : counts.entrySet()) {
                    int[] n = f.getValue();
                    boolean off = hidden.contains(f.getKey());
                    Row r = new Row(f.getKey(), join(off ? "Hidden from the library" : "", n[0] > 0 ? count(n[0], "video", "videos") : "", n[1] > 0 ? count(n[1], "song", "songs") : ""),
                        () -> { if (off) hide(f.getKey()); else { marks.visit("folder", f.getKey()); hub.open(folder(f.getKey())); } });
                    r.symbol = off ? "–" : "▤";
                    r.menu = () -> Panel.show(hub.activity, f.getKey(), new String[]{off ? "Show in library" : "Hide from library"}, i -> hide(f.getKey()));
                    rows.add(r);
                }
                tools.add(new Tool("Scan storage again", false, () -> scan()));
                status = "OK   Open     ·     Hold OK   Show or hide a folder";
            }
        };
    }
    private void hide(String folder) { marks.toggle("hidden", folder); hub.reload(); }

    /** Asks Android to index files that were copied without a media scan. */
    private void scan() {
        hub.background(() -> {
            List<String> paths = new ArrayList<>();
            for (String type : new String[]{android.os.Environment.DIRECTORY_MOVIES, android.os.Environment.DIRECTORY_MUSIC,
                    android.os.Environment.DIRECTORY_DOWNLOADS, android.os.Environment.DIRECTORY_DCIM})
                collect(android.os.Environment.getExternalStoragePublicDirectory(type), paths, 0);
            if (!paths.isEmpty())
                android.media.MediaScannerConnection.scanFile(hub.activity.getApplicationContext(), paths.toArray(new String[0]), null, null);
            return () -> {
                hub.toast("Scanning " + count(paths.size(), "file", "files"));
                hub.main.postDelayed(() -> { MediaIndex.invalidate(); if (hub.showing()) hub.reload(); }, 2500);
            };
        });
    }
    private static void collect(java.io.File folder, List<String> out, int depth) {
        java.io.File[] files = depth > 8 ? null : folder.listFiles();
        if (files == null) return;
        for (java.io.File f : files) {
            if (f.isHidden() || out.size() >= 5000) continue;
            if (f.isDirectory()) collect(f, out, depth + 1);
            else if (SubtitleText.video(f.getName()) || SubtitleText.audio(f.getName())) out.add(f.getPath());
        }
    }

    Screen folder(String name) {
        return new Screen(name) {
            @Override void load() {
                MediaIndex all = index();
                List<MediaIndex.Item> found = new ArrayList<>();
                long bytes = 0;
                for (List<MediaIndex.Item> source : Arrays.asList(all.videos, all.songs))
                    for (MediaIndex.Item i : source) if (i.folder.equals(name)) { found.add(i); bytes += i.size; }
                arrange(found, order("folder", VIDEO_ORDER));
                sorting(this, "folder", VIDEO_ORDER);
                view(this, "folder", false);
                groupTools(this, name, found);
                tools.add(new Tool("Hide from library", false, () -> { marks.toggle("hidden", name); hub.pop(); }));
                fill(this, found);
                status = count(found.size(), "file", "files") + "   ·   " + size(bytes);
            }
        };
    }

    // Search

    void search() {
        Ask.text(hub.activity, "Search library", "Title, artist, album, show or folder", hub.prefs().getString("search", ""), Ask.TEXT, "Search", text -> {
            hub.prefs().edit().putString("search", text).apply();
            if (!text.isEmpty()) hub.open(results(text));
        });
    }

    private static boolean match(String[] words, String... fields) {
        String all = String.join(" ", fields).toLowerCase(Locale.getDefault());
        for (String w : words) if (!all.contains(w)) return false;
        return true;
    }

    Screen results(String text) {
        String[] words = text.toLowerCase(Locale.getDefault()).trim().split("\\s+");
        return new Screen("Search   ·   " + text) {
            { empty = "No media matches your search."; }
            private void section(int from, String name) { for (int i = from; i < rows.size(); i++) rows.get(i).section = name; }
            @Override void load() {
                access(this, true);
                MediaIndex all = index();
                List<MediaIndex.Item> videos = new ArrayList<>(), songs = new ArrayList<>();
                Set<String> shows = new TreeSet<>(String.CASE_INSENSITIVE_ORDER), artists = new TreeSet<>(String.CASE_INSENSITIVE_ORDER),
                    genres = new TreeSet<>(String.CASE_INSENSITIVE_ORDER), folders = new TreeSet<>();
                Map<Long,MediaIndex.Item> albums = new LinkedHashMap<>();
                for (MediaIndex.Item i : all.videos) {
                    if (match(words, i.title, i.title.replace('.', ' '))) videos.add(i);
                    if (i.series != null && match(words, i.series)) shows.add(i.series);
                    if (match(words, i.folder)) folders.add(i.folder);
                }
                for (MediaIndex.Item i : all.songs) {
                    if (match(words, i.title, i.artist, i.album)) songs.add(i);
                    if (match(words, artist(i))) artists.add(artist(i));
                    if (match(words, i.album, artist(i))) albums.putIfAbsent(i.albumId, i);
                    if (!i.genre.isEmpty() && match(words, i.genre)) genres.add(i.genre);
                    if (match(words, i.folder)) folders.add(i.folder);
                }
                int from = 0;
                for (String s : shows) rows.add(new Row(s, "", () -> hub.open(show(s))).art(CustomArt.resolve(hub.activity, ArtRules.group("shows", s), null), "▶"));
                section(from, "Shows"); from = rows.size();
                arrange(videos, 0);
                fill(this, videos.subList(0, Math.min(200, videos.size())));
                section(from, "Videos"); from = rows.size();
                for (String s : artists) rows.add(new Row(s, "", () -> hub.open(artist(s))).art(CustomArt.resolve(hub.activity, ArtRules.group("artists", s), null), "♪"));
                section(from, "Artists"); from = rows.size();
                for (MediaIndex.Item i : albums.values()) rows.add(new Row(i.album, artist(i), () -> hub.open(album(i.album, i.albumId))).art(i.art(), "♪"));
                section(from, "Albums"); from = rows.size();
                arrange(songs, 0);
                fill(this, songs.subList(0, Math.min(200, songs.size())));
                section(from, "Songs"); from = rows.size();
                for (String s : genres) rows.add(new Row(s, "", () -> hub.open(items(s, true, "genre", SONG_ORDER, false, i -> s.equalsIgnoreCase(i.genre)))));
                section(from, "Genres"); from = rows.size();
                for (PlaylistId s : Playlists.names(hub.activity)) if (match(words, s.label)) rows.add(new Row(s.label, "", () -> hub.open(new Playlists(hub).one(s))).art(null, "≡"));
                section(from, "Playlists"); from = rows.size();
                for (String s : folders) rows.add(new Row(s, "", () -> hub.open(folder(s))).art(null, "▤"));
                section(from, "Folders"); from = rows.size();
                new Podcasts(hub).find(this, t -> match(words, t));
                section(from, "Podcasts"); from = rows.size();
                for (Map.Entry<String,String> s : Network.saved(hub.activity).entrySet())
                    if (match(words, s.getValue())) rows.add(new Row(s.getValue(), "Saved stream", () -> hub.play(Collections.singletonList(new Library.Entry(Uri.parse(s.getKey()), s.getValue(), false)), 0)).art(null, "≋"));
                section(from, "Streams");
                tools.add(new Tool("New search", false, Catalog.this::search));
            }
        };
    }
}
