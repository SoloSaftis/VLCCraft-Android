// SPDX-License-Identifier: GPL-2.0-or-later
#include "io_github_solosaftis_vlccraft_core_PlayerExtras.h"
#include "session.h"
#include <stdio.h>
#include <stdlib.h>

#define JNI_METHOD(name) Java_io_github_solosaftis_vlccraft_core_PlayerExtras_##name

static bool read_options(JNIEnv *env, jintArray array, jint *out, jsize count)
{
    if (!array || (*env)->GetArrayLength(env, array) != count) return false;
    (*env)->GetIntArrayRegion(env, array, 0, count, out);
    return !(*env)->ExceptionCheck(env);
}

JNIEXPORT jintArray JNICALL JNI_METHOD(shape)(JNIEnv *env, jclass cls, jlong handle)
{
    libvlc_media_track_t *t = libvlc_media_player_get_selected_track(craft_player(handle), libvlc_track_video);
    if (!t) return NULL;
    const libvlc_video_track_t *v = t->u.video;
    jint values[7] = { v->i_width, v->i_height, v->i_sar_num, v->i_sar_den,
                       v->i_frame_rate_num, v->i_frame_rate_den, v->i_orientation };
    libvlc_media_track_release(t);
    jintArray result = values[0] > 0 && values[1] > 0 ? (*env)->NewIntArray(env, 7) : NULL;
    if (result) (*env)->SetIntArrayRegion(env, result, 0, 7, values);
    return result;
}

JNIEXPORT jlongArray JNICALL JNI_METHOD(chapterTimes)(JNIEnv *env, jclass cls, jlong handle)
{
    libvlc_chapter_description_t **chapters = NULL;
    int count = libvlc_media_player_get_full_chapter_descriptions(craft_player(handle), -1, &chapters);
    jlongArray result = (*env)->NewLongArray(env, count > 0 ? count : 0);
    for (int i = 0; result && i < count; i++) {
        jlong ms = chapters[i]->i_time_offset / 1000;
        (*env)->SetLongArrayRegion(env, result, i, 1, &ms);
    }
    if (count > 0) libvlc_chapter_descriptions_release(chapters, count);
    return result;
}

JNIEXPORT void JNICALL JNI_METHOD(previousFrame)(JNIEnv *env, jclass cls, jlong handle)
{
    libvlc_media_player_previous_frame(craft_player(handle));
}

JNIEXPORT void JNICALL JNI_METHOD(marquee)(JNIEnv *env, jclass cls, jlong handle, jbyteArray text, jintArray options)
{
    libvlc_media_player_t *mp = craft_player(handle);
    jbyte *value = text ? (*env)->GetByteArrayElements(env, text, NULL) : NULL;
    jint o[7];
    if (!value || !read_options(env, options, o, 7)) {
        libvlc_video_set_marquee_int(mp, libvlc_marquee_Enable, 0);
    } else {
        static const unsigned names[] = { libvlc_marquee_Position, libvlc_marquee_X, libvlc_marquee_Y,
            libvlc_marquee_Size, libvlc_marquee_Color, libvlc_marquee_Opacity, libvlc_marquee_Timeout };
        // The values must exist before the source starts, and later changes reach it live.
        libvlc_video_set_marquee_string(mp, libvlc_marquee_Text, (const char *)value);
        for (int i = 0; i < 7; i++) libvlc_video_set_marquee_int(mp, names[i], o[i]);
        libvlc_video_set_marquee_int(mp, libvlc_marquee_Enable, 1);
    }
    if (value) (*env)->ReleaseByteArrayElements(env, text, value, JNI_ABORT);
}

