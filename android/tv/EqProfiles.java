// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.drawable.GradientDrawable;
import android.text.InputFilter;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;
import io.github.solosaftis.vlccraft.core.Player;
import java.util.Arrays;
import java.util.function.IntConsumer;
import org.json.JSONArray;
import org.json.JSONException;

/** Snapshot a VLC preset or manual curve. Recalled curves use the normal editable custom slot. */
final class EqProfiles {
    private final Activity activity;
    private final Player player;
    private final Runnable changed;
    private final SharedPreferences profiles, positions;
    private final AlertDialog dialog;
    private final ListView list;
    private final EditText input;
    private boolean nested;

    static AlertDialog show(Activity a, Player player, Runnable changed) {
        return new EqProfiles(a, player, changed).dialog;
    }

    private int dp(int value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }

    private EqProfiles(Activity a, Player player, Runnable changed) {
        activity = a;
        this.player = player;
        this.changed = changed;
        positions = a.getSharedPreferences("positions", Context.MODE_PRIVATE);
        profiles = a.getSharedPreferences("eq-profiles", Context.MODE_PRIVATE);

        LinearLayout content = new LinearLayout(a);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(20),dp(10),dp(20),dp(18));
        input = new EditText(a);
        input.setHint("Profile name");
        input.setSingleLine();
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(48)});
        input.setImeOptions(EditorInfo.IME_ACTION_DONE);
        input.setVisibility(View.GONE);
        input.setOnEditorActionListener((v, action, event) -> {
            if (action != EditorInfo.IME_ACTION_DONE) return false;
            save();
            return true;
        });
        content.addView(input, -1, dp(54));
        list = new ListView(a);
        GradientDrawable focus = new GradientDrawable();
        focus.setColor(Theme.p.selected);
        focus.setStroke(dp(2), Theme.p.accent);
        focus.setCornerRadius(dp(9));
        list.setSelector(focus);
        list.setDividerHeight(dp(3));
        content.addView(list, -1, Math.min(dp(270), a.getResources().getDisplayMetrics().heightPixels / 2));
        dialog = new AlertDialog.Builder(a)
            .setTitle("Equalizer profiles").setView(content).create();
        dialog.setOnKeyListener((d,key,event) -> {
            if (!nested || key != KeyEvent.KEYCODE_BACK) return false;
            if (event.getAction() == KeyEvent.ACTION_UP) browse();
            return true;
        });
        dialog.show();
        browse();
    }

    private void rows(String title, String[] labels, IntConsumer action) {
        dialog.setTitle(title);
        list.setAdapter(new ArrayAdapter<>(activity, android.R.layout.simple_list_item_1, labels));
        list.setOnItemClickListener((parent, view, index, id) -> {
            if (dialog.isShowing() && !activity.isFinishing() && !activity.isDestroyed())
                action.accept(index);
        });
        list.setSelection(0);
        list.requestFocus();
    }

    private void browse() {
        nested = false;
        if (input.getVisibility() == View.VISIBLE) {
            activity.getSystemService(InputMethodManager.class)
                .hideSoftInputFromWindow(input.getWindowToken(), 0);
            input.setVisibility(View.GONE);
        }
        String[] names = profiles.getAll().keySet().toArray(new String[0]);
        Arrays.sort(names, String.CASE_INSENSITIVE_ORDER);
        String[] labels = new String[names.length + 1];
        labels[0] = "Save current equalizer as…";
        System.arraycopy(names, 0, labels, 1, names.length);
        rows("Equalizer profiles", labels, i -> {
            nested = true;
            if (i == 0) {
                if (positions.getInt("eq", -1) == -1) {
                    nested = false;
                    message("Select a preset or adjust the bands first.");
                    return;
                }
                rows("Save equalizer profile", new String[]{"Save", "Cancel"}, k -> {
                    if (k == 0) save(); else browse();
                });
                input.setText("");
                input.setError(null);
                input.setVisibility(View.VISIBLE);
                input.requestFocus();
            } else select(names[i - 1]);
        });
    }

    private void select(String name) {
        rows(name, new String[]{"Apply as custom equalizer", "Delete profile…", "Cancel"}, i -> {
            if (i == 0) apply(name);
            else if (i == 1) {
                rows("Delete “" + name + "”?", new String[]{"Cancel", "Delete profile"}, k -> {
                    if (k == 1) profiles.edit().remove(name).apply();
                    browse();
                });
            } else browse();
        });
    }

    private void message(String text) {
        Toast.makeText(activity, text, Toast.LENGTH_SHORT).show();
    }

    private void save() {
        if (!dialog.isShowing() || input.getVisibility() != View.VISIBLE) return;
        String name = input.getText().toString().trim();
        if (name.isEmpty()) {
            input.setError("Enter a profile name");
            input.requestFocus();
            return;
        }
        for (String saved : profiles.getAll().keySet()) {
            if (name.equalsIgnoreCase(saved)) {
                input.setError("That name is in use");
                input.requestFocus();
                return;
            }
        }
        int preset = positions.getInt("eq", -1);
        float[] curve = player.equalizerValues(preset);
        if (preset == -1 || curve.length < 2 || curve.length != player.equalizerFrequencies().length + 1) {
            message("Equalizer unavailable");
            return;
        }
        JSONArray values = new JSONArray();
        try {
            for (int i = 0; i < curve.length; i++) {
                float db = preset == -2 ? positions.getFloat("eq" + i, 0) : curve[i];
                if (!Float.isFinite(db) || Math.abs(db) > 20f) throw new JSONException("Invalid gain");
                values.put((double) db);
            }
        } catch (JSONException invalid) {
            message("Could not save these gains");
            return;
        }
        profiles.edit().putString(name, values.toString()).apply();
        message("Saved " + name);
        browse();
    }

    private void apply(String name) {
        float[] gains = new float[player.equalizerFrequencies().length];
        try {
            JSONArray values = new JSONArray(profiles.getString(name, "[]"));
            if (gains.length == 0 || values.length() != gains.length + 1)
                throw new JSONException("Unexpected band count");
            float preamp = (float)values.getDouble(0);
            for (int i = 0; i < gains.length; i++) gains[i] = (float)values.getDouble(i + 1);
            // The JNI boundary validates every gain. Persist only after VLC accepts it.
            if (!player.equalizer(-2, preamp, gains)) {
                message("Equalizer unavailable");
                return;
            }
            SharedPreferences.Editor edit = positions.edit().putInt("eq",-2).putFloat("eq0",preamp);
            for (int i = 0; i < gains.length; i++) edit.putFloat("eq" + (i + 1),gains[i]);
            edit.apply();
            dialog.dismiss();
            changed.run();
            message("Applied " + name);
        } catch (JSONException | IllegalStateException invalid) {
            message("This profile cannot be applied");
        }
    }
}
