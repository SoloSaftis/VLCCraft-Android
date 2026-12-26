// SPDX-License-Identifier: GPL-2.0-or-later
#include "io_github_solosaftis_vlccraft_core_Player.h"
#include "bridge.h"
#include "media.h"
#include "../disc/cdda.h"
#include <stdatomic.h>
#include <inttypes.h>
#include <stdio.h>
#include <string.h>
#include <pthread.h>
#include <strings.h>
#include <math.h>
#include <stdlib.h>
#include <unistd.h>
#include <fcntl.h>
#include <dlfcn.h>
#include <sys/stat.h>
#include <sys/socket.h>

#define JNI_METHOD(name) Java_io_github_solosaftis_vlccraft_core_Player_##name
typedef struct {
    jobject window;
    int levels[2];
    int fd;
    libvlc_instance_t *instance;
    libvlc_media_player_t *player;
    atomic_int state;
    bool adjusting;
    // Keep the exact menu snapshots so a track change cannot shift a user's selection.
    libvlc_media_tracklist_t *audio_menu, *subtitle_menu;
    // First useful error dialog of the engine: title, line break, text.
    pthread_mutex_t problem_lock;
    char problem[512];
} Session;

static void on_problem(void *opaque, const char *title, const char *text)
{
    Session *s = opaque;
    // The input's own message follows the reason and only repeats the address.
    if (strstr(text, "MRL")) return;
    pthread_mutex_lock(&s->problem_lock);
    if (!s->problem[0]) snprintf(s->problem, sizeof s->problem, "%s\n%s", title, text);
    pthread_mutex_unlock(&s->problem_lock);
}

typedef struct {
    int fd;
    uint64_t offset, size;
} Disc;

libvlc_media_player_t *craft_media_player(jlong handle)
{
    return ((Session *)(intptr_t)handle)->player;
}

static int disc_open(void *opaque, void **data, uint64_t *size)
{
    Session *s = opaque;
    struct stat64 st;
    if (fstat64(s->fd, &st) || st.st_size <= 0) return -1;
    Disc *d = calloc(1, sizeof(*d));
    if (!d) return -1;
    d->fd = s->fd;
    *size = d->size = st.st_size;
    *data = d;
    return 0;
}

static ptrdiff_t disc_read(void *data, unsigned char *buf, size_t len)
{
    Disc *d = data;
    if (len > d->size - d->offset) len = d->size - d->offset;
    if (!len) return 0;
    ssize_t n = pread64(d->fd, buf, len, d->offset);
    if (n > 0) d->offset += n;
    return n;
}

static int disc_seek(void *data, uint64_t offset)
{
    Disc *d = data;
    if (offset > d->size) return -1;
    d->offset = offset;
    return 0;
}

static const struct libvlc_media_open_cbs disc_callbacks = {
    .open = disc_open, .read = disc_read, .seek = disc_seek, .close = free
};

// Audio CD track "craftcd:<number>" in the player's own USB drive
static int cd_media_open(void *opaque, void **data, uint64_t *size)
{
    cd_stream *track = cd_open((int)(intptr_t)opaque);
    if (!track) return -1;
    *data = track;
    *size = cd_size(track);
    return 0;
}
static ptrdiff_t cd_media_read(void *data, unsigned char *buf, size_t size) { return cd_read(data, buf, size); }
static int cd_media_seek(void *data, uint64_t offset) { return cd_seek(data, offset); }
static void cd_media_close(void *data) { cd_close(data); }
static const struct libvlc_media_open_cbs cd_callbacks = {
    .open = cd_media_open, .read = cd_media_read, .seek = cd_media_seek, .close = cd_media_close
};

static void changed(void *opaque, libvlc_state_t state)
{
    Session *s = opaque;
    atomic_store(&s->state, state);
}

static const struct libvlc_media_player_cbs callbacks = { .on_state_changed = changed };

static void dispose(JNIEnv *env, Session *s)
{
    if (s->audio_menu) libvlc_media_tracklist_delete(s->audio_menu);
    if (s->subtitle_menu) libvlc_media_tracklist_delete(s->subtitle_menu);
    if (s->player) libvlc_media_player_release(s->player);
    if (s->instance) libvlc_release(s->instance);
    for (int i=0;i<2;i++) if (s->levels[i]>=0) close(s->levels[i]);
    if (s->fd >= 0) close(s->fd);
    if (s->window) (*env)->DeleteGlobalRef(env, s->window);
    free(s);
}

