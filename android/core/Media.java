// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft.core;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Folder listing, network discovery, metadata, conversion and renderers through libVLC.
 * Methods can block briefly. Use a worker thread. Callbacks arrive on VLC threads.
 */
public final class Media implements AutoCloseable {
    static {
        System.loadLibrary("vlc");
        System.loadLibrary("craft");
        setup();
    }

    /** Fixed metadata fields in libvlc_meta_t order. */
    public static final String[] FIELDS = {"Title","Artist","Genre","Copyright","Album","Track number",
        "Description","Rating","Date","Setting","URL","Language","Now playing","Publisher","Encoded by",
        "Artwork","Track ID","Track total","Director","Season","Episode","Show name","Actors",
        "Album artist","Disc number","Disc total","Compilation"};
    public static final int FILE = 1, DIRECTORY = 2, DISC = 3, STREAM = 4, PLAYLIST = 5;

    public static final class Item {
        public final String name, mrl, artwork;
        public final int type;
        public final long durationMs, size;
        Item(String[] v, int at) {
            mrl = v[at+1] == null ? "" : v[at+1];
            name = v[at] == null || v[at].isEmpty() ? mrl.substring(mrl.lastIndexOf('/')+1) : v[at];
            type = (int) number(v[at+2]);
            durationMs = Math.max(0, number(v[at+3]));
            size = Math.max(0, number(v[at+4]));
            artwork = v[at+5];
        }
    }

    public static final class Result {
        public final boolean ok;
        public final List<Item> items = new ArrayList<>();
        /** Indexed by FIELDS. */
        public final String[] meta = new String[FIELDS.length];
        public final Map<String,String> extra = new LinkedHashMap<>();
        /** First line is the track kind, then "Label\tValue" lines. */
        public final String[] tracks;
        Result(int status, String[] rows, String[] fields, String[] tracks) {
            ok = status == 3;
            for (int i = 0; i + 5 < rows.length; i += 6) items.add(new Item(rows, i));
            System.arraycopy(fields, 0, meta, 0, Math.min(fields.length, meta.length));
            for (int i = meta.length; i + 1 < fields.length; i += 2)
                if (fields[i] != null && fields[i+1] != null) extra.put(fields[i], fields[i+1]);
            this.tracks = tracks;
        }
    }

    public static final class Renderer {
        public final long id;
        public final String name, type;
        public final boolean audio, video;
        Renderer(long id, int flags, String name, String type) {
            this.id = id;
            this.name = name == null || name.isEmpty() ? "Unnamed device" : name;
            this.type = type == null ? "" : type;
            audio = (flags & 1) != 0;
            video = (flags & 2) != 0;
        }
    }

    public interface Listener<T> { void done(T value); }
    public interface RendererListener { void changed(Renderer item, boolean added); }

    /** Prompts from any libVLC instance. Answer each identifier exactly once through this class. */
    public interface Prompts {
        void login(long id, String title, String text, String user);
        void question(long id, String title, String text, String cancel, String first, String second);
        void dismissed(long id);
    }

    private static volatile Prompts prompts;
    // Native dialog pointers can be reused while an old UI dismissal is still queued.
    private static final class Prompt {
        final long pointer;
        final Prompts owner = prompts;
        final long id = requests.incrementAndGet();
        Prompt(long pointer) {
            this.pointer = pointer;
            synchronized (open) { open.put(id, this); }
        }
    }
    private static final Map<Long,Prompt> open = new HashMap<>();
    private static final AtomicLong requests = new AtomicLong();
    private static final Map<Long,Listener<Result>> parses = new HashMap<>();
    private static final Map<Long,Listener<Item>> finds = new HashMap<>();
    private static final Map<Long,RendererListener> casts = new HashMap<>();

    public static void prompts(Prompts value) { prompts = value; }

    private static native void setup();
    private static native void answerLogin(long id, byte[] user, byte[] password);
    private static native void answerQuestion(long id, int action);

