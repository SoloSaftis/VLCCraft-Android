// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;
import java.util.*;

/** Every option of the bundled engine, from the engine's own descriptions. */
final class EnginePage implements SettingsPage {
    @Override public String category() { return ADVANCED; }
    @Override public String title() { return ""; }

    @Override public void rows(Activity a, SettingsRows rows) {
        if (EngineOptions.all().isEmpty()) { rows.note("Reading the player's options…"); return; }
        if (EngineOptions.suspended(a)) {
            rows.note("Your changed player options are off, because playback did not start with them.");
            rows.action("Use them again", "Try the changed options with the next file.", null,
                () -> EngineOptions.retry(a)).open = screen -> { EngineOptions.retry(a); screen.refresh(); };
        } else rows.note("These options go straight to the VLC engine and apply to the next file. If one stops playback, VLCCraft starts without them.");
        List<EngineOption> changed = EngineOptions.changed(a);
        rows.page("Changed options", "Review everything that differs from the engine's defaults.", out -> {
            List<EngineOption> now = EngineOptions.changed(a);
            if (now.isEmpty()) out.note("No player options have been changed.");
            for (EngineOption o : now) out.list.add(EngineRows.make(a, o, o.title, o.help));
            if (!now.isEmpty()) out.action("Reset all player options", "Restore every engine default.", null, null).open = screen ->
                screen.confirm("Reset all " + EngineOptions.changed(a).size() + " player options?", "Reset", () -> {
                    EngineOptions.resetAll(a);
                    screen.back();
                });
        }).value = () -> Integer.toString(changed.size());

        Map<String,Map<String,List<EngineOption>>> tree = new TreeMap<>();
        List<EngineOption> hidden = new ArrayList<>();
        for (EngineOption o : EngineOptions.all().values()) {
            if (OptionPolicy.reason(o.name) != null) { hidden.add(o); continue; }
            tree.computeIfAbsent(o.category, k -> new TreeMap<>()).computeIfAbsent(o.section, k -> new ArrayList<>()).add(o);
        }
        for (Map.Entry<String,Map<String,List<EngineOption>>> category : tree.entrySet()) {
            rows.heading(category.getKey());
            for (Map.Entry<String,List<EngineOption>> section : category.getValue().entrySet())
                rows.page(section.getKey(), "", out -> options(a, out, section.getValue()))
                    .value = () -> Integer.toString(section.getValue().size());
        }
        rows.heading("Not on this device");
        rows.page("Options without effect here", "Desktop options and the reason they are left out.", out -> {
            Map<String,List<String>> reasons = new LinkedHashMap<>();
            for (EngineOption o : hidden) reasons.computeIfAbsent(OptionPolicy.reason(o.name), k -> new ArrayList<>()).add(o.name);
            for (Map.Entry<String,List<String>> e : reasons.entrySet()) {
                out.note(e.getKey());
                out.action(e.getValue().size() + " options", String.join(", ", e.getValue()), null, () -> {}).open = null;
            }
        }).value = () -> Integer.toString(hidden.size());
    }

    private static void options(Activity a, SettingsRows out, List<EngineOption> options) {
        Map<String,List<EngineOption>> modules = new LinkedHashMap<>();
        // The engine's general options first, then one group per module.
        for (EngineOption o : options) if (o.module.equals("core")) modules.computeIfAbsent("General", k -> new ArrayList<>()).add(o);
        for (EngineOption o : options) if (!o.module.equals("core")) modules.computeIfAbsent(o.module, k -> new ArrayList<>()).add(o);
        for (Map.Entry<String,List<EngineOption>> e : modules.entrySet()) {
            if (modules.size() > 1) out.heading(e.getKey());
            for (EngineOption o : e.getValue()) out.list.add(EngineRows.make(a, o, o.title, o.help));
        }
    }

    @Override public void search(Activity a, String needle, SettingsRows found) {
        for (EngineOption o : EngineOptions.all().values()) {
            if (found.list.size() > 200) return;
            if (OptionPolicy.reason(o.name) != null || !(o.name + " " + o.title).toLowerCase(Locale.ROOT).contains(needle)) continue;
            SettingsRows.Row row = EngineRows.make(a, o, o.title, o.help);
            row.place = "Player option  ·  " + o.name;
            found.list.add(row);
        }
    }

    @Override public String[] backup() { return new String[]{"engine/*"}; }
}
