// SPDX-License-Identifier: GPL-2.0-or-later
#include "io_github_solosaftis_vlccraft_core_OpticalDrive.h"
#include "aacs_drive.h"
#include "cdda.h"
#include "drive.h"
#include "usb.h"
#include <android/log.h>
#include <dlfcn.h>
#include <dvdcss/dvdcss.h>
#include <errno.h>
#include <libbluray/filesystem.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#define METHOD(name) Java_io_github_solosaftis_vlccraft_core_OpticalDrive_##name
#define DRIVE(handle) ((drive *)(intptr_t)(handle))

static void log_line(const char *text) { __android_log_write(ANDROID_LOG_INFO, "CraftDisc", text); }

static int css_read(int handle, void *buf, int size, int64_t offset)
{
    drive *d = drive_from_handle(handle);
    return d ? (int)drive_read(d, buf, size, offset) : -1;
}

static int css_ioctl(int handle, unsigned long request, void *arg)
{
    drive *d = drive_from_handle(handle);
    if (!d) { errno = ENODEV; return -1; }
    return drive_ioctl(d, request, arg);
}

// libaacs sends its key exchange through these, with the disc path from libbluray.
static int aacs_packet(int handle, const uint8_t *cdb, uint8_t *buf, size_t size, int out)
{
    drive *d = drive_from_handle(handle);
    return d ? drive_packet(d, cdb, 12, buf, size, out) : -1;
}

// libbluray opens the disc and its own files through one function.
extern BD_FILE_OPEN vlccraft_bluray_register_file(BD_FILE_OPEN);
static BD_FILE_OPEN plain_open;

typedef struct {
    BD_FILE_H file;
    int handle;
    int64_t offset;
} drive_file;

static void bd_close_file(BD_FILE_H *file)
{
    drive_close_handle(((drive_file *)file)->handle);
    free(file);
}

static int64_t bd_seek_file(BD_FILE_H *file, int64_t offset, int32_t origin)
{
    drive_file *f = (drive_file *)file;
    drive *d = drive_from_handle(f->handle);
    if (!d) return -1;
    if (origin == SEEK_CUR) offset += f->offset;
    else if (origin == SEEK_END) offset += drive_size(d);
    if (offset < 0) return -1;
    return f->offset = offset;
}

static int64_t bd_tell_file(BD_FILE_H *file) { return ((drive_file *)file)->offset; }

static int64_t bd_read_file(BD_FILE_H *file, uint8_t *buf, int64_t size)
{
    drive_file *f = (drive_file *)file;
    drive *d = drive_from_handle(f->handle);
    if (!d || size <= 0 || size > INT32_MAX) return 0;
    ptrdiff_t n = drive_read(d, buf, size, f->offset);
    if (n > 0) f->offset += n;
    return n;
}

static BD_FILE_H *bd_open_file(const char *path, const char *mode)
{
    int handle = strchr(mode, 'w') ? -1 : drive_open_path(path);
    if (handle < 0) return plain_open(path, mode);
    drive_file *f = calloc(1, sizeof *f);
    if (!f) { drive_close_handle(handle); return NULL; }
    f->handle = handle;
    f->file.close = bd_close_file;
    f->file.seek = bd_seek_file;
    f->file.tell = bd_tell_file;
    f->file.read = bd_read_file;
    return &f->file;
}

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *reserved)
{
    static const aacs_drive_cb aacs = { drive_open_path, drive_close_handle, aacs_packet };
    static const dvdcss_drive_cb css = { drive_open_path, drive_close_handle, css_read, css_ioctl };
    drive_log = log_line;
    dvdcss_set_drive_cb(&css);
    plain_open = vlccraft_bluray_register_file(bd_open_file);
    void *library = dlopen("libaacs.so", RTLD_NOW);     // Stays loaded for libbluray
    aacs_set_drive_cb_fn set = library ? (aacs_set_drive_cb_fn)dlsym(library, "aacs_set_drive_cb") : NULL;
    if (set) set(&aacs);
    else log_line("Blu-ray decryption library is not available");
    return JNI_VERSION_1_6;
}

