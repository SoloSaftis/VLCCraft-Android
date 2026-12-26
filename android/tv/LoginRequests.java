// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import java.util.*;

/**
 * Decides when a saved login can answer VLC without a question. VLC does not say which request a prompt
 * belongs to, so every network request is listed here from its start until VLC has finished with it.
 */
final class LoginRequests {
    static final class Request {
        private final String server;
        private boolean asked;
        private Request(String server) { this.server = server; }
    }

    private final Set<Request> open = new LinkedHashSet<>();
    private final Set<String> refused = new HashSet<>();

    /** Local files are not listed. A network address that cannot be read blocks automatic answers. */
    synchronized Request start(String uri) {
        String scheme = Address.scheme(uri);
        boolean local = scheme.isEmpty() || scheme.equals("file") || scheme.equals("content") || scheme.equals("fd");
        Request r = new Request(Address.valid(uri) ? Address.server(uri) : "");
        if (!local) open.add(r);
        return r;
    }
    synchronized void end(Request r) { open.remove(r); }

    /** The login changed, so an earlier refusal says nothing about it. */
    synchronized void changed(String server) { refused.remove(server); }

    /** The server whose saved login may be sent for this prompt, or null to ask the user. */
    synchronized String answer(String title, String text) {
        String server = null;
        for (Request r : open) {
            if (server != null && !server.equals(r.server)) return null;
            server = r.server;
        }
        if (server == null || server.isEmpty() || !names(server, title, text)) return null;
        for (Request r : open) if (!r.asked) {
            r.asked = true;
            return refused.contains(server) ? null : server;
        }
        // Every request had its answer, and VLC asks again.
        refused.add(server);
        return null;
    }

    // Only the fixed Android access-module prompts contain the effective transport and port.
    // Older engines, web realms and other free-form prompts always need confirmation.
    private static boolean names(String server, String title, String text) {
        String scheme = Address.scheme(server);
        String expected;
        int port;
        switch (scheme) {
            case "smb": expected = "SMB authentication required"; port = 445; break;
            case "sftp": expected = "SFTP authentication"; port = 22; break;
            case "ftp": case "ftps": case "ftpes":
                expected = "FTP authentication";
                port = scheme.equals("ftps") ? 990 : 21;
                break;
            default: return false;
        }
        if (!expected.equals(title)) return false;
        String host = server.substring(scheme.length() + 3);
        int colon = host.lastIndexOf(':');
        if (colon > host.lastIndexOf(']')) {
            port = Integer.parseInt(host.substring(colon + 1));
            host = host.substring(0, colon);
        }
        if (host.startsWith("[")) host = host.substring(1, host.length() - 1);
        if (text == null || !text.chars().allMatch(c -> c < 128)) return false;
        return ("Login to " + scheme + "://" + host + " port " + port).equalsIgnoreCase(text);
    }

    static List<String> slaves(List<String> options) {
        List<String> addresses = new ArrayList<>();
        String prefix = ":input-slave=";
        for (String option : options) if (option.startsWith(prefix))
            for (String next : option.substring(prefix.length()).split("#")) if (!next.trim().isEmpty()) addresses.add(next.trim());
        return addresses;
    }
}
