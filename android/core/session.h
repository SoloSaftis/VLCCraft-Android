// SPDX-License-Identifier: GPL-2.0-or-later
// Access to a Player's engine for other bridge files. Hold the Java Player's lock while using these.
#pragma once
#include <jni.h>
#include <stdbool.h>
#include <vlc/vlc.h>

libvlc_media_player_t *craft_player(jlong handle);
libvlc_media_tracklist_t *craft_subtitle_menu(jlong handle);
