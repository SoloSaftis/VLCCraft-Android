// SPDX-License-Identifier: GPL-2.0-or-later
#ifndef CRAFT_DISC_USB_H
#define CRAFT_DISC_USB_H
#include "drive.h"
// Bulk-Only transport on an interface that the caller has claimed. The caller
// keeps fd open until close. False when out of memory.
bool usb_transport(drive_transport *, int fd, int interface, int in, int out);
// Give a wrongly chosen device back to its kernel driver.
void usb_reattach(int fd, int interface);
#endif
