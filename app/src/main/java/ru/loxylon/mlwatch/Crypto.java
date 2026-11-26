package ru.loxylon.mlwatch;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

final class Crypto {
    private static final String ALIAS = "mlwatch.storage.v1";
    static SecretKey deviceKey() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (store.containsAlias(ALIAS)) return (SecretKey) store.getKey(ALIAS, null);
        KeyGenerator gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        gen.init(new KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return gen.generateKey();
    }
    static byte[] seal(byte[] plain, SecretKey key) throws Exception {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, key);
        byte[] body = c.doFinal(plain);
        byte[] result = new byte[12 + body.length];
        System.arraycopy(c.getIV(), 0, result, 0, 12);
        System.arraycopy(body, 0, result, 12, body.length);
        return result;
    }
    static byte[] open(byte[] data, SecretKey key) throws Exception {
        if (data.length < 28) throw new IllegalArgumentException("Повреждённый файл");
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, data, 0, 12));
        return c.doFinal(data, 12, data.length - 12);
    }
    private static SecretKey passwordKey(char[] password, byte[] salt) throws Exception {
        PBEKeySpec spec = new PBEKeySpec(password, salt, 210000, 256);
        try {
            return new SecretKeySpec(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                    .generateSecret(spec).getEncoded(), "AES");
        } finally { spec.clearPassword(); }
    }
    static byte[] exportData(byte[] plain, char[] password) throws Exception {
        byte[] salt = new byte[16];
        new SecureRandom().nextBytes(salt);
        byte[] sealed = seal(plain, passwordKey(password, salt));
        byte[] result = new byte[20 + sealed.length];
        result[0] = 'M'; result[1] = 'L'; result[2] = 'W'; result[3] = 1;
        System.arraycopy(salt, 0, result, 4, 16);
        System.arraycopy(sealed, 0, result, 20, sealed.length);
        return result;
    }
    static byte[] importData(byte[] data, char[] password) throws Exception {
        if (data.length < 48 || data[0] != 'M' || data[1] != 'L' || data[2] != 'W' || data[3] != 1)
            throw new IllegalArgumentException("Неизвестная версия резервной копии");
        return open(Arrays.copyOfRange(data, 20, data.length),
                passwordKey(password, Arrays.copyOfRange(data, 4, 20)));
    }
}
