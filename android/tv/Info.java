// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.PendingIntent;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import io.github.solosaftis.vlccraft.core.Media;
import java.io.*;
import java.util.*;
import java.util.concurrent.CountDownLatch;

/** Media information: file, codecs and tags, with tag editing for local files. */
final class Info {
    // Same order as the desktop's General tab.
    private static final int[] EDIT = {0, 1, 4, 23, 2, 8, 5, 17, 24, 6, 13, 3, 21, 19, 20};
    private final Hub hub;
    Info(Hub hub) { this.hub = hub; }

    static String path(Context c, Uri uri) {
        if ("file".equals(uri.getScheme())) return uri.getPath();
        if (!"content".equals(uri.getScheme())) return null;
        try (Cursor row = c.getContentResolver().query(uri, new String[]{"_data"}, null, null, null)) {
            return row != null && row.moveToFirst() ? row.getString(0) : null;
        } catch (RuntimeException e) { return null; }
    }

    static Media.Result read(Hub hub, Uri uri) throws IOException {
        if (Address.valid(uri.toString()) || "upnp".equals(uri.getScheme())) return Browser.list(hub, uri.toString());
        CountDownLatch done = new CountDownLatch(1);
        Media.Result[] result = {null};
        String path = path(hub.activity, uri);
        try (ParcelFileDescriptor fd = hub.activity.getContentResolver().openFileDescriptor(uri, "r")) {
            if (fd == null) throw new IOException();
            // A readable path lets VLC choose the reader by file type.
            boolean direct = path != null && new File(path).canRead();
            hub.media().parse(direct ? "file://" + PlaylistFiles.encodePath(path) : "", direct ? -1 : fd.getFd(), false, null, r -> { result[0] = r; done.countDown(); });
            done.await();
        } catch (InterruptedException e) { hub.media().cancel(); throw new InterruptedIOException(); }
        catch (SecurityException e) { throw new Hub.Problem("Android does not allow access to this file."); }
        return result[0];
    }

    Screen screen(Library.Entry entry) {
        return new Screen("Properties and metadata") {
            private void row(String section, String name, String value) {
                if (value == null || value.isEmpty()) return;
                Row r = new Row(value, name, () -> Panel.report(hub.activity, name, new String[]{value})).art(null, "i");
                r.section = section;
                rows.add(r);
            }
            @Override void load() throws IOException {
                String path = path(hub.activity, entry.uri);
                row("File", "Name", path == null ? entry.title : new File(path).getName());
                if (path != null) {
                    File f = new File(path);
                    row("File", "Location", f.getParent());
                    if (f.length() > 0) row("File", "Size", Catalog.size(f.length()));
                    if (f.lastModified() > 0) row("File", "Modified", java.text.DateFormat.getDateTimeInstance().format(new Date(f.lastModified())));
                    row("File", "Access", f.canWrite() ? "Read and write" : "Read only");
                } else if (Address.valid(entry.uri.toString())) row("File", "Location", Address.server(entry.uri.toString()));
                Media.Result r = read(hub, entry.uri);
                if (!r.ok) { status = "VLC could not read this file completely."; return; }
                for (int i = 0; i < r.meta.length; i++) if (i != 15 && i != 12) row("Metadata", Media.FIELDS[i], r.meta[i]);
                for (Map.Entry<String,String> e : r.extra.entrySet()) row("More metadata", e.getKey(), e.getValue());
                int n = 0;
                for (String track : r.tracks) {
                    String[] lines = track.split("\n");
                    String section = "Stream " + n++ + "   ·   " + lines[0];
                    for (int i = 1; i < lines.length; i++) {
                        String[] pair = lines[i].split("\t", 2);
                        if (pair.length == 2) row(section, pair[0], pair[1]);
                    }
                }
                if (path != null) tools.add(new Tool("Edit metadata", false, () -> edit(entry, path, r)));
                if (!entry.music && Tracks.persistent(entry.uri.toString())) tools.add(new Tool("Added tracks", false, () -> Tracks.manage(hub.activity, entry.uri.toString())));
                tools.add(new Tool("Convert or save a copy", false, () -> Convert.show(hub, entry)));
            }
        };
    }

    private void edit(Library.Entry entry, String path, Media.Result r) {
        Map<Integer,String> changes = new TreeMap<>();
        fields(entry, path, r, changes);
    }