JNIEXPORT jlong JNICALL JNI_METHOD(open)(JNIEnv *env, jobject self, jint fd, jint disc, jboolean software, jboolean gpu, jobjectArray effects, jboolean network, jbyteArray folder)
{
    Session *s = calloc(1, sizeof(*s));
    if (!s) return 0;
    atomic_init(&s->state, libvlc_Opening);
    pthread_mutex_init(&s->problem_lock, NULL);
    s->levels[0] = s->levels[1] = -1;
    s->fd = -1;
    if (!folder) {
        s->fd = fcntl(fd, F_DUPFD_CLOEXEC, 0);
        if (s->fd < 0) goto fail;
    }
    s->window = (*env)->NewGlobalRef(env, self);
    if (!s->window) goto fail;
    const int feature = disc == io_github_solosaftis_vlccraft_core_Player_DVD_FEATURE;
    const int dvd = feature || disc == io_github_solosaftis_vlccraft_core_Player_DVD;
    const char *args[] = {"--no-video-title-show", "--no-bluray-menu", "--verbose=1",
                          dvd ? "--prefetch-optical=2" : "--prefetch-optical=1",
                          dvd ? "--prefetch-buffer-size=8192" : "--prefetch-buffer-size=65536",
                          "--codec=avcodec,all", "--vout=android-display,any"};
    const char *local[] = {args[0], "--codec=avcodec,all", "--vout=android-display,any"};
    const char *gl[] = {args[0], "--vout=gles2,any"};
    const char **base = disc ? args : gpu ? gl : local;
    int count = disc ? (dvd ? 7 : 5) : gpu ? 2 : software ? 3 : 1;
    enum { MAX_EFFECTS = 500 };
    const char *options[MAX_EFFECTS + 8];
    jstring strings[MAX_EFFECTS];
    memcpy(options, base, count * sizeof(*base));
    jsize n = effects ? (*env)->GetArrayLength(env, effects) : 0;
    if (n > MAX_EFFECTS) goto fail;
    jsize loaded = 0;
    for (; loaded < n; ++loaded) {
        strings[loaded] = (*env)->GetObjectArrayElement(env, effects, loaded);
        if (!strings[loaded]) break;
        options[count+loaded] = (*env)->GetStringUTFChars(env, strings[loaded], NULL);
        if (!options[count+loaded]) break;
    }
    char level_option[64];
    int argc = count + n;
    for (int i=0; i<loaded; i++) {
        if (strcmp(options[count+i],"--audio-visual=visual") != 0) continue;
        if (socketpair(AF_UNIX, SOCK_DGRAM | SOCK_CLOEXEC | SOCK_NONBLOCK, 0, s->levels) == 0) {
            snprintf(level_option,sizeof level_option,"--craft-levels-fd=%d",s->levels[1]);
            options[argc++] = level_option;
        } else argc = 0;
        break;
    }
    // Entries that start with a colon belong to the media instead of the instance.
    const char *argv[MAX_EFFECTS + 8];
    char *media_options[16];
    int media_count = 0, args_count = 0;
    for (int i = 0; loaded == n && i < argc; ++i) {
        if (options[i][0] != ':') argv[args_count++] = options[i];
        else if (media_count < 16 && (media_options[media_count] = strdup(options[i]))) ++media_count;
    }
    if (loaded == n && argc > 0) s->instance = libvlc_new(args_count, argv);
    for (jsize i = 0; i < loaded; ++i) {
        (*env)->ReleaseStringUTFChars(env, strings[i], options[count+i]);
        (*env)->DeleteLocalRef(env, strings[i]);
    }
    if (!s->instance) goto release;
    craft_log_attach(s->instance);
    libvlc_dialog_set_error_callback(s->instance, on_problem, s);
    s->player = libvlc_media_player_new(s->instance, &callbacks, s);
    if (!s->player) goto release;
    libvlc_media_player_set_android_context(s->player, s->window);
    libvlc_media_t *media;
    if (folder) {
        jbyte *path = (*env)->GetByteArrayElements(env, folder, NULL);
        if (!path) goto release;
        if (!strncmp((const char *)path, "craftcd:", 8))
            media = libvlc_media_new_callbacks(&cd_callbacks, (void *)(intptr_t)atoi((const char *)path + 8));
        else media = network || strstr((const char *)path, "://") ? libvlc_media_new_location((const char *)path)
                        : libvlc_media_new_path((const char *)path);
        (*env)->ReleaseByteArrayElements(env, folder, path, JNI_ABORT);
    } else media = disc ? libvlc_media_new_callbacks(&disc_callbacks, s)
                                 : libvlc_media_new_fd(s->fd);
    if (!media) goto release;
    for (int i = 0; i < media_count; ++i) libvlc_media_add_option(media, media_options[i]);
    if (dvd && !folder) libvlc_media_add_option(media, ":demux=dvd");
    if (feature) libvlc_media_add_option(media, ":no-dvdnav-menu");
    craft_end_pause(s->player);
    craft_prepare(s->instance, s->player, network);
    libvlc_media_player_set_media(s->player, media);
    libvlc_media_release(media);
    if (libvlc_media_player_play(s->player) != 0) goto release;
    while (media_count) free(media_options[--media_count]);
    return (jlong)(intptr_t)s;
release:
    while (media_count) free(media_options[--media_count]);
fail:
    dispose(env, s);
    return 0;
}

JNIEXPORT jint JNICALL JNI_METHOD(selectFeature)(JNIEnv *env, jclass cls, jlong handle)
{
    libvlc_media_player_t *player = ((Session *)(intptr_t)handle)->player;
    libvlc_title_description_t **titles = NULL;
    int count = libvlc_media_player_get_full_title_descriptions(player, &titles);
    if (count <= 0) return 0;
    int best = -1;
    for (int i = 1; i < count; ++i) {
        if (titles[i]->i_flags & libvlc_title_menu) continue;
        if (best < 0 || titles[i]->i_duration > titles[best]->i_duration) best = i;
    }
    libvlc_title_descriptions_release(titles, count);
    if (best > 0) libvlc_media_player_set_title(player, best);
    return best;
}

JNIEXPORT jboolean JNICALL JNI_METHOD(dvdMenu)(JNIEnv *env, jclass cls, jlong handle)
{
    return libvlc_media_player_get_title(((Session *)(intptr_t)handle)->player) == 0;
}

JNIEXPORT void JNICALL JNI_METHOD(navigate)(JNIEnv *env, jclass cls, jlong handle, jint direction)
{
    if (direction >= libvlc_navigate_activate && direction <= libvlc_navigate_popup)
        libvlc_media_player_navigate(((Session *)(intptr_t)handle)->player, direction);
}

JNIEXPORT void JNICALL JNI_METHOD(destroy)(JNIEnv *env, jclass cls, jlong handle)
{
    dispose(env, (Session *)(intptr_t)handle);
}

JNIEXPORT jint JNICALL JNI_METHOD(state)(JNIEnv *env, jclass cls, jlong handle)
{
    Session *s = (Session *)(intptr_t)handle;
    return atomic_load(&s->state);
}

