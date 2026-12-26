// SPDX-License-Identifier: GPL-2.0-or-later
// The desktop player's text commands (modules/control/cli/player.c) and key
// actions (modules/control/hotkeys.c) for one open player. The queue, menus and
// everything else that the TV activity owns is handled in Java before this.
#include "io_github_solosaftis_vlccraft_core_Player.h"
#include "bridge.h"
#include <vlc_common.h>
#define N_(text) text        // libvlc_internal.h names presets with it
#include "../../lib/media_player_internal.h"
#include <vlc_aout.h>
#include <vlc_charset.h>
#include <vlc_input_item.h>
#include <vlc_player.h>
#include <vlc_variables.h>
#include <vlc_viewpoint.h>
#include <vlc_vout.h>
#include <math.h>
#include <stdlib.h>
#include <string.h>

typedef struct craft_text text_t;
enum { OK = 0, INVALID = -22, MISSING = -2, UNKNOWN = -1000 };

#define SAY(...) craft_put(out, __VA_ARGS__)
#define LINE(format, ...) craft_put(out, format "\n", ##__VA_ARGS__)

static bool number(const char *text, double *value)
{
    char *end;
    *value = vlc_strtod_c(text, &end);
    return end != text && (!*end || (*end == '%' && !end[1])) && isfinite(*value);
}

static int switch_to(const char *arg, bool now)
{
    return !arg ? !now : !strcmp(arg, "on") ? 1 : !strcmp(arg, "off") ? 0 : -1;
}

// ---- Video output variables ----

static int cycle(vout_thread_t *vout, const char *name, int type, bool next, text_t *out)
{
    vlc_value_t now, *choices;
    char **labels;
    size_t count;
    if (var_Get(vout, name, &now) != VLC_SUCCESS) return MISSING;
    if (var_Change(vout, name, VLC_VAR_GETCHOICES, &count, &choices, &labels) < 0) {
        if (type == VLC_VAR_STRING) free(now.psz_string);
        return MISSING;
    }
    size_t pick = 0;
    for (size_t i = 0; i < count; ++i)
        if (type == VLC_VAR_FLOAT ? choices[i].f_float == now.f_float
                                  : now.psz_string && !strcmp(choices[i].psz_string, now.psz_string)) {
            pick = next ? (i + 1) % count : (i + count - 1) % count;
            break;
        }
    if (count) {
        if (type == VLC_VAR_FLOAT) var_SetFloat(vout, name, choices[pick].f_float);
        else var_SetString(vout, name, choices[pick].psz_string);
        SAY("%s", labels[pick] ? labels[pick] : "");
    }
    for (size_t i = 0; i < count; ++i) {
        if (type == VLC_VAR_STRING) free(choices[i].psz_string);
        free(labels[i]);
    }
    free(choices);
    free(labels);
    if (type == VLC_VAR_STRING) free(now.psz_string);
    return count ? OK : MISSING;
}

static int list_choices(vlc_object_t *object, const char *variable, const char *name, int type, text_t *out)
{
    vlc_value_t now, *choices;
    char **labels;
    size_t count;
    if (var_Get(object, variable, &now) != VLC_SUCCESS) return MISSING;
    if (var_Change(object, variable, VLC_VAR_GETCHOICES, &count, &choices, &labels) >= 0) {
        LINE("+----[ %s ]", name);
        for (size_t i = 0; i < count; ++i) {
            if (type == VLC_VAR_FLOAT)
                LINE("| %f - %s%s", choices[i].f_float, labels[i], choices[i].f_float == now.f_float ? "*" : "");
            else if (type == VLC_VAR_INTEGER)
                LINE("| %" PRId64 " - %s%s", choices[i].i_int, labels[i], choices[i].i_int == now.i_int ? "*" : "");
            else {
                LINE("| %s - %s%s", choices[i].psz_string, labels[i],
                     now.psz_string && !strcmp(choices[i].psz_string, now.psz_string) ? "*" : "");
                free(choices[i].psz_string);
            }
            free(labels[i]);
        }
        LINE("+----[ end of %s ]", name);
        free(choices);
        free(labels);
    }
    if (type == VLC_VAR_STRING) free(now.psz_string);
    return OK;
}

