// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Locale;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Messages of the remote control. The server greets with a random challenge. Each request carries
 * a growing number and a MAC over challenge, number and text, so the token never crosses the
 * network and a recorded request cannot be used again. Replies are signed the same way. The text
 * itself is not encrypted.
 */
final class RemoteProtocol {
    static final int LINE_LIMIT = 16 * 1024, REPLY_LIMIT = 65536;
    private static final String LETTERS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";

    static final class Denied extends Exception {
        Denied(String reason) { super(reason); }
    }

    final String challenge;
    private final byte[] key;
    private long last;

    RemoteProtocol(String token, SecureRandom random) {
        byte[] nonce = new byte[16];
        random.nextBytes(nonce);
        challenge = hex(nonce);
        key = plain(token).getBytes(StandardCharsets.US_ASCII);
    }

    /** 100 random bits in five groups that are easy to type. */
    static String newToken(SecureRandom random) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < 20; i++) {
            if (i > 0 && i % 4 == 0) text.append('-');
            text.append(LETTERS.charAt(random.nextInt(LETTERS.length())));
        }
        return text.toString();
    }

    static String plain(String token) { return token.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", ""); }
    static boolean usable(String token) { return plain(token).length() >= 20; }

    private static String hex(byte[] data) {
        StringBuilder text = new StringBuilder();
        for (byte b : data) text.append(String.format(Locale.ROOT, "%02x", b & 255));
        return text.toString();
    }

    private String sign(String text) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return hex(mac.doFinal(text.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) { throw new IllegalStateException(e); }
    }

    String greeting() { return "VLCCRAFT-REMOTE 1 " + challenge + "\n"; }

    /** "mac number base64". Returns the words of the command. */
    String[] request(String line) throws Denied {
        String[] f = line.split(" ", -1);
        if (f.length != 3 || !f[0].matches("[0-9a-f]{64}") || !f[1].matches("[1-9][0-9]{0,8}")) throw new Denied("format");
        String expected = sign("C|" + challenge + "|" + f[1] + "|" + f[2]);
        if (!MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII), f[0].getBytes(StandardCharsets.US_ASCII)))
            throw new Denied("token");
        long number = Long.parseLong(f[1]);
        if (number != last + 1) throw new Denied("order");
        last = number;
        String text;
        try { text = new String(Base64.getDecoder().decode(f[2]), StandardCharsets.UTF_8); }
        catch (IllegalArgumentException e) { throw new Denied("format"); }
        String[] words = text.split("\t", -1);
        for (String word : words) if (word.matches("(?s).*\\p{Cntrl}.*")) throw new Denied("format");
        return words;
    }

    /** "mac number status base64" for the request that was read last. */
    String reply(int status, String text) {
        byte[] raw = text.getBytes(StandardCharsets.UTF_8);
        if (raw.length > REPLY_LIMIT) raw = java.util.Arrays.copyOf(raw, REPLY_LIMIT);
        String body = last + " " + status + " " + Base64.getEncoder().encodeToString(raw);
        return sign("S|" + challenge + "|" + body.replace(' ', '|')) + " " + body + "\n";
    }
}
