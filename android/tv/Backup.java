// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;
import android.content.*;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.function.Consumer;
import org.json.JSONException;
import org.json.JSONObject;

/** Settings to a JSON file and back. History, passwords, addresses and tokens stay out. */
final class Backup {
    static final int REQUEST = 20;
    private static final int LIMIT = 1 << 20;
    private static final String PREFIX = "VLCCraft-settings-";

    private static BackupRules rules() {
        Set<String> patterns = new TreeSet<>();
        for (SettingsPage page : SettingsPages.ALL) Collections.addAll(patterns, page.backup());
        return new BackupRules(patterns);
    }

    private static Set<String> files() {
        Set<String> names = new TreeSet<>();
        for (SettingsPage page : SettingsPages.ALL) for (String p : page.backup()) names.add(p.substring(0, p.indexOf('/')));
        return names;
    }

    private static String write(Context c) throws JSONException {
        JSONObject values = new JSONObject();
        BackupRules rules = rules();
        for (String file : files())
            for (Map.Entry<String,?> e : new TreeMap<>(c.getSharedPreferences(file, Context.MODE_PRIVATE).getAll()).entrySet()) {
                Object v = e.getValue();
                if (!rules.allows(file, e.getKey()) || !BackupRules.valid(file, e.getKey(), v)) continue;
                values.put(file + "/" + e.getKey(), new JSONObject().put("type", v.getClass().getSimpleName()).put("value", encoded(v)));
            }
        return new JSONObject().put("application", "VLCCraft").put("version", 1).put("settings", values).toString(1);
    }

