// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.AlertDialog;
import android.net.Uri;
import java.util.*;

/** Options for library items, groups and queues. */
final class MediaActions {
    private MediaActions() {}

    static AlertDialog menu(Hub hub, String title, Map<String,Runnable> rows) {
        List<Runnable> runs = new ArrayList<>(rows.values());
        return Panel.show(hub.activity, title, rows.keySet().toArray(new String[0]), i -> runs.get(i).run());
    }

    /** item is null for entries outside Android's index, screen is null where the row may vanish. */
    static void media(Hub hub, List<Library.Entry> queue, int at, MediaIndex.Item item, Screen screen) {
        Library.Entry e = queue.get(at);
        String uri = e.uri.toString();
        Map<String,Runnable> m = new LinkedHashMap<>();
        m.put(hub.marks.position(uri) > 0 ? "Resume" : "Play", () -> hub.play(queue, at));
        if (hub.marks.position(uri) > 0) m.put("Play from the start", () -> { hub.marks.forgetPosition(uri); hub.play(queue, at); });
        if (queue.size() > 1) m.put("Play only this", () -> hub.play(Collections.singletonList(e), 0));
        m.put("Add to queue", () -> queue(hub, Collections.singletonList(e)));
        m.put("Add to playlist", () -> Playlists.choose(hub, Collections.singletonList(e)));
        if ("media".equals(e.uri.getAuthority()))
            m.put(Library.favourite(hub.activity, e) ? "Remove from favourites" : "Add to favourites", () -> {
                hub.toast(Library.toggleFavourite(hub.activity, e) ? "Added to favourites" : "Removed from favourites");
                hub.reload();
            });
        if (!e.music && Tracks.persistent(uri)) {
            boolean watched = hub.marks.watched(uri);
            m.put(watched ? "Mark as unwatched" : "Mark as watched", () -> { hub.marks.watched(uri, !watched); hub.reload(); });
            m.put("Added subtitle and audio tracks", () -> Tracks.manage(hub.activity, uri));
            m.put("Add subtitle file", () -> new Browser(hub).pick(true, t -> added(hub, uri, t)));
            m.put("Add audio file", () -> new Browser(hub).pick(false, t -> added(hub, uri, t)));
            m.put("Find subtitles online", () -> Subtitles.search(hub, e, t -> added(hub, uri, t)));
        }
        if (!e.music && ("media".equals(e.uri.getAuthority()) || "file".equals(e.uri.getScheme())))
            CustomArt.actions(hub, m, uri);
        if (item != null) {
            Catalog c = new Catalog(hub);
            if (item.series != null) m.put("Go to show", () -> hub.open(c.show(item.series)));
            if (item.music && !item.artist.isEmpty()) m.put("Go to artist", () -> hub.open(c.artist(item.albumArtist.isEmpty() ? item.artist : item.albumArtist)));
            if (item.music && !item.album.isEmpty()) m.put("Go to album", () -> hub.open(c.album(item.album, item.albumId)));
            m.put("Go to folder", () -> hub.open(c.folder(item.folder)));
        }
        m.put("Properties and metadata", () -> hub.open(new Info(hub).screen(e)));
        m.put("Convert or save a copy", () -> Convert.show(hub, e));
        menu(hub, e.title, m);
    }

    private static void added(Hub hub, String media, Tracks.Extra t) {
        Tracks.add(hub.activity, media, t);
        hub.toast("Added " + t.name + ". It loads when the video plays.");
    }

    static void group(Hub hub, String name, List<Library.Entry> items, String artKey) {
        Map<String,Runnable> m = new LinkedHashMap<>();
        m.put("Play all", () -> hub.play(items, 0));
        m.put("Shuffle", () -> {
            List<Library.Entry> mixed = new ArrayList<>(items);
            Collections.shuffle(mixed);
            hub.play(mixed, 0);
        });
        m.put("Add to queue", () -> queue(hub, items));
        m.put("Add to playlist", () -> Playlists.choose(hub, items));
        CustomArt.actions(hub, m, artKey);
        boolean video = false;
        for (Library.Entry e : items) video |= !e.music;
        if (video) for (boolean value : new boolean[]{true, false})
            m.put(value ? "Mark all as watched" : "Mark all as unwatched", () -> {
                for (Library.Entry e : items) if (!e.music) hub.marks.watched(e.uri.toString(), value);
                hub.reload();
            });
        menu(hub, name, m);
    }

    static void queue(Hub hub, List<Library.Entry> items) {
        hub.pending.addAll(items);
        hub.toast(items.size() == 1 ? "Added to queue   ·   " + hub.pending.size() + " waiting" : items.size() + " items added to queue");
    }

