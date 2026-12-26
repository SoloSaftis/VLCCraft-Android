// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

/** Menu rows map to the original sort:files values, even when dates are unavailable. */
final class FolderOrder {
    private static final String[] NAMES = {"Name A-Z", "Name Z-A", "Newest first", "Largest first"};
    private final int[] values;
    final int selected;

    FolderOrder(boolean dates, int saved) {
        values = dates ? new int[]{0, 1, 2, 3} : new int[]{0, 1, 3};
        int row = 0;
        for (int i = 0; i < values.length; i++) if (values[i] == saved) row = i;
        selected = row;
    }

    int value(int row) { return values[row]; }
    String label() { return NAMES[value(selected)]; }

    String[] labels() {
        String[] labels = new String[values.length];
        for (int i = 0; i < values.length; i++) labels[i] = (i == selected ? "✓  " : "") + NAMES[value(i)];
        return labels;
    }
}
