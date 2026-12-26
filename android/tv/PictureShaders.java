// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

/**
 * GLSL ES sources for the picture engine. A program contains only the stages in use.
 *
 * fsr() condenses AMD FidelityFX Super Resolution 1.0 (EASU and RCAS),
 *   Copyright (c) 2021 Advanced Micro Devices, Inc., MIT license.
 * gsr() condenses Snapdragon Game Super Resolution 1,
 *   Copyright (c) 2025 Qualcomm Innovation Center, Inc., BSD-3-Clause.
 * liveAction() runs PianoNic LiveActionSR, Copyright (c) 2026 PianoNic, MIT license,
 *   with the pass layout of modules/video_output/libplacebo/liveaction.h.
 * The license texts are packaged as assets/picture-NOTICE.txt.
 */
final class PictureShaders {
    static final String VERTEX = "#version 310 es\n"
        + "out highp vec2 uv; uniform highp mat4 view;\n"
        + "void main(){ vec2 p=vec2(gl_VertexID&1,gl_VertexID>>1); gl_Position=vec4(p*2.0-1.0,0,1);\n"
        + "uv=(view*vec4(p,0,1)).xy; }\n";

    static final int LUT = 1, OES = 2, POSTER = 4, THRESHOLD = 8, EXTRACT = 16;
    static final int WAVE = 1, RIPPLE = 2, MIRROR = 4, SPHERE = 8, ANAGLYPH = 16, GRAIN = 32, PSYCHEDELIC = 64;

    private static String head(boolean oes) {
        return "#version 310 es\n" + (oes ? "#extension GL_OES_EGL_image_external_essl3 : require\n" : "")
            + "precision mediump float; precision mediump sampler3D; in highp vec2 uv; out vec4 color;\n";
    }

    /** Point colour operations on the decoder's picture. The first pass of every chain. */
    static String ingest(int flags) {
        StringBuilder s = new StringBuilder(head((flags & OES) != 0));
        s.append("uniform highp ").append((flags & OES) != 0 ? "samplerExternalOES" : "sampler2D").append(" src;\n");
        s.append("uniform highp vec4 inside;\n"); // Visible texel centres: never filter in decoder padding.
        if ((flags & LUT) != 0) s.append("uniform sampler3D lut;\n");
        s.append("uniform vec4 fx,key;\nvoid main(){ vec3 c=texture(src,clamp(uv,inside.xy,inside.zw)).rgb;\n");
        if ((flags & LUT) != 0) s.append("c=texture(lut,c*").append((PictureLut.SIZE - 1f) / PictureLut.SIZE)
            .append("+").append(.5f / PictureLut.SIZE).append(").rgb;\n");
        // Similarity to the chosen colour decides what keeps its colour.
        if ((flags & THRESHOLD) != 0) s.append("{float y=dot(c,vec3(.2126,.7152,.0722)); vec3 a=c-y,b=key.rgb-dot(key.rgb,vec3(.2126,.7152,.0722));\n"
            + "float m=dot(a,b)/max(1e-4,length(a)*length(b)); c=mix(vec3(y),c,step(1.0-key.a,m)*step(.02,length(a)));}\n");
        if ((flags & EXTRACT) != 0) s.append("c=vec3(dot(c,key.rgb)/max(1e-4,dot(key.rgb,key.rgb)))*key.rgb;\n");
        if ((flags & POSTER) != 0) s.append("c=floor(c*fx.x+.5)/fx.x;\n");
        return s.append("color=vec4(c,1);}\n").toString();
    }

    static final int SHARPEN = 1, DEBAND = 2, DENOISE = 4, BLUR = 8, HISTORY = 16, FIELD_LINEAR = 32,
        FIELD_BLEND = 64, GRADIENT = 128, CARTOON = 256, FIELD_ADAPT = 512, MOTION = 1024;