static const char *const edges[] = {"top", "left", "bottom", "right"};

static int video_action(vlc_player_t *player, const char *action, bool secondary, text_t *out)
{
    vout_thread_t *vout = vlc_player_vout_Hold(player);
    if (!vout) return MISSING;
    int result = OK;
    char name[32];
    if (!strcmp(action, "aspect-ratio")) {
        SAY("Aspect ratio   ");
        result = cycle(vout, "aspect-ratio", VLC_VAR_STRING, true, out);
    } else if (!strcmp(action, "crop")) {
        SAY("Crop   ");
        result = cycle(vout, "crop", VLC_VAR_STRING, true, out);
    } else if (!strcmp(action, "zoom") || !strcmp(action, "unzoom")) {
        SAY("Zoom   ");
        result = cycle(vout, "zoom", VLC_VAR_FLOAT, *action == 'z', out);
    } else if (!strncmp(action, "crop-", 5) || !strncmp(action, "uncrop-", 7)) {
        const char *edge = strchr(action, '-') + 1;
        result = UNKNOWN;
        for (size_t i = 0; i < ARRAY_SIZE(edges); ++i) {
            if (strcmp(edge, edges[i])) continue;
            snprintf(name, sizeof name, "crop-%s", edge);
            int64_t value = var_GetInteger(vout, name) + (*action == 'c' ? 1 : -1);
            if (value < 0) value = 0;
            var_SetInteger(vout, name, value);
            SAY("Crop %s   %" PRId64 " px", edge, value);
            result = OK;
        }
    } else if (!strcmp(action, "toggle-autoscale")) {
        if (var_GetFloat(vout, "zoom") != 1.f) {
            var_SetFloat(vout, "zoom", 1.f);
            SAY("Original size");
        } else SAY("Scale to screen   %s", var_ToggleBool(vout, "autoscale") ? "on" : "off");
    } else if (!strcmp(action, "incr-scalefactor") || !strcmp(action, "decr-scalefactor")) {
        float zoom = var_GetFloat(vout, "zoom"), delta = *action == 'i' ? .1f : -.1f;
        if ((zoom >= .3f || delta > 0) && (zoom <= 9.9f || delta < 0)) var_SetFloat(vout, "zoom", zoom += delta);
        SAY("Zoom   %.1f×", zoom);
    } else if (!strncmp(action, "zoom-", 5)) {
        static const struct { const char *name; float zoom; } sizes[] = {
            {"quarter", .25f}, {"half", .5f}, {"original", 1.f}, {"double", 2.f}};
        result = UNKNOWN;
        for (size_t i = 0; i < ARRAY_SIZE(sizes); ++i)
            if (!strcmp(action + 5, sizes[i].name)) {
                var_SetFloat(vout, "zoom", sizes[i].zoom);
                SAY("Zoom   %g×", sizes[i].zoom);
                result = OK;
            }
    } else if (!strcmp(action, "deinterlace")) {
        int64_t on = !var_GetInteger(vout, "deinterlace");
        var_SetInteger(vout, "deinterlace", on);
        SAY("Deinterlace   %s", on ? "on" : "off");
    } else if (!strcmp(action, "deinterlace-mode")) {
        SAY("Deinterlace mode   ");
        result = cycle(vout, "deinterlace-mode", VLC_VAR_STRING, true, out);
    } else if (!strcmp(action, "subpos-up") || !strcmp(action, "subpos-down")) {
        const char *margin = secondary ? "secondary-sub-margin" : "sub-margin";
        if (action[7] == 'u') var_IncInteger(vout, margin); else var_DecInteger(vout, margin);
        SAY("Subtitle position   %" PRId64 " px", var_GetInteger(vout, margin));
    } else if (!strcmp(action, "projection-toggle")) {
        SAY("Projection   %s", var_ToggleBool(vout, "override-projection") ? "flat" : "from the video");
    } else result = UNKNOWN;
    vout_Release(vout);
    return result;
}

