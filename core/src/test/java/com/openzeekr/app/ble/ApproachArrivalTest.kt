package com.openzeekr.app.ble

import org.junit.Assert.*
import org.junit.Test

class ApproachArrivalTest {
    private fun ApproachArrival.read(at: Long, raw: Int, filtered: Int = raw, vin: String? = "009",
                                     enabled: Boolean = true, cooling: Boolean = false) =
        connectedDeparture(at, vin, near = raw >= -65 && filtered >= -65,
            far = raw <= -75 && filtered <= -75, rawFar = raw <= -75, cooling = cooling,
            lockEnabled = enabled, deepFar = raw <= -83 && filtered <= -83)

    @Test fun separateUnlockAfterLockAllowsOneEarlyDepartureCheckButNoInCarUnlock() {
        val a = ApproachArrival()
        a.onUnlockConfirmed("009", 1_000)
        assertTrue(a.onVehicleLocked("009", 40_000, 200_000, manual = false))
        // Car locked at 15:09. Bluetooth later reports unlocked at 15:47:23.
        val reading = BluetoothLockReading(false, 2_303_000)
        assertTrue(a.observeUnlockAfterLock("009", reading, 2_311_883))
        assertFalse(a.observeUnlockAfterLock("009", reading, 2_312_887))
        assertFalse(a.unlockedByApproach)
        assertFalse(a.permitsUnlock("009", ApproachVehicleCheck.State.BLE_LOCKED))
        // Sustained edge-far walk-away (4 s) after an in-cabin unlock triggers one parked check.
        val samples = listOf(
            Triple(31_883L, -56, -54), Triple(32_887L, -74, -66), Triple(33_087L, -75, -71),
            Triple(33_289L, -76, -74), Triple(33_490L, -77, -75), Triple(33_691L, -77, -76),
            Triple(33_892L, -74, -75), Triple(34_093L, -76, -75), Triple(34_594L, -77, -76),
            Triple(35_095L, -78, -77), Triple(35_597L, -80, -78), Triple(36_098L, -78, -78),
            Triple(36_598L, -79, -78), Triple(37_098L, -80, -79), Triple(37_598L, -80, -79),
            Triple(38_098L, -80, -80),
        )
        val departures = samples.mapNotNull { (at, raw, filtered) ->
            a.read(2_280_000 + at, raw, filtered)?.let { at to it }
        }
        assertEquals(listOf(38_098L to ApproachArrival.Departure("009", true)), departures)
        assertFalse(a.sample(2_319_000, true, false, true, false))
        assertFalse(a.sample(2_320_100, true, false, true, false))
    }

    @Test fun staleOrAmbiguousUnlockCannotUndoAConfirmedLock() {
        val a = ApproachArrival()
        assertTrue(a.onVehicleLocked("009", 10_000, 10_000, manual = true))
        for (reading in listOf(null, BluetoothLockReading(true, 69_000), BluetoothLockReading(false, 10_000),
            BluetoothLockReading(false, 10_500), BluetoothLockReading(false, 72_000))) {
            assertFalse(a.observeUnlockAfterLock("009", reading, 71_000))
        }
        assertFalse(a.observeUnlockAfterLock("7X", BluetoothLockReading(false, 70_000), 71_000))
        assertTrue(a.waitingForDeparture)
        assertNull(a.read(71_000, -85))
        assertNull(a.read(71_600, -85))
    }

