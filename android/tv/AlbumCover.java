// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.SweepGradient;

/** A locally drawn record sleeve for tracks without embedded artwork. */
final class AlbumCover {
    private AlbumCover() {}

    /** Owns all drawing state locally. The caller owns the returned bitmap. */
    static Bitmap fallback(Context c) {
        try {
            Bitmap cover = Bitmap.createBitmap(640, 640, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(cover);
            canvas.scale(1.25f, 1.25f);
            canvas.translate(256, 256);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            sleeve(canvas, p);
            vinyl(canvas, p);
            label(canvas, p, BitmapFactory.decodeResource(c.getResources(), R.drawable.tiger));
            return cover;
        } catch (OutOfMemoryError unavailable) {
            // Artwork is optional. Keep the audio session alive under memory pressure.
            return null;
        }
    }

    private static void sleeve(Canvas canvas, Paint p) {
        p.setShader(new LinearGradient(-230, -256, 205, 256,
            new int[]{0xffffb158, 0xfff27620, 0xffba3d0c}, null, Shader.TileMode.CLAMP));
        canvas.drawRoundRect(-256, -256, 256, 256, 28, 28, p);
        p.setShader(null);
        Path clip = new Path();
        clip.addRoundRect(-256, -256, 256, 256, 28, 28, Path.Direction.CW);
        canvas.save();
        canvas.clipPath(clip);
        canvas.rotate(-26);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(3);
        Path wave = new Path();
        for (int i = -15; i <= 15; i++) {
            float y = i * 18f;
            wave.rewind();
            wave.moveTo(-370, y + 60);
            wave.cubicTo(-210, y - 225, -110, y + 155, 0, y);
            wave.cubicTo(110, y - 155, 210, y + 225, 370, y - 60);
            p.setColor(i < 0 ? 0x55fff0ba : 0x55ffba58);
            canvas.drawPath(wave, p);
        }
        canvas.restore();
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xffffffff);
        p.setShader(new RadialGradient(1, 11, 244,
            new int[]{0x9b310d03, 0x81310d03, 0x00310d03},
            new float[]{0, .85f, 1}, Shader.TileMode.CLAMP));
        canvas.drawCircle(1, 11, 244, p);
        p.setShader(null);
    }

    private static void vinyl(Canvas canvas, Paint p) {
        p.setColor(0xff08090b);
        canvas.drawCircle(0, 0, 220, p);
        // Opposing highlights follow the radial grain of the record.
        p.setShader(new SweepGradient(0, 0, new int[]{
            0xff141419, 0xff303138, 0xff63616a, 0xff26272d, 0xff111216,
            0xff141419, 0xff33343a, 0xff77747a, 0xff2a2b32, 0xff111216, 0xff141419
        }, new float[]{0, .085f, .13f, .19f, .31f, .5f, .585f, .63f, .69f, .81f, 1}));
        canvas.drawCircle(0, 0, 216, p);
        p.setShader(null);
        p.setStyle(Paint.Style.STROKE);
        for (int r = 120; r < 216; r += 3) {
            p.setColor(r % 24 == 0 ? 0xbb050608 : 0x77050608);
            p.setStrokeWidth(r % 24 == 0 ? 2.5f : 1.25f);
            canvas.drawCircle(0, 0, r, p);
        }
        p.setColor(0x65ffe2b8);
        p.setStrokeWidth(1.5f);
        canvas.drawArc(-218, -218, 218, 218, 189, 104, false, p);
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xff0e0e12);
        canvas.drawCircle(0, 0, 116, p);
    }

    private static void label(Canvas canvas, Paint p, Bitmap tiger) {
        p.setColor(0xffffbd6b);
        canvas.drawCircle(0, 0, 105, p);
        p.setColor(tiger == null ? 0xffff8900 : tiger.getPixel(tiger.getWidth() / 2, tiger.getHeight() / 8));
        canvas.drawCircle(0, 0, 102, p);
        if (tiger == null) return;
        Path edge = new Path();
        edge.addCircle(0, 0, 101, Path.Direction.CW);
        canvas.save();
        canvas.clipPath(edge);
        canvas.drawBitmap(tiger, null, new RectF(-95, -95, 95, 95), p);
        canvas.restore();
    }
}
