// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Small HTTP requests for feeds, subtitles and episode titles. Never logs an address or a header. */
final class Web {
    static final class Reply {
        final int code;
        final byte[] body;
        final String url;
        Reply(int code, byte[] body, String url) { this.code = code; this.body = body; this.url = url; }
        String text() { return new String(body, StandardCharsets.UTF_8); }
    }
    private Web() {}

    static String encode(String s) {
        try { return URLEncoder.encode(s, "UTF-8").replace("+", "%20"); }
        catch (UnsupportedEncodingException e) { throw new IllegalStateException(e); }
    }

    /** headers are dropped when a redirect leaves the first server, so keys stay with their service. */
    static Reply request(String address, Map<String,String> headers, byte[] post, int limit) throws IOException {
        URL url = new URL(address);
        String host = url.getHost();
        for (int hop = 0; hop < 6; hop++) {
            if (!url.getProtocol().matches("https?") || url.getUserInfo() != null) throw new Hub.Problem("This address is not supported.");
            HttpURLConnection c = (HttpURLConnection) url.openConnection();
            try {
                c.setInstanceFollowRedirects(false);
                c.setConnectTimeout(12000);
                c.setReadTimeout(20000);
                c.setRequestProperty("User-Agent", "VLCCraft v1.1");
                if (headers != null && url.getHost().equalsIgnoreCase(host))
                    for (Map.Entry<String,String> h : headers.entrySet()) c.setRequestProperty(h.getKey(), h.getValue());
                if (post != null) {
                    c.setDoOutput(true);
                    c.setFixedLengthStreamingMode(post.length);
                    try (OutputStream out = c.getOutputStream()) { out.write(post); }
                }
                int code = c.getResponseCode();
                String next = c.getHeaderField("Location");
                if (code >= 300 && code < 400 && code != 304 && next != null) {
                    URL target = new URL(url, next);
                    // Do not let a secure request continue in the clear.
                    if (url.getProtocol().equals("https") && !target.getProtocol().equals("https")) throw new Hub.Problem("The server redirected to an insecure address.");
                    url = target;
                    post = null;
                    continue;
                }
                InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
                byte[] body = new byte[0];
                if (in != null) try (InputStream s = in) { body = Artwork.bytes(s, limit); }
                return new Reply(code, body, url.toString());
            } finally { c.disconnect(); }
        }
        throw new Hub.Problem("Too many redirects.");
    }

    static Reply get(String address, Map<String,String> headers, int limit) throws IOException {
        Reply r;
        try { r = request(address, headers, null, limit); }
        catch (Hub.Problem e) { throw e; }
        catch (IOException e) { throw new Hub.Problem("Could not connect to the server. Check the network connection."); }
        if (r.code == 401 || r.code == 403) throw new Hub.Problem("The server refused access. Check the login or API key.");
        if (r.code == 429) throw new Hub.Problem("Too many requests. Try again later.");
        if (r.code != 200) throw new Hub.Problem("The server answered with error " + r.code + ".");
        return r;
    }
}
