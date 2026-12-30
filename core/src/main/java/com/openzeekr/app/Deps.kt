package com.openzeekr.app

import com.openzeekr.app.remote.CallResult
import com.openzeekr.app.net.model.ShareInvite
import android.content.Context
import com.openzeekr.app.ble.CalibrationTestController
import com.openzeekr.app.ble.DkBleManager
import com.openzeekr.app.ble.DkIdentity
import com.openzeekr.app.ble.DkLockController
import com.openzeekr.app.ble.DkProvisioning
import com.openzeekr.app.ble.PassiveEntryDiagnostics.Event as PassiveEvent
import com.openzeekr.app.ble.PhoneStatusProvider
import com.openzeekr.app.ble.ProximityController
import com.openzeekr.app.ble.ProximityController.ParkingZoneCheck
import com.openzeekr.app.ble.rpa.RpaController
import com.openzeekr.app.config.ConfigStore
import com.openzeekr.app.config.SecretsConfig
import com.openzeekr.app.net.ApiClient
import com.openzeekr.app.remote.AuthRepository
import com.openzeekr.app.remote.CapabilityHolder
import com.openzeekr.app.remote.EncounterParkingRead
import com.openzeekr.app.remote.HomeDepartureWatch
import com.openzeekr.app.remote.InboxRepository
import com.openzeekr.app.remote.JourneyRepository
import com.openzeekr.app.remote.NavRepository
import com.openzeekr.app.remote.OtaRepository
import com.openzeekr.app.remote.ParkedProximityZone
import com.openzeekr.app.remote.ParkingTarget
import com.openzeekr.app.remote.RemoteControlRepository
import com.openzeekr.app.remote.SentryRepository
import com.openzeekr.app.remote.VehicleReading
import com.openzeekr.app.remote.VehicleSnapshot
import com.openzeekr.app.remote.VehicleStatusHolder
import com.openzeekr.app.remote.isVehicleInUseForLock
import com.openzeekr.app.remote.walkAwayLockState
import com.openzeekr.app.net.ReleaseInfo
import com.openzeekr.app.net.UpdateResult
import com.openzeekr.app.net.UpdateChecker
import com.openzeekr.app.util.Logx
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Tiny manual DI container — one instance held by [App]. */
class Deps(context: Context) {
    private val appCtx = context.applicationContext
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** Installed app version (for the GitHub update check). */
    val appVersion: String =
        runCatching { appCtx.packageManager.getPackageInfo(appCtx.packageName, 0).versionName }.getOrNull() ?: ""
    /** A newer GitHub release than the installed build, or null. Set by [checkForUpdate]; observed by Settings. */
    val updateAvailable = MutableStateFlow<ReleaseInfo?>(null)

    /** "Cloud session rejected" state (persistent 401 / 079020 on the heartbeat, usually a wrong-region
     *  token). Raised by the heartbeat loop in App; observed by the Vehicle screen to show a banner. */
    val authAlert = com.openzeekr.app.remote.AuthAlertState()
    // Manual "Re-check now" signal: emitting it wakes the heartbeat loop's backoff wait immediately so it
    // retries once without waiting out the backoff. extraBufferCapacity=1 so tryEmit never drops the tap.
    private val _recheckAuth = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val recheckAuth: SharedFlow<Unit> = _recheckAuth.asSharedFlow()
    /** Ask the heartbeat loop to retry the online heartbeat right now, bypassing any auth backoff. */
    fun requestAuthRecheck() { _recheckAuth.tryEmit(Unit) }

    suspend fun checkForUpdate(): UpdateResult {
        val result = withContext(Dispatchers.IO) { UpdateChecker.check(appVersion) }
        when (result) {
            is UpdateResult.Available -> updateAvailable.value = result.release
            UpdateResult.Current, UpdateResult.NoRelease -> updateAvailable.value = null
            UpdateResult.Unavailable -> Unit
        }
        return result
    }

    init {
        // One quiet check on launch (off the main thread); failures are ignored (offline is fine).
        appScope.launch { com.openzeekr.app.util.catchingFailure { checkForUpdate() } }
    }

    val config: ConfigStore = ConfigStore.get(context)
        .also {
            com.openzeekr.app.util.Logx.setHttp(it.current().logHttp)
            com.openzeekr.app.util.Logx.setBle(it.current().logBle)
        }
    val apiClient: ApiClient = ApiClient.get(config)

