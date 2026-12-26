// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft.probe;

import android.content.*;
import android.database.Cursor;
import android.hardware.usb.*;
import android.net.Uri;
import android.os.*;
import android.os.storage.*;
import android.system.*;
import io.github.solosaftis.vlccraft.usb.*;
import java.io.*;
import java.util.UUID;

/** One-shot, read-only handoff to the installed player. No network or disk copy. */
public final class DiscProvider extends ContentProvider {
    private static Uri ticket;
    private static volatile String lastFailure;
    static String takeFailure() {
        String failure = lastFailure;
        lastFailure = null;
        return failure;
    }
    private static UsbDevice device;
    private static UsbInterface iface;
    static synchronized Uri prepare(UsbDevice d, UsbInterface f, boolean dvd) {
        lastFailure = null;
        device = d;
        iface = f;
        return ticket = Uri.parse("content://io.github.solosaftis.vlccraft.probe.disc/" + (dvd ? "dvd/" : "bd/") + UUID.randomUUID());
    }
    public boolean onCreate() { return true; }
    public String getType(Uri uri) { return "application/octet-stream"; }
    public Cursor query(Uri u,String[] p,String s,String[] a,String order) { return null; }
    public Uri insert(Uri u,ContentValues values) { throw new UnsupportedOperationException(); }
    public int update(Uri u,ContentValues values,String s,String[] a) { throw new UnsupportedOperationException(); }
    public int delete(Uri u,String s,String[] a) { throw new UnsupportedOperationException(); }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        UsbDevice drive;
        UsbInterface selected;
        synchronized (DiscProvider.class) {
            if (!"r".equals(mode) || !uri.equals(ticket)) throw new FileNotFoundException();
            ticket = null;
            drive = device;
            selected = iface;
        }
        long identity = Binder.clearCallingIdentity();
        AndroidOpticalPipe pipe = null;
        HandlerThread thread = new HandlerThread("Optical reads");
        try {
            StorageManager sm = getContext().getSystemService(StorageManager.class);
            pipe = new AndroidOpticalPipe(getContext().getSystemService(UsbManager.class), drive, selected);
            final AndroidOpticalPipe connection = pipe;
            OpticalProbe disc = new OpticalProbe(connection);
            disc.sector16();
            disc.describe();
            boolean dvd = "dvd".equals(uri.getPathSegments().get(0));
            if (disc.medium() != (dvd ? OpticalProbe.Medium.DVD : OpticalProbe.Medium.BLURAY))
                throw new IOException("Disc changed. Scan again.");
            thread.start();
            return sm.openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY, new ProxyFileDescriptorCallback() {
                public long onGetSize() { return disc.size(); }
                public int onRead(long offset, int size, byte[] into) throws ErrnoException {
                    try {
                        return disc.readAt(offset, size, into);
                    } catch (IOException e) {
                        lastFailure = "Disc read failed. " + e.getMessage() + ". Scan again to retry.";
                        android.util.Log.w("DiscReader","Read failed: " + e.getMessage());
                        throw new ErrnoException("disc read", OsConstants.EIO);
                    }
                }
                public void onRelease() {
                    try { connection.close(); }
                    finally { thread.quitSafely(); }
                }
            }, new Handler(thread.getLooper()));
        } catch (IOException | RuntimeException e) {
            lastFailure = e instanceof IOException ? e.getMessage() : "Drive unavailable.";
            if (pipe != null) pipe.close();
            if (thread.isAlive()) thread.quitSafely();
            throw new FileNotFoundException("Optical device unavailable");
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }
}