JNIEXPORT void JNICALL JNI_METHOD(setPaused)(JNIEnv *env, jclass cls, jlong handle, jboolean paused)
{
    Session *s = (Session *)(intptr_t)handle;
    libvlc_media_player_set_pause(s->player, paused);
}

JNIEXPORT jboolean JNICALL JNI_METHOD(jump)(JNIEnv *env, jclass cls, jlong handle, jlong delta)
{
    Session *s = (Session *)(intptr_t)handle;
    return libvlc_media_player_jump_time(s->player, delta) == 0;
}

JNIEXPORT jlong JNICALL JNI_METHOD(time)(JNIEnv *env, jclass cls, jlong handle, jboolean duration)
{
    Session *s = (Session *)(intptr_t)handle;
    return duration ? libvlc_media_player_get_length(s->player)
                    : libvlc_media_player_get_time(s->player);
}

JNIEXPORT jboolean JNICALL JNI_METHOD(seekable)(JNIEnv *env, jclass cls, jlong handle)
{
    Session *s = (Session *)(intptr_t)handle;
    return libvlc_media_player_is_seekable(s->player);
}

JNIEXPORT jlong JNICALL JNI_METHOD(subtitleDelay)(JNIEnv *env, jclass cls, jlong handle)
{
    Session *s = (Session *)(intptr_t)handle;
    return libvlc_video_get_spu_delay(s->player);
}

JNIEXPORT jboolean JNICALL JNI_METHOD(seekTo)(JNIEnv *env, jclass cls, jlong handle, jlong time)
{
    Session *s = (Session *)(intptr_t)handle;
    return libvlc_media_player_set_time(s->player, time, false) == 0;
}

static jbyteArray utf8(JNIEnv *env, const char *value)
{
    jsize n = (jsize)strlen(value);
    jbyteArray result = (*env)->NewByteArray(env, n);
    if (result) (*env)->SetByteArrayRegion(env, result, 0, n, (const jbyte *)value);
    return result;
}

// Short labels for the TV overlay. FourCC identifies the codec, not optional
// metadata such as object-based audio or the receiver's negotiated format.
// Source encoding IDs from android.media.AudioFormat. Track names are supplied
// by the file and must never decide routing or capabilities.
enum { ENC_AC3 = 5, ENC_EAC3 = 6, ENC_DTS = 7, ENC_DTS_HD = 8, ENC_TRUEHD = 14 };
// Values in modules/packetizer/dts_header.h, exported via libvlc i_profile.
enum { DTS_CORE_PROFILE = 0, DTS_HD_PROFILE = 1, DTS_EXPRESS_PROFILE = 2 };

static unsigned source_encoding(const libvlc_media_track_t *t)
{
    if (t->i_type != libvlc_track_audio) return 0;
    if (!memcmp(&t->i_codec, "a52 ", 4)) return ENC_AC3;
    if (!memcmp(&t->i_codec, "eac3", 4)) return ENC_EAC3;
    if (!memcmp(&t->i_codec, "mlpa", 4)) return ENC_TRUEHD;
    if (!memcmp(&t->i_codec, "dtsh", 4)) return ENC_DTS_HD;
    if (memcmp(&t->i_codec, "dts ", 4)) return 0;
    // MP4 and packetized DTS use the same codec tag across profiles.
    switch (t->i_profile) {
        case DTS_CORE_PROFILE: return ENC_DTS;
        case DTS_HD_PROFILE: return ENC_DTS_HD;
        case DTS_EXPRESS_PROFILE: return 0;
    }
    if (!memcmp(&t->i_original_fourcc, "dtsh", 4) ||
        !memcmp(&t->i_original_fourcc, "dtsl", 4)) return ENC_DTS_HD;
    return !memcmp(&t->i_original_fourcc, "dtsc", 4) ? ENC_DTS : 0;
}

static const char *codec(const libvlc_media_track_t *track, char fallback[11])
{
    uint32_t code = track->i_codec;
    switch (source_encoding(track)) {
        case ENC_AC3: return "Dolby Digital";
        case ENC_EAC3: return "Dolby Digital Plus";
        case ENC_TRUEHD: return "Dolby TrueHD";
        case ENC_DTS: return "DTS core";
        case ENC_DTS_HD: return "DTS-HD";
    }
    if (!memcmp(&code, "dts ", 4))
        return track->i_profile == DTS_EXPRESS_PROFILE ||
               !memcmp(&track->i_original_fourcc, "dtse", 4) ? "DTS Express" : "DTS";
    static const struct { char tag[4]; const char *name; } names[] = {
        { "h264", "AVC (H.264)" }, { "hevc", "HEVC (H.265)" },
        { "h266", "VVC (H.266)" }, { "av01", "AV1" },
        { "VP80", "VP8" }, { "VP90", "VP9" }, { "theo", "Theora" },
        { "mpgv", "MPEG Video" }, { "mp4v", "MPEG-4 Video" },
        { "mp1v", "MPEG-1 Video" }, { "mp2v", "MPEG-2 Video" },
        { "MJPG", "Motion JPEG" }, { "h263", "H.263" },
        { "mlp ", "MLP" },
        { "mp4a", "AAC" }, { "mpga", "MPEG Audio" },
        { "mp3 ", "MP3" }, { "mp2 ", "MP2" },
        { "flac", "FLAC" }, { "alac", "ALAC" }, { "vorb", "Vorbis" },
        { "bpcm", "Blu-ray LPCM" }, { "lpcm", "DVD LPCM" },
        { "s16l", "16-bit PCM" }, { "s16b", "16-bit PCM" },
        { "s24l", "24-bit PCM" }, { "s24b", "24-bit PCM" },
        { "s32l", "32-bit PCM" }, { "s32b", "32-bit PCM" },
        { "f32l", "Float PCM" }, { "f32b", "Float PCM" },
        { "bdpg", "PGS" }, { "bdtx", "Blu-ray Text" }, { "spu ", "DVD Subpicture" },
        { "ssa ", "SSA/ASS" }, { "subt", "Text" }, { "wvtt", "WebVTT" },
        { "tx3g", "Timed Text" }, { "stpp", "TTML" }, { "dvbs", "DVB" },
        { "telx", "Teletext" }, { "c608", "CEA-608" }, { "c708", "CEA-708" },
    };
    for (size_t i = 0; i < sizeof(names) / sizeof(names[0]); ++i)
        if (memcmp(names[i].tag, &code, 4) == 0) return names[i].name;
    memcpy(fallback, &code, 4);
    fallback[4] = 0;
    for (int i = 0; i < 4; ++i)
        if (fallback[i] < 32 || fallback[i] > 126) {
            snprintf(fallback, 11, "0x%08" PRIx32, code);
            break;
        }
    return fallback;
}

