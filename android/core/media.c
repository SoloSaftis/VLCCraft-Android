// SPDX-License-Identifier: GPL-2.0-or-later
// Browsing, discovery, metadata, conversion and renderer selection.
#include "io_github_solosaftis_vlccraft_core_Media.h"
#include "media.h"
#include <stdatomic.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <fcntl.h>
#include <android/log.h>

#define JNI_METHOD(name) Java_io_github_solosaftis_vlccraft_core_Media_##name

static JavaVM *vm;
static jclass media_class;
static jmethodID on_login, on_question, on_dismiss, on_parsed, on_found, on_renderer;

JNIEXPORT void JNICALL JNI_METHOD(setup)(JNIEnv *env, jclass cls)
{
    if (media_class) return;
    (*env)->GetJavaVM(env, &vm);
    on_login = (*env)->GetStaticMethodID(env, cls, "onLogin", "(J[B[B[B)V");
    on_question = (*env)->GetStaticMethodID(env, cls, "onQuestion", "(J[B[B[B[B[B)V");
    on_dismiss = (*env)->GetStaticMethodID(env, cls, "onDismiss", "(J)V");
    on_parsed = (*env)->GetStaticMethodID(env, cls, "onParsed", "(JI[[B[[B[[B)V");
    on_found = (*env)->GetStaticMethodID(env, cls, "onFound", "(J[[B)V");
    on_renderer = (*env)->GetStaticMethodID(env, cls, "onRenderer", "(JJZI[B[B)V");
    if (!(*env)->ExceptionCheck(env)) media_class = (*env)->NewGlobalRef(env, cls);
}

// VLC calls back on its own threads. Attach for the call, then let go again.
static JNIEnv *enter(bool *attached)
{
    JNIEnv *env = NULL;
    *attached = false;
    if (!vm) return NULL;
    if ((*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6) == JNI_OK) {
        if ((*env)->PushLocalFrame(env, 16)) return NULL;
        return env;
    }
    if ((*vm)->AttachCurrentThread(vm, &env, NULL) != JNI_OK) return NULL;
    *attached = true;
    if ((*env)->PushLocalFrame(env, 16)) { (*vm)->DetachCurrentThread(vm); return NULL; }
    return env;
}

static void leave(JNIEnv *env, bool attached)
{
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
    (*env)->PopLocalFrame(env, NULL);
    if (attached) (*vm)->DetachCurrentThread(vm);
}

static jbyteArray utf8(JNIEnv *env, const char *value)
{
    if (!value || (*env)->ExceptionCheck(env)) return NULL;
    jsize n = (jsize)strlen(value);
    jbyteArray out = (*env)->NewByteArray(env, n);
    if (out) (*env)->SetByteArrayRegion(env, out, 0, n, (const jbyte *)value);
    return out;
}

// Java passes NUL-terminated UTF-8.
static char *text(JNIEnv *env, jbyteArray value)
{
    if (!value) return NULL;
    jsize n = (*env)->GetArrayLength(env, value);
    char *out = malloc((size_t)n + 1);
    if (!out) return NULL;
    (*env)->GetByteArrayRegion(env, value, 0, n, (jbyte *)out);
    out[n] = 0;
    return out;
}

/* Dialogs */

static void show_login(void *data, libvlc_dialog_id *id, const char *title, const char *body,
                       const char *user, bool store)
{
    (void)data; (void)store;
    bool attached;
    JNIEnv *env = enter(&attached);
    if (!env) { libvlc_dialog_dismiss(id); return; }
    jbyteArray args[] = { utf8(env, title), utf8(env, body), utf8(env, user) };
    if (!(*env)->ExceptionCheck(env))
        (*env)->CallStaticVoidMethod(env, media_class, on_login, (jlong)(intptr_t)id,
            args[0], args[1], args[2]);
    if ((*env)->ExceptionCheck(env)) libvlc_dialog_dismiss(id);
    leave(env, attached);
}

static void show_question(void *data, libvlc_dialog_id *id, const char *title, const char *body,
                          libvlc_dialog_question_type type, const char *cancel,
                          const char *first, const char *second)
{
    (void)data; (void)type;
    bool attached;
    JNIEnv *env = enter(&attached);
    if (!env) { libvlc_dialog_dismiss(id); return; }
    jbyteArray args[] = { utf8(env, title), utf8(env, body), utf8(env, cancel), utf8(env, first), utf8(env, second) };
    if (!(*env)->ExceptionCheck(env))
        (*env)->CallStaticVoidMethod(env, media_class, on_question, (jlong)(intptr_t)id,
            args[0], args[1], args[2], args[3], args[4]);
    if ((*env)->ExceptionCheck(env)) libvlc_dialog_dismiss(id);
    leave(env, attached);
}

