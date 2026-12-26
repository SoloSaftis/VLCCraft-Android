// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.graphics.*;
import android.graphics.drawable.*;
import android.text.InputType;
import android.text.TextUtils;
import android.view.*;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import java.util.*;
import java.util.function.*;
import java.util.concurrent.*;

/** Full-screen settings over Home or a paused video. Categories on the left, rows on the right. */
final class SettingsScreen {
    private static final class Level {
        final String title;
        final Consumer<SettingsRows> content;
        boolean background;
        int position;
        Level(String title, Consumer<SettingsRows> content) { this.title = title; this.content = content; }
    }

    final Activity activity;
    private final Dialog dialog;
    private final float density;
    private final boolean touch;
    private final List<String> categories = new ArrayList<>();
    private final Deque<Level> levels = new ArrayDeque<>();
    private final ListView menu, list;
    private final TextView title, heading, detail, hint;
    private List<SettingsRows.Row> rows = new ArrayList<>();
    private static final ExecutorService pages = Executors.newSingleThreadExecutor();
    private static final ExecutorService files = Executors.newSingleThreadExecutor();
    private Future<?> pending;
    private int revision, operation;
    private int category = -1;
    private String query = "";
    private boolean narrow, stacked;
    private final TextView backButton;

    /** closed runs once the screen is gone, for example to apply changes to the open video. */
    static SettingsScreen show(Activity a, String category, Runnable closed) {
        return new SettingsScreen(a, category, closed);
    }

    static boolean stackValues(int width, float density, float fontScale) {
        return width < 560 * density * Math.max(1f, fontScale);
    }

    private int dp(int n) { return Math.round(n * density); }

    private TextView text(String value, int size, int color) {
        TextView v = new TextView(activity);
        v.setText(value);
        v.setTextSize(size);
        v.setTextColor(color);
        v.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return v;
    }

