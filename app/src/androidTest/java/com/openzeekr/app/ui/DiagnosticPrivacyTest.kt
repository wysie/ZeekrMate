package com.openzeekr.app.ui

import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import com.openzeekr.app.ble.DkTransport
import com.openzeekr.app.ble.RealDkSession
import com.openzeekr.app.util.Logx
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class DiagnosticPrivacyTest {
    @Test fun digitalKeyMetadataStaysInOptInBufferAndOutOfSystemLogs() {
        val marker = UUID.randomUUID().toString()
        val payload = "fixture-data-$marker".toByteArray()
        val payloadHex = payload.joinToString("") { "%02x".format(it) }
        lateinit var inbound: (Int, ByteArray) -> Unit
        val transport = object : DkTransport {
            override fun broadcastRnd(): ByteArray? = null
            override suspend fun write(cmd: Int, framed: ByteArray) = false
            override fun onInbound(handler: (Int, ByteArray) -> Unit) { inbound = handler }
            override fun close() = Unit
        }
        val session = RealDkSession(transport, { null })
        val tag = "diagnostic-" + marker.take(8)
        val frames = "<- 0x0000 ${payload.size} bytes"
        val wasHttp = Logx.isHttpEnabled
        val wasBle = Logx.isBleEnabled
        try {
            Logx.setHttp(true)
            Logx.setBle(false)
            Logx.d("http", "$tag begin")
            inbound(0, payload)
            Logx.d("http", "$tag enable")
            Logx.setBle(true)
            inbound(0, payload)
            Logx.d("http", "$tag end")
            val descriptor = InstrumentationRegistry.getInstrumentation().uiAutomation
                .executeShellCommand("logcat -d -s openzeekr:D")
            val logcat = ParcelFileDescriptor.AutoCloseInputStream(descriptor).bufferedReader().use { it.readText() }
            assertFalse(logcat.contains(tag))
            assertFalse(logcat.contains(payloadHex, ignoreCase = true))
            assertFalse(logcat.contains(String(payload)))
            val log = Logx.dump()
            run {
                assertTrue(log.contains("$tag end"))
                val trace = log.substringAfter("$tag begin").substringBefore("$tag end")
                assertFalse(trace.substringBefore("$tag enable").contains(frames))
                assertTrue(trace.substringAfter("$tag enable").contains(frames))
                assertFalse(trace.contains(payloadHex, ignoreCase = true))
                assertFalse(trace.contains(String(payload)))
            }
        } finally {
            session.close()
            Logx.setBle(wasBle)
            Logx.setHttp(wasHttp)
        }
    }
}
