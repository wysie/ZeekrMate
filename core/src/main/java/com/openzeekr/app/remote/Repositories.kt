package com.openzeekr.app.remote

import com.openzeekr.app.util.catchingFailure
import android.util.Base64
import com.openzeekr.app.ble.ProximityDiagnostics
import com.openzeekr.app.config.ConfigStore
import com.openzeekr.app.config.SecretsConfig
import com.openzeekr.app.net.ApiClient
import com.openzeekr.app.net.model.BaseResponse
import com.openzeekr.app.net.model.Inbox
import com.openzeekr.app.net.model.InboxMessage
import com.openzeekr.app.net.model.SwitchReceipts
import com.openzeekr.app.net.model.forDisplay
import com.openzeekr.app.net.model.InboxReadSummary
import com.openzeekr.app.net.VehicleRequest
import com.openzeekr.app.net.model.BookingTravelSetting
import com.openzeekr.app.net.model.ChargingPlanV1
import com.openzeekr.app.net.model.ChargingPlanV1Request
import com.openzeekr.app.net.model.FridgeProtocol
import com.openzeekr.app.net.model.GrilleFinish
import com.openzeekr.app.net.model.LoginRequest
import com.openzeekr.app.net.model.ModifyVehicleRequest
import com.openzeekr.app.net.model.RemoteControlResponse
import com.openzeekr.app.net.model.SentryLiveTokenReq
import com.openzeekr.app.net.model.SentryUploadReq
import com.openzeekr.app.net.model.SentryVideoDetail
import com.openzeekr.app.net.model.ServiceParameter
import com.openzeekr.app.net.model.VehicleGarage
import com.openzeekr.app.net.model.VehicleInfo
import com.openzeekr.app.net.model.VehicleStatus
import com.openzeekr.app.net.model.VehicleStatusBean
import com.openzeekr.app.net.model.matchesDeparture
import com.openzeekr.app.net.model.nextDepartureSlot
import com.openzeekr.app.net.model.reportedGrilleFinish
import com.openzeekr.app.net.model.InboxCursor
import com.openzeekr.app.net.model.InboxPage
import com.openzeekr.app.net.model.InboxPoll
import com.openzeekr.app.net.model.readInboxPage
import java.security.KeyFactory
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.contentOrNull

/** Thin result wrapper so the UI can show ok/error uniformly. */
sealed interface CallResult<out T> {
    data class Ok<T>(val value: T) : CallResult<T>
    data class Err(val message: String, val transient: Boolean = false) : CallResult<Nothing>
}

private inline fun <T> guarded(block: () -> T): CallResult<T> =
    try {
        CallResult.Ok(block())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        CallResult.Err(failure.userMessage(), transient = failure.isTransientNetworkFailure())
    }

/**
 * User message for a sentry/sentinel failure. The `sentinel-monitoring-service` is
 * NOT routed on the EU TSP gateway (the gateway answers 404 / code "00A01" — verified:
 * our path & params are byte-identical to the stock app; the service is only deployed
 * behind CN/other-region gateways). Surface that plainly instead of a raw HTTP 404.
 */
const val SENTRY_REGION_UNAVAILABLE =
    "Sentry isn't available for this account's region — the sentinel-monitoring-service " +
        "isn't routed on the EU gateway. It only works on CN (or other-region) accounts."

fun sentryMessage(t: Throwable): String =
    if ((t as? retrofit2.HttpException)?.code() == 404) SENTRY_REGION_UNAVAILABLE
    else t.message ?: t.javaClass.simpleName

private inline fun <T> sentryGuarded(block: () -> T): CallResult<T> =
    try {
        CallResult.Ok(block())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        CallResult.Err(sentryMessage(failure), transient = failure.isTransientNetworkFailure())
    }

class AuthRepository(private val store: ConfigStore, private val client: ApiClient) {

    /**
     * Full Zeekr account login (see [com.openzeekr.app.net.AccountLogin]):
     * checkUser → loginByEmailEncrypt → user/info → tspCode → bearer_login →
     * vehicle-list. Writes accessToken + userId + vin into config.
     */
    suspend fun login(): CallResult<String> = withContext(Dispatchers.IO) {
        val r = com.openzeekr.app.net.AccountLogin(store).login()
        r.fold(
            onSuccess = { CallResult.Ok(store.current().accessToken) },
            onFailure = { CallResult.Err(it.message ?: it.javaClass.simpleName) },
        )
    }
}

class RemoteControlRepository(private val store: ConfigStore, private val client: ApiClient) {

    private val switchReceipts = SwitchReceipts()

    fun displayMessage(message: InboxMessage): InboxMessage = message.forDisplay { event ->
        val cfg = store.current()
        if (cfg.accessToken.isBlank()) null
        else switchReceipts.lookup(cfg.accountUuid.ifBlank { cfg.userId }, event)
    }

    /** Last status key-structure we logged; used to dump the schema only when it changes (not per poll). */
    private var lastStatusKeyTree: String? = null

    /** Vehicle config per VIN. Retry lookups that returned no paint data. */
    private val configCache = java.util.concurrent.ConcurrentHashMap<String, VehicleConfigInfo>()

    private data class VehicleConfigInfo(
        val paintValues: List<String>,
        val seriesName: String,
        val rightHandDrive: Boolean?,
        val grilleFinish: GrilleFinish?,
    )

    /**
     * Left- or right-hand drive, read from the vehicle-config payload. We have not identified a dedicated
     * field for it, so this looks for an explicit marker ("RHD" / "right-hand drive" / "LHD" / "left-hand
     * drive") in any key or value of the config. null = the config does not say (callers fall back to
     * the account's country). The matching key is logged so the real field can be pinned down later.
     */
    private fun steeringSide(data: kotlinx.serialization.json.JsonElement?): Boolean? {
        val rhdRe = Regex("""(?i)\bRHD\b|right[-_ ]?hand[-_ ]?driv""")
        val lhdRe = Regex("""(?i)\bLHD\b|left[-_ ]?hand[-_ ]?driv""")
        var rhd: String? = null
        var lhd: String? = null
        fun walk(e: kotlinx.serialization.json.JsonElement?, key: String) {
            when (e) {
                is kotlinx.serialization.json.JsonObject -> e.forEach { (k, v) -> walk(v, k) }
                is kotlinx.serialization.json.JsonArray -> e.forEach { walk(it, key) }
                is kotlinx.serialization.json.JsonPrimitive -> {
                    val text = "$key=${e.content}"
                    if (rhd == null && rhdRe.containsMatchIn(text)) rhd = text.take(80)
                    if (lhd == null && lhdRe.containsMatchIn(text)) lhd = text.take(80)
                }
                else -> {}
            }
        }
        walk(data, "")
        if (rhd != null || lhd != null) com.openzeekr.app.util.Logx.d("veh", "steering side markers: rhd=$rhd lhd=$lhd")
        return when {
            rhd != null && lhd == null -> true
            lhd != null && rhd == null -> false
            else -> null
        }
    }

