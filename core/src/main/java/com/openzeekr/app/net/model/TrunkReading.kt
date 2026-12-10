package com.openzeekr.app.net.model

/** The tailgate can remain down after the latch is unlocked. */
data class TrunkReading(val open: Boolean?, val locked: Boolean?) {
    val status: TrunkStatus get() = when {
        open == true -> TrunkStatus.OPEN
        locked == false -> TrunkStatus.UNLOCKED
        locked == true -> TrunkStatus.LOCKED
        open == false -> TrunkStatus.CLOSED
        else -> TrunkStatus.UNKNOWN
    }
}

enum class TrunkStatus { OPEN, UNLOCKED, LOCKED, CLOSED, UNKNOWN }

fun DrivingSafetyStatusVo?.trunkReading() =
    TrunkReading(trunkFlag(this?.trunkOpenStatus), trunkFlag(this?.trunkLockStatus))

private fun trunkFlag(value: String?): Boolean? = when (value?.trim()) {
    "0" -> false
    "1" -> true
    else -> null
}
