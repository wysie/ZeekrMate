package com.openzeekr.app.config

import java.io.IOException
import java.security.GeneralSecurityException
import javax.crypto.AEADBadTagException
import org.junit.Assert.*
import org.junit.Test

class SecurePreferencesTest {
    @Test fun distinguishCorruptKeysetsFromTemporaryProviderFailures() {
        assertTrue(SecurePreferences.isUnrecoverableKey(GeneralSecurityException("cannot decrypt keyset", IOException("bad bytes"))))
        assertFalse(SecurePreferences.isUnrecoverableKey(GeneralSecurityException("decryption failed", java.security.KeyStoreException("temporarily unavailable"))))
        assertTrue(SecurePreferences.isUnrecoverableKey(java.security.KeyStoreException("Invalid key blob")))
        assertTrue(SecurePreferences.isUnrecoverableKey(java.security.InvalidKeyException("key permanently invalidated")))
        assertTrue(SecurePreferences.isUnrecoverableKey(java.security.UnrecoverableKeyException("cannot decrypt")))
        assertFalse(SecurePreferences.isUnrecoverableKey(java.security.UnrecoverableKeyException("service unavailable")))
        assertFalse(SecurePreferences.isUnrecoverableKey(IllegalArgumentException("invalid settings")))
        assertFalse(SecurePreferences.isUnrecoverableKey(java.security.InvalidKeyException("unknown error")))
    }

    @Test fun transientFailuresKeepTheOriginalStore() {
        assertFalse(SecurePreferences.isUnrecoverableKey(IOException("service unavailable")))
        assertFalse(SecurePreferences.isUnrecoverableKey(GeneralSecurityException("temporarily locked")))
        assertFalse(SecurePreferences.isUnrecoverableKey(GeneralSecurityException("decryption failed",
            android.security.keystore.UserNotAuthenticatedException())))
        assertTrue(SecurePreferences.isUnrecoverableKey(SecurityException("cannot open", AEADBadTagException())))
    }
}