    /** Neighbourhood work at source resolution, where it costs the least. */
    static String spatial(int flags) {
        StringBuilder s = new StringBuilder(head(false));
        s.append("uniform highp sampler2D src; uniform sampler2D past; uniform highp vec2 px; uniform vec4 fx,mixing; uniform highp float seed;\n"
            + "vec3 at(float x,float y){ return texture(src,uv+vec2(x,y)*px).rgb; }\n"
            + "float luma(vec3 c){ return dot(c,vec3(.2126,.7152,.0722)); }\nvoid main(){ vec3 c=at(0.,0.);\n");
        // Deinterlacing rebuilds the odd lines from the even field.
        if ((flags & (FIELD_LINEAR | FIELD_BLEND | FIELD_ADAPT)) != 0) {
            s.append("{highp float line=floor(uv.y/px.y); vec3 a=at(0.,-1.),b=at(0.,1.);\n");
            if ((flags & FIELD_BLEND) != 0) s.append("c=c*.5+(a+b)*.25;}\n");
            else if ((flags & FIELD_LINEAR) != 0) s.append("if(mod(line,2.)>.5) c=(a+b)*.5;}\n");
            else s.append("if(mod(line,2.)>.5){ vec3 lo=min(a,b)-.03,hi=max(a,b)+.03;\n"
                + "vec3 e1=at(-1.,-1.),e2=at(1.,1.),e3=at(1.,-1.),e4=at(-1.,1.);\n"
                + "float d0=abs(luma(a-b)),d1=abs(luma(e1-e2)),d2=abs(luma(e3-e4));\n"
                + "vec3 f=(a+b)*.5; if(d1<d0*.7&&d1<d2) f=(e1+e2)*.5; else if(d2<d0*.7) f=(e3+e4)*.5;\n"
                + "c=mix(c,f,step(.001,luma(abs(c-clamp(c,lo,hi)))));}}\n");
        }
        if ((flags & BLUR) != 0) s.append("{float k=fx.w; vec3 t=c*4.; t+=2.*(at(k,0.)+at(-k,0.)+at(0.,k)+at(0.,-k));\n"
            + "t+=at(k,k)+at(-k,k)+at(k,-k)+at(-k,-k); c=t/16.;}\n");
        if ((flags & DENOISE) != 0) s.append("{vec3 t=c; float w=1.,k=1./max(1e-4,fx.z*fx.z);\n"
            + "vec3 n[4]; n[0]=at(1.5,.5);n[1]=at(-.5,1.5);n[2]=at(-1.5,-.5);n[3]=at(.5,-1.5);\n"
            + "for(int i=0;i<4;i++){vec3 d=n[i]-c; float g=1./(1.+dot(d,d)*k); t+=n[i]*g; w+=g;} c=t/w;}\n");
        if ((flags & DEBAND) != 0) s.append("{highp vec2 q=fract(vec2(dot(uv,vec2(127.1,311.7)),dot(uv,vec2(269.5,183.3)))*437.585+seed)*2.-1.;\n"
            + "q*=fx.y; vec3 m=(at(q.x,q.y)+at(-q.x,-q.y)+at(-q.y,q.x)+at(q.y,-q.x))*.25; vec3 d=abs(m-c);\n"
            + "c=mix(m,c,step(.012,max(d.r,max(d.g,d.b))))+(q.x*.5/fx.y)/255.;}\n");
        if ((flags & SHARPEN) != 0) s.append("{vec3 a=at(0.,-1.),b=at(-1.,0.),d=at(1.,0.),e=at(0.,1.);\n"
            + "float y=luma(c),h=y-.25*luma(a+b+d+e); float lo=min(y,min(min(luma(a),luma(b)),min(luma(d),luma(e))));\n"
            + "float hi=max(y,max(max(luma(a),luma(b)),max(luma(d),luma(e)))); c+=clamp(y+h*fx.x*2.,lo-.04,hi+.04)-y;}\n");
        if ((flags & (GRADIENT | CARTOON)) != 0) s.append("{float l=luma(at(-1.,0.)),r=luma(at(1.,0.)),u=luma(at(0.,-1.)),d=luma(at(0.,1.));\n"
            + "float g=clamp(length(vec2(r-l,d-u))*2.,0.,1.);\n"
            + ((flags & CARTOON) != 0 ? "c=floor(c*6.+.5)/6.*(1.-smoothstep(.15,.4,g));}\n" : "c=mix(vec3(g),c*g*2.,mixing.w);}\n"));
        if ((flags & MOTION) != 0) s.append("{float d=smoothstep(.04,.12,abs(luma(c)-texture(past,uv).a)); color=vec4(mix(c,vec3(1.,.3,.1),d*.5),luma(c)); return;}\n");
        // x mixes trails, y limits a denoising mix to small changes.
        if ((flags & HISTORY) != 0) s.append("{vec3 o=texture(past,uv).rgb; vec3 d=abs(o-c); float still=1.-smoothstep(.02,.07,max(d.r,max(d.g,d.b)));\n"
            + "c=mix(c,o,max(mixing.x,mixing.y*still));}\n");
        return s.append("color=vec4(c,1);}\n").toString();
    }

