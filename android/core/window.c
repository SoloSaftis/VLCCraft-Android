// SPDX-License-Identifier: GPL-2.0-or-later
#include "io_github_solosaftis_vlccraft_core_PictureWindow.h"
#include <android/data_space.h>
#include <android/hdr_metadata.h>
#include <android/native_window_jni.h>
#include <dlfcn.h>

JNIEXPORT jboolean JNICALL Java_io_github_solosaftis_vlccraft_core_PictureWindow_tagHdr10(
    JNIEnv *env, jclass cls, jobject surface, jint peak)
{
    // API 28. The package still starts on Android 8, so resolve it at run time.
    void *lib = dlopen("libandroid.so", RTLD_NOW | RTLD_NOLOAD);
    if (!lib) return JNI_FALSE;
    int32_t (*set)(ANativeWindow *, int32_t) = (int32_t (*)(ANativeWindow *, int32_t))
        dlsym(lib, "ANativeWindow_setBuffersDataSpace");
    ANativeWindow *window = set ? ANativeWindow_fromSurface(env, surface) : NULL;
    jboolean ok = window && set(window, ADATASPACE_BT2020_PQ) == 0;
    if (window) ANativeWindow_release(window);
    dlclose(lib);
    return ok;
}