static void track_info(libvlc_media_player_t *player, libvlc_track_type_t type, char out[128])
{
    libvlc_media_track_t *track = libvlc_media_player_get_selected_track(player, type);
    if (!track) {
        strcpy(out, "—");
        return;
    }
    char fallback[11], fps[32] = "", rate[32] = "";
    const char *name = codec(track, fallback);
    if (track->i_bitrate)
        snprintf(rate, sizeof(rate), "  %.0f kb/s", track->i_bitrate / 1000.);
    if (type == libvlc_track_video) {
        const libvlc_video_track_t *v = track->u.video;
        if (v->i_frame_rate_num && v->i_frame_rate_den)
            snprintf(fps, sizeof(fps), "  %.3f fps", (double)v->i_frame_rate_num / v->i_frame_rate_den);
        snprintf(out, 128, "%s  %u×%u%s%s", name, v->i_width, v->i_height, fps, rate);
    } else {
        char format[48] = "";
        if (type == libvlc_track_audio) {
            const libvlc_audio_track_t *a = track->u.audio;
            snprintf(format, sizeof(format), "  %u ch  %u Hz", a->i_channels, a->i_rate);
        }
        const char *lang = track->psz_language;
        snprintf(out, 128, "%s%s%s  %.8s", name, format, rate, lang ? lang : "");
        out[strcspn(out, "\r\n")] = 0;
    }
    libvlc_media_track_release(track);
}

// libVLC input rates are bytes per microsecond, as in the desktop stats panel.
static void bitrate(char out[32], float rate)
{
    if (isfinite(rate) && rate >= 0)
        snprintf(out, 32, "%.0f kb/s", rate * 8000.);
    else strcpy(out, "—");
}

JNIEXPORT jbyteArray JNICALL JNI_METHOD(problem)(JNIEnv *env, jclass cls, jlong handle)
{
    Session *s = (Session *)(intptr_t)handle;
    char text[sizeof s->problem];
    pthread_mutex_lock(&s->problem_lock);
    memcpy(text, s->problem, sizeof text);
    pthread_mutex_unlock(&s->problem_lock);
    jsize n = strlen(text);
    jbyteArray result = (*env)->NewByteArray(env, n);
    if (result) (*env)->SetByteArrayRegion(env, result, 0, n, (const jbyte *)text);
    return result;
}

JNIEXPORT jbyteArray JNICALL JNI_METHOD(snapshot)(JNIEnv *env, jclass cls, jlong handle)
{
    libvlc_media_player_t *player = ((Session *)(intptr_t)handle)->player;
    char video[128], audio[128], subs[128], counters[768] = "Waiting for playback statistics…";
    track_info(player, libvlc_track_video, video);
    track_info(player, libvlc_track_audio, audio);
    track_info(player, libvlc_track_text, subs);
    libvlc_media_t *media = libvlc_media_player_get_media(player);
    libvlc_media_stats_t stats;
    if (media && libvlc_media_get_stats(media, &stats)) {
        char input[32], demux[32];
        bitrate(input, stats.f_input_bitrate);
        bitrate(demux, stats.f_demux_bitrate);
        snprintf(counters, sizeof(counters),
            "Input   %.2f MiB   %s\nDemux   %.2f MiB   %s\n"
            "Corrupt   %" PRIu64 "     Discontinuities   %" PRIu64 "\n"
            "Decoded   %" PRIu64 " video   %" PRIu64 " audio\n"
            "Frames   %" PRIu64 " shown   %" PRIu64 " late   %" PRIu64 " lost\n"
            "Buffers   %" PRIu64 " played   %" PRIu64 " lost",
            stats.i_read_bytes / 1048576., input, stats.i_demux_read_bytes / 1048576., demux,
            stats.i_demux_corrupted, stats.i_demux_discontinuity,
            stats.i_decoded_video, stats.i_decoded_audio,
            stats.i_displayed_pictures, stats.i_late_pictures, stats.i_lost_pictures,
            stats.i_played_abuffers, stats.i_lost_abuffers);
    }
    if (media) libvlc_media_release(media);
    char result[1280];
    snprintf(result, sizeof(result), "Video   %s\nAudio   %s\nSubtitles   %s\n%s",
             video, audio, subs, counters);
    return utf8(env, result);
}

static jobjectArray labels_new(JNIEnv *env, jsize count)
{
    jclass bytes = (*env)->FindClass(env, "[B");
    return bytes ? (*env)->NewObjectArray(env, count, bytes, NULL) : NULL;
}

static bool label_set(JNIEnv *env, jobjectArray result, jsize index, const char *label)
{
    jbyteArray value = utf8(env, label);
    if (!value || (*env)->ExceptionCheck(env)) return false;
    (*env)->SetObjectArrayElement(env, result, index, value);
    (*env)->DeleteLocalRef(env, value);
    return !(*env)->ExceptionCheck(env);
}

