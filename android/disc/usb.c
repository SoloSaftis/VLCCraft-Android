// SPDX-License-Identifier: GPL-2.0-or-later
#include "usb.h"
#include <errno.h>
#include <linux/usbdevice_fs.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>

typedef struct { int fd, interface, in, out; uint32_t tag; } usb;

static int control(usb *u, int type, int request, int value, int index, void *data, int size)
{
    struct usbdevfs_ctrltransfer c = { type, request, value, index, size, 5000, data };
    return ioctl(u->fd, USBDEVFS_CONTROL, &c);
}

static int bulk(usb *u, int endpoint, void *data, uint32_t size, int timeout)
{
    struct usbdevfs_bulktransfer b = { endpoint, size, timeout, data };
    int n;
    do n = ioctl(u->fd, USBDEVFS_BULK, &b); while (n < 0 && errno == EINTR);
    return n;
}

static int clear_halt(usb *u, int endpoint)
{
    unsigned ep = endpoint;
    return ioctl(u->fd, USBDEVFS_CLEAR_HALT, &ep);
}

static int lost(void) { return errno == ENODEV || errno == ESHUTDOWN; }

static int recover(usb *u)
{
    if (lost()) return TRANSPORT_LOST;
    control(u, 0x21, 0xff, 0, u->interface, NULL, 0);
    clear_halt(u, u->in);
    if (clear_halt(u, u->out) < 0 && lost()) return TRANSPORT_LOST;
    return TRANSPORT_FAILED;
}

static void put32(uint8_t *p, uint32_t v) { for (int i = 0; i < 4; i++) p[i] = v >> 8 * i; }
static uint32_t get32(const uint8_t *p)
{
    return p[0] | p[1] << 8 | p[2] << 16 | (uint32_t)p[3] << 24;
}

static int command(void *opaque, const uint8_t *cdb, int cdb_size, void *data,
                   uint32_t size, bool out, int timeout)
{
    usb *u = opaque;
    uint8_t cbw[31] = { 0 }, csw[13];
    put32(cbw, 0x43425355);
    put32(cbw + 4, ++u->tag);
    put32(cbw + 8, size);
    cbw[12] = size && !out ? 0x80 : 0;
    cbw[14] = cdb_size;
    memcpy(cbw + 15, cdb, cdb_size);
    if (bulk(u, u->out, cbw, sizeof cbw, 5000) != sizeof cbw) return recover(u);

    int moved = 0;
    if (size) {
        moved = bulk(u, out ? u->out : u->in, data, size, timeout);
        if (moved < 0) {
            // A halted endpoint ends the data early. The status tells why.
            if (errno != EPIPE || clear_halt(u, out ? u->out : u->in) < 0) return recover(u);
            moved = 0;
        }
    }
    int n = bulk(u, u->in, csw, sizeof csw, timeout);
    if (n < 0 && errno == EPIPE && clear_halt(u, u->in) == 0)
        n = bulk(u, u->in, csw, sizeof csw, timeout);
    if (n != sizeof csw || get32(csw) != 0x53425355 || get32(csw + 4) != u->tag || csw[12] > 1) {
        if (n >= 0) errno = EPROTO;
        return recover(u);
    }
    if (csw[12] == 1) return TRANSPORT_CHECK;
    uint32_t residue = get32(csw + 8);
    if (residue <= size && (uint32_t)moved > size - residue) moved = size - residue;
    return moved;
}

static void finish(void *opaque) { free(opaque); }

bool usb_transport(drive_transport *t, int fd, int interface, int in, int out)
{
    usb *u = malloc(sizeof *u);
    if (!u) return false;
    *u = (usb){ fd, interface, in, out, 0 };
    *t = (drive_transport){ command, finish, u };
    return true;
}

void usb_reattach(int fd, int interface)
{
    ioctl(fd, USBDEVFS_RELEASEINTERFACE, &interface);
    struct usbdevfs_ioctl c = { interface, USBDEVFS_CONNECT, NULL };
    ioctl(fd, USBDEVFS_IOCTL, &c);
}