static void cancel_dialog(void *data, libvlc_dialog_id *id)
{
    (void)data;
    bool attached;
    JNIEnv *env = enter(&attached);
    if (!env) { libvlc_dialog_dismiss(id); return; }
    // Java owns the identifier and dismisses it unless it was answered already.
    (*env)->CallStaticVoidMethod(env, media_class, on_dismiss, (jlong)(intptr_t)id);
    leave(env, attached);
}

static const libvlc_dialog_cbs dialogs = {
    .pf_display_login = show_login,
    .pf_display_question = show_question,
    .pf_cancel = cancel_dialog,
};

JNIEXPORT void JNICALL JNI_METHOD(answerLogin)(JNIEnv *env, jclass cls, jlong id, jbyteArray user, jbyteArray password)
{
    (void)cls;
    char *u = text(env, user), *p = text(env, password);
    if (u && p) libvlc_dialog_post_login((libvlc_dialog_id *)(intptr_t)id, u, p, false);
    else libvlc_dialog_dismiss((libvlc_dialog_id *)(intptr_t)id);
    if (p) memset(p, 0, strlen(p));
    free(u);
    free(p);
}

JNIEXPORT void JNICALL JNI_METHOD(answerQuestion)(JNIEnv *env, jclass cls, jlong id, jint action)
{
    (void)env; (void)cls;
    if (action > 0) libvlc_dialog_post_action((libvlc_dialog_id *)(intptr_t)id, action);
    else libvlc_dialog_dismiss((libvlc_dialog_id *)(intptr_t)id);
}

/* Renderer selection shared with the next playback session */

static pthread_mutex_t renderer_lock = PTHREAD_MUTEX_INITIALIZER;
static libvlc_renderer_item_t *renderer;

JNIEXPORT void JNICALL JNI_METHOD(selectRenderer)(JNIEnv *env, jclass cls, jlong item)
{
    (void)env; (void)cls;
    libvlc_renderer_item_t *next = (libvlc_renderer_item_t *)(intptr_t)item;
    if (next) libvlc_renderer_item_retain(next);
    pthread_mutex_lock(&renderer_lock);
    libvlc_renderer_item_t *old = renderer;
    renderer = next;
    pthread_mutex_unlock(&renderer_lock);
    if (old) libvlc_renderer_item_release(old);
}

JNIEXPORT void JNICALL JNI_METHOD(releaseRenderer)(JNIEnv *env, jclass cls, jlong item)
{
    (void)env; (void)cls;
    if (item) libvlc_renderer_item_release((libvlc_renderer_item_t *)(intptr_t)item);
}

static void add_options(JNIEnv *env, libvlc_media_t *media, jobjectArray options)
{
    jsize n = options ? (*env)->GetArrayLength(env, options) : 0;
    for (jsize i = 0; i < n; ++i) {
        jstring row = (*env)->GetObjectArrayElement(env, options, i);
        const char *value = row ? (*env)->GetStringUTFChars(env, row, NULL) : NULL;
        if (value && value[0] == ':') libvlc_media_add_option(media, value);
        if (value) (*env)->ReleaseStringUTFChars(env, row, value);
        if (row) (*env)->DeleteLocalRef(env, row);
    }
}

void craft_prepare(libvlc_instance_t *instance, libvlc_media_player_t *player, bool network)
{
    if (network && media_class) libvlc_dialog_set_callbacks(instance, &dialogs, NULL);
    pthread_mutex_lock(&renderer_lock);
    if (renderer) libvlc_media_player_set_renderer(player, renderer);
    pthread_mutex_unlock(&renderer_lock);
}

/* Browser context */

typedef struct {
    libvlc_media_discoverer_t *discoverer;
    libvlc_renderer_discoverer_t *renderers;
} Source;

typedef struct {
    libvlc_instance_t *instance;
    libvlc_parser_t *parser;
    pthread_mutex_t lock;
    libvlc_parser_task *task; // The one user-visible request, for cancelling.
    Source sources[24];
    int count;
} Context;

