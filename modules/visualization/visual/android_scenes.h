/* SPDX-License-Identifier: LGPL-2.1-or-later
 * CPU interpretations of MusicScene.frag for Android's I420 visual output.
 * Each cell owns one chroma pair and its four corresponding luma samples. */
typedef struct { uint8_t y, u, v; } tv_ink;
typedef struct { picture_t *pic; int w, h; } tv_canvas;
typedef struct {
    fft_state *fft;
    float window[FFT_BUFFER_SIZE], bands[24], phase, peak;
    sound_sample pcm[FFT_BUFFER_SIZE];
} tv_scene;

static tv_ink tv_rgb(int r, int g, int b)
{
    // Limited-range BT.709, matching visual.c's COLOR_SPACE_SRGB.
    return (tv_ink) {
        16 + (47*r + 157*g + 16*b + 128) / 256,
        (32896 - 26*r - 86*g + 112*b) / 256,
        (32896 + 112*r - 102*g - 10*b) / 256
    };
}

static tv_ink tv_mix(tv_ink a, tv_ink b, float f)
{
    f = fminf(1, fmaxf(0, f));
    return (tv_ink){ a.y + (b.y-a.y)*f, a.u + (b.u-a.u)*f, a.v + (b.v-a.v)*f };
}

static void tv_span(tv_canvas c, int x, int end, int y, tv_ink ink)
{
    if ((unsigned)y >= (unsigned)c.h) return;
    if (x < 0) x = 0;
    if (end > c.w) end = c.w;
    if (end <= x) return;
    plane_t *p = c.pic->p;
    uint8_t *luma = p[0].p_pixels + 2*y*p[0].i_pitch + 2*x;
    memset(luma, ink.y, 2*(end-x));
    memset(luma+p[0].i_pitch, ink.y, 2*(end-x));
    memset(p[1].p_pixels + y*p[1].i_pitch+x, ink.u, end-x);
    memset(p[2].p_pixels + y*p[2].i_pitch+x, ink.v, end-x);
}

static void tv_line(tv_canvas c, int x, int y, int u, int v, tv_ink ink)
{
    int dx = abs(u-x), dy = -abs(v-y), err = dx+dy;
    for (;;) {
        tv_span(c, x, x+1, y, ink);
        if (x == u && y == v) break;
        int e = 2*err;
        if (e >= dy) { err += dy; x += x < u ? 1 : -1; }
        if (e <= dx) { err += dx; y += y < v ? 1 : -1; }
    }
}

static void tv_free(void *data)
{
    tv_scene *s = data;
    if (s) fft_close(s->fft);
    free(s);
}

