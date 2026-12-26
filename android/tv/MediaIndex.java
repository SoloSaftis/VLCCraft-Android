// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.content.*;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import android.text.TextUtils;
import java.util.*;

/** Snapshot of the media Android has indexed. Worker thread only. */
final class MediaIndex {
    static final class Item {
        Uri uri;
        String title = "", artist = "", album = "", albumArtist = "", genre = "", folder = "", file = "";
        long albumId, duration, added, size;
        int track, disc, year, width, height;
        boolean music;
        String series;
        int season = -1, episode = -1;

        Library.Entry entry() {
            String name = title;
            if (music) {
                if (!artist.isEmpty()) name += "   ·   " + artist;
                if (!album.isEmpty()) name += "   ·   " + album;
            }
            return new Library.Entry(uri, name, music);
        }
        Uri art() { return music ? Artwork.album(albumId) : uri; }
    }

    final List<Item> videos = new ArrayList<>(), songs = new ArrayList<>();
    private static MediaIndex cached;
    private static long cachedAt;

    private MediaIndex() {}

    static String permission(boolean music) {
        return Build.VERSION.SDK_INT >= 33 ? music ? "android.permission.READ_MEDIA_AUDIO" : "android.permission.READ_MEDIA_VIDEO"
            : "android.permission.READ_EXTERNAL_STORAGE";
    }
    static boolean allowed(Context c, boolean music) {
        return c.checkSelfPermission(permission(music)) == PackageManager.PERMISSION_GRANTED;
    }

    static synchronized void invalidate() { cached = null; }

    /** Includes items in hidden folders only when asked. */
    static synchronized MediaIndex read(Context c, Set<String> hidden) {
        if (cached == null || SystemClock.elapsedRealtime() - cachedAt > 8000) {
            MediaIndex m = new MediaIndex();
            if (allowed(c, false)) m.query(c, false);
            if (allowed(c, true)) m.query(c, true);
            cached = m;
            cachedAt = SystemClock.elapsedRealtime();
        }
        if (hidden.isEmpty()) return cached;
        MediaIndex shown = new MediaIndex();
        for (Item i : cached.videos) if (!hidden.contains(i.folder)) shown.videos.add(i);
        for (Item i : cached.songs) if (!hidden.contains(i.folder)) shown.songs.add(i);
        return shown;
    }

    private static String text(Cursor row, String column) {
        int i = row.getColumnIndex(column);
        String v = i < 0 ? null : row.getString(i);
        return TextUtils.isEmpty(v) || MediaStore.UNKNOWN_STRING.equals(v) ? "" : v;
    }
    private static long number(Cursor row, String column) {
        int i = row.getColumnIndex(column);
        return i < 0 || row.isNull(i) ? 0 : row.getLong(i);
    }

    private void query(Context c, boolean music) {
        Uri table = music ? MediaStore.Audio.Media.EXTERNAL_CONTENT_URI : MediaStore.Video.Media.EXTERNAL_CONTENT_URI;
        List<String> columns = new ArrayList<>(Arrays.asList("_id", "_display_name", "title", "duration", "date_added", "_size"));
        Collections.addAll(columns, music ? new String[]{"artist", "album", "album_id", "track", "year"} : new String[]{"width", "height"});
        List<String> extra = new ArrayList<>(columns);
        if (Build.VERSION.SDK_INT >= 29) Collections.addAll(extra, "relative_path", "volume_name");
        else extra.add("_data");
        if (Build.VERSION.SDK_INT >= 30 && music) Collections.addAll(extra, "genre", "album_artist");
        Cursor rows;
        try { rows = c.getContentResolver().query(table, extra.toArray(new String[0]), null, null, null); }
        catch (IllegalArgumentException vendorWithoutColumns) {
            rows = c.getContentResolver().query(table, columns.toArray(new String[0]), null, null, null);
        }
        if (rows == null) return;
        Map<Long,Item> byId = new HashMap<>();
        try (Cursor row = rows) {
            while (row.moveToNext()) {
                Item i = new Item();
                long id = number(row, "_id");
                i.uri = ContentUris.withAppendedId(table, id);
                i.music = music;
                i.file = text(row, "_display_name");
                i.title = music ? text(row, "title") : i.file;
                if (i.title.isEmpty()) i.title = i.file.isEmpty() ? "Untitled" : i.file;
                i.duration = number(row, "duration");
                i.added = number(row, "date_added");
                i.size = number(row, "_size");
                i.folder = folder(row);
                if (music) {
                    i.artist = text(row, "artist");
                    i.album = text(row, "album");
                    i.albumArtist = text(row, "album_artist");
                    i.albumId = number(row, "album_id");
                    i.genre = text(row, "genre");
                    // MediaStore packs the disc number as thousands.
                    int track = (int) number(row, "track");
                    i.disc = track / 1000;
                    i.track = track % 1000;
                    i.year = (int) number(row, "year");
                    songs.add(i);
                    byId.put(id, i);
                } else {
                    i.width = (int) number(row, "width");
                    i.height = (int) number(row, "height");
                    SubtitleText.Identity show = SubtitleText.identify(i.file);
                    if (show.season >= 0) {
                        i.series = show.title.isEmpty() ? "Episodes without a series name" : show.title;
                        i.season = show.season;
                        i.episode = show.episode;
                    }
                    videos.add(i);
                }
            }
        }
        if (music && Build.VERSION.SDK_INT < 30) genres(c, byId);
    }

    private static String folder(Cursor row) {
        String path = text(row, "relative_path");
        if (Build.VERSION.SDK_INT < 29) {
            path = text(row, "_data");
            int end = path.lastIndexOf('/');
            path = end <= 0 ? "" : path.substring(0, end);
            return path.startsWith("/storage/emulated/0/") ? path.substring(20) : path;
        }
        String volume = text(row, "volume_name");
        if (path.endsWith("/")) path = path.substring(0, path.length() - 1);
        if (path.isEmpty()) path = "Root";
        return volume.isEmpty() || volume.equals("external_primary") ? path : volume + " / " + path;
    }

    private static void genres(Context c, Map<Long,Item> byId) {
        try (Cursor all = c.getContentResolver().query(MediaStore.Audio.Genres.EXTERNAL_CONTENT_URI,
                new String[]{"_id", "name"}, null, null, null)) {
            while (all != null && all.moveToNext()) {
                String name = all.getString(1);
                if (TextUtils.isEmpty(name)) continue;
                try (Cursor members = c.getContentResolver().query(MediaStore.Audio.Genres.Members.getContentUri("external", all.getLong(0)),
                        new String[]{"audio_id"}, null, null, null)) {
                    while (members != null && members.moveToNext()) {
                        Item i = byId.get(members.getLong(0));
                        if (i != null) i.genre = name;
                    }
                }
            }
        } catch (RuntimeException ignored) {
            // Genres are optional on some vendor providers.
        }
    }
}
