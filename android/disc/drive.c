// SPDX-License-Identifier: GPL-2.0-or-later
#define _GNU_SOURCE
#include "drive.h"
#include <errno.h>
#include <sys/types.h>
#include <linux/cdrom.h>
#include <pthread.h>
#include <scsi/sg.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>

// One line covers a DVD ECC pair or one Blu-ray cluster.
#define LINE_BLOCKS 32
#define LINE_SIZE (LINE_BLOCKS * DRIVE_BLOCK)
#define DVD_LINES 128          // 8 MiB
#define DVD_AHEAD 80
#define BD_LINES 512           // 32 MiB
#define BD_AHEAD 320
#define SEQUENTIAL_GAP 4
#define NO_LINE UINT32_MAX

#define SENSE(key, asc, ascq) ((uint32_t)(key) << 16 | (asc) << 8 | (ascq))

void (*drive_log)(const char *text);
int drive_idle_ms = 30000, drive_rest_ms = 8000;

typedef struct { uint32_t line; uint32_t used; } slot;

struct drive {
    drive_transport io;
    pthread_mutex_t bus;       // one command and its sense data at a time
    pthread_mutex_t lock;      // cache and state below
    pthread_cond_t wake, filled;
    pthread_t reader;
    bool reading, stop, cancel, changed;
    drive_info info;
    uint8_t *cache;
    slot *slots;
    int lines, ahead;
    uint32_t clock;
    int readers;               // drive_read() calls that can touch the cache
    uint32_t busy_line;        // line in transfer, NO_LINE when idle
    uint32_t next, last;       // read-ahead position and its limit
    uint32_t previous;         // last demanded line
    int64_t quiet_until;       // hold read-ahead during key exchange
    uint32_t sense;
    char error[128];
    bool stopped;              // spindle, changed with the bus held
    int64_t used;              // last command that needs the disc, same
    int speed;                 // step in speeds()
    bool faster, full;         // more speed is needed, read-ahead got complete
};

static int64_t now_ms(void)
{
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return t.tv_sec * 1000LL + t.tv_nsec / 1000000;
}

static void pause_ms(int ms)
{
    struct timespec t = { ms / 1000, (ms % 1000) * 1000000L };
    nanosleep(&t, NULL);
}

__attribute__((format(printf, 2, 3)))
static void note(drive *d, const char *format, ...)
{
    char text[sizeof d->error];
    va_list args;
    va_start(args, format);
    vsnprintf(text, sizeof text, format, args);
    va_end(args);
    pthread_mutex_lock(&d->lock);
    strcpy(d->error, text);
    pthread_mutex_unlock(&d->lock);
    if (drive_log) drive_log(text);
}

// Playback commands and tray control. Writing, formatting, firmware and region
// changes are not reachable, whatever a library asks for.
static bool allowed(const uint8_t *cdb, int size, bool out)
{
    switch (cdb[0]) {
        case 0x00: case 0x03: case 0x12: case 0x1b: case 0x1e: case 0x25:
        case 0x28: case 0x43: case 0x46: case 0x4a: case 0x51: case 0x52:
        case 0xa4: case 0xa8: case 0xad: case 0xb9: case 0xbb: case 0xbe:
            return !out;
        case 0xb6: return out && size == 12;     // SET STREAMING, lasts until the disc is changed
        case 0xa3: {
            if (!out || size < 12) return false;
            int format = cdb[10] & 0x3f;
            if (cdb[7] == 0) return format == 1 || format == 3;     // CSS
            if (cdb[7] == 2) return format == 1 || format == 2;     // AACS
            return false;
        }
    }
    return false;
}

static bool needs_disc(uint8_t code)
{
    return code == 0x28 || code == 0xa8 || code == 0xbe || code == 0xb9 || code == 0x43
        || code == 0xad || code == 0xa3 || code == 0xa4;
}

// Sense of a command sent with the bus held, 0 on success.
static uint32_t quick(drive *d, const uint8_t *cdb, int cdb_size, void *data, uint32_t size, bool out)
{
    int n = d->io.command(d->io.opaque, cdb, cdb_size, data, size, out, 20000);
    if (n >= 0) return 0;
    if (n != TRANSPORT_CHECK) return UINT32_MAX;
    const uint8_t request[6] = { 3, 0, 0, 0, 18, 0 };
    uint8_t r[18] = { 0 };
    if (d->io.command(d->io.opaque, request, 6, r, 18, false, 5000) < 14) return SENSE(15, 0, 0);
    uint32_t sense = (r[0] & 0x7f) >= 0x72 ? SENSE(r[1] & 15, r[2], r[3]) : SENSE(r[2] & 15, r[12], r[13]);
    return sense ? sense : SENSE(15, 0, 0);
}

