// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.Activity;
import android.content.*;
import android.os.SystemClock;
import io.github.solosaftis.vlccraft.core.Player;
import java.util.*;

/** One disc playback: start position, menu keys, titles, angles and resume. Main thread only. */
final class DiscSession {
    /** Playback services of the TV activity. */
    interface Host {
        void restart(DiscSession next);
        void show(String message);
        void choose(String title, String[] rows, java.util.function.IntConsumer action);
    }

    static final int MOVIE = -1, MENU = -2;
    /** A chapter value that ignores the saved position. */
    static final int FROM_START = -1;
    private static final String PREROLL = "preroll";
    private static final int[] PREROLLS = {0, 3000, 10000};
    private static final int FIND = 0, POSITION = 1, TRACKS = 2, PLAYING = 3;

    final Disc disc;
    final boolean menus;
    private final Activity activity;
    private final Host host;
    private final int target;
    private int chapter;
    private long start = -1;
    private int angle = 1, audio = -1, subtitle = -2;
    private int picked = -1, pickedSubtitle = -2;
    private boolean fresh;

    private int step = FIND, requested = -1;
    private long since, savedAt, asked;
    private String[] rows = new String[0];
    private int current = -1, key = -1;
    private long now, length;
    private boolean popup, adopted;

    private DiscSession(Activity activity, Host host, Disc disc, int target) {
        this.activity = activity;
        this.host = host;
        this.disc = disc;
        this.target = target;
        menus = target == MENU;
    }

    /** MOVIE, MENU or a title key. A title continues where it stopped unless a chapter is given. */
    static DiscSession start(Activity activity, Host host, Disc disc, int target, int chapter) {
        DiscSession session = new DiscSession(activity, host, disc, target);
        session.chapter = Math.max(0, chapter);
        session.fresh = chapter == FROM_START;
        return session;
    }

    /** The last title with its position, tracks and angle. Null without a saved position. */
    static DiscSession resume(Activity activity, Host host, Disc disc) {
        String[] last = last(activity, disc);
        if (last == null) return null;
        DiscSession session = new DiscSession(activity, host, disc, Integer.parseInt(last[0]));
        session.start = Long.parseLong(last[1]);
        session.audio = Integer.parseInt(last[3]);
        session.subtitle = Integer.parseInt(last[4]);
        session.angle = Integer.parseInt(last[5]);
        return session;
    }

    private static SharedPreferences positions(Context c) { return c.getSharedPreferences("positions", Context.MODE_PRIVATE); }
    // Clearing the playback history removes every key with the resume prefix.
    private static String place(Disc disc) { return "resume:disc:" + disc.info.id; }

    private static String[] last(Context c, Disc disc) {
        if (disc.info == null) return null;
        String[] f = positions(c).getString(place(disc), "").split("\\|");
        if (f.length != 6) return null;
        for (String value : f) if (!value.matches("-?[0-9]{1,18}")) return null;
        return f;
    }

    static long saved(Context c, Disc disc, int key) {
        return disc.info == null ? 0 : positions(c).getLong(place(disc) + ":" + key, 0);
    }

    static String resumeLabel(Context c, Disc disc) {
        String[] last = last(c, disc);
        if (last == null) return null;
        DiscInfo.Title title = disc.info.title(Integer.parseInt(last[0]));
        String name = title == null ? "" : disc.info.titles.size() > 1 ? disc.info.display(title) + "  ·  " : "";
        return "Resume  ·  " + name + DiscInfo.clock(Long.parseLong(last[1]));
    }

    static int preroll(Context c) {
        int value = c.getSharedPreferences("disc", Context.MODE_PRIVATE).getInt(PREROLL, 3000);
        return value == 0 || value == 10000 ? value : 3000;
    }

    static String prerollLabel(Context c) {
        int value = preroll(c);
        return value == 0 ? "Standard" : value / 1000 + " seconds";
    }

    static void choosePreroll(Activity a, Runnable changed) {
        String[] labels = {"Standard disc buffer", "3 seconds for HD Blu-ray movies", "10 seconds for slow drives"};
        int selected = Arrays.binarySearch(PREROLLS, preroll(a));
        labels[selected] = "✓  " + labels[selected];
        Panel.showAt(a, "Buffer before direct playback", labels, selected, i -> {
            a.getSharedPreferences("disc", Context.MODE_PRIVATE).edit().putInt(PREROLL, PREROLLS[i]).apply();
            changed.run();
        });
    }

    int kind() { return disc.info.bluray ? Player.BLURAY : menus ? Player.DVD : Player.DVD_FEATURE; }

