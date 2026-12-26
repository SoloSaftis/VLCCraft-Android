// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import java.util.*;

/** Strict bounded parser, usable in host tests. Objects become maps, whole numbers become Long. */
final class Json {
    private final String text;
    private int at;

    private Json(String text) { this.text = text; }

    /** Null for malformed input. */
    static Object parse(String text) {
        Json json = new Json(text);
        try {
            Object value = json.value(0);
            json.space();
            return json.at == text.length() ? value : null;
        } catch (IllegalArgumentException | IndexOutOfBoundsException malformed) {
            return null;
        }
    }

    static Object get(Object value, String... path) {
        for (String key : path) value = value instanceof Map ? ((Map<?, ?>) value).get(key) : null;
        return value;
    }

    static List<?> list(Object value) { return value instanceof List ? (List<?>) value : null; }
    static String string(Object value) { return value instanceof String ? (String) value : null; }
    /** -1 unless the value is a whole number of zero or more. */
    static long whole(Object value) { return value instanceof Long ? Math.max(-1, (Long) value) : -1; }

    private void space() {
        while (at < text.length() && " \t\r\n".indexOf(text.charAt(at)) >= 0) at++;
    }

    private boolean take(char c) {
        space();
        if (text.charAt(at) != c) return false;
        at++;
        return true;
    }

    private void need(char c) { if (!take(c)) throw new IllegalArgumentException(); }

    private Object word(String word, Object value) {
        if (!text.startsWith(word, at)) throw new IllegalArgumentException();
        at += word.length();
        return value;
    }

    private Object value(int depth) {
        if (depth > 64) throw new IllegalArgumentException();
        space();
        switch (text.charAt(at)) {
            case '{': {
                at++;
                Map<String, Object> map = new HashMap<>();
                if (take('}')) return map;
                do {
                    space();
                    String key = quoted();
                    need(':');
                    map.put(key, value(depth + 1));
                } while (take(','));
                need('}');
                return map;
            }
            case '[': {
                at++;
                List<Object> list = new ArrayList<>();
                if (take(']')) return list;
                do list.add(value(depth + 1)); while (take(','));
                need(']');
                return list;
            }
            case '"': return quoted();
            case 't': return word("true", true);
            case 'f': return word("false", false);
            case 'n': return word("null", null);
            default: {
                int start = at;
                while (at < text.length() && "+-.0123456789eE".indexOf(text.charAt(at)) >= 0) at++;
                String number = text.substring(start, at);
                if (number.matches("-?[0-9]{1,18}")) return Long.valueOf(number);
                return Double.valueOf(number);
            }
        }
    }

    private String quoted() {
        if (text.charAt(at++) != '"') throw new IllegalArgumentException();
        StringBuilder out = new StringBuilder();
        while (true) {
            char c = text.charAt(at++);
            if (c == '"') return out.toString();
            if (c < 32) throw new IllegalArgumentException();
            if (c != '\\') { out.append(c); continue; }
            c = text.charAt(at++);
            switch (c) {
                case 'b': out.append('\b'); break;
                case 'f': out.append('\f'); break;
                case 'n': out.append('\n'); break;
                case 'r': out.append('\r'); break;
                case 't': out.append('\t'); break;
                case 'u': out.append((char) Integer.parseInt(text.substring(at, at += 4), 16)); break;
                case '"': case '\\': case '/': out.append(c); break;
                default: throw new IllegalArgumentException();
            }
        }
    }
}
