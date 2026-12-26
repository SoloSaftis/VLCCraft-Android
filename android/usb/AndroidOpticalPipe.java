// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft.usb;

import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import java.io.IOException;

/** Use only for an explicitly selected, unmounted drive with a USB permission grant. */
public final class AndroidOpticalPipe implements OpticalProbe.Pipe, AutoCloseable {
    private static final int TIMEOUT = 5000;
    private final UsbDeviceConnection connection;
    private final UsbInterface iface;
    private final UsbEndpoint in, out;

    public static boolean isBulkScsi(UsbInterface candidate) {
        return candidate.getInterfaceClass() == UsbConstants.USB_CLASS_MASS_STORAGE
            && candidate.getInterfaceSubclass() == 6 && candidate.getInterfaceProtocol() == 0x50;
    }

    public AndroidOpticalPipe(UsbManager usb, UsbDevice device, UsbInterface selected)
            throws IOException {
        if (!isBulkScsi(selected)) throw new IOException("Requires SCSI Bulk-Only transport");
        if (!usb.hasPermission(device)) throw new IOException("USB permission required");
        iface = selected;
        UsbEndpoint input = null, output = null;
        for (int i = 0; i < iface.getEndpointCount(); i++) {
            UsbEndpoint ep = iface.getEndpoint(i);
            if (ep.getType() != UsbConstants.USB_ENDPOINT_XFER_BULK) continue;
            if (ep.getDirection() == UsbConstants.USB_DIR_IN) input = ep;
            else output = ep;
        }
        if (input == null || output == null) throw new IOException("Missing bulk endpoints");
        in = input;
        out = output;
        connection = usb.openDevice(device);
        if (connection == null) throw new IOException("Cannot open USB drive");
        if (!connection.claimInterface(iface, true)) {
            connection.close();
            throw new IOException("Android refused USB interface claim");
        }
        if (iface.getAlternateSetting() != 0 && !connection.setInterface(iface)) {
            close();
            throw new IOException("Cannot activate Bulk-Only alternate setting");
        }
    }

    public int send(byte[] command) {
        return connection.bulkTransfer(out, command, command.length, TIMEOUT);
    }

    public int receive(byte[] data) {
        // Optical spin-up and long seeks may exceed the command timeout.
        int deadline = data.length == 8 ? 20000 : TIMEOUT;
        long start = android.os.SystemClock.elapsedRealtime();
        int n = connection.bulkTransfer(in, data, data.length, deadline);
        if (n < 0) {
            long elapsed = android.os.SystemClock.elapsedRealtime() - start;
            android.util.Log.w("DiscReader", "USB IN failed after " + elapsed + " ms, requested "
                    + data.length + " bytes, timeout " + deadline + " ms");
            // A halted data endpoint can carry a command failure. Read the
            // command status next instead of discarding it with a bus reset.
            if (data.length != 13) {
                byte[] status = new byte[2];
                if (connection.controlTransfer(0x82, 0, 0, in.getAddress(), status, 2, TIMEOUT) == 2
                        && (status[0] & 1) != 0
                        && connection.controlTransfer(2, 1, 0, in.getAddress(), null, 0, TIMEOUT) == 0)
                    return 0;
            }
        }
        return n;
    }

    public void reset() throws IOException {
        if (connection.controlTransfer(0x21, 0xff, 0, iface.getId(), null, 0, TIMEOUT) != 0)
            throw new IOException("Bulk-Only reset failed");
        for (UsbEndpoint ep : new UsbEndpoint[]{in, out})
            if (connection.controlTransfer(2, 1, 0, ep.getAddress(), null, 0, TIMEOUT) != 0)
                throw new IOException("Cannot clear stalled endpoint");
    }

    public void close() {
        try { connection.releaseInterface(iface); }
        finally { connection.close(); }
    }
}
