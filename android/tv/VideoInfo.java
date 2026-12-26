// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;
import android.media.MediaCodecList;
import android.media.MediaDataSource;
import android.view.Display;
import java.nio.ByteBuffer;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import java.io.FileDescriptor;
import java.io.IOException;
import java.util.StringJoiner;

import static android.media.MediaCodecInfo.CodecProfileLevel.*;
import static android.media.MediaFormat.*;

/** First video stream's source metadata. This does not measure display output. */
final class VideoInfo {
    final boolean hdr, hevc, dolby, dolbyDecoder, hdr10Base;
    final String summary;
    private String size = "";
    private boolean hlg;
    /** Upright picture size, or 0 when the platform cannot read the file. */
    int width, height;
    float fps;
    String mime = "";
    int profile = -1, level = -1, megabits;
    /** Brightest mastering or content level in nits. */
    double peak = 1000;
    boolean hlg() { return hlg; }

    String badge() {
        String type = dolby ? "Dolby Vision" : summary.contains("HDR10+") ? "HDR10+" : summary.contains("HLG") ? "HLG" : summary.contains("HDR10") ? "HDR10" : hdr ? "HDR" : "";
        return (size + "  " + type).trim();
    }
    private static final VideoInfo UNKNOWN = new VideoInfo(false, false, false, false, false, "");

    private VideoInfo(boolean hdr, boolean hevc, boolean dolby, boolean dolbyDecoder,
                      boolean hdr10Base, String summary) {
        this.dolby = dolby;
        this.dolbyDecoder = dolbyDecoder;
        this.hdr10Base = hdr10Base;
        this.hdr = hdr;
        this.hevc = hevc;
        this.summary = summary;
    }

    /** Advertised support on the activity's display, independent of the current output mode. */
    static String capabilities(Activity a) {
        try {
            Display display = a.getWindow().getDecorView().getDisplay();
            if (display != null && display.isValid()) {
                int[] types = display.getHdrCapabilities().getSupportedHdrTypes();
                return "HDR10" + supported(types, Display.HdrCapabilities.HDR_TYPE_HDR10)
                    + "  ·  HDR10+" + supported(types, Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS)
                    + "  ·  Dolby Vision" + supported(types, Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION)
                    + "  ·  HLG" + supported(types, Display.HdrCapabilities.HDR_TYPE_HLG);
            }
        } catch (RuntimeException ignored) {
            // The display can disconnect while its capabilities are being queried.
        }
        return "HDR capabilities unavailable";
    }

    static int[] hdrTypes(Activity a) {
        try {
            Display d = a.getWindow().getDecorView().getDisplay();
            if (d != null && d.isValid()) {
                int[] types = d.getHdrCapabilities().getSupportedHdrTypes();
                if (types != null) return types;
            }
        } catch (RuntimeException ignored) {}
        return new int[0];
    }

    boolean supportsHdr(int[] types) {
        for (int type : types)
            if (hlg ? type == Display.HdrCapabilities.HDR_TYPE_HLG :
                type == Display.HdrCapabilities.HDR_TYPE_HDR10 ||
                type == Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS) return true;
        return false;
    }

    static boolean dolbyDisplay(Activity a) {
        try {
            Display display = a.getWindow().getDecorView().getDisplay();
            if (display == null || !display.isValid()) return false;
            for (int type : display.getHdrCapabilities().getSupportedHdrTypes())
                if (type == Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION) return true;
        } catch (RuntimeException ignored) {}
        return false;
    }

    private static String supported(int[] types, int type) {
        for (int t : types) if (t == type) return " ✓";
        return " —";
    }