    /** Scale to the output with optional geometry effects. Also the plain bilinear path. */
    static String present(int flags) {
        StringBuilder s = new StringBuilder(head(false));
        s.append("uniform highp sampler2D src; uniform highp vec2 px,seen; uniform highp vec4 look,bounds; uniform vec4 fx; uniform highp float seed;\n"
            + "vec3 pick(highp vec2 p){ return texture(src,clamp(p,bounds.xy,bounds.zw)).rgb; }\nvoid main(){ highp vec2 p=uv;\n");
        if ((flags & SPHERE) != 0) s.append("{highp vec2 q=(uv-.5)*2.; q.y=-q.y; highp vec3 d=normalize(vec3(q.x*look.z*look.w,q.y*look.z,1.));\n"
            + "highp float sp=sin(look.y),cp=cos(look.y),sy=sin(look.x),cy=cos(look.x);\n"
            + "d=vec3(d.x,d.y*cp+d.z*sp,d.z*cp-d.y*sp); d=vec3(d.x*cy+d.z*sy,d.y,d.z*cy-d.x*sy);\n"
            + "highp vec2 e=vec2(atan(d.x,d.z)*.15915494+.5,acos(clamp(d.y,-1.,1.))*.31830989);\n"
            + "p=e*seen;}\n");
        if ((flags & MIRROR) != 0) s.append("p.x=.5-abs(p.x-.5);\n");
        if ((flags & WAVE) != 0) s.append("p.x+=sin(p.y*40.+seed*6.)*.012;\n");
        if ((flags & RIPPLE) != 0) s.append("p.y+=step(.66,p.y)*sin(p.y*90.+seed*8.)*.012*(p.y-.6);\n");
        s.append("vec3 c=pick(p);\n");
        if ((flags & ANAGLYPH) != 0) s.append("{vec3 l=pick(vec2(p.x*.5,p.y)),r=pick(vec2(p.x*.5+.5,p.y)); c=vec3(l.r,r.gb);}\n");
        if ((flags & PSYCHEDELIC) != 0) s.append("{float y=dot(c,vec3(.33)); c=clamp(c*.4+.6*(.5+.5*cos(6.2831*(y*2.+seed*.3+vec3(0.,.33,.67)))),0.,1.);}\n");
        if ((flags & GRAIN) != 0) s.append(GRAIN_CODE);
        return s.append("color=vec4(c,1);}\n").toString();
    }

    private static final String GRAIN_CODE = "{highp vec3 q=fract(vec3(gl_FragCoord.xyx)*.1031+seed); q+=dot(q,q.yzx+33.33);\n"
        + "float n=fract((q.x+q.y)*q.z)-.5; float y=dot(c,vec3(.33)); c+=n*fx.x*(1.-y*.6);}\n";

