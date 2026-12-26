// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.media.MediaCodecInfo;
import android.media.MediaCodecInfo.CodecCapabilities;
import android.media.MediaCodecInfo.CodecProfileLevel;
import android.media.MediaCodecInfo.VideoCapabilities;
import android.media.MediaCodecList;
import android.os.Build;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/** Read-only platform inventory shared by TV and the standalone diagnostic. */
final class DeviceReport {
    private DeviceReport() {}

    /** Run on a worker. Codec enumeration can make synchronous binder calls. */
    static String[] rows() {
        List<String> rows = new ArrayList<>();
        rows.add(Build.MANUFACTURER + " " + Build.MODEL + "  ·  Android " +
                Build.VERSION.RELEASE + "  ·  API " + Build.VERSION.SDK_INT);
        rows.add("ABI  ·  " + String.join(", ", Build.SUPPORTED_ABIS));
        List<String> abis = Arrays.asList(Build.SUPPORTED_ABIS);
        boolean arm = abis.contains("arm64-v8a") || abis.contains("armeabi-v7a");
        rows.add("Android TV ARM APK minimum OS and ABI  ·  " +
                (arm && Build.VERSION.SDK_INT >= 26 ? "match" : "no match"));
        rows.add("Android reports decoder modes. Playback speed, HDR output and HDMI audio need separate tests.");
        rows.add("VLCCraft also has its own software decoders.");
        Set<String> video = new TreeSet<>(), audio = new TreeSet<>();
        int skipped = 0;
        try {
            for (MediaCodecInfo info : new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
                try {
                    if (info.isEncoder()) continue;
                    for (String type : info.getSupportedTypes()) {
                        boolean picture = type.startsWith("video/");
                        if (!picture && !type.startsWith("audio/")) continue;
                        StringBuilder row = new StringBuilder(type).append("  ·  ").append(info.getName());
                        try {
                            if (Build.VERSION.SDK_INT >= 29) {
                                if (info.isHardwareAccelerated()) row.append(" [hardware]");
                                else if (info.isSoftwareOnly()) row.append(" [software]");
                            }
                            if (picture) describeVideo(row, type, info.getCapabilitiesForType(type));
                        } catch (RuntimeException | LinkageError ignored) {
                            row.append("  ·  details unavailable");
                        }
                        (picture ? video : audio).add(row.toString());
                    }
                } catch (RuntimeException | LinkageError ignored) {
                    skipped++;
                }
            }
            rows.add("Platform video decoders  ·  " + video.size());
            rows.addAll(video);
            rows.add("Platform audio decoders  ·  " + audio.size());
            rows.addAll(audio);
            if (skipped > 0) rows.add("Unreadable codec entries  ·  " + skipped);
        } catch (RuntimeException | LinkageError ignored) {
            rows.add("Android decoder list unavailable");
        }
        return rows.toArray(new String[0]);
    }

    private static void describeVideo(StringBuilder row, String type, CodecCapabilities caps) {
        if ("video/hevc".equals(type) && caps.profileLevels != null) {
            for (CodecProfileLevel p : caps.profileLevels) {
                if (p.profile == CodecProfileLevel.HEVCProfileMain10 ||
                        p.profile == CodecProfileLevel.HEVCProfileMain10HDR10 ||
                        p.profile == CodecProfileLevel.HEVCProfileMain10HDR10Plus) {
                    row.append("  ·  Main10");
                    break;
                }
            }
        }
        VideoCapabilities video = caps.getVideoCapabilities();
        if (video == null) return;
        mode(row, video, 1920, 1080, 24, "1080p24");
        mode(row, video, 1920, 1080, 60, "1080p60");
        mode(row, video, 3840, 2160, 24, "4K24");
        mode(row, video, 3840, 2160, 60, "4K60");
    }

    private static void mode(StringBuilder row, VideoCapabilities video,
                             int width, int height, int fps, String label) {
        try {
            if (video.areSizeAndRateSupported(width, height, fps)) row.append("  ").append(label);
        } catch (RuntimeException ignored) {
            row.append("  ").append(label).append('?');
        }
    }
}
