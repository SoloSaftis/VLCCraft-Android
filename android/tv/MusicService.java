// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.app.*;
import android.content.Context;
import android.content.Intent;
import android.media.session.MediaSession;
import android.os.Build;
import android.os.IBinder;

/** Keeps the process alive while music plays behind another app. Playback itself stays in TV. */
public final class MusicService extends Service {
    private static final String CHANNEL = "music";
    private static MediaSession.Token token;
    private static String title = "";
    private static MusicService running;

    static void start(Context c, MediaSession.Token session, String name) {
        token = session;
        title = name;
        c.startForegroundService(new Intent(c, MusicService.class));
    }
    /** The next song in the queue. The service itself keeps running. */
    static void retitle(Context c, String name) {
        title = name;
        if (running != null) c.getSystemService(NotificationManager.class).notify(1, running.notification());
    }
    static void stop(Context c) { c.stopService(new Intent(c, MusicService.class)); }

    @Override public int onStartCommand(Intent intent, int flags, int id) {
        getSystemService(NotificationManager.class).createNotificationChannel(
            new NotificationChannel(CHANNEL, "Music playback", NotificationManager.IMPORTANCE_LOW));
        running = this;
        Notification n = notification();
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        else startForeground(1, n);
        return START_NOT_STICKY;
    }
    private Notification notification() {
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, TV.class)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(title).setContentText("VLCCraft").setContentIntent(open).setOngoing(true)
            .setStyle(new Notification.MediaStyle().setMediaSession(token)).build();
    }
    @Override public void onDestroy() { running = null; super.onDestroy(); }
    @Override public void onTaskRemoved(Intent root) { stopSelf(); }
    @Override public IBinder onBind(Intent intent) { return null; }
}
