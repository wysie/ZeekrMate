package com.openzeekr.app.remote

import com.openzeekr.app.config.ConfigStore
import com.openzeekr.app.net.VehicleRequest
import com.openzeekr.app.net.model.ServiceParameter
import com.openzeekr.app.net.model.PositionVo
import com.openzeekr.app.net.model.VehicleStatusBean
import com.openzeekr.app.util.Logx
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

data class VehicleSnapshot(
    val vin: String,
    val status: VehicleStatusBean? = null,
    val checkedAt: Long? = null,
    val error: String? = null,
) {
    val locked: Boolean? get() = when (status?.additionalVehicleStatus?.drivingSafetyStatus?.centralLockingStatus) {
        "1" -> true
        "0" -> false
        else -> null
    }
}

/** Cloud replicas can return an earlier report after a newer one. Equal timestamps may still
 * carry corrected fields, and some vehicles omit the report time entirely. A partial update that
 * omits speed must not erase a recent credible movement reading before a stationary report arrives. */
internal fun newestVehicleReport(previous: VehicleStatusBean?, incoming: VehicleStatusBean, now: Long): VehicleStatusBean {
    val plausible = 1_000_000_000_000L..(now + 60_000L)
    val last = previous?.updateTime ?: return incoming
    val next = incoming.updateTime ?: return incoming
    if (last in plausible && next in plausible && next < last) return previous
    if (last in plausible && next in plausible && next - last in 0L..60_000L && now - last in 0L..60_000L &&
        previous.hasCredibleMotion() && incoming.basicVehicleStatus?.speed == null) {
        val prevBasic = previous.basicVehicleStatus ?: return incoming
        val base = incoming.basicVehicleStatus ?: com.openzeekr.app.net.model.BasicVehicleStatusVo()
        return incoming.copy(
            basicVehicleStatus = base.copy(
                speed = prevBasic.speed,
                speedUnit = base.speedUnit ?: prevBasic.speedUnit,
                speedValidity = base.speedValidity ?: prevBasic.speedValidity,
                engineStatus = base.engineStatus?.takeIf { it.isNotBlank() } ?: prevBasic.engineStatus,
            ),
        )
    }
    return incoming
}

private fun VehicleStatusBean.hasCredibleMotion(): Boolean {
    val basic = basicVehicleStatus ?: return false
    if ((basic.speed ?: 0) <= 0) return false
    val engineOff = basic.engineStatus?.trim().equals("engine-off", ignoreCase = true)
    val speedExplicitlyValid = basic.speedValidity?.trim()?.lowercase() in setOf("true", "1", "valid")
    val parkedBrake = engineOff &&
        additionalVehicleStatus?.drivingSafetyStatus?.electricParkBrakeStatus == "1" &&
        !speedExplicitlyValid
    return !parkedBrake
}

internal fun VehicleSnapshot.recentProximityPosition(vin: String, now: Long): PositionVo? {
    if (this.vin != vin || vin.isBlank()) return null
    val report = status ?: return null
    val reportedAt = report.updateTime ?: checkedAt ?: return null
    if (now - reportedAt !in 0L..PROXIMITY_POSITION_MAX_AGE_MS) return null
    val position = report.basicVehicleStatus?.position ?: return null
    val latitude = position.latitude ?: return null
    val longitude = position.longitude ?: return null
    return position.takeIf {
        position.posCanBeTrusted != false && latitude in -90.0..90.0 && longitude in -180.0..180.0 &&
            (latitude != 0.0 || longitude != 0.0)
    }
}

internal const val PROXIMITY_POSITION_MAX_AGE_MS = 60_000L

data class ChargeLimitReading(
    val vin: String, val tenths: Int? = null, val pendingPercent: Int? = null, val checkedAt: Long? = null,
) {
    fun freshTenths(vehicle: String, now: Long): Int? =
        tenths?.takeIf { vin == vehicle && checkedAt != null && now - checkedAt in 0L until 60_000L }
}

internal fun parseChargeLimitTenths(data: JsonObject?): Int? =
    (data?.get("soc") as? JsonPrimitive)?.contentOrNull?.trim()?.toIntOrNull()?.takeIf { it in 1..1000 }

