// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.format.DateFormat;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.function.Consumer;

/** The optional button row under the timeline. Down enters it, Up or Back leaves it. */
final class ControlBar {
    private final Activity activity;
    private final PlayerHost host;
    private final Consumer<String> run;
    private final List<TextView> buttons = new ArrayList<>();
    private final List<PlayerLayout.Control> controls = new ArrayList<>();
    private final PlayerLayout layout;
    private TextView information;
    private int selected = -1, last;

    ControlBar(PlayerHost host, LinearLayout parent, Consumer<String> run) {
        this.host = host;
        this.run = run;
        activity = host.activity();
        layout = PlayerLayout.parse(Layouts.current(activity));
        if (!layout.zones.get(PlayerLayout.HEADER).isEmpty()) {
            information = new TextView(activity);
            information.setTextSize(14);
            information.setTextColor(Theme.p.muted);
            information.setSingleLine();
            information.setEllipsize(android.text.TextUtils.TruncateAt.END);
            parent.addView(information, 1, new LinearLayout.LayoutParams(-1, -2));
        }
        LinearLayout row = new LinearLayout(activity);
        row.setPadding(0, dp(10), 0, 0);
        for (String zone : new String[]{PlayerLayout.LEFT, PlayerLayout.CENTER, PlayerLayout.RIGHT}) {
            LinearLayout group = new LinearLayout(activity);
            group.setGravity(zone.equals(PlayerLayout.LEFT) ? Gravity.START : zone.equals(PlayerLayout.RIGHT) ? Gravity.END : Gravity.CENTER);
            for (String id : layout.zones.get(zone)) add(group, PlayerLayout.CONTROLS.get(id));
            // The centre takes what it needs, so that it stays in the middle.
            row.addView(group, zone.equals(PlayerLayout.CENTER) ? new LinearLayout.LayoutParams(-2, -2)
                : new LinearLayout.LayoutParams(0, -2, 1));
        }
        HorizontalScrollView scroll = new HorizontalScrollView(activity);
        scroll.setFillViewport(true);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setFocusable(false);
        scroll.addView(row, new FrameLayout.LayoutParams(-1, -2));
        parent.addView(scroll, -1, -2);
        update();
    }

    private int dp(int n) { return Math.round(n * activity.getResources().getDisplayMetrics().density); }