JNIEXPORT void JNICALL JNI_METHOD(logo)(JNIEnv *env, jclass cls, jlong handle, jbyteArray file, jintArray options)
{
    libvlc_media_player_t *mp = craft_player(handle);
    jbyte *value = file ? (*env)->GetByteArrayElements(env, file, NULL) : NULL;
    jint o[6];
    if (!value || !read_options(env, options, o, 6)) {
        libvlc_video_set_logo_int(mp, libvlc_logo_enable, 0);
    } else {
        static const unsigned names[] = { libvlc_logo_position, libvlc_logo_x, libvlc_logo_y,
            libvlc_logo_opacity, libvlc_logo_delay, libvlc_logo_repeat };
        libvlc_video_set_logo_string(mp, libvlc_logo_file, (const char *)value);
        for (int i = 0; i < 6; i++) libvlc_video_set_logo_int(mp, names[i], o[i]);
        libvlc_video_set_logo_int(mp, libvlc_logo_enable, 1);
    }
    if (value) (*env)->ReleaseByteArrayElements(env, file, value, JNI_ABORT);
}

JNIEXPORT jboolean JNICALL JNI_METHOD(subtitlePair)(JNIEnv *env, jclass cls, jlong handle, jint first, jint second)
{
    libvlc_media_tracklist_t *menu = craft_subtitle_menu(handle);
    int count = menu ? (int)libvlc_media_tracklist_count(menu) : 0;
    if (first < 0 || second < 0 || first >= count || second >= count || first == second) return JNI_FALSE;
    const libvlc_media_track_t *pair[2] = { libvlc_media_tracklist_at(menu, first), libvlc_media_tracklist_at(menu, second) };
    libvlc_media_player_select_tracks(craft_player(handle), libvlc_track_text, pair, 2);
    return JNI_TRUE;
}

JNIEXPORT void JNICALL JNI_METHOD(textScale)(JNIEnv *env, jclass cls, jlong handle, jfloat scale)
{
    libvlc_video_set_spu_text_scale(craft_player(handle), scale);
}

JNIEXPORT jobjectArray JNICALL JNI_METHOD(videoTracks)(JNIEnv *env, jclass cls, jlong handle)
{
    libvlc_media_tracklist_t *list = libvlc_media_player_get_tracklist(craft_player(handle), libvlc_track_video, false);
    jsize count = list ? (jsize)libvlc_media_tracklist_count(list) : 0;
    jclass bytes = (*env)->FindClass(env, "[B");
    jobjectArray result = bytes ? (*env)->NewObjectArray(env, count, bytes, NULL) : NULL;
    for (jsize i = 0; result && i < count; i++) {
        const libvlc_media_track_t *t = libvlc_media_tracklist_at(list, i);
        char label[512];
        int n = snprintf(label, sizeof label, "%s%d   %u×%u   %s", t->selected ? "✓  " : "", i + 1,
                         t->u.video->i_width, t->u.video->i_height, t->psz_name ? t->psz_name : "");
        if (n >= (int)sizeof label) n = sizeof label - 1;
        jbyteArray row = (*env)->NewByteArray(env, n);
        if (!row) { result = NULL; break; }
        (*env)->SetByteArrayRegion(env, row, 0, n, (const jbyte *)label);
        (*env)->SetObjectArrayElement(env, result, i, row);
        (*env)->DeleteLocalRef(env, row);
    }
    if (list) libvlc_media_tracklist_delete(list);
    return result;
}

JNIEXPORT void JNICALL JNI_METHOD(chooseVideo)(JNIEnv *env, jclass cls, jlong handle, jint index)
{
    libvlc_media_player_t *mp = craft_player(handle);
    libvlc_media_tracklist_t *list = libvlc_media_player_get_tracklist(mp, libvlc_track_video, false);
    if (!list) return;
    if (index >= 0 && (size_t)index < libvlc_media_tracklist_count(list))
        libvlc_media_player_select_track(mp, libvlc_media_tracklist_at(list, index));
    libvlc_media_tracklist_delete(list);
}

JNIEXPORT void JNICALL JNI_METHOD(look)(JNIEnv *env, jclass cls, jlong handle, jfloat yaw, jfloat pitch, jfloat field)
{
    libvlc_video_viewpoint_t *v = libvlc_video_new_viewpoint();
    if (!v) return;
    v->f_yaw = yaw; v->f_pitch = pitch; v->f_field_of_view = field;
    libvlc_video_update_viewpoint(craft_player(handle), v, false);
    libvlc_free(v);
}