// Kilobytes per second, enough for the peak rate of each kind of disc and no
// more, as speed is noise. A step up follows when read-ahead cannot keep up.
static int speeds(const drive_info *i, int step)
{
    static const int dvd[] = { 2770, 5540, 11080 }, bd[] = { 9000, 18000, 27000 };
    if (step > 2) step = 2;
    if (i->medium == MEDIUM_CD) return 1411 << step;
    if (i->medium == MEDIUM_DVD) return dvd[step];
    // Discs above 50 GB are UHD with up to 128 Mbit/s.
    if (i->blocks > 24500000 && step < 2) step++;
    return bd[step];
}

// Called with the bus held. A drive that refuses keeps its own speed.
static void ask_speed(drive *d, const drive_info *i, int step)
{
    int rate = speeds(i, step);
    bool done = false;
    if (i->medium != MEDIUM_CD) {
        const uint8_t cdb[12] = { 0xb6, 0, 0, 0, 0, 0, 0, 0, 0, 0, 28, 0 };
        uint32_t end = i->blocks - 1;
        uint8_t p[28] = { 0 };
        for (int b = 0; b < 4; b++) {
            p[8 + b] = end >> (24 - 8 * b);
            p[12 + b] = p[20 + b] = rate >> (24 - 8 * b);
            p[16 + b] = p[24 + b] = 1000 >> (24 - 8 * b);
        }
        done = !quick(d, cdb, 12, p, sizeof p, true);
    }
    if (!done) {
        const uint8_t cdb[12] = { 0xbb, 0, rate >> 8, rate, 0xff, 0xff };
        done = !quick(d, cdb, 12, NULL, 0, false);
    }
    char text[64];
    snprintf(text, sizeof text, "Read speed %d kB/s %s", rate, done ? "accepted" : "refused");
    if (drive_log) drive_log(text);
}

// Called with the bus held, before a command that needs the disc.
static void spin_up(drive *d)
{
    const uint8_t start[6] = { 0x1b, 0, 0, 0, 1, 0 }, ready[6] = { 0 }, capacity[10] = { 0x25 };
    d->stopped = false;
    quick(d, start, 6, NULL, 0, false);
    int64_t end = now_ms() + 30000;
    uint32_t sense;
    while ((sense = quick(d, ready, 6, NULL, 0, false)) && sense != UINT32_MAX
            && sense >> 8 != (2u << 8 | 0x3a) && now_ms() < end) {
        pthread_mutex_lock(&d->lock);
        bool cancel = d->cancel;
        pthread_mutex_unlock(&d->lock);
        if (cancel) return;
        pause_ms(100);
    }
    uint8_t reply[8] = { 0 };
    sense = quick(d, capacity, 10, reply, 8, false);
    uint32_t blocks = ((uint32_t)reply[0] << 24 | reply[1] << 16 | reply[2] << 8 | reply[3]) + 1;
    pthread_mutex_lock(&d->lock);
    if (sense || blocks != d->info.blocks) d->changed = true;
    drive_info info = d->info;
    int step = d->speed;
    pthread_mutex_unlock(&d->lock);
    if (!sense) ask_speed(d, &info, step);
    if (drive_log) drive_log("Disc started again");
}

static void spin_down(drive *d, int idle)
{
    pthread_mutex_lock(&d->bus);
    if (!d->stopped && now_ms() - d->used >= idle) {
        const uint8_t stop[6] = { 0x1b };
        d->stopped = !quick(d, stop, 6, NULL, 0, false);
        d->used = now_ms();      // A drive that refuses is asked again later
        if (d->stopped && drive_log) drive_log("Disc stopped");
    }
    pthread_mutex_unlock(&d->bus);
}

static bool in_use(drive *d);

// Milliseconds without reads after which the disc stops.
static int patience(drive *d)
{
    if (!in_use(d)) return drive_rest_ms;
    // A stopped drive can forget the CSS authentication of the open player.
    return d->info.medium == MEDIUM_DVD && d->info.protection == 1 ? 0 : drive_idle_ms;
}

