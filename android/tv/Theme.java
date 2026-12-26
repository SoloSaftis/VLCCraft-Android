// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.widget.*;
import java.util.Map;

/** The TV activity owns the UI. Read preferences on creation and after settings changes. */
final class Theme {
    static Palette p = new Palette(null, null, false);

    static boolean apply(Activity a) {
        Map<String,?> prefs = a.getSharedPreferences(AppSettings.FILE, 0).getAll();
        int night = a.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        Palette next = new Palette(prefs.get("theme"), prefs.get("accent"), night == Configuration.UI_MODE_NIGHT_NO);
        boolean changed = next.mode != p.mode || next.light != p.light || next.rgb != p.rgb;
        p = next;
        a.setTheme(p.light ? android.R.style.Theme_Material_Light_NoActionBar_Fullscreen
            : android.R.style.Theme_Material_NoActionBar_Fullscreen);
        return changed;
    }

    static GradientDrawable focus(int stroke) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(p.selected);
        shape.setStroke(stroke, p.accent);
        return shape;
    }

    static GradientDrawable background() {
        return new GradientDrawable(GradientDrawable.Orientation.TR_BL, new int[]{p.panel, p.base});
    }

    static void playback(View controls, TextView song, TextView diagnostics, TextView overlay,
                         TextView badge, ProgressBar timeline, TextView instructions) {
        if (controls == null) return;
        // Fades into the picture instead of covering it with a solid block.
        int panel = p.panel & 0xffffff, base = p.base & 0xffffff;
        controls.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            new int[]{panel, (p.light ? 0xe6000000 : 0xd6000000) | panel, 0xfa000000 | base}));
        song.setTextColor(p.onBlack);
        diagnostics.setBackgroundColor(p.panel);
        diagnostics.setTextColor(p.text);
        overlay.setTextColor(p.text);
        badge.setBackgroundColor(p.field);
        badge.setTextColor(p.accent);
        timeline.setProgressTintList(ColorStateList.valueOf(p.accent));
        timeline.setProgressBackgroundTintList(ColorStateList.valueOf(p.border));
        timeline.invalidate();
        instructions.setTextColor(p.muted);
    }
}
