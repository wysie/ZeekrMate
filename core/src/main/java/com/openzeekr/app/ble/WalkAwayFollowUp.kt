package com.openzeekr.app.ble

import com.openzeekr.app.remote.awaitMatchingVehicleReport
import kotlinx.coroutines.Job

/** Verification and door-close retries belong to the departure that requested them. */
internal class WalkAwayFollowUp {
    private var departure: Job? = null
    private var connectedLock: ConnectedLock? = null

    /** A drop from this encounter continues the original lock. Its send and its readback
     * can still be in flight when the phone loses the radio link. */
    class ConnectedLock(val vin: String) {
        var acceptedAt: Long? = null
        var cloudAccepted = false
        var verification: Job? = null
        var watchingDoors = false
        var verifiedAt: Long? = null

        suspend fun awaitVerification(sender: Job?) {
            sender?.join()
            verification?.join()
        }

        fun needsCloudFallbackAfterUnknown(dropAt: Long): Boolean =
            !cloudAccepted && (verifiedAt ?: Long.MIN_VALUE) < dropAt
    }

    fun beginConnectedLock(vin: String) = ConnectedLock(vin).also { connectedLock = it }

    fun connectedLockFor(vin: String): ConnectedLock? = connectedLock?.takeIf { it.vin == vin }

    fun finishConnectedLock(lock: ConnectedLock) {
        if (connectedLock === lock) connectedLock = null
    }

    fun forDeparture(monitor: Job): Job {
        return departure?.takeIf { it.isActive } ?: Job(monitor).also { departure = it }
    }

    fun cancel() {
        departure?.cancel()
        departure = null
        connectedLock = null
    }
}

/** A delayed unlocked reading also matters: it resumes the door-aware retry on this departure. */
internal suspend fun connectedLockReadback(
    stillAway: () -> Boolean,
    read: suspend () -> ProximityController.LockState?,
    pollDelays: List<Long> = listOf(0L, 3_000L, 5_000L),
): ProximityController.LockState? =
    awaitMatchingVehicleReport(14_000L, pollDelays, selected = stillAway, read = read, matches = { true })
