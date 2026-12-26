// SPDX-License-Identifier: GPL-2.0-or-later
#include "io_github_solosaftis_vlccraft_core_TimelineScan.h"
#include <stdbool.h>
#include <libavformat/avformat.h>
#include <libavcodec/avcodec.h>
#include <libavutil/time.h>
#include <sys/stat.h>
#include <unistd.h>
#include <math.h>

enum { BINS = 2048, MAX_CUES = 50000, BUFFER = 65536 };

struct reader {
    int fd;
    int64_t size, offset, deadline, next_check;
    JNIEnv *env;
    jobject job;
    jmethodID cancelled;
    bool stop;
};

static int stopped(void *opaque)
{
    struct reader *r = opaque;
    int64_t now = av_gettime_relative();
    if (now >= r->next_check && !r->stop) {
        r->next_check = now + 50000;
        r->stop = now >= r->deadline || (*r->env)->CallBooleanMethod(r->env, r->job, r->cancelled);
    }
    return r->stop;
}

static int read_bytes(void *opaque, uint8_t *buf, int size)
{
    struct reader *r = opaque;
    if (stopped(r)) return AVERROR_EXIT;
    ssize_t n = pread(r->fd, buf, size, r->offset);
    if (n <= 0) return n ? AVERROR(errno) : AVERROR_EOF;
    r->offset += n;
    return n;
}

static int64_t seek_bytes(void *opaque, int64_t delta, int whence)
{
    struct reader *r = opaque;
    whence &= ~AVSEEK_FORCE;
    if (whence == AVSEEK_SIZE) return r->size;
    int64_t base = whence == SEEK_SET ? 0 : whence == SEEK_CUR ? r->offset :
                   whence == SEEK_END ? r->size : -1;
    if (base < 0 || delta < -base || delta > r->size - base) return AVERROR(EINVAL);
    return r->offset = base + delta;
}

// A container must never open a referenced file, playlist segment or URL.
static int deny_open(AVFormatContext *ctx, AVIOContext **pb, const char *url,
                     int flags, AVDictionary **options)
{
    return AVERROR(EACCES);
}

static int peak(const AVFrame *frame, int start, int end)
{
    int channels = frame->ch_layout.nb_channels;
    if (channels <= 0 || channels > 64) return -1;
    int planes = av_sample_fmt_is_planar(frame->format) ? channels : 1;
    int first = start * (channels / planes), count = end * (channels / planes);
    double max = 0;
    for (int i = 0; i < planes; ++i) {
        const void *data = frame->extended_data[i];
        if (!data) return -1;
#define PEAK(type, bias, scale) do { \
        const type *samples = data; \
        for (int j = first; j < count; ++j) { \
            double v = fabs((double)samples[j] - bias) * scale; \
            if (isfinite(v) && v > max) max = v; \
        } \
    } while (0)
        switch (av_get_packed_sample_fmt(frame->format)) {
            case AV_SAMPLE_FMT_U8:  PEAK(uint8_t, 128, 256); break;
            case AV_SAMPLE_FMT_S16: PEAK(int16_t, 0, 1); break;
            case AV_SAMPLE_FMT_S32: PEAK(int32_t, 0, 1./65536); break;
            case AV_SAMPLE_FMT_S64: PEAK(int64_t, 0, 0x1p-48); break;
            case AV_SAMPLE_FMT_FLT: PEAK(float, 0, 32768); break;
            case AV_SAMPLE_FMT_DBL: PEAK(double, 0, 32768); break;
            default: return -1;
        }
#undef PEAK
    }
    return (int)fmin(max, 32768);
}