/** Foreground vehicle status and charge-limit read-back, scoped to the selected VIN. */
class VehicleStatusHolder(
    private val control: RemoteControlRepository,
    private val scope: CoroutineScope,
    private val store: ConfigStore,
    private val onLockTransition: (vin: String, locked: Boolean) -> Unit = { _, _ -> },
    private val onLocked: (vin: String, reportedAt: Long) -> Unit = { _, _ -> },
) {
    private val selectedVin = store.config.map { if (it.accessToken.isBlank()) "" else it.vin }.distinctUntilChanged()
    private val _snapshot = MutableStateFlow<VehicleSnapshot?>(null)
    val snapshot = _snapshot.asStateFlow()
    val state: StateFlow<VehicleStatusBean?> = combine(selectedVin, snapshot) { vin, value ->
        value?.takeIf { it.vin == vin }?.status
    }.stateIn(scope, SharingStarted.Eagerly, null)

    private val _chargeLimit = MutableStateFlow<ChargeLimitReading?>(null)
    val chargeLimit = _chargeLimit.asStateFlow()
    val foregroundRefresh = ForegroundVehicleRefresh()
    private val statusMutex = Mutex()
    private val chargeMutex = Mutex()
    private val commandMutex = Mutex()
    private var job: Job? = null
    private var burstJob: Job? = null
    private var approachRead: Job? = null
    private var prevLock: String? = null
    private var prevTrunk: String? = null

    /** Entering the foreground or switching vehicles starts fresh, event-driven readers. */
    @Synchronized
    fun start() {
        if (job?.isActive == true) return
        job = scope.launch {
            selectedVin.collectLatest { vin ->
                if (vin.isBlank()) return@collectLatest
                coroutineScope {
                    launch {
                        foregroundRefresh.observe(VehicleReading.STATUS) { refresh(vin) }
                    }
                    launch {
                        var first = true
                        foregroundRefresh.observe(VehicleReading.CHARGE_LIMIT) {
                            val before = _chargeLimit.value?.takeIf { it.vin == vin }?.tenths
                            refreshChargeLimit(vin)
                            // The limit changed in another app can take several seconds to propagate.
                            // One catch-up on foreground entry keeps this working without idle polling.
                            if (first && (before == null || before == _chargeLimit.value?.tenths)) {
                                launch {
                                    delay(10_000L)
                                    refreshChargeLimit(vin)
                                }
                            }
                            first = false
                        }
                    }
                }
            }
        }
    }

    @Synchronized
    fun stop() {
        job?.cancel()
        job = null
        burstJob?.cancel()
        burstJob = null
        approachRead?.cancel()
        approachRead = null
    }

    @Volatile private var lastWatchAttempt: Pair<String, Long>? = null

    suspend fun refreshForWatch(vin: String, refreshClimate: Boolean = false, refreshCharging: Boolean = false) = coroutineScope {
        // The charge limit is a separate endpoint and the foreground reader may be stopped.
        launch { refreshWatchLimit(vin, refreshCharging) }
        refreshWatchStatus(vin, refreshClimate, refreshCharging)
    }

    @Volatile private var lastWatchLimitAttempt: Pair<String, Long>? = null

    private suspend fun refreshWatchLimit(vin: String, explicit: Boolean) {
        val previous = lastWatchLimitAttempt
        if (_chargeLimit.value?.pendingPercent != null) return
        chargeMutex.withLock {
            if (!isSelected(vin) || _chargeLimit.value?.pendingPercent != null) return
            if (previous !== lastWatchLimitAttempt && lastWatchLimitAttempt?.first == vin) return
            if (!explicit) {
                if (_chargeLimit.value?.freshTenths(vin, System.currentTimeMillis()) != null) return
                // Avoid hammering the endpoint when a watch is open and the last read failed.
                if (previous?.first == vin && android.os.SystemClock.elapsedRealtime() - previous.second < 15_000L) return
            }
            readChargeLimit(vin)
            lastWatchLimitAttempt = vin to android.os.SystemClock.elapsedRealtime()
        }
    }

    private suspend fun refreshWatchStatus(vin: String, refreshClimate: Boolean, refreshCharging: Boolean) {
        val atRequest = lastWatchAttempt
        val (attempt, waitMs) = statusMutex.withLock {
            if (!isSelected(vin)) return
            if (lastWatchAttempt !== atRequest && lastWatchAttempt?.first == vin) return
            val reading = _snapshot.value?.takeIf { it.vin == vin }
            val needsRead = refreshCharging || refreshClimate && reading?.status?.additionalVehicleStatus?.climateStatus?.preClimateActive == null
            val age = reading?.checkedAt?.let { System.currentTimeMillis() - it }
            if (!needsRead && reading?.error == null && age != null && age in 0L until 60_000L) return
            val last = lastWatchAttempt?.takeIf { it.first == vin }
            val wait = last?.let { 15_000L - (android.os.SystemClock.elapsedRealtime() - it.second) } ?: 0L
            if (wait <= 0) {
                readForWatch(vin)
                return
            }
            if (!needsRead) return
            last to wait
        }
        // Leave other vehicle reads free to run. Concurrent retries share the first completed read.
        delay(waitMs)
        statusMutex.withLock {
            if (!isSelected(vin) || lastWatchAttempt != attempt) return
            val reading = _snapshot.value?.takeIf { it.vin == vin }
            if (refreshCharging || reading?.status?.additionalVehicleStatus?.climateStatus?.preClimateActive == null) readForWatch(vin)
        }
    }

    private suspend fun readForWatch(vin: String) {
        readStatus(vin)
        lastWatchAttempt = vin to android.os.SystemClock.elapsedRealtime()
    }

    suspend fun refresh(vin: String = store.current().vin): CallResult<VehicleStatusBean>? = statusMutex.withLock {
        readStatus(vin)
    }

    private suspend fun readStatus(vin: String): CallResult<VehicleStatusBean>? {
        if (!isSelected(vin)) return null
        val result = control.status(vin)
        if (!isSelected(vin)) return null
        when (result) {
            is CallResult.Ok -> recordReport(vin, result.value)
            is CallResult.Err -> recordFailure(vin, result.message)
        }
        return result
    }

    @Synchronized
    private fun recordFailure(vin: String, error: String) {
        if (!isSelected(vin)) return
        val previous = _snapshot.value?.takeIf { it.vin == vin } ?: VehicleSnapshot(vin)
        _snapshot.value = previous.copy(error = error)
    }

    /** Also accepts the report already fetched by walk-away verification. It must never
     * substitute a cached report for the response used by the lock verifier. */
    internal fun recordReport(vin: String, incoming: VehicleStatusBean) {
        val transition = synchronized(this) {
            acceptReport(vin, incoming)
        } ?: return
        transition.lockedAt?.let { onLocked(vin, it) }
        onLockTransition(vin, transition.locked)
    }

    private data class LockChange(val locked: Boolean, val lockedAt: Long?)

    private fun acceptReport(vin: String, incoming: VehicleStatusBean): LockChange? {
        if (!isSelected(vin)) return null
        val previous = _snapshot.value?.takeIf { it.vin == vin }?.status
        val now = System.currentTimeMillis()
        val report = newestVehicleReport(previous, incoming, now)
        if (report !== incoming && Logx.isBleEnabled) {
            Logx.d("lock", "event=REPORT_IGNORED source=cloud reason=older " +
                "incomingAt=${incoming.updateTime} retainedAt=${report.updateTime}")
        }
        if (previous == null) {
            prevLock = null
            prevTrunk = null
        }
        val change = logStateTransitions(report)
        _snapshot.value = VehicleSnapshot(vin, report, now)
        return change?.let { locked ->
            LockChange(locked, report.updateTime?.takeIf { locked && it in 1..now })
        }
    }

    /** A Bluetooth acknowledgement triggers a read, never an optimistic lock-state change.
     * Stop as soon as a vehicle report from this approach confirms the new state. */
    @Synchronized
    internal fun onApproachUnlock(vin: String, sentAt: Long) {
        if (!isSelected(vin) || store.current().accessToken.isBlank()) return
        approachRead?.cancel()
        approachRead = scope.launch {
            for (gap in POST_CMD_DELAYS) {
                delay(gap)
                if (!isSelected(vin)) return@launch
                refresh(vin)
                val snapshot = _snapshot.value
                if (snapshot?.vin == vin && snapshot.error == null && snapshot.locked == false &&
                    (snapshot.status?.updateTime ?: 0L) >= sentAt) return@launch
            }
        }
    }

    suspend fun refreshChargeLimit(vin: String) {
        if (!chargeMutex.tryLock()) return
        try {
            if (!isSelected(vin) || _chargeLimit.value?.pendingPercent != null) return
            readChargeLimit(vin)
        } finally {
            chargeMutex.unlock()
        }
    }

    private suspend fun readChargeLimit(vin: String): Int? {
        val result = control.chargeLimit(vin)
        if (!isSelected(vin) || result !is CallResult.Ok) return null
        val checkedAt = System.currentTimeMillis()
        _chargeLimit.update { current ->
            if (!isSelected(vin)) current else (current?.takeIf { it.vin == vin } ?: ChargeLimitReading(vin))
                .copy(tenths = result.value, checkedAt = checkedAt)
        }
        return result.value
    }

    suspend fun setChargeLimit(vin: String, percent: Int): CallResult<Unit> {
        if (percent !in 50..100) return CallResult.Err("Charge limit must be between 50% and 100%")
        if (!commandMutex.tryLock()) return CallResult.Err("A charge-limit change is already pending")
        try {
            if (!isSelected(vin)) return CallResult.Err("Selected vehicle changed")
            val target = percent * 10
            _chargeLimit.update { current ->
                if (!isSelected(vin)) current else (current?.takeIf { it.vin == vin } ?: ChargeLimitReading(vin))
                    .copy(pendingPercent = percent)
            }
            return chargeMutex.withLock {
                if (!isSelected(vin)) return@withLock CallResult.Err("Selected vehicle changed")
                val result = control.send(
                    Command.SET_CHARGE_SOC,
                    listOf(ServiceParameter("soc", target.toString())),
                    VehicleRequest(vin),
                )
                if (result is CallResult.Err) return@withLock result
                for (gap in POST_CMD_DELAYS) {
                    delay(gap)
                    if (!isSelected(vin)) return@withLock CallResult.Err("Selected vehicle changed")
                    if (readChargeLimit(vin) == target) return@withLock CallResult.Ok(Unit)
                }
                CallResult.Err("The vehicle service hasn’t confirmed the new charge limit yet")
            }
        } finally {
            _chargeLimit.update { if (it?.vin == vin) it.copy(pendingPercent = null) else it }
            commandMutex.unlock()
        }
    }

    private fun isSelected(vin: String) = vin.isNotBlank() && store.current().vin == vin

    /** Log lock and trunk changes, without any vehicle identifiers. */
    private fun logStateTransitions(s: VehicleStatusBean): Boolean? {
        var changed: Boolean? = null
        val safety = s.additionalVehicleStatus?.drivingSafetyStatus
        safety?.centralLockingStatus?.takeIf { it == "0" || it == "1" }?.let { lock ->
            if (prevLock != null && lock != prevLock) {
                val word = if (lock == "1") "LOCKED" else "UNLOCKED"
                val age = s.updateTime?.takeIf { it > 0 }?.let { System.currentTimeMillis() - it }
                Logx.d("lock", "central lock -> $word (was ${if (prevLock == "1") "locked" else "unlocked"}) " +
                    "source=cloud reportAgeMs=${age ?: "unknown"}")
                changed = lock == "1"
            }
            prevLock = lock
        }
        safety?.trunkOpenStatus?.let { trunk ->
            if (prevTrunk != null && trunk != prevTrunk) {
                val word = if (trunk == "0") "CLOSED" else "OPEN"
                Logx.d("lock", "trunk -> $word")
            }
            prevTrunk = trunk
        }
        return changed
    }

    /** Retry after a command as the vehicle may report the new state after the cloud accepts it. */
    @Synchronized
    fun refreshAfterCommand() {
        burstJob?.cancel()
        val vin = store.current().vin
        burstJob = scope.launch {
            for (gap in POST_CMD_DELAYS) {
                delay(gap)
                if (!isActive || !isSelected(vin)) return@launch
                refresh(vin)
            }
        }
    }

    private companion object {
        // Cumulative reads at 1.5, 4, and 8 seconds.
        val POST_CMD_DELAYS = longArrayOf(1_500L, 2_500L, 4_000L)
    }
}