typedef struct {
    Context *context;
    jlong request;
    int fd;
} Request;

JNIEXPORT jlong JNICALL JNI_METHOD(create)(JNIEnv *env, jclass cls)
{
    (void)env; (void)cls;
    Context *c = calloc(1, sizeof(*c));
    if (!c) return 0;
    // List subtitle files as items of their own. By default VLC hides those that match a video,
    // and then neither the subtitle picker nor the sidecar lookup sees them.
    const char *args[] = {"--no-video-title-show", "--quiet", "--ignore-filetypes=", "--no-sub-autodetect-file"};
    c->instance = libvlc_new(4, args);
    if (!c->instance) { free(c); return 0; }
    libvlc_dialog_set_callbacks(c->instance, &dialogs, NULL);
    // A login prompt can wait on the user. Requests are cancelled explicitly.
    const struct libvlc_parser_cfg cfg = { .version = 0, .max_parser_threads = 1, .timeout = 0 };
    c->parser = libvlc_parser_new(c->instance, &cfg);
    if (!c->parser) { libvlc_release(c->instance); free(c); return 0; }
    pthread_mutex_init(&c->lock, NULL);
    return (jlong)(intptr_t)c;
}

JNIEXPORT void JNICALL JNI_METHOD(stopSources)(JNIEnv *env, jclass cls, jlong handle)
{
    (void)env; (void)cls;
    Context *c = (Context *)(intptr_t)handle;
    for (int i = 0; i < c->count; ++i) {
        if (c->sources[i].discoverer) {
            libvlc_media_discoverer_stop(c->sources[i].discoverer);
            libvlc_media_discoverer_destroy(c->sources[i].discoverer);
        }
        if (c->sources[i].renderers) {
            libvlc_renderer_discoverer_stop(c->sources[i].renderers);
            libvlc_renderer_discoverer_destroy(c->sources[i].renderers);
        }
    }
    // The next search fills only one pointer of a slot.
    memset(c->sources, 0, sizeof(c->sources));
    c->count = 0;
}

JNIEXPORT void JNICALL JNI_METHOD(destroy)(JNIEnv *env, jclass cls, jlong handle)
{
    Context *c = (Context *)(intptr_t)handle;
    JNI_METHOD(stopSources)(env, cls, handle);
    libvlc_parser_destroy(c->parser);
    libvlc_release(c->instance);
    pthread_mutex_destroy(&c->lock);
    free(c);
}

static jobjectArray strings(JNIEnv *env, int count)
{
    jclass bytes = (*env)->FindClass(env, "[B");
    return bytes ? (*env)->NewObjectArray(env, count, bytes, NULL) : NULL;
}

static void put(JNIEnv *env, jobjectArray rows, int index, const char *value)
{
    if (!value) return;
    jbyteArray item = utf8(env, value);
    (*env)->SetObjectArrayElement(env, rows, index, item);
    (*env)->DeleteLocalRef(env, item);
}

static void put_number(JNIEnv *env, jobjectArray rows, int index, long long value)
{
    char number[32];
    snprintf(number, sizeof number, "%lld", value);
    put(env, rows, index, number);
}

static void put_meta(JNIEnv *env, jobjectArray rows, int index, libvlc_media_t *media, libvlc_meta_t type)
{
    char *value = libvlc_media_get_meta(media, type);
    put(env, rows, index, value);
    if (value) libvlc_free(value);
}

enum { ITEM_FIELDS = 6 };
// name, MRL, type, duration in ms, size, artwork
static void put_item(JNIEnv *env, jobjectArray rows, int at, libvlc_media_t *media)
{
    char *mrl = libvlc_media_get_mrl(media);
    put_meta(env, rows, at, media, libvlc_meta_Title);
    put(env, rows, at + 1, mrl);
    if (mrl) libvlc_free(mrl);
    put_number(env, rows, at + 2, libvlc_media_get_type(media));
    put_number(env, rows, at + 3, libvlc_media_get_duration(media) / 1000);
    uint64_t size = 0;
    if (libvlc_media_get_filestat(media, libvlc_media_filestat_size, &size) != 1) size = 0;
    put_number(env, rows, at + 4, (long long)size);
    put_meta(env, rows, at + 5, media, libvlc_meta_ArtworkURL);
}

