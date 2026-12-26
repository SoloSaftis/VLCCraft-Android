// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.text.InputFilter;
import java.util.ArrayList;
import java.util.Map;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.text.InputType;
import android.view.*;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import java.util.function.Consumer;

/** Direct network streams. Only explicit public favourites are persisted. */
final class Network {
    private final Activity activity;
    private final float density;

    static void show(Hub hub) {
        new Network(hub.activity).open(uri -> play(hub, uri), hub);
    }

    /** Playlist addresses are opened as a queue. HLS is one stream, not a queue. */
    static void play(Hub hub, Uri uri) {
        if (!valid(uri)) return;
        String name = Address.name(uri.toString()).toLowerCase(java.util.Locale.ROOT);
        if (PlaylistFiles.supported(name) && !name.endsWith(".m3u8")) { hub.expand(uri); expand(hub, uri); }
        else hub.play(java.util.Collections.singletonList(new Library.Entry(uri, title(hub.activity, uri), SubtitleText.audio(name))), 0);
    }

    static void expand(Hub hub, Uri uri) {
        hub.toast("Reading playlist…");
        hub.background(() -> {
            PlaylistFiles.Listing list = Browser.expand(hub, uri.toString());
            java.util.List<Library.Entry> items = new ArrayList<>();
            for (PlaylistFiles.Track t : list.tracks) {
                Address a = Address.parse(t.uri);
                if (a == null) continue;
                if (a.user != null) Logins.remember(a.uri, a.user, a.password);
                items.add(MediaActions.entry(a.uri, t.title, SubtitleText.audio(Address.name(a.uri))));
            }
            if (items.isEmpty()) throw new Hub.Problem("This address did not play and is not a playlist.");
            return () -> hub.play(items, 0);
        });
    }

    static boolean valid(Uri uri) {
        return uri != null && Address.valid(uri.toString());
    }

    /** Saved public streams by address. */
    static Map<String,String> saved(Context c) {
        Map<String,String> out = new java.util.TreeMap<>();
        for (Map.Entry<String,?> e : favourites(c).getAll().entrySet())
            if (canSave(Uri.parse(e.getKey()))) out.put(e.getKey(), String.valueOf(e.getValue()));
        return out;
    }

    private void options(Hub hub, Uri uri) {
        int number = InputType.TYPE_CLASS_NUMBER;
        Ask.form(activity, "Stream options", "Used for this address until VLCCraft closes.", new Ask.Field[]{
            new Ask.Field("Caching in ms, for example 3000", "", number), new Ask.Field("Start time in seconds", "", number),
            new Ask.Field("Stop time in seconds", "", number), new Ask.Field("VLC options, one per line, for example :rtsp-tcp", "", Ask.LINES)},
            null, false, "Use", v -> {
                for (String line : v[3].split("\n")) if (!line.trim().isEmpty() && !line.trim().matches(":[a-z0-9-]+(=.*)?")) return "Each option starts with a colon, for example :rtsp-tcp";
                return null;
            }, (v, box) -> {
                java.util.List<String> all = new ArrayList<>();
                String[] names = {":network-caching=", ":start-time=", ":stop-time="};
                for (int i = 0; i < 3; i++) if (!v[i].isEmpty()) all.add(names[i] + v[i]);
                for (String line : v[3].split("\n")) if (!line.trim().isEmpty()) all.add(line.trim());
                hub.arguments(uri, all.toArray(new String[0]));
            }, null);
    }

    private static SharedPreferences favourites(Context c) {
        return c.getSharedPreferences("public_streams", Context.MODE_PRIVATE);
    }

    // One-time addresses may contain signed queries. Never persist those, even
    // in preference keys. Only offer saving for simple, public stream paths.
    private static boolean canSave(Uri uri) {
        if (!valid(uri) || Address.share(uri.toString()) || uri.getHost() == null || uri.getEncodedQuery() != null || uri.getEncodedFragment() != null)
            return false;
        String path = uri.getEncodedPath();
        // Reject multi-part account paths such as /live/user/password/id.
        return path != null && path.matches("(/[A-Za-z0-9_.-]+){0,2}/?")
                && !path.matches("(?i).*(token|session|password|secret|signature|api[_-]?key|/auth/|/key/).*")
                && !path.matches(".*[A-Za-z0-9_-]{24,}.*")
                && !path.matches("(?i).*[a-f0-9]{16,}.*");
    }

