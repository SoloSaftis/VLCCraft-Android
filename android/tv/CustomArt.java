// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.provider.MediaStore;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Private, sampled copies. A new name per replacement also invalidates in-flight thumbnails. */
final class CustomArt {
    private static SharedPreferences store(Context c) {
        return c.getSharedPreferences("library-art", Context.MODE_PRIVATE);
    }

    private static String id(String key) {
        return UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)).toString();
    }

    static Uri resolve(Context c, String key, Uri automatic) {
        if (key == null) return automatic;
        String name = store(c).getString(id(key), "");
        return name.isEmpty() ? automatic : Uri.parse("library-art:" + name);
    }

    static Bitmap load(Context c, Uri uri) {
        String name = uri.getSchemeSpecificPart();
        if (!name.matches("[a-f0-9-]{36}")) return null;
        return BitmapFactory.decodeFile(new File(c.getDir("covers", 0), name).getPath());
    }

    static Bitmap playing(Context c, Uri song) {
        if (!"media".equals(song.getAuthority()) || !store(c).contains("albums")) return null;
        String album = MediaStore.Audio.Media.ALBUM_ID;
        try (android.database.Cursor cursor = c.getContentResolver().query(song, new String[]{album}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst() && !cursor.isNull(0)) {
                Uri art = resolve(c, Artwork.album(cursor.getLong(0)).toString(), null);
                if (art != null) return load(c, art);
            }
        } catch (RuntimeException ignored) {}
        return null;
    }

    static void tool(Hub hub, Screen screen, String key) {
        screen.tools.add(new Screen.Tool("Artwork", false, () -> {
            Map<String,Runnable> choices = new LinkedHashMap<>();
            actions(hub, choices, key);
            MediaActions.menu(hub, screen.title, choices);
        }));
    }

    static void actions(Hub hub, Map<String,Runnable> actions, String key) {
        if (key == null) return;
        actions.put("Choose artwork…", () -> new Browser(hub).image(uri -> change(hub, key, uri)));
        if (store(hub.activity).contains(id(key)))
            actions.put("Use automatic artwork", () -> change(hub, key, null));
    }

    private static void change(Hub hub, String key, Uri source) {
        hub.background(() -> {
            try { save(hub.activity, key, source); }
            catch (IOException | RuntimeException | OutOfMemoryError e) {
                throw new Hub.Problem("Could not save artwork. Choose a readable image up to 16 MB and check free space.");
            }
            return () -> {
                hub.toast(source == null ? "Using automatic artwork" : "Artwork saved");
                if (hub.showing()) hub.reload();
            };
        });
    }

    private static synchronized void save(Context c, String key, Uri source) throws IOException {
        File dir = c.getDir("covers", 0);
        String next = null;
        if (source != null) {
            Bitmap image;
            try (InputStream in = c.getContentResolver().openInputStream(source)) {
                if (in == null || (image = Artwork.decode(Artwork.bytes(in, 16 << 20))) == null) throw new IOException();
            }
            next = UUID.randomUUID().toString();
            File file = new File(dir, next);
            try (OutputStream out = new FileOutputStream(file)) {
                if (!image.compress(Bitmap.CompressFormat.PNG, 100, out)) throw new IOException();
            } catch (IOException | RuntimeException | OutOfMemoryError e) {
                file.delete();
                throw e;
            } finally { image.recycle(); }
        }
        SharedPreferences prefs = store(c);
        String id = id(key), old = prefs.getString(id, null);
        SharedPreferences.Editor edit = prefs.edit().putString(id, next);
        if (key.startsWith("content://media/external/audio/albumart/")) edit.putBoolean("albums", true);
        if (!edit.commit()) {
            prefs.edit().putString(id, old).apply();
            if (next != null) new File(dir, next).delete();
            throw new IOException();
        }
        if (old != null && old.matches("[a-f0-9-]{36}")) new File(dir, old).delete();
    }
}
