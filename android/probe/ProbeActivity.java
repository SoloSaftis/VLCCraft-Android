// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft.probe;

import android.app.*;
import android.content.*;
import android.hardware.usb.*;
import android.os.*;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import java.util.ArrayList;
import java.util.Locale;
import android.os.storage.*;
import android.view.*;
import android.widget.*;
import io.github.solosaftis.vlccraft.usb.*;
import java.io.IOException;
import java.security.*;
import java.util.concurrent.*;

public final class ProbeActivity extends Activity {
    private boolean mounting() {
        return "io.github.solosaftis.vlccraft".equals(getCallingPackage())
                && getIntent().getBooleanExtra("mountDvd", false);
    }

    private static final String GRANT = "io.github.solosaftis.vlccraft.probe.GRANT";
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private UsbManager usb;
    private TextView result;
    private LinearLayout panel;
    private UsbDevice drive;
    private UsbInterface iface;
    private boolean waiting, busy;
    private Button playDisc, menuDisc;

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        public void onReceive(Context context, Intent intent) {
            if (!waiting || !GRANT.equals(intent.getAction())) return;
            waiting = false;
            if (usb.hasPermission(drive)) read();
            else finishTest("USB access denied or drive removed.");
        }
    };

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        usb = getSystemService(UsbManager.class);
        ScrollView scroll = new ScrollView(this);
        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        int inset = (int)(36 * getResources().getDisplayMetrics().density);
        panel.setPadding(inset, inset, inset, inset);
        scroll.addView(panel);
        setContentView(scroll);
        IntentFilter filter = new IntentFilter(GRANT);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, filter, RECEIVER_NOT_EXPORTED);
        else registerReceiver(receiver, filter);
        scan();
    }

    @Override protected void onResume() {
        super.onResume();
        String failure = DiscProvider.takeFailure();
        if (failure != null) {
            result.setText(failure);
            if (playDisc != null) panel.removeView(playDisc);
            if (menuDisc != null) panel.removeView(menuDisc);
        }
    }

    private TextView label(String value, int size) {
        TextView text = new TextView(this);
        text.setTextSize(size);
        text.setTextColor(0xfff5f5f5);
        text.setText(value);
        panel.addView(text);
        return text;
    }

    private Button action(String text, View.OnClickListener listener) {
        Button b = new Button(this);
        b.setText(text);
        b.setOnClickListener(listener);
        panel.addView(b);
        return b;
    }

    private boolean mounted() {
        for (StorageVolume v : getSystemService(StorageManager.class).getStorageVolumes()) {
            if (v.isRemovable() && (Environment.MEDIA_MOUNTED.equals(v.getState())
                    || Environment.MEDIA_MOUNTED_READ_ONLY.equals(v.getState()))) return true;
        }
        return false;
    }

    private void capabilities() {
        Display display = getWindowManager().getDefaultDisplay();
        Display.Mode mode = display.getMode();
        ArrayList<String> hdr = new ArrayList<>();
        for (int type : display.getHdrCapabilities().getSupportedHdrTypes()) {
            switch (type) {
                case Display.HdrCapabilities.HDR_TYPE_HDR10: hdr.add("HDR10"); break;
                case Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS: hdr.add("HDR10+"); break;
                case Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION: hdr.add("Dolby Vision"); break;
                case Display.HdrCapabilities.HDR_TYPE_HLG: hdr.add("HLG"); break;
                default: hdr.add("Type " + type);
            }
        }
        StringBuilder report = new StringBuilder(Build.MODEL).append("  ·  Android ")
            .append(Build.VERSION.RELEASE).append("  ·  ").append(String.join(", ", Build.SUPPORTED_ABIS))
            .append(String.format(Locale.ROOT, "\nDisplay mode   %d × %d   %.3f Hz",
                mode.getPhysicalWidth(), mode.getPhysicalHeight(), mode.getRefreshRate()))
            .append("\nHDR formats   ").append(hdr.isEmpty() ? "None reported" : String.join(", ",hdr));
        AudioManager audio = getSystemService(AudioManager.class);
        boolean found = false;
        for (AudioDeviceInfo device : audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            int type = device.getType();
            if (type != AudioDeviceInfo.TYPE_HDMI && type != AudioDeviceInfo.TYPE_HDMI_ARC &&
                    type != AudioDeviceInfo.TYPE_HDMI_EARC) continue;
            found = true;
            ArrayList<String> formats = new ArrayList<>();
            for (int encoding : device.getEncodings()) {
                switch (encoding) {
                    case AudioFormat.ENCODING_AC3: formats.add("AC-3"); break;
                    case AudioFormat.ENCODING_E_AC3: formats.add("E-AC-3"); break;
                    case AudioFormat.ENCODING_E_AC3_JOC: formats.add("E-AC-3 JOC"); break;
                    case AudioFormat.ENCODING_DOLBY_TRUEHD: formats.add("TrueHD"); break;
                    case AudioFormat.ENCODING_DTS: formats.add("DTS"); break;
                    case AudioFormat.ENCODING_DTS_HD: formats.add("DTS-HD"); break;
                }
            }
            report.append("\nHDMI surround   ").append(formats.isEmpty()
                ? "No listed encodings reported" : String.join(", ", formats));
        }
        if (!found) report.append("\nNo HDMI audio device reported");
        report.append("\n\nAndroid reports these capabilities. Verify actual output on the TV and receiver during playback.");
        new AlertDialog.Builder(this).setTitle("Device and HDMI").setMessage(report)
            .setPositiveButton("Close", null).show();
    }

    private void scan() {
        if (busy) return;
        panel.removeAllViews();
        label(mounting() ? "VLCCraft  /  Mount USB DVD" : "VLCCraft  /  USB optical drive test", 26).setTextColor(0xffffa143);
        label("Insert a DVD or Blu-ray. Select only your optical drive.", 17);
        result = label("", 18);
        action("Scan again", v -> scan()).requestFocus();
        action("Device and HDMI", v -> capabilities());
        if (usb == null) { result.setText("USB Host unavailable."); return; }
        int count = 0;
        boolean uas = false;
        for (UsbDevice d : usb.getDeviceList().values()) {
            for (int i = 0; i < d.getInterfaceCount(); i++) {
                UsbInterface f = d.getInterface(i);
                if (f.getInterfaceClass() == 8 && f.getInterfaceProtocol() == 98) uas = true;
                if (!AndroidOpticalPipe.isBulkScsi(f)) continue;
                count++;
                String name = d.getProductName() == null ? "USB device" : d.getProductName().trim();
                action(String.format("%s %s  ·  %04x:%04x  ·  interface %d", mounting() ? "Mount" : "Test",
                    name, d.getVendorId(), d.getProductId(), f.getId()), v -> start(d, f));
            }
        }
        result.setText(count > 0 ? mounted() ? "Another USB disk is mounted. Only a disc drive that was tested before is accepted." : "Ready for a read-only test." : uas ?
            "UAS detected without a compatible Bulk-Only interface." : "No compatible USB drive detected.");
    }

    // A mounted disk is never claimed. While one is mounted only a drive that
    // has answered as a disc drive before is accepted.
    static String identity(UsbDevice d) {
        String serial = null;
        try { serial = d.getSerialNumber(); } catch (SecurityException ignored) {}
        return d.getVendorId() + ":" + d.getProductId() + ":" + (serial == null ? "" : serial.trim());
    }

    private boolean known(UsbDevice d) {
        return getSharedPreferences("drives", 0).getBoolean(identity(d), false);
    }

    private void start(UsbDevice d, UsbInterface f) {
        if (busy) return;
        if (playDisc != null) panel.removeView(playDisc);
        if (menuDisc != null) panel.removeView(menuDisc);
        busy = true;
        drive = d;
        iface = f;
        if (usb.hasPermission(d)) { read(); return; }
        waiting = true;
        result.setText("Waiting for USB permission…");
        PendingIntent permission = PendingIntent.getBroadcast(this, 0, new Intent(GRANT).setPackage(getPackageName()),
            PendingIntent.FLAG_CANCEL_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        try { usb.requestPermission(d, permission); }
        catch (RuntimeException e) { finishTest("USB permission request failed. Scan again."); }
    }

    private void read() {
        if (mounted() && !known(drive)) {
            finishTest("Another USB disk is mounted. Unplug it, test the disc drive once, then plug it back in. "
                + "The drive is remembered after that.");
            return;
        }
        result.setText("Reading sector 16…");
        worker.execute(() -> {
            String summary;
            OpticalProbe.Medium found;
            try (AndroidOpticalPipe pipe = new AndroidOpticalPipe(usb, drive, iface)) {
                OpticalProbe disc = new OpticalProbe(pipe);
                byte[] data = disc.sector16();
                getSharedPreferences("drives", 0).edit().putBoolean(identity(drive), true).apply();
                String description = disc.describe();
                StringBuilder hash = new StringBuilder();
                for (byte b : MessageDigest.getInstance("SHA-256").digest(data))
                    hash.append(String.format("%02x", b));
                summary = description + "\nRead 2,048 bytes at sector 16.\nSHA-256  " + hash;
                found = disc.medium();
            } catch (IOException e) {
                runOnUiThread(() -> finishTest("Read failed. " + e.getMessage()));
                return;
            } catch (RuntimeException | NoSuchAlgorithmException e) {
                runOnUiThread(() -> finishTest("Drive unavailable. Check power and USB permission."));
                return;
            }
            // Release the exclusive interface before handing the grant to TV.
            runOnUiThread(() -> finishTest(summary, found));
        });
    }

    private void finishTest(String message) { finishTest(message, OpticalProbe.Medium.OTHER); }

    private void finishTest(String message, OpticalProbe.Medium medium) {
        waiting = busy = false;
        if (isDestroyed() || isFinishing()) return;
        result.setText(message);
        if (mounting()) {
            if (medium == OpticalProbe.Medium.DVD) {
                setResult(RESULT_OK, new Intent().setDataAndType(DiscProvider.prepare(drive, iface, true), "video/dvd")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
                finish();
            } else if (medium != OpticalProbe.Medium.OTHER) result.setText("Insert a DVD to mount it.");
            return;
        }
        if (medium != OpticalProbe.Medium.OTHER) {
            boolean dvd = medium == OpticalProbe.Medium.DVD;
            View.OnClickListener open = v -> {
                if (busy) return;
                Intent play = new Intent(Intent.ACTION_VIEW)
                    .setClassName("io.github.solosaftis.vlccraft", "io.github.solosaftis.vlccraft.TV")
                    .setDataAndType(DiscProvider.prepare(drive, iface, dvd), dvd ? "video/dvd" : "video/bluray")
                    .putExtra("dvdFeature", dvd && v == playDisc)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                try { startActivity(play); }
                catch (ActivityNotFoundException e) { result.setText("Install VLCCraft first."); }
            };
            playDisc = action(dvd ? "Play DVD Movie" : "Play Blu-ray Movie", open);
            menuDisc = dvd ? action("DVD Menu", open) : null;
            playDisc.requestFocus();
        }
    }

    @Override protected void onDestroy() {
        unregisterReceiver(receiver);
        worker.shutdownNow();
        super.onDestroy();
    }
}
