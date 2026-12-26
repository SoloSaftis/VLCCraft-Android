// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;
import android.content.pm.PackageManager;
import android.app.AlertDialog;

import android.content.*;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.media.*;
import android.media.session.*;
import android.net.Uri;
import android.os.*;
import android.os.storage.*;
import android.view.*;
import android.widget.*;
import io.github.solosaftis.vlccraft.core.Player;
import io.github.solosaftis.vlccraft.core.OpticalDrive;
import io.github.solosaftis.vlccraft.core.VirtualDisc;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

public final class TV extends Activity implements SurfaceHolder.Callback {
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LiveTv liveTv = new LiveTv(this,worker,main);
    private FrameLayout root;
    private final VideoFit fit = new VideoFit();
    private final SeekPreview preview = new SeekPreview();
    private final Receiver receiver = new Receiver();
    private MusicSurface scenes;
    private int sourceWidth, sourceHeight, fitTitle = -1, fitVersion;
    private double drawnWidth, drawnHeight;
    private boolean fitReady, probing;
    private long nextProbe;
    private int probeFailures;
    private SurfaceView video, subs;
    private TextView overlay, instructions, badge;
    private LinearLayout controls;
    private Timeline timeline;
    private final EndPause endPause = new EndPause();
    private PlaybackExtras extras;
    private long formats, nextRouteCheck, restartMs = -1;
    private boolean restartPaused, visual;
    private MediaSession session;
    private AudioManager audio;
    private AudioFocusRequest focus;
    private Uri pending;
    private int source;
    private boolean advanced, selectFeature, dvdFeature;
    private Player player;
    private boolean active, opening, paused, visible;
    private boolean browsing;
    private int returnIndex;
    private final ArrayDeque<File> mountedFolders = new ArrayDeque<>();
    private boolean mountedBrowser;
    private String mountedPath;
    private DiscSession discPlay;
    private Runnable discBack;
    private Disc shownDisc;
    /** Stands in for the window's surfaces while a hidden queue opens its next song. */
    private Surface[] placeholder;
    private boolean discRecorded;
    private File rawFolder;
    private final DiscSession.Host discHost = new DiscSession.Host() {
        public void restart(DiscSession next) { startDisc(next); }
        public void show(String message) { TV.this.show(message); }
        public void choose(String title, String[] rows, java.util.function.IntConsumer action) { TV.this.choose(title,rows,action); }
    };
    private VirtualDisc virtualDisc;
    private Uri virtualUri;
    private boolean virtualScreen, mounting;
    private android.app.AlertDialog contents;
    private static final String PROBE_PACKAGE = "io.github.solosaftis.vlccraft.probe";
    private static final String VIDEO_PERMISSION = Build.VERSION.SDK_INT >= 33
        ? "android.permission.READ_MEDIA_VIDEO" : "android.permission.READ_EXTERNAL_STORAGE";
    private static final String MUSIC_PERMISSION = Build.VERSION.SDK_INT >= 33
        ? "android.permission.READ_MEDIA_AUDIO" : "android.permission.READ_EXTERNAL_STORAGE";
    private List<Library.Entry> queue = Collections.emptyList();
    private int index, repeat;
    private boolean statsVisible, complete, recorded;
    private float speed = 1;
    private long audioDelay, subtitleDelay;
    private String format = "", route = "";
    private int objectChannels; // Requested layout for this VLC session, independent of music settings.
    private int routeAttempts, rateAttempts;
    private boolean scaleDown;
    private static final String[] AUDIO_MODES = {"HDMI auto", "Multichannel PCM", "Stereo"};
    private AudioCapabilities capabilities;
    private volatile int probeId;

    private void routeChanged() {
        receiver.stop();
        routeAttempts = 0;
        capabilities = null;
        int id = ++probeId;
        if (!worker.isShutdown()) worker.execute(() -> {
            if (id != probeId) return;
            AudioCapabilities snapshot = AudioCapabilities.probe(audio);
            main.post(() -> { if (id == probeId && !isDestroyed()) capabilities = snapshot; });
        });
    }

    private final AudioDeviceCallback routes = new AudioDeviceCallback() {
        @Override public void onAudioDevicesAdded(AudioDeviceInfo[] added) { routeChanged(); }
        @Override public void onAudioDevicesRemoved(AudioDeviceInfo[] removed) { routeChanged(); }
    };
    private long statsAt, loopA = -1, loopB = -1, sleepAt;
    private TextView diagnostics, song;
    private AlertDialog options;
    private final Runnable sleep = () -> home("Sleep timer finished.");
    private volatile int generation;
    private boolean pictureFallback;
    private long hideAt, queuedMs = -1;
    private boolean closing, cancelBack;
    private long returnMs = -1;
    private boolean returningVideo;
    private String notice = "";

    // Library, network and tool pages live in Hub. See Hub.java and PlayerTools.java.
    private Hub hub;
    private final class HubHost implements Hub.Host, PlayerTools.Host {
        @Override public FrameLayout root() {
            generation++;
            browsing = true;
            mountedBrowser = virtualScreen = false;
            return root;
        }
        @Override public void play(List<Library.Entry> entries, int pos) { startQueue(entries,pos); }
        @Override public void home(String message) { TV.this.home(message); }
        @Override public boolean disc(File file) {
            if (!file.isDirectory()) return false;
            hub.hide(true);
            mountedFolders.push(file);
            mounted(file);
            return true;
        }
        @Override public void image(Uri uri, String name) {
            hub.hide(true);
            openDisc(Disc.image(TV.this,uri,name),"");
        }
        @Override public Player player() { return player; }
        @Override public List<Library.Entry> queue() { return queue; }
        @Override public int index() { return index; }
        @Override public void show(String message) { TV.this.show(message); }
        @Override public void changed(int at) {
            if (at < 0 || at >= queue.size()) return;
            index = at;
            if (current().music && song != null) song.setText("♫    " + title() + "\n" + (index+1) + "  /  " + queue.size());
        }
        @Override public void jump(int at) { move(at-index); }
        @Override public boolean editing(List<Library.Entry> edited, int at) {
            return player != null && !closing && queue == edited && index == at && current() != null;
        }
        @Override public void dialog(AlertDialog dialog) { options = dialog; }
        private void remember() {
            restartMs = Math.max(0,player.timeMs(false));
            restartPaused = paused;
        }
        @Override public void restart() { if (current() != null) { remember(); move(0); } }
        @Override public void leave(java.util.function.Consumer<Runnable> next) {
            if (closing || player == null) return;
            remember();
            long at = restartMs;
            boolean wasPaused = restartPaused;
            List<Library.Entry> held = queue;
            Library.Entry left = current();
            closing = true;
            stop();
            int id = generation;
            worker.execute(() -> main.post(() -> {
                closing = false;
                if (isDestroyed() || generation != id) return;
                next.accept(() -> {
                    // The page or a system picker can outlive this session.
                    if (player != null || active || queue != held || current() != left) {
                        if (!active) home("");
                        return;
                    }
                    restartMs = at;
                    restartPaused = wasPaused;
                    TV.this.play(current().uri,Player.FILE,false);
                });
            }));
        }
    }
    private final HubHost tools = new HubHost();

