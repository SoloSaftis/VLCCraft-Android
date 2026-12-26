// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.*;

/** Watched state, play counts, visits and hidden folders. Resume positions stay in "positions". */
final class Marks {
    private final Context context;
    private final SharedPreferences store, positions;

    Marks(Context c) {
        context = c;
        store = c.getSharedPreferences("marks", Context.MODE_PRIVATE);
        positions = c.getSharedPreferences("positions", Context.MODE_PRIVATE);
    }

    /** Addresses with a query can carry access tokens. Those are never written here. */
    private static boolean keep(String uri) {
        return uri.startsWith("content://media/") || uri.startsWith("file:") || Address.keep(uri);
    }

    boolean watched(String uri) { return store.contains("watched:" + uri); }
    void watched(String uri, boolean value) {
        if (!keep(uri)) return;
        SharedPreferences.Editor e = store.edit();
        if (value) {
            e.putLong("watched:" + uri, System.currentTimeMillis());
            forgetPosition(uri);
        } else e.remove("watched:" + uri);
        e.apply();
    }
    long position(String uri) {
        try { return positions.getLong("resume:" + uri, 0); }
        catch (ClassCastException e) { return 0; }
    }
    void position(String uri, long ms) {
        if (ms <= 0) forgetPosition(uri); else if (keep(uri)) positions.edit().putLong("resume:" + uri, ms).apply();
    }
    void forgetPosition(String uri) {
        positions.edit().remove("resume:" + uri).apply();
        WatchNext.forget(context, uri);
    }

    int plays(String uri) { return store.getInt("plays:" + uri, 0); }
    void played(String uri) {
        if (keep(uri)) store.edit().putInt("plays:" + uri, plays(uri) + 1).putLong("last:" + uri, System.currentTimeMillis()).apply();
    }
    long last(String uri) { return store.getLong("last:" + uri, 0); }

    /** Groups such as an artist, folder or playlist: how often each was opened. */
    void visit(String kind, String key) {
        String name = "visit:" + kind + ":" + key;
        store.edit().putInt(name, store.getInt(name, 0) + 1).apply();
    }
    List<String> visited(String kind) {
        String prefix = "visit:" + kind + ":";
        Map<String,Integer> counts = new HashMap<>();
        for (Map.Entry<String,?> e : store.getAll().entrySet())
            if (e.getKey().startsWith(prefix) && e.getValue() instanceof Integer)
                counts.put(e.getKey().substring(prefix.length()), (Integer) e.getValue());
        List<String> out = new ArrayList<>(counts.keySet());
        out.sort((a, b) -> counts.get(b) - counts.get(a));
        return out;
    }

    Set<String> set(String name) { return new TreeSet<>(store.getStringSet(name, Collections.emptySet())); }
    boolean toggle(String name, String value) {
        Set<String> all = set(name);
        boolean added = all.add(value);
        if (!added) all.remove(value);
        store.edit().putStringSet(name, all).apply();
        return added;
    }

    void clearHistory() {
        SharedPreferences.Editor e = store.edit();
        for (String key : store.getAll().keySet())
            if (key.startsWith("visit:") || key.startsWith("plays:") || key.startsWith("last:")) e.remove(key);
        e.apply();
    }
}
