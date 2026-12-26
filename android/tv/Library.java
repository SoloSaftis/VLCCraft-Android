// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentUris;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import java.util.*;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Each queue is a snapshot of the currently filtered MediaStore collection. */
final class Library {
    static final class Entry {
        public final Uri uri;
        public final String title;
        public final boolean music;
        private final String display, detail, series, folder;
        private final int progress;
        private final String resume;
        private final int season, episodeNumber;
        private static final Pattern EPISODE = Pattern.compile(
            "(?i)(?:^|[ ._\\-])(?:S(?:eason)?[ ._]*([0-9]{1,2})[ ._\\-]*E(?:pisode)?[ ._]*([0-9]{1,3})"
            + "|([0-9]{1,2})x([0-9]{2,3}))(?=$|[ ._\\-])");

        private static String clean(String s) {
            return s.replaceAll("[._ ]+", " ").replaceAll("^[ -]+|[ -]+$", "");
        }

        public Entry(Uri uri, String title, boolean music) {
            this(uri, title, music, null, 0, 0);
        }

        private Entry(Uri uri, String title, boolean music, String folder, long duration, long position) {
            this.folder = folder;
            // Match TV's seek policy. A completed or restarted video has no saved position.
            if (!music && position >= 5000 && duration > 10000 && position < duration - 5000) {
                progress = Math.max(1, (int)(100.0 * position / duration));
                resume = "Resume " + clock(position) + " / " + clock(duration) + "   ·   " + progress + "%";
            } else {
                progress = 0;
                resume = "";
            }
            this.uri = uri;
            this.title = title;
            this.music = music;
            Matcher ep = EPISODE.matcher(title);
            if (!music && ep.find()) {
                series = clean(title.substring(0, ep.start()));
                int group = ep.group(1) == null ? 3 : 1;
                season = Integer.parseInt(ep.group(group));
                episodeNumber = Integer.parseInt(ep.group(group + 1));
                String episode = clean(title.substring(ep.end()).replaceFirst("\\.[A-Za-z0-9]{2,5}$", ""));
                display = series.isEmpty() ? (episode.isEmpty() ? title : episode) : series;
                detail = "Season " + season + "   ·   Episode " + episodeNumber
                       + (series.isEmpty() || episode.isEmpty() ? "" : "   ·   " + episode);
            } else {
                series = null;
                season = episodeNumber = -1;
                int split = music ? title.indexOf("   ·   ") : -1;
                display = split < 0 ? title : title.substring(0, split);
                detail = split < 0 ? "" : title.substring(split + 7);
            }
        }

        private static String clock(long ms) {
            long sec = ms / 1000;
            return String.format(Locale.ROOT,"%d:%02d:%02d",sec/3600,sec/60%60,sec%60);
        }

        private boolean matches(String needle) {
            return needle.isEmpty() || title.toLowerCase(Locale.ROOT).contains(needle)
                || (!detail.isEmpty() && (display + " " + detail).toLowerCase(Locale.ROOT).contains(needle));
        }
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("library", Context.MODE_PRIVATE);
    }

    static boolean favourite(Context c, Entry entry) {
        return prefs(c).getStringSet("stars", Collections.emptySet()).contains(entry.uri.toString());
    }

    static boolean toggleFavourite(Context c, Entry entry) {
        SharedPreferences p = prefs(c);
        Set<String> stars = new HashSet<>(p.getStringSet("stars", Collections.emptySet()));
        String key = entry.uri.toString();
        boolean added = stars.add(key);
        if (!added) stars.remove(key);
        p.edit().putStringSet("stars", stars).apply();
        return added;
    }

    private static List<String> history(SharedPreferences p, boolean music) {
        String saved = p.getString(music ? "music" : "videos", "");
        return new ArrayList<>(Arrays.asList(TextUtils.split(saved, "\n")));
    }

