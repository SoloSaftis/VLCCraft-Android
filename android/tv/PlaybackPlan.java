// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Automatic choices for one file, each with a plain reason. Pure Java for host tests.
 * A manual setting always wins, and what is unknown never blocks the ordinary path.
 */
final class PlaybackPlan {
    static final class Source {
        String mime = "";
        int profile = -1, level = -1, width, height;
        float fps;
        int megabits;
        boolean hdr, hlg, dolby;
        String name() {
            switch (mime) {
                case "video/hevc": return "HEVC";
                case "video/avc": return "H.264";
                case "video/av01": return "AV1";
                case "video/x-vnd.on2.vp9": return "VP9";
                case "video/x-vnd.on2.vp8": return "VP8";
                case "video/mpeg2": return "MPEG-2";
                case "video/mp4v-es": return "MPEG-4";
                case "video/dolby-vision": return "Dolby Vision";
                default: return mime.startsWith("video/") ? mime.substring(6) : "This video";
            }
        }
    }
    /** Saved choices. Values match PlaybackPolicy. */
    static final class Choice {
        boolean software, match = true;
        int hdr = PlaybackPolicy.AUTO, audio;
    }

    boolean software;
    int hdrMode;
    boolean directHdr;
    private int hdrStart;

    void pictureOutput(String output) {
        reasons.subList(hdrStart, reasons.size()).clear();
        reasons.add("Picture settings use " + output + ".");
    }
    /** Display mode to request, or 0 to keep the current one. */
    int mode;
    float hz;
    final List<String> reasons = new ArrayList<>();

    private static final int FIT = 0, SIZE = 1, PROFILE = 2, NONE = 3;

    /** Best hardware decoder match, from FIT to NONE. */
    static int hardware(DeviceFacts facts, Source s) {
        int best = NONE;
        for (DeviceFacts.Decoder d : facts.decoders) {
            if (!d.hardware || !d.mime.equals(s.mime)) continue;
            // Containers often omit the profile. Only a known and absent one rules a decoder out.
            boolean profile = s.profile <= 0 || d.levels.length == 0 || d.level(s.profile) >= 0 || related(s, d);
            best = Math.min(best, !profile ? PROFILE : !d.holds(s.width, s.height) ? SIZE : FIT);
        }
        return best;
    }

    /** Profiles a decoder also handles without listing them. */
    private static boolean related(Source s, DeviceFacts.Decoder d) {
        if (s.mime.equals("video/hevc")) // Main, Main10, HDR10 and HDR10+ share one bitstream.
            return s.profile == 1 && d.level(2) >= 0 || s.profile == 4 && (d.level(1) >= 0 || d.level(2) >= 0)
                || (s.profile == 0x1000 || s.profile == 0x2000) && d.level(2) >= 0;
        if (s.mime.equals("video/av01")) return (s.profile == 0x1000 || s.profile == 0x2000) && d.level(2) >= 0;
        if (s.mime.equals("video/avc")) // Constrained variants are subsets of Baseline and High.
            return s.profile == 0x10000 && (d.level(1) >= 0 || d.level(2) >= 0) || s.profile == 0x80000 && d.level(8) >= 0
                || s.profile == 1 && d.level(8) >= 0;
        return false;
    }

    static PlaybackPlan make(DeviceFacts facts, Source s, Choice choice) {
        PlaybackPlan p = new PlaybackPlan();
        p.decoder(facts, s, choice);
        p.display(facts, s, choice);
        p.hdrStart = p.reasons.size();
        p.hdr(facts, s, choice);
        return p;
    }

