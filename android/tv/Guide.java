// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import java.nio.charset.StandardCharsets;
import java.util.*;

final class Guide {
    static final class Event {
        final long start, end;
        final String title;
        String description;
        final boolean current;

        Event(String[] f) {
            start = seconds(f[1]);
            long duration = Long.parseLong(f[2]);
            if (duration < 0 || duration > 0xffffffffL) throw new IllegalArgumentException();
            end = start + duration;
            current = f[3].equals("1");
            title = f[4].trim().isEmpty() ? "Untitled programme" : f[4].trim();
            String brief = f[5].trim(), full = f[6].trim();
            description = full.startsWith(brief) ? full : (brief + "\n\n" + full).trim();
        }
    }

    static final class Channel {
        final int id;
        String name;
        boolean selected, tunable;
        final TreeMap<Long,Event> events = new TreeMap<>();
        Event now, next;

        Channel(int id) {
            this.id = id;
            name = "Channel " + id;
        }

        void add(Event event) {
            // Present/following comes first. Schedule tables can add a longer synopsis.
            Event old = events.putIfAbsent(event.start, event);
            if (old != null && old.title.equals(event.title) && old.description.length() < event.description.length())
                old.description = event.description;
            if (event.current && now == null) now = events.get(event.start);
        }

        void resolve(long time) {
            if (now == null) {
                Map.Entry<Long,Event> entry = events.floorEntry(time);
                if (entry != null && entry.getValue().end > time) now = entry.getValue();
            }
            Map.Entry<Long,Event> following = events.higherEntry(now == null ? time : now.start);
            if (following != null) next = following.getValue();
        }
    }

    final Map<Integer,Channel> channels = new LinkedHashMap<>();
    long time;

    private static long seconds(String text) {
        long value = Long.parseLong(text);
        if (value <= 0 || value > 253402300799L) throw new IllegalArgumentException();
        return value;
    }

    Guide(byte[] data, long fallback) {
        time = fallback;
        if (data == null) return;
        Channel channel = null;
        for (String line : new String(data, StandardCharsets.UTF_8).split("\n")) {
            String[] f = line.split("\037", -1);
            if (f.length < 2) continue;
            try {
                switch (f[0]) {
                    case "T": time = seconds(f[1]); break;
                    case "P":
                    case "C":
                        channel = null;
                        boolean program = f[0].equals("P");
                        int id = Integer.parseInt(f[1]);
                        if (id < 0 || id > 65535 || f.length < (program ? 4 : 3)) continue;
                        channel = channels.computeIfAbsent(id, Channel::new);
                        if (program) {
                            channel.tunable = true;
                            channel.selected = f[2].equals("1");
                        }
                        String name = f[program ? 3 : 2].trim();
                        if (!name.isEmpty() && (program || !channel.tunable)) channel.name = name;
                        break;
                    case "E":
                        if (channel != null && f.length >= 7) channel.add(new Event(f));
                        break;
                }
            } catch (IllegalArgumentException ignored) { /* Skip a damaged record. */ }
        }
        channels.values().removeIf(c -> c.events.isEmpty());
        for (Channel c : channels.values()) c.resolve(time);
    }
}
