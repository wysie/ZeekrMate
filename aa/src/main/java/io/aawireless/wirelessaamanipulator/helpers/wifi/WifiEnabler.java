package io.aawireless.wirelessaamanipulator.helpers.wifi;

import android.app.ActivityManager;
import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.IntentFilter;
import android.content.Intent;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.provider.Settings;
import android.util.Log;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Ensures Wi-Fi is ON when the BT handshake starts. The AA BT handshake exists to hand
 * off to the car's Wi-Fi hotspot, so if the user's Wi-Fi is off the {@link WifiConnector}
 * request can never succeed.
 *
 * On Android 10 and later offer the Wi-Fi panel only while the app is visible
 * and unlocked. Otherwise wait for a Wi-Fi state change without waking the phone.
 */
public final class WifiEnabler {

    private static final String TAG = "WifiEnabler";

    private WifiEnabler() {}

    /**
     * Turn Wi-Fi on if it's off. Safe to call repeatedly - no-ops when already on.
     *
     * @return true if Wi-Fi is already on or we enabled it silently; false if we could
     *         only prompt the user (or couldn't act at all).
     */
    public static boolean ensureEnabled(Context ctx) {
        Context app = ctx.getApplicationContext();
        WifiManager wm = (WifiManager) app.getSystemService(Context.WIFI_SERVICE);
        if (wm == null) {
            Log.w(TAG, "No WifiManager");
            return false;
        }
        if (wm.isWifiEnabled()) return true;

        Log.d(TAG, "Wi-Fi is OFF at BT handshake -> enabling");

        // Before Android 10, normal apps may still toggle Wi-Fi directly.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            try {
                if (wm.setWifiEnabled(true)) {
                    Log.d(TAG, "setWifiEnabled(true) OK");
                    return true;
                }
                Log.w(TAG, "setWifiEnabled(true) returned false");
            } catch (Exception e) {
                Log.w(TAG, "setWifiEnabled threw", e);
            }
        }

        if (isScreenLocked(app) || !isAppForeground(app)) return false;

        try {
            Intent i = new Intent(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                    ? Settings.Panel.ACTION_WIFI : Settings.ACTION_WIFI_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            app.startActivity(i);
            Log.d(TAG, "Opened Wi-Fi panel for the user to enable Wi-Fi");
        } catch (Exception e) {
            Log.w(TAG, "Could not open Wi-Fi panel", e);
        }
        return false;
    }

    /** Called only on the handshake thread. A setting change wakes us without polling. */
    public static boolean awaitEnabled(Context ctx) throws InterruptedException {
        if (ensureEnabled(ctx)) return true;
        WifiManager wm = (WifiManager) ctx.getSystemService(Context.WIFI_SERVICE);
        if (wm == null) return false;
        CountDownLatch enabled = new CountDownLatch(1);
        BroadcastReceiver listener = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                if (wm.isWifiEnabled()) enabled.countDown();
            }
        };
        IntentFilter filter = new IntentFilter(WifiManager.WIFI_STATE_CHANGED_ACTION);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ctx.registerReceiver(listener, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            ctx.registerReceiver(listener, filter);
        }
        try {
            if (!wm.isWifiEnabled()) enabled.await(30, TimeUnit.SECONDS);
            return wm.isWifiEnabled();
        } finally {
            ctx.unregisterReceiver(listener);
        }
    }

    /** True if the keyguard is up (screen locked). */
    private static boolean isScreenLocked(Context ctx) {
        KeyguardManager km = (KeyguardManager) ctx.getSystemService(Context.KEYGUARD_SERVICE);
        return km != null && km.isKeyguardLocked();
    }

    /** True if this app has a visible (foreground) activity - not merely a FGS. */
    private static boolean isAppForeground(Context ctx) {
        ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
        if (am == null) return false;
        List<ActivityManager.RunningAppProcessInfo> procs = am.getRunningAppProcesses();
        if (procs == null) return false;
        String pkg = ctx.getPackageName();
        for (ActivityManager.RunningAppProcessInfo p : procs) {
            if (p.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
                    && p.processName != null && p.processName.equals(pkg)) {
                return true;
            }
        }
        return false;
    }
}