static tv_scene *tv_analyse(visual_effect_t *effect, const block_t *block)
{
    tv_scene *s = effect->p_data;
    if (!s) {
        s = calloc(1, sizeof(*s));
        if (!s) return NULL;
        s->fft = visual_fft_init();
        if (!s->fft) { free(s); return NULL; }
        for (int i = 0; i < FFT_BUFFER_SIZE; ++i)
            s->window[i] = 0.5f - 0.5f*cosf(2*M_PI*i/(FFT_BUFFER_SIZE-1));
        effect->p_data = s;
    }
    const int channels = effect->i_nb_chans;
    if (channels <= 0 || block->i_nb_samples > block->i_buffer / sizeof(float) / channels)
        return NULL;
    unsigned n = block->i_nb_samples < FFT_BUFFER_SIZE ? block->i_nb_samples : FFT_BUFFER_SIZE;
    unsigned keep = FFT_BUFFER_SIZE - n;
    memmove(s->pcm, s->pcm+n, keep*sizeof(*s->pcm));
    const float *input = (const float *)block->p_buffer;
    for (unsigned i = 0; i < n; ++i) {
        const float *frame = input + (size_t)(block->i_nb_samples-n+i)*channels;
        float mono = channels > 1 ? .55f*frame[0] + .45f*frame[1] : frame[0];
        s->pcm[keep+i] = 32767*fminf(1, fmaxf(-1, mono));
    }
    sound_sample windowed[FFT_BUFFER_SIZE];
    float power[FFT_BUFFER_SIZE/2+1];
    for (int i = 0; i < FFT_BUFFER_SIZE; ++i)
        windowed[i] = s->pcm[i]*s->window[i];
    fft_perform(windowed, power, s->fft);
    static const int bins[] = {1,2,3,4,5,6,7,8,10,12,15,18,22,27,33,40,49,60,74,91,112,138,170,209,257};
    float dt = fminf(.1f, fmaxf(.001f, block->i_length / (float)CLOCK_FREQ));
    float decay = expf(-dt*5);
    s->peak = fmaxf(.02f, s->peak*expf(-dt));
    for (int i = 0; i < 24; ++i) {
        float strongest = 0;
        for (int j = bins[i]; j < bins[i+1]; ++j)
            strongest = fmaxf(strongest, power[j]);
        float gain = sqrtf(strongest) / (FFT_MAX_VALUE_OUTPUT * .5f);
        s->peak = fmaxf(s->peak, gain);
        s->bands[i] = fmaxf(s->bands[i]*decay, gain);
    }
    s->phase += dt*(.68f + .6f*s->bands[0]/s->peak);
    return s;
}

enum tv_mode { TV_ORBIT, TV_NEON, TV_SILK, TV_PRISM, TV_DEPTH, TV_PLASMA };

