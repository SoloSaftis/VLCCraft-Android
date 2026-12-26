// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import java.util.Comparator;

/** List.sort preserves feed order for equal keys, including missing metadata. */
final class PodcastOrder {
    static final String[] LABELS = {"Newest first", "Oldest first", "Episode order", "Reverse episode order",
        "Shortest first", "Longest first", "Title A-Z", "Title Z-A", "Address A-Z", "Address Z-A"};

    static int selected(Object value, boolean oldest) {
        if (value instanceof Integer && (int)value >= 0 && (int)value < LABELS.length) return (int)value;
        return oldest ? 1 : 0;
    }

    static Comparator<Feed.Episode> by(int order) {
        Comparator<Feed.Episode> key;
        switch (order / 2) {
            case 1:
                key = Comparator.<Feed.Episode>comparingInt(e -> Math.max(0, e.season))
                    .thenComparingDouble(e -> Math.max(0, e.number));
                break;
            case 2: key = Comparator.comparingLong(e -> e.durationMs); break;
            case 3: key = Comparator.comparing(e -> e.title, java.text.Collator.getInstance()); break;
            case 4: key = Comparator.comparing(e -> e.url); break;
            default: return order == 1 ? Comparator.comparingLong(e -> e.published)
                : Comparator.<Feed.Episode>comparingLong(e -> e.published).reversed();
        }
        return order % 2 == 0 ? key : key.reversed();
    }
}
