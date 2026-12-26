// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

/** Batched geometry inspired by the desktop MusicScene shader. Units are 1080p pixels. */
final class ReactiveScenes {
    private static final float TAU = 6.2831853f, CX = 960, CY = 520;
    private static final int ICE = 0xff37edff, PINK = 0xffff2f91, VIOLET = 0xff823aff;
    private ReactiveScenes() {}

    private static float sin(float a) { return (float)Math.sin(a); }
    private static float cos(float a) { return (float)Math.cos(a); }
    private static float unit(float a) { return Math.max(0, Math.min(1, a)); }
    private static float wave(float a) { return .5f + .5f*sin(a); }
    private static int alpha(int color, float a) { return (color & 0xffffff) | ((int)(255*unit(a)) << 24); }
    private static int mix(int a, int b, float amount) {
        int n = (int)(256*unit(amount)), m = 256-n;
        int rb = ((a & 0xff00ff)*m + (b & 0xff00ff)*n) >>> 8;
        int g = ((a & 0xff00)*m + (b & 0xff00)*n) >>> 8;
        return 0xff000000 | (rb & 0xff00ff) | (g & 0xff00);
    }

    private static float energy(float[] a, float x) {
        float f = 23*unit(x);
        int i = Math.min((int)f,22);
        float k = f-i;
        return a[i] + (a[i+1]-a[i])*k*k*(3-2*k);
    }

    private static void glow(GpuCanvas g, float x, float y, float u, float v, float w, int c) {
        g.line(x,y,u,v,w*7,alpha(c,.065f));
        g.line(x,y,u,v,w*3,alpha(c,.18f));
        g.line(x,y,u,v,w,c);
    }

    // Reproducible drifting lights without frame allocations or random flicker.
    private static void dust(GpuCanvas g, float t, float treble, float height) {
        for (int i=0; i<164; i++) {
            float x = ((i*733)%1960 + t*(6+i%13))%1960 - 20;
            float y = ((i*353)%991)/991f*height + 5*sin(i+t);
            float l = wave(1.6f*t+i*21.4f);
            float r = .7f + l*l*(1.4f+treble);
            g.rect(x-r,y-r,x+r,y+r,alpha(0xffb9faff,.12f+.55f*l));
            if (i%7 == 0) {
                g.rect(x-r*3,y-.6f,x+r*3,y+.6f,alpha(ICE,l*.35f));
                g.rect(x-.6f,y-r*3,x+.6f,y+r*3,alpha(ICE,l*.35f));
            }
        }
    }

    static void draw(GpuCanvas g, String id, float[] a, float time) {
        float bass = .6f*a[0]+.4f*a[1], peak = .5f*(a[24]+a[25]);
        switch (id) {
            case "neon": neon(g,a,time,bass,peak); break;
            case "silk": silk(g,a,time,bass); break;
            case "depth": depth(g,a,time); break;
            case "prism": prism(g,a,time,bass); break;
            case "plasma": plasma(g,a,time,bass); break;
            default: orbit(g,a,time,bass,peak); break;
        }
    }

    private static void orbit(GpuCanvas g,float[] a,float t,float bass,float peak) {
        g.gradient(0xff050419,0xff0f0825);
        float base = 226+27*bass+13*peak;
        for (int i=0; i<3; i++) g.circle(CX,CY,base+185-66*i,0x0f1874df);
        g.circle(CX,CY,base-6,0xff090a22);
        dust(g,t,a[19],1080);
        for (int ring=0; ring<5; ring++) {
            float px=0, py=0;
            for (int j=0; j<=180; j++) {
                float p = TAU*j/180, phase = 3*p+.72f*t+2*a[7];
                float r = base;
                if (ring != 0)
                    r += (24+20*a[6])*sin(phase+ring*.7f+sin(5*p-t)) + 12*cos(7*p+t*1.7f+ring*.6f);
                float dx=sin(p), dy=-cos(p), x=CX+r*dx, y=CY+r*dy;
                int color=mix(ICE,PINK,wave(phase));
                if (j>0) {
                    if (ring==0) {
                        float level=energy(a,Math.abs(j/90f-1));
                        float end=base+22+level*(138+24*sin(23*p+2*t));
                        g.line(CX+(base+9)*dx,CY+(base+9)*dy,CX+end*dx,CY+end*dy,6,alpha(color,.85f));
                        g.line(CX+(end+4)*dx,CY+(end+4)*dy,CX+(end+8)*dx,CY+(end+8)*dy,5,mix(color,-1,.46f));
                        glow(g,px,py,x,y,4,mix(color,-1,.36f));
                    } else glow(g,px,py,x,y,2,alpha(mix(color,ICE,ring*.16f),.67f));
                }
                px=x; py=y;
            }
        }
    }