    /** VLC options for this item. */
    List<String> arguments() {
        List<String> args = new ArrayList<>();
        String language = activity.getResources().getConfiguration().getLocales().get(0).getLanguage();
        if (language.matches("[a-z]{2,3}")) args.add("--menu-language=" + language);
        int preroll = preroll(activity);
        if (disc.info.bluray) {
            if (menus) args.add("--bluray-menu");
            else if (preroll > 0) args.add("--bluray-hd-caching=" + preroll);
            if (angle > 1 && Player.discControls()) args.add("--bluray-angle=" + angle);
        } else if (angle > 1) args.add("--dvdnav-angle=" + angle);
        if (!menus && preroll == 10000) args.add("--disc-caching=" + preroll);
        return args;
    }

    private int flags(int index) {
        return index < 0 || index >= rows.length ? 0 : Integer.parseInt(rows[index].substring(0, rows[index].indexOf('\t')));
    }

    /** Titles started from an authored menu carry no playlist name. Match a unique running time. */
    private int identify(int index) {
        if (index < 0 || index >= rows.length) return -1;
        int found = DiscInfo.key(rows[index], index, disc.info.bluray);
        if (found >= 0 || !disc.info.bluray || flags(index) != 0 || length <= 0) return found;
        for (DiscInfo.Title title : disc.info.titles) {
            if (Math.abs(title.ms - length) > 500) continue;
            if (found >= 0) return -1;
            found = title.key;
        }
        return found;
    }

    private int index(int wanted) {
        for (int i = 0; i < rows.length; i++)
            if (DiscInfo.key(rows[i], i, disc.info.bluray) == wanted) return i;
        return -1;
    }

    private int longest() {
        int best = -1;
        long ms = 0;
        for (DiscInfo.Title title : DiscInfo.playerTitles(rows, disc.info.bluray))
            if (title.ms > ms) { best = title.key; ms = title.ms; }
        return best;
    }

    boolean endedTitle(Player player) {
        return key >= 0 && step >= TRACKS && PlaybackPolicy.titleEnded(current,player.title(),now,length);
    }

    void tick(Player player, int state) {
        if (state != 2 && state != 3) return;
        now = player.timeMs(false);
        length = player.timeMs(true);
        current = player.title();
        if (rows.length == 0 || SystemClock.uptimeMillis() - since > 1500 || step == FIND) {
            rows = player.titles();
            since = SystemClock.uptimeMillis();
        }
        if (rows.length == 0) return;
        int before = key;
        key = identify(current);
        if (key != before) popup = false;
        if (!adopted) {
            adopted = true;
            disc.adopt(activity, DiscInfo.playerTitles(rows, disc.info.bluray));
        }
        switch (step) {
            case FIND: find(player); break;
            case POSITION: position(player); break;
            case TRACKS: tracks(player); break;
            default:
        }
        if (step >= TRACKS && SystemClock.uptimeMillis() - savedAt > 15000) save(false);
    }

    private void find(Player player) {
        if (menus) { step = PLAYING; return; }
        int wanted = target;
        if (target == MOVIE) {
            // The Blu-ray module already opened the edition that the page calls the main feature.
            if (disc.info.bluray) { if (key >= 0) step = POSITION; return; }
            DiscInfo.Title feature = disc.info.feature();
            wanted = feature == null ? longest() : feature.key;
        }
        if (key == wanted && (requested < 0 || current == requested)) { step = POSITION; return; }
        int index = index(wanted);
        if (index < 0) { step = PLAYING; host.show("This title is not available on the disc"); return; }
        if (requested == index) return;
        requested = index;
        asked = SystemClock.uptimeMillis();
        player.setTitle(index);
    }

    private void position(Player player) {
        // The disc can refuse a title and stay where it is.
        if (requested >= 0 && current != requested && SystemClock.uptimeMillis() - asked > 10000) step = PLAYING;
        if (length <= 0 || now <= 0 || key < 0 || requested >= 0 && current != requested) return;
        step = audio >= 0 || subtitle > -2 ? TRACKS : PLAYING;
        if (chapter > 0) { player.setChapter(chapter); return; }
        long at = start >= 0 ? start : fresh ? 0 : saved(activity, disc, key);
        if ((fresh ? at > 0 : at >= 5000 && at < length - 5000) && player.seekToMs(at)) host.show("Resumed at " + DiscInfo.clock(at));
    }

    private void tracks(Player player) {
        // Disc streams appear as they are read. Keep the disc's own choice if one never shows up.
        boolean waiting = false;
        if (audio >= 0) {
            if (player.tracks(false).length > audio) { player.selectTrack(false, audio); picked = audio; audio = -1; }
            else waiting = true;
        }
        if (subtitle >= -1) {
            if (subtitle == -1 || player.tracks(true).length > subtitle) {
                player.selectTrack(true, subtitle);
                pickedSubtitle = subtitle;
                subtitle = -2;
            } else waiting = true;
        }
        if (!waiting || now > (start >= 0 ? start : 0) + 20000) step = PLAYING;
    }

    int playingTitle() { return step >= POSITION ? key : -1; }

