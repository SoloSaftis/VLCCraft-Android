// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;
import android.app.AlertDialog;
import android.text.InputType;
import android.view.*;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import java.util.function.Consumer;
import java.util.function.Function;

/** Small text forms and confirmations that work with a remote and an on-screen keyboard. */
final class Ask {
    static final int TEXT = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
    static final int URL = TEXT | InputType.TYPE_TEXT_VARIATION_URI;
    static final int SECRET = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD;
    static final int LINES = TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE;

    static final class Field {
        final String hint, value;
        final int type;
        Field(String hint, String value, int type) { this.hint = hint; this.value = value; this.type = type; }
    }

    private Ask() {}

    static AlertDialog text(Activity a, String title, String hint, String value, int type, String action, Consumer<String> done) {
        return form(a, title, null, new Field[]{new Field(hint, value, type)}, null, false, action,
            v -> null, (v, box) -> done.accept(v[0]), null);
    }

    interface Result { void accept(String[] values, boolean checked); }

    /** check returns an error for the first field, or null to accept. cancelled runs unless accepted. */
    static AlertDialog form(Activity a, String title, String message, Field[] fields, String box, boolean checked,
            String action, Function<String[],String> check, Result done, Runnable cancelled) {
        float density = a.getResources().getDisplayMetrics().density;
        LinearLayout body = new LinearLayout(a);
        body.setOrientation(LinearLayout.VERTICAL);
        int side = Math.round(24 * density);
        body.setPadding(side, Math.round(8 * density), side, 0);
        EditText[] inputs = new EditText[fields.length];
        for (int i = 0; i < fields.length; i++) {
            EditText v = inputs[i] = new EditText(a);
            v.setHint(fields[i].hint);
            v.setContentDescription(fields[i].hint);
            v.setInputType(fields[i].type);
            boolean lines = (fields[i].type & InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0;
            v.setSingleLine(!lines);
            if (lines) v.setMaxLines(5);
            // setSingleLine replaces the password transformation.
            if (fields[i].type == SECRET) v.setTransformationMethod(android.text.method.PasswordTransformationMethod.getInstance());
            v.setImeOptions((lines ? EditorInfo.IME_ACTION_NONE : i + 1 < fields.length ? EditorInfo.IME_ACTION_NEXT : EditorInfo.IME_ACTION_DONE)
                | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
            v.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
            v.setSaveEnabled(false);
            v.setText(fields[i].value);
            v.setId(View.generateViewId());
            body.addView(v, -1, -2);
        }
        CheckBox tick = new CheckBox(a);
        if (box != null) {
            tick.setText(box);
            tick.setChecked(checked);
            body.addView(tick, -1, -2);
        }
        ScrollView scroll = new ScrollView(a);
        scroll.addView(body);
        boolean[] accepted = {false};
        AlertDialog dialog = new AlertDialog.Builder(a).setTitle(title).setMessage(message).setView(scroll)
            .setPositiveButton(action, null).setNegativeButton("Cancel", null).create();
        dialog.setOnDismissListener(d -> { if (!accepted[0] && cancelled != null) cancelled.run(); });
        dialog.show();
        Button ok = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        ok.setOnClickListener(v -> {
            String[] values = new String[inputs.length];
            for (int i = 0; i < values.length; i++) {
                values[i] = inputs[i].getText().toString();
                if (fields[i].type != SECRET) values[i] = values[i].trim();
            }
            String error = check.apply(values);
            if (error != null) { inputs[0].setError(error); inputs[0].requestFocus(); return; }
            accepted[0] = true;
            dialog.dismiss();
            done.accept(values, box != null && tick.isChecked());
        });
        inputs[inputs.length - 1].setOnEditorActionListener((v, id, event) -> {
            // A keyboard's Enter key arrives without an action.
            boolean enter = event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER;
            if (id != EditorInfo.IME_ACTION_DONE && !enter) return false;
            if (enter && event.getAction() != KeyEvent.ACTION_DOWN) return true;
            if (box == null) { ok.performClick(); return true; }
            // The keyboard covers the buttons. Hide it so the box and the button can be seen.
            a.getSystemService(android.view.inputmethod.InputMethodManager.class).hideSoftInputFromWindow(v.getWindowToken(), 0);
            ok.requestFocus();
            return true;
        });
        inputs[0].requestFocus();
        return dialog;
    }

    static AlertDialog confirm(Activity a, String title, String message, String action, Runnable done) {
        AlertDialog dialog = new AlertDialog.Builder(a).setTitle(title).setMessage(message)
            .setNegativeButton("Cancel", null).setPositiveButton(action, (d, i) -> done.run()).show();
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus();
        return dialog;
    }
}
