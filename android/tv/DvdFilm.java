// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import io.github.solosaftis.vlccraft.core.Player;
import java.util.List;

final class DvdFilm {
    // TV opens DVDs with avcodec and the software deinterlacer. Leave
    // progressive frames alone. Yadif emits one picture per input frame.
    static void apply(int kind, boolean enabled, List<String> options) {
        if (!enabled || (kind != Player.DVD && kind != Player.DVD_FEATURE)) return;
        options.removeIf(v -> v.startsWith("--deinterlace=") || v.startsWith("--deinterlace-mode="));
        options.add("--deinterlace=-1");
        options.add("--deinterlace-mode=yadif");
    }
}
