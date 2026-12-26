// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft.core;

import android.os.ParcelFileDescriptor;
import android.os.RemoteException;
import android.content.ContentProviderClient;
import android.content.ContentResolver;
import android.net.Uri;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Worker-owned UDF volume. The drive grant is opened once, then held until unmount. */
public final class VirtualDisc implements AutoCloseable {
    static {
        System.loadLibrary("vlc");
        System.loadLibrary("craft");
    }
    // A proxy file descriptor alone does not keep its USB provider runnable.
    private final ContentProviderClient provider;
    private final ParcelFileDescriptor source;
    private long volume;
    private boolean closed;
    public final String label;
    /** DVD-Video, Blu-ray movie, DVD-Audio. */
    public final boolean video, movie, audio;
    /** CD tracks as {number, seconds, video}. */
    public final int[][] tracks;
    /** The player's own USB drive, or null for a disc from another provider. */
    public final OpticalDrive drive;
    private static native long mount(int fd);
    private static native long mountDrive(long drive);
    private static native void release(long handle);
    private static native String name(long handle);
    private static native boolean hasVideo(long handle);
    private static native boolean hasMovie(long handle);
    private static native boolean hasAudio(long handle);
    private static native boolean entries(long handle, String path, List<String> names);

    /** Takes over an identified drive and closes it with this volume. */
    public VirtualDisc(OpticalDrive drive) throws IOException {
        this.drive = drive;
        provider = null;
        source = null;
        tracks = drive.cdTracks();
        volume = mountDrive(drive.nativeHandle());
        if (volume == 0 && tracks.length > 0) {
            label = tracks[0][2] == 1 ? "Video CD" : "Audio CD";
            video = movie = audio = false;
            return;
        }
        if (volume == 0) throw new IOException("This disc has no video file system");
        label = cleanName("Disc");
        video = hasVideo(volume);
        movie = hasMovie(volume);
        audio = hasAudio(volume);
    }

    private String cleanName(String fallback) {
        String id = name(volume);
        return id == null || id.trim().isEmpty() ? fallback : id.replaceAll("\\p{Cntrl}", " ").trim();
    }

    /** VLC location of a disc in the player's own drive, else null. */
    public String location() {
        return drive == null || !(movie || video || audio) ? null : (movie ? "bluray://" : video ? "dvd://" : "dvda://") + drive.path;
    }

    public VirtualDisc(ContentResolver resolver, Uri uri) throws IOException, RemoteException {
        drive = null;
        tracks = new int[0][];
        provider = resolver.acquireUnstableContentProviderClient(uri);
        if (provider == null) throw new IOException("USB provider unavailable");
        try {
            source = provider.openFile(uri, "r");
            if (source == null) throw new IOException("USB descriptor unavailable");
        } catch (IOException | RemoteException | RuntimeException | Error e) {
            provider.close();
            throw e;
        }
        try {
            volume = mount(source.getFd());
            if (volume == 0) throw new IOException("Cannot read UDF volume");
            label = cleanName("DVD");
            video = hasVideo(volume);
            movie = hasMovie(volume);
        audio = hasAudio(volume);
        } catch (IOException | RuntimeException | Error e) {
            close();
            throw e;
        }
    }

    public synchronized ParcelFileDescriptor openDisc() throws IOException {
        if (volume == 0 || source == null) throw new IOException("Unmounted");
        return source.dup();
    }

    public synchronized List<String> list(String path) throws IOException {
        List<String> names = new ArrayList<>();
        if (volume == 0 || !entries(volume, path, names)) throw new IOException("Cannot read folder");
        names.sort(String.CASE_INSENSITIVE_ORDER);
        return names;
    }

    /** Waits for a running directory read or title scan, so cancel that first. */
    public synchronized void eject() throws IOException {
        if (closed || drive == null) throw new IOException("Unmounted");
        drive.eject();
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        if (volume != 0) release(volume);
        volume = 0;
        if (drive != null) { drive.close(); return; }
        try { source.close(); } catch (IOException ignored) {}
        finally { provider.close(); }
    }
}
