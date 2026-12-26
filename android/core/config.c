// SPDX-License-Identifier: GPL-2.0-or-later
// Option metadata, module list and messages of the bundled engine.
#include "io_github_solosaftis_vlccraft_core_Engine.h"
#include "bridge.h"
#include <vlc_common.h>
#include <vlc_plugin.h>
#include <vlc_modules.h>
#include <vlc_configuration.h>
#include <vlc_config_cat.h>
#include <android/log.h>
#include <pthread.h>
#include <stdarg.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#define JNI_METHOD(name) Java_io_github_solosaftis_vlccraft_core_Engine_##name

void craft_put(struct craft_text *t, const char *format, ...)
{
    if (t->failed) return;
    for (;;) {
        va_list ap;
        va_start(ap, format);
        size_t left = t->size - t->used;
        int n = vsnprintf(t->data ? t->data + t->used : NULL, left, format, ap);
        va_end(ap);
        if (n < 0) { t->failed = true; return; }
        if ((size_t)n < left) { t->used += n; return; }
        size_t size = (t->size ? t->size * 2 : 4096) + n;
        char *grown = realloc(t->data, size);
        if (!grown) { t->failed = true; return; }
        t->data = grown;
        t->size = size;
    }
}

// Engine and media texts could hold a separator. Replace control characters.
void craft_field(struct craft_text *t, const char *value)
{
    size_t from = t->used;
    craft_put(t, "%s", value ? value : "");
    for (size_t i = from; !t->failed && i < t->used; ++i)
        if ((unsigned char)t->data[i] < 32 && t->data[i] != '\n') t->data[i] = ' ';
    craft_put(t, "\x1f");
}

jbyteArray craft_bytes(JNIEnv *env, struct craft_text *t)
{
    jbyteArray result = NULL;
    if (!t->failed && (result = (*env)->NewByteArray(env, t->used)) && t->used)
        (*env)->SetByteArrayRegion(env, result, 0, t->used, (const jbyte *)t->data);
    free(t->data);
    return result;
}

static const char *type_name(int type)
{
    switch (type) {
        case CONFIG_ITEM_FLOAT: return "float";
        case CONFIG_ITEM_INTEGER: return "integer";
        case CONFIG_ITEM_RGB: return "color";
        case CONFIG_ITEM_BOOL: return "boolean";
        case CONFIG_ITEM_PASSWORD: return "password";
        case CONFIG_ITEM_KEY: return "key";
        case CONFIG_ITEM_MODULE: case CONFIG_ITEM_MODULE_CAT: return "module";
        case CONFIG_ITEM_MODULE_LIST: case CONFIG_ITEM_MODULE_LIST_CAT: return "module-list";
        case CONFIG_ITEM_LOADFILE: case CONFIG_ITEM_SAVEFILE: return "file";
        case CONFIG_ITEM_DIRECTORY: return "directory";
        case CONFIG_ITEM_FONT: return "font";
        default: return "string";
    }
}

static void put_choices(struct craft_text *t, const module_config_t *item)
{
    char **texts = NULL;
    if (CONFIG_CLASS(item->i_type) == CONFIG_ITEM_INTEGER) {
        int64_t *values = NULL;
        ssize_t n = config_GetIntChoices(item->psz_name, &values, &texts);
        for (ssize_t i = 0; i < n; ++i) {
            craft_put(t, "%s%" PRId64 "\x1d%s", i ? "\x1d" : "", values[i], texts[i]);
            free(texts[i]);
        }
        free(values);
    } else if (CONFIG_CLASS(item->i_type) == CONFIG_ITEM_STRING) {
        char **values = NULL;
        ssize_t n = config_GetPszChoices(item->psz_name, &values, &texts);
        for (ssize_t i = 0; i < n; ++i) {
            craft_put(t, "%s%s\x1d%s", i ? "\x1d" : "", values[i], texts[i]);
            free(values[i]);
            free(texts[i]);
        }
        free(values);
    }
    free(texts);
    craft_put(t, "\x1f");
}

static void put_limits(struct craft_text *t, const module_config_t *item)
{
    const module_value_t limits[] = {item->orig, item->min, item->max};
    for (int i = 0; i < 3; ++i) {
        switch (CONFIG_CLASS(item->i_type)) {
            case CONFIG_ITEM_FLOAT: craft_put(t, "%.7g\x1f", (double)limits[i].f); break;
            case CONFIG_ITEM_STRING: craft_field(t, i ? "" : limits[i].psz); break;
            default: craft_put(t, "%" PRId64 "\x1f", limits[i].i);
        }
    }
}

