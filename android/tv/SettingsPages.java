// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import java.util.*;

/** Every page of the settings screen. One line per page keeps merges simple. */
final class SettingsPages {
    static final List<SettingsPage> ALL = Collections.unmodifiableList(Arrays.asList(
        new GeneralPage(),
        new AppearancePage(),
        new MessagesPage(),
        AboutPages.ABOUT,
        new InterfacePage(),
        new Layouts(),
        new PrivacyPage(),
        new ControlsPage(),
        new PlaybackPage(),
        OutputPages.PICTURE,
        OutputPages.SOUND,
        EnginePages.SOUND,
        new LanguagePage(),
        new SubtitlePage(),
        new RemoteControl(),
        EnginePages.NETWORK,
        EnginePages.SPEED,
        EnginePages.RECORDING,
        AboutPages.MODULES,
        new EnginePage()
    ));

    /** Categories that have a page, in the desktop's order, followed by any others. */
    static List<String> categories() {
        Set<String> used = new LinkedHashSet<>();
        for (SettingsPage page : ALL) used.add(page.category());
        List<String> result = new ArrayList<>();
        for (String name : SettingsPage.ORDER) if (used.remove(name)) result.add(name);
        result.addAll(used);
        return result;
    }
}
