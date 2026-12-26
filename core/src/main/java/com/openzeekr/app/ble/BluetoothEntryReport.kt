package com.openzeekr.app.ble

import com.openzeekr.app.util.Logx
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Central locking and all four door locks agree in the same vehicle status. */
data class BluetoothLockReading(val locked: Boolean, val reportedAtMs: Long) {
    fun freshAt(nowMs: Long) = reportedAtMs > 0 && nowMs - reportedAtMs in 0L..MAX_AGE_MS

    companion object {
        // The 009 pushes changes. The first status can precede a walk to the door by 40+ seconds.
        const val MAX_AGE_MS = 60_000L
        // Tolerate minor car-vs-phone RTC skew (e.g. car clock +1..15s ahead) at packet decode time
        // by clamping to receipt time, while still rejecting zero/bogus far-future timestamps.
        const val MAX_FUTURE_SKEW_MS = 15_000L
    }
}

/** One complete status from the connected car. The two automatic flags are separate
 * from the key switches. A report doesn't identify the cause of a door event. */
data class BluetoothEntryReport(
    val receivedAtMs: Long,
    val approachSwitch: Boolean,
    val automaticUnlock: Boolean,
    val walkAwaySwitch: Boolean,
    val automaticLock: Boolean,
    val lock: BluetoothLockReading? = null,
    // Reference identity ties distant and near samples to ONE uninterrupted locked
    // period on this connection, even when unlock + relock occur in the same second.
    internal val firstLockedReading: BluetoothLockReading? = lock?.takeIf { it.locked },
) {
    val approachActive get() = approachSwitch && automaticUnlock
    val walkAwayActive get() = walkAwaySwitch && automaticLock

    fun validForMs(nowMs: Long): Long {
        val age = nowMs - receivedAtMs
        return if (age in 0L until VALIDITY_MS) VALIDITY_MS - age else 0L
    }

    internal companion object {
        // Match the one-minute window for the digital key settings check.
        private const val VALIDITY_MS = 60_000L
        // Zeekr 1.6.0 and 1.6.8 VehicleStatusPayload / VehicleEngine. The six-byte
        // sequence + time header precedes at least 14 bytes with MSB-first bit numbering.
        private const val HEADER = 6

        fun read(body: ByteArray, receivedAtMs: Long): BluetoothEntryReport? {
            if (body.size < HEADER + 14) return null
            val (_, seconds, status) = DkPayload.unwrap(body)
            val switches = status[12].toInt()
            val automatic = status[13].toInt()
            val at = (seconds.toLong() and 0xffff_ffffL) * 1000L
            val lockAt = if (at in 1L..(receivedAtMs + BluetoothLockReading.MAX_FUTURE_SKEW_MS)) {
                minOf(at, receivedAtMs)
            } else null
            return BluetoothEntryReport(
                receivedAtMs,
                approachSwitch = switches and 0x80 != 0,
                automaticUnlock = switches and 0x01 != 0,
                walkAwaySwitch = switches and 0x40 != 0,
                automaticLock = automatic and 0x80 != 0,
                lock = lockAt?.let { readLock(status, it) },
            )
        }

        // VehicleEngine.setLockStatus: central is the low two bits of status[11].
        // On the 009 it changes before the individual actuators finish. Accept only
        // observed, consistent combinations, never a switch, a command ACK or a
        // door-closed bit alone. Other codes and split readings stay unknown.
        private fun readLock(status: ByteArray, at: Long): BluetoothLockReading? {
            val central = status[11].toInt() and 3
            val locks = status[1].toInt() and 0xff // four two-bit lock values
            val doors = status[0].toInt() and 0xff
            return when {
                central == 3 && locks == 0xaa && doors == 0xaa -> BluetoothLockReading(true, at)
                central == 1 && locks == 0x55 -> BluetoothLockReading(false, at)
                else -> null
            }
        }
    }
}

/** Minimal evidence retained for a disconnect. The live key report is cleared on
 * close. A split lock reading or an unlock attempt rules out a locked-only visit. */
internal class WalkAwayReadings {
    @Volatile var last: BluetoothLockReading? = null
        private set
    @Volatile var lockedThroughout = true
        private set
    @Volatile var firstLockedAtMs: Long? = null
        private set
    /** Most recent fresh BLE locked timestamp observed on this session (even after an unlock). */
    @Volatile var lastLockedAtMs: Long = 0L
        private set

    @Synchronized
    fun record(reading: BluetoothLockReading?, receivedAtMs: Long = System.currentTimeMillis()) {
        // A silent 009 may send only one status during a long connection. Check its
        // age on receipt. A later good packet cannot repair a gap in the evidence.
        if (reading?.locked != true || !reading.freshAt(receivedAtMs) ||
            reading.reportedAtMs < (last?.reportedAtMs ?: 0L)) {
            lockedThroughout = false
        } else if (lockedThroughout && firstLockedAtMs == null) {
            firstLockedAtMs = reading.reportedAtMs
        }
        if (reading?.locked == true && reading.freshAt(receivedAtMs) && reading.reportedAtMs > lastLockedAtMs) {
            lastLockedAtMs = reading.reportedAtMs
        }
        last = reading
    }
}

/** One probe per verified Bluetooth connection. Status can arrive during the last
 * handshake step. Publish only the decoded readings after authentication. */
internal class BluetoothEntryProbe {
    val walkAway = WalkAwayReadings()
    private val latest = MutableStateFlow<BluetoothEntryReport?>(null)
    val reports = latest.asStateFlow()
    private var early: BluetoothEntryReport? = null
    private var ready = false
    private var closed = false

    @Synchronized fun receive(body: ByteArray, receivedAtMs: Long) {
        if (closed) return
        val report = BluetoothEntryReport.read(body, receivedAtMs)
        if (!ready) {
            early = report
            return
        }
        if (report == null) {
            walkAway.record(null)
            latest.value = null
            Logx.d("carprox", "source=bluetooth incomplete status bytes=${body.size}")
        } else publish(report)
    }

    @Synchronized fun authenticated() {
        if (closed || ready) return
        ready = true
        early?.let(::publish)
        early = null
    }

    /** Reopening the sheet must not revive a report from before a switch change. */
    @Synchronized fun invalidateForEdit() {
        walkAway.record(null)
        early = null
        latest.value = null
    }

    @Synchronized fun close() {
        closed = true
        early = null
        latest.value = null
    }

    private fun publish(report: BluetoothEntryReport) {
        walkAway.record(report.lock, report.receivedAtMs)
        val previous = latest.value
        // The 009 can stay silent for minutes while locked. Preserve the identity of
        // the observed sequence across silence, never the age of the lock reading.
        // An unlocked, mixed, missing or out-of-order report breaks the sequence.
        latest.value = if (report.lock?.locked == true && previous?.lock?.locked == true &&
            report.lock.reportedAtMs >= previous.lock.reportedAtMs
        ) report.copy(firstLockedReading = previous.firstLockedReading) else report
        if (!Logx.isBleEnabled) return
        with(report) {
            Logx.d("carprox", "event=KEY_READING source=bluetooth approachSwitch=$approachSwitch automaticUnlock=$automaticUnlock " +
                "walkAwaySwitch=$walkAwaySwitch automaticLock=$automaticLock " +
                "previousBleLocked=${previous?.lock?.locked ?: "unknown"} " +
                "bleLocked=${lock?.locked ?: "unknown"} bleReportAgeMs=${lock?.let { receivedAtMs - it.reportedAtMs } ?: "unknown"}")
        }
    }
}
