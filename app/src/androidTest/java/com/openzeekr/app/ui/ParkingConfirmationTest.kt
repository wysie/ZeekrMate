package com.openzeekr.app.ui

import com.openzeekr.app.ble.DkOpcodes
import com.openzeekr.app.ble.DkProtocol
import com.openzeekr.app.ble.DkSession
import com.openzeekr.app.ble.rpa.RpaConst
import com.openzeekr.app.ble.rpa.RpaController
import com.openzeekr.app.ble.rpa.RpaController.Phase
import com.openzeekr.app.ble.rpa.RpaReq
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class ParkingConfirmationTest {
    private class TestSession : DkSession {
        override val isEstablished = true
        override val establishedAtMs = 1L
        lateinit var emit: (Int, ByteArray) -> Unit
        val writes = mutableListOf<Byte>()
        var pauseResult: CompletableDeferred<Boolean>? = null
        var stopAccepted = true
        override suspend fun sendFrame(cmd: Int, payload: ByteArray): Boolean {
            writes.add(payload[0])
            if (payload[0] == RpaReq.CMD_RPA_STOP) return stopAccepted
            return if (payload[0] == RpaReq.CMD_RPA_PAUSE) pauseResult?.await() ?: true else true
        }
        override fun onInbound(handler: (Int, ByteArray) -> Unit) { emit = handler }
        override suspend fun establish() = Unit
        override suspend fun awaitVehicleActivity(timeoutMs: Long) = false
        override fun answerChallenge(randX: Int, randY: Int): ByteArray = error("Unexpected challenge")
        override fun close() = Unit
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val session = TestSession()
    private val controller = RpaController(session, scope)
    @After fun tearDown() { scope.cancel() }

    private fun offer(length: Int, valid: Int, mode: Int) {
        val payload = ByteArray(length)
        val index = if (length == 61) 57 else 59
        if (index + 1 < length) {
            payload[index] = valid.toByte()
            payload[index + 1] = mode.toByte()
        }
        session.emit(DkOpcodes.CMD_V2A_RPA_SYNC, payload)
    }

    @Test fun readyRequiresAnEligibleOfferFromThisSession() {
        offer(61, 1, RpaConst.MODE_RPA)
        assertEquals(Phase.IDLE, controller.state.value.phase)
        controller.begin()
        for (length in listOf(0, 2, 60, 62, 64)) offer(length, 1, RpaConst.MODE_RPA)
        offer(61, 0, RpaConst.MODE_RPA)
        offer(63, 1, 0)
        offer(63, 1, 99)
        assertEquals(Phase.CONNECTING, controller.state.value.phase)
        controller.startParkIn()
        controller.holdMove(true)
        assertEquals(listOf(RpaReq.CMD_RPA_REQ_MODE), session.writes)
        offer(63, 1, RpaConst.MODE_RSPA)
        assertEquals(Phase.READY, controller.state.value.phase)
        assertTrue(controller.state.value.offersMove)
        controller.startParkIn()
        assertEquals(listOf(RpaReq.CMD_RPA_REQ_MODE), session.writes)
        offer(63, 1, 0)
        assertNull(controller.state.value.mode)
        controller.startParkIn()
        assertEquals(listOf(RpaReq.CMD_RPA_REQ_MODE), session.writes)
    }

    @Test fun successfulWritesWaitForVehicleFeedbackAndPreserveParkOutDirection() {
        controller.begin()
        offer(61, 1, RpaConst.MODE_RPA_OUT)
        controller.continueParking()
        assertEquals(Phase.READY, controller.state.value.phase)
        val out = byteArrayOf(RpaConst.RPA_PARKING_OUT, 0)
        session.emit(DkOpcodes.CMD_V2A_RPA_STATUS, out)
        controller.continueParking()
        assertEquals(Phase.PARKING_OUT, controller.state.value.phase)
        controller.pause()
        session.emit(DkOpcodes.CMD_V2A_RPA_STATUS, out)
        assertTrue(controller.state.value.message.orEmpty().contains("confirm pause"))
        session.emit(DkOpcodes.CMD_V2A_RPA_STATUS, byteArrayOf(RpaConst.RPA_SUSPEND, 0))
        assertEquals(Phase.PAUSED, controller.state.value.phase)
        assertNull(controller.state.value.message)
    }

    @Test fun startingWaitsForVehicleFeedbackAndDoesNotRepeatTheWrite() {
        controller.begin()
        offer(61, 1, RpaConst.MODE_RPA)
        controller.startParkIn()
        assertTrue(controller.state.value.message.orEmpty().contains("confirm the maneuver"))
        session.emit(DkOpcodes.CMD_V2A_RPA_STATUS, byteArrayOf(RpaConst.RPA_PREPARED, 0))
        controller.startParkIn()
        assertEquals(1, session.writes.count { it == RpaReq.CMD_RPA_START_PARKING_IN })
        assertEquals(Phase.READY, controller.state.value.phase)
        session.emit(DkOpcodes.CMD_V2A_RPA_STATUS, byteArrayOf(RpaConst.RPA_PARKING_IN, 0))
        assertEquals(Phase.PARKING_IN, controller.state.value.phase)
        assertNull(controller.state.value.message)
    }

    @Test fun repeatedRunningReportsDoNotHideAnUnconfirmedPause() = kotlinx.coroutines.runBlocking {
        controller.begin()
        offer(61, 1, RpaConst.MODE_RPA)
        val active = byteArrayOf(RpaConst.RPA_PARKING_IN, 0)
        session.emit(DkOpcodes.CMD_V2A_RPA_STATUS, active)
        controller.pause()
        repeat(6) {
            kotlinx.coroutines.delay(900)
            offer(61, 1, RpaConst.MODE_RPA)
            session.emit(DkOpcodes.CMD_V2A_RPA_STATUS, active)
        }
        assertEquals(Phase.PARKING_IN, controller.state.value.phase)
        assertTrue(controller.state.value.message.orEmpty().contains("hasn’t confirmed"))
        session.emit(DkOpcodes.CMD_V2A_RPA_STATUS, byteArrayOf(RpaConst.RPA_SUSPEND, 0))
        assertEquals(Phase.PAUSED, controller.state.value.phase)
        assertNull(controller.state.value.message)
    }

    @Test fun silenceExpiresTheManeuverEvenIfTheSessionIsStillConnected() = kotlinx.coroutines.runBlocking {
        controller.begin()
        offer(61, 1, RpaConst.MODE_RPA)
        kotlinx.coroutines.withTimeout(8_000) { controller.state.first { it.phase == Phase.UNCONFIRMED } }
        assertNull(controller.state.value.mode)
        val before = session.writes.toList()
        controller.startParkIn()
        assertEquals(before, session.writes)
        session.emit(DkOpcodes.CMD_V2A_RPA_STATUS, byteArrayOf(RpaConst.RPA_PREPARED, 0))
        controller.startParkIn()
        assertEquals(before, session.writes)
        offer(61, 1, RpaConst.MODE_RPA)
        assertEquals(Phase.READY, controller.state.value.phase)
        assertEquals(before, session.writes)
    }

    @Test fun onlyVehicleStatusConfirmsPause() {
        controller.begin()
        offer(61, 1, RpaConst.MODE_RPA)
        val active = byteArrayOf(RpaConst.RPA_PARKING_IN, 0)
        val suspended = byteArrayOf(RpaConst.RPA_SUSPEND, 0)
        session.emit(DkOpcodes.CMD_V2A_RPA_STATUS, active)
        session.pauseResult = CompletableDeferred(false)
        controller.pause()
        assertEquals(Phase.PARKING_IN, controller.state.value.phase)
        assertTrue(controller.state.value.message!!.contains("couldn’t send"))
        session.pauseResult = null
        controller.pause()
        session.emit(DkProtocol.CMD_V2A_RPA_SYNC2, suspended)
        session.emit(DkOpcodes.CMD_V2A_RPA_STATUS, suspended.copyOf(1))
        offer(61, 1, RpaConst.MODE_RPA)
        assertEquals(Phase.PARKING_IN, controller.state.value.phase)
        session.emit(DkOpcodes.CMD_V2A_RPA_STATUS, suspended)
        assertEquals(Phase.PAUSED, controller.state.value.phase)
        assertNull(controller.state.value.message)
        session.emit(DkOpcodes.CMD_V2A_RPA_STATUS, active)
        val callback = CompletableDeferred<Boolean>()
        session.pauseResult = callback
        controller.pause()
        session.emit(DkOpcodes.CMD_V2A_RPA_STATUS, suspended)
        callback.complete(true)
        assertEquals(Phase.PAUSED, controller.state.value.phase)
        assertNull(controller.state.value.message)
        session.stopAccepted = false
        controller.stop()
        assertEquals(Phase.STOPPING, controller.state.value.phase)
        assertTrue(controller.state.value.message!!.contains("Couldn’t send Stop"))
        session.stopAccepted = true
        controller.stop()
        offer(61, 1, RpaConst.MODE_RPA)
        assertNull(controller.state.value.mode)
        session.emit(DkOpcodes.CMD_V2A_RPA_STATUS, byteArrayOf(RpaConst.RPA_OFF, 0))
        assertEquals(Phase.IDLE, controller.state.value.phase)
    }
}
