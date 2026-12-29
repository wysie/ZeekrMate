package com.openzeekr.app.ble

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RadarRssiPolicyTest {

    @Test
    fun issuesImmediatelyWhenControllerIdle() {
        assertTrue(
            DkBleManager.shouldIssueRadarRssi(
                nowTickMs = 5_000L,
                lastControllerReqTickMs = 0L,
                lastRadarReqTickMs = 0L,
                lastCallbackTickMs = 0L,
            ),
        )
    }

    @Test
    fun yieldsToActiveControllerPolling() {
        // Controller polled 500 ms ago and already got its callback — radar rides on liveRssi.
        assertFalse(
            DkBleManager.shouldIssueRadarRssi(
                nowTickMs = 5_500L,
                lastControllerReqTickMs = 5_000L,
                lastRadarReqTickMs = 0L,
                lastCallbackTickMs = 5_020L,
            ),
        )
        // Once controller has been quiet >= 750 ms (e.g. STILL idle or 3 s quiet armedWatch), radar polls.
        assertTrue(
            DkBleManager.shouldIssueRadarRssi(
                nowTickMs = 5_750L,
                lastControllerReqTickMs = 5_000L,
                lastRadarReqTickMs = 0L,
                lastCallbackTickMs = 5_020L,
            ),
        )
    }

    @Test
    fun yieldsWhileControllerReadIsStillInFlight() {
        // Unanswered controller read at 5_000 ms blocks radar up to 1_500 ms.
        assertFalse(
            DkBleManager.shouldIssueRadarRssi(
                nowTickMs = 6_200L,
                lastControllerReqTickMs = 5_000L,
                lastRadarReqTickMs = 0L,
                lastCallbackTickMs = 4_900L,
            ),
        )
        assertTrue(
            DkBleManager.shouldIssueRadarRssi(
                nowTickMs = 6_500L,
                lastControllerReqTickMs = 5_000L,
                lastRadarReqTickMs = 0L,
                lastCallbackTickMs = 4_900L,
            ),
        )
    }

    @Test
    fun throttlesRepeatedRadarReadsAndInFlightSelfRead() {
        // Fresh callback 200 ms ago → wait until minIntervalMs (350 ms).
        assertFalse(
            DkBleManager.shouldIssueRadarRssi(
                nowTickMs = 10_200L,
                lastControllerReqTickMs = 0L,
                lastRadarReqTickMs = 9_980L,
                lastCallbackTickMs = 10_000L,
            ),
        )
        // Past minIntervalMs after callback → allowed.
        assertTrue(
            DkBleManager.shouldIssueRadarRssi(
                nowTickMs = 10_350L,
                lastControllerReqTickMs = 0L,
                lastRadarReqTickMs = 9_980L,
                lastCallbackTickMs = 10_000L,
            ),
        )
        // Unanswered radar read backs off for 1_000 ms so a stalled link isn't hammered.
        assertFalse(
            DkBleManager.shouldIssueRadarRssi(
                nowTickMs = 11_000L,
                lastControllerReqTickMs = 0L,
                lastRadarReqTickMs = 10_400L,
                lastCallbackTickMs = 10_000L,
            ),
        )
        assertTrue(
            DkBleManager.shouldIssueRadarRssi(
                nowTickMs = 11_400L,
                lastControllerReqTickMs = 0L,
                lastRadarReqTickMs = 10_400L,
                lastCallbackTickMs = 10_000L,
            ),
        )
    }
}