static jobjectArray metadata(JNIEnv *env, libvlc_media_t *media)
{
    char **names = NULL;
    unsigned extra = libvlc_media_get_meta_extra_names(media, &names);
    if (extra > 200) extra = 200;
    const int fixed = libvlc_meta_Compilation + 1;
    jobjectArray rows = strings(env, fixed + (int)extra * 2);
    if (rows) {
        for (int i = 0; i < fixed; ++i) put_meta(env, rows, i, media, i);
        for (unsigned i = 0; i < extra; ++i) {
            char *value = libvlc_media_get_meta_extra(media, names[i]);
            put(env, rows, fixed + (int)i * 2, names[i]);
            put(env, rows, fixed + (int)i * 2 + 1, value);
            if (value) libvlc_free(value);
        }
    }
    if (names) libvlc_media_meta_extra_names_release(names, extra);
    return rows;
}

static void describe_track(const libvlc_media_track_t *t, char *out, size_t size)
{
    char code[5] = {0}, original[5] = {0};
    memcpy(code, &t->i_codec, 4);
    memcpy(original, &t->i_original_fourcc, 4);
    for (int i = 0; i < 4; ++i) {
        if (code[i] && (code[i] < 32 || code[i] > 126)) code[i] = '?';
        if (original[i] && (original[i] < 32 || original[i] > 126)) original[i] = '?';
    }
    const char *name = libvlc_media_get_codec_description(t->i_type, t->i_codec);
    const char *kind = t->i_type == libvlc_track_audio ? "Audio" : t->i_type == libvlc_track_video ? "Video"
                     : t->i_type == libvlc_track_text ? "Subtitle" : "Data";
    // Lines are split into "Label\tValue" rows on the Java side.
    int n = snprintf(out, size, "%s\nCodec\t%s (%s)\n", kind, name && *name ? name : "Unknown", code);
#define ADD(...) do { if (n > 0 && (size_t)n < size) n += snprintf(out + n, size - (size_t)n, __VA_ARGS__); } while (0)
    if (original[0] && strcmp(original, code)) ADD("Container codec tag\t%s\n", original);
    if (t->psz_language && *t->psz_language) ADD("Language\t%s\n", t->psz_language);
    if (t->psz_description && *t->psz_description) ADD("Description\t%.200s\n", t->psz_description);
    if (t->i_profile >= 0) ADD("Codec profile\t%d\n", t->i_profile);
    if (t->i_level >= 0) ADD("Codec level\t%d\n", t->i_level);
    if (t->i_bitrate) ADD("Bitrate\t%.0f kb/s\n", t->i_bitrate / 1000.);
    if (t->i_type == libvlc_track_audio && t->u.audio) {
        ADD("Channels\t%u\nSample rate\t%u Hz\n", t->u.audio->i_channels, t->u.audio->i_rate);
    } else if (t->i_type == libvlc_track_video && t->u.video) {
        const libvlc_video_track_t *v = t->u.video;
        ADD("Resolution\t%u × %u\n", v->i_width, v->i_height);
        if (v->i_frame_rate_num && v->i_frame_rate_den)
            ADD("Frame rate\t%.3f fps\n", (double)v->i_frame_rate_num / v->i_frame_rate_den);
        if (v->i_sar_num && v->i_sar_den) ADD("Pixel aspect ratio\t%u:%u\n", v->i_sar_num, v->i_sar_den);
        static const char *const turns[] = {"Top left", "Top right", "Bottom left", "Bottom right",
                                            "Left top", "Left bottom", "Right top", "Right bottom"};
        if ((unsigned)v->i_orientation < 8) ADD("Orientation\t%s\n", turns[v->i_orientation]);
        if (v->i_projection == libvlc_video_projection_equirectangular) ADD("Projection\t360°\n");
    } else if (t->i_type == libvlc_track_text && t->u.subtitle && t->u.subtitle->psz_encoding)
        ADD("Encoding\t%s\n", t->u.subtitle->psz_encoding);
#undef ADD
}

