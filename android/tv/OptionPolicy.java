// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import java.util.regex.Pattern;

/** Engine options that would do nothing, or would fight with the TV player, and why. */
final class OptionPolicy {
    private static final String[][] RULES = {
        {"key-.*", "Buttons and keys are assigned under Controls."},
        {"(extrashort|short|medium|long)-jump-size", "Jump sizes are set under Controls."},
        {"hotkeys-.*|mouse-.*|keyboard-events|mouse-events", "A TV remote has no mouse. Buttons are assigned under Controls."},
        {"intf|extraintf|control|lua|lua-.*|rc-.*|telnet-.*|http-(password|src|index)|color|interact|socks.*",
            "Desktop control interfaces. Remote control is under Network."},
        {"http-(host|port|cert|key)|https-port|rtsp-(host|port)|vlm-conf|sout-vod-.*", "Opens a server without VLCCraft's access token."},
        {"video-on-top|video-wallpaper|embedded-video|video-deco|video-title|fullscreen|width|height|drawable-.*",
            "Desktop window behaviour. The TV player always fills the screen."},
        {"video-title-(show|timeout|position)", "The TV player shows its own title."},
        {"disable-screensaver", "The TV player keeps the screen on during playback."},
        {"snapshot-.*", "Save video frame uses Android's screen capture and its own folder."},
        {"random|loop|repeat|play-and-(exit|stop)|start-paused|playlist-.*|startup-options|open|input-list",
            "The TV player has its own queue. See Playback."},
        {"play-and-pause", "Use Pause at the end of each item in Play queue."},
        {"playlist-cork", "Android audio focus pauses playback."},
        {"media-library-startup|auto-preparse|preparse-.*|fetch-art-.*|recursive|ignore-filetypes|show-hiddenfiles|services-discovery|album-art-filename",
            "Android's media library supplies the files."},
        {"language", "VLCCraft follows the language of Android."},
        {"save-recentplay|recentplay-filter", "History is set under Privacy."},
        {"restore-playback-(pos|states)", "See Continue where you left off under Playback."},
        {"bookmark(s|[0-9]+)", "Bookmarks are saved from the playback menu or with a button."},
        {"audio-language|sub-language", "See Audio and subtitle languages."},
        {"audiotrack-.*|avcodec-object-channels|spdif|audio-device-default|volume-save|audio",
            "Set by Audio output, which follows the connected receiver."},
        {"craft-levels-fd|audio-visual|visualization-size|effect-.*|visual-.*|spect-.*", "Set by Visualizations in the music menu."},
        {"equalizer-.*", "Set by Equalizer in the music menu."},
        {"dvd|vcd|bluray-java-home|bluray-keydb|bluray-menu|dvdnav-menu", "Discs are opened from Home and the disc pages."},
        {"file-logging|logfile|logmode|log-.*|syslog.*", "Messages are shown and saved under General."},
        {"dvb-.*", "Android gives apps no access to DVB tuner devices."},
        {"nvdec-.*|kms-.*|shm-.*|vdr-.*|dec-dev", "Needs desktop hardware or another desktop program."},
        {"opengl-gl|pl-gpu", "Android uses OpenGL ES."},
        {"keystore|gnutls-dir-trust", "Desktop password and certificate stores do not exist on Android."},
        {"satip-channellist-url|radio-browser-baseurl|upnp-server-name", "Belongs to a desktop discovery service."},
    };
    private static final Pattern[] NAMES = new Pattern[RULES.length];
    static { for (int i = 0; i < RULES.length; i++) NAMES[i] = Pattern.compile(RULES[i][0]); }

    /** null when the option can be changed on this device. */
    static String reason(String name) {
        for (int i = 0; i < RULES.length; i++) if (NAMES[i].matcher(name).matches()) return RULES[i][1];
        return null;
    }
}
