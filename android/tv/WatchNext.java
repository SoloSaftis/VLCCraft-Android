// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.content.*;
import android.content.pm.PackageManager;
import android.media.tv.TvContract;
import android.net.Uri;
import java.util.concurrent.*;

/** The launcher's Watch Next row. Only files that VLCCraft itself keeps in its history. */
final class WatchNext {
    static final String RESUME = "vlccraft.resume", TITLE = "vlccraft.title";
    private static final ExecutorService worker = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "VLCCraft watch next"); t.setDaemon(true); return t; });
    private WatchNext() {}

    private static SharedPreferences store(Context c) { return c.getSharedPreferences("watch_next", Context.MODE_PRIVATE); }
    static boolean supported(Context c) { return c.getPackageManager().hasSystemFeature(PackageManager.FEATURE_LEANBACK); }
    static boolean on(Context c) { return c.getSharedPreferences("hub", Context.MODE_PRIVATE).getBoolean("watchNext", true); }

    static void set(Context c, boolean on) {
        c.getSharedPreferences("hub", Context.MODE_PRIVATE).edit().putBoolean("watchNext", on).apply();
        if (!on) clear(c);
    }

    static void clear(Context c) {
        Context app = c.getApplicationContext();
        worker.execute(() -> { for (String uri : store(app).getAll().keySet()) remove(app, uri); });
    }

    static void forget(Context c, String uri) {
        Context app = c.getApplicationContext();
        worker.execute(() -> remove(app, uri));
    }

    private static void remove(Context c, String uri) {
        long row = store(c).getLong(uri, -1);
        if (row < 0) return;
        try { c.getContentResolver().delete(TvContract.buildWatchNextProgramUri(row), null, null); }
        catch (RuntimeException unavailable) { return; } // Keep the row ID for a later retry.
        store(c).edit().remove(uri).apply();
    }

    /** position 0 removes the program. */
    static void update(Context c, Library.Entry e, long position, long duration) {
        String uri = e.uri.toString();
        if (!supported(c) || !Tracks.persistent(uri)) return;
        Context app = c.getApplicationContext();
        boolean show = AppSettings.of(c).history() && on(c) && position >= 5000 && duration > 0;
        worker.execute(() -> {
            if (!show || !AppSettings.of(app).history() || !on(app)) { remove(app, uri); return; }
            Intent open = new Intent(Intent.ACTION_VIEW).setClass(app, TV.class).putExtra(RESUME, uri).putExtra(TITLE, e.title);
            ContentValues v = new ContentValues();
            v.put(TvContract.WatchNextPrograms.COLUMN_TYPE, TvContract.WatchNextPrograms.TYPE_MOVIE);
            v.put(TvContract.WatchNextPrograms.COLUMN_WATCH_NEXT_TYPE, TvContract.WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE);
            v.put(TvContract.WatchNextPrograms.COLUMN_TITLE, e.title);
            v.put(TvContract.WatchNextPrograms.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS, System.currentTimeMillis());
            v.put(TvContract.WatchNextPrograms.COLUMN_LAST_PLAYBACK_POSITION_MILLIS, (int) Math.min(Integer.MAX_VALUE, position));
            v.put(TvContract.WatchNextPrograms.COLUMN_DURATION_MILLIS, (int) Math.min(Integer.MAX_VALUE, duration));
            v.put(TvContract.WatchNextPrograms.COLUMN_INTENT_URI, open.toUri(Intent.URI_INTENT_SCHEME));
            v.put(TvContract.WatchNextPrograms.COLUMN_POSTER_ART_URI, ContentResolver.SCHEME_ANDROID_RESOURCE + "://" + app.getPackageName() + "/" + R.drawable.banner);
            v.put(TvContract.WatchNextPrograms.COLUMN_POSTER_ART_ASPECT_RATIO, TvContract.WatchNextPrograms.ASPECT_RATIO_16_9);
            try {
                long row = store(app).getLong(uri, -1);
                // The user can remove a program on the launcher. Then the update changes nothing.
                if (row >= 0 && app.getContentResolver().update(TvContract.buildWatchNextProgramUri(row), v, null, null) > 0) return;
                Uri made = app.getContentResolver().insert(TvContract.WatchNextPrograms.CONTENT_URI, v);
                if (made != null) store(app).edit().putLong(uri, ContentUris.parseId(made)).apply();
            } catch (RuntimeException unavailable) {
                android.util.Log.w("VLCCraft", "Watch Next unavailable: " + unavailable.getClass().getSimpleName());
            }
        });
    }
}