static jobjectArray track_list(JNIEnv *env, libvlc_media_t *media)
{
    libvlc_media_tracklist_t *lists[3];
    const libvlc_track_type_t types[3] = {libvlc_track_video, libvlc_track_audio, libvlc_track_text};
    size_t total = 0;
    for (int i = 0; i < 3; ++i) {
        lists[i] = libvlc_media_get_tracklist(media, types[i]);
        if (lists[i]) total += libvlc_media_tracklist_count(lists[i]);
    }
    if (total > 200) total = 200;
    jobjectArray rows = strings(env, (int)total);
    int at = 0;
    for (int i = 0; i < 3; ++i) {
        if (!lists[i]) continue;
        size_t n = libvlc_media_tracklist_count(lists[i]);
        for (size_t j = 0; rows && j < n && at < (int)total; ++j) {
            char body[1024];
            describe_track(libvlc_media_tracklist_at(lists[i], j), body, sizeof body);
            put(env, rows, at++, body);
        }
        libvlc_media_tracklist_delete(lists[i]);
    }
    return rows;
}

static void parsed(void *opaque, libvlc_parser_task *task, libvlc_parser_status_t status)
{
    Request *r = opaque;
    Context *c = r->context;
    bool attached;
    JNIEnv *env = enter(&attached);
    if (env) {
        libvlc_media_t *media = libvlc_parser_task_get_media(task);
        libvlc_media_list_t *children = libvlc_media_subitems(media);
        int count = 0;
        jobjectArray items = NULL;
        if (children) {
            libvlc_media_list_lock(children);
            count = libvlc_media_list_count(children);
            // Bound the JNI transfer. Folders beyond this need a narrower path.
            if (count > 20000) count = 20000;
            items = strings(env, count * ITEM_FIELDS);
            for (int i = 0; items && i < count; ++i) {
                libvlc_media_t *child = libvlc_media_list_item_at_index(children, i);
                if (!child) continue;
                put_item(env, items, i * ITEM_FIELDS, child);
                libvlc_media_release(child);
            }
            libvlc_media_list_unlock(children);
            libvlc_media_list_release(children);
        }
        (*env)->CallStaticVoidMethod(env, media_class, on_parsed, r->request, (jint)status,
            items, metadata(env, media), track_list(env, media));
        leave(env, attached);
    }
    pthread_mutex_lock(&c->lock);
    if (c->task == task) c->task = NULL;
    pthread_mutex_unlock(&c->lock);
    if (r->fd >= 0) close(r->fd);
    free(r);
    libvlc_parser_task_release(task);
}

static const struct libvlc_parser_cbs parser_callbacks = { .version = 0, .on_parsed = parsed };

JNIEXPORT jboolean JNICALL JNI_METHOD(parse)(JNIEnv *env, jclass cls, jlong handle, jlong request,
    jbyteArray location, jint fd, jobjectArray options, jboolean network, jboolean interact)
{
    (void)cls;
    Context *c = (Context *)(intptr_t)handle;
    Request *r = calloc(1, sizeof(*r));
    if (!r) return JNI_FALSE;
    r->context = c;
    r->request = request;
    r->fd = fd >= 0 ? fcntl(fd, F_DUPFD_CLOEXEC, 0) : -1;
    char *mrl = text(env, location);
    libvlc_media_t *media = r->fd >= 0 ? libvlc_media_new_fd(r->fd) : mrl ? libvlc_media_new_location(mrl) : NULL;
    free(mrl);
    libvlc_parser_task *task = NULL;
    if (media) {
        add_options(env, media, options);
        const libvlc_parser_request_t req = { .version = 0, .media = media,
            .parse_flags = libvlc_media_parse | libvlc_media_fetch_local |
                (network ? libvlc_media_fetch_network : 0) | (interact ? libvlc_media_do_interact : 0) };
        task = libvlc_parser_task_new_parse(c->parser, &req, &parser_callbacks, r);
        libvlc_media_release(media);
    }
    if (task) {
        pthread_mutex_lock(&c->lock);
        c->task = task;
        pthread_mutex_unlock(&c->lock);
        if (libvlc_parser_submit(c->parser, task) == 0) return JNI_TRUE;
        pthread_mutex_lock(&c->lock);
        c->task = NULL;
        pthread_mutex_unlock(&c->lock);
        libvlc_parser_task_release(task);
    }
    if (r->fd >= 0) close(r->fd);
    free(r);
    return JNI_FALSE;
}

JNIEXPORT void JNICALL JNI_METHOD(cancel)(JNIEnv *env, jclass cls, jlong handle)
{
    (void)env; (void)cls;
    // NULL cancels everything queued on this parser. Callbacks still run.
    libvlc_parser_cancel_request(((Context *)(intptr_t)handle)->parser, NULL);
}

/* Discovery */