    /** Worker only. The caller retains ownership of fd and its current position. */
    static VideoInfo inspect(FileDescriptor fd) {
        if (fd == null) return UNKNOWN;
        try {
            StructStat stat = Os.fstat(fd);
            if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_size <= 0) return UNKNOWN;
            Os.lseek(fd, 0, OsConstants.SEEK_CUR); // Reject nonseekable providers.
            MediaExtractor extractor = new MediaExtractor();
            try {
                // Even dup() shares its offset with the original. Use positioned reads only.
                extractor.setDataSource(new MediaDataSource() {
                    @Override public long getSize() { return stat.st_size; }
                    @Override public void close() {}
                    @Override public int readAt(long pos, byte[] bytes, int offset, int size)
                            throws IOException {
                        if (size == 0) return 0;
                        if (pos < 0 || pos >= stat.st_size) return -1;
                        try {
                            int n = Os.pread(fd, bytes, offset, size, pos);
                            return n == 0 ? -1 : n;
                        } catch (ErrnoException e) {
                            throw new IOException(e);
                        }
                    }
                });
                int count = extractor.getTrackCount();
                for (int i = 0; i < count; i++) {
                    MediaFormat format = extractor.getTrackFormat(i);
                    String mime = format.getString(KEY_MIME);
                    if (mime != null && mime.startsWith("video/")) {
                        boolean plus = MIMETYPE_VIDEO_HEVC.equals(mime) && firstSamplePlus(extractor, i);
                        VideoInfo info = describe(format,mime,plus);
                        int width = integer(format,KEY_WIDTH), height = integer(format,KEY_HEIGHT);
                        if (width > 0 && height > 0) info.size = width + "×" + height;
                        info.details(format,width,height);
                        info.mime = mime;
                        if (info.fps <= 0) info.fps = MkvRate.read((at,into,length) -> {
                            try { return Os.pread(fd,into,0,length,at); }
                            catch (ErrnoException e) { throw new IOException(e); }
                        });
                        long us = length(format);
                        if (us > 1000000) info.megabits = (int)(stat.st_size * 8 / us);
                        return info;
                    }
                }
            } finally {
                extractor.release();
            }
        } catch (ErrnoException | IOException | RuntimeException ignored) {
            // VLC can still play sources the platform extractor cannot inspect.
        }
        return UNKNOWN;
    }

    private static long length(MediaFormat f) {
        try { return f.containsKey(KEY_DURATION) ? f.getLong(KEY_DURATION) : 0; } catch (RuntimeException unknown) { return 0; }
    }

    PlaybackPlan.Source source() {
        PlaybackPlan.Source s = new PlaybackPlan.Source();
        s.mime = mime; s.profile = profile; s.level = level; s.width = width; s.height = height;
        s.fps = fps; s.megabits = megabits; s.hdr = hdr; s.hlg = hlg; s.dolby = dolby;
        // A Dolby Vision file on the ordinary path plays its HEVC base layer.
        if (dolby && hdr10Base) { s.mime = MIMETYPE_VIDEO_HEVC; s.profile = HEVCProfileMain10; }
        return s;
    }

    private void details(MediaFormat f, int w, int h) {
        profile = integer(f,KEY_PROFILE);
        level = integer(f,KEY_LEVEL);
        int left = integer(f,"crop-left"), right = integer(f,"crop-right"), top = integer(f,"crop-top"), bottom = integer(f,"crop-bottom");
        if (left >= 0 && right > left) w = right - left + 1;
        if (top >= 0 && bottom > top) h = bottom - top + 1;
        int turn = integer(f,KEY_ROTATION);
        boolean swap = turn == 90 || turn == 270;
        width = Math.max(0,swap ? h : w);
        height = Math.max(0,swap ? w : h);
        // Extractors store the rate as either type.
        int whole = integer(f,KEY_FRAME_RATE);
        try { fps = whole > 0 ? whole : f.containsKey(KEY_FRAME_RATE) ? f.getFloat(KEY_FRAME_RATE) : 0; }
        catch (RuntimeException unknown) { fps = 0; }
        // CTA-861.3 static metadata. Little-endian: mastering peak at 17, MaxCLL at 21.
        ByteBuffer s = data(f,KEY_HDR_STATIC_INFO);
        if (s != null && s.remaining() >= 25) {
            s = s.order(java.nio.ByteOrder.LITTLE_ENDIAN);
            int mastering = s.getShort(17) & 0xffff, content = s.getShort(21) & 0xffff;
            int nits = content > 0 && mastering > 0 ? Math.min(content,mastering) : Math.max(content,mastering);
            if (nits >= 100 && nits <= 10000) peak = nits;
        }
    }

    private static boolean firstSamplePlus(MediaExtractor extractor, int track) {
        // Inspect one selected video access unit only. Oversized units stay unclassified.
        final int limit = 1024 * 1024;
        try {
            extractor.selectTrack(track);
            if (extractor.getSampleTrackIndex() != track ||
                (extractor.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_ENCRYPTED) != 0) return false;
            if (android.os.Build.VERSION.SDK_INT >= 28 && extractor.getSampleSize() > limit) return false;
            ByteBuffer sample = ByteBuffer.allocate(limit);
            int length = extractor.readSampleData(sample, 0);
            return length > 0 && length <= limit && hasPlus(sample.array(), length);
        } catch (RuntimeException ignored) { return false; }
    }

    // HEVC prefix/suffix SEI, registered ITU-T T.35 user data, HDR10+ application 4.
    private static boolean plusSei(byte[] b, int p, int end) {
        if (end - p < 11 || (b[p] != 0x4e && b[p] != 0x50) || (b[p+1] & 7) == 0
                || b[p+2] != 4) return false;
        int size = 0;
        p += 3;
        while (p < end && b[p] == -1) { size += 255; p++; }
        if (p >= end) return false;
        size += b[p++] & 255;
        return size >= 7 && size <= end - p && b[p] == (byte)0xb5 && b[p+1] == 0
            && b[p+2] == 0x3c && b[p+3] == 0 && b[p+4] == 1 && b[p+5] == 4;
    }

    private static boolean hasPlus(byte[] b, int length) {
        // Android normally converts HEVC to Annex B. Some extractors retain NAL lengths.
        int pos = 0;
        while (pos <= length - 4) {
            int n = (b[pos] & 255) << 24 | (b[pos+1] & 255) << 16
                    | (b[pos+2] & 255) << 8 | (b[pos+3] & 255);
            pos += 4;
            if (n < 2 || n > length - pos) break;
            if (plusSei(b, pos, pos + n)) return true;
            pos += n;
        }
        for (int i = 0; i < length - 3; i++)
            if (b[i] == 0 && b[i+1] == 0 && b[i+2] == 1 && plusSei(b, i + 3, length)) return true;
        return false;
    }

    private static int integer(MediaFormat format, String key) {
        try {
            return format.containsKey(key) ? format.getInteger(key) : -1;
        } catch (ClassCastException | NullPointerException ignored) { return -1; }
    }

    private static ByteBuffer data(MediaFormat format, String key) {
        try {
            ByteBuffer bytes = format.containsKey(key) ? format.getByteBuffer(key) : null;
            return bytes == null || !bytes.hasRemaining() ? null : bytes.slice();
        } catch (ClassCastException ignored) { return null; }
    }

    // Stagefright exposes the 24-byte Dolby Vision configuration record as csd-2.
    private static ByteBuffer dolbyRecord(MediaFormat format) {
        ByteBuffer b = data(format, "csd-2");
        if (b == null || b.remaining() != 24) return null;
        return (b.get(0) == 1 && b.get(1) == 0) || (b.get(0) == 2 && b.get(1) == 1) ? b : null;
    }

    private static boolean decoder(MediaFormat format, int profile) {
        if (profile != 5 && profile != 8) return false;
        int level = integer(format, KEY_LEVEL);
        if (level <= 0 || Integer.bitCount(level) != 1) return false;
        try {
            if (!format.containsKey(KEY_PROFILE)) format.setInteger(KEY_PROFILE, 1 << profile);
            MediaCodecList codecs = new MediaCodecList(MediaCodecList.REGULAR_CODECS);
            String match = codecs.findDecoderForFormat(format);
            if (match == null) return false;
            for (android.media.MediaCodecInfo info : codecs.getCodecInfos()) {
                if (!match.equals(info.getName()) || info.isEncoder()) continue;
                for (android.media.MediaCodecInfo.CodecProfileLevel pair :
                        info.getCapabilitiesForType(MIMETYPE_VIDEO_DOLBY_VISION).profileLevels)
                    if (pair.profile == (1 << profile) && pair.level >= level) return true;
            }
            return false;
        } catch (RuntimeException ignored) { return false; }
    }

    private static VideoInfo describe(MediaFormat f, String mime, boolean samplePlus) {
        boolean hevc = MIMETYPE_VIDEO_HEVC.equals(mime);
        boolean dolby = MIMETYPE_VIDEO_DOLBY_VISION.equals(mime);
        boolean av1 = MIMETYPE_VIDEO_AV1.equals(mime);
        boolean vp9 = MIMETYPE_VIDEO_VP9.equals(mime);
        int profile = integer(f, KEY_PROFILE);
        int transfer = integer(f, KEY_COLOR_TRANSFER);
        int standard = integer(f, KEY_COLOR_STANDARD);
        boolean plusMetadata = samplePlus || data(f, KEY_HDR10_PLUS_INFO) != null;
        boolean plus = plusMetadata || (hevc && profile == HEVCProfileMain10HDR10Plus)
            || (av1 && profile == AV1ProfileMain10HDR10Plus)
            || (vp9 && (profile == VP9Profile2HDR10Plus || profile == VP9Profile3HDR10Plus));
        boolean pq = transfer == COLOR_TRANSFER_ST2084;
        boolean hlg = transfer == COLOR_TRANSFER_HLG;
        boolean hdr10 = (hevc && profile == HEVCProfileMain10HDR10)
            || (av1 && profile == AV1ProfileMain10HDR10)
            || (pq && standard == COLOR_STANDARD_BT2020 && f.containsKey(KEY_HDR_STATIC_INFO));

        StringJoiner parts = new StringJoiner("  ·  ");
        boolean dolbyDecoder = false, hdr10Base = false;
        if (dolby) {
            ByteBuffer record = dolbyRecord(f);
            int recordProfile = record == null ? -1 : (record.get(2) & 0xff) >> 1;
            // Android DolbyVisionProfile constants are single-bit masks indexed by profile.
            int p = profile > 0 && Integer.bitCount(profile) == 1
                ? Integer.numberOfTrailingZeros(profile) : recordProfile;
            int compatibility = integer(f, "bl_compatibility_id");
            int recordCompatibility = record == null ? -1 : (record.get(4) & 0xff) >> 4;
            if (compatibility < 0) compatibility = recordCompatibility;
            boolean consistent = record == null || (recordProfile == p && recordCompatibility == compatibility);
            dolbyDecoder = consistent && p <= 10 && decoder(f, p);
            // Profile 8 alone is ambiguous. Only explicit 8.1 with a PQ base qualifies.
            hdr10Base = consistent && p == 8 && compatibility == 1 && pq && standard == COLOR_STANDARD_BT2020
                && integer(f, "rpuAssoc") != 1 && (record == null || (record.get(3) & 1) != 0);
            String suffix = p == 8 && compatibility > 0 && consistent ? "." + compatibility : "";
            parts.add(p < 0 ? "Dolby Vision" : "Dolby Vision P" + p + suffix);
            if (hdr10Base) parts.add("HDR10 base");
        }
        else if (hevc) parts.add(profile == HEVCProfileMain10 ? "HEVC Main 10" : "HEVC");
        else if (av1) parts.add("AV1");
        else if (vp9) parts.add("VP9");
        else if (MIMETYPE_VIDEO_AVC.equals(mime)) parts.add("AVC");

        if (plusMetadata) parts.add("HDR10+ metadata");
        if (hlg) parts.add("HLG");
        else if (plus && !plusMetadata) parts.add(pq ? "HDR10+ PQ" : "HDR10+ profile");
        else if (hdr10 && !dolby && !plusMetadata) parts.add("HDR10 PQ");
        else if (pq) parts.add("PQ");
        else if (transfer == COLOR_TRANSFER_SDR_VIDEO && !dolby) parts.add("SDR");

        switch (standard) {
            case COLOR_STANDARD_BT2020: parts.add("BT.2020"); break;
            case COLOR_STANDARD_BT709: parts.add("BT.709"); break;
            case COLOR_STANDARD_BT601_NTSC:
            case COLOR_STANDARD_BT601_PAL: parts.add("BT.601"); break;
        }
        int range = integer(f, KEY_COLOR_RANGE);
        if (range == COLOR_RANGE_FULL) parts.add("Full range");
        if (range == COLOR_RANGE_LIMITED) parts.add("Limited range");
        VideoInfo info = new VideoInfo(dolby || plus || hdr10 || pq || hlg, hevc, dolby,
                             dolbyDecoder, hdr10Base, parts.toString());
        info.hlg = hlg;
        return info;
    }
}
