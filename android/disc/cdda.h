// SPDX-License-Identifier: GPL-2.0-or-later
// Audio CD tracks as WAV streams and Video CD tracks as MPEG, read through the player's own drive.
#ifndef CRAFT_CDDA_H
#define CRAFT_CDDA_H
#include "drive.h"

typedef struct { int number; uint32_t first, sectors; bool video; } cd_track;

// Audio tracks, or the movie tracks of a Video CD. Other data is left out.
int cd_tracks(drive *, cd_track out[99]);

typedef struct cd_stream cd_stream;
cd_stream *cd_open(int number);     // Track of the published drive
uint64_t cd_size(const cd_stream *);
ptrdiff_t cd_read(cd_stream *, void *buf, size_t size);
int cd_seek(cd_stream *, uint64_t offset);
void cd_close(cd_stream *);
#endif
