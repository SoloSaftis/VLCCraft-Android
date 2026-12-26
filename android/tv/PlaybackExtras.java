// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.os.*;
import android.text.InputType;
import android.util.Rational;
import android.view.*;
import android.widget.EditText;
import io.github.solosaftis.vlccraft.core.Player;
import io.github.solosaftis.vlccraft.core.PlayerExtras;
import java.io.File;
import java.util.*;

/** Player features that need only small hooks in TV: picture engine, overlays, recording, chapters, PiP and background music. */
final class PlaybackExtras {
    /** What TV offers. All calls on the main thread. */
    interface Host {
        Player player();
        void show(String message);
        /** Reopen the current item at its position. False when it cannot. */
        boolean restart();
        void dialog(AlertDialog dialog);
        ViewGroup root();
        SurfaceView video();
        boolean music();
        boolean paused();
        String title();
        void fit();
        /** Plain reasons for how the chosen audio track reaches the output. */
        List<String> audioReasons();
        /** A settings panel opened outside playback has closed. */
        void refresh();
    }

    private final Activity activity;
    private final Host host;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile PictureEngine engine;
    private long[] chapters = new long[0];
    private long chaptersAt;
    private boolean looking, moving, shapeKnown;
    private View navigation;
    private PictureConfig movingConfig;
    boolean touchNavigation() { return navigation != null; }
    private int[] shape;
    private float zoom = 1, panX = .5f, panY = .5f;

    PlaybackExtras(Activity activity, Host host) { this.activity = activity; this.host = host; }

    private SharedPreferences prefs() { return activity.getSharedPreferences("playback", Context.MODE_PRIVATE); }

    // ---- Automatic choices --------------------------------------------------------------------

    private DeviceProbe probe;
    private volatile PlaybackPlan plan;
    private boolean cooled;

    void start() {
        probe = new DeviceProbe(activity, () -> {});
        probe.start();
    }
    void destroy() { if (probe != null) probe.stop(); }
    DeviceProbe probe() { return probe; }

    /** Worker thread. Decides decoder, HDR path and refresh rate for a file that is about to open. */
    PlaybackPlan plan(VideoInfo info, SharedPreferences saved) {
        PlaybackPlan.Choice c = new PlaybackPlan.Choice();
        c.software = saved.getBoolean("software", false);
        c.match = saved.getBoolean("match", true);
        c.hdr = saved.getInt("hdr", PlaybackPolicy.AUTO);
        return PlaybackPlan.make(probe.facts(), info.source(), c);
    }

    /** Current reasons, for the menu. processed: speed, effects or objects need PCM. */
    private void why() {
        Player p = host.player();
        List<String> rows = new ArrayList<>();
        PlaybackPlan now = plan;
        if (p.platformPlayback()) rows.add("Android's own Dolby Vision player is used because the file, decoder and display all support it.");
        else if (host.music()) { /* Only sound matters. */ }
        else if (now != null) rows.addAll(now.reasons);
        PictureEngine e = engine;
        if (e != null) rows.add("The picture engine is on because your picture settings change this video." + (e.software ? "" : " Decoding stays in hardware."));
        if (!p.platformPlayback()) rows.addAll(host.audioReasons());
        for (String row : rows) android.util.Log.i("CraftDevice", row);
        if (rows.isEmpty()) rows.add("Nothing was changed automatically.");
        host.dialog(Panel.report(activity, "Why this playback path", rows.toArray(new String[0])));
    }

    /** Source formats by mask bit, in HdmiRoute order. */
    static String audioReason(DeviceFacts f, int code, long allowed, int choice, String processed) {
        for (int i = 0; i < HdmiRoute.CODES.length; i++) if (HdmiRoute.CODES[i] == code)
            return PlaybackPlan.audio(f, HdmiRoute.LABELS[i], 1L << code, allowed, choice, processed);
        return PlaybackPlan.audio(f, "This audio", 0, allowed, choice, processed);
    }