    val auth = AuthRepository(config, apiClient)
    val control: RemoteControlRepository = RemoteControlRepository(config, apiClient) { vin ->
        capabilities.state.value.forVehicle(vin).takeIf { it.known }
    }
    val simStore = com.openzeekr.app.remote.SimStoreRepository(config, apiClient)
    val sentry = SentryRepository(config, apiClient)
    /** Journey log: trip history (distance / energy / duration) with CSV export. */
    val journey = JourneyRepository(config, apiClient)
    /** Member message center (charging done, abnormal parking, alarms, OTA, …). */
    val inbox = InboxRepository(config, apiClient)
    /** OTA software-update check (under development; check-only). */
    val ota = OtaRepository(config, apiClient)
    /** Car-share invitations: accept/decline a car shared with us (no stock app needed). */
    val share = com.openzeekr.app.remote.ShareRepository(config, apiClient)
    /** Pending car-share invitations addressed to us; observed by AppRoot to raise the accept dialog. */
    val pendingInvites = MutableStateFlow<List<com.openzeekr.app.net.model.ShareInvite>>(emptyList())
    /** Re-fetch pending invitations into [pendingInvites]. Safe to call any time (no-op if logged out). */
    suspend fun refreshInvites(): CallResult<List<ShareInvite>> {
        val account = config.current()
        if (account.accessToken.isBlank()) {
            pendingInvites.value = emptyList()
            return CallResult.Ok(emptyList())
        }
        val result = share.pending()
        val current = config.current()
        if (current.accessToken.isBlank() || current.userId != account.userId || current.accountUuid != account.accountUuid)
            return CallResult.Err("Account changed")
        if (result is CallResult.Ok) pendingInvites.value = result.value
        return result
    }
    /** Send-to-car: push a navigation POI to the car (also drives the geo:/nav intent handler). */
    val nav = NavRepository(config, apiClient)
    /** Car-side schedules: off-peak charging windows + departure/booking-travel preconditioning. */
    val schedule = com.openzeekr.app.remote.ScheduleRepository(config, apiClient)
    /** Last vehicle report, refreshed on demand and observed by the UI and widget. */
    val vehicleState: VehicleStatusHolder = VehicleStatusHolder(
        control, appScope, config,
        onLockTransition = { vin, locked ->
            logPassiveEntry(if (locked) PassiveEvent.LOCKED else PassiveEvent.UNLOCKED, vin)
            if (!locked) com.openzeekr.app.remote.LockEvents.report(vin, false, "car-status")
        },
        onLocked = { vin, reportedAt ->
            onVehicleLocked(vin, reportedAt)
            val inUse = vehicleState.snapshot.value?.takeIf { it.vin == vin }?.status?.isVehicleInUseForLock() == true
            if (!inUse && System.currentTimeMillis() - reportedAt in 0L..CAR_STATUS_LOCK_MAX_AGE_MS) {
                com.openzeekr.app.remote.LockEvents.report(vin, true, "car-status", reportedAt)
            }
        },
    )
    /** Per-VIN supported functions — drives which controls the UI shows. */
    val capabilities: CapabilityHolder = CapabilityHolder(control, appScope) { config.current().vin }

    val ble: DkBleManager = DkBleManager.get(context)
    /** BLE-first, cloud-fallback dispatcher for actions the DK session can actuate directly. */
    val vehicleControl = com.openzeekr.app.remote.VehicleControl(ble.session, control::send) { config.current().vin }
    // One device id for both the TSP transport (x-device-id) and the DK body,
    // as the stock app does (single getDeviceID). Also arm the BLE session if a
    // credential was already provisioned on a previous run.
    val dkIdentity: DkIdentity = DkIdentity.get(context).also { id ->
        if (config.current().deviceIdentifier != id.deviceId) config.update { it.copy(deviceIdentifier = id.deviceId) }
        id.credential()?.let { ble.setCredential(it) }
    }
    val provisioning = DkProvisioning(config, dkIdentity, ble)

    private fun logPassiveEntry(event: PassiveEvent, vin: String) {
        if (!Logx.isBleEnabled) return
        appScope.launch { provisioning.passiveDiagnostics.record(event, vin) }
    }

