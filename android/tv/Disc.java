// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.content.Context;
import android.net.Uri;
import android.os.*;
import io.github.solosaftis.vlccraft.core.DiscImage;
import io.github.solosaftis.vlccraft.core.VirtualDisc;
import java.io.*;
import java.util.*;

/** One DVD or Blu-ray: a folder, an ISO file or a mounted USB drive. Fields change on the main thread. */
final class Disc {
    interface Opener { ParcelFileDescriptor open() throws IOException; }

    final Uri uri;
    /** Null when playback reads an image through a descriptor. */
    final String folder;
    final boolean usb;
    private final String fallback;
    private final Opener opener;
    /** Set for the player's own USB drive, which has no file descriptor. */
    private final VirtualDisc drive;
    private volatile String volume = "";
    private final Handler main = new Handler(Looper.getMainLooper());
    private Runnable changed = () -> {};

    /** Null until the first files were read. */
    DiscInfo info;
    boolean failed, scanned, naming;
    private Loader loader;

    private Disc(Uri uri, String folder, boolean usb, String fallback, Opener opener, VirtualDisc drive) {
        this.uri = uri;
        this.folder = folder;
        this.usb = usb;
        this.fallback = fallback;
        this.opener = opener;
        this.drive = drive;
    }

    static Disc folder(File root) {
        return new Disc(Uri.fromFile(root), root.getPath(), false, root.getName(), null, null);
    }

    static Disc image(Context context, Uri uri, String name) {
        Context app = context.getApplicationContext();
        return new Disc(uri, null, false, name.replaceFirst("(?i)\\.(iso|img|udf)$", ""), () -> {
            ParcelFileDescriptor file = app.getContentResolver().openFileDescriptor(uri, "r");
            if (file == null) throw new IOException("Image unavailable");
            return file;
        }, null);
    }

    static Disc usb(Uri uri, VirtualDisc drive) {
        return new Disc(uri, null, true, drive.label, drive::openDisc, drive.drive == null ? null : drive);
    }

    static boolean imageName(String name) {
        return name != null && name.toLowerCase(Locale.ROOT).matches(".*\\.(iso|udf)");
    }

    static boolean imageType(String mime) {
        return "application/x-iso9660-image".equals(mime) || "application/x-cd-image".equals(mime);
    }

    /** A disc for a file URI from history or a folder listing, otherwise null. */
    static Disc local(Context context, Uri uri) {
        if (!"file".equals(uri.getScheme()) || uri.getPath() == null) return null;
        File file = new File(uri.getPath());
        if (file.isDirectory()) return folder(file);
        return imageName(file.getName()) ? image(context, uri, file.getName()) : null;
    }

    String title() {
        String name = info == null || info.label.isEmpty() ? fallback : info.label;
        return name.replace('_', ' ').trim().isEmpty() ? "Disc" : name.replace('_', ' ').trim();
    }

    private DiscSource source() throws IOException {
        if (folder != null) return DiscSource.folder(new File(folder));
        try (ParcelFileDescriptor file = drive == null ? opener.open() : null) {
            DiscImage image = drive == null ? new DiscImage(file.getFd()) : new DiscImage(drive);
            volume = image.label;
            return new DiscSource() {
                @Override public List<String> list(String name) { return image.list(name); }
                @Override public byte[] read(String name, int limit) { return image.read(name, limit); }
                @Override public void close() { image.close(); }
            };
        }
    }

    /** Read what is still missing, then report every step to the current page. */
    void load(Context context, Runnable listener) {
        changed = listener;
        if (loader != null || failed || scanned && !naming) return;
        loader = new Loader(context.getApplicationContext(), null);
        loader.start();
    }

    /** Look the names up again after a setting or reviewed name changed. */
    void rename(Context context, Runnable listener) {
        cancel();
        changed = listener;
        naming = scanned;
        load(context, listener);
    }

    /** Playback started before the scan ended. Use the player's own title list for names. */
    void adopt(Context context, List<DiscInfo.Title> titles) {
        if (scanned || loader != null || info == null || titles.isEmpty()) return;
        loader = new Loader(context.getApplicationContext(), titles);
        loader.start();
    }

    /** Leaves the drive to playback. A later load() starts over. */
    void cancel() {
        changed = () -> {};
        if (loader != null) loader.cancel();
        loader = null;
    }

    private final class Loader extends Thread {
        private final Context context;
        private final List<DiscInfo.Title> playing;
        private DiscImage.Scan scan;
        private volatile boolean cancelled;

        Loader(Context context, List<DiscInfo.Title> playing) {
            super("VLCCraft disc");
            this.context = context;
            this.playing = playing;
        }

        synchronized void cancel() {
            cancelled = true;
            if (scan != null) scan.cancel();
        }

        private void post(Runnable step) {
            main.post(() -> {
                if (cancelled || loader != this) return;
                step.run();
                changed.run();
            });
        }

        private void playlists(DiscInfo next) throws IOException {
            try (ParcelFileDescriptor file = folder == null && drive == null ? opener.open() : null) {
                synchronized (this) {
                    if (cancelled) return;
                    scan = drive != null ? new DiscImage.Scan(drive) : new DiscImage.Scan(file == null ? -1 : file.getFd(), folder);
                }
                try {
                    String[] rows = scan.run();
                    if (rows != null) next.playlists(rows);
                } finally {
                    synchronized (this) {
                        scan.close();
                        scan = null;
                    }
                }
            }
        }

        @Override public void run() {
            try (DiscSource source = source()) {
                DiscInfo next = DiscInfo.open(source, volume);
                if (next == null) throw new IOException("No disc layout");
                boolean complete = scanned;
                if (complete) { // Names only.
                    next.titles = new ArrayList<>(info.titles);
                    next.main = info.main;
                } else {
                    post(() -> { if (info == null) info = next; });
                    if (playing != null) next.titles = playing;
                    else {
                        if (next.bluray) playlists(next);
                        else DvdIndex.read(source, next);
                        if (cancelled) return;
                    }
                }
                if (playing == null) post(() -> { info = next; scanned = naming = true; });
                DiscNames.apply(context, next, source, () -> cancelled);
                post(() -> { info = next; naming = false; loader = null; });
            } catch (IOException | RuntimeException | LinkageError e) {
                android.util.Log.w("VLCCraft", "Disc structure unavailable: " + e.getClass().getSimpleName());
                post(() -> { failed = info == null; scanned = true; naming = false; loader = null; });
            }
        }
    }
}
