// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft.core;

import android.view.Surface;
import java.io.FileDescriptor;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Single-file player. Call from the playback worker and close before releasing surfaces. */
public final class Player implements AutoCloseable {
    static {
        System.loadLibrary("vlc");
        System.loadLibrary("craft");
    }

    public static final int FILE = 0, BLURAY = 1, DVD = 2, DVD_FEATURE = 3;
    private static native int selectFeature(long handle);
    public synchronized int selectFeature() { return platform == null ? selectFeature(live()) : -1; }
    private long handle;
    /** For Media and PlayerExtras, with the lock held. Zero for platform playback or after close. */
    synchronized long engine() { return platform == null ? handle : 0; }
    private final DolbyPlayback platform;
    private final boolean softwarePicture;
    private boolean audioChoicePending;
    private static native boolean dvdMenu(long handle);
    private static native void navigate(long handle, int direction);
    public synchronized boolean inDvdMenu() { return platform == null && dvdMenu(live()); }
    public synchronized void navigate(int direction) { if (platform == null) navigate(live(), direction); }
    private final Surface video, subtitles;
    private final Layout listener;
    private final int width, height;
    public interface Layout {
        // Android passes the display and placed rectangle, already corrected for sample aspect.
        void resize(int width, int height, int placedWidth, int placedHeight, int x, int y);
    }

    public Player(int fd, Surface video, Surface subtitles, Layout listener, int disc, int width, int height, String folder, boolean software, boolean gpu, String[] effects, boolean network) throws IOException {
        if (!video.isValid()) throw new IOException("Video surface is unavailable");
        this.video = video;
        this.subtitles = subtitles;
        this.listener = listener;
        this.width = width;
        this.height = height;
        platform = null;
        // Mirrors the codec arguments in player.c. Direct hardware surfaces
        // cannot feed the CPU adjustment and deinterlace filters.
        audioChoicePending = disc == FILE && !network;
        softwarePicture = disc == DVD || disc == DVD_FEATURE || (disc == FILE && software && !gpu);
        handle = open(fd, disc, software, gpu, effects, network, folder == null ? null : (folder + "\0").getBytes(java.nio.charset.StandardCharsets.UTF_8));
        if (handle == 0) throw new IOException("Unable to start VLC playback");
    }

    /** Only for a preflighted Dolby Vision file and compatible direct display. */
    public Player(FileDescriptor fd, Surface video, Surface subtitles, Layout listener,
                  int width, int height, boolean holdEnd) throws IOException {
        if (!video.isValid()) throw new IOException("Video surface is unavailable");
        this.video = video;
        this.subtitles = subtitles;
        this.listener = listener;
        this.width = width;
        this.height = height;
        softwarePicture = false;
        platform = new DolbyPlayback(fd, video, listener, holdEnd);
    }

    public boolean platformPlayback() { return platform != null; }

    // Called by the Android video output on native threads.
    public Surface getVideoSurface() { return video; }
    public Surface getSubtitlesSurface() { return subtitles; }
    public int registerNative(long window) {
        if (!video.isValid()) return 0;
        if (width > 0 && height > 0) nativeOnWindowSize(window, width, height);
        // Register the layout listener and request direct MediaCodec output.
        return listener == null ? 1 : (1 | 2 | 4);
    }
    public void unregisterNative() {}
    public void setVideoLayout(int w, int h, int vw, int vh, int x, int y) {
        if (listener != null) listener.resize(w, h, vw, vh, x, y);
    }
    private native void nativeOnMouseEvent(long window, int action, int button, int x, int y);
    private native void nativeOnWindowSize(long window, int width, int height);

    private native long open(int fd, int disc, boolean software, boolean gpu, String[] effects, boolean network, byte[] folder);
    private static native void destroy(long handle);
    private static native void setPaused(long handle, boolean paused);
    private static native boolean seekable(long handle);
    public synchronized boolean seekable() { return platform != null || seekable(live()); }
    private static native long subtitleDelay(long handle);
    public synchronized long subtitleDelayMs() { return platform != null ? 0 : subtitleDelay(live()) / 1000; }
    private static native boolean seekTo(long handle, long timeUs);
    public synchronized boolean seekToMs(long timeMs) { return platform != null ? platform.seek(timeMs) : seekTo(live(), timeMs * 1000L); }
    private static native boolean jump(long handle, long deltaUs);
    private static native long time(long handle, boolean duration);
    public synchronized long timeMs(boolean duration) { return platform != null ? platform.time(duration) : time(live(), duration) / 1000; }
    private static native int state(long handle);
    private static native float videoRate(long handle);
    public synchronized float videoRate() { return platform != null ? platform.fps : videoRate(live()); }