static int video_command(vlc_player_t *player, const char *command, const char *arg, text_t *out)
{
    const char *name = !strcmp(command, "vcrop") ? "crop" : !strcmp(command, "vratio") ? "aspect-ratio" : "zoom";
    bool zoom = *name == 'z';
    vout_thread_t *vout = vlc_player_vout_Hold(player);
    if (!vout) return MISSING;
    int result = OK;
    double value;
    unsigned w, h;
    char rest;
    if (!arg) result = list_choices(VLC_OBJECT(vout), name, name, zoom ? VLC_VAR_FLOAT : VLC_VAR_STRING, out);
    else if (zoom) {
        if (number(arg, &value) && value >= .1 && value <= 10) var_SetFloat(vout, name, value);
        else result = INVALID;
    } else if (sscanf(arg, "%4u:%4u%c", &w, &h, &rest) == 2 && h) var_SetString(vout, name, arg);
    else result = INVALID;
    vout_Release(vout);
    return result;
}

// ---- Audio output ----

static int audio_devices(vlc_player_t *player, const char *arg, bool next, text_t *out)
{
    audio_output_t *aout = vlc_player_aout_Hold(player);
    if (!aout) return MISSING;
    char **ids, **names, *now = aout_DeviceGet(aout);
    int count = aout_DevicesList(aout, &ids, &names), result = count < 0 ? MISSING : OK, pick = -1;
    if (count > 0) {
        for (int i = 0; i < count; ++i) {
            if (next && now && !strcmp(ids[i], now)) pick = (i + 1) % count;
            if (arg && !strcmp(ids[i], arg)) pick = i;
        }
        if (next && pick < 0) pick = 0;
        if (pick >= 0) {
            result = aout_DeviceSet(aout, ids[pick]) ? INVALID : OK;
            SAY("Audio device   %s", names[pick]);
        } else if (arg) result = MISSING;
        else {
            LINE("+----[ adev ]");
            for (int i = 0; i < count; ++i)
                LINE("| %s - %s%s", ids[i], names[i], now && !strcmp(ids[i], now) ? " *" : "");
            LINE("+----[ end of adev ]");
        }
        for (int i = 0; i < count; ++i) { free(ids[i]); free(names[i]); }
    }
    if (count >= 0) { free(ids); free(names); }
    free(now);
    aout_Release(aout);
    return result;
}

static int stereo_mode(vlc_player_t *player, const char *arg, text_t *out)
{
    audio_output_t *aout = vlc_player_aout_Hold(player);
    if (!aout) return MISSING;
    int result = OK;
    double value;
    if (!arg) result = list_choices(VLC_OBJECT(aout), "stereo-mode", "achan", VLC_VAR_INTEGER, out);
    else if (number(arg, &value)) var_SetInteger(aout, "stereo-mode", (int)value);
    else result = INVALID;
    aout_Release(aout);
    return result;
}

static int volume(vlc_player_t *player, const char *command, const char *arg, text_t *out)
{
    double value;
    if (!strcmp(command, "volume")) {
        if (!arg) {
            float now = vlc_player_aout_GetVolume(player);
            // Android's output reports nothing until the volume was changed once.
            LINE("status change: ( audio volume: %f )", now < 0 ? 1.f : now);
            return OK;
        }
        if (!number(arg, &value) || value < 0 || value > 512) return INVALID;
        // Whole numbers above one use the desktop command's scale of 256.
        if (value > 1 && !strchr(arg, '.')) value /= 256;
        return value <= 2 && !vlc_player_aout_SetVolume(player, value) ? OK : INVALID;
    }
    if (!arg) value = 1;
    else if (!number(arg, &value) || value < 1 || value > 100) return INVALID;
    float now = -1;
    int failed = vlc_player_aout_IncrementVolume(player, !strcmp(command, "volup") ? (int)value : -(int)value, &now);
    if (failed) return MISSING;
    SAY("Volume   %ld %%", lroundf(now * 100));
    return OK;
}

// ---- Player ----

static float fine_rate(float rate, int direction)
{
    float value = floorf(fabsf(rate) / .1f + direction + .05f) * .1f;
    if (value < INPUT_RATE_MIN) value = INPUT_RATE_MIN;
    if (value > INPUT_RATE_MAX) value = INPUT_RATE_MAX;
    return rate < 0 ? -value : value;
}

