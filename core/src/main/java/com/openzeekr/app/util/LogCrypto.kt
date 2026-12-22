package com.openzeekr.app.util

import com.openzeekr.core.BuildConfig
import java.util.Base64
import java.io.ByteArrayOutputStream
import java.security.KeyFactory
import java.security.SecureRandom
import java.security.spec.MGF1ParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource
import javax.crypto.spec.SecretKeySpec

/** Encrypt copied and shared diagnostics for the ZeekrMate maintainer.
 * Wire format: ZM, version, 2-byte big-endian wrapped key length, wrapped key, 12-byte IV,
 * then AES-256-GCM ciphertext and its 16-byte authentication tag. See scripts/decrypt_log.py.
 */
object LogCrypto {
    /**
     * Encrypt [plaintext] to a base64 blob, or return null on ANY failure. Callers MUST treat
     * null as "copy nothing" - never fall back to copying the plaintext log.
     */
    fun encryptToBase64(plaintext: String): String? = runCatching {
        val pub = KeyFactory.getInstance("RSA")
            .generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(BuildConfig.LOG_PUBLIC_KEY_B64)))

        val rng = SecureRandom()
        val aesKey = ByteArray(32).also { rng.nextBytes(it) }
        try {
            val iv = ByteArray(12).also { rng.nextBytes(it) }

            val gcm = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.ENCRYPT_MODE, SecretKeySpec(aesKey, "AES"), GCMParameterSpec(128, iv))
            }
            val ciphertext = gcm.doFinal(plaintext.toByteArray(Charsets.UTF_8))

            // Pin BOTH the OAEP digest and the MGF1 digest to SHA-256 (some providers otherwise
            // default MGF1 to SHA-1), so the Python decryptor interops exactly.
            val oaep = OAEPParameterSpec(
                "SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT,
            )
            val rsa = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding").apply {
                init(Cipher.ENCRYPT_MODE, pub, oaep)
            }
            val wrappedKey = rsa.doFinal(aesKey)

            val out = ByteArrayOutputStream()
            out.write('Z'.code)
            out.write('M'.code)
            out.write(1)
            out.write((wrappedKey.size ushr 8) and 0xFF)
            out.write(wrappedKey.size and 0xFF)
            out.write(wrappedKey)
            out.write(iv)
            out.write(ciphertext)
            Base64.getEncoder().encodeToString(out.toByteArray())
        } finally {
            aesKey.fill(0)
        }
    }.getOrNull()
}
