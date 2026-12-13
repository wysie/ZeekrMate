package com.openzeekr.app.ble

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** A manual command may borrow the link in Manual mode or at Home without enabling passive advertising. */
internal class ParkedKeyPolicy {
    @Volatile var inZone: () -> Boolean = { false }
    @Volatile var automatic: () -> Boolean = { true }
    @Volatile var positioning: () -> Boolean = { false }
    private val manualUsers = AtomicInteger()

    val allowBeacon: Boolean get() = (automatic() && !inZone()) || positioning()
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