static int tracks(vlc_player_t *player, const char *command, const char *arg, text_t *out)
{
    enum es_format_category_e type = *command == 'a' ? AUDIO_ES : *command == 'v' ? VIDEO_ES : SPU_ES;
    size_t count = vlc_player_GetTrackCount(player, type);
    if (!arg) {
        LINE("+----[ %s ]", command);
        for (size_t i = 0; i < count; ++i) {
            const struct vlc_player_track *track = vlc_player_GetTrackAt(player, type, i);
            LINE("| %zu - %s%s", i, track->name, track->selected ? " *" : "");
        }
        LINE("+----[ end of %s ]", command);
        return OK;
    }
    double value;
    if (!number(arg, &value)) return INVALID;
    if (value == -1) { vlc_player_UnselectTrackCategory(player, type); return OK; }
    if (value < 0 || value >= count) return MISSING;
    vlc_player_SelectTrack(player, vlc_player_GetTrackAt(player, type, (size_t)value), VLC_PLAYER_SELECT_EXCLUSIVE);
    return OK;
}

static int statistics(vlc_player_t *player, text_t *out, bool counters)
{
    input_item_t *item = vlc_player_GetCurrentMedia(player);
    if (!item) return MISSING;
    vlc_mutex_lock(&item->lock);
    const struct input_stats_t *s = item->p_stats;
    if (s && counters)
        SAY("%" PRIu64 " %" PRIu64 " %" PRIu64 " %" PRIu64 " %" PRIu64 " %" PRIu64 " %" PRIu64 " %" PRIu64,
            s->i_decoded_video, s->i_displayed_pictures, s->i_late_pictures, s->i_lost_pictures,
            s->i_played_abuffers, s->i_lost_abuffers, s->i_demux_corrupted, s->i_demux_discontinuity);
    else if (s) {
        LINE("+----[ begin of statistical info ]");
        LINE("+-[Incoming]");
        LINE("| input bytes read : %8.0f KiB", s->i_read_bytes / 1024.);
        LINE("| input bitrate    :   %6.0f kb/s", s->f_input_bitrate * 8000.);
        LINE("| demux bytes read : %8.0f KiB", s->i_demux_read_bytes / 1024.);
        LINE("| demux bitrate    :   %6.0f kb/s", s->f_demux_bitrate * 8000.);
        LINE("| demux corrupted  :    %5" PRIu64, s->i_demux_corrupted);
        LINE("| discontinuities  :    %5" PRIu64 "\n|", s->i_demux_discontinuity);
        LINE("+-[Video Decoding]");
        LINE("| video decoded    :    %5" PRIu64, s->i_decoded_video);
        LINE("| frames displayed :    %5" PRIu64, s->i_displayed_pictures);
        LINE("| frames late      :    %5" PRIu64, s->i_late_pictures);
        LINE("| frames lost      :    %5" PRIu64 "\n|", s->i_lost_pictures);
        LINE("+-[Audio Decoding]");
        LINE("| audio decoded    :    %5" PRIu64, s->i_decoded_audio);
        LINE("| buffers played   :    %5" PRIu64, s->i_played_abuffers);
        LINE("| buffers lost     :    %5" PRIu64 "\n|", s->i_lost_abuffers);
        LINE("+----[ end of statistical info ]");
    }
    vlc_mutex_unlock(&item->lock);
    return s ? OK : MISSING;
}

static int information(vlc_player_t *player, text_t *out)
{
    input_item_t *item = vlc_player_GetCurrentMedia(player);
    if (!item) return MISSING;
    vlc_mutex_lock(&item->lock);
    info_category_t *category;
    vlc_list_foreach(category, &item->categories, node) {
        info_t *info;
        if (info_category_IsHidden(category)) continue;
        LINE("+----[ %s ]", category->psz_name);
        info_foreach(info, &category->infos)
            LINE("| %s: %s", info->psz_name, info->psz_value ? info->psz_value : "");
    }
    LINE("+----[ end of stream info ]");
    vlc_mutex_unlock(&item->lock);
    return OK;
}

