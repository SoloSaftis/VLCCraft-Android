// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import java.io.*;
import java.util.*;
import org.json.*;

/** External subtitle and audio files that belong to a video. Kept per file and applied when it opens. */
final class Tracks {
    static final class Extra {
        final String uri, name;
        final boolean subtitle;
        Extra(String uri, String name, boolean subtitle) { this.uri = uri; this.name = name; this.subtitle = subtitle; }
    }
    private Tracks() {}

    private static SharedPreferences store(Context c) { return c.getSharedPreferences("extra_tracks", Context.MODE_PRIVATE); }

    static List<Extra> list(Context c, String media) {
        List<Extra> out = new ArrayList<>();
        try {
            JSONArray rows = new JSONArray(store(c).getString(media, "[]"));
            for (int i = 0; i < rows.length(); i++) {
                JSONArray r = rows.getJSONArray(i);
                out.add(new Extra(r.getString(0), r.getString(1), r.getBoolean(2)));
            }
        } catch (JSONException ignored) {}
        return out;
    }

    static boolean persistent(String media) {
        return media.startsWith("content://media/") || media.startsWith("file:") || Address.keep(media);
    }

    static void save(Context c, String media, List<Extra> tracks) {
        if (!persistent(media)) return;
        JSONArray rows = new JSONArray();
        for (Extra t : tracks) rows.put(new JSONArray().put(t.uri).put(t.name).put(t.subtitle));
        if (tracks.isEmpty()) store(c).edit().remove(media).apply();
        else store(c).edit().putString(media, rows.toString()).apply();
    }

    static void add(Context c, String media, Extra track) {
        List<Extra> all = list(c, media);
        all.removeIf(t -> t.uri.equals(track.uri));
        all.add(track);
        save(c, media, all);
    }

    /** Saved tracks plus subtitles next to a local file, joined for VLC's input-slave option. */
    static String slaves(Context c, Uri media) {
        Set<String> uris = new LinkedHashSet<>();
        for (Extra t : list(c, media.toString())) {
            if (t.uri.startsWith("file:") && !new File(Uri.parse(t.uri).getPath()).canRead()) continue;
            uris.add(t.uri);
        }
        if (EngineOptions.autoSubtitles(c) && "file".equals(media.getScheme()) && media.getPath() != null) {
            File file = new File(media.getPath());
            String[] names = file.getParentFile() == null ? null : file.getParentFile().list();
            if (names != null) {
                Arrays.sort(names);
                for (String n : names)
                    if (SubtitleText.subtitle(n) && !n.toLowerCase(Locale.ROOT).endsWith(".idx") && SubtitleText.belongs(file.getName(), n))
                        uris.add("file://" + PlaylistFiles.encodePath(new File(file.getParentFile(), n).getPath()));
            }
        }
        // '#' separates entries in this option.
        uris.removeIf(u -> u.indexOf('#') >= 0);
        return String.join("#", uris);
    }

    static File folder(Context c) {
        File f = new File(c.getFilesDir(), "subtitles");
        f.mkdirs();
        return f;
    }

    /** VLC opens tracks by location, so content from another app is copied first. */
    static Extra copy(Context c, Uri source, String name, boolean subtitle) throws IOException {
        String safe = name.replaceAll("[^\\p{L}\\p{N} ._()\\[\\]-]", "_");
        if (safe.length() > 100) safe = safe.substring(safe.length() - 100);
        File out = new File(folder(c), System.currentTimeMillis() + "-" + safe);
        try (InputStream in = c.getContentResolver().openInputStream(source); OutputStream to = new FileOutputStream(out)) {
            if (in == null) throw new IOException();
            byte[] block = new byte[65536];
            long total = 0;
            for (int n; (n = in.read(block)) > 0; total += n) {
                if (total > (subtitle ? 64L << 20 : 4L << 30)) throw new Hub.Problem("This file is too large to add.");
                to.write(block, 0, n);
            }
        } catch (IOException | RuntimeException e) {
            out.delete();
            throw e instanceof IOException ? (IOException) e : new IOException(e);
        }
        return new Extra("file://" + PlaylistFiles.encodePath(out.getPath()), name, subtitle);
    }

    static Extra store(Context c, byte[] data, String name) throws IOException {
        String type = SubtitleText.format(data);
        if (type == null) throw new Hub.Problem("This download is not a subtitle file.");
        String base = name.replaceAll("[^\\p{L}\\p{N} ._()-]", "_");
        if (base.length() > 80) base = base.substring(0, 80);
        File out = new File(folder(c), System.currentTimeMillis() + "-" + base + "." + type);
        try (OutputStream to = new FileOutputStream(out)) { to.write(data); }
        return new Extra("file://" + PlaylistFiles.encodePath(out.getPath()), name, true);
    }

    /** Lists saved tracks with removal. */
    static void manage(Activity a, String media) {
        List<Extra> all = list(a, media);
        if (all.isEmpty()) { Panel.report(a, "Added tracks", new String[]{"No tracks were added to this file."}); return; }
        String[] names = new String[all.size()];
        for (int i = 0; i < names.length; i++) names[i] = (all.get(i).subtitle ? "Subtitles   ·   " : "Audio   ·   ") + all.get(i).name;
        Panel.show(a, "Choose a track to remove", names, i -> Ask.confirm(a, "Remove this track?", all.get(i).name, "Remove", () -> {
            all.remove(i);
            save(a, media, all);
        }));
    }
}