    private GradientDrawable selector() {
        GradientDrawable shape = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
            new int[]{Theme.p.selected, Theme.p.field});
        shape.setStroke(dp(2), Theme.p.accent);
        shape.setCornerRadius(dp(10));
        return shape;
    }

    private ListView listView() {
        ListView v = new ListView(activity);
        v.setId(View.generateViewId());
        v.setDivider(new ColorDrawable(Color.TRANSPARENT));
        v.setDividerHeight(dp(3));
        v.setVerticalScrollBarEnabled(touch);
        v.setSelector(selector());
        return v;
    }

    private SettingsScreen(Activity a, String start, Runnable closed) {
        activity = a;
        density = a.getResources().getDisplayMetrics().density;
        touch = TouchControls.enabled(a);
        categories.addAll(SettingsPages.categories());
        dialog = new Dialog(a, android.R.style.Theme_Material_NoActionBar_Fullscreen);
        Window window = dialog.getWindow();
        window.setBackgroundDrawable(Theme.background());
        window.getDecorView().setSystemUiVisibility(a.getWindow().getDecorView().getSystemUiVisibility());

        narrow = a.getResources().getConfiguration().screenWidthDp < 640;
        LinearLayout page = new LinearLayout(a);
        page.setPadding(dp(narrow ? 12 : 40), dp(narrow ? 14 : 26), dp(narrow ? 12 : 40), dp(narrow ? 10 : 18));
        LinearLayout left = new LinearLayout(a);
        left.setOrientation(LinearLayout.VERTICAL);
        title = text("Settings", narrow ? 20 : 26, Theme.p.text);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setPadding(dp(12), 0, 0, dp(12));
        backButton = button("←  Back", this::navigateBack);
        if (touch) left.addView(backButton, -1, dp(48));
        else left.addView(title);
        menu = listView();
        left.addView(menu, new LinearLayout.LayoutParams(-1, 0, 1));
        page.addView(left, new LinearLayout.LayoutParams(dp(narrow ? 128 : 210), -1));

        LinearLayout right = new LinearLayout(a);
        right.setOrientation(LinearLayout.VERTICAL);
        right.setPadding(dp(narrow ? 10 : 28), 0, 0, 0);
        heading = text("", narrow ? 18 : 22, Theme.p.accent);
        heading.setSingleLine();
        heading.setEllipsize(TextUtils.TruncateAt.START);
        heading.setPadding(dp(14), dp(3), 0, dp(12));
        right.addView(heading);
        list = listView();
        right.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        detail = text("", 14, Theme.p.muted);
        detail.setLines(narrow ? 3 : 2);
        detail.setEllipsize(TextUtils.TruncateAt.END);
        detail.setPadding(dp(14), dp(8), dp(8), 0);
        right.addView(detail, -1, -2);
        hint = text("", 13, Theme.p.muted);
        hint.setPadding(dp(14), dp(5), 0, 0);
        hint.setSingleLine();
        right.addView(hint, -1, -2);
        page.addView(right, new LinearLayout.LayoutParams(0, -1, 1));
        page.addOnLayoutChangeListener((v, l, t, r, b, oldL, oldT, oldR, oldB) -> {
            boolean small = r - l < dp(640);
            if (narrow == small) return;
            narrow = small;
            page.setPadding(dp(small ? 12 : 40), dp(small ? 14 : 26), dp(small ? 12 : 40), dp(small ? 10 : 18));
            left.getLayoutParams().width = dp(small ? 128 : 210);
            right.setPadding(dp(small ? 10 : 28), 0, 0, 0);
            title.setTextSize(small ? 20 : 26);
            heading.setTextSize(small ? 18 : 22);
            detail.setLines(small ? 3 : 2);
            menu.invalidateViews();
        });
        list.addOnLayoutChangeListener((v, l, t, r, b, oldL, oldT, oldR, oldB) -> {
            boolean stack = stackValues(r - l, density, a.getResources().getConfiguration().fontScale);
            if (stack != stacked) {
                stacked = stack;
                list.invalidateViews();
            }
        });
        dialog.setContentView(page);

        menu.setOnFocusChangeListener((v, focused) ->
            menu.setSelector(focused ? selector() : new ColorDrawable(Color.TRANSPARENT)));
        menu.setAdapter(new BaseAdapter() {
            @Override public int getCount() { return categories.size() + 1; }
            @Override public Object getItem(int i) { return i; }
            @Override public long getItemId(int i) { return i; }
            @Override public View getView(int i, View old, ViewGroup parent) {
                TextView v = old == null ? text("", 17, Theme.p.text) : (TextView) old;
                v.setTextSize(narrow ? 14 : 17);
                v.setText(i == 0 ? "Search" : categories.get(i - 1));
                v.setTextColor(i == category ? Theme.p.accent : i == 0 ? Theme.p.muted : Theme.p.text);
                v.setSingleLine();
                v.setEllipsize(TextUtils.TruncateAt.END);
                v.setGravity(Gravity.CENTER_VERTICAL);
                v.setMinHeight(dp(touch ? 46 : 38));
                v.setPadding(dp(12), dp(5), dp(8), dp(5));
                return v;
            }
        });
        menu.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, View v, int i, long id) {
                if (menu.hasFocus()) select(i);
            }
            @Override public void onNothingSelected(AdapterView<?> parent) {}
        });
        menu.setOnItemClickListener((parent, v, i, id) -> {
            if (i == 0) { search(); return; }
            select(i);
            enter();
        });
        menu.setOnKeyListener((v, key, event) -> {
            if (key != KeyEvent.KEYCODE_DPAD_RIGHT) return Panel.page(menu, key, event);
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                if (menu.getSelectedItemPosition() == 0 && query.isEmpty()) search(); else enter();
            }
            return true;
        });

        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, v, i, id) -> open(i));
        list.setOnItemLongClickListener((parent, v, i, id) -> { details(i); return true; });
        list.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, View v, int i, long id) { describe(); }
            @Override public void onNothingSelected(AdapterView<?> parent) { describe(); }
        });
        list.setOnFocusChangeListener((v, focused) -> describe());
        list.setOnKeyListener((v, key, event) -> {
            boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
            if (key == KeyEvent.KEYCODE_DPAD_LEFT) {
                if (down && event.getRepeatCount() == 0) { if (levels.size() > 1) back(); else menu.requestFocus(); }
                return true;
            }
            if (key == KeyEvent.KEYCODE_MENU) {
                if (down && event.getRepeatCount() == 0) details(list.getSelectedItemPosition());
                return true;
            }
            return Panel.page(list, key, event);
        });
        dialog.setOnKeyListener((d, key, event) -> {
            if (key != KeyEvent.KEYCODE_BACK && key != KeyEvent.KEYCODE_ESCAPE) return false;
            if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) {
                navigateBack();
            }
            return true;
        });
        dialog.setOnDismissListener(d -> {
            if (pending != null) pending.cancel(false);
            if (closed != null) closed.run();
        });
        dialog.show();
        window.setLayout(-1, -1);
        EngineOptions.load(this::refresh);
        int first = Math.max(0, categories.indexOf(start == null ? categories.get(0) : start));
        select(first + 1);
        menu.setSelectionFromTop(first + 1, first < 6 ? dp((first + 1) * (touch ? 49 : 41)) : dp(120));
        if (start != null) enter(); else menu.requestFocus();
    }

    boolean showing() { return dialog.isShowing(); }
    void dismiss() { dialog.dismiss(); }

    private void select(int i) {
        if (i == category) return;
        operation++;
        category = i;
        levels.clear();
        if (i == 0) {
            String term = query;
            levels.push(new Level(term.isEmpty() ? "Search" : "Search results · " + term, out -> results(term, out)));
            levels.peek().background = !term.isEmpty();
        } else {
            String name = categories.get(i - 1);
            levels.push(new Level(name, out -> category(name, out)));
            levels.peek().background = name.equals(SettingsPage.EXTENSIONS) || name.equals(SettingsPage.ADVANCED)
                || name.equals(SettingsPage.SUBTITLES);
        }
        load();
        ((BaseAdapter) menu.getAdapter()).notifyDataSetChanged();
    }

    private void enter() {
        if (rows.isEmpty()) return;
        list.requestFocus();
        list.setSelectionFromTop(Math.min(rows.size() - 1, Math.max(levels.peek().position, firstRow())), dp(40));
        describe();
    }

    private int firstRow() {
        for (int i = 0; i < rows.size(); i++) if (!rows.get(i).heading) return i;
        return 0;
    }

    void push(String title, Consumer<SettingsRows> content) {
        operation++;
        levels.peek().position = Math.max(0, list.getSelectedItemPosition());
        levels.push(new Level(title, content));
        levels.peek().background = true;
        load();
        enter();
    }

    private void navigateBack() {
        if (levels.size() > 1) back();
        else if (list.hasFocus() && !touch) menu.requestFocus();
        else dialog.dismiss();
    }

    void back() {
        operation++;
        // A file can also be opened directly from search results.
        if (levels.size() == 1) { refresh(); return; }
        levels.pop();
        load();
        enter();
    }

    private void category(String name, SettingsRows out) {
        for (SettingsPage page : SettingsPages.ALL) {
            if (!name.equals(page.category())) continue;
            if (!page.title().isEmpty()) out.heading(page.title());
            page.rows(activity, out);
        }
        List<SettingsRows.Row> resettable = new ArrayList<>();
        for (SettingsRows.Row row : out.list) if (row.reset != null) resettable.add(row);
        if (resettable.isEmpty()) return;
        out.heading("Defaults");
        out.action("Reset this page", "Restore every setting on this page to its default.", null, () ->
            confirm("Reset " + name + " settings?", "Reset this page", () -> {
                for (SettingsRows.Row row : resettable) if (row.changed.getAsBoolean()) row.reset.run();
                refresh();
            }));
    }

    private void results(String query, SettingsRows out) {
        String needle = query.toLowerCase(Locale.ROOT).trim();
        if (!needle.isEmpty())
            for (SettingsPage page : SettingsPages.ALL) page.search(activity, needle, out);
        if (out.list.isEmpty()) out.note(needle.isEmpty() ? "Press OK on Search to type part of a setting's name." : "No settings found.");
    }

    private void load() {
        if (Theme.apply(activity)) {
            dialog.getWindow().setBackgroundDrawable(Theme.background());
            title.setTextColor(Theme.p.text);
            backButton.setTextColor(Theme.p.text);
            backButton.getOnFocusChangeListener().onFocusChange(backButton, backButton.hasFocus());
            heading.setTextColor(Theme.p.accent);
            detail.setTextColor(Theme.p.muted);
            hint.setTextColor(Theme.p.muted);
            if (menu.hasFocus()) menu.setSelector(selector());
            menu.invalidateViews();
            list.setSelector(selector());
        }
        Level level = levels.peek();
        int version = ++revision;
        if (pending != null) pending.cancel(false);
        SettingsRows fresh = new SettingsRows();
        if (level.background) {
            // Detach the old actions immediately. A refresh can replace even the same level.
            fresh.note("Loading…");
            pending = pages.submit(() -> {
                SettingsRows result = new SettingsRows();
                try { level.content.accept(result); }
                catch (RuntimeException | LinkageError e) {
                    result.list.clear();
                    result.note("Could not load settings.");
                    result.action("Retry", "", null, null).open = SettingsScreen::refresh;
                }
                activity.runOnUiThread(() -> {
                    if (version != revision || !current(level)) return;
                    pending = null;
                    rows = result.list;
                    adapter.notifyDataSetChanged();
                    if (list.hasFocus()) enter();
                    describe();
                });
            });
        } else {
            pending = null;
            level.content.accept(fresh);
        }
        rows = fresh.list;
        StringBuilder path = new StringBuilder();
        for (Iterator<Level> i = levels.descendingIterator(); i.hasNext();) {
            if (path.length() > 0) path.append("  ›  ");
            path.append(i.next().title);
        }
        heading.setText(path);
        adapter.notifyDataSetChanged();
        describe();
    }

    /** Rebuild the visible rows after a change, keeping the position. */
    void refresh() {
        if (!dialog.isShowing() || levels.isEmpty()) return;
        int position = list.getSelectedItemPosition();
        if (pending == null && position >= 0) levels.peek().position = position;
        load();
        if (pending == null && list.hasFocus() && position >= rows.size()) list.setSelection(rows.size() - 1);
    }

    private SettingsRows.Row selected() {
        int i = list.getSelectedItemPosition();
        return i >= 0 && i < rows.size() ? rows.get(i) : null;
    }

    private void describe() {
        SettingsRows.Row row = list.hasFocus() ? selected() : null;
        detail.setText(row == null ? "" : row.help);
        hint.setText(touch ? "" : row == null ? "→  Open     Back  Close"
            : row.note ? "←  Back" : "OK  Change     Hold OK  Details and reset     ←  Back");
    }

    private void open(int i) {
        if (i < 0 || i >= rows.size()) return;
        SettingsRows.Row row = rows.get(i);
        if (row.open == null) return;
        operation++;
        if (!row.enabled.getAsBoolean()) { toast("Unavailable with the current settings."); return; }
        row.open.accept(this);
    }

    private void details(int i) {
        if (i < 0 || i >= rows.size()) return;
        SettingsRows.Row row = rows.get(i);
        if (row.heading || row.note) return;
        operation++;
        List<String> labels = new ArrayList<>();
        boolean reset = row.reset != null && row.changed.getAsBoolean();
        labels.add("Close");
        if (!row.help.isEmpty()) labels.add(row.help);
        String value = row.value.get();
        if (!value.isEmpty() && !value.equals("›")) labels.add("Value  ·  " + value);
        if (!row.engine.isEmpty()) labels.add("Player option  ·  " + row.engine);
        if (row.reset != null) labels.add(reset ? "Reset to default" : "Already the default");
        Panel.showAt(activity, row.title, labels.toArray(new String[0]), 0, choice -> {
            if (reset && choice == labels.size() - 1) { row.reset.run(); refresh(); }
        });
    }

    private boolean current(Level level) {
        return showing() && !activity.isDestroyed() && !activity.isFinishing() && levels.peek() == level;
    }

    private BooleanSupplier picking;

    void pickBackup(android.content.Intent picker) {
        picking = request();
        try { activity.startActivityForResult(picker, Backup.REQUEST); }
        catch (RuntimeException e) { picking = null; toast("No file picker is available."); }
    }

    void backupResult(android.content.Intent data) {
        BooleanSupplier valid = picking;
        picking = null;
        if (valid != null && valid.getAsBoolean() && data != null && data.getData() != null)
            Backup.load(this, null, data.getData());
    }

    private BooleanSupplier request() {
        Level level = levels.peek();
        int id = ++operation;
        return () -> id == operation && current(level);
    }

    <T> void file(Supplier<T> work, Consumer<T> done) {
        BooleanSupplier current = request();
        files.execute(() -> {
            try {
                T result = work.get();
                activity.runOnUiThread(() -> { if (current.getAsBoolean()) done.accept(result); });
            } catch (RuntimeException | LinkageError e) {
                activity.runOnUiThread(() -> { if (current.getAsBoolean()) toast("Could not access the file."); });
            }
        });
    }

    void toast(String message) { Toast.makeText(activity, message, Toast.LENGTH_LONG).show(); }

    void confirm(String question, String action, Runnable run) {
        Panel.show(activity, question, new String[]{"Cancel", action}, i -> { if (i == 1) run.run(); });
    }

    void choose(String title, String[] labels, int current, IntConsumer set) {
        String[] shown = labels.clone();
        if (current >= 0 && current < shown.length) shown[current] = "✓  " + shown[current];
        Panel.showAt(activity, title, shown, Math.max(0, current), set);
    }

    void color(String title, int current, IntConsumer set) {
        int n = SettingsColors.VALUES.length, index = SettingsColors.index(current);
        String[] labels = Arrays.copyOf(SettingsColors.NAMES, n + 1);
        labels[n] = index < 0 ? "Custom  ·  " + SettingsColors.name(current) : "Custom…";
        choose(title, labels, index < 0 ? n : index, i -> {
            if (i < n) { set.accept(SettingsColors.VALUES[i]); return; }
            type(title, "Six hexadecimal digits for red, green and blue, such as FFA500.",
                String.format(Locale.ROOT, "%06X", current & 0xffffff), false, v -> {
                    int value = SettingsColors.parse(v);
                    if (value < 0) return "Use six digits such as FFA500.";
                    set.accept(value);
                    return null;
                });
        });
    }

    private void search() {
        type("Search settings", "Part of a setting's name, or a player option such as sub-margin.", query, false, v -> {
            query = v.trim();
            category = -1;
            select(0);
            menu.setSelection(0);
            if (query.isEmpty()) menu.requestFocus(); else enter();
            return null;
        });
    }

    private LinearLayout card(Dialog d, String title, String help) {
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        Window w = d.getWindow();
        w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        w.setDimAmount(.6f);
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(24), dp(20), dp(24), dp(18));
        GradientDrawable surface = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
            new int[]{Theme.p.panel, Theme.p.base});
        surface.setCornerRadius(dp(18));
        card.setBackground(surface);
        TextView name = text(title, 21, Theme.p.text);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        card.addView(name);
        if (!help.isEmpty()) {
            TextView info = text(help, 14, Theme.p.muted);
            info.setMaxLines(5);
            info.setEllipsize(TextUtils.TruncateAt.END);
            info.setPadding(0, dp(6), 0, dp(4));
            card.addView(info);
        }
        return card;
    }

    private void present(Dialog d, View content) {
        d.setContentView(content);
        d.show();
        d.getWindow().getDecorView().setSystemUiVisibility(activity.getWindow().getDecorView().getSystemUiVisibility());
        d.getWindow().setLayout(Math.min(dp(520), activity.getResources().getDisplayMetrics().widthPixels - dp(20)), -2);
    }

    private TextView button(String label, Runnable action) {
        TextView v = text(label, 16, Theme.p.text);
        v.setGravity(Gravity.CENTER);
        v.setFocusable(true);
        v.setClickable(true);
        v.setOnClickListener(x -> action.run());
        v.setOnFocusChangeListener((x, focused) -> {
            GradientDrawable shape = new GradientDrawable();
            shape.setColor(focused ? Theme.p.selected : Theme.p.field);
            shape.setCornerRadius(dp(10));
            if (focused) shape.setStroke(dp(2), Theme.p.accent);
            v.setBackground(shape);
        });
        v.getOnFocusChangeListener().onFocusChange(v, false);
        return v;
    }

    /** save returns an error message, or null to close the editor. */
    void type(String title, String help, String value, boolean secret, Function<String,String> save) {
        Dialog d = new Dialog(activity, android.R.style.Theme_Material_Dialog_NoActionBar);
        LinearLayout card = card(d, title, help);
        EditText field = new EditText(activity);
        field.setText(value);
        field.setSelectAllOnFocus(true);
        field.setSingleLine();
        field.setTextColor(Theme.p.text);
        field.setBackgroundTintList(android.content.res.ColorStateList.valueOf(Theme.p.accent));
        field.setTextSize(18);
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS |
            (secret ? InputType.TYPE_TEXT_VARIATION_PASSWORD : InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD));
        field.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        card.addView(field, -1, -2);
        TextView error = text("", 14, Theme.p.error);
        card.addView(error);
        Runnable done = () -> {
            String problem = save.apply(field.getText().toString());
            if (problem == null) d.dismiss(); else error.setText(problem);
        };
        field.setOnEditorActionListener((v, action, event) -> {
            if (event != null && event.getAction() != KeyEvent.ACTION_DOWN) return true;
            done.run();
            return true;
        });
        LinearLayout buttons = new LinearLayout(activity);
        buttons.setPadding(0, dp(12), 0, 0);
        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0, dp(46), 1);
        half.rightMargin = dp(10);
        buttons.addView(button("Cancel", d::dismiss), half);
        buttons.addView(button(title.startsWith("Search") ? "Search" : "OK", done), new LinearLayout.LayoutParams(0, dp(46), 1));
        card.addView(buttons);
        d.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE |
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN);
        present(d, card);
        field.requestFocus();
    }

    void number(String title, String help, double value, double standard, double min, double max,
                double step, int decimals, String unit, DoubleConsumer save) {
        Dialog d = new Dialog(activity, android.R.style.Theme_Material_Dialog_NoActionBar);
        LinearLayout card = card(d, title, help);
        double[] now = {value};
        TextView shown = text("", 32, Theme.p.accent);
        shown.setGravity(Gravity.CENTER);
        shown.setPadding(0, dp(10), 0, dp(2));
        ProgressBar bar = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1000);
        bar.setProgressTintList(android.content.res.ColorStateList.valueOf(Theme.p.accent));
        bar.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(Theme.p.border));
        TextView normal = text("", 14, Theme.p.muted);
        normal.setGravity(Gravity.CENTER);
        Runnable update = () -> {
            shown.setText("‹   " + SettingsRows.format(now[0], decimals) + unit + "   ›");
            bar.setProgress((int) Math.round(1000 * (now[0] - min) / (max - min)));
            normal.setText("Default " + SettingsRows.format(standard, decimals) + unit
                + (touch ? "" : "\n← →  Adjust     ↑ ↓  Larger steps     OK  Save     Back  Cancel"));
        };
        DoubleConsumer move = delta -> {
            now[0] = Math.max(min, Math.min(max, Math.round((now[0] + delta) / step) * step));
            update.run();
        };
        card.addView(shown, -1, -2);
        card.addView(bar, -1, dp(18));
        card.addView(normal, -1, -2);
        if (touch) {
            LinearLayout buttons = new LinearLayout(activity);
            buttons.setPadding(0, dp(12), 0, 0);
            for (Object[] b : new Object[][]{{"−", (Runnable) () -> move.accept(-step)}, {"+", (Runnable) () -> move.accept(step)},
                    {"Save", (Runnable) () -> { d.dismiss(); save.accept(now[0]); }}})
                buttons.addView(button((String) b[0], (Runnable) b[1]), new LinearLayout.LayoutParams(0, dp(48), 1));
            card.addView(buttons);
        }
        d.setOnKeyListener((x, key, event) -> {
            boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
            double scale = 1 + event.getRepeatCount() / 12;
            switch (key) {
                case KeyEvent.KEYCODE_DPAD_LEFT: if (down) move.accept(-step * scale); return true;
                case KeyEvent.KEYCODE_DPAD_RIGHT: if (down) move.accept(step * scale); return true;
                case KeyEvent.KEYCODE_DPAD_UP: if (down) move.accept(step * 10); return true;
                case KeyEvent.KEYCODE_DPAD_DOWN: if (down) move.accept(-step * 10); return true;
                case KeyEvent.KEYCODE_DPAD_CENTER: case KeyEvent.KEYCODE_ENTER: case KeyEvent.KEYCODE_NUMPAD_ENTER:
                    if (event.getAction() == KeyEvent.ACTION_UP) { d.dismiss(); save.accept(now[0]); }
                    return true;
                default: return false;
            }
        });
        update.run();
        present(d, card);
    }

    /** Waits for one button. Back cancels. held tells whether it was kept down. */
    void capture(String title, String help, BiConsumer<KeyEvent,Boolean> pressed) {
        Dialog d = new Dialog(activity, android.R.style.Theme_Material_Dialog_NoActionBar);
        LinearLayout card = card(d, title, help);
        TextView waiting = text("Press a button…", 24, Theme.p.accent);
        waiting.setGravity(Gravity.CENTER);
        waiting.setPadding(0, dp(18), 0, dp(12));
        card.addView(waiting, -1, -2);
        int[] pending = {0};
        boolean[] held = {false};
        d.setOnKeyListener((x, key, event) -> {
            if (key == KeyEvent.KEYCODE_BACK) {
                if (event.getAction() == KeyEvent.ACTION_UP) d.dismiss();
                return true;
            }
            if (KeyEvent.isModifierKey(key)) return true;
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                if (event.getRepeatCount() == 0) { pending[0] = key; held[0] = false; }
                else if (key == pending[0] && KeyRouter.held(event)) held[0] = true;
            } else if (key == pending[0]) {     // Ignore the release of the press that opened this.
                d.dismiss();
                pressed.accept(event, held[0]);
            }
            return true;
        });
        present(d, card);
    }

    private final BaseAdapter adapter = new BaseAdapter() {
        @Override public int getCount() { return rows.size(); }
        @Override public Object getItem(int i) { return rows.get(i); }
        @Override public long getItemId(int i) { return i; }
        @Override public boolean areAllItemsEnabled() { return false; }
        @Override public boolean isEnabled(int i) { return i < rows.size() && !rows.get(i).heading; }
        @Override public int getViewTypeCount() { return 2; }
        @Override public int getItemViewType(int i) { return rows.get(i).heading || rows.get(i).note ? 1 : 0; }
        @Override public View getView(int i, View old, ViewGroup parent) {
            SettingsRows.Row row = rows.get(i);
            if (row.heading || row.note) {
                TextView v = old == null ? text("", 13, Theme.p.muted) : (TextView) old;
                v.setText(row.heading ? row.title.toUpperCase(Locale.getDefault()) : row.title);
                v.setTextSize(row.heading ? 12 : 15);
                v.setLetterSpacing(row.heading ? .12f : 0);
                v.setTextColor(row.heading ? Theme.p.muted : Theme.p.text);
                v.setPadding(dp(14), dp(row.heading ? 14 : 7), dp(14), dp(6));
                return v;
            }
            LinearLayout v = (LinearLayout) old;
            if (v == null) {
                v = new LinearLayout(activity);
                v.setGravity(Gravity.CENTER_VERTICAL);
                v.setMinimumHeight(dp(touch ? 50 : 44));
                v.setPadding(dp(14), dp(6), dp(14), dp(6));
                TextView name = text("", 16, Theme.p.text), value = text("", 15, Theme.p.muted);
                value.setSingleLine();
                value.setEllipsize(TextUtils.TruncateAt.END);
                v.addView(name, -1, -2);
                v.addView(value, -2, -2);
            }
            boolean on = row.enabled.getAsBoolean(), changed = row.changed.getAsBoolean();
            TextView name = (TextView) v.getChildAt(0), value = (TextView) v.getChildAt(1);
            v.setOrientation(stacked ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams params = (LinearLayout.LayoutParams) name.getLayoutParams();
            params.width = stacked ? -1 : 0;
            params.weight = stacked ? 0 : 1;
            name.setMaxLines(stacked ? Integer.MAX_VALUE : 2);
            value.setGravity(stacked ? Gravity.START : Gravity.END);
            value.setMaxWidth(stacked ? Integer.MAX_VALUE : dp(300));
            name.setText(row.place.isEmpty() ? row.title : row.title + "\n" + row.place);
            name.setTextColor(on ? Theme.p.text : Theme.p.muted);
            value.setText(row.value.get());
            value.setVisibility(stacked && value.length() == 0 ? View.GONE : View.VISIBLE);
            value.setTextColor(!on ? Theme.p.muted : changed ? Theme.p.accent : Theme.p.muted);
            return v;
        }
    };
}