static int tv_draw(visual_effect_t *effect, const block_t *block, picture_t *pic, enum tv_mode mode)
{
    tv_scene *s = tv_analyse(effect, block);
    if (!s) return -1;
    tv_canvas c = {pic, effect->i_width/2, effect->i_height/2};
    int w = c.w, h = c.h, cx = w/2, cy = h/2;
    float t = s->phase, b[24];
    for (int i = 0; i < 24; ++i) b[i] = sqrtf(s->bands[i]/s->peak);
    float bass = fmaxf(b[0], b[1]);
    tv_ink cyan = tv_rgb(41,221,255), pink = tv_rgb(255,49,159);
    tv_ink violet = tv_rgb(137,68,251), dark = tv_rgb(7,5,24);
    for (int y = 0; y < h; ++y)
        tv_span(c, 0, w, y, dark);

    if (mode == TV_NEON) {
        int horizon = h*.55f, r = h*(.161f + .014f*bass);
        for (int y = 0; y < horizon; ++y) {
            float f = (float)y/horizon;
            tv_span(c, 0, w, y, tv_mix(dark, pink, .65f*f*f*f));
            int dy = y - (int)(h*.44f);
            if (abs(dy) < r && (dy < 0 || dy % 5)) {
                int dx = sqrtf(r*r-dy*dy);
                tv_span(c, cx-dx, cx+dx, y, tv_mix(tv_rgb(255,226,68), pink, .5f+.5f*dy/r));
            }
        }
        for (int x = 0; x < w; ++x) {
            float u = (float)(x-cx)/w, k = fabsf(u)*2;
            float ridge = .18f + .09f*sinf(34*u+.24f*t) + .045f*cosf(93*u) + .12f*b[(int)(k*23)];
            int top = horizon - h*k*ridge;
            tv_line(c, x, top, x, horizon, dark);
            tv_span(c, x, x+1, top, violet);
        }
        tv_ink grid = tv_mix(violet, pink, bass);
        for (int i = -12; i <= 12; ++i)
            tv_line(c, cx+i*w/40, horizon, cx+i*w/6, h, grid);
        for (int i = 0; i < 12; ++i) {
            float z = (i+fmodf(t*1.5f,1))/12;
            tv_span(c, 0, w, horizon+z*z*(h-horizon), grid);
        }
        tv_span(c, 0, w, horizon, pink);
    } else if (mode == TV_SILK || mode == TV_DEPTH) {
        int rows = mode == TV_SILK ? 20 : 14;
        for (int j = 0; j < rows; ++j) {
            float f = (float)j/(rows-1);
            tv_ink ink = tv_mix(cyan, pink, mode == TV_SILK ? f : 1-f);
            int prev = 0;
            for (int x = 0; x < w; ++x) {
                float u = (float)x/w, v = u-.5f;
                float y;
                if (mode == TV_SILK)
                    y = .5f + .17f*sinf(6*v+1.2f*t+f*3) + .092f*sinf(10*v-.7f*t+2*f)
                        + (.025f+.055f*bass)*sinf(14*v+5*f+t) + .078f*b[j]*cosf(9*v+4*f-2*t);
                else {
                    float z = (j+fmodf(t*.83f,1))/rows;
                    float band = fminf(23, fmaxf(0, 11.5f+v*32/(.92f+z)));
                    int i = (int)band;
                    float level = i < 23 ? b[i]+(band-i)*(b[i+1]-b[i]) : b[23];
                    y = .35f+.6f*z*z-(.09f+.26f*z)*level+.045f*sinf(11*u+4*z+t);
                }
                int pos = y*h;
                if (mode == TV_DEPTH)
                    tv_line(c, x, pos, x, pos+h/14, dark);
                if (x) tv_line(c, x-1, prev, x, pos, ink);
                prev = pos;
            }
        }
    } else {
        int steps = 2*h;
        for (int ring = 0; ring < (mode == TV_PRISM ? 14 : 5); ++ring) {
            int px = 0, py = 0;
            for (int i = 0; i <= steps; ++i) {
                float a = 2*M_PI*i/steps, angle = a;
                float level = b[(int)(fabsf(2.f*i/steps-1)*23)];
                float phase = 3*a+.72f*t+2*b[6];
                float r = .211f+.023f*bass;
                if (mode == TV_ORBIT && ring)
                    r += (.024f+.019f*b[5])*sinf(phase+.7f*ring+sinf(5*a-t))
                       + .011f*cosf(7*a+1.7f*t+.6f*ring);
                if (mode == TV_PRISM) {
                    r = .061f+ring*.035f+(.02f+.04f*b[7])*fabsf(sinf(4*a));
                    angle += t*.13f+.27f*sinf(r*4-t);
                    phase = ring*.9f+r*6+t*.45f;
                }
                if (mode == TV_PLASMA) {
                    r += .03f*ring+.056f*sinf(5*a+t+sinf(9*a-t))+.07f*bass
                       + .045f*sinf(11*a-2*t+ring*.6f);
                    phase = 2*a+r*5+t;
                }
                float dx = h*cosf(angle), dy = h*sinf(angle);
                int x = cx+r*dx, y = cy+r*dy;
                tv_ink ink = tv_mix(cyan, pink, .5f+.5f*sinf(phase));
                if (i) tv_line(c, px, py, x, y, ink);
                if (mode == TV_ORBIT && !ring && i%4 == 0) {
                    float outer = r+.022f+.135f*level;
                    tv_line(c, x, y, cx+outer*dx, cy+outer*dy, ink);
                }
                px = x; py = y;
            }
        }
    }
    return 0;
}

#define TV_EFFECT(name, mode) \
static int name##_Run(visual_effect_t *e, vlc_object_t *obj, const block_t *b, picture_t *p) \
{ VLC_UNUSED(obj); return tv_draw(e, b, p, mode); }
TV_EFFECT(orbit, TV_ORBIT)
TV_EFFECT(neon, TV_NEON)
TV_EFFECT(silk, TV_SILK)
TV_EFFECT(prism, TV_PRISM)
TV_EFFECT(depth, TV_DEPTH)
TV_EFFECT(plasma, TV_PLASMA)
#undef TV_EFFECT