    /**
     * Single pass edge-aware upscale on green. The cheapest engine above bilinear. Qualcomm doubles
     * the edge result, which made fine lines harsher and less accurate than this in still-image tests.
     */
    static String gsr(boolean grain) {
        return head(false) + "uniform highp sampler2D src; uniform highp vec2 px; uniform highp vec4 bounds; uniform vec4 fx; uniform highp float seed;\n"
            + "vec2 w(float dx,float dy,float c,float s){ float x=(dx*dx+dy*dy)*.55+clamp(abs(c)*s,0.,1.);\n"
            + "float a=x-4.,b=x*a-a; a*=a; float k=b*a; return vec2(k,k*c); }\n"
            + "void main(){ highp vec2 p0=clamp(uv,bounds.xy,bounds.zw); vec3 c=textureLod(src,p0,0.).rgb;\n"
            + "highp vec2 im=p0/px+vec2(-.5,.5),ip=floor(im),co=ip*px; vec2 pl=im-ip; vec4 l=textureGather(src,co,1);\n"
            + "if(abs(l.z-l.y)+abs(c.g-l.y)+abs(c.g-l.z)>8./255.){ co.x+=px.x;\n"
            + "vec4 r=textureGather(src,co+vec2(px.x,0),1),u; u.xy=textureGather(src,co+vec2(0,-px.y),1).wz; u.zw=textureGather(src,co+vec2(0,px.y),1).yx;\n"
            + "float m=(l.y+l.z+r.x+r.w)*.25; l-=m; r-=m; u-=m; float g=c.g-m;\n"
            + "float s=2.181818/max(1e-3,dot(abs(l)+abs(r)+abs(u),vec4(1)));\n"
            + "vec2 a=w(pl.x,pl.y+1.,u.x,s)+w(pl.x-1.,pl.y+1.,u.y,s)+w(pl.x-1.,pl.y-2.,u.z,s)+w(pl.x,pl.y-2.,u.w,s)\n"
            + "+w(pl.x+1.,pl.y-1.,l.x,s)+w(pl.x,pl.y-1.,l.y,s)+w(pl.x,pl.y,l.z,s)+w(pl.x+1.,pl.y,l.w,s)\n"
            + "+w(pl.x-1.,pl.y-1.,r.x,s)+w(pl.x-2.,pl.y-1.,r.y,s)+w(pl.x-2.,pl.y,r.z,s)+w(pl.x-1.,pl.y,r.w,s);\n"
            + "float hi=max(max(l.y,l.z),max(r.x,r.w)),lo=min(min(l.y,l.z),min(r.x,r.w));\n"
            + "c+=clamp(clamp(a.y/a.x,lo,hi)-g,-23./255.,23./255.); }\n" + (grain ? GRAIN_CODE : "") + "color=vec4(clamp(c,0.,1.),1);}\n";
    }