    /** Fire a catalog command. Physical-actuation ids (RDU_2/RDL_2/RDO/RDC) route through
     *  the ecarx device-api transport (System B); everything else through /ms-remote-control. */
    suspend fun send(
        cmd: Command,
        extraParams: List<ServiceParameter> = emptyList(),
        vehicle: VehicleRequest? = null,
    ): CallResult<RemoteControlResponse> =
        withContext(Dispatchers.IO) {
            guarded {
                val cfg = store.current()
                require(cfg.vin.isNotBlank()) { "Select a vehicle and try again." }
                require(vehicle == null || vehicle.vin == cfg.vin) { "Selected vehicle changed" }
                val target = if (cmd.securityControl != null || cmd == Command.SET_CHARGE_CURRENT) VehicleRequest(cfg.vin) else vehicle
                if (cmd == Command.SET_CHARGE_CURRENT) {
                    val amps = cmd.toRequest(extraParams = extraParams).setting.serviceParameters
                        .singleOrNull { it.key == "rcs.ac.current" }?.value?.toIntOrNull()
                    val bounds = (capabilities(cfg.vin) as? CallResult.Ok)?.value?.acCurrentRange
                    require(cfg.devMode && bounds != null && amps != null && amps in bounds) {
                        "This charging current is unavailable for the selected car."
                    }
                }
                cmd.securityControl?.let { feature ->
                    require(!feature.ownerOnly || cfg.isOwner) { "Only the vehicle owner can use this control." }
                    val equipment = (capabilities(cfg.vin) as? CallResult.Ok)?.value
                    require(equipment?.known == true) { "Couldn’t check which controls this car supports. Try again." }
                    require(feature.available(equipment, cfg.isOwner)) { "This control is unavailable for this car." }
                }
                // The vehicle only executes remote commands for the account's ONLINE
                // device. Stock heartbeats app/hb continuously; refresh our online
                // status right before the command so the TSP doesn't reject execution
                // (037005 "execution failed, please try again"). Best-effort.
                catchingFailure { com.openzeekr.app.net.AccountLogin(store).heartbeat() }
                // Issue #41: some commands (e.g. Sentry) the car silently ignores unless it is LOCKED,
                // yet the cloud still 200s - so the app used to report a false "done". Block only when the
                // car is POSITIVELY unlocked; an unknown/unavailable lock state fails open (we don't want a
                // transient status hiccup to block a command that would have worked).
                if (cmd.requiresLocked && isCarLocked(target, cfg) == false) {
                    error("The car must be locked for this to work. Lock it first, then try again.")
                }
                val response = if (cmd.serviceId == "RCS") {
                    // Charging (limit / start / stop) is its OWN service — ms-charge-manage, NOT
                    // ms-remote-control. Same body shape; different path. Routing RCS through
                    // ms-remote-control was the "charge setting returns error". (Captured 2026-09-16.)
                    if (cmd == Command.SET_CHARGE_CURRENT) {
                        val current = store.current()
                        require(current.devMode && current.vin == cfg.vin && current.userId == cfg.userId &&
                            current.accountUuid == cfg.accountUuid) { "Vehicle or account changed. Try again." }
                    }
                    val resp = client.api.sendChargeControl(cmd.toRequest(extraParams = extraParams), target)
                    resp.commandAcknowledgement(cmd.serviceId)
                } else if (cmd.usesSystemB) {
                    // Flat body, PUT /remote-control/vehicle/telematics/{vin}, ecarx success sentinel.
                    val resp = client.api.ecarxControl(cfg.vin, cmd.toEcarxRequest(cfg.userId, extraParams), vehicle)
                    if (!resp.ok || resp.data?.isRejected == true) {
                        error(vehicleRejection(resp.code?.toString(), resp.msg, resp.message))
                    }
                    resp.data ?: RemoteControlResponse(serviceId = cmd.serviceId)
                } else {
                    // Body = command/serviceId/setting{serviceParameters,...}; the account is
                    // identified by the bearer token + X-VIN header, not a body field.
                    cmd.securityControl?.let { feature ->
                        val current = store.current()
                        require(current.vin == cfg.vin && current.userId == cfg.userId && current.accountUuid == cfg.accountUuid &&
                            (!feature.ownerOnly || current.isOwner)) { "Vehicle or account changed. Try again." }
                    }
                    val resp = client.api.sendControl(cmd.toRequest(extraParams = extraParams), target)
                    resp.commandAcknowledgement(cmd.serviceId)
                }
                if (!response.operationId.isNullOrBlank()) {
                    switchReceipts.record(cfg.accountUuid.ifBlank { cfg.userId }, cfg.vin,
                        response.operationId, cmd.switchName(extraParams))
                }
                response
            }
        }

    /** Positive lock check for [Command.requiresLocked] gating (issue #41): true=locked ("1"),
     *  false=unlocked ("0"), null=unknown (status unavailable, empty, or any other value). The caller
     *  blocks only on a definite `false`, so a status failure fails open. Assumes [send] already
     *  heartbeated (online), so this read is fresh. */
    private suspend fun isCarLocked(vehicle: VehicleRequest?, selected: SecretsConfig): Boolean? {
        val status = catchingFailure {
            client.api.vehicleStatus(vehicle = vehicle).also {
                it.requireVehicleAcceptance("Vehicle status is unavailable.")
            }.data?.let { VehicleStatus.parse(it) }
        }.getOrNull()
        ProximityDiagnostics.vehicle(selected, store.current(), ProximityDiagnostics.Read.LOCK_CHECK, status)
        return when (status?.additionalVehicleStatus?.drivingSafetyStatus?.centralLockingStatus) {
            "1" -> true
            "0" -> false
            else -> null
        }
    }

    /** Per-VIN supported functions (drives button visibility). Fail-open on error. */
    suspend fun capabilities(vin: String): CallResult<com.openzeekr.app.net.model.VehicleCapabilities> = withContext(Dispatchers.IO) {
        guarded {
            val response = client.api.vehicleCapability(VehicleRequest(vin))
            response.requireVehicleAcceptance("Couldn’t check which controls this car supports.")
            com.openzeekr.app.net.model.VehicleCapabilityParse.parse(response.data)
        }
    }

    suspend fun fridgeStatus(vin: String = store.current().vin): CallResult<FridgeStatus> =
        withContext(Dispatchers.IO) {
            guarded {
                require(vin.isNotBlank() && store.current().vin == vin) { "Selected vehicle changed" }
                val response = client.api.fridgeStatus(VehicleRequest(vin))
                response.requireVehicleAcceptance("The car’s fridge status is unavailable.")
                FridgeStatus.fromVtm(response.data ?: error("The car’s fridge status is unavailable."))
            }
        }

    suspend fun sendFridge(
        protocol: FridgeProtocol,
        on: Boolean,
        temperature: Double,
        thermostat: Boolean,
        durationMinutes: Int?,
        temperatureLimits: FridgeTemperatureLimits,
        vin: String,
    ): CallResult<FridgeChange> {
        if (on && !temperatureLimits.allows(temperature)) {
            return CallResult.Err("Temperature is outside the refrigerator's supported range")
        }
        val target = if (on) temperature else temperatureLimits.normalize(temperature)
        val (command, parameters) = protocol.command(on, target, thermostat, durationMinutes)
        val sent = send(command, parameters, VehicleRequest(vin))
        if (sent is CallResult.Err) return sent
        if (protocol != FridgeProtocol.ZAJ) return CallResult.Ok(FridgeChange.AcceptedWithoutReadback)

        val pending = FridgeChange.AwaitingReport(on, target, thermostat, durationMinutes)
        val confirmed = awaitMatchingVehicleReport(8_000L, listOf(500L, 1_200L, 1_200L, 1_200L),
            selected = { store.current().vin == vin },
            read = { (fridgeStatus(vin) as? CallResult.Ok)?.value }, matches = pending::matches)
        currentCoroutineContext().ensureActive()
        if (store.current().vin != vin) return CallResult.Err("Selected vehicle changed")
        // The car accepted the command. A stale or missing status is inconclusive.
        return CallResult.Ok(confirmed?.let { FridgeChange.Confirmed(it) } ?: pending)
    }

    /** The car's connectivity data-plan usage (eSIM "traffic volume"). VIN via X-VIN header. */
    suspend fun trafficReport(vin: String): CallResult<com.openzeekr.app.net.model.TrafficReport> = withContext(Dispatchers.IO) {
        guarded {
            require(vin.isNotBlank() && store.current().vin == vin) { "Selected vehicle changed" }
            val response = client.api.trafficReport(VehicleRequest(vin))
            response.requireVehicleAcceptance("Vehicle data usage is unavailable.")
            response.data ?: error("Vehicle data usage is unavailable.")
        }
    }

    suspend fun chargeLimit(vin: String): CallResult<Int> = withContext(Dispatchers.IO) {
        guarded {
            require(vin.isNotBlank() && store.current().vin == vin) { "Selected vehicle changed" }
            val response = client.api.chargeLimit(VehicleRequest(vin))
            response.requireVehicleAcceptance("Charge limit unavailable")
            parseChargeLimitTenths(response.data) ?: error(response.message ?: "Charge limit unavailable")
        }
    }

    /**
     * Fetch the real vehicle status tree (lock/doors/SOC/range/climate/odometer/…).
     * A plain GET already returns real data; we heartbeat first (as with [send]) so
     * the cloud has us marked ONLINE and returns a fresh snapshot. VIN rides in the
     * X-VIN header; the query params (latest=false, target=new) mirror the stock app.
     */
    suspend fun status(vin: String = store.current().vin): CallResult<VehicleStatusBean> = withContext(Dispatchers.IO) {
        val selected = store.current()
        guarded {
            require(vin.isNotBlank() && selected.vin == vin) { "Selected vehicle changed" }
            catchingFailure { com.openzeekr.app.net.AccountLogin(store).heartbeat() }
            val resp = client.api.vehicleStatus(vehicle = VehicleRequest(vin))
            resp.requireVehicleAcceptance("Vehicle status is unavailable.")
            val obj = resp.data ?: error(resp.message ?: "status failed (code=${resp.code})")
            // PII-safe: log only the key STRUCTURE (names, never values like VIN/GPS/SOC) so an
            // unexpected shape can be diagnosed. The schema is static across polls, so log it only
            // when it first appears or actually changes - re-dumping the whole tree every poll spams.
            if (com.openzeekr.app.util.Logx.isHttpEnabled) {
                val keyTree = VehicleStatus.keyTree(obj)
                if (keyTree != lastStatusKeyTree) {
                    lastStatusKeyTree = keyTree
                    com.openzeekr.app.util.Logx.d("status", "keys=$keyTree")
                }
            }
            // `data` is a raw JsonObject; map it tolerantly (never throws on shape).
            VehicleStatus.parse(obj)
        }.also { result ->
            if (selected.vin == vin) ProximityDiagnostics.vehicle(selected, store.current(),
                ProximityDiagnostics.Read.STATUS, (result as? CallResult.Ok)?.value)
        }
    }

