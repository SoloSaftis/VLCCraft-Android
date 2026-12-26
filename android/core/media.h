// SPDX-License-Identifier: GPL-2.0-or-later
#ifndef CRAFT_MEDIA_H
#define CRAFT_MEDIA_H
#include <jni.h>
#include <vlc/vlc.h>
#include <stdbool.h>
/* player.c hands its instance over before playback: login prompts, per-media
 * options (engine arguments starting with ':') and the selected renderer. */
void craft_end_pause(libvlc_media_player_t *player);
void craft_prepare(libvlc_instance_t *instance, libvlc_media_player_t *player, bool network);
/* player.c. Borrowed until the Java Player is closed. */
libvlc_media_player_t *craft_media_player(jlong handle);
#endif
