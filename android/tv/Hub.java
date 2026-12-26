// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;
import io.github.solosaftis.vlccraft.core.Media;
import java.io.File;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;

/**
 * Library, folders, network, playlists, podcasts and tools. Keeps a stack of screens over the
 * activity's root view. TV.java owns playback and calls the few methods marked "TV".
 */
final class Hub {
    /** Permission request code. DiscKeys uses 15. */
    static final int ACCESS = 16;
    static final int WRITE_METADATA = 17;
    Runnable metadataResult;
    /** What the hub needs from the player activity. */
    interface Host {
        FrameLayout root();
        void play(List<Library.Entry> queue, int index);
        void home(String message);
        /** Disc folders and images belong to the disc pages. False when this is not a disc. */
        boolean disc(File file);
        /** A disc image that only its content address can open. */
        void image(Uri uri, String name);
    }

    final Activity activity;
    final Host host;
    final Handler main = new Handler(Looper.getMainLooper());
    final Logins logins;
    final Artwork artwork;
    final Marks marks;
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 5, TimeUnit.SECONDS, new LinkedBlockingQueue<>());
    private final ExecutorService jobs = Executors.newCachedThreadPool();
    private final Deque<Screen> stack = new ArrayDeque<>();
    private final Map<String,String[]> arguments = new HashMap<>();
    /** Subtitles found next to files on a share. */
    final Map<String,List<String>> sidecars = new HashMap<>();
    /** A file picker that was opened from playback, and the way back there. */
    private Screen overlay;
    private Runnable overlayClosed;
    /** Changes when pages are left, so that network searches start again on return. */
    int visits;
    /** Chosen "Add to queue" items while nothing plays. */
    final List<Library.Entry> pending = new ArrayList<>();
    private boolean resume;
    private int revision;
    private View page;
    private AbsListView list;
    private LinearLayout tools;
    private FrameLayout area;
    private TextView status, heading;
    private Media media;
    private WifiManager.MulticastLock multicast;

    Hub(Activity a, Host host) {
        activity = a;
        this.host = host;
        logins = new Logins(a);
        artwork = new Artwork(a);
        marks = new Marks(a);
        if (!AppSettings.of(a).history()) WatchNext.clear(a);
        worker.allowCoreThreadTimeOut(true);
        // Loading the engine is not needed to draw Home.
    }

    SharedPreferences prefs() { return activity.getSharedPreferences("hub", Context.MODE_PRIVATE); }
    int dp(int n) { return Math.round(n * activity.getResources().getDisplayMetrics().density); }
    boolean gone() { return activity.isDestroyed() || activity.isFinishing(); }
    void toast(String s) { if (!gone()) Toast.makeText(activity, s, Toast.LENGTH_LONG).show(); }

    /** The browser engine, created on first use. Any thread. */
    synchronized Media media() {
        if (media == null) {
            media = new Media();
            Media.prompts(logins);
        }
        return media;
    }

    /** Multicast is dropped by Wi-Fi drivers unless an app asks for it. */
    synchronized void multicast(boolean on) {
        try {
            if (on && multicast == null) {
                multicast = activity.getApplicationContext().getSystemService(WifiManager.class).createMulticastLock("VLCCraft discovery");
                multicast.setReferenceCounted(false);
            }
            if (multicast == null) return;
            if (on) multicast.acquire(); else multicast.release();
        } catch (RuntimeException ignored) {
            // Wired TVs can lack a Wi-Fi service.
        }
    }

    interface Job { Runnable run() throws IOException; }
    /** Runs off the main thread, then the returned action on it. Errors become a toast. */
    void background(Job job) {
        background(jobs, job);
    }

    // Queue additions before the next page read, even when Back is pressed immediately.
    void playlistEdit(Job job) { background(worker, job); }

    private void background(ExecutorService executor, Job job) {
        if (executor.isShutdown()) return; // The activity closed.
        executor.execute(() -> {
            Runnable after;
            try { after = job.run(); }
            catch (IOException e) { after = () -> toast(message(e)); }
            catch (RuntimeException | LinkageError e) {
                android.util.Log.w("VLCCraft", "Background task failed: " + e.getClass().getSimpleName());
                after = () -> toast("That did not work. Try again.");
            }
            Runnable done = after;
            if (done != null) main.post(() -> { if (!gone()) done.run(); });
        });
    }

    private static String message(IOException e) {
        // Only our own messages are safe to show. System ones can contain paths or addresses.
        return e instanceof Problem ? e.getMessage() : "Could not read this source. Check access and the connection.";
    }
    static final class Problem extends IOException {
        Problem(String message) { super(message); }
    }

    private java.util.function.Consumer<android.content.Intent> result;
    /** Starts a system screen. False when this device has none for it. */
    boolean ask(android.content.Intent intent, java.util.function.Consumer<android.content.Intent> done) {
        android.content.ComponentName target = intent.resolveActivity(activity.getPackageManager());
        if (target == null || "com.android.tv.frameworkpackagestubs".equals(target.getPackageName())) return false;
        try { activity.startActivityForResult(intent, 30); }
        catch (android.content.ActivityNotFoundException | SecurityException e) { return false; }
        result = done;
        return true;
    }

    /** System confirmation, for example before another app's file is changed. */
    boolean ask(android.content.IntentSender sender, java.util.function.Consumer<android.content.Intent> done) {
        try { activity.startIntentSenderForResult(sender, 30, null, 0, 0, 0); }
        catch (android.content.IntentSender.SendIntentException | RuntimeException e) { return false; }
        result = done;
        return true;
    }

    // TV

    /** A system screen was started and has not answered yet. */
    boolean waiting() { return result != null; }

    void result(int code, android.content.Intent data) {
        java.util.function.Consumer<android.content.Intent> done = result;
        result = null;
        if (done != null) done.accept(code == Activity.RESULT_OK ? data == null ? new android.content.Intent() : data : null);
    }

    boolean showing() { return page != null && page.getParent() != null; }

    /** Called before playback or Home replaces the page. */
    void hide(boolean playing) {
        revision++;
        boolean shown = showing();
        if (playing && shown) resume = true;
        remember();
        page = null;
        list = null;
        if (shown) {
            visits++;
            multicast(false);
            Media old = media;
            if (old != null) background(() -> { old.cancel(); old.stopDiscovery(); return null; });
        }
        if (playing) return;
        resume = false;
        for (Screen s : stack) s.closed();
        stack.clear();
        overlay = null;
    }

    boolean returning() { return resume && !stack.isEmpty(); }

    /** After playback started from a page. True when the page is shown again. */
    boolean back() {
        if (!returning()) return false;
        resume = false;
        reload();
        return true;
    }

    /** Remote Back while a page is showing. */
    void pop() {
        Screen top = stack.poll();
        if (top != null) top.closed();
        if (top != null && top == overlay) { leave().run(); return; }
        if (!stack.isEmpty()) { list = null; reload(); }
        else host.home("");
    }

    /** Removes a screen and everything above it, for example when a file was picked. */
    void unwind(Screen first) {
        if (!stack.contains(first)) return;
        Screen gone;
        do { gone = stack.pop(); gone.closed(); } while (gone != first);
        list = null;
        if (first == overlay) leave();
        else if (!stack.isEmpty()) reload();
    }

    /** Opens a page from playback. closed runs when the user backs out of it. */
    void over(Screen first, Runnable closed) {
        overlay = first;
        overlayClosed = closed;
        list = null;
        stack.push(first);
        reload();
    }
    private Runnable leave() {
        Runnable next = overlayClosed;
        overlay = null;
        overlayClosed = null;
        hide(true);
        resume = !stack.isEmpty();
        return next;
    }

    /** Playback of an item really started. */
    void started(Library.Entry e) { marks.played(e.uri.toString()); }

    /** Playback was stopped at now, or ended by PlaybackPolicy.ended(). TV.java stores positions of local files itself. */
    void stopped(Library.Entry e, long now, long duration, boolean ended) {
        if (e == null || e.music && !Podcasts.known(activity, e.uri)) return;
        String uri = e.uri.toString();
        if (Podcasts.known(activity, e.uri)) { Podcasts.stopped(activity, e.uri, now, duration, ended); return; }
        if (Address.keep(uri)) marks.position(uri, ended || now < 5000 ? 0 : now);
        if (ended) marks.watched(uri, true);
        WatchNext.update(activity, e, ended ? 0 : now, duration);
    }

    /** Where to continue. Zero for the start. */
    long position(Uri uri) {
        String s = uri.toString();
        if (Podcasts.known(activity, uri)) return Podcasts.position(activity, uri);
        return Network.valid(uri) && !Address.keep(s) ? 0 : marks.position(s);
    }

    private final Set<String> expanded = new HashSet<>();
    /** A web address that ended without playing can be a playlist. True once per address. */
    boolean expand(Uri uri) { return Network.valid(uri) && expanded.add(uri.toString()); }

    void close() {
        revision++;
        for (Screen s : stack) s.closed();
        stack.clear();
        multicast(false);
        worker.shutdownNow();
        jobs.shutdown();
        artwork.close();
        Media old;
        synchronized (this) { old = media; media = null; }
        if (old != null) {
            old.cancel();
            new Thread(old::close, "VLCCraft browser close").start();
        }
    }

    /** Extra media options for an item, as ":name=value". Set before playback. */
    void arguments(Uri uri, String... options) {
        if (options.length == 0) arguments.remove(uri.toString());
        else arguments.put(uri.toString(), options);
    }
    List<String> arguments(Uri uri) {
        List<String> out = new ArrayList<>();
        String[] own = arguments.get(uri.toString());
        if (own != null) Collections.addAll(out, own);
        String slaves = Tracks.slaves(activity, uri);
        if (EngineOptions.autoSubtitles(activity)) for (String next : sidecars.getOrDefault(uri.toString(), Collections.emptyList()))
            if (next.indexOf('#') < 0 && !("#" + slaves + "#").contains("#" + next + "#")) slaves += (slaves.isEmpty() ? "" : "#") + next;
        if (!slaves.isEmpty()) out.add(":input-slave=" + slaves);
        List<String> secondary = LoginRequests.slaves(out);
        if (Network.valid(uri) || !secondary.isEmpty()) media(); // Install prompts even for a local file with a network track.
        accessing(uri.toString());
        for (String next : secondary) accessing(next);
        return out;
    }
    private final List<LoginRequests.Request> accesses = new ArrayList<>();
    /** The player opens this address too. Main thread. */
    void accessing(String uri) { accesses.add(logins.opening(uri)); }
    /** Everything the player opened. Run the result after that player has closed. */
    Runnable accessed() {
        List<LoginRequests.Request> old = new ArrayList<>(accesses);
        accesses.clear();
        return () -> { for (LoginRequests.Request r : old) Logins.closed(r); };
    }

    void play(List<Library.Entry> queue, int index) { host.play(queue, index); }

    void start(Screen first) {
        for (Screen s : stack) s.closed();
        stack.clear();
        overlay = null;
        open(first);
    }
    void open(Screen next) {
        remember();
        list = null; // The old list must not set the new page's row.
        stack.push(next);
        reload();
    }
    Screen top() { return stack.peek(); }

    private void remember() {
        Screen top = stack.peek();
        if (top == null || list == null || !showing()) return;
        if (list.getSelectedItemPosition() >= 0) top.selected = list.getSelectedItemPosition();
        top.toolFocus = tools.hasFocus();
        if (top.toolFocus) top.toolIndex = tools.indexOfChild(tools.findFocus());
    }

    /** Loads the top screen again and keeps the selected row. */
    void reload() {
        Screen s = stack.peek();
        if (s == null || gone()) return;
        remember();
        int id = ++revision;
        if (!showing()) frame();
        list = null;
        area.removeAllViews();
        tools.removeAllViews();
        heading.setText(s.heading());
        status.setText("Loading…");
        if (media != null) media.cancel();
        worker.execute(() -> {
            String[] failure = {null};
            s.rows.clear();
            s.tools.clear();
            try { s.load(); }
            catch (IOException e) { failure[0] = message(e); }
            catch (RuntimeException | LinkageError e) {
                android.util.Log.w("VLCCraft", "Page failed: " + s.getClass().getSimpleName() + " " + e);
                failure[0] = "Could not load this page.";
            }
            List<Screen.Row> rows = new ArrayList<>(s.rows);
            List<Screen.Tool> buttons = new ArrayList<>(s.tools);
            main.post(() -> { if (current(s, id)) draw(s, rows, buttons, failure[0], id); });
        });
    }

    private boolean current(Screen s, int id) {
        return id == revision && s == top() && showing() && !gone();
    }

    void reloadAt(int at) {
        list = null;
        top().selected = at;
        top().toolFocus = false;
        reload();
    }

    /** For a changed order or filter, where the old row number means nothing. */
    void reloadTop() {
        remember();
        list = null;
        if (top() != null) top().selected = 0;
        reload();
    }

    private TextView label(String text, int size) {
        TextView v = new TextView(activity);
        v.setText(text);
        v.setTextSize(size);
        v.setSingleLine();
        v.setEllipsize(TextUtils.TruncateAt.END);
        v.setTextColor(Theme.p.text);
        v.setGravity(Gravity.CENTER_VERTICAL);
        return v;
    }

    private void frame() {
        boolean touch = TouchControls.enabled(activity);
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        int side = dp(touch ? 14 : 44);
        body.setPadding(side, dp(touch ? 10 : 22), side, dp(12));
        body.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{Theme.p.panel, Theme.p.base}));
        heading = label("", 25);
        heading.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout header = new LinearLayout(activity);
        if (touch) Library.addBack(header, () -> { if (page == body && showing()) pop(); });
        header.addView(heading, new LinearLayout.LayoutParams(0, -1, 1));
        body.addView(header, -1, dp(touch ? 48 : 46));
        tools = new LinearLayout(activity);
        HorizontalScrollView strip = new HorizontalScrollView(activity);
        strip.setHorizontalScrollBarEnabled(false);
        strip.setFocusable(false);
        strip.addView(tools, -2, -2);
        body.addView(strip, -1, -2);
        area = new FrameLayout(activity);
        area.setId(View.generateViewId());
        body.addView(area, new LinearLayout.LayoutParams(-1, 0, 1));
        status = label("", 14);
        status.setTextColor(Theme.p.accent);
        body.addView(status, -1, dp(32));
        FrameLayout root = host.root();
        root.removeAllViews();
        root.addView(body, -1, -1);
        page = body;
        list = null;
    }

    private void style(TextView v, boolean focused, boolean on) {
        GradientDrawable shape = new GradientDrawable();
        shape.setCornerRadius(dp(9));
        shape.setColor(focused ? Theme.p.accent : on ? Theme.p.selected : Theme.p.field);
        if (focused || on) shape.setStroke(dp(1), focused ? Theme.p.onAccent : Theme.p.accent);
        v.setBackground(shape);
        v.setTextColor(focused ? Theme.p.onAccent : on ? Theme.p.accent : Theme.p.text);
    }

    private void draw(Screen s, List<Screen.Row> rows, List<Screen.Tool> buttons, String failure, int render) {
        heading.setText(s.heading());
        int heldTool = s.toolFocus ? s.toolIndex : -1;
        for (Screen.Tool t : buttons) {
            TextView v = label(t.label, 15);
            v.setGravity(Gravity.CENTER);
            v.setPadding(dp(15), 0, dp(15), 0);
            v.setFocusable(true);
            v.setOnClickListener(x -> { if (current(s, render)) t.run.run(); });
            v.setOnFocusChangeListener((x, focused) -> style(v, focused, t.on));
            v.setOnKeyListener((x, key, event) -> {
                if (!current(s, render) || key != KeyEvent.KEYCODE_DPAD_DOWN || list == null || list.getCount() == 0) return false;
                if (event.getAction() == KeyEvent.ACTION_DOWN) focusList(s.selected);
                return true;
            });
            style(v, false, t.on);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, dp(42));
            lp.setMarginEnd(dp(8));
            lp.bottomMargin = dp(10);
            tools.addView(v, lp);
        }
        if (failure != null) rows.clear();
        boolean touch = TouchControls.enabled(activity);
        GradientDrawable selector = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[]{Theme.p.selected, Theme.p.field});
        selector.setCornerRadius(dp(9));
        selector.setStroke(dp(2), Theme.p.accent);
        if (s.grid) {
            GridView g = new GridView(activity);
            g.setNumColumns(touch ? GridView.AUTO_FIT : 5);
            g.setColumnWidth(dp(150));
            g.setHorizontalSpacing(dp(10));
            g.setVerticalSpacing(dp(10));
            list = g;
        } else {
            ListView l = new ListView(activity);
            l.setDivider(new ColorDrawable(Theme.p.border));
            l.setDividerHeight(dp(1));
            l.setOnKeyListener((v, key, event) -> current(s, render) && Panel.page(l, key, event));
            list = l;
        }
        list.setSelector(selector);
        list.setAdapter(new Adapter(rows, s.grid));
        list.setOnItemClickListener((p, v, i, id) -> {
            if (!current(s, render)) return;
            s.selected = i;
            if (rows.get(i).open != null) rows.get(i).open.run();
        });
        list.setOnItemLongClickListener((p, v, i, id) -> {
            if (!current(s, render)) return true;
            s.selected = i;
            if (rows.get(i).menu != null) rows.get(i).menu.run();
            return true;
        });
        list.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> p, View v, int i, long id) { if (current(s, render)) s.selected = i; }
            @Override public void onNothingSelected(AdapterView<?> p) {}
        });
        area.addView(list, -1, -1);
        String hint = s.status;
        if (hint.isEmpty() && !rows.isEmpty()) {
            boolean menu = false;
            for (Screen.Row r : rows) menu |= r.menu != null;
            hint = touch ? menu ? "Hold for options" : "" : "OK   Open" + (menu ? "     ·     Hold OK or Menu   Options" : "") + "     ·     Back";
        }
        // The middle of the page already says why it is empty.
        status.setText(failure != null || rows.isEmpty() ? "" : hint);
        if (failure != null || rows.isEmpty()) {
            TextView note = label(failure != null ? failure : s.empty, 18);
            note.setSingleLine(false);
            note.setGravity(Gravity.CENTER);
            note.setFocusable(tools.getChildCount() == 0);
            note.setDefaultFocusHighlightEnabled(false);
            area.addView(note, -1, -1);
            list.setFocusable(false);
            if (tools.getChildCount() > 0) tools.getChildAt(Math.max(0, Math.min(heldTool, tools.getChildCount() - 1))).requestFocus();
            else note.requestFocus();
        } else if ((heldTool >= 0 || s.toolFocus) && tools.getChildCount() > 0) {
            list.setSelection(Math.min(s.selected, rows.size() - 1));
            tools.getChildAt(Math.max(0, Math.min(heldTool, tools.getChildCount() - 1))).requestFocus();
        } else focusList(s.selected);
        s.toolFocus = false;
    }

    private void focusList(int at) {
        list.requestFocus();
        list.setSelection(Math.max(0, Math.min(at, list.getCount() - 1)));
    }

    /** Menu key on a page opens the selected row's options. */
    boolean menuKey() {
        Screen s = stack.peek();
        if (!showing() || s == null || list == null || !list.hasFocus()) return false;
        int at = list.getSelectedItemPosition();
        Object row = at < 0 ? null : list.getItemAtPosition(at);
        if (!(row instanceof Screen.Row) || ((Screen.Row) row).menu == null) return false;
        ((Screen.Row) row).menu.run();
        return true;
    }

    private final class Adapter extends BaseAdapter {
        private final List<Screen.Row> rows;
        private final boolean grid;
        Adapter(List<Screen.Row> rows, boolean grid) { this.rows = rows; this.grid = grid; }
        @Override public int getCount() { return rows.size(); }
        @Override public Screen.Row getItem(int i) { return rows.get(i); }
        @Override public long getItemId(int i) { return i; }
        @Override public View getView(int i, View old, ViewGroup parent) {
            Cell cell = old == null ? new Cell(grid) : (Cell) old;
            cell.bind(rows.get(i), i == 0 ? null : rows.get(i - 1));
            return cell;
        }
    }

    private final class Cell extends LinearLayout {
        private final ImageView image = new ImageView(activity);
        private final TextView symbol = label("", 24), title = label("", 17), detail = label("", 14), section = label("", 12);
        private final ProgressBar bar = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);

        Cell(boolean grid) {
            super(activity);
            setOrientation(VERTICAL);
            setPadding(dp(grid ? 8 : 12), dp(8), dp(grid ? 8 : 12), dp(8));
            FrameLayout art = new FrameLayout(activity);
            GradientDrawable box = new GradientDrawable();
            box.setColor(Theme.p.field);
            box.setCornerRadius(dp(6));
            art.setBackground(box);
            art.setClipToOutline(true);
            symbol.setGravity(Gravity.CENTER);
            symbol.setTextColor(Theme.p.accent);
            art.addView(symbol, -1, -1);
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            art.addView(image, -1, -1);
            title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            detail.setTextColor(Theme.p.muted);
            section.setTextColor(Theme.p.accent);
            section.setLetterSpacing(.1f);
            bar.setProgressTintList(android.content.res.ColorStateList.valueOf(Theme.p.accent));
            bar.setMax(100);
            LinearLayout words = new LinearLayout(activity);
            words.setOrientation(VERTICAL);
            words.setGravity(Gravity.CENTER_VERTICAL);
            if (grid) {
                addView(art, -1, dp(98));
                title.setTextSize(15);
                detail.setTextSize(13);
                words.setPadding(dp(2), dp(4), 0, 0);
                words.addView(title, -1, dp(22));
                words.addView(detail, -1, dp(19));
                words.addView(bar, -1, dp(6));
                addView(words, -1, dp(52));
            } else {
                addView(section, -1, dp(22));
                LinearLayout line = new LinearLayout(activity);
                line.setGravity(Gravity.CENTER_VERTICAL);
                line.addView(art, dp(72), dp(42));
                words.setPadding(dp(14), 0, 0, 0);
                words.addView(title, -1, dp(25));
                words.addView(detail, -1, dp(20));
                words.addView(bar, -1, dp(5));
                line.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
                addView(line, -1, -2);
                symbol.setTextSize(19);
            }
        }

        void bind(Screen.Row r, Screen.Row before) {
            title.setText(r.marked ? "✓  " + r.title : r.title);
            title.setTextColor(r.marked ? Theme.p.accent : Theme.p.text);
            detail.setText(r.detail);
            detail.setVisibility(r.detail.isEmpty() ? GONE : VISIBLE);
            section.setText(r.section == null ? "" : r.section.toUpperCase(Locale.getDefault()));
            section.setVisibility(r.section != null && (before == null || !r.section.equals(before.section)) ? VISIBLE : GONE);
            bar.setProgress(r.progress);
            bar.setVisibility(r.progress > 0 ? VISIBLE : GONE);
            symbol.setText(r.symbol);
            setContentDescription(r.title + (r.detail.isEmpty() ? "" : ", " + r.detail));
            artwork.show(image, r.art);
        }
    }
}
