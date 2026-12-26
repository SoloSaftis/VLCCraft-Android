// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.provider.MediaStore;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.function.BiConsumer;
import org.json.JSONArray;
import org.json.JSONException;

/** Playback history. Network locations, disc grants and temporary documents stay out. */
final class Recent {
    private static final int LIMIT = 50;
    private static final String HISTORY = "played";
    private final Activity activity;
    private final AlertDialog dialog;
    private final List<Item> items;
    private final BiConsumer<List<Library.Entry>, Integer> play;
    private final SharedPreferences positions;
    private final ListView list;
    private final TextView help, clear;
    private boolean confirming;

    private static final class Item {
        final Uri uri;
        final boolean music;
        String title;
        long duration;

        Item(Uri uri, String title, boolean music, long duration) {
            this.uri = uri;
            this.title = title;
            this.music = music;
            this.duration = duration;
        }
    }

    private static SharedPreferences library(Context c) {
        return c.getSharedPreferences("library", Context.MODE_PRIVATE);
    }

    private static boolean indexed(Uri uri) {
        return "content".equals(uri.getScheme()) && MediaStore.AUTHORITY.equals(uri.getAuthority())
                && uri.getQuery() == null && uri.getFragment() == null;
    }

    private static boolean local(Uri uri) {
        return indexed(uri) || "file".equals(uri.getScheme()) && TextUtils.isEmpty(uri.getAuthority());
    }

    static void record(Context c, Library.Entry entry, long durationMs) {
        Uri uri = entry.uri;
        if (indexed(uri)) Library.recent(c, entry);
        else if (!local(uri)) return;
        SharedPreferences p = library(c);
        JSONArray saved = new JSONArray();
        saved.put(new JSONArray().put(uri.toString()).put(entry.title).put(entry.music).put(durationMs));
        try {
            JSONArray old = new JSONArray(p.getString(HISTORY, "[]"));
            for (int i = 0; i < old.length() && saved.length() < LIMIT; i++) {
                JSONArray row = old.optJSONArray(i);
                if (row != null && local(Uri.parse(row.optString(0))) && !uri.toString().equals(row.optString(0))) saved.put(row);
            }
        } catch (JSONException ignored) {
            // Rebuild the combined index on the next successful playback.
        }
        p.edit().putString(HISTORY, saved.toString()).apply();
    }

    private static List<Item> read(Context c) {
        SharedPreferences p = library(c);
        Map<Uri, Item> byUri = new LinkedHashMap<>();
        try {
            JSONArray saved = new JSONArray(p.getString(HISTORY, "[]"));
            for (int i = 0; i < saved.length() && byUri.size() < LIMIT; i++) {
                JSONArray row = saved.optJSONArray(i);
                if (row == null || row.length() < 4) continue;
                Uri uri = Uri.parse(row.optString(0));
                if (local(uri))
                    byUri.putIfAbsent(uri, new Item(uri, row.optString(1), row.optBoolean(2), row.optLong(3)));
            }
        } catch (JSONException ignored) {}
        // Older versions stored only MediaStore URIs separately for music and videos.
        for (String key : new String[]{"videos", "music"}) {
            for (String raw : TextUtils.split(p.getString(key, ""), "\n")) {
                if (byUri.size() == LIMIT) break;
                Uri uri = Uri.parse(raw);
                if (indexed(uri)) byUri.putIfAbsent(uri, new Item(uri, "", key.equals("music"), 0));
            }
        }
        return new ArrayList<>(byUri.values());
    }

    static final class Played {
        final Library.Entry entry;
        final long duration;
        Played(Library.Entry entry, long duration) { this.entry = entry; this.duration = duration; }
    }
    /** Newest first. */
    static List<Played> history(Context c) {
        List<Played> out = new ArrayList<>();
        for (Item i : read(c)) if (!i.title.isEmpty()) out.add(new Played(new Library.Entry(i.uri, i.title, i.music), i.duration));
        return out;
    }

    static AlertDialog show(Activity a, BiConsumer<List<Library.Entry>, Integer> play) {
        return new Recent(a, play).dialog;
    }

    private int dp(int n) { return Math.round(n * activity.getResources().getDisplayMetrics().density); }

    private TextView text(String title, int size, int color) {
        TextView v = new TextView(activity);
        v.setText(title);
        v.setTextSize(size);
        v.setTextColor(color);
        v.setGravity(Gravity.CENTER_VERTICAL);
        v.setSingleLine();
        v.setEllipsize(TextUtils.TruncateAt.END);
        return v;
    }

