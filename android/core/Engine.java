// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft.core;

import java.nio.charset.StandardCharsets;

/** Facts about the bundled VLC engine: its options, its modules and its messages. */
public final class Engine {
    static {
        System.loadLibrary("vlc");
        System.loadLibrary("craft");
    }

    /** Separators of the records below. The engine's own texts never contain them. */
    public static final char RECORD = '\u001e', FIELD = '\u001f', ITEM = '\u001d';

    private static native byte[] options();
    private static native byte[] modules();
    private static native byte[] messages(long after);
    private static native void clear();
    private static native void logging(int level, byte[] file, boolean html);
    private static native byte[] version();

    private static String text(byte[] raw) { return raw == null ? "" : new String(raw, StandardCharsets.UTF_8); }

    /**
     * Every saved option. Loads the module list, so call it from a worker. Fields: name, module, type,
     * title, help, category, subcategory, default, minimum, maximum, choices as value and label pairs.
     */
    public static String describeOptions() { return text(options()); }

    /** Fields: name, title, capability, score, help. */
    public static String describeModules() { return text(modules()); }

    /** Messages after a sequence number. Fields: sequence, time in ms, level, module, text. */
    public static String log(long after) { return text(messages(after)); }
    public static void clearLog() { clear(); }

    /** level 0 keeps errors, 1 adds warnings and information, 2 adds debug messages. file may be null. */
    public static void configureLog(int level, String file, boolean html) {
        logging(level, file == null ? null : (file + "\0").getBytes(StandardCharsets.UTF_8), html);
    }

    /** VLC version, compiler and engine revision, one per line. */
    public static String about() { return text(version()); }
}
