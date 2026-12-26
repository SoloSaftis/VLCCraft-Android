/* SPDX-License-Identifier: GPL-3.0-only
 * Optional Android object rendering. Called on the decoder thread.
 * Retain complete packets until the output length is verified, so a rejected
 * group can be replayed by the ordinary decoder without losing samples. */
#include <dlfcn.h>

typedef size_t (*render_fn)(const uint8_t *, size_t, float *, size_t, unsigned);
typedef struct {
    void *lib;
    render_fn render;
    unsigned channels, count, previous;
    size_t bytes, history;
    block_t *first, *last;
    uint8_t *storage;
    bool started;
} object_audio;

#define OA_LIMIT (512u * 1024u)
#define OA_FRAMES 480u

static void oa_clear(object_audio *o)
{
    if (o->first) block_ChainRelease(o->first);
    o->first = o->last = NULL;
    o->bytes = o->history = o->count = o->previous = 0;
}

static void oa_init(decoder_t *dec, object_audio *o)
{
    *o = (object_audio){0};
    if (dec->fmt_in->i_codec != VLC_CODEC_TRUEHD ||
        dec->fmt_in->audio.i_rate != 48000) return;
    int channels = var_InheritInteger(dec, "avcodec-object-channels");
    if (channels != 2 && channels != 6 && channels != 8) return;
    o->lib = dlopen("libcraftobjects.so", RTLD_NOW | RTLD_LOCAL);
    if (!o->lib) return;
    o->storage = malloc(2 * OA_LIMIT);
    if (o->storage) o->render = (render_fn)dlsym(o->lib, "oa_render");
    o->channels = channels;
}

static void oa_close(object_audio *o)
{
    oa_clear(o);
    free(o->storage);
    if (o->lib) dlclose(o->lib);
}

static bool oa_emit(decoder_t *dec, object_audio *o)
{
    unsigned ch = o->channels;
    unsigned frames = o->count * 40, skip = o->previous * 40;
    size_t slots = (frames + skip) * ch;
    block_t *pcm = block_Alloc(slots * sizeof(float));
    if (!pcm) return false;
    float *samples = (float *)pcm->p_buffer;
    size_t got = o->render(o->storage, o->history + o->bytes, samples, slots, ch);
    if (got != frames + skip) {
        block_Release(pcm);
        return false;
    }
    /* WAVE order to VLC WG4. Keep one prior group for object ramps. */
    const unsigned order8[] = {0,1,6,7,4,5,2,3};
    const unsigned order6[] = {0,1,4,5,2,3};
    const unsigned *order = ch == 8 ? order8 : order6;
    for (unsigned i = 0; i < frames; i++) {
        float row[8];
        memcpy(row, samples + (skip+i)*ch, ch*sizeof(float));
        for (unsigned j = 0; j < ch; j++) samples[i*ch+j] = row[order[j]];
    }
    dec->fmt_out.i_codec = VLC_CODEC_FL32;
    dec->fmt_out.audio = (audio_sample_format_t){
        .i_format = VLC_CODEC_FL32, .i_rate = 48000,
        .channel_type = AUDIO_CHANNEL_TYPE_BITMAP,
        .i_physical_channels = ch == 8 ? AOUT_CHANS_7_1 :
                               ch == 6 ? AOUT_CHANS_5_1 : AOUT_CHANS_STEREO,
    };
    aout_FormatPrepare(&dec->fmt_out.audio);
    if (decoder_UpdateAudioFormat(dec)) {
        block_Release(pcm);
        return false;
    }
    pcm->i_pts = o->first->i_pts;
    pcm->i_length = vlc_tick_from_samples(frames, 48000);
    pcm->i_nb_samples = frames;
    pcm->i_buffer = frames * ch * sizeof(float);
    pcm->i_flags = o->first->i_flags & (BLOCK_FLAG_DISCONTINUITY | BLOCK_FLAG_PREROLL);
    decoder_QueueAudio(dec, pcm);
    if (!o->started) msg_Info(dec, "Object audio rendered to %u channels",ch);
    o->started = true;
    memmove(o->storage, o->storage + o->history, o->bytes);
    o->history = o->bytes;
    o->previous = o->count;
    block_ChainRelease(o->first);
    o->first = o->last = NULL;
    o->bytes = o->count = 0;
    return true;
}

static int oa_decode(decoder_t *dec, object_audio *o, block_t *b)
{
    bool boundary = b && (b->i_flags & (BLOCK_FLAG_DISCONTINUITY|BLOCK_FLAG_CORRUPTED));
    bool sync = b && b->i_buffer >= 8 && GetDWBE(b->p_buffer+4) == 0xf8726fba;
    /* A discontinuity describes the incoming packet. Preserve the complete
     * packets before it, but never reuse their object ramps across the gap.
     * A seek that calls Flush has already discarded the old queue. */
    if (o->first && (!b || boundary || (sync && o->count >= 128))) {
        if (!oa_emit(dec, o)) goto fallback;
    }
    if (boundary || !b) oa_clear(o);
    if (!b || (b->i_flags & BLOCK_FLAG_CORRUPTED)) return DecodeAudio(dec,b);
    if (!o->first && !sync) return DecodeAudio(dec,b);
    if (b->i_buffer < 9 ||
        (GetWBE(b->p_buffer) & 4095u)*2 != b->i_buffer ||
        b->i_buffer > OA_LIMIT - o->bytes || o->count >= OA_FRAMES ||
        (!o->first && b->i_pts == VLC_TICK_INVALID) ||
        (sync && (b->p_buffer[8] >> 4) != 0))
        goto fallback;
    memcpy(o->storage + o->history + o->bytes, b->p_buffer, b->i_buffer);
    o->bytes += b->i_buffer;
    if (o->last) o->last->p_next = b;
    else o->first = b;
    o->last = b;
    o->count++;
    return VLCDEC_SUCCESS;

fallback:
    msg_Warn(dec, "Object render unavailable, reverting to standard TrueHD decoding");
    o->render = NULL;
    while (o->first) {
        block_t *p = o->first;
        o->first = p->p_next;
        p->p_next = NULL;
        int ret = DecodeAudio(dec,p);
        if (ret != VLCDEC_SUCCESS) {
            oa_clear(o);
            if (b) block_Release(b);
            return ret;
        }
    }
    o->last = NULL;
    return DecodeAudio(dec,b);
}
