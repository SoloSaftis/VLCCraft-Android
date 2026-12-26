/* SPDX-License-Identifier: LGPL-2.1-or-later
 * TrueHD access units -> timed little-endian IEC 61937 bursts. This is
 * transport of an existing bitstream, never a PCM-to-Atmos encoder. */
#include <libavformat/avformat.h>
#include <libavutil/mem.h>
#include <libavutil/intreadwrite.h>

enum { THD_BURST = 61440 };
typedef struct {
    AVFormatContext *fmt;
    AVPacket *packet;
    int64_t sequence;
    size_t used;
    uint8_t data[THD_BURST];
} thd_mux;

static int thd_write(void *opaque, const uint8_t *data, int size)
{
    thd_mux *m = opaque;
    if (size < 0 || (size_t)size > THD_BURST - m->used) return AVERROR(EINVAL);
    memcpy(m->data + m->used, data, size);
    m->used += size;
    return size;
}

static void thd_destroy(thd_mux *m)
{
    if (!m) return;
    if (m->fmt && m->fmt->pb) {
        av_freep(&m->fmt->pb->buffer);
        avio_context_free(&m->fmt->pb);
    }
    avformat_free_context(m->fmt);
    av_packet_free(&m->packet);
    free(m);
}

static thd_mux *thd_create(void)
{
    thd_mux *m = calloc(1, sizeof(*m));
    if (!m) return NULL;
    m->packet = av_packet_alloc();
    if (!m->packet || avformat_alloc_output_context2(&m->fmt,NULL,"spdif",NULL) < 0)
        goto error;
    AVStream *stream = avformat_new_stream(m->fmt,NULL);
    if (!stream) goto error;
    stream->codecpar->codec_type = AVMEDIA_TYPE_AUDIO;
    stream->codecpar->codec_id = AV_CODEC_ID_TRUEHD;
    stream->codecpar->sample_rate = 192000;
    av_channel_layout_default(&stream->codecpar->ch_layout,8);
    stream->time_base = (AVRational){1,192000};
    uint8_t *buffer = av_malloc(THD_BURST);
    if (!buffer) goto error;
    m->fmt->pb = avio_alloc_context(buffer,THD_BURST,1,m,NULL,thd_write,NULL);
    if (!m->fmt->pb) {
        av_free(buffer);
        goto error;
    }
    m->fmt->flags |= AVFMT_FLAG_CUSTOM_IO;
    if (avformat_write_header(m->fmt,NULL) < 0) goto error;
    return m;
error:
    thd_destroy(m);
    return NULL;
}

/* 0 means collecting, 1 means one full period, -1 requires a new sync. */
static int thd_push(thd_mux *m, const uint8_t *data, size_t len)
{
    if (len < 10 || len > 8190 || (AV_RB16(data) & 4095u)*2 != len) return -1;
    if (av_new_packet(m->packet, (int)len) < 0) return -1;
    memcpy(m->packet->data,data,len);
    m->packet->dts = m->packet->pts = m->sequence;
    m->sequence += 160;
    m->used = 0;
    int ret = av_write_frame(m->fmt,m->packet);
    av_packet_unref(m->packet);
    avio_flush(m->fmt->pb);
    if (ret < 0 || m->fmt->pb->error < 0) return -1;
    if (!m->used) return 0;
    if (m->used != THD_BURST || AV_RL16(m->data) != 0xf872 ||
        AV_RL16(m->data+2) != 0x4e1f || AV_RL16(m->data+4) != 22 ||
        AV_RL16(m->data+6) != 61424) return -1;
    return 1;
}
