package com.openzeekr.app.wear

import org.junit.Assert.*
import org.junit.Test

class WatchRevocationTest {
    @Test fun missingIdTargetsOlderKeysOnly() {
        assertEquals(WearKeyProtocol.REVOKED_ALL, WearKeyProtocol.purgePath(null))
        assertEquals(WearKeyProtocol.REVOKED_ALL, WearKeyProtocol.purgePath(" "))
        assertEquals(WearKeyProtocol.revocationPath("original"), WearKeyProtocol.purgePath("original"))
        assertTrue(WearKeyProtocol.revokedByCutoff(0, 400))
        assertTrue(WearKeyProtocol.revokedByCutoff(400, 400))
        assertFalse(WearKeyProtocol.revokedByCutoff(401, 400))
        assertFalse(WearKeyProtocol.revokedByCutoff(0, 0))
    }
}
