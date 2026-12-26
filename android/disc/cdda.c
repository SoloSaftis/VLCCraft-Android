// SPDX-License-Identifier: GPL-2.0-or-later
#include "cdda.h"
#include <stdlib.h>
#include <string.h>

enum { SECTOR = 2352, CHUNK = 26, HEADER = 44, MPEG = 2324, MPEG_AT = 24 };

struct cd_stream {
    int handle;
    cd_track track;
    uint64_t offset;
    uint32_t chunk;         // First sector held in data, relative to the track
    int held;
    uint8_t header[HEADER];
    uint8_t data[SECTOR * CHUNK];
};

static bool video_cd(drive *d)
{
    char id[40];
    return drive_read(d, id, sizeof id, 16 * DRIVE_BLOCK) == sizeof id
        && !memcmp(id + 1, "CD001", 5) && !memcmp(id + 8, "CD-RTOS CD-BRIDGE", 17);
}

int cd_tracks(drive *d, cd_track out[99])
{
    uint8_t toc[4 + 100 * 8];
    int size = drive_toc(d, toc, sizeof toc), count = 0;
    if (size < 4) return 0;
    int end = (toc[0] << 8 | toc[1]) + 2;
    if (end > size) end = size;
    // The first track of a Video CD holds its files, the others are MPEG.
    bool video = end >= 20 && (toc[5] & 4) && (toc[13] & 4) && toc[14] != 0xaa && video_cd(d);
    for (int at = 4; at + 16 <= end && count < 99; at += 8) {
        const uint8_t *t = toc + at, *n = t + 8;
        if (t[2] < 1 || t[2] > 99 || (t[1] & 4 && (!video || t[2] == 1))) continue;
        uint32_t first = (uint32_t)t[4] << 24 | t[5] << 16 | t[6] << 8 | t[7];
        uint32_t next = (uint32_t)n[4] << 24 | n[5] << 16 | n[6] << 8 | n[7];
        // An enhanced CD has a session gap of 11400 sectors before its data track.
        if (!(t[1] & 4) && n[2] != 0xaa && (n[1] & 4) && next > first + 11400) next -= 11400;
        if (next <= first || next - first > 100 * 60 * 75) continue;
        out[count++] = (cd_track){ t[2], first, next - first, t[1] & 4 };
    }
    return count;
}

static void put(uint8_t *to, uint32_t v, int bytes) { while (bytes--) { *to++ = v; v >>= 8; } }

cd_stream *cd_open(int number)
{
    int handle = drive_open_shared();
    drive *d = drive_from_handle(handle);
    cd_stream *s = d ? calloc(1, sizeof *s) : NULL;
    if (!s) { drive_close_handle(handle); return NULL; }
    s->handle = handle;
    cd_track all[99];
    int count = cd_tracks(d, all);
    for (int i = 0; i < count; i++) if (all[i].number == number) s->track = all[i];
    if (!s->track.sectors) { cd_close(s); return NULL; }
    if (s->track.video) return s;
    uint32_t bytes = s->track.sectors * SECTOR;
    uint8_t *h = s->header;
    memcpy(h, "RIFF", 4); put(h + 4, bytes + HEADER - 8, 4);
    memcpy(h + 8, "WAVEfmt ", 8); put(h + 16, 16, 4);
    put(h + 20, 1, 2); put(h + 22, 2, 2);               // PCM, stereo
    put(h + 24, 44100, 4); put(h + 28, 176400, 4);
    put(h + 32, 4, 2); put(h + 34, 16, 2);
    memcpy(h + 36, "data", 4); put(h + 40, bytes, 4);
    return s;
}

static int unit(const cd_stream *s) { return s->track.video ? MPEG : SECTOR; }
static int header(const cd_stream *s) { return s->track.video ? 0 : HEADER; }
uint64_t cd_size(const cd_stream *s) { return (uint64_t)s->track.sectors * unit(s) + header(s); }

static int read_sectors(cd_stream *s, drive *d, uint32_t sector, int count)
{
    uint32_t lba = s->track.first + sector;
    if (!s->track.video) return drive_read_audio(d, s->data, lba, count);
    if (drive_read_raw(d, s->data, lba, count)) return -1;
    for (int i = 0; i < count; i++) memmove(s->data + i * MPEG, s->data + i * SECTOR + MPEG_AT, MPEG);
    return 0;
}

int cd_seek(cd_stream *s, uint64_t offset)
{
    if (offset > cd_size(s)) return -1;
    s->offset = offset;
    return 0;
}

ptrdiff_t cd_read(cd_stream *s, void *buf, size_t size)
{
    uint64_t left = cd_size(s) - s->offset;
    if (size > left) size = left;
    if (!size) return 0;
    if (s->offset < (uint64_t)header(s)) {
        if (size > HEADER - s->offset) size = HEADER - s->offset;
        memcpy(buf, s->header + s->offset, size);
        s->offset += size;
        return size;
    }
    uint64_t at = s->offset - header(s);
    uint32_t sector = at / unit(s);
    if (!s->held || sector < s->chunk || sector >= s->chunk + s->held) {
        drive *d = drive_from_handle(s->handle);
        int count = s->track.sectors - sector < CHUNK ? s->track.sectors - sector : CHUNK;
        s->held = 0;
        if (!d || drive_media_changed(d)) return -1;
        if (read_sectors(s, d, sector, count)) {
            // One unreadable place becomes silence. A lost drive ends the track.
            if (count == 1 || read_sectors(s, d, sector, 1)) {
                if (!drive_sense(d) || drive_media_changed(d)) return -1;
                memset(s->data, 0, SECTOR);
            }
            count = 1;
        }
        s->chunk = sector;
        s->held = count;
    }
    size_t skip = at - (uint64_t)s->chunk * unit(s), have = (size_t)s->held * unit(s) - skip;
    if (size > have) size = have;
    memcpy(buf, s->data + skip, size);
    s->offset += size;
    return size;
}

void cd_close(cd_stream *s)
{
    drive_close_handle(s->handle);
    free(s);
}