// Bytes moved, -1 on error with *sense set (0 for transport trouble).
static int run(drive *d, const uint8_t *cdb, int cdb_size, void *data,
               uint32_t size, bool out, int timeout, uint32_t *sense)
{
    *sense = 0;
    if (!allowed(cdb, cdb_size, out)) { errno = EPERM; return -1; }
    pthread_mutex_lock(&d->bus);
    if (needs_disc(cdb[0])) {
        if (d->stopped) spin_up(d);
        d->used = now_ms();
    }
    int n = d->io.command(d->io.opaque, cdb, cdb_size, data, size, out, timeout);
    if (n == TRANSPORT_CHECK) {
        const uint8_t request[6] = { 3, 0, 0, 0, 18, 0 };
        uint8_t reply[18] = { 0 };
        int got = d->io.command(d->io.opaque, request, 6, reply, 18, false, 5000);
        if (got >= 14) {
            int kind = reply[0] & 0x7f;
            if (kind == 0x70 || kind == 0x71) *sense = SENSE(reply[2] & 15, reply[12], reply[13]);
            else if (kind == 0x72 || kind == 0x73) *sense = SENSE(reply[1] & 15, reply[2], reply[3]);
        }
        if (!*sense) *sense = SENSE(15, 0, 0);
    }
    pthread_mutex_unlock(&d->bus);
    if (n >= 0) return n;
    pthread_mutex_lock(&d->lock);
    d->sense = *sense;
    // Not ready to ready change: a new disc. Medium not present: disc removed.
    if (d->info.blocks && (*sense == SENSE(6, 0x28, 0) || *sense >> 8 == (2u << 8 | 0x3a)))
        d->changed = true;
    if (n == TRANSPORT_LOST) d->changed = true;
    pthread_mutex_unlock(&d->lock);
    if (*sense)
        note(d, "Command %02x refused, sense %02x/%02x/%02x", cdb[0],
             *sense >> 16, *sense >> 8 & 255, *sense & 255);
    else if (n == TRANSPORT_LOST) note(d, "The USB drive was disconnected");
    else note(d, "Command %02x failed on USB", cdb[0]);
    errno = n == TRANSPORT_LOST ? ENODEV : EIO;
    return -1;
}

static int read_blocks(drive *d, void *buf, uint32_t lba, int count)
{
    const uint8_t cdb[10] = { 0x28, 0, lba >> 24, lba >> 16, lba >> 8, lba, 0, count >> 8, count, 0 };
    for (int attempt = 0; ; attempt++) {
        uint32_t sense;
        pthread_mutex_lock(&d->lock);
        bool stop = d->stop;
        pthread_mutex_unlock(&d->lock);
        if (stop) return -1;
        int n = run(d, cdb, 10, buf, count * DRIVE_BLOCK, false, 20000, &sense);
        if (n == count * DRIVE_BLOCK) return 0;
        pthread_mutex_lock(&d->lock);
        bool give_up = d->cancel || d->changed || d->stop;
        pthread_mutex_unlock(&d->lock);
        // Becoming ready and power-on attentions pass. Refusals do not.
        int key = sense >> 16;
        if (give_up || attempt >= 2 || (n < 0 && sense && key != 2 && key != 6 && key != 11)) return -1;
        pause_ms(200 << attempt);
    }
}

static int find(drive *d, uint32_t line)
{
    for (int i = 0; i < d->lines; i++) if (d->slots[i].line == line) return i;
    return -1;
}

// Oldest slot outside the span that read-ahead still has to deliver.
static int victim(drive *d)
{
    int best = -1;
    for (int i = 0; i < d->lines; i++) {
        uint32_t line = d->slots[i].line;
        if (line == NO_LINE) return i;
        if (d->previous != NO_LINE && line >= d->previous && line < d->next) continue;
        if (best < 0 || (int32_t)(d->slots[i].used - d->slots[best].used) < 0) best = i;
    }
    if (best >= 0) return best;
    // Everything is waiting to be used. Give up what is furthest ahead.
    best = 0;
    for (int i = 1; i < d->lines; i++)
        if (d->slots[i].line > d->slots[best].line) best = i;
    return best;
}

static int line_blocks(drive *d, uint32_t line)
{
    uint32_t start = line * LINE_BLOCKS;
    if (start >= d->info.blocks) return 0;
    uint32_t left = d->info.blocks - start;
    return left < LINE_BLOCKS ? left : LINE_BLOCKS;
}

// Called and returns with the lock held. The slot index, or -1.
static int load(drive *d, uint32_t line)
{
    while (d->busy_line != NO_LINE) {
        pthread_cond_wait(&d->filled, &d->lock);
        int hit = find(d, line);
        if (hit >= 0) return hit;
    }
    int i = victim(d), count = line_blocks(d, line);
    if (!count) return -1;
    d->slots[i].line = NO_LINE;
    d->busy_line = line;
    pthread_mutex_unlock(&d->lock);
    int status = read_blocks(d, d->cache + (size_t)i * LINE_SIZE, line * LINE_BLOCKS, count);
    pthread_mutex_lock(&d->lock);
    d->busy_line = NO_LINE;
    if (!status) {
        d->slots[i].line = line;
        d->slots[i].used = ++d->clock;
    }
    pthread_cond_broadcast(&d->filled);
    return status ? -1 : i;
}