    @Test fun alreadyUnlocked009StartsOneVehicleCheckOnTheFirstSustainedDeparture() {
        val a = ApproachArrival()
        assertFalse(a.permitsUnlock("009", ApproachVehicleCheck.State.UNLOCKED))
        // The first weak stretch lasted only 401 ms and recovered. Sustained edge-far (4 s)
        // or sustained deep-far (1.5 s, >= 4 samples) starts one check.
        val samples = listOf(
            Triple(50_801L, -63, -62), Triple(51_808L, -72, -69), Triple(52_815L, -65, -65),
            Triple(53_823L, -76, -74), Triple(54_026L, -78, -76), Triple(54_226L, -79, -78),
            Triple(54_427L, -77, -77), Triple(54_628L, -74, -75), Triple(54_841L, -72, -73),
            Triple(55_043L, -71, -71), Triple(55_244L, -76, -74), Triple(55_446L, -79, -77),
            Triple(55_648L, -79, -78), Triple(55_851L, -79, -78), Triple(56_052L, -79, -78),
            Triple(56_456L, -80, -79), Triple(56_956L, -80, -79), Triple(57_456L, -81, -80),
            Triple(57_956L, -81, -80), Triple(58_456L, -81, -80), Triple(58_956L, -82, -81),
            Triple(59_457L, -83, -81), Triple(62_460L, -87, -84),
        )
        val checks = samples.mapNotNull { (at, raw, filtered) -> a.read(at, raw, filtered)?.let { at to it } }
        assertEquals(listOf(59_457L to ApproachArrival.Departure("009", true)), checks)
    }

    @Test fun firstWeakTripSampleSpeedsUpTheNextReadWithoutArmingAnUnlock() {
        val a = ApproachArrival()
        a.onTripFromHome("009", 0)
        a.onAuthenticatedLink("009", 500)
        assertNull(a.read(120_000L, -80))
        assertEquals(500L, a.quietReadDelayMs(120_000L))
        assertEquals(200L, a.quietReadDelayMs(120_000L, normalMs = 200L))
        for (at in 120_500L..123_500L step 500L) assertNull(a.read(at, -80))
        assertEquals(ApproachArrival.Departure("009", true), a.read(124_000L, -81))
        assertEquals(3_000L, a.quietReadDelayMs(124_000L))
        assertEquals(30_000L, a.quietReadDelayMs(124_000L, normalMs = 30_000L))
        // An early check that fails or is cancelled must not turn an in-car bounce into an arrival.
        for (t in 124_500L..126_500L step 500L) {
            assertFalse(a.sample(t, true, false, true, false))
            assertNull(a.read(t, -55))
        }
        // Deep-far confirmation (<= -83 dBm, 1.5 s, >= 4 samples) starts the next check faster.
        assertNull(a.read(127_000L, -84))
        assertNull(a.read(127_500L, -84))
        assertNull(a.read(128_000L, -85))
        assertEquals(ApproachArrival.Departure("009", true), a.read(128_500L, -85))
    }

    @Test fun sustainedProximityAllowsOneEarlyCheckAfterAnotherKeyUnlocks() {
        val a = ApproachArrival()
        assertNull(a.read(0, -52))
        assertNull(a.read(1_000, -52))
        assertNull(a.read(1_500, -80, filtered = -73))
        assertEquals(500L, a.quietReadDelayMs(1_500))
        for (at in 2_000L..5_500L step 500L) assertNull(a.read(at, -80))
        assertEquals(ApproachArrival.Departure("009", true), a.read(6_000, -80))
        for (at in 6_500L..12_000L step 500L) assertNull(a.read(at, -80))
    }

    @Test fun reconnectDoesNotCombineWeakSamplesAcrossASessionBreak() {
        val a = ApproachArrival()
        a.onTripFromHome("009", 0)
        a.onAuthenticatedLink("009", 500)
        for (at in 1_000L..4_500L step 500L) assertNull(a.read(at, -80))
        a.onAuthenticatedDrop("009", 4_700, 5_000)
        a.onAuthenticatedLink("009", 5_000)
        for (at in 5_000L..8_500L step 500L) assertNull(a.read(at, -80))
        assertEquals(ApproachArrival.Departure("009", true), a.read(9_000, -80))
        a.onAuthenticatedDrop("009", 9_200, 5_000)
        a.onAuthenticatedLink("009", 9_500)
        for (at in 9_500L..16_000L step 500L) assertNull(a.read(at, -83))
    }

