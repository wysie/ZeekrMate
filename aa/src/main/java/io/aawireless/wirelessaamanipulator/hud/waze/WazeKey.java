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

    private static synchronized SharedPreferences open(Context context) throws Exception {
        if (vault != null) return vault;
        Context app = context.getApplicationContext();
        MasterKey master = new MasterKey.Builder(app).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build();
        SharedPreferences secure = EncryptedSharedPreferences.create(app, "projection_credentials", master,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM);
        SharedPreferences legacy = app.getSharedPreferences("AA_SETTINGS", Context.MODE_PRIVATE);
        if (legacy.contains(KEY)) {
            if (!secure.contains(KEY) && !secure.edit().putString(KEY, legacy.getString(KEY, "")).commit())
                throw new java.io.IOException("Could not migrate projection preferences");
            legacy.edit().remove(KEY).apply();
        }
        vault = secure;
        return secure;
    }

    public static String read(Context context) {
        try { return open(context).getString(KEY, ""); }
        catch (Exception unavailable) { return ""; }
    }

    public static boolean save(Context context, String value) {
        try { open(context).edit().putString(KEY, value.trim()).apply(); return true; }
        catch (Exception unavailable) { return false; }
    }
}
