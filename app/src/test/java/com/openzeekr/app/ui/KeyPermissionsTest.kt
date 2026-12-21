package com.openzeekr.app.ui

import android.Manifest.permission.ACTIVITY_RECOGNITION
import org.junit.Assert.*
import org.junit.Test

class KeyPermissionsTest {
    @Test fun physicalActivityRequestedOnlyForAProvisionedKeyOnAndroid10OrLater() {
        assertFalse(ACTIVITY_RECOGNITION in foregroundPerms(true, 28))
        for (sdk in listOf(29, 31, 33, 35)) {
            val initial = foregroundPerms(false, sdk)
            assertFalse(ACTIVITY_RECOGNITION in initial)
            assertEquals(initial + ACTIVITY_RECOGNITION, foregroundPerms(true, sdk))
        }
    }
}