    @Test fun connectedWalkAwayStillRequiresThisCarAndFreshPairedReadings() {
        val a = ApproachArrival()
        assertNull(a.read(0, -82)) // Distant startup
        assertEquals(3_000L, a.quietReadDelayMs(0))
        assertNull(a.read(1_000, -55))
        assertNull(a.read(2_000, -55))
        assertNull(a.read(3_000, -80))
        assertNull(a.read(3_500, -80, filtered = -74))
        assertNull(a.read(4_000, -80))
        assertNull(a.read(4_500, -74, filtered = -80))
        assertNull(a.read(5_000, -80))
        a.clearRange()
        assertNull(a.read(5_500, -80))
        assertNull(a.read(6_000, -80, vin = "7X"))
        assertNull(a.read(6_500, -80, vin = "7X"))
        assertEquals(3_000L, a.quietReadDelayMs(6_500))
    }

    @Test fun manualLockAndRecentAutomaticUnlockKeepTheirGuards() {
        val a = ApproachArrival()
        assertTrue(a.onVehicleLocked("009", 1_000, 1_000, manual = true))
        assertNull(a.read(1_100, -80))
        assertNull(a.read(1_600, -80))
        assertTrue(a.waitingForDeparture)
        assertFalse(a.sample(2_000, true, false, true, false))
        a.reset()
        a.onUnlockConfirmed("009", 10_000)
        for (at in 10_500L..14_500L step 500L) assertNull(a.read(at, -80, cooling = true))
        assertEquals(ApproachArrival.Departure("009", false), a.read(15_000, -80))
    }

    @Test fun tripThenWalkingAwayWithTheLinkUpRequestsOneCheckWithoutAPriorAutoUnlock() {
        val a = ApproachArrival()
        // 17:46:08 Home cleared, key ready at 17:46:21. No near samples before walking.
        a.onTripFromHome("009", 8_145L)
        a.onAuthenticatedLink("009", 21_634L)
        a.clearRange() // The first RSSI read timed out.
        val samples = listOf(
            Triple(189_635L, -81, -81), Triple(192_638L, -80, -80), Triple(195_640L, -76, -77),
            Triple(195_841L, -85, -82), Triple(198_845L, -85, -83), Triple(201_849L, -91, -87),
            Triple(275_009L, -95, -91), Triple(278_009L, -73, -80),
        )
        val checks = samples.mapNotNull { (at, raw, filtered) ->
            a.onAuthenticatedLink("009", at)
            assertFalse(a.sample(at, filtered >= -65, filtered <= -75, eligible = true, blocked = false))
            a.read(at, raw, filtered)?.let { at to it }
        }
        assertEquals(listOf(195_640L to ApproachArrival.Departure("009", true)), checks)
        assertFalse(a.unlockedByApproach)
        assertTrue(a.sample(281_013L, true, false, true, false))
        assertFalse(a.sample(282_026L, true, false, true, false))
    }

    @Test fun anotherKeyCanStartTheEncounterEvenIfPhoneUnlockIsDisabled() {
        val a = ApproachArrival()
        assertNull(a.read(0, -52))
        assertNull(a.read(1_000, -52))
        assertNull(a.read(2_000, -80))
        assertNull(a.read(3_000, -73, -78)) // Only filtered far.
        assertNull(a.read(4_000, -81))
        assertNull(a.read(7_000, -83))
        assertEquals(ApproachArrival.Departure("009", true), a.read(9_000, -83))
        for (at in 10_000L..20_000L step 1_000L) assertNull(a.read(at, -90))
    }

    @Test fun distantStartupDisabledSwitchResetAndManualLockCannotTriggerACheck() {
        for (case in listOf("far", "spike", "disabled", "other", "lost", "reset", "locked", "unidentified")) {
            val a = ApproachArrival()
            if (case != "far") a.read(0, -55)
            if (case != "far" && case != "spike") a.read(1_000, -55)
            when (case) {
                "lost" -> a.onAuthenticatedDrop("009", 1_100, 5_000)
                "locked" -> a.onVehicleLocked("009", 1_100, 1_100, manual = true)
                "reset" -> a.reset()
            }
            val vin = when (case) { "other" -> "7X"; "unidentified" -> null; else -> "009" }
            for (t in 2_000L..12_000L step 1_000L)
                assertNull(case, a.read(t, -88, vin = vin, enabled = case != "disabled"))
        }
    }

