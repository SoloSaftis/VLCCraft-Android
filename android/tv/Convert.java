// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import io.github.solosaftis.vlccraft.core.Media;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

/** Converts or copies one item at a time to the shared Movies or Music folder. Runs while the app is open. */
final class Convert {
    private static final class Profile {
        final String name, transcode, mux, extension;
        final boolean audio;
        Profile(String name, String transcode, String mux, String extension, boolean audio) {
            this.name = name; this.transcode = transcode; this.mux = mux; this.extension = extension; this.audio = audio;
        }
    }
    private static final String AAC = "acodec=mp4a,ab=192,channels=2,samplerate=48000", MP3 = "acodec=mp3,ab=192,channels=2,samplerate=44100",
        X264 = "vcodec=h264,venc=x264{preset=veryfast,crf=21}";
    private static final Profile[] PROFILES = {
        new Profile("Copy without conversion  ·  Matroska", "", "avformat{mux=matroska}", "mkv", false),
        new Profile("Copy without conversion  ·  MP4", "", "mp4", "mp4", false),
        new Profile("Copy without conversion  ·  MPEG-TS", "", "ts", "ts", false),
        new Profile("Video  ·  H.264 and AAC (MP4)", X264 + "," + AAC, "mp4", "mp4", false),
        new Profile("Video  ·  H.264 and AAC, 1080p (MP4)", X264 + ",maxheight=1080,maxwidth=1920," + AAC, "mp4", "mp4", false),
        new Profile("Video  ·  H.264 and AAC, 720p (MP4)", X264 + ",maxheight=720,maxwidth=1280," + AAC, "mp4", "mp4", false),
        new Profile("Video  ·  H.264 and MP3 (TS)", X264 + "," + MP3, "ts", "ts", false),
        new Profile("Video  ·  VP8 and Vorbis (WebM)", "vcodec=VP80,vb=2000,acodec=vorb,ab=128,channels=2,samplerate=44100", "avformat{mux=webm}", "webm", false),
        new Profile("Video  ·  MPEG-2 and MPEG audio (TS)", "vcodec=mp2v,vb=6000,acodec=mpga,ab=192,channels=2,samplerate=44100", "ts", "ts", false),
        new Profile("Audio  ·  AAC (M4A)", "vcodec=none," + AAC, "mp4", "m4a", true),
        new Profile("Audio  ·  MP3", "vcodec=none," + MP3, "dummy", "mp3", true),
        new Profile("Audio  ·  Vorbis (OGG)", "vcodec=none,acodec=vorb,ab=192,channels=2,samplerate=44100", "ogg", "ogg", true),
        new Profile("Audio  ·  FLAC", "vcodec=none,acodec=flac", "dummy", "flac", true),
        new Profile("Audio  ·  CD quality (WAV)", "vcodec=none,acodec=s16l,channels=2,samplerate=44100", "wav", "wav", true),
    };

