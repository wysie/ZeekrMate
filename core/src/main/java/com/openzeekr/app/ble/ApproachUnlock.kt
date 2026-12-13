package com.openzeekr.app.ble

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch

/** Owns one approach command and its retries on the proximity controller's main dispatcher. */
internal class ApproachUnlock {
    private var job: Job? = null
    val active get() = job?.isActive == true
    var wanted = false
        private set

    private enum class Range { WAITING, NEAR, LEFT }
    private val range = MutableStateFlow(Range.WAITING)

    fun observeSignal(near: Boolean, far: Boolean, ready: Boolean) {
        if (!wanted) return
        if (far) leaveRange()
        else range.value = if (ready && near) Range.NEAR else Range.WAITING
    }

    suspend fun awaitReturnSignal(timeoutMs: Long): Boolean {
        if (!wanted) return false
        // Discard all samples from before the new authenticated session.
        range.value = Range.WAITING
        return withTimeoutOrNull(timeoutMs) { range.first { it != Range.WAITING } } == Range.NEAR && wanted
    }

    val stillNear get() = wanted && range.value == Range.NEAR

    fun start(scope: CoroutineScope, attempts: suspend CoroutineScope.() -> Unit) {
        if (active) return
        range.value = Range.NEAR
        wanted = true
        val next = scope.launch(start = CoroutineStart.LAZY, block = attempts)
        job = next
        next.start()
    }

    // A weak sample withdraws permission for the next send. Keep listening to the current one.
    fun leaveRange() {
        wanted = false
        range.value = Range.LEFT
    }

    fun cancel() {
        leaveRange()
        job?.cancel()
        job = null
    }
}
