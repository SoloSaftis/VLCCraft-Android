// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.util.*;

/** Network locations. Credentials are split off before an address is used, shown or stored. */
final class Address {
    /** Folders that can be listed, resumed and kept in history. */
    private static final Set<String> SHARES = new HashSet<>(Arrays.asList(
        "smb","nfs","ftp","ftps","ftpes","sftp","webdav","webdavs"));
    private static final Set<String> STREAMS = new HashSet<>(Arrays.asList(
        "http","https","rtsp","rtmp","rtmps","mms","mmsh","udp","rtp","rist","satip","tcp"));

    final String uri, user, password;
    private Address(String uri, String user, String password) {
        this.uri = uri;
        this.user = user;
        this.password = password;
    }

    static String scheme(String value) {
        int colon = value == null ? -1 : value.indexOf("://");
        return colon <= 0 ? "" : value.substring(0, colon).toLowerCase(Locale.ROOT);
    }

    static boolean share(String uri) { return SHARES.contains(scheme(uri)); }

    /** Safe to keep in history: a share path without credentials, query or fragment. */
    static boolean keep(String uri) {
        return share(uri) && valid(uri) && uri.indexOf('?') < 0 && uri.indexOf('#') < 0;
    }

    static boolean valid(String value) {
        Address a = parse(value);
        return a != null && a.user == null && a.uri.equals(value);
    }

    private static String decode(String s) {
        try { return URLDecoder.decode(s.replace("+", "%2B"), "UTF-8"); }
        catch (IllegalArgumentException | java.io.UnsupportedEncodingException e) { return s; }
    }

    /** Null when VLC could read the address differently from what is shown. */
    static Address parse(String typed) {
        if (typed == null) return null;
        String value = typed.trim();
        if (value.startsWith("\\\\")) value = "smb:" + value.replace('\\', '/');
        String scheme = scheme(value);
        if (!SHARES.contains(scheme) && !STREAMS.contains(scheme)) return null;
        value = scheme + value.substring(scheme.length());
        // Listening addresses such as udp://@:1234 and udp://@239.0.0.1:1234 have no server part.
        if (scheme.equals("udp") || scheme.equals("rtp") || scheme.equals("rist"))
            if (value.matches("[a-z]+://([A-Za-z0-9.-]*|\\[[0-9A-Fa-f:]+])?@?([A-Za-z0-9.-]*|\\[[0-9A-Fa-f:]+])(:[0-9]{1,5})(/?[?]?[A-Za-z0-9=&._-]*)")
                    && port(value.replaceFirst("^.*:([0-9]{1,5})(?:[^0-9:].*)?$", "$1")))
                return new Address(value, null, null);
        int start = scheme.length() + 3, end = value.length();
        for (char c : new char[]{'/', '?', '#'}) {
            int at = value.indexOf(c, start);
            if (at >= 0) end = Math.min(end, at);
        }
        String authority = value.substring(start, end), path = value.substring(end), user = null, password = null;
        int at = authority.lastIndexOf('@');
        if (at >= 0) {
            String info = authority.substring(0, at);
            authority = authority.substring(at + 1);
            int colon = info.indexOf(':');
            user = decode(colon < 0 ? info : info.substring(0, colon));
            password = colon < 0 ? "" : decode(info.substring(colon + 1));
        }
        if (SHARES.contains(scheme)) path = path.replace(" ", "%20");
        String clean = scheme + "://" + authority + path;
        try {
            // Require an unambiguous server component before handing it to VLC.
            // Windows computer names can contain an underscore, which Java's parser refuses.
            URI address = new URI(scheme + "://" + authority.replace('_', '-') + path).parseServerAuthority();
            int number = address.getPort();
            if (address.getHost() == null || authority.endsWith(":") || address.getRawUserInfo() != null
                    || (number != -1 && (number < 1 || number > 65535))) return null;
        } catch (URISyntaxException e) {
            return null;
        }
        return new Address(clean, user, password);
    }

    private static boolean port(String s) {
        return s.matches("[0-9]{1,5}") && Integer.parseInt(s) > 0 && Integer.parseInt(s) <= 65535;
    }

    /** Server part, the scope of one saved login. */
    static String server(String uri) {
        int start = uri.indexOf("://");
        if (start < 0) return "";
        int end = uri.length();
        for (char c : new char[]{'/', '?', '#'}) {
            int at = uri.indexOf(c, start + 3);
            if (at >= 0) end = Math.min(end, at);
        }
        String authority = uri.substring(start + 3, end);
        return scheme(uri) + "://" + authority.substring(authority.lastIndexOf('@') + 1).toLowerCase(Locale.ROOT);
    }

    /** Last path part for display, never the query. */
    static String name(String uri) {
        String path = uri.replaceFirst("[?#].*$", "");
        while (path.endsWith("/")) path = path.substring(0, path.length() - 1);
        int slash = path.lastIndexOf('/');
        String name = slash < 0 || path.indexOf("://") + 2 >= slash ? path.replaceFirst("^[a-z]+://", "") : path.substring(slash + 1);
        return decode(name);
    }

    static String parent(String uri) {
        String path = uri.endsWith("/") ? uri.substring(0, uri.length() - 1) : uri;
        int slash = path.lastIndexOf('/');
        return slash <= path.indexOf("://") + 2 ? null : path.substring(0, slash);
    }
}