JNIEXPORT jobjectArray JNICALL JNI_METHOD(trackLabels)(JNIEnv *env, jclass cls, jlong handle,
                                                       jboolean subtitles)
{
    Session *s = (Session *)(intptr_t)handle;
    libvlc_media_tracklist_t **menu = subtitles ? &s->subtitle_menu : &s->audio_menu;
    if (*menu) libvlc_media_tracklist_delete(*menu);
    *menu = libvlc_media_player_get_tracklist(s->player,
        subtitles ? libvlc_track_text : libvlc_track_audio, false);
    jsize count = *menu ? libvlc_media_tracklist_count(*menu) : 0;
    jobjectArray result = labels_new(env, count);
    if (!result) return NULL;
    for (jsize i = 0; i < count; i++) {
        const libvlc_media_track_t *track = libvlc_media_tracklist_at(*menu, i);
        char label[1024], fallback[11];
        const char *name = codec(track, fallback);
        snprintf(label, sizeof(label), "%s%d   %s   %s", track->selected ? "✓  " : "",
                 i + 1, name, track->psz_name ? track->psz_name : "");
        if (!label_set(env, result, i, label)) return NULL;
    }
    return result;
}

JNIEXPORT jintArray JNICALL JNI_METHOD(audioMenuEncodings)(JNIEnv *env, jclass cls, jlong handle)
{
    Session *s = (Session *)(intptr_t)handle;
    libvlc_media_tracklist_t *menu = s->audio_menu;
    jsize count = menu ? libvlc_media_tracklist_count(menu) : 0;
    jintArray result = (*env)->NewIntArray(env, count);
    if (!result) return NULL;
    for (jsize i = 0; i < count; ++i) {
        jint encoding = source_encoding(libvlc_media_tracklist_at(menu, i));
        (*env)->SetIntArrayRegion(env, result, i, 1, &encoding);
        if ((*env)->ExceptionCheck(env)) return NULL;
    }
    return result;
}

JNIEXPORT void JNICALL JNI_METHOD(chooseTrack)(JNIEnv *env, jclass cls, jlong handle,
                                               jboolean subtitles, jint index)
{
    Session *s = (Session *)(intptr_t)handle;
    libvlc_media_tracklist_t *menu = subtitles ? s->subtitle_menu : s->audio_menu;
    if (subtitles && index == -1)
        libvlc_media_player_unselect_track_type(s->player, libvlc_track_text);
    else if (menu && index >= 0 && (size_t)index < libvlc_media_tracklist_count(menu))
        libvlc_media_player_select_track(s->player, libvlc_media_tracklist_at(menu, index));
}

// Keep VLC's language selection. A missing, undetermined or collective tag
// cannot establish that two tracks carry the same dialogue.
static bool known_language(const char *language)
{
    if (!language) return false;
    size_t n = strlen(language);
    if (n != 2 && n != 3) return false;
    if (strspn(language, "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ") != n)
        return false;
    if (n == 3 && strncasecmp(language, "qaa", 3) >= 0 && strncasecmp(language, "qtz", 3) <= 0)
        return false; // Reserved for local use.
    return strcasecmp(language, "und") && strcasecmp(language, "unk") &&
           strcasecmp(language, "mul") && strcasecmp(language, "mis") &&
           strcasecmp(language, "zxx") && strcasecmp(language, "xx") &&
           strcasecmp(language, "xxx");
}

// LibVLC exposes no commentary or accessibility flags. EsGetTitle builds
// psz_name from psz_description plus a localized language name. Only accept
// plain format/main labels, skipping unfamiliar roles in any language.
static bool main_audio_label(const char *description, const char *language)
{
    if (!description || !*description) return true;
    static const char *const words[] = {
        "main", "original", "audio", "soundtrack", "track", "default", "movie",
        "english", "french", "german", "spanish", "norwegian", "italian", "japanese",
        "stereo", "mono", "surround", "channels", "channel", "ch", "lossless",
        "truehd", "dolby", "digital", "plus", "atmos", "dd", "ddp", "ac",
        "e", "eac", "dts", "hd", "ma", "master", "dtshd", "flac", "alac",
        "pcm", "lpcm", "aac", "opus", "bit", "kbps", "mbps", "khz", "hz"
    };
    const char *p = description;
    while (*p) {
        p += strspn(p, "0123456789 .,/+-_()[]:");
        if (!*p) break;
        size_t n = strcspn(p, "0123456789 .,/+-_()[]:");
        bool match = strlen(language) == n && !strncasecmp(p, language, n);
        for (size_t i = 0; !match && i < sizeof(words)/sizeof(*words); i++)
            match = strlen(words[i]) == n && !strncasecmp(p, words[i], n);
        if (!match) return false;
        p += n;
    }
    return true;
}

static unsigned audio_rank(const libvlc_media_track_t *t, jlong mask)
{
    if (!t->u.audio) return 0;
    unsigned channels = t->u.audio->i_channels;
    if (!channels || channels > 32) return 0;
    if (channels > 8) channels = 8;
    if (mask < 0 && channels > 2) channels = 2;

    // Android AudioFormat encoding IDs. Capability only breaks ties after
    // channel count and known losslessness, since PCM decoding is available.
    static const struct { char tag[4]; bool lossless; } codecs[] = {
        {"mlpa",true}, {"mlp ",true}, {"flac",true}, {"alac",true},
        {"bpcm",true}, {"lpcm",true}, {"s16l",true}, {"s16b",true},
        {"s24l",true}, {"s24b",true}, {"s32l",true}, {"s32b",true},
        {"f32l",true}, {"f32b",true}, {"a52 ",false}, {"eac3",false},
        {"dts ",false}, {"dtsh",false}, {"mp4a",false}, {"opus",false},
        {"mpga",false}, {"mp3 ",false}, {"vorb",false}
    };
    for (size_t i = 0; i < sizeof(codecs)/sizeof(*codecs); i++) {
        if (memcmp(codecs[i].tag, &t->i_codec, 4)) continue;
        unsigned id = source_encoding(t);
        bool direct = id && mask > 0 && (mask & (INT64_C(1) << id));
        return channels * 4 + codecs[i].lossless * 2 + direct;
    }
    return 0;
}