    @Test fun twoKeysCannotContributeHalfOfTheSameNearSignal() {
        val a = ApproachArrival()
        a.read(0, -52, vin = "009")
        a.read(1_000, -52, vin = "7X")
        for (t in 2_000L..10_000L step 1_000L) assertNull(a.read(t, -88, vin = "7X"))
    }

    @Test fun ourConfirmedUnlockKeepsTheFastPathAndNeverRunsTheExtraCheck() {
        val a = ApproachArrival()
        a.onUnlockConfirmed("009", 10)
        for (at in 2_000L..5_500L step 500L) assertNull(a.read(at, -80))
        assertEquals(ApproachArrival.Departure("009", false), a.read(6_000, -82))
        for (at in 6_500L..12_000L step 1_000L) assertNull(a.read(at, -90))
    }

    @Test fun resumingDuringADriveIsNotAnotherApproachOrASyntheticUnlock() {
        val a = ApproachArrival()
        a.onTripFromHome("009", 99_000L)
        fun near(at: Long) = a.sample(at, near = true, far = false, eligible = true, blocked = false)
        a.onAuthenticatedLink("009", 100_000L)
        assertFalse(near(100_000L))
        assertFalse(a.unlockedByApproach)
        assertFalse(a.waitingForDeparture)
        a.onAuthenticatedDrop("009", 101_000L, 5_000L)
        a.onAuthenticatedLink("009", 102_000L)
        assertFalse(near(103_000L))
        a.onAuthenticatedDrop("009", 104_000L, 5_000L)
        a.onAuthenticatedLink("009", 120_000L)
        assertTrue(near(120_000L))
        assertFalse(near(121_000L))
    }

    @Test fun leavingAfterATripStillRearmsApproachWhenTheLinkStaysUp() {
        val a = ApproachArrival()
        a.onTripFromHome("009", 0L)
        a.onAuthenticatedLink("009", 500L)
        for (at in 1_000L..6_000L step 1_000L) a.observeRange(at, near = false, far = true)
        assertTrue(a.sample(7_000L, true, false, true, false))
        assertFalse(a.sample(8_000L, true, false, true, false))
    }

    @Test fun missedTripConnectionDoesNotSuppressANewArrivalHoursLater() {
        val a = ApproachArrival()
        a.onTripFromHome("009", 0L)
        a.onAuthenticatedLink("009", 3_600_000L)
        assertTrue(a.sample(3_600_000L, true, false, true, false))
        assertFalse(a.sample(3_601_000L, true, false, true, false))
    }

    @Test fun weakDipDoesNotRearmWhenWalkAwayIsDisabled() {
        val arrival = ApproachArrival()
        arrival.onUnlockConfirmed("A", 1_000)
        for (time in 10_000L..10_600L step 200L)
            assertFalse(arrival.observeRange(time, near = false, far = true, walkAwayEnabled = false))
        assertTrue(arrival.unlockedByApproach)
        assertFalse(arrival.observeRange(13_000, false, true, walkAwayEnabled = false))
        assertTrue(arrival.observeRange(15_000, false, true, walkAwayEnabled = false))
    }

    @Test fun immediateReturnNeedsAFreshNearSampleAfterLockCompletes() {
        val arrival = ApproachArrival()
        fun sample(t: Long, near: Boolean, blocked: Boolean) = arrival.sample(t, near, !near, true, blocked)
        assertTrue(sample(0, true, false))
        assertFalse(sample(1000, true, false))
        arrival.onDeparture()
        assertFalse(sample(2000, false, true))
        assertFalse(sample(3000, true, true))
        assertTrue(arrival.awaitingSample(7000))
        assertFalse(sample(7100, true, true)) // lock still in flight after cooldown
        assertTrue(sample(7400, true, false))
        assertFalse(sample(8100, true, false))
        assertFalse(sample(8200, true, false))
        assertFalse(arrival.awaitingSample(8100))
    }