static int titles(vlc_player_t *player, const char *command, const char *arg, text_t *out)
{
    vlc_player_title_list *list = vlc_player_GetTitleList(player);
    const struct vlc_player_title *title = vlc_player_GetSelectedTitle(player);
    size_t count = !strncmp(command, "title", 5) ? (list ? vlc_player_title_list_GetCount(list) : 0)
                                                 : (title ? title->chapter_count : 0);
    double value;
    if (!count) return MISSING;
    if (!strcmp(command, "titles"))
        for (size_t i = 0; i < count; ++i) {
            const struct vlc_player_title *t = vlc_player_title_list_GetAt(list, i);
            LINE("%zu %s (%zu chapters)", i, t->name ? t->name : "", t->chapter_count);
        }
    else if (!strcmp(command, "chapters"))
        for (size_t i = 0; i < count; ++i)
            LINE("%zu %s (%" PRId64 " ms)", i, title->chapters[i].name ? title->chapters[i].name : "",
                 MS_FROM_VLC_TICK(title->chapters[i].time));
    else if (!arg) {
        ssize_t now = *command == 't' ? vlc_player_GetSelectedTitleIdx(player) : vlc_player_GetSelectedChapterIdx(player);
        if (now < 0) return MISSING;
        SAY("Currently playing %s %zd/%zu.", command, now, count);
    } else if (!number(arg, &value) || value < 0) return INVALID;
    else if (value >= count) return MISSING;
    else if (*command == 't') vlc_player_SelectTitleIdx(player, (size_t)value);
    else vlc_player_SelectChapterIdx(player, (size_t)value);
    return OK;
}

static int subtitle_size(vlc_player_t *player, const char *change, text_t *out)
{
    int direction = !strcmp(change, "up") ? 1 : !strcmp(change, "down") ? -1 : 0;
    if (vlc_player_GetSubtitleTextSizeMode(player) == VLC_PLAYER_SUBTITLE_SIZE_PIXELS) {
        int pixels = direction ? vlc_player_GetSubtitleTextPixelSize(player) + direction : 30;
        vlc_player_SetSubtitleTextPixelSize(player, VLC_CLIP(pixels, 1, 500));
        SAY("Subtitle size   %d px", VLC_CLIP(pixels, 1, 500));
        return OK;
    }
    int scale = 100;
    if (direction) {
        scale = vlc_player_GetSubtitleTextScale(player);
        int step = abs(scale - 100) / 25 <= 1 ? 10 : 25;
        scale += direction * step;
        scale = VLC_CLIP(scale - scale % step, 25, 500);
    }
    vlc_player_SetSubtitleTextScale(player, scale);
    SAY("Subtitle size   %d %%", scale);
    return OK;
}

// One player is open at a time. Every open resets this through the media check.
static struct { input_item_t *media; vlc_tick_t audio, subtitle; bool secondary; size_t track; } marks;

static int subtitle_sync(vlc_player_t *player, const char *step, text_t *out)
{
    if (!strcmp(step, "markaudio")) { marks.audio = vlc_tick_now(); SAY("Subtitle sync   sound marked"); }
    else if (!strcmp(step, "marksub")) { marks.subtitle = vlc_tick_now(); SAY("Subtitle sync   subtitle marked"); }
    else if (!strcmp(step, "reset")) {
        marks.audio = marks.subtitle = VLC_TICK_INVALID;
        vlc_player_SetSubtitleDelay(player, 0, VLC_PLAYER_WHENCE_ABSOLUTE);
        SAY("Subtitle sync   reset");
    } else if (!strcmp(step, "apply")) {
        if (marks.audio == VLC_TICK_INVALID || marks.subtitle == VLC_TICK_INVALID) {
            SAY("Mark the sound and the subtitle first");
            return OK;
        }
        vlc_player_SetSubtitleDelay(player, marks.audio - marks.subtitle, VLC_PLAYER_WHENCE_RELATIVE);
        marks.audio = marks.subtitle = VLC_TICK_INVALID;
        SAY("Subtitle delay   %" PRId64 " ms", MS_FROM_VLC_TICK(vlc_player_GetSubtitleDelay(player)));
    } else return UNKNOWN;
    return OK;
}

