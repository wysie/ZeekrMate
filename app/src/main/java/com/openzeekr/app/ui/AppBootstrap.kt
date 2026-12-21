package com.openzeekr.app.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.openzeekr.app.Deps
import com.openzeekr.app.ble.ProximityService

/**
 * Side-effect-only composable that runs the app's startup housekeeping, mirroring
 * the stock app: on open it requests the location (incl. background) + Bluetooth +
 * notification permissions needed to range the car (RSSI/MAC) and hold the key
 * connection, prompts to lift battery optimization, and starts/stops the
 * foreground key service to follow the logged-in + provisioned state.
 */
@Composable
fun AppBootstrap(deps: Deps, serviceEnabled: Boolean) {
    val context = LocalContext.current
    var keyServiceAllowed by remember { mutableStateOf(canStartKeyService(context)) }
    val requested = remember { mutableSetOf<String>() }
    var backgroundChecked by remember { mutableStateOf(false) }

    // Background location must be requested on its own, after foreground location
    // is granted (Android 10+ hard requirement).
    val backgroundLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* best-effort; scanning still works foreground-only if denied */ }

    val foregroundLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        keyServiceAllowed = canStartKeyService(context)
        if (!backgroundChecked) {
            backgroundChecked = true
            maybeRequestBackgroundLocation(context, backgroundLauncher::launch)
        }
    }

    // A key can be provisioned while this screen remains mounted. Only ask for new
    // permissions on that transition, never repeat a denial from the first request.
    LaunchedEffect(serviceEnabled) {
        val initial = requested.isEmpty()
        val missing = foregroundPerms(serviceEnabled).filter {
            requested.add(it) && ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
        }
        keyServiceAllowed = canStartKeyService(context)
        if (missing.isNotEmpty()) foregroundLauncher.launch(missing.toTypedArray())
        else if (initial) {
            backgroundChecked = true
            maybeRequestBackgroundLocation(context, backgroundLauncher::launch)
        }
        if (initial) requestBatteryExemption(context)
    }

    // Also handle sign-in after launch. Routine token refresh and navigation do not re-register.
    LaunchedEffect(deps) {
        (context.applicationContext as com.openzeekr.app.App).push.observeAccount()
    }

    // Keep the foreground key service running exactly while logged-in + provisioned,
    // but only once the connectedDevice FGS is actually allowed to start.
    LaunchedEffect(serviceEnabled, keyServiceAllowed) {
        if (serviceEnabled && canStartKeyService(context)) ProximityService.start(context)
        else if (!serviceEnabled) ProximityService.stop(context)
    }
}

@ChecksSdkIntAtLeast(parameter = 0)
private fun sdkAtLeast(api: Int, sdk: Int) = sdk >= api

/** Runtime permissions we request up-front (background location is requested separately). */
internal fun foregroundPerms(serviceEnabled: Boolean, sdk: Int = Build.VERSION.SDK_INT): List<String> = buildList {
    add(Manifest.permission.ACCESS_FINE_LOCATION)
    add(Manifest.permission.ACCESS_COARSE_LOCATION)
    if (sdkAtLeast(Build.VERSION_CODES.S, sdk)) {
        add(Manifest.permission.BLUETOOTH_SCAN)
        add(Manifest.permission.BLUETOOTH_CONNECT)
        // Needed to BROADCAST the in-cabin positioning beacon (self-cal pos4 + passive entry). It's a
        // runtime permission on 12+ - manifest declaration alone is not enough; without it the OS throws
        // "Need BLUETOOTH_ADVERTISE permission" and the beacon never starts.
        add(Manifest.permission.BLUETOOTH_ADVERTISE)
    }
    if (sdkAtLeast(Build.VERSION_CODES.TIRAMISU, sdk)) {
        add(Manifest.permission.POST_NOTIFICATIONS)
    }
    // Activity Recognition (Q+ runtime perm) — the proximity motion fallback when the phone has no
    // hardware MOTION/STATIONARY_DETECT trigger sensors, so we still notice you start walking to the car.
    if (serviceEnabled && sdkAtLeast(Build.VERSION_CODES.Q, sdk)) {
        add(Manifest.permission.ACTIVITY_RECOGNITION)
    }
}

private fun maybeRequestBackgroundLocation(context: Context, launch: (String) -> Unit) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
    val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION)
    val bg = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION)
    if (fine == PackageManager.PERMISSION_GRANTED && bg != PackageManager.PERMISSION_GRANTED) {
        launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
    }
}

/** The connectedDevice FGS needs BLUETOOTH_CONNECT held on Android 12+ to start. */
private fun canStartKeyService(context: Context): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
        PackageManager.PERMISSION_GRANTED

private fun requestBatteryExemption(context: Context) {
    val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
    if (pm.isIgnoringBatteryOptimizations(context.packageName)) return
    @Suppress("BatteryLife")
    val intent = Intent(
        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
        Uri.parse("package:${context.packageName}"),
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}
