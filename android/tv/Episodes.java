// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.IOException;
import java.util.*;
import org.json.*;

/** Episode titles from TVmaze, asked for by the user and then kept on the device. */
final class Episodes {
    /** Changed by tests on the emulator only. */
    static final String API = "https://api.tvmaze.com";
    private Episodes() {}
    private static final Map<String,Map<String,String>> loaded = new HashMap<>();

    private static SharedPreferences store(Context c) { return c.getSharedPreferences("episode_titles", Context.MODE_PRIVATE); }
    private static String key(String series) { return series.toLowerCase(Locale.ROOT); }

    static synchronized String title(Context c, String series, int season, int episode) {
        if (series == null) return null;
        Map<String,String> titles = loaded.computeIfAbsent(key(series), k -> {
            Map<String,String> out = new HashMap<>();
            try {
                JSONObject o = new JSONObject(store(c).getString(k, "{}"));
                for (Iterator<String> i = o.keys(); i.hasNext(); ) { String id = i.next(); out.put(id, o.getString(id)); }
            } catch (JSONException ignored) {}
            return out;
        });
        return titles.get(season + "x" + episode);
    }

    static JSONObject parse(String body) throws JSONException {
        JSONObject out = new JSONObject();
        JSONArray rows = new JSONArray(body);
        for (int i = 0; i < rows.length(); i++) {
            JSONObject e = rows.getJSONObject(i);
            if (e.isNull("number") || e.isNull("name")) continue;
            out.put(e.getInt("season") + "x" + e.getInt("number"), e.getString("name"));
        }
        return out;
    }

    /** Search, let the user confirm the show, then store its titles. */
    static void fetch(Hub hub, String series) {
        Ask.text(hub.activity, "Find this show on TVmaze", "Show name", series, Ask.TEXT, "Search", query -> hub.background(() -> {
            try {
                JSONArray found = new JSONArray(Web.get(API + "/search/shows?q=" + Web.encode(query), null, 4 << 20).text());
                List<Integer> ids = new ArrayList<>();
                List<String> names = new ArrayList<>();
                for (int i = 0; i < found.length() && i < 20; i++) {
                    JSONObject show = found.getJSONObject(i).getJSONObject("show");
                    ids.add(show.getInt("id"));
                    String year = show.isNull("premiered") ? "" : show.getString("premiered");
                    names.add(show.getString("name") + (year.length() >= 4 ? "   ·   " + year.substring(0, 4) : ""));
                }
                return () -> {
                    if (ids.isEmpty()) { hub.toast("No show found. Try another name."); return; }
                    Panel.show(hub.activity, "Choose the show", names.toArray(new String[0]), i -> load(hub, series, ids.get(i)));
                };
            } catch (JSONException e) { throw new Hub.Problem("TVmaze returned an unexpected answer."); }
        }));
    }

    private static void load(Hub hub, String series, int id) {
        hub.background(() -> {
            JSONObject titles;
            try { titles = parse(Web.get(API + "/shows/" + id + "/episodes", null, 8 << 20).text()); }
            catch (JSONException e) { throw new Hub.Problem("TVmaze returned an unexpected answer."); }
            store(hub.activity).edit().putString(key(series), titles.toString()).apply();
            synchronized (Episodes.class) { loaded.remove(key(series)); }
            return () -> { hub.toast("Saved " + titles.length() + " episode titles from TVmaze"); hub.reload(); };
        });
    }
}
