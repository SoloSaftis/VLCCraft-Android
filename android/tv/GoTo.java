// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.Window;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.Locale;
import java.util.function.LongConsumer;

/** Pick a whole-second playback position. Only explicit confirmation seeks. */
final class GoTo {
    private static final String[] UNITS = {"Hours", "Minutes", "Seconds"};
    private static final int[] STEPS = {3600, 60, 1};

    private final Activity activity;
    private final AlertDialog dialog;
    private final LongConsumer callback;
    private final TextView[] fields = new TextView[3];
    private final TextView preview;
    private final long last;
    private final boolean touch;
    private long seconds;

    static AlertDialog show(Activity a, long currentMs, long durationMs, LongConsumer callback) {
        return new GoTo(a, currentMs, durationMs, callback).dialog;
    }

    private int dp(int n) {
        return Math.round(n * activity.getResources().getDisplayMetrics().density);
    }

    private TextView label(String text, int size, int color) {
        TextView v = new TextView(activity);
        v.setText(text);
        v.setTextSize(size);
        v.setGravity(Gravity.CENTER);
        v.setTextColor(color);
        v.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return v;
    }

    private GoTo(Activity a, long currentMs, long durationMs, LongConsumer callback) {
        activity = a;
        this.callback = callback;
        // Seeking exactly to duration advances some queues to the next item.
        last = durationMs > 0 ? (durationMs - 1) / 1000 : -1;
        seconds = Math.max(0, Math.min(currentMs / 1000, last));
        dialog = new AlertDialog.Builder(a, android.R.style.Theme_Material_Dialog_NoActionBar).create();
        dialog.create();
        Window window = dialog.getWindow();
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.setDimAmount(.42f);
        window.getDecorView().setSystemUiVisibility(a.getWindow().getDecorView().getSystemUiVisibility());
        touch = TouchControls.enabled(a);
        int width = Math.min(dp(508), a.getResources().getDisplayMetrics().widthPixels - dp(touch ? 16 : 36));
        window.setLayout(width, LinearLayout.LayoutParams.WRAP_CONTENT);

        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.VERTICAL);
        if (touch) card.setPadding(dp(10),dp(8),dp(10),dp(8));
        else card.setPadding(dp(24), dp(20), dp(24), dp(20));
        GradientDrawable surface = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
            new int[]{Theme.p.panel, Theme.p.base});
        surface.setCornerRadius(dp(18));
        card.setBackground(surface);
        card.addView(label("Go to time", 23, Theme.p.text), -1, dp(36));
        preview = label("", 16, Theme.p.accent);
        card.addView(preview, -1, dp(38));

        LinearLayout digits = new LinearLayout(a);
        digits.setGravity(Gravity.CENTER);
        for (int i = 0; i < fields.length; i++) {
            final int column = i;
            if (i > 0) digits.addView(label(":", 26, Theme.p.muted), dp(22), -1);
            LinearLayout group = new LinearLayout(a);
            group.setOrientation(LinearLayout.VERTICAL);
            group.addView(label(UNITS[i], 15, Theme.p.muted), -1, dp(32));
            TextView value = fields[i] = label("", 26, Theme.p.text);
            value.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            value.setFocusable(true);
            value.setOnFocusChangeListener((v, focused) -> {
                GradientDrawable shape = new GradientDrawable();
                shape.setColor(focused ? Theme.p.selected : Theme.p.field);
                shape.setCornerRadius(dp(12));
                if (focused) shape.setStroke(dp(2), Theme.p.accent);
                value.setBackground(shape);
                value.setTextColor(focused ? Theme.p.accent : Theme.p.text);
            });
            value.getOnFocusChangeListener().onFocusChange(value, false);
            value.setOnKeyListener((v, key, event) -> {
                if (key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    int next = column + (key == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1);
                    if (event.getAction() == KeyEvent.ACTION_DOWN && next >= 0 && next < fields.length)
                        fields[next].requestFocus();
                    return true;
                }
                if (key != KeyEvent.KEYCODE_DPAD_UP && key != KeyEvent.KEYCODE_DPAD_DOWN)
                    return false;
                if (event.getAction() == KeyEvent.ACTION_DOWN && last >= 0) {
                    adjust(column, key == KeyEvent.KEYCODE_DPAD_UP ? 1 : -1);
                }
                return true;
            });
            if (touch) {
                group.addView(TouchControls.button(a, "+", "Increase " + UNITS[i],
                        () -> adjust(column,1)),-1,dp(48));
                // Touch-capable devices may also have a paired D-pad or keyboard.
                value.setOnClickListener(v -> confirm());
                group.addView(value,-1,dp(38));
                group.addView(TouchControls.button(a, "−", "Decrease " + UNITS[i],
                        () -> adjust(column,-1)),-1,dp(48));
            } else {
                value.setOnClickListener(v -> confirm());
                group.addView(value, -1, dp(108));
            }
            digits.addView(group, new LinearLayout.LayoutParams(0, -2, 1));
        }
        card.addView(digits, -1, -2);
        TextView help = label(last < 0 ? "Back   Cancel"
            : "← →   Select     ↑ ↓   Adjust     OK   Seek     Back   Cancel", 15, Theme.p.muted);
        help.setPadding(0, dp(18), 0, 0);
        if (touch) {
            LinearLayout actions = new LinearLayout(a);
            actions.addView(TouchControls.button(a, "Cancel", "Cancel", dialog::cancel),
                    new LinearLayout.LayoutParams(0,dp(48),1));
            if (last >= 0) actions.addView(TouchControls.button(a,"Seek","Seek to selected time",this::confirm),
                    new LinearLayout.LayoutParams(0,dp(48),1));
            card.addView(actions,-1,-2);
            android.widget.ScrollView scroll = new android.widget.ScrollView(a);
            scroll.addView(card);
            dialog.setContentView(scroll);
        } else {
            card.addView(help, -1, -2);
            dialog.setContentView(card);
        }
        update();
        dialog.show();
        fields[last >= 60 ? 1 : 2].requestFocus();
    }

    private void adjust(int column, int direction) {
        if (last < 0) return;
        seconds = Math.max(0,Math.min(last,seconds + direction * STEPS[column]));
        update();
    }

    private void update() {
        preview.setText(last < 0 ? "Duration unavailable" : String.format(Locale.ROOT,
            "%02d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60));
        for (int i = 0; i < fields.length; i++) {
            long value = i == 0 ? seconds / 3600 : seconds / STEPS[i] % 60;
            fields[i].setText(String.format(Locale.ROOT, touch ? "%02d" : "⌃%n%02d%n⌄", value));
            fields[i].setContentDescription(UNITS[i] + " " + value);
        }
    }

    private void confirm() {
        if (!dialog.isShowing() || last < 0 || activity.isFinishing() || activity.isDestroyed()) return;
        dialog.dismiss();
        callback.accept(seconds * 1000);
    }
}