    private void fields(Library.Entry entry, String path, Media.Result r, Map<Integer,String> changes) {
        String[] rows = new String[EDIT.length + 1];
        rows[0] = changes.isEmpty() ? "Choose a field to change" : "Save " + Catalog.count(changes.size(), "change", "changes");
        for (int i = 0; i < EDIT.length; i++) {
            String value = changes.containsKey(EDIT[i]) ? changes.get(EDIT[i]) : r.meta[EDIT[i]];
            rows[i+1] = (changes.containsKey(EDIT[i]) ? "✓  " : "") + Media.FIELDS[EDIT[i]] + "   ·   " + (value == null || value.isEmpty() ? "—" : value);
        }
        Screen origin = hub.top();
        Runnable retry = () -> {
            if (hub.showing() && hub.top() == origin && !hub.gone()) fields(entry, path, r, changes);
        };
        Panel.showAt(hub.activity, "Edit metadata", rows, changes.isEmpty() ? 1 : 0, i -> {
            if (i == 0) { if (changes.isEmpty()) fields(entry, path, r, changes); else save(entry, path, changes, retry); return; }
            int field = EDIT[i-1];
            String now = changes.containsKey(field) ? changes.get(field) : r.meta[field];
            Ask.form(hub.activity, Media.FIELDS[field], null, new Ask.Field[]{new Ask.Field(Media.FIELDS[field], now == null ? "" : now, Ask.TEXT)}, null, false, "OK", v -> null, (v, box) -> {
                if (v[0].equals(r.meta[field] == null ? "" : r.meta[field])) changes.remove(field); else changes.put(field, v[0]);
                fields(entry, path, r, changes);
            }, () -> fields(entry, path, r, changes));
        }).setOnCancelListener(d -> {
            if (!changes.isEmpty()) Panel.showAt(hub.activity, "Discard changes?", new String[]{"Keep editing", "Discard"}, 0,
                i -> { if (i == 0) retry.run(); }).setOnCancelListener(cancel -> retry.run());
        });
    }

    private void save(Library.Entry entry, String path, Map<Integer,String> changes, Runnable retry) {
        try {
            requestWrite(entry, path, changes, retry);
        } catch (RuntimeException unavailable) {
            hub.metadataResult = null;
            hub.toast("Could not request write access.");
            retry.run();
        }
    }

    private void requestWrite(Library.Entry entry, String path, Map<Integer,String> changes, Runnable retry) {
        if ("file".equals(entry.uri.getScheme()) && new File(path).canWrite()) { write(entry, path, changes, retry); return; }
        if (Build.VERSION.SDK_INT >= 30) {
            if (!"media".equals(entry.uri.getAuthority())) { hub.toast("This file is read only."); retry.run(); return; }
            PendingIntent ask = MediaStore.createWriteRequest(hub.activity.getContentResolver(), Collections.singletonList(entry.uri));
            if (!hub.ask(ask.getIntentSender(), data -> { if (data != null) write(entry, path, changes, retry); else retry.run(); })) {
                hub.toast("This device cannot confirm changes to media files.");
                retry.run();
            }
        } else if (hub.activity.checkSelfPermission("android.permission.WRITE_EXTERNAL_STORAGE") != PackageManager.PERMISSION_GRANTED) {
            hub.metadataResult = retry;
            hub.activity.requestPermissions(new String[]{"android.permission.WRITE_EXTERNAL_STORAGE"}, Hub.WRITE_METADATA);
        } else write(entry, path, changes, retry);
    }

    private void write(Library.Entry entry, String path, Map<Integer,String> changes, Runnable retry) {
        Screen origin = hub.top();
        hub.background(() -> {
            boolean ok;
            try { ok = hub.media().save(path, changes); }
            catch (RuntimeException | LinkageError e) { ok = false; }
            if (!ok) return () -> { hub.toast("Could not save metadata."); retry.run(); };
            try {
                android.media.MediaScannerConnection.scanFile(hub.activity.getApplicationContext(), new String[]{path}, null, null);
            } catch (RuntimeException ignored) {}
            MediaIndex.invalidate();
            return () -> {
                hub.toast("Metadata saved");
                if (hub.showing() && hub.top() == origin) hub.reload();
            };
        });
    }
}