    static void recent(Context c, Entry entry) {
        // Only indexed entries can be reopened here. Never store temporary document grants.
        if (!MediaStore.AUTHORITY.equals(entry.uri.getAuthority())) return;
        SharedPreferences p = prefs(c);
        List<String> ids = history(p, entry.music);
        ids.remove(entry.uri.toString());
        ids.add(0, entry.uri.toString());
        if (ids.size() > 50) ids.remove(ids.size() - 1);
        p.edit().putString(entry.music ? "music" : "videos", TextUtils.join("\n", ids)).apply();
    }

    // Hold only lightweight, one-use browser state while playback owns the activity.
    // No view, queue or activity is retained by a value in this map.
    private static final WeakHashMap<Activity, ReturnPoint[]> returns = new WeakHashMap<>();
    private static final class ReturnPoint {
        final Uri uri;
        final int mode, order, season;
        final String query, series, folder;

        ReturnPoint(Library browser, Uri uri) {
            this.uri = uri;
            mode = browser.mode;
            order = browser.order;
            season = browser.selectedSeason;
            query = browser.query;
            series = browser.selectedSeries;
            folder = browser.selectedFolder;
        }
    }

    private final Activity a;
    private final FrameLayout root;
    private final boolean music;
    private final Executor worker;
    private final BooleanSupplier valid;
    private final BiConsumer<List<Entry>, Integer> play;
    private final Consumer<String> home;
    private final LinearLayout page, tools;
    private final boolean touch;
    private final ListView list;
    private final TextView heading, status;
    private View lastTool;
    private int heldRow = -1;
    private final TextView[] filters = new TextView[3];
    private final TextView sort, search, seriesButton, folderButton;
    private final Map<String, Integer> folderIndex = new TreeMap<>();
    private String selectedFolder;
    private final Map<String, SortedMap<Integer, Integer>> seriesIndex =
            new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    private String selectedSeries;
    private int selectedSeason = -1;
    private final List<Entry> entries = new ArrayList<>();
    private List<Entry> displayed;
    private int mode, order, revision;
    private String query = "";
    private static final String[] SORTS = {"Title A–Z", "Title Z–A", "Newest"};

    static void show(Activity a, FrameLayout root, boolean music, Executor worker,
                     BooleanSupplier valid, BiConsumer<List<Entry>, Integer> play, Consumer<String> home) {
        new Library(a, root, music, worker, valid, play, home).load();
    }

    private int dp(int n) { return Math.round(n * a.getResources().getDisplayMetrics().density); }

    private TextView label(String title, int size) {
        TextView v = new TextView(a);
        v.setText(title);
        v.setTextSize(size);
        v.setSingleLine();
        v.setEllipsize(TextUtils.TruncateAt.END);
        v.setTextColor(Theme.p.text);
        v.setGravity(Gravity.CENTER_VERTICAL);
        return v;
    }

    private void styleButton(TextView v, boolean focused) {
        boolean active = v.isActivated();
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(focused ? Theme.p.accent : active ? Theme.p.selected : Theme.p.field);
        shape.setCornerRadius(dp(9));
        if (focused || active) shape.setStroke(dp(focused ? 2 : 1), focused ? Theme.p.onAccent : Theme.p.accent);
        v.setBackground(shape);
        v.setTextColor(focused ? Theme.p.onAccent : active ? Theme.p.accent : Theme.p.text);
    }

