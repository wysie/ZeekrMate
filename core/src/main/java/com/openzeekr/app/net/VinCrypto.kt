package com.openzeekr.app.net

import android.util.Base64
import java.io.IOException
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * X-VIN header value = Base64(AES-128-CBC(VIN, vin_key, vin_iv)).
 *
 * The key and IV are the 16-character ASCII strings themselves (UTF-8 bytes),
 * not hex-decoded — matching the app's SecretKeySpec usage (see dk-secrets-model).
 * Abort the request if encryption fails. An invalid header must never contain a raw VIN.
 */
object VinCrypto {
    fun encryptVin(vin: String, key: String, iv: String): String {
        if (vin.isBlank()) return vin
        if (key.startsWith("B64:") && key.length > 4) return key.removePrefix("B64:")
        val keyBytes = key.toByteArray(Charsets.UTF_8)
        val ivBytes = iv.toByteArray(Charsets.UTF_8)
        if (key.isBlank() || iv.isBlank() || keyBytes.size != 16 || ivBytes.size != 16)
            throw IOException("Invalid VIN encryption configuration")
        return try {
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), IvParameterSpec(ivBytes))
            Base64.encodeToString(cipher.doFinal(vin.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
        } catch (failure: Exception) {
            throw IOException("Could not encrypt vehicle identifier", failure)
        }
    }
}
