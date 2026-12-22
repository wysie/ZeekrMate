package com.openzeekr.app.ble

import com.openzeekr.app.config.ConfigStore
import com.openzeekr.app.config.SecretsConfig
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.mockito.Mockito.*

class ExpiredSignOutTest {
    @Test fun onlyConfirmedExpiredSignOutAllowsLocalWipeWithoutRevocation() = runBlocking {
        val config = mock(ConfigStore::class.java)
        val key = mock(DkCredential::class.java)
        val identity = mock(DkIdentity::class.java)
        val radio = mock(DkBleManager::class.java)
        val transport = mock(okhttp3.Call.Factory::class.java)
        doReturn(SecretsConfig(userId = "owner", vin = "car")).`when`(config).current()
        doReturn("local-id").`when`(key).dkId
        doReturn("cloud-id").`when`(key).cloudDkId
        doReturn(key).`when`(identity).credential()
        val provisioning = DkProvisioning(config, identity, radio, transport)
        assertTrue(provisioning.removeKey().isFailure)
        verify(identity, never()).wipeAll()
        assertEquals("local-id", provisioning.removeKey(expiredSignOut = true).getOrThrow())
        verify(identity).wipeAll()
        verify(radio).clearCredential()
        verifyNoInteractions(transport)
    }
}