    /** The receiver names the codec it is getting. Only then is a format confirmed. */
    void observe(String input, long sent) {
        if (sent <= 0 || input == null || probe == null) return;
        int code = PlaybackPlan.receiverCodec(input);
        if (code != 0 && (sent & 1L << code) != 0) probe.confirm(code);
    }

    private void heat() {
        PictureEngine e = engine;
        if (e == null || cooled || Build.VERSION.SDK_INT < 29) return;
        if (activity.getSystemService(PowerManager.class).getCurrentThermalStatus() < PowerManager.THERMAL_STATUS_SEVERE) return;
        cooled = true;
        e.gl.cool();
    }

    // ---- Picture engine -----------------------------------------------------------------------

    /** Worker thread, before the player opens. Null keeps the ordinary direct path. */
    PictureEngine open(Surface out, int w, int h, int[] panel, VideoInfo info, int kind, boolean software, java.util.function.BooleanSupplier live, Runnable fallback) {
        return PictureEngine.open(activity, PictureEngine.load(activity), out, w, h, panel, info, kind, software,
            new PictureGl.Notice() {
                @Override public void failed() { if (live.getAsBoolean()) fallback.run(); }
                @Override public void changed(String message) { main.post(() -> { if (live.getAsBoolean()) host.show(message); }); }
                @Override public void size(int width, int height) {
                    if (live.getAsBoolean() && host.video() != null) host.video().getHolder().setFixedSize(width, height);
                }
            });
    }

    void accept(PictureEngine opened, PlaybackPlan made) {
        engine = opened;
        if (opened != null) {
            made.pictureOutput(opened.gl.output());
            opened.gl.accept();
        }
        plan = made;
        for (String reason : made.reasons) android.util.Log.i("CraftDevice", reason);
    }