    /** Use page order, even when the player enumerates playlists differently. */
    DiscSession repeat(int mode, long at) {
        if (key < 0 || step < TRACKS) return null;
        List<DiscInfo.Title> titles = disc.info.titles.isEmpty() ?
                DiscInfo.playerTitles(rows,disc.info.bluray) : disc.info.titles;
        int[] page = new int[titles.size()];
        for (int i = 0; i < page.length; i++) page[i] = titles.get(i).key;
        int wanted = PlaybackPolicy.repeatTitle(mode,key,page);
        DiscSession next = start(activity,host,disc,wanted,FROM_START);
        if (wanted == key) {
            next.start = at;
            next.angle = angle;
            next.audio = picked;
            next.subtitle = pickedSubtitle;
        }
        return next;
    }

    /** Remember a manual choice for the next resume. */
    void picked(boolean subtitles, int index) {
        if (subtitles) { pickedSubtitle = index; subtitle = -2; }
        else { picked = index; audio = -1; }
    }

    void save(boolean complete) {
        savedAt = SystemClock.uptimeMillis();
        if (key < 0 || length < 60000 || now < 0 || step < TRACKS) return;
        SharedPreferences.Editor edit = positions(activity).edit();
        String place = place(disc);
        if (complete || now >= length - 5000) {
            edit.remove(place + ":" + key);
            String[] last = last(activity, disc);
            if (last != null && Integer.parseInt(last[0]) == key) edit.remove(place);
        } else if (now >= 5000) {
            edit.putLong(place + ":" + key, now);
            edit.putString(place, key + "|" + now + "|" + length + "|" + picked + "|" + pickedSubtitle + "|" + angle);
        }
        edit.apply();
    }

    /** Whether the remote belongs to the disc: a menu, a popup menu or an interactive title. */
    boolean navigating(Player player) {
        if (!disc.info.bluray) return player.inDvdMenu();
        if (!menus) return false;
        int visible = player.menuVisible();
        if (visible == 1 || popup) return true;
        return (current == 0 || flags(current) != 0) && player.timeMs(true) < 600000;
    }

    /** Back closes a popup menu before it leaves playback. */
    boolean back(Player player) {
        boolean open = popup || menus && disc.info.bluray && current > 0 && player.menuVisible() == 1;
        if (!open) return false;
        player.navigate(5);
        popup = false;
        return true;
    }

    /** A selection in a popup menu usually closes it. Only older engines need this guess. */
    void activated(Player player) { if (player.menuVisible() < 0) popup = false; }

    boolean step(Player player, int delta) {
        if (navigating(player)) return false;
        int count = player.chapters().length, next = player.chapter() + delta;
        if (next < 0 || next >= count) return false;
        player.setChapter(next);
        host.show("Chapter " + (next + 1) + " / " + count);
        return true;
    }

    String title() {
        DiscInfo.Title title = disc.info.title(key);
        return title == null ? disc.title() : disc.title() + "  ·  " + disc.info.display(title);
    }

    private void choose(Player player, int wanted) {
        save(false);
        int index = index(wanted);
        if (index < 0) return;
        fresh = false;
        start = -1;
        chapter = 0;
        audio = -1;
        subtitle = -2;
        requested = index;
        asked = SystemClock.uptimeMillis();
        step = POSITION;
        player.setTitle(index);
        // Position waits until the player reports the new title.
        key = -1;
    }

    void menu(Player player, Map<String, Runnable> menu) {
        DiscInfo info = disc.info;
        if (info.menu == DiscInfo.MENU) menu.put("Disc menu", () -> {
            popup = false;
            if (menus || !info.bluray) {
                save(false);
                key = -1; // Explicit navigation is never a natural title end.
                player.topMenu();
            }
            else { save(false); host.restart(start(activity, host, disc, MENU, 0)); }
        });
        if (menus && info.bluray && current > 0) menu.put("Popup menu", () -> {
            player.navigate(5);
            popup = player.menuVisible() < 0;
            if (popup) host.show("Back closes the popup menu");
        });
        List<DiscInfo.Title> titles = info.titles.isEmpty() ? DiscInfo.playerTitles(rows, info.bluray) : info.titles;
        if (titles.size() > 1) menu.put("Titles and episodes   " + titles.size(), () ->
            host.choose("Titles", DiscPage.rows(activity, disc, titles, key), i -> choose(player, titles.get(i).key)));
        DiscInfo.Title title = info.title(key);
        if (title != null && title.angles > 1 && (!info.bluray || Player.discControls()))
            menu.put("Angle   " + angle + " / " + title.angles, () -> {
                String[] labels = new String[title.angles];
                for (int i = 0; i < labels.length; i++) labels[i] = (i + 1 == angle ? "✓  " : "") + "Angle " + (i + 1);
                host.choose("Camera angle", labels, i -> {
                    DiscSession next = start(activity, host, disc, title.key, 0);
                    next.start = now;
                    next.angle = i + 1;
                    next.audio = picked;
                    next.subtitle = pickedSubtitle;
                    host.restart(next);
                });
            });
    }
}