    private void decoder(DeviceFacts facts, Source s, Choice choice) {
        if (choice.software && !s.hdr) {
            software = true;
            reasons.add("Video is decoded in software because you chose software decoding for SDR.");
            return;
        }
        if (facts.decoders.isEmpty() || s.mime.isEmpty()) {
            reasons.add("The hardware decoder is tried first. " + (s.mime.isEmpty() ? "Android could not read this file's details." : "Android's decoder list is unavailable."));
            return;
        }
        int match = hardware(facts, s);
        String size = s.width > 0 ? " at " + s.width + "×" + s.height : "";
        if (match == FIT) {
            DeviceFacts.Decoder best = null;
            for (DeviceFacts.Decoder d : facts.decoders)
                if (d.hardware && d.mime.equals(s.mime) && d.holds(s.width, s.height)
                        && (best == null || d.rate(s.width, s.height) > best.rate(s.width, s.height))) best = d;
            reasons.add(s.name() + " is decoded in hardware" + size + ".");
            int rate = best == null ? 0 : best.rate(s.width, s.height);
            if (rate > 0 && s.fps > rate + 1)
                reasons.add(String.format(Locale.ROOT, "The decoder advertises %d frames per second at this size and the video has %.0f, so frames may drop.", rate, s.fps));
            if (best != null && best.megabits > 0 && s.megabits > best.megabits)
                reasons.add("The video averages " + s.megabits + " Mbit/s, above the decoder's advertised " + best.megabits + " Mbit/s, so frames may drop.");
            return;
        }
        String why = match == NONE ? "this device has no hardware decoder for " + s.name()
            : match == PROFILE ? "the hardware decoder does not support this " + s.name() + " profile"
            : "the hardware decoder does not support this picture size";
        // HDR keeps the VLC output that can tone map. VLC falls back to its own decoder there.
        software = !s.hdr;
        reasons.add(s.name() + " is decoded in software because " + why + "."
            + (Math.max(s.width, s.height) > 1920 ? " 4K may not play smoothly." : ""));
    }

    private void display(DeviceFacts facts, Source s, Choice choice) {
        DeviceFacts.Mode now = null, best = null;
        for (DeviceFacts.Mode m : facts.modes) if (m.current) now = m;
        if (now == null) return;
        hz = now.hz;
        if (!choice.match) {
            reasons.add("The display stays at " + rate(now.hz) + " because refresh rate matching is off.");
            return;
        }
        if (s.fps <= 0) { reasons.add("The refresh rate is matched once VLC knows the frame rate."); return; }
        if (PlaybackPolicy.cadence(s.fps, now.hz) > 0) {
            reasons.add("The display already fits " + rate(s.fps) + " video at " + rate(now.hz) + ".");
            return;
        }
        int multiple = Integer.MAX_VALUE;
        for (DeviceFacts.Mode m : facts.modes) {
            if (m.width != now.width || m.height != now.height) continue;
            int n = PlaybackPolicy.cadence(s.fps, m.hz);
            if (n > 0 && n < multiple) { multiple = n; best = m; }
        }
        if (best == null) {
            reasons.add("This display offers no exact mode for " + rate(s.fps) + " video, so motion can judder at " + rate(now.hz) + ".");
            return;
        }
        mode = best.id;
        hz = best.hz;
        reasons.add("The display switches to " + rate(best.hz) + (multiple > 1 ? ", " + multiple + " times the video's rate" : " to match the video") + ".");
    }

    private void hdr(DeviceFacts facts, Source s, Choice choice) {
        int need = s.hlg ? DeviceFacts.HLG : DeviceFacts.HDR10;
        boolean shown = DeviceFacts.has(facts.hdr, need) || need == DeviceFacts.HDR10 && DeviceFacts.has(facts.hdr, DeviceFacts.HDR10_PLUS);
        // Per-mode answers are finer: some displays accept HDR at only some rates.
        boolean modeRefuses = false;
        for (DeviceFacts.Mode m : facts.modes)
            if (m.hdr != null && m.hdr.length > 0 | shown && (mode != 0 ? m.id == mode : m.current))
                modeRefuses = shown && !DeviceFacts.has(m.hdr, need) && !(need == DeviceFacts.HDR10 && DeviceFacts.has(m.hdr, DeviceFacts.HDR10_PLUS));
        hdrMode = PlaybackPolicy.hdrMode(choice.hdr, s.hdr, facts.hdrBlack, shown && !modeRefuses);
        if (!s.hdr) return;
        String kind = s.hlg ? "HLG" : "HDR10";
        if (PlaybackPolicy.hdrSetting(choice.hdr) != PlaybackPolicy.AUTO) {
            directHdr = hdrMode != PlaybackPolicy.GL;
            reasons.add(hdrMode == PlaybackPolicy.GL ? "HDR is converted to SDR because you chose OpenGL compatibility."
                : "Direct HDR bypasses picture effects on HDR video.");
            if (hdrMode != PlaybackPolicy.GL && !shown) reasons.add("The connected display does not report " + kind + ", so colours can look wrong.");
        } else if (hdrMode == PlaybackPolicy.DIRECT) reasons.add("HDR goes straight to the display, which reports " + kind + " support.");
        else if (!shown) reasons.add("HDR is converted to SDR because the connected display does not report " + kind + ".");
        else if (modeRefuses) reasons.add("HDR is converted to SDR because the display does not accept " + kind + " at " + rate(hz) + ".");
        else reasons.add("HDR is converted to SDR because direct HDR showed a black picture on this device. Choose Direct HDR to try it.");
    }

