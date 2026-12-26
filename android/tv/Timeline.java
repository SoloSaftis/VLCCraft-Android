// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.widget.ProgressBar;
import android.net.Uri;
import io.github.solosaftis.vlccraft.core.Player;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.LongConsumer;
import java.util.function.LongSupplier;

/** Playback progress with chapter starts and the A–B loop marked. */
final class Timeline extends ProgressBar {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private long[] chapters = new long[0];
    private long duration, loopA = -1, loopB = -1;

    private final TimelineReader wave = new TimelineReader(this,false);
    private final TimelineReader subs = new TimelineReader(this,true);
    private final Uri media;
    private final boolean peaks, times;
    private long position, delay;
    private int zoom = 1;

    Timeline(Context context, Uri media, boolean music) {
        super(context, null, android.R.attr.progressBarStyleHorizontal);
        this.media = media;
        AppSettings settings = AppSettings.of(context);
        peaks = music || settings.waveform();
        times = settings.subtitleTimes();
    }

    int heightDp() { return peaks || times ? 34 : 17; }

    void clear() { wave.clear(); subs.clear(); }

    void update(Player player, long now, long shift) {
        if (player.platformPlayback() || duration <= 0 || media == null) return;
        position = Math.max(0,Math.min(duration,now));
        delay = shift;
        subs.update(player,media,duration,times);
        if (subs.pending() || subs.data != null) {
            wave.clear();
            invalidate();
        } else {
            zoom = 1;
            wave.update(player,media,duration,peaks);
        }
    }

    void menu(Map<String,Runnable> menu, Consumer<String> show, LongConsumer seek, LongSupplier time) {
        int[] cues = subs.data;
        if (cues == null) return;
        if (duration / zoom > 2000)
            menu.put("Zoom in on subtitle times", () -> zoom(zoom * 2,show));
        if (zoom > 1) menu.put("Zoom out on subtitle times", () -> zoom(zoom / 2,show));
        subtitleAction(menu,"Next subtitle",true,seek,time);
        subtitleAction(menu,"Previous subtitle",false,seek,time);
    }

    private void subtitleAction(Map<String,Runnable> menu, String label, boolean next,
                                LongConsumer seek, LongSupplier time) {
        if (TimelineData.destination(subs.data,time.getAsLong(),delay,duration,next) < 0) return;
        menu.put(label, () -> {
            long target = TimelineData.destination(subs.data,time.getAsLong(),delay,duration,next);
            if (target >= 0) seek.accept(target);
        });
    }

    private void zoom(int factor, Consumer<String> show) {
        zoom = factor;
        invalidate();
        show.accept("Subtitle times  " + zoom + "×");
    }

    private void drawWave(Canvas canvas, float d, float mid) {
        int[] data = wave.data;
        float width = place(duration) - place(0);
        int bars = Math.min(data.length,(int)(width / (4*d)));
        for (int i = 0; i < bars; ++i) {
            float x = place(0) + i * width / bars;
            float peak = TimelineData.bar(data,i,bars);
            if (peak < 0) continue;
            float h = d * (1 + 13 * peak);
            paint.setColor(x < place(position) ? Theme.p.accent : Theme.p.muted);
            canvas.drawRect(x,mid-h,x+3*d,mid+h,paint);
        }
        paint.setColor(Theme.p.text);
        canvas.drawRect(place(position)-d,mid-15*d,place(position)+d,mid+15*d,paint);
    }

    private void drawTimes(Canvas canvas, float d) {
        int[] data = subs.data;
        long span = Math.min(duration,Math.max(2000,duration / zoom));
        long left = TimelineData.left(duration,position,span);
        long first = left - delay;
        float x = place(0), width = place(duration) - x;
        paint.setColor(Theme.p.border);
        canvas.drawRect(x,d,x+width,10*d,paint);
        float drawn = -1;
        for (int i = TimelineData.first(data,first); i < data.length && data[i] < first+span; i += 2) {
            float start = x + width * Math.max(0,data[i]-first) / span;
            float end = x + width * Math.min(span,data[i+1]-first) / span;
            boolean active = data[i] + delay <= position && data[i+1] + delay > position;
            if (!active && end <= drawn) continue;
            drawn = Math.max(start+1,end);
            paint.setColor(active ? Theme.p.accent : (Theme.p.light ? 0xff1a56b0 : 0xff62c7ff));
            canvas.drawRect(start,d,Math.max(start+1,end-d),10*d,paint);
        }
        float cursor = x + width * (position-left) / span;
        paint.setColor(Theme.p.text);
        canvas.drawRect(cursor-d,0,cursor+d,12*d,paint);
    }

    void marks(long[] starts, long length, long a, long b) {
        if (duration == length && loopA == a && loopB == b && java.util.Arrays.equals(chapters, starts)) return;
        chapters = starts; duration = length; loopA = a; loopB = b;
        invalidate();
    }

    /** Chapter containing a time, or -1. */
    static int chapterAt(long[] starts, long ms) {
        int found = -1;
        for (int i = 0; i < starts.length && starts[i] <= ms; i++) found = i;
        return found;
    }

    private float place(long ms) {
        return getPaddingLeft() + (getWidth() - getPaddingLeft() - getPaddingRight()) * (float)Math.min(1, ms / (double)duration);
    }

    @Override protected synchronized void onDraw(Canvas canvas) {
        if (duration <= 0 || wave.data == null || subs.data != null) super.onDraw(canvas);
        if (duration <= 0) return;
        float d = getResources().getDisplayMetrics().density, mid = getHeight() / 2f;
        if (subs.data != null) drawTimes(canvas,d);
        else if (wave.data != null) drawWave(canvas,d,mid);
        if (loopA >= 0) {
            paint.setColor(Theme.p.accent);
            float end = loopB > loopA ? place(loopB) : place(loopA) + 2 * d;
            canvas.drawRect(place(loopA), mid - 5 * d, end, mid - 3 * d, paint);
        }
        paint.setColor(Theme.p.text);
        for (long start : chapters)
            if (start > 0 && start < duration) {
                float x = place(start);
                canvas.drawRect(x - d, mid - 4 * d, x + d, mid + 4 * d, paint);
            }
    }
}