    /** Edge adaptive spatial upsampling. Follow with rcas(). */
    static String easu() {
        return head(false) + "uniform highp sampler2D src; uniform highp vec2 px; uniform highp vec4 bounds;\n"
            + "void tap(inout vec3 a,inout float w,vec2 o,vec2 d,vec2 l,float lob,float clp,vec3 c){\n"
            + "vec2 v=vec2(dot(o,d),dot(o,vec2(-d.y,d.x)))*l; float d2=min(dot(v,v),clp); float b=.4*d2-1.,k=lob*d2-1.; b*=b;k*=k;\n"
            + "b=1.5625*b-.5625; b*=k; a+=c*b; w+=b; }\n"
            + "void dirs(inout vec2 dir,inout float len,float w,float a,float b,float c,float d,float e){\n"
            + "float x=d-b,y=e-a; dir+=vec2(x,y)*w; float lx=clamp(abs(x)/max(1e-3,max(abs(d-c),abs(c-b))),0.,1.);\n"
            + "float ly=clamp(abs(y)/max(1e-3,max(abs(e-c),abs(c-a))),0.,1.); len+=(lx*lx+ly*ly)*w; }\n"
            + "void main(){ highp vec2 q=clamp(uv,bounds.xy,bounds.zw)/px-.5,f=floor(q); vec2 pp=q-f; highp vec2 p0=(f+vec2(1,-1))*px;\n"
            + "highp vec2 p1=p0+vec2(-1,2)*px,p2=p0+vec2(1,2)*px,p3=p0+vec2(0,4)*px;\n"
            + "vec4 bR=textureGather(src,p0,0),bG=textureGather(src,p0,1),bB=textureGather(src,p0,2);\n"
            + "vec4 iR=textureGather(src,p1,0),iG=textureGather(src,p1,1),iB=textureGather(src,p1,2);\n"
            + "vec4 kR=textureGather(src,p2,0),kG=textureGather(src,p2,1),kB=textureGather(src,p2,2);\n"
            + "vec4 zR=textureGather(src,p3,0),zG=textureGather(src,p3,1),zB=textureGather(src,p3,2);\n"
            + "vec4 B=bB*.5+bR*.5+bG,I=iB*.5+iR*.5+iG,K=kB*.5+kR*.5+kG,Z=zB*.5+zR*.5+zG;\n"
            + "vec2 dir=vec2(0); float len=0.;\n"
            + "dirs(dir,len,(1.-pp.x)*(1.-pp.y),B.x,I.w,I.z,K.w,I.y); dirs(dir,len,pp.x*(1.-pp.y),B.y,I.z,K.w,K.z,K.x);\n"
            + "dirs(dir,len,(1.-pp.x)*pp.y,I.z,I.x,I.y,K.x,Z.w); dirs(dir,len,pp.x*pp.y,K.w,I.y,K.x,K.y,Z.z);\n"
            + "float r=dot(dir,dir); if(r<1./16384.) dir=vec2(1,0); else dir*=inversesqrt(r);\n"
            + "len*=.5; len*=len; float st=1./max(abs(dir.x),abs(dir.y)); vec2 l2=vec2(1.+(st-1.)*len,1.-.5*len);\n"
            + "float lob=.5-.29*len,clp=1./lob; vec3 a=vec3(0); float w=0.;\n"
            + "vec3 F=vec3(iR.z,iG.z,iB.z),G=vec3(kR.w,kG.w,kB.w),J=vec3(iR.y,iG.y,iB.y),KK=vec3(kR.x,kG.x,kB.x);\n"
            + "tap(a,w,vec2(0,-1)-pp,dir,l2,lob,clp,vec3(bR.x,bG.x,bB.x)); tap(a,w,vec2(1,-1)-pp,dir,l2,lob,clp,vec3(bR.y,bG.y,bB.y));\n"
            + "tap(a,w,vec2(-1,1)-pp,dir,l2,lob,clp,vec3(iR.x,iG.x,iB.x)); tap(a,w,vec2(0,1)-pp,dir,l2,lob,clp,J);\n"
            + "tap(a,w,-pp,dir,l2,lob,clp,F); tap(a,w,vec2(-1,0)-pp,dir,l2,lob,clp,vec3(iR.w,iG.w,iB.w));\n"
            + "tap(a,w,vec2(1,1)-pp,dir,l2,lob,clp,KK); tap(a,w,vec2(2,1)-pp,dir,l2,lob,clp,vec3(kR.y,kG.y,kB.y));\n"
            + "tap(a,w,vec2(2,0)-pp,dir,l2,lob,clp,vec3(kR.z,kG.z,kB.z)); tap(a,w,vec2(1,0)-pp,dir,l2,lob,clp,G);\n"
            + "tap(a,w,vec2(1,2)-pp,dir,l2,lob,clp,vec3(zR.z,zG.z,zB.z)); tap(a,w,vec2(0,2)-pp,dir,l2,lob,clp,vec3(zR.w,zG.w,zB.w));\n"
            + "color=vec4(clamp(a/w,min(min(F,G),min(J,KK)),max(max(F,G),max(J,KK))),1);}\n";
    }

    /** Contrast adaptive sharpening on the final pixels. fx.y is strength, 0..1. */
    static String rcas(boolean grain) {
        return head(false) + "uniform highp sampler2D src; uniform highp vec2 px; uniform vec4 fx; uniform highp float seed;\n"
            + "void main(){ highp ivec2 p=ivec2(uv/px),e=ivec2(1./px+.5)-1;\n"
            + "vec3 b=texelFetch(src,clamp(p+ivec2(0,-1),ivec2(0),e),0).rgb,d=texelFetch(src,clamp(p+ivec2(-1,0),ivec2(0),e),0).rgb;\n"
            + "vec3 c=texelFetch(src,clamp(p,ivec2(0),e),0).rgb,f=texelFetch(src,clamp(p+ivec2(1,0),ivec2(0),e),0).rgb,h=texelFetch(src,clamp(p+ivec2(0,1),ivec2(0),e),0).rgb;\n"
            + "vec3 mn=min(min(b,d),min(f,h)),mx=max(max(b,d),max(f,h));\n"
            + "vec3 lo=min(mn,c)/max(vec3(4e-3),4.*mx),hi=(1.-max(mx,c))/min(vec3(-4e-3),4.*mn-4.); vec3 l=max(-lo,hi);\n"
            + "float k=max(-.1875,min(max(l.r,max(l.g,l.b)),0.))*fx.y; c=clamp((k*(b+d+f+h)+c)/(4.*k+1.),0.,1.);\n"
            + (grain ? GRAIN_CODE : "") + "color=vec4(c,1);}\n";
    }

