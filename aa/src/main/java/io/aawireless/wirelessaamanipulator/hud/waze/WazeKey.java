package io.aawireless.wirelessaamanipulator.hud.waze;

import android.content.Context;
import android.content.SharedPreferences;
import androidx.security.crypto.EncryptedSharedPreferences;
import androidx.security.crypto.MasterKey;

/** Migrate only after the encrypted copy is durable. Never write the key to ordinary preferences. */
public final class WazeKey {
    private static final String KEY = "waze_api_key";
    private static SharedPreferences vault;
    private WazeKey() {}

    private static final String OLD_FILE = "projection_credentials";
    private static final String ALIAS = "projection_credentials_master";

    private static SharedPreferences encrypted(Context app, String name, String alias) throws Exception {
        MasterKey master = new MasterKey.Builder(app, alias).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build();
        return EncryptedSharedPreferences.create(app, name, master,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM);
    }

    // Never destroy the shared AndroidX key or rotate for transient/locked-device failures.
    static boolean recoverable(boolean unlocked, Throwable error) {
        if (!unlocked) return false;
        boolean damaged = false;
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            String msg = String.valueOf(cause.getMessage()).toLowerCase(java.util.Locale.ROOT);
            if (cause instanceof android.security.keystore.UserNotAuthenticatedException ||
                    msg.contains("locked") || msg.contains("temporar") || msg.contains("unavailable") ||
                    msg.contains("not authenticated")) return false;
            damaged |= cause instanceof javax.crypto.AEADBadTagException ||
                    cause instanceof android.security.keystore.KeyPermanentlyInvalidatedException ||
                    cause.getClass().getName().endsWith(".InvalidProtocolBufferException") ||
                    (cause instanceof java.security.GeneralSecurityException &&
                     (msg.contains("permanently invalidated") || msg.contains("invalid key blob") ||
                      msg.contains("invalid_key_blob") || msg.equals("cannot decrypt") ||
                      msg.equals("decryption failed") || msg.startsWith("invalid keyset") ||
                      msg.startsWith("cannot decrypt keyset"))) ||
                    (cause instanceof IllegalArgumentException && msg.startsWith("invalid hex string") &&
                     java.util.Arrays.stream(cause.getStackTrace()).anyMatch(frame ->
                         frame.getClassName().startsWith("com.google.crypto.tink.")));
        }
        return damaged;
    }

    private static boolean damaged(Context app, Exception failure) {
        android.os.UserManager users = app.getSystemService(android.os.UserManager.class);
        return recoverable(users != null && users.isUserUnlocked(), failure);
    }

    private static SharedPreferences open(Context app) throws Exception {
        if (vault != null) return vault;
        SharedPreferences meta = app.getSharedPreferences("projection_storage", Context.MODE_PRIVATE);
        String suffix = meta.getString("generation", "");
        SharedPreferences secure;
        try {
            secure = encrypted(app, OLD_FILE + "_v2" + suffix, ALIAS + suffix);
            secure.getString(KEY, ""); // also detect corruption of the encrypted value
        } catch (Exception failure) {
            if (!damaged(app, failure)) throw failure;
            suffix = "_" + java.util.UUID.randomUUID();
            secure = encrypted(app, OLD_FILE + "_v2" + suffix, ALIAS + suffix);
            if (!meta.edit().putString("generation", suffix).commit())
                throw new java.io.IOException("Cannot save recovered projection settings");
        }
        if (!meta.getBoolean("migrated", false)) {
            SharedPreferences legacy = app.getSharedPreferences("AA_SETTINGS", Context.MODE_PRIVATE);
            String value = legacy.getString(KEY, null);
            SharedPreferences old = null;
            if (!app.getSharedPreferences(OLD_FILE, Context.MODE_PRIVATE).getAll().isEmpty()) {
                try {
                    old = encrypted(app, OLD_FILE, MasterKey.DEFAULT_MASTER_KEY_ALIAS);
                    value = old.getString(KEY, value);
                } catch (Exception failure) {
                    if (!damaged(app, failure)) throw failure;
                    old = null;
                }
            }
            if (value != null && !secure.contains(KEY) && !secure.edit().putString(KEY, value).commit())
                throw new java.io.IOException("Cannot migrate projection credentials");
            if (!legacy.edit().remove(KEY).commit() || (old != null && !old.edit().remove(KEY).commit()) ||
                    !meta.edit().putBoolean("migrated", true).commit())
                throw new java.io.IOException("Cannot finish credential migration");
        }
        vault = secure;
        return secure;
    }

    public static synchronized String read(Context context) {
        try {
            String value = open(context.getApplicationContext()).getString(KEY, "");
            return value == null ? "" : value;
        } catch (Exception unavailable) {
            vault = null;
            return "";
        }
    }

    public static synchronized boolean save(Context context, String value) {
        if (value == null) return false;
        try {
            return open(context.getApplicationContext()).edit().putString(KEY, value.trim()).commit();
        } catch (Exception unavailable) {
            vault = null;
            return false;
        }
    }
}
