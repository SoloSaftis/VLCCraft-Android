// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import java.io.*;
import java.text.DateFormat;
import java.util.*;
import java.util.function.Predicate;

/** Podcast subscriptions. Feeds are stored in the app's private files for offline browsing. */
final class Podcasts {
    private final Hub hub;
    Podcasts(Hub hub) { this.hub = hub; }

    private static SharedPreferences store(Context c) { return c.getSharedPreferences("podcasts", Context.MODE_PRIVATE); }
    private static String key(String text) { return UUID.nameUUIDFromBytes(text.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString(); }
    private File file(String url) {
        File folder = new File(hub.activity.getFilesDir(), "podcasts");
        folder.mkdirs();
        return new File(folder, key(url) + ".xml");
    }

    private Map<String,String> feeds() {
        Map<String,String> out = new LinkedHashMap<>();
        for (Map.Entry<String,?> e : store(hub.activity).getAll().entrySet())
            if (e.getKey().startsWith("feed:")) out.put(e.getKey().substring(5), String.valueOf(e.getValue()));
        List<Map.Entry<String,String>> rows = new ArrayList<>(out.entrySet());
        rows.sort(Map.Entry.comparingByValue(String.CASE_INSENSITIVE_ORDER));
        out.clear();
        for (Map.Entry<String,String> e : rows) out.put(e.getKey(), e.getValue());
        return out;
    }

    /** Uses the stored copy unless fresh is set. */
    private Feed read(String url, boolean fresh) throws IOException {
        File copy = file(url);
        if (fresh || !copy.isFile()) {
            Web.Reply r = Web.get(url, null, 24 << 20);
            Feed feed = Feed.read(new ByteArrayInputStream(r.body), r.url);
            if (feed.title.isEmpty() && feed.episodes.isEmpty()) throw new Hub.Problem("This address is not a podcast feed.");
            File next = new File(copy.getPath() + ".new");
            try (OutputStream out = new FileOutputStream(next)) { Feed.cache(out, r.url, r.body); }
            if (!next.renameTo(copy)) throw new Hub.Problem("Could not store the podcast.");
            return feed;
        }
        try (InputStream in = new FileInputStream(copy)) { return Feed.cached(in, url); }
    }

    private boolean listened(Feed.Episode e) { return store(hub.activity).contains("done:" + key(e.guid)); }
    private void listened(Feed.Episode e, boolean value) {
        SharedPreferences.Editor edit = store(hub.activity).edit();
        if (value) edit.putBoolean("done:" + key(e.guid), true); else edit.remove("done:" + key(e.guid));
        edit.apply();
    }
    /** Resume positions use a hash, because episode addresses can carry tokens. */
    static boolean known(Context c, Uri uri) { return store(c).contains("episode:" + key(uri.toString())); }
    static void stopped(Context c, Uri uri, long position, long duration, boolean complete) {
        String id = key(uri.toString()), guid = store(c).getString("episode:" + id, null);
        if (guid == null) return;
        SharedPreferences.Editor e = store(c).edit();
        if (complete || (duration > 0 && position > duration - Math.min(30000, duration / 20))) e.remove("at:" + id).putBoolean("done:" + guid, true);
        else if (position > 5000) e.putLong("at:" + id, position);
        e.apply();
    }
    static long position(Context c, Uri uri) { return store(c).getLong("at:" + key(uri.toString()), 0); }

    Screen list() {
        return new Screen("Podcasts") {
            { empty = "Add a podcast feed."; }
            @Override void load() {
                for (Map.Entry<String,String> f : feeds().entrySet()) {
                    Row r = new Row(f.getValue(), "", () -> hub.open(feed(f.getKey(), f.getValue()))).art(null, "◉");
                    try {
                        Feed feed = read(f.getKey(), false);
                        int left = 0;
                        for (Feed.Episode e : feed.episodes) if (!listened(e)) left++;
                        r.detail = Catalog.count(feed.episodes.size(), "episode", "episodes") + "   ·   " + left + " not listened";
                        if (feed.image != null) r.art = Uri.parse(feed.image);
                    } catch (IOException e) { r.detail = "Open to load episodes"; }
                    r.menu = () -> Panel.show(hub.activity, f.getValue(), new String[]{"Open", "Resync", "Remove"}, i -> {
                        if (i == 0) hub.open(feed(f.getKey(), f.getValue()));
                        else if (i == 1) sync(f.getKey());
                        else Ask.confirm(hub.activity, "Remove “" + f.getValue() + "”?", "The list of listened episodes is kept.", "Remove", () -> {
                            store(hub.activity).edit().remove("feed:" + f.getKey()).apply();
                            file(f.getKey()).delete();
                            hub.reload();
                        });
                    });
                    rows.add(r);
                }
                tools.add(new Tool("Add podcast", false, () -> Ask.text(hub.activity, "Add podcast", "https://example.org/feed.xml", "", Ask.URL, "Add", Podcasts.this::add)));
                if (!rows.isEmpty()) tools.add(new Tool("Resync all", false, () -> hub.background(() -> {
                    int failed = 0;
                    for (String url : feeds().keySet()) try { read(url, true); } catch (IOException e) { failed++; }
                    int n = failed;
                    return () -> { hub.toast(n == 0 ? "Podcasts are up to date" : Catalog.count(n, "podcast", "podcasts") + " could not be updated"); hub.reload(); };
                })));
            }
        };
    }

    void add(String typed) {
        String url = typed.trim().replaceFirst("(?i)^(feed|podcast|pcast|itpc)://", "https://").replaceFirst("(?i)^feed:", "");
        if (!url.matches("(?i)https?://.+") || !Address.valid(url)) { hub.toast("Enter the web address of a podcast feed."); return; }
        hub.background(() -> {
            Feed feed = read(url, true);
            String title = feed.title.isEmpty() ? Address.name(url) : feed.title;
            store(hub.activity).edit().putString("feed:" + url, title).apply();
            return () -> { hub.toast("Added " + title); if (hub.showing()) hub.reload(); };
        });
    }
    private void sync(String url) {
        hub.background(() -> { read(url, true); return () -> { hub.toast("Podcast is up to date"); hub.reload(); }; });
    }

    private static String detail(Feed.Episode e, boolean date) {
        List<String> parts = new ArrayList<>();
        if (e.season >= 0) parts.add("S" + e.season + (e.number >= 0 ? " E" + e.numberLabel() : ""));
        else if (e.number >= 0) parts.add("Episode " + e.numberLabel());
        if (date && e.published > 0) parts.add(DateFormat.getDateInstance(DateFormat.MEDIUM).format(new Date(e.published)));
        if (e.durationMs > 0) parts.add(Catalog.clock(e.durationMs));
        if (e.explicit) parts.add("Explicit content");
        return String.join("   ·   ", parts);
    }

    private void remember(List<Feed.Episode> episodes) {
        SharedPreferences.Editor edit = store(hub.activity).edit();
        for (Feed.Episode e : episodes) edit.putString("episode:" + key(e.url), key(e.guid));
        edit.apply();
    }

    private Screen feed(String url, String name) {
        return new Screen(name) {
            { empty = "This podcast has no episodes."; }
            @Override void load() throws IOException {
                Feed feed = read(url, false);
                List<Feed.Episode> list = new ArrayList<>(feed.episodes);
                boolean hide = hub.prefs().getBoolean("podcast:hide", false);
                Map<String,?> preferences = hub.prefs().getAll();
                int order = PodcastOrder.selected(preferences.get("podcast:order"), Boolean.TRUE.equals(preferences.get("podcast:oldest")));
                list.sort(PodcastOrder.by(order));
                if (hide) list.removeIf(Podcasts.this::listened);
                remember(list);
                List<Library.Entry> queue = new ArrayList<>();
                for (Feed.Episode e : list) queue.add(new Library.Entry(Uri.parse(e.url), e.title, !e.video));
                for (int i = 0; i < list.size(); i++) {
                    Feed.Episode e = list.get(i);
                    int at = i;
                    long resume = position(hub.activity, Uri.parse(e.url));
                    rows.add(new Row(e.title, detail(e, true), () -> hub.open(episode(feed, e, queue, at)))
                        .art(e.image != null ? Uri.parse(e.image) : feed.image == null ? null : Uri.parse(feed.image), "◉").mark(listened(e))
                        .progress(resume > 0 && e.durationMs > 0 ? (int) Math.max(1, Math.min(99, 100 * resume / e.durationMs)) : 0)
                        .menu(() -> menu(e, queue, at)));
                }
                tools.add(new Tool("Resync", false, () -> sync(url)));
                tools.add(new Tool("Sort   ·   " + PodcastOrder.LABELS[order], false, () -> {
                    String[] labels = PodcastOrder.LABELS.clone();
                    labels[order] = "✓  " + labels[order];
                    Panel.showAt(hub.activity, "Sort episodes", labels, order, i -> {
                        hub.prefs().edit().putInt("podcast:order", i).apply();
                        hub.reloadTop();
                    });
                }));
                tools.add(new Tool(hide ? "Show listened" : "Hide listened", false, () -> { hub.prefs().edit().putBoolean("podcast:hide", !hide).apply(); hub.reloadTop(); }));
                tools.add(new Tool("About", false, () -> Panel.report(hub.activity, name, new String[]{feed.author.isEmpty() ? name : feed.author,
                    feed.description.isEmpty() ? "No description" : feed.description})));
            }
        };
    }

    private void menu(Feed.Episode e, List<Library.Entry> queue, int at) {
        boolean done = listened(e);
        Panel.show(hub.activity, e.title, new String[]{"Play", done ? "Mark as not listened" : "Mark as listened", "Add to queue", "Add to playlist", "Episode details"}, i -> {
            if (i == 0) hub.play(queue, at);
            else if (i == 1) { listened(e, !done); hub.reload(); }
            else if (i == 2) MediaActions.queue(hub, Collections.singletonList(queue.get(at)));
            else if (i == 3) Playlists.choose(hub, Collections.singletonList(queue.get(at)));
            else Panel.report(hub.activity, e.title, new String[]{detail(e, true), e.summary.isEmpty() ? "No description" : e.summary});
        });
    }

    private Screen episode(Feed feed, Feed.Episode e, List<Library.Entry> queue, int at) {
        return new Screen(e.title) {
            @Override void load() {
                long resume = position(hub.activity, Uri.parse(e.url));
                rows.add(new Row(resume > 0 ? "Resume at " + Catalog.clock(resume) : "Play", detail(e, true), () -> hub.play(queue, at)).art(e.image != null ? Uri.parse(e.image) : feed.image == null ? null : Uri.parse(feed.image), "▶"));
                boolean done = listened(e);
                rows.add(new Row(done ? "Mark as not listened" : "Mark as listened", "", () -> { listened(e, !done); hub.reload(); }).art(null, "✓"));
                rows.add(new Row("Add to queue", "", () -> MediaActions.queue(hub, Collections.singletonList(queue.get(at)))).art(null, "≡"));
                if (e.transcript != null) rows.add(new Row("Open transcript", "", () -> hub.background(() -> {
                    String text = Web.get(e.transcript, null, 4 << 20).text();
                    List<String> lines = new ArrayList<>();
                    // Cue numbers and times add nothing on a reading page.
                    for (String line : Feed.plain(text).split("\n"))
                        if (!line.trim().isEmpty() && !line.contains("-->") && !line.trim().matches("[0-9]+|WEBVTT.*") && lines.size() < 3000) lines.add(line.trim());
                    return () -> Panel.report(hub.activity, "Transcript", lines.toArray(new String[0]));
                })).art(null, "T"));
                if (!e.summary.isEmpty()) rows.add(new Row("Description", e.summary.replace('\n', ' '), () -> Panel.report(hub.activity, e.title, e.summary.split("\n+"))).art(null, "i"));
            }
        };
    }

    void find(Screen s, Predicate<String> match) {
        for (Map.Entry<String,String> f : feeds().entrySet()) {
            if (match.test(f.getValue())) s.rows.add(new Screen.Row(f.getValue(), "Podcast", () -> hub.open(feed(f.getKey(), f.getValue()))).art(null, "◉"));
            if (!file(f.getKey()).isFile()) continue;
            try {
                Feed feed = read(f.getKey(), false);
                int n = 0;
                for (Feed.Episode e : feed.episodes) {
                    if (!match.test(e.title) || n++ == 20) { if (n > 20) break; continue; }
                    remember(Collections.singletonList(e));
                    List<Library.Entry> one = Collections.singletonList(new Library.Entry(Uri.parse(e.url), e.title, !e.video));
                    s.rows.add(new Screen.Row(e.title, f.getValue(), () -> hub.play(one, 0)).art(null, "◉").mark(listened(e)));
                }
            } catch (IOException ignored) {}
        }
    }
}