JNIEXPORT jboolean JNICALL JNI_METHOD(preferAudio)(JNIEnv *env, jclass cls, jlong handle, jlong mask)
{
    Session *s = (Session *)(intptr_t)handle;
    libvlc_media_tracklist_t *list = libvlc_media_player_get_tracklist(s->player, libvlc_track_audio, false);
    if (!list) return JNI_FALSE;
    const libvlc_media_track_t *current = NULL, *best = NULL;
    bool changed = false;
    size_t count = libvlc_media_tracklist_count(list);
    for (size_t i = 0; i < count; ++i) {
        const libvlc_media_track_t *t = libvlc_media_tracklist_at(list, i);
        if (!t->selected) continue;
        if (current) goto done; // Respect explicit multi-track selection.
        current = t;
    }
    if (!current || !known_language(current->psz_language)) goto done;
    unsigned score = audio_rank(current, mask);
    if (!score) goto done;
    for (size_t i = 0; i < count; ++i) {
        const libvlc_media_track_t *t = libvlc_media_tracklist_at(list, i);
        if (t == current || !t->psz_language || strcasecmp(current->psz_language, t->psz_language)
                || !main_audio_label(t->psz_description, t->psz_language)) continue;
        unsigned rank = audio_rank(t, mask);
        if (rank > score) {
            score = rank;
            best = t;
        }
    }
    if (best) {
        libvlc_media_player_select_track(s->player, best);
        changed = true;
    }
done:
    libvlc_media_tracklist_delete(list);
    return changed;
}

JNIEXPORT jboolean JNICALL JNI_METHOD(changeSpeed)(JNIEnv *env, jclass cls, jlong handle, jfloat rate)
{
    Session *s = (Session *)(intptr_t)handle;
    return libvlc_media_player_set_rate(s->player, rate) == 0;
}

JNIEXPORT jobjectArray JNICALL JNI_METHOD(chapterLabels)(JNIEnv *env, jclass cls, jlong handle)
{
    Session *s = (Session *)(intptr_t)handle;
    libvlc_chapter_description_t **chapters = NULL;
    int count = libvlc_media_player_get_full_chapter_descriptions(s->player, -1, &chapters);
    if (count < 0) return labels_new(env, 0);
    jobjectArray result = labels_new(env, count);
    int current = libvlc_media_player_get_chapter(s->player);
    for (int i = 0; result && i < count; i++) {
        const libvlc_chapter_description_t *chapter = chapters[i];
        int64_t sec = chapter->i_time_offset / 1000000;
        char label[1024], time[48] = "";
        if (chapter->i_time_offset >= 0)
            snprintf(time, sizeof(time), "%" PRId64 ":%02" PRId64 ":%02" PRId64,
                     sec / 3600, sec / 60 % 60, sec % 60);
        snprintf(label, sizeof(label), "%s%d   %s   %s", current == i ? "✓  " : "",
                 i + 1, time, chapter->psz_name ? chapter->psz_name : "");
        if (!label_set(env, result, i, label)) result = NULL;
    }
    libvlc_chapter_descriptions_release(chapters, count);
    return result;
}

JNIEXPORT void JNICALL JNI_METHOD(chooseChapter)(JNIEnv *env, jclass cls, jlong handle, jint index)
{
    Session *s = (Session *)(intptr_t)handle;
    if (index >= 0 && index < libvlc_media_player_get_chapter_count(s->player))
        libvlc_media_player_set_chapter(s->player, index);
}

JNIEXPORT void JNICALL JNI_METHOD(nextFrame)(JNIEnv *env, jclass cls, jlong handle)
{
    Session *s = (Session *)(intptr_t)handle;
    libvlc_media_player_next_frame(s->player);
}

JNIEXPORT jboolean JNICALL JNI_METHOD(changeDelay)(JNIEnv *env, jclass cls, jlong handle,
                                                   jboolean subtitles, jlong microseconds)
{
    Session *s = (Session *)(intptr_t)handle;
    return (subtitles ? libvlc_video_set_spu_delay(s->player, microseconds)
                      : libvlc_audio_set_delay(s->player, microseconds)) == 0;
}

JNIEXPORT jboolean JNICALL JNI_METHOD(chooseAudioDevice)(JNIEnv *env, jclass cls,
                                                         jlong handle, jlong mask)
{
    Session *s = (Session *)(intptr_t)handle;
    // Android interprets encoded:0 as unrestricted passthrough. Use explicit PCM.
    const char *device = mask < 0 ? "stereo" : "pcm";
    char encoded[32];
    if (mask > 0) {
        snprintf(encoded, sizeof(encoded), "encoded:%" PRId64, (int64_t)mask);
        device = encoded;
    }
    return libvlc_audio_output_device_set(s->player, device) == 0;
}

JNIEXPORT jfloat JNICALL JNI_METHOD(videoRate)(JNIEnv *env, jclass cls, jlong handle)
{
    Session *s = (Session *)(intptr_t)handle;
    libvlc_media_track_t *track = libvlc_media_player_get_selected_track(s->player, libvlc_track_video);
    if (!track) return 0;
    const libvlc_video_track_t *video = track->u.video;
    float fps = video && video->i_frame_rate_den ?
        (float)video->i_frame_rate_num / video->i_frame_rate_den : 0;
    libvlc_media_track_release(track);
    return fps;
}

