// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import io.github.solosaftis.vlccraft.core.Player;
import java.io.File;
import java.util.List;
import java.util.regex.*;

/** Runs a key action by name for a button, the button row or a remote command. */
final class ActionRunner {
    private static final float[] RATES = {.25f, .33f, .5f, .67f, 1, 1.5f, 2, 3, 4};
    private static final Pattern DELAY = Pattern.compile("(Audio|Subtitle) delay +(-?[0-9]+) ms");
    private final PlayerHost host;

    ActionRunner(PlayerHost host) { this.host = host; }

    /** Returns null when it worked, otherwise the reason. */
    String run(String id) {
        String missing = Actions.MISSING.get(id);
        if (missing != null) return missing;
        if (!Actions.ALL.containsKey(id)) return "Unknown action";
        if (id.equals("app-settings")) { host.settings(); return null; }
        if (id.equals("quit")) { host.quit(false); return null; }
        if (id.equals("intf-boss")) { host.quit(true); return null; }
        Player player = host.player();
        if (player == null) return "Nothing is playing";
        AppSettings app = AppSettings.of(host.activity());
        switch (id) {
            case "play-pause": host.pause(!host.paused()); return null;
            case "play": host.pause(false); return null;
            case "pause": host.pause(true); return null;
            case "stop": host.stop(); return null;
            case "next": host.move(1); return null;
            case "prev": host.move(-1); return null;
            case "jump-extrashort": host.seek(-app.jump(0)); return null;
            case "jump+extrashort": host.seek(app.jump(0)); return null;
            case "jump-short": host.seek(-app.jump(1)); return null;
            case "jump+short": host.seek(app.jump(1)); return null;
            case "jump-medium": host.seek(-app.jump(2)); return null;
            case "jump+medium": host.seek(app.jump(2)); return null;
            case "jump-long": host.seek(-app.jump(3)); return null;
            case "jump+long": host.seek(app.jump(3)); return null;
            case "faster": return rate(step(host.speed(), 1));
            case "slower": return rate(step(host.speed(), -1));
            case "rate-normal": return rate(1);
            case "rate-faster-fine": return rate(fine(host.speed(), 1));
            case "rate-slower-fine": return rate(fine(host.speed(), -1));
            case "random": host.shuffle(); return null;
            case "loop": {
                host.repeat((host.repeat() + 1) % 3);
                host.message("Repeat   " + new String[]{"off", "all", "one"}[host.repeat()]);
                return null;
            }
            case "clear-playlist": host.clearQueue(); host.message("Queue cleared"); return null;
            case "record": return record(null);
            case "app-ab-loop": return host.menu("Set loop") || host.menu("Clear A") ? null : unavailable();
            case "app-goto": return host.menu("Go to time") ? null : unavailable();
            case "app-audio": return host.menu("Audio track") ? null : unavailable();
            case "app-subtitles": return host.menu("Subtitles") ? null : unavailable();
            case "app-queue": return host.menu("Queue") ? null : unavailable();
            case "app-sleep": return host.menu("Sleep timer") ? null : unavailable();
            case "app-stats": host.statistics(); return null;
            case "audiodevice-cycle": host.message("Audio output   " + host.nextAudioOutput()); return null;
            case "snapshot": return host.menu("Save video frame") ? null : unavailable();
            case "intf-show": host.showControls(!host.controlsShown()); return null;
            case "intf-popup-menu": host.menu(); return null;
            case "position": host.message(""); return null;
            case "frame-next": case "frame-previous": host.pause(true); break;
            case "aspect-ratio": case "crop": case "zoom": case "unzoom": case "toggle-autoscale":
            case "zoom-original": case "zoom-double":
                if (host.directPicture()) return fit(id);
                break;
            default: break;
        }
        if (id.contains("bookmark")) return bookmark(id);
        if (host.directPicture() && id.matches("(un)?crop-.*|zoom-.*|.*-scalefactor|deinterlace.*|projection-toggle|viewpoint-.*"))
            return "Not available with direct hardware output. Choose the software decoder or OpenGL output.";
        Player.Reply reply = player.command("key-" + id);
        if (reply.status == Player.Reply.UNKNOWN) return unavailable();
        if (reply.status != 0) return "Nothing to change here";
        if (id.equals("audio-track")) host.nextAudioChanged();
        Matcher delay = DELAY.matcher(reply.text);
        if (delay.find()) host.delayed(delay.group(1).equals("Subtitle"), Long.parseLong(delay.group(2)));
        else if (id.equals("subsync-reset")) host.delayed(true, 0);
        host.message(reply.text);
        return null;
    }