static void *read_ahead(void *opaque)
{
    drive *d = opaque;
    pthread_mutex_lock(&d->lock);
    while (!d->stop) {
        if (d->faster) {
            d->faster = false;
            drive_info info = d->info;
            int step = d->speed;
            pthread_mutex_unlock(&d->lock);
            pthread_mutex_lock(&d->bus);
            ask_speed(d, &info, step);
            pthread_mutex_unlock(&d->bus);
            pthread_mutex_lock(&d->lock);
            continue;
        }
        if (d->next >= d->last || d->cancel || d->changed || !line_blocks(d, d->next)) {
            // After a jump there is nothing ahead yet, which is not a slow drive.
            if (d->previous != NO_LINE && d->next >= d->previous + d->ahead / 2) d->full = true;
            int step = drive_rest_ms < 1000 ? 20 : 1000;
            struct timespec t;
            clock_gettime(CLOCK_MONOTONIC, &t);
            t.tv_nsec += step % 1000 * 1000000L;
            t.tv_sec += step / 1000;
            if (t.tv_nsec >= 1000000000L) { t.tv_nsec -= 1000000000L; t.tv_sec++; }
            if (pthread_cond_timedwait(&d->wake, &d->lock, &t) == ETIMEDOUT && !d->cancel && !d->changed) {
                pthread_mutex_unlock(&d->lock);
                int idle = patience(d);
                if (idle) spin_down(d, idle);
                pthread_mutex_lock(&d->lock);
            }
            continue;
        }
        int64_t hold = d->quiet_until - now_ms();
        if (hold > 0) {
            pthread_mutex_unlock(&d->lock);
            pause_ms(hold > 100 ? 100 : (int)hold);
            pthread_mutex_lock(&d->lock);
            continue;
        }
        uint32_t line = d->next;
        if (find(d, line) < 0 && load(d, line) < 0) {
            // Leave the error to the reader that really needs this place.
            if (d->next == line) d->last = d->next;
            continue;
        }
        if (d->next == line) d->next++;
    }
    pthread_mutex_unlock(&d->lock);
    return NULL;
}

// Follow a sequential reader, stay idle for scattered metadata reads.
static void follow(drive *d, uint32_t line)
{
    uint32_t before = d->previous;
    d->previous = line;
    if (before != NO_LINE && line >= before && line - before <= SEQUENTIAL_GAP) {
        if (line == before) return;
        if (d->next <= line || d->next > line + d->ahead + 1) d->next = line + 1;
        uint32_t limit = line + 1 + d->ahead;
        if (d->full && d->speed < 2 && d->next - line < (uint32_t)d->ahead / 4 && line_blocks(d, limit)) {
            d->speed++;
            d->faster = true;
            d->full = false;
            pthread_cond_signal(&d->wake);
        }
        // Refill in long runs so the drive can rest between them.
        if (d->last < d->next || d->last > limit || limit - d->last >= (uint32_t)d->ahead / 2) {
            d->last = limit;
            pthread_cond_signal(&d->wake);
        }
    } else { d->next = d->last = line + 1; d->full = false; }
}

static ptrdiff_t read_cached(drive *d, void *buf, size_t size, uint64_t offset)
{
    uint64_t total = drive_size(d);
    if (offset >= total) return 0;
    if (size > total - offset) size = total - offset;
    size_t done = 0;
    while (done < size) {
        uint32_t line = offset / LINE_SIZE;
        size_t skip = offset % LINE_SIZE;
        size_t take = LINE_SIZE - skip < size - done ? LINE_SIZE - skip : size - done;
        pthread_mutex_lock(&d->lock);
        if (d->cancel || d->changed || d->stop) {
            errno = d->changed ? ENODEV : ECANCELED;
            pthread_mutex_unlock(&d->lock);
            return done ? (ptrdiff_t)done : -1;
        }
        int i = find(d, line);
        follow(d, line);
        if (i < 0) i = load(d, line);
        if (i >= 0) {
            d->slots[i].used = ++d->clock;
            memcpy((char *)buf + done, d->cache + (size_t)i * LINE_SIZE + skip, take);
            pthread_mutex_unlock(&d->lock);
        } else {
            pthread_mutex_unlock(&d->lock);
            // A bad or scrambled neighbour must not hide readable blocks.
            uint8_t block[DRIVE_BLOCK];
            skip = offset % DRIVE_BLOCK;
            if (take > DRIVE_BLOCK - skip) take = DRIVE_BLOCK - skip;
            if (read_blocks(d, block, offset / DRIVE_BLOCK, 1))
                return done ? (ptrdiff_t)done : -1;
            memcpy((char *)buf + done, block + skip, take);
        }
        done += take;
        offset += take;
    }
    return done;
}

ptrdiff_t drive_read(drive *d, void *buf, size_t size, uint64_t offset)
{
    pthread_mutex_lock(&d->lock);
    d->readers++;
    pthread_mutex_unlock(&d->lock);
    ptrdiff_t n = read_cached(d, buf, size, offset);
    int error = errno;
    pthread_mutex_lock(&d->lock);
    if (--d->readers == 0) pthread_cond_broadcast(&d->filled);
    pthread_mutex_unlock(&d->lock);
    errno = error;
    return n;
}

uint64_t drive_size(drive *d)
{
    pthread_mutex_lock(&d->lock);
    uint64_t size = (uint64_t)d->info.blocks * DRIVE_BLOCK;
    pthread_mutex_unlock(&d->lock);
    return size;
}

