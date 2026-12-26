// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;
import android.content.*;
import android.text.InputType;
import android.widget.EditText;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Reviewed names on the device first, then the automatic matcher. The internet lookup is opt-in. */
final class DiscNames {
    private static final String ONLINE = "names", TOKEN = "tmdb";
    static final String FILE = "bluray-episodes.tsv";
    private DiscNames() {}

    private static SharedPreferences settings(Context c) { return c.getSharedPreferences("disc", Context.MODE_PRIVATE); }
    static boolean online(Context c) { return settings(c).getBoolean(ONLINE, false); }

    static void show(Activity a, Runnable changed) {
        String[] rows = {"From the disc only", "From the disc and the internet",
            settings(a).getString(TOKEN, "").isEmpty() ? "Add a TMDB read token  ·  Optional" : "Change or remove the TMDB read token"};
        rows[online(a) ? 1 : 0] = "✓  " + rows[online(a) ? 1 : 0];
        Panel.showAt(a, "Episode and bonus names", rows, online(a) ? 1 : 0, i -> {
            if (i == 2) { token(a, changed); return; }
            if (i == 0) { settings(a).edit().putBoolean(ONLINE, false).apply(); changed.run(); return; }
            Ask.confirm(a, "Look up names online?",
                "TVmaze, Cinemeta or GitHub may receive the disc title or series ID. "
                + "With a token, TMDB also receives the series ID. Files, playlists and running times stay here.", "Allow", () -> {
                settings(a).edit().putBoolean(ONLINE, true).apply();
                changed.run();
            });
        });
    }

    private static void token(Activity a, Runnable changed) {
        EditText input = new EditText(a);
        input.setSingleLine();
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        new android.app.AlertDialog.Builder(a).setTitle("TMDB read token").setView(input)
            .setMessage("Stored on this device and sent only to TMDB. Leave empty to remove it.")
            .setNegativeButton("Cancel", null).setPositiveButton("Save", (d, w) -> {
                settings(a).edit().putString(TOKEN, input.getText().toString().trim()).apply();
                changed.run();
            }).show();
    }

    private static File file(Context c) {
        File dir = c.getExternalFilesDir(null);
        return new File(dir == null ? c.getFilesDir() : dir, FILE);
    }

    /** A disc without a printed name is known by its content. */
    private static String key(DiscInfo info, DiscInfo.Title title) {
        return (info.label.isEmpty() ? info.id : info.label) + "\t" + info.file(title) + "\t" + title.ms / 1000;
    }

    /** The desktop's line format: disc name, playlist, seconds and label. */
    static Map<Integer, String> reviewed(Reader input, DiscInfo info) throws IOException {
        Map<String, Integer> wanted = new HashMap<>();
        for (DiscInfo.Title title : info.titles)
            wanted.put(key(info, title), title.key);
        Map<Integer, String> names = new HashMap<>();
        BufferedReader lines = new BufferedReader(input);
        String line;
        for (int row = 0; row < 4096 && (line = lines.readLine()) != null; row++) {
            int split = line.lastIndexOf('\t');
            if (split < 0 || line.length() > 1024) continue;
            Integer key = wanted.get(line.substring(0, split));
            String name = line.substring(split + 1);
            if (key != null && !name.isEmpty() && name.getBytes(StandardCharsets.UTF_8).length <= 256)
                names.putIfAbsent(key, name);
        }
        return names;
    }

    private static Map<Integer, String> reviewed(Context c, DiscInfo info) {
        try (Reader in = new InputStreamReader(new FileInputStream(file(c)), StandardCharsets.UTF_8)) {
            return reviewed(in, info);
        } catch (IOException missing) {
            return Collections.emptyMap();
        }
    }

    /** Replace or remove the reviewed name of one title. Other lines stay as they are. */
    static synchronized boolean save(Context c, DiscInfo info, DiscInfo.Title title, String name) {
        File file = file(c), next = new File(file.getPath() + ".new");
        String key = key(info, title) + "\t";
        String clean = name.replaceAll("\\p{Cntrl}+", " ").trim();
        StringBuilder out = new StringBuilder();
        if (!clean.isEmpty()) out.append(key).append(clean).append('\n');
        try {
            if (file.isFile())
                for (String line : new String(java.nio.file.Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8).split("\r?\n"))
                    if (!line.isEmpty() && !line.startsWith(key)) out.append(line).append('\n');
            java.nio.file.Files.write(next.toPath(), out.toString().getBytes(StandardCharsets.UTF_8));
            return next.renameTo(file);
        } catch (IOException e) {
            return false;
        }
    }

    private static String asset(Context c, String name) throws IOException {
        try (InputStream in = c.getAssets().open(name)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] block = new byte[16384];
            for (int n; (n = in.read(block)) > 0;) out.write(block, 0, n);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    /** Worker only. Fills in names for info.titles. */
    static void apply(Context c, DiscInfo info, DiscSource source, java.util.function.BooleanSupplier cancelled) {
        Map<Integer, String> names = new HashMap<>();
        if (info.bluray && !info.label.isEmpty()) try {
            long deadline = System.nanoTime() + 18_000_000_000L;
            EpisodeMatcher.Fetch fetch = !online(c) ? null : (url, token) ->
                cancelled.getAsBoolean() || System.nanoTime() > deadline ? null : get(url, token);
            names.putAll(new EpisodeMatcher(asset(c, "movie_extras.tsv"), asset(c, "movie_index.tsv"), fetch,
                settings(c).getString(TOKEN, "")).names(info.label, source, DiscInfo.lengths(info.titles)));
        } catch (IOException | RuntimeException unavailable) {
            android.util.Log.w("VLCCraft", "Disc names unavailable");
        }
        names.putAll(reviewed(c, info));
        for (DiscInfo.Title title : info.titles) title.name = names.get(title.key);
    }

    private static Object get(String url, String token) {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(url).openConnection();
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(5000);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestProperty("User-Agent", "VLCCraft/1.0");
            if (token != null) connection.setRequestProperty("Authorization", "Bearer " + token);
            if (connection.getResponseCode() != 200) return null;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (InputStream in = connection.getInputStream()) {
                byte[] block = new byte[16384];
                for (int n; (n = in.read(block)) > 0;) {
                    out.write(block, 0, n);
                    if (out.size() > 4 << 20) return null;
                }
            }
            return Json.parse(new String(out.toByteArray(), StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException offline) {
            return null;
        } finally {
            if (connection != null) connection.disconnect();
        }
    }
}
