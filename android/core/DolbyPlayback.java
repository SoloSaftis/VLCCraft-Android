// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft.core;

import android.media.AudioAttributes;
import android.media.MediaFormat;
import android.media.MediaPlayer;
import android.media.MediaPlayer.MetricsConstants;
import android.media.MediaPlayer.TrackInfo;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.PersistableBundle;
import android.view.Surface;

import java.io.FileDescriptor;
import java.io.IOException;
import java.util.ArrayList;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** In-process platform playback for preflighted files. All MediaPlayer calls
 * and callbacks share one looper, including prepare and release. */
final class DolbyPlayback implements AutoCloseable {
    // Match the native player's state codes consumed by TV.
    private static final int OPENING = 1, PLAYING = 2, PAUSED = 3, ENDED = 4, ERROR = 6;
    volatile int state = OPENING;
    volatile float fps;
    private volatile long position, duration;
    private final HandlerThread thread = new HandlerThread("VLCCraft-DV");
    private final Handler handler;
    private final ArrayList<Integer> audio = new ArrayList<>();
    private MediaPlayer media;
    private boolean closed;

    DolbyPlayback(FileDescriptor fd, Surface surface, Player.Layout listener, boolean holdEnd) throws IOException {
        thread.start();
        handler = new Handler(thread.getLooper());
        try {
            workerCall(() -> {
                media = new MediaPlayer();
                media.setOnErrorListener((p, what, extra) -> {
                    state = ERROR;
                    return true;
                });
                media.setOnCompletionListener(p -> {
                    if (state != ERROR) state = holdEnd ? PAUSED : ENDED;
                });
                media.setOnVideoSizeChangedListener((p, w, h) -> resize(listener, w, h));
                media.setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build());
                media.setDataSource(fd);
                media.setSurface(surface);
                media.prepare();
                if (!surface.isValid()) throw new IOException("Video surface closed");
                duration = media.getDuration();
                resize(listener, media.getVideoWidth(), media.getVideoHeight());
                readRate();
                media.start();
                state = PLAYING;
                handler.post(this::poll);
                return null;
            });
        } catch (IOException e) {
            close();
            throw e;
        }
    }

    private static void resize(Player.Layout listener, int w, int h) {
        if (listener != null && w > 0 && h > 0) listener.resize(w, h, w, h, 1, 1);
    }

    private void readRate() {
        try {
            for (TrackInfo track : media.getTrackInfo()) {
                if (track.getTrackType() != TrackInfo.MEDIA_TRACK_TYPE_VIDEO) continue;
                MediaFormat format = track.getFormat();
                if (format == null || !format.containsKey(MediaFormat.KEY_FRAME_RATE)) return;
                try { fps = format.getFloat(MediaFormat.KEY_FRAME_RATE); }
                catch (ClassCastException e) { fps = format.getInteger(MediaFormat.KEY_FRAME_RATE); }
                return;
            }
        } catch (RuntimeException ignored) { /* Optional source data. */ }
    }

    // The caller's worker retains the FD and surface until each lifecycle call finishes.
    private void workerCall(Callable<Void> call) throws IOException {
        FutureTask<Void> task = new FutureTask<>(call);
        if (!handler.post(task)) throw new IOException("Playback thread stopped");
        boolean interrupted = false;
        try {
            for (;;) {
                try { task.get(); return; }
                catch (InterruptedException e) { interrupted = true; }
                catch (ExecutionException e) { throw new IOException("Android playback failed", e.getCause()); }
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    private boolean active() { return state == PLAYING || state == PAUSED; }

    private void poll() {
        if (!active()) return;
        try {
            position = media.getCurrentPosition();
            handler.postDelayed(this::poll, 150);
        } catch (RuntimeException e) { state = ERROR; }
    }

    // UI requests are bounded. The frequent UI clock reads need no binder calls.
    private <T> T request(Callable<T> call, T fallback) {
        if (closed || !active()) return fallback;
        FutureTask<T> task = new FutureTask<>(() -> active() ? call.call() : fallback);
        if (!handler.post(task)) return fallback;
        try { return task.get(200, TimeUnit.MILLISECONDS); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        catch (ExecutionException | TimeoutException ignored) {}
        task.cancel(false);
        return fallback;
    }

    long time(boolean length) { return length ? duration : position; }

    void pause(boolean pause) {
        if (closed) return;
        handler.post(() -> {
            if (!active()) return;
            try {
                if (pause) media.pause();
                else media.start();
                state = pause ? PAUSED : PLAYING;
            } catch (RuntimeException e) { state = ERROR; }
        });
    }

    boolean seek(long ms) {
        return request(() -> {
            long target = Math.max(0, duration > 0 ? Math.min(duration - 1, ms) : ms);
            media.seekTo(target, MediaPlayer.SEEK_CLOSEST);
            position = target;
            return true;
        }, false);
    }

    boolean speed(float rate) {
        return request(() -> {
            // Nonzero playback params resume paused MediaPlayer instances.
            if (state == PAUSED) return false;
            media.setPlaybackParams(media.getPlaybackParams().setSpeed(rate));
            return true;
        }, false);
    }

    String[] audioTracks() {
        return request(() -> {
            audio.clear();
            ArrayList<String> labels = new ArrayList<>();
            TrackInfo[] tracks = media.getTrackInfo();
            int selected = media.getSelectedTrack(TrackInfo.MEDIA_TRACK_TYPE_AUDIO);
            for (int i = 0; i < tracks.length; ++i) {
                if (tracks[i].getTrackType() != TrackInfo.MEDIA_TRACK_TYPE_AUDIO) continue;
                audio.add(i);
                MediaFormat f = tracks[i].getFormat();
                String mime = f == null ? null : f.getString(MediaFormat.KEY_MIME);
                labels.add((selected == i ? "✓  " : "") + audio.size() + "   "
                        + tracks[i].getLanguage() + (mime == null ? "" : "   " + mime));
            }
            return labels.toArray(new String[0]);
        }, new String[0]);
    }

    void selectAudio(int index) {
        request(() -> {
            if (index >= 0 && index < audio.size()) media.selectTrack(audio.get(index));
            return true;
        }, false);
    }

    String stats() {
        String backend = "Android MediaPlayer";
        return request(() -> {
            PersistableBundle m = media.getMetrics();
            StringBuilder text = new StringBuilder(backend).append("   ")
                    .append(media.getVideoWidth()).append('×').append(media.getVideoHeight());
            if (m != null) {
                metric(text, m, "Video", MetricsConstants.MIME_TYPE_VIDEO);
                metric(text, m, "Decoder", MetricsConstants.CODEC_VIDEO);
                metric(text, m, "Audio", MetricsConstants.MIME_TYPE_AUDIO);
                metric(text, m, "Decoder", MetricsConstants.CODEC_AUDIO);
                metric(text, m, "Frames", MetricsConstants.FRAMES);
                metric(text, m, "Dropped", MetricsConstants.FRAMES_DROPPED);
                metric(text, m, "Errors", MetricsConstants.ERRORS);
            }
            return text.toString();
        }, backend);
    }

    private static void metric(StringBuilder out, PersistableBundle m, String label, String key) {
        Object value = m.get(key);
        if (value != null) out.append('\n').append(label).append("   ").append(value);
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        try {
            workerCall(() -> {
                state = ENDED;
                handler.removeCallbacksAndMessages(null);
                if (media != null) media.release();
                media = null;
                return null;
            });
        } catch (IOException ignored) {
            // No further calls are possible once the looper has stopped.
        } finally {
            thread.quit();
        }
    }
}
