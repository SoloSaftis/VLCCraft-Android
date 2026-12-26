// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import io.github.solosaftis.vlccraft.core.Engine;
import java.util.*;

/** The user's engine options: name and value of everything that differs from the engine's default. */
final class EngineOptions {
    static final String FILE = "engine";
    private static final String STATE = "engine_state";
    private static volatile Map<String,EngineOption> catalog;
    private static boolean loading;
    private static final List<Runnable> waiting = new ArrayList<>();
    private static String active = "";      // signature of the options in the open player

    private EngineOptions() {}

    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences(FILE, Context.MODE_PRIVATE); }
    private static SharedPreferences state(Context c) { return c.getSharedPreferences(STATE, Context.MODE_PRIVATE); }

    /** Every option by name. Empty until load() has finished. */
    static Map<String,EngineOption> all() {
        Map<String,EngineOption> now = catalog;
        return now == null ? Collections.emptyMap() : now;
    }

    static Map<String,EngineOption> parse(String records) {
        Map<String,EngineOption> options = EngineOption.parse(records);
        if (options.isEmpty()) return Collections.emptyMap();
        String extra = EngineOption.record("http-user-agent", "User agent", "Name sent to web servers. Empty uses VLC's own.")
            + EngineOption.record("http-referrer", "Referrer", "Page address sent to web servers that require one.");
        EngineOption.parse(extra).forEach(options::putIfAbsent);
        return Collections.unmodifiableMap(options);
    }

    private static synchronized void read() {
        if (catalog != null) return;
        try { catalog = parse(Engine.describeOptions()); }
        catch (RuntimeException | LinkageError e) { catalog = Collections.emptyMap(); }
    }

    /** Null while loading, empty after a failed read, populated on success. */
    static boolean ready(SettingsRows rows) {
        return ready(rows, catalog);
    }

    static boolean ready(SettingsRows rows, Map<String,EngineOption> now) {
        if (now == null) rows.note("Reading player options…");
        else if (now.isEmpty()) {
            rows.note("Could not read player options.");
            rows.action("Retry", "", null, null).open = screen -> {
                if (catalog != null && catalog.isEmpty()) catalog = null;
                load(screen::refresh);
                screen.refresh();
            };
        } else return true;
        return false;
    }

    /** Reads the option list once. ready runs on the main thread, at once when it is there already. */
    static void load(Runnable ready) {
        if (catalog != null) { ready.run(); return; }
        waiting.add(ready);
        if (loading) return;
        loading = true;
        new Thread(() -> {
            read();
            new Handler(Looper.getMainLooper()).post(() -> {
                loading = false;
                List<Runnable> now = new ArrayList<>(waiting);
                waiting.clear();
                for (Runnable r : now) r.run();
            });
        }, "engine-options").start();
    }

    static EngineOption forBackup(String key) {
        if (catalog == null) read();
        return all().get(key);
    }

    static boolean autoSubtitles(Context c) {
        return autoSubtitles(prefs(c).getString("sub-autodetect-file", "1"));
    }

    static boolean autoSubtitles(String saved) {
        String value = saved.trim();
        return !value.equals("0") && !value.equals("false");
    }

    static String legacyScale(Object legacy, boolean explicit) {
        return !explicit && legacy instanceof Integer && (Integer) legacy >= 10 && (Integer) legacy <= 500
            ? legacy.toString() : null;
    }

    static void upgrade(Context c) {
        SharedPreferences old = c.getSharedPreferences("playback", Context.MODE_PRIVATE);
        String scale = "sub-text-scale";
        if (old.contains("subScale")) {
            boolean explicit = prefs(c).contains(scale);
            String value = legacyScale(old.getAll().get("subScale"), explicit);
            if (explicit || value != null && prefs(c).edit().putString(scale, value).commit())
                old.edit().remove("subScale").apply();
        }
        if (any(c)) {
            Context app = c.getApplicationContext();
            new Thread(() -> { read(); migratePasswords(app); }, "engine-passwords").start();
        }
    }

    // Replace the old value and mark its format in one preference transaction.
    private static String marker(String name) { return "encrypted:" + name; }

    private static synchronized void migratePasswords(Context c) {
        SharedPreferences p = prefs(c);
        for (String name : p.getAll().keySet()) {
            EngineOption option = all().get(name);
            if (option == null || !option.secret() || p.contains(marker(name))) continue;
            String row = Secrets.seal(name, "", p.getString(name, ""));
            // Leave the original intact on Keystore failure and retry on the next launch.
            if (row != null) p.edit().putString(name, row).putBoolean(marker(name), true).commit();
        }
    }

    static synchronized String get(Context c, EngineOption option) {
        SharedPreferences p = prefs(c);
        String saved = p.getString(option.name, null);
        if (saved != null && option.secret() && p.contains(marker(option.name)))
            saved = Secrets.unseal(option.name, saved);
        String value = saved == null ? null : option.clean(saved);
        return value == null ? option.standard : value;
    }

    static boolean changed(Context c, EngineOption option) { return !option.same(get(c, option), option.standard); }

    /** Returns false when the value is not valid. */
    static synchronized boolean set(Context c, EngineOption option, String value) {
        String clean = option.clean(value);
        if (clean == null) return false;
        SharedPreferences.Editor edit = prefs(c).edit();
        if (option.same(clean, option.standard)) edit.remove(option.name).remove(marker(option.name));
        else if (option.secret()) {
            String row = Secrets.seal(option.name, "", clean);
            if (row == null) return false;
            edit.putString(option.name, row).putBoolean(marker(option.name), true);
        } else edit.putString(option.name, clean);
        edit.apply();
        retry(c);
        return true;
    }

    static synchronized void reset(Context c, String name) { prefs(c).edit().remove(name).remove(marker(name)).apply(); retry(c); }
    static synchronized void resetAll(Context c) { prefs(c).edit().clear().apply(); retry(c); }

    static List<EngineOption> changed(Context c) {
        List<EngineOption> result = new ArrayList<>();
        for (String name : new TreeSet<>(prefs(c).getAll().keySet())) {
            EngineOption option = all().get(name);
            if (option != null && OptionPolicy.reason(name) == null && changed(c, option)) result.add(option);
        }
        return result;
    }

    static boolean any(Context c) { return !prefs(c).getAll().isEmpty(); }

    /** Identifies the saved options without keeping their values. */
    private static String signature(Context c) {
        Map<String,?> values = prefs(c).getAll();
        return values.isEmpty() ? "" : Integer.toHexString(new TreeMap<>(values).toString().hashCode());
    }

    static boolean differsFromPlayer(Context c) { return !signature(c).equals(active); }

    // ---- Safe start. Playback calls these in order: begin, then one of played, failed or left. ----

    /** Arguments for a new player. Call on a worker. Only names that this engine knows are used. */
    static List<String> begin(Context c) {
        List<String> result = new ArrayList<>();
        if (any(c)) { read(); migratePasswords(c); }
        SafeOptions safe = safe(c);
        String signature = signature(c);
        boolean use = safe.begin(signature);
        // The state must be on disk before native code runs.
        state(c).edit().putString("safe", safe.save()).commit();
        active = use ? signature : "suspended";
        if (!use || signature.isEmpty()) return result;
        for (EngineOption option : changed(c)) {
            if (result.size() >= 400) break;
            result.add(option.argument(get(c, option)));
        }
        return result;
    }

    private static SafeOptions safe(Context c) { return new SafeOptions(state(c).getString("safe", "")); }
    private static void keep(Context c, SafeOptions safe) { state(c).edit().putString("safe", safe.save()).apply(); }

    static boolean suspended(Context c) { return safe(c).suspended(); }
    static void played(Context c) {
        if (active.isEmpty() || active.equals("suspended")) return;
        SafeOptions safe = safe(c);
        safe.played(active);
        keep(c, safe);
    }
    static void left(Context c) { SafeOptions safe = safe(c); safe.left(); keep(c, safe); }
    /** True when changed options were in use, so the user should hear about them. */
    static boolean failed(Context c) {
        if (active.isEmpty() || active.equals("suspended")) return false;
        SafeOptions safe = safe(c);
        safe.failed(active);
        keep(c, safe);
        return true;
    }
    static void suspend(Context c) {
        SafeOptions safe = safe(c);
        safe.retry();
        for (int i = 0; i < 4 && !safe.suspended(); i++) { safe.begin(active); safe.failed(active); }
        keep(c, safe);
    }
    static void retry(Context c) { SafeOptions safe = safe(c); safe.retry(); keep(c, safe); }
}
