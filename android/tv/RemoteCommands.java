// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.net.Uri;
import io.github.solosaftis.vlccraft.core.Player;
import java.util.*;

/** The desktop's text commands for the TV player. Nothing here can read files or saved passwords. */
final class RemoteCommands {
    static final int OK = 0, INVALID = -22, MISSING = -2, DENIED = -13;
    static final String HELP = "add XYZ|enqueue XYZ|playlist|play|stop|next|prev|goto [X]|move X Y|repeat [on|off]|loop [on|off]|random [on|off]|"
        + "clear|sort|status|title [X]|title_n|title_p|titles|chapter [X]|chapter_n|chapter_p|chapters|seek X|pause|fastforward|rewind|"
        + "faster|slower|normal|rate [X]|frame|info|stats|get_time|is_playing|get_title|get_length|volume [X]|volup [X]|voldown [X]|"
        + "adev [device]|achan [X]|atrack [X]|vtrack [X]|vratio [X]|vcrop [X]|vzoom [X]|strack [X]|snapshot|record [on|off]|key-ACTION|"
        + "quality|upscale|sessions [X]|help|logout|quit";

    /** One playback. Numbers only, no names. */
    private static final class Session {
        final long id, started = System.currentTimeMillis();
        long updated = started, position;
        long[] counters = new long[8];
        String state = "opening";
        boolean closed;
        Session(long id) { this.id = id; }
    }

    private final PlayerHost host;
    private final ActionRunner actions;
    private final java.util.function.BooleanSupplier writes;
    private final ArrayDeque<Session> sessions = new ArrayDeque<>();
    private Player seen;
    private long next = 1;
    private String text = "";

    RemoteCommands(PlayerHost host, ActionRunner actions, java.util.function.BooleanSupplier writes) {
        this.host = host;
        this.actions = actions;
        this.writes = writes;
    }

    /** Main thread, about once a second while the server runs. */
    void sample() {
        Player player = host.player();
        Session current = sessions.peekFirst();
        if (player != seen) {
            if (current != null && !current.closed) { current.closed = true; current.state = "stopped"; current.updated = System.currentTimeMillis(); }
            seen = player;
            if (player == null) return;
            sessions.addFirst(current = new Session(next++));
            if (sessions.size() > 128) sessions.removeLast();
        }
        if (player == null || current == null) return;
        String[] f = player.command("counters").text.trim().split(" ");
        if (f.length == 8) for (int i = 0; i < 8; i++) current.counters[i] = Long.parseLong(f[i]);
        current.position = host.time();
        current.state = host.paused() ? "paused" : player.state() == 2 ? "playing" : "opening";
        current.updated = System.currentTimeMillis();
    }

    private String history(int limit) {
        sample();
        StringBuilder json = new StringBuilder("[");
        String[] names = {"decoded", "displayed", "late", "dropped", "audioPlayed", "audioLost", "corrupt", "discontinuities"};
        for (Session s : sessions) {
            if (limit-- <= 0) break;
            json.append(json.length() > 1 ? "," : "").append("{\"session\":").append(s.id)
                .append(",\"pid\":").append(android.os.Process.myPid()).append(",\"startedMs\":").append(s.started)
                .append(",\"updatedMs\":").append(s.updated).append(",\"ageMs\":").append(System.currentTimeMillis() - s.updated)
                .append(",\"state\":\"").append(s.state).append("\",\"closed\":").append(s.closed);
            for (int i = 0; i < 8; i++) json.append(",\"").append(names[i]).append("\":").append(s.counters[i]);
            json.append(",\"positionUs\":").append(s.position * 1000).append('}');
        }
        return json.append(']').toString();
    }

    /** Main thread only. Returns {status, text}. */
    Object[] run(String[] words) {
        text = "";
        int status;
        try { status = words.length < 1 || words.length > 3 ? INVALID : run(words[0], words.length > 1 ? words[1] : null, words.length > 2 ? words[2] : null); }
        catch (NumberFormatException e) { status = INVALID; }
        if (status != OK && text.isEmpty())
            text = status == INVALID ? "Invalid argument" : status == MISSING ? "Nothing is playing, or this file has no such item" : "Command failed";
        return new Object[]{status, text};
    }

