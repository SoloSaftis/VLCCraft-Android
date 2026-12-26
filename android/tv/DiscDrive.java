// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.*;
import android.hardware.usb.*;
import android.os.*;
import android.os.storage.*;
import io.github.solosaftis.vlccraft.core.*;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.Executor;

/**
 * Finds the USB disc drive, asks Android for access and opens the disc.
 * A mounted disk is never claimed: while any removable volume is mounted, only
 * a drive that has identified itself as a disc drive before is accepted.
 */
final class DiscDrive {
    interface Listener {
        void progress(String text);
        void opened(VirtualDisc disc, OpticalDrive.Info info);
        void failed(String reason);
    }

    private static final String GRANT = "io.github.solosaftis.vlccraft.USB_GRANT";
    private static final String KNOWN = "discDrives";
    private final Activity activity;
    private final Executor worker;
    private final SharedPreferences prefs;
    private final Listener listener;
    private final UsbManager usb;
    private final Handler main = new Handler(Looper.getMainLooper());
    private BroadcastReceiver waiting;

    DiscDrive(Activity activity, Executor worker, SharedPreferences prefs, Listener listener) {
        this.activity = activity;
        this.worker = worker;
        this.prefs = prefs;
        this.listener = listener;
        usb = activity.getSystemService(UsbManager.class);
    }

    static boolean storageMounted(Context context) {
        for (StorageVolume v : context.getSystemService(StorageManager.class).getStorageVolumes()) {
            String state = v.getState();
            if (v.isRemovable() && (state.startsWith("mounted") || state.equals("checking"))) return true;
        }
        return false;
    }

    // Two enclosures can share a bridge chip, so the serial number is included.
    private static String identity(UsbDevice d) {
        String serial = null;
        try { serial = d.getSerialNumber(); } catch (SecurityException ignored) {}
        return d.getVendorId() + ":" + d.getProductId() + ":" + (serial == null ? "" : serial.trim());
    }

    private boolean known(UsbDevice d) {
        return usb.hasPermission(d) && prefs.getStringSet(KNOWN, Collections.emptySet()).contains(identity(d));
    }

    /** Certain enough to claim a device while Android has some disk mounted. */
    private boolean certain(UsbDevice d) {
        return usb.hasPermission(d) && PlaybackPolicy.certainDrive(identity(d), prefs.getStringSet(KNOWN, Collections.emptySet()));
    }

    private void remember(UsbDevice d, boolean optical) {
        Set<String> all = new HashSet<>(prefs.getStringSet(KNOWN, Collections.emptySet()));
        if (optical ? all.add(identity(d)) : all.remove(identity(d)))
            prefs.edit().putStringSet(KNOWN, all).apply();
    }

    private static String name(UsbDevice d) {
        String product = d.getProductName() == null ? "" : d.getProductName().trim();
        String maker = d.getManufacturerName() == null ? "" : d.getManufacturerName().trim();
        return product.isEmpty() && maker.isEmpty() ? "USB storage device" : (maker + "  " + product).trim();
    }

    void open() {
        if (usb == null) { listener.failed("This device has no USB port for drives."); return; }
        List<UsbDevice> found = new ArrayList<>();
        for (UsbDevice d : usb.getDeviceList().values()) if (OpticalDrive.optical(d) != null) found.add(d);
        if (found.isEmpty()) { listener.failed("No USB disc drive found. Check its cable and power."); return; }
        List<UsbDevice> before = new ArrayList<>();
        for (UsbDevice d : found) if (known(d)) before.add(d);
        if (before.size() == 1) { request(before.get(0)); return; }
        if (found.size() == 1) { request(found.get(0)); return; }
        found.sort(Comparator.comparing(DiscDrive::name));
        String[] labels = new String[found.size()];
        for (int i = 0; i < labels.length; i++) labels[i] = name(found.get(i));
        Panel.show(activity, "Which one is the disc drive?", labels, i -> request(found.get(i)));
    }

    private void request(UsbDevice device) {
        if (usb.hasPermission(device)) { start(device); return; }
        cancel();
        listener.progress("Android asks for access to the USB drive. Choose OK.");
        waiting = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                cancel();
                if (usb.hasPermission(device)) start(device);
                else listener.failed("Access to the USB drive was not allowed.");
            }
        };
        IntentFilter filter = new IntentFilter(GRANT);
        if (Build.VERSION.SDK_INT >= 33) activity.registerReceiver(waiting, filter, Context.RECEIVER_NOT_EXPORTED);
        else activity.registerReceiver(waiting, filter);
        try {
            usb.requestPermission(device, PendingIntent.getBroadcast(activity, 0,
                new Intent(GRANT).setPackage(activity.getPackageName()),
                PendingIntent.FLAG_CANCEL_CURRENT | PendingIntent.FLAG_IMMUTABLE));
        } catch (RuntimeException e) {
            cancel();
            listener.failed("Android could not ask for USB access.");
        }
    }

    void cancel() {
        if (waiting != null) activity.unregisterReceiver(waiting);
        waiting = null;
    }

    private void start(UsbDevice device) {
        if (!certain(device) && storageMounted(activity)) {
            listener.failed(known(device) ? "Another USB disk is in use, and this drive has no serial number to tell them "
                    + "apart. Unplug the other disk while you use the disc drive." : "Another USB disk is in use. Unplug it, open the disc drive once, then plug it "
                    + "back in. The drive is remembered after that.");
            return;
        }
        listener.progress("Reading the disc…");
        Context app = activity.getApplicationContext();
        worker.execute(() -> {
            OpticalDrive drive = null;
            String reason;
            try {
                drive = new OpticalDrive(app, usb, device);
                remember(device, true);
                OpticalDrive.Info info;
                try { info = drive.identify(); }
                catch (IOException e) {
                    // No disc, tray open: choosing the drive closes it, if its tray has a motor.
                    if (drive.lastSense() != 0x023a02) throw e;
                    drive.closeTray();
                    info = drive.identify();
                }
                VirtualDisc disc = new VirtualDisc(drive);
                OpticalDrive.Info found = info;
                main.post(() -> listener.opened(disc, found));
                return;
            } catch (OpticalDrive.NotOptical e) {
                remember(device, false);
                reason = e.getMessage() + ". It was given back to Android.";
            } catch (IOException | RuntimeException | LinkageError e) {
                reason = e.getMessage() == null ? "The disc drive could not be opened." : e.getMessage() + ".";
            }
            if (drive != null) drive.close();
            String text = reason;
            main.post(() -> listener.failed(text));
        });
    }
}
