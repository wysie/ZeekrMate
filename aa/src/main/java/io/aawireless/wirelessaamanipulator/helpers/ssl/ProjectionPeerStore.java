package io.aawireless.wirelessaamanipulator.helpers.ssl;

import android.content.Context;
import android.content.SharedPreferences;
import java.security.cert.CertificateException;

/** A presented certificate is a candidate only. Settings approves the exact fingerprint shown to the owner. */
public final class ProjectionPeerStore {
    public enum Channel { PROJECTION, WIRELESS_SETUP }

    private static final String PREFS = "aa_projection_peers";
    private static final Object LOCK = new Object();
    public final SharedPreferences preferences;

    public ProjectionPeerStore(Context context) {
        preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static String key(String address, Channel channel) { return address + "/" + channel.name(); }

    void check(String address, Channel channel, String fingerprint) throws CertificateException {
        String key = key(address, channel);
        synchronized (LOCK) {
            String pin = preferences.getString("trusted/" + key, null);
            String seenKey = "seen/" + key;
            if (fingerprint.equals(pin)) {
                if (preferences.contains(seenKey)) preferences.edit().remove(seenKey).apply();
                return;
            }
            if (!fingerprint.equals(preferences.getString(seenKey, null))) {
                preferences.edit().putString(seenKey, fingerprint).apply();
            }
            throw new CertificateException(pin == null
                    ? "Review the head unit certificate in Android Auto settings."
                    : "Head unit certificate changed. Check Android Auto settings.");
        }
    }

    public boolean approve(String key, String displayedFingerprint) {
        synchronized (LOCK) {
            if (displayedFingerprint == null || preferences.contains("trusted/" + key) ||
                    !displayedFingerprint.equals(preferences.getString("seen/" + key, null))) return false;
            preferences.edit().putString("trusted/" + key, displayedFingerprint).remove("seen/" + key).apply();
            return true;
        }
    }

    public void forget(String key, String displayedFingerprint) {
        synchronized (LOCK) {
            if (displayedFingerprint != null && displayedFingerprint.equals(preferences.getString("trusted/" + key, null))) {
                preferences.edit().remove("trusted/" + key).remove("seen/" + key).apply();
            }
        }
    }
}