    private TextView button(String title, Runnable run) {
        TextView v = label(title, 15);
        v.setFocusable(true);
        v.setGravity(Gravity.CENTER);
        v.setOnClickListener(view -> run.run());
        v.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        v.setOnFocusChangeListener((view, focused) -> {
            if (focused) lastTool = view;
            styleButton(v, focused);
        });
        v.setOnKeyListener((view, key, event) -> {
            if (key != KeyEvent.KEYCODE_DPAD_DOWN || list.getCount() == 0) return false;
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                list.requestFocus();
                if (heldRow >= 0) list.setSelection(Math.min(heldRow,list.getCount()-1));
                heldRow = -1;
            }
            return true;
        });
        styleButton(v, false);
        if (touch) v.setPadding(dp(16),0,dp(16),0);
        LinearLayout.LayoutParams lp = touch
            ? new LinearLayout.LayoutParams(-2,dp(48))
            : new LinearLayout.LayoutParams(0,dp(42),1f);
        lp.setMarginEnd(dp(6));
        tools.addView(v, lp);
        return v;
    }

    static void addBack(LinearLayout header, Runnable action) {
        TextView back = new TextView(header.getContext());
        back.setText("←  Back");
        back.setTextSize(16);
        back.setTextColor(Theme.p.accent);
        back.setGravity(Gravity.CENTER);
        back.setOnClickListener(v -> action.run());
        back.setFocusable(false);
        header.addView(back, Math.round(96 * back.getResources().getDisplayMetrics().density), -1);
    }

    private Library(Activity a, FrameLayout root, boolean music, Executor worker, BooleanSupplier valid,
                    BiConsumer<List<Entry>, Integer> play, Consumer<String> home) {
        this.a = a;
        this.root = root;
        this.music = music;
        this.worker = worker;
        this.valid = valid;
        this.play = play;
        this.home = home;
        page = new LinearLayout(a);
        page.setOrientation(LinearLayout.VERTICAL);
        touch = TouchControls.enabled(a);
        if (touch) page.setPadding(dp(16),dp(10),dp(16),dp(12));
        else page.setPadding(dp(44), dp(24), dp(44), dp(18));
        page.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR,
            new int[]{Theme.p.panel, Theme.p.base}));
        LinearLayout header = new LinearLayout(a);
        header.setGravity(Gravity.CENTER_VERTICAL);
        if (touch) addBack(header, () -> { if (current()) home.accept(""); });
        heading = label(music ? "Music" : "Videos", 26);
        heading.setTypeface(Typeface.DEFAULT_BOLD);
        header.addView(heading, new LinearLayout.LayoutParams(0, -1, 1));
        TextView brand = label("VLCCraft", 16);
        brand.setTypeface(Typeface.DEFAULT_BOLD);
        brand.setTextColor(Theme.p.accent);
        header.addView(brand, -2, -1);
        page.addView(header, -1, dp(54));
        tools = new LinearLayout(a);
        if (touch) {
            HorizontalScrollView strip = new HorizontalScrollView(a);
            strip.addView(tools,-2,-2);
            strip.setHorizontalFadingEdgeEnabled(true);
            page.addView(strip,-1,dp(56));
        } else page.addView(tools, -1, dp(52));
        filters[0] = button("All", () -> filter(0));
        filters[1] = button("Favourites", () -> filter(1));
        filters[2] = button("Recent", () -> filter(2));
        sort = button(SORTS[0], () -> {
            if (mode == 2) mode = 0;
            order = (order + 1) % SORTS.length;
            refresh(0);
        });
        search = button("Search", this::search);
        button("Playlists", this::playlists);
        seriesButton = music ? null : button("Series", this::chooseSeries);
        folderButton = button("Folders", this::chooseFolder);
        list = new ListView(a);
        GradientDrawable selected = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
            new int[]{Theme.p.selected, Theme.p.field});
        selected.setCornerRadius(dp(9));
        selected.setStroke(dp(2), Theme.p.accent);
        list.setSelector(selected);
        list.setOnKeyListener((view, key, event) -> {
            if (Panel.page(list,key,event)) return true;
            if (key != KeyEvent.KEYCODE_DPAD_LEFT &&
                    (key != KeyEvent.KEYCODE_DPAD_UP || list.getSelectedItemPosition() > 0)) return false;
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                heldRow = list.getSelectedItemPosition();
                (lastTool == null ? filters[mode] : lastTool).requestFocus();
            }
            return true;
        });
        list.setDivider(new ColorDrawable(Theme.p.border));
        list.setDividerHeight(dp(1));
        page.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        status = label("Loading…", 14);
        status.setTextColor(Theme.p.accent);
        page.addView(status, -1, dp(32));
        root.removeAllViews();
        root.addView(page);
        tools.setVisibility(View.INVISIBLE);
    }

    private boolean current() {
        return !a.isFinishing() && !a.isDestroyed() && page.getParent() == root && valid.getAsBoolean();
    }

    private static String known(String s) {
        return TextUtils.isEmpty(s) || MediaStore.UNKNOWN_STRING.equals(s) ? "" : s;
    }

    // Query indexed paths only. The folder browser never traverses shared storage itself.
    private Cursor queryMedia(Uri collection, String[] fields) {
        List<String> projection = new ArrayList<>(Arrays.asList(fields));
        if (Build.VERSION.SDK_INT >= 29) {
            projection.add(MediaStore.MediaColumns.RELATIVE_PATH);
            projection.add(MediaStore.MediaColumns.VOLUME_NAME);
        } else projection.add("_data");
        String sortOrder = "date_added DESC, _id DESC";
        try {
            return a.getContentResolver().query(collection, projection.toArray(new String[0]), null, null, sortOrder);
        } catch (IllegalArgumentException unsupported) {
            // Some vendor providers omit the optional path columns.
            return a.getContentResolver().query(collection, fields, null, null, sortOrder);
        }
    }

    private static String folderOf(Cursor row, int pathColumn, int volumeColumn) {
        if (pathColumn < 0 || row.isNull(pathColumn)) return null;
        String path = row.getString(pathColumn);
        if (Build.VERSION.SDK_INT < 29) {
            int end = path.lastIndexOf('/');
            if (end <= 0) return null;
            path = path.substring(0, end);
            if (path.startsWith("/storage/emulated/0/")) path = path.substring("/storage/emulated/0/".length());
            return path;
        }
        String volume = volumeColumn < 0 ? "" : known(row.getString(volumeColumn));
        if (volume.equals("external_primary")) volume = "Device";
        if (path.endsWith("/")) path = path.substring(0,path.length()-1);
        return (volume.isEmpty() ? "" : volume + "   ·   ") + (path.isEmpty() ? "Root" : path);
    }

    private void load() {
        Uri collection = music ? MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                               : MediaStore.Video.Media.EXTERNAL_CONTENT_URI;
        String[] fields = music ? new String[]{"_id", "_display_name", "title", "artist", "album"}
                                : new String[]{"_id", "_display_name", "duration"};
        worker.execute(() -> {
            try (Cursor cursor = queryMedia(collection, fields)) {
                if (cursor == null) throw new IllegalStateException();
                int path = cursor.getColumnIndex(Build.VERSION.SDK_INT >= 29 ? MediaStore.MediaColumns.RELATIVE_PATH : "_data");
                int volume = cursor.getColumnIndex(MediaStore.MediaColumns.VOLUME_NAME);
                int duration = cursor.getColumnIndex("duration");
                // Read a fresh snapshot on the worker every time playback returns to browsing.
                Map<String, ?> saved = music ? Collections.emptyMap()
                    : a.getSharedPreferences("positions", Context.MODE_PRIVATE).getAll();
                while (cursor.moveToNext()) {
                    String title = cursor.getString(1);
                    if (music) {
                        String track = known(cursor.getString(2));
                        if (!track.isEmpty()) title = track;
                        for (int i = 3; i <= 4; i++) {
                            String detail = known(cursor.getString(i));
                            if (!detail.isEmpty()) title += "   ·   " + detail;
                        }
                    }
                    Uri uri = ContentUris.withAppendedId(collection, cursor.getLong(0));
                    Object resume = music ? null : saved.get("resume:" + uri);
                    String folder = folderOf(cursor, path, volume);
                    if (folder != null) folderIndex.merge(folder, 1, Integer::sum);
                    Entry entry = new Entry(uri, title == null ? "Untitled" : title, music, folder,
                            duration < 0 || cursor.isNull(duration) ? 0 : cursor.getLong(duration),
                            resume instanceof Long ? (Long)resume : 0L);
                    entries.add(entry);
                    if (entry.series != null)
                        seriesIndex.computeIfAbsent(entry.series, key -> new TreeMap<>())
                            .merge(entry.season, 1, Integer::sum);
                }
            } catch (RuntimeException e) {
                a.runOnUiThread(() -> { if (current()) home.accept("Could not read the media library. Check access."); });
                return;
            }
            a.runOnUiThread(() -> {
                if (!current()) return;
                if (entries.isEmpty()) {
                    home.accept(music ? "No indexed audio found. Try Open file." : "No indexed videos found. Try Open file.");
                    return;
                }
                if (seriesButton != null && seriesIndex.isEmpty()) seriesButton.setVisibility(View.GONE);
                if (folderIndex.isEmpty()) folderButton.setVisibility(View.GONE);
                tools.setVisibility(View.VISIBLE);
                ReturnPoint[] saved = returns.get(a);
                int slot = music ? 1 : 0;
                ReturnPoint point = saved == null ? null : saved[slot];
                if (saved != null) saved[slot] = null;
                if (point != null && (point.series == null || seriesIndex.containsKey(point.series))) {
                    mode = point.mode;
                    order = point.order;
                    selectedSeason = point.season;
                    selectedSeries = point.series;
                    selectedFolder = point.folder != null && folderIndex.containsKey(point.folder) ? point.folder : null;
                    query = point.query;
                    refresh(0, point.uri);
                } else refresh(0);
            });
        });
    }

    private void search() {
        EditText input = new EditText(a);
        input.setSingleLine();
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        input.setText(query);
        input.selectAll();
        AlertDialog dialog = new AlertDialog.Builder(a).setTitle(music ? "Title, artist or album" : "Video name")
            .setView(input).setPositiveButton("Search", (d, i) -> {
                if (current()) { query = input.getText().toString().trim(); refresh(0); }
            }).setNeutralButton("Clear", (d, i) -> {
                if (current()) { query = ""; refresh(0); }
            }).setNegativeButton("Cancel", null).create();
        input.setOnEditorActionListener((v, action, event) -> {
            if (action != EditorInfo.IME_ACTION_SEARCH) return false;
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            return true;
        });
        showDialog(dialog);
        input.requestFocus();
    }

    private void showDialog(AlertDialog dialog) {
        View.OnAttachStateChangeListener cleanup = new View.OnAttachStateChangeListener() {
            public void onViewAttachedToWindow(View view) {}
            public void onViewDetachedFromWindow(View view) { dialog.dismiss(); }
        };
        page.addOnAttachStateChangeListener(cleanup);
        dialog.setOnDismissListener(d -> page.removeOnAttachStateChangeListener(cleanup));
        if (!dialog.isShowing()) dialog.show();
    }

    private static String seriesLabel(String name) {
        return name.isEmpty() ? "Episodes without a series name" : name;
    }

    private void chooseSeries() {
        String[] names = seriesIndex.keySet().toArray(new String[0]);
        String[] options = new String[names.length + 1];
        options[0] = (selectedSeries == null ? "✓  " : "") + "All videos";
        for (int i = 0; i < names.length; i++) {
            int count = seriesIndex.get(names[i]).size();
            options[i + 1] = (names[i].equals(selectedSeries) ? "✓  " : "") + seriesLabel(names[i])
                    + "  ·  " + count + (count == 1 ? " season" : " seasons");
        }
        showDialog(Panel.show(a, "Series", options, index -> {
            if (!current()) return;
            if (index == 0) selectSeries(null, -1);
            else chooseSeason(names[index - 1]);
        }));
    }

    private void chooseSeason(String name) {
        SortedMap<Integer, Integer> counts = seriesIndex.get(name);
        Integer[] numbers = counts.keySet().toArray(new Integer[0]);
        String[] options = new String[numbers.length + 1];
        boolean same = name.equals(selectedSeries);
        options[0] = (same && selectedSeason < 0 ? "✓  " : "") + "All seasons";
        for (int i = 0; i < numbers.length; i++) {
            int season = numbers[i], count = counts.get(season);
            options[i + 1] = (same && selectedSeason == season ? "✓  " : "") + "Season " + season
                    + "  ·  " + count + (count == 1 ? " file" : " files");
        }
        AlertDialog dialog = Panel.show(a, seriesLabel(name), options, index -> {
            if (current()) selectSeries(name, index == 0 ? -1 : numbers[index - 1]);
        });
        dialog.setOnCancelListener(d -> { if (current()) chooseSeries(); });
        showDialog(dialog);
    }

    private void chooseFolder() {
        int id = revision;
        String currentFolder = selectedFolder;
        worker.execute(() -> {
            String[] folders = folderIndex.keySet().toArray(new String[0]);
            String[] labels = new String[folders.length+1];
            labels[0] = (currentFolder == null ? "✓  " : "") + "All folders";
            for (int i = 0; i < folders.length; i++) {
                String folder = folders[i];
                labels[i+1] = (folder.equals(currentFolder) ? "✓  " : "") + folder
                        + "   ·   " + folderIndex.get(folder);
            }
            a.runOnUiThread(() -> {
                if (!current() || id != revision) return;
                showDialog(Panel.show(a, music ? "Music folders" : "Video folders", labels, index -> {
                    if (!current()) return;
                    selectedFolder = index == 0 ? null : folders[index-1];
                    selectedSeries = null;
                    selectedSeason = -1;
                    query = "";
                    mode = 0;
                    refresh(0);
                }));
            });
        });
    }

    private void selectSeries(String name, int season) {
        selectedFolder = null;
        selectedSeries = name;
        selectedSeason = season;
        order = 0;
        query = "";
        mode = 0;
        refresh(0);
    }

    private SharedPreferences savedLists() {
        return a.getSharedPreferences(music ? "music_playlists" : "video_playlists", Context.MODE_PRIVATE);
    }

    private void playlists() {
        List<Entry> snapshot = displayed;
        if (snapshot == null) return;
        int id = revision;
        worker.execute(() -> {
            String[] names = savedLists().getAll().keySet().toArray(new String[0]);
            Arrays.sort(names, String.CASE_INSENSITIVE_ORDER);
            a.runOnUiThread(() -> {
                if (!current() || revision != id) return;
                AlertDialog.Builder menu = new AlertDialog.Builder(a)
                    .setTitle(music ? "Music playlists" : "Video playlists")
                    .setNegativeButton("Cancel", null);
                if (names.length == 0) menu.setMessage("Save the current results to create a playlist.");
                else {
                    menu.setItems(names, (d, i) -> { if (current()) playList(names[i]); });
                    menu.setNeutralButton("Delete…", (d, i) -> { if (current()) deleteList(names); });
                }
                if (!snapshot.isEmpty())
                    menu.setPositiveButton("Save results (" + snapshot.size() + ")", (d, i) -> {
                        if (current()) saveList(snapshot);
                    });
                showDialog(menu.create());
            });
        });
    }

    private void saveList(List<Entry> snapshot) {
        EditText name = new EditText(a);
        name.setSingleLine();
        name.setHint("Playlist name");
        name.setImeOptions(EditorInfo.IME_ACTION_DONE);
        AlertDialog dialog = new AlertDialog.Builder(a).setTitle("New playlist").setView(name)
            .setPositiveButton("Save", null).setNegativeButton("Cancel", null).create();
        showDialog(dialog);
        name.requestFocus();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            if (!current()) return;
            String key = name.getText().toString().trim();
            if (key.isEmpty() || savedLists().contains(key)) {
                name.setError(key.isEmpty() ? "Enter a name" : "This name is already in use");
                name.requestFocus();
                return;
            }
            dialog.dismiss();
            worker.execute(() -> {
                StringBuilder ids = new StringBuilder();
                for (Entry e : snapshot) {
                    if (ids.length() != 0) ids.append('\n');
                    ids.append(e.uri);
                }
                boolean saved = savedLists().edit().putString(key, ids.toString()).commit();
                a.runOnUiThread(() -> {
                    if (current()) status.setText(saved ? "Playlist saved   ·   " + key : "Could not save playlist");
                });
            });
        });
        name.setOnEditorActionListener((v, action, event) -> {
            if (action != EditorInfo.IME_ACTION_DONE) return false;
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            return true;
        });
    }

    private void playList(String name) {
        int id = revision;
        worker.execute(() -> {
            Map<String, Entry> byUri = new HashMap<>();
            for (Entry entry : entries) byUri.put(entry.uri.toString(), entry);
            List<Entry> queue = new ArrayList<>();
            String[] ids = TextUtils.split(savedLists().getString(name, ""), "\n");
            for (String uri : ids) {
                Entry entry = byUri.get(uri);
                if (entry != null) queue.add(entry);
            }
            a.runOnUiThread(() -> {
                if (!current() || revision != id) return;
                if (queue.isEmpty()) { status.setText("No files in this playlist are available."); return; }
                if (queue.size() != ids.length)
                    Toast.makeText(a, "Skipping missing files", Toast.LENGTH_SHORT).show();
                play.accept(queue, 0);
            });
        });
    }

    private void deleteList(String[] names) {
        showDialog(new AlertDialog.Builder(a).setTitle("Choose a playlist to delete")
            .setNegativeButton("Cancel", null).setItems(names, (d, i) -> {
                if (!current()) return;
                String key = names[i];
                showDialog(new AlertDialog.Builder(a).setTitle("Delete “" + key + "”?")
                    .setMessage("Your media files will stay on this device.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Delete", (confirm, button) -> {
                        if (!current()) return;
                        savedLists().edit().remove(key).apply();
                        status.setText("Playlist deleted   ·   " + key);
                    }).create());
            }).create());
    }

    private void filter(int index) {
        mode = index;
        refresh(0);
    }

    private final class MediaRow extends LinearLayout {
        private final TextView title = label("", 17);
        private final TextView subtitle = label("", 14);
        private final TextView resume = label("", 14);
        private final ProgressBar progress = new ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal);

        MediaRow() {
            super(a);
            setOrientation(VERTICAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setMinimumHeight(dp(53));
            setPadding(dp(18), dp(8), dp(18), dp(8));
            title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            subtitle.setTextColor(Theme.p.muted);
            addView(title, -1, dp(25));
            addView(subtitle, -1, dp(21));
            resume.setTextColor(Theme.p.accent);
            addView(resume, -1, dp(21));
            progress.setProgressTintList(android.content.res.ColorStateList.valueOf(Theme.p.accent));
            progress.setFocusable(false);
            progress.setMax(100);
            addView(progress, -1, dp(6));
        }

        void bind(Entry entry, boolean favourite) {
            title.setText((favourite ? "★   " : "") + entry.display);
            title.setTextColor(favourite ? Theme.p.accent : Theme.p.text);
            subtitle.setText(entry.detail);
            subtitle.setVisibility(entry.detail.isEmpty() ? GONE : VISIBLE);
            boolean episode = entry.series != null && entry.progress > 0;
            resume.setText(episode ? entry.resume : "");
            resume.setVisibility(episode ? VISIBLE : GONE);
            progress.setVisibility(entry.progress > 0 ? VISIBLE : GONE);
            progress.setProgress(entry.progress);
            progress.setContentDescription(entry.resume);
        }
    }

    private void refresh(int selection) { refresh(selection, null); }

    private void refresh(int selection, Uri restore) {
        heldRow = -1;
        displayed = null;
        int id = ++revision, category = mode, sortIndex = order;
        String needle = query.toLowerCase(Locale.ROOT);
        String series = selectedSeries;
        String folder = selectedFolder;
        folderButton.setActivated(folder != null);
        styleButton(folderButton, folderButton.hasFocus());
        int season = selectedSeason;
        if (seriesButton != null) {
            seriesButton.setActivated(series != null);
            styleButton(seriesButton, seriesButton.hasFocus());
        }
        for (int i = 0; i < filters.length; i++) {
            filters[i].setActivated(i == mode);
            styleButton(filters[i], filters[i].hasFocus());
        }
        sort.setText(mode == 2 ? "Last played" : series != null && order != 2
                ? (order == 0 ? "Episode ↑" : "Episode ↓") : SORTS[order]);
        search.setText(query.isEmpty() ? "Search" : "Edit search");
        status.setText("Loading…");
        worker.execute(() -> {
            SharedPreferences p = prefs(a);
            Set<String> stars = p.getStringSet("stars", Collections.emptySet());
            List<String> recent = history(p, music);
            List<Entry> results = new ArrayList<>();
            for (Entry entry : entries) {
                if (folder != null && !folder.equals(entry.folder)) continue;
                if (series != null && !series.equalsIgnoreCase(entry.series)) continue;
                if (season >= 0 && entry.season != season) continue;
                String uri = entry.uri.toString();
                if (category == 1 && !stars.contains(uri)) continue;
                if (category == 2 && !recent.contains(uri)) continue;
                if (!entry.matches(needle)) continue;
                results.add(entry);
            }
            if (category == 2) results.sort(Comparator.comparingInt(e -> recent.indexOf(e.uri.toString())));
            else if (sortIndex != 2) {
                Comparator<Entry> byTitle = Comparator.comparing(e -> e.title, String.CASE_INSENSITIVE_ORDER);
                if (series != null) byTitle = Comparator.comparingInt((Entry e) -> e.season)
                    .thenComparingInt(e -> e.episodeNumber).thenComparing(byTitle);
                results.sort(sortIndex == 0 ? byTitle : byTitle.reversed());
            }
            int selected = selection;
            if (restore != null) {
                for (int i = 0; i < results.size(); i++) {
                    if (restore.equals(results.get(i).uri)) { selected = i; break; }
                }
            }
            int target = selected;
            a.runOnUiThread(() -> {
                if (!current() || revision != id) return;
                if (restore != null && results.isEmpty()) {
                    selectSeries(null, -1);
                    return;
                }
                displayed = results;
                String scope = series == null ? (music ? "Music" : "Videos") : seriesLabel(series);
                if (season >= 0) scope += "   ·   Season " + season;
                if (folder != null) scope = folder;
                heading.setText(scope + "   ·   " + results.size()
                        + (query.isEmpty() ? "" : "   ·   " + query));
                list.setAdapter(new BaseAdapter() {
                    public int getCount() { return results.size(); }
                    public Entry getItem(int i) { return results.get(i); }
                    public long getItemId(int i) { return i; }
                    public View getView(int i, View recycled, ViewGroup parent) {
                        MediaRow row = recycled == null ? new MediaRow() : (MediaRow) recycled;
                        Entry e = getItem(i);
                        row.bind(e, stars.contains(e.uri.toString()));
                        return row;
                    }
                });
                list.setOnItemClickListener((parent, v, i, row) -> {
                    if (current() && revision == id) {
                        ReturnPoint[] saved = returns.computeIfAbsent(a, ignored -> new ReturnPoint[2]);
                        saved[music ? 1 : 0] = new ReturnPoint(this, results.get(i).uri);
                        play.accept(results, i);
                    }
                });
                list.setOnItemLongClickListener((parent, v, i, row) -> {
                    if (current() && revision == id) {
                        toggleFavourite(a, results.get(i));
                        refresh(i);
                    }
                    return true;
                });
                if (results.isEmpty()) {
                    status.setText("No matches. Change the filter or clear the search.");
                    (query.isEmpty() ? filters[mode] : search).requestFocus();
                } else {
                    status.setText(touch ? "Tap to play     ·     Hold to favourite"
                        : "OK   Play     ·     Hold OK   Favourite     ·     ←   Browse options");
                    list.requestFocus();
                    list.setSelection(Math.min(target, results.size() - 1));
                }
            });
        });
    }
}
