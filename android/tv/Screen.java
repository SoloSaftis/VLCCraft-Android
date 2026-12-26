// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import java.util.*;

/** One page of rows. Loaded on the hub's worker, drawn by Hub. */
abstract class Screen {
    static final class Row {
        String title = "", detail = "", section;
        /** MediaStore item, album, file or http(s) picture for the grid and list. Null shows the symbol. */
        android.net.Uri art;
        String symbol = "♪";
        int progress;
        boolean marked;
        Runnable open, menu;
        Row(String title, String detail, Runnable open) {
            this.title = title == null ? "" : title;
            this.detail = detail == null ? "" : detail;
            this.open = open;
        }
        Row art(android.net.Uri uri, String symbol) { art = uri; this.symbol = symbol; return this; }
        Row menu(Runnable r) { menu = r; return this; }
        Row progress(int percent) { progress = percent; return this; }
        Row mark(boolean value) { marked = value; return this; }
    }
    static final class Tool {
        final String label;
        final Runnable run;
        final boolean on;
        Tool(String label, boolean on, Runnable run) { this.label = label; this.on = on; this.run = run; }
    }

    final String title;
    /** Shown when there are no rows. */
    String empty = "Nothing here yet.";
    String status = "";
    boolean grid;
    int selected;
    boolean toolFocus;
    int toolIndex;
    final List<Row> rows = new ArrayList<>();
    final List<Tool> tools = new ArrayList<>();

    Screen(String title) { this.title = title; }

    /** Worker thread. Fill rows and tools. The lists were cleared. Throw IOException with a user message to fail. */
    abstract void load() throws java.io.IOException;
    /** Main thread, when the page leaves the stack. */
    void closed() {}
    String heading() { return title; }
}
