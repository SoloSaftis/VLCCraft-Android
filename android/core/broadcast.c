// SPDX-License-Identifier: GPL-2.0-or-later
#include "io_github_solosaftis_vlccraft_core_Broadcast.h"
#include "bridge.h"
#include <vlc_common.h>
#define N_(text) text
#include "../../lib/media_player_internal.h"
#include <vlc_input_item.h>
#include <vlc_player.h>

#define JNI(name) Java_io_github_solosaftis_vlccraft_core_Broadcast_##name
#define KEY(name) io_github_solosaftis_vlccraft_core_Broadcast_##name

JNIEXPORT jint JNICALL JNI(inspect)(JNIEnv *env, jclass cls, jlong handle)
{
    if (!handle) return 0;
    vlc_player_t *p = craft_media_player(handle)->player;
    vlc_player_Lock(p);
    int state = 0;
    if (vlc_player_HasTeletextMenu(p)) {
        state |= KEY(TEXT);
        if (vlc_player_IsTeletextEnabled(p)) state |= KEY(ENABLED);
        if (vlc_player_IsTeletextTransparent(p)) state |= KEY(TRANSPARENT);
        unsigned page = vlc_player_GetTeletextPage(p);
        if (page >= 100 && page <= 899) state |= page << 8;
    }
    input_item_t *item = vlc_player_GetCurrentMedia(p);
    if (item) {
        vlc_mutex_lock(&item->lock);
        for (int i = 0; i < item->i_epg && i < 8192; ++i)
            if (item->pp_epg[i]->i_event) { state |= KEY(GUIDE); break; }
        vlc_mutex_unlock(&item->lock);
    }
    vlc_player_Unlock(p);
    return state;
}

// Each field ends in US and each record in LF. Limit untrusted broadcast text.
static void field(struct craft_text *out, const char *value, int limit)
{
    size_t start = out->used;
    craft_put(out, "%.*s", limit, value ? value : "");
    for (size_t i = start; i < out->used; ++i)
        if ((unsigned char)out->data[i] < 32) out->data[i] = ' ';
    craft_put(out, "\x1f");
}

// Capture program IDs and an independent reference to the same input.
struct snapshot {
    input_item_t *item;
    struct craft_text programs;
};

JNIEXPORT jlong JNICALL JNI(begin)(JNIEnv *env, jclass cls, jlong handle)
{
    if (!handle) return 0;
    struct snapshot *snapshot = malloc(sizeof(*snapshot));
    if (!snapshot) return 0;
    struct craft_text out = {0};
    vlc_player_t *p = craft_media_player(handle)->player;
    vlc_player_Lock(p);
    input_item_t *item = vlc_player_HoldCurrentMedia(p);
    size_t count = vlc_player_GetProgramCount(p);
    for (size_t i = 0; i < count && i < 1024; ++i) {
        const struct vlc_player_program *program = vlc_player_GetProgramAt(p, i);
        craft_put(&out, "P\037%d\037%d\037", program->group_id, program->selected);
        field(&out, program->name, 256);
        craft_put(&out, "\n");
    }
    vlc_player_Unlock(p);
    snapshot->item = item;
    snapshot->programs = out;
    return (jlong)(intptr_t)snapshot;
}

// Consume the snapshot, even when the allocation of a Java array fails.
JNIEXPORT jbyteArray JNICALL JNI(read)(JNIEnv *env, jclass cls, jlong handle)
{
    struct snapshot *snapshot = (struct snapshot *)(intptr_t)handle;
    if (!snapshot) return NULL;
    input_item_t *item = snapshot->item;
    struct craft_text out = snapshot->programs;
    free(snapshot);
    if (item) {
        vlc_mutex_lock(&item->lock);
        craft_put(&out, "T\037%" PRId64 "\n", item->i_epg_time);
        // Give present/following tables priority over long schedules.
        int remaining = 8192;
        for (int present = 1; present >= 0; --present) {
            for (int i = 0; i < item->i_epg && i < 8192 && remaining && !out.failed; ++i) {
                const vlc_epg_t *table = item->pp_epg[i];
                if (table->b_present != present || !table->i_event) continue;
                craft_put(&out, "C\037%u\037", table->i_source_id);
                field(&out, table->psz_name, 256);
                craft_put(&out, "\n");
                for (size_t j = 0; j < table->i_event && remaining && !out.failed; ++j) {
                    const vlc_epg_event_t *e = table->pp_event[j];
                    craft_put(&out, "E\037%" PRId64 "\037%u\037%d\037", e->i_start,
                              e->i_duration, e == table->p_current);
                    field(&out, e->psz_name, 256);
                    field(&out, e->psz_short_description, 512);
                    field(&out, e->psz_description, 4096);
                    craft_put(&out, "\n");
                    --remaining;
                    if (out.used >= 4 * 1024 * 1024) remaining = 0;
                }
            }
        }
        vlc_mutex_unlock(&item->lock);
        input_item_Release(item);
    }
    return craft_bytes(env, &out);
}

JNIEXPORT jboolean JNICALL JNI(select)(JNIEnv *env, jclass cls, jlong handle, jint id)
{
    if (!handle) return false;
    vlc_player_t *p = craft_media_player(handle)->player;
    vlc_player_Lock(p);
    bool found = vlc_player_GetProgram(p, id) != NULL;
    if (found) vlc_player_SelectProgram(p, id);
    vlc_player_Unlock(p);
    return found;
}

JNIEXPORT jboolean JNICALL JNI(command)(JNIEnv *env, jclass cls, jlong handle, jint key)
{
    if (!handle) return false;
    static const unsigned links[] = {
        [KEY(INDEX)] = VLC_PLAYER_TELETEXT_KEY_INDEX,
        [KEY(RED)] = VLC_PLAYER_TELETEXT_KEY_RED,
        [KEY(GREEN)] = VLC_PLAYER_TELETEXT_KEY_GREEN,
        [KEY(YELLOW)] = VLC_PLAYER_TELETEXT_KEY_YELLOW,
        [KEY(BLUE)] = VLC_PLAYER_TELETEXT_KEY_BLUE,
    };
    vlc_player_t *p = craft_media_player(handle)->player;
    vlc_player_Lock(p);
    bool ok = vlc_player_HasTeletextMenu(p);
    if (ok) {
        if (key == KEY(OFF) || key == KEY(ON))
            vlc_player_SetTeletextEnabled(p, key == KEY(ON));
        else if (!vlc_player_IsTeletextEnabled(p)) ok = false;
        else if (key == KEY(TOGGLE))
            vlc_player_SetTeletextTransparency(p, !vlc_player_IsTeletextTransparent(p));
        else if (key >= KEY(INDEX) && key <= KEY(BLUE))
            vlc_player_SelectTeletextPage(p, links[key]);
        else if (key >= 100 && key <= 899)
            vlc_player_SelectTeletextPage(p, key);
        else ok = false;
    }
    vlc_player_Unlock(p);
    return ok;
}