    /**
     * Worker thread. An HDMI mode change after HDR starts makes a receiver negotiate twice.
     * With this option the display settles before the HDR surface exists.
     */
    void settle(float fps, Runnable match) {
        if (fps <= 0 || PictureEngine.load(activity).pick("early") == 0) return;
        Display display = activity.getWindowManager().getDefaultDisplay();
        int before = display.getMode().getModeId();
        main.post(match);
        try {
            for (int i = 0; i < 25 && display.getMode().getModeId() == before; i++) Thread.sleep(100);
            if (display.getMode().getModeId() != before) Thread.sleep(1500);
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    /** Display size for this video, or the current mode's when resolution matching is off. */
    int[] displaySize(Display.Mode now, Display.Mode[] modes) {
        Player p = host.player();
        int[] same = {now.getPhysicalWidth(), now.getPhysicalHeight()};
        // The picture engine draws for the panel, so it needs the panel's own mode.
        if (engine != null || p == null || PictureEngine.load(activity).pick("size") == 0) return same;
        int[] s = PlayerExtras.shape(p), sizes = new int[modes.length * 2];
        if (s == null) return same;
        for (int i = 0; i < modes.length; i++) { sizes[2*i] = modes[i].getPhysicalWidth(); sizes[2*i+1] = modes[i].getPhysicalHeight(); }
        boolean turned = s[6] >= 4;
        return PlaybackPolicy.matchSize(turned ? s[1] : s[0], turned ? s[0] : s[1], same[0], same[1], sizes);
    }

    boolean active() { return engine != null; }

    /** Fitted picture in window pixels. True when the engine places it, so the video view keeps the full window. */
    boolean fit(int width, int height) {
        PictureEngine e = engine;
        View root = host.root();
        if (e == null || root.getWidth() == 0 || root.getHeight() == 0) return false;
        e.gl.fit(width / (double)root.getWidth(), height / (double)root.getHeight());
        return true;
    }

    /** Display shape of a software-drawn picture, which VLC reports only through its track. */
    int[] softwareShape(VideoFit fit) {
        if (shape == null || !fillSoftware(host.player())) return null;
        fit.pixelAspect(shape[2], shape[3]);
        return shape;
    }

    void surfaceChanged(SurfaceHolder holder, int w, int h) {
        PictureEngine e = engine;
        if (e != null && host.video() != null && holder == host.video().getHolder()) e.gl.resize(w, h);
    }

    /** The output surface is going away. */
    void detach() { PictureEngine e = engine; if (e != null) e.gl.detach(); }

    /** Main thread, when playback stops. The caller closes the player on its worker, then runs the result. */
    Runnable stop() {
        PictureEngine e = engine;
        engine = null;
        removeNavigation();
        looking = moving = shapeKnown = cooled = false;
        plan = null;
        shape = null;
        chapters = new long[0];
        chaptersAt = 0;
        zoom = 1; panX = panY = .5f;
        if (!keepsAlive) MusicService.stop(activity);
        if (e == null) return () -> {};
        e.gl.detach();
        return e.gl::close;
    }

    String stats() { PictureEngine e = engine; return e == null ? "" : "\n" + e.gl.stats(); }
    String badge() { PictureEngine e = engine; String b = e == null ? "" : e.gl.badge(); return b.isEmpty() ? "" : "  ·  " + b; }

    /** Regular tick while a player exists. */
    void tick(Timeline line, long duration, long a, long b) {
        Player p = host.player();
        if (p == null || p.platformPlayback()) return;
        long now = SystemClock.uptimeMillis();
        if (now >= chaptersAt) {
            chaptersAt = now + (chapters.length > 0 ? 15000 : 3000);
            chapters = PlayerExtras.chapterTimes(p);
            heat();
        }
        line.marks(chapters, duration, a, b);
        PictureEngine e = engine;
        if (e != null && !shapeKnown) {
            shape = PlayerExtras.shape(p);
            if (shape == null) return;
            shapeKnown = true;
            float fps = shape[5] > 0 ? shape[4] / (float)shape[5] : 0;
            boolean turned = shape[6] >= 4;
            if (!e.software) e.gl.source(turned ? shape[1] : shape[0], turned ? shape[0] : shape[1], fps);
            else host.fit();
        }
    }

    /** VLC fills the whole drawing surface. The engine restores the shape afterwards. */
    private boolean fillSoftware(Player p) {
        PictureEngine e = engine;
        return e != null && e.software && p.videoFit(e.inputW, e.inputH, e.inputW, e.inputH, false, 1);
    }

    void pictureMenu() {
        new PictureMenu(activity, this::watch, c -> {
            PictureEngine e = engine;
            Player p = host.player();
            if (p == null) return;
            if (e != null) {
                if (moving) movingConfig = c;
                e.gl.config(view(c));
                if (c.pick("rotate") % 180 != 0 || c.pick("projection") > 0) host.fit();
            } else pendingStart = true;
        }).open();
    }
    private boolean pendingStart;
    private AlertDialog shown;

    /** Tells moving between panels from leaving them. */
    private void watch(AlertDialog dialog) {
        shown = dialog;
        host.dialog(dialog);
        dialog.setOnDismissListener(d -> main.post(() -> { if (shown == d) menuClosed(); }));
    }

    /** Settings that need the engine reopen the video once, not per change. */
    private void menuClosed() {
        Player p = host.player();
        if (p == null) host.refresh();
        if (!pendingStart) return;
        pendingStart = false;
        if (p == null || engine != null) return;
        PictureConfig c = PictureEngine.load(activity);
        if (!c.effects() && c.pick("dvd") + c.pick("other") + c.pick("tone") + c.pick("hdrout") == 0) return;
        if (p.platformPlayback()) host.show("Dolby Vision playback keeps its original picture");
        else if (plan != null && plan.directHdr) host.show("Direct HDR bypasses picture effects on HDR video");
        else if (!host.restart()) host.show("Picture settings apply when this disc is opened again");
    }

    /** Settings plus the temporary zoom window. */
    private PictureConfig view(PictureConfig c) {
        if (zoom <= 1) return c;
        PictureConfig v = new PictureConfig(c);
        float half = .5f / zoom;
        panX = Math.max(half, Math.min(1 - half, panX));
        panY = Math.max(half, Math.min(1 - half, panY));
        v.values[PictureConfig.index("cropLeft")] = panX - half;
        v.values[PictureConfig.index("cropRight")] = 1 - panX - half;
        v.values[PictureConfig.index("cropTop")] = panY - half;
        v.values[PictureConfig.index("cropBottom")] = 1 - panY - half;
        return v;
    }

    private void navigate(boolean panorama) {
        if (engine == null) return;
        removeNavigation();
        looking = panorama;
        moving = !panorama;
        if (moving) {
            zoom = 1.5f;
            movingConfig = PictureEngine.load(activity);
            engine.gl.config(view(movingConfig));
        }
        if (TouchControls.enabled(activity)) {
            navigation = TouchControls.navigation(activity,moving,this::drag,
                    () -> resize(false,false),() -> resize(true,false),this::done);
            host.root().addView(navigation,-1,-1);
        } else host.show(looking ? "Arrows: look around   Back: done" : "Zoom 1.5×   OK: closer   Arrows: move   Back: done");
    }

    private void drag(float x, float y) {
        PictureEngine e = engine;
        if (e == null) return;
        if (looking) e.gl.look(x * 2, -y * 2);
        else if (moving) {
            panX += x / zoom;
            panY += y / zoom;
            e.gl.config(view(movingConfig));
        }
    }

    private void resize(boolean closer, boolean cycle) {
        if (!moving || engine == null) return;
        zoom = PictureConfig.zoomStep(zoom,closer,cycle);
        engine.gl.config(view(movingConfig));
        host.show(String.format(Locale.ROOT, "Zoom %.1f×", zoom));
    }

    private void removeNavigation() {
        View old = navigation;
        if (old != null) {
            old.setVisibility(View.GONE);
            // Playback can stop while Android walks through the views. Removing one then crashes.
            old.post(() -> { if (old.getParent() instanceof android.view.ViewGroup) ((android.view.ViewGroup) old.getParent()).removeView(old); });
        }
        navigation = null;
        movingConfig = null;
    }

    private void done() {
        removeNavigation();
        if (moving && engine != null) { zoom = 1; engine.gl.config(PictureEngine.load(activity)); }
        looking = moving = false;
        host.show("");
    }

    /** Remote keys while looking around a 360° video or moving a zoomed picture. */
    boolean key(KeyEvent event) {
        PictureEngine e = engine;
        if (!looking && !moving || e == null) return false;
        int k = event.getKeyCode();
        float x = k == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : k == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : 0;
        float y = k == KeyEvent.KEYCODE_DPAD_UP ? -1 : k == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : 0;
        boolean ok = k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER, back = k == KeyEvent.KEYCODE_BACK;
        if (x == 0 && y == 0 && !ok && !back) return false;
        if (event.getAction() != KeyEvent.ACTION_DOWN) return true;
        if (back) done();
        else if (!ok) drag(x * .06f,y * .06f);
        else if (moving) resize(true,true);
        return true;
    }

    // ---- Playback menu ------------------------------------------------------------------------

    void menu(Map<String, Runnable> menu) {
        Player p = host.player();
        if (p == null) return;
        boolean vlc = !p.platformPlayback();
        menu.put("Why this playback path", this::why);
        if (host.music()) {
            menu.put("Keep playing in the background   " + (background() ? "On" : "Off"), () -> {
                boolean on = !background();
                prefs().edit().putBoolean("background", on).apply();
                // The choice also decides whether VLC opens a video output for this track.
                if (!host.restart()) host.show("Applies to the next track");
            });
            return;
        }
        PictureConfig c = PictureEngine.load(activity);
        menu.put("Picture and upscaling   " + PictureMenu.summary(c), this::pictureMenu);
        if (engine != null) {
            if (c.pick("projection") > 0) menu.put("Look around", () -> navigate(true));
            else menu.put("Zoom and move", () -> navigate(false));
        }
        if (pipAvailable()) menu.put(PlayerLayout.PIP, this::enterPip);
        if (!vlc) return;
        menu.put("Previous frame", () -> PlayerExtras.previousFrame(p));
        String[] videos = PlayerExtras.videoTracks(p);
        if (videos.length > 1) menu.put("Video track", () -> pick("Video track", videos, 0, i -> PlayerExtras.chooseVideo(p, i)));
        menu.put("Two subtitles", this::twoSubtitles);
        menu.put("Subtitle text size", this::textSize);
        menu.put("Text overlay   " + (prefs().getString("marquee", "").isEmpty() ? "Off" : "On"), () -> overlay(true));
        menu.put("Image overlay   " + (prefs().getString("logo", "").isEmpty() ? "Off" : "On"), () -> overlay(false));
    }

    /** The menu keeps previous/next chapter where chapters exist. */
    void chapterMenu(Map<String, Runnable> menu, java.util.function.LongConsumer jump) {
        Player p = host.player();
        if (p == null || chapters.length < 2) return;
        menu.put("Next chapter", () -> {
            int i = Timeline.chapterAt(chapters, p.timeMs(false));
            if (i + 1 < chapters.length) jump.accept(chapters[i + 1]); else host.show("Last chapter");
        });
        menu.put("Previous chapter", () -> {
            long now = p.timeMs(false);
            int i = Timeline.chapterAt(chapters, now);
            // Early in a chapter go to the one before, otherwise to this start.
            if (i > 0 && now - chapters[i] < 3000) i--;
            jump.accept(chapters[Math.max(0, i)]);
        });
    }

    private void pick(String title, String[] rows, int row, java.util.function.IntConsumer action) {
        Player p = host.player();
        host.dialog(Panel.showAt(activity, title, rows, row, i -> { if (host.player() == p && p != null) action.accept(i); }));
    }

    private void twoSubtitles() {
        Player p = host.player();
        String[] rows = p.tracks(true);
        if (rows.length < 2) { host.show("This video has fewer than two subtitle tracks"); return; }
        pick("First subtitle", rows, 0, first -> pick("Second subtitle", rows, 0, second ->
            host.show(PlayerExtras.subtitlePair(p, first, second) ? "Showing two subtitles" : "Choose two different tracks")));
    }

    /** The size from the subtitle settings, applied to the open video at once. */
    private void textSize() {
        Player open = host.player();
        EngineOptions.load(() -> {
            EngineOption option = EngineOptions.all().get("sub-text-scale");
            if (host.player() != open || open == null) return;
            if (option == null) { host.show("Text size unavailable"); return; }
            int[] sizes = {50, 75, 90, 100, 110, 125, 150, 175, 200, 250};
            String[] rows = new String[sizes.length];
            String now = EngineOptions.get(activity, option);
            int at = 3;
            for (int i = 0; i < sizes.length; i++) {
                boolean same = option.same(now, Integer.toString(sizes[i]));
                if (same) at = i;
                rows[i] = (same ? "✓  " : "") + sizes[i] + "%";
            }
            pick("Subtitle text size", rows, at, i -> {
                EngineOptions.set(activity, option, Integer.toString(sizes[i]));
                PlayerExtras.textScale(host.player(), sizes[i] / 100f);
                host.show("Text subtitles at " + sizes[i] + "%");
            });
        });
    }

    // ---- Overlays -----------------------------------------------------------------------------

    private static final String[] PLACES = {"Top left", "Top", "Top right", "Left", "Centre", "Right", "Bottom left", "Bottom", "Bottom right"};
    private static final int[] PLACE_IDS = {5, 4, 6, 1, 0, 2, 9, 8, 10};
    private static final String[] COLOURS = {"White", "Yellow", "Orange", "Green", "Cyan", "Red", "Black"};
    private static final int[] COLOUR_IDS = {0xffffff, 0xffff40, 0xffa040, 0x40ff40, 0x40ffff, 0xff4040, 0};
    private static final int[] SIZES = {24, 36, 48, 72, 96}, OPACITIES = {255, 191, 128, 64};
    private static final int[] TIMEOUTS = {0, 5, 15, 60};

    /** Apply saved overlays to a new player. */
    void started() {
        Player p = host.player();
        if (p == null || p.platformPlayback() || host.music()) return;
        fillSoftware(p);
        if (!prefs().getString("marquee", "").isEmpty()) applyMarquee();
        if (!prefs().getString("logo", "").isEmpty()) applyLogo();
    }

    private void applyMarquee() {
        SharedPreferences s = prefs();
        String text = s.getString("marquee", "");
        PlayerExtras.marquee(host.player(), text.isEmpty() ? null : text.replace("$title", host.title().replace("%", "%%")),
            PLACE_IDS[bound(s.getInt("marqueePlace", 0), 9)], 30, 24, SIZES[bound(s.getInt("marqueeSize", 1), SIZES.length)],
            COLOUR_IDS[bound(s.getInt("marqueeColour", 0), COLOUR_IDS.length)], OPACITIES[bound(s.getInt("marqueeOpacity", 0), 4)],
            TIMEOUTS[bound(s.getInt("marqueeTimeout", 0), 4)] * 1000);
    }
    private void applyLogo() {
        SharedPreferences s = prefs();
        String file = s.getString("logo", "");
        boolean ok = !file.isEmpty() && new File(file).isFile();
        PlayerExtras.logo(host.player(), ok ? file : null, PLACE_IDS[bound(s.getInt("logoPlace", 2), 9)], 30, 24,
            OPACITIES[bound(s.getInt("logoOpacity", 0), 4)], 1000, -1);
    }
    private static int bound(int value, int count) { return value >= 0 && value < count ? value : 0; }

    private void overlay(boolean text) {
        SharedPreferences s = prefs();
        String key = text ? "marquee" : "logo", saved = s.getString(key, "");
        List<String> rows = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        Runnable apply = () -> { if (text) applyMarquee(); else applyLogo(); overlay(text); };
        rows.add((text ? "Text   " : "Image   ") + (saved.isEmpty() ? "Off" : text ? saved.replace("%H:%M", "Clock").replace("$title", "Title") : new File(saved).getName()));
        actions.add(() -> { if (text) chooseText(apply); else chooseImage(apply); });
        choice(rows, actions, "Position", key + "Place", text ? 0 : 2, PLACES, apply);
        if (text) {
            choice(rows, actions, "Size", "marqueeSize", 1, new String[]{"24", "36", "48", "72", "96"}, apply);
            choice(rows, actions, "Colour", "marqueeColour", 0, COLOURS, apply);
            choice(rows, actions, "Hide after", "marqueeTimeout", 0, new String[]{"Never", "5 seconds", "15 seconds", "1 minute"}, apply);
        }
        choice(rows, actions, "Opacity", key + "Opacity", 0, new String[]{"100%", "75%", "50%", "25%"}, apply);
        pick(text ? "Text overlay" : "Image overlay", rows.toArray(new String[0]), 0, i -> actions.get(i).run());
    }

    private void choice(List<String> rows, List<Runnable> actions, String label, String key, int start, String[] names, Runnable apply) {
        int now = bound(prefs().getInt(key, start), names.length);
        rows.add(label + "   " + names[now]);
        actions.add(() -> {
            String[] marked = names.clone();
            marked[now] = "✓  " + marked[now];
            pick(label, marked, now, i -> { prefs().edit().putInt(key, i).apply(); apply.run(); });
        });
    }

    private void chooseText(Runnable apply) {
        pick("Text overlay", new String[]{"Off", "Clock", "Title", "Title and clock", "Type a text…"}, 0, i -> {
            if (i < 4) {
                prefs().edit().putString("marquee", new String[]{"", "%H:%M", "$title", "$title   %H:%M"}[i]).apply();
                apply.run();
                return;
            }
            EditText input = new EditText(activity);
            input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
            input.setSingleLine();
            input.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(200)});
            AlertDialog dialog = new AlertDialog.Builder(activity).setTitle("Overlay text").setView(input)
                .setPositiveButton("Show", (d, b) -> {
                    prefs().edit().putString("marquee", input.getText().toString().trim()).apply();
                    if (host.player() != null) apply.run();
                }).setNegativeButton("Cancel", null).create();
            dialog.show();
            input.requestFocus();
            host.dialog(dialog);
        });
    }

