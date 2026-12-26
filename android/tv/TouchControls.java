// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.View;
import android.view.Gravity;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.FrameLayout;
import android.util.TypedValue;

/** Attach to the per-playback surface, never the persistent home container. */
final class TouchControls {
    private TouchControls() {}

    static boolean enabled(Activity a) {
        int mode = a.getResources().getConfiguration().uiMode & Configuration.UI_MODE_TYPE_MASK;
        PackageManager pm = a.getPackageManager();
        return mode != Configuration.UI_MODE_TYPE_TELEVISION &&
                !pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK) &&
                pm.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN);
    }

    private static int dp(Activity a, int value) {
        return Math.round(value * a.getResources().getDisplayMetrics().density);
    }

    static Button button(Activity a, String text, String description, Runnable run) {
        Button button = new Button(a, null, android.R.attr.borderlessButtonStyle);
        button.setText(text);
        button.setAllCaps(false);
        button.setGravity(Gravity.CENTER);
        button.setTextColor(Theme.p.accent);
        button.setPadding(0,0,0,0);
        button.setMinWidth(dp(a,48));
        button.setMinHeight(dp(a,48));
        button.setSingleLine();
        button.setAutoSizeTextTypeUniformWithConfiguration(11,16,1,TypedValue.COMPLEX_UNIT_SP);
        button.setContentDescription(description);
        button.setOnClickListener(v -> run.run());
        return button;
    }

    static void buttons(Activity a, LinearLayout controls, Runnable back, Runnable ahead,
                        Runnable pause, Runnable menu) {
        if (!enabled(a)) return;
        controls.setPadding(dp(a,16),dp(a,12),dp(a,16),dp(a,16));
        LinearLayout row = new LinearLayout(a);
        row.setGravity(Gravity.CENTER);
        Button toggle = button(a, "Pause", "Pause playback", pause);
        for (Button v : new Button[]{
                button(a, "−10 s", "Seek back 10 seconds", back), toggle,
                button(a, "+10 s", "Seek forward 10 seconds", ahead),
                button(a, "Menu", "Playback options", menu)})
            row.addView(v, new LinearLayout.LayoutParams(0,dp(a,48),1));
        controls.addView(row,-1,-2);
        controls.setTag(toggle);
    }

    static void paused(LinearLayout controls, boolean paused) {
        if (!(controls.getTag() instanceof Button)) return;
        Button toggle = (Button) controls.getTag();
        String text = paused ? "Play" : "Pause";
        if (!text.contentEquals(toggle.getText())) {
            toggle.setText(text);
            toggle.setContentDescription(text + " playback");
        }
    }

    interface Drag { void move(float x, float y); }

    /** Cover the normal tap and seek targets while moving the picture. */
    static View navigation(Activity a, boolean zoom, Drag drag, Runnable smaller, Runnable larger, Runnable done) {
        FrameLayout area = new FrameLayout(a);
        area.setOnTouchListener(new View.OnTouchListener() {
            float x, y;
            public boolean onTouch(View v, MotionEvent event) {
                if (event.getActionMasked() == MotionEvent.ACTION_MOVE) {
                    drag.move((x - event.getX()) / Math.max(1,v.getWidth()),
                            (y - event.getY()) / Math.max(1,v.getHeight()));
                }
                x = event.getX();
                y = event.getY();
                return true;
            }
        });
        LinearLayout row = new LinearLayout(a);
        row.setBackgroundColor(Theme.p.panel);
        row.setGravity(Gravity.CENTER);
        android.widget.TextView hint = new android.widget.TextView(a);
        hint.setText(zoom ? "Drag to move" : "Drag to look around");
        hint.setTextColor(Theme.p.text);
        hint.setPadding(dp(a,12),0,dp(a,4),0);
        hint.setSingleLine();
        hint.setAutoSizeTextTypeUniformWithConfiguration(10,15,1,TypedValue.COMPLEX_UNIT_SP);
        row.addView(hint,dp(a,zoom ? 116 : 160),dp(a,48));
        if (zoom) {
            row.addView(button(a, "−", "Zoom out", smaller),dp(a,56),dp(a,48));
            row.addView(button(a, "+", "Zoom in", larger),dp(a,56),dp(a,48));
        }
        row.addView(button(a, "Done", "Done", done),dp(a,84),dp(a,48));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2,-2,Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        lp.topMargin = dp(a,16);
        area.addView(row,lp);
        return area;
    }

    static void attach(Activity a, View view, Runnable reveal, Runnable back, Runnable ahead,
                       Runnable pause, Runnable menu) {
        if (!enabled(a)) return;
        view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        view.setContentDescription("Playback surface");
        view.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.addAction(new AccessibilityNodeInfo.AccessibilityAction(
                        AccessibilityNodeInfo.ACTION_CLICK, "Toggle playback controls"));
                info.addAction(new AccessibilityNodeInfo.AccessibilityAction(
                        AccessibilityNodeInfo.ACTION_LONG_CLICK, "Open playback menu"));
            }
        });
        view.setOnClickListener(v -> reveal.run());
        view.setOnLongClickListener(v -> { menu.run(); return true; });
        class Gestures extends GestureDetector.SimpleOnGestureListener implements View.OnTouchListener {
            private final GestureDetector detector = new GestureDetector(a, this);
            private boolean doubleTap;

            @Override public boolean onTouch(View v, MotionEvent event) {
                if (event.getActionMasked() == MotionEvent.ACTION_DOWN) doubleTap = false;
                detector.onTouchEvent(event);
                return true;
            }

            // Confirmed taps can arrive after playback has already changed.
            private boolean current() {
                return view.isAttachedToWindow() && view.isShown() && view.hasWindowFocus()
                        && !a.isFinishing() && !a.isDestroyed();
            }

            @Override public boolean onDown(MotionEvent e) { return true; }

            @Override public boolean onSingleTapConfirmed(MotionEvent e) {
                if (current()) view.performClick();
                return true;
            }

            @Override public boolean onDoubleTapEvent(MotionEvent e) {
                if (e.getActionMasked() == MotionEvent.ACTION_UP && doubleTap && current()) {
                    float third = view.getWidth() / 3f;
                    if (e.getX() < third) back.run();
                    else if (e.getX() > 2 * third) ahead.run();
                    else pause.run();
                }
                return true;
            }

            @Override public void onLongPress(MotionEvent e) {
                if (!doubleTap && current()) view.performLongClick();
            }

            @Override public boolean onDoubleTap(MotionEvent e) {
                doubleTap = true;
                return true;
            }
        }
        view.setOnTouchListener(new Gestures());
    }
}
