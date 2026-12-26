// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.*;
import android.content.pm.FeatureInfo;
import android.content.pm.PackageManager;
import android.hardware.display.DisplayManager;
import android.hardware.usb.*;
import android.media.*;
import android.media.MediaCodecInfo.*;
import android.os.*;
import android.view.Display;
import java.util.*;
import java.util.concurrent.*;

/**
 * Run-time detection. Only queries: it opens no audio track, decoder or display mode. Codec answers
 * are cached per firmware build. The display and audio route are read again whenever they change.
 */
final class DeviceProbe {
    private static final String STORE = "device";
    private static final int FORMAT = 2;
    private final Activity activity;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread t = new Thread(() -> { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); task.run(); }, "DeviceProbe");
        t.setDaemon(true);
        return t;
    });
    private final Runnable changed;
    private volatile DeviceFacts facts;
    private volatile int plugEncodingChannels;
    private ScheduledFuture<?> queued;
    private Object thermal;
    private boolean started;

    /** changed runs on the main thread after a refresh caused by a device event. */
    DeviceProbe(Activity activity, Runnable changed) { this.activity = activity; this.changed = changed; }

    private final DisplayManager.DisplayListener displays = new DisplayManager.DisplayListener() {
        @Override public void onDisplayAdded(int id) { refresh(); }
        @Override public void onDisplayRemoved(int id) { refresh(); }
        @Override public void onDisplayChanged(int id) { refresh(); }
    };
    private final AudioDeviceCallback routes = new AudioDeviceCallback() {
        @Override public void onAudioDevicesAdded(AudioDeviceInfo[] d) { refresh(); }
        @Override public void onAudioDevicesRemoved(AudioDeviceInfo[] d) { refresh(); }
    };
    private final BroadcastReceiver events = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (AudioManager.ACTION_HDMI_AUDIO_PLUG.equals(i.getAction()))
                plugEncodingChannels = i.getIntExtra(AudioManager.EXTRA_AUDIO_PLUG_STATE, 0) == 1 ? i.getIntExtra(AudioManager.EXTRA_MAX_CHANNEL_COUNT, 0) : 0;
            refresh();
        }
    };

    void start() {
        if (started) return;
        started = true;
        activity.getSystemService(DisplayManager.class).registerDisplayListener(displays, main);
        activity.getSystemService(AudioManager.class).registerAudioDeviceCallback(routes, main);
        IntentFilter f = new IntentFilter(AudioManager.ACTION_HDMI_AUDIO_PLUG);
        f.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
        f.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        // All three are protected system broadcasts.
        activity.registerReceiver(events, f);
    }

    void stop() {
        if (started) {
            activity.getSystemService(DisplayManager.class).unregisterDisplayListener(displays);
            activity.getSystemService(AudioManager.class).unregisterAudioDeviceCallback(routes);
            activity.unregisterReceiver(events);
        }
        started = false;
        worker.shutdownNow();
    }

    /** Events arrive in bursts during an HDMI handshake. The delay also keeps startup clear. */
    private void refresh() {
        if (worker.isShutdown()) return;
        if (queued != null) queued.cancel(false);
        boolean first = facts == null;
        queued = worker.schedule(() -> {
            try { facts = read(); } catch (RuntimeException | LinkageError e) { return; }
            if (!first) main.post(() -> { if (!activity.isDestroyed()) changed.run(); });
        }, first ? 2000 : 700, TimeUnit.MILLISECONDS);
    }

    /** Off the main thread. Reads now when nothing is known yet. */
    DeviceFacts facts() {
        DeviceFacts f = facts;
        if (f == null) try { facts = f = read(); } catch (RuntimeException | LinkageError e) { f = new DeviceFacts(); }
        return f;
    }
    /** Main thread. May be null shortly after startup. */
    DeviceFacts known() { return facts; }

    private SharedPreferences store() { return activity.getSharedPreferences(STORE, Context.MODE_PRIVATE); }
    private static String build() { return FORMAT + ":" + Build.FINGERPRINT; }

    private DeviceFacts read() {
        DeviceFacts f = new DeviceFacts();
        SharedPreferences s = store();
        List<DeviceFacts.Decoder> cached = build().equals(s.getString("build", null)) ? DeviceFacts.read(s.getString("decoders", null)) : null;
        if (cached == null) {
            cached = decoders();
            // An OS update can also fix or break a route, so confirmations expire with the build.
            if (!cached.isEmpty()) s.edit().clear().putString("build", build()).putString("decoders", DeviceFacts.write(cached)).apply();
        }
        f.decoders = cached;
        display(f);
        audio(f);
        f.hdrBlack = Faults.HDR_BLACK.on(Build.DEVICE, Build.MODEL);
        f.dtsLock = Faults.DTS_LOCK.on(Build.DEVICE, Build.MODEL);
        f.hdBitstream = Faults.HD_BITSTREAM.on(Build.DEVICE, Build.MODEL);
        return f;
    }

    // ---- Decoders ------------------------------------------------------------------------------

    static List<DeviceFacts.Decoder> decoders() {
        List<DeviceFacts.Decoder> list = new ArrayList<>();
        for (MediaCodecInfo info : new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
            if (info.isEncoder() || Build.VERSION.SDK_INT >= 29 && info.isAlias()) continue;
            for (String type : info.getSupportedTypes()) {
                if (!type.startsWith("video/")) continue;
                try { list.add(decoder(info, type)); } catch (RuntimeException | LinkageError unreadable) { /* Skip a broken vendor entry. */ }
            }
        }
        return list;
    }

    private static DeviceFacts.Decoder decoder(MediaCodecInfo info, String type) {
        DeviceFacts.Decoder d = new DeviceFacts.Decoder();
        d.name = info.getName(); d.mime = type.toLowerCase(Locale.ROOT);
        String lower = d.name.toLowerCase(Locale.ROOT);
        d.hardware = Build.VERSION.SDK_INT >= 29 ? info.isHardwareAccelerated()
            : !lower.startsWith("omx.google.") && !lower.startsWith("c2.android.") && !lower.contains(".sw.") && !lower.contains("ffmpeg");
        CodecCapabilities caps = info.getCapabilitiesForType(type);
        d.secure = caps.isFeatureSupported(CodecCapabilities.FEATURE_SecurePlayback);
        d.tunneled = caps.isFeatureSupported(CodecCapabilities.FEATURE_TunneledPlayback);
        d.adaptive = caps.isFeatureSupported(CodecCapabilities.FEATURE_AdaptivePlayback);
        TreeMap<Integer, Integer> levels = new TreeMap<>();
        if (caps.profileLevels != null) for (CodecProfileLevel p : caps.profileLevels) levels.merge(p.profile, p.level, Math::max);
        d.levels = new int[levels.size() * 2];
        int i = 0;
        for (Map.Entry<Integer, Integer> e : levels.entrySet()) { d.levels[i++] = e.getKey(); d.levels[i++] = e.getValue(); }
        VideoCapabilities v = caps.getVideoCapabilities();
        if (v == null) return d;
        d.maxWidth = v.getSupportedWidths().getUpper();
        d.maxHeight = v.getSupportedHeights().getUpper();
        d.megabits = v.getBitrateRange().getUpper() / 1000000;
        d.rate1080 = rate(v, 1920, 1080);
        d.rate2160 = rate(v, 3840, 2160);
        if (Build.VERSION.SDK_INT >= 29 && v.getSupportedPerformancePoints() != null)
            for (int fps : new int[]{24, 30, 50, 60, 120}) for (VideoCapabilities.PerformancePoint p : v.getSupportedPerformancePoints()) {
                if (p.covers(new VideoCapabilities.PerformancePoint(1920, 1080, fps)) && d.rate1080 > 0) d.point1080 = fps;
                if (p.covers(new VideoCapabilities.PerformancePoint(3840, 2160, fps)) && d.rate2160 > 0) d.point2160 = fps;
            }
        return d;
    }

    private static int rate(VideoCapabilities v, int w, int h) {
        try { return v.isSizeSupported(w, h) ? (int)Math.min(999, Math.floor(v.getSupportedFrameRatesFor(w, h).getUpper())) : 0; }
        catch (RuntimeException unsupported) { return 0; }
    }

    // ---- Display and audio ---------------------------------------------------------------------

    @SuppressWarnings("deprecation")
    private Display screen() { return activity.getWindowManager().getDefaultDisplay(); }

    @SuppressWarnings("deprecation")
    private void display(DeviceFacts f) {
        try {
            Display d = screen();
            Display.Mode now = d.getMode();
            for (Display.Mode m : d.getSupportedModes())
                f.modes.add(new DeviceFacts.Mode(m.getModeId(), m.getPhysicalWidth(), m.getPhysicalHeight(), m.getRefreshRate(),
                    Build.VERSION.SDK_INT >= 34 ? m.getSupportedHdrTypes() : null, m.getModeId() == now.getModeId()));
            Display.HdrCapabilities hdr = d.getHdrCapabilities();
            if (hdr != null && hdr.getSupportedHdrTypes() != null) f.hdr = hdr.getSupportedHdrTypes();
        } catch (RuntimeException disconnected) { /* Unknown until the next display event. */ }
    }

    private void audio(DeviceFacts f) {
        AudioManager m = activity.getSystemService(AudioManager.class);
        f.advertised = HdmiRoute.sink(m);
        f.exposed = HdmiRoute.exposed();
        f.natively = Math.max(0, HdmiRoute.exposed(false));
        f.exposedKnown = f.exposed >= 0;
        f.channels = plugEncodingChannels;
        try {
            for (AudioDeviceInfo d : m.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
                int t = d.getType();
                if (t != AudioDeviceInfo.TYPE_HDMI && t != AudioDeviceInfo.TYPE_HDMI_ARC && t != AudioDeviceInfo.TYPE_HDMI_EARC) continue;
                f.sink = t == AudioDeviceInfo.TYPE_HDMI ? "the HDMI device" : t == AudioDeviceInfo.TYPE_HDMI_ARC ? "the ARC device" : "the eARC device";
                for (int c : d.getChannelCounts()) f.channels = Math.max(f.channels, c);
                // The sink's own EDID can list formats that Android leaves out.
                if (Build.VERSION.SDK_INT >= 31) for (AudioDescriptor e : d.getAudioDescriptors())
                    if (e.getStandard() == AudioDescriptor.STANDARD_EDID) {
                        f.advertised |= DeviceFacts.edid(e.getDescriptor());
                        f.channels = Math.max(f.channels, DeviceFacts.edidChannels(e.getDescriptor()));
                    }
            }
        } catch (RuntimeException unavailable) { /* Leave the route unnamed. */ }
        for (int code : HdmiRoute.CODES) if (store().getBoolean("confirmed:" + code, false)) f.confirmed |= 1L << code;
    }

    /** A receiver readout named the codec arriving there while this app sent it undecoded. */
    void confirm(int code) {
        SharedPreferences s = store();
        if (s.getBoolean("confirmed:" + code, false)) return;
        s.edit().putBoolean("confirmed:" + code, true).apply();
        DeviceFacts f = facts;
        if (f != null) f.confirmed |= 1L << code;
    }

    // ---- Report --------------------------------------------------------------------------------

    /** Off the main thread. */
    List<String> rows() {
        DeviceFacts f = facts = read();
        List<String> r = new ArrayList<>();
        r.addAll(f.modeRows());
        add(r, () -> "Display HDR  ·  " + DeviceFacts.names(f.hdr) + (Build.VERSION.SDK_INT >= 34 ? "" : "  ·  Reported for the display, not per mode"));
        add(r, () -> "Rates without a black screen  ·  " + seamless());
        add(r, () -> "HDCP  ·  " + hdcp());
        r.add("Audio sink  ·  " + (f.sink.isEmpty() ? "No HDMI output in use" : f.sink.substring(4)) + (f.channels > 0 ? "  ·  up to " + f.channels + " channels" : ""));
        for (int i = 0; i < HdmiRoute.CODES.length; i++) {
            long bit = 1L << HdmiRoute.CODES[i];
            r.add(HdmiRoute.LABELS[i] + "  ·  Advertised by receiver: " + yes(f.advertised & bit) + "  ·  Exposed by Android: "
                + (!f.exposedKnown ? "unknown" : (f.natively & bit) != 0 ? "yes" : (f.exposed & bit) != 0 ? "IEC carrier only" : "no") + "  ·  Confirmed working: " + ((f.confirmed & bit) != 0 ? "yes" : "not yet"));
        }
        r.addAll(Faults.rows(Build.DEVICE, Build.MODEL, Build.ID));
        add(r, this::graphics);
        add(r, () -> "Shader speed  ·  " + PictureGl.speed(activity));
        add(r, () -> {
            ActivityManager.MemoryInfo m = new ActivityManager.MemoryInfo();
            ActivityManager am = activity.getSystemService(ActivityManager.class);
            am.getMemoryInfo(m);
            return "Memory  ·  " + (m.totalMem >> 20) + " MB, " + (m.availMem >> 20) + " MB free  ·  App heap " + am.getMemoryClass() + " MB"
                + (am.isLowRamDevice() ? "  ·  Low-memory device" : "") + "  ·  " + (android.os.Process.is64Bit() ? "64-bit" : "32-bit") + " app";
        });
        add(r, this::usb);
        add(r, () -> "Temperature  ·  " + heat(activity));
        for (DeviceFacts.Decoder d : f.decoders) if (d.hardware && !d.name.endsWith(".lowlatency")) r.add(describe(d));
        return r;
    }

    private static void add(List<String> rows, Callable<String> row) {
        try { rows.add(row.call()); } catch (Exception | LinkageError unavailable) { /* This firmware cannot answer. */ }
    }
    private static String yes(long bit) { return bit != 0 ? "yes" : "no"; }

    private static String describe(DeviceFacts.Decoder d) {
        StringBuilder b = new StringBuilder(d.mime).append("  ·  ").append(d.name).append("  ·  up to ").append(d.maxWidth).append("×").append(d.maxHeight);
        if (d.rate1080 > 0) b.append("  1080p").append(d.rate1080);
        if (d.rate2160 > 0) b.append("  2160p").append(d.rate2160);
        if (d.point1080 + d.point2160 > 0) b.append("  ·  Guaranteed").append(d.point1080 > 0 ? " 1080p" + d.point1080 : "").append(d.point2160 > 0 ? " 2160p" + d.point2160 : "");
        if (d.megabits > 0) b.append("  ·  ").append(d.megabits).append(" Mbit/s");
        if (d.levels.length > 0) {
            b.append("  ·  Profiles");
            for (int i = 0; i < d.levels.length; i += 2) b.append(' ').append(profile(d.mime, d.levels[i]));
        }
        if (d.tunneled) b.append("  ·  Tunneled");
        if (d.secure) b.append("  ·  Secure");
        return b.toString();
    }

    private static String profile(String mime, int p) {
        switch (mime + p) {
            case "video/hevc1": return "Main";
            case "video/hevc2": return "Main10";
            case "video/hevc4": return "Still";
            case "video/hevc4096": case "video/av014096": return "HDR10";
            case "video/hevc8192": case "video/av018192": return "HDR10+";
            case "video/avc1": return "Baseline";
            case "video/avc2": case "video/mpeg21": case "video/av011": return "Main";
            case "video/avc8": return "High";
            case "video/avc16": return "High10";
            case "video/avc65536": return "ConstrainedBaseline";
            case "video/avc524288": return "ConstrainedHigh";
            case "video/mpeg20": return "Simple";
            case "video/av012": return "Main10";
            case "video/x-vnd.on2.vp91": return "Profile0";
            case "video/x-vnd.on2.vp94": return "Profile2";
            case "video/x-vnd.on2.vp94096": return "Profile2-HDR";
            case "video/x-vnd.on2.vp916384": return "Profile2-HDR10+";
            default: return mime.equals("video/dolby-vision") && p > 0 && Integer.bitCount(p) == 1 ? "P" + Integer.numberOfTrailingZeros(p) : "0x" + Integer.toHexString(p);
        }
    }

    private String seamless() {
        if (Build.VERSION.SDK_INT < 31) return "Unknown before Android 12";
        float[] rates = screen().getMode().getAlternativeRefreshRates();
        if (rates.length == 0) return "None. Changing the refresh rate blanks the screen briefly";
        StringJoiner j = new StringJoiner(", ");
        for (float hz : rates) j.add(PlaybackPlan.rate(hz));
        return j.toString();
    }

    private static String hdcp() throws Exception {
        if (Build.VERSION.SDK_INT < 28) return "Unknown before Android 9";
        MediaDrm drm = new MediaDrm(new UUID(0xEDEF8BA979D64ACEL, 0xA3C827DCD51D21EDL));
        try {
            int level = drm.getConnectedHdcpLevel();
            switch (level) {
                case MediaDrm.HDCP_NONE: return "None";
                case MediaDrm.HDCP_V1: return "1.x";
                case MediaDrm.HDCP_V2: return "2.0";
                case MediaDrm.HDCP_V2_1: return "2.1";
                case MediaDrm.HDCP_V2_2: return "2.2";
                case MediaDrm.HDCP_NO_DIGITAL_OUTPUT: return "No digital output";
                default: return level == 6 ? "2.3" : "Unknown";
            }
        } finally { drm.close(); }
    }

    private String graphics() {
        int es = activity.getSystemService(ActivityManager.class).getDeviceConfigurationInfo().reqGlEsVersion;
        String vulkan = "none";
        for (FeatureInfo i : activity.getPackageManager().getSystemAvailableFeatures())
            if (PackageManager.FEATURE_VULKAN_HARDWARE_VERSION.equals(i.name)) vulkan = (i.version >> 22) + "." + (i.version >> 12 & 1023);
        return "Graphics  ·  OpenGL ES " + (es >> 16) + "." + (es & 0xffff) + "  ·  Vulkan " + vulkan;
    }

    private String usb() {
        if (!activity.getPackageManager().hasSystemFeature(PackageManager.FEATURE_USB_HOST)) return "USB host  ·  No";
        int storage = 0, other = 0;
        for (UsbDevice d : activity.getSystemService(UsbManager.class).getDeviceList().values()) {
            boolean disk = false;
            for (int i = 0; i < d.getInterfaceCount(); i++) disk |= d.getInterface(i).getInterfaceClass() == UsbConstants.USB_CLASS_MASS_STORAGE;
            if (disk) storage++; else other++;
        }
        return "USB host  ·  Yes  ·  " + storage + " storage or disc, " + other + " other connected";
    }

    static String heat(Context c) {
        if (Build.VERSION.SDK_INT < 29) return "Unknown before Android 10";
        int s = c.getSystemService(PowerManager.class).getCurrentThermalStatus();
        String[] names = {"Normal", "Slightly warm", "Warm", "Hot, performance reduced", "Very hot", "Emergency", "Shutting down"};
        return s >= 0 && s < names.length ? names[s] : "Unknown";
    }
}