    @Test fun intermediateSampleKeepsOriginalRetryDeadlineWithoutUnlocking() {
        val arrival = ApproachArrival()
        assertFalse(arrival.sample(1000, near = true, far = false, eligible = true, blocked = true))
        assertFalse(arrival.sample(2000, near = false, far = false, eligible = true, blocked = false))
        assertTrue(arrival.awaitingSample(2000))
        assertFalse(arrival.awaitingSample(16000))
        assertTrue(arrival.sample(16001, near = true, far = false, eligible = true, blocked = false))
        assertFalse(arrival.sample(17001, near = true, far = false, eligible = true, blocked = false))
        assertFalse(arrival.sample(17002, near = true, far = false, eligible = true, blocked = false))
    }

    @Test fun departureOrDisabledUnlockDropsTheRetryAndWaitingIsBounded() {
        val arrival = ApproachArrival()
        assertFalse(arrival.sample(10, true, false, true, true))
        assertFalse(arrival.awaitingSample(20000))
        assertFalse(arrival.sample(20001, false, true, true, false))
        assertFalse(arrival.sample(20002, true, false, true, true))
        assertFalse(arrival.sample(20100, true, false, false, false))
        assertFalse(arrival.awaitingSample(20101))
    }

    @Test fun crossingOnceStartsTheCheckAndBoundarySpikesCannotStartAnother() {
        val arrival = ApproachArrival()
        fun sample(ms: Long, near: Boolean, far: Boolean = false) =
            arrival.sample(ms, near, far, eligible = true, blocked = false)
        assertTrue(sample(0, true))
        assertFalse(arrival.awaitingSample(0))
        assertFalse(sample(250, false))
        assertFalse(sample(800, true))
        assertFalse(sample(1_000, false, far = true))
        arrival.observeRange(1_000, near = false, far = true)
        assertFalse(sample(2_000, true))
        arrival.observeRange(2_000, near = true, far = false)
        assertFalse(sample(2_500, true))
        for (at in 3_000L..8_000L step 1_000L) arrival.observeRange(at, near = false, far = true)
        assertTrue(sample(8_200, true))
        assertFalse(sample(8_400, true))
    }

    @Test fun missingSamplesAndCancellingARetryCannotRearmArrival() {
        val arrival = ApproachArrival()
        fun near(ms: Long) = arrival.sample(ms, true, false, eligible = true, blocked = false)
        assertTrue(near(1_000))
        assertFalse(near(4_000))
        arrival.cancelRetry()
        assertFalse(near(5_000))
        assertFalse(near(6_000))
    }

    @Test fun interruptedCheckNeedsASustainedDisconnectBeforeAnotherAttempt() {
        val arrival = ApproachArrival()
        fun near(ms: Long) = arrival.sample(ms, true, false, eligible = true, blocked = false)
        assertTrue(near(1_000))
        arrival.onAuthenticatedDrop("009", 2_000L, 5_000L)
        arrival.onAuthenticatedLink("009", 3_000L)
        assertFalse(near(4_000))
        arrival.onAuthenticatedDrop("009", 5_000L, 5_000L)
        arrival.onAuthenticatedLink("009", 10_000L)
        assertTrue(near(11_000))
        assertFalse(near(11_200))
    }

    @Test fun aSingleWeakIdleReadingCannotTriggerAWalkAway() {
        val far = SignalDwell(durationMs = 5_000, maxGapMs = 4_500)
        // First idle read in the report was -83 dBm, followed by a smoothed -77 above the -79 threshold.
        assertFalse(far.sample(0, true))
        assertFalse(far.sample(204, false))
        assertFalse(far.sample(408, true))
        assertFalse(far.sample(3_409, true))
        assertFalse(far.sample(6_414, false))
        // Sustained far readings during a real departure can confirm across active and idle cadence.
        assertFalse(far.sample(8_000, true))
        assertFalse(far.sample(11_000, true))
        assertTrue(far.sample(14_000, true))
    }