    /** Live control-mode state map (getVehicleState): sentry/valet = `vstdModeState` ("1"=on),
     *  visitor = `visitorModeState`, glovebox = `storageBoxStatus`, etc. (captured 2026-09-16).
     *  The raw `data` mixes strings, nulls and arrays, so we flatten tolerantly: primitives keep
     *  their content, and the glovebox array is reduced to a synthetic `gloveboxLocked` ("1"/"0")
     *  read off boxId 3's `status` — the toggles bind to that instead of the raw array. */
    suspend fun controlState(vin: String = store.current().vin): CallResult<Map<String, String>> = withContext(Dispatchers.IO) {
        guarded {
            val selected = store.current()
            require(vin.isNotBlank() && selected.vin == vin) { "Selected vehicle changed" }
            val response = client.api.remoteControlState(VehicleRequest(vin))
            response.requireVehicleAcceptance("Vehicle security status is unavailable.")
            val data = response.data ?: error("Vehicle security status is unavailable.")
            buildMap<String, String> {
                for ((k, v) in data) {
                    if (v is kotlinx.serialization.json.JsonNull) continue
                    (v as? kotlinx.serialization.json.JsonPrimitive)?.let { put(k, it.content) }
                }
                // storageBoxStatus: [{ "boxId":"3", "status":"0", ... }] → gloveboxLocked = boxId 3 status.
                (data["storageBoxStatus"] as? kotlinx.serialization.json.JsonArray)
                    ?.mapNotNull { it as? kotlinx.serialization.json.JsonObject }
                    ?.firstOrNull { box -> (box["boxId"] as? kotlinx.serialization.json.JsonPrimitive)?.content == "3" }
                    ?.let { box -> (box["status"] as? kotlinx.serialization.json.JsonPrimitive)?.content }
                    ?.let { put("gloveboxLocked", it) }
            }.also { fields ->
                if (selected.logBle && com.openzeekr.app.util.Logx.isBleEnabled) {
                    ProximityDiagnostics.sentry(selected, store.current(), fields)
                }
            }
        }
    }

    suspend fun awaitControlState(vin: String, control: com.openzeekr.app.net.model.SecurityControl, enabled: Boolean): Boolean =
        awaitMatchingVehicleReport(14_000L, listOf(500L, 1_400L, 1_400L, 2_500L, 4_000L),
            selected = { store.current().vin == vin },
            read = { (controlState(vin) as? CallResult.Ok)?.value?.let(control::reportedState) },
            matches = { it == enabled }) != null

    /** Garage lookup: the car's model / colour / render / nickname (best-effort). Also
     *  refreshes the persisted `isOwner` flag so provisioning picks owner vs shared correctly
     *  even on a session that logged in before that flag was captured. */
    suspend fun vehicleInfo(): CallResult<VehicleInfo?> = withContext(Dispatchers.IO) {
        guarded {
            // needSharedCar=true so SHARED cars are included (needSharedCar=false returns an empty
            // list for a shared-only account), and pick the entry matching the ACTIVE vin - not the
            // first one - so switching cars shows the right model/colour on the hero card.
            val account = store.current()
            val vin = account.vin
            val response = client.api.vehicleList(needSharedCar = true)
            response.requireVehicleAcceptance("Vehicle list unavailable")
            val all = VehicleGarage.confirmedList(response.data)
            // Reconcile the garage on every refresh: this is where a share that ENDED (car dropped
            // from the list) gets removed from the switcher, and if it was the active car the active
            // VIN/name repoint to a surviving car - otherwise the top bar stays stuck on the removed
            // car. A confirmed empty list clears the selection.
            val refs = all.mapNotNull { v ->
                v.vin?.takeIf { it.isNotBlank() }?.let {
                    // Name = the server-side nickname ONLY (blank when the car is unnamed). NEVER fall back
                    // to v.model here: that leaked the internal platform code ("CC1E") into carNickname and
                    // the top-bar title, and the "preserve custom names" merge then treated that code as a
                    // user name and refused the real nickname. Unnamed cars fall back to a friendly label at
                    // DISPLAY time (see AppRoot carName), not to a code.
                    com.openzeekr.app.config.VehicleRef(it, v.nickName ?: "", v.isOwner)
                }
            }
            if (store.reconcileGarage(refs, account))
                com.openzeekr.app.util.Logx.d("veh", "active car gone (share ended) -> repointed to …${store.current().vin.takeLast(4)}")
            val activeVin = store.current().vin
            if (vin.isNotBlank() && vin != activeVin) return@guarded null
            val info = all.firstOrNull { it.vin == activeVin } ?: return@guarded null
            com.openzeekr.app.util.Logx.d("veh",
                "vehicleInfo active vin=…${activeVin.takeLast(4)} -> model=${info.model} color=${info.colorName} " +
                "(of ${all.size} car(s): ${all.joinToString { "${it.model}/…${it.vin?.takeLast(4)}" }})")
            // The TSP vehicle-list is unreliable for BOTH identity fields: colorName is often null / a
            // material name that doesn't match a palette paint, and it carries no human model name (only an
            // internal platform code like "CC1E"), so the hero mis-tints and CarCatalog.forModel can't map
            // the car. The AUTHORITATIVE source for both is the azure config endpoint: data.exDecoration.
            // featureName ("Mystic Lilac"/"Tech Grey") and data.seriesName ("Zeekr 7GT EU"/"Zeekr 001 ...").
            // Prefer config values and keep the vehicle-list paint names and codes as additional candidates.
            val cfg = vehicleConfigInfo(activeVin)
            val paints = (cfg?.paintValues.orEmpty() + listOfNotNull(info.colorName) + info.alternatePaintValues).distinct()
            val colored = info.copy(
                colorName = paints.firstOrNull(),
                alternatePaintValues = paints.drop(1),
                model = cfg?.seriesName?.ifBlank { null } ?: info.model,
                rightHandDrive = cfg?.rightHandDrive,
                grilleFinish = cfg?.grilleFinish ?: info.grilleFinish,
            )
            // Garage reconciliation already persisted the selected vehicle's role. A detail
            // request can finish after a switch or sign-out and must never change it.
            val selected = store.current()
            colored.takeIf {
                selected.accessToken.isNotBlank() && selected.userId == account.userId &&
                    selected.accountUuid == account.accountUuid && selected.baseUrl == account.baseUrl && selected.vin == activeVin
            }
        }
    }

    /**
     * The car's REAL identity from the azure overseas-app config endpoint
     * (`GET {azureHost}/overseas-app/ucd/service/vehicle/config/{VIN}`): the exterior paint
     * (`data.exDecoration.featureName`, e.g. "Mystic Lilac" / "Tech Grey") AND the model series
     * (`data.seriesName`, e.g. "Zeekr 7GT EU" / "Zeekr 001 ..."). The TSP vehicle-list leaves colorName
     * null for many cars and carries no human model name (only an internal platform code like "CC1E"), so
     * this endpoint is the authoritative source for BOTH - one call, cached per VIN. Returns null on any
     * failure (auth/parse), in which case the hero keeps the vehicle-list values / model-default paint.
     */
    private suspend fun vehicleConfigInfo(vin: String): VehicleConfigInfo? {
        configCache[vin]?.let { return it }
        val info = catchingFailure {
            val url = "${store.current().azureHost}/overseas-app/ucd/service/vehicle/config/$vin"
            val data = client.api.vehicleConfig(url).data as? kotlinx.serialization.json.JsonObject
                ?: return@catchingFailure null
            fun str(v: kotlinx.serialization.json.JsonElement?) =
                (v as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            val exterior = data["exDecoration"] as? kotlinx.serialization.json.JsonObject
            val paints = listOf(str(exterior?.get("featureName")), str(exterior?.get("featureCode")))
                .filter { it.isNotBlank() }
            VehicleConfigInfo(
                paints, seriesName = str(data["seriesName"]), rightHandDrive = steeringSide(data),
                grilleFinish = reportedGrilleFinish(data),
            )
        }.getOrNull()
        if (info != null && info.paintValues.isNotEmpty()) configCache[vin] = info
        com.openzeekr.app.util.Logx.d("veh",
            "config for …${vin.takeLast(4)}: paint=${info?.paintValues?.firstOrNull() ?: "(none)"} " +
                "series=${info?.seriesName?.ifBlank { null } ?: "(none)"}")
        return info
    }

    /** Rename the car (cloud). vehicleId is optional; the backend also keys off X-VIN. */
    suspend fun renameVehicle(name: String, vehicleId: String? = null, vin: String = store.current().vin): CallResult<Unit> = withContext(Dispatchers.IO) {
        guarded {
            val response = client.api.modifyVehicle(ModifyVehicleRequest(id = vehicleId, vehNickname = name), VehicleRequest(vin))
            response.requireVehicleAcceptance()
            check(response.success == true || !response.code.isNullOrBlank() || response.data != null) {
                "The server didn’t confirm the new name."
            }
        }
    }
}

/**
 * Car-share invitations: accept (or decline) a car another owner shared with us, so the user no
 * longer has to open the stock app. Cloud-only accept - it grants this account's cloud access to
 * the car (status + remote control); the offline BLE digital key is provisioned separately.
 */
class ShareRepository(private val store: ConfigStore, private val client: ApiClient) {