    private static Prompt take(long id) { synchronized (open) { return open.remove(id); } }

    /** Null credentials cancel the request. */
    public static void answer(long id, String user, String password) {
        byte[] u = user == null ? null : utf8(user), pw = password == null ? null : utf8(password);
        Prompt p = take(id);
        if (p != null) answerLogin(p.pointer, u, pw);
    }
    /** 0 cancels, 1 or 2 choose a button. */
    public static void answer(long id, int action) {
        Prompt p = take(id);
        if (p != null) answerQuestion(p.pointer, action);
    }

    private static void onLogin(long id, byte[] title, byte[] text, byte[] user) {
        Prompt p = new Prompt(id);
        try {
            if (p.owner == null) answer(p.id, null, null);
            else p.owner.login(p.id, string(title), string(text), string(user));
        } catch (Throwable failure) {
            // Only propagate to JNI for dismissal if nobody has answered yet.
            if (take(p.id) != null) throw failure;
        }
    }
    private static void onQuestion(long id, byte[] title, byte[] text, byte[] cancel, byte[] first, byte[] second) {
        Prompt p = new Prompt(id);
        try {
            if (p.owner == null) answer(p.id, 0);
            else p.owner.question(p.id, string(title), string(text), string(cancel),
                    first == null ? null : string(first), second == null ? null : string(second));
        } catch (Throwable failure) {
            // Only propagate to JNI for dismissal if nobody has answered yet.
            if (take(p.id) != null) throw failure;
        }
    }
    private static void onDismiss(long id) {
        Prompt dismissed = null;
        synchronized (open) {
            for (Prompt p : open.values()) if (p.pointer == id) { dismissed = p; break; }
            if (dismissed == null) return;
            open.remove(dismissed.id);
        }
        answerQuestion(id, 0);
        if (dismissed.owner != null) dismissed.owner.dismissed(dismissed.id);
    }

    private static byte[] utf8(String s) { return s.getBytes(StandardCharsets.UTF_8); }
    private static String string(byte[] b) { return b == null ? "" : new String(b, StandardCharsets.UTF_8); }
    private static String[] strings(byte[][] rows) {
        String[] out = new String[rows == null ? 0 : rows.length];
        for (int i = 0; i < out.length; i++) out[i] = rows[i] == null ? null : string(rows[i]);
        return out;
    }
    private static long number(String s) {
        try { return s == null ? 0 : Long.parseLong(s); }
        catch (NumberFormatException e) { return 0; }
    }

    private static void onParsed(long id, int status, byte[][] items, byte[][] meta, byte[][] tracks) {
        Listener<Result> l;
        synchronized (parses) { l = parses.remove(id); }
        if (l != null) l.done(new Result(status, strings(items), strings(meta), strings(tracks)));
    }
    private static void onFound(long id, byte[][] row) {
        Listener<Item> l;
        synchronized (finds) { l = finds.get(id); }
        if (l != null) l.done(new Item(strings(row), 0));
    }
    private static void onRenderer(long id, long item, boolean added, int flags, byte[] name, byte[] type) {
        RendererListener l;
        synchronized (casts) { l = casts.get(id); }
        if (l != null) l.changed(new Renderer(item, flags, string(name), string(type)), added);
        else if (added) releaseRenderer(item);
    }

    private long handle;
    private final Set<Long> mine = new HashSet<>();

    public Media() {
        handle = create();
        if (handle == 0) throw new IllegalStateException("VLC is unavailable");
    }

    private static native long create();
    private static native void destroy(long handle);
    private static native boolean parse(long handle, long request, byte[] mrl, int fd, String[] options, boolean network, boolean interact);
    private static native void cancel(long handle);
    private static native int discover(long handle, long request);
    private static native int discoverRenderers(long handle, long request);
    private static native void stopSources(long handle);
    private static native boolean saveMeta(long handle, byte[] path, int[] keys, byte[][] values);