    private void chooseImage(Runnable apply) {
        List<File> files = new ArrayList<>();
        File dir = activity.getExternalFilesDir(Environment.DIRECTORY_PICTURES);
        File[] found = dir == null ? null : dir.listFiles(f -> f.isFile() && f.getName().toLowerCase(Locale.ROOT).matches(".*\\.(png|jpe?g|webp)"));
        if (found != null) files.addAll(Arrays.asList(found));
        Collections.sort(files);
        String[] rows = new String[files.size() + 2];
        rows[0] = "Off";
        rows[1] = "VLCCraft logo";
        for (int i = 0; i < files.size(); i++) rows[i + 2] = files.get(i).getName();
        pick("Image overlay", rows, 0, i -> {
            String path = "";
            if (i == 1) path = ownLogo(); else if (i > 1) path = files.get(i - 2).getAbsolutePath();
            prefs().edit().putString("logo", path).apply();
            apply.run();
            if (files.isEmpty()) host.show("Put PNG or JPEG files in Android/data/" + activity.getPackageName() + "/files/Pictures to list them here");
        });
    }

    private String ownLogo() {
        File out = new File(activity.getFilesDir(), "overlay-logo.png");
        try (java.io.FileOutputStream stream = new java.io.FileOutputStream(out)) {
            android.graphics.Bitmap b = android.graphics.BitmapFactory.decodeResource(activity.getResources(), R.drawable.tiger);
            android.graphics.Bitmap.createScaledBitmap(b, 144, 144, true).compress(android.graphics.Bitmap.CompressFormat.PNG, 100, stream);
            return out.getAbsolutePath();
        } catch (java.io.IOException | RuntimeException e) { return ""; }
    }