    // VLC metadata uses standard UTF-8 rather than JNI modified UTF-8.
    private static native byte[] snapshot(long handle);
    private static native byte[] problem(long handle);
    /** First error the engine wants shown as {title, text}, or null. */
    public synchronized String[] problem() {
        if (platform != null || handle == 0) return null;
        String[] parts = new String(problem(handle), StandardCharsets.UTF_8).split("\n", 2);
        return parts.length == 2 ? parts : null;
    }
    public synchronized String stats() {
        if (platform != null) return platform.stats();
        return new String(snapshot(live()), StandardCharsets.UTF_8);
    }

    private static native byte[][] trackLabels(long handle, boolean subtitles);
    public synchronized String[] tracks(boolean subtitles) {
        if (platform != null) return subtitles ? new String[0] : platform.audioTracks();
        return decodeLabels(trackLabels(live(), subtitles));
    }

    private static native int[] audioMenuEncodings(long handle);
    /** Source AudioFormat encoding IDs in the last tracks(false) order. A zero
     * means no known passthrough mapping. This does not measure receiver output.
     * The platform player has no VLC menu snapshot and returns an empty array. */
    public synchronized int[] audioEncodings() {
        return platform == null ? audioMenuEncodings(live()) : new int[0];
    }

    private static String[] decodeLabels(byte[][] labels) {
        String[] result = new String[labels.length];
        for (int i = 0; i < labels.length; i++)
            result[i] = new String(labels[i], StandardCharsets.UTF_8).replace('\n', ' ').replace('\r', ' ');
        return result;
    }

    private static native void chooseTrack(long handle, boolean subtitles, int index);
    /** Select from the most recent tracks() list for this type. Pass -1 to hide subtitles. */
    public synchronized void selectTrack(boolean subtitles, int index) {
        if (!subtitles) audioChoicePending = false;
        if (platform == null) chooseTrack(live(), subtitles, index);
        else if (!subtitles) platform.selectAudio(index);
    }

    private static native boolean preferAudio(long handle, long mask);

    /** Once at playback start for an opted-in local movie. The mask uses audioDevice()
     * conventions. True means a different track was requested, not receiver lock. */
    public synchronized boolean chooseBestAudio(long mask) {
        if (!audioChoicePending || platform != null || handle == 0 || mask < -1) return false;
        audioChoicePending = false;
        return preferAudio(handle, mask);
    }

    private static native boolean changeSpeed(long handle, float rate);
    public synchronized boolean setSpeed(float rate) {
        return rate >= 0.25f && rate <= 4f && (platform != null ? platform.speed(rate) : changeSpeed(live(), rate));
    }

    private static native byte[][] chapterLabels(long handle);
    public synchronized String[] chapters() { return platform != null ? new String[0] : decodeLabels(chapterLabels(live())); }

    private static native void chooseChapter(long handle, int index);
    public synchronized void setChapter(int index) { if (platform == null) chooseChapter(live(), index); }

    private static native void nextFrame(long handle);
    /** Advances one frame and leaves the player paused. */
    public synchronized void frame() { if (platform == null) nextFrame(live()); }

    private static native boolean changeDelay(long handle, boolean subtitles, long microseconds);
    public synchronized boolean setDelay(boolean subtitles, long milliseconds) {
        if (milliseconds > Long.MAX_VALUE / 1000 || milliseconds < Long.MIN_VALUE / 1000) return false;
        return platform == null && changeDelay(live(), subtitles, milliseconds * 1000);
    }

    private static native boolean chooseAudioDevice(long handle, long mask);
    /**
     * -1 selects stereo, 0 selects PCM. For encoded audio combine 1L << encoding
     * for supported Android AudioFormat encodings reported by the active route.
     * Success indicates acceptance of the request, not receiver confirmation.
     */
    public synchronized boolean audioDevice(long mask) {
        return platform == null && mask >= -1 && chooseAudioDevice(live(), mask);
    }

    private static native boolean applyFit(long handle, int w, int h, int numerator,
                                           int denominator, boolean crop, float zoom);
    public synchronized boolean videoFit(int w, int h, int numerator, int denominator,
                                         boolean crop, float zoom) {
        return platform == null && handle != 0 && applyFit(handle, w, h, numerator, denominator, crop, zoom);
    }

    private static native boolean adjustVideo(long handle, int index, float value, boolean enable);
    private static native boolean deinterlaceVideo(long handle, int mode);
    private static final int[] NEUTRAL = {100, 100, 0, 100, 100};
    private final int[] picture = NEUTRAL.clone();
    private int deinterlace;

    public synchronized boolean pictureAvailable() { return softwarePicture && handle != 0; }
    public synchronized int[] pictureValues() { return picture.clone(); }
    public synchronized int deinterlaceMode() { return deinterlace; }