    val lock = DkLockController(ble.session) { ble.refreshSession() }
    val phoneStatus = PhoneStatusProvider(appCtx)
    val rpa = RpaController(ble.session, appScope, phoneStatus::stateByte, rssi = ble::pollRemoteRssi)
    /** BLE self-calibration test harness (0x0190-0x0199) + BLE lock/unlock, driven from the Parking tab.
     *  Teaches the car THIS phone's RSSI/ranging model so passive entry / RPA localization can converge. */
    val calibTest = CalibrationTestController(appCtx, ble, appScope, config)
    /** Wakelock-free motion state (still vs moving) for proximity cadence gating. */
    val motion = com.openzeekr.app.ble.MotionMonitor(appCtx)
    /** Auto-arm Sentry when the car locks (opt-in), skipping user-defined geofenced exclusion zones. */
    val sentryAutoArm = com.openzeekr.app.remote.SentryAutoArmer(
        appCtx, config, control,
        recentCarPosition = { vin, now ->
            val snap = vehicleState.snapshot.value?.takeIf { it.vin == vin && it.error == null }
            val report = snap?.status
            val reportedAt = report?.updateTime?.takeIf { it > 0L }
            val fresh = reportedAt != null && (now - reportedAt in 0L..CAR_STATUS_LOCK_MAX_AGE_MS)
            val checkedFresh = snap?.checkedAt?.let { now - it in 0L..CAR_STATUS_LOCK_MAX_AGE_MS } == true
            val pos = if (fresh && checkedFresh) report?.basicVehicleStatus?.position else null
            val lat = pos?.latitude
            val lng = pos?.longitude
            if (pos?.posCanBeTrusted != false && lat != null && lng != null &&
                lat.isFinite() && lng.isFinite() && lat in -90.0..90.0 && lng in -180.0..180.0 &&
                (lat != 0.0 || lng != 0.0)
            ) lat to lng else null
        },
    ) { vin ->
        if (config.current().vin == vin) vehicleState.foregroundRefresh.request(VehicleReading.SECURITY)
    }
    private val homePrefs = com.openzeekr.app.config.SecurePreferences.open(
        appCtx, "parked_key_protected",
    ) { it }.also { protected ->
        val old = appCtx.getSharedPreferences("parked_key_exclusion", Context.MODE_PRIVATE)
        val cfg = config.current()
        if (cfg.userId.isBlank()) protected.edit().clear().apply()
        if (old.all.isNotEmpty()) {
            val key = homePreferenceKey("${cfg.userId}/${cfg.vin}", cfg.proximityExclusionZones)
            if (cfg.userId.isNotBlank() && cfg.vin.isNotBlank() && old.contains(key) && !protected.contains(key)) {
                check(protected.edit().putLong(key, old.getLong(key, 0L))
                    .putInt("$key/km", old.getInt("$key/km", 0)).commit())
            }
            old.edit().clear().apply()
        }
    }
    private var homeOwner = config.current().userId
    private val parkedProximityZone = ParkedProximityZone(
        onHomeCleared = { reason -> com.openzeekr.app.util.Logx.d("prox", "Home exclusion cleared: $reason") },
        loadHome = { owner, zones ->
            val key = homePreferenceKey(owner, zones)
            homePrefs.getLong(key, 0L).takeIf { it > 0L }?.let { at ->
                ParkedProximityZone.SavedHome(at, homePrefs.getInt("$key/km", 0).takeIf { it > 0 })
            }
        },
        saveHome = { owner, zones, saved ->
            val key = homePreferenceKey(owner, zones)
            val edit = homePrefs.edit()
            if (saved == null) edit.remove(key).remove("$key/km")
            else edit.putLong(key, saved.at).putInt("$key/km", saved.odometer ?: 0)
            edit.apply()
        },
    )
    val parkedInKeyExclusion = parkedProximityZone.inside
    private val encounterZoneRead = EncounterParkingRead(appScope)

    private fun parkingTarget(cfg: SecretsConfig, departure: Boolean, forKeyAction: Boolean): ParkingTarget? =
        if (!departure) ParkingTarget.from(cfg, requireZones = !forKeyAction) else HomeDepartureWatch.target(
            cfg, parkedInKeyExclusion.value, ble.adapterEnabled.value && ble.hasKeyFor(cfg.vin),
            ble.carInRange, vehicleState.snapshot.value,
        )

    // Bluetooth presence can trigger a vehicle check without presenting the key at Home.
    internal fun recheckParkingOnEncounter(departure: ParkingTarget? = null, forKeyAction: Boolean = false): Job? {
        val target = parkingTarget(config.current(), departure != null, forKeyAction) ?: return null
        if (departure != null && departure != target) return null
        if (departure != null) com.openzeekr.app.util.Logx.d("prox", "Phone outside exclusion with Bluetooth nearby, checking for travel")
        return encounterZoneRead.start(target, verifyDeparture = departure != null, forKeyAction = forKeyAction) { check ->
            val report = control.status(target.vin) as? CallResult.Ok ?: return@start
            val current = config.current()
            if (!check.accepts(parkingTarget(current, check.departure, check.forKeyAction))) return@start
            vehicleState.recordReport(target.vin, report.value)
            val latest = vehicleState.snapshot.value
            recordParkingReport(current, latest)
            // Reject an out-of-order result even if the dashboard retained a good reading.
            check.report = latest?.takeIf { it.vin == target.vin && it.status === report.value }
        }
    }