    private static final class Job {
        Library.Entry source;
        Profile profile;
        File file;
        volatile String state = "Waiting";
        volatile int percent;
        volatile boolean running = true, cancel, keep;
    }
    private static final List<Job> jobs = new CopyOnWriteArrayList<>();
    private static final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 5, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), r -> new Thread(r, "VLCCraft convert"));
    static { worker.allowCoreThreadTimeOut(true); }

    private Convert() {}

    static void show(Hub hub, Library.Entry source) {
        List<Profile> usable = new ArrayList<>();
        for (Profile p : PROFILES) if (!source.music || p.audio || p.transcode.isEmpty()) usable.add(p);
        String[] names = new String[usable.size()];
        for (int i = 0; i < names.length; i++) names[i] = usable.get(i).name;
        Panel.show(hub.activity, "Convert or save a copy", names, i -> {
            Job job = new Job();
            job.source = source;
            job.profile = usable.get(i);
            Context app = hub.activity.getApplicationContext();
            Logins.Servers servers = hub.logins.servers;
            hub.media(); // Installs the login prompts.
            jobs.add(job);
            worker.execute(() -> run(app, job, servers));
            if (hub.showing()) hub.open(list(hub)); else hub.toast("Converting in the background. See Library, Conversions.");
        });
    }

    static boolean any() { return !jobs.isEmpty(); }

    static Screen list(Hub hub) {
        return new Screen("Conversions") {
            { empty = "No conversions."; status = "Keep VLCCraft open until conversions finish."; }
            @Override void load() {
                boolean busy = false, done = false;
                for (Job j : jobs) {
                    busy |= j.running;
                    done |= !j.running;
                    rows.add(new Row(j.source.title, j.state + "   ·   " + j.profile.name, () -> {
                        if (!j.running) return;
                        Panel.show(hub.activity, "Stop this conversion?", new String[]{"Continue", "Stop and keep the converted part", "Stop and delete"}, i -> {
                            j.keep = i == 1;
                            j.cancel = i > 0;
                        });
                    }).progress(j.running ? j.percent : 0).art(null, j.running ? "…" : "✓"));
                }
                if (done) tools.add(new Tool("Clear finished", false, () -> { jobs.removeIf(j -> !j.running); hub.reload(); }));
                Screen self = this;
                if (busy) hub.main.postDelayed(() -> { if (hub.top() == self && hub.showing()) hub.reload(); }, 1500);
            }
        };
    }

    private static String quote(String s) { return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""; }

    private static void run(Context c, Job job, Logins.Servers servers) {
        if (job.cancel) { job.state = "Stopped"; job.running = false; return; }
        File folder = c.getExternalFilesDir(job.profile.audio ? Environment.DIRECTORY_MUSIC : Environment.DIRECTORY_MOVIES);
        if (folder == null) { job.state = "Storage is not available"; job.running = false; return; }
        String base = SubtitleText.base(job.source.title.split("   ·   ")[0]).replaceAll("[^\\p{L}\\p{N} ._()-]", "_").trim();
        if (base.isEmpty()) base = "Media";
        if (base.length() > 80) base = base.substring(0, 80);
        File out = new File(folder, base + " converted." + job.profile.extension);
        for (int n = 2; out.exists(); n++) out = new File(folder, base + " converted " + n + "." + job.profile.extension);
        job.file = out;
        String chain = "#" + (job.profile.transcode.isEmpty() ? "" : "transcode{" + job.profile.transcode + "}:")
            + "std{access=file,mux=" + job.profile.mux + ",dst=" + quote(out.getPath()) + "}";
        List<String> options = new ArrayList<>(Arrays.asList(":sout=" + chain, ":no-sout-keep"));
        options.add(job.profile.audio ? ":no-sout-video" : ":sout-all");
        Uri uri = job.source.uri;
        boolean network = Address.valid(uri.toString());
        boolean ok = false;
        LoginRequests.Request access = servers.opening(uri.toString());
        try (ParcelFileDescriptor fd = network ? null : c.getContentResolver().openFileDescriptor(uri, "r");
             Media.Conversion run = new Media.Conversion(network ? uri.toString() : "", fd == null ? -1 : fd.getFd(), options.toArray(new String[0]))) {
            job.state = "Converting";
            while (!job.cancel) {
                Thread.sleep(400);
                long[] s = run.status();
                if (s[2] > 0) job.percent = (int) Math.max(1, Math.min(99, 100 * s[1] / s[2]));
                job.state = "Converting   ·   " + Catalog.clock(s[1]) + (s[2] > 0 ? " / " + Catalog.clock(s[2]) : "");
                if (s[0] == 4 || s[0] == 6) { ok = s[0] == 4; break; }
            }
        } catch (IOException | RuntimeException | InterruptedException e) { ok = false; }
        finally { Logins.closed(access); }
        if (job.cancel) ok = job.keep;
        if (!ok || out.length() < 200) {
            out.delete();
            job.state = job.cancel ? "Stopped" : "Failed. This source does not work with the chosen format.";
        } else {
            job.state = "Saving";
            job.state = "Saved to " + publish(c, out, job.profile.audio);
        }
        job.running = false;
    }

    /** Moves a finished file to shared storage where Android allows it, otherwise it stays in the app folder. */
    static String publish(Context c, File file, boolean audio) {
        String type = audio ? Environment.DIRECTORY_MUSIC : Environment.DIRECTORY_MOVIES, local = "VLCCraft's " + type + " folder";
        if (Build.VERSION.SDK_INT < 29) return local;
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, file.getName());
        String mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.getName().substring(file.getName().lastIndexOf('.') + 1));
        v.put(MediaStore.MediaColumns.MIME_TYPE, mime != null && mime.startsWith(audio ? "audio/" : "video/") ? mime : audio ? "audio/*" : "video/*");
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, type + "/VLCCraft");
        v.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri row = null;
        try {
            row = c.getContentResolver().insert(audio ? MediaStore.Audio.Media.EXTERNAL_CONTENT_URI : MediaStore.Video.Media.EXTERNAL_CONTENT_URI, v);
            if (row == null) return local;
            try (InputStream in = new FileInputStream(file); OutputStream out = c.getContentResolver().openOutputStream(row)) {
                byte[] block = new byte[1 << 18];
                for (int n; (n = in.read(block)) > 0; ) out.write(block, 0, n);
            }
            v.clear();
            v.put(MediaStore.MediaColumns.IS_PENDING, 0);
            c.getContentResolver().update(row, v, null, null);
            file.delete();
            MediaIndex.invalidate();
            return type + "/VLCCraft";
        } catch (IOException | RuntimeException e) {
            if (row != null) try { c.getContentResolver().delete(row, null, null); } catch (RuntimeException ignored) {}
            return local;
        }
    }
}
