// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.os.ParcelFileDescriptor;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Consumer;
import org.json.*;

/** Online subtitles from OpenSubtitles and TheSubtitleDB with the user's own keys, or from a direct link. */
final class Subtitles {
    private static final String OPEN = "https://api.opensubtitles.com/api/v1/", DB = "https://api.thesubtitledb.org";
    private static final String[] SERVICES = {"OpenSubtitles", "TheSubtitleDB"}, KEYS = {"key://opensubtitles", "key://thesubtitledb"};
    private static final String[] LANGUAGES = {"", "en", "de", "fr", "es", "it", "nl", "pt", "pl", "sv", "da", "no", "fi", "cs", "hu", "ro", "tr", "el", "ru", "uk", "ar", "he", "ja", "ko", "zh"};

    private static final class Found {
        String service, name, language = "", detail = "", id, format = "srt";
        int score;
    }
    private Subtitles() {}

    private static String key(Hub hub, int service) {
        String[] v = Secrets.get(hub.activity, KEYS[service]);
        return v == null ? null : v[1];
    }

    /** done receives a stored subtitle file. Only dialogs are used, so this also works over playback. */
    static void search(Hub hub, Library.Entry media, Consumer<Tracks.Extra> done) {
        String[] rows = {"Search subtitles", "Add from link", keyLabel(hub, 0), keyLabel(hub, 1)};
        Panel.show(hub.activity, "Online subtitles", rows, i -> {
            if (i >= 2) setup(hub, i - 2, () -> search(hub, media, done));
            else if (i == 1) link(hub, done);
            else if (key(hub, 0) == null && key(hub, 1) == null)
                hub.toast("Set up OpenSubtitles or TheSubtitleDB first. Both give out free API keys on their websites.");
            else details(hub, media, done);
        });
    }
    private static String keyLabel(Hub hub, int service) {
        return SERVICES[service] + "   ·   " + (key(hub, service) == null ? "Set up" : "Ready");
    }

    static void setup(Hub hub, int service, Runnable next) {
        Runnable ask = () -> Ask.form(hub.activity, SERVICES[service] + " API key",
            "Create a key in your account at " + (service == 0 ? "opensubtitles.com" : "thesubtitledb.org") + ". It is stored encrypted on this device and sent only to this service.",
            new Ask.Field[]{new Ask.Field("API key", "", Ask.SECRET)}, null, false, "Save",
            v -> v[0].trim().matches("[\\x21-\\x7e]{8,512}") ? null : "Check the key", (v, box) -> {
                if (!Secrets.save(hub.activity, KEYS[service], "", v[0].trim())) hub.toast("Could not save the key");
                next.run();
            }, null);
        if (key(hub, service) == null) { ask.run(); return; }
        Panel.show(hub.activity, SERVICES[service], new String[]{"Change API key", "Remove API key"}, i -> {
            if (i == 0) ask.run();
            else { Secrets.remove(hub.activity, KEYS[service]); next.run(); }
        });
    }

    private static void link(Hub hub, Consumer<Tracks.Extra> done) {
        Ask.text(hub.activity, "Add from link", "Direct link to a subtitle file", "", Ask.URL, "Add", url -> {
            if (!url.matches("(?i)https?://.+") || !Address.valid(url)) { hub.toast("Enter a direct web link."); return; }
            hub.background(() -> {
                Tracks.Extra t = Tracks.store(hub.activity, Web.get(url, null, 16 << 20).body, SubtitleText.base(Address.name(url)));
                return () -> done.accept(t);
            });
        });
    }

    private static String language(String code) {
        return code.isEmpty() ? "All languages" : new Locale(code).getDisplayLanguage();
    }

    private static void details(Hub hub, Library.Entry media, Consumer<Tracks.Extra> done) {
        SubtitleText.Identity id = SubtitleText.identify(media.title);
        String saved = hub.prefs().getString("subtitles", Locale.getDefault().getLanguage());
        int numbers = android.text.InputType.TYPE_CLASS_NUMBER;
        Ask.form(hub.activity, "Search subtitles", "Correct the detected movie or episode for this search.", new Ask.Field[]{
            new Ask.Field("Title", id.title, Ask.TEXT), new Ask.Field("Release year (optional)", id.year < 0 ? "" : "" + id.year, numbers),
            new Ask.Field("Season (for a series)", id.season < 0 ? "" : "" + id.season, numbers), new Ask.Field("Episode (for a series)", id.episode < 0 ? "" : "" + id.episode, numbers)},
            null, false, "Next", v -> v[0].isEmpty() ? "Enter a title" : null, (v, box) -> {
                String[] names = new String[LANGUAGES.length];
                for (int i = 0; i < names.length; i++) names[i] = (LANGUAGES[i].equals(saved) ? "✓  " : "") + language(LANGUAGES[i]);
                Panel.show(hub.activity, "Subtitle language", names, i -> {
                    hub.prefs().edit().putString("subtitles", LANGUAGES[i]).apply();
                    run(hub, media, v, LANGUAGES[i], done);
                });
            }, null);
    }

