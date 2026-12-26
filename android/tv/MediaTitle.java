// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import java.util.regex.Pattern;

/** Worker-only title lookup for incoming local media. Never derive a title from a content URI. */
final class MediaTitle {
    private MediaTitle() {}

    private static final Pattern SPACES = Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Z}]+");
    private static final Pattern PRIVATE = Pattern.compile(
        "(?i)://|[/\\\\?#]|%2[fF]|%3[fF]|(?:token|password|signature|api[_-]?key|auth|sig)\\s*="
        + "|^[a-z0-9_-]{36,}(?:\\.[a-z0-9]{1,8})?$");

    /** Pass a generic UI label as fallback, never a path, document ID or URL. */
    static String resolve(Context c, Uri uri, String fallback) {
        String plain = clean(fallback);
        if (plain == null) plain = "Media";
        if (uri == null) return plain;
        if ("file".equals(uri.getScheme()) && (uri.getAuthority() == null || uri.getAuthority().isEmpty())) {
            String name = clean(uri.getLastPathSegment());
            return name == null ? plain : name;
        }
        if (!"content".equals(uri.getScheme())) return plain;
        if (MediaStore.AUTHORITY.equals(uri.getAuthority())) {
            String title = query(c, uri, MediaStore.MediaColumns.TITLE, OpenableColumns.DISPLAY_NAME);
            if (title != null) return title;
        }
        // Other document providers only have to support the OpenableColumns contract.
        String name = query(c, uri, OpenableColumns.DISPLAY_NAME);
        return name == null ? plain : name;
    }

    private static String query(Context c, Uri uri, String... columns) {
        try (Cursor cursor = c.getContentResolver().query(uri, columns, null, null, null)) {
            if (cursor == null || !cursor.moveToFirst()) return null;
            for (String column : columns) {
                int index = cursor.getColumnIndex(column);
                if (index < 0 || cursor.isNull(index)) continue;
                String name = clean(cursor.getString(index));
                if (name != null) return name;
            }
        } catch (RuntimeException unavailable) {
            // A provider can reject projections or lose the grant. Playback can still succeed.
        }
        return null;
    }

    private static String clean(String raw) {
        if (raw == null || raw.length() > 4096) return null;
        String value = SPACES.matcher(raw).replaceAll(" ").trim();
        if (value.isEmpty() || MediaStore.UNKNOWN_STRING.equals(value) || PRIVATE.matcher(value).find())
            return null;
        return value.codePointCount(0, value.length()) > 180
            ? value.substring(0, value.offsetByCodePoints(0, 179)) + "…" : value;
    }
}
