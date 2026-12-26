// SPDX-License-Identifier: GPL-2.0-or-later
// Disc structure for the TV disc page. Never decodes or decrypts video.
#include "io_github_solosaftis_vlccraft_core_DiscImage.h"
#include "io_github_solosaftis_vlccraft_core_DiscImage_Scan.h"
#include <errno.h>
#include <fcntl.h>
#include <inttypes.h>
#include <limits.h>
#include <stdatomic.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>
#include <udfread.h>
#include <blockinput.h>
#include "../../modules/access/bluray_feature.h"
#include "../disc/drive.h"

#define IMAGE(name) Java_io_github_solosaftis_vlccraft_core_DiscImage_##name
#define SCAN(name) Java_io_github_solosaftis_vlccraft_core_DiscImage_00024Scan_##name
#define SECTOR 2048

/* A USB drive has no descriptor. Java keeps it open during every call. */
static int read_sectors(drive *source, int fd, uint32_t total, uint32_t lba, void *buf, uint32_t count)
{
    if (lba >= total)
        return -1;
    if (count > total - lba)
        count = total - lba;
    if (count > INT_MAX / SECTOR)
        return -1;
    size_t size = (size_t)count * SECTOR, done = 0;
    if (source)
        return drive_read(source, buf, size, (uint64_t)lba * SECTOR) == (ptrdiff_t)size ? (int)count : -1;
    while (done < size) {
        ssize_t n = pread64(fd, (char *)buf + done, size - done, (off64_t)lba * SECTOR + done);
        if (n < 0 && errno == EINTR)
            continue;
        if (n <= 0)
            return -1;
        done += n;
    }
    return count;
}

static uint32_t sector_count(drive *source, int fd)
{
    struct stat64 st;
    if (source)
        return drive_size(source) / SECTOR;
    // A truncated last sector is left out instead of rejecting the image.
    if (fstat64(fd, &st) || st.st_size < SECTOR || st.st_size / SECTOR > UINT32_MAX)
        return 0;
    return st.st_size / SECTOR;
}

typedef struct {
    udfread_block_input input;
    udfread *udf;
    uint32_t sectors;
    int fd;
    drive *source;
} Image;

static uint32_t image_size(udfread_block_input *in) { return ((Image *)in)->sectors; }

static int image_read(udfread_block_input *in, uint32_t lba, void *buf, uint32_t count, int flags)
{
    (void)flags;
    Image *image = (Image *)in;
    return read_sectors(image->source, image->fd, image->sectors, lba, buf, count);
}

static jbyteArray bytes(JNIEnv *env, const void *data, size_t size)
{
    jbyteArray result = (*env)->NewByteArray(env, size);
    if (result)
        (*env)->SetByteArrayRegion(env, result, 0, size, data);
    return result;
}

static jobjectArray rows_new(JNIEnv *env, jsize count)
{
    jclass type = (*env)->FindClass(env, "[B");
    return type ? (*env)->NewObjectArray(env, count, type, NULL) : NULL;
}

static bool row_set(JNIEnv *env, jobjectArray rows, jsize i, const char *text)
{
    jbyteArray value = bytes(env, text, strlen(text));
    if (!value)
        return false;
    (*env)->SetObjectArrayElement(env, rows, i, value);
    (*env)->DeleteLocalRef(env, value);
    return !(*env)->ExceptionCheck(env);
}

static void image_free(Image *image)
{
    if (image->udf)
        udfread_close(image->udf);
    if (image->fd >= 0)
        close(image->fd);
    free(image);
}

JNIEXPORT jlong JNICALL IMAGE(mount)(JNIEnv *env, jclass cls, jint fd, jlong handle)
{
    Image *image = calloc(1, sizeof(*image));
    if (!image)
        return 0;
    image->source = (drive *)(intptr_t)handle;
    image->fd = image->source ? -1 : fcntl(fd, F_DUPFD_CLOEXEC, 0);
    image->input.read = image_read;
    image->input.size = image_size;
    if ((image->source || image->fd >= 0) && (image->sectors = sector_count(image->source, image->fd)) &&
        (image->udf = udfread_init()) && udfread_open_input(image->udf, &image->input) >= 0)
        return (jlong)(intptr_t)image;
    image_free(image);
    return 0;
}

JNIEXPORT void JNICALL IMAGE(release)(JNIEnv *env, jclass cls, jlong handle)
{
    image_free((Image *)(intptr_t)handle);
}

