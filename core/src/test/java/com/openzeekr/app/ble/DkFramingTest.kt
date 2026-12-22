package com.openzeekr.app.ble

import org.junit.Assert.*
import org.junit.Test
import org.mockito.Mockito.mock
import java.security.PrivateKey

class DkFramingTest {
    private val x = "ZEEBX123456789012"
    private val other = "ZEEEF123456789012"

    @Test fun onlyAFullBxVinSelectsVersionSix() {
        assertEquals(6, DkProtocol.versionForVin(x).toInt())
        assertEquals(6, DkProtocol.versionForVin(x.lowercase()).toInt())
        for (vin in listOf(null, "", "ZEEBX", other, "BX123456789012345")) {
            assertEquals(3, DkProtocol.versionForVin(vin).toInt())
        }
    }

    @Test fun shortConfirmationOmitsOnlyCalibration() {
        val key = DkCredential("12345678", "key", other, "0011223344556677",
            byteArrayOf(), mock(PrivateKey::class.java), byteArrayOf(), byteArrayOf(), byteArrayOf())
        val session = RealDkSession(mock(DkTransport::class.java), { key })
        val full = session.buildConfirmCodeNew(key, ByteArray(8), 0)
        val short = session.buildConfirmCodeNew(key.copy(vin = x), ByteArray(8), 0)
        assertEquals(43, full.size)
        assertEquals(27, short.size)
        assertArrayEquals(full.copyOfRange(6, 27), short.copyOfRange(6, 27))
    }

    @Test fun damagedFragmentsDoNotPoisonTheNextFrame() {
        val receiver = DkReassembler()
        val bytes = DkFrame(0x111, 1, ByteArray(20)).encode()
        assertNull(receiver.feed(bytes + 0.toByte()))
        assertNull(receiver.feed(byteArrayOf(DkProtocol.MAGIC, DkProtocol.VER_ZEEKR, 0, 1)))
        assertNull(receiver.feed(bytes.copyOf(6)))
        assertNull(receiver.feed(ByteArray(65536)))
        assertNull(receiver.feed(bytes.copyOf(6)))
        assertNull(receiver.feed(ByteArray(4)))
        assertArrayEquals(bytes, receiver.feed(bytes))
    }

    @Test fun xStatusAndCertificateCanUseDifferentVersionsOnOneLink() {
        val reassembler = DkReassembler()
        for ((cmd, ver) in listOf(0x102 to 6, 0x104 to 2, 0x111 to 3)) {
            val frame = DkFrame(cmd, 1, ByteArray(820) { it.toByte() })
            val bytes = frame.encode(ver.toByte())
            assertEquals(ver, bytes[1].toInt())
            val chunks = DkFragmenter.split(bytes, DkProtocol.X_MAX_CHUNK)
            assertTrue(chunks.all { it.size <= 244 })
            val result = chunks.mapNotNull { reassembler.feed(it, zeekrX = true) }.single()
            assertEquals(frame, DkFrame.decode(result))
            if (ver != 3) assertNull(reassembler.feed(bytes))
            else assertArrayEquals(frame.encode(), reassembler.feed(bytes))
        }
        assertNull(reassembler.feed(DkFrame(0x102, 1, byteArrayOf()).encode(9), zeekrX = true))
    }
}
