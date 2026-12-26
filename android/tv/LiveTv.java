// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Handler;
import android.os.SystemClock;
import io.github.solosaftis.vlccraft.core.Broadcast;
import io.github.solosaftis.vlccraft.core.Player;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;

final class LiveTv {
    private final Activity activity;
    private final ExecutorService worker;
    private final Handler main;
    private Player source;
    private long next;
    private int state;
    private boolean pending;

    LiveTv(Activity a, ExecutorService w, Handler h) {
        activity = a;
        worker = w;
        main = h;
    }

    void clear() { source = null; }

    void tick(Player p) {
        if (source != p) {
            source = p;
            state = 0;
            next = 0;
        }
        if (p.platformPlayback() || pending || SystemClock.uptimeMillis() < next) return;
        pending = true;
        worker.execute(() -> {
            int flags = Broadcast.status(p);
            main.post(() -> {
                pending = false;
                if (p != source) return;
                state = flags;
                next = SystemClock.uptimeMillis() + 2000;
            });
        });
    }

    void menu(Player p, Map<String,Runnable> menu, Consumer<AlertDialog> opened) {
        if (source != p) return;
        if ((state & Broadcast.GUIDE) != 0)
            menu.put("Programme guide", () -> opened.accept(new ProgrammeGuide(activity,p,worker,main).start()));
        if ((state & Broadcast.TEXT) != 0)
            menu.put("Teletext", () -> opened.accept(new Teletext(activity,p,worker,main).start()));
    }
}
