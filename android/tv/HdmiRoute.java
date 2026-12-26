// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.media.*;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.os.Build;
import java.util.*;
import static android.media.AudioFormat.*;

/** Android output policy. An advertised format is not proof of AVR lock. */
final class HdmiRoute {
    static final int[] CODES = {ENCODING_AC3,ENCODING_E_AC3,ENCODING_DTS,ENCODING_DTS_HD,ENCODING_DOLBY_TRUEHD};
    static final String[] LABELS = {"DD","DD+","DTS","DTS-HD","TrueHD"};

    static boolean streamer() {
        return Faults.streamer(Build.DEVICE,Build.MODEL);
    }

    /** Formats that the sink advertises, Android can deliver and no known fault rules out. */
    private static long advertised(AudioManager manager) {
        long exposed = exposed();
        long result = PlaybackPlan.deliverable(sink(manager),exposed,exposed >= 0);
        if (Faults.HD_BITSTREAM.on(Build.DEVICE,Build.MODEL))
            result &= ~((1L << ENCODING_DTS_HD) | (1L << ENCODING_DOLBY_TRUEHD));
        return result;
    }

    /**
     * Formats Android offers for the active route, natively or inside IEC 61937, or -1 when it
     * cannot say. Android 10 to 12 can answer for a different route, so those stay unknown.
     * This only asks. It never opens a track.
     */
    static long exposed() { return exposed(true); }
    static long exposed(boolean carrier) {
        if (Build.VERSION.SDK_INT < 33) return -1;
        try {
            AudioAttributes movie = new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build();
            long result = 0;
            for (int code : CODES) {
                boolean large = code == ENCODING_DTS_HD || code == ENCODING_DOLBY_TRUEHD;
                if (direct(movie,code,48000,CHANNEL_OUT_7POINT1_SURROUND) || direct(movie,code,48000,CHANNEL_OUT_5POINT1)
                        || direct(movie,code,48000,CHANNEL_OUT_STEREO) || carrier && (large
                        ? direct(movie,ENCODING_IEC61937,192000,CHANNEL_OUT_7POINT1_SURROUND)
                        : direct(movie,ENCODING_IEC61937,48000,CHANNEL_OUT_STEREO))) result |= 1L << code;
            }
            return result;
        } catch (RuntimeException | LinkageError unavailable) { return -1; }
    }

    private static boolean direct(AudioAttributes movie, int code, int rate, int mask) {
        try {
            return (AudioManager.getDirectPlaybackSupport(new AudioFormat.Builder().setEncoding(code)
                .setSampleRate(rate).setChannelMask(mask).build(),movie) & AudioManager.DIRECT_PLAYBACK_BITSTREAM_SUPPORTED) != 0;
        } catch (IllegalArgumentException rejected) { return false; } // Some firmware rejects single masks.
    }

    /** What the active HDMI sink advertises, before any fault or preference. */
    static long sink(AudioManager manager) {
        if (manager == null) return 0;
        try {
            List<AudioDeviceInfo> devices;
            boolean activeRoute = Build.VERSION.SDK_INT >= 33;
            if (activeRoute) {
                AudioAttributes movie = new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build();
                devices = manager.getAudioDevicesForAttributes(movie);
                // An empty active route during hotplug does not make other
                // connected outputs safe targets for encoded audio.
            } else {
                // Older Android exposes only an inventory, not the active route.
                // Treat competing outputs (including USB/BT) as ambiguous.
                AudioDeviceInfo[] outputs = manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS);
                if (outputs == null) return 0;
                devices = Arrays.asList(outputs);
            }
            if (devices == null || devices.isEmpty()) return 0;
            long result = -1;
            for (AudioDeviceInfo device : devices) {
                if (device == null || !device.isSink()) return 0;
                int type = device.getType();
                // Many older TVs always list the built-in speaker, even with
                // an active HDMI sink. Ignore it only in the legacy inventory.
                if (!activeRoute && (type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER ||
                        type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE)) continue;
                if (type != AudioDeviceInfo.TYPE_HDMI && type != AudioDeviceInfo.TYPE_HDMI_ARC &&
                        type != AudioDeviceInfo.TYPE_HDMI_EARC) return 0;
                int[] encodings = device.getEncodings();
                if (encodings == null) return 0;
                long mask = 0;
                for (int code : encodings)
                    for (int accepted : CODES) if (accepted == code) mask |= 1L << code;
                result &= mask;
                if (result == 0) return 0;
            }
            if (result < 0) return 0; // Only built-in speakers in the inventory.
            return result;
        } catch (RuntimeException | LinkageError unavailable) {
            // Vendor route and encoding APIs can fail during a device change.
            return 0;
        }
    }

    static long allowed(AudioManager manager, SharedPreferences prefs) {
        return applyPreferences(advertised(manager), prefs);
    }

    private static long applyPreferences(long mask, SharedPreferences prefs) {
        if (mask == 0) return 0;
        for (int code : CODES) {
            boolean defaultOn = !Faults.DTS_LOCK.on(Build.DEVICE,Build.MODEL) || (code != ENCODING_DTS && code != ENCODING_DTS_HD);
            if (!prefs.getBoolean("hdmi.codec." + code,defaultOn)) mask &= ~(1L << code);
        }
        return mask;
    }

    static AlertDialog settings(Activity a, SharedPreferences prefs, int row) {
        AudioManager manager;
        try { manager = a.getSystemService(AudioManager.class); }
        catch (RuntimeException | LinkageError unavailable) { manager = null; }
        long supported = advertised(manager), enabled = applyPreferences(supported,prefs);
        String[] names = {"Dolby Digital","Dolby Digital Plus","DTS","DTS-HD","Dolby TrueHD"};
        String[] choices = new String[names.length+1];
        for (int i=0;i<names.length;i++) {
            long bit = 1L << CODES[i];
            choices[i] = names[i] + "   ·   " + ((supported & bit) == 0 ? "Unavailable" :
                    (enabled & bit) == 0 ? "Decode to PCM" : "Allow passthrough");
        }
        choices[names.length] = "Restore device defaults";
        return Panel.showAt(a,"HDMI auto formats",choices,row,i -> {
            SharedPreferences.Editor change = prefs.edit();
            if (i == names.length) {
                for (int code : CODES) change.remove("hdmi.codec." + code);
            } else if ((supported & (1L << CODES[i])) == 0) {
                android.widget.Toast.makeText(a,"Unavailable on this device or route",android.widget.Toast.LENGTH_SHORT).show();
            } else change.putBoolean("hdmi.codec." + CODES[i],(enabled & (1L << CODES[i])) == 0);
            change.apply();
            settings(a,prefs,i);
        });
    }

    static String describe(long mask) {
        if (mask <= 0) return mask == 0 ? "PCM" : "Stereo";
        StringJoiner list = new StringJoiner(" / ");
        for (int i=0; i<CODES.length; i++) if ((mask & (1L << CODES[i])) != 0) list.add(LABELS[i]);
        return list.toString();
    }

    static String device(long mask) {
        return mask > 0 ? "encoded:" + mask : mask == 0 ? "pcm" : "stereo";
    }
}
