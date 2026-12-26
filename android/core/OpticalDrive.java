// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft.core;

import android.content.Context;
import android.hardware.usb.*;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Locale;

/**
 * A USB disc drive owned by the player. Call from a worker: every method can
 * wait for the drive. Close players that use {@link #path} before closing.
 */
public final class OpticalDrive implements AutoCloseable {
    static {
        System.loadLibrary("vlc");
        System.loadLibrary("craft");
    }

    public static final int NONE = 0, CD = 1, DVD = 2, BLURAY = 3, OTHER = 4;

    /** What the drive reports about itself and the disc. */
    public static final class Info {
        public final int medium, profile, protection, regionMask, regionScheme, regionState,
                regionChanges, discRegions;
        public final long size;
        Info(long[] v) {
            medium = (int)v[0]; profile = (int)v[1]; size = v[2]; protection = (int)v[3];
            regionMask = (int)v[4]; regionScheme = (int)v[5]; regionState = (int)v[6];
            regionChanges = (int)v[7]; discRegions = (int)v[8];
        }
        public String type() {
            switch (medium) {
                case CD: return "CD";
                case DVD: return "DVD";
                case BLURAY: return "Blu-ray";
                default: return "Unknown disc";
            }
        }
        /** The disc allows none of the regions this drive accepts. */
        public boolean regionMismatch() {
            return regionScheme == 1 && regionState != 0 && regionMask >= 0 && discRegions >= 0
                    && ((~regionMask & 255) & (~discRegions & 255)) == 0;
        }
        public String summary() {
            return String.format(Locale.ROOT, "%s, profile %04x, %.2f GB, protection %d, "
                    + "drive region mask %02x scheme %d state %d, disc region mask %02x", type(),
                    profile, size / 1e9, protection, regionMask & 255, regionScheme, regionState,
                    discRegions & 255);
        }
    }

    public static final class NotOptical extends IOException {
        NotOptical() { super("This USB device is not a disc drive"); }
    }

    private static native void environment(String name, String value);
    private static native long open(int fd, int iface, int in, int out);
    private static native void free(long handle);
    private static native void cancel(long handle);
    private static native long[] identify(long handle, int waitMs);
    private static native int[] tracks(long handle);
    private static native void publish(long handle, String path);
    private static native boolean changed(long handle);
    private static native boolean tray(long handle, boolean load);
    private static native int sense(long handle);
    private static native String error(long handle);
    private static native int read(long handle, long offset, byte[] into, int size);

    private final UsbDeviceConnection connection;
    private final UsbInterface iface;
    private long handle;
    /** Stands for the drive in VLC locations, as in dvd:// followed by this path. */
    public final String path;
    private Info info;

    public static UsbInterface optical(UsbDevice device) {
        for (int i = 0; i < device.getInterfaceCount(); i++) {
            UsbInterface f = device.getInterface(i);
            if (f.getInterfaceClass() == UsbConstants.USB_CLASS_MASS_STORAGE
                    && f.getInterfaceSubclass() == 6 && f.getInterfaceProtocol() == 0x50) return f;
        }
        return null;
    }

    /** Keeps what the disc libraries store in private storage. Call before they are used. */
    public static File prepare(Context context) throws IOException {
        File cache = new File(context.getNoBackupFilesDir(), "disc");
        File keys = new File(cache, "css");
        if (!keys.isDirectory() && !keys.mkdirs()) throw new IOException("No room for disc data");
        environment("DVDCSS_CACHE", keys.getPath());
        environment("AACS_HOME", cache.getPath());
        environment("XDG_CACHE_HOME", cache.getPath());
        return cache;
    }

    /**
     * Claiming takes the device away from Android. Only pass one that cannot
     * back a mounted volume. Anything but a disc drive is given back at once.
     */
    public OpticalDrive(Context context, UsbManager usb, UsbDevice device) throws IOException {
        iface = optical(device);
        if (iface == null) throw new IOException("This USB device needs a protocol that is not supported");
        UsbEndpoint in = null, out = null;
        for (int i = 0; i < iface.getEndpointCount(); i++) {
            UsbEndpoint ep = iface.getEndpoint(i);
            if (ep.getType() != UsbConstants.USB_ENDPOINT_XFER_BULK) continue;
            if (ep.getDirection() == UsbConstants.USB_DIR_IN) in = ep; else out = ep;
        }
        if (in == null || out == null) throw new IOException("USB drive has no data connection");
        File cache = prepare(context);
        // The libraries check that the path exists. Its contents are never read.
        File node = new File(cache, "drive");
        if (!node.exists()) new FileOutputStream(node).close();
        path = node.getCanonicalPath();

        connection = usb.openDevice(device);
        if (connection == null) throw new IOException("Cannot open the USB drive");
        boolean ready = false;
        try {
            if (!connection.claimInterface(iface, true)) throw new IOException("The USB drive is in use");
            handle = open(connection.getFileDescriptor(), iface.getId(), in.getAddress(), out.getAddress());
            if (handle == 0) throw new NotOptical();
            ready = true;
        } finally {
            if (!ready) connection.close();
        }
    }

    /** Waits for the disc to spin up. Players of the old disc must be closed. */
    public synchronized Info identify() throws IOException {
        info = null;
        long[] values = identify(live(), 30000);
        if (values == null) throw new IOException(error(handle));
        info = new Info(values);
        publish(handle, path);
        android.util.Log.i("CraftDisc", info.summary());
        return info;
    }

    /** Audio or Video CD tracks as {number, seconds, video}, empty for other discs. */
    public synchronized int[][] cdTracks() {
        int[] rows = info == null || info.medium != CD ? null : tracks(live());
        int[][] result = new int[rows == null ? 0 : rows.length / 3][];
        for (int i = 0; i < result.length; i++) result[i] = new int[]{rows[i * 3], rows[i * 3 + 1] / 75, rows[i * 3 + 2]};
        return result;
    }
    /** Player location of a CD track in the open drive. */
    public static String cdTrack(int number) { return "craftcd:" + number; }

    public synchronized Info info() { return info; }
    public synchronized boolean discChanged() { return changed(live()); }
    public synchronized void eject() throws IOException {
        // A refused eject leaves the disc mounted and readable.
        if (!tray(live(), false)) throw new IOException(error(handle));
        info = null;
    }
    public synchronized void closeTray() throws IOException {
        if (!tray(live(), true)) throw new IOException(error(handle));
    }
    /** Sense key, code and qualifier of the last refusal as 0xKKCCQQ. */
    public synchronized int lastSense() { return sense(live()); }
    public synchronized String lastError() { return error(live()); }
    public synchronized int read(long offset, byte[] into, int size) { return read(live(), offset, into, size); }
    synchronized long nativeHandle() { return live(); }

    private long live() {
        if (handle == 0) throw new IllegalStateException("Drive closed");
        return handle;
    }

    @Override public synchronized void close() {
        if (handle == 0) return;
        long old = handle;
        handle = 0;
        cancel(old);
        free(old);
        try { connection.releaseInterface(iface); }
        finally { connection.close(); }
    }
}
