// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;

/** One short PCM channel check per explicit button press. No volume overrides. */
final class StereoTest {
    private static final int RATE = 48000, DURATION_MS = 600;
    private static final String[] CHANNEL = {"Left", "Right"};
    private static final AudioAttributes ATTRIBUTES = new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build();

    private final Activity activity;
    private final AlertDialog dialog;
    private final AudioManager audio;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final TextView status;
    private final TextView[] buttons = new TextView[2];
    private AudioFocusRequest focus;
    private AudioTrack track;
    private int generation;
    private int active = -1;

    static AlertDialog show(Activity a) {
        return new StereoTest(a).dialog;
    }

    private int dp(int n) {
        return Math.round(n * activity.getResources().getDisplayMetrics().density);
    }

    private TextView text(String value, int size, int color) {
        TextView v = new TextView(activity);
        v.setText(value);
        v.setTextSize(size);
        v.setTextColor(color);
        v.setGravity(Gravity.CENTER);
        return v;
    }

    private StereoTest(Activity a) {
        activity = a;
        audio = a.getSystemService(AudioManager.class);
        LinearLayout body = new LinearLayout(a);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(24),dp(10),dp(24),dp(10));
        body.addView(text("Start with the volume low. Select a channel and press OK for a short tone.",
                16,Theme.p.text),-1,-2);
        LinearLayout row = new LinearLayout(a);
        row.setPadding(0,dp(16),0,dp(14));
        for (int channel = 0; channel < 2; channel++) {
            final int index = channel;
            TextView button = buttons[index] = text(CHANNEL[index],20,Theme.p.text);
            button.setTypeface(Typeface.DEFAULT_BOLD);
            button.setContentDescription("Test " + CHANNEL[index] + " speaker");
            button.setFocusable(true);
            button.setOnClickListener(v -> start(index));
            button.setOnFocusChangeListener((v,focused) -> paint(index));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0,dp(78),1);
            if (index == 1) params.leftMargin = dp(12);
            row.addView(button,params);
            paint(index);
        }
        body.addView(row,-1,-2);
        status = text("Stereo PCM   ·   500 Hz   ·   0.6 seconds",15,Theme.p.accent);
        status.setAccessibilityLiveRegion(TextView.ACCESSIBILITY_LIVE_REGION_POLITE);
        body.addView(status,-1,-2);
        dialog = new AlertDialog.Builder(a).setTitle("Stereo test")
                .setView(body).setNegativeButton("Close",null).create();
        dialog.setOnDismissListener(d -> stop("Stopped"));
        body.getViewTreeObserver().addOnWindowFocusChangeListener(focused -> {
            if (!focused && active >= 0) stop("Stopped");
        });
        dialog.show();
        buttons[0].requestFocus();
    }

    private void paint(int index) {
        TextView button = buttons[index];
        GradientDrawable shape = new GradientDrawable();
        shape.setCornerRadius(dp(12));
        shape.setColor(active == index ? Theme.p.accent : button.hasFocus() ? Theme.p.selected : Theme.p.field);
        if (button.hasFocus()) shape.setStroke(dp(2),active == index ? Theme.p.onAccent : Theme.p.accent);
        button.setTextColor(active == index ? Theme.p.onAccent : Theme.p.text);
        button.setBackground(shape);
    }

    // Match the desktop test frequency and duration at a lower peak, about -30 dBFS.
    private static short[] signal(int channel) {
        int frames = RATE * DURATION_MS / 1000;
        short[] pcm = new short[frames * 2];
        for (int i = 0; i < frames; i++) {
            double gain = Math.min(1.0, Math.min(i,frames-1-i) / (RATE * .015));
            pcm[2*i + channel] = (short)Math.round(1024 * gain * Math.sin(2*Math.PI*500*i/RATE));
        }
        return pcm;
    }

    private static AudioTrack prepare(int channel) {
        AudioTrack result = null;
        try {
            short[] pcm = signal(channel);
            AudioFormat format = new AudioFormat.Builder().setSampleRate(RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build();
            result = new AudioTrack.Builder().setAudioAttributes(ATTRIBUTES)
                    .setAudioFormat(format).setTransferMode(AudioTrack.MODE_STATIC)
                    .setBufferSizeInBytes(pcm.length*2).build();
            if (result.write(pcm,0,pcm.length) == pcm.length) return result;
        } catch (RuntimeException ignored) {
            // A missing route or unsupported format cannot produce a channel check.
        }
        if (result != null) result.release();
        return null;
    }

    private void start(int channel) {
        if (active >= 0 || !dialog.isShowing()) return;
        int id = ++generation;
        active = channel;
        paint(channel);
        status.setText("Preparing " + CHANNEL[channel] + "…");
        new Thread(() -> {
            AudioTrack prepared = prepare(channel);
            main.post(() -> {
                if (id != generation || !dialog.isShowing() || !buttons[channel].hasWindowFocus()
                        || activity.isFinishing() || activity.isDestroyed()) {
                    if (prepared != null) prepared.release();
                    if (id == generation) stop("Stopped");
                    return;
                }
                track = prepared;
                if (track == null || audio == null) {
                    stop("Stereo output unavailable");
                    return;
                }
                try {
                    focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                            .setAudioAttributes(ATTRIBUTES)
                            .setOnAudioFocusChangeListener(change -> {
                                if (change < 0 && generation == id) stop("Interrupted");
                            },main).build();
                    if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                        stop("Audio output is in use");
                        return;
                    }
                    track.play();
                    status.setText(CHANNEL[channel] + " channel");
                    main.postDelayed(() -> {
                        if (generation == id) stop("Ready");
                    },DURATION_MS + 150);
                } catch (RuntimeException e) {
                    stop("Could not play the test tone");
                }
            });
        }, "VLCCraft stereo test").start();
    }

    private void stop(String message) {
        generation++;
        // Keep the pending preparation callback so it can release its own track.
        if (track != null) {
            try { track.pause(); } catch (IllegalStateException ignored) {}
            track.release();
            track = null;
        }
        if (focus != null) {
            audio.abandonAudioFocusRequest(focus);
            focus = null;
        }
        active = -1;
        paint(0);
        paint(1);
        status.setText(message);
    }
}