    private Recent(Activity a, BiConsumer<List<Library.Entry>, Integer> play) {
        activity = a;
        this.play = play;
        positions = a.getSharedPreferences("positions", Context.MODE_PRIVATE);
        items = read(a);
        dialog = new AlertDialog.Builder(a, android.R.style.Theme_Material_Dialog_NoActionBar).create();
        dialog.create();
        Window window = dialog.getWindow();
        window.getDecorView().setSystemUiVisibility(a.getWindow().getDecorView().getSystemUiVisibility());
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        int width = Math.min(dp(640), a.getResources().getDisplayMetrics().widthPixels - dp(32));
        window.setLayout(width, ViewGroup.LayoutParams.MATCH_PARENT);
        window.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        LinearLayout panel = new LinearLayout(a);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{Theme.p.panel, Theme.p.base}));
        panel.setPadding(dp(24),dp(24),dp(24),dp(20));
        LinearLayout header = new LinearLayout(a);
        TextView title = text("Recently played", 23, Theme.p.text);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        header.addView(title,new LinearLayout.LayoutParams(0,-1,1));
        clear = text("Clear history", 16, Theme.p.accent);
        clear.setGravity(Gravity.CENTER);
        clear.setFocusable(true);
        clear.setOnFocusChangeListener((v, focus) -> {
            clear.setTextColor(focus ? Theme.p.onAccent : Theme.p.accent);
            clear.setBackgroundColor(focus ? Theme.p.accent : Color.TRANSPARENT);
            if (!focus) confirm(false);
        });
        clear.setOnClickListener(v -> {
            if (confirming) erase();
            else confirm(true);
        });
        header.addView(clear,dp(162),-1);
        panel.addView(header,-1,dp(48));
        help = text("", 14, Theme.p.muted);
        panel.addView(help,-1,dp(42));
        list = new ListView(a);
        list.setDivider(new ColorDrawable(Theme.p.border));
        list.setDividerHeight(dp(1));
        GradientDrawable selection = new GradientDrawable();
        selection.setColor(Theme.p.selected);
        selection.setStroke(dp(2), Theme.p.accent);
        selection.setCornerRadius(dp(10));
        list.setSelector(selection);
        list.setAdapter(new BaseAdapter() {
            public int getCount() { return items.size(); }
            public Item getItem(int i) { return items.get(i); }
            public long getItemId(int i) { return i; }
            public View getView(int i, View recycled, ViewGroup parent) {
                Row row = recycled == null ? new Row() : (Row) recycled;
                row.bind(items.get(i));
                return row;
            }
        });
        list.setOnKeyListener((v, key, event) -> Panel.page(list, key, event));
        list.setOnItemClickListener((p, v, i, id) -> open(items.get(i), false));
        list.setOnItemLongClickListener((p, v, i, id) -> {
            open(items.get(i), true);
            return true;
        });
        panel.addView(list, new LinearLayout.LayoutParams(-1,0,1));
        dialog.setContentView(panel);
        dialog.setOnKeyListener((d, key, event) -> {
            if (!confirming || key != KeyEvent.KEYCODE_BACK) return false;
            if (event.getAction() == KeyEvent.ACTION_UP) {
                confirm(false);
                if (!items.isEmpty()) list.requestFocus();
            }
            return true;
        });
        confirm(false);
        dialog.show();
        if (!items.isEmpty()) list.requestFocus();
        resolveLegacy();
    }

    private void confirm(boolean value) {
        confirming = value;
        clear.setText(value ? "Confirm clear" : "Clear history");
        help.setText(value ? "Remove history and resume positions? Back cancels."
                : items.isEmpty() ? "Play a local video or song to see it here."
                : "OK   Play or resume     ·     Hold OK   Start over     ·     ↑   Clear history");
    }

    private void erase() {
        library(activity).edit().remove(HISTORY).remove("videos").remove("music").apply();
        SharedPreferences.Editor edit = positions.edit();
        for (String key : positions.getAll().keySet())
            if (key.startsWith("resume:")) edit.remove(key);
        edit.apply();
        new Marks(activity).clearHistory();
        WatchNext.clear(activity);
        dialog.dismiss();
        Toast.makeText(activity, "History and resume positions cleared", Toast.LENGTH_SHORT).show();
    }

    private static String clock(long ms) {
        long seconds = ms / 1000;
        return String.format(Locale.ROOT,"%d:%02d:%02d",seconds/3600,seconds/60%60,seconds%60);
    }

    private String name(Item item) {
        return item.title.isEmpty() ? (item.music ? "Music" : "Video") + " " + item.uri.getLastPathSegment()
                : item.title;
    }

    private void open(Item item, boolean restart) {
        if (!dialog.isShowing() || activity.isFinishing() || activity.isDestroyed()) return;
        if (restart) new Marks(activity).forgetPosition(item.uri.toString());
        dialog.dismiss();
        play.accept(Collections.singletonList(new Library.Entry(item.uri, name(item), item.music)), 0);
    }

    private final class Row extends LinearLayout {
        private final TextView title = text("", 17, Theme.p.text);
        private final TextView detail = text("", 14, Theme.p.muted);

        Row() {
            super(activity);
            setOrientation(VERTICAL);
            setPadding(dp(16),dp(10),dp(16),dp(10));
            addView(title,-1,dp(26));
            addView(detail,-1,dp(22));
        }

        void bind(Item item) {
            title.setText(name(item));
            long position = item.music ? 0 : positions.getLong("resume:" + item.uri, 0);
            String type = item.music ? "Music" : "Video";
            if (position >= 5000 && (item.duration <= 0 || position < item.duration - 5000))
                type += "   ·   Resume at " + clock(position);
            detail.setText(type + (item.duration > 0 ? "   ·   " + clock(item.duration) : ""));
        }
    }

    private void resolveLegacy() {
        List<Item> missing = new ArrayList<>();
        for (Item item : items) if (item.title.isEmpty() && indexed(item.uri)) missing.add(item);
        if (missing.isEmpty()) return;
        Context app = activity.getApplicationContext();
        Thread worker = new Thread(() -> {
            for (Item item : missing) {
                if (Thread.currentThread().isInterrupted()) return;
                try (Cursor row = app.getContentResolver().query(item.uri,
                        new String[]{"_display_name","duration"}, null, null, null)) {
                    if (row == null || !row.moveToFirst()) continue;
                    String name = row.getString(0);
                    long duration = row.getLong(1);
                    if (TextUtils.isEmpty(name)) continue;
                    activity.runOnUiThread(() -> {
                        if (!dialog.isShowing()) return;
                        item.title = name;
                        item.duration = duration;
                        list.invalidateViews();
                    });
                } catch (RuntimeException ignored) {
                    // Drive removed or permission revoked. Keep history available to clear.
                }
            }
        }, "VLCCraft recent titles");
        dialog.setOnDismissListener(d -> worker.interrupt());
        worker.start();
    }
}