    /** Returns what happened, for the user. */
    static String save(Activity a) {
        String name = PREFIX + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date()) + ".json";
        try {
            byte[] data = write(a).getBytes(StandardCharsets.UTF_8);
            File folder = a.getExternalFilesDir("Settings");
            if (folder == null || !folder.isDirectory() && !folder.mkdirs()) return "Storage is not available.";
            try (FileOutputStream out = new FileOutputStream(new File(folder, name))) { out.write(data); }
            if (Build.VERSION.SDK_INT >= 29 && download(a, name, data)) return "Saved in Downloads as " + name;
            return "Saved in VLCCraft's Settings folder as " + name;
        } catch (IOException | JSONException | RuntimeException e) { return "The settings could not be saved."; }
    }

    @android.annotation.TargetApi(29)
    private static boolean download(Context c, String name, byte[] data) {
        ContentResolver resolver = c.getContentResolver();
        ContentValues row = new ContentValues();
        row.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        row.put(MediaStore.MediaColumns.MIME_TYPE, "application/json");
        row.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
        Uri uri = null;
        try {
            uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, row);
            if (uri == null) return false;
            try (OutputStream out = resolver.openOutputStream(uri)) {
                if (out == null) throw new IOException();
                out.write(data);
            }
            return true;
        } catch (IOException | RuntimeException e) {
            if (uri != null) try { resolver.delete(uri, null, null); } catch (RuntimeException ignored) {}
            return false;
        }
    }

    /** Newest first. */
    static List<File> saved(Context c) {
        File folder = c.getExternalFilesDir("Settings");
        File[] found = folder == null ? null : folder.listFiles((dir, name) -> name.endsWith(".json"));
        List<File> files = found == null ? new ArrayList<>() : new ArrayList<>(Arrays.asList(found));
        files.sort((x, y) -> y.getName().compareTo(x.getName()));
        return files;
    }

    static void load(SettingsScreen screen, File file, Uri uri) {
        Context c = screen.activity;
        screen.<Consumer<SettingsScreen>>file(() -> {
            try (InputStream in = file != null ? new FileInputStream(file) : c.getContentResolver().openInputStream(uri)) {
                if (in != null) return read(c, in);
            } catch (IOException | RuntimeException ignored) {}
            return s -> s.toast("The file could not be read.");
        }, result -> result.accept(screen));
    }

    static Intent picker(Context c) {
        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        ComponentName target = pick.resolveActivity(c.getPackageManager());
        return target == null || target.getPackageName().equals("com.android.tv.frameworkpackagestubs") ? null : pick;
    }

    private static Consumer<SettingsScreen> read(Context c, InputStream in) throws IOException {
        Consumer<SettingsScreen> invalid = screen -> screen.toast("This is not a VLCCraft settings file.");
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        byte[] block = new byte[8192];
        for (int n; (n = in.read(block)) > 0;) {
            raw.write(block, 0, n);
            if (raw.size() > LIMIT) return invalid;
        }
        try {
            JSONObject root = new JSONObject(new String(raw.toByteArray(), StandardCharsets.UTF_8));
            if (!"VLCCraft".equals(root.optString("application")) || root.optInt("version") != 1) return invalid;
            JSONObject values = root.getJSONObject("settings");
            BackupRules rules = rules();
            // Check everything first, so that a broken file changes nothing.
            Map<String,Map<String,Object>> wanted = new TreeMap<>();
            int skipped = 0;
            for (Iterator<String> i = values.keys(); i.hasNext();) {
                String path = i.next();
                int at = path.indexOf('/');
                JSONObject entry = values.getJSONObject(path);
                String file = at <= 0 ? "" : path.substring(0, at), key = path.substring(at + 1);
                if (!rules.allows(file, key)) { skipped++; continue; }
                Object v = typed(entry.getString("type"), entry.get("value"));
                if (!BackupRules.valid(file, key, v)) { skipped++; continue; }
                wanted.computeIfAbsent(file, k -> new LinkedHashMap<>()).put(key, v);
            }
            List<SharedPreferences.Editor> edits = new ArrayList<>();
            int count = 0;
            for (Map.Entry<String,Map<String,Object>> file : wanted.entrySet()) {
                SharedPreferences.Editor edit = c.getSharedPreferences(file.getKey(), Context.MODE_PRIVATE).edit();
                for (Map.Entry<String,Object> e : file.getValue().entrySet()) { put(edit, e.getKey(), e.getValue()); count++; }
                edits.add(edit);
            }
            if (count == 0) return screen -> screen.toast("No settings to restore.");
            String message = count + " settings restored" + (skipped == 0 ? "." : ", " + skipped + " skipped.");
            return screen -> screen.confirm("Restore these settings?", "Restore", () -> {
                for (SharedPreferences.Editor edit : edits) edit.apply();
                EngineOptions.retry(c);
                MessagesPage.apply(c);
                if (!AppSettings.of(c).history()) WatchNext.clear(c);
                screen.toast(message);
                screen.back();
            });
        } catch (JSONException | RuntimeException e) { return invalid; }
    }

    static Object encoded(Object v) { return v instanceof Float ? v.toString() : v; }

    static Object typed(String type, Object raw) {
        // Only floats are serialized as text. Never coerce a JSON object into a string.
        if (type.equals("Float") && raw instanceof String) return Float.valueOf((String) raw);
        return raw.getClass().getSimpleName().equals(type) ? raw : null;
    }

    private static void put(SharedPreferences.Editor edit, String key, Object v) {
        if (v instanceof Boolean) edit.putBoolean(key, (Boolean) v);
        else if (v instanceof Integer) edit.putInt(key, (Integer) v);
        else if (v instanceof Long) edit.putLong(key, (Long) v);
        else if (v instanceof Float) edit.putFloat(key, (Float) v);
        else edit.putString(key, (String) v);
    }

    /** Every setting to its default. History, bookmarks, favourites and playlists stay. */
    static void resetAll(Context c) {
        BackupRules rules = rules();
        for (String file : files()) {
            if (file.equals(EngineOptions.FILE)) { EngineOptions.resetAll(c); continue; }
            SharedPreferences p = c.getSharedPreferences(file, Context.MODE_PRIVATE);
            SharedPreferences.Editor edit = p.edit();
            for (String key : p.getAll().keySet()) if (rules.allows(file, key) && !key.equals("welcomed")) edit.remove(key);
            edit.apply();
        }
        RemoteControl.reset(c);
        MessagesPage.apply(c);
    }
}
