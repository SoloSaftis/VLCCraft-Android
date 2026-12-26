// SPDX-License-Identifier: GPL-2.0-or-later
// A CD/DVD/Blu-ray drive reached through a caller supplied SCSI transport.
// Android has no optical block device, so libdvdcss, libaacs, libbluray and the
// UDF reader use this in place of one.
#ifndef CRAFT_DRIVE_H
#define CRAFT_DRIVE_H
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#define DRIVE_BLOCK 2048
#define DRIVE_FIRST_HANDLE 0x40000000

enum { TRANSPORT_FAILED = -1, TRANSPORT_CHECK = -2, TRANSPORT_LOST = -3 };

typedef struct {
    // Bytes moved, or one of the TRANSPORT codes. CHECK means that the drive
    // refused the command and holds sense data.
    int (*command)(void *opaque, const uint8_t *cdb, int cdb_size,
                   void *data, uint32_t size, bool out, int timeout_ms);
    void (*close)(void *opaque);
    void *opaque;
} drive_transport;

typedef struct drive drive;

typedef enum { MEDIUM_NONE, MEDIUM_CD, MEDIUM_DVD, MEDIUM_BLURAY, MEDIUM_OTHER } drive_medium;

typedef struct {
    drive_medium medium;
    int profile;          // MMC current profile
    uint32_t blocks;
    int protection;       // DVD copyright protection type, -1 unknown
    int region_mask;      // drive regions, a clear bit is allowed. -1 unknown
    int region_scheme;    // 0 RPC-I, 1 RPC-II
    int region_state;     // 0 not set, 1 set, 2 last change, 3 permanent
    int region_changes;   // user changes left. Read only, never spent here.
    int disc_regions;     // DVD region mask of the disc, -1 unknown
    char vendor[9], product[17];
} drive_info;

// NULL when the peripheral is not an optical drive. The transport is then
// closed. Sends INQUIRY only, so a disk chosen by mistake is left alone.
drive *drive_new(const drive_transport *);
void drive_free(drive *);

// Waits for the disc to spin up. False without a readable disc.
bool drive_identify(drive *, int wait_ms, drive_info *);
bool drive_media_changed(drive *);

// Whole or partial blocks at any offset. Bytes read, 0 at the end, -1 on error.
ptrdiff_t drive_read(drive *, void *buf, size_t size, uint64_t offset);
uint64_t drive_size(drive *);

// Audio sectors, 2352 bytes each.
int drive_read_audio(drive *, void *buf, uint32_t lba, int sectors);
// The same size with sync, headers and data of any other kind of sector.
int drive_read_raw(drive *, void *buf, uint32_t lba, int sectors);
// Raw READ TOC response (format 0, addresses as LBA).
int drive_toc(drive *, uint8_t *buf, int size);

// load closes the tray. False with the sense code in drive_error().
bool drive_tray(drive *, bool load);
void drive_cancel(drive *, bool cancel);   // Unblocks readers while closing

// Last refusal or transport failure as text without disc data.
void drive_error(drive *, char *text, size_t size);
// Sense key, ASC and ASCQ of the last refusal, 0 when none.
uint32_t drive_sense(drive *);

// Runs an allowed MMC command. 0 or the byte count on success, -1 on error.
int drive_packet(drive *, const uint8_t *cdb, int cdb_size, void *data,
                 uint32_t size, bool out);
// Subset of the Linux CD-ROM and SG_IO ioctls used by libdvdcss.
int drive_ioctl(drive *, unsigned long request, void *arg);

// The libraries open discs by path. A path given here stands for the drive.
void drive_publish(drive *, const char *path);
void drive_withdraw(drive *);
bool drive_is_published(const char *path);
int drive_open_path(const char *path);
int drive_open_shared(void);               // The published drive, whatever its path
int drive_close_handle(int handle);
drive *drive_from_handle(int handle);

extern void (*drive_log)(const char *text);

// Time without a read until the disc stops: while a player has the drive open,
// and after the last one closed it. Tests shorten these.
extern int drive_idle_ms, drive_rest_ms;
#endif
