// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Handler;
import android.view.*;
import android.widget.*;
import io.github.solosaftis.vlccraft.core.Broadcast;
import io.github.solosaftis.vlccraft.core.Player;
import java.util.concurrent.ExecutorService;

final class Teletext {
    private final Activity activity;
    private final Player player;
    private final ExecutorService worker;
    private final Handler main;
    private final AlertDialog dialog;
    private final TextView status;
    private final LinearLayout controls, digits;
    private final Button mix;
    private final PageNumber number = new PageNumber();
    private boolean ready;
    private int attempts;

    Teletext(Activity a, Player p, ExecutorService w, Handler h) {
        activity = a;
        player = p;
        worker = w;
        main = h;
        dialog = new AlertDialog.Builder(a,Theme.p.light ? android.R.style.Theme_Material_Light_Dialog_NoActionBar
                : android.R.style.Theme_Material_Dialog_NoActionBar).create();
        dialog.create();
        LinearLayout bar = new LinearLayout(a);
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setBackgroundColor(Theme.p.panel);
        status = new TextView(a);
        status.setGravity(Gravity.CENTER);
        status.setTextSize(16);
        status.setTextColor(Theme.p.text);
        status.setText("Opening teletext…");
        bar.addView(status,-1,-2);
        controls = new LinearLayout(a);
        digits = new LinearLayout(a);
        bar.addView(controls,-1,-2);
        bar.addView(digits,-1,-2);
        digits.setVisibility(View.GONE);
        button(controls,"Page",this::entry);
        button(controls,"Index",() -> send(Broadcast.INDEX));
        String[] labels = {"Red","Green","Yellow","Blue"};
        for (int i = 0; i < labels.length; ++i) {
            int key = Broadcast.RED + i;
            button(controls,labels[i],() -> send(key)).setTextColor(Theme.p.teletext(i));
        }
        mix = button(controls,"Mix",() -> send(Broadcast.TOGGLE));
        button(controls,"Off",() -> send(Broadcast.OFF));
        for (int i = 1; i <= 10; ++i) {
            int digit = i%10;
            button(digits,"" + digit,() -> digit(digit));
        }
        dialog.setContentView(bar);
        dialog.setOnKeyListener((d,key,event) -> {
            boolean pressed = event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0;
            if (key == KeyEvent.KEYCODE_BACK && digits.getVisibility() == View.VISIBLE) {
                if (event.getAction() == KeyEvent.ACTION_UP) cancelEntry();
                return true;
            }
            if (key >= KeyEvent.KEYCODE_0 && key <= KeyEvent.KEYCODE_9) {
                if (pressed && ready) digit(key-KeyEvent.KEYCODE_0);
                return true;
            }
            if (key >= KeyEvent.KEYCODE_PROG_RED && key <= KeyEvent.KEYCODE_PROG_BLUE) {
                if (pressed && ready) send(Broadcast.RED + key-KeyEvent.KEYCODE_PROG_RED);
                return true;
            }
            return false;
        });
    }

    private Button button(LinearLayout row, String label, Runnable click) {
        Button b = new Button(dialog.getContext());
        b.setText(label);
        b.setTextColor(Theme.p.text);
        b.setAllCaps(false);
        b.setTextSize(15);
        b.setPadding(2,0,2,0);
        int stroke = Math.round(2 * b.getResources().getDisplayMetrics().density);
        b.setOnFocusChangeListener((v,focused) -> v.setBackground(focused
                ? Theme.focus(stroke) : new ColorDrawable(Theme.p.panel)));
        b.setBackgroundColor(Theme.p.panel);
        b.setOnClickListener(v -> { if (ready) click.run(); });
        row.addView(b,new LinearLayout.LayoutParams(0,-2,1));
        return b;
    }

    AlertDialog start() {
        dialog.show();
        Window window = dialog.getWindow();
        window.setGravity(Gravity.BOTTOM);
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.setDimAmount(0);
        window.setLayout(WindowManager.LayoutParams.MATCH_PARENT,WindowManager.LayoutParams.WRAP_CONTENT);
        controls.getChildAt(0).requestFocus();
        dialog.setOnDismissListener(d -> main.removeCallbacks(check));
        worker.execute(() -> {
            int flags = Broadcast.status(player);
            if ((flags & Broadcast.ENABLED) == 0) Broadcast.teletext(player,Broadcast.ON);
            main.post(check);
        });
        return dialog;
    }

    private void entry() {
        controls.setVisibility(View.GONE);
        digits.setVisibility(View.VISIBLE);
        digits.getChildAt(0).requestFocus();
        status.setText("Page   " + number.prompt() + "     (100–899)");
    }

    private void cancelEntry() {
        number.clear();
        digits.setVisibility(View.GONE);
        controls.setVisibility(View.VISIBLE);
        controls.getChildAt(0).requestFocus();
        status.setText("Teletext");
    }

    private void digit(int digit) {
        if (digits.getVisibility() != View.VISIBLE) entry();
        int page = number.digit(digit);
        if (page > 0) send(page);
        else status.setText(page < 0 ? "Start with 1–8" : "Page   " + number.prompt());
    }

    private void send(int key) {
        if (digits.getVisibility() == View.VISIBLE) cancelEntry();
        worker.execute(() -> {
            boolean ok = Broadcast.teletext(player,key);
            if (!ok) main.post(this::unavailable);
        });
        if (key == Broadcast.OFF) dialog.dismiss();
    }

    private void unavailable() {
        if (!dialog.isShowing()) return;
        dialog.dismiss();
        Toast.makeText(activity,"Teletext unavailable",Toast.LENGTH_SHORT).show();
    }

    private final Runnable check = new Runnable() {
        @Override public void run() {
            if (!dialog.isShowing()) return;
            worker.execute(() -> {
                int flags = Broadcast.status(player);
                main.post(() -> {
                    if (!dialog.isShowing()) return;
                    ready = (flags & Broadcast.ENABLED) != 0;
                    if (ready) {
                        attempts = 0;
                        int page = flags >>> 8;
                        if (digits.getVisibility() != View.VISIBLE)
                            status.setText("Teletext" + (page == 0 ? "" : "   ·   " + page)
                                    + "     /     Mix for transparency     /     Back hides controls");
                        mix.setText((flags & Broadcast.TRANSPARENT) != 0 ? "✓ Mix" : "Mix");
                    } else if ((flags & Broadcast.TEXT) == 0 || ++attempts >= 20) {
                        unavailable();
                        return;
                    }
                    main.postDelayed(this,ready ? 750 : 200);
                });
            });
        }
    };
}