static int subtitle_delay(vlc_player_t *player, vlc_tick_t delta, text_t *out)
{
    if (!marks.secondary) {
        vlc_player_SetSubtitleDelay(player, delta, VLC_PLAYER_WHENCE_RELATIVE);
        SAY("Subtitle delay   %" PRId64 " ms", MS_FROM_VLC_TICK(vlc_player_GetSubtitleDelay(player)));
        return OK;
    }
    for (size_t i = 0; i < vlc_player_GetTrackCount(player, SPU_ES); ++i) {
        const struct vlc_player_track *track = vlc_player_GetTrackAt(player, SPU_ES, i);
        enum vlc_vout_order order;
        vout_thread_t *vout = vlc_player_GetEsIdVout(player, track->es_id, &order);
        if (vout && order == VLC_VOUT_ORDER_SECONDARY) {
            vlc_player_SetEsIdDelay(player, track->es_id, delta, VLC_PLAYER_WHENCE_RELATIVE);
            SAY("Second subtitle delay changed");
            return OK;
        }
    }
    return MISSING;
}

static int say_track(vlc_player_t *player, enum es_format_category_e type, const char *label, text_t *out)
{
    // Selection is asynchronous. Only name what is already confirmed.
    (void) player; (void) type;
    SAY("%s", label);
    return OK;
}

static int player_action(vlc_player_t *player, const char *a, text_t *out)
{
    static const struct { const char *name; enum vlc_player_nav nav; } moves[] = {
        {"nav-activate", VLC_PLAYER_NAV_ACTIVATE}, {"nav-up", VLC_PLAYER_NAV_UP}, {"nav-down", VLC_PLAYER_NAV_DOWN},
        {"nav-left", VLC_PLAYER_NAV_LEFT}, {"nav-right", VLC_PLAYER_NAV_RIGHT}, {"disc-menu", VLC_PLAYER_NAV_MENU}};
    for (size_t i = 0; i < ARRAY_SIZE(moves); ++i)
        if (!strcmp(a, moves[i].name)) { vlc_player_Navigate(player, moves[i].nav); return OK; }

    if (!strcmp(a, "frame-next")) vlc_player_NextVideoFrame(player);
    else if (!strcmp(a, "frame-previous")) vlc_player_PreviousVideoFrame(player);
    else if (!strcmp(a, "program-sid-next")) vlc_player_SelectNextProgram(player);
    else if (!strcmp(a, "program-sid-prev")) vlc_player_SelectPrevProgram(player);
    else if (!strcmp(a, "title-next")) vlc_player_SelectNextTitle(player);
    else if (!strcmp(a, "title-prev")) vlc_player_SelectPrevTitle(player);
    else if (!strcmp(a, "chapter-next")) vlc_player_SelectNextChapter(player);
    else if (!strcmp(a, "chapter-prev")) vlc_player_SelectPrevChapter(player);
    else if (!strcmp(a, "audio-track")) {
        vlc_player_SelectNextTrack(player, AUDIO_ES, VLC_VOUT_ORDER_PRIMARY);
        return say_track(player, AUDIO_ES, "Next audio track", out);
    } else if (!strcmp(a, "subtitle-track") || !strcmp(a, "subtitle-revtrack")) {
        bool next = a[9] == 't';
        vlc_player_CycleTrack(player, SPU_ES, marks.secondary ? VLC_VOUT_ORDER_SECONDARY : VLC_VOUT_ORDER_PRIMARY, next);
        return say_track(player, SPU_ES, next ? "Next subtitle track" : "Previous subtitle track", out);
    } else if (!strcmp(a, "subtitle-toggle")) {
        // Unlike the engine's own switch, this also returns to the track that was shown.
        const struct vlc_player_track *shown = vlc_player_GetSelectedTrack(player, SPU_ES);
        size_t count = vlc_player_GetTrackCount(player, SPU_ES);
        if (!count) return MISSING;
        if (shown) {
            for (size_t i = 0; i < count; ++i)
                if (vlc_player_GetTrackAt(player, SPU_ES, i) == shown) marks.track = i;
            vlc_player_UnselectTrackCategory(player, SPU_ES);
            SAY("Subtitles off");
        } else {
            if (!vlc_player_IsSubtitleEnabled(player)) vlc_player_ToggleSubtitle(player);
            vlc_player_SelectTrack(player, vlc_player_GetTrackAt(player, SPU_ES, marks.track < count ? marks.track : 0), VLC_PLAYER_SELECT_EXCLUSIVE);
            SAY("Subtitles on");
        }
    } else if (!strcmp(a, "subtitle-control-secondary")) {
        marks.secondary = !marks.secondary;
        SAY("Subtitle keys control the %s subtitle", marks.secondary ? "second" : "main");
    } else if (!strncmp(a, "audiodelay-", 11)) {
        vlc_player_SetAudioDelay(player, VLC_TICK_FROM_MS(a[11] == 'u' ? 50 : -50), VLC_PLAYER_WHENCE_RELATIVE);
        SAY("Audio delay   %" PRId64 " ms", MS_FROM_VLC_TICK(vlc_player_GetAudioDelay(player)));
    } else if (!strncmp(a, "subdelay-", 9)) return subtitle_delay(player, VLC_TICK_FROM_MS(a[9] == 'u' ? 50 : -50), out);
    else if (!strncmp(a, "subsync-", 8)) return subtitle_sync(player, a + 8, out);
    else if (!strncmp(a, "subtitle-text-scale-", 20)) return subtitle_size(player, a + 20, out);
    else if (!strcmp(a, "faster")) vlc_player_IncrementRate(player);
    else if (!strcmp(a, "slower")) vlc_player_DecrementRate(player);
    else if (!strcmp(a, "rate-normal")) vlc_player_ChangeRate(player, 1.f);
    else if (!strcmp(a, "rate-faster-fine")) vlc_player_ChangeRate(player, fine_rate(vlc_player_GetRate(player), 1));
    else if (!strcmp(a, "rate-slower-fine")) vlc_player_ChangeRate(player, fine_rate(vlc_player_GetRate(player), -1));
    else if (!strncmp(a, "viewpoint-", 10)) {
        vlc_viewpoint_t view = { .fov = 0.f };
        if (!strcmp(a, "viewpoint-fov-in")) view.fov = -1.f;
        else if (!strcmp(a, "viewpoint-fov-out")) view.fov = 1.f;
        else vlc_viewpoint_from_euler(&view, 0.f, 0.f, strcmp(a, "viewpoint-roll-clock") ? 1.f : -1.f);
        vlc_player_UpdateViewpoint(player, &view, VLC_PLAYER_WHENCE_RELATIVE);
    } else return UNKNOWN;
    return OK;
}

