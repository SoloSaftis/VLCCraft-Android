// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;
import java.util.function.IntConsumer;

/** A remote-first side sheet. Keep the playback surface visible while choosing. */
final class Panel {
    private final Activity activity;
    private final float density;
    private int[] swatches;

    static void colors(Activity a, String title, String[] labels, int[] colors, int current, IntConsumer action) {
        Panel panel = new Panel(a);
        panel.swatches = colors;
        labels[current] = "✓  " + labels[current];
        panel.open(title, labels, current, action);
    }

    static AlertDialog show(Activity a, String title, String[] labels, IntConsumer action) {
        return showAt(a, title, labels, -1, action);
    }

    static AlertDialog report(Activity a, String title, String[] labels) {
        return new Panel(a).open(title, labels, 0, null);
    }

    static AlertDialog showAt(Activity a, String title, String[] labels, int row, IntConsumer action) {
        return new Panel(a).open(title, labels, row, action);
    }

    /** Page a remote-controlled list without wrapping past either end. */
    static boolean page(ListView list, int key, KeyEvent event) {
        int count = list.getCount();
        if (count == 0) return false;
        int current = Math.max(0, list.getSelectedItemPosition());
        int rows = Math.max(1, list.getChildCount() - 1);
        int next;
        switch (key) {
            case KeyEvent.KEYCODE_MOVE_HOME: next = 0; break;
            case KeyEvent.KEYCODE_MOVE_END: next = count - 1; break;
            case KeyEvent.KEYCODE_CHANNEL_UP:
            case KeyEvent.KEYCODE_PAGE_UP: next = Math.max(0, current - rows); break;
            case KeyEvent.KEYCODE_CHANNEL_DOWN:
            case KeyEvent.KEYCODE_PAGE_DOWN: next = Math.min(count - 1, current + rows); break;
            default: return false;
        }
        if (event.getAction() == KeyEvent.ACTION_DOWN) list.setSelectionFromTop(next, 0);
        return true;
    }

    private Panel(Activity a) {
        activity = a;
        density = a.getResources().getDisplayMetrics().density;
    }

    private int dp(int size) { return Math.round(size * density); }

    private TextView text(String value, int sp, int color) {
        TextView v = new TextView(activity);
        v.setText(value);
        v.setTextSize(sp);
        v.setTextColor(color);
        v.setGravity(Gravity.CENTER_VERTICAL);
        v.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return v;
    }

