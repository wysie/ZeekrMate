package com.openzeekr.app.ble

import java.security.GeneralSecurityException

/**
 * A scan filter is only a wake-up hint. Check the complete Zeekr manufacturer packet against
 * the provisioned VIN before treating a device as present or handing it to Android for connection.
 * This identifies a candidate. Only the authenticated digital-key session can authorise controls.
 */
internal object DkAdvertisement {
    const val COMPANY_ID = 0x06FE

    // Android's getManufacturerSpecificData(companyId) strips the two company bytes.
    private const val DATA_LENGTH = 18
    private const val VIN_SUFFIX_OFFSET = 4
    private const val TAG_OFFSET = 6
    private const val RANDOM_OFFSET = 10

    /** Narrow the offloaded scan before Android assigns a limited hardware match slot. */
    fun filter(vin: String): Pair<ByteArray, ByteArray> {
        require(vin.length == 17)
        val data = ByteArray(VIN_SUFFIX_OFFSET + 2)
        val mask = ByteArray(data.size)
        for (i in 0..1) {
            data[VIN_SUFFIX_OFFSET + i] = vin[15 + i].code.toByte()
            mask[VIN_SUFFIX_OFFSET + i] = -1
        }
        return data to mask
    }

    fun match(vin: String, manufacturerData: (Int) -> ByteArray?): ByteArray? {
        val data = manufacturerData(COMPANY_ID)
        if (vin.length != 17 || data == null || data.size != DATA_LENGTH) return null
        if (data[VIN_SUFFIX_OFFSET] != vin[15].code.toByte() ||
            data[VIN_SUFFIX_OFFSET + 1] != vin[16].code.toByte()) return null

        // The last two characters alone collide frequently. Check the rotating four-byte
        // identifier using the full VIN, as in the Zeekr 1.6.x digital-key scanner.
        val random = data.copyOfRange(RANDOM_OFFSET, DATA_LENGTH)
        val key = random + ByteArray(random.size) { random[it].toInt().inv().toByte() }
        val encrypted = try {
            DkCrypto.aesCbcEncryptPkcs7(key, DkCrypto.CBC_IV, vin.toByteArray(Charsets.US_ASCII))
        } catch (_: GeneralSecurityException) {
            return null
        }
        for (i in 0 until 4) if (data[TAG_OFFSET + i] != encrypted[3 + i]) return null
        return random
    }
}