    private int say(String value) { text = value; return OK; }
    private int refuse(int status, String value) { text = value; return status; }

    private int act(String id) {
        String problem = actions.run(id);
        return problem == null ? OK : refuse(MISSING, problem);
    }

    private static Boolean onOff(String arg) {
        if (arg == null) return null;
        if (arg.equals("on")) return true;
        if (arg.equals("off")) return false;
        throw new NumberFormatException();
    }

    private int write(java.util.function.Supplier<Integer> run) {
        return writes.getAsBoolean() ? run.get() : refuse(DENIED, "Saving files is off in the TV's remote control settings");
    }

    private int run(String command, String arg, String second) {
        Player player = host.player();
        switch (command) {
            case "help": return say(HELP.replace("|", "\n").replace("on\noff", "on|off"));
            case "sessions": return say(history(arg == null ? 20 : Integer.parseInt(arg)));
            case "logout": return say("Disconnected");
            case "quit": host.quit(false); return OK;
            case "is_playing": return say(player != null && !host.paused() ? "1" : "0");
            case "fullscreen": return onOff(arg) == Boolean.FALSE ? refuse(MISSING, "The TV player always fills the screen") : say("fullscreen: on");
            case "status": {
                String volume = player == null ? "" : player.command("volume").text;
                return say((player == null ? "" : "status change: ( new input: " + host.title() + " )\n") + volume
                    + "status change: ( " + (player == null ? "stop state: 0" : host.paused() ? "pause state: 3" : "play state: 2") + " )");
            }
            case "upscale": return arg == null ? say("mode: off") : arg.equals("off") ? say("mode: off")
                : refuse(MISSING, "AI upscaling is not available on this device");
            case "add": case "enqueue": {
                Uri uri = arg == null ? null : Uri.parse(arg);
                // Only network streams without a login. A remote client must not open files or content of other apps.
                if (uri == null || uri.getUserInfo() != null || uri.getScheme() == null ||
                        !uri.getScheme().toLowerCase(Locale.ROOT).matches("https?|rtsp") || !Network.valid(uri))
                    return refuse(DENIED, "Only http, https and rtsp addresses without a login are accepted");
                String title = uri.getHost();
                if (command.equals("add")) host.play(Collections.singletonList(new Library.Entry(uri, title, false)));
                else host.enqueue(uri, title);
                return OK;
            }
            case "disc": case "bluray":
                return player != null && host.source() != Player.FILE ? act("disc-menu") : refuse(MISSING, "Open the disc on the TV first");
            default: break;
        }
        if (command.startsWith("key-")) {
            String id = command.substring(4);
            if (id.startsWith("app-")) return refuse(INVALID, "Unknown action");
            return id.matches("record|snapshot|set-bookmark.*") ? write(() -> act(id)) : act(id);
        }
        if (player == null) return command.equals("play") || command.equals("stop") || command.equals("playlist") || command.equals("clear")
            ? refuse(MISSING, "The queue is empty") : refuse(MISSING, "Nothing is playing");
        switch (command) {
            case "play": host.pause(false); return OK;
            case "pause": host.pause(!host.paused()); return OK;
            case "stop": host.stop(); return OK;
            case "next": host.move(1); return OK;
            case "prev": host.move(-1); return OK;
            case "faster": return act("faster");
            case "slower": return act("slower");
            case "normal": return act("rate-normal");
            case "fastforward": {
                String problem = actions.rate(Math.min(4, host.speed() * 2));
                return problem == null ? OK : refuse(MISSING, problem);
            }
            case "rewind": return act("jump-short");
            case "frame": return act("frame-next");
            case "snapshot": return write(() -> act("snapshot"));
            case "record": {
                Boolean on = onOff(arg);
                return write(() -> { String problem = actions.record(on); return problem == null ? OK : refuse(MISSING, problem); });
            }
            case "get_time": return say(Long.toString(host.time() / 1000));
            case "get_length": return say(Long.toString(Math.max(0, player.timeMs(true)) / 1000));
            case "get_title": return say(host.title());
            case "repeat": { Boolean on = onOff(arg); host.repeat((on == null ? host.repeat() != 2 : on) ? 2 : 0); return OK; }
            case "loop": { Boolean on = onOff(arg); host.repeat((on == null ? host.repeat() != 1 : on) ? 1 : 0); return OK; }
            case "random": if (onOff(arg) != Boolean.FALSE) host.shuffle(); return OK;
            case "clear": host.clearQueue(); return OK;
            case "sort": {
                List<Library.Entry> queue = host.queue();
                Library.Entry now = host.entry();
                List<Library.Entry> sorted = new ArrayList<>(queue);
                sorted.sort((a, b) -> a.title.compareToIgnoreCase(b.title));
                return reorder(sorted, now);
            }
            case "playlist": {
                StringBuilder list = new StringBuilder("+----[ Playlist - playqueue ]\n");
                List<Library.Entry> queue = host.queue();
                for (int i = 0; i < queue.size(); i++)
                    list.append("| ").append(i == host.index() ? '*' : ' ').append(i).append(' ').append(queue.get(i).title).append('\n');
                return say(list.append("+----[ End of playlist ]").toString());
            }
            case "goto": {
                if (arg == null) return say(Integer.toString(host.index()));
                int index = Integer.parseInt(arg);
                if (index < 0 || index >= host.queue().size()) return MISSING;
                if (index != host.index()) host.open(index, 0);
                return OK;
            }
            case "move": {
                int from = Integer.parseInt(arg == null ? "" : arg), to = Integer.parseInt(second == null ? "" : second);
                List<Library.Entry> queue = new ArrayList<>(host.queue());
                if (from < 0 || to < 0 || from >= queue.size() || to >= queue.size()) return MISSING;
                Library.Entry now = host.entry();
                queue.add(to, queue.remove(from));
                return reorder(queue, now);
            }
            case "info":
                if (arg != null && Integer.parseInt(arg) != host.index()) {
                    int index = Integer.parseInt(arg);
                    if (index < 0 || index >= host.queue().size()) return MISSING;
                    return say("| title: " + host.queue().get(index).title);
                }
                break;
            case "seek": {
                boolean percent = arg != null && arg.endsWith("%"), relative = arg != null && (arg.startsWith("+") || arg.startsWith("-"));
                double value = Double.parseDouble(arg == null ? "" : percent ? arg.substring(0, arg.length() - 1) : arg);
                long duration = player.timeMs(true), now = host.time();
                if (duration <= 0 || Double.isNaN(value) || Double.isInfinite(value)) return MISSING;
                host.jumpTo((relative ? now : 0) + Math.round(percent ? duration * value / 100 : value * 1000));
                return OK;
            }
            case "rate": {
                if (arg == null) return say(String.format(Locale.ROOT, "%.3f", host.speed()));
                float rate = Float.parseFloat(arg);
                if (!(rate >= .25f && rate <= 4)) return INVALID;
                String problem = actions.rate(rate);
                return problem == null ? OK : refuse(MISSING, problem);
            }
            case "quality": {
                String size = player.command("geometry").text;
                return say("status: " + (size.isEmpty() ? "none" : (host.directPicture() ? "android direct" : "android gles2") + "|" + size + "|||standard")
                    + "\nmode: off\nquestion: none");
            }
            case "volume": case "volup": case "voldown": case "adev": case "achan": case "atrack": case "vtrack": case "strack":
            case "vratio": case "vcrop": case "vzoom": case "stats": case "titles": case "title": case "title_n": case "title_p":
            case "chapters": case "chapter": case "chapter_n": case "chapter_p":
                if (host.directPicture() && command.matches("vratio|vcrop|vzoom") && arg != null)
                    return refuse(MISSING, "Not available with direct hardware output. Use the aspect-ratio, crop and zoom actions.");
                break;
            default: return refuse(INVALID, "Unknown command");
        }
        Player.Reply reply = arg == null ? player.command(command) : player.command(command, arg);
        if (reply.status == OK && command.equals("atrack") && arg != null) host.nextAudioChanged();
        text = reply.text;
        return reply.status == Player.Reply.UNKNOWN ? refuse(MISSING, "Not available for this file") : reply.status;
    }

    private int reorder(List<Library.Entry> queue, Library.Entry current) {
        host.reorder(queue, queue.indexOf(current));
        return OK;
    }
}
