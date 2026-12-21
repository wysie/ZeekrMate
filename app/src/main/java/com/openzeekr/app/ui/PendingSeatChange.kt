package com.openzeekr.app.ui

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** One pending command per seat. Heat and ventilation replace each other on the UI thread. */
internal class PendingSeatChange(private val scope: CoroutineScope) {
    private var timer: Job? = null
    private var pending: (() -> Unit)? = null

    fun submit(send: () -> Unit) {
        timer?.cancel()
        pending = send
        timer = scope.launch {
            delay(500)
            timer = null
            flush()
        }
    }

    fun flush() {
        timer?.cancel()
        timer = null
        val send = pending ?: return
        pending = null
        if (scope.isActive) send()
    }
}
