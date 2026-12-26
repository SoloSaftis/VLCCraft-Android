// SPDX-License-Identifier: GPL-2.0-or-later
// Shared by the native bridge sources.
#ifndef CRAFT_BRIDGE_H
#define CRAFT_BRIDGE_H
#include <jni.h>
#include <vlc/vlc.h>
#include <stdbool.h>
#include <stddef.h>

struct craft_text { char *data; size_t used, size; bool failed; };

void craft_put(struct craft_text *text, const char *format, ...) __attribute__((format(printf, 2, 3)));
/** Adds one field with control characters replaced, and its separator. */
void craft_field(struct craft_text *text, const char *value);
/** Hands the text to Java and frees it. */
jbyteArray craft_bytes(JNIEnv *env, struct craft_text *text);

/** Collects the messages of an instance for the log viewer. */
void craft_log_attach(libvlc_instance_t *vlc);

/** The player behind an open Player handle. Call with the Java object locked. */
libvlc_media_player_t *craft_media_player(jlong handle);
#endif