    static String rate(float hz) {
        return Math.abs(hz - Math.round(hz)) < .005f ? Math.round(hz) + " Hz" : String.format(Locale.ROOT, "%.3f Hz", hz);
    }

    // ---- Audio ---------------------------------------------------------------------------------

    /**
     * Sink formats that Android can also deliver. A format neither offered natively nor over the
     * IEC 61937 carrier would only fail and restart as PCM, so it is decoded from the start.
     */
    static long deliverable(long advertised, long exposed, boolean known) { return known ? advertised & exposed : advertised; }

    /** Android encoding for a receiver's own codec name, or 0. */
    static int receiverCodec(String input) {
        String s = input.toUpperCase(Locale.ROOT).replace(" ", "");
        if (s.contains("PCM")) return 0;
        if (s.contains("TRUEHD")) return 14;
        if (s.contains("DTS-HD") || s.contains("DTSHD")) return 8;
        if (s.contains("DTS")) return 7;
        if (s.contains("DOLBYD+") || s.contains("DD+") || s.contains("DOLBYDIGITALPLUS")) return 6;
        if (s.contains("DOLBYD") || s.contains("DOLBYDIGITAL")) return 5;
        return 0;
    }

    /**
     * Why a source audio format reaches the sink as it does. allowed is the final mask after faults
     * and user choices. bit is the format's mask bit, or 0 for formats without passthrough.
     */
    static String audio(DeviceFacts f, String name, long bit, long allowed, int choice, String processed) {
        String decoded = name + " is decoded to " + (f.channels == 0 || choice == 2 ? (choice == 2 ? "stereo" : "PCM")
            : f.channels > 6 ? "7.1 PCM" : f.channels > 2 ? "5.1 PCM" : "stereo PCM") + " because ";
        if (bit == 0) return name + " is decoded to PCM. It has no HDMI passthrough form.";
        if (choice == 2) return decoded + "you chose stereo output.";
        if (choice == 1) return decoded + "you chose multichannel PCM.";
        if (processed != null) return decoded + processed + ".";
        if ((allowed & bit) != 0)
            return name + " is sent undecoded to " + (f.sink.isEmpty() ? "the HDMI device" : f.sink) + ", which advertises it."
                + ((f.confirmed & bit) != 0 ? " Your receiver confirmed it." : " Not yet confirmed by a receiver readout.");
        if ((f.advertised & bit) == 0)
            return decoded + (f.sink.isEmpty() ? "no HDMI device is in use." : "the connected HDMI device does not advertise " + name + ".");
        boolean none = f.exposedKnown && (f.natively & bit) == 0;
        if (none && ((f.exposed & bit) == 0 || f.hdBitstream && (name.equals("DTS-HD") || name.equals("TrueHD"))))
            return decoded + "this device has no " + name + " output.";
        if (f.dtsLock && name.startsWith("DTS") || f.hdBitstream && (name.equals("DTS-HD") || name.equals("TrueHD")))
            return decoded + "this device's firmware is known to lose the receiver's signal with " + name + ".";
        return decoded + name + " passthrough is off in HDMI auto formats.";
    }
}
