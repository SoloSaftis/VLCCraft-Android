// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import java.io.IOException;
import java.net.*;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.*;

/** Optional control from a computer on the same network, off until the user turns it on. */
final class RemoteControl implements SettingsPage {
    static final int PORT = 47821;
    private static final String FILE = "remote_control";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static RemoteServer server;
    private static String problem = "";
    private static PlayerHost host;
    private static RemoteCommands commands;
    private static final Runnable SAMPLE = new Runnable() {
        @Override public void run() {
            if (commands == null) return;
            commands.sample();
            MAIN.postDelayed(this, 1000);
        }
    };

    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences(FILE, Context.MODE_PRIVATE); }

    /** The app is on screen. */
    static void start(PlayerHost current, ActionRunner actions) {
        host = current;
        SharedPreferences p = prefs(current.activity());
        if (server != null || !p.getBoolean("enabled", false)) return;
        RemoteCommands run = new RemoteCommands(current, actions, () -> p.getBoolean("writes", false));
        problem = "";
        try {
            server = new RemoteServer(p.getInt("port", PORT), p.getString("token", ""), new RemoteServer.Handler() {
                @Override public Object[] run(String[] words) {
                    FutureTask<Object[]> task = new FutureTask<>(() -> commands == run ? run.run(words)
                        : new Object[]{RemoteCommands.MISSING, "Disconnected"});
                    MAIN.post(task);
                    try { return task.get(10, TimeUnit.SECONDS); }
                    catch (InterruptedException | ExecutionException | TimeoutException e) {
                        task.cancel(false);
                        return new Object[]{RemoteCommands.MISSING, "The TV did not answer in time"};
                    }
                }
                @Override public void connected() { MAIN.post(() -> { if (host != null) host.message("Remote control connected"); }); }
            });
            commands = run;
            MAIN.post(SAMPLE);
        } catch (IOException | RuntimeException e) { problem = "The port is in use. Choose another one."; }
    }

    /** The app left the screen. */
    static void stop() {
        MAIN.removeCallbacks(SAMPLE);
        commands = null;
        if (server != null) server.close();
        server = null;
        host = null;
    }

    static void reset(Context c) {
        PlayerHost current = host;
        stop();
        prefs(c).edit().clear().apply();
        problem = "";
        host = current; // Allow enabling again from the same settings screen.
    }

    private static void restart(ActionRunner actions) {
        PlayerHost now = host;
        stop();
        if (now != null) start(now, actions);
    }

    private static String addresses() {
        List<String> found = new ArrayList<>();
        try {
            for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces()))
                if (n.isUp() && !n.isLoopback())
                    for (InetAddress a : Collections.list(n.getInetAddresses()))
                        if (a instanceof Inet4Address && RemoteServer.local(a)) found.add(a.getHostAddress());
        } catch (SocketException ignored) {}
        return found.isEmpty() ? "No local network" : String.join(", ", found);
    }

    @Override public String category() { return NETWORK; }
    @Override public String title() { return "Remote control"; }

    @Override public void rows(Activity a, SettingsRows rows) {
        SharedPreferences p = prefs(a);
        ActionRunner actions = host == null ? null : new ActionRunner(host);
        rows.toggle("Allow control from this network",
            "A computer with the token can control playback and read titles while VLCCraft is open. It cannot read files or passwords.",
            () -> p.getBoolean("enabled", false), on -> {
                SharedPreferences.Editor edit = p.edit().putBoolean("enabled", on);
                if (!RemoteProtocol.usable(p.getString("token", ""))) edit.putString("token", RemoteProtocol.newToken(new SecureRandom()));
                edit.apply();
                restart(actions);
            }, false).keywords("mcp automation http lan lua telnet rc ai");
        if (!p.getBoolean("enabled", false)) return;
        if (!problem.isEmpty()) rows.note(problem);
        rows.action("Address", "Use it for VLCCRAFT_REMOTE in the desktop's MCP server.",
            () -> addresses() + " : " + p.getInt("port", PORT), () -> {}).open = null;
        rows.action("Token", "Use it for VLCCRAFT_TOKEN. Anyone who has it can control this player.", () -> p.getString("token", ""), () -> {}).open = null;
        rows.action("Make a new token", "Disconnects every computer that uses the old one.", null, null).open = screen ->
            screen.confirm("Replace the token?", "Make a new token", () -> {
                p.edit().putString("token", RemoteProtocol.newToken(new SecureRandom())).apply();
                restart(actions);
                screen.refresh();
            });
        rows.number("Port", "", () -> p.getInt("port", PORT), v -> {
            p.edit().putInt("port", (int) Math.round(v)).apply();
            restart(actions);
        }, PORT, 1024, 65535, 1, 0, "");
        rows.toggle("Allow saving files", "Lets the computer start recordings, save video frames and set bookmarks.",
            () -> p.getBoolean("writes", false), v -> p.edit().putBoolean("writes", v).apply(), false);
    }
}