    private static void neon(GpuCanvas g,float[] a,float t,float bass,float peak) {
        final int horizon=588;
        // Precompose the pink ramp and draw only the sky, leaving the floor untouched.
        for (int y=0;y<horizon;y+=4) {
            float k=Math.max(0,(y-228)/15f);
            int sky=mix(0xff090624,0xffaa196d,y/1080f);
            g.rect(0,y,1920,y+4,mix(sky,0xfffb1361,k*k*.00135f));
        }
        dust(g,t,a[19],horizon);
        float radius=172+17*bass;
        // Non-overlapping annuli replace twelve blended discs. Clip the glow
        // at the horizon and collapse successive alpha layers into one pass.
        float transmission=1;
        for (int ring=0;ring<12;ring++) {
            transmission *= 241f/255f;
            int ink=alpha(0xffff5d14,1-transmission);
            float outer=radius+200-16*ring, inner=ring==11 ? 0 : outer-16;
            float px=CX+outer, py=462, ux=CX+inner, uy=462;
            for (int i=1;i<=64;i++) {
                float dx=cos(i*TAU/64), dy=sin(i*TAU/64);
                float x=CX+dx*outer, y=Math.min(horizon,462+dy*outer);
                float u=CX+dx*inner, v=Math.min(horizon,462+dy*inner);
                g.tri(px,py,x,y,u,v,ink);
                if (inner>0) g.tri(px,py,u,v,ux,uy,ink);
                px=x; py=y; ux=u; uy=v;
            }
        }
        // Horizontal chords give the sun its striped lower edge and gold-to-coral ramp.
        for (int i=0;i<136;i++) {
            float f=i/136f, y=(2*f-1)*radius;
            if (462+y>=horizon) break;
            if (i>65 && i%8 <= (i-65)/18) continue;
            float half=(float)Math.sqrt(Math.max(0,radius*radius-y*y));
            g.rect(CX-half,462+y,CX+half,462+y+2*radius/136+.4f,mix(0xffffed68,PINK,f));
        }
        for (int z=0;z<3;z++) {
            float prev=0;
            for (int i=0;i<=160;i++) {
                float x=i*12, k=Math.abs(x-CX)/960;
                float ridge=300-84*z+88*sin(.012f*x+1.3f*z+.17f*t)+48*cos(.024f*x-z)+22*sin(.11f*x+z)
                        +85*energy(a,k);
                float y=horizon-unit(k*1.8f)*Math.max(0,ridge);
                if (i>0) {
                    int shade=mix(0xff331041,0xff09051d,z*.5f);
                    g.tri(x-12,prev,x,y,x,horizon,shade);
                    g.tri(x-12,prev,x,horizon,x-12,horizon,shade);
                    glow(g,x-12,prev,x,y,2.1f,mix(PINK,VIOLET,.48f*z));
                }
                prev=y;
            }
        }
        g.rect(0,horizon,1920,1080,0xff0a0420);
        int grid=mix(VIOLET,PINK,.23f+.45f*peak);
        for(int i=-24;i<=24;i++) glow(g,CX+i*38,horizon,CX+i*216,1080,2,grid);
        for(int i=0;i<18;i++) {
            float d=(i+(1.26f*t)%1)/18;
            float y=horizon+492*d*d*d;
            glow(g,0,y,1920,y,1+3*d,alpha(grid,unit(d*3)));
        }
        glow(g,0,horizon,1920,horizon,5,0xffff7893);
    }

    private static void silk(GpuCanvas g,float[] a,float t,float bass) {
        g.gradient(0xff020b1d,0xff120923);
        dust(g,t,a[19],1080);
        for(int i=0;i<18;i++) {
            float f=i/17f, level=energy(a,f), prev=0;
            int color=mix(mix(ICE,0xff29ffa7,bass),mix(VIOLET,PINK,a[9]),f);
            for(int j=0;j<=96;j++) {
                float x=20*j, u=(x-CX)/1080, phase=u*8+5*f+t;
                float y=CY-184*sin(3.7f*u+1.2f*t+3*f)-99*sin(6.3f*u-.7f*t+2*f)
                        -(27+57*bass)*sin(phase+sin(phase*.7f+t))-84*level*cos(5*u+4*f-2*t);
                if (j>0) {
                    g.line(x-20,prev,x,y,42,alpha(color,.039f));
                    g.line(x-20,prev,x,y,10,alpha(color,.13f));
                    g.line(x-20,prev,x,y,1.8f+level,mix(color,-1,.27f*wave(u*4+t+f)));
                }
                prev=y;
            }
        }
    }