bool drive_media_changed(drive *d)
{
    const uint8_t ready[6] = { 0 };
    uint32_t sense;
    run(d, ready, 6, NULL, 0, false, 5000, &sense);
    pthread_mutex_lock(&d->lock);
    bool changed = d->changed;
    pthread_mutex_unlock(&d->lock);
    return changed;
}

static void copy_id(char *to, const uint8_t *from, int size)
{
    int end = 0;
    for (int i = 0; i < size; i++) {
        to[i] = from[i] >= 32 && from[i] < 127 ? from[i] : ' ';
        if (to[i] != ' ') end = i + 1;
    }
    to[end] = 0;
}

drive *drive_new(const drive_transport *io)
{
    drive *d = calloc(1, sizeof *d);
    if (!d) { io->close(io->opaque); return NULL; }
    d->io = *io;
    pthread_mutex_init(&d->bus, NULL);
    pthread_mutex_init(&d->lock, NULL);
    pthread_condattr_t clock;
    pthread_condattr_init(&clock);
    pthread_condattr_setclock(&clock, CLOCK_MONOTONIC);
    pthread_cond_init(&d->wake, &clock);
    pthread_condattr_destroy(&clock);
    pthread_cond_init(&d->filled, NULL);
    d->busy_line = d->previous = NO_LINE;
    const uint8_t inquiry[6] = { 0x12, 0, 0, 0, 36, 0 };
    uint8_t id[36];
    uint32_t sense;
    bool known = false;
    // The first transfer after a claim can fail on some USB bridges.
    for (int i = 0; i < 3 && !known; i++) {
        if (i) pause_ms(200);
        known = run(d, inquiry, 6, id, sizeof id, false, 5000, &sense) == sizeof id;
    }
    if (!known || id[0] != 5) {
        if (known) note(d, "This USB device is not a disc drive");
        drive_free(d);
        return NULL;
    }
    copy_id(d->info.vendor, id + 8, 8);
    copy_id(d->info.product, id + 16, 16);
    return d;
}

static void forget_disc(drive *d)
{
    pthread_mutex_lock(&d->lock);
    d->stop = true;
    pthread_cond_signal(&d->wake);
    pthread_mutex_unlock(&d->lock);
    if (d->reading) pthread_join(d->reader, NULL);
    pthread_mutex_lock(&d->lock);
    // They end soon: no new transfer starts while stopping.
    while (d->readers) pthread_cond_wait(&d->filled, &d->lock);
    d->reading = d->stop = d->changed = d->cancel = false;
    free(d->cache);
    free(d->slots);
    d->cache = NULL;
    d->slots = NULL;
    d->lines = 0;
    d->next = d->last = 0;
    d->speed = 0;
    d->faster = d->full = false;
    d->previous = d->busy_line = NO_LINE;
    d->info.blocks = 0;
    pthread_mutex_unlock(&d->lock);
}

void drive_free(drive *d)
{
    drive_withdraw(d);
    drive_cancel(d, true);
    pthread_mutex_lock(&d->lock);
    bool rest = d->info.blocks && !d->changed;
    pthread_mutex_unlock(&d->lock);
    forget_disc(d);
    if (rest) spin_down(d, 0);
    d->io.close(d->io.opaque);
    pthread_cond_destroy(&d->filled);
    pthread_cond_destroy(&d->wake);
    pthread_mutex_destroy(&d->lock);
    pthread_mutex_destroy(&d->bus);
    free(d);
}

void drive_cancel(drive *d, bool cancel)
{
    pthread_mutex_lock(&d->lock);
    d->cancel = cancel;
    pthread_cond_broadcast(&d->wake);
    pthread_mutex_unlock(&d->lock);
}

static drive_medium medium_of(int profile)
{
    if (profile == 0) return MEDIUM_NONE;
    if (profile >= 0x08 && profile <= 0x0a) return MEDIUM_CD;
    if (profile >= 0x10 && profile <= 0x2b) return MEDIUM_DVD;
    if (profile >= 0x40 && profile <= 0x43) return MEDIUM_BLURAY;
    return MEDIUM_OTHER;
}

static uint32_t be32(const uint8_t *p)
{
    return (uint32_t)p[0] << 24 | p[1] << 16 | p[2] << 8 | p[3];
}