    internal suspend fun verifyDeparture(target: ParkingTarget, exitAt: Long): Boolean {
        fun resolved() = parkingTarget(config.current(), departure = true, forKeyAction = false) != target ||
            parkedProximityZone.confirmedHomeSince(exitAt)
        if (!resolved()) recheckParkingOnEncounter(target)?.join()
        return resolved()
    }

    private fun homePreferenceKey(owner: String, zones: List<com.openzeekr.app.config.GeoZone>): String =
        owner + "/" + zones.map { "${it.lat},${it.lng},${it.radiusMeters}" }.sorted().joinToString("|")

    val proximity = ProximityController(
        appCtx, config, lock, ble, motion, appScope,
        // Cloud lock fallback for the walk-away lock when BLE won't confirm — never leave the car open.
        cloudLock = { vin -> control.send(com.openzeekr.app.remote.Command.LOCK,
            vehicle = com.openzeekr.app.net.VehicleRequest(vin)) is com.openzeekr.app.remote.CallResult.Ok },
        // Remote parking or active distance calibration owns the link - proximity stands down.
        rpaBusy = { rpa.isBusy || calibTest.isCalibrating },
        awaitParkingStart = { combine(rpa.state, calibTest.state) { _, c -> rpa.isBusy || c.isCalibrating }.first { it } },
        // When a walk-away lock leaves the car locked, arm Sentry if the user opted in (and isn't inside
        // a geofenced exclusion zone). The armer itself no-ops when the feature is off.
        onWalkAwayLocked = { vin -> sentryAutoArm.armIfLockedOutsideZones("walk-away", vin) },
        // Verify a walk-away lock actually took (the BLE/cloud "confirm" is only command-accepted): read the
        // car's real lock + open-part state. "1" = locked / "1" = open per the TSP status encoding.
        clearLockAlert = {
            com.openzeekr.app.util.CarNotifier.cancelAlert(appCtx, com.openzeekr.app.util.CarNotifier.LOCK_ALERT_ID)
        },
        proximitySnapshot = vehicleState.snapshot,
        refreshForKeyAction = { vin ->
            if (config.current().vin == vin) encounterZoneRead.result(recheckParkingOnEncounter(forKeyAction = true))
            else null
        },
        onApproachUnlock = { vin, sentAt ->
            com.openzeekr.app.remote.LockEvents.report(vin, false, "approach", sentAt)
            vehicleState.onApproachUnlock(vin, sentAt)
        },
        onAlreadyUnlocked = { vin -> logPassiveEntry(PassiveEvent.APPROACH_ALREADY_UNLOCKED, vin) },
        cloudLockState = { vin, since ->
            val report = (control.status(vin) as? com.openzeekr.app.remote.CallResult.Ok)?.value
            val now = System.currentTimeMillis()
            val state = report?.walkAwayLockState(since, now)
            if (report != null) vehicleState.recordReport(vin, report)
            if (state == null) com.openzeekr.app.util.Logx.d("prox",
                "lock readback inconclusive: report age ms=${report?.updateTime?.let { now - it }}, required since ${now - since} ms ago")
            state
        },
        // Walk-away lock warnings on the SECURITY channel (car couldn't lock / locked after you closed it /
        // gave up after the watch window).
        notifyLockAlert = { title, text, retryId ->
            com.openzeekr.app.util.CarNotifier.notifyAlert(
                appCtx, com.openzeekr.app.util.CarNotificationCategory.SECURITY, title, text,
                com.openzeekr.app.util.CarNotifier.LOCK_ALERT_ID, ongoing = retryId != null,
                action = retryId?.let { com.openzeekr.app.ble.RelockStopReceiver.action(appCtx, it) },
            )
        },
        parkedInside = parkedProximityZone.inside,
        parkedZone = { check ->
            val cfg = config.current()
            val zones = cfg.proximityExclusionZones
            val earlyRead = if (check == ParkingZoneCheck.NEAR_ENTRY || check == ParkingZoneCheck.APPROACH) recheckParkingOnEncounter() else null
            recordParkingReport(cfg, vehicleState.snapshot.value)
            if (zones.isNotEmpty() && (check == ParkingZoneCheck.NEAR_SAMPLE || check == ParkingZoneCheck.NEAR_ENTRY)) {
                val fix = sentryAutoArm.nearbyPhoneZoneFix(zones, requestFresh = check == ParkingZoneCheck.NEAR_ENTRY)
                val current = config.current()
                if (fix != null && ble.state.value == DkBleManager.State.SESSION_READY &&
                    current.vin == cfg.vin && current.userId == cfg.userId && current.proximityExclusionZones == zones
                ) {
                    parkedProximityZone.recordNearbyPhone(fix.at, fix.inside, fix.clearlyAway)
                }
            }
            // Let the vehicle lookup overlap authentication and the nearby-phone check.
            if (!parkedInKeyExclusion.value) earlyRead?.join()
            val decisionAt = System.currentTimeMillis()
            if (zones.isNotEmpty() && (check == ParkingZoneCheck.APPROACH || check == ParkingZoneCheck.DECISION)) {
                com.openzeekr.app.util.Logx.d("prox", "exclusion zone: ${parkedProximityZone.describe(decisionAt)}")
            }
            parkedProximityZone.state(decisionAt, recentOnly = check == ParkingZoneCheck.BEFORE_CLOUD_READ)
        },
    )
    init {
        recordParkingReport(config.current(), vehicleState.snapshot.value)
        // Also capture an already connected key when the owner enables Bluetooth logging.
        appScope.launch {
            combine(ble.state, config.config) { state, cfg ->
                proximity.history.clearIfKeyChanged()
                if (cfg.logBle && state == DkBleManager.State.SESSION_READY) ble.session.establishedVin else null
            }.distinctUntilChanged().collect { vin ->
                if (vin != null) logPassiveEntry(PassiveEvent.SESSION_READY, vin)
            }
        }
        ble.parkedKey.inZone = { parkedInKeyExclusion.value }
        ble.parkedKey.automatic = { config.current().isAutoProximityEnabled }
        ble.parkedKey.positioning = {
            rpa.isBusy || calibTest.state.value.let { it.busy && !it.changingPassiveSetting }
        }
        appScope.launch {
            combine(parkedInKeyExclusion, rpa.state, calibTest.state, config.config) { inside, _, _, cfg ->
                Triple(inside, ble.parkedKey.positioning(), cfg.isAutoProximityEnabled)
            }.distinctUntilChanged().collect { ble.reconcileKeyZone() }
        }
        // Auto-Sentry on any lock (app, widget, watch, shortcut, fob, car-side auto-lock),
        // deduplicated per VIN via SentryArmGate; claim generation synchronously on collect
        // so a subsequent unlock always wins and cancels any in-flight arm (#96).
        appScope.launch {
            com.openzeekr.app.remote.LockEvents.events.collect { e ->
                if (!e.locked) sentryAutoArm.onUnlocked(e.vin)
                else sentryAutoArm.scheduleArmIfLockedOutsideZones(appScope, e.source, e.vin, e.atMs)
            }
        }
        // Capture travel between BLE encounters using reports that the app already receives.
        appScope.launch {
            combine(config.config, vehicleState.snapshot, ::Pair).collect { (cfg, snapshot) ->
                recordParkingReport(cfg, snapshot)
                if (snapshot?.vin == cfg.vin && snapshot.error == null) {
                    proximity.onVehicleReport(snapshot)
                }
            }
        }
    }