    private static void run(Hub hub, Library.Entry media, String[] v, String language, Consumer<Tracks.Extra> done) {
        hub.toast("Searching subtitles…");
        hub.background(() -> {
            List<Found> all = new ArrayList<>();
            String problem = null;
            if (key(hub, 0) != null) try { all.addAll(open(hub, media, v, language)); } catch (Hub.Problem e) { problem = SERVICES[0] + ": " + e.getMessage(); }
            if (key(hub, 1) != null) try { all.addAll(database(hub, v, language)); } catch (Hub.Problem e) { problem = SERVICES[1] + ": " + e.getMessage(); }
            if (all.isEmpty()) throw new Hub.Problem(problem != null ? problem : "No subtitles found. Try another title or language.");
            String file = media.title.toLowerCase(Locale.ROOT);
            // Prefer a release with the same tags, for example the same source and resolution.
            for (Found f : all) for (String word : f.name.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+")) if (word.length() > 2 && file.contains(word)) f.score++;
            all.sort(Comparator.comparingInt(f -> -f.score));
            String[] rows = new String[all.size()];
            for (int i = 0; i < rows.length; i++) rows[i] = language(all.get(i).language) + "   ·   " + all.get(i).name + "\n" + all.get(i).service + all.get(i).detail;
            return () -> Panel.show(hub.activity, "Subtitles found   ·   " + rows.length, rows, i -> hub.background(() -> {
                Tracks.Extra t = download(hub, all.get(i));
                return () -> done.accept(t);
            }));
        });
    }

    private static Map<String,String> headers(Hub hub, int service) {
        Map<String,String> h = new LinkedHashMap<>();
        h.put("Accept", "application/json");
        if (service == 0) h.put("Api-Key", key(hub, 0));
        else h.put("Authorization", "Bearer " + key(hub, 1));
        return h;
    }

    private static String number(String s) { return String.valueOf(Integer.parseInt(s)); }

    private static List<Found> open(Hub hub, Library.Entry media, String[] v, String language) throws IOException {
        List<String> queries = new ArrayList<>();
        String hash = null;
        String scheme = media.uri.getScheme();
        if ("file".equals(scheme) || "content".equals(scheme))
            try (ParcelFileDescriptor fd = hub.activity.getContentResolver().openFileDescriptor(media.uri, "r"); FileInputStream in = new FileInputStream(fd.getFileDescriptor())) {
                hash = SubtitleText.hash(in.getChannel());
            } catch (IOException | RuntimeException ignored) {}
        // OpenSubtitles wants sorted, lower-case parameters.
        String text = (v[3].isEmpty() ? "" : "&episode_number=" + number(v[3])) + (language.isEmpty() ? "" : "&languages=" + language)
            + "&query=" + Web.encode(v[0].toLowerCase(Locale.ROOT)) + (v[2].isEmpty() ? "" : "&season_number=" + number(v[2]))
            + (v[1].isEmpty() ? "" : "&year=" + number(v[1]));
        if (hash != null) queries.add((language.isEmpty() ? "" : "languages=" + language + "&") + "moviehash=" + hash);
        queries.add(text.substring(1));
        Map<String,Found> out = new LinkedHashMap<>();
        for (String q : queries) {
            try {
                JSONArray data = new JSONObject(Web.get(OPEN + "subtitles?" + q, headers(hub, 0), 8 << 20).text()).getJSONArray("data");
                for (int i = 0; i < data.length(); i++) {
                    JSONObject a = data.getJSONObject(i).getJSONObject("attributes");
                    JSONArray files = a.optJSONArray("files");
                    for (int k = 0; files != null && k < files.length(); k++) {
                        Found f = new Found();
                        f.service = SERVICES[0];
                        f.id = String.valueOf(files.getJSONObject(k).getLong("file_id"));
                        f.name = a.optString("release", "");
                        if (f.name.isEmpty()) f.name = files.getJSONObject(k).optString("file_name", "Subtitle");
                        f.language = a.isNull("language") ? "" : a.optString("language");
                        boolean match = a.optBoolean("moviehash_match");
                        f.score = (match ? 100 : 0) + (a.optBoolean("from_trusted") ? 1 : 0);
                        f.detail = (match ? "   ·   Exact file match" : "") + (a.optBoolean("hearing_impaired") ? "   ·   SDH" : "")
                            + (a.optBoolean("foreign_parts_only") ? "   ·   Forced" : "") + "   ·   " + a.optInt("download_count") + " downloads";
                        out.putIfAbsent(f.id, f);
                    }
                }
            } catch (JSONException e) { throw new Hub.Problem("The service returned an unexpected answer."); }
        }
        return new ArrayList<>(out.values());
    }

    private static List<Found> database(Hub hub, String[] v, String language) throws IOException {
        boolean series = !v[2].isEmpty() && !v[3].isEmpty();
        String page = (language.isEmpty() ? "" : "lang=" + language + "&") + "limit=50&offset=0&response_class=minimal";
        try {
            Web.Reply r = Web.request(DB + "/v1/by-title?q=" + Web.encode(v[0]) + "&type=" + (series ? "tv" : "movie") + "&" + page, headers(hub, 1), null, 8 << 20);
            if (r.code == 404) return Collections.emptyList();
            if (r.code != 200) throw new Hub.Problem(r.code == 401 || r.code == 403 ? "Check the API key." : "The service answered with error " + r.code + ".");
            JSONObject body = new JSONObject(r.text());
            if (series) {
                String imdb = body.getJSONObject("title").getString("imdb");
                if (!imdb.matches("(tt)?[0-9]{1,12}")) throw new Hub.Problem("The service returned an unexpected answer.");
                r = Web.request(DB + "/v1/by-imdb/" + (imdb.startsWith("tt") ? imdb : "tt" + imdb) + "/season/" + number(v[2]) + "/episode/" + number(v[3]) + "?" + page, headers(hub, 1), null, 8 << 20);
                if (r.code == 404) return Collections.emptyList();
                if (r.code != 200) throw new Hub.Problem("The service answered with error " + r.code + ".");
                body = new JSONObject(r.text());
            }
            List<Found> out = new ArrayList<>();
            JSONArray items = body.getJSONObject("subtitles").getJSONArray("items");
            for (int i = 0; i < items.length(); i++) {
                JSONObject o = items.getJSONObject(i);
                Found f = new Found();
                f.service = SERVICES[1];
                f.id = o.get("id").toString();
                if (!f.id.matches("[0-9]+")) continue;
                f.language = o.optString("language");
                f.format = o.optString("format", "srt");
                f.name = o.isNull("release_name") || o.optString("release_name").isEmpty() ? body.getJSONObject("title").optString("name", "Subtitle") : o.getString("release_name");
                f.detail = (o.optBoolean("hearing_impaired") ? "   ·   SDH" : "") + (o.optBoolean("ai_transcribed") ? "   ·   Machine transcribed" : "");
                out.add(f);
            }
            return out;
        } catch (JSONException e) { throw new Hub.Problem("The service returned an unexpected answer."); }
        catch (Hub.Problem e) { throw e; }
        catch (IOException e) { throw new Hub.Problem("Could not connect."); }
    }

    private static Tracks.Extra download(Hub hub, Found f) throws IOException {
        if (f.service.equals(SERVICES[1])) return Tracks.store(hub.activity, Web.get(DB + "/get/" + f.id, headers(hub, 1), 16 << 20).body, f.name);
        try {
            Map<String,String> h = headers(hub, 0);
            h.put("Content-Type", "application/json");
            Web.Reply r = Web.request(OPEN + "download", h, ("{\"file_id\":" + f.id + ",\"sub_format\":\"srt\"}").getBytes(StandardCharsets.UTF_8), 1 << 20);
            if (r.code == 406) throw new Hub.Problem("Your OpenSubtitles download limit is reached.");
            if (r.code != 200) throw new Hub.Problem("OpenSubtitles refused the download with error " + r.code + ".");
            String link = new JSONObject(r.text()).getString("link");
            if (!link.startsWith("https://")) throw new Hub.Problem("OpenSubtitles returned an invalid link.");
            // The temporary link gets no key.
            return Tracks.store(hub.activity, Web.get(link, null, 16 << 20).body, f.name);
        } catch (JSONException e) { throw new Hub.Problem("OpenSubtitles returned an unexpected answer."); }
    }
}
