// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.Build;
import java.util.ArrayList;
import java.util.List;
import static android.media.AudioFormat.*;

/** Read-only Android policy snapshot. No track creation, playback or route changes. */
public final class AudioCapabilities {
    private static final int[] MASKS = {
        CHANNEL_OUT_7POINT1_SURROUND, CHANNEL_OUT_5POINT1, CHANNEL_OUT_STEREO
    };
    private static final int[] CODECS = {
        ENCODING_AC3, ENCODING_E_AC3, ENCODING_E_AC3_JOC, ENCODING_DTS,
        ENCODING_DTS_HD, ENCODING_DOLBY_TRUEHD, ENCODING_IEC61937
    };
    private static final String[] LABELS = {"DD","DD+","JOC","DTS","DTS-HD","TrueHD","IEC"};
    private final String summary;
    private final String[] rows;

    /** Both queries are static, so this also works with a null manager in app_process.
     * Run off the UI thread and refresh when the active route changes. */
    public static AudioCapabilities probe(AudioManager manager) {
        return new AudioCapabilities();
    }

    private AudioCapabilities() {
        if (Build.VERSION.SDK_INT < 29) {
            summary = "\nDirect   Query unavailable before Android 10";
            rows = new String[]{"Direct playback query requires Android 10 or newer"};
            return;
        }
        AudioAttributes movie = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build();
        List<String> details = new ArrayList<>();
        boolean flags = Build.VERSION.SDK_INT >= 33;
        details.add("Masks in order   7.1 / 5.1 / stereo");
        details.add(flags ? "B bitstream   O offload only   - no   ? unknown"
                          : "D direct   - no   ? unknown");
        StringBuilder text = new StringBuilder("\nDirect   8/6/2 ch   ");
        for (int i = 0; i < CODECS.length; i++) {
            int codec = CODECS[i];
            String low = measure(movie,codec,48000);
            String high = null;
            if (codec == ENCODING_DTS_HD || codec == ENCODING_DOLBY_TRUEHD ||
                    codec == ENCODING_IEC61937) {
                high = measure(movie,codec,192000);
            }
            details.add(LABELS[i] + "   48 kHz " + low +
                    (high == null ? "" : "    192 kHz " + high));
            if (i == 4) text.append("\n         ");
            if (codec == ENCODING_IEC61937) {
                text.append("IEC48 ").append(low).append("  IEC192 ").append(high);
            } else {
                text.append(LABELS[i]).append(' ').append(low).append("  ");
            }
        }
        details.add("Android reports support only. Check the receiver input for the actual signal.");
        summary = text.toString();
        rows = details.toArray(new String[0]);
    }

    private static String measure(AudioAttributes movie, int codec, int rate) {
        StringBuilder result = new StringBuilder(3);
        for (int mask : MASKS) {
            try {
                AudioFormat format = new AudioFormat.Builder().setEncoding(codec)
                        .setSampleRate(rate).setChannelMask(mask).build();
                result.append(support(format,movie));
            } catch (RuntimeException | LinkageError unavailable) {
                // Some vendor implementations reject an individual mask or rate.
                result.append('?');
            }
        }
        return result.toString();
    }

    @SuppressWarnings("deprecation")
    private static char support(AudioFormat format, AudioAttributes movie) {
        if (Build.VERSION.SDK_INT >= 33) {
            int bits = AudioManager.getDirectPlaybackSupport(format,movie);
            if ((bits & AudioManager.DIRECT_PLAYBACK_BITSTREAM_SUPPORTED) != 0) return 'B';
            if ((bits & AudioManager.DIRECT_PLAYBACK_OFFLOAD_SUPPORTED) != 0) return 'O';
            return bits == AudioManager.DIRECT_PLAYBACK_NOT_SUPPORTED ? '-' : '?';
        }
        if (Build.VERSION.SDK_INT >= 29)
            return AudioTrack.isDirectPlaybackSupported(format,movie) ? 'D' : '-';
        return '?';
    }

    /** Statistics use the 48 kHz codec rows and both IEC carrier rates. */
    public String lines() { return summary; }

    public String[] details() { return rows.clone(); }

}
