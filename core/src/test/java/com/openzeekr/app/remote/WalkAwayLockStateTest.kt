package com.openzeekr.app.remote

import com.openzeekr.app.net.model.AdditionalStatusVo
import com.openzeekr.app.net.model.DrivingSafetyStatusVo
import com.openzeekr.app.net.model.VehicleStatusBean
import org.junit.Assert.*
import org.junit.Test

class WalkAwayLockStateTest {
    private val departure = 1_790_000_000_000L
    private fun read(time: Long?, lock: String? = "1", boot: String? = null) =
        VehicleStatusBean(additionalVehicleStatus = AdditionalStatusVo(drivingSafetyStatus =
            DrivingSafetyStatusVo(centralLockingStatus = lock, trunkOpenStatus = boot)), updateTime = time)
            .walkAwayLockState(departure, departure + 5_000)

    @Test fun onlyReportsFromThisDepartureCanSkipALock() {
        assertNull(read(departure - 1))
        assertNull(read(null))
        assertNull(read(departure + 5_001))
        assertEquals(true, read(departure)?.locked)
        assertEquals(true, read(departure + 5_000)?.locked)
    }

    @Test fun unknownLockCodeIsInconclusiveAndOpenPartsArePreserved() {
        assertNull(read(departure, "unavailable"))
        assertNull(read(departure, null))
        val unlocked = read(departure, "0", "1")
        assertEquals(false, unlocked?.locked)
        assertEquals(listOf("boot"), unlocked?.openParts)
    }

    @Test fun vehicleTimestampCanBeRoundedToStartOfDepartureSecond() {
        val car = VehicleStatusBean(additionalVehicleStatus = AdditionalStatusVo(drivingSafetyStatus =
            DrivingSafetyStatusVo(centralLockingStatus = "1")), updateTime = departure)
        assertEquals(true, car.walkAwayLockState(departure + 999, departure + 1500)?.locked)
        assertNull(car.walkAwayLockState(departure + 1000, departure + 1500))
    }
}
