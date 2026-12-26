// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Read-only UDF access to an ISO file or an optical drive descriptor. */
public final class DiscImage implements AutoCloseable {
    static {
        System.loadLibrary("vlc");
        System.loadLibrary("craft");
    }

    private long handle;
    private final VirtualDisc owner;
    private final Object lock;
    public final String label;

    private static native long mount(int fd, long drive);
    private static native void release(long handle);
    private static native byte[] name(long handle);
    private static native byte[][] entries(long handle, byte[] path);
    private static native byte[] contents(long handle, byte[] path, int limit);

    /** The descriptor is duplicated. The caller keeps its own copy. */
    public DiscImage(int fd) throws IOException { this(fd, null); }

    /** Reads the player's own USB drive. The volume cannot close during a call and refuses later ones. */
    public DiscImage(VirtualDisc disc) throws IOException { this(-1, disc); }

    private DiscImage(int fd, VirtualDisc disc) throws IOException {
        owner = disc;
        lock = disc == null ? this : disc;
        synchronized (lock) { handle = mount(fd, live()); }
        if (handle == 0) throw new IOException("Not a readable UDF image");
        byte[] id = name(handle);
        label = id == null ? "" : new String(id, StandardCharsets.UTF_8).replaceAll("\\p{Cntrl}", " ").trim();
    }

    private long live() { return owner == null ? 0 : owner.drive.nativeHandle(); }

    private static byte[] path(String value) {
        return ("/" + value + "\0").getBytes(StandardCharsets.UTF_8);
    }

    /** File names only. A missing folder gives an empty list. */
    public List<String> list(String folder) {
        List<String> names = new ArrayList<>();
        byte[][] rows;
        synchronized (lock) { live(); rows = handle == 0 ? null : entries(handle, path(folder)); }
        if (rows != null) for (byte[] row : rows) if (row != null) names.add(new String(row, StandardCharsets.UTF_8));
        return names;
    }

    /** Null when the file is missing, unreadable or larger than the limit. */
    public byte[] read(String file, int limit) {
        synchronized (lock) { live(); return handle == 0 ? null : contents(handle, path(file), limit); }
    }

    @Override public void close() {
        synchronized (lock) {
            if (handle != 0) release(handle);
            handle = 0;
        }
    }

    /** Blu-ray playlists through libbluray, in the order VLC uses for direct playback. */
    public static final class Scan implements AutoCloseable {
        static {
            // A folder is scanned without ever loading the outer class.
            System.loadLibrary("vlc");
            System.loadLibrary("craft");
        }

        private long scan;
        private final VirtualDisc owner;

        private static native long create(int fd, long drive, byte[] path);
        private static native byte[][] run(long scan);
        private static native void cancel(long scan);
        private static native void destroy(long scan);

        /** Pass a folder, or null to read the disc structure through the descriptor. */
        public Scan(int fd, String folder) throws IOException {
            owner = null;
            scan = create(fd, 0, folder == null ? null : (folder + "\0").getBytes(StandardCharsets.UTF_8));
            if (scan == 0) throw new IOException("Cannot read the disc");
        }

        /** Reads the player's own USB drive. Closing the volume waits for run(), so cancel first. */
        public Scan(VirtualDisc disc) throws IOException {
            owner = disc;
            synchronized (disc) { scan = create(-1, disc.drive.nativeHandle(), null); }
            if (scan == 0) throw new IOException("Cannot read the disc");
        }

        /** Tab-separated rows. The first describes the disc. Null after a failure or cancel. */
        public String[] run() {
            byte[][] rows;
            synchronized (owner == null ? this : owner) {
                if (owner != null) owner.drive.nativeHandle();
                rows = run(scan);
            }
            if (rows == null) return null;
            String[] result = new String[rows.length];
            for (int i = 0; i < rows.length; i++) result[i] = new String(rows[i], StandardCharsets.UTF_8);
            return result;
        }

        /** Safe from another thread until close(). */
        public void cancel() { cancel(scan); }

        /** Call on the thread that ran the scan, after nobody can cancel it any more. */
        @Override public void close() {
            if (scan != 0) destroy(scan);
            scan = 0;
        }
    }
}