JNIEXPORT jintArray JNICALL Java_io_github_solosaftis_vlccraft_core_TimelineScan_read(
    JNIEnv *env, jobject job, jint fd, jboolean subs, jint ordinal, jint program, jint stream_id, jlong duration)
{
    struct stat st;
    if (duration <= 0 || duration > INT32_MAX || fstat(fd, &st) ||
        !S_ISREG(st.st_mode) || st.st_size <= 0) return NULL;
    jclass type = (*env)->GetObjectClass(env, job);
    jfieldID partial = (*env)->GetFieldID(env, type, "partial", "[I");
    if (!partial) return NULL;
    int64_t publish = av_gettime_relative() + 1000000;
    struct reader r = { .fd = fd, .size = st.st_size, .env = env, .job = job,
        .deadline = av_gettime_relative() + 90000000,
        .cancelled = (*env)->GetMethodID(env, type, "cancelled", "()Z") };
    if (!r.cancelled) return NULL;
    jintArray result = NULL;
    jint *values = calloc(subs ? MAX_CUES * 2 : BINS, sizeof(*values));
    int count = 0;
    AVFormatContext *fmt = avformat_alloc_context();
    AVCodecContext *decoder = NULL;
    AVPacket *packet = av_packet_alloc();
    AVFrame *frame = av_frame_alloc();
    uint8_t *buf = av_malloc(BUFFER);
    AVIOContext *io = buf ? avio_alloc_context(buf, BUFFER, 0, &r, read_bytes, NULL, seek_bytes) : NULL;
    if (!io) av_free(buf);
    if (!io || !fmt || !packet || !frame || !values) goto done;
    fmt->pb = io;
    fmt->flags |= AVFMT_FLAG_CUSTOM_IO;
    fmt->io_open = deny_open;
    fmt->interrupt_callback = (AVIOInterruptCB){stopped, &r};
    fmt->max_streams = 256;
    fmt->format_whitelist = av_strdup("matroska,webm,mov,mp4,m4a,3gp,3g2,mj2,mp3,aac,flac,wav,ogg,avi,asf,mpeg,mpegts,ac3,ape,aiff,wv,opus");
    if (!fmt->format_whitelist || avformat_open_input(&fmt, NULL, NULL, NULL) < 0 ||
        avformat_find_stream_info(fmt, NULL) < 0) goto done;
    AVStream *stream = NULL;
    enum AVMediaType category = subs ? AVMEDIA_TYPE_SUBTITLE : AVMEDIA_TYPE_AUDIO;
    if (fmt->nb_programs || !strcmp(fmt->iformat->name, "mpegts")) {
        // VLC's TS group and stable ES ID are the programme number and PID.
        // Never guess from container order if either is missing or ambiguous.
        if (program < 0 || stream_id < 0) goto done;
        AVProgram *match = NULL;
        for (unsigned i = 0; i < fmt->nb_programs; ++i) {
            AVProgram *candidate = fmt->programs[i];
            if (candidate->id != program) continue;
            if (match) goto done;
            match = candidate;
        }
        if (!match) goto done;
        for (unsigned i = 0; i < match->nb_stream_indexes; ++i) {
            AVStream *s = fmt->streams[match->stream_index[i]];
            if (s->codecpar->codec_type != category || s->id != stream_id) continue;
            if (stream) goto done;
            stream = s;
        }
    } else {
        for (unsigned i = 0; i < fmt->nb_streams; ++i) {
            AVStream *s = fmt->streams[i];
            if (s->codecpar->codec_type == category && ordinal-- == 0) { stream = s; break; }
        }
    }
    if (!stream) goto done;
    if (!subs) {
        for (int i = 0; i < BINS; ++i) values[i] = -1;
        const AVCodec *codec = avcodec_find_decoder(stream->codecpar->codec_id);
        if (!codec || !(decoder = avcodec_alloc_context3(codec)) ||
            avcodec_parameters_to_context(decoder, stream->codecpar) < 0) goto done;
        decoder->thread_count = 1;
        decoder->pkt_timebase = stream->time_base;
        if (avcodec_open2(decoder, codec, NULL) < 0) goto done;
    }
    int64_t origin = fmt->start_time == AV_NOPTS_VALUE ? 0 : fmt->start_time / 1000;
    AVRational ms = {1, 1000};
    int status = 0;
    while (!stopped(&r)) {
        status = av_read_frame(fmt, packet);
        if (status < 0 && (subs || status != AVERROR_EOF)) break;
        if (status >= 0 && packet->stream_index != stream->index) {
            av_packet_unref(packet);
            continue;
        }
        if (subs) {
            if (packet->pts != AV_NOPTS_VALUE && packet->duration > 0 && packet->size > 0 &&
                !(stream->codecpar->codec_id == AV_CODEC_ID_MOV_TEXT && packet->size <= 2)) {
                int64_t start = av_rescale_q(packet->pts, stream->time_base, ms);
                int64_t len = av_rescale_q(packet->duration, stream->time_base, ms);
                if (start >= origin && start < origin + duration && len > 0 && len <= INT32_MAX) {
                    values[count++] = start - origin;
                    values[count++] = FFMIN(duration, start - origin + len);
                    if (count == MAX_CUES * 2) break;
                }
            }
        } else if (avcodec_send_packet(decoder, status < 0 ? NULL : packet) >= 0) {
            while (!stopped(&r) && avcodec_receive_frame(decoder, frame) == 0) {
                int64_t pts = frame->best_effort_timestamp;
                if (pts == AV_NOPTS_VALUE || frame->sample_rate <= 0 ||
                    frame->nb_samples <= 0 || frame->nb_samples > 1048576) continue;
                // Split frames at bin boundaries. One large PCM packet may
                // cover many bins in a short clip.
                int64_t us = av_rescale_q(pts, stream->time_base, AV_TIME_BASE_Q);
                double start = (double)us - origin * 1000.;
                double span = duration * 1000. / BINS;
                double step = 1000000. / frame->sample_rate;
                if (start >= duration * 1000. || start + step * frame->nb_samples <= 0) continue;
                int sample = start < 0 ? (int)ceil(-start / step) : 0;
                while (sample < frame->nb_samples) {
                    int bin = (int)((start + step * sample) / span);
                    if (bin < 0 || bin >= BINS) break;
                    double boundary = ((bin + 1) * span - start) / step;
                    int end = FFMAX(sample + 1, (int)fmin(frame->nb_samples, ceil(boundary)));
                    int level = peak(frame, sample, end);
                    if (level < 0) break;
                    values[bin] = FFMAX(values[bin], level);
                    count = BINS;
                    sample = end;
                }
            }
            if (count && av_gettime_relative() >= publish && !stopped(&r)) {
                jintArray snapshot = (*env)->NewIntArray(env, BINS);
                if (!snapshot) goto done;
                (*env)->SetIntArrayRegion(env, snapshot, 0, BINS, values);
                (*env)->SetObjectField(env, job, partial, snapshot);
                (*env)->DeleteLocalRef(env, snapshot);
                publish = av_gettime_relative() + 1000000;
            }
        }
        av_packet_unref(packet);
        if (status < 0) break;
    }
    if (count && !stopped(&r) && (status == AVERROR_EOF || count == MAX_CUES * 2)) {
        result = (*env)->NewIntArray(env, count);
        if (result) (*env)->SetIntArrayRegion(env, result, 0, count, values);
    }
done:
    av_frame_free(&frame);
    av_packet_free(&packet);
    avcodec_free_context(&decoder);
    avformat_close_input(&fmt);
    if (io) av_freep(&io->buffer);
    avio_context_free(&io);
    free(values);
    return result;
}
