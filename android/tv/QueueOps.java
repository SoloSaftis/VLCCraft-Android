// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import java.util.*;

/** Queue edits that keep the playing item current. Each returns its new index. */
final class QueueOps {
    private QueueOps() {}

    static <T,K> int appendMissing(List<T> queue, List<T> found, java.util.function.Function<T,K> key) {
        Set<K> seen = new HashSet<>();
        for (T item : queue) seen.add(key.apply(item));
        int before = queue.size();
        for (T item : found) if (seen.add(key.apply(item))) queue.add(item);
        return queue.size() - before;
    }

    /** Identity search. The same song can be queued twice. */
    private static <T> int find(List<T> queue, T item) {
        for (int i = 0; i < queue.size(); i++) if (queue.get(i) == item) return i;
        return -1;
    }

    static <T> int sort(List<T> queue, int index, Comparator<? super T> order) {
        T playing = queue.get(index);
        // Two rows can hold one object. Keep the matching occurrence, not the first.
        List<Object[]> rows = new ArrayList<>();
        for (int i = 0; i < queue.size(); i++) rows.add(new Object[]{queue.get(i), i});
        @SuppressWarnings("unchecked") Comparator<Object[]> by = (a, b) -> order.compare((T) a[0], (T) b[0]);
        rows.sort(by);
        int next = find(queue, playing);
        for (int i = 0; i < rows.size(); i++) {
            @SuppressWarnings("unchecked") T item = (T) rows.get(i)[0];
            queue.set(i, item);
            if ((Integer) rows.get(i)[1] == index) next = i;
        }
        return next;
    }

    static <T> int reverse(List<T> queue, int index) {
        Collections.reverse(queue);
        return queue.size() - 1 - index;
    }

    /** Moves one row. Out of range targets clamp to an end. */
    static <T> int move(List<T> queue, int index, int from, int to) {
        to = Math.max(0, Math.min(queue.size() - 1, to));
        queue.add(to, queue.remove(from));
        if (from == index) return to;
        if (from < index && to >= index) return index - 1;
        if (from > index && to <= index) return index + 1;
        return index;
    }

    /** Select the following row, or the previous one at the end. Empty lists start at zero. */
    static <T> int removeSelected(List<T> queue, int row) {
        queue.remove(row);
        return Math.max(0, Math.min(row, queue.size() - 1));
    }

    /** The playing row stays. Returns the unchanged index when asked to remove it. */
    static <T> int remove(List<T> queue, int index, int row) {
        if (row == index) return index;
        queue.remove(row);
        return row < index ? index - 1 : index;
    }

    static <T> int clear(List<T> queue, int index) {
        T playing = queue.get(index);
        queue.clear();
        queue.add(playing);
        return 0;
    }
}