    private static String unavailable() { return "Not available for this file"; }

    String rate(float value) {
        if (!host.speed(value)) return "Speed unavailable";
        host.message(String.format(java.util.Locale.ROOT, "Speed   %.2f×", value));
        return null;
    }

    static float step(float now, int direction) {
        if (direction > 0) { for (float r : RATES) if (r > now + .01f) return r; return RATES[RATES.length - 1]; }
        for (int i = RATES.length - 1; i >= 0; i--) if (RATES[i] < now - .01f) return RATES[i];
        return RATES[0];
    }

    static float fine(float now, int direction) {
        return Math.max(.25f, Math.min(4, Math.round(now * 10 + direction) / 10f));
    }

    private String fit(String id) {
        VideoFit fit = host.fit();
        if (id.equals("aspect-ratio")) fit.next("Fit original", "16:9", "4:3", "2.35:1", "Stretch to screen");
        else if (id.equals("crop")) fit.next("Fit original", "Fill screen · crop edges");
        else if (id.equals("zoom")) fit.next("Fit original", "Zoom 110%", "Zoom 125%", "Zoom 150%", "Zoom 200%");
        else if (id.equals("unzoom")) fit.next("Fit original", "Zoom 200%", "Zoom 150%", "Zoom 125%", "Zoom 110%");
        else if (id.equals("zoom-double")) fit.next("Zoom 200%");
        else fit.next("Fit original");
        host.refit();
        host.message("Picture size   " + fit.label());
        return null;
    }

    /** on: null switches. Recordings go to the app's own folder, which Files apps can open. */
    String record(Boolean on) {
        File folder = host.activity().getExternalFilesDir("Recordings");
        if (folder == null || !folder.isDirectory() && !folder.mkdirs()) return "Storage is not available";
        Player player = host.player();
        if (player == null) return "Nothing is playing";
        boolean now = player.command("recording").text.equals("1");
        boolean wanted = on == null ? !now : on;
        if (wanted && !PlayerTools.room(folder)) return PlayerTools.FULL;
        Player.Reply reply = player.command("record", wanted ? "on" : "off", folder.getPath());
        if (reply.status != 0) return "Recording is not available for this file";
        host.message(reply.text);
        return null;
    }

    // ---- Ten numbered bookmarks: an item and a time ----

    private SharedPreferences marks() { return host.activity().getSharedPreferences("bookmarks", Context.MODE_PRIVATE); }

    private String bookmark(String id) {
        String key = id.substring(id.lastIndexOf('k') + 1);
        Library.Entry entry = host.entry();
        if (entry == null || Network.valid(entry.uri)) return "Bookmarks need a file from this device";
        if (id.startsWith("set-")) {
            long now = host.time();
            marks().edit().putString(key, now + " " + entry.uri).apply();
            host.message("Bookmark " + key + " set");
            return null;
        }
        String[] saved = marks().getString(key, "").split(" ", 2);
        if (saved.length != 2) return "Bookmark " + key + " is empty";
        long ms = Long.parseLong(saved[0]);
        if (entry.uri.equals(Uri.parse(saved[1]))) { host.jumpTo(ms); return null; }
        List<Library.Entry> queue = host.queue();
        for (int i = 0; i < queue.size(); i++)
            if (queue.get(i).uri.toString().equals(saved[1])) { host.open(i, ms); return null; }
        return "The file of bookmark " + key + " is not in this queue";
    }
}