    /** Lists a folder or playlist, or reads one file. Pass fd -1 for a location. */
    public synchronized void parse(String mrl, int fd, boolean network, String[] options, Listener<Result> done) {
        long id = requests.incrementAndGet();
        synchronized (parses) { parses.put(id, done); }
        if (handle == 0 || !parse(handle, id, utf8(mrl), fd, options, network, true)) {
            synchronized (parses) { parses.remove(id); }
            done.done(new Result(0, new String[0], new String[0], new String[0]));
        }
    }
    /** Pending requests report failure. */
    public synchronized void cancel() { if (handle != 0) cancel(handle); }

    public synchronized int discover(Listener<Item> found) {
        long id = requests.incrementAndGet();
        synchronized (finds) { finds.put(id, found); }
        mine.add(id);
        return handle == 0 ? 0 : discover(handle, id);
    }
    /** Release every added renderer with releaseRenderer() when finished. */
    public synchronized int discoverRenderers(RendererListener found) {
        if (handle == 0) return 0;
        long id = requests.incrementAndGet();
        synchronized (casts) { casts.put(id, found); }
        mine.add(id);
        int started = discoverRenderers(handle, id);
        if (started == 0) {
            synchronized (casts) { casts.remove(id); }
            mine.remove(id);
        }
        return started;
    }
    public synchronized void stopRenderers(RendererListener listener) {
        // A delayed dismissal must not stop a newer dialog's discovery.
        boolean active = false;
        synchronized (casts) {
            for (long id : mine) if (casts.get(id) == listener) { active = true; break; }
        }
        if (active) stopDiscovery();
    }
    public synchronized void stopDiscovery() {
        if (handle != 0) stopSources(handle);
        unregister();
    }

    private void unregister() {
        synchronized (finds) { finds.keySet().removeAll(mine); }
        synchronized (casts) { casts.keySet().removeAll(mine); }
        mine.clear();
    }

    /** File path only. An empty value clears the field. */
    public synchronized boolean save(String path, Map<Integer,String> values) {
        int[] keys = new int[values.size()];
        byte[][] rows = new byte[keys.length][];
        int i = 0;
        for (Map.Entry<Integer,String> e : values.entrySet()) {
            keys[i] = e.getKey();
            rows[i++] = utf8(e.getValue());
        }
        return handle != 0 && saveMeta(handle, utf8(path), keys, rows);
    }

    @Override public synchronized void close() {
        if (handle == 0) return;
        cancel(handle);
        destroy(handle);
        handle = 0;
        unregister();
    }

    /** Applies to playback sessions opened afterwards. Zero plays on this device. */
    public static native void selectRenderer(long item);
    public static native void releaseRenderer(long item);

    /** Runs a stream output chain without a display. */
    public static final class Conversion implements AutoCloseable {
        private long job;
        public Conversion(String mrl, int fd, String[] options) {
            job = convert(utf8(mrl), fd, options);
            if (job == 0) throw new IllegalStateException("Conversion failed to start");
        }
        /** VLC player state, position and length in milliseconds. */
        public synchronized long[] status() { return job == 0 ? new long[]{4,0,0} : convertStatus(job); }
        @Override public synchronized void close() {
            if (job != 0) endConvert(job);
            job = 0;
        }
    }
    private static native long convert(byte[] mrl, int fd, String[] options);
    private static native long[] convertStatus(long job);
    private static native void endConvert(long job);

    private static native boolean slave(long player, boolean subtitle, byte[] uri);
    /** Adds an external subtitle or audio track and selects it. */
    public static boolean addTrack(Player p, boolean subtitle, String uri) {
        synchronized (p) { return p.engine() != 0 && slave(p.engine(), subtitle, utf8(uri)); }
    }
    private static native void record(long player, boolean enable, byte[] folder);
    public static boolean record(Player p, boolean enable, String folder) {
        synchronized (p) {
            if (p.engine() == 0) return false;
            record(p.engine(), enable, enable ? utf8(folder) : null);
            return true;
        }
    }
}
