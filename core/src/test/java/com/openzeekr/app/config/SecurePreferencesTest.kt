package com.openzeekr.app.config

import java.io.IOException
import java.security.GeneralSecurityException
import javax.crypto.AEADBadTagException
import org.junit.Assert.*
import org.junit.Test

class SecurePreferencesTest {
    @Test fun transientFailuresKeepTheOriginalStore() {
        assertFalse(SecurePreferences.isUnrecoverableKey(IOException("service unavailable")))
        assertFalse(SecurePreferences.isUnrecoverableKey(GeneralSecurityException("temporarily locked")))
        assertFalse(SecurePreferences.isUnrecoverableKey(GeneralSecurityException("decryption failed",
            android.security.keystore.UserNotAuthenticatedException())))
        assertTrue(SecurePreferences.isUnrecoverableKey(SecurityException("cannot open", AEADBadTagException())))
    }
}
