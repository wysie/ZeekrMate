package com.openzeekr.app.ble

import com.openzeekr.app.util.Logx
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** One complete status from the connected car. The two automatic flags are separate
 * from the key switches. A report doesn't identify the cause of a door event. */
data class BluetoothEntryReport(
    val receivedAtMs: Long,
    val approachSwitch: Boolean,
    val automaticUnlock: Boolean,
    val walkAwaySwitch: Boolean,
    val automaticLock: Boolean,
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
            val switches = body[HEADER + 12].toInt()
            val automatic = body[HEADER + 13].toInt()
            return BluetoothEntryReport(
                receivedAtMs,
                approachSwitch = switches and 0x80 != 0,
                automaticUnlock = switches and 0x01 != 0,
                walkAwaySwitch = switches and 0x40 != 0,
                automaticLock = automatic and 0x80 != 0,
            )
        }
    }
}

/** One probe per verified Bluetooth connection. Status can arrive during the last
 * handshake step. Retain only the decoded flags and publish them after authentication. */
internal class BluetoothEntryProbe {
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
        early = null
        latest.value = null
    }

    @Synchronized fun close() {
        closed = true
        early = null
        latest.value = null
    }

    private fun publish(report: BluetoothEntryReport) {
        latest.value = report
        if (!Logx.isBleEnabled) return
        with(report) {
            Logx.d("carprox", "source=bluetooth approachSwitch=$approachSwitch automaticUnlock=$automaticUnlock " +
                "walkAwaySwitch=$walkAwaySwitch automaticLock=$automaticLock")
        }
    }
}
