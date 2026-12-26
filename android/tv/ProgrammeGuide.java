// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Handler;
import android.view.*;
import android.widget.*;
import io.github.solosaftis.vlccraft.core.*;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.ExecutorService;

/** One dialog so refreshes never steal focus or reopen a dismissed guide. */
final class ProgrammeGuide {
    private final Activity activity;
    private final Player player;
    private final ExecutorService worker;
    private final Handler main;
    private final AlertDialog dialog;
    private final ListView list;
    private final ScrollView details;
    private final TextView synopsis;
    private final SimpleDateFormat clock = new SimpleDateFormat("HH:mm", Locale.getDefault());
    private final SimpleDateFormat date = new SimpleDateFormat("EEE d MMM  HH:mm", Locale.getDefault());
    private Guide guide;
    private int channel = -1;
    private long event = -1;
    private final List<Long> keys = new ArrayList<>();

    ProgrammeGuide(Activity a, Player p, ExecutorService executor, Handler handler) {
        activity = a;
        player = p;
        worker = executor;
        main = handler;
        list = new ListView(a);
        list.setSelector(Theme.focus(Math.round(2 * a.getResources().getDisplayMetrics().density)));
        list.setOnKeyListener((v,k,e) -> Panel.page(list,k,e));
        list.setOnItemClickListener((parent,v,i,id) -> open(keys.get(i)));
        details = new ScrollView(a);
        synopsis = new TextView(a);
        synopsis.setTextColor(Theme.p.text);
        synopsis.setTextSize(19);
        synopsis.setPadding(36,24,36,24);
        details.addView(synopsis);
        FrameLayout frame = new FrameLayout(a);
        frame.setBackgroundColor(Theme.p.panel);
        frame.addView(list);
        frame.addView(details);
        details.setVisibility(View.GONE);
        dialog = new AlertDialog.Builder(a,Theme.p.light ? android.R.style.Theme_Material_Light_Dialog_Alert
                : android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Reading programme guide…").setView(frame).create();
        dialog.setOnKeyListener((d,k,e) -> {
            if (k != KeyEvent.KEYCODE_BACK && k != KeyEvent.KEYCODE_DPAD_LEFT) return false;
            if (e.getAction() == KeyEvent.ACTION_UP) {
                if (channel < 0) dialog.dismiss();
                else if (event >= 0) {
                    long previous = event;
                    event = -1;
                    show(previous);
                } else {
                    int previous = channel;
                    channel = -1;
                    show(previous);
                }
            }
            return true;
        });
    }

    AlertDialog start() {
        dialog.show();
        dialog.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Theme.p.panel));
        dialog.getWindow().setLayout(activity.getResources().getDisplayMetrics().widthPixels * 3/4,
                WindowManager.LayoutParams.MATCH_PARENT);
        refresh.run();
        dialog.setOnDismissListener(d -> main.removeCallbacks(refresh));
        return dialog;
    }

    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            if (!dialog.isShowing()) return;
            worker.execute(() -> {
                Guide updated = new Guide(Broadcast.schedule(player), System.currentTimeMillis()/1000);
                main.post(() -> {
                    if (!dialog.isShowing()) return;
                    int position = list.getSelectedItemPosition();
                    guide = updated;
                    if (event < 0) show(position >= 0 && position < keys.size() ? keys.get(position) : -1);
                    main.postDelayed(this, 15000);
                });
            });
        }
    };

    private String time(long seconds) { return clock.format(new Date(seconds*1000)); }
    private String summary(Guide.Event e) { return e == null ? "—" : time(e.start) + "  " + e.title; }
    private String range(Guide.Event e) {
        return date.format(new Date(e.start*1000)) + (e.end == e.start ? "" : " – " + time(e.end));
    }

    private void show(long focus) {
        Guide snapshot = guide;
        Guide.Channel c = snapshot.channels.get(channel);
        list.setAdapter(null);
        keys.clear();
        if (c == null) {
            channel = -1;
            dialog.setTitle((guide.channels.isEmpty() ? "No listings available" : "Programme guide") + "   ·   " + time(guide.time));
            for (Guide.Channel item : guide.channels.values()) {
                keys.add((long)item.id);
                if (focus < 0 && item.selected) focus = item.id;
            }
        } else {
            dialog.setTitle(c.name + "   ·   " + time(guide.time));
            if (c.tunable && !c.selected) {
                keys.add(0L);
            }
            for (Guide.Event e : c.events.values()) {
                keys.add(e.start);
                if (focus < 0 && (e == c.now || e == c.next)) focus = e.start;
            }
        }
        details.setVisibility(View.GONE);
        list.setVisibility(View.VISIBLE);
        // Format only visible times, even on a multi-day multiplex.
        list.setAdapter(new BaseAdapter() {
            @Override public int getCount() { return keys.size(); }
            @Override public Long getItem(int i) { return keys.get(i); }
            @Override public long getItemId(int i) { return keys.get(i); }
            @Override public View getView(int i, View view, ViewGroup parent) {
                TextView row = (TextView)view;
                if (row == null) {
                    row = new TextView(activity);
                    row.setTextSize(18);
                    row.setMaxLines(6);
                    row.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    row.setTextColor(Theme.p.text);
                    row.setPadding(32,16,32,16);
                }
                long key = keys.get(i);
                if (c == null) {
                    Guide.Channel item = snapshot.channels.get((int)key);
                    row.setText((item.selected ? "✓  " : "") + item.name + "\nNow   " + summary(item.now)
                            + "\nNext   " + summary(item.next));
                } else if (key == 0) row.setText("Switch to " + c.name);
                else {
                    Guide.Event e = c.events.get(key);
                    row.setText((e == c.now ? "Now   " : e == c.next ? "Next   " : "") + range(e) + "\n" + e.title);
                }
                return row;
            }
        });
        list.requestFocus();
        list.setSelection(Math.max(0,keys.indexOf(focus)));
    }

    private void open(long key) {
        if (channel < 0) {
            channel = (int)key;
            show(-1);
        } else if (key == 0) {
            int id = channel;
            worker.execute(() -> {
                boolean ok = Broadcast.tune(player,id);
                main.post(() -> {
                    if (!dialog.isShowing()) return;
                    if (ok) dialog.dismiss();
                    else Toast.makeText(activity,"Channel no longer available",Toast.LENGTH_SHORT).show();
                });
            });
        } else {
            Guide.Event e = guide.channels.get(channel).events.get(key);
            event = key;
            synopsis.setText(range(e) + "\n\n" + e.title + "\n\n" + e.description);
            list.setVisibility(View.GONE);
            details.setVisibility(View.VISIBLE);
            details.scrollTo(0,0);
            details.requestFocus();
        }
    }
}
