package com.openzeekr.app.ble

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull

/** One instance per authenticated key session. Closing releases all listeners from that session. */
internal class SessionActivity {
    private val sequence = MutableStateFlow(0L)

    fun received() = sequence.update { if (it < 0) it else it + 1 }

    fun close() { sequence.value = -1 }

    suspend fun awaitNext(timeoutMs: Long): Boolean {
        val before = sequence.value
        if (before < 0) return false
        return withTimeoutOrNull(timeoutMs) { sequence.first { it != before } > before } == true
    }
}
