// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import java.util.*;

final class PlaylistId {
    final String name;
    int legacy;
    String label;

    PlaylistId(String name, int legacy) {
        this.name = label = name;
        this.legacy = legacy;
    }

    static List<PlaylistId> lists(Set<String> saved, Set<String> video, Set<String> music) {
        List<PlaylistId> result = new ArrayList<>();
        Map<String,Integer> counts = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        int source = -1;
        for (Set<String> store : Arrays.asList(saved, video, music)) {
            for (String name : store) {
                result.add(new PlaylistId(name, source));
                counts.merge(name, 1, Integer::sum);
            }
            source++;
        }
        result.sort(Comparator.comparing((PlaylistId id) -> id.name, String.CASE_INSENSITIVE_ORDER)
            .thenComparing(id -> id.name));
        String[] sources = {"Saved", "Video", "Music"};
        for (PlaylistId id : result) if (counts.get(id.name) > 1) {
            String base = id.name + " (" + sources[id.legacy + 1] + ")";
            id.label = base;
            for (int n = 2; counts.containsKey(id.label); n++) id.label = base + " " + n;
            counts.put(id.label, 1);
        }
        return result;
    }
}
