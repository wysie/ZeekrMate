package com.openzeekr.app.remote

import com.openzeekr.app.util.catchingFailure
import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.google.android.gms.location.CurrentLocationRequest
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.tasks.CancellationTokenSource
import com.google.android.gms.location.Priority
import com.openzeekr.app.config.ConfigStore
import com.openzeekr.app.config.GeoZone
import com.openzeekr.app.net.model.SecurityControl
import com.openzeekr.app.util.CarNotificationCategory
import com.openzeekr.app.util.CarNotifier
import com.openzeekr.core.R
import com.openzeekr.app.util.Logx
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * Auto-arm Sentry (serviceId RSM = 6) when the car locks, with user-defined geofenced EXCLUSION zones.
 *
 * Flow (see [armIfLockedOutsideZones]):
 *  1. Do nothing unless the user opted in ([com.openzeekr.app.config.SecretsConfig.autoSentryOnLock]).
 *  2. Get the phone's current location via the FusedLocationProviderClient (play-services-location,
 *     already a dependency for MotionMonitor's ActivityRecognition).
 *  3. If that location falls inside ANY [com.openzeekr.app.config.SecretsConfig.sentryExclusionZones]
 *     circle (e.g. "Home"), SKIP - the user doesn't want Sentry recording there.
 *  4. Otherwise fire [Command.SENTINEL_ON] through the normal remote-control path (lowercase "rsm"=6,
 *     System A gateway - the exact call the Security screen's Sentry toggle uses).
 *
 * FAIL-CLOSED DEFAULT: if the location is unavailable (permission not granted, no fix, Play Services
 * missing, or it times out) we CANNOT prove we're OUTSIDE an exclusion zone, so we do NOT arm Sentry. A
 * false Sentry trigger at a trusted spot (home) is worse than a missed auto-arm, and the user can always
 * arm manually from the Security screen. (Chosen by the owner over the opposite fail-open behaviour.)
 */
class SentryAutoArmer(
    private val appCtx: Context,
    private val store: ConfigStore,
    private val control: RemoteControlRepository,
    private val onArmAccepted: (String) -> Unit = {},
) {

    /**
     * Called when the car has (just) locked. No-op unless auto-Sentry is enabled; otherwise arms Sentry
     * unless the phone is inside an exclusion zone. A confirmed walk-away activation also notifies the owner.
     */
    suspend fun armIfLockedOutsideZones(trigger: String, expectedVin: String? = null) {
        val cfg = store.current()
        if (!cfg.autoSentryOnLock) return
        if (expectedVin != null && cfg.vin != expectedVin) return
        if (cfg.vin.isBlank()) { Logx.d("sentry", "auto-arm ($trigger): no VIN - skip"); return }

        fun stillSelected() = store.current().let {
            it.accessToken.isNotBlank() && it.userId == cfg.userId && it.vin == cfg.vin && it.autoSentryOnLock &&
                it.sentryExclusionZones == cfg.sentryExclusionZones
        }
        val loc = currentLocation()
        if (loc == null) {
            // Fail-CLOSED: can't geofence -> can't prove we're outside an exclusion zone, so do NOT arm.
            // A false arm at home is worse than a missed one; the user can arm from the Security screen.
            Logx.d("sentry", "auto-arm ($trigger): location unavailable - NOT arming (fail-closed)")
            return
        }
        val zone = enclosingZone(loc, cfg.sentryExclusionZones)
        if (zone != null) {
            Logx.d("sentry", "auto-arm ($trigger): inside exclusion zone \"${zone.name}\" - NOT arming Sentry")
            return
        }
        Logx.d("sentry", "auto-arm ($trigger): outside all ${cfg.sentryExclusionZones.size} exclusion zone(s) - arming Sentry")
        if (stillSelected()) fire(trigger, cfg.vin, ::stillSelected)
    }

    /** The first exclusion zone whose circle contains [loc], or null if none. */
    private fun enclosingZone(loc: Location, zones: List<GeoZone>): GeoZone? =
        zones.firstOrNull { z ->
            val out = FloatArray(1)
            Location.distanceBetween(loc.latitude, loc.longitude, z.lat, z.lng, out)
            out[0] <= z.radiusMeters
        }

    /** Is the given WGS-84 point inside any of [zones]? Pure math on a supplied point - no location
     *  permission or GPS fix needed. Used for the car-position-based auto-lock exclusion (#42): the
     *  zone is about where the car is parked, so we test the car's reported position, not the phone's. */
    fun isPointInAnyZone(lat: Double, lng: Double, zones: List<GeoZone>): Boolean =
        zones.any { z ->
            val out = FloatArray(1)
            Location.distanceBetween(lat, lng, z.lat, z.lng, out)
            out[0] <= z.radiusMeters
        }

    private suspend fun fire(trigger: String, vin: String, stillSelected: () -> Boolean) {
        Logx.d("ctl", "event=COMMAND_REQUEST source=AUTO_SENTRY action=SENTINEL_ON transport=cloud")
        when (val r = control.send(Command.SENTINEL_ON, vehicle = com.openzeekr.app.net.VehicleRequest(vin))) {
            is CallResult.Ok -> {
                Logx.d("sentry", "auto-arm ($trigger): Sentry activation accepted")
                if (!stillSelected()) return
                onArmAccepted(vin)
                if (trigger == "walk-away" && stillSelected()) {
                    val confirmed = control.awaitControlState(vin, SecurityControl.SENTRY, true)
                    if (!stillSelected()) return
                    Logx.d("sentry", "walk-away Sentry confirmation: $confirmed")
                    if (!confirmed) return
                    CarNotifier.notifyAlert(appCtx, CarNotificationCategory.SECURITY,
                        appCtx.getString(R.string.walk_away_sentry_on), null,
                        CarNotifier.WALK_AWAY_SENTRY_ID)
                }
            }
            is CallResult.Err -> Logx.w("sentry", "auto-arm ($trigger): Sentry ON failed - ${r.message}")
        }
    }

    /**
     * Best-effort current location: a fresh fix via getCurrentLocation, falling back to the cached
     * lastLocation. Returns null (never throws) when permission is missing, no fix is available, or it
     * times out. Guarded against the SecurityException a revoked permission would still throw.
     */
    @SuppressLint("MissingPermission")
    suspend fun currentLocation(): Location? {
        if (!hasLocationPermission()) { Logx.d("sentry", "location: ACCESS_FINE/COARSE_LOCATION not granted"); return null }
        val client = runCatching { LocationServices.getFusedLocationProviderClient(appCtx) }.getOrNull() ?: return null
        return withTimeoutOrNull(LOCATION_TIMEOUT_MS) {
            val fresh = catchingFailure {
                val req = CurrentLocationRequest.Builder()
                    .setPriority(Priority.PRIORITY_BALANCED_POWER_ACCURACY)
                    .setMaxUpdateAgeMillis(LOCATION_MAX_AGE_MS)
                    .build()
                val token = CancellationTokenSource()
                try {
                    awaitLocation { client.getCurrentLocation(req, token.token) }
                } finally {
                    token.cancel()
                }
            }.getOrNull()
            fresh ?: catchingFailure { awaitLocation { client.lastLocation } }.getOrNull()
        }
    }

    data class NearbyZoneFix(val inside: Boolean, val at: Long, val clearlyAway: Boolean = false)

    /** Read the time of the fix as well as the verdict so polling cannot renew an old fix. */
    @SuppressLint("MissingPermission")
    suspend fun nearbyPhoneZoneFix(zones: List<GeoZone>, requestFresh: Boolean): NearbyZoneFix? {
        if (zones.isEmpty()) return null
        if (!hasLocationPermission()) return null
        val client = runCatching { LocationServices.getFusedLocationProviderClient(appCtx) }.getOrNull() ?: return null
        try {
            val cached = withTimeoutOrNull(FAST_LOCATION_TIMEOUT_MS) { awaitLocation { client.lastLocation } }
            cached?.let { classifyNearbyFix(it, zones) }?.let { return it }
            if (!requestFresh) return null
            // A single bounded request on near entry covers a cold cache. Routine samples stay passive.
            val token = CancellationTokenSource()
            val request = CurrentLocationRequest.Builder()
                .setPriority(Priority.PRIORITY_BALANCED_POWER_ACCURACY)
                .setMaxUpdateAgeMillis(0L)
                .setDurationMillis(NEAR_ENTRY_TIMEOUT_MS)
                .build()
            val fresh = try {
                withTimeoutOrNull(NEAR_ENTRY_TIMEOUT_MS) { awaitLocation { client.getCurrentLocation(request, token.token) } }
            } finally {
                token.cancel()
            }
            return fresh?.let { classifyNearbyFix(it, zones) }
        } catch (_: SecurityException) {
            return null
        }
    }

    /** Only receive fixes Android already has for other users of location. Never turn on GPS
     * for the parked key, replay a pre-encounter fix or keep the callback past the encounter. */
    @SuppressLint("MissingPermission")
    internal fun passiveZoneFixes(zones: List<GeoZone>): Flow<NearbyZoneFix> = callbackFlow {
        if (!hasLocationPermission() || zones.isEmpty()) {
            close()
            return@callbackFlow
        }
        val client = runCatching { LocationServices.getFusedLocationProviderClient(appCtx) }.getOrNull()
        if (client == null) {
            close()
            return@callbackFlow
        }
        val request = LocationRequest.Builder(Priority.PRIORITY_PASSIVE, NEARBY_LOCATION_MAX_AGE_MS)
            .setMinUpdateIntervalMillis(NEARBY_LOCATION_MAX_AGE_MS)
            .setMaxUpdateAgeMillis(0L)
            .build()
        val callback = object : LocationCallback() {
            private var lastFix = SystemClock.elapsedRealtimeNanos()
            override fun onLocationResult(result: LocationResult) {
                val fix = result.lastLocation ?: return
                if (fix.elapsedRealtimeNanos <= lastFix) return
                lastFix = fix.elapsedRealtimeNanos
                classifyNearbyFix(fix, zones)?.let { trySend(it) }
            }
        }
        try {
            client.requestLocationUpdates(request, callback, Looper.getMainLooper())
                .addOnFailureListener { close() }
                .addOnCanceledListener { close() }
        } catch (_: SecurityException) {
            close()
        }
        awaitClose { runCatching { client.removeLocationUpdates(callback) } }
    }

    private fun classifyNearbyFix(loc: Location, zones: List<GeoZone>): NearbyZoneFix? {
        val ageNanos = SystemClock.elapsedRealtimeNanos() - loc.elapsedRealtimeNanos
        if (loc.elapsedRealtimeNanos <= 0L || ageNanos !in 0L..NEARBY_LOCATION_MAX_AGE_MS * 1_000_000L ||
            !loc.hasAccuracy() || !loc.accuracy.isFinite()
        ) return null

        // Allow for both the location fix's accuracy and the gap between the phone and the car.
        val fixAt = System.currentTimeMillis() - ageNanos / 1_000_000L
        val uncertainty = loc.accuracy + NEAR_CAR_MARGIN_METERS
        var minClearance = Double.POSITIVE_INFINITY
        val distance = FloatArray(1)
        for (zone in zones) {
            Location.distanceBetween(loc.latitude, loc.longitude, zone.lat, zone.lng, distance)
            if (distance[0] + uncertainty <= zone.radiusMeters) return NearbyZoneFix(true, fixAt)
            minClearance = minOf(minClearance, distance[0] - uncertainty - zone.radiusMeters)
        }
        if (minClearance <= 0) return null
        return NearbyZoneFix(false, fixAt, clearlyAway = minClearance > CONFLICT_MARGIN_METERS)
    }

    /** Bridge a Play-services Task<Location> into a suspend result (null on failure/cancel). */
    private suspend fun awaitLocation(task: () -> com.google.android.gms.tasks.Task<Location>): Location? =
        suspendCancellableCoroutine { cont ->
            task()
                .addOnSuccessListener { if (cont.isActive) cont.resume(it) }
                .addOnFailureListener { if (cont.isActive) cont.resume(null) }
                .addOnCanceledListener { if (cont.isActive) cont.resume(null) }
        }

    private fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(appCtx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(appCtx, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private companion object {
        const val LOCATION_TIMEOUT_MS = 8_000L
        const val LOCATION_MAX_AGE_MS = 60_000L   // a fix up to a minute old is fine for a home/away test
        const val NEARBY_LOCATION_MAX_AGE_MS = 10_000L
        // Require additional clearance to overrule a recent, conflicting inside reading.
        const val CONFLICT_MARGIN_METERS = 50.0
        const val NEAR_CAR_MARGIN_METERS = 10f
        const val NEAR_ENTRY_TIMEOUT_MS = 3_000L
        const val FAST_LOCATION_TIMEOUT_MS = 1_500L   // cached-only lookup for the latency-sensitive proximity gate
    }
}