JNIEXPORT void JNICALL METHOD(environment)(JNIEnv *env, jclass cls, jstring name, jstring value)
{
    const char *n = (*env)->GetStringUTFChars(env, name, NULL);
    const char *v = n ? (*env)->GetStringUTFChars(env, value, NULL) : NULL;
    if (v) setenv(n, v, 1);
    if (v) (*env)->ReleaseStringUTFChars(env, value, v);
    if (n) (*env)->ReleaseStringUTFChars(env, name, n);
}

JNIEXPORT jlong JNICALL METHOD(open)(JNIEnv *env, jclass cls, jint fd, jint interface, jint in, jint out)
{
    drive_transport usb;
    if (!usb_transport(&usb, fd, interface, in, out)) return 0;
    drive *d = drive_new(&usb);
    if (!d) usb_reattach(fd, interface);
    return (jlong)(intptr_t)d;
}

JNIEXPORT void JNICALL METHOD(free)(JNIEnv *env, jclass cls, jlong handle) { drive_free(DRIVE(handle)); }
JNIEXPORT void JNICALL METHOD(cancel)(JNIEnv *env, jclass cls, jlong handle) { drive_cancel(DRIVE(handle), true); }

// Order of the constants in OpticalDrive.Info
JNIEXPORT jlongArray JNICALL METHOD(identify)(JNIEnv *env, jclass cls, jlong handle, jint wait)
{
    drive_info i;
    if (!drive_identify(DRIVE(handle), wait, &i)) return NULL;
    const jlong values[] = { i.medium, i.profile, (jlong)i.blocks * DRIVE_BLOCK, i.protection,
        i.region_mask, i.region_scheme, i.region_state, i.region_changes, i.disc_regions };
    const int n = sizeof values / sizeof *values;
    jlongArray result = (*env)->NewLongArray(env, n);
    if (result) (*env)->SetLongArrayRegion(env, result, 0, n, values);
    return result;
}

// Track number, sector count and whether it is MPEG video
JNIEXPORT jintArray JNICALL METHOD(tracks)(JNIEnv *env, jclass cls, jlong handle)
{
    cd_track all[99];
    int count = cd_tracks(DRIVE(handle), all);
    jintArray result = (*env)->NewIntArray(env, count * 3);
    for (int i = 0; result && i < count; i++) {
        const jint row[] = { all[i].number, all[i].sectors, all[i].video };
        (*env)->SetIntArrayRegion(env, result, i * 3, 3, row);
    }
    return result;
}

JNIEXPORT void JNICALL METHOD(publish)(JNIEnv *env, jclass cls, jlong handle, jstring path)
{
    const char *p = (*env)->GetStringUTFChars(env, path, NULL);
    if (!p) return;
    drive_publish(DRIVE(handle), p);
    (*env)->ReleaseStringUTFChars(env, path, p);
}

JNIEXPORT jboolean JNICALL METHOD(changed)(JNIEnv *env, jclass cls, jlong handle) { return drive_media_changed(DRIVE(handle)); }
JNIEXPORT jboolean JNICALL METHOD(tray)(JNIEnv *env, jclass cls, jlong handle, jboolean load) { return drive_tray(DRIVE(handle), load); }
JNIEXPORT jint JNICALL METHOD(sense)(JNIEnv *env, jclass cls, jlong handle) { return drive_sense(DRIVE(handle)); }

JNIEXPORT jstring JNICALL METHOD(error)(JNIEnv *env, jclass cls, jlong handle)
{
    char text[128];
    drive_error(DRIVE(handle), text, sizeof text);
    return (*env)->NewStringUTF(env, text);
}

JNIEXPORT jint JNICALL METHOD(read)(JNIEnv *env, jclass cls, jlong handle, jlong offset, jbyteArray into, jint size)
{
    if (size < 0 || size > (*env)->GetArrayLength(env, into)) return -1;
    void *buf = malloc(size ? size : 1);
    if (!buf) return -1;
    ptrdiff_t n = drive_read(DRIVE(handle), buf, size, offset);
    if (n > 0) (*env)->SetByteArrayRegion(env, into, 0, n, buf);
    free(buf);
    return n;
}
