package com.openzeekr.app.ble

import java.security.GeneralSecurityException

/** One search, counted under the radio lock. Never retain device identifiers or packet bytes. */
internal class DiscoveryStats(val trigger: String) {
    var missing = 0
    var incomplete = 0
    var otherVehicle = 0
    var invalidTag = 0
    var checkFailed = 0
    var matched = 0

    fun summary(): String {
        val total = missing + incomplete + otherVehicle + invalidTag + checkFailed + matched
        return "scan=$trigger results=$total missing=$missing incomplete=$incomplete " +
            "otherVehicle=$otherVehicle invalidTag=$invalidTag checkFailed=$checkFailed matched=$matched"
    }
}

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

    fun match(vin: String, stats: DiscoveryStats, manufacturerData: (Int) -> ByteArray?): ByteArray? {
        val data = manufacturerData(COMPANY_ID)
        if (data == null) {
            stats.missing++
            return null
        }
        if (vin.length != 17 || data.size != DATA_LENGTH) {
            stats.incomplete++
            return null
        }
        if (data[VIN_SUFFIX_OFFSET] != vin[15].code.toByte() ||
            data[VIN_SUFFIX_OFFSET + 1] != vin[16].code.toByte()) {
            stats.otherVehicle++
            return null
        }

        // Zeekr's scanner calls CipherEngine.symmEncrypt(data, key, iv, mode).
        // Its CBC wrapper takes the first 16 bytes of the VIN as the key. DkCrypto
        // takes the key first. The final VIN character is checked in the suffix above.
        val random = data.copyOfRange(RANDOM_OFFSET, DATA_LENGTH)
        val block = random + ByteArray(random.size) { random[it].toInt().inv().toByte() }
        val encrypted = try {
            DkCrypto.aesCbcEncryptPkcs7(
                key16 = vin.toByteArray(Charsets.US_ASCII).copyOf(16),
                iv16 = DkCrypto.CBC_IV,
                plaintext = block,
            )
        } catch (_: GeneralSecurityException) {
            stats.checkFailed++
            return null
        }
        for (i in 0 until 4) if (data[TAG_OFFSET + i] != encrypted[3 + i]) {
            stats.invalidTag++
            return null
        }
        stats.matched++
        return random
    }
}