    @Test fun quietDepartureChecksAgainBeforeTheNextThreeSecondPoll() {
        val arrival = ApproachArrival()
        arrival.onUnlockConfirmed("car", 0)
        // First weak pair from the 009: raw -79, filtered -73 against a -75 dBm lock threshold.
        assertFalse(arrival.observeRange(0, near = false, far = false, probeOnWeakSignal = true))
        var time = arrival.quietReadDelayMs(0)
        assertEquals(500L, time)
        // Edge-far requires 4.0 s sustained at rapid probe cadence.
        repeat(8) {
            assertFalse(arrival.observeRange(time, false, true, probeOnWeakSignal = true))
            val step = arrival.quietReadDelayMs(time)
            assertEquals(500L, step)
            time += step
        }
        assertEquals(4_500L, time)
        assertTrue(arrival.observeRange(time, false, true, probeOnWeakSignal = true))
        arrival.onDeparture()
        assertEquals(3_000L, arrival.quietReadDelayMs(time))
    }

    @Test fun borderlineReadingsStillResetTheDwellAndFastChecksAreBounded() {
        val arrival = ApproachArrival()
        arrival.onUnlockConfirmed("car", 0)
        for (time in 0L..7_000 step 500L) {
            val far = time % 1_000L == 0L
            assertFalse(arrival.observeRange(time, near = false, far = far, probeOnWeakSignal = far))
        }
        assertEquals(3_000L, arrival.quietReadDelayMs(7_000))
        arrival.clearRange() // missing reading or session drop
        assertFalse(arrival.observeRange(10_000, false, true, probeOnWeakSignal = true))
        assertEquals(500L, arrival.quietReadDelayMs(10_000))
        assertFalse(arrival.observeRange(10_500, near = true, far = false))
        assertEquals(3_000L, arrival.quietReadDelayMs(10_500))
    }

    @Test fun anImmediateReturnKeepsTheActionGuardButDoesNotStartAnotherFiveSecondWait() {
        val arrival = ApproachArrival()
        arrival.onUnlockConfirmed("car", 0)
        for (time in 500L..4_500L step 500L) {
            assertFalse(arrival.observeRange(time, false, true, actionCoolingDown = true))
        }
        assertTrue(arrival.observeRange(5_000L, false, true))
    }

    @Test fun departureNeedsFreshFarReadingsEvenAfterTheCooldownExpires() {
        val arrival = ApproachArrival()
        arrival.onUnlockConfirmed("car", 0)
        assertFalse(arrival.observeRange(4_500, false, true, actionCoolingDown = true))
        assertFalse(arrival.observeRange(5_000, true, false))
        assertFalse(arrival.observeRange(5_500, false, true))
        assertFalse(arrival.observeRange(10_500, false, true)) // no readings for five seconds
        arrival.clearRange() // disconnect or failed read
        // Deep-far requires 1.5 s and >= 4 rapid samples; edge-far requires 4.0 s.
        assertFalse(arrival.observeRange(11_000, false, true, deepFar = true))
        assertFalse(arrival.observeRange(11_500, false, true, deepFar = true))
        assertFalse(arrival.observeRange(12_000, false, true, deepFar = true))
        assertTrue(arrival.observeRange(12_500, false, true, deepFar = true))
    }

    @Test fun deepBlipCannotFastTrackEdgeWalkAwayConfirmation() {
        val a = ApproachArrival()
        a.onUnlockConfirmed("009", 0)
        // Single deep -87 reading followed by edge -78 readings must wait the full 4 s edge tier,
        // not inherit the 1.5 s deep-far fast path.
        assertNull(a.read(10_000, -87))
        for (at in 10_500L..13_500L step 500L) assertNull(a.read(at, -78))
        assertEquals(ApproachArrival.Departure("009", false), a.read(14_000, -78))
    }

