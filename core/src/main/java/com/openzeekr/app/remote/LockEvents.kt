package com.openzeekr.app.remote

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * One app-wide stream of "a car was just locked / unlocked" (ported from openzeekr #96).
 *
 * Every lock/unlock path reports here with the target VIN and event timestamp:
 *  - app / widget / watch actions ([com.openzeekr.app.ui.runVehicleAction]),
 *  - lock-screen volume shortcut ([com.openzeekr.app.forceunlock.ForceUnlockActivity]),
 *  - BLE approach unlock ([com.openzeekr.app.Deps]),
 *  - fresh status-poll lock transitions ([VehicleStatusHolder] — catches the fob and
 *    car-side auto-lock while the app is polling).
 *
 * The same lock can be reported more than once (command accepted, then status poll sees it):
 * listeners must be idempotent — see [SentryArmGate].
 */
object LockEvents {
    data class Event(
        val vin: String,
        val locked: Boolean,
        val source: String,
        val atMs: Long = System.currentTimeMillis(),
    )

    private val _events = MutableSharedFlow<Event>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val events: SharedFlow<Event> = _events.asSharedFlow()

    fun report(vin: String, locked: Boolean, source: String, atMs: Long = System.currentTimeMillis()) {
        if (vin.isBlank()) return
        _events.tryEmit(Event(vin, locked, source, atMs))
    }
}

/**
 * Arm Sentry at most once per lock per VIN with generation ownership (openzeekr #96).
 *
 * The same lock is usually reported multiple times (command accepted, BLE confirm, status poll),
 * so the first report claims a generation token and later ones within [cooldownMs] are ignored.
 * An unlock bumps the generation immediately so any in-flight arm coroutine stops before sending
 * and cannot release a later lock's claim.
 */
class SentryArmGate(
    private val clock: () -> Long,
    private val cooldownMs: Long = DEFAULT_COOLDOWN_MS,
) {
    private data class Entry(
        val generation: Long,
        val claimedAtMs: Long? = null,
        val armedAtMs: Long? = null,
        val notifyWalkAway: Boolean = false,
    )

    private var nextGeneration = 1L
    private val entriesByVin = mutableMapOf<String, Entry>()

    /** Claim a generation for [vin] if no active claim exists within [cooldownMs]; null if skipped. */
    @Synchronized fun tryClaim(vin: String, notifyWalkAway: Boolean = false): Long? {
        val now = clock()
        val existing = entriesByVin[vin]
        val at = existing?.claimedAtMs
        if (at != null && now - at in 0 until cooldownMs) return null
        val gen = nextGeneration++
        entriesByVin[vin] = Entry(
            generation = gen,
            claimedAtMs = now,
            armedAtMs = null,
            notifyWalkAway = notifyWalkAway,
        )
        return gen
    }

    /** If another trigger (e.g. car-status) currently owns an in-flight claim for [vin], mark it
     *  so the walk-away Sentry confirmation notification (and local location fallback) still apply,
     *  returning the claimed generation token or null if no unarmed claim is active. */
    @Synchronized fun attachWalkAwayNotifyGen(vin: String): Long? {
        val existing = entriesByVin[vin] ?: return null
        val at = existing.claimedAtMs ?: return null
        if (clock() - at !in 0 until cooldownMs || existing.armedAtMs != null) return null
        entriesByVin[vin] = existing.copy(notifyWalkAway = true)
        return existing.generation
    }

    /** Boolean wrapper over [attachWalkAwayNotifyGen]. */
    fun attachWalkAwayNotify(vin: String): Boolean = attachWalkAwayNotifyGen(vin) != null

    /** Reclaim the gate ONLY if [expectedGeneration] released without arming or excluding, and no
     *  unlock or newer lock changed the generation in the meantime. */
    @Synchronized fun tryReclaimAfterRelease(
        vin: String,
        expectedGeneration: Long,
        notifyWalkAway: Boolean = false,
    ): Long? {
        val existing = entriesByVin[vin] ?: return null
        if (existing.generation != expectedGeneration || existing.claimedAtMs != null) return null
        val gen = nextGeneration++
        entriesByVin[vin] = Entry(
            generation = gen,
            claimedAtMs = clock(),
            armedAtMs = null,
            notifyWalkAway = notifyWalkAway,
        )
        return gen
    }

    /** True if [generation] should send the walk-away Sentry confirmation notification. */
    @Synchronized fun shouldNotifyWalkAway(vin: String, generation: Long): Boolean =
        entriesByVin[vin]?.let { it.generation == generation && it.notifyWalkAway } == true

    /** True only while [generation] is still the latest active generation for [vin]. */
    @Synchronized fun isCurrent(vin: String, generation: Long): Boolean =
        entriesByVin[vin]?.let { it.generation == generation && it.claimedAtMs != null } == true

    /** Record that Sentry activation was accepted for [generation]. */
    @Synchronized fun markArmed(vin: String, generation: Long): Boolean {
        val existing = entriesByVin[vin] ?: return false
        if (existing.generation != generation || existing.claimedAtMs == null) return false
        entriesByVin[vin] = existing.copy(armedAtMs = clock())
        return true
    }

    /** True when another trigger (e.g. car-status) already armed Sentry for this same lock claim. */
    @Synchronized fun wasRecentlyArmed(vin: String, withinMs: Long = cooldownMs): Boolean {
        val armedAt = entriesByVin[vin]?.armedAtMs ?: return false
        return clock() - armedAt in 0 until withinMs
    }

    /** Release a claim on retryable failure, ONLY if [generation] still owns the entry. */
    @Synchronized fun release(vin: String, generation: Long) {
        val existing = entriesByVin[vin] ?: return
        if (existing.generation == generation) {
            entriesByVin[vin] = existing.copy(claimedAtMs = null, armedAtMs = null, notifyWalkAway = false)
        }
    }

    /** Invalidate any in-flight generation for [vin] and re-open the gate for the next lock. */
    @Synchronized fun onUnlocked(vin: String) {
        entriesByVin[vin] = Entry(generation = nextGeneration++, claimedAtMs = null, armedAtMs = null, notifyWalkAway = false)
    }

    companion object {
        const val DEFAULT_COOLDOWN_MS = 5 * 60_000L
        const val RECENT_ARM_WINDOW_MS = 45_000L
    }
}

/**
 * Wait until the car itself REPORTS locked before arming Sentry (openzeekr #96).
 *
 * SENTINEL_ON is refused while the car's status still says unlocked, and that status report
 * lags the lock command by several seconds. Polls [readLocked] after each delay in [delaysMs].
 * Returns true as soon as it reads locked; false if the car still reads unlocked after the last
 * try (e.g. door open); null if the state could never be read.
 */
suspend fun awaitCarReportsLocked(
    readLocked: suspend () -> Boolean?,
    delaysMs: List<Long> = LOCK_READBACK_DELAYS_MS,
    sleep: suspend (Long) -> Unit = { delay(it) },
): Boolean? {
    var last: Boolean? = null
    for (d in delaysMs) {
        sleep(d)
        val v = readLocked()
        if (v == true) return true
        if (v != null) last = v
    }
    return last
}

/** ~30 s total: long enough for the car to report a lock, short enough to arm promptly. */
val LOCK_READBACK_DELAYS_MS = listOf(0L, 2_000L, 3_000L, 5_000L, 8_000L, 12_000L)