JNIEXPORT jbyteArray JNICALL IMAGE(name)(JNIEnv *env, jclass cls, jlong handle)
{
    const char *id = udfread_get_volume_id(((Image *)(intptr_t)handle)->udf);
    return id ? bytes(env, id, strlen(id)) : NULL;
}

JNIEXPORT jobjectArray JNICALL IMAGE(entries)(JNIEnv *env, jclass cls, jlong handle, jbyteArray folder)
{
    enum { MAX_ENTRIES = 4096 };
    jbyte *path = (*env)->GetByteArrayElements(env, folder, NULL);
    if (!path)
        return NULL;
    UDFDIR *dir = udfread_opendir(((Image *)(intptr_t)handle)->udf, (const char *)path);
    (*env)->ReleaseByteArrayElements(env, folder, path, JNI_ABORT);
    if (!dir)
        return NULL;
    jobjectArray rows = rows_new(env, MAX_ENTRIES);
    struct udfread_dirent entry;
    jsize count = 0;
    while (rows && count < MAX_ENTRIES && udfread_readdir(dir, &entry)) {
        if (entry.d_type == UDF_DT_DIR || !entry.d_name || !*entry.d_name)
            continue;
        if (!row_set(env, rows, count++, entry.d_name))
            break;
    }
    udfread_closedir(dir);
    return rows;
}

JNIEXPORT jbyteArray JNICALL IMAGE(contents)(JNIEnv *env, jclass cls, jlong handle,
                                             jbyteArray name, jint limit)
{
    jbyte *path = (*env)->GetByteArrayElements(env, name, NULL);
    if (!path)
        return NULL;
    UDFFILE *file = udfread_file_open(((Image *)(intptr_t)handle)->udf, (const char *)path);
    (*env)->ReleaseByteArrayElements(env, name, path, JNI_ABORT);
    if (!file)
        return NULL;
    jbyteArray result = NULL;
    int64_t size = udfread_file_size(file), done = 0;
    char *data = size >= 0 && size <= limit ? malloc(size + 1) : NULL;
    while (data && done < size) {
        ssize_t n = udfread_file_read(file, data + done, size - done);
        if (n <= 0)
            break;
        done += n;
    }
    if (data && done == size)
        result = bytes(env, data, size);
    free(data);
    udfread_file_close(file);
    return result;
}

typedef struct {
    int fd;
    drive *source;
    uint32_t sectors;
    atomic_bool cancelled;
    char path[];
} Scan;

static int scan_blocks(void *opaque, void *buf, int lba, int count)
{
    Scan *scan = opaque;
    if (lba < 0 || count < 0 || atomic_load(&scan->cancelled))
        return -1;
    return read_sectors(scan->source, scan->fd, scan->sectors, lba, buf, count);
}

JNIEXPORT jlong JNICALL SCAN(create)(JNIEnv *env, jclass cls, jint fd, jlong handle, jbyteArray folder)
{
    jsize size = folder ? (*env)->GetArrayLength(env, folder) : 1;
    Scan *scan = calloc(1, sizeof(*scan) + size);
    if (!scan)
        return 0;
    atomic_init(&scan->cancelled, false);
    scan->fd = -1;
    scan->source = (drive *)(intptr_t)handle;
    if (folder)
        (*env)->GetByteArrayRegion(env, folder, 0, size, (jbyte *)scan->path);
    else if ((!scan->source && (scan->fd = fcntl(fd, F_DUPFD_CLOEXEC, 0)) < 0) ||
             !(scan->sectors = sector_count(scan->source, scan->fd))) {
        if (scan->fd >= 0)
            close(scan->fd);
        free(scan);
        return 0;
    }
    return (jlong)(intptr_t)scan;
}

JNIEXPORT void JNICALL SCAN(cancel)(JNIEnv *env, jclass cls, jlong handle)
{
    atomic_store(&((Scan *)(intptr_t)handle)->cancelled, true);
}

JNIEXPORT void JNICALL SCAN(destroy)(JNIEnv *env, jclass cls, jlong handle)
{
    Scan *scan = (Scan *)(intptr_t)handle;
    if (scan->fd >= 0)
        close(scan->fd);
    free(scan);
}

struct title_row {
    unsigned playlist, chapters, angles;
    uint64_t duration;
    char *marks;
    const char *edition;
};