    /**
     * Pending invitations addressed to this user (acceptlist, filtered to not-yet-accepted, unexpired).
     * The server keys the list on the recipient's user id; we don't know for certain whether that's the
     * JWT userId or the account uuid, so try userId first and fall back to accountUuid if it's empty.
     */
    suspend fun pending(): CallResult<List<com.openzeekr.app.net.model.ShareInvite>> = withContext(Dispatchers.IO) {
        guarded {
            val cfg = store.current()
            val ids = listOf(cfg.userId, cfg.accountUuid).filter { it.isNotBlank() }.distinct()
            check(ids.isNotEmpty()) { "Sign in again to check invitations." }
            var all = emptyList<com.openzeekr.app.net.model.ShareInvite>()
            var lookupError: CallResult.Err? = null
            for (id in ids) {
                val attempts = guarded {
                    val response = client.api.shareAcceptList(userId = id)
                    response.requireVehicleAcceptance("Invitations unavailable")
                    com.openzeekr.app.net.model.ShareInviteParse.parseConfirmed(response.data)
                }
                when (attempts) {
                    is CallResult.Ok -> all = attempts.value
                    is CallResult.Err -> { lookupError = attempts; continue }
                }
                com.openzeekr.app.util.Logx.d("share", "acceptlist(userId=…${id.takeLast(6)}): ${all.size} entr(y/ies)")
                if (all.isNotEmpty()) break
            }
            if (all.isEmpty() && lookupError != null) return@withContext lookupError
            val pending = all.filter { it.isPending() }
            com.openzeekr.app.util.Logx.d("share", "acceptlist total=${all.size} pending=${pending.size}" +
                (if (all.isNotEmpty()) " [" + all.joinToString { "${it.model}/accepted=${it.acceptTime != null}" } + "]" else ""))
            pending
        }
    }

    /**
     * Accept (or decline) an invitation. On accept we refresh the garage so the new car appears in
     * the switcher and make it the ACTIVE car. Returns the invite's VIN on success (null if declined).
     */
    suspend fun respond(invite: com.openzeekr.app.net.model.ShareInvite, accept: Boolean): CallResult<String?> =
        withContext(Dispatchers.IO) {
            guarded {
                val uid = store.current().userId
                val resp = client.api.shareAccept(
                    com.openzeekr.app.net.model.ShareAcceptRequest(
                        shareId = invite.shareId, toUserId = uid, isAccept = accept,
                    )
                )
                resp.requireAcknowledgement("Invitation response unconfirmed. Refresh your invitations.")
                com.openzeekr.app.util.Logx.d("share", "${if (accept) "accepted" else "declined"} shareId=${invite.shareId}")
                if (!accept) return@guarded null
                invite.vin
            }
        }

    suspend fun syncAcceptedCar(vin: String?, account: com.openzeekr.app.config.SecretsConfig): CallResult<Boolean> =
        withContext(Dispatchers.IO) {
            guarded {
                val current = store.current()
                check(current.accessToken.isNotBlank() && current.userId == account.userId &&
                    current.accountUuid == account.accountUuid && current.baseUrl == account.baseUrl) { "Account changed" }
                val response = client.api.vehicleList(needSharedCar = true)
                response.requireVehicleAcceptance("Vehicle list unavailable")
                val refs = VehicleGarage.confirmedList(response.data).map { car ->
                    com.openzeekr.app.config.VehicleRef(requireNotNull(car.vin), car.nickName.orEmpty(), car.isOwner)
                }
                store.reconcileGarage(refs, account, preferredVin = vin)
                vin != null && refs.any { it.vin == vin }
            }
        }

    /**
     * OWNER side: the car's current OUTGOING shares (who it's shared with), so the owner can see and
     * revoke them without the stock app. Keyed on the owner's user id (userId, falling back to the
     * account uuid, like [pending]).
     *
     * This is the owner's live roster - the stock "Car sharing" (Home) list; ENDED shares live behind a
     * separate history endpoint. We show everything the list returns and do NOT filter by `expireTime`:
     * permanent digital-key shares (shareType 2) come back with a stale `expireTime` in the past yet are
     * still active (the holder still has a working key), so filtering on it hid every real share (the
     * "I can't see who I shared with" bug - the list returned 5, all got dropped).
     */
    suspend fun myShares(): CallResult<List<com.openzeekr.app.net.model.ShareGrant>> = withContext(Dispatchers.IO) {
        guarded {
            val cfg = store.current()
            val ids = listOf(cfg.userId, cfg.accountUuid).filter { it.isNotBlank() }.distinct()
            check(ids.isNotEmpty()) { "Sign in to check vehicle sharing." }
            val grants = linkedMapOf<String, com.openzeekr.app.net.model.ShareGrant>()
            for (id in ids) {
                var page = 1
                while (true) {
                    val response = client.api.ownerShareList(userId = id, current = page, pageSize = 50, vehicle = VehicleRequest(cfg.vin))
                    response.requireVehicleAcceptance("Sharing list unavailable.")
                    val rows = com.openzeekr.app.net.model.ShareOwner.rows(response.data)
                        ?: error("The service did not return a sharing list.")
                    val items = com.openzeekr.app.net.model.ShareOwner.parseList(rows)
                    check(items.size == rows.size) { "The sharing list is incomplete." }
                    val before = grants.size
                    items.forEach { grants[it.shareId] = it }
                    if (rows.size < 50) break
                    check(grants.size > before && ++page <= 100) { "The sharing list is incomplete." }
                }
                if (grants.isNotEmpty()) break
            }
            grants.values.toList()
        }
    }

    /** Revoke a share the owner granted (ends the other person's access). Minimal body = {shareId}. */
    suspend fun revoke(share: com.openzeekr.app.net.model.ShareGrant): CallResult<Unit> = withContext(Dispatchers.IO) {
        guarded {
            val selected = store.current()
            val vehicle = VehicleRequest(selected.vin)
            require(vehicle.vin.isNotBlank()) { "Select the vehicle before changing sharing." }
            val resp = client.api.ownerShareCancel(
                com.openzeekr.app.net.model.OwnerCancelShareRequest(shareId = share.shareId), vehicle,
            )
            resp.requireVehicleAcceptance("Revocation was rejected.")
            val roster = (myShares() as? CallResult.Ok)?.value
                ?: error("Unable to confirm removal. Refresh sharing to check access.")
            val current = store.current()
            check(current.vin == selected.vin && current.accountUuid == selected.accountUuid && current.userId == selected.userId) {
                "The account or vehicle changed. Refresh sharing to check access."
            }
            check(roster.none { it.shareId == share.shareId }) { "This person still appears in the sharing list. Refresh to check again." }
            com.openzeekr.app.util.Logx.d("share", "revoked shareId=${share.shareId}")
            Unit
        }
    }

