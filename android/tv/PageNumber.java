// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

/** Teletext magazines 1 through 8, two decimal digits per magazine. */
final class PageNumber {
    private int value;

    void clear() { value = 0; }
    boolean empty() { return value == 0; }
    String prompt() {
        return empty() ? "___" : value + (value < 10 ? "__" : "_");
    }

    // -1 invalid, 0 incomplete, otherwise submit and reset.
    int digit(int n) {
        if (n < 0 || n > 9 || (empty() && (n == 0 || n == 9))) return -1;
        int page = value*10 + n;
        value = page < 100 ? page : 0;
        return value == 0 ? page : 0;
    }
}
