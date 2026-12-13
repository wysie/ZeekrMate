package com.openzeekr.app.remote

import com.openzeekr.app.config.GeoZone
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Zone evidence for the parked car. The phone is a proxy only while it is close to the car. */
internal class ParkedProximityZone(
    private val loadHome: (String, List<GeoZone>) -> SavedHome? = { _, _ -> null },
    private val saveHome: (String, List<GeoZone>, SavedHome?) -> Unit = { _, _, _ -> },
    private val onHomeCleared: (String) -> Unit = {},
) {
    data class SavedHome(val at: Long, val odometer: Int?)
    private data class Evidence(val inside: Boolean, val at: Long, val source: String, val since: Long)

    private var vehicleKey = ""
    private var zones = emptyList<GeoZone>()
    private val _inside = MutableStateFlow(false)
    val inside = _inside.asStateFlow()
    private var parking: Evidence? = null
        set(value) {
            field = value
            _inside.value = value?.inside == true
        }
    private var latestVehicleReportAt: Long? = null
    private var odometerKm: Int? = null
    private var odometerAt: Long? = null
    private var lastTravelAt: Long? = null
    private var vehicleMovingAt: Long? = null

    fun select(vehicleKey: String, zones: List<GeoZone>) {
        if (this.vehicleKey == vehicleKey && this.zones == zones) return
        if (this.vehicleKey == vehicleKey && this.zones.isNotEmpty()) saveHome(vehicleKey, this.zones, null)
        if (parking?.inside == true) onHomeCleared(if (this.vehicleKey == vehicleKey) "exclusion zones changed" else "selected vehicle or account changed")
        this.vehicleKey = vehicleKey
        this.zones = zones
        val saved = if (zones.isEmpty()) null else loadHome(vehicleKey, zones)
        parking = saved?.let { Evidence(true, it.at, "saved parking", it.at) }
        latestVehicleReportAt = saved?.at
        odometerKm = saved?.odometer
        odometerAt = saved?.takeIf { it.odometer != null }?.at
        lastTravelAt = null
        vehicleMovingAt = null
    }

    fun recordVehicle(at: Long, moving: Boolean, inside: Boolean?, odometer: Int? = null) {
        val km = odometer?.takeIf { it > 0 }
        if (!moving && inside == null && km == null) return
        if (latestVehicleReportAt?.let { at < it } == true) return
        latestVehicleReportAt = at
        val parked = parking
        // Both ends of the distance measurement must belong to this parking session.
        val travelled = parked != null && odometerAt?.let { it >= parked.since } == true &&
            km != null && odometerKm?.let { km > it } == true
        if (km != null) {
            odometerKm = km
            odometerAt = at
        }
        if (moving || travelled) {
            lastTravelAt = at
            if (parked != null && parked.at <= at) {
                if (parked.inside) {
                    onHomeCleared(if (moving) "vehicle reported movement" else "vehicle odometer increased")
                    saveHome(vehicleKey, zones, null)
                }
                parking = null
            }
        }
        if (moving) {
            vehicleMovingAt = at
        } else if (inside != null && vehicleMovingAt != at) {
            vehicleMovingAt = null
            recordParking(at, inside, "vehicle")
        }
    }

    fun recordNearbyPhone(at: Long, inside: Boolean?, clearlyAway: Boolean = false) {
        if (inside == null || lastTravelAt?.let { at <= it } == true ||
            vehicleMovingAt?.let { at - it <= EVIDENCE_MAX_AGE_MS } == true
        ) return
        // A nearby phone can cross the boundary while the car stays inside. A distant fix or
        // a fresh outside fix on a later encounter can establish a new parking location.
        val parked = parking
        val recentlyInside = parked?.inside == true && at - parked.at in 0L..EVIDENCE_MAX_AGE_MS
        if (inside || clearlyAway || !recentlyInside) recordParking(at, inside, "nearby phone")
    }

    private fun recordParking(at: Long, inside: Boolean, source: String) {
        val previous = parking
        if (previous != null && at < previous.at) return
        val since = previous?.takeIf { it.inside == inside }?.since ?: at
        if (inside && (previous?.inside != true || at != previous.at)) {
            saveHome(vehicleKey, zones, SavedHome(at, odometerKm?.takeIf { (odometerAt ?: Long.MIN_VALUE) >= since }))
        }
        if (!inside && previous?.inside == true) {
            onHomeCleared("$source reported parking outside the zone")
            saveHome(vehicleKey, zones, null)
        }
        parking = Evidence(inside, at, source, since)
    }

    fun state(now: Long, recentOnly: Boolean = false): Boolean? {
        if (zones.isEmpty()) return false
        val evidence = parking ?: return null
        val age = now - evidence.at
        if (age < 0) return null
        // A confirmed exclusion applies to the parked car through a silent or dropped BLE link.
        return evidence.inside.takeIf { age <= EVIDENCE_MAX_AGE_MS || (it && !recentOnly) }
    }

    fun describe(now: Long): String {
        val evidence = parking ?: return "unknown (no parked location)"
        val result = when (state(now)) {
            true -> "inside"
            false -> "outside"
            null -> "unknown"
        }
        return "$result (${evidence.source}, age=${(now - evidence.at) / 1000}s)"
    }

    private companion object {
        const val EVIDENCE_MAX_AGE_MS = 90_000L
    }
}

/** Presence, connection and the final approach check share one bounded vehicle-location read. */
internal class EncounterParkingRead(
    private val scope: CoroutineScope,
    private val now: () -> Long = { android.os.SystemClock.elapsedRealtime() },
    private val timeoutMs: Long = 3_000L,
) {
    class Read(val target: ParkingTarget, val startedAt: Long, var departure: Boolean) {
        // A late transport response must also be ignored after switching away and back.
        suspend fun accepts(selected: ParkingTarget?) = currentCoroutineContext().isActive && selected == target
    }
    private var current: Read? = null
    private var pending: Job? = null

    fun start(target: ParkingTarget, verifyDeparture: Boolean = false, read: suspend (Read) -> Unit): Job {
        val at = now()
        val previous = current
        val job = pending
        if (previous?.target == target && job != null) {
            // A departure needs evidence newer than a completed encounter read. If one is
            // still running, preserve the departure check when that shared response arrives.
            if (job.isActive) {
                if (verifyDeparture) previous.departure = true
                return job
            }
            if (!verifyDeparture && at - previous.startedAt < 90_000L) return job
        }
        job?.cancel()
        val check = Read(target, at, verifyDeparture)
        current = check
        return scope.launch {
            // A blocking transport may take time to cancel. End the approach wait at its deadline.
            val request = scope.launch { read(check) }
            try {
                withTimeoutOrNull(timeoutMs) { request.join() }
            } finally {
                request.cancel()
            }
        }.also { pending = it }
    }
}
