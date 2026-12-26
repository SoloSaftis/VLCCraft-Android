// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.content.Intent;
import android.net.Uri;
import java.io.File;
import java.io.InputStream;
import java.util.*;

/** Files, links and playlists that other apps or the launcher open with VLCCraft. */
final class Incoming {
    private Incoming() {}

    /** False when TV.java should handle the intent itself. */
    static boolean open(Hub hub, Intent intent) {
        String action = intent.getAction();
        if (Intent.ACTION_VIEW.equals(action) && intent.hasExtra(WatchNext.RESUME)) {
            String uri = intent.getStringExtra(WatchNext.RESUME), title = intent.getStringExtra(WatchNext.TITLE);
            // Another app could send this too, so it accepts only what the history could hold.
            if (uri == null || !Tracks.persistent(uri)) return false;
            if (uri.startsWith("file:") && !new File(String.valueOf(Uri.parse(uri).getPath())).canRead()) {
                hub.toast("This file is not available.");
                return false;
            }
            hub.play(Collections.singletonList(MediaActions.entry(uri, title == null ? "" : title, false)), 0);
            return true;
        }
        if (Intent.ACTION_SEND.equals(action)) {
            Uri stream = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (stream != null && "content".equals(stream.getScheme())) return content(hub, stream, intent.getType());
            CharSequence text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT);
            if (text != null) for (String word : text.toString().split("\\s+")) if (link(hub, word)) return true;
            hub.toast("This share has no media file or address.");
            return false;
        }
        Uri data = intent.getData();
        if (!Intent.ACTION_VIEW.equals(action) || data == null) return false;
        String scheme = data.getScheme();
        if ("content".equals(scheme)) {
            String authority = String.valueOf(data.getAuthority());
            return !authority.startsWith("io.github.solosaftis.vlccraft.probe") && content(hub, data, intent.getType());
        }
        if ("file".equals(scheme) && data.getPath() != null) {
            File f = new File(data.getPath());
            if (!f.canRead()) { hub.toast("Android does not allow access to this file. Open it from a file manager or VLCCraft's folders."); return false; }
            if (PlaylistFiles.supported(f.getName())) { playlist(hub, data, "file://" + PlaylistFiles.encodePath(f.getPath())); return true; }
            hub.play(Collections.singletonList(new Library.Entry(data, f.getName(), SubtitleText.audio(f.getName()))), 0);
            return true;
        }
        return link(hub, data.toString());
    }

    private static boolean link(Hub hub, String text) {
        Address a = Address.parse(text);
        if (a == null) return false;
        if (a.user != null) Logins.remember(a.uri, a.user, a.password);
        Network.play(hub, Uri.parse(a.uri));
        // An unread playlist needs a page behind it.
        return true;
    }

    private static boolean content(Hub hub, Uri uri, String type) {
        String mime = type == null ? "" : type.toLowerCase(Locale.ROOT);
        if (mime.contains("mpegurl") || mime.contains("scpls") || mime.contains("xspf")) { playlist(hub, uri, null); return false; }
        hub.background(() -> {
            String name = MediaTitle.resolve(hub.activity, uri, mime.startsWith("audio/") ? "Music" : "Video");
            if (PlaylistFiles.supported(name)) return () -> playlist(hub, uri, null);
            String own = null; // The sender can name a vaguer type than the provider.
            try { own = hub.activity.getContentResolver().getType(uri); } catch (RuntimeException ignored) {}
            String found = mime.isEmpty() ? String.valueOf(own) : mime;
            if (Disc.imageType(found) || Disc.imageType(own) || Disc.imageName(name)) return () -> hub.host.image(uri, name);
            return () -> hub.play(Collections.singletonList(new Library.Entry(uri, name, found.startsWith("audio/"))), 0);
        });
        return false;
    }

    private static void playlist(Hub hub, Uri uri, String base) {
        hub.background(() -> {
            List<Library.Entry> items = new ArrayList<>();
            try (InputStream in = hub.activity.getContentResolver().openInputStream(uri)) {
                if (in == null) throw new Hub.Problem("Could not read this playlist.");
                for (PlaylistFiles.Track t : PlaylistFiles.read(Artwork.bytes(in, 16 << 20), base).tracks) {
                    Address a = Address.parse(t.uri);
                    if (a != null && a.user != null) Logins.remember(a.uri, a.user, a.password);
                    String each = a == null ? t.uri : a.uri;
                    items.add(MediaActions.entry(each, t.title, SubtitleText.audio(Address.name(each))));
                }
            }
            if (items.isEmpty()) throw new Hub.Problem("This playlist has no entries that can be opened on this device.");
            return () -> hub.play(items, 0);
        });
    }
}
