package com.openzeekr.app.remote

import com.openzeekr.app.ble.ControlResult
import com.openzeekr.app.ble.DkLockController
import com.openzeekr.app.ble.DkSession
import com.openzeekr.app.net.model.RemoteControlResponse
import com.openzeekr.app.util.Logx
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VehicleControlTest {
    @Test fun routeTraceShowsFallbackOnlyWhenAttemptedAndLoggingEnabled() = runBlocking {
        val vin = "private-car"
        var selected = vin
        val key = RecordingKey(vin) { ControlResult.NO_RESPONSE }
        val control = VehicleControl(key, { _, _, _ -> CallResult.Ok(RemoteControlResponse()) }) { selected }
        val previous = Logx.isBleEnabled
        try {
            Logx.setBle(false)
            Logx.clear()
            control.send(Command.LOCK)
            assertEquals("", Logx.dump())
            Logx.setBle(true)
            control.send(Command.LOCK)
            val logs = Logx.dump()
            assertTrue(vin !in logs)
            assertEquals(listOf("bluetooth", "cloud"), logs.lines()
                .filter { "event=COMMAND_ROUTE action=LOCK " in it }.map { it.substringAfter("transport=") })

            Logx.clear()
            val changed = RecordingKey(vin) { selected = "other"; ControlResult.NO_RESPONSE }
            VehicleControl(changed, { _, _, _ -> error("Unexpected cloud request") }) { selected }.send(Command.LOCK)
            assertTrue("transport=bluetooth" in Logx.dump())
            assertTrue("cloud" !in Logx.dump())
        } finally {
            Logx.setBle(previous)
            Logx.clear()
        }
    }

    @Test
    fun connectedKeyForAnotherVehicleSkipsBluetooth() = runBlocking {
        val ble = RecordingKey("first")
        val cloudVins = mutableListOf<String>()
        val control = VehicleControl(ble, { _, _, vehicle ->
            cloudVins.add(vehicle.vin)
            CallResult.Ok(RemoteControlResponse())
        }) { "second" }

        control.send(Command.LOCK)

        assertTrue(ble.requestedVins.isEmpty())
        assertEquals(listOf("second"), cloudVins)
    }

    @Test
    fun connectedKeyForTheSelectedVehicleReceivesTheCommand() = runBlocking {
        val ble = RecordingKey("first")
        val control = VehicleControl(ble, { _, _, _ -> error("Unexpected cloud request") }) { "first" }

        assertTrue(control.send(Command.LOCK) is CallResult.Ok)
        assertEquals(listOf("first"), ble.requestedVins)
    }

    @Test
    fun switchingVehiclesDuringBluetoothStopsTheCloudFallback() = runBlocking {
        var selectedVin = "first"
        val ble = RecordingKey("first") {
            selectedVin = "second"
            ControlResult.NO_RESPONSE
        }
        val control = VehicleControl(ble, { _, _, _ -> error("Unexpected cloud request") }) { selectedVin }

        assertTrue(control.send(Command.LOCK) is CallResult.Err)
        assertEquals(listOf("first"), ble.requestedVins)
    }

    @Test fun lockAndUnlockKeepTheirOriginalVinAfterReconnecting() = runBlocking {
        for (locking in listOf(true, false)) {
            var reconnected = false
            val key = RecordingKey("first") { if (reconnected) ControlResult.CONFIRMED else ControlResult.NO_RESPONSE }
            val controller = DkLockController(key) { reconnected = true; true }
            assertTrue(if (locking) controller.lock("first") else controller.unlock("first"))
            assertEquals(listOf("first", "first"), key.requestedVins)
        }
    }

    private class RecordingKey(
        override val establishedVin: String,
        private val result: () -> ControlResult = { ControlResult.CONFIRMED },
    ) : DkSession {
        override val isEstablished = true
        val requestedVins = mutableListOf<String?>()

        override suspend fun control(ctrl: Byte, timeoutMs: Long, expectedVin: String?): ControlResult {
            requestedVins.add(expectedVin)
            return result()
        }

        override suspend fun establish() = Unit
        override suspend fun sendFrame(cmd: Int, payload: ByteArray) = false
        override suspend fun awaitVehicleActivity(timeoutMs: Long) = false
        override fun answerChallenge(randX: Int, randY: Int) = ByteArray(0)
        override fun onInbound(handler: (cmd: Int, payload: ByteArray) -> Unit) = Unit
        override fun close() = Unit
    }
}
