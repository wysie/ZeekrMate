package com.openzeekr.app.config

import android.content.Context
import android.content.SharedPreferences
import android.os.UserManager
import android.security.keystore.UserNotAuthenticatedException
import android.security.keystore.KeyPermanentlyInvalidatedException
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.security.GeneralSecurityException
import java.util.UUID
import javax.crypto.AEADBadTagException

/** Keep the old encrypted file intact. A locked phone or transient keystore error must never reset it. */
object SecurePreferences {
    private const val METADATA = "zeekrmate_storage_recovery"

    @Synchronized
    internal fun <T> open(context: Context, file: String, onRecovered: (T) -> Unit = {}, read: (SharedPreferences) -> T): T {
        val metadata = context.getSharedPreferences(METADATA, Context.MODE_PRIVATE)
        val generation = metadata.getString(file, null)
        fun load(id: String?): T {
            val name = if (id == null) file else "${file}_$id"
            val alias = if (id == null) MasterKey.DEFAULT_MASTER_KEY_ALIAS else name
            val key = MasterKey.Builder(context, alias).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
            return read(EncryptedSharedPreferences.create(context, name, key,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM))
        }
        return try {
            load(generation)
        } catch (failure: Exception) {
            if (!context.getSystemService(UserManager::class.java).isUserUnlocked ||
                !isUnrecoverableKey(failure)) throw failure
            val next = UUID.randomUUID().toString()
            val recovered = load(next).also(onRecovered)
            check(metadata.edit().putString(file, next).putBoolean("notice", true).commit()) {
                "Could not save the protected storage recovery"
            }
            recovered
        }
    }

    internal fun isUnrecoverableKey(error: Throwable): Boolean {
        val causes = generateSequence(error) { it.cause }.toList()
        if (causes.any { it is UserNotAuthenticatedException }) return false
        return causes.any {
            it is AEADBadTagException || it is KeyPermanentlyInvalidatedException ||
                (it is GeneralSecurityException && it.message == "decryption failed" && it.cause == null)
        }
    }

    fun needsNotice(context: Context) =
        context.getSharedPreferences(METADATA, Context.MODE_PRIVATE).getBoolean("notice", false)

    fun acknowledge(context: Context) {
        context.getSharedPreferences(METADATA, Context.MODE_PRIVATE).edit().remove("notice").apply()
    }
}