static char *chapter_marks(const BLURAY_TITLE_INFO *t)
{
    size_t size = (size_t)t->chapter_count * 22 + 1, used = 0;
    char *out = calloc(1, size);
    for (unsigned i = 0; out && i < t->chapter_count; i++)
        used += snprintf(out + used, size - used, "%s%" PRIu64, i ? "," : "",
                         t->chapters[i].start / 90);
    return out;
}

/* Same list, main title and edition rules as blurayInitTitles() without menus. */
JNIEXPORT jobjectArray JNICALL SCAN(run)(JNIEnv *env, jclass cls, jlong handle)
{
    Scan *scan = (Scan *)(intptr_t)handle;
    BLURAY *bd = bd_init();
    if (!bd)
        return NULL;
    jobjectArray result = NULL;
    struct title_row *rows = NULL;
    struct bd_feature_scan features = {0};
    uint32_t count = 0;
    if (!(scan->source || scan->fd >= 0 ? bd_open_stream(bd, scan, scan_blocks) : bd_open_disc(bd, scan->path, NULL)))
        goto done;
    const BLURAY_DISC_INFO *info = bd_get_disc_info(bd);
    if (!info || !info->bluray_detected)
        goto done;
    count = bd_get_titles(bd, TITLES_RELEVANT, 60);
    if (atomic_load(&scan->cancelled) || !(rows = calloc(count + 1, sizeof(*rows))))
        goto done;
    int main_title = bd_get_main_title(bd);
    for (uint32_t i = 0; i < count; i++) {
        if (atomic_load(&scan->cancelled))
            goto done;
        BLURAY_TITLE_INFO *t = bd_get_title_info(bd, i, 0);
        if (!t)
            continue;
        rows[i] = (struct title_row) { t->playlist, t->chapter_count, t->angle_count,
                                       t->duration, chapter_marks(t), "" };
        if (!bdFeatureRemember(&features, t, i))
            bd_free_title_info(t);
    }
    if (main_title >= 0 && (uint32_t)main_title < count) {
        unsigned chosen = bdFeatureChoice(&features, main_title);
        const BLURAY_TITLE_INFO *feature = NULL;
        for (unsigned i = 0; i < features.count; i++)
            if (features.indices[i] == chosen)
                feature = features.movies[i];
        if (feature && chosen != (unsigned)main_title)
            for (uint32_t i = 0; i < count; i++)
                if (rows[i].duration && rows[i].duration < feature->duration / 2)
                    rows[i].edition = "bonus";
        for (unsigned i = 0; i < features.count; i++) {
            const BLURAY_TITLE_INFO *t = features.movies[i];
            struct title_row *row = &rows[features.indices[i]];
            if (features.indices[i] == chosen)
                row->edition = "main";
            else if (chosen != (unsigned)main_title && bdFeatureExtras(&features, t) >= 3)
                row->edition = "extras";
            else if (feature && t->duration == feature->duration &&
                     bdFeatureOverlap(t, feature) == feature->duration)
                row->edition = "alternate";
        }
        main_title = chosen;
    }
    result = rows_new(env, count + 1);
    char head[160];
    snprintf(head, sizeof(head), "%d\t%u\t%u\t%d\t%d", main_title, info->num_hdmv_titles,
             info->num_bdj_titles, info->bdj_handled != 0, info->aacs_detected != 0);
    if (!result || !row_set(env, result, 0, head))
        goto done;
    for (uint32_t i = 0; i < count; i++) {
        const char *marks = rows[i].marks ? rows[i].marks : "";
        size_t size = strlen(marks) + 160;
        char *line = malloc(size);
        if (!line)
            break;
        snprintf(line, size, "%u\t%" PRIu64 "\t%u\t%u\t%s\t%s", rows[i].playlist,
                 rows[i].duration / 90, rows[i].chapters, rows[i].angles,
                 rows[i].edition ? rows[i].edition : "", marks);
        bool ok = row_set(env, result, i + 1, line);
        free(line);
        if (!ok)
            break;
    }
done:
    for (unsigned i = 0; i < features.count; i++)
        bd_free_title_info(features.movies[i]);
    for (uint32_t i = 0; rows && i < count; i++)
        free(rows[i].marks);
    free(rows);
    bd_close(bd);
    return (*env)->ExceptionCheck(env) ? NULL : result;
}
