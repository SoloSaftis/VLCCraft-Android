// SPDX-License-Identifier: GPL-2.0-or-later
#include "session.h"
#include <vlc_common.h>
#define N_(text) text
#include "../../lib/media_player_internal.h"
#include <vlc_player.h>
#include <vlc_variables.h>

// libvlc creates a separate player from the main playlist in src/libvlc.c.
void craft_end_pause(libvlc_media_player_t *mp)
{
    if (!var_InheritBool(mp, "play-and-pause")) return;
    vlc_player_Lock(mp->player);
    vlc_player_SetPlayAndPause(mp->player, true);
    vlc_player_Unlock(mp->player);
}

#include "io_github_solosaftis_vlccraft_core_TimelineScan.h"
#include <string.h>

// Snapshot programme and stream identity with the source-relative ordinal.
// Never modify the track lists retained for an open TV selection dialog.
JNIEXPORT jbyteArray JNICALL Java_io_github_solosaftis_vlccraft_core_TimelineScan_selected(
    JNIEnv *env, jclass cls, jlong handle, jboolean subtitles)
{
    vlc_player_t *p = craft_player(handle)->player;
    enum es_format_category_e cat = subtitles ? SPU_ES : AUDIO_ES;
    jbyteArray result = NULL;
    vlc_player_Lock(p);
    const struct vlc_player_track *track = vlc_player_GetSelectedTrack(p, cat);
    if (track) {
        const char *uri = vlc_es_id_GetSourceUri(track->es_id);
        const char *id = vlc_es_id_GetStrId(track->es_id);
        const char *prefix = subtitles ? "spu/" : "audio/";
        size_t offset = uri ? 33 : 0;
        if (strlen(id) < offset || strncmp(id + offset, prefix, strlen(prefix))) goto done;
        int index = 0;
        for (size_t i = 0; i < vlc_player_GetTrackCount(p, cat); ++i) {
            const struct vlc_player_track *other = vlc_player_GetTrackAt(p, cat, i);
            if (other == track) break;
            if (!strncmp(id, vlc_es_id_GetStrId(other->es_id), offset + strlen(prefix))) ++index;
        }
        size_t length = uri ? strlen(uri) : 0;
        if (index > 255 || length > 8192) goto done;
        const struct vlc_player_program *program = vlc_player_GetSelectedProgram(p);
        int32_t ids[] = { program ? program->group_id : -1,
            vlc_es_id_IsStrIdStable(track->es_id) ? vlc_es_id_GetInputId(track->es_id) : -1 };
        size_t header = sizeof(ids) + 1;
        result = (*env)->NewByteArray(env, length + header);
        if (result) {
            jbyte ordinal = index;
            (*env)->SetByteArrayRegion(env, result, 0, 1, &ordinal);
            (*env)->SetByteArrayRegion(env, result, 1, sizeof(ids), (const jbyte *)ids);
            if (length) (*env)->SetByteArrayRegion(env, result, header, length, (const jbyte *)uri);
        }
    }
done:
    vlc_player_Unlock(p);
    return result;
}
