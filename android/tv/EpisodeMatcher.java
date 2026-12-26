// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.*;
import java.util.zip.*;

/**
 * In-process version of modules/access/bluray-episodes, with the same rules and data files.
 * Playlist numbers, running times, menu data and paths stay on the device.
 */
final class EpisodeMatcher {
    /** One bounded HTTPS request. Null on any failure. */
    interface Fetch { Object get(String url, String token); }

    private static final class Episode {
        final String name;
        final int seconds;
        Episode(String name, int seconds) { this.name = name; this.seconds = seconds; }
    }

    static final class Season {
        final String title;
        final int season, disc;
        Season(String title, int season, int disc) { this.title = title; this.season = season; this.disc = disc; }
    }

    private static final class Ambiguous extends Exception {}

    private static final Pattern SEASON = Pattern.compile("^(.+?)\\s+(?:season|series|sesong|staffel|saison|temporada|s)"
        + "\\s*([0-9]{1,3})(?:\\s*(?:disc|disk|bd|plate|d)\\s*([0-9]{1,3}))?(?:\\s+(?:uhd|blu ray|4k|b[0-9]{1,3}))*\\s*$",
        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final List<String> NUMBERS = Arrays.asList(("one two three four five six seven eight nine ten eleven "
        + "twelve thirteen fourteen fifteen sixteen seventeen eighteen nineteen twenty").split(" "));
    private static final int JAR = 2097152, CLASS = 524288;

    private final String extras, index;
    private final Fetch fetch;
    private final String token;

    /** Pass a null fetch to stay offline. The two texts are the desktop's TSV files. */
    EpisodeMatcher(String extras, String index, Fetch fetch, String token) {
        this.extras = extras;
        this.index = index;
        this.fetch = fetch;
        this.token = token == null || token.isEmpty() ? null : token;
    }

    /** Names by playlist number. Empty without a confident match. */
    Map<Integer, String> names(String label, DiscSource source, Map<Integer, Integer> playlists) {
        Map<Integer, String> none = Collections.emptyMap();
        if (label.isEmpty() || playlists.size() < 2 || playlists.size() > 128) return none;
        TreeMap<Integer, Integer> lists = new TreeMap<>(playlists);
        Season season = season(label);
        if (season == null) {
            Map<Integer, String> names = reviewedExtras(label, lists);
            return names.isEmpty() && fetch != null ? movie(label, lists) : names;
        }
        lists.values().removeIf(seconds -> seconds < 600);
        Map<Integer, String> names = reviewedSeason(season, lists);
        if (names != null) return names;
        if (fetch == null || lists.size() < 2 || lists.size() > 32) return none;
        try {
            List<Integer> menu = menu(source);
            List<TreeMap<Integer, Episode>> books = sources(season);
            names = books == null ? null : mapping(lists, menu, season, books);
        } catch (Ambiguous conflicting) {
            return none;
        }
        return names == null ? none : names;
    }

    private static int bytes(String s) { return s.getBytes(StandardCharsets.UTF_8).length; }
    private static boolean control(String s) { return s.codePoints().anyMatch(Character::isISOControl); }

    static Season season(String label) {
        if (bytes(label) > 256 || label.matches("(?s).*[/\\\\:].*") || control(label)) return null;
        Matcher m = SEASON.matcher(label.replace('_', ' ').replace('.', ' ').replace('-', ' ').trim());
        if (!m.matches()) return null;
        String title = m.group(1).trim().replaceAll("\\s+", " ");
        // MKVCraft's abbreviated volume ID. The trailing B number identifies a release.
        if (title.equalsIgnoreCase("GOTUHD")) title = "Game of Thrones";
        int season = Integer.parseInt(m.group(2));
        int disc = m.group(3) == null ? 0 : Integer.parseInt(m.group(3));
        return season > 0 && !title.isEmpty() ? new Season(title, season, disc) : null;
    }

    static String normalized(String s) {
        StringBuilder out = new StringBuilder();
        s.codePoints().filter(c -> {
            int type = Character.getType(c);
            return Character.isAlphabetic(c) || type == Character.DECIMAL_DIGIT_NUMBER
                || type == Character.LETTER_NUMBER || type == Character.OTHER_NUMBER;
        }).forEach(c -> out.append(new String(Character.toChars(c)).toLowerCase(Locale.ROOT)));
        return out.toString();
    }

    private static int number(String word) {
        int spelled = NUMBERS.indexOf(word.toLowerCase(Locale.ROOT));
        if (spelled >= 0) return spelled + 1;
        if (!word.matches("[0-9]{1,6}")) return 0;
        int value = Integer.parseInt(word);
        return value <= 999 ? value : 0;
    }

    /** Checks headings and play actions in a class file. Never loads or runs disc code. */
    static List<Integer> actions(byte[] data) {
        if (data.length < 4 || DiscInfo.u32(data, 0) != 0xcafebabeL) return null;
        TreeSet<Integer> play = new TreeSet<>(), headings = new TreeSet<>();
        for (int i = 0; i + 3 <= data.length; i++) {
            int size = data[i + 2] & 0xff;
            if (data[i] != 1 || data[i + 1] != 0 || size < 9 || size > 40 || i + 3 + size > data.length) continue;
            if (data[i + 3] != 'P' && data[i + 3] != 'E') continue;
            String s = new String(data, i + 3, size, StandardCharsets.ISO_8859_1);
            int n = s.startsWith("Play Episode ") ? number(s.substring(13)) : 0;
            if (n > 0) play.add(n);
            n = s.startsWith("Episode ") && s.endsWith(":") ? number(s.substring(8, s.length() - 1)) : 0;
            if (n > 0) headings.add(n);
        }
        return play.size() >= 2 && play.equals(headings) ? new ArrayList<>(play) : null;
    }

    private static byte[] part(InputStream in, int limit) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] block = new byte[16384];
        int n;
        while (out.size() < limit && (n = in.read(block, 0, Math.min(block.length, limit - out.size()))) > 0)
            out.write(block, 0, n);
        return out.toByteArray();
    }

    private static List<Integer> menu(DiscSource source) throws Ambiguous {
        List<String> jars = new ArrayList<>();
        for (String name : source.list("BDMV/JAR")) if (name.matches("[0-9]{5}\\.jar")) jars.add(name);
        jars.sort(Comparator.comparing((String s) -> !s.equals("00001.jar")).thenComparing(s -> s));
        List<Integer> answer = null;
        int budget = 8 * 1024 * 1024;
        for (String jar : jars.subList(0, Math.min(8, jars.size()))) {
            byte[] raw = source.read("BDMV/JAR/" + jar, JAR);
            if (raw == null) continue;
            try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(raw))) {
                ZipEntry entry;
                for (int i = 0; i < 2048 && (entry = zip.getNextEntry()) != null; i++) {
                    if (!entry.getName().endsWith(".class") || entry.getSize() > CLASS) continue;
                    if (budget == 0) throw new Ambiguous();
                    byte[] data = part(zip, Math.min(budget, CLASS + 1));
                    budget -= data.length;
                    if (data.length > CLASS) continue;
                    List<Integer> numbers = actions(data);
                    if (numbers == null) continue;
                    if (answer != null && !answer.equals(numbers)) throw new Ambiguous();
                    answer = numbers;
                }
            } catch (IOException | IllegalArgumentException damaged) {
                // Another archive can still hold the menu.
            }
        }
        return answer;
    }

    private static TreeMap<Integer, Episode> catalog(Object rows, int season, String seasonKey, String episodeKey) {
        if (Json.list(rows) == null) return null;
        TreeMap<Integer, Episode> out = new TreeMap<>();
        for (Object row : Json.list(rows)) {
            long n = Json.whole(Json.get(row, episodeKey));
            if (Json.whole(Json.get(row, seasonKey)) != season || n < 1 || n > 999) continue;
            String name = Json.string(Json.get(row, "name"));
            if (name == null) return null;
            name = name.trim();
            if (name.isEmpty() || bytes(name) > 220 || control(name)) return null;
            int minutes = (int) Math.min(999, Math.max(0, Json.whole(Json.get(row, "runtime"))));
            if (out.put((int) n, new Episode(name, minutes * 60)) != null) return null;
        }
        return out.isEmpty() ? null : out;
    }

    private static String encode(String value, boolean all) {
        StringBuilder out = new StringBuilder();
        for (byte b : value.getBytes(StandardCharsets.UTF_8)) {
            char c = (char) (b & 0xff);
            if (!all && (c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || "-._~".indexOf(c) >= 0))
                out.append(c);
            else out.append(String.format(Locale.ROOT, "%%%02X", (int) c));
        }
        return out.toString();
    }

    private List<TreeMap<Integer, Episode>> sources(Season season) {
        String key = normalized(season.title);
        if (key.isEmpty()) return null;
        List<?> hits = Json.list(fetch.get("https://api.tvmaze.com/search/shows?q=" + encode(season.title, true), null));
        if (hits == null) return null;
        Object show = null;
        for (Object hit : hits) {
            Object candidate = Json.get(hit, "show");
            String name = Json.string(Json.get(candidate, "name"));
            if (name == null || !normalized(name).equals(key)) continue;
            if (show != null) return null;
            show = candidate;
        }
        long id = Json.whole(Json.get(show, "id"));
        if (id < 0) return null;
        List<TreeMap<Integer, Episode>> books = new ArrayList<>();
        add(books, catalog(fetch.get("https://api.tvmaze.com/shows/" + id + "/episodes", null),
            season.season, "season", "number"));
        String imdb = Json.string(Json.get(show, "externals", "imdb"));
        if (imdb == null || !imdb.matches("tt[0-9]{7,12}")) return books;
        Object meta = Json.get(fetch.get("https://v3-cinemeta.strem.io/meta/series/" + imdb + ".json", null), "meta");
        String name = Json.string(Json.get(meta, "name"));
        if (imdb.equals(Json.get(meta, "id")) && name != null && normalized(name).equals(key))
            add(books, catalog(Json.get(meta, "videos"), season.season, "season", "episode"));
        if (token != null) {
            List<?> found = Json.list(Json.get(fetch.get("https://api.themoviedb.org/3/find/" + imdb
                + "?external_source=imdb_id", token), "tv_results"));
            if (found != null && found.size() == 1) {
                long show2 = Json.whole(Json.get(found.get(0), "id"));
                if (show2 < 0) return null;
                add(books, catalog(Json.get(fetch.get("https://api.themoviedb.org/3/tv/" + show2 + "/season/"
                    + season.season, token), "episodes"), season.season, "season_number", "episode_number"));
            }
        }
        return books;
    }

    private static void add(List<TreeMap<Integer, Episode>> books, TreeMap<Integer, Episode> book) {
        if (book != null) books.add(book);
    }

    private static boolean consecutive(List<Integer> numbers) {
        for (int i = 1; i < numbers.size(); i++) if (numbers.get(i) != numbers.get(i - 1) + 1) return false;
        return true;
    }

    private static Map<Integer, String> mapping(TreeMap<Integer, Integer> lists, List<Integer> menu, Season season,
                                                List<TreeMap<Integer, Episode>> books) {
        if (books.isEmpty()) return null;
        TreeMap<Integer, Episode> base = books.get(0);
        if (menu != null) {
            if (menu.size() != lists.size()) {
                lists.keySet().removeIf(id -> id < 800 || id >= 900);
                if (lists.size() != menu.size()) return null;
            }
            if (!consecutive(menu)) return null;
        }
        List<Integer> ids = new ArrayList<>(lists.keySet());
        if (ids.size() < 2 || !consecutive(ids)) return null;
        // Uniform scheduled time slots are not disc runtimes.
        List<Boolean> varied = new ArrayList<>();
        for (TreeMap<Integer, Episode> book : books)
            varied.add(book.values().stream().mapToInt(e -> e.seconds).filter(t -> t > 0).distinct().count() > 1);
        List<int[]> candidates = new ArrayList<>();
        candidate:
        for (int start : base.keySet()) {
            if (menu != null ? menu.get(0) != start : season.disc == 1 && start != 1 || season.disc > 1 && start == 1)
                continue;
            int low = 0, high = 0;
            for (int i = 0; i < ids.size(); i++) {
                Episode reference = base.get(start + i);
                if (reference == null) continue candidate;
                int agree = 0, nearest = Integer.MAX_VALUE, farthest = 0;
                for (int b = 0; b < books.size(); b++) {
                    Episode other = books.get(b).get(start + i);
                    if (other == null) continue;
                    if (!normalized(other.name).equals(normalized(reference.name))) continue candidate;
                    agree++;
                    if (!varied.get(b) || other.seconds == 0) continue;
                    int difference = Math.abs(other.seconds - lists.get(ids.get(i)));
                    if (difference > 120) continue candidate;
                    nearest = Math.min(nearest, difference);
                    farthest = Math.max(farthest, difference);
                }
                if (menu == null && (agree < 2 || nearest == Integer.MAX_VALUE)) continue candidate;
                if (nearest != Integer.MAX_VALUE) { low += nearest; high += farthest; }
            }
            candidates.add(new int[]{low, high, start});
        }
        // Even the winner's worst score must beat every rival's best by 90 seconds.
        candidates.sort((a, b) -> Arrays.compare(a, b));
        if (candidates.isEmpty() || candidates.size() > 1 && candidates.get(1)[0] < candidates.get(0)[1] + 90) return null;
        Map<Integer, String> names = new TreeMap<>();
        for (int i = 0; i < ids.size(); i++) {
            int n = candidates.get(0)[2] + i;
            names.put(ids.get(i), episode(season.season, n, base.get(n).name));
        }
        return names;
    }

    private static String episode(int season, int number, String name) {
        return String.format(Locale.ROOT, "S%02dE%02d · %s", season, number, name);
    }

    private Map<Integer, String> reviewedExtras(String label, Map<Integer, Integer> lists) {
        Map<Integer, String> names = new TreeMap<>();
        String key = normalized(label);
        for (String row : extras.split("\n")) {
            String[] f = row.split("\t");
            if (row.startsWith("#") || f.length != 6 || !f[0].equals(key)) continue;
            int id = Integer.parseInt(f[3]);
            if (Integer.valueOf(f[2]).equals(lists.get(Integer.valueOf(f[1]))) && Integer.valueOf(f[4]).equals(lists.get(id)))
                names.put(id, f[5]);
        }
        return names;
    }

    /** Checked against the disc itself. Durations include the eight-second lead-ins. */
    private static Map<Integer, String> reviewedSeason(Season season, Map<Integer, Integer> lists) {
        if (!season.title.equalsIgnoreCase("Game of Thrones") || season.season != 1 || season.disc != 3) return null;
        int[][] rows = {{800, 3470, 7}, {801, 3491, 8}, {802, 3379, 9}};
        String[] titles = {"You Win or You Die", "The Pointy End", "Baelor"};
        Map<Integer, String> names = new TreeMap<>();
        for (int i = 0; i < rows.length; i++) {
            if (!Integer.valueOf(rows[i][1]).equals(lists.get(rows[i][0]))) return null;
            names.put(rows[i][0], episode(1, rows[i][2], titles[i]));
        }
        return names;
    }

    // Bonus labels from TheDiscDb. Only paths in the bundled index leave the device.
    private List<String> movieFiles(String label) {
        if (bytes(label) > 256 || control(label)) return null;
        String key = normalized(label);
        String[] rows = index.split("\n");
        List<String> found = new ArrayList<>();
        String matched = null;
        for (int i = 1; i < rows.length; i++) {
            String[] f = rows[i].split("\t");
            int year = f[0].lastIndexOf(" (");
            if (f.length < 3 || year < 0 || !f[0].endsWith(")")) continue;
            String title = normalized(f[0].substring(0, year));
            if (title.isEmpty() || !key.equals(title)
                    && !key.equals(title + f[0].substring(year + 2, f[0].length() - 1))) continue;
            // An unqualified remake title must not select an arbitrary year.
            if (matched != null && !matched.equals(f[0])) return null;
            matched = f[0];
            for (String disc : f[2].split(",")) {
                if (found.size() >= 6) return null;
                found.add("https://raw.githubusercontent.com/TheDiscDb/data/" + rows[0].trim() + "/data/movie/"
                    + encode(f[0], false) + "/" + encode(f[1], false) + "/disc" + disc.trim() + ".json");
            }
        }
        return found;
    }

    private static int seconds(String value) {
        if (value == null || !value.matches("[0-9]{1,2}:[0-9]{1,2}:[0-9]{1,2}")) return -1;
        String[] f = value.split(":");
        int m = Integer.parseInt(f[1]), s = Integer.parseInt(f[2]);
        return m >= 60 || s >= 60 ? -1 : Integer.parseInt(f[0]) * 3600 + m * 60 + s;
    }

    private static boolean safe(String name) {
        return name != null && !name.trim().isEmpty() && bytes(name) <= 220 && !name.contains(" | ")
            && name.codePoints().noneMatch(c -> Character.isISOControl(c) || c == '<' || c == '>' || c == 0x61c
                || c >= 0x200b && c <= 0x200f || c >= 0x2028 && c <= 0x202e || c >= 0x2060 && c <= 0x206f || c == 0xfeff);
    }

    private static Map<Integer, String> disc(Object disc, Map<Integer, Integer> lists) {
        List<?> titles = Json.list(Json.get(disc, "Titles"));
        if (titles == null) return null;
        Set<Integer> matched = new HashSet<>();
        Map<Integer, String> labels = new TreeMap<>();
        boolean feature = false;
        for (Object entry : titles) {
            String file = Json.string(Json.get(entry, "SourceFile"));
            // Do not conflate raw clips or individual angles with playlists.
            if (file == null || !file.matches("[0-9]{5}\\.mpls")) continue;
            int id = Integer.parseInt(file.substring(0, 5));
            Integer length = lists.get(id);
            if (length == null) continue;
            int duration = seconds(Json.string(Json.get(entry, "Duration")));
            if (duration < 0 || Math.abs(duration - length) > 1 || !matched.add(id)) return null;
            feature |= length >= 600;
            String name = Json.string(Json.get(entry, "Item", "Title"));
            if ("Extra".equals(Json.get(entry, "Item", "Type")) && safe(name)) labels.put(id, name.trim());
        }
        return matched.size() >= 3 && feature ? labels : null;
    }

    private Map<Integer, String> movie(String label, Map<Integer, Integer> lists) {
        Map<Integer, String> none = Collections.emptyMap(), result = null;
        if (lists.size() < 3 || lists.values().stream().noneMatch(s -> s >= 600)) return none;
        List<String> files = movieFiles(label);
        if (files == null) return none;
        for (String url : files) {
            Object disc = fetch.get(url, null);
            if (disc == null) return none;
            Map<Integer, String> labels = disc(disc, lists);
            if (labels == null) continue;
            if (result != null && !result.equals(labels)) return none;
            result = labels;
        }
        return result == null ? none : result;
    }
}