    private AlertDialog open(String title, String[] labels, int initial, IntConsumer action) {
        AlertDialog dialog = new AlertDialog.Builder(activity,
                android.R.style.Theme_Material_Dialog_NoActionBar).create();
        dialog.setCanceledOnTouchOutside(true);
        // Replace the platform dialog's inset button and list containers.
        dialog.create();
        Window window = dialog.getWindow();
        window.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.setDimAmount(.18f);
        window.getDecorView().setSystemUiVisibility(
                activity.getWindow().getDecorView().getSystemUiVisibility());
        boolean touch = TouchControls.enabled(activity);
        int screen = activity.getResources().getDisplayMetrics().widthPixels;
        int width = Math.min(screen, Math.max(dp(340), Math.min(dp(440), Math.round(screen*.415f))));
        if (touch) {
            // WindowManager constrains this width to the available split-screen area.
            width = dp(420);
        }
        if (action == null) width = Math.min(screen, dp(640));
        window.setLayout(width, WindowManager.LayoutParams.MATCH_PARENT);

        LinearLayout panel = new LinearLayout(activity);
        panel.setOrientation(LinearLayout.VERTICAL);
        if (touch) panel.setPadding(dp(12),dp(16),dp(12),dp(12));
        else panel.setPadding(dp(20),dp(24),dp(24),dp(18));
        panel.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{Theme.p.panel, Theme.p.base}));
        TextView brand = text("VLCCRAFT   /   PLAYBACK",12,Theme.p.accent);
        brand.setLetterSpacing(.13f);
        brand.setPadding(dp(12),0,0,dp(6));
        if (!touch) panel.addView(brand,-1,-2);
        TextView heading = text(title,22,Theme.p.text);
        heading.setTypeface(Typeface.DEFAULT_BOLD);
        heading.setMaxLines(2);
        heading.setEllipsize(TextUtils.TruncateAt.END);
        heading.setPadding(dp(12),0,dp(8),dp(14));
        panel.addView(heading,-1,-2);

        ListView list = new ListView(activity);
        list.setDivider(new ColorDrawable(Color.TRANSPARENT));
        list.setDividerHeight(dp(4));
        list.setVerticalScrollBarEnabled(touch);
        GradientDrawable focus = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{Theme.p.selected, Theme.p.field});
        focus.setStroke(dp(2),Theme.p.accent);
        focus.setCornerRadius(dp(10));
        list.setSelector(focus);
        list.setAdapter(new BaseAdapter() {
            @Override public int getCount() { return labels.length; }
            @Override public String getItem(int position) { return labels[position]; }
            @Override public long getItemId(int position) { return position; }
            @Override public View getView(int position, View recycled, ViewGroup parent) {
                TextView row = (TextView) recycled;
                if (row == null) {
                    row = text("",17,Theme.p.text);
                    if (action != null) row.setMaxLines(2);
                    row.setEllipsize(TextUtils.TruncateAt.END);
                    row.setMinHeight(dp(48));
                    row.setPadding(dp(14),dp(8),dp(14),dp(8));
                }
                String label = getItem(position);
                row.setText(label);
                row.setTextColor(label.startsWith("✓") ? Theme.p.accent : Theme.p.text);
                if (swatches != null) {
                    GradientDrawable sample = null;
                    if (position < swatches.length) {
                        sample = new GradientDrawable();
                        sample.setColor(0xff000000 | swatches[position]);
                        sample.setStroke(dp(1), Theme.p.border);
                        sample.setCornerRadius(dp(3));
                        sample.setSize(dp(20), dp(20));
                    }
                    row.setCompoundDrawablePadding(dp(12));
                    row.setCompoundDrawablesRelativeWithIntrinsicBounds(sample, null, null, null);
                }
                return row;
            }
        });
        panel.addView(list,new LinearLayout.LayoutParams(-1,0,1));

        LinearLayout footer = new LinearLayout(activity);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        footer.setPadding(dp(12),dp(12),dp(12),0);
        TextView back = text("←  Back",15,Theme.p.accent);
        back.setOnClickListener(v -> dialog.cancel());
        back.setFocusable(touch);
        if (touch) back.setMinHeight(dp(48));
        footer.addView(back,new LinearLayout.LayoutParams(0,-2,1));
        TextView count = text("",14,Theme.p.muted);
        footer.addView(count,-2,-2);
        panel.addView(footer,-1,-2);
        dialog.setContentView(panel);
        dialog.setOnKeyListener((d,key,event) -> {
            if (key != KeyEvent.KEYCODE_DPAD_LEFT) return false;
            if (event.getAction() == KeyEvent.ACTION_UP) dialog.cancel();
            return true;
        });
        list.setOnKeyListener((v,key,event) -> page(list,key,event));
        list.setOnItemClickListener((parent,view,i,id) -> {
            dialog.dismiss();
            if (action != null) action.accept(i);
        });
        list.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, View row, int i, long id) {
                count.setText((i+1) + "  /  " + labels.length);
            }
            @Override public void onNothingSelected(AdapterView<?> parent) { count.setText(""); }
        });
        int selected = Math.max(0, Math.min(initial, labels.length-1));
        // Keep the one-press subtitle Off action first, retaining the active checkmark.
        if (initial < 0 && !"Subtitles".equals(title)) {
            for (int i=0; i<labels.length; i++) {
                if (labels[i].startsWith("✓")) { selected = i; break; }
            }
        }
        dialog.show();
        list.requestFocus();
        if (labels.length > 0) {
            // A screen-height offset can put the selected row outside a short landscape list.
            list.setSelectionFromTop(selected, 0);
        }
        return dialog;
    }
}