JNIEXPORT jbyteArray JNICALL JNI_METHOD(options)(JNIEnv *env, jclass cls)
{
    // Options exist only while an instance holds the module bank.
    libvlc_instance_t *vlc = libvlc_new(0, NULL);
    if (!vlc) return NULL;
    struct craft_text out = {0};
    size_t count;
    module_t **modules = module_list_get(&count);
    for (size_t m = 0; modules && m < count; ++m) {
        unsigned items;
        module_config_t *config = module_config_get(modules[m], &items);
        int category = -1, subcategory = -1;
        for (unsigned i = 0; config && i < items; ++i) {
            const module_config_t *item = config + i;
            if (item->i_type == CONFIG_SUBCATEGORY) {
                subcategory = item->value.i;
                category = vlc_config_cat_FromSubcat(subcategory);
            }
            if (!CONFIG_ITEM(item->i_type) || !config_IsPersistent(item->psz_name)) continue;
            craft_field(&out, item->psz_name);
            craft_field(&out, module_get_object(modules[m]));
            craft_field(&out, type_name(item->i_type));
            craft_field(&out, item->psz_text ? module_gettext(modules[m], item->psz_text) : "");
            craft_field(&out, item->psz_longtext ? module_gettext(modules[m], item->psz_longtext) : "");
            const char *name = category < 0 ? NULL : vlc_config_cat_GetName(category);
            craft_field(&out, name);
            name = subcategory < 0 ? NULL : vlc_config_subcat_GetName(subcategory);
            craft_field(&out, name);
            put_limits(&out, item);
            put_choices(&out, item);
            craft_put(&out, "\x1e");
        }
        module_config_free(config);
    }
    if (modules) module_list_free(modules);
    libvlc_release(vlc);
    return craft_bytes(env, &out);
}

JNIEXPORT jbyteArray JNICALL JNI_METHOD(modules)(JNIEnv *env, jclass cls)
{
    libvlc_instance_t *vlc = libvlc_new(0, NULL);
    if (!vlc) return NULL;
    struct craft_text out = {0};
    size_t count;
    module_t **modules = module_list_get(&count);
    for (size_t m = 0; modules && m < count; ++m) {
        craft_field(&out, module_get_object(modules[m]));
        craft_field(&out, module_gettext(modules[m], module_get_name(modules[m], true)));
        craft_field(&out, module_get_capability(modules[m]));
        craft_put(&out, "%d\x1f", module_get_score(modules[m]));
        const char *help = module_get_help(modules[m]);
        craft_field(&out, help ? module_gettext(modules[m], help) : "");
        craft_put(&out, "\x1e");
    }
    if (modules) module_list_free(modules);
    libvlc_release(vlc);
    return craft_bytes(env, &out);
}

// ---- Messages ----

enum { KEEP = 3000, TEXT = 700, FILE_LIMIT = 8 << 20 };
static struct {
    pthread_mutex_t lock;
    struct entry { int64_t sequence, time; int level; char module[32]; char *text; } entries[KEEP];
    int64_t next;
    int level;
    FILE *file;
    long written;
    bool html;
} journal = { .lock = PTHREAD_MUTEX_INITIALIZER, .next = 1, .level = 1 };

static void write_file(const struct entry *e)
{
    static const char *const names[] = {"error", "warning", "info", "debug"};
    if (!journal.file || journal.written > FILE_LIMIT) return;
    char when[32];
    time_t seconds = e->time / 1000;
    struct tm tm;
    strftime(when, sizeof when, "%Y-%m-%d %H:%M:%S", localtime_r(&seconds, &tm));
    int n = fprintf(journal.file, "%s%s %s: ", journal.html ? "<div>" : "", when, names[e->level]);
    if (n > 0) journal.written += n;
    n = fprintf(journal.file, "%s: ", e->module);
    if (n > 0) journal.written += n;
    for (const char *p = e->text; *p; ++p, ++journal.written)
        if (journal.html && *p == '<') fputs("&lt;", journal.file);
        else if (journal.html && *p == '&') fputs("&amp;", journal.file);
        else fputc(*p, journal.file);
    fputs(journal.html ? "</div>\n" : "\n", journal.file);
    fflush(journal.file);
}

