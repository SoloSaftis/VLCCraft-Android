// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;
import android.app.AlertDialog;
import android.widget.ArrayAdapter;
import io.github.solosaftis.vlccraft.core.Media;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** Playback on a Chromecast or DLNA device. The choice applies to the next opened file and lasts for this run. */
final class Cast {
    private static Media.Renderer chosen;
    private Cast() {}

    static boolean active() { return chosen != null; }
    static String label() { return chosen == null ? "This device" : chosen.name; }

    private static String kind(Media.Renderer r) {
        String type = r.type.equals("chromecast") ? "Google Cast" : r.type.startsWith("airplay") ? "AirPlay 2"
            : r.type.equals("upnp") || r.type.endsWith("dlna") ? "DLNA" : r.type;
        return type + (r.video ? "" : "   ·   audio only");
    }

    /** changed runs after a different device was chosen. */
    static AlertDialog show(Hub hub, Runnable changed) {
        Activity a = hub.activity;
        ArrayAdapter<String> rows = new ArrayAdapter<>(a, android.R.layout.simple_list_item_1);
        Map<Long,Media.Renderer> found = new LinkedHashMap<>();
        AtomicBoolean closed = new AtomicBoolean();
        AtomicReference<Media> source = new AtomicReference<>();
        List<Media.Renderer> shown = new ArrayList<>();
        Runnable fill = () -> {
            shown.clear();
            if (chosen != null && !found.containsKey(chosen.id)) shown.add(chosen);
            shown.addAll(found.values());
            rows.setNotifyOnChange(false);
            rows.clear();
            rows.add((chosen == null ? "✓  " : "") + "This device");
            for (Media.Renderer r : shown) rows.add((chosen != null && chosen.id == r.id ? "✓  " : "") + r.name + "\n" + kind(r));
            rows.notifyDataSetChanged();
        };
        fill.run();
        AlertDialog dialog = new AlertDialog.Builder(a).setTitle("Cast   ·   searching the network…").setAdapter(rows, (d, i) -> {
            Media.Renderer next = i == 0 ? null : shown.get(i - 1);
            if ((next == null) == (chosen == null) && (next == null || next.id == chosen.id)) return;
            chosen = next;
            Media.selectRenderer(next == null ? 0 : next.id);
            changed.run();
        }).setNegativeButton("Close", null).create();
        hub.multicast(true);
        Media.RendererListener listener = (r, added) -> hub.main.post(() -> {
            if (closed.get() || !dialog.isShowing()) {
                if (added) Media.releaseRenderer(r.id);
                return;
            }
            if (added) { if (found.put(r.id, r) != null) Media.releaseRenderer(r.id); }
            else if (found.remove(r.id) != null) Media.releaseRenderer(r.id);
            fill.run();
        });
        hub.background(() -> {
            if (closed.get()) return null;
            Media media = hub.media();
            source.set(media);
            synchronized (media) {
                if (closed.get()) return null;
                media.stopDiscovery();
                int started = media.discoverRenderers(listener);
                return () -> { if (!closed.get() && started == 0) dialog.setTitle("Cast   ·   discovery is not available"); };
            }
        });
        dialog.setOnDismissListener(d -> {
            closed.set(true);
            // selectRenderer retains its own reference, independent of discovery.
            for (long id : found.keySet()) Media.releaseRenderer(id);
            found.clear();
            hub.multicast(false);
            Media media = source.get();
            if (media != null) hub.background(() -> { media.stopRenderers(listener); return null; });
        });
        dialog.show();
        dialog.getListView().requestFocus();
        return dialog;
    }

    /** The chosen device failed or the user stopped casting. */
    static void local() {
        chosen = null;
        Media.selectRenderer(0);
    }
}
