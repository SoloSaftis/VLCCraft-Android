// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;
import java.util.*;

/** Buttons, keys and jump sizes. */
final class ControlsPage implements SettingsPage {
    @Override public String category() { return CONTROLS; }
    @Override public String title() { return ""; }
    @Override public String[] backup() { return new String[]{"app/*"}; }

    @Override public void rows(Activity a, SettingsRows rows) {
        AppSettings s = AppSettings.of(a);
        rows.heading("Jump sizes");
        String[] names = {"Very short", "Short", "Medium", "Long"};
        int[] standard = {3, 10, 60, 300};
        for (int i = 0; i < 4; i++) {
            int size = i;
            rows.number(names[i] + " jump", i == 1 ? "Also used by left and right on the remote." : "Used by buttons and keys that you assign.",
                () -> s.jump(size), v -> s.set("jump" + size, (int) Math.round(v)), standard[i], 1, i == 3 ? 3600 : 600, 1, 0, " s").keywords("seek jump-size");
        }
        rows.heading("Remote buttons and keys");
        rows.note("Assign any button of the remote or a keyboard, also as a long press. Buttons without an assignment keep their normal meaning, and Back always goes back.");
        List<String> groups = new ArrayList<>();
        for (Actions.Action action : Actions.ALL.values()) if (!groups.contains(action.group)) groups.add(action.group);
        for (String group : groups)
            rows.page(group, "", out -> {
                for (Actions.Action action : Actions.ALL.values()) if (action.group.equals(group)) row(a, out, action);
            });
        rows.action("Reset all buttons and keys", "Return to the desktop's keyboard layout and an unchanged remote.", null, null).open = screen ->
            screen.confirm("Reset all buttons and keys?", "Reset", () -> { s.set("keys", ""); screen.refresh(); });
    }

    private static List<String> keys(Activity a, Actions.Action action) {
        List<String> changed = KeyRouter.changes(a).get(action.id);
        return changed == null ? action.keys : changed;
    }

    private static void row(Activity a, SettingsRows out, Actions.Action action) {
        SettingsRows.Row row = out.action(action.title, "OK adds or removes a button.", () -> {
            List<String> labels = new ArrayList<>();
            for (String key : keys(a, action)) labels.add(Keys.label(key));
            return labels.isEmpty() ? "None" : String.join(",  ", labels);
        }, null);
        row.engine = action.id.startsWith("app-") ? "" : "key-" + action.id;
        row.changed = () -> KeyRouter.changes(a).containsKey(action.id);
        row.reset = () -> {
            Map<String,List<String>> changes = KeyRouter.changes(a);
            changes.remove(action.id);
            KeyRouter.save(a, changes);
        };
        row.open = screen -> {
            List<String> now = new ArrayList<>(keys(a, action)), labels = new ArrayList<>();
            labels.add("Add a button or key");
            for (String key : now) labels.add("Remove  " + Keys.label(key));
            Panel.show(a, action.title, labels.toArray(new String[0]), i -> {
                if (i > 0) { now.remove(i - 1); store(a, action.id, now, null); screen.refresh(); }
                else screen.capture(action.title, "Press the button. Keep it down for a long press. Back cancels.", (event, held) -> {
                    String chord = KeyRouter.name(event, held);
                    if (Keys.reserved(chord)) { screen.toast("This button cannot be changed."); return; }
                    if (now.contains(chord)) return;
                    String other = Keys.table(Actions.defaults(), KeyRouter.changes(a)).get(chord);
                    Runnable assign = () -> { now.add(chord); store(a, action.id, now, chord); screen.refresh(); };
                    String usual = usual(chord);
                    if (other != null)
                        screen.confirm(Keys.label(chord) + " is used for " + Actions.ALL.get(other).title, "Use it here instead", assign);
                    else if (usual != null) screen.confirm(Keys.label(chord) + " normally " + usual, "Use it here instead", assign);
                    else assign.run();
                });
            });
        };
    }

    /** What the player does with a button that has no assignment. */
    private static String usual(String chord) {
        switch (chord) {
            case "DPAD_LEFT": return "jumps back";
            case "DPAD_RIGHT": return "jumps forward";
            case "DPAD_UP": case "INFO": return "shows statistics";
            case "DPAD_DOWN": case "MENU": return "opens the playback menu";
            case "DPAD_CENTER": case "ENTER": return "plays or pauses";
            default: return null;
        }
    }

    private static void store(Activity a, String id, List<String> keys, String taken) {
        Map<String,List<String>> changes = KeyRouter.changes(a);
        changes.put(id, keys);
        // One button starts one action. Take it away from the action that had it.
        if (taken != null) for (Map.Entry<String,List<String>> e : changes.entrySet())
            if (!e.getKey().equals(id)) e.getValue().remove(taken);
        KeyRouter.save(a, changes);
    }
}