static void on_message(void *data, int level, const libvlc_log_t *context, const char *format, va_list ap)
{
    int kind = level == LIBVLC_ERROR ? 0 : level == LIBVLC_WARNING ? 1 : level == LIBVLC_NOTICE ? 2 : 3;
    pthread_mutex_lock(&journal.lock);
    int wanted = journal.level;
    pthread_mutex_unlock(&journal.lock);
    if (kind == 3 && wanted < 2) return;
    if (kind && wanted < 1) return;
    const char *module = NULL;
    libvlc_log_get_context(context, &module, NULL, NULL);
    char text[TEXT];
    if (vsnprintf(text, sizeof text, format, ap) < 0) return;
    // libvlc_log_set replaces the engine's logcat output. Keep that for adb.
    static const int priorities[] = {ANDROID_LOG_ERROR, ANDROID_LOG_WARN, ANDROID_LOG_INFO, ANDROID_LOG_DEBUG};
    __android_log_print(priorities[kind], "VLC", "%s: %s", module ? module : "core", text);
    char *copy = strdup(text);
    if (!copy) return;
    struct timespec now;
    clock_gettime(CLOCK_REALTIME, &now);
    pthread_mutex_lock(&journal.lock);
    struct entry *e = &journal.entries[journal.next % KEEP];
    free(e->text);
    e->sequence = journal.next++;
    e->time = now.tv_sec * INT64_C(1000) + now.tv_nsec / 1000000;
    e->level = kind;
    e->text = copy;
    snprintf(e->module, sizeof e->module, "%s", module ? module : "core");
    write_file(e);
    pthread_mutex_unlock(&journal.lock);
}

void craft_log_attach(libvlc_instance_t *vlc)
{
    libvlc_log_set(vlc, on_message, NULL);
}

JNIEXPORT jbyteArray JNICALL JNI_METHOD(messages)(JNIEnv *env, jclass cls, jlong after)
{
    struct craft_text out = {0};
    pthread_mutex_lock(&journal.lock);
    int64_t from = journal.next > KEEP ? journal.next - KEEP + 1 : 1;
    if (after >= from) from = after + 1;
    for (int64_t i = from; i < journal.next; ++i) {
        const struct entry *e = &journal.entries[i % KEEP];
        if (!e->text || e->sequence != i) continue;
        craft_put(&out, "%" PRId64 "\x1f%" PRId64 "\x1f%d\x1f", e->sequence, e->time, e->level);
        craft_field(&out, e->module);
        craft_field(&out, e->text);
        craft_put(&out, "\x1e");
    }
    pthread_mutex_unlock(&journal.lock);
    return craft_bytes(env, &out);
}

JNIEXPORT void JNICALL JNI_METHOD(clear)(JNIEnv *env, jclass cls)
{
    pthread_mutex_lock(&journal.lock);
    for (int i = 0; i < KEEP; ++i) {
        free(journal.entries[i].text);
        journal.entries[i].text = NULL;
    }
    pthread_mutex_unlock(&journal.lock);
}

JNIEXPORT void JNICALL JNI_METHOD(logging)(JNIEnv *env, jclass cls, jint level, jbyteArray path, jboolean html)
{
    FILE *file = NULL;
    if (path) {
        jbyte *name = (*env)->GetByteArrayElements(env, path, NULL);
        if (!name) return;
        file = fopen((const char *)name, "ae");
        (*env)->ReleaseByteArrayElements(env, path, name, JNI_ABORT);
    }
    pthread_mutex_lock(&journal.lock);
    if (journal.file) fclose(journal.file);
    journal.file = file;
    journal.html = html;
    journal.level = level;
    journal.written = file && !fseek(file, 0, SEEK_END) ? ftell(file) : 0;
    pthread_mutex_unlock(&journal.lock);
}

JNIEXPORT jbyteArray JNICALL JNI_METHOD(version)(JNIEnv *env, jclass cls)
{
    struct craft_text out = {0};
    craft_put(&out, "%s\n%s\n%s", libvlc_get_version(), libvlc_get_compiler(), libvlc_get_changeset());
    return craft_bytes(env, &out);
}