    /**
     * Share the car with someone by email. Minimalist: no pre-checks (we don't verify the address is a
     * registered Zeekr account) - we just fire the create and surface whatever the server says. On
     * success the invitee gets the share in their Zeekr inbox to accept; the digital key (if granted) is
     * provisioned on THEIR side when they accept, so the owner's create carries no key material.
     *
     * Grants the same four scopes the car's existing shares use (digital-key + remote-control + location
     * + album), shareType 2 (permanent). The owner and car are derived server-side (bearer + X-VIN
     * header). Returns Ok on an accepted create; the UI reloads the list and shows success/fail.
     */
    suspend fun createShare(email: String, vin: String): CallResult<Unit> = withContext(Dispatchers.IO) {
        guarded {
            val addr = email.trim()
            require(addr.contains('@') && addr.length >= 3) { "Enter a valid email address" }
            val cfg = store.current()
            require(vin.isNotBlank() && cfg.vin == vin) { "The selected vehicle changed." }
            val resp = client.api.ownerShareCreate(
                com.openzeekr.app.net.model.OwnerCreateShareRequest(
                    toUserEmail = addr,
                    toUserName = addr.substringBefore('@'),
                    shareType = 2,
                    serviceCodeList = listOf("digital-key", "remote-control", "view-vehicle-location", "view-vehicle-album"),
                    supportSubSharing = 0,
                    vin = vin,
                    systemType = "GEEA2.0",
                ), VehicleRequest(vin),
            )
            resp.requireAcknowledgement("Invitation unconfirmed. Refresh sharing before trying again.")
            com.openzeekr.app.util.Logx.d("share", "createShare(${addr.substringBefore('@')}@…) accepted")
            Unit
        }
    }
}

/**
 * OTA software-update CHECK (under development). Cloud-orchestration only - the car does the actual
 * GEEA FOTA download/flash itself; we can only ask "is a new version assigned?". Lives on the azure
 * overseas-app gateway, so it needs the overseas AK/SK (Frida-dumped) - without them it fails soft
 * (401 -> CallResult.Err), same as the inbox. Apply/confirm/progress are NOT implemented (need a live
 * capture while an update is actually available).
 */
class OtaRepository(private val store: ConfigStore, private val client: ApiClient) {
    suspend fun checkUpdate(vin: String): CallResult<com.openzeekr.app.net.model.OtaStatus> = withContext(Dispatchers.IO) {
        guarded {
            val cfg = store.current()
            require(vin.isNotBlank() && vin == cfg.vin) { "The selected vehicle changed." }
            // The versionV2 body wants the raw platform codes (modelCode=year, seriesCode/vehicleModelNo=
            // appModelCode); pull them from the vehicle-list for the active VIN.
            val all = VehicleGarage.parseAll(client.api.vehicleList(needSharedCar = true).data)
            val info = requireNotNull(all.firstOrNull { it.vin == vin }) { "The selected vehicle is missing from your garage." }
            val seriesCode = info.appModelCode.orEmpty()
            val url = "${cfg.azureHost.trimEnd('/')}/overseas-app/ota/os/versionV2"
            val resp = client.api.otaVersion(
                url,
                com.openzeekr.app.net.model.OtaVersionRequest(
                    modelCode = info.appYearCode.orEmpty(),
                    seriesCode = seriesCode,
                    vehicleModelNo = seriesCode,
                    vehicleVin = vin,
                ),
                VehicleRequest(vin),
            )
            // Server can answer HTTP 200 with success=false (data null) - e.g. a SHARED (non-owner)
            // account: code 3000013 "human-vehicle relationship cannot be operated". Don't parse null
            // into an empty status (that showed a silent "Current version: Unknown"); surface it. (#23)
            if (resp.success != true) {
                throw IllegalStateException(
                    if (resp.code == "3000013" || resp.msg?.contains("relationship", ignoreCase = true) == true)
                        "Software updates are managed by the car's owner account - not available on a shared key."
                    else resp.msg?.takeIf { it.isNotBlank() } ?: "the update check was rejected by the server",
                )
            }
            resp.requireAcknowledgement("Vehicle update status unavailable.")
            com.openzeekr.app.net.model.Ota.parse(resp.data)
        }
    }

    /**
     * Trigger the car-side FOTA download for the active car. The car usually auto-starts it, so this is a
     * manual kick (status still NEWBORN/NEW). Returns the fresh status after the call so the UI can poll.
     * The package download + flash happen on the car; we only orchestrate and read `newStatus`/`progress`.
     */
    suspend fun startDownload(vin: String): CallResult<com.openzeekr.app.net.model.OtaStatus> = withContext(Dispatchers.IO) {
        guarded {
            val cfg = store.current()
            require(vin.isNotBlank() && vin == cfg.vin) { "The selected vehicle changed." }
            val all = VehicleGarage.parseAll(client.api.vehicleList(needSharedCar = true).data)
            val info = requireNotNull(all.firstOrNull { it.vin == vin }) { "The selected vehicle is missing from your garage." }
            val seriesCode = info.appModelCode.orEmpty()
            val base = cfg.azureHost.trimEnd('/')
            client.api.otaDownload(
                    "$base/overseas-app/ota/os/download",
                    com.openzeekr.app.net.model.OtaActionRequest(vehicleModelNo = seriesCode, vehicleVin = vin),
                VehicleRequest(vin),
            ).requireAcknowledgement("Download request unconfirmed.")
            // Re-read status straight after so the UI reflects the new phase (DOWNLOAD-STARTED/PROGRESS).
            val resp = client.api.otaVersion(
                "$base/overseas-app/ota/os/versionV2",
                com.openzeekr.app.net.model.OtaVersionRequest(
                    modelCode = info.appYearCode.orEmpty(),
                    seriesCode = seriesCode,
                    vehicleModelNo = seriesCode,
                    vehicleVin = vin,
                ),
                VehicleRequest(vin),
            )
            resp.requireAcknowledgement("Vehicle update status unavailable.")
            com.openzeekr.app.net.model.Ota.parse(resp.data)
        }
    }

    /**
     * Install the downloaded update. [now] = "Install now" (installationOperation INSTALL, scheduledTime
     * null); else "Schedule install" (SCHEDULE_INSTALL) at [scheduledTime] ("yyyy-MM-dd HH:mm:ss", local).
     * NO confirm call - the disclaimer is a client-side gate; this one POST schedules/starts it. Reads the
     * current versionV2 first for the assignment id / order id / versions the body needs. Returns the fresh
     * status after. The car does the actual flash; HTTP 200 just means the command was accepted.
     */
    suspend fun install(vin: String, now: Boolean, scheduledTime: String? = null): CallResult<com.openzeekr.app.net.model.OtaStatus> =
        withContext(Dispatchers.IO) {
            guarded {
                val cfg = store.current()
                require(vin.isNotBlank() && vin == cfg.vin) { "The selected vehicle changed." }
                if (!now) require(!scheduledTime.isNullOrBlank()) { "No scheduled time" }
                val all = VehicleGarage.parseAll(client.api.vehicleList(needSharedCar = true).data)
                val info = requireNotNull(all.firstOrNull { it.vin == vin }) { "The selected vehicle is missing from your garage." }
                val seriesCode = info.appModelCode.orEmpty()
                val base = cfg.azureHost.trimEnd('/')
                val versionUrl = "$base/overseas-app/ota/os/versionV2"
                suspend fun check() = com.openzeekr.app.net.model.Ota.parse(
                    client.api.otaVersion(
                        versionUrl,
                        com.openzeekr.app.net.model.OtaVersionRequest(
                            modelCode = info.appYearCode.orEmpty(),
                            seriesCode = seriesCode, vehicleModelNo = seriesCode, vehicleVin = vin,
                        ),
                        VehicleRequest(vin),
                    ).also { it.requireAcknowledgement("Vehicle update status unavailable.") }.data
                )
                val st = check()
                val assignId = requireNotNull(st.availableAssignmentId) { "No assignment to install" }
                val orderId = requireNotNull(st.installationOrderId) { "No installation order" }
                client.api.otaInstallation(
                    "$base/overseas-app/ota/os/installation",
                    com.openzeekr.app.net.model.OtaInstallRequest(
                        availableAssignmentId = assignId,
                        installationOperation = if (now) "INSTALL" else "SCHEDULE_INSTALL",
                        installationOrderId = orderId,
                        scheduledTime = if (now) null else scheduledTime,
                        vehicleCurrentVersion = st.currentVersion.orEmpty(),
                        vehicleModelNo = seriesCode,
                        vehicleTargetVersion = st.targetVersion.orEmpty(),
                        vehicleVin = vin,
                    ),
                    VehicleRequest(vin),
                ).requireAcknowledgement("Installation request unconfirmed.")
                check()   // re-read so the UI reflects INSTALLATION-CONSENT-* immediately
            }
        }

    /**
     * Cancel/abort the current assignment (ota/os/cancel). Dev tool to clear a STUCK install: when the car
     * has finished but the cloud is frozen mid-install (synchronizeStatus=NOK, newStatus INSTALLATION-*),
     * remote control stays blocked. Cancel aborts the assignment so the cloud can re-sync. Does NOT finalize
     * the update. Returns the fresh status after. Reads versionV2 first for the assignment id / order / versions.
     */
    suspend fun cancel(vin: String): CallResult<com.openzeekr.app.net.model.OtaStatus> = withContext(Dispatchers.IO) {
        guarded {
            val cfg = store.current()
            require(vin.isNotBlank() && vin == cfg.vin) { "The selected vehicle changed." }
            val all = VehicleGarage.parseAll(client.api.vehicleList(needSharedCar = true).data)
            val info = requireNotNull(all.firstOrNull { it.vin == vin }) { "The selected vehicle is missing from your garage." }
            val seriesCode = info.appModelCode.orEmpty()
            val base = cfg.azureHost.trimEnd('/')
            val versionUrl = "$base/overseas-app/ota/os/versionV2"
            suspend fun check() = com.openzeekr.app.net.model.Ota.parse(
                client.api.otaVersion(
                    versionUrl,
                    com.openzeekr.app.net.model.OtaVersionRequest(
                        modelCode = info.appYearCode.orEmpty(),
                        seriesCode = seriesCode, vehicleModelNo = seriesCode, vehicleVin = vin,
                    ),
                    VehicleRequest(vin),
                ).also { it.requireAcknowledgement("Vehicle update status unavailable.") }.data
            )
            val st = check()
            val assignId = requireNotNull(st.availableAssignmentId) { "No assignment to cancel" }
            val orderId = requireNotNull(st.installationOrderId) { "No installation order" }
            client.api.otaCancel(
                "$base/overseas-app/ota/os/cancel",
                com.openzeekr.app.net.model.OtaCancelRequest(
                    availableAssignmentId = assignId,
                    installationOrderId = orderId,
                    vehicleCurrentVersion = st.currentVersion.orEmpty(),
                    vehicleModelNo = seriesCode,
                    vehicleTargetVersion = st.targetVersion.orEmpty(),
                    vehicleVin = vin,
                ),
                VehicleRequest(vin),
            ).requireAcknowledgement("Cancellation request unconfirmed.")
            check()
        }
    }
}

/**
 * Member message-center ("Inbox"): charging done/abnormal, alarm / abnormal parking,
 * remote-control results, low battery, OTA, marketing. On-demand paged REST on the same
 * gateway — there is no push of message bodies (FCM only deep-links). Endpoints and
 * response shapes are reversed but not yet verified live, so everything is tolerant.
 */
class InboxRepository(private val store: ConfigStore, private val client: ApiClient) {