    // ---- Leaving the player -------------------------------------------------------------------

    private boolean keepsAlive;

    boolean background() { return prefs().getBoolean("background", false); }
    /** True while music should survive a hidden activity. */
    boolean carriesOn() { return host.player() != null && host.music() && background() && !activity.isFinishing(); }

    private boolean pipAvailable() {
        return activity.getPackageManager().hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE) && !host.music();
    }
    boolean inPip() { return activity.isInPictureInPictureMode(); }

    private void enterPip() {
        SurfaceView v = host.video();
        int w = Math.max(1, v.getWidth()), h = Math.max(1, v.getHeight());
        double ratio = Math.max(.42, Math.min(2.39, w / (double)h)); // Limits set by Android.
        try {
            if (!activity.enterPictureInPictureMode(new PictureInPictureParams.Builder()
                    .setAspectRatio(new Rational((int)(ratio * 1000), 1000)).build())) host.show("Picture-in-picture is turned off in Android settings");
        } catch (IllegalStateException | IllegalArgumentException e) { host.show("Picture-in-picture unavailable"); }
    }

    /** onStop(). True keeps the player running with no window. */
    boolean hide(android.media.session.MediaSession.Token token) {
        if (!carriesOn()) return false;
        try { MusicService.start(activity, token, host.title()); return keepsAlive = true; }
        catch (RuntimeException refused) { return false; } // Android 12+ can deny a late start.
    }
    void reveal() {
        // Another window of the app can own the service.
        if (keepsAlive) MusicService.stop(activity);
        keepsAlive = false;
    }
    boolean hidden() { return keepsAlive; }
    void retitle(String title) { MusicService.retitle(activity, title); }
}
