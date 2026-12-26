// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.*;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.function.*;

/** The page of one disc: resume, movie, menu, titles, chapters and names. */
final class DiscPage {
    private final Activity activity;
    private final FrameLayout root;
    private final Disc disc;
    private final DiscSession.Host host;
    private final BooleanSupplier alive;
    private final Map<String, Runnable> extra;
    private final Consumer<AlertDialog> dialogs;
    private String message;
    private LinearLayout list;
    private TextView heading, status, note;
    private int firstDynamic;

    /** extra holds the rows of the source, such as unmounting. alive turns false once another page is shown. */
    static void show(Activity activity, FrameLayout root, Disc disc, String message, DiscSession.Host host,
                     Map<String, Runnable> extra, Runnable back, BooleanSupplier alive, Consumer<AlertDialog> dialogs) {
        DiscPage page = new DiscPage(activity, root, disc, message, host, extra, alive, dialogs);
        page.create(back);
        page.render();
        disc.load(activity, page::update);
    }

    private DiscPage(Activity activity, FrameLayout root, Disc disc, String message, DiscSession.Host host,
                     Map<String, Runnable> extra, BooleanSupplier alive, Consumer<AlertDialog> dialogs) {
        this.activity = activity;
        this.root = root;
        this.disc = disc;
        this.message = message;
        this.host = host;
        this.extra = extra;
        this.alive = alive;
        this.dialogs = dialogs;
    }

    private void update() { if (alive.getAsBoolean()) render(); }
    private int dp(float n) { return Math.round(n * activity.getResources().getDisplayMetrics().density); }

    private TextView text(String value, int size, int color) {
        TextView v = new TextView(activity);
        v.setText(value);
        v.setTextSize(size);
        v.setTextColor(color);
        v.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return v;
    }

