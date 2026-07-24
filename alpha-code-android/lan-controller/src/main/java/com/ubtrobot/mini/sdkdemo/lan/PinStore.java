package com.ubtrobot.mini.sdkdemo.lan;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.SecureRandom;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

public final class PinStore {
    private static final String PREFS = "lan_pin";
    private static final String KEY_ALIAS = "alpha_mini_lan_pin";
    private static final String CIPHER_TEXT = "cipher_text";
    private static final String IV = "iv";
    private static volatile PinStore instance;

    private final SharedPreferences preferences;
    private final SecureRandom random = new SecureRandom();

    private PinStore(Context context) {
        preferences = context.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static PinStore get(Context context) {
        if (instance == null) {
            synchronized (PinStore.class) {
                if (instance == null) {
                    instance = new PinStore(context);
                }
            }
        }
        return instance;
    }

    public synchronized String getOrCreate() {
        try {
            String encrypted = preferences.getString(CIPHER_TEXT, null);
            String iv = preferences.getString(IV, null);
            if (encrypted != null && iv != null) {
                return decrypt(encrypted, iv);
            }
        } catch (Exception ignored) {
            preferences.edit().clear().apply();
        }
        return rotate();
    }

    public synchronized String rotate() {
        String pin = String.format(java.util.Locale.US, "%06d", random.nextInt(1_000_000));
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey());
            byte[] encrypted = cipher.doFinal(pin.getBytes(StandardCharsets.UTF_8));
            preferences.edit()
                    .putString(CIPHER_TEXT, Base64.encodeToString(encrypted, Base64.NO_WRAP))
                    .putString(IV, Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP))
                    .commit();
            return pin;
        } catch (Exception error) {
            throw new IllegalStateException("Unable to protect pairing PIN", error);
        }
    }

    private String decrypt(String encrypted, String iv) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(
                Cipher.DECRYPT_MODE,
                getOrCreateKey(),
                new GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)));
        byte[] clear = cipher.doFinal(Base64.decode(encrypted, Base64.NO_WRAP));
        return new String(clear, StandardCharsets.UTF_8);
    }

    private SecretKey getOrCreateKey() throws Exception {
        KeyStore keyStore = KeyStore.getInstance("AndroidKeyStore");
        keyStore.load(null);
        if (keyStore.containsAlias(KEY_ALIAS)) {
            return (SecretKey) keyStore.getKey(KEY_ALIAS, null);
        }
        KeyGenerator generator = KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES,
                "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build());
        return generator.generateKey();
    }
}