    /** Inbox base URL, region-derived (…/overseas-app/member/inbox). See the companion note on auth. */
    private val INBOX: String get() = store.current().inboxUrl

    suspend fun messagePage(cursor: InboxCursor? = null): CallResult<InboxPage> = readPage(cursor, null)

    internal suspend fun pollMessages(poll: InboxPoll): CallResult<InboxPage> = readPage(null, poll)

    private suspend fun readPage(cursor: InboxCursor?, poll: InboxPoll?): CallResult<InboxPage> = withContext(Dispatchers.IO) {
        guarded {
            val pageSize = 30
            suspend fun fetch(category: String): List<InboxMessage> {
                val response = client.api.inbox(INBOX, pageNumber = cursor?.page ?: 1, pageSize = pageSize,
                    customTypeId = category, vin = "").checked()
                return if (poll == null) Inbox.parse(response.data) else Inbox.pollRows(response.data)
            }
            val first = cursor ?: run {
                require(store.current().overseasReady) { NOT_CONFIGURED }
                try {
                    com.openzeekr.app.net.AccountLogin(store).heartbeat()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // The inbox request can still succeed with the existing session.
                }
                val home = requireNotNull(client.api.inboxHome("$INBOX/home").checked().data) { "Missing inbox summary" }
                if (poll != null) return@guarded poll.read(home, android.os.SystemClock.elapsedRealtime(), pageSize, ::fetch)
                val categories = Inbox.homeCategories(home)
                if (categories.isEmpty()) return@guarded InboxPage(Inbox.parseHome(home), null)
                InboxCursor(1, categories)
            }
            readInboxPage(first, pageSize, ::fetch)
        }
    }

    private fun <T> BaseResponse<T>.checked(): BaseResponse<T> {
        check(success != false && (success == true || code == null || code in setOf("000000", "0", "200"))) {
            msg ?: message ?: "Inbox request failed ($code)"
        }
        return this
    }

    private suspend fun fetchSummary(): InboxReadSummary {
        val home = client.api.inboxHome("$INBOX/home").checked()
        return Inbox.readSummary(requireNotNull(home.data) { "Missing inbox summary" })
    }

    suspend fun readSummary(): CallResult<InboxReadSummary> = withContext(Dispatchers.IO) {
        guarded {
            require(store.current().overseasReady) { NOT_CONFIGURED }
            catchingFailure { com.openzeekr.app.net.AccountLogin(store).heartbeat() }
            fetchSummary()
        }
    }

    suspend fun unreadCount(): CallResult<Int> = when (val result = readSummary()) {
        is CallResult.Ok -> CallResult.Ok(result.value.knownUnread)
        is CallResult.Err -> result
    }

    suspend fun markRead(id: String): CallResult<Unit> = withContext(Dispatchers.IO) {
        guarded {
            require(store.current().overseasReady) { NOT_CONFIGURED }
            client.api.inboxMarkRead("$INBOX/$id").checked()
            Unit
        }
    }

    /** Read visible messages and walk deeper pages of categories with outstanding unread counts. */
    suspend fun markAllRead(visible: List<InboxMessage>): CallResult<Unit> = withContext(Dispatchers.IO) {
        guarded {
            val cfg = store.current()
            require(cfg.overseasReady) { NOT_CONFIGURED }
            val summary = fetchSummary()
            val marked = mutableSetOf<String>()
            suspend fun mark(id: String) {
                if (id !in marked) {
                    client.api.inboxMarkRead("$INBOX/$id").checked()
                    marked.add(id)
                }
            }
            val visibleUnread = summary.reconcile(visible).filterNot { it.read }
            visibleUnread.mapNotNull { it.id }.forEach { mark(it) }
            for ((category, count) in summary.counts) {
                var remaining = count - visibleUnread.filter { it.category == category }.mapNotNull { it.id }.distinct().size
                for (page in 1..MARK_ALL_MAX_PAGES) {
                    if (remaining <= 0) break
                    val response = client.api.inbox(INBOX, pageNumber = page, pageSize = MARK_PAGE_SIZE, customTypeId = category, vin = "").checked()
                    val rows = Inbox.parse(response.data)
                    for (row in rows) {
                        val id = row.id ?: continue
                        if (!row.read && id !in marked) {
                            mark(id)
                            remaining--
                        }
                    }
                    if (rows.size < MARK_PAGE_SIZE) break
                }
            }
            // Keep the bulk fallback for regions that support it. The UI verifies the subsequent readback.
            try {
                client.api.inboxReadAll("$INBOX/read-all", com.openzeekr.app.net.model.MarkAllReadRequest(vin = cfg.vin.ifBlank { null }))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Individual PUTs above are the supported path in regions without this endpoint.
            }
            Unit
        }
    }

    private companion object {
        /**
         * The inbox lives on a SEPARATE "overseas-app" backend — an Azure zeekr.eu gateway,
         * not the TSP gateway (which 404s) and not overseas-app.lynkco.com (a marketing site
         * that returns HTML). See INBOX_HOST_FINDINGS.md.
         *
         * ⚠️ AUTH DIFFERS: this host does NOT accept the TSP X-SIGNATURE(prod_secret)+X-VIN
         * scheme our interceptors add. It needs its own header set — Authorization (bearer,
         * which we have) + app-authorization + a static App-Code token + appSecret=zeekr_tis +
         * Tmp-Tenant-Code + appId=TSP + appCode=eu-app + Client-Id + language/country, with vin
         * as a @Query (already sent). Until a dedicated app-BFF client with those headers is
         * wired, this call reaches the right host but 401s. Tracked as back-burner.
         */
        const val NOT_CONFIGURED = "Notifications need your overseas-app keys — add them in Settings › App secrets."

        // markAllRead page-walk bounds (per category with unread).
        const val MARK_PAGE_SIZE = 30
        const val MARK_ALL_MAX_PAGES = 40   // safety cap (~1200 msgs/category) in case unReadNum is stale
    }
}

/**
 * Journey log: the car's trip history (distance / energy / duration / odometer) with an
 * optional per-trip GPS track. Read-only paged REST on the TSP gateway (ms-vehicle-trail),
 * same bearer + X-SIGNATURE + X-VIN signing the interceptors add for every other call.
 */
/** Shown when the flaky trail service kept timing out (504) across every retry — tap Reload again. */
const val JOURNEY_UPSTREAM_DOWN =
    "The trip-history service is busy (it timed out). This is server-side and usually clears on a " +
        "retry — tap Reload."

class JourneyRepository(private val store: ConfigStore, private val client: ApiClient) {

    /**
     * Read the car's journey-log RECORDING switch (true = recording on). The live state is carried by
     * the same getVehicleState object that drives sentry/valet - field `journalLogState` ("1"=on/"0"=off).
     * Returns null when the field is absent (so the UI shows "unknown" rather than a wrong state).
     */
    suspend fun loggingEnabled(vin: String): CallResult<Boolean?> = withContext(Dispatchers.IO) {
        guarded {
            val cfg = store.current()
            require(vin.isNotBlank() && cfg.vin == vin) { "Select a vehicle and try again." }
            com.openzeekr.app.net.model.Journey.parseLoggingState(client.api.remoteControlState(VehicleRequest(vin)).also { it.requireVehicleAcceptance() }.data)
        }
    }

    /**
     * Turn journey-log recording on/off. Routed through the generic remote-control request (serviceId
     * "JOU", command start/stop) to ms-vehicle-trail's journalLog/onOff - the same body shape every other
     * toggle uses (NOT the CN-only ihu/jou/switch paths, which 404 on the EU gateway). It is
     * vehicle-relayed, so a 200 means ACCEPTED/queued; it applies when the car is awake and the UI
     * re-reads [loggingEnabled] (journalLogState) to confirm.
     */
    suspend fun setLogging(vin: String, on: Boolean): CallResult<Unit> = withContext(Dispatchers.IO) {
        guarded {
            val cfg = store.current()
            require(vin.isNotBlank() && cfg.vin == vin) { "Select a vehicle and try again." }
            catchingFailure { com.openzeekr.app.net.AccountLogin(store).heartbeat() }
            val resp = client.api.journalLogOnOff(
                com.openzeekr.app.net.model.RemoteControlRequest(
                    command = if (on) "start" else "stop",
                    serviceId = "JOU",
                    setting = com.openzeekr.app.net.model.RemoteControlSetting(
                        serviceParameters = listOf(
                            // key "jou", value "1" = open/record, "2" = close/off (traced from stock
                            // OPEN_DRIVING_LOG / CLOSE_DRIVING_LOG command builders).
                            com.openzeekr.app.net.model.ServiceParameter(key = "jou", value = if (on) "1" else "2"),
                        ),
                    ),
                ),
                VehicleRequest(vin),
            )
            resp.commandAcknowledgement("JOU")
            com.openzeekr.app.util.Logx.d("journey", "setLogging(${if (on) "on" else "off"}) accepted (queued; confirm via readback)")
            Unit
        }
    }