static void media_added(void *opaque, libvlc_media_t *parent, libvlc_media_t *media)
{
    (void)parent;
    bool attached;
    JNIEnv *env = enter(&attached);
    if (!env) return;
    jobjectArray row = strings(env, ITEM_FIELDS);
    if (row) {
        put_item(env, row, 0, media);
        (*env)->CallStaticVoidMethod(env, media_class, on_found, (jlong)(intptr_t)opaque, row);
    }
    leave(env, attached);
}

static void media_removed(void *opaque, libvlc_media_t *media) { (void)opaque; (void)media; }

static const struct libvlc_media_discoverer_cbs discovery_callbacks = {
    .version = 0, .on_media_added = media_added, .on_media_removed = media_removed
};

JNIEXPORT jint JNICALL JNI_METHOD(discover)(JNIEnv *env, jclass cls, jlong handle, jlong request)
{
    (void)env; (void)cls;
    Context *c = (Context *)(intptr_t)handle;
    libvlc_media_discoverer_description_t **found = NULL;
    size_t n = libvlc_media_discoverer_list_get(c->instance, libvlc_media_discoverer_lan, &found);
    int started = 0;
    for (size_t i = 0; i < n && c->count < 24; ++i) {
        libvlc_media_discoverer_t *d = libvlc_media_discoverer_new(c->instance, found[i]->psz_name,
            &discovery_callbacks, (void *)(intptr_t)request);
        if (!d) continue;
        if (libvlc_media_discoverer_start(d)) { libvlc_media_discoverer_destroy(d); continue; }
        c->sources[c->count++].discoverer = d;
        ++started;
        __android_log_print(ANDROID_LOG_INFO, "VLCCraft", "Discovery started: %s", found[i]->psz_name);
    }
    if (found) libvlc_media_discoverer_list_release(found, n);
    return started;
}

static void renderer_event(void *opaque, libvlc_renderer_item_t *item, bool added)
{
    bool attached;
    JNIEnv *env = enter(&attached);
    if (!env) return;
    if (added) libvlc_renderer_item_retain(item); // Java releases it.
    (*env)->CallStaticVoidMethod(env, media_class, on_renderer, (jlong)(intptr_t)opaque,
        (jlong)(intptr_t)item, (jboolean)added, (jint)libvlc_renderer_item_flags(item),
        utf8(env, libvlc_renderer_item_name(item)), utf8(env, libvlc_renderer_item_type(item)));
    leave(env, attached);
}
static void renderer_added(void *opaque, libvlc_renderer_item_t *item) { renderer_event(opaque, item, true); }
static void renderer_removed(void *opaque, libvlc_renderer_item_t *item) { renderer_event(opaque, item, false); }
static const struct libvlc_renderer_discoverer_cbs renderer_callbacks = {
    .version = 0, .on_item_added = renderer_added, .on_item_removed = renderer_removed
};

JNIEXPORT jint JNICALL JNI_METHOD(discoverRenderers)(JNIEnv *env, jclass cls, jlong handle, jlong request)
{
    (void)env; (void)cls;
    Context *c = (Context *)(intptr_t)handle;
    libvlc_rd_description_t **found = NULL;
    size_t n = libvlc_renderer_discoverer_list_get(c->instance, &found);
    int started = 0;
    for (size_t i = 0; i < n && c->count < 24; ++i) {
        libvlc_renderer_discoverer_t *d = libvlc_renderer_discoverer_new(c->instance, found[i]->psz_name,
            &renderer_callbacks, (void *)(intptr_t)request);
        if (!d) continue;
        if (libvlc_renderer_discoverer_start(d)) { libvlc_renderer_discoverer_destroy(d); continue; }
        c->sources[c->count++].renderers = d;
        ++started;
        __android_log_print(ANDROID_LOG_INFO, "VLCCraft", "Renderer discovery started: %s", found[i]->psz_name);
    }
    if (found) libvlc_renderer_discoverer_list_release(found, n);
    return started;
}

/* Metadata. Values pair with keys, an empty value clears the field. */

