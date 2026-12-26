// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.text.InputType;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.DataInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;

/** Opt-in receiver input diagnostics. UI methods run on the activity thread. */
final class Receiver {
    private static final String KEY = "lan_ipv4";
    private static final int PORT = 60128;
    private static final int MAGIC = 0x49534350; // ISCP
    private static final byte[] QUERY = ByteBuffer.allocate(26)
            .putInt(MAGIC).putInt(16).putInt(10).putInt(0x01000000)
            .put("!1IFAQSTN\r".getBytes(StandardCharsets.US_ASCII)).array();

    private Job poll;
    private long next;
    private String last = "";

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("receiver",Context.MODE_PRIVATE);
    }

    // Parse numeric RFC 1918 IPv4 only. Never resolve names or scan the network.
    private static byte[] address(String value) {
        if (value.length() > 15) return null;
        String[] parts = value.split("\\.",-1);
        if (parts.length != 4) return null;
        byte[] raw = new byte[4];
        for (int i = 0; i < 4; i++) {
            if (!parts[i].matches("0|[1-9][0-9]{0,2}")) return null;
            int n = Integer.parseInt(parts[i]);
            if (n > 255) return null;
            raw[i] = (byte)n;
        }
        int a = raw[0]&255, b = raw[1]&255;
        return a == 10 || (a == 172 && b >= 16 && b <= 31) || (a == 192 && b == 168)
                ? raw : null;
    }

    private static void read(Socket socket, DataInputStream input, byte[] data, long deadline)
            throws IOException {
        for (int offset = 0; offset < data.length;) {
            long remaining = deadline - SystemClock.elapsedRealtime();
            if (remaining <= 0) throw new SocketTimeoutException();
            socket.setSoTimeout((int)remaining);
            int n = input.read(data,offset,data.length-offset);
            if (n <= 0) throw new IOException();
            offset += n;
        }
    }

    private static String field(String value, int limit) {
        String clean = value.trim();
        if (clean.isEmpty() || clean.equalsIgnoreCase("N/A") || clean.matches("-+")) return "—";
        return clean.length() > limit ? clean.substring(0,limit-1) + "…" : clean;
    }

    // IFA input fields are port, codec, sample rate and channels. The AVR
    // may still report an upmixer and output channels with no input lock.
    static String describe(String info) throws IOException {
        for (int i=0; i<info.length(); i++) {
            char ch = info.charAt(i);
            if (Character.isISOControl(ch) || Character.getType(ch) == Character.FORMAT
                    || ch == '\u2028' || ch == '\u2029' || ch == '\ufffd') throw new IOException();
        }
        String[] fields = info.split(",",-1);
        String port = field(fields[0],12);
        if (fields.length < 6) {
            if (info.trim().matches("(?i)(N/A)?[, ]*")) return "Input not locked";
            throw new IOException();
        }
        String codec = field(fields[1],18);
        String rate = field(fields[2],10);
        String channels = field(fields[3],9);
        if ("—".equals(codec) || ("—".equals(rate) && "—".equals(channels)))
            return port + "  ·  Input not locked";
        String result = port + "  " + codec + "  " + channels + "  " + rate;
        String mode = field(fields[4],24);
        return "—".equals(mode) ? result : result + "\nAVR mode " + mode;
    }

    private static String query(Socket socket, byte[] ip) throws IOException {
        socket.connect(new InetSocketAddress(InetAddress.getByAddress(ip),PORT),1500);
        socket.getOutputStream().write(QUERY);
        DataInputStream input = new DataInputStream(socket.getInputStream());
        long deadline = SystemClock.elapsedRealtime()+2000;
        byte[] header = new byte[16];
        for (int packet = 0; packet < 32; packet++) {
            read(socket,input,header,deadline);
            ByteBuffer h = ByteBuffer.wrap(header);
            if (h.getInt() != MAGIC || h.getInt() != 16) throw new IOException();
            int size = h.getInt();
            if (h.getInt() != 0x01000000 || size < 6 || size > 4096) throw new IOException();
            byte[] body = new byte[size];
            read(socket,input,body,deadline);
            int end = size;
            while (end > 0 && (body[end-1] == 26 || body[end-1] == 13 || body[end-1] == 10))
                end--;
            if (end == size || end < 5 || body[0] != '!' || body[1] != '1') throw new IOException();
            if (body[2] != 'I' || body[3] != 'F' || body[4] != 'A') continue;
            String info = new String(body,5,end-5,StandardCharsets.UTF_8);
            if ("QSTN".equals(info)) continue;
            return describe(info);
        }
        throw new IOException();
    }

    private static final class Job {
        private final Socket socket = new Socket();
        private volatile boolean cancelled;

        void start(Activity a, byte[] ip, Consumer<String> result) {
            new Thread(() -> {
                String response;
                try (Socket connection = socket) {
                    response = query(connection,ip);
                } catch (SocketTimeoutException e) {
                    response = "Receiver timed out";
                } catch (IOException | SecurityException e) {
                    response = "No valid receiver reply";
                }
                String text = response;
                a.runOnUiThread(() -> {
                    if (!cancelled && !a.isFinishing() && !a.isDestroyed()) result.accept(text);
                });
            }, "VLCCraft receiver input").start();
        }

        void cancel() {
            cancelled = true;
            try { socket.close(); } catch (IOException ignored) {}
        }
    }

    String label(Context c) {
        return "Receiver readout  ·  " + (prefs(c).contains(KEY) ? "On" : "Off");
    }

    /** Latest successful readout, or empty. */
    String input() { return last; }

    /** Called by the visible statistics refresh. No background polling timer. */
    String stats(Activity a) {
        String value = prefs(a).getString(KEY,null);
        if (value == null) return "";
        long now = SystemClock.elapsedRealtime();
        if (now >= next) last = "";
        if (poll == null && now >= next && a.hasWindowFocus()) {
            byte[] ip = address(value);
            if (ip == null) return "\nAVR      Invalid local address";
            next = now + 5000;
            poll = new Job();
            poll.start(a,ip,text -> {
                last = text;
                poll = null;
            });
        }
        return "\nAVR      " + (last.isEmpty() ? "Waiting for input…" : last);
    }

    void stop() {
        if (poll != null) poll.cancel();
        poll = null;
        // Allow the AVR to reacquire input after a track or route change.
        next = SystemClock.elapsedRealtime() + 750;
        last = "";
    }

    void settings(Activity a, Runnable changed) {
        stop();
        int pad = Math.round(a.getResources().getDisplayMetrics().density*20);
        LinearLayout body = new LinearLayout(a);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(pad,0,pad,pad);
        EditText entry = new EditText(a);
        entry.setHint("Receiver LAN IPv4 address");
        entry.setSingleLine(true);
        entry.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        entry.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        entry.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        entry.setSaveEnabled(false);
        entry.setText(prefs(a).getString(KEY,""));
        entry.selectAll();
        body.addView(entry,-1,-2);
        TextView status = new TextView(a);
        status.setTextSize(15);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setText("Read audio input from a compatible Onkyo receiver. Test once or enable checks every five seconds while playback statistics are visible. Back cancels.");
        body.addView(status,-1,-2);
        AlertDialog dialog = new AlertDialog.Builder(a).setTitle("Receiver readout")
                .setView(body).setNeutralButton("Test",null)
                .setNegativeButton("Off",(d,i) -> {
                    prefs(a).edit().remove(KEY).apply();
                    changed.run();
                }).setPositiveButton("Enable",null).show();
        Job[] test = new Job[1];
        dialog.setOnDismissListener(d -> { if (test[0] != null) test[0].cancel(); });
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
            String value = entry.getText().toString().trim();
            byte[] ip = address(value);
            if (ip == null) {
                entry.setError("Enter a private LAN IPv4 address");
                entry.requestFocus();
                return;
            }
            if (test[0] != null) test[0].cancel();
            test[0] = new Job();
            status.setText("Checking receiver…");
            test[0].start(a,ip,text -> {
                if (dialog.isShowing())
                    status.setText(entry.getText().toString().trim().equals(value)
                            ? text : "Address changed. Test again.");
            });
        });
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String value = entry.getText().toString().trim();
            if (address(value) == null) {
                entry.setError("Enter a private LAN IPv4 address");
                entry.requestFocus();
                return;
            }
            prefs(a).edit().putString(KEY,value).apply();
            dialog.dismiss();
            changed.run();
        });
        entry.requestFocus();
    }
}
