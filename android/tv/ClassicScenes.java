// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

/** Reactive meters for the shared GL canvas. No per-frame heap allocation. */
final class ClassicScenes {
    private ClassicScenes() {}
    private static final float TAU = (float)(2 * Math.PI);
    private static final int[] DIGITS = {119, 36, 93, 109, 46, 107, 123, 37, 127, 111};

    static void draw(GpuCanvas g, String id, float[] a, float time) {
        switch (id) {
            case "vuMeter":
                g.gradient(0xff1e2128, 0xff08090d);
                dial(g, 502, a[24], false);
                dial(g, 1418, a[25], true);
                break;
            case "scope": scope(g, a, time); break;
            case "spectrometer": radial(g, a, time); break;
            default: spectrum(g, a); break;
        }
    }

    private static float unit(float value) {
        return Math.min(1f, Math.max(0f, value));
    }

    private static int tint(int a, int b, float t) {
        float s = 1 - t;
        return 0xff000000 | ((int)(((a >> 16) & 255)*s + ((b >> 16) & 255)*t) << 16)
            | ((int)(((a >> 8) & 255)*s + ((b >> 8) & 255)*t) << 8)
            | (int)((a & 255)*s + (b & 255)*t);
    }

    private static float band(float[] a, float position) {
        float x = unit(position) * 23;
        int index = (int)x;
        float t = x - index;
        return unit(a[index] + (a[Math.min(index+1,23)] - a[index])*t);
    }

    private static void digit(GpuCanvas g, int n, float x, float y, int ink) {
        int mask = DIGITS[n];
        if ((mask & 1) != 0) g.rect(x-6,y-10,x+6,y-7,ink);
        if ((mask & 2) != 0) g.rect(x-6,y-10,x-3,y,ink);
        if ((mask & 4) != 0) g.rect(x+3,y-10,x+6,y,ink);
        if ((mask & 8) != 0) g.rect(x-6,y-1.5f,x+6,y+1.5f,ink);
        if ((mask & 16) != 0) g.rect(x-6,y,x-3,y+10,ink);
        if ((mask & 32) != 0) g.rect(x+3,y,x+6,y+10,ink);
        if ((mask & 64) != 0) g.rect(x-6,y+7,x+6,y+10,ink);
    }

    private static void dial(GpuCanvas g, float x, float peak, boolean right) {
        // Recessed amber glass, with a logarithmic peak scale from -48 to 0 dBFS.
        g.rect(x-426,249,x+426,848,0xff07090a);
        g.rect(x-422,251,x+422,830,0xff505058);
        g.rect(x-420,254,x+420,830,0xff202129);
        g.rect(x-399,277,x+399,758,0xff090a0b);
        for (int i=0; i<80; i++) {
            float f = i / 79f;
            int face = tint(0xfff1a24a,0xffffe3a9,(float)Math.sin(f*3.14159));
            g.rect(x-390,286+i*5.8f,x+390,286+(i+1)*5.8f,face);
        }
        final float cy = 711;
        final int black = 0xff2a1b19;
        for (int i=0; i<=96; i++) {
            float angle = (i-48) * .021f;
            float dx = (float)Math.sin(angle), dy = -(float)Math.cos(angle);
            boolean major = i % 12 == 0;
            int ink = i >= 84 ? 0xffbc3018 : black;
            float r = major ? 314 : i%2 == 0 ? 331 : 342;
            g.line(x+dx*r,cy+dy*r,x+dx*351,cy+dy*351,major ? 5 : 2,ink);
            g.line(x+dx*359,cy+dy*359,x+dx*368,cy+dy*368,9,ink);
            if (major) {
                int value = 48 - i/2;
                float tx = x + dx*285, ty = cy + dy*285;
                if (value > 0) {
                    float minus = tx - (value >= 10 ? 19 : 11);
                    g.rect(minus-4,ty-1.5f,minus+4,ty+1.5f,ink);
                    if (value >= 10) digit(g,value/10,tx-5,ty,ink);
                }
                digit(g,value%10,tx+(value >= 10 ? 10 : value > 0 ? 4 : 0),ty,ink);
            }
        }
        // Engraved channel marks.
        g.rect(x-14,550,x-8,593,black);
        if (right) {
            g.rect(x-14,550,x+11,556,black);
            g.rect(x+6,550,x+12,574,black);
            g.rect(x-14,568,x+11,574,black);
            g.line(x-2,572,x+13,592,6,black);
        } else g.rect(x-14,587,x+14,593,black);
        float db = 20f*(float)Math.log10(Math.max(.00398f, unit(peak)));
        float angle = (1+db/24f)*1.008f;
        float nx = x + 377*(float)Math.sin(angle), ny = cy - 377*(float)Math.cos(angle);
        g.line(x+7,cy,nx+7,ny+6,8,0x3926100c);
        g.line(x,cy,nx,ny,6,0xff8c1d0c);
        g.line(x,cy,nx,ny,2,0xfff4401d);
        g.circle(x,cy,30,0xff2a2021);
        g.circle(x,cy,20,0xff594a43);
        g.circle(x,cy,13,0xff161719);
        for (int i=0;i<40;i++) {
            float left = x-359+18*i;
            boolean lit = unit(1+db/48f) > i/40f;
            g.rect(left,783,left+14,799,lit ? (i>=35 ? 0xffff4b30 : 0xffffac45) : 0xff37353a);
        }
    }