    private void add(LinearLayout group, PlayerLayout.Control control) {
        if (PlayerLayout.decoration(control.id)) {
            View space = new View(activity);
            if (control.id.equals("divider")) space.setBackgroundColor(Theme.p.border);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(control.id.equals("divider") ? dp(1) : dp(18), dp(22));
            lp.setMargins(dp(5), dp(7), dp(5), 0);
            group.addView(space, lp);
            return;
        }
        TextView v = new TextView(activity);
        v.setText(control.label);
        v.setTextSize(14);
        v.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        v.setGravity(Gravity.CENTER);
        v.setMinWidth(dp(44));
        v.setPadding(dp(11), 0, dp(11), 0);
        v.setSingleLine();
        v.setContentDescription(control.title);
        int index = buttons.size();
        v.setOnClickListener(x -> press(index));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, dp(36));
        lp.setMargins(dp(2), 0, dp(2), 0);
        group.addView(v, lp);
        buttons.add(v);
        controls.add(control);
    }

    boolean empty() { return buttons.isEmpty(); }

    private static boolean has(java.util.Set<String> menu, String entries) {
        for (String entry : entries.split("\\|")) for (String key : menu) if (key.startsWith(entry)) return true;
        return false;
    }

    private boolean available(int i, java.util.Set<String> menu) {
        String action = controls.get(i).action;
        if (action.startsWith("menu:")) return has(menu, action.substring(5));
        switch (controls.get(i).id) {
            case "previous": case "next": case "shuffle": return host.queue().size() > 1;
            case "queue": return has(menu, "Queue");
            case "snapshot": return has(menu, "Save video frame");
            case "sleep": return has(menu, "Sleep timer");
            case "abLoop": return has(menu, "Restart");
            case "goto": return has(menu, "Go to time");
            case "subtitles": return has(menu, "Subtitles");
            case "discMenu": return host.source() != io.github.solosaftis.vlccraft.core.Player.FILE;
            default: return true;
        }
    }

    /** Refresh labels and availability. Called when the controls appear and after each press. */
    void update() {
        if (information != null) information.setTextColor(Theme.p.muted);
        java.util.Set<String> menu = host.menuEntries();
        for (int i = 0; i < buttons.size(); i++) {
            TextView v = buttons.get(i);
            PlayerLayout.Control c = controls.get(i);
            boolean ready = host.player() != null && available(i, menu);
            v.setEnabled(ready);
            v.setVisibility(ready || host.player() == null ? View.VISIBLE : View.GONE);
            switch (c.id) {
                case "play": v.setText(host.paused() ? "Play" : "Pause"); break;
                case "repeat": v.setText(new String[]{"Repeat", "Repeat all", "Repeat one"}[host.repeat()]); break;
                case "speed": v.setText(host.speed() == 1 ? "Speed" : host.speed() + "×"); break;
                default: break;
            }
            boolean focus = i == selected;
            GradientDrawable shape = new GradientDrawable();
            shape.setCornerRadius(dp(9));
            shape.setColor(focus ? Theme.p.accent : Theme.p.field);
            v.setBackground(shape);
            v.setTextColor(focus ? Theme.p.onAccent : Theme.p.text);
        }
        if (selected >= 0 && buttons.get(selected).getVisibility() != View.VISIBLE) step(1);
    }

    /** Second line above the timeline: file, folder, clock and so on. */
    void information(long position, long duration) {
        if (information == null) return;
        StringBuilder text = new StringBuilder();
        for (String id : layout.zones.get(PlayerLayout.HEADER)) {
            String part = "";
            Library.Entry entry = host.entry();
            switch (id) {
                case "fileName": part = host.title(); break;
                case "folderName": {
                    List<String> path = entry == null || !"file".equals(entry.uri.getScheme()) ? Collections.emptyList() : entry.uri.getPathSegments();
                    if (path.size() > 1) part = path.get(path.size() - 2);
                    break;
                }
                case "artist": {
                    CharSequence artist = entry != null && entry.music ? host.player() == null ? "" : tag("Artist") : "";
                    part = artist.toString();
                    break;
                }
                case "playlistName": if (host.queue().size() > 1) part = host.index() + 1 + " / " + host.queue().size(); break;
                case "clock": part = DateFormat.getTimeFormat(activity).format(new Date()); break;
                case "ends":
                    if (duration > 0) part = "Ends " + DateFormat.getTimeFormat(activity).format(
                        new Date(System.currentTimeMillis() + (long) ((duration - position) / Math.max(.1f, host.speed()))));
                    break;
                default: break;
            }
            if (!part.isEmpty()) text.append(text.length() == 0 ? "" : "    ·    ").append(part);
        }
        information.setText(text);
        information.setVisibility(text.length() == 0 ? View.GONE : View.VISIBLE);
    }

    private String artist;
    private String tag(String name) {
        if (artist != null) return artist;
        artist = "";
        for (String line : host.player().command("info").text.split("\n"))
            if (line.startsWith("| " + name + ": ")) artist = line.substring(name.length() + 4);
        return artist;
    }

    boolean focused() { return selected >= 0; }
    void leave() { if (selected >= 0) { last = selected; selected = -1; update(); } }

    private void step(int direction) {
        for (int i = 1; i <= buttons.size(); i++) {
            int next = Math.floorMod(selected + direction * i, buttons.size());
            if (buttons.get(next).getVisibility() != View.VISIBLE) continue;
            selected = next;
            View v = buttons.get(next);
            v.requestRectangleOnScreen(new android.graphics.Rect(0, 0, v.getWidth(), v.getHeight()));
            return;
        }
        selected = -1;
    }

    private void press(int index) {
        if (host.player() == null || !buttons.get(index).isEnabled()) return;
        String action = controls.get(index).action;
        if (action.startsWith("menu:")) {
            for (String entry : action.substring(5).split("\\|")) if (host.menu(entry)) break;
        } else if (action.startsWith("seek:")) host.seek(Integer.parseInt(action.substring(5)));
        else if (action.equals("restart")) host.jumpTo(0);
        else run.accept(action);
        update();
    }

    /** Returns true when the row used the button. The caller keeps the controls on screen. */
    boolean key(KeyEvent event) {
        if (buttons.isEmpty()) return false;
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN, first = down && event.getRepeatCount() == 0;
        int key = event.getKeyCode();
        if (!focused()) {
            if (key != KeyEvent.KEYCODE_DPAD_DOWN || !host.controlsShown()) return false;
            if (first) {
                selected = Math.min(last, buttons.size() - 1);
                if (last == 0) for (int i = 0; i < controls.size(); i++) if (controls.get(i).id.equals("play")) selected = i;
                update();
            }
            return true;
        }
        switch (key) {
            case KeyEvent.KEYCODE_DPAD_LEFT: if (down) { step(-1); update(); } return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT: if (down) { step(1); update(); } return true;
            case KeyEvent.KEYCODE_DPAD_UP: case KeyEvent.KEYCODE_BACK: if (first) leave(); return true;
            case KeyEvent.KEYCODE_DPAD_DOWN: if (first) { leave(); host.menu(); } return true;
            case KeyEvent.KEYCODE_DPAD_CENTER: case KeyEvent.KEYCODE_ENTER: case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (first && selected >= 0) press(selected);
                return true;
            default: return false;
        }
    }
}