static int seek(vlc_player_t *player, const char *arg)
{
    double value;
    if (!arg || !number(arg, &value)) return INVALID;
    if (!vlc_player_CanSeek(player)) return MISSING;
    bool percent = arg[strlen(arg) - 1] == '%', relative = *arg == '-' || *arg == '+';
    if (percent) {
        if (relative) value += vlc_player_GetPosition(player) * 100;
        vlc_player_SetPosition(player, VLC_CLIP(value, 0., 100.) / 100);
    } else {
        if (relative) value += secf_from_vlc_tick(vlc_player_GetTime(player));
        vlc_player_SetTime(player, vlc_tick_from_sec(value < 0 ? 0 : value));
    }
    return OK;
}

static int run(vlc_player_t *player, const char *command, const char *arg, text_t *out)
{
    if (!strncmp(command, "key-", 4)) {
        const char *action = command + 4;
        if (!strcmp(action, "vol-up") || !strcmp(action, "vol-down"))
            return volume(player, action[4] == 'u' ? "volup" : "voldown", NULL, out);
        if (!strcmp(action, "vol-mute")) {
            vlc_player_aout_ToggleMute(player);
            SAY("Mute on or off");
            return OK;
        }
        if (!strcmp(action, "audiodevice-cycle")) return audio_devices(player, NULL, true, out);
        vlc_player_Lock(player);
        if (marks.media != vlc_player_GetCurrentMedia(player)) {
            memset(&marks, 0, sizeof marks);
            marks.media = vlc_player_GetCurrentMedia(player);
        }
        int result = player_action(player, action, out);
        vlc_player_Unlock(player);
        return result == UNKNOWN ? video_action(player, action, marks.secondary, out) : result;
    }
    // These take the locks they need by themselves.
    if (!strcmp(command, "adev")) return audio_devices(player, arg, false, out);
    if (!strcmp(command, "achan")) return stereo_mode(player, arg, out);
    if (!strcmp(command, "vcrop") || !strcmp(command, "vratio") || !strcmp(command, "vzoom"))
        return video_command(player, command, arg, out);

    int result = OK;
    double value;
    vlc_player_Lock(player);
    if (!strcmp(command, "volume") || !strcmp(command, "volup") || !strcmp(command, "voldown"))
        result = volume(player, command, arg, out);
    else if (!strcmp(command, "atrack") || !strcmp(command, "strack") || !strcmp(command, "vtrack"))
        result = tracks(player, command, arg, out);
    else if (!strcmp(command, "stats")) result = statistics(player, out, false);
    else if (!strcmp(command, "counters")) result = statistics(player, out, true);
    else if (!strcmp(command, "info")) result = information(player, out);
    else if (!strcmp(command, "titles") || !strcmp(command, "title") ||
             !strcmp(command, "chapters") || !strcmp(command, "chapter"))
        result = titles(player, command, arg, out);
    else if (!strcmp(command, "title_n")) vlc_player_SelectNextTitle(player);
    else if (!strcmp(command, "title_p")) vlc_player_SelectPrevTitle(player);
    else if (!strcmp(command, "chapter_n")) vlc_player_SelectNextChapter(player);
    else if (!strcmp(command, "chapter_p")) vlc_player_SelectPrevChapter(player);
    else if (!strcmp(command, "frame")) vlc_player_NextVideoFrame(player);
    else if (!strcmp(command, "seek")) result = seek(player, arg);
    else if (!strcmp(command, "rate")) {
        if (!arg) SAY("%f", vlc_player_GetRate(player));
        else if (number(arg, &value) && value >= .25 && value <= 4) vlc_player_ChangeRate(player, value);
        else result = INVALID;
    } else if (!strcmp(command, "record")) {
        bool now = vlc_player_IsRecording(player);
        int wanted = switch_to(arg, now);
        // The TV passes its folder after the switch: record <on|off> <folder>
        const char *folder = arg ? arg + strlen(arg) + 1 : NULL;
        if (wanted < 0) result = INVALID;
        else {
            if (wanted != now) vlc_player_SetRecordingEnabled(player, wanted, folder && *folder ? folder : NULL);
            SAY("%s", wanted ? "Recording" : "Recording stopped");
        }
    } else if (!strcmp(command, "recording")) SAY("%d", vlc_player_IsRecording(player));
    else if (!strcmp(command, "geometry")) {
        const struct vlc_player_track *track = vlc_player_GetSelectedTrack(player, VIDEO_ES);
        if (track) SAY("%ux%u", track->fmt.video.i_visible_width, track->fmt.video.i_visible_height);
        else result = MISSING;
    } else result = UNKNOWN;
    vlc_player_Unlock(player);
    return result;
}

JNIEXPORT jbyteArray JNICALL
Java_io_github_solosaftis_vlccraft_core_Player_control(JNIEnv *env, jclass cls, jlong handle, jbyteArray line)
{
    // command \0 argument \0 extra \0 \0, all UTF-8
    jsize size = (*env)->GetArrayLength(env, line);
    if (size < 4 || size > 4096) return NULL;
    char *words = malloc(size);
    if (!words) return NULL;
    (*env)->GetByteArrayRegion(env, line, 0, size, (jbyte *)words);
    words[size - 1] = words[size - 2] = 0;
    size_t length = strlen(words);
    const char *arg = length + 1 < (size_t)size - 1 && words[length + 1] ? words + length + 1 : NULL;
    text_t text = {0}, out = {0};
    int result = run(craft_media_player(handle)->player, words, arg, &text);
    craft_put(&out, "%d\n%s", result, text.data && !text.failed ? text.data : "");
    free(text.data);
    free(words);
    return craft_bytes(env, &out);
}
