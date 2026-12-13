package com.openzeekr.app.ble

import com.openzeekr.app.ble.MotionMonitor.Source
import org.junit.Assert.*
import org.junit.Test

class MotionSourceTest {
    @Test fun s26UltraUsesSignificantMotionAndTimesOutAfterStepsEnd() {
        val tried = mutableListOf<Source>()
        val selected = selectMotionSource(false, null, false, true, true) { tried.add(it) }
        assertEquals(listOf(Source.SIGMOTION), tried)
        assertTrue(selected.wakesPhone)
        assertTrue(selected.usesTimeout)
    }

    @Test fun bothTriggersMustBeUsableToWinOverOtherWakeUpSources() {
        assertEquals(Source.SENSORS, selectMotionSource(true, true, true, true, true) { true })
        for ((motion, stationary) in listOf(true to null, null to true, true to false, false to true)) {
            assertEquals(Source.STEP, selectMotionSource(motion, stationary, true, true, true) { true })
        }
    }

    @Test fun failedRegistrationsDoNotAdvertiseAWakeSource() {
        val tried = mutableListOf<Source>()
        val selected = selectMotionSource(true, true, true, true, true) {
            tried += it
            it == Source.PASSIVE_STEP
        }
        assertEquals(listOf(Source.SENSORS, Source.STEP, Source.SIGMOTION, Source.PASSIVE_STEP), tried)
        assertFalse(selected.wakesPhone)
        assertTrue(selected.usesTimeout)
    }

    @Test fun noStepPermissionStillAllowsSignificantMotionToExpire() {
        val selected = selectMotionSource(true, null, true, true, false) { it != Source.STEP }
        assertEquals(Source.SIGMOTION, selected)
        assertTrue(selected.usesTimeout)
    }

    @Test fun devicesWithoutAWakeSensorKeepBackgroundPresence() {
        val passive = selectMotionSource(false, false, false, false, false) { true }
        assertEquals(Source.PASSIVE_SENSORS, passive)
        assertFalse(passive.wakesPhone)
        assertEquals(Source.ACTIVITY, selectMotionSource(null, false, false, false, false) { true })
        assertEquals(Source.NONE, selectMotionSource(false, null, false, false, false) { false })
    }
}