    static int groups(boolean quality) { return quality ? 8 : 4; }

    /** Coefficient vectors in one convolution, as written by extras/dvd-sr/convert.py. */
    static int vectors(boolean quality, int pass) {
        int g = groups(quality), stride = 1 + g * 36;
        return pass == 0 ? g * 10 : pass == 6 ? stride : stride * g;
    }

    /** Pass 0 to 6. RGBA16F feature maps lie side by side in one texture. */
    static String liveAction(boolean quality, int n, boolean storage) {
        int g = groups(quality), stride = 1 + g * 36;
        StringBuilder s = new StringBuilder("#version 310 es\nprecision mediump float; precision mediump sampler2D; precision mediump image2D;\n"
            + "layout(local_size_x=8,local_size_y=8) in;\n");
        s.append(storage ? "layout(std430,binding=0) readonly buffer B{ vec4 W[" : "layout(std140,binding=0) uniform B{ vec4 W[")
            .append(vectors(quality, n)).append("]; };\n");
        s.append("uniform sampler2D src;\n").append(n == 6 ? "uniform sampler2D rgb;\n" : "")
            .append("layout(binding=0,").append(n == 6 ? "rgba8" : "rgba16f").append(") writeonly uniform image2D dst;\n")
            .append("uniform highp ivec2 sz; uniform vec3 weigh;\n")
            .append("void main(){ highp ivec2 t=ivec2(gl_GlobalInvocationID.xy);\n");
        if (n == 0) return s.append("highp int gr=t.x/sz.x; highp ivec2 p=t-ivec2(gr*sz.x,0); if(gr>=").append(g)
            .append("||p.y>=sz.y) return; highp int base=gr*10; vec4 a=W[base];\n"
                + "for(int k=0;k<9;k++){ highp ivec2 q=clamp(p+ivec2(k%3,k/3)-1,ivec2(0),sz-1);\n"
                + "a+=(dot(texelFetch(src,q,0).rgb,weigh)*.858824+.062745)*W[base+1+k];}\n"
                + "imageStore(dst,t,max(a,vec4(0)));}\n").toString();
        s.append(n == 6 ? "highp int gr=0; highp ivec2 p=t; if(p.x>=sz.x||p.y>=sz.y) return;\n"
            : "highp int gr=t.x/sz.x; highp ivec2 p=t-ivec2(gr*sz.x,0); if(gr>=" + g + "||p.y>=sz.y) return;\n")
            .append("highp int i=gr*").append(stride).append("; vec4 a=W[i++];\n")
            .append("for(int y=-1;y<=1;y++)for(int x=-1;x<=1;x++){ highp ivec2 q=clamp(p+ivec2(x,y),ivec2(0),sz-1);\n");
        for (int c = 0; c < g; c++)
            s.append("{vec4 f=texelFetch(src,q+ivec2(").append(c).append("*sz.x,0),0); a+=mat4(W[i],W[i+1],W[i+2],W[i+3])*f; i+=4;}\n");
        s.append("}\n");
        if (n < 6) return s.append("imageStore(dst,t,max(a,vec4(0)));}\n").toString();
        // Four luma samples per source pixel. Colour comes from the source, bilinearly.
        return s.append("for(int j=0;j<4;j++){ highp ivec2 d=2*p+ivec2(j%2,j/2);\n"
            + "vec3 c=textureLod(rgb,(vec2(d)+.5)*.5/vec2(sz),0.).rgb+a[j]*1.164384;\n"
            + "imageStore(dst,d,vec4(clamp(c,0.,1.),1));}}\n").toString();
    }
}