    private static void depth(GpuCanvas g,float[] a,float t) {
        g.gradient(0xff08051c,0xff38124c);
        dust(g,t,a[17],410);
        for (int row=0;row<14;row++) {
            float z=(row+(t*.83f)%1)/14, prev=0;
            float fade=unit(Math.min(z,1-z)*10);
            int color=mix(PINK,ICE,z);
            for(int i=0;i<=80;i++) {
                float x=24*i, u=(x-CX)/(1060+1160*z)+.5f;
                float level=energy(a,u+.055f*sin(7*z+t));
                float y=384+670*z*z-(90+280*z)*level-50*sin(11*u+4*z+t);
                if (i>0) {
                    float bottom=Math.max(prev,y)+128;
                    int fill=alpha(mix(0xff1b0f2d,0xff041524,z),fade*.95f);
                    g.tri(x-24,prev,x,y,x,bottom,fill);
                    g.tri(x-24,prev,x,bottom,x-24,bottom,fill);
                    g.line(x-24,prev,x,y,15,alpha(color,.12f*fade));
                    g.line(x-24,prev,x,y,2+2*z,alpha(color,fade));
                }
                prev=y;
            }
        }
    }

    private static void prism(GpuCanvas g,float[] a,float t,float bass) {
        g.gradient(0xff0d0521,0xff040c20);
        for (int layer=12;layer>=0;layer--) {
            float r=70+75*layer+42*bass;
            float spin=.13f*t+.28f*sin(r*.004f-t), pulse=energy(a,layer/12f);
            float px=0,py=0;
            for (int j=0;j<=64;j++) {
                float angle=j*TAU/64+spin;
                float radius=r*(j%4==0 ? 1.12f : j%2==0 ? .81f : .96f) + (j%4==0 ? pulse*65 : 0);
                float x=CX+radius*cos(angle),y=CY+radius*sin(angle);
                if (j>0) {
                    int ink=mix(mix(VIOLET,ICE,wave(layer*.62f+t*.3f)),0xffff8056,wave(layer*.84f-t*.5f));
                    g.tri(px,py,x,y,CX+.78f*(x-CX),CY+.78f*(y-CY),alpha(ink,.08f+.12f*pulse));
                    glow(g,px,py,x,y,2+2*pulse,ink);
                }
                px=x; py=y;
            }
        }
        g.circle(CX,CY,33+25*bass,0x664cdcf5);
        g.circle(CX,CY,18+20*bass,0xffedfaff);
    }

    private static void plasma(GpuCanvas g,float[] a,float t,float bass) {
        g.gradient(0xff10031e,0xff07162d);
        for(int k=0;k<17;k++) {
            float f=k/16f, level=energy(a,f), px=0, py=0;
            for(int i=0;i<=120;i++) {
                float p=TAU*i/120, twist=sin(5*p+t+sin(9*p-t));
                float r=110+610*f+86*twist+54*cos(3*p-.7f*t+6*f)+65*level;
                float angle=p+.62f*sin(5*f-t)+t*.22f;
                float x=CX+r*cos(angle), y=CY+r*sin(angle);
                if(i>0) {
                    int ink=mix(0xffff500d,0xff299eff,wave(2*angle+5*f+.48f*t));
                    g.line(px,py,x,y,36+30*level,alpha(ink,.11f));
                    g.line(px,py,x,y,2+2*level,alpha(ink,.63f));
                }
                px=x; py=y;
            }
        }
        float px=0,py=0;
        for(int i=0;i<=240;i++) {
            float p=TAU*i/240;
            float r=258+77*bass+60*sin(5*p+t+sin(9*p-t))+a[26+Math.abs(i-120)*63/120]*26;
            float x=CX+r*cos(p), y=CY+r*sin(p);
            if(i>0) glow(g,px,py,x,y,5,mix(0xffffaf63,ICE,wave(p*2+t)));
            px=x;py=y;
        }
    }
}