    private void row(LinearLayout list, String id, String name, String detail, Runnable action) {
        LinearLayout v = new LinearLayout(activity);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setGravity(Gravity.CENTER_VERTICAL);
        v.setMinimumHeight(dp(54));
        v.setPadding(dp(18), dp(8), dp(18), dp(8));
        v.setFocusable(true);
        v.setClickable(true);
        v.setTag(id);
        v.setContentDescription(detail.isEmpty() ? name : name + ", " + detail);
        TextView title = text(name, 18, Theme.p.text);
        title.setSingleLine();
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        v.addView(title);
        if (!detail.isEmpty()) {
            TextView line = text(detail, 14, Theme.p.muted);
            line.setSingleLine();
            line.setEllipsize(android.text.TextUtils.TruncateAt.END);
            v.addView(line);
        }
        v.setOnFocusChangeListener((view, focus) -> {
            GradientDrawable shape = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                focus ? new int[]{Theme.p.selected, Theme.p.field} : new int[]{Theme.p.field, Theme.p.panel});
            shape.setCornerRadius(dp(10));
            shape.setStroke(dp(focus ? 2 : 1), focus ? Theme.p.accent : Theme.p.border);
            view.setBackground(shape);
        });
        v.getOnFocusChangeListener().onFocusChange(v, false);
        // A queued click can outlive its row even while the page is still open.
        v.setOnClickListener(view -> {
            if (alive.getAsBoolean() && view.isAttachedToWindow()) action.run();
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(8);
        list.addView(v, lp);
    }

    private String status() {
        DiscInfo info = disc.info;
        if (disc.failed) return "No readable DVD or Blu-ray layout found";
        if (info == null) return "Reading the disc…";
        String line = info.bluray ? "Blu-ray" : "DVD";
        if (disc.usb) line += "  ·  USB drive";
        else if (disc.folder == null) line += "  ·  Image file";
        if (!disc.scanned) return line + "  ·  Reading titles…";
        line += "  ·  " + info.titles.size() + (info.titles.size() == 1 ? " title" : " titles");
        if (disc.naming) line += "  ·  Looking for names…";
        if (info.menu == DiscInfo.JAVA_MENU) line += "  ·  Java menu. This device plays the titles without it";
        return line;
    }

    private void play(DiscSession session) { host.restart(session); }
    private void play(int target, int chapter) { play(DiscSession.start(activity, host, disc, target, chapter)); }

    private void create(Runnable back) {
        root.removeAllViews();
        root.setBackground(new GradientDrawable(GradientDrawable.Orientation.TR_BL,
            new int[]{Theme.p.panel, Theme.p.base}));
        ScrollView scroll = new ScrollView(activity);
        scroll.setFillViewport(true);
        scroll.setFocusable(false);
        list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        int side = dp(TouchControls.enabled(activity) ? 16 : 52);
        list.setPadding(side, dp(28), side, dp(30));
        scroll.addView(list);
        root.addView(scroll);
        heading = text("", 28, Theme.p.text);
        heading.setTypeface(Typeface.DEFAULT_BOLD);
        heading.setSingleLine();
        heading.setEllipsize(android.text.TextUtils.TruncateAt.END);
        if (TouchControls.enabled(activity)) {
            LinearLayout header = new LinearLayout(activity);
            Library.addBack(header, () -> { if (alive.getAsBoolean()) back.run(); });
            header.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
            list.addView(header, -1, dp(48));
        } else list.addView(heading);
        status = text("", 15, Theme.p.accent);
        status.setLines(2);
        status.setEllipsize(android.text.TextUtils.TruncateAt.END);
        status.setPadding(0, dp(6), 0, dp(12));
        list.addView(status);
        note = text("", 15, Theme.p.text);
        note.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        note.setPadding(0, 0, 0, dp(14));
        list.addView(note);
        // Keep the drive controls and their position independent of the scan.
        for (Map.Entry<String, Runnable> entry : extra.entrySet())
            row(list, entry.getKey(), entry.getKey(), "", entry.getValue());
        firstDynamic = list.getChildCount();
    }

    private void render() {
        View previous = list.findFocus();
        heading.setText(disc.title());
        status.setText(status());
        note.setVisibility(message == null || message.isEmpty() ? View.GONE : View.VISIBLE);
        note.setText(message);
        list.removeViews(firstDynamic, list.getChildCount() - firstDynamic);
        DiscInfo info = disc.info;
        if (info != null) {
            String resume = DiscSession.resumeLabel(activity, disc);
            if (resume != null) row(list, "resume", resume, "", () -> {
                DiscSession session = DiscSession.resume(activity, host, disc);
                if (session != null) play(session);
            });
            DiscInfo.Title feature = info.feature();
            row(list, "movie", info.bluray ? "Play Blu-ray movie" : "Play DVD movie", feature == null ? "" :
                info.display(feature) + "  ·  " + DiscInfo.clock(feature.ms), () -> play(DiscSession.MOVIE, 0));
            if (info.menu == DiscInfo.MENU) row(list, "menu", "Disc menu", "", () -> play(DiscSession.MENU, 0));
            if (info.titles.size() > 1) row(list, "titles", "Titles and episodes", info.titles.size() + " on this disc", this::titles);
            if (feature != null && feature.chapters > 1) row(list, "chapters", "Chapters",
                feature.chapters + " in " + info.display(feature), () -> chapters(feature));
            if (!info.titles.isEmpty()) {
                if (info.bluray) row(list, "names", "Episode and bonus names  ·  " + (DiscNames.online(activity) ?
                    "From the disc and the internet" : "From the disc only"), "", () -> DiscNames.show(activity, this::rename));
                row(list, "rename", "Name a title", "", this::name);
            }
            row(list, "buffer", "Buffer before direct playback  ·  " + DiscSession.prerollLabel(activity), "",
                () -> DiscSession.choosePreroll(activity, this::update));
        }
        // Ejecting and unmounting come first on the page, but never get the focus by themselves.
        // It waits on the status line until something can play.
        boolean waiting = previous == null || previous == status;
        if (!waiting && previous.hasFocus()) return;
        View target = waiting ? null : list.findViewWithTag(previous.getTag());
        if (target == null) target = list.findViewWithTag("resume");
        if (target == null) target = list.findViewWithTag("movie");
        if (target == null) target = status;
        status.setFocusable(target == status);
        target.requestFocus();
    }

    private void rename() { if (alive.getAsBoolean()) { disc.rename(activity, this::update); render(); } }

    /** Names and running times, two lines per title. */
    static String[] rows(Activity a, Disc disc, List<DiscInfo.Title> titles, int playing) {
        String[] rows = new String[titles.size()];
        for (int i = 0; i < rows.length; i++) {
            DiscInfo.Title title = titles.get(i);
            long at = DiscSession.saved(a, disc, title.key);
            String name = disc.info.titles.contains(title) ? disc.info.display(title) : "Title " + (i + 1);
            rows[i] = (title.key == playing ? "✓  " : "") + name + "\n"
                + (at >= 5000 ? "Resume at " + DiscInfo.clock(at) + "  ·  " : "") + disc.info.details(title);
        }
        return rows;
    }

    private void choose(String title, String[] rows, IntConsumer action) {
        dialogs.accept(Panel.show(activity, title, rows, i -> { if (alive.getAsBoolean()) action.accept(i); }));
    }

    private void titles() {
        List<DiscInfo.Title> titles = disc.info.titles;
        choose("Titles", rows(activity, disc, titles, -1), i -> play(titles.get(i).key, 0));
    }

    private void chapters(DiscInfo.Title title) { chapters(title, 0); }

    private void chapters(DiscInfo.Title title, int selected) {
        boolean others = disc.info.titles.size() > 1;
        String[] rows = new String[title.chapters + (others ? 1 : 0)];
        for (int i = 0; i < title.chapters; i++)
            rows[i] = "Chapter " + (i + 1) + (i < title.marks.length ? "   " + DiscInfo.clock(title.marks[i]) : "");
        if (others) rows[title.chapters] = "Another title…";
        dialogs.accept(Panel.showAt(activity, disc.info.display(title), rows, selected, i -> {
            if (!alive.getAsBoolean()) return;
            if (i < title.chapters) { play(title.key, i == 0 ? DiscSession.FROM_START : i); return; }
            List<DiscInfo.Title> titles = new ArrayList<>(disc.info.titles);
            titles.removeIf(t -> t.chapters < 2);
            AlertDialog dialog = Panel.show(activity, "Chapters of", rows(activity, disc, titles, title.key),
                    j -> { if (alive.getAsBoolean()) chapters(titles.get(j)); });
            dialog.setOnCancelListener(d -> { if (alive.getAsBoolean()) chapters(title, i); });
            dialogs.accept(dialog);
        }));
    }

    private void name() {
        List<DiscInfo.Title> titles = disc.info.titles;
        choose("Name a title", rows(activity, disc, titles, -1), i -> {
            DiscInfo.Title title = titles.get(i);
            EditText input = new EditText(activity);
            input.setSingleLine();
            input.setText(title.name == null ? "" : title.name);
            AlertDialog dialog = new AlertDialog.Builder(activity).setTitle(disc.info.display(title)).setView(input)
                .setMessage("Saved on this device and used before any automatic name. Leave empty to remove it.")
                .setNegativeButton("Cancel", null).setPositiveButton("Save", (d, w) -> {
                    if (!DiscNames.save(activity, disc.info, title, input.getText().toString()))
                        message = "Could not save the name";
                    rename();
                }).create();
            dialogs.accept(dialog);
            dialog.show();
        });
    }
}
