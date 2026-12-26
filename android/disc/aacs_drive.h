// SPDX-License-Identifier: GPL-2.0-or-later
// Lets the player answer libaacs' drive commands. Shared by the player and
// the patched libaacs, which looks up aacs_set_drive_cb by name.
#ifndef CRAFT_AACS_DRIVE_H
#define CRAFT_AACS_DRIVE_H
#include <stddef.h>
#include <stdint.h>

typedef struct aacs_drive_cb {
    int  (*open)(const char *path);     // Below zero: not the player's drive
    int  (*close)(int handle);
    // 12 byte command. Returns below zero when the drive refuses.
    int  (*packet)(int handle, const uint8_t *cdb, uint8_t *buf, size_t size, int write);
} aacs_drive_cb;

typedef void (*aacs_set_drive_cb_fn)(const aacs_drive_cb *);
#endif