    /** One [page] (1-based) of trips over the last [days], newest first. Body matches the documented
     *  `ForPageRequestBean {current,pageSize,startTime,endTime,lastId}` (PROFILE_SERVICES_FINDINGS.md).
     *  The `ms-vehicle-trail` upstream is FLAKY — it 504s intermittently (the stock app hits the same
     *  504 and the user just keeps tapping Reload until it returns). So we auto-retry a transient 5xx
     *  up to [attempts] times before surfacing an error; the UI then offers a manual Reload too.
     *  Owner-only server-side (gated in UI). */
    suspend fun trips(
        page: Int = 1, pageSize: Int = 10, days: Int = 90, attempts: Int = 20,
        startMs: Long? = null, endMs: Long? = null,
    ): CallResult<com.openzeekr.app.net.model.JourneyPage> = withContext(Dispatchers.IO) {
        guarded {
            val cfg = store.current()
            require(cfg.vin.isNotBlank()) { "Select a vehicle and try again." }
            val now = System.currentTimeMillis()
            // Explicit [startMs]/[endMs] (the export date-range picker) override the rolling [days] window
            // the list view uses. Export only the chosen range so a multi-year history isn't pulled whole.
            val body = com.openzeekr.app.net.model.JourneyPageRequest(
                current = page,
                pageSize = pageSize,
                startTime = startMs ?: (now - days * 86_400_000L),
                endTime = endMs ?: now,
                lastId = -1,
            )
            var last: Throwable? = null
            repeat(attempts) { attempt ->
                val r = catchingFailure { client.api.journeyTrips(body) }
                if (r.isSuccess) {
                    val response = r.getOrThrow()
                    response.requireVehicleAcceptance("Journey history is unavailable.")
                    val raw = requireNotNull(response.data) { "Journey history is unavailable." }
                    val pageData = com.openzeekr.app.net.model.Journey.parseTripsPage(raw, requestedPage = page)
                    // Issue #39 diagnostic (PII-safe: counts + top-level keys only, never trip coords/
                    // odometer). Lets a report distinguish "server returned no trips" (car-side: trip
                    // logging / location off, or nothing in the window) from a response shape we failed to
                    // parse (server `total` > 0 but we parsed 0). When empty, the data keys show the shape.
                    val meta = raw as? kotlinx.serialization.json.JsonObject
                    val total = (meta?.get("total") as? kotlinx.serialization.json.JsonPrimitive)?.content
                    com.openzeekr.app.util.Logx.d(
                        "journey",
                        "trips page=$page parsed=${pageData.trips.size} pages=${pageData.pages} " +
                            "total=${total ?: "?"} window=${days}d" +
                            if (pageData.trips.isEmpty()) " EMPTY data.keys=[${meta?.keys?.joinToString() ?: "not-an-object"}]" else "",
                    )
                    return@guarded pageData
                }
                last = r.exceptionOrNull()
                val code = (last as? retrofit2.HttpException)?.code()
                if (code != 500 && code != 502 && code != 503 && code != 504) throw last!! // real error → fail now
                if (attempt < attempts - 1) kotlinx.coroutines.delay(600L)
            }
            error(JOURNEY_UPSTREAM_DOWN)
        }
    }

    /** The GPS track for a single trip (optional detail). */
    suspend fun trackpoints(reportTime: Long, tripId: Int): CallResult<List<com.openzeekr.app.net.model.JourneyTrackpoint>> =
        withContext(Dispatchers.IO) {
            guarded {
                val response = client.api.journeyTrackpoints(reportTime, tripId)
                response.requireVehicleAcceptance("Trip coordinates are unavailable.")
                com.openzeekr.app.net.model.Journey.parseTrackpoints(requireNotNull(response.data) { "Trip coordinates are unavailable." })
            }
        }
}

class SentryRepository(private val store: ConfigStore, private val client: ApiClient) {

    suspend fun events(startMs: Long, endMs: Long): CallResult<List<SentryVideoDetail>> =
        withContext(Dispatchers.IO) {
            sentryGuarded {
                val cfg = store.current()
                val params = mapOf(
                    "alarmVin" to cfg.vin,
                    "alarmStartTime" to startMs.toString(),
                    "alarmEndTime" to endMs.toString(),
                    "pageNo" to "1",
                    "pageSize" to "999",
                )
                val response = client.api.sentryEvents(params)
                response.requireVehicleAcceptance("Sentry events are unavailable.")
                requireNotNull(response.data?.items) { "The service omitted the Sentry event list." }
            }
        }

    /** Ask the car to upload specific event clips to the cloud first. */
    suspend fun requestUpload(ids: List<Long>): CallResult<Unit> = withContext(Dispatchers.IO) {
        sentryGuarded { client.api.sentryRequestUpload(SentryUploadReq(ids)).requireVehicleAcceptance() }
    }

    /**
     * Get a playable clip URL for [id]: if the event already has one, return it;
     * otherwise ask the car to upload it and poll the event list (over [startMs]..
     * [endMs]) until the cloud URL appears. Returns the direct video URL to download.
     */
    suspend fun prepareDownload(id: Long, startMs: Long, endMs: Long): CallResult<String> =
        withContext(Dispatchers.IO) {
            try {
                var url = videoUrlFor(id, startMs, endMs)
                if (url == null) {
                    client.api.sentryRequestUpload(SentryUploadReq(listOf(id))).requireVehicleAcceptance()
                    var tries = 0
                    while (url == null && tries < 40) {   // ~2 min at 3s
                        kotlinx.coroutines.delay(3000); tries++
                        url = videoUrlFor(id, startMs, endMs)
                    }
                }
                url?.let { CallResult.Ok(it) } ?: CallResult.Err("clip not ready after upload (timed out)")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CallResult.Err(sentryMessage(e))
            }
        }

    private suspend fun videoUrlFor(id: Long, startMs: Long, endMs: Long): String? =
        when (val result = events(startMs, endMs)) {
            is CallResult.Err -> error(result.message)
            is CallResult.Ok -> result.value.firstOrNull { it.id == id }?.alarmVideoUrl
        }

    /** Obtain RTC join params for a live view. Rendering still needs the RTC
     *  provider SDK behind the returned appId (not yet identified). */
    suspend fun liveToken(roomId: String): CallResult<String> = withContext(Dispatchers.IO) {
        sentryGuarded {
            val cfg = store.current()
            val response = client.api.sentryLiveToken(SentryLiveTokenReq(roomId, cfg.deviceIdentifier))
            response.requireVehicleAcceptance("Live view is unavailable.")
            val token = response.data?.accessToken?.takeIf { it.isNotBlank() } ?: error("Live view is unavailable.")
            client.api.sentryLaunchLive(cfg.vin).requireVehicleAcceptance("Live view could not start.")
            token
        }
    }
}

/**
 * Send-to-car navigation: push a POI to the car's built-in nav (cloud/TSP, not BLE). The car
 * loads the destination when it next syncs (delivery is server-queued, result carries a msgId).
 * Coordinates are raw WGS-84 — no client-side GCJ02/"mars" conversion. VIN travels in X-VIN.
 */
class NavRepository(private val store: ConfigStore, private val client: ApiClient) {

    /** Push [name] @ ([lat],[lon]) WGS-84 to the car. [address]/[city] are optional labels. */
    suspend fun sendToCar(
        lat: Double, lon: Double, name: String, address: String = "", city: String = "", vin: String,
    ): CallResult<Unit> = withContext(Dispatchers.IO) {
        guarded {
            val cfg = store.current()
            require(vin.isNotBlank() && cfg.vin == vin) { "The selected vehicle changed. Share the destination again." }
            val resp = client.api.sendToCar(
                com.openzeekr.app.net.model.SendToCarRequest(
                    address = address,
                    city = city,
                    content = "",
                    csys = "WGS-84",
                    longitude = lon,
                    latitude = lat,
                    name = name.ifBlank { "Destination" },
                    source = "zeekr",
                ), VehicleRequest(vin),
            )
            resp.requireVehicleAcceptance("The car didn’t accept the destination.")
            require(resp.success == true || resp.code == "000000" || resp.data != null || !resp.sessionId.isNullOrBlank()) {
                "Zeekr’s service didn’t confirm receipt of the destination."
            }
            Unit
        }
    }
}

/**
 * Car-side schedules on the `ms-charge-manage` service (a SEPARATE plane from ms-remote-control,
 * like the on-demand charge control). Two independent schedule types:
 *
 *  - SCHEDULED CHARGING — V1 "charging plan": a SINGLE daily window per timerId (start/end time +
 *    the keep-charging `target` mode). command "start"=enabled, "stop"=disabled. NO serviceId.
 *    (The V2 "booking charge" plane 400s on this EU car, so V1 is what actually applies.)
 *  - DEPARTURE / "booking travel" — CRUD list of precondition-by-departure-time plans.
 *    serviceId "ZAO"; command "start"=create, "edit"=update, "stop"=delete (identify by btId).
 *
 * Shapes reconstructed clean-room from the stock `VclEnergyApi` retrofit interface and the
 * `BookingTravelSetting`/`ChargingPlanRequestBean` beans (see SCHEDULE_TRACE_FINDINGS.md).
 * Every call heartbeats first (as [RemoteControlRepository.send] does) so the TSP has us ONLINE.
 */
class ScheduleRepository(private val store: ConfigStore, private val client: ApiClient) {