    private static void scope(GpuCanvas g, float[] a, float time) {
        g.gradient(0xff071b20,0xff031015);
        for (int i=-10; i<=10; i++) {
            float x = 960 + i*84;
            g.line(x,120,x,960,i==0 ? 3 : 1.5f,i==0 ? 0xff27736d : 0xff184146);
        }
        for (int i=-5; i<=5; i++) {
            float y = 540 + i*84;
            g.line(120,y,1800,y,i==0 ? 3 : 1.5f,i==0 ? 0xff27736d : 0xff184146);
        }
        for (int i=-50;i<=50;i++) {
            float x = 960 + i*16.8f;
            g.line(x,534,x,546,2,0xff398781);
        }
        // Interpolate sample points, preserving every original peak.
        for (int layer=0;layer<3;layer++) {
            float sy = 540 - a[26]*385, sx = 120;
            float width = layer == 0 ? 30 : layer == 1 ? 13 : 4;
            int color = layer == 0 ? 0x1421ffc8 : layer == 1 ? 0x5039ffce : 0xff9affdf;
            for (int i=0;i<63;i++) {
                float p = a[26+Math.max(0,i-1)], q = a[26+i];
                float r = a[27+i], s = a[26+Math.min(63,i+2)];
                for (int j=1;j<=4;j++) {
                    float t = .25f*j;
                    float level = q + .5f*t*((r-p)+t*((2*p-5*q+4*r-s)+t*(3*q-3*r+s-p)));
                    float y = 540 - Math.max(-1,Math.min(1,level))*385;
                    float x = 120+(i+t)*(1680f/63);
                    g.line(sx,sy,x,y,width,color);
                    sx=x;
                    sy=y;
                }
            }
        }
        float trace = (time*.35f % 1f)*63;
        int index = Math.min(62,(int)trace);
        float y = 540 - 385*(a[26+index] + (a[27+index]-a[26+index])*(trace-index));
        float x = 120+trace*(1680f/63);
        g.circle(x,y,25,0x285bffd4);
        g.circle(x,y,10,0xffecfff3);
    }

    private static void spectrum(GpuCanvas g, float[] a) {
        g.gradient(0xff17122e,0xff060819);
        for (int i=0;i<48;i++) {
            float f = i/47f, x = 99 + i*36;
            int base = f < .5f ? tint(0xff26dac7,0xff8781ff,f*2)
                              : tint(0xff8781ff,0xffff5873,f*2-1);
            float level = 25*band(a,f);
            for (int j=0;j<25;j++) {
                float y = 844 - j*28;
                int color = tint(base,0xffffde93,j*.026f);
                g.rect(x,y-23,x+30,y,0x10ffffff);
                float fill = unit(level-j);
                if (fill > 0) {
                    g.rect(x,y-23*fill,x+30,y,color);
                    if (j < 7) {
                        float top = 866+j*19;
                        g.rect(x,top,x+30,top+15*fill,((62-j*9)<<24) | (color & 0xffffff));
                    }
                }
            }
            float cap = 832 - level*28;
            g.rect(x,cap-5,x+30,cap,0xfff7ecff);
        }
        g.line(90,855,1830,855,2,0x606b74bb);
    }

    private static void radial(GpuCanvas g, float[] a, float time) {
        g.gradient(0xff180d25,0xff060a17);
        float beat = (a[0]+a[1]+a[2])/3;
        float inner = 213 + 25*beat;
        for (int j=0;j<180;j++) {
            float angle = j*TAU/180;
            float dx = (float)Math.sin(angle), dy = -(float)Math.cos(angle);
            float f = Math.min(j,180-j)/90f;
            float amp = band(a,f);
            float top = inner + 17 + amp*240;
            int color = tint(0xffff9242,0xffd743c5,f);
            float x = 960+inner*dx, y = 540+inner*dy;
            g.line(x,y,960+dx*top,540+dy*top,11,0x325c2a67);
            g.line(x,y,960+dx*top,540+dy*top,5,color);
            g.line(960+dx*(top+6),540+dy*(top+6),960+dx*(top+10),540+dy*(top+10),5,0xffffe6ae);
        }
        g.circle(960,540,inner-10,0xff301934);
        g.circle(960,540,inner-15,0xff0c091a);
        float px=0,py=0;
        for (int j=0;j<=64;j++) {
            float angle = j*TAU/64+time*.15f;
            float r = 119+57*a[26+(j%64)];
            float x = 960+r*(float)Math.cos(angle), y = 540+r*(float)Math.sin(angle);
            if (j>0) {
                g.line(px,py,x,y,12,0x32ee538e);
                g.line(px,py,x,y,3,0xffffaf78);
            }
            px=x;
            py=y;
        }
        g.circle(960,540,27+beat*19,0x33ff6445);
        g.circle(960,540,10+beat*13,0xffffbc75);
    }
}