    private int dp(int size) { return Math.round(size * getResources().getDisplayMetrics().density); }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        Theme.apply(this);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY |
            View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION |
            View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION |
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        root = new FrameLayout(this);
        root.setBackgroundColor(Theme.p.base);
        setContentView(root);
        root.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob) -> {
            if (active && (r-l != or-ol || b-t != ob-ot)) applyFit();
        });
        extras = new PlaybackExtras(this,new PlaybackExtras.Host() {
            public Player player() { return player; }
            public void show(String message) { TV.this.show(message); }
            public boolean restart() {
                if (current() == null || player == null) return false;
                restartMs = Math.max(0,player.timeMs(false));
                restartPaused = paused;
                move(0);
                return true;
            }
            public void dialog(AlertDialog dialog) { options = dialog; }
            public ViewGroup root() { return root; }
            public SurfaceView video() { return video; }
            public boolean music() { return current() != null && current().music; }
            public boolean paused() { return paused; }
            public String title() { return TV.this.title(); }
            public void fit() { applyFit(); }
            public List<String> audioReasons() {
                List<String> rows = new ArrayList<>();
                DeviceFacts facts = extras.probe().known();
                if (facts == null) return rows;
                String[] labels = player.tracks(false);
                int[] codecs = player.audioEncodings();
                String processed = objectChannels != 0 ? "you chose " + ObjectAudio.label(objectChannels) + " under Object audio"
                    : speed != 1f ? "playback speed needs decoded sound"
                    : music() && audioMask() == 0 && audioSetting() == 0 ? "visuals, equalizer or effects need decoded sound" : null;
                for (int i = 0; i < Math.min(labels.length,codecs.length); i++)
                    if (labels[i].startsWith("✓")) rows.add(PlaybackExtras.audioReason(facts,codecs[i],formats,audioSetting(),processed));
                return rows;
            }
            public void refresh() { if (!active && !browsing && !isDestroyed() && visible) home(""); }
        });
        audio = getSystemService(AudioManager.class);
        audio.registerAudioDeviceCallback(routes,main);
        extras.start();
        focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
            .setOnAudioFocusChangeListener(change -> { if (change < 0) pause(true); }, main).build();
        session = new MediaSession(this, "VLCCraft");
        session.setCallback(new MediaSession.Callback() {
            public void onPlay() {
                if (player != null && (discPlay != null ? discPlay.navigating(player) : source == Player.DVD && player.inDvdMenu()))
                    dvdNavigate(0);
                else pause(false);
            }
            public void onPause() { pause(true); }
            public void onStop() { home(""); }
            public void onSkipToNext() { if (!discChapter(1)) move(1); }
            public void onSkipToPrevious() { if (!discChapter(-1)) move(-1); }
            public void onSeekTo(long ms) { if (player != null) jumpTo(ms); }
            public void onFastForward() { seek(10); }
            public void onRewind() { seek(-10); }
        });
        setMediaController(new android.media.session.MediaController(this, session.getSessionToken()));
        try { android.system.Os.setenv("HOME", getFilesDir().getAbsolutePath(), true); }
        catch (android.system.ErrnoException ignored) {}
        hub = new Hub(this,tools);
        EngineOptions.upgrade(this);
        MessagesPage.apply(this);
        Uri input = getIntent().getData();
        repeat = app().repeat();
        if (Intent.ACTION_VIEW.equals(getIntent().getAction()) && input != null &&
                (PROBE_PACKAGE + ".disc").equals(input.getAuthority())) play(input);
        else {
            home("");
            if (Onboarding.needed(this)) Onboarding.show(this,() -> { if (!active && !isDestroyed()) home(""); });
            if (state == null) Incoming.open(hub,getIntent());
        }
    }

    private TextView text(String title, int size, int color) {
        TextView v = new TextView(this);
        v.setText(title);
        v.setTextSize(size);
        v.setTextColor(color == 0xffffad54 ? Theme.p.accent : Theme.p.text);
        v.setGravity(Gravity.CENTER_VERTICAL);
        return v;
    }

    private void item(LinearLayout list, String name, Runnable action) {
        TextView v = text(name, 18, 0xffe5e5e5);
        v.setFocusable(true);
        v.setClickable(true);
        v.setSingleLine();
        v.setEllipsize(android.text.TextUtils.TruncateAt.END);
        v.setPadding(dp(18), 0, dp(18), 0);
        v.setOnClickListener(view -> {
            action.run();
        });
        v.setOnFocusChangeListener((view, focused) -> {
            GradientDrawable shape = new GradientDrawable();
            shape.setColor(focused ? Theme.p.selected : Theme.p.field);
            shape.setCornerRadius(dp(8));
            if (focused) shape.setStroke(dp(2), Theme.p.accent);
            v.setBackground(shape);
        });
        v.getOnFocusChangeListener().onFocusChange(v, false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(52));
        lp.bottomMargin = dp(10);
        list.addView(v, lp);
    }

    private void home(String message) {
        if (closing) return;
        // Background music ended. Nothing else keeps the service or a disc.
        if (extras.hidden()) { extras.reveal(); leaveApp(); return; }
        if (player != null && visible) {
            closing = true;
            overlay.setText("Stopping…");
            controls.setVisibility(View.VISIBLE);
            stop();
            // Keep the video surface alive until the renderer has stopped.
            worker.execute(() -> main.post(() -> {
                closing = false;
                if (!isDestroyed()) home(message);
            }));
            return;
        }
        stop();
        pending = null;
        queue = Collections.emptyList();
        restartMs = -1;
        restartPaused = false;
        statsVisible = false;
        repeat = app().repeat();
        sleepAt = 0;
        main.removeCallbacks(sleep);
        mounting = false;
        Disc played = discPlay == null || !visible ? null : discPlay.disc;
        discPlay = null;
        discBack = null;
        if (played != null && (!played.usb || virtualDisc != null)) { openDisc(played,message); return; }
        virtualScreen = false;
        mountedBrowser = false;
        mountedFolders.clear();
        browsing = false;
        if (hub.back()) {
            if (!message.isEmpty()) hub.toast(message);
            return;
        }
        hub.hide(false);
        root.removeAllViews();
        root.setBackgroundColor(Theme.p.base);
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        java.util.function.BiConsumer<String,Runnable> add = (label,action) -> {
            labels.add(label);
            actions.add(action);
        };
        add.accept("Open file…", () -> {
            Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*").putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"audio/*","video/*","application/x-iso9660-image","application/x-cd-image"});
            ComponentName target = pick.resolveActivity(getPackageManager());
            if (target != null && !"com.android.tv.frameworkpackagestubs".equals(target.getPackageName())) {
                try { startActivityForResult(pick, 10); return; }
                catch (ActivityNotFoundException | SecurityException ignored) {}
            }
            options = Panel.show(this,"Open file",new String[]{"Videos on device and USB","Music on device and USB","Mounted folders and discs"},
                i -> { if (i == 2) openMounts(); else openLibrary(i == 1); });
        });
        add.accept("Browse device videos", () -> openLibrary(false));
        add.accept("Browse mounted discs", this::openMounts);
        add.accept("Browse music", () -> openLibrary(true));
        add.accept("Library", () -> hub.start(new Catalog(hub).home()));
        add.accept("Network and folders", () -> hub.start(new Browser(hub).root()));
        add.accept("Playlists", () -> hub.start(new Playlists(hub).list()));
        add.accept("Podcasts", () -> hub.start(new Podcasts(hub).list()));
        add.accept("Cast  ·  " + Cast.label(), () -> options = Cast.show(hub, () -> home("")));
        int discIndex = labels.size();
        add.accept(DiscMenu.label(virtualDisc), virtualDisc == null ? this::requestMount : this::discScreen);
        for (boolean music : new boolean[]{false,true}) {
            File dir = getExternalFilesDir(music ? Environment.DIRECTORY_MUSIC : Environment.DIRECTORY_MOVIES);
            File[] files = dir == null ? null : dir.listFiles(File::isFile);
            if (files == null) continue;
            Arrays.sort(files);
            List<Library.Entry> entries = new ArrayList<>();
            for (File f : files) {
                int pos = entries.size();
                entries.add(new Library.Entry(Uri.fromFile(f), f.getName(), music));
                add.accept( f.getName(), () -> startQueue(entries, pos));
            }
        }
        String[] decoders = {"Automatic", "Software for SDR"};
        add.accept("Recently played", () -> options = Recent.show(this,this::startQueue));
        add.accept("Open network stream", () -> Network.show(hub));
        int firstSetting = labels.size();
        add.accept("All settings", () -> settings(null));
        add.accept("Picture and upscaling  ·  " + PictureMenu.summary(PictureEngine.load(this)), extras::pictureMenu);
        add.accept("Video decoder  ·  " + decoders[software() ? 1 : 0], () ->
            setting("Video decoder",decoders,software() ? 1 : 0,
                i -> positions().edit().putBoolean("software",i == 1).apply()));
        String[] hdrModes = {"Automatic", "Direct HDR", "OpenGL compatibility", "Direct HDR at 1080p"};
        int hdr = (PlaybackPolicy.hdrSetting(positions().getInt("hdr",PlaybackPolicy.AUTO))+1)%4;
        int output = audioSetting();
        add.accept("HDR video  ·  " + hdrModes[hdr], () ->
            setting("Direct HDR bypasses picture effects on HDR video",hdrModes,hdr,i ->
                positions().edit().putInt("hdr",(i+3)%4).apply()));
        int objects = ObjectAudio.channels(positions());
        add.accept("Audio output  ·  " + AUDIO_MODES[output] +
                (objects == 0 ? "" : "  ·  Video uses object PCM"), () ->
            setting(objects == 0 ? "Audio output" : "Choosing output resets object audio to Auto",AUDIO_MODES,output,i -> {
                SharedPreferences.Editor edit = positions().edit().putInt("audio",i);
                if (objects != 0) ObjectAudio.reset(edit);
                edit.apply();
            }));
        if (ObjectAudio.AVAILABLE)
            add.accept("Object audio  ·  " + ObjectAudio.label(ObjectAudio.channels(positions())),
                () -> options = ObjectAudio.show(this,positions(),this::home));
        add.accept("Dolby transport  ·  " + (positions().getBoolean("nativeDolby",true) ? "Android codec" : "IEC 61937"),
            () -> setting("Dolby transport for next file",new String[]{"Android codec","IEC 61937"},
                positions().getBoolean("nativeDolby",true) ? 0 : 1,
                i -> positions().edit().putBoolean("nativeDolby",i == 0).apply()));
        add.accept("Match video refresh rate  ·  " + (positions().getBoolean("match",true) ? "On" : "Off"), () -> {
            positions().edit().putBoolean("match",!positions().getBoolean("match",true)).apply();
            home("");
        });
        add.accept("Audio and subtitle languages", () -> options = TrackPreferences.show(this));
        if (ObjectAudio.channels(positions()) != 0)
            add.accept("Prefer best audio  ·  Paused for object audio",
                () -> home("Choose Object audio · Auto to restore automatic track selection."));
        else add.accept("Prefer best audio in the same language  ·  " + (positions().getBoolean("bestAudio",false) ? "On" : "Off"), () -> {
            positions().edit().putBoolean("bestAudio",!positions().getBoolean("bestAudio",false)).apply();
            home("Audio preference applies to the next video.");
        });
        add.accept("HDMI auto formats", () -> options = HdmiRoute.settings(this,positions(),0));
        add.accept(DiscKeys.label(positions()), () -> options = DiscKeys.show(this,positions(),null));
        add.accept("Device capabilities",this::deviceCapabilities);
        add.accept("Restore automatic playback", () ->
            options = Panel.show(this,"Reset picture and sound routing?",new String[]{
                "Cancel","Use automatic playback and reset HDMI format choices"
            }, i -> {
                if (i != 1) return;
                SharedPreferences.Editor edit = positions().edit();
                for (String key : new String[]{"software","hdr","audio","nativeDolby","match","bestAudio"})
                    edit.remove(key);
                for (int code : HdmiRoute.CODES) edit.remove("hdmi.codec." + code);
                ObjectAudio.reset(edit);
                edit.apply();
                home("Automatic playback restored. Library, languages, effects and receiver retained.");
            }));
        add.accept("Stereo speaker test", () -> options = StereoTest.show(this));
        add.accept(receiver.label(this), () -> receiver.settings(this, () -> home("")));
        Intent sound = new Intent(android.provider.Settings.ACTION_SOUND_SETTINGS);
        if (sound.resolveActivity(getPackageManager()) != null) {
            add.accept("Android sound settings   ·   System-wide", () -> {
                try { startActivity(sound); }
                catch (ActivityNotFoundException | SecurityException unavailable) { home("Sound settings unavailable on this device."); }
            });
        }
        Home.show(this,root,message,labels,actions,discIndex,firstSetting,returnIndex,i -> returnIndex = i);
    }

    @Override public void onRequestPermissionsResult(int request, String[] names, int[] results) {
        if (request == DiscKeys.PICK) {
            DiscKeys.permission(this,results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED);
            return;
        }
        if (request == 14) { mounted(null); return; }
        if (request == Hub.WRITE_METADATA) {
            Runnable done = hub.metadataResult;
            hub.metadataResult = null;
            if (done != null) done.run();
            return;
        }
        if (request == Hub.ACCESS) { MediaIndex.invalidate(); hub.reload(); return; }
        if (request != 11 && request != 13) return;
        if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) browse(request == 13);
        else home("Media access denied. You can still open individual files.");
    }

    private DiscDrive discDrive;

    private void requestMount() {
        int id = ++generation;
        mounting = true;
        if (discDrive != null) discDrive.cancel();
        discDrive = new DiscDrive(this, worker, positions(), new DiscDrive.Listener() {
            private boolean stale() { return generation != id || isDestroyed(); }
            @Override public void progress(String message) {
                if (stale()) return;
                root.removeAllViews();
                root.addView(text("    " + message, 18, Color.WHITE));
            }
            @Override public void opened(VirtualDisc disc, OpticalDrive.Info info) {
                if (stale()) { worker.execute(disc::close); return; }
                mounting = false;
                virtualUri = Uri.parse("craftdisc://drive/" + UUID.randomUUID());
                virtualDisc = disc;
                discScreen();
            }
            @Override public void failed(String reason) { if (!stale()) home(reason); }
        });
        discDrive.open();
    }

    private void mountDvd(Uri uri) {
        mounting = true;
        int id = ++generation;
        root.removeAllViews();
        root.addView(text("    Opening disc filesystem…", 18, Color.WHITE));
        worker.execute(() -> {
            try {
                VirtualDisc disc = new VirtualDisc(getContentResolver(), uri);
                main.post(() -> {
                    if (generation != id || isDestroyed()) { worker.execute(disc::close); return; }
                    mounting = false;
                    virtualUri = uri;
                    virtualDisc = disc;
                    discScreen();
                });
            } catch (IOException | RemoteException | RuntimeException | LinkageError e) {
                main.post(() -> { if (generation == id) home("Cannot mount disc. Check the UDF disc and USB connection."); });
            }
        });
    }

    /** Forgets the mounted disc. The caller stops playback, then passes the result to closeDisc(). */
    private VirtualDisc takeDisc() {
        if (contents != null) { contents.dismiss(); contents = null; }
        if (shownDisc != null) shownDisc.cancel();
        shownDisc = null;
        VirtualDisc old = virtualDisc;
        virtualDisc = null;
        virtualUri = null;
        return old;
    }

    /**
     * Closes the drive after every player that can read it. One that is still opening reaches the
     * main thread first, which queues its release, so the drive takes the same way round.
     */
    private void closeDisc(VirtualDisc old, Runnable then) {
        worker.execute(() -> main.post(() -> worker.execute(() -> {
            if (old != null) old.close();
            if (then != null) main.post(then);
        })));
    }

    private void leaveApp() {
        if (discDrive != null) discDrive.cancel();
        VirtualDisc old = takeDisc();
        home("");
        if (old != null) closeDisc(old,null);
    }

    private void discScreen() {
        if (virtualDisc == null) { home(""); return; }
        if (virtualDisc.video || virtualDisc.movie) openDisc(Disc.usb(virtualUri,virtualDisc),"");
        else plainDisc("");
    }

    /** Audio CD, Video CD, DVD-Audio and data discs have no titles or menus to list. */
    private void plainDisc(String message) {
        VirtualDisc disc = virtualDisc;
        discBack = null;
        browsing = virtualScreen = true;
        mountedBrowser = false;
        root.removeAllViews();
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(54),dp(40),dp(54),dp(36));
        root.addView(list);
        list.addView(text(disc.label, 26, Color.WHITE));
        OpticalDrive.Info info = disc.drive == null ? null : disc.drive.info();
        TextView status = text(!message.isEmpty() ? message : info == null ? "Read-only" :
                String.format(java.util.Locale.ROOT, "%s  ·  %.1f GB", info.type(), info.size / 1e9), 16, 0xffffad54);
        status.setPadding(0,dp(14),0,dp(18));
        list.addView(status);
        if (disc.tracks.length > 0) {
            item(list, "Play " + disc.label, () -> playCd(0));
            item(list, "Tracks  ·  " + disc.tracks.length, () -> {
                String[] labels = new String[disc.tracks.length];
                for (int i = 0; i < labels.length; i++)
                    labels[i] = "Track " + disc.tracks[i][0] + "   ·   " + clock(disc.tracks[i][1] * 1000L);
                options = Panel.show(this,disc.label,labels,this::playCd);
            });
        } else {
            if (disc.audio && disc.drive != null) item(list, "Play DVD-Audio", () -> play(virtualUri, Player.FILE, false));
            item(list, "Disc contents", () -> showDirectory("/", 0));
        }
        if (disc.drive != null) item(list, "Eject disc", () -> ejectDisc(disc));
        item(list, "Unmount disc", () -> unmountDisc(() -> home("Disc unmounted.")));
        list.getChildAt(2).requestFocus();
    }

    private void unmountDisc(Runnable then) {
        int id = ++generation;
        root.removeAllViews();
        root.addView(text("    Unmounting disc…", 18, Color.WHITE));
        closeDisc(takeDisc(),() -> {
            if (generation == id && !isDestroyed()) then.run();
        });
    }

    private void ejectDisc(VirtualDisc disc) {
        int id = ++generation;
        root.removeAllViews();
        root.addView(text("    Ejecting…", 18, Color.WHITE));
        worker.execute(() -> {
            String error = null;
            try { disc.eject(); }
            catch (IOException | RuntimeException e) { error = e.getMessage(); }
            String reason = error;
            main.post(() -> {
                if (generation != id || isDestroyed()) return;
                if (reason != null) {
                    String message = "The drive did not eject the disc. " + reason;
                    if (disc.video || disc.movie) openDisc(Disc.usb(virtualUri,disc),message);
                    else plainDisc(message);
                }
                else unmountDisc(() -> home("Disc ejected. Insert another one and choose " + DiscMenu.OPEN + "."));
            });
        });
    }

    /** One page for folders, images and USB drives. Back returns to the list it came from. */
    private void openDisc(Disc disc, String message) {
        pending = null;
        queue = Collections.emptyList();
        browsing = true;
        mountedBrowser = false;
        virtualScreen = false;
        shownDisc = disc;
        int id = ++generation;
        Map<String,Runnable> extra = new LinkedHashMap<>();
        if (disc.usb) {
            VirtualDisc held = virtualDisc;
            OpticalDrive.Info drive = held.drive == null ? null : held.drive.info();
            if (message.isEmpty() && drive != null && drive.regionMismatch())
                message = "This disc is for another region than the drive";
            extra.put("Disc contents", () -> showDirectory("/", 0));
            if (held.drive != null) extra.put("Eject disc", () -> { disc.cancel(); ejectDisc(held); });
            extra.put("Unmount disc", () -> { disc.cancel(); unmountDisc(() -> home("Disc unmounted.")); });
            if (held.movie) extra.put(DiscKeys.label(positions()), () -> options = DiscKeys.show(this,positions(),null));
        } else if (disc.folder != null) extra.put("Browse files on the disc", () -> {
            disc.cancel();
            discBack = null;
            rawFolder = new File(disc.folder);
            mounted(rawFolder);
        });
        discBack = () -> {
            disc.cancel();
            discBack = null;
            rawFolder = null;
            if (hub.returning()) { home(""); return; }
            if (disc.usb) { mounted(null); return; }
            File shown = mountedFolders.peek();
            if (shown != null && disc.folder != null && shown.equals(new File(disc.folder))) mountedFolders.pop();
            if (shown == null) home("");
            else mounted(mountedFolders.peek());
        };
        DiscPage.show(this,root,disc,message,discHost,extra,discBack,() -> id == generation && !isDestroyed(),d -> options = d);
    }

    private void startDisc(DiscSession next) {
        Disc disc = next.disc;
        if (disc.usb && virtualDisc == null) return;
        if (player != null) {
            if (closing) return;
            replacePlayer(() -> {
                if (visible) startDisc(next);
                else { discPlay = null; home(""); }
            });
            return;
        }
        disc.cancel();
        discBack = null;
        discPlay = null;
        queue = Collections.emptyList();
        play(disc.uri, disc.info.bluray ? Player.BLURAY : Player.DVD, false);
        if (disc.folder == null) mountedPath = null;
        discPlay = next;
        fit.discMenu(true);
    }

    private boolean discChapter(int delta) {
        return discPlay != null && player != null && !closing && discPlay.step(player,delta);
    }

    private void playCd(int first) {
        if (virtualDisc == null) return;
        List<Library.Entry> tracks = new ArrayList<>();
        for (int[] track : virtualDisc.tracks)
            tracks.add(new Library.Entry(Uri.parse(OpticalDrive.cdTrack(track[0])),"Track " + track[0],track[2] == 0));
        startQueue(tracks,first);
    }

    private void showDirectory(String path, int depth) {
        VirtualDisc disc = virtualDisc;
        int id = generation;
        worker.execute(() -> {
            try {
                List<String> names = disc.list(path);
                main.post(() -> {
                    if (generation != id || virtualDisc != disc || !visible) return;
                    ListView rows = new ListView(this);
                    ArrayList<String> labels = new ArrayList<>(names);
                    if (labels.isEmpty()) labels.add("Empty folder");
                    rows.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, labels));
                    android.app.AlertDialog dialog = new android.app.AlertDialog.Builder(this)
                        .setTitle(path).setPositiveButton("Close", null).setView(rows).create();
                    rows.setOnItemClickListener((parent,view,index,row) -> {
                        if (index >= names.size()) return;
                        String name = names.get(index);
                        if (name.startsWith("/") && depth < 16) {
                            dialog.dismiss();
                            showDirectory(path + name.substring(1) + "/", depth + 1);
                        }
                    });
                    dialog.setOnCancelListener(ignored -> {
                        if (depth > 0 && virtualDisc == disc && visible)
                            showDirectory(path.substring(0, path.lastIndexOf('/', path.length() - 2) + 1), depth - 1);
                    });
                    contents = dialog;
                    dialog.show();
                    rows.requestFocus();
                });
            } catch (IOException e) {
                main.post(() -> { if (id == generation) home("Cannot read disc directory. Check the drive."); });
            }
        });
    }

    private void openMounts() {
        if (Build.VERSION.SDK_INT < 30 && checkSelfPermission(VIDEO_PERMISSION) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{VIDEO_PERMISSION},14);
        else mounted(null);
    }

    private void browserBack() {
        if (discBack != null) discBack.run();
        else if (virtualScreen) { virtualScreen = false; mounted(null); }
        else if (mountedBrowser && !mountedFolders.isEmpty()) {
            File left = mountedFolders.pop();
            if (left.equals(rawFolder)) { rawFolder = null; mountedFolders.push(left); }
            if (mountedFolders.isEmpty() && hub.returning()) home("");
            else mounted(mountedFolders.peek());
        } else home("");
    }

    private void mountedContent(View content, int id) {
        if (!TouchControls.enabled(this)) { root.addView(content); return; }
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        LinearLayout header = new LinearLayout(this);
        Library.addBack(header, () -> { if (id == generation) browserBack(); });
        page.addView(header, -1, dp(48));
        page.addView(content, new LinearLayout.LayoutParams(-1, 0, 1));
        root.addView(page);
    }

    private void mounted(File folder) {
        mountedBrowser = browsing = true;
        VirtualDisc connected = virtualDisc;
        int id = ++generation;
        root.removeAllViews();
        mountedContent(text("    Reading mounted media…", 18, Color.WHITE), id);
        worker.execute(() -> {
            ArrayList<String> labels = new ArrayList<>();
            ArrayList<Runnable> actions = new ArrayList<>();
            try {
                if (folder == null) {
                    Set<File> roots = new LinkedHashSet<>();
                    MountedDisc.addOpticalMounts(roots);
                    if (Build.VERSION.SDK_INT >= 30) {
                        for (StorageVolume v : getSystemService(StorageManager.class).getStorageVolumes()) {
                            if (v.isRemovable() && v.getDirectory() != null &&
                                    (Environment.MEDIA_MOUNTED.equals(v.getState()) ||
                                     Environment.MEDIA_MOUNTED_READ_ONLY.equals(v.getState())))
                                roots.add(v.getDirectory());
                        }
                    } else {
                        StorageManager storage = getSystemService(StorageManager.class);
                        String suffix = "/Android/data/" + getPackageName() + "/files";
                        for (File appDir : getExternalFilesDirs(null)) {
                            if (appDir == null || !appDir.getPath().endsWith(suffix)) continue;
                            StorageVolume volume = storage.getStorageVolume(appDir);
                            if (volume == null || !volume.isRemovable()) continue;
                            String path = appDir.getPath();
                            File mount = new File(path.substring(0,path.length()-suffix.length()));
                            if (mount.isDirectory() && mount.canRead()) roots.add(mount);
                        }
                    }
                    // Disc folders copied to the app's Movies directory use the same player.
                    File movies = getExternalFilesDir(Environment.DIRECTORY_MOVIES);
                    File[] local = movies == null ? null : movies.listFiles(File::isDirectory);
                    if (local != null) for (File f : local)
                        if (new File(f,"VIDEO_TS/VIDEO_TS.IFO").isFile() ||
                            new File(f,"BDMV/index.bdmv").isFile()) roots.add(f);
                    if (connected != null) {
                        labels.add(DiscMenu.label(connected));
                        actions.add(this::discScreen);
                    }
                    for (File f : roots) {
                        labels.add(f.getName() + "    " + f.getAbsolutePath());
                        actions.add(() -> { mountedFolders.push(f); mounted(f); });
                    }
                    if (connected == null) {
                        labels.add(DiscMenu.OPEN);
                        actions.add(this::requestMount);
                    }
                } else {
                    List<MountedDisc> files = MountedDisc.scan(folder);
                    if (!folder.equals(rawFolder) && !files.isEmpty() &&
                            (files.get(0).kind == MountedDisc.Kind.DVD || files.get(0).kind == MountedDisc.Kind.BLURAY)) {
                        main.post(() -> { if (id == generation) openDisc(Disc.folder(folder),""); });
                        return;
                    }
                    for (MountedDisc entry : files) {
                        File f = entry.path;
                        switch (entry.kind) {
                            case DIRECTORY:
                                labels.add(f.getName() + "  /");
                                actions.add(() -> { mountedFolders.push(f); mounted(f); });
                                break;
                            case VIDEO:
                                labels.add(f.getName());
                                actions.add(() -> play(Uri.fromFile(f)));
                                break;
                            case DVD:
                                labels.add("Play DVD Movie");
                                actions.add(() -> playMounted(f, Player.DVD, true));
                                labels.add("DVD Menu");
                                actions.add(() -> playMounted(f, Player.DVD, false));
                                break;
                            case BLURAY:
                                labels.add("Play Blu-ray Movie");
                                actions.add(() -> playMounted(f, Player.BLURAY, false));
                                break;
                        }
                    }
                }
            } catch (IOException | SecurityException e) {
                main.post(() -> { if (id == generation) home("Cannot read this volume. Check access or reinsert the disc."); });
                return;
            }
            main.post(() -> {
                if (id != generation) return;
                if (labels.isEmpty()) {
                    home(folder == null ? "No mounted discs found. Insert a disc and try again." :
                        "No readable videos found. Check media access or try Browse device videos.");
                    return;
                }
                root.removeAllViews();
                LinearLayout page = new LinearLayout(this);
                page.setOrientation(LinearLayout.VERTICAL);
                page.setPadding(dp(42),dp(22),dp(42),dp(12));
                TextView heading = text(folder == null ? "Mounted folders and discs" : folder.getName(),25,Color.WHITE);
                heading.setTypeface(Typeface.DEFAULT_BOLD);
                heading.setSingleLine();
                heading.setEllipsize(android.text.TextUtils.TruncateAt.END);
                page.addView(heading,-1,dp(46));
                if (folder == null && labels.size() == 1 && connected == null) {
                    TextView note = text("No USB storage or disc folder is mounted. A disc drive opens with the row below.",16,Color.WHITE);
                    note.setPadding(0,0,0,dp(12));
                    page.addView(note,-1,-2);
                }
                ListView list = new ListView(this);
                list.setSelector(Theme.focus(dp(2)));
                list.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, labels));
                list.setOnItemClickListener((parent,view,index,row) -> actions.get(index).run());
                page.addView(list,new LinearLayout.LayoutParams(-1,0,1));
                mountedContent(page,id);
                list.requestFocus();
            });
        });
    }

    private void playMounted(File folder, int kind, boolean feature) {
        play(Uri.fromFile(folder), kind, feature);
    }

    private void openLibrary(boolean music) {
        String permission = music ? MUSIC_PERMISSION : VIDEO_PERMISSION;
        if (checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{permission},music ? 13 : 11);
        else browse(music);
    }

    private void browse(boolean music) {
        browsing = true;
        int id = ++generation;
        Library.show(this, root, music, worker, () -> id == generation && !isDestroyed(),
            this::startQueue, this::home);
    }

    private Library.Entry current() { return queue.isEmpty() ? null : queue.get(index); }

    private void startQueue(List<Library.Entry> entries, int pos) {
        Disc disc = Disc.local(this,entries.get(pos).uri);
        if (disc != null) {
            if (hub.showing()) hub.hide(true);
            openDisc(disc,"");
            return;
        }
        queue = new ArrayList<>(entries);
        index = pos;
        if (app().shuffle() && queue.size() > 1) {
            Library.Entry first = queue.remove(index);
            Collections.shuffle(queue);
            queue.add(index = 0,first);
        }
        play(current().uri, Player.FILE, false);
    }

    private boolean replay(int mode, long at) {
        if (discPlay != null) {
            DiscSession next = discPlay.repeat(mode,at);
            if (next == null) return false;
            startDisc(next);
            return true;
        }
        Uri uri = pending;
        int kind = source;
        String path = mountedPath;
        boolean feature = dvdFeature;
        replacePlayer(() -> {
            if (!visible) { home(""); return; }
            play(uri,kind,feature);
            mountedPath = path;
            restartMs = at;
        });
        return true;
    }

    private void move(int delta) {
        if (closing || player == null || current() == null) return;
        int target = index + delta;
        if (repeat == 1) target = Math.floorMod(target,queue.size());
        if (target < 0 || target >= queue.size()) { show("End of queue"); return; }
        int next = target;
        replacePlayer(() -> {
            if (!visible && !(extras.hidden() && queue.get(next).music)) { home(""); return; }
            index = next;
            play(current().uri, Player.FILE, false);
            if (extras.hidden()) { extras.retitle(title()); openIfReady(); }
        });
    }

    /** Release VLC on the worker before replacing its surfaces. */
    private void replacePlayer(Runnable open) {
        closing = true;
        stop();
        int id = generation;
        worker.execute(() -> main.post(() -> {
            closing = false;
            if (!isDestroyed() && generation == id) open.run();
        }));
    }

    @Override protected void onActivityResult(int code, int result, Intent data) {
        if (code == 30) { hub.result(result,data); return; }
        if (code == DiscKeys.PICK) {
            if (result == RESULT_OK && data != null && data.getData() != null) DiscKeys.picked(this,data.getData());
            return;
        }
        if (code == 12 && result == RESULT_OK && data != null) {
            Uri uri = data.getData();
            if (uri != null && "content".equals(uri.getScheme()) &&
                    (PROBE_PACKAGE + ".disc").equals(uri.getAuthority()) &&
                    uri.getPathSegments().size() == 2 && "dvd".equals(uri.getPathSegments().get(0)))
                mountDvd(uri);
            else home("Invalid DVD selection.");
        }
        if (code == Backup.REQUEST && settings != null) settings.backupResult(result == RESULT_OK ? data : null);
        if (code == 10 && result == RESULT_OK && data != null && data.getData() != null)
            play(data.getData());
    }

    private SurfaceView surface(boolean above) {
        SurfaceView s = new SurfaceView(this);
        if (above) { s.setZOrderMediaOverlay(true); s.getHolder().setFormat(PixelFormat.TRANSLUCENT); }
        s.getHolder().addCallback(this);
        root.addView(s, new FrameLayout.LayoutParams(-1,-1,Gravity.CENTER));
        return s;
    }

    private boolean openLicensedPlayer(Uri uri) {
        if (!"io.github.solosaftis.vlccraft.probe.disc".equals(uri.getAuthority())
                || uri.getPathSegments().size() != 2)
            return false;
        try {
            String type = uri.getPathSegments().get(0);
            boolean dvd = "dvd".equals(type);
            if (!dvd && !"bd".equals(type)) return false;
            if (!(dvd ? DvdActivity.available() : DiscActivity.available())) return false;
            // Only route a readable one-shot probe grant. Do not forward caller extras.
            if (checkUriPermission(uri, android.os.Process.myPid(), android.os.Process.myUid(),
                    Intent.FLAG_GRANT_READ_URI_PERMISSION) != PackageManager.PERMISSION_GRANTED)
                throw new SecurityException();
            Intent playback = new Intent(this, dvd ? DvdActivity.class : DiscActivity.class)
                    .setAction(Intent.ACTION_VIEW).setDataAndType(uri, dvd ? "video/dvd" : "video/bluray");
            if (dvd) playback.putExtra("dvdFeature", getIntent().getBooleanExtra("dvdFeature", false));
            startActivity(playback);
            // Keep this activity alive while the original grant is in use.
            home("");
        } catch (RuntimeException | LinkageError e) {
            home("Could not start disc playback. Check the SDK build and disc access.");
        }
        return true;
    }

    private void play(Uri uri) {
        if (openLicensedPlayer(uri)) return;
        if ((PROBE_PACKAGE + ".disc").equals(uri.getAuthority())) {
            play(uri, Player.FILE, false);
            return;
        }
        int id = ++generation;
        worker.execute(() -> {
            String mime = null;
            try { mime = getContentResolver().getType(uri); } catch (RuntimeException ignored) {}
            boolean music = mime != null && mime.startsWith("audio/");
            String title = MediaTitle.resolve(getApplicationContext(),uri,music ? "Music" : "Video");
            boolean image = Disc.imageType(mime) || Disc.imageName(title);
            main.post(() -> {
                if (id != generation || isDestroyed() || isFinishing()) return;
                if (image) openDisc(Disc.image(this,uri,title),"");
                else startQueue(Collections.singletonList(new Library.Entry(uri,title,music)),0);
            });
        });
    }

    private void play(Uri uri, int mountedKind, boolean feature) {
        stop();
        discPlay = null; // Saved by stop(). startDisc() sets the next one.
        discRecorded = false;
        hub.hide(true);
        root.removeAllViews();
        root.setBackgroundColor(Color.BLACK);
        browsing = false;
        virtualScreen = false;
        pending = uri;
        pictureFallback = false;
        advanced = complete = recorded = false;
        loopA = loopB = -1;
        speed = mountedKind == Player.FILE ? app().speed() : 1;
        statsVisible |= app().startStats();
        audioDelay = subtitleDelay = 0;
        format = "";
        statsAt = 0;
        // VLC opens a plain folder path as a list of files, except for DVDs.
        mountedPath = mountedKind == Player.FILE ? null : mountedKind == Player.BLURAY ? "bluray://" + uri.getEncodedPath() : uri.getPath();
        source = mountedKind;
        if ("io.github.solosaftis.vlccraft.probe.disc".equals(uri.getAuthority()))
            source = uri.getPath().startsWith("/dvd/") ? Player.DVD : Player.BLURAY;
        else if (uri.equals(virtualUri) && virtualDisc.drive != null)
            source = virtualDisc.movie ? Player.BLURAY : Player.DVD;
        active = true;
        paused = false;
        dvdFeature = selectFeature = source == Player.DVD && (mountedPath != null || uri.equals(virtualUri) ? feature : getIntent().getBooleanExtra("dvdFeature", false));
        fitTitle = -1;
        fit.open(getSharedPreferences("pictureSize",MODE_PRIVATE),uri.toString());
        fitReady = false;
        resetProbes();
        fit.density = Math.max(1,PictureEngine.panel(this)[0] / (double)Math.max(1,root.getWidth()));
        sourceWidth = sourceHeight = 0;
        video = surface(false);
        subs = surface(true);
        TouchControls.attach(this,subs,() -> { if (controls.isShown()) hideAt = 0; else show(""); },() -> seek(-10),() -> seek(10),
            () -> pause(!paused),() -> { if (player != null) options(); });
        song = text("",24,0xffffad54);
        song.setGravity(Gravity.CENTER);
        song.setPadding(dp(42),0,dp(42),0);
        song.setMaxLines(3);
        song.setEllipsize(android.text.TextUtils.TruncateAt.END);
        visual = current() != null && current().music && Visualizations.enabled(this);
        if (visual) {
            int h = Visualizations.height(this);
            scenes = new MusicSurface(this,Visualizations.id(this),h);
            root.addView(scenes,new FrameLayout.LayoutParams(-1,-1,Gravity.CENTER));
        }
        if (current() != null && current().music && !visual) {
            song.setText("♫    " + current().title + "\n" + (index+1) + "  /  " + queue.size());
            root.addView(song,new FrameLayout.LayoutParams(-1,-2,Gravity.CENTER));
        }
        diagnostics = text("",14,0xfff5f5f5);
        diagnostics.setTypeface(Typeface.MONOSPACE);
        diagnostics.setBackgroundColor(0xed151515);
        diagnostics.setPadding(dp(20),dp(14),dp(20),dp(14));
        diagnostics.setLineSpacing(dp(3),1);
        diagnostics.setVisibility(View.GONE);
        FrameLayout.LayoutParams panel = new FrameLayout.LayoutParams(-2,-2,Gravity.TOP|Gravity.START);
        panel.setMargins(dp(30),dp(24),dp(30),dp(20));
        root.addView(diagnostics,panel);
        controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.VERTICAL);
        int inset = dp(TouchControls.enabled(this) ? 14 : 38);
        controls.setPadding(inset,dp(30),inset,dp(20));
        controls.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x00101217,0xd6101217,0xfa0c0d10}));
        overlay = text("Opening…",19,Color.WHITE);
        overlay.setTypeface(Typeface.DEFAULT_BOLD);
        overlay.setSingleLine();
        overlay.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout heading = new LinearLayout(this);
        heading.setGravity(Gravity.CENTER_VERTICAL);
        heading.addView(overlay,new LinearLayout.LayoutParams(0,-1,1));
        badge = text("",13,0xffffb56b);
        badge.setTypeface(Typeface.DEFAULT_BOLD);
        badge.setSingleLine();
        badge.setPadding(dp(8),dp(2),dp(8),dp(2));
        badge.setBackgroundColor(0xee241e1b);
        badge.setVisibility(View.GONE);
        heading.addView(badge,-2,-2);
        controls.addView(heading,-1,dp(30));
        timeline = new Timeline(this,pending,current() != null && current().music);
        timeline.setMax(10000);
        timeline.setProgressTintList(android.content.res.ColorStateList.valueOf(0xffff9c48));
        timeline.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(0xff66666a));
        controls.addView(timeline,-1,dp(timeline.heightDp()));
        instructions = text("",15,0xffebe6e1);
        instructions.setMaxLines(2);
        controls.addView(instructions,-1,-2);
        Theme.playback(controls, song, diagnostics, overlay, badge, timeline, instructions);
        root.addView(controls,new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));
        bar = app().buttonBar() ? new ControlBar(host,controls,this::act) : null;
        keys.load(this);
        TouchControls.buttons(this, controls, () -> seek(-10), () -> seek(10),
            () -> pause(!paused), () -> { if (player != null) options(); });
        show("");
    }

    @Override public void surfaceCreated(SurfaceHolder holder) { openIfReady(); }
    @Override public void surfaceChanged(SurfaceHolder holder, int format, int w, int h) { extras.surfaceChanged(holder,w,h); }
    @Override public void surfaceDestroyed(SurfaceHolder holder) {
        // Music that carries on in the background draws nothing.
        if (extras.hidden() || !visible && extras.carriesOn()) return;
        if (active && (holder == video.getHolder() || holder == subs.getHolder())) {
            if (!suspendVideo()) { extras.detach(); stop(); }
        }
    }

    private int audioSetting() {
        return PlaybackPolicy.audioSetting(positions().getInt("audio",0));
    }

    private void deviceCapabilities() {
        final int id = generation;
        final AlertDialog loading = Panel.show(this,"Device capabilities",
                new String[]{"Reading Android codecs…  ·  Cancel"},i -> {});
        options = loading;
        worker.execute(() -> {
            List<String> lines = new ArrayList<>();
            List<String> probed = new ArrayList<>();
            try { probed.addAll(extras.probe().rows()); }
            catch (RuntimeException | LinkageError e) { probed.add("Detailed detection unavailable"); }
            try { Collections.addAll(lines, DeviceReport.rows()); }
            catch (RuntimeException | LinkageError e) { lines.add("Platform codec list unavailable"); }
            main.post(() -> {
                if (generation != id || options != loading || !loading.isShowing() || isDestroyed()) return;
                loading.dismiss();
                List<String> rows = new ArrayList<>();
                rows.add("Display support  ·  " + VideoInfo.capabilities(this));
                rows.add("HDMI allowed  ·  " + HdmiRoute.describe(HdmiRoute.allowed(audio,positions())));
                rows.add("Object renderer  ·  " + (ObjectAudio.AVAILABLE ? "Available" : "Unavailable"));
                if (capabilities != null) Collections.addAll(rows, capabilities.details());
                rows.addAll(lines);
                rows.addAll(0,probed);
                for (String row : probed) android.util.Log.i("CraftDevice",row);
                options = Panel.report(this,"Device capabilities",rows.toArray(new String[0]));
            });
        });
    }

    private boolean software() {
        return positions().getBoolean("software",false);
    }

    private void retryWithoutPicture() {
        if (player == null || closing || pending == null) return;
        if (current() != null && restartMs < 0) {
            restartMs = Math.max(0,player.timeMs(false));
            restartPaused = paused;
        }
        String path = mountedPath;
        play(pending,source,selectFeature);
        mountedPath = path;
        pictureFallback = true;
        show("Picture engine failed. Using standard playback.");
    }

    private void openIfReady() {
        boolean blind = extras.hidden() && current() != null && current().music;
        if (!active || !visible && !blind || opening || player != null || video == null || subs == null) return;
        if (blind && placeholder == null) placeholder = new Surface[]{new Surface(new SurfaceTexture(false)),new Surface(new SurfaceTexture(false))};
        Surface v = blind ? placeholder[0] : video.getHolder().getSurface(), s = blind ? placeholder[1] : subs.getHolder().getSurface();
        if (!v.isValid() || !s.isValid()) return;
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            home("Audio is in use. Try again."); return;
        }
        opening = true;
        int id = generation;
        Uri uri = pending;
        VirtualDisc held = uri.equals(virtualUri) ? virtualDisc : null;
        String folder = "craftcd".equals(uri.getScheme()) ? uri.toString() : held != null && held.drive != null ? held.location() : mountedPath;
        boolean music = current() != null && current().music;
        boolean network = Network.valid(uri);
        List<String> effects = new ArrayList<>();
        Collections.addAll(effects,TrackPreferences.arguments(this));
        if (HdmiRoute.streamer()) {
            effects.add("--audiotrack-native-dts-only");
            effects.add("--aout=audiotrack");
            effects.add("--audiotrack-surround-pcm16");
        }
        objectChannels = music ? 0 : ObjectAudio.channels(positions());
        if (objectChannels != 0) effects.add("--avcodec-object-channels=" + objectChannels);
        long initialMask = audioMask();
        effects.add("--audiotrack-start-device=" + HdmiRoute.device(initialMask));
        android.util.Log.i("VLCCraft","Initial audio policy " + HdmiRoute.describe(initialMask));
        if (positions().getBoolean("nativeDolby",true)) effects.add("--audiotrack-native-dolby");
        if (music) {
            Collections.addAll(effects,AudioEffects.arguments(this));
            Collections.addAll(effects,Visualizations.arguments(this));
        }
        effects.addAll(hub.arguments(uri));
        boolean casting = Cast.active();
        boolean dolbyDisplay = !casting && VideoInfo.dolbyDisplay(this);
        int[] displayHdr = VideoInfo.hdrTypes(this);
        SharedPreferences keys = positions();
        if (discPlay != null) effects.addAll(discPlay.arguments());
        int kind = discPlay != null ? discPlay.kind() : selectFeature ? Player.DVD_FEATURE : source;
        boolean holdEnd = app().pauseEach() && (source == Player.FILE || discPlay != null && !discPlay.menus);
        endPause.open(holdEnd);
        if (holdEnd) effects.add("--play-and-pause");
        int height = visual ? Visualizations.height(this) : root.getHeight();
        int width = visual ? height * 16 / 9 : root.getWidth();
        int[] panel = PictureEngine.panel(this);
        boolean fallback = pictureFallback;
        worker.execute(() -> {
            PictureEngine openingEngine = null;
            try (ParcelFileDescriptor file = held != null && held.drive == null ? held.openDisc() : folder == null && !network ? getContentResolver().openFileDescriptor(uri,"r") : null) {
                if (folder == null && file == null && !network) throw new IOException();
                Bitmap cover = music && Visualizations.artwork(this) ? Visualizations.cover(this,uri) : null;
                if (kind != Player.FILE) DiscKeys.arguments(this,keys,effects);
                VideoInfo info = VideoInfo.inspect(kind == Player.FILE && file != null ? file.getFileDescriptor() : null);
                PlaybackPlan plan = extras.plan(info,positions());
                int hdrMode = plan.hdrMode;
                boolean preferSoftware = plan.software;
                boolean platform = info.dolby && info.dolbyDecoder && dolbyDisplay;
                if (info.dolby && !platform && !info.hdr10Base && !casting) {
                    main.post(() -> {
                        if (id == generation) home("No compatible Dolby Vision decoder and display pair. No HDR10 base layer confirmed.");
                    });
                    return;
                }
                Player.Layout layout = (w,h,vw,vh,x,y) -> main.post(() -> {
                    if (id != generation) return;
                    // Android sends zero display dimensions when the direct output closes.
                    if (w <= 0 || h <= 0) {
                        sourceWidth = sourceHeight = 0;
                        fitReady = false;
                        resetProbes();
                    } else if (vw > 0 && vh > 0) {
                        sourceWidth = vw;
                        sourceHeight = vh;
                        applyFit();
                    }
                });
                if (!music && !platform) extras.settle(info.fps,() -> { if (id == generation) { scaleDown = hdrMode == 2; matchRate(info.fps); } });
                PictureEngine engine = openingEngine = music || platform || casting || fallback || plan.directHdr || id != generation ? null
                    : extras.open(v,width,height,panel,info,kind,preferSoftware,() -> id == generation,this::retryWithoutPicture);
                if (id != generation) return;
                Surface out = engine == null ? v : engine.gl.input();
                int drawW = engine != null && engine.software ? engine.inputW : width, drawH = engine != null && engine.software ? engine.inputH : height;
                if (!platform) effects.addAll(EngineOptions.begin(this));
                DvdFilm.apply(kind,app().dvdFilm(),effects);
                engineOpen = !platform;
                openedAt = SystemClock.uptimeMillis();
                Player created = platform
                    ? new Player(file.getFileDescriptor(),v,s,layout,width,height,holdEnd)
                    : new Player(file == null ? -1 : file.getFd(),out,s,layout,kind,drawW,drawH,network ? uri.toString() : folder,preferSoftware,hdrMode == 1 && engine == null,effects.toArray(new String[0]),network);
                main.post(() -> {
                    if (id != generation) { workerClose(created,engine); return; }
                    extras.accept(engine,plan);
                    opening = false;
                    openedAt = SystemClock.uptimeMillis();
                    player = created;
                    if (platform) objectChannels = 0;
                    if (speed != 1 && !created.setSpeed(speed)) speed = 1;
                    if (!music && !network && !platform && kind == Player.FILE && !info.hdr &&
                            !info.dolby && !info.summary.isEmpty() && app().seekPreview()) preview.bind(this,root,uri);
                    if (scenes != null) scenes.player = created;
                    if (cover != null) {
                        ImageView art = new ImageView(TV.this);
                        art.setImageBitmap(cover);
                        int size = Math.min(width,height) * 45 / 100;
                        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(size,size,Gravity.TOP|Gravity.CENTER_HORIZONTAL);
                        lp.topMargin = height/12;
                        root.addView(art,root.indexOfChild(song),lp);
                        song.setTranslationY(height*.14f);
                    }
                    if (music && positions().getInt("eq",-1) != -1) applyEq(positions().getInt("eq",-1));
                    routeAttempts = 0;
                    route = platform ? "Android automatic" : "";
                    nextRouteCheck = 0;
                    scaleDown = !platform && hdrMode == 2;
                    rateAttempts = scaleDown || positions().getBoolean("match",true) || PictureEngine.load(TV.this).pick("size") == 1 ? 0 : 10;
                    if (!music && !info.badge().isEmpty()) {
                        badge.setText("Source  " + info.badge());
                        badge.setMaxWidth(root.getWidth()/2);
                        badge.setVisibility(View.VISIBLE);
                    }
                    format = info.summary.isEmpty() ? "" : "Source   " + info.summary + "\n";
                    if (info.hdr) format += "Video path   " + (platform ? "Android Dolby Vision" :
                            engine != null ? engine.gl.output() :
                            hdrMode == PlaybackPolicy.GL ? "OpenGL compatibility" :
                            hdrMode == PlaybackPolicy.HD ? "Direct · 1080p requested" : "Direct HDR requested") + "\n";
                    if (extras.active()) format += "Picture   GPU engine\n";
                    else if (!platform && plan.directHdr) format += "Direct HDR bypasses picture effects\n";
                    extras.started();
                    session.setActive(true);
                    getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                    tick.run();
                });
                openingEngine = null; // The main-thread callback now owns both resources.
            } catch (IOException | RuntimeException | LinkageError e) {
                main.post(() -> { if (id == generation && !engineFailed()) home("Could not open this file. Check access and format."); });
            } finally {
                if (openingEngine != null) openingEngine.gl.close();
            }
        });
    }

    private void matchRate(float fps) {
        try {
            Display display = getWindowManager().getDefaultDisplay();
            Display.Mode mode = display.getMode(), best = null;
            boolean match = positions().getBoolean("match",true);
            if (!match) fps = mode.getRefreshRate();
            int[] size = scaleDown ? new int[]{1920,1080} : extras.displaySize(mode,display.getSupportedModes());
            boolean resize = size[0] != mode.getPhysicalWidth() || size[1] != mode.getPhysicalHeight();
            if (!resize && PlaybackPolicy.cadence(fps,mode.getRefreshRate()) > 0) return;
            int multiple = Integer.MAX_VALUE;
            for (Display.Mode candidate : display.getSupportedModes()) {
                if (candidate.getPhysicalWidth() != size[0] ||
                    candidate.getPhysicalHeight() != size[1]) continue;
                int n = PlaybackPolicy.cadence(fps,candidate.getRefreshRate());
                if (n == 0 || (!match && n != 1) || n >= multiple) continue;
                multiple = n;
                best = candidate;
            }
            if (best == null || best.getModeId() == mode.getModeId()) return;
            WindowManager.LayoutParams params = getWindow().getAttributes();
            Surface surface = video.getHolder().getSurface();
            if (match && !scaleDown && surface.isValid() && Build.VERSION.SDK_INT >= 31) {
                surface.setFrameRate(fps,Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE,
                    Surface.CHANGE_FRAME_RATE_ALWAYS);
            }
            params.preferredDisplayModeId = best.getModeId();
            getWindow().setAttributes(params);
        } catch (RuntimeException unavailable) {
            android.util.Log.w("VLCCraft","Display mode change unavailable");
        }
    }

    private long audioMask() {
        if (objectChannels != 0) return 0;
        int mode = audioSetting();
        if (mode == 2) return -1;
        if (mode == 1 || speed != 1f || (current() != null && current().music &&
                (visual || AudioEffects.enabled(this) || positions().getInt("eq",-1) != -1))) return 0;
        return HdmiRoute.allowed(audio,positions());
    }

    private void routeAudio() {
        long mask = audioMask();
        boolean same = formats == mask && routeAttempts == 10;
        if (formats != mask) receiver.stop();
        formats = mask;
        nextRouteCheck = SystemClock.uptimeMillis() + (mask == 0 && audioSetting() == 0 && objectChannels == 0 ? 1800 : 8000);
        if (same) return;
        routeAttempts++;
        if (player.audioDevice(mask)) {
            routeAttempts = 10;
            route = objectChannels != 0 ? "PCM · " + ObjectAudio.label(objectChannels) + " requested"
                    : mask > 0 ? "HDMI auto" : mask == 0 ? "PCM" : "Stereo";
        } else route = "Default";
    }

    private void resetProbes() {
        fitVersion++;
        probing = false;
        probeFailures = 0;
        nextProbe = SystemClock.uptimeMillis() + 400;
    }

    private void probeBars() {
        long time = SystemClock.uptimeMillis();
        if (!fitReady || !fit.needsSample() || probing || time < nextProbe || !video.isShown()) return;
        probing = true;
        int version = fitVersion;
        // Three quick looks for the first answer, then slower ones that can only widen the picture again.
        nextProbe = time + (fit.settled() ? 3000 : 400);
        FrameCapture.probe(this,video,worker,drawnWidth,drawnHeight,(status,frame) -> {
            if (version != fitVersion || player == null) return;
            probing = false;
            if (!fit.automatic()) return;
            if (status != PixelCopy.SUCCESS) {
                android.util.Log.i("CraftBars","copy status " + status);
                if (status == PixelCopy.ERROR_SOURCE_INVALID || ++probeFailures >= 5) {
                    nextProbe = Long.MAX_VALUE;
                    show("Cannot read the picture. Choose the film shape in Black bars.");
                }
            } else {
                probeFailures = 0;
                if (fit.sample(frame)) applyFit();
            }
        });
    }

    private void applyFit() {
        resetProbes();
        fitReady = false;
        int w = root.getWidth(), h = root.getHeight();
        if (player == null || w <= 0 || h <= 0 || visual || current() != null && current().music) return;
        int[] drawn = extras.softwareShape(fit);
        int vw = sourceWidth, vh = sourceHeight;
        if (drawn != null) {
            vw = drawn[0];
            vh = drawn[1];
        } else if (vw <= 0) {
            if (player.platformPlayback()) return;
            // GLES draws into a window-sized buffer. Restore its original placement
            // before scaling so subsequent probes still see the entire frame.
            int[] shape = io.github.solosaftis.vlccraft.core.PlayerExtras.shape(player);
            if (shape == null || !extras.active() && !fit.apply(player,w,h)) return;
            boolean swap = shape[6] >= 4;
            vw = shape[swap ? 1 : 0];
            vh = shape[swap ? 0 : 1];
            fit.pixelAspect(shape[swap ? 3 : 2],shape[swap ? 2 : 3]);
        } else fit.pixelAspect(1,1); // Android reports the already corrected placement.
        if (vw <= 0 || vh <= 0) return;
        int[] size = fit.size(w,h,vw,vh);
        boolean rendered = extras.active() || sourceWidth == 0;
        drawnWidth = drawnHeight = 1;
        float sx = 1, sy = 1;
        if (rendered && fit.filling()) {
            int[] original = fit.original(w,h,vw,vh);
            extras.fit(original[0],original[1]);
            drawnWidth = original[0] / (double)w;
            drawnHeight = original[1] / (double)h;
            sx = size[0] / (float)original[0];
            sy = size[1] / (float)original[1];
        } else if (rendered) extras.fit(size[0],size[1]);
        // Direct MediaCodec receives no source crop from setVideoLayout. Center
        // the whole buffer and let the window clip it. PGS stays on the full
        // display-sized subtitle canvas, including captions in encoded bars.
        video.setScaleX(sx);
        video.setScaleY(sy);
        video.setLayoutParams(new FrameLayout.LayoutParams(rendered ? -1 : size[0],
                rendered ? -1 : size[1],Gravity.CENTER));
        fitReady = true;
    }

    private static String clock(long ms) {
        long sec = Math.max(0,ms/1000);
        return String.format(Locale.ROOT,"%d:%02d:%02d",sec/3600,sec/60%60,sec%60);
    }

    private final Runnable tick = new Runnable() {
        public void run() {
            if (player == null) return;
            if (player.platformPlayback() && !VideoInfo.dolbyDisplay(TV.this)) {
                home("Dolby Vision display disconnected.");
                return;
            }
            int state = player.state();
            if (endPause.observe(state,paused)) {
                complete = true;
                paused = true;
                if (scenes != null) scenes.setPaused(true);
                show("End of item");
            }
            if (state == 2 && advanced && discPlay != null && repeat != 0 && !paused &&
                    !app().stopAfterEach() && !app().pauseEach() && discPlay.endedTitle(player)) {
                complete = true;
                if (replay(repeat,0)) return;
            }
            if (state == 4 && advanced) {
                complete = true;
                int count = current() == null ? 1 : queue.size();
                int at = current() == null ? 0 : index;
                int next = PlaybackPolicy.next(repeat,at,count,current() != null && (current().music || app().nextVideo()),
                        app().stopAfterEach(),paused && endPause.held());
                if (next >= 0) {
                    if (current() != null) {
                        if (repeat != 0) restartMs = 0;
                        move(next-at);
                        return;
                    }
                    if (replay(repeat,0)) return;
                }
                if (current() != null && at+1 == count && app().afterPlayback() == AppSettings.AFTER_CLOSE) { home(""); finish(); return; }
            }
            if ((state == 4 || state == 6) && !advanced && hub.expand(pending)) {
                Uri address = pending;
                home("");
                worker.execute(() -> main.post(() -> { if (!isDestroyed()) Network.expand(hub,address); }));
                return;
            }
            String[] problem = (state == 4 || state == 6) && source != Player.FILE && !advanced ? player.problem() : null;
            if (problem != null) {
                boolean protectedDisc = problem[0].contains("AACS");
                String reason = protectedDisc ? KeySource.problem(positions(), problem[1]) : problem[1];
                home(reason);
                // The renderer stops first, then the reason is shown with the way to fix it.
                if (protectedDisc) worker.execute(() -> main.post(() -> main.post(() -> {
                    if (visible && !active) options = DiscKeys.show(TV.this,positions(),reason);
                })));
                return;
            }
            // The engine may report a failed start as a plain stop.
            if ((state == 4 || state == 6) && !advanced && engineFailed()) return;
            if (state == 4 || state == 6) { home(source != Player.FILE && !advanced ? "Disc playback failed. Check the disc format and drive connection." : state == 6 ? "Playback failed." : ""); return; }
            if (selectFeature) {
                int title = player.selectFeature();
                if (title != 0) {
                    selectFeature = false;
                    if (title < 0) { home("No DVD movie title found."); return; }
                    android.util.Log.i("VLCCraft", "Requested DVD feature title " + title);
                    show("DVD title " + title);
                }
            }
            if (discPlay != null) {
                discPlay.tick(player,state);
                if (!discRecorded && state == 2 && (discPlay.navigating(player) || player.timeMs(false) > 0)) {
                    discRecorded = true;
                    Disc disc = discPlay.disc;
                    if (!disc.usb && app().history()) Recent.record(TV.this,new Library.Entry(disc.uri,disc.title(),false),0);
                }
                int title = discPlay.playingTitle();
                boolean changed = title >= 0 && title != fitTitle;
                if (changed) {
                    fitTitle = title;
                    fit.open(getSharedPreferences("pictureSize",MODE_PRIVATE),discPlay.disc.info.id + ":" + title);
                }
                boolean menu = discPlay.navigating(player) || title < 0 && !advanced;
                if (fit.discMenu(menu) || changed) applyFit();
            } else if (source == Player.DVD && fit.discMenu(player.inDvdMenu())) applyFit();
            if (state == 2 && !paused && (current() == null || !current().music)) {
                if (!fitReady) applyFit();
                probeBars();
            }
            long now = player.timeMs(false);
            if (now > 0) advanced = true;
            // A paused return can stay at zero until the seek completes.
            if (engineOpen && (advanced || returnMs >= 0 && state == 2)) {
                EngineOptions.played(TV.this);
                engineOpen = false;
            }
            long duration = player.timeMs(true);
            if (!player.platformPlayback() && state == 2 && (routeAttempts < 10 || SystemClock.uptimeMillis() >= nextRouteCheck)) routeAudio();
            if (state == 2 && rateAttempts < 10) {
                rateAttempts++;
                float fps = player.videoRate();
                if (fps > 0) { matchRate(fps); rateAttempts = 10; }
            }
            if (loopB > loopA && now >= loopB && !paused) player.seekToMs(loopA);
            if (!recorded && !"craftcd".equals(pending.getScheme()) && state == 2 && duration > 0) {
                recorded = true;
                session.setMetadata(new MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, title())
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, duration).build());
                if (current() == null && restartMs >= 0) {
                    if (restartMs > 0) player.seekToMs(restartMs);
                    restartMs = -1;
                }
                if (current() != null) {
                    if (!current().music && source == Player.FILE && !Network.valid(pending) &&
                            objectChannels == 0 && !player.platformPlayback() && positions().getBoolean("bestAudio",false) &&
                            player.chooseBestAudio(formats)) { receiver.stop(); routeAttempts = 0; }
                    if (app().history()) {
                        Recent.record(TV.this,current(),duration);
                        hub.started(current());
                    }
                    long resume = returningVideo ? 0 : hub.position(pending);
                    if (restartMs >= 0) {
                        if (restartMs > 0) player.seekToMs(restartMs);
                        if (restartPaused) pause(true);
                        restartMs = -1;
                        restartPaused = false;
                    } else if ((current().music && !Podcasts.known(TV.this,pending)) || resume < 5000 || resume >= duration - 5000 ||
                            app().resume() == AppSettings.RESUME_NEVER) {
                        // Play from the beginning.
                    } else if (app().resume() == AppSettings.RESUME_ASK)
                        choose("Continue from " + clock(resume) + "?",new String[]{"Continue","Play from the beginning"},
                            i -> { if (i == 0) jumpTo(resume); });
                    else if (player.seekToMs(resume))
                        show("Resumed at " + clock(resume));
                }
            }
            if (returnMs >= 0 && state == 2) {
                boolean ok = returnMs == 0 || player.seekToMs(returnMs);
                returnMs = -1;
                pause(true);
                if (!ok) show("Cannot seek");
            }
            if (statsVisible && SystemClock.uptimeMillis() >= statsAt) {
                diagnostics.setText("VLCCraft  •  " + title().replaceAll("[\\r\\n]", " ").substring(0, Math.min(55,title().length()))
                    + "\n" + clock(now) + " / " + clock(duration) + "    " + speed + "×    "
                    + (paused ? "Paused" : state == 2 ? "Playing" : "Opening") + "\n" + format + "Display  " + VideoInfo.capabilities(TV.this) + "\n" + player.stats()
                    + "\nPolicy   " + route + (formats > 0 && !player.platformPlayback() ? "   " + HdmiRoute.describe(formats) : "") + "    Display   " + String.format(Locale.ROOT,"%.3f Hz",
                        getWindowManager().getDefaultDisplay().getRefreshRate()) + receiver.stats(TV.this) + extras.stats());
                android.util.Log.i("CraftStats",(player.stats() + extras.stats() + "\n" + route).replace('\n',' '));
                extras.observe(receiver.input(),state == 2 ? formats : 0);
                statsAt = SystemClock.uptimeMillis() + 900;
            }
            if (!statsVisible && diagnostics.isShown()) receiver.stop();
            diagnostics.setVisibility(statsVisible ? View.VISIBLE : View.GONE);
            song.setVisibility(statsVisible ? View.GONE : View.VISIBLE);
            liveTv.tick(player);
            extras.tick(timeline,duration,loopA,loopB);
            subtitleDelay = player.subtitleDelayMs();
            timeline.update(player,queuedMs >= 0 ? queuedMs : now,subtitleDelay);
            boolean show = !extras.inPip() && !extras.touchNavigation() && ((current() != null && current().music && !visual) || paused || SystemClock.uptimeMillis() < hideAt || state == 1);
            controls.setVisibility(show && (options == null || !options.isShowing()) ? View.VISIBLE : View.GONE);
            if (bar != null) {
                if (!show) bar.leave();
                else { bar.update(); bar.information(queuedMs >= 0 ? queuedMs : now,duration); }
            }
            if (show) {
                TouchControls.paused(controls,paused);
                long position = queuedMs >= 0 ? queuedMs : now;
                overlay.setText((state == 1 ? "Opening…    " : paused ? "Paused    " : "") + title());
                timeline.setProgress(duration > 0 ? (int)(10000d * position / duration) : 0);
                String status = SystemClock.uptimeMillis() < hideAt ? notice : "";
                int step = app().jump(1);
                instructions.setText(clock(position) + "  /  " + (app().remaining() ? "−" + clock(duration-position) : clock(duration))
                    + (TouchControls.enabled(TV.this) || !app().keyHints() ? "   " : "       ◀  " + step + "s      OK  " + (paused ? "Play" : "Pause")
                    + "      " + step + "s  ▶       ↑ Stats      ↓ Menu       ") + status);
            }
            session.setPlaybackState(new PlaybackState.Builder().setActions(PlaybackState.ACTION_PLAY |
                PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_STOP |
                PlaybackState.ACTION_REWIND | PlaybackState.ACTION_FAST_FORWARD | PlaybackState.ACTION_SEEK_TO |
                (queue.size() > 1 ? PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS : 0))
                .setState(paused ? PlaybackState.STATE_PAUSED : PlaybackState.STATE_PLAYING, now, paused ? 0 : speed).build());
            main.postDelayed(this, 300);
        }
    };

    private AppSettings app() { return AppSettings.of(this); }
    private void show(String value) { notice = app().messages() ? value : ""; hideAt = SystemClock.uptimeMillis() + app().hideMs(); }
    private void seek(int seconds) {
        if (player == null) return;
        if (!paused) {
            long target = Math.max(0,player.timeMs(false) + seconds * 1000L);
            if (player.seekSeconds(seconds)) { preview.show(target); show(""); }
            else show("Cannot seek");
            return;
        }
        long duration = player.timeMs(true);
        if (duration <= 0) { show("Cannot seek"); return; }
        long base = queuedMs < 0 ? player.timeMs(false) : queuedMs;
        queuedMs = Math.min(duration - 1, Math.max(0, base + seconds * 1000L));
        preview.show(queuedMs);
        show("Resume at " + clock(queuedMs));
    }
    private void pause(boolean value) {
        if (player == null) return;
        if (!value && audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return;
        if (paused == value) return;
        long replay = value ? -1 : endPause.resume(queuedMs,complete && queuedMs > 0 && player.seekable());
        if (replay >= 0) {
            // A native seek can report success while leaving the old input at EOF.
            if (current() == null) {
                if (!replay(2,replay)) home("");
                return;
            }
            restartMs = replay;
            restartPaused = false;
            move(0);
            return;
        }
        paused = value;
        boolean ok = value || queuedMs < 0 || player.seekToMs(queuedMs);
        queuedMs = -1;
        if (!value) complete = false;
        player.setPaused(value);
        if (scenes != null) scenes.setPaused(value);
        show(ok ? "" : "Cannot seek");
    }

    private String title() {
        if (discPlay != null) return discPlay.title();
        if (current() != null) return current().title;
        return source == Player.DVD ? "DVD" : "Blu-ray";
    }

    private SharedPreferences positions() { return getSharedPreferences("positions",MODE_PRIVATE); }

    private SettingsScreen settings;
    private void settings(String category) {
        if (settings != null && settings.showing()) return;
        settings = SettingsScreen.show(this,category,() -> {
            if (closing || isDestroyed()) return;
            if (!active) { home(""); return; }
            Theme.playback(controls, song, diagnostics, overlay, badge, timeline, instructions);
            if (bar != null) bar.update();
            keys.load(this);
            // Engine options are read when a file opens.
            if (player == null || current() == null || player.platformPlayback() || !EngineOptions.differsFromPlayer(this)) return;
            choose("Use the changed player options now?",new String[]{"Reload this file","Use them for the next file"},
                i -> { if (i == 0) reload(); });
        });
    }

    // ---- Changed engine options, buttons and remote control ----
    private boolean engineOpen;
    private long openedAt;
    private ControlBar bar;

    private void reload() {
        restartMs = Math.max(0,player.timeMs(false));
        restartPaused = paused;
        move(0);
    }

    /** Playback did not start. Offers a way out when changed player options could be the reason. */
    private boolean engineFailed() {
        if (!engineOpen) return false;
        engineOpen = false;
        if (!EngineOptions.failed(this)) return false;
        List<Library.Entry> again = queue;
        int at = index;
        Uri uri = pending;
        int kind = source;
        boolean feature = selectFeature;
        home("Playback did not start.");
        Runnable offer = () -> Panel.show(this,"Did your changed player options stop it?",new String[]{
                "Try without them","Review the changed options","Reset all player options","Close"}, i -> {
            if (i == 0) {
                EngineOptions.suspend(this);
                if (!again.isEmpty()) startQueue(again,at); else play(uri,kind,feature);
            } else if (i == 1) settings(SettingsPage.ADVANCED);
            else if (i == 2) { EngineOptions.resetAll(this); home("All player options have their defaults."); }
        });
        // home() finishes on the worker while a player is being released.
        worker.execute(() -> main.post(() -> main.post(() -> { if (!active && visible && !isDestroyed()) offer.run(); })));
        return true;
    }

    private void act(String id) {
        String problem = actions.run(id);
        if (problem != null && player != null) show(problem);
    }

    private final PlayerHost host = new PlayerHost() {
        @Override public Activity activity() { return TV.this; }
        @Override public Player player() { return closing ? null : player; }
        @Override public Library.Entry entry() { return current(); }
        @Override public List<Library.Entry> queue() { return queue; }
        @Override public int index() { return index; }
        @Override public String title() { return TV.this.title(); }
        @Override public int source() { return source; }
        @Override public boolean paused() { return paused; }
        @Override public void pause(boolean value) { TV.this.pause(value); }
        @Override public void seek(int seconds) { TV.this.seek(seconds); }
        @Override public void jumpTo(long ms) { TV.this.jumpTo(ms); }
        @Override public long time() { return paused && queuedMs >= 0 ? queuedMs : Math.max(0,player.timeMs(false)); }
        @Override public void move(int delta) { if (!discChapter(delta)) TV.this.move(delta); }
        @Override public void open(int target, long ms) { restartMs = ms; restartPaused = false; TV.this.move(target-index); }
        @Override public void play(List<Library.Entry> entries) {
            if (closing) return;
            if (player == null) { startQueue(entries,0); return; }
            // The video surface has to outlive the renderer, as in move().
            closing = true;
            stop();
            worker.execute(() -> main.post(() -> {
                closing = false;
                if (isDestroyed()) return;
                if (visible) startQueue(entries,0); else home("");
            }));
        }
        @Override public void stop() { if (active) home(""); }
        @Override public void quit(boolean keep) {
            TV.this.pause(true);
            // Let a remote client read its answer first.
            main.postDelayed(() -> { if (keep) moveTaskToBack(true); else { home(""); finish(); } },200);
        }
        @Override public void message(String text) { if (active) show(text); }
        @Override public boolean controlsShown() { return controls != null && controls.isShown(); }
        @Override public void showControls(boolean value) { if (value) show(""); else hideAt = 0; }
        @Override public boolean menu(String entry) {
            if (player == null || closing) return false;
            for (Map.Entry<String,Runnable> e : menuItems().entrySet())
                if (e.getKey().startsWith(entry)) { e.getValue().run(); return true; }
            return false;
        }
        @Override public Set<String> menuEntries() { return player == null ? Collections.emptySet() : menuItems().keySet(); }
        @Override public void menu() { if (player != null) options(); }
        @Override public void statistics() { statsVisible = !statsVisible; statsAt = 0; show(""); }
        @Override public void settings() { TV.this.settings(null); }
        @Override public int repeat() { return repeat; }
        @Override public void repeat(int mode) { repeat = mode; }
        @Override public void shuffle() { if (!TV.this.menuRun("Shuffle queue")) show("One item in the queue"); }
        @Override public void clearQueue() {
            if (current() == null) return;
            queue = new ArrayList<>(Collections.singletonList(current()));
            index = 0;
        }
        @Override public void reorder(List<Library.Entry> order, int now) { queue = new ArrayList<>(order); index = now; }
        @Override public float speed() { return speed; }
        @Override public boolean speed(float rate) {
            if (player == null || !player.setSpeed(rate)) return false;
            speed = rate;
            routeAttempts = 0;
            return true;
        }
        @Override public void delayed(boolean subtitles, long ms) { if (subtitles) subtitleDelay = ms; else audioDelay = ms; }
        @Override public VideoFit fit() { return fit; }
        @Override public boolean directPicture() { return sourceWidth > 0; }
        @Override public void refit() { applyFit(); }
        @Override public String nextAudioOutput() {
            if (objectChannels != 0 || player == null || player.platformPlayback()) return route;
            receiver.stop();
            positions().edit().putInt("audio",(audioSetting()+1)%AUDIO_MODES.length).apply();
            routeAttempts = 0;
            routeAudio();
            return AUDIO_MODES[audioSetting()];
        }
        @Override public void nextAudioChanged() { receiver.stop(); routeAttempts = 0; }
        @Override public void enqueue(Uri uri, String title) {
            Library.Entry entry = new Library.Entry(uri,title,false);
            if (current() != null) queue.add(entry);
            else play(Collections.singletonList(entry));
        }
    };
    private final ActionRunner actions = new ActionRunner(host);
    private final KeyRouter keys = new KeyRouter(this::act,this::playerKey);
    private boolean menuRun(String entry) { return host.menu(entry); }

    private void setting(String name,String[] values,int value,java.util.function.IntConsumer change) {
        String[] labels = values.clone();
        labels[value] = "✓  " + labels[value];
        options = Panel.showAt(this,name,labels,value,i -> { change.accept(i); home(""); });
    }

    private void choose(String title, String[] labels, java.util.function.IntConsumer action) {
        choose(title,labels,-1,null,action);
    }

    private void choose(String title, String[] labels, int row, Runnable back, java.util.function.IntConsumer action) {
        int id = generation;
        options = Panel.showAt(this,title,labels,row,i -> {
            if (player != null && generation == id) action.accept(i);
        });
        if (back != null) options.setOnCancelListener(d -> {
            if (player != null && generation == id) back.run();
        });
    }

    private void jumpTo(long ms) {
        long duration = player.timeMs(true);
        if (duration <= 0) { show("Cannot seek"); return; }
        long target = Math.max(0,Math.min(ms,duration-1));
        if (paused) { queuedMs = target; show("Resume at " + clock(target)); }
        else if (player.seekToMs(target)) show(clock(target));
        else { show("Cannot seek"); return; }
        preview.show(target);
    }

    private void tracks(boolean subtitles) {
        String[] labels = player.tracks(subtitles);
        if (labels.length == 0 && !subtitles) { show("No tracks found"); return; }
        if (!player.platformPlayback() && !subtitles) {
            int[] codecs = player.audioEncodings();
            for (int i = 0; i < Math.min(labels.length,codecs.length); i++) {
                int codec = codecs[i];
                if (codec == 0) continue;
                if (codec == AudioFormat.ENCODING_DTS_HD && HdmiRoute.streamer() &&
                        formats > 0 && (formats & (1L << AudioFormat.ENCODING_DTS)) != 0)
                    labels[i] += "  ·  DTS core or PCM";
                else if (formats <= 0 || (formats & (1L << codec)) == 0 ||
                        (codec == AudioFormat.ENCODING_DTS_HD && HdmiRoute.streamer()))
                    labels[i] += "  ·  PCM output";
            }
        }
        if (subtitles) {
            String[] rows = new String[labels.length+1];
            rows[0] = "Off";
            boolean selected = false;
            for (int i = 0; i < labels.length; i++) {
                selected |= labels[i].startsWith("✓");
                rows[i+1] = labels[i];
            }
            if (!selected) rows[0] = "✓  Off";
            labels = rows;
        }
        int off = subtitles ? 0 : -1;
        choose(subtitles ? "Subtitles" : "Audio track", labels,
            i -> {
                player.selectTrack(subtitles,subtitles ? i-1 : i);
                if (discPlay != null) discPlay.picked(subtitles,subtitles ? i-1 : i);
                if (!subtitles) { receiver.stop(); routeAttempts = 0; }
                show(i == off ? "Subtitles off" : subtitles ? "Subtitles selected" : "Audio track selected");
            });
    }

    private void delay(boolean subs) {
        long old = subs ? subtitleDelay : audioDelay;
        choose(subs ? "Subtitle delay" : "Audio delay",
            new String[]{"−500 ms","−50 ms","Reset","+50 ms","+500 ms"}, i -> {
                long value = i == 2 ? 0 : old + new int[]{-500,-50,0,50,500}[i];
                if (player.setDelay(subs,value)) {
                    if (subs) subtitleDelay = value;
                    else audioDelay = value;
                    show(value + " ms");
                } else show("Delay unavailable");
            });
    }

    private boolean applyEq(int preset) {
        float[] gains = new float[player.equalizerFrequencies().length];
        for (int i=0;i<gains.length;i++) gains[i] = positions().getFloat("eq"+(i+1),0);
        if (!player.equalizer(preset,positions().getFloat("eq0",0),gains)) {
            show("Equalizer unavailable");
            return false;
        }
        positions().edit().putInt("eq",preset).apply();
        routeAttempts = 0;
        return true;
    }

    private void equalizer() { equalizer(-1); }

    private void equalizer(int row) {
        String[] presets = player.equalizerPresets();
        int preset = positions().getInt("eq",-1);
        String[] labels = new String[presets.length+2];
        labels[0] = "Off";
        labels[1] = "Adjust bands";
        System.arraycopy(presets,0,labels,2,presets.length);
        int selected = preset == -1 ? 0 : preset == -2 ? 1 : preset+2;
        if (selected >= 0 && selected < labels.length) labels[selected] = "✓  " + labels[selected];
        choose("Equalizer",labels,row,null,i -> {
            if (i != 1) {
                if (applyEq(i == 0 ? -1 : i-2)) show(labels[i]);
                return;
            }
            float[] values = player.equalizerValues(preset);
            if (preset == -2)
                for (int j=0;j<values.length;j++) values[j] = positions().getFloat("eq"+j,0);
            bands(values,-1);
        });
    }

    private void bands(float[] values, int row) {
        float[] hz = player.equalizerFrequencies();
        if (values.length != hz.length+1) { show("Bands unavailable"); return; }
        String[] labels = new String[values.length];
        for (int i=0;i<values.length;i++) labels[i] = (i == 0 ? "Preamp" : Math.round(hz[i-1]) + " Hz")
            + String.format(Locale.ROOT,"   %+.1f dB",values[i]);
        choose("Adjust bands",labels,row,() -> equalizer(1),i -> {
            String[] levels = new String[41];
            for (int j=0;j<41;j++) levels[j] = (Math.round(values[i]) == j-20 ? "✓  " : "") + (j-20) + " dB";
            choose(labels[i],levels,-1,() -> bands(values,i),j -> {
                values[i] = j-20;
                SharedPreferences.Editor edit = positions().edit();
                for (int k=0;k<values.length;k++) edit.putFloat("eq"+k,values[k]);
                edit.apply();
                if (applyEq(-2)) bands(values,i);
            });
        });
    }

    private void options() {
        if (options != null && options.isShowing()) return;
        Map<String,Runnable> menu = menuItems();
        List<Runnable> actions = new ArrayList<>(menu.values());
        choose(title(),menu.keySet().toArray(new String[0]),i -> actions.get(i).run());
    }

    private Map<String,Runnable> menuItems() {
        Map<String,Runnable> menu = new LinkedHashMap<>();
        if (current() != null && current().music) {
            int id = generation;
            Runnable changed = () -> {
                if (id != generation || player == null) return;
                restartMs = Math.max(0,player.timeMs(false));
                restartPaused = paused;
                move(0);
            };
            menu.put("Visualizations   " + Visualizations.name(this), () -> Visualizations.show(this,() -> {
                if (id != generation) return;
                if (scenes != null && Visualizations.enabled(this))
                    scenes.select(Visualizations.id(this));
                else changed.run();
            }));
            menu.put("Visual resolution   " + Visualizations.resolution(this), () -> Visualizations.quality(this,() -> {
                if (id == generation && scenes != null) {
                    int h = Visualizations.height(this);
                    scenes.getHolder().setFixedSize(h*16/9,h);
                }
            }));
            menu.put("Equalizer",this::equalizer);
            menu.put("Saved EQ profiles", () -> options = EqProfiles.show(this,player,() -> routeAttempts = 0));
            menu.put("Audio effects", () -> AudioEffects.show(this,changed));
        }
        if (discPlay != null) discPlay.menu(player,menu);
        timeline.menu(menu,this::show,this::jumpTo,host::time);
        menu.put("Audio track", () -> tracks(false));
        if (!player.platformPlayback()) menu.put("Subtitles", () -> tracks(true));
        liveTv.menu(player,menu,d -> options = d);
        if (capabilities != null) {
            menu.put("Android audio capabilities", () ->
                choose("Direct playback support",capabilities.details(),i -> {}));
        }
        menu.put("Playback statistics", () -> { statsVisible = !statsVisible; statsAt = 0; });
        if (player.timeMs(true) > 0) menu.put("Go to time", () -> {
            int id = generation;
            options = GoTo.show(this,player.timeMs(false),player.timeMs(true),
                value -> { if (id == generation && player != null) jumpTo(value); });
        });
        if (current() == null || !current().music) {
            menu.put("Picture size   " + fit.label(), () -> options = fit.show(this,this::applyFit));
            menu.put("Black bars   " + fit.barsLabel(), () -> options = fit.bars(this,this::applyFit));
            menu.put("Keep picture size for   " + fit.scope(), () -> options = fit.scope(this));
            if (source == Player.FILE && !Network.valid(pending) && !player.platformPlayback())
                menu.put("Save video frame", () -> FrameCapture.save(this,video,worker));
            if (player.pictureAvailable()) menu.put("Picture adjustments", () -> options = Picture.show(this,player));
        }
        extras.menu(menu);
        menu.put("Speed   " + speed + "×", () -> {
            float[] rates = {0.5f,0.75f,1,1.25f,1.5f,2};
            choose("Playback speed", new String[]{"0.5×","0.75×","1×","1.25×","1.5×","2×"}, i -> {
                if (player.setSpeed(rates[i])) { speed = rates[i]; routeAttempts = 0; }
                else show("Speed unavailable");
            });
        });
        if (!player.platformPlayback()) {
            if (objectChannels != 0)
                menu.put("Object audio   " + ObjectAudio.label(objectChannels) + " · PCM",
                        () -> show("VLC mixes to PCM. Choose Object audio · Auto on Home for bitstream playback."));
            else menu.put("Audio output   " + route, () -> {
                String[] modes = AUDIO_MODES.clone();
                long hdmi = HdmiRoute.allowed(audio,positions());
                modes[0] += "   ·   " + HdmiRoute.describe(hdmi);
                int selected = audioSetting();
                modes[selected] = "✓  " + modes[selected];
                choose("Audio output",modes,i -> {
                receiver.stop();
                positions().edit().putInt("audio",i).apply();
                routeAttempts = 0;
                routeAudio();
                show("Audio policy   " + route);
                });
            });
            menu.put("Chapters", () -> {
                String[] chapters = player.chapters();
                if (chapters.length == 0) show("No chapters");
                else choose("Chapters",chapters,player::setChapter);
            });
            extras.chapterMenu(menu,this::jumpTo);
            menu.put("Audio delay   " + audioDelay + " ms", () -> delay(false));
            menu.put("Subtitle delay   " + subtitleDelay + " ms", () -> delay(true));
            if (current() == null || !current().music)
                menu.put("Next frame", () -> { pause(true); player.frame(); });
        }
        String[] repeatModes = {"Off","All","One"};
        menu.put("Repeat   " + repeatModes[repeat], () -> choose("Repeat",repeatModes,i -> repeat = i));
        if (current() != null) {
            menu.put("Queue   " + (index+1) + " / " + queue.size(), () -> {
                String[] titles = new String[queue.size()];
                for (int i=0;i<titles.length;i++) titles[i] = (i == index ? "✓  " : "") + queue.get(i).title;
                choose("Play from queue",titles,i -> { if (i != index) move(i-index); });
            });
            if (queue.size() > 1) {
                menu.put("Next", () -> move(1));
                menu.put("Previous", () -> move(-1));
                menu.put("Shuffle queue", () -> {
                    Library.Entry playing = queue.remove(index);
                    Collections.shuffle(queue);
                    queue.add(0,playing);
                    index = 0;
                    song.setText("♫    " + title() + "\n1  /  " + queue.size());
                    show("Queue shuffled");
                });
            }
            if ("media".equals(pending.getAuthority()))
                menu.put(Library.favourite(this,current()) ? "Remove favourite" : "Add favourite",
                    () -> show(Library.toggleFavourite(this,current()) ? "Added to favourites" : "Removed"));
            if (!Network.valid(pending)) {
                String key = "mark:" + pending;
                menu.put("Set bookmark", () -> positions().edit().putLong(key,player.timeMs(false)).apply());
                long mark = positions().getLong(key,-1);
                if (mark >= 0) {
                    menu.put("Go to bookmark   " + clock(mark), () -> jumpTo(mark));
                    menu.put("Remove bookmark", () -> positions().edit().remove(key).apply());
                }
            }
            menu.put("Restart", () -> { loopA = loopB = -1; jumpTo(0); });
            menu.put(loopA < 0 ? "Set loop start" : loopB < 0 ? "Set loop end" : "Clear A–B loop", () -> {
                long now = Math.max(0,player.timeMs(false));
                if (loopA < 0) loopA = now;
                else if (loopB >= 0) loopA = loopB = -1;
                else if (now >= loopA + 1000) loopB = now;
                else { loopA = -1; show("Loop too short. Start again."); }
            });
        }
        PlayerTools.menu(hub,tools,menu);
        menu.put(sleepAt == 0 ? "Sleep timer" : "Sleep timer   " + clock(sleepAt-SystemClock.uptimeMillis()),
            () -> choose("Stop playback after", new String[]{"Off","15 minutes","30 minutes","60 minutes"},i -> {
                main.removeCallbacks(sleep);
                long delay = new int[]{0,15,30,60}[i]*60000L;
                sleepAt = delay == 0 ? 0 : SystemClock.uptimeMillis()+delay;
                if (delay > 0) main.postAtTime(sleep,sleepAt);
            }));
        menu.put("All settings", () -> settings(null));
        menu.put("Stop", () -> home(""));
        return menu;
    }

    private void dvdNavigate(int direction) {
        player.navigate(direction);
        if (direction == 0 && discPlay != null) discPlay.activated(player);
        if (direction == 0)
            android.util.Log.i("VLCCraft", "DVD menu activation sent to VLC");
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getKeyCode() == KeyEvent.KEYCODE_BACK) {
            if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                cancelBack = active && !closing && (opening || player == null || player.state() == 1);
                if (cancelBack) home("");
            }
            // The originating page may already be visible when the key comes up.
            if (cancelBack) {
                if (event.getAction() == KeyEvent.ACTION_UP) cancelBack = false;
                return true;
            }
        }
        if (closing) return true;
        if (browsing && hub.showing()) {
            boolean up = event.getAction() == KeyEvent.ACTION_UP;
            if (event.getKeyCode() == KeyEvent.KEYCODE_BACK) { if (up) hub.pop(); return true; }
            if (event.getKeyCode() == KeyEvent.KEYCODE_MENU) { if (up) hub.menuKey(); return true; }
            return super.dispatchKeyEvent(event);
        }
        if (browsing && event.getKeyCode() == KeyEvent.KEYCODE_BACK) {
            if (event.getAction() == KeyEvent.ACTION_UP) {
                browserBack();
            }
            return true;
        }
        if (!active) return super.dispatchKeyEvent(event);
        if (extras.key(event)) return true;
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        boolean first = down && event.getRepeatCount() == 0;
        if (player != null && first && event.getKeyCode() == KeyEvent.KEYCODE_BACK &&
                discPlay != null && discPlay.back(player)) return true;
        if (player != null && (discPlay != null ? discPlay.navigating(player) : source == Player.DVD && player.inDvdMenu())) {
            // Match libvlc_navigate_mode_t while DVD navigation owns the remote.
            int direction = -1;
            switch (event.getKeyCode()) {
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_MEDIA_PLAY:
                case KeyEvent.KEYCODE_ENTER: direction = 0; break;
                case KeyEvent.KEYCODE_DPAD_UP: direction = 1; break;
                case KeyEvent.KEYCODE_DPAD_DOWN: direction = 2; break;
                case KeyEvent.KEYCODE_DPAD_LEFT: direction = 3; break;
                case KeyEvent.KEYCODE_DPAD_RIGHT: direction = 4; break;
            }
            if (direction >= 0) {
                if (first) dvdNavigate(direction);
                return true;
            }
        }
        if (bar != null && player != null && bar.key(event)) { hideAt = SystemClock.uptimeMillis() + app().hideMs(); return true; }
        return (player != null && keys.handle(event)) || playerKey(event);
    }

    private boolean playerKey(KeyEvent event) {
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        boolean first = down && event.getRepeatCount() == 0;
        switch (event.getKeyCode()) {
            case KeyEvent.KEYCODE_MEDIA_NEXT:
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
                if (discPlay == null) return super.dispatchKeyEvent(event);
                if (first) discChapter(event.getKeyCode() == KeyEvent.KEYCODE_MEDIA_NEXT ? 1 : -1);
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT: if (down) seek(-app().jump(1)); return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT: if (down) seek(app().jump(1)); return true;
            case KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK:
            case KeyEvent.KEYCODE_CAPTIONS:
                if (first && player != null) {
                    boolean subs = event.getKeyCode() == KeyEvent.KEYCODE_CAPTIONS;
                    if (subs && player.platformPlayback()) show("Subtitles unavailable in this mode");
                    else tracks(subs);
                }
                return true;
            case KeyEvent.KEYCODE_INFO:
            case KeyEvent.KEYCODE_DPAD_UP:
                if (first) { statsVisible = !statsVisible; statsAt = 0; show(""); }
                return true;
            case KeyEvent.KEYCODE_MENU:
            case KeyEvent.KEYCODE_DPAD_DOWN: if (first && player != null) options(); return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                if (first) { if (controls.isShown()) pause(!paused); else show(""); }
                return true;
            case KeyEvent.KEYCODE_BACK:
                if (first) {
                    if (statsVisible) { statsVisible = false; hideAt = 0; }
                    else if (controls.isShown() && !paused && (current() == null || !current().music)) hideAt = 0;
                    else home("");
                }
                return true;
            default: return super.dispatchKeyEvent(event);
        }
    }

    private void workerClose(Player p, PictureEngine engine) {
        Runnable close = () -> {
            try { p.close(); }
            finally { if (engine != null) engine.gl.close(); }
        };
        if (worker.isShutdown()) close.run();
        else worker.execute(close);
    }

    // Either surface can disappear before onStop. Keep the views and queue for openIfReady.
    private boolean suspendVideo() {
        if (!active || closing || isFinishing() || current() == null || current().music || source != Player.FILE) return false;
        if (returnMs >= 0 && player == null && !opening) return true;
        returnMs = PlaybackPolicy.returnPosition(queuedMs,returnMs >= 0 ? returnMs : restartMs,
                player == null ? 0 : player.timeMs(false));
        restartMs = -1;
        restartPaused = false;
        stop(true);
        paused = advanced = fitReady = false;
        sourceWidth = sourceHeight = 0;
        if (bar != null) { bar.leave(); bar.update(); }
        overlay.setText("Opening…");
        controls.setVisibility(View.VISIBLE);
        return true;
    }

    private void stop() { stop(false); }

    private void stop(boolean suspend) {
        resetProbes();
        Runnable closeEngine = extras.stop();
        preview.clear();
        receiver.stop();
        returningVideo = suspend;
        if (!suspend) { bar = null; returnMs = -1; }
        // Nothing for ten seconds counts as a failed start. Leaving earlier does not.
        if (engineOpen && SystemClock.uptimeMillis() - openedAt > 10000) EngineOptions.failed(this);
        else if (engineOpen) EngineOptions.left(this);
        engineOpen = false;
        if (scenes != null) {
            scenes.player = null;
            scenes.onPause();
            scenes = null;
        }
        if (options != null) { options.dismiss(); options = null; }
        if (settings != null) { settings.dismiss(); settings = null; }
        if (player != null && discPlay != null) discPlay.save(complete || player.state() == 4);
        long now = player == null ? 0 : player.timeMs(false), duration = player == null ? 0 : player.timeMs(true);
        boolean ended = PlaybackPolicy.ended(complete,now,duration);
        if (player != null && current() != null && !current().music && advanced && !Network.valid(pending)) {
            SharedPreferences.Editor edit = positions().edit();
            if (!PlaybackPolicy.resumable(ended,now,duration)) edit.remove("resume:" + pending);
            else edit.putLong("resume:" + pending,now);
            edit.apply();
        }
        if (player != null && current() != null && advanced)
            hub.stopped(current(),now,duration,ended);
        WindowManager.LayoutParams params = getWindow().getAttributes();
        if (params.preferredDisplayModeId != 0) {
            params.preferredDisplayModeId = 0;
            getWindow().setAttributes(params);
        }
        if (!suspend) session.setMetadata(null);
        generation++;
        queuedMs = -1;
        active = suspend;
        opening = false;
        objectChannels = 0;
        main.removeCallbacks(tick);
        liveTv.clear();
        if (timeline != null) timeline.clear();
        session.setPlaybackState(new PlaybackState.Builder()
            .setState(PlaybackState.STATE_STOPPED, 0, 0).build());
        session.setActive(false);
        audio.abandonAudioFocusRequest(focus);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (player != null) {
            workerClose(player,null);
            if (!worker.isShutdown()) worker.execute(() -> main.post(() -> PlayerTools.ended(hub)));
        }
        player = null;
        // A player that was still opening is closed from the main thread, so pass through it once.
        Runnable accessed = hub.accessed();
        if (worker.isShutdown()) accessed.run();
        else worker.execute(() -> main.post(() -> { if (worker.isShutdown()) accessed.run(); else worker.execute(accessed); }));
        // After the player: it still draws into the engine's surface.
        if (worker.isShutdown()) closeEngine.run();
        else worker.execute(closeEngine);
        if (placeholder != null) {
            Surface[] old = placeholder;
            placeholder = null;
            Runnable free = () -> { for (Surface each : old) each.release(); };
            // One hop more, for a player that is still opening.
            worker.execute(() -> main.post(() -> { if (worker.isShutdown()) free.run(); else worker.execute(free); }));
        }
    }
    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        String action = intent.getAction();
        // The launcher icon and the notification only bring the window back. Wait for onResume().
        if (Intent.ACTION_VIEW.equals(action) || Intent.ACTION_SEND.equals(action)) main.post(() -> openIncoming(intent));
    }

    /** A file from another app replaces what plays here instead of stacking a second player. */
    private void openIncoming(Intent intent) {
        if (isDestroyed() || isFinishing() || getIntent() != intent) return;
        if (closing) { main.postDelayed(() -> openIncoming(intent),100); return; }
        if (active || player != null) {
            home("");
            main.post(() -> openIncoming(intent));
            return;
        }
        if (!Incoming.open(hub,intent) && (PROBE_PACKAGE + ".disc").equals(intent.getData() == null ? null : intent.getData().getAuthority()))
            play(intent.getData());
    }

    @Override protected void onResume() { super.onResume(); visible = true; extras.reveal(); RemoteControl.start(host,actions); openIfReady(); }
    @Override protected void onPause() {
        visible = extras.inPip();
        if (!visible && !extras.carriesOn()) pause(true);
        super.onPause();
    }
    @Override protected void onStop() {
        visible = false;
        RemoteControl.stop();
        if (extras.hide(session.getSessionToken())) { super.onStop(); return; }
        // A system file picker opened from here still needs the queue that it returns to.
        if (!suspendVideo() && !(hub.waiting() && player == null && !active) && (pending != null || mounting || virtualDisc != null)) leaveApp();
        super.onStop();
    }
    @Override protected void onDestroy() { extras.destroy(); extras.reveal(); RemoteControl.stop(); audio.unregisterAudioDeviceCallback(routes); main.removeCallbacks(sleep); stop();
        if (discDrive != null) discDrive.cancel();
        closeDisc(takeDisc(),null);
        // Results that are on their way can still queue their own clean-up.
        worker.execute(() -> main.post(worker::shutdown));
        hub.close(); session.release(); super.onDestroy(); }
}