bool drive_identify(drive *d, int wait_ms, drive_info *info)
{
    uint32_t sense;
    forget_disc(d);
    drive_info found = d->info;
    found.medium = MEDIUM_NONE;
    found.profile = 0;
    found.protection = found.region_mask = found.disc_regions = -1;
    found.region_scheme = found.region_state = found.region_changes = 0;
    *info = found;

    const uint8_t ready[6] = { 0 };
    int64_t end = now_ms() + wait_ms;
    while (run(d, ready, 6, NULL, 0, false, 10000, &sense) < 0) {
        // 02/3a without a disc. 02/04 while the drive spins up.
        int lost = errno == ENODEV;
        if (sense >> 8 == (2u << 8 | 0x3a)) { note(d, "No disc in the drive"); return false; }
        if (sense == SENSE(2, 4, 2)) {      // Stopped, by us or another player
            const uint8_t start[6] = { 0x1b, 0, 0, 0, 1, 0 };
            pthread_mutex_lock(&d->bus);
            quick(d, start, 6, NULL, 0, false);
            d->stopped = false;
            pthread_mutex_unlock(&d->bus);
        }
        pthread_mutex_lock(&d->lock);
        bool stop = d->cancel;
        pthread_mutex_unlock(&d->lock);
        if (stop || lost || now_ms() >= end) return false;
        pause_ms(300);
    }

    const uint8_t feature[10] = { 0x46, 0, 0, 0, 0, 0, 0, 0, 8, 0 };
    uint8_t reply[32] = { 0 };
    if (run(d, feature, 10, reply, 8, false, 10000, &sense) >= 8)
        found.profile = reply[6] << 8 | reply[7];
    found.medium = medium_of(found.profile);

    const uint8_t capacity[10] = { 0x25 };
    if (run(d, capacity, 10, reply, 8, false, 20000, &sense) < 8) return false;
    uint32_t last = be32(reply);
    if (last == UINT32_MAX || be32(reply + 4) != DRIVE_BLOCK) {
        note(d, "Unsupported disc sector size");
        return false;
    }

    if (found.medium == MEDIUM_DVD) {
        const uint8_t copyright[12] = { 0xad, 0, 0, 0, 0, 0, 0, 1, 0, 8, 0, 0 };
        if (run(d, copyright, 12, reply, 8, false, 10000, &sense) >= 6) {
            found.protection = reply[4];
            found.disc_regions = reply[5];
        }
        const uint8_t region[12] = { 0xa4, 0, 0, 0, 0, 0, 0, 0, 0, 8, 8, 0 };
        if (run(d, region, 12, reply, 8, false, 10000, &sense) >= 7) {
            found.region_state = reply[4] >> 6;
            found.region_changes = reply[4] & 7;
            found.region_mask = reply[5];
            found.region_scheme = reply[6];
        }
    }
    found.blocks = last + 1;
    pthread_mutex_lock(&d->bus);
    ask_speed(d, &found, 0);
    d->stopped = false;
    d->used = now_ms();
    pthread_mutex_unlock(&d->bus);

    int lines = found.medium == MEDIUM_BLURAY ? BD_LINES : DVD_LINES;
    pthread_mutex_lock(&d->lock);
    d->cache = malloc((size_t)lines * LINE_SIZE);
    d->slots = malloc(lines * sizeof *d->slots);
    if (!d->cache || !d->slots) {
        pthread_mutex_unlock(&d->lock);
        note(d, "Not enough memory for disc reading");
        forget_disc(d);
        return false;
    }
    for (int i = 0; i < lines; i++) d->slots[i] = (slot){ NO_LINE, 0 };
    d->lines = lines;
    d->ahead = lines == BD_LINES ? BD_AHEAD : DVD_AHEAD;
    d->info = found;
    d->changed = false;
    d->sense = 0;
    d->error[0] = 0;
    d->reading = pthread_create(&d->reader, NULL, read_ahead, d) == 0;
    pthread_mutex_unlock(&d->lock);
    *info = found;
    return true;
}

static int read_cd(drive *d, void *buf, uint32_t lba, int sectors, int kind, int fields)
{
    if (sectors < 1 || sectors > 26) return -1;
    const uint8_t cdb[12] = { 0xbe, kind << 2, lba >> 24, lba >> 16, lba >> 8, lba,
                              0, 0, sectors, fields, 0, 0 };
    uint32_t sense;
    for (int attempt = 0; attempt < 3; attempt++) {
        int n = run(d, cdb, 12, buf, sectors * 2352, false, 20000, &sense);
        if (n == sectors * 2352) return 0;
        if (n < 0 && errno == ENODEV) return -1;
    }
    return -1;
}

int drive_read_audio(drive *d, void *buf, uint32_t lba, int sectors) { return read_cd(d, buf, lba, sectors, 1, 0x10); }
int drive_read_raw(drive *d, void *buf, uint32_t lba, int sectors) { return read_cd(d, buf, lba, sectors, 0, 0xf8); }

int drive_toc(drive *d, uint8_t *buf, int size)
{
    const uint8_t cdb[10] = { 0x43, 0, 0, 0, 0, 0, 0, size >> 8, size, 0 };
    uint32_t sense;
    return run(d, cdb, 10, buf, size, false, 20000, &sense);
}

