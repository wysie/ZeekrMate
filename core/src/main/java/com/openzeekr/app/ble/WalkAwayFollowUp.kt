package com.openzeekr.app.ble

import kotlinx.coroutines.Job

/** Verification and door-close retries belong to the departure that requested them. */
internal class WalkAwayFollowUp {
    private var departure: Job? = null

    fun forDeparture(monitor: Job): Job {
        return departure?.takeIf { it.isActive } ?: Job(monitor).also { departure = it }
    }

    fun cancel() {
        departure?.cancel()
        departure = null
    }
}
