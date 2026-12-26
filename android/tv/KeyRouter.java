// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.content.Context;
import android.view.KeyEvent;
import java.util.*;
import java.util.function.*;

/** Sends assigned buttons and keys to their action. Everything else keeps its normal meaning. */
final class KeyRouter {
    private final Consumer<String> run;
    private final Consumer<KeyEvent> normal;
    private Map<String,String> table = Collections.emptyMap();
    private int waiting;
    private boolean held;

    KeyRouter(Consumer<String> run, Consumer<KeyEvent> normal) { this.run = run; this.normal = normal; }

    static Map<String,List<String>> changes(Context c) { return Keys.parse(AppSettings.of(c).get("keys")); }
    static void save(Context c, Map<String,List<String>> changes) { AppSettings.of(c).set("keys", Keys.save(changes)); }

    void load(Context c) { table = Keys.table(Actions.defaults(), changes(c)); }

    static String name(KeyEvent e, boolean held) {
        String key = KeyEvent.keyCodeToString(e.getKeyCode());
        if (!key.startsWith("KEYCODE_")) return "";
        int modifiers = (e.isShiftPressed() ? Keys.SHIFT : 0) | (e.isCtrlPressed() ? Keys.CTRL : 0) |
            (e.isAltPressed() ? Keys.ALT : 0) | (e.isMetaPressed() ? Keys.META : 0);
        return Keys.chord(key.substring(8), modifiers, held);
    }

    /** Remotes send repeats while a button is down, Android flags one of them as a long press. */
    static boolean held(KeyEvent e) { return e.isLongPress() || e.getEventTime() - e.getDownTime() >= Keys.HOLD_MS; }

    boolean handle(KeyEvent e) {
        String chord = name(e, false), tap = table.get(chord), hold = table.get(chord + "*");
        if (chord.isEmpty() || tap == null && hold == null) return false;
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        if (hold != null) {
            // The short meaning has to wait until the button is released.
            if (down && e.getRepeatCount() == 0) { waiting = e.getKeyCode(); held = false; }
            else if (down) {
                if (!held && waiting == e.getKeyCode() && held(e)) {
                    held = true;
                    run.accept(hold);
                }
            } else if (waiting == e.getKeyCode()) {
                waiting = 0;
                if (!held && !e.isCanceled()) {
                    if (tap != null) run.accept(tap);
                    else { normal.accept(KeyEvent.changeAction(e, KeyEvent.ACTION_DOWN)); normal.accept(e); }
                }
            }
            return true;
        }
        if (down && (e.getRepeatCount() == 0 || Actions.ALL.get(tap) != null && Actions.ALL.get(tap).repeats)) run.accept(tap);
        return true;
    }
}
