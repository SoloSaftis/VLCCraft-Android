// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Logins and API keys, encrypted with a key that never leaves the Android Keystore.
 * Entry names are hashed, so the preference file shows neither servers nor users.
 */
final class Secrets {
    private static final String ALIAS = "vlccraft.logins", FILE = "logins";
    private Secrets() {}

    private static SharedPreferences store(Context c) { return c.getSharedPreferences(FILE, Context.MODE_PRIVATE); }

    private static synchronized SecretKey key() throws GeneralSecurityException, java.io.IOException {
        KeyStore keys = KeyStore.getInstance("AndroidKeyStore");
        keys.load(null);
        Key key = keys.getKey(ALIAS, null);
        if (key != null) return (SecretKey) key;
        KeyGenerator make = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        make.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setKeySize(256)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return make.generateKey();
    }

    private static String name(String id) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(id.getBytes(StandardCharsets.UTF_8));
            return Base64.encodeToString(hash, Base64.NO_WRAP | Base64.NO_PADDING);
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    /** Fields: id, user, secret. False when this device cannot encrypt. */
    static boolean save(Context c, String id, String user, String secret) {
        String row = seal(id, user, secret);
        try { return row != null && store(c).edit().putString(name(id), row).commit(); }
        catch (RuntimeException e) { return false; }
    }

    static String seal(String id, String user, String secret) {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key());
            byte[] body = cipher.doFinal((id + "\0" + user + "\0" + secret).getBytes(StandardCharsets.UTF_8));
            return Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP) + ":"
                + Base64.encodeToString(body, Base64.NO_WRAP);
        } catch (GeneralSecurityException | java.io.IOException | RuntimeException e) {
            return null;
        }
    }

    static String unseal(String id, String row) {
        String[] fields = open(row);
        return fields != null && fields[0].equals(id) ? fields[2] : null;
    }

    private static String[] open(String row) {
        try {
            String[] parts = row.split(":", 2);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP)));
            String[] out = new String(cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)), StandardCharsets.UTF_8).split("\0", 3);
            return out.length == 3 ? out : null;
        } catch (GeneralSecurityException | java.io.IOException | RuntimeException e) {
            return null; // Keys can be lost after a system restore. Ask again.
        }
    }

    /** User and secret, or null. */
    static String[] get(Context c, String id) {
        String row = store(c).getString(name(id), null);
        String[] v = row == null ? null : open(row);
        return v == null ? null : new String[]{v[1], v[2]};
    }

    /** Ids of readable entries. */
    static List<String> list(Context c) {
        List<String> out = new ArrayList<>();
        for (Object row : store(c).getAll().values()) {
            String[] v = row instanceof String ? open((String) row) : null;
            if (v != null) out.add(v[0]);
        }
        Collections.sort(out);
        return out;
    }

    static void remove(Context c, String id) { store(c).edit().remove(name(id)).apply(); }
}
