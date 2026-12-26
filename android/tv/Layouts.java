// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;
import android.content.Context;
import java.util.*;

/** Settings for the button row: on or off, its presets and the editor. */
final class Layouts implements SettingsPage {
    private static final String STANDARD = "Standard";
    @Override public String category() { return INTERFACE; }
    @Override public String title() { return "Button row"; }
    @Override public String[] backup() { return new String[]{"app/*"}; }

    private static LinkedHashMap<String,String> presets(Context c) { return PlayerLayout.presets(AppSettings.of(c).get("presets")); }
    private static String chosen(Context c) {
        String name = AppSettings.of(c).get("preset");
        return presets(c).containsKey(name) ? name : STANDARD;
    }
    static String current(Context c) {
        String saved = presets(c).get(chosen(c));
        return saved == null ? PlayerLayout.standard().toString() : saved;
    }

    private static void save(Context c, Map<String,String> presets, String chosen) {
        AppSettings.of(c).set("presets", PlayerLayout.savePresets(presets));
        AppSettings.of(c).set("preset", chosen);
    }

    /** Editing the built-in layout works on a copy, so that Standard always stays as it is. */
    private static void store(Context c, PlayerLayout layout) {
        LinkedHashMap<String,String> presets = presets(c);
        String name = chosen(c);
        if (name.equals(STANDARD)) name = PlayerLayout.free(presets, "My layout");
        presets.put(name, layout.toString());
        save(c, presets, name);
    }

    @Override public void rows(Activity a, SettingsRows rows) {
        AppSettings s = AppSettings.of(a);
        rows.toggle("Show a row of buttons", "Adds buttons under the timeline. Down moves to them, and Down again opens the playback menu.",
            s::buttonBar, v -> s.set("button_bar", v), false).keywords("toolbar controls customize");
        List<String> names = new ArrayList<>(presets(a).keySet());
        names.add(0, STANDARD);
        rows.choice("Layout", "Which buttons to show. Changes apply to the next file.", names.toArray(new String[0]),
            () -> names.indexOf(chosen(a)), i -> s.set("preset", names.get(i)), 0).keywords("preset");
        for (int z = 0; z < PlayerLayout.ZONES.length; z++) {
            String zone = PlayerLayout.ZONES[z];
            rows.page(PlayerLayout.ZONE_NAMES[z], "Add, move or remove items.", out -> zone(a, out, zone))
                .value = () -> PlayerLayout.parse(current(a)).zones.get(zone).size() + " items";
        }
        rows.page("Manage layouts", "Save, rename, copy or delete layouts.", out -> manage(a, out));
    }

    private static void zone(Activity a, SettingsRows out, String zone) {
        PlayerLayout layout = PlayerLayout.parse(current(a));
        List<String> items = layout.zones.get(zone);
        boolean header = zone.equals(PlayerLayout.HEADER);
        for (int i = 0; i < items.size(); i++) {
            int index = i;
            String id = items.get(i);
            out.action(PlayerLayout.CONTROLS.get(id).title, "Move or remove this item.", null, null).open = screen -> {
                List<String> labels = new ArrayList<>(Arrays.asList("Move earlier", "Move later", "Remove"));
                if (!header) for (int z = 1; z < PlayerLayout.ZONES.length; z++)
                    if (!PlayerLayout.ZONES[z].equals(zone)) labels.add("Move to " + PlayerLayout.ZONE_NAMES[z].toLowerCase(Locale.ROOT));
                Panel.show(a, PlayerLayout.CONTROLS.get(id).title, labels.toArray(new String[0]), choice -> {
                    if (choice < 2) layout.move(zone, index, choice == 0 ? -1 : 1);
                    else {
                        items.remove(index);
                        int n = 3;
                        for (int z = 1; choice > 2 && z < PlayerLayout.ZONES.length; z++)
                            if (!PlayerLayout.ZONES[z].equals(zone) && n++ == choice) layout.zones.get(PlayerLayout.ZONES[z]).add(id);
                    }
                    store(a, layout);
                    screen.refresh();
                });
            };
        }
        if (items.isEmpty()) out.note("Nothing here yet.");
        out.action("Add…", "Items that are not in the layout yet. Buttons that a file cannot use stay hidden.", null, null).open = screen -> {
            List<String> choices = layout.available(header);
            String[] labels = new String[choices.size()];
            for (int i = 0; i < labels.length; i++) labels[i] = PlayerLayout.CONTROLS.get(choices.get(i)).title;
            screen.choose("Add", labels, -1, i -> { items.add(choices.get(i)); store(a, layout); screen.refresh(); });
        };
    }

    private static void manage(Activity a, SettingsRows out) {
        LinkedHashMap<String,String> presets = presets(a);
        String now = chosen(a);
        out.action("Save as a new layout", "Copy of " + now + " under a new name.", null, null).open = screen ->
            screen.type("Name of the new layout", "", PlayerLayout.free(presets, now.equals(STANDARD) ? "My layout" : now), false, typed -> {
                String name = PlayerLayout.name(typed, presets);
                if (name == null) return "Choose a new name of at most " + PlayerLayout.NAME_LIMIT + " characters.";
                presets.put(name, current(a));
                save(a, presets, name);
                screen.refresh();
                return null;
            });
        for (String name : presets.keySet())
            out.action(name, "Rename, delete or use this layout.", () -> name.equals(chosen(a)) ? "In use" : "", null).open = screen ->
                Panel.show(a, name, new String[]{"Use this layout", "Rename", "Delete"}, choice -> {
                    if (choice == 0) { save(a, presets, name); screen.refresh(); }
                    else if (choice == 1) screen.type("Rename layout", "", name, false, typed -> {
                        if (typed.trim().equals(name)) return null;
                        String fresh = PlayerLayout.name(typed, presets);
                        if (fresh == null) return "Choose a new name of at most " + PlayerLayout.NAME_LIMIT + " characters.";
                        LinkedHashMap<String,String> renamed = new LinkedHashMap<>();
                        for (Map.Entry<String,String> e : presets.entrySet()) renamed.put(e.getKey().equals(name) ? fresh : e.getKey(), e.getValue());
                        save(a, renamed, name.equals(chosen(a)) ? fresh : chosen(a));
                        screen.refresh();
                        return null;
                    });
                    else screen.confirm("Delete " + name + "?", "Delete", () -> {
                        presets.remove(name);
                        save(a, presets, name.equals(chosen(a)) ? STANDARD : chosen(a));
                        screen.refresh();
                    });
                });
    }
}
