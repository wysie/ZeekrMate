package com.openzeekr.app.ble

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** A manual command may borrow the link at Home without turning passive advertising back on. */
internal class ParkedKeyPolicy {
    @Volatile var inZone: () -> Boolean = { false }
    @Volatile var positioning: () -> Boolean = { false }
    private val manualUsers = AtomicInteger()

    val allowBeacon: Boolean get() = !inZone() || positioning()
    val allowLink: Boolean get() = allowBeacon || manualUsers.get() > 0

    fun useManualKey(onRelease: () -> Unit): AutoCloseable {
        manualUsers.incrementAndGet()
        val closed = AtomicBoolean()
        return AutoCloseable {
            if (closed.compareAndSet(false, true)) {
                manualUsers.decrementAndGet()
                onRelease()
            }
        }
    }
}