    /** The queue collected while nothing plays. */
    static Screen pending(Hub hub) {
        return new Screen("Queue") {
            { empty = "The queue is empty. Hold OK on media and choose Add to queue."; }
            @Override void load() {
                List<Library.Entry> q = hub.pending;
                for (int i = 0; i < q.size(); i++) {
                    int at = i;
                    rows.add(new Row(q.get(i).title, "", () -> hub.play(q, at))
                        .art(CustomArt.resolve(hub.activity, q.get(i).uri.toString(), null), q.get(i).music ? "♪" : "▶")
                        .menu(() -> Panel.show(hub.activity, q.get(at).title, new String[]{"Play from here", "Move earlier", "Move later", "Remove from queue"}, k -> {
                            if (k == 0) { hub.play(q, at); return; }
                            hub.reloadAt(k == 3 ? QueueOps.removeSelected(q, at)
                                : QueueOps.move(q, at, at, at + (k == 1 ? -1 : 1)));
                        })));
                }
                if (q.isEmpty()) return;
                tools.add(new Tool("Play", false, () -> hub.play(q, 0)));
                tools.add(new Tool("Shuffle", false, () -> { Collections.shuffle(q); hub.reload(); }));
                tools.add(new Tool("Sort", false, () -> { q.sort(Comparator.comparing(e -> e.title, String.CASE_INSENSITIVE_ORDER)); hub.reload(); }));
                tools.add(new Tool("Reverse", false, () -> { Collections.reverse(q); hub.reload(); }));
                tools.add(new Tool("Save as playlist", false, () -> Playlists.choose(hub, new ArrayList<>(q))));
                tools.add(new Tool("Clear", false, () -> { q.clear(); hub.reload(); }));
            }
        };
    }

    interface QueueHost {
        void changed(int index);
        void jump(int index);
        /** False once playback moved on or the queue was replaced. The dialog's rows are stale then. */
        boolean editing(List<Library.Entry> queue, int index);
        /** Playback closes this dialog when the item ends. */
        void dialog(AlertDialog dialog);
    }

    /** During playback. The list is edited in place and the playing item stays current. */
    static void playing(Hub hub, List<Library.Entry> q, int index, QueueHost host) {
        playing(hub, q, index, host, index + 1);
    }

    private static void playing(Hub hub, List<Library.Entry> q, int index, QueueHost host, int selected) {
        String[] rows = new String[q.size() + 1];
        rows[0] = "Queue actions…";
        for (int i = 0; i < q.size(); i++) rows[i+1] = (i == index ? "✓  " : "") + q.get(i).title;
        host.dialog(Panel.showAt(hub.activity, "Queue   ·   " + (index + 1) + " / " + q.size(), rows, selected, i -> {
            if (!host.editing(q, index)) return;
            if (i == 0) tools(hub, q, index, host);
            else row(hub, q, index, i - 1, host);
        }));
    }

    private static void row(Hub hub, List<Library.Entry> q, int index, int row, QueueHost host) {
        String[] names = row == index ? new String[]{"Move earlier", "Move later", "Move to the end"}
            : new String[]{"Play", "Play next", "Move earlier", "Move later", "Remove from queue"};
        AlertDialog dialog = Panel.show(hub.activity, q.get(row).title, names, i -> {
            if (!host.editing(q, index)) return;
            int next = index;
            switch (names[i]) {
                case "Play": host.jump(row); return;
                case "Play next": next = QueueOps.move(q, index, row, row < index ? index : index + 1); break;
                case "Move earlier": next = QueueOps.move(q, index, row, row - 1); break;
                case "Move later": next = QueueOps.move(q, index, row, row + 1); break;
                case "Move to the end": next = QueueOps.move(q, index, row, q.size()); break;
                default: next = QueueOps.remove(q, index, row);
            }
            host.changed(next);
            playing(hub, q, next, host);
        });
        parent(hub, q, index, host, row + 1, dialog);
    }

    private static void tools(Hub hub, List<Library.Entry> q, int index, QueueHost host) {
        Map<String,Runnable> m = new LinkedHashMap<>();
        if (!hub.pending.isEmpty()) m.put("Add waiting items   ·   " + hub.pending.size(), () -> {
            q.addAll(hub.pending);
            hub.pending.clear();
            host.changed(index);
        });
        if (q.size() > 1) {
            m.put("Sort by title", () -> host.changed(QueueOps.sort(q, index, Comparator.comparing(e -> e.title, String.CASE_INSENSITIVE_ORDER))));
            m.put("Reverse order", () -> host.changed(QueueOps.reverse(q, index)));
            m.put("Clear other items", () -> host.changed(QueueOps.clear(q, index)));
        }
        m.put("Save queue as playlist", () -> Playlists.choose(hub, new ArrayList<>(q)));
        m.put("Save queue to file", () -> Playlists.export(hub, "Queue", new ArrayList<>(q)));
        m.replaceAll((label, action) -> () -> { if (host.editing(q, index)) action.run(); });
        parent(hub, q, index, host, 0, menu(hub, "Queue actions", m));
    }

    private static void parent(Hub hub, List<Library.Entry> q, int index, QueueHost host, int row, AlertDialog dialog) {
        dialog.setOnCancelListener(d -> {
            if (host.editing(q, index)) playing(hub, q, index, host, row);
        });
        host.dialog(dialog);
    }

    static Library.Entry entry(String uri, String title, boolean music) {
        return new Library.Entry(Uri.parse(uri), title.isEmpty() ? Address.name(uri) : title, music);
    }
}