    @Test fun bluetoothRelockAndInVehicleRetireFastWalkAwayLatch() {
        val a = ApproachArrival()
        a.onUnlockConfirmed("009", 1_000)
        assertTrue(a.unlockedByApproach)
        assertTrue(a.observeBluetoothLockAfterUnlock("009", 10_000))
        assertFalse(a.unlockedByApproach)
        assertFalse(a.canApproach)
        // Departure after the drive now requires a parked-car check (needsReport = true).
        for (at in 20_000L..21_000L step 500L) assertNull(a.read(at, -86))
        assertEquals(ApproachArrival.Departure("009", true), a.read(21_500, -86))
    }

    @Test fun transientApproachFailureWithEvidenceDefersWithoutConsumingArrival() {
        val a = ApproachArrival()
        assertTrue(a.sample(1_000, near = true, far = false, eligible = true, blocked = false, vin = "009"))
        assertFalse(a.permitsUnlock("009", ApproachVehicleCheck.State.STALE, hasApproachEvidence = true))
        assertTrue(a.canApproach)
        assertTrue(a.sample(5_000, near = true, far = false, eligible = true, blocked = false, vin = "009"))
        assertTrue(a.permitsUnlock("009", ApproachVehicleCheck.State.CLOUD_LOCKED, hasApproachEvidence = true))
    }

    @Test fun twoIsolatedFarReadingsCannotCountTheTimeThePhoneWasAsleep() {
        val far = SignalDwell(durationMs = 5_000, maxGapMs = 4_500)
        assertFalse(far.sample(500, true))
        assertFalse(far.sample(20_000, true))
        far.reset()
        assertFalse(far.sample(23_000, true))
    }

    @Test fun confirmedLockWhileAwayAllowsOneReturn() {
        val arrival = ApproachArrival()
        arrival.onUnlockConfirmed("car", 1_000)
        // A lock can be reported while the action guard still suppresses a second command.
        for (ms in 12_000L..14_000L step 200L) {
            assertFalse(arrival.observeRange(ms, near = false, far = true, actionCoolingDown = true))
        }
        arrival.observeRange(14_250, near = false, far = false)
        assertTrue(arrival.onVehicleLocked("car", 14_300, 14_350, manual = false))
        assertFalse(arrival.unlockedByApproach)
        assertFalse(arrival.waitingForDeparture)
        // The initiating button can receive its confirmation after the status observer.
        assertFalse(arrival.onVehicleLocked("car", 11_700, 14_500, manual = true))
        assertTrue(arrival.sample(15_700, true, false, true, false))
        assertFalse(arrival.sample(16_700, true, false, true, false))
        assertFalse(arrival.sample(16_900, true, false, true, false))
    }

    @Test fun deliberateLockAtTheDoorRequiresDepartureEvenIfBluetoothFluctuates() {
        val arrival = ApproachArrival()
        assertTrue(arrival.onVehicleLocked("car", 1_000, 1_000, manual = true))
        fun sample(ms: Long, near: Boolean, far: Boolean): Boolean {
            val result = arrival.sample(ms, near, far, eligible = true, blocked = false)
            arrival.observeRange(ms, near, far)
            return result
        }
        assertFalse(sample(1_100, true, false))
        assertFalse(sample(1_600, false, true))
        assertFalse(sample(1_800, true, false))
        assertFalse(sample(3_000, true, false))
        assertTrue(arrival.waitingForDeparture)
        assertFalse(sample(4_000, false, true))
        assertFalse(sample(7_000, false, true))
        assertFalse(sample(9_000, false, true))
        assertFalse(arrival.waitingForDeparture)
        assertTrue(sample(9_500, true, false))
        assertFalse(sample(10_500, true, false))
    }

    @Test fun oldReportsOtherVehiclesAndAnOrdinaryLockedBaselineDoNotEndAnApproach() {
        val arrival = ApproachArrival()
        assertFalse(arrival.onVehicleLocked("car", 500, 500, manual = false))
        arrival.onUnlockConfirmed("car", 1_000)
        assertFalse(arrival.onVehicleLocked("other", 1_500, 1_500, manual = false))
        assertFalse(arrival.onVehicleLocked("car", 950, 1_500, manual = false))
        assertTrue(arrival.unlockedByApproach)
        assertTrue(arrival.onVehicleLocked("car", 1_500, 1_600, manual = false))
        assertFalse(arrival.unlockedByApproach)
        assertTrue(arrival.waitingForDeparture)
    }