    static String title(Context c, Uri uri) {
        if (canSave(uri)) return favourites(c).getString(uri.toString(), uri.getHost());
        String name = Address.name(uri.toString());
        return Address.share(uri.toString()) || SubtitleText.video(name) || SubtitleText.audio(name) ? name : uri.getHost() == null ? Address.scheme(uri.toString()).toUpperCase(java.util.Locale.ROOT) + " stream" : uri.getHost();
    }

    private void save(Uri uri, Runnable updated, Runnable cancelled) {
        if (!canSave(uri)) return;
        SharedPreferences store = favourites(activity);
        String address = uri.toString();
        boolean rename = store.contains(address);
        EditText name = new EditText(activity);
        name.setHint("Station name");
        name.setSingleLine(true);
        name.setFilters(new InputFilter[]{new InputFilter.LengthFilter(64)});
        name.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        name.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        name.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        name.setSaveEnabled(false);
        name.setText(store.getString(address, uri.getHost()));
        name.selectAll();
        AlertDialog editor = new AlertDialog.Builder(activity)
                .setTitle(rename ? "Rename favourite" : "Save public stream")
                .setMessage("Only save public addresses without passwords or access tokens. This address will be stored on this device.\n\n" + address)
                .setView(name)
                .setNegativeButton("Cancel", (d,i) -> cancelled.run())
                .setOnCancelListener(d -> cancelled.run())
                .setPositiveButton("Save", null).show();
        name.requestFocus();
        name.setOnEditorActionListener((v,id,event) -> {
            if (id != EditorInfo.IME_ACTION_DONE) return false;
            editor.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            return true;
        });
        editor.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String value = name.getText().toString().trim();
            if (value.isEmpty() || value.contains("://") || value.contains("@") || value.contains("=")) {
                name.setError("Enter a station name");
                return;
            }
            store.edit().putString(address, value).apply();
            editor.dismiss();
            updated.run();
        });
    }

    private void browse(AlertDialog input, Consumer<Uri> play, TextView hint, String restore, int fallback) {
        if (!input.isShowing() || activity.isDestroyed() || activity.isFinishing()) return;
        SharedPreferences store = favourites(activity);
        Map<String,?> entries = store.getAll();
        ArrayList<String> addresses = new ArrayList<>();
        for (String address : entries.keySet())
            if (canSave(Uri.parse(address))) addresses.add(address);
        if (addresses.isEmpty()) {
            hint.setText("No favourites yet. Enter a public stream address and choose Save.");
            return;
        }
        addresses.sort((a,b) -> entries.get(a).toString().compareToIgnoreCase(entries.get(b).toString()));
        String[] labels = new String[addresses.size()];
        for (int i = 0; i < labels.length; i++) {
            String address = addresses.get(i);
            labels[i] = entries.get(address) + "   ·   " + Uri.parse(address).getHost();
        }
        int selected = addresses.indexOf(restore);
        Panel.showAt(activity, "Saved streams", labels, selected < 0 ? fallback : selected, i -> {
            String address = addresses.get(i);
            Uri uri = Uri.parse(address);
            Runnable back = () -> browse(input, play, hint, address, i);
            Panel.show(activity, labels[i], new String[]{"Play", "Rename", "Remove from favourites"}, action -> {
                if (action == 0) {
                    input.dismiss();
                    play.accept(uri);
                } else if (action == 1) {
                    save(uri, back, back);
                } else {
                    AlertDialog confirm = new AlertDialog.Builder(activity).setTitle("Remove favourite?")
                            .setMessage(labels[i]).setNegativeButton("Cancel", (d,k) -> back.run())
                            .setOnCancelListener(d -> back.run())
                            .setPositiveButton("Remove", (dialog,button) -> {
                                store.edit().remove(address).apply();
                                back.run();
                            }).show();
                    confirm.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus();
                }
            }).setOnCancelListener(d -> back.run());
        });
    }

    /** Credentials move to the session's logins and never reach the player's address. */
    private static Uri typed(EditText input) {
        Address a = Address.parse(input.getText().toString());
        if (a == null) return null;
        if (a.user != null) Logins.remember(a.uri, a.user, a.password);
        return Uri.parse(a.uri);
    }

    private Network(Activity a) {
        activity = a;
        density = a.getResources().getDisplayMetrics().density;
    }

    private int dp(int n) { return Math.round(n * density); }

    private TextView label(String text, int size, int color) {
        TextView view = new TextView(activity);
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(color);
        return view;
    }

    private void highlight(View view, boolean focused) {
        GradientDrawable shape = new GradientDrawable();
        shape.setCornerRadius(dp(9));
        shape.setColor(focused ? Theme.p.selected : Theme.p.field);
        shape.setStroke(dp(focused ? 2 : 1), focused ? Theme.p.accent : Theme.p.border);
        view.setBackground(shape);
    }

    private TextView button(String name, Runnable action) {
        TextView button = label(name,17,Theme.p.text);
        button.setTypeface(Typeface.DEFAULT_BOLD);
        button.setGravity(Gravity.CENTER);
        button.setMinWidth(dp(112));
        button.setMinHeight(dp(46));
        button.setFocusable(true);
        button.setOnFocusChangeListener(this::highlight);
        highlight(button,false);
        button.setOnClickListener(v -> action.run());
        return button;
    }

    private void open(Consumer<Uri> play, Hub hub) {
        AlertDialog dialog = new AlertDialog.Builder(activity,
                android.R.style.Theme_Material_Dialog_NoActionBar).create();
        dialog.create();
        Window window = dialog.getWindow();
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.setDimAmount(.52f);
        window.clearFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        int screen = activity.getResources().getDisplayMetrics().widthPixels;
        window.setLayout(Math.min(dp(610), screen-dp(48)),WindowManager.LayoutParams.WRAP_CONTENT);

        ScrollView scroll = new ScrollView(activity);
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(26),dp(22),dp(26),dp(22));
        GradientDrawable surface = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{Theme.p.panel, Theme.p.base});
        surface.setCornerRadius(dp(16));
        surface.setStroke(dp(1),Theme.p.border);
        scroll.setBackground(surface);
        scroll.addView(body);
        TextView title = label("Open network stream",23,Theme.p.text);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setPadding(0,0,0,dp(16));
        body.addView(title,-1,-2);

        EditText input = new EditText(activity);
        input.setHint("https://example.org/stream");
        input.setHintTextColor(Theme.p.muted);
        input.setTextColor(Theme.p.text);
        input.setTextSize(17);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setImeOptions(EditorInfo.IME_ACTION_GO | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        input.setSaveEnabled(false);
        input.setOnFocusChangeListener(this::highlight);
        highlight(input,false);
        input.setPadding(dp(14),dp(12),dp(14),dp(12));
        body.addView(input,-1,-2);
        TextView hint = label("HTTP, HLS, DASH, RTSP, RTMP, MMS, UDP, RTP, SMB, NFS, FTP and SFTP. Only saved favourites are kept.",14,Theme.p.muted);
        hint.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        hint.setPadding(0,dp(10),0,dp(18));
        body.addView(hint,-1,-2);
        Runnable submit = () -> {
            if (!dialog.isShowing()) return;
            Uri uri = typed(input);
            if (uri == null) {
                hint.setTextColor(Theme.p.accent);
                hint.setText("Enter a complete address, for example https://example.org/stream");
                input.requestFocus();
                return;
            }
            dialog.dismiss();
            play.accept(uri);
        };
        input.setOnEditorActionListener((v,id,event) -> {
            if (id != EditorInfo.IME_ACTION_GO && id != EditorInfo.IME_ACTION_DONE
                    && (event == null || event.getAction() != KeyEvent.ACTION_DOWN || event.getKeyCode() != KeyEvent.KEYCODE_ENTER)) return false;
            submit.run();
            return true;
        });
        LinearLayout buttons = new LinearLayout(activity);
        buttons.setGravity(Gravity.END);
        TextView cancel = button("Cancel",dialog::cancel);
        TextView saved = button("Favourites", () -> browse(dialog,play,hint,null,0));
        TextView add = button("Save", () -> {
            Uri uri = Uri.parse(input.getText().toString().trim()).normalizeScheme();
            if (!canSave(uri)) {
                hint.setTextColor(Theme.p.accent);
                hint.setText("Save a simple public address without credentials, query or fragment. Other streams can be played once.");
                return;
            }
            save(uri, () -> {
                hint.setTextColor(Theme.p.accent);
                hint.setText("Saved to favourites");
            }, () -> {});
        });
        TextView more = button("Options", () -> {
            Uri uri = typed(input);
            if (uri == null) { hint.setTextColor(Theme.p.accent); hint.setText("Enter the address first."); input.requestFocus(); }
            else options(hub, uri);
        });
        TextView start = button("Play",submit);
        start.setId(View.generateViewId());
        input.setNextFocusDownId(start.getId());
        input.setNextFocusForwardId(start.getId());
        for (TextView item : new TextView[]{cancel,saved,add,more,start}) {
            item.setMinWidth(0);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0,-2,item == saved ? 1.35f : 1f);
            if (item != cancel) params.leftMargin = dp(8);
            buttons.addView(item,params);
        }
        body.addView(buttons,-1,-2);
        dialog.setContentView(scroll);
        dialog.show();
        input.requestFocus();
    }
}