    /** Brightness, contrast, hue in degrees, saturation, gamma. Other values in percent. */
    public synchronized boolean adjustPicture(int index, int value) {
        if (!pictureAvailable() || index < 0 || index >= picture.length) return false;
        if (picture[index] == value) return true;
        boolean enable = value != NEUTRAL[index];
        for (int i = 0; i < picture.length; ++i)
            if (i != index && picture[i] != NEUTRAL[i]) enable = true;
        if (!adjustVideo(handle, index, index == 2 ? value : value / 100f, enable)) return false;
        picture[index] = value;
        return true;
    }

    public synchronized boolean setDeinterlace(int mode) {
        if (!pictureAvailable() || !deinterlaceVideo(handle, mode)) return false;
        deinterlace = mode;
        return true;
    }

    public synchronized boolean resetPicture() {
        if (!pictureAvailable()) return false;
        for (int i = 0; i < picture.length; i++)
            if (!adjustPicture(i, NEUTRAL[i])) return false;
        return setDeinterlace(0);
    }

    private static native byte[][] equalizerNames();
    private static native float[] equalizerBands();
    private static native float[] presetGains(int preset);
    private static native boolean applyEqualizer(long handle, int preset, float preamp, float[] gains);

    public synchronized String[] equalizerPresets() {
        return platform == null ? decodeLabels(equalizerNames()) : new String[0];
    }

    /** Band frequencies in Hz, in the order expected by equalizer(). */
    public synchronized float[] equalizerFrequencies() {
        return platform == null ? equalizerBands() : new float[0];
    }

    /** Preamp followed by per-band gains in dB. Off and custom start at zero. */
    public synchronized float[] equalizerValues(int preset) {
        return platform == null ? presetGains(preset) : new float[0];
    }

    /** -1 disables filtering, -2 uses preamp and band gains, other IDs select presets. */
    public synchronized boolean equalizer(int preset, float preamp, float[] gains) {
        return platform == null && applyEqualizer(live(), preset, preamp, gains);
    }

    private static native boolean readSpectrum(long handle, float[] dst);
    public synchronized boolean readLevels(float[] dst) {
        return handle != 0 && readSpectrum(handle,dst);
    }

    /** Result of command(). status is 0 on success, UNKNOWN when the engine has no such command. */
    public static final class Reply {
        public static final int UNKNOWN = -1000, MISSING = -2;
        public final int status;
        public final String text;
        public Reply(int status, String text) { this.status = status; this.text = text; }
    }
    private static native byte[] control(long handle, byte[] line);
    /** The desktop's text commands and key-<action> names, for this player only. See core/control.c. */
    public synchronized Reply command(String... words) {
        if (platform != null || handle == 0 || words.length == 0 || words.length > 3) return new Reply(Reply.UNKNOWN, "");
        StringBuilder line = new StringBuilder();
        for (String word : words) line.append(word.replace("\0", "")).append('\0');
        byte[] raw = control(handle, line.append("\0\0").toString().getBytes(StandardCharsets.UTF_8));
        if (raw == null) return new Reply(Reply.UNKNOWN, "");
        String text = new String(raw, StandardCharsets.UTF_8);
        int end = text.indexOf('\n');
        return new Reply(Integer.parseInt(text.substring(0, end)), text.substring(end + 1));
    }
    private static native byte[][] titleRows(long handle);
    private static native int currentTitle(long handle);
    private static native void chooseTitle(long handle, int index);
    private static native int currentChapter(long handle);
    private static native int menuVisible(long handle);
    private static native void topMenu(long handle);
    /** The engine reports visible Blu-ray menus and accepts --bluray-angle. */
    public static native boolean discControls();

    /** Rows of flags, milliseconds and name. Flag 1 marks a menu, flag 2 interactive content. */
    public synchronized String[] titles() { return platform == null ? decodeLabels(titleRows(live())) : new String[0]; }
    public synchronized int title() { return platform == null ? currentTitle(live()) : -1; }
    public synchronized void setTitle(int index) { if (platform == null) chooseTitle(live(), index); }
    public synchronized int chapter() { return platform == null ? currentChapter(live()) : -1; }
    /** -1 when unknown, otherwise 1 while a Blu-ray menu is on screen. */
    public synchronized int menuVisible() { return platform == null ? menuVisible(live()) : 0; }
    public synchronized void topMenu() { if (platform == null) topMenu(live()); }

    private long live() {
        if (handle == 0) throw new IllegalStateException("Closed player");
        return handle;
    }
    public synchronized int state() { return platform != null ? platform.state : state(live()); }
    public synchronized void setPaused(boolean paused) {
        if (platform != null) platform.pause(paused);
        else setPaused(live(), paused);
    }
    public synchronized boolean seekSeconds(int seconds) {
        return platform != null ? platform.seek(platform.time(false) + seconds * 1000L)
                                : jump(live(), seconds * 1000000L);
    }
    @Override public synchronized void close() {
        if (platform != null) platform.close();
        if (handle != 0) {
            destroy(handle);
            handle = 0;
        }
    }
}