    @Test fun staleFarEvidenceCannotRearmAtALaterLock() {
        val arrival = ApproachArrival()
        arrival.onUnlockConfirmed("car", 500)
        arrival.observeRange(1_000, false, true)
        arrival.observeRange(2_100, false, true)
        assertTrue(arrival.onVehicleLocked("car", 12_000, 12_100, manual = false))
        assertTrue(arrival.waitingForDeparture)
    }

    @Test fun resumingFarAfterLongStillIdleClearsDepartureHoldWithoutFiveSecondsOfWalking() {
        val arrival = ApproachArrival()
        assertFalse(arrival.permitsUnlock("009", ApproachVehicleCheck.State.NO_APPROACH))
        assertFalse(arrival.canApproach)
        // Phone goes STILL for 38 s while far away, then wakes at -83 -> -82 dBm.
        arrival.onResumedAfterIdle(38_000L)
        arrival.observeRange(40_000L, near = false, far = true)
        assertFalse(arrival.canApproach) // Single far sample is not enough
        arrival.observeRange(41_000L, near = false, far = true)
        assertTrue(arrival.canApproach)
        assertTrue(arrival.sample(44_000L, near = true, far = false, eligible = true, blocked = false))
    }

    @Test fun shortStillIdleOrWakingNearDoesNotShortenDepartureHold() {
        val shortIdle = ApproachArrival()
        assertFalse(shortIdle.permitsUnlock("009", ApproachVehicleCheck.State.NO_APPROACH))
        shortIdle.onResumedAfterIdle(4_999L)
        shortIdle.observeRange(10_000L, near = false, far = true)
        shortIdle.observeRange(12_000L, near = false, far = true)
        assertFalse(shortIdle.canApproach)

        val wokeInside = ApproachArrival()
        assertFalse(wokeInside.permitsUnlock("009", ApproachVehicleCheck.State.NO_APPROACH))
        wokeInside.onResumedAfterIdle(38_000L)
        wokeInside.observeRange(40_000L, near = true, far = false)
        wokeInside.observeRange(41_000L, near = false, far = true)
        wokeInside.observeRange(42_500L, near = false, far = true)
        assertFalse(wokeInside.canApproach)
    }

    @Test fun idleRearmShortcutCannotTriggerConnectedWalkAwayLockBeforeDwell() {
        val arrival = ApproachArrival()
        arrival.onTripFromHome("009", 0L)
        // Prime rangeVin before going idle so the first post-idle call doesn't clearRange() on vin change.
        assertNull(arrival.connectedDeparture(1_000L, "009", near = true, far = false, rawFar = false, cooling = false, lockEnabled = true))
        arrival.onResumedAfterIdle(10_000L)
        // Feed far samples 400 ms apart (within the 900 ms walk-away gap):
        // at 1.2 s, idle rearm clears the approach hold (canApproach == true) but MUST NOT return a Departure.
        for (t in listOf(20_000L, 20_400L, 20_800L, 21_200L)) {
            assertNull(arrival.connectedDeparture(t, "009", near = false, far = true, rawFar = true, cooling = false, lockEnabled = true))
        }
        assertTrue(arrival.canApproach)
        // Continuing past the full 4 s edge walk-away dwell confirms the real departure.
        var departure: ApproachArrival.Departure? = null
        for (t in listOf(21_600L, 22_000L, 22_400L, 22_800L, 23_200L, 23_600L, 24_000L)) {
            departure = arrival.connectedDeparture(t, "009", near = false, far = true, rawFar = true, cooling = false, lockEnabled = true)
            if (t < 24_000L) assertNull("Must not fire walk-away before 4 s edge dwell at t=$t", departure)
        }
        assertEquals(ApproachArrival.Departure("009", needsReport = true), departure)
    }
}
