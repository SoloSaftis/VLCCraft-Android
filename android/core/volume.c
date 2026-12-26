// SPDX-License-Identifier: GPL-2.0-or-later
#include "io_github_solosaftis_vlccraft_core_VirtualDisc.h"
#include <unistd.h>
#include <sys/stat.h>
#include <stdlib.h>
#include <string.h>
#include <errno.h>
#include <limits.h>
#include <udfread.h>
#include <blockinput.h>
#include "../disc/drive.h"

#define METHOD(name) Java_io_github_solosaftis_vlccraft_core_VirtualDisc_##name
typedef struct {
    udfread_block_input input;
    udfread *udf;
    uint32_t sectors;
    int fd;
    drive *source;
} Volume;

static uint32_t volume_size(udfread_block_input *in) {
    return ((Volume *)in)->sectors;
}

static int read_blocks(udfread_block_input *in, uint32_t lba, void *buf,
                       uint32_t count, int flags) {
    Volume *v = (Volume *)in;
    if (lba >= v->sectors || count > v->sectors - lba || count > INT_MAX / 2048)
        return -1;
    size_t total = count * 2048, done = 0;
    if (v->source)
        return drive_read(v->source, buf, total, (uint64_t)lba * 2048) == (ptrdiff_t)total ? (int)count : -1;
    while (done < total) {
        ssize_t n = pread64(v->fd, (char *)buf + done, total - done, (off64_t)lba * 2048 + done);
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) return -1;
        done += n;
    }
    return count;
}

static jlong mount_source(int fd, drive *source, uint64_t size) {
    if (!size || size % 2048 || size / 2048 > UINT32_MAX) return 0;
    Volume *v = calloc(1, sizeof(*v));
    if (!v) return 0;
    v->fd = fd;
    v->source = source;
    v->sectors = size / 2048;
    v->input.read = read_blocks;
    v->input.size = volume_size;
    v->udf = udfread_init();
    if (!v->udf || udfread_open_input(v->udf, &v->input) < 0) {
        if (v->udf) udfread_close(v->udf);
        free(v);
        return 0;
    }
    return (jlong)(intptr_t)v;
}

JNIEXPORT jlong JNICALL METHOD(mount)(JNIEnv *env, jclass cls, jint fd) {
    struct stat64 st;
    return fstat64(fd, &st) || st.st_size <= 0 ? 0 : mount_source(fd, NULL, st.st_size);
}

JNIEXPORT jlong JNICALL METHOD(mountDrive)(JNIEnv *env, jclass cls, jlong handle) {
    drive *source = (drive *)(intptr_t)handle;
    return mount_source(-1, source, drive_size(source));
}

JNIEXPORT void JNICALL METHOD(release)(JNIEnv *env, jclass cls, jlong handle) {
    Volume *v = (Volume *)(intptr_t)handle;
    udfread_close(v->udf);
    free(v);
}

JNIEXPORT jstring JNICALL METHOD(name)(JNIEnv *env, jclass cls, jlong handle) {
    const char *id = udfread_get_volume_id(((Volume *)(intptr_t)handle)->udf);
    return id ? (*env)->NewStringUTF(env, id) : NULL;
}

static jboolean exists(jlong handle, const char *path) {
    UDFFILE *f = udfread_file_open(((Volume *)(intptr_t)handle)->udf, path);
    if (!f) return JNI_FALSE;
    udfread_file_close(f);
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL METHOD(hasAudio)(JNIEnv *env, jclass cls, jlong handle) {
    return exists(handle, "/AUDIO_TS/AUDIO_TS.IFO");
}

JNIEXPORT jboolean JNICALL METHOD(hasVideo)(JNIEnv *env, jclass cls, jlong handle) {
    return exists(handle, "/VIDEO_TS/VIDEO_TS.IFO");
}

JNIEXPORT jboolean JNICALL METHOD(hasMovie)(JNIEnv *env, jclass cls, jlong handle) {
    return exists(handle, "/BDMV/index.bdmv");
}

JNIEXPORT jboolean JNICALL METHOD(entries)(JNIEnv *env, jclass cls, jlong handle,
                                          jstring folder, jobject names) {
    Volume *v = (Volume *)(intptr_t)handle;
    jmethodID add = (*env)->GetMethodID(env, (*env)->GetObjectClass(env, names),
                                       "add", "(Ljava/lang/Object;)Z");
    if (!add) return JNI_FALSE;
    const char *path = (*env)->GetStringUTFChars(env, folder, NULL);
    if (!path) return JNI_FALSE;
    UDFDIR *dir = udfread_opendir(v->udf, path);
    (*env)->ReleaseStringUTFChars(env, folder, path);
    if (!dir) return JNI_FALSE;
    struct udfread_dirent entry;
    int count = 0;
    while (udfread_readdir(dir, &entry)) {
        if (++count > 4096) {
            jstring note = (*env)->NewStringUTF(env, "  Only the first 4096 entries are shown");
            if (note) (*env)->CallBooleanMethod(env, names, add, note);
            break;
        }
        const char *s = entry.d_name;
        if (!s || !*s || !strcmp(s, ".") || !strcmp(s, "..") || strpbrk(s, "/\\") || strlen(s) > 1024) continue;
        char row[1026];
        row[0] = entry.d_type == UDF_DT_DIR ? '/' : ' ';
        strcpy(row + 1, s);
        jstring item = (*env)->NewStringUTF(env, row);
        if (!item) break;
        (*env)->CallBooleanMethod(env, names, add, item);
        (*env)->DeleteLocalRef(env, item);
        if ((*env)->ExceptionCheck(env)) break;
    }
    udfread_closedir(dir);
    return !(*env)->ExceptionCheck(env);
}