bool drive_tray(drive *d, bool load)
{
    uint32_t sense;
    if (!load) {
        // Nothing more ahead. The disc stays readable in case the drive refuses.
        pthread_mutex_lock(&d->lock);
        d->last = d->next;
        pthread_mutex_unlock(&d->lock);
    }
    const uint8_t unlock[6] = { 0x1e };
    run(d, unlock, 6, NULL, 0, false, 5000, &sense);
    const uint8_t move[6] = { 0x1b, 0, 0, 0, load ? 3 : 2, 0 };
    for (int attempt = 0; attempt < 3; attempt++) {
        if (run(d, move, 6, NULL, 0, false, 20000, &sense) >= 0) {
            if (!load) forget_disc(d);
            return true;
        }
        if (sense >> 16 != 6 && sense >> 16 != 2) return false;
        pause_ms(300);
    }
    return false;
}

void drive_error(drive *d, char *text, size_t size)
{
    pthread_mutex_lock(&d->lock);
    snprintf(text, size, "%s", d->error);
    pthread_mutex_unlock(&d->lock);
}

uint32_t drive_sense(drive *d)
{
    pthread_mutex_lock(&d->lock);
    uint32_t sense = d->sense;
    pthread_mutex_unlock(&d->lock);
    return sense;
}

int drive_packet(drive *d, const uint8_t *cdb, int cdb_size, void *data,
                 uint32_t size, bool out)
{
    uint32_t sense;
    if (cdb[0] == 0xa3 || cdb[0] == 0xa4 || cdb[0] == 0xad) {
        // Keep read-ahead out of the middle of a key exchange.
        pthread_mutex_lock(&d->lock);
        d->quiet_until = now_ms() + 300;
        pthread_mutex_unlock(&d->lock);
    }
    return run(d, cdb, cdb_size, data, size, out, 10000, &sense);
}

static int report_key(drive *d, int agid, int format, uint32_t lba, uint8_t *buf, int size)
{
    const uint8_t cdb[12] = { 0xa4, 0, lba >> 24, lba >> 16, lba >> 8, lba,
                              0, 0, size >> 8, size, format | agid << 6, 0 };
    int n = drive_packet(d, cdb, 12, size ? buf : NULL, size, false);
    return n < 0 || n < size ? -1 : 0;
}

static int send_key(drive *d, int agid, int format, uint8_t *buf, int size)
{
    const uint8_t cdb[12] = { 0xa3, 0, 0, 0, 0, 0, 0, 0, size >> 8, size, format | agid << 6, 0 };
    return drive_packet(d, cdb, 12, buf, size, true) < 0 ? -1 : 0;
}

// Same requests and replies as dvd_do_auth() in the Linux CD-ROM driver.
static int authenticate(drive *d, dvd_authinfo *a)
{
    uint8_t buf[16] = { 0 };
    switch (a->type) {
        case DVD_LU_SEND_AGID:
            if (report_key(d, a->lsa.agid, 0, 0, buf, 8)) return -1;
            a->lsa.agid = buf[7] >> 6;
            return 0;
        case DVD_LU_SEND_CHALLENGE:
            if (report_key(d, a->lsc.agid, 1, 0, buf, 16)) return -1;
            memcpy(a->lsc.chal, buf + 4, sizeof a->lsc.chal);
            a->type = DVD_HOST_SEND_KEY2;
            return 0;
        case DVD_LU_SEND_KEY1:
            if (report_key(d, a->lsk.agid, 2, 0, buf, 12)) return -1;
            memcpy(a->lsk.key, buf + 4, sizeof a->lsk.key);
            a->type = DVD_HOST_SEND_CHALLENGE;
            return 0;
        case DVD_LU_SEND_TITLE_KEY:
            if (report_key(d, a->lstk.agid, 4, a->lstk.lba, buf, 12)) return -1;
            a->lstk.cpm = buf[4] >> 7 & 1;
            a->lstk.cp_sec = buf[4] >> 6 & 1;
            a->lstk.cgms = buf[4] >> 4 & 3;
            memcpy(a->lstk.title_key, buf + 5, sizeof a->lstk.title_key);
            return 0;
        case DVD_LU_SEND_ASF:
            if (report_key(d, a->lsasf.agid, 5, 0, buf, 8)) return -1;
            a->lsasf.asf = buf[7] & 1;
            return 0;
        case DVD_LU_SEND_RPC_STATE:
            if (report_key(d, 0, 8, 0, buf, 8)) return -1;
            a->lrpcs.type = buf[4] >> 6;
            a->lrpcs.vra = buf[4] >> 3 & 7;
            a->lrpcs.ucca = buf[4] & 7;
            a->lrpcs.region_mask = buf[5];
            a->lrpcs.rpc_scheme = buf[6];
            return 0;
        case DVD_INVALIDATE_AGID:
            return report_key(d, a->lsa.agid, 0x3f, 0, buf, 0);
        case DVD_HOST_SEND_CHALLENGE:
            buf[1] = 0x0e;
            memcpy(buf + 4, a->hsc.chal, sizeof a->hsc.chal);
            if (send_key(d, a->hsc.agid, 1, buf, 16)) return -1;
            a->type = DVD_LU_SEND_KEY1;
            return 0;
        case DVD_HOST_SEND_KEY2:
            buf[1] = 0x0a;
            memcpy(buf + 4, a->hsk.key, sizeof a->hsk.key);
            if (send_key(d, a->hsk.agid, 3, buf, 12)) {
                a->type = DVD_AUTH_FAILURE;
                return -1;
            }
            a->type = DVD_AUTH_ESTABLISHED;
            return 0;
    }
    errno = EPERM;    // Includes DVD_HOST_SEND_RPC_STATE, the region change
    return -1;
}

