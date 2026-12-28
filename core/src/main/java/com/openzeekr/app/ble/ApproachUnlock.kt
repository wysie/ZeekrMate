package com.openzeekr.app.ble

import com.openzeekr.app.ble.ApproachVehicleCheck.State
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch

/** Owns one approach command on the proximity controller's main dispatcher. */
internal class ApproachUnlock {
    private var job: Job? = null
    val active get() = job?.isActive == true
    var vin: String? = null
        private set
    var waitingForReport = false
        private set
    var wanted = false
        private set

    private enum class Range { WAITING, NEAR, LEFT }
    private val range = MutableStateFlow(Range.WAITING)
    private var discardBufferedReading = false
    private var minSampleTickMs = 0L
    private var minSampleSeq = 0L

    fun observeSignal(
        near: Boolean,
        far: Boolean,
        ready: Boolean,
        sampleTickMs: Long = 0L,
        sampleSeq: Long = 0L,
    ) {
        if (!wanted) return
        if (far) leaveRange()
        else if (!ready) {
            // A null pollRemoteRssi already drained the buffer; the next ready sample is fresh.
            discardBufferedReading = false
            range.value = Range.WAITING
        } else if (minSampleSeq > 0L && sampleSeq > 0L) {
            if (sampleSeq < minSampleSeq || (minSampleTickMs > 0L && sampleTickMs in 1L until minSampleTickMs)) {
                range.value = Range.WAITING
            } else {
                minSampleSeq = 0L
                minSampleTickMs = 0L
                discardBufferedReading = false
                range.value = if (near) Range.NEAR else Range.WAITING
            }
        } else if (minSampleTickMs > 0L && sampleTickMs > 0L) {
            if (sampleTickMs <= minSampleTickMs) {
                range.value = Range.WAITING
            } else {
                minSampleTickMs = 0L
                discardBufferedReading = false
                range.value = if (near) Range.NEAR else Range.WAITING
            }
        } else if (discardBufferedReading) {
            // Un-timestamped fallback: discard the first sample after report completion.
            discardBufferedReading = false
            range.value = Range.WAITING
        } else range.value = if (near) Range.NEAR else Range.WAITING
    }

    /** Listen to the existing key and safety signals. A stationary phone can idle
     * until the report arrives. Leaving range ends this attempt immediately. */
    suspend fun awaitStatus(timeoutMs: Long, checks: Flow<State>): State {
        waitingForReport = true
        try {
            return withTimeoutOrNull(timeoutMs) {
                combine(checks, range) { state, signal ->
                    if (signal == Range.LEFT) State.NO_APPROACH else state
                }.first { it != State.WAITING_FOR_STATUS }
            } ?: State.STALE
        } finally {
            waitingForReport = false
        }
    }

    suspend fun awaitReturnSignal(
        timeoutMs: Long,
        afterReport: Boolean = false,
        minTickMs: Long = 0L,
        minSeq: Long = 0L,
    ): Boolean =
        withTimeoutOrNull(timeoutMs) {
            if (!wanted) return@withTimeoutOrNull false
            discardBufferedReading = afterReport
            minSampleTickMs = if (afterReport) minTickMs else 0L
            minSampleSeq = if (afterReport) minSeq else 0L
            range.value = Range.WAITING
            range.first { it != Range.WAITING } == Range.NEAR && wanted
        } == true

    val stillNear get() = wanted && range.value == Range.NEAR

    fun start(scope: CoroutineScope, vin: String? = null, attempts: suspend CoroutineScope.() -> Unit) {
        if (active) return
        discardBufferedReading = false
        minSampleTickMs = 0L
        minSampleSeq = 0L
        range.value = Range.NEAR
        this.vin = vin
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
        vin = null
        job?.cancel()
        job = null
    }
}