    // ---- scheduled charging (V1 charging-plan; single daily window per timerId) ----

    /** Read the single charging window for the selected vehicle. */
    suspend fun chargePlan(vin: String): CallResult<ChargingPlanV1> = withContext(Dispatchers.IO) {
        guarded {
            requireSelectedVehicle(vin)
            catchingFailure { com.openzeekr.app.net.AccountLogin(store).heartbeat() }
            readChargePlan(VehicleRequest(vin))
        }
    }

    private suspend fun readChargePlan(vehicle: VehicleRequest): ChargingPlanV1 {
        requireSelectedVehicle(vehicle.vin)
        val response = client.api.getChargingPlan(vehicle)
        requireSelectedVehicle(vehicle.vin)
        response.requireVehicleAcceptance("Charge schedule read failed")
        return requireNotNull(response.data) { "The car hasn’t reported its charging schedule." }.validated()
    }

    /** Submit a window once, then wait briefly for the exact setting to appear in the read-back. */
    suspend fun setChargePlan(
        vin: String,
        enabled: Boolean,
        startTime: String,
        endTime: String,
        keepCharging: Boolean,
        previous: ChargingPlanV1,
    ): CallResult<ChargePlanConfirmation> = withContext(Dispatchers.IO) {
        guarded {
            requireSelectedVehicle(vin)
            val vehicle = VehicleRequest(vin)
            val request = chargePlanRequest(enabled, startTime, endTime, keepCharging, previous)
            catchingFailure { com.openzeekr.app.net.AccountLogin(store).heartbeat() }
            val response = client.api.setChargingPlan(request, vehicle)
            response.requireVehicleAcceptance("The car didn’t accept the charging schedule.")
            if (response.success != true && response.code != "000000" && response.sessionId == null && response.data == null) {
                error(response.msg ?: response.message ?: "Charge schedule write failed (code=${response.code})")
            }
            val confirmed = withTimeoutOrNull(CHARGE_CONFIRMATION_TIMEOUT_MS) {
                awaitChargePlan(request) { readChargePlan(vehicle) }
            }
            requireSelectedVehicle(vin)
            ChargePlanConfirmation(request, confirmed)
        }
    }

    /** Re-check an accepted write without queuing it a second time. */
    suspend fun checkChargePlan(vin: String, request: ChargingPlanV1Request): CallResult<ChargePlanConfirmation> =
        when (val result = chargePlan(vin)) {
            is CallResult.Ok -> CallResult.Ok(ChargePlanConfirmation(request, result.value.takeIf { it.confirms(request) }))
            is CallResult.Err -> result
        }

    private fun requireSelectedVehicle(vin: String) {
        require(vin.isNotBlank()) { "VIN not configured" }
        require(store.current().vin == vin) { "Selected vehicle changed" }
    }

    // ---- departure / booking-travel schedules ----

    private val departuresMutex = Mutex()
    private val pendingDepartureSlots = mutableMapOf<String, MutableSet<Int>>()

    suspend fun hasPendingDeparture(vin: String): Boolean =
        departuresMutex.withLock { !pendingDepartureSlots[vin].isNullOrEmpty() }

    /** List the current departure schedules (may be empty). */
    suspend fun departures(vin: String, refreshSession: Boolean = true): CallResult<List<BookingTravelSetting>> =
        withContext(Dispatchers.IO) {
            guarded {
                require(vin.isNotBlank() && vin == store.current().vin) { "Selected vehicle changed" }
                departuresMutex.withLock {
                    requireSelectedVehicle(vin)
                    if (refreshSession) catchingFailure { com.openzeekr.app.net.AccountLogin(store).heartbeat() }
                    readDepartures(VehicleRequest(vin))
                }
            }
        }

    private suspend fun readDepartures(vehicle: VehicleRequest): List<BookingTravelSetting> {
        val response = client.api.getTravelPlans(vehicle)
        response.requireVehicleAcceptance("Departure schedule list unavailable")
        require(response.success == true || response.code == "000000" || (response.code == null && response.data != null)) {
            response.msg ?: response.message ?: "Departure schedule list unavailable"
        }
        val list = requireNotNull(response.data) { "Departure schedule list unavailable" }
        val visible = list.filter { it.displaySts == 1 }
        pendingDepartureSlots[vehicle.vin]?.removeAll(visible.map { it.btId }.toSet())
        return visible
    }

    /** Create a departure schedule in the first free slot (command "start"). */
    suspend fun createDeparture(vin: String, setting: BookingTravelSetting): CallResult<Boolean> =
        sendTravel(vin, CMD_CREATE, setting)

    /** Update an existing departure schedule (command "edit"); [setting].btId picks the entry. */
    suspend fun updateDeparture(vin: String, setting: BookingTravelSetting): CallResult<Boolean> =
        sendTravel(vin, CMD_UPDATE, setting)

    /** Delete a departure schedule (command "stop"); [setting].btId picks the entry. */
    suspend fun deleteDeparture(vin: String, setting: BookingTravelSetting): CallResult<Boolean> =
        sendTravel(vin, CMD_DELETE, setting.copy(sts = 0, displaySts = 0))

    /** Reserve and submit once. Confirmation retries only the list read, including for delete. */
    private suspend fun sendTravel(
        vin: String,
        command: String,
        setting: BookingTravelSetting,
    ): CallResult<Boolean> =
        withContext(Dispatchers.IO) {
            guarded {
                require(vin.isNotBlank() && vin == store.current().vin) { "Selected vehicle changed" }
                val expected = departuresMutex.withLock {
                    catchingFailure { com.openzeekr.app.net.AccountLogin(store).heartbeat() }
                    val vehicle = VehicleRequest(vin)
                    val pending = pendingDepartureSlots.getOrPut(vin) { mutableSetOf() }
                    val target = if (command == CMD_CREATE) {
                        val slot = nextDepartureSlot(readDepartures(vehicle), pending)
                            ?: error("All five departure schedule slots are in use or pending")
                        // A queued create may be absent from read-back. Reserve its slot before the POST
                        // so a lost response cannot cause the next create to reuse it in this session.
                        pending.add(slot)
                        setting.copy(btId = slot)
                    } else {
                        require(setting.btId > 0) { "Departure schedule has no valid ID" }
                        setting
                    }
                    val resp = client.api.setTravelPlan(
                        com.openzeekr.app.net.model.SetTravelPlanRequest(command = command, serviceId = SERVICE_ID_TRAVEL, setting = target),
                        vehicle,
                    )
                    val sessionId = resp.data?.sessionId ?: resp.sessionId
                    try {
                        resp.requireVehicleAcceptance("The car didn’t accept the departure schedule.")
                        require(resp.success == true || resp.code == "000000" || sessionId != null) {
                            "Zeekr’s service didn’t confirm receipt of the departure schedule."
                        }
                    } catch (rejection: IllegalStateException) {
                        if (command == CMD_CREATE) pending.remove(target.btId)
                        throw rejection
                    }
                    target
                }
                withTimeoutOrNull(12_000L) {
                    for (gap in listOf(500L, 1_000L, 2_000L, 3_000L, 4_000L)) {
                        delay(gap)
                        requireSelectedVehicle(vin)
                        val read = departures(vin, refreshSession = false)
                        if (read !is CallResult.Ok) continue
                        val slot = read.value.firstOrNull { it.btId == expected.btId }
                        if (if (command == CMD_DELETE) slot == null else slot?.matchesDeparture(expected) == true) return@withTimeoutOrNull true
                    }
                    false
                } ?: false
            }
        }

    private fun requireVin() = require(store.current().vin.isNotBlank()) { "VIN not configured" }

    private companion object {
        const val SERVICE_ID_TRAVEL = "ZAO"   // booking-travel (departure) service id
        const val CMD_CREATE = "start"
        const val CMD_UPDATE = "edit"
        const val CMD_DELETE = "stop"
        const val CHARGE_CONFIRMATION_TIMEOUT_MS = 20_000L
    }
}