static int read_structure(drive *d, dvd_struct *s)
{
    uint8_t buf[4 + 2048] = { 0 };
    int size = s->type == DVD_STRUCT_COPYRIGHT ? 8 : s->type == DVD_STRUCT_DISCKEY ? (int)sizeof buf : 0;
    if (!size) { errno = EINVAL; return -1; }
    int agid = s->type == DVD_STRUCT_DISCKEY ? s->disckey.agid : 0;
    int layer = s->type == DVD_STRUCT_COPYRIGHT ? s->copyright.layer_num : 0;
    const uint8_t cdb[12] = { 0xad, 0, 0, 0, 0, 0, layer, s->type, size >> 8, size, agid << 6, 0 };
    if (drive_packet(d, cdb, 12, buf, size, false) < size) return -1;
    if (s->type == DVD_STRUCT_COPYRIGHT) {
        s->copyright.cpst = buf[4];
        s->copyright.rmi = buf[5];
    } else memcpy(s->disckey.value, buf + 4, 2048);
    return 0;
}

int drive_ioctl(drive *d, unsigned long request, void *arg)
{
    switch (request) {
        case DVD_AUTH: return authenticate(d, arg);
        case DVD_READ_STRUCT: return read_structure(d, arg);
        case SG_IO: {
            struct sg_io_hdr *h = arg;
            if (h->cmd_len < 6 || h->cmd_len > 16) { errno = EINVAL; return -1; }
            uint8_t cdb[16] = { 0 };
            memcpy(cdb, h->cmdp, h->cmd_len);
            int n = drive_packet(d, cdb, h->cmd_len, h->dxferp, h->dxfer_len,
                                 h->dxfer_direction == SG_DXFER_TO_DEV);
            h->status = n < 0 ? 2 : 0;
            h->resid = (int)h->dxfer_len - (n < 0 ? 0 : n);
            return n < 0 ? -1 : 0;
        }
    }
    errno = ENOTTY;
    return -1;
}

// Several libraries can hold the published drive at once.
#define HANDLES 16
static pthread_mutex_t registry = PTHREAD_MUTEX_INITIALIZER;
static struct { drive *d; char path[1024]; } published;
static bool taken[HANDLES];

void drive_publish(drive *d, const char *path)
{
    pthread_mutex_lock(&registry);
    published.d = d;
    snprintf(published.path, sizeof published.path, "%s", path);
    pthread_mutex_unlock(&registry);
}

void drive_withdraw(drive *d)
{
    pthread_mutex_lock(&registry);
    if (published.d == d) published.d = NULL;
    pthread_mutex_unlock(&registry);
}

bool drive_is_published(const char *path)
{
    pthread_mutex_lock(&registry);
    bool match = published.d && path && !strcmp(path, published.path);
    pthread_mutex_unlock(&registry);
    return match;
}

int drive_open_path(const char *path) { return drive_is_published(path) ? drive_open_shared() : -1; }

int drive_open_shared(void)
{
    int handle = -1;
    pthread_mutex_lock(&registry);
    for (int i = 0; published.d && i < HANDLES && handle < 0; i++)
        if (!taken[i]) { taken[i] = true; handle = DRIVE_FIRST_HANDLE + i; }
    pthread_mutex_unlock(&registry);
    return handle;
}

static bool in_use(drive *d)
{
    bool used = false;
    pthread_mutex_lock(&registry);
    for (int i = 0; published.d == d && i < HANDLES; i++) used |= taken[i];
    pthread_mutex_unlock(&registry);
    return used;
}

int drive_close_handle(int handle)
{
    if (handle < DRIVE_FIRST_HANDLE || handle >= DRIVE_FIRST_HANDLE + HANDLES) return -1;
    pthread_mutex_lock(&registry);
    taken[handle - DRIVE_FIRST_HANDLE] = false;
    pthread_mutex_unlock(&registry);
    return 0;
}

// The owner closes every player before it frees the drive.
drive *drive_from_handle(int handle)
{
    if (handle < DRIVE_FIRST_HANDLE || handle >= DRIVE_FIRST_HANDLE + HANDLES) return NULL;
    pthread_mutex_lock(&registry);
    drive *d = taken[handle - DRIVE_FIRST_HANDLE] ? published.d : NULL;
    pthread_mutex_unlock(&registry);
    return d;
}
