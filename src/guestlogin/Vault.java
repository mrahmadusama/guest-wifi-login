package guestlogin;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Encrypts the password with a key that stays inside the Android Keystore. */
final class Vault {
    private static final String ALIAS = "guest-wifi-login", CIPHER = "AES/GCM/NoPadding";

    private Vault() {}

    private static KeyStore store() throws Exception {
        // Apps get this provider at start-up. A bare process has to ask for it.
        Class.forName("android.security.keystore2.AndroidKeyStoreProvider").getMethod("install").invoke(null);
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        return ks;
    }

    static String lock(String password) throws Exception {
        store();
        KeyGenerator g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        g.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build());
        Cipher c = Cipher.getInstance(CIPHER);
        c.init(Cipher.ENCRYPT_MODE, g.generateKey());
        Base64.Encoder b = Base64.getEncoder();
        return b.encodeToString(c.getIV()) + ":" + b.encodeToString(c.doFinal(password.getBytes(StandardCharsets.UTF_8)));
    }

    static String open(String secret) throws Exception {
        SecretKey key = (SecretKey) store().getKey(ALIAS, null);
        String[] parts = secret.split(":", 2);
        if (key == null || parts.length != 2) throw new GeneralSecurityException("No saved password");
        Cipher c = Cipher.getInstance(CIPHER);
        c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, Base64.getDecoder().decode(parts[0])));
        return new String(c.doFinal(Base64.getDecoder().decode(parts[1])), StandardCharsets.UTF_8);
    }

    static void forget() throws Exception { store().deleteEntry(ALIAS); }
}