JNIEXPORT jboolean JNICALL JNI_METHOD(saveMeta)(JNIEnv *env, jclass cls, jlong handle, jbyteArray path,
                                               jintArray keys, jobjectArray values)
{
    (void)cls;
    Context *c = (Context *)(intptr_t)handle;
    char *file = text(env, path);
    libvlc_media_t *media = file ? libvlc_media_new_path(file) : NULL;
    free(file);
    if (!media) return JNI_FALSE;
    jsize n = (*env)->GetArrayLength(env, keys);
    jint *ids = (*env)->GetIntArrayElements(env, keys, NULL);
    for (jsize i = 0; ids && i < n; ++i) {
        jbyteArray row = (*env)->GetObjectArrayElement(env, values, i);
        char *value = text(env, row);
        if (value && ids[i] >= 0 && ids[i] <= libvlc_meta_Compilation)
            libvlc_media_set_meta(media, ids[i], value);
        free(value);
        (*env)->DeleteLocalRef(env, row);
    }
    if (ids) (*env)->ReleaseIntArrayElements(env, keys, ids, JNI_ABORT);
    int ok = libvlc_media_save_meta(c->instance, media);
    libvlc_media_release(media);
    return ok != 0;
}

/* Conversion */

typedef struct {
    libvlc_instance_t *instance;
    libvlc_media_player_t *player;
    atomic_int state;
    int fd;
} Job;

static void job_state(void *opaque, libvlc_state_t state) { atomic_store(&((Job *)opaque)->state, state); }
static const struct libvlc_media_player_cbs job_callbacks = { .on_state_changed = job_state };

JNIEXPORT void JNICALL JNI_METHOD(endConvert)(JNIEnv *env, jclass cls, jlong handle)
{
    (void)env; (void)cls;
    Job *j = (Job *)(intptr_t)handle;
    if (j->player) libvlc_media_player_release(j->player);
    if (j->instance) libvlc_release(j->instance);
    if (j->fd >= 0) close(j->fd);
    free(j);
}

JNIEXPORT jlong JNICALL JNI_METHOD(convert)(JNIEnv *env, jclass cls, jbyteArray location, jint fd, jobjectArray options)
{
    Job *j = calloc(1, sizeof(*j));
    if (!j) return 0;
    atomic_init(&j->state, libvlc_Opening);
    j->fd = fd >= 0 ? fcntl(fd, F_DUPFD_CLOEXEC, 0) : -1;
    const char *args[] = {"--no-video-title-show", "--quiet"};
    j->instance = libvlc_new(2, args);
    if (j->instance) {
        libvlc_dialog_set_callbacks(j->instance, &dialogs, NULL);
        j->player = libvlc_media_player_new(j->instance, &job_callbacks, j);
    }
    char *mrl = text(env, location);
    libvlc_media_t *media = j->fd >= 0 ? libvlc_media_new_fd(j->fd) : mrl ? libvlc_media_new_location(mrl) : NULL;
    free(mrl);
    bool ok = false;
    if (media) {
        add_options(env, media, options);
        if (j->player) {
            libvlc_media_player_set_media(j->player, media);
            ok = libvlc_media_player_play(j->player) == 0;
        }
        libvlc_media_release(media);
    }
    if (ok) return (jlong)(intptr_t)j;
    JNI_METHOD(endConvert)(env, cls, (jlong)(intptr_t)j);
    return 0;
}

// state, position in ms, length in ms
JNIEXPORT jlongArray JNICALL JNI_METHOD(convertStatus)(JNIEnv *env, jclass cls, jlong handle)
{
    (void)cls;
    Job *j = (Job *)(intptr_t)handle;
    jlong v[3] = { atomic_load(&j->state), libvlc_media_player_get_time(j->player) / 1000,
                   libvlc_media_player_get_length(j->player) / 1000 };
    jlongArray out = (*env)->NewLongArray(env, 3);
    if (out) (*env)->SetLongArrayRegion(env, out, 0, 3, v);
    return out;
}

/* Extras for a running player */

JNIEXPORT jboolean JNICALL JNI_METHOD(slave)(JNIEnv *env, jclass cls, jlong player, jboolean subtitle, jbyteArray uri)
{
    (void)cls;
    char *mrl = text(env, uri);
    if (!mrl) return JNI_FALSE;
    int result = libvlc_media_player_add_slave(craft_media_player(player),
        subtitle ? libvlc_media_slave_type_subtitle : libvlc_media_slave_type_audio, mrl, true);
    free(mrl);
    return result == 0;
}

JNIEXPORT void JNICALL JNI_METHOD(record)(JNIEnv *env, jclass cls, jlong player, jboolean enable, jbyteArray folder)
{
    (void)cls;
    char *path = text(env, folder);
    libvlc_media_player_record(craft_media_player(player), enable, path);
    free(path);
}