JNIEXPORT jboolean JNICALL JNI_METHOD(applyFit)(JNIEnv *env, jclass cls, jlong handle,
                                                 jint w, jint h, jint num, jint den,
                                                 jboolean crop, jfloat zoom)
{
    Session *s = (Session *)(intptr_t)handle;
    if (w <= 0 || h <= 0 || num < 0 || den < 0 || (!num != !den)
        || !isfinite(zoom) || zoom < .02f || zoom > 10)
        return JNI_FALSE;

    libvlc_media_player_t *mp = s->player;
    libvlc_media_track_t *track = libvlc_media_player_get_selected_track(mp, libvlc_track_video);
    const libvlc_video_track_t *v = track ? track->u.video : NULL;
    bool swap = v && v->i_orientation >= libvlc_video_orient_left_top;
    double width = v ? v->i_width : 0, height = v ? v->i_height : 0;
    // Match vout_display_GetDefaultDisplaySize: grow the longer sample axis.
    if (v && v->i_sar_num && v->i_sar_den) {
        if (v->i_sar_num > v->i_sar_den) width *= (double)v->i_sar_num / v->i_sar_den;
        else height *= (double)v->i_sar_den / v->i_sar_num;
    }
    if (track) libvlc_media_track_release(track);

    float scale = 0;
    if (zoom != 1) {
        if (!width || !height) return JNI_FALSE;
        double sx = (swap ? h : w) / width;
        double sy = (swap ? w : h) / height;
        scale = (float)((sx < sy ? sx : sy) * zoom);
        // VLC clamps absolute zoom to this range.
        if (scale < 0.1f || scale > 10.f) return JNI_FALSE;
    }

    char ratio[32];
    if (num) snprintf(ratio, sizeof ratio, "%d:%d", swap ? den : num, swap ? num : den);
    // Clear stale crop before changing DAR. Both operate on pre-rotation pixels.
    libvlc_video_set_crop_ratio(mp, 0, 0);
    libvlc_video_set_aspect_ratio(mp, num ? ratio : NULL);
    if (crop) libvlc_video_set_crop_ratio(mp, swap ? h : w, swap ? w : h);
    libvlc_video_set_display_fit(mp, scale ? libvlc_video_fit_none : libvlc_video_fit_smaller);
    libvlc_video_set_scale(mp, scale);
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL JNI_METHOD(adjustVideo)(JNIEnv *env, jclass cls, jlong handle,
                                                    jint index, jfloat value, jboolean enable)
{
    Session *s = (Session *)(intptr_t)handle;
    static const struct { unsigned option; float min, max; } controls[] = {
        {libvlc_adjust_Brightness, 0, 2},
        {libvlc_adjust_Contrast, 0, 2},
        {libvlc_adjust_Hue, -180, 180},
        {libvlc_adjust_Saturation, 0, 3},
        {libvlc_adjust_Gamma, 0.01f, 10}
    };
    if ((unsigned)index >= sizeof(controls) / sizeof(*controls) || !isfinite(value) ||
        value < controls[index].min || value > controls[index].max)
        return JNI_FALSE;
    // Set the inherited value before inserting the filter so its first frame
    // already has the requested adjustment. Later edits update its callbacks.
    libvlc_video_set_adjust_float(s->player, controls[index].option, value);
    if (s->adjusting != (bool)enable) {
        libvlc_video_set_adjust_int(s->player, libvlc_adjust_Enable, enable);
        s->adjusting = enable;
    }
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL JNI_METHOD(deinterlaceVideo)(JNIEnv *env, jclass cls, jlong handle,
                                                         jint mode)
{
    Session *s = (Session *)(intptr_t)handle;
    static const char *const modes[] = {
        "auto", NULL, "auto", "blend", "bob", "linear", "yadif", "yadif2x",
        "discard", "mean", "x", "phosphor", "ivtc"
    };
    if ((unsigned)mode >= sizeof(modes) / sizeof(*modes)) return JNI_FALSE;
    int state = mode == 0 ? -1 : mode == 1 ? 0 : 1;
    return libvlc_video_set_deinterlace(s->player, state, modes[mode]) == 0;
}

JNIEXPORT jobjectArray JNICALL JNI_METHOD(equalizerNames)(JNIEnv *env, jclass cls)
{
    jsize count = libvlc_audio_equalizer_get_preset_count();
    jobjectArray result = labels_new(env, count);
    if (!result) return NULL;
    for (jsize i = 0; i < count; ++i) {
        const char *name = libvlc_audio_equalizer_get_preset_name(i);
        if (!label_set(env, result, i, name ? name : "")) return NULL;
    }
    return result;
}

JNIEXPORT jfloatArray JNICALL JNI_METHOD(equalizerBands)(JNIEnv *env, jclass cls)
{
    jsize count = libvlc_audio_equalizer_get_band_count();
    jfloatArray result = (*env)->NewFloatArray(env, count);
    if (!result) return NULL;
    for (jsize i = 0; i < count; ++i) {
        jfloat hz = libvlc_audio_equalizer_get_band_frequency(i);
        (*env)->SetFloatArrayRegion(env, result, i, 1, &hz);
    }
    return result;
}

JNIEXPORT jfloatArray JNICALL JNI_METHOD(presetGains)(JNIEnv *env, jclass cls, jint preset)
{
    jsize count = libvlc_audio_equalizer_get_band_count();
    if (preset == -1 || preset == -2) return (*env)->NewFloatArray(env, count + 1);
    libvlc_equalizer_t *eq = libvlc_audio_equalizer_new_from_preset(preset);
    if (!eq) return (*env)->NewFloatArray(env, 0);
    jfloatArray result = (*env)->NewFloatArray(env, count + 1);
    if (result) {
        jfloat preamp = libvlc_audio_equalizer_get_preamp(eq);
        (*env)->SetFloatArrayRegion(env, result, 0, 1, &preamp);
        for (jsize i = 0; i < count; ++i) {
            jfloat db = libvlc_audio_equalizer_get_amp_at_index(eq, i);
            (*env)->SetFloatArrayRegion(env, result, i + 1, 1, &db);
        }
    }
    libvlc_audio_equalizer_release(eq);
    return result;
}

JNIEXPORT jboolean JNICALL JNI_METHOD(applyEqualizer)(JNIEnv *env, jclass cls, jlong handle,
                                                      jint preset, jfloat preamp, jfloatArray gains)
{
    Session *s = (Session *)(intptr_t)handle;
    if (preset == -1) return libvlc_media_player_set_equalizer(s->player, NULL) == 0;
    libvlc_equalizer_t *eq = preset == -2 ? libvlc_audio_equalizer_new()
                                         : libvlc_audio_equalizer_new_from_preset(preset);
    if (!eq) return false;
    bool ok = true;
    if (preset == -2) {
        jsize count = libvlc_audio_equalizer_get_band_count();
        ok = gains && (*env)->GetArrayLength(env, gains) == count &&
             fabsf(preamp) <= 20.f && libvlc_audio_equalizer_set_preamp(eq, preamp) == 0;
        for (jsize i = 0; ok && i < count; ++i) {
            jfloat db;
            (*env)->GetFloatArrayRegion(env, gains, i, 1, &db);
            ok = !(*env)->ExceptionCheck(env) && fabsf(db) <= 20.f &&
                 libvlc_audio_equalizer_set_amp_at_index(eq, db, i) == 0;
        }
    }
    if (ok) ok = libvlc_media_player_set_equalizer(s->player, eq) == 0;
    libvlc_audio_equalizer_release(eq);
    return ok;
}

JNIEXPORT jboolean JNICALL JNI_METHOD(readSpectrum)(JNIEnv *env, jclass cls, jlong handle, jfloatArray dst)
{
    Session *s = (Session *)(intptr_t)handle;
    if (!s || s->levels[0] < 0 || !dst || (*env)->GetArrayLength(env,dst)<90) return JNI_FALSE;
    float snapshot[90];
    int packets = 0;
    while (packets < 64 && recv(s->levels[0],snapshot,sizeof snapshot,MSG_DONTWAIT) == sizeof snapshot)
        packets++;
    if (packets) (*env)->SetFloatArrayRegion(env,dst,0,90,snapshot);
    return packets ? JNI_TRUE : JNI_FALSE;
}

// Used by extras.c.
#include "session.h"
libvlc_media_player_t *craft_player(jlong handle) { return ((Session *)(intptr_t)handle)->player; }
libvlc_media_tracklist_t *craft_subtitle_menu(jlong handle) { return ((Session *)(intptr_t)handle)->subtitle_menu; }

// Disc titles in VLC order: flags, length in ms and name, separated by tabs.
JNIEXPORT jobjectArray JNICALL JNI_METHOD(titleRows)(JNIEnv *env, jclass cls, jlong handle)
{
    libvlc_media_player_t *player = ((Session *)(intptr_t)handle)->player;
    libvlc_title_description_t **titles = NULL;
    int count = libvlc_media_player_get_full_title_descriptions(player, &titles);
    if (count < 0) return labels_new(env, 0);
    jobjectArray result = labels_new(env, count);
    for (int i = 0; result && i < count; i++) {
        char row[640];
        snprintf(row, sizeof(row), "%u\t%" PRId64 "\t%s", titles[i]->i_flags,
                 titles[i]->i_duration / 1000, titles[i]->psz_name ? titles[i]->psz_name : "");
        if (!label_set(env, result, i, row)) result = NULL;
    }
    libvlc_title_descriptions_release(titles, count);
    return result;
}

JNIEXPORT jint JNICALL JNI_METHOD(currentTitle)(JNIEnv *env, jclass cls, jlong handle)
{
    return libvlc_media_player_get_title(((Session *)(intptr_t)handle)->player);
}

JNIEXPORT void JNICALL JNI_METHOD(chooseTitle)(JNIEnv *env, jclass cls, jlong handle, jint index)
{
    libvlc_media_player_t *player = ((Session *)(intptr_t)handle)->player;
    if (index >= 0 && index < libvlc_media_player_get_title_count(player))
        libvlc_media_player_set_title(player, index);
}

JNIEXPORT jint JNICALL JNI_METHOD(currentChapter)(JNIEnv *env, jclass cls, jlong handle)
{
    return libvlc_media_player_get_chapter(((Session *)(intptr_t)handle)->player);
}

// Engines built before this call existed lack the export, so look it up.
typedef bool (*disc_menu_fn)(libvlc_media_player_t *);
static disc_menu_fn disc_menu(void)
{
    return (disc_menu_fn)dlsym(RTLD_DEFAULT, "libvlc_media_player_is_disc_menu");
}

// -1 when the engine cannot tell, otherwise whether a Blu-ray menu is on screen.
JNIEXPORT jint JNICALL JNI_METHOD(menuVisible)(JNIEnv *env, jclass cls, jlong handle)
{
    disc_menu_fn visible = disc_menu();
    return visible ? visible(((Session *)(intptr_t)handle)->player) : -1;
}

JNIEXPORT jboolean JNICALL JNI_METHOD(discControls)(JNIEnv *env, jclass cls)
{
    return disc_menu() != NULL;
}

JNIEXPORT void JNICALL JNI_METHOD(topMenu)(JNIEnv *env, jclass cls, jlong handle)
{
    libvlc_media_player_t *player = ((Session *)(intptr_t)handle)->player;
    // Newer engines close a parent panel first and fall back to the popup menu.
    if (disc_menu()) libvlc_media_player_navigate(player, 6);
    else libvlc_media_player_set_title(player, 0);
}