    // Reports and widget actions can arrive on an IO thread. Proximity decisions run on Main.
    fun onVehicleLocked(vin: String, lockedAt: Long, manual: Boolean = false) {
        appScope.launch { proximity.onVehicleLocked(vin, lockedAt, manual) }
    }

    private fun recordParkingReport(cfg: SecretsConfig, snapshot: VehicleSnapshot?) {
        val zones = cfg.proximityExclusionZones
        if (homeOwner != cfg.userId) {
            homePrefs.edit().clear().apply()
            homeOwner = cfg.userId
        }
        parkedProximityZone.select("${cfg.userId}/${cfg.vin}", zones)
        if (zones.isEmpty() || snapshot == null) return
        val nearbyKey = cfg.isAutoProximityEnabled && ble.adapterEnabled.value && ble.hasKeyFor(cfg.vin) &&
            (ble.carInRange || (ble.state.value == DkBleManager.State.SESSION_READY && ble.session.establishedVin == cfg.vin))
        val trip = parkedProximityZone.recordReport(snapshot, cfg.vin, System.currentTimeMillis(), nearbyKey) { lat, lng ->
            sentryAutoArm.isPointInAnyZone(lat, lng, zones)
        }
        if (trip) proximity.onTripFromHome(cfg.vin)
    }

    /** Call after the base URL / sign algo changes so the HTTP client rebuilds. */
    fun onEndpointChanged() = apiClient.rebuild()

    companion object {
        private const val CAR_STATUS_LOCK_MAX_AGE_MS = 180_000L
    }
}
