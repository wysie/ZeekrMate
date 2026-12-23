package com.openzeekr.app.ble

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

/** One result per direction for the current phone key. Never persisted or included in logs. */
data class AutomaticKeyEvent(val time: Long, val trigger: Trigger, val outcome: Outcome) {
    enum class Trigger { APPROACH, WALK_AWAY, LINK_LOSS }
    enum class Outcome {
        UNLOCK_ACCEPTED, LOCK_VERIFIED, ALREADY_UNLOCKED, ALREADY_LOCKED, REJECTED, NO_REPLY,
        WRITE_FAILED, LOCK_UNCONFIRMED, STILL_UNLOCKED, DOOR_OPEN, EXCLUDED, IN_USE,
        NO_APPROACH, MOTION_BLOCKED, STALE, UNAVAILABLE, MANUAL, WAIT_FOR_DEPARTURE, INTERRUPTED,
    }
}

internal fun ApproachVehicleCheck.State.skipReason() = when (this) {
    ApproachVehicleCheck.State.UNLOCKED -> AutomaticKeyEvent.Outcome.ALREADY_UNLOCKED
    ApproachVehicleCheck.State.PARKED_LOCKED -> AutomaticKeyEvent.Outcome.ALREADY_LOCKED
    ApproachVehicleCheck.State.DOOR_OPEN -> AutomaticKeyEvent.Outcome.DOOR_OPEN
    ApproachVehicleCheck.State.IN_USE -> AutomaticKeyEvent.Outcome.IN_USE
    ApproachVehicleCheck.State.NO_APPROACH -> AutomaticKeyEvent.Outcome.NO_APPROACH
    ApproachVehicleCheck.State.MOTION_BLOCKED -> AutomaticKeyEvent.Outcome.MOTION_BLOCKED
    ApproachVehicleCheck.State.STALE, ApproachVehicleCheck.State.WAITING_FOR_STATUS -> AutomaticKeyEvent.Outcome.STALE
    ApproachVehicleCheck.State.BLE_LOCKED, ApproachVehicleCheck.State.CLOUD_LOCKED ->
        AutomaticKeyEvent.Outcome.WAIT_FOR_DEPARTURE
    ApproachVehicleCheck.State.INCOMPLETE, ApproachVehicleCheck.State.UNAVAILABLE -> AutomaticKeyEvent.Outcome.UNAVAILABLE
}

class AutomaticKeyHistory internal constructor(private val current: () -> PassiveKeyTarget?) {
    private data class Entries(val key: PassiveKeyTarget, val events: List<AutomaticKeyEvent>)
    private val latest = MutableStateFlow<Entries?>(null)

    fun forKey(key: PassiveKeyTarget?) = latest.map { it?.takeIf { row -> row.key == key }?.events.orEmpty() }

    // A late verification or cancellation must never replace a newer attempt.
    private var approach: Attempt? = null
    private var departure: Attempt? = null

    @Synchronized
    internal fun clearIfKeyChanged() {
        val key = current()
        if (latest.value?.key != key) latest.value = null
        if (approach?.key != key) approach = null
        if (departure?.key != key) departure = null
    }

    @Synchronized
    internal fun begin(vin: String, trigger: AutomaticKeyEvent.Trigger): Attempt? {
        val key = current()?.takeIf { it.vin == vin } ?: return null
        if (latest.value?.key != key) latest.value = null
        val attempt = Attempt(key, trigger)
        if (trigger == AutomaticKeyEvent.Trigger.APPROACH) approach = attempt else departure = attempt
        return attempt
    }

    internal inner class Attempt(val key: PassiveKeyTarget, private val trigger: AutomaticKeyEvent.Trigger) {
        @Volatile var sent = false
        private val startedAt = System.currentTimeMillis()
        private val unlock = trigger == AutomaticKeyEvent.Trigger.APPROACH

        fun finish(outcome: AutomaticKeyEvent.Outcome) = synchronized(this@AutomaticKeyHistory) {
            report(outcome)
            if (this === approach) approach = null
            if (this === departure) departure = null
        }

        fun report(outcome: AutomaticKeyEvent.Outcome) = synchronized(this@AutomaticKeyHistory) {
            if (this !== (if (unlock) approach else departure) || key != current()) return
            val previous = latest.value?.takeIf { it.key == key }?.events.orEmpty()
            val event = AutomaticKeyEvent(startedAt, trigger, outcome)
            latest.value = Entries(key, listOf(event) + previous.filter {
                (it.trigger == AutomaticKeyEvent.Trigger.APPROACH) != unlock
            })
        }
    }

    @Synchronized
    internal fun manualOverride() = approach?.takeUnless { it.sent }?.finish(AutomaticKeyEvent.Outcome.MANUAL)
}
