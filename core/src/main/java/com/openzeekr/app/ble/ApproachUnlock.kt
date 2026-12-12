package com.openzeekr.app.ble

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Owns one approach command and its retries on the proximity controller's main dispatcher. */
internal class ApproachUnlock {
    private var job: Job? = null
    val active get() = job?.isActive == true
    var wanted = false
        private set

    fun start(scope: CoroutineScope, attempts: suspend CoroutineScope.() -> Unit) {
        if (active) return
        wanted = true
        val next = scope.launch(start = CoroutineStart.LAZY, block = attempts)
        job = next
        next.start()
    }

    // A weak sample withdraws permission for the next send. Keep listening to the current one.
    fun leaveRange() { wanted = false }

    fun cancel() {
        wanted = false
        job?.cancel()
        job = null
    }
}
