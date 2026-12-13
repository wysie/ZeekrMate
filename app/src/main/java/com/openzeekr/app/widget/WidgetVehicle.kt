package com.openzeekr.app.widget

import com.openzeekr.app.net.model.ChargeAction
import com.openzeekr.app.net.model.FindCarMode
import com.openzeekr.app.net.model.VehicleCapabilities
import org.json.JSONArray
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.openzeekr.app.Deps
import com.openzeekr.app.DepsHolder
import com.openzeekr.app.config.SecretsConfig
import com.openzeekr.app.net.model.GrilleFinish
import com.openzeekr.app.net.model.VehicleMapPosition
import com.openzeekr.app.net.model.VehicleInfo
import com.openzeekr.app.net.model.TrunkReading
import com.openzeekr.app.net.model.trunkReading
import com.openzeekr.app.remote.CallResult
import com.openzeekr.app.remote.VehicleSnapshot
import com.openzeekr.app.net.model.FridgeProtocol
import com.openzeekr.app.ui.VehicleShortcut
import com.openzeekr.app.ui.readFridgeOn
import com.openzeekr.app.ui.carAddressKey
import com.openzeekr.app.ui.resolveCarAddress
import com.openzeekr.app.ui.CarCatalog
import kotlinx.coroutines.async
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit

internal data class WidgetSelection(val account: String, val vin: String) {
    val key = "$account/$vin"

    companion object {
        fun from(cfg: SecretsConfig): WidgetSelection? {
            if (cfg.accessToken.isBlank() || cfg.vin.isBlank()) return null
            return WidgetSelection(cfg.accountUuid.ifBlank { cfg.userId }, cfg.vin)
        }
    }
}

private data class WidgetAppearance(
    val selection: WidgetSelection?,
    val name: String,
    val theme: String,
    val distanceUnit: String,
    val paint: String?,
    val grille: GrilleFinish?,
    val shortcuts: List<String>?,
)

internal data class WidgetIdentity(val model: String, val paint: Int, val grille: GrilleFinish)

internal data class WidgetReport(
    val battery: Int?,
    val rangeKm: Double?,
    val locked: Boolean?,
    val climate: Boolean?,
    val charging: Boolean,
    val trunk: TrunkReading,
    val chargePortOpen: Boolean?,
    val canOpenPort: Boolean,
    val canClosePort: Boolean,
    val reportedAt: Long?,
    val checkedAt: Long?,
    val position: VehicleMapPosition?,
    val positionAt: Long?,
    val locationIssue: com.openzeekr.app.net.model.VehicleLocationIssue?,
    val moving: Boolean,
    val addressKey: String?,
    val address: String?,
)

internal enum class WidgetRefreshResult { UPDATED, LOCATION_PENDING, RETRYABLE, UNAVAILABLE }

internal object WidgetVehicle {
    private const val PREFS = "zeekrmate_widget_vehicle"
    private const val WORK = "zeekrmate-widget-update"
    private val sync = Mutex()
    // Only reuse the exact in-memory vehicle report whose settings read failed.
    private var waitingForLocation: Pair<WidgetSelection, Long?>? = null
    val revision = MutableStateFlow(0L)

    private fun cache(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun read(context: Context, selection: WidgetSelection, key: String): JSONObject? =
        cache(context).getString("${selection.key}:$key", null)?.let { runCatching { JSONObject(it) }.getOrNull() }

    private fun write(context: Context, selection: WidgetSelection, key: String, entry: JSONObject) {
        val name = "${selection.key}:$key"
        val value = entry.toString()
        val prefs = cache(context)
        if (prefs.getString(name, null) == value) return
        prefs.edit().putString(name, value).apply()
        revision.update { it + 1 }
    }

    private fun JSONObject.mapPosition(): VehicleMapPosition? = VehicleMapPosition.restore(
        latitude = (opt("latitude") as? Number)?.toDouble(),
        longitude = (opt("longitude") as? Number)?.toDouble(),
        approximate = optBoolean("approximatePosition"),
        lastKnown = optBoolean("lastKnownPosition"),
    )

    fun report(context: Context, selection: WidgetSelection): WidgetReport? =
        read(context, selection, "report")?.let { value ->
            // Legacy updatedAt could come from either clock. Keep its readings until the next check.
            val checkedAt = (value.opt("checkedAt") as? Number)?.toLong()
            WidgetReport(
                battery = (value.opt("battery") as? Number)?.toInt(),
                rangeKm = (value.opt("rangeKm") as? Number)?.toDouble(),
                locked = value.opt("locked") as? Boolean,
                climate = value.opt("climate") as? Boolean,
                charging = value.optBoolean("charging"),
                trunk = TrunkReading(value.opt("trunkOpen") as? Boolean, value.opt("trunkLocked") as? Boolean),
                chargePortOpen = value.opt("chargePortOpen") as? Boolean,
                canOpenPort = value.optBoolean("canOpenPort", false),
                canClosePort = value.optBoolean("canClosePort", false),
                reportedAt = (value.opt("reportedAt") as? Number)?.toLong(),
                checkedAt = checkedAt,
                position = value.mapPosition(),
                positionAt = (value.opt("positionAt") as? Number)?.toLong()?.takeIf { checkedAt != null },
                locationIssue = com.openzeekr.app.net.model.VehicleLocationIssue.entries.firstOrNull { it.name == value.optString("locationIssue") },
                moving = value.optBoolean("moving"),
                addressKey = value.optString("addressKey").takeIf(String::isNotEmpty),
                address = value.optString("address").takeIf(String::isNotEmpty),
            )
        }

    @Synchronized
    fun rememberAddress(context: Context, selection: WidgetSelection, key: String, address: String) {
        val entry = read(context, selection, "report") ?: return
        val position = entry.mapPosition() ?: return
        if (carAddressKey(position.coordinates, Locale.getDefault()) == key) {
            write(context, selection, "report", entry.put("addressKey", key).put("address", address))
        }
    }

    fun identity(context: Context, selection: WidgetSelection): WidgetIdentity? =
        read(context, selection, "identity")?.let { value ->
            val model = value.optString("model").takeIf { it.isNotBlank() } ?: return null
            val grille = GrilleFinish.entries.firstOrNull { it.name == value.optString("grille") }
                ?: GrilleFinish.BODY_COLOUR
            WidgetIdentity(model, value.optInt("paint"), grille)
        }

    fun rememberIdentity(context: Context, selection: WidgetSelection, info: VehicleInfo) {
        if (info.vin != selection.vin) return
        val model = CarCatalog.findModel(info.model, info.appModelCode, info.appInnerCode) ?: return
        val paint = CarCatalog.colorFor(model, info.colorName, info.alternatePaintValues).color.toArgb()
        val grille = info.grilleFinish ?: GrilleFinish.BODY_COLOUR
        write(context, selection, "identity", JSONObject().put("model", model.key).put("paint", paint).put("grille", grille.name))
    }

    fun artworkColor(cfg: SecretsConfig, identity: WidgetIdentity): Color {
        val model = CarCatalog.findModel(identity.model, null, null) ?: return Color(identity.paint)
        val paint = cfg.vehiclePaintOverrides[cfg.vin] ?: return Color(identity.paint)
        return CarCatalog.colorFor(model, null, emptyList(), paint).color
    }

    fun sentry(context: Context, selection: WidgetSelection): Boolean? =
        read(context, selection, "sentry")?.opt("enabled") as? Boolean

    private val locatorKeys = listOf("rvsEnable", "privacyMode", "gpsstate")

    fun locationRestriction(context: Context, selection: WidgetSelection): com.openzeekr.app.net.model.VehicleLocationIssue? {
        val settings = read(context, selection, "locatorSettings") ?: return null
        return com.openzeekr.app.net.model.VehicleLocationIssue.fromSettings(locatorKeys.associateWith { settings.optString(it) })
    }

    @Synchronized
    fun rememberControlState(context: Context, selection: WidgetSelection, state: Map<String, String>) {
        val settings = read(context, selection, "locatorSettings") ?: JSONObject()
        for (key in locatorKeys) {
            val value = (if (key == "gpsstate") state[key] ?: state["carLocatorActive"] else state[key])?.trim()
            if (value == "0" || value == "1" || (key == "privacyMode" && value == "2")) settings.put(key, value)
        }
        write(context, selection, "locatorSettings", settings)
        val restriction = locationRestriction(context, selection)
        val entry = read(context, selection, "report")
        if (entry != null && restriction != null) {
            for (key in listOf("latitude", "longitude", "address", "addressKey", "positionAt")) entry.remove(key)
            write(context, selection, "report", entry.put("locationIssue", restriction.name))
        }
        rememberSentry(context, selection, com.openzeekr.app.net.model.SecurityControl.SENTRY.reportedState(state))
    }

    fun rememberSentry(context: Context, selection: WidgetSelection, enabled: Boolean?) {
        write(context, selection, "sentry", JSONObject().put("enabled", enabled))
    }

    @Synchronized
    fun record(context: Context, selection: WidgetSelection, snapshot: VehicleSnapshot?, includePosition: Boolean = true) {
        val s = snapshot?.takeIf { it.vin == selection.vin } ?: return
        val restriction = locationRestriction(context, selection)
        val issue = s.error?.let { restriction ?: com.openzeekr.app.net.model.VehicleLocationIssue.fromService(it) }
        if (issue != null) {
            val entry = read(context, selection, "report") ?: JSONObject()
            if (issue.suppressCachedPosition || !includePosition) {
                for (key in listOf("latitude", "longitude", "address", "addressKey", "positionAt")) entry.remove(key)
            } else if (entry.has("latitude")) {
                entry.put("lastKnownPosition", true)
            }
            write(context, selection, "report", entry.put("locationIssue", issue.name))
            return
        }
        val status = s.status ?: return
        val checkedAt = s.checkedAt ?: return
        val reportedAt = status.updateTime?.takeIf { it in 1_000_000_000_000L..checkedAt + 60_000 }
        val last = report(context, selection)
        if (reportedAt != null && last?.reportedAt != null && reportedAt < last.reportedAt) return
        if (reportedAt == null && last?.checkedAt != null && checkedAt < last.checkedAt) return
        val basic = status.basicVehicleStatus
        val position = if (includePosition && restriction == null) VehicleMapPosition.fromReport(basic?.position, last?.position) else null
        val addressKey = position?.let { carAddressKey(it.coordinates, Locale.getDefault()) }
        val address = last?.address?.takeIf { last.addressKey == addressKey && addressKey != null }
        val additional = status.additionalVehicleStatus
        val electric = additional?.electricVehicleStatus
        val range = electric?.distanceToEmptyOnBatteryOnly?.toDoubleOrNull()?.takeIf { it > 0 }
            ?: basic?.distanceToEmpty?.toDoubleOrNull()
        val battery = (electric?.stateOfCharge?.takeIf(String::isNotBlank) ?: electric?.chargeLevel)
            ?.toFloatOrNull()?.takeIf { it in 0f..100f }?.toInt()
        val trunk = additional?.drivingSafetyStatus.trunkReading()
        write(
            context, selection, "report",
            JSONObject().put("battery", battery).put("rangeKm", range?.takeIf { it.isFinite() && it >= 0 })
                .put("locked", s.locked).put("climate", additional?.climateStatus?.preClimateActive)
                .put("charging", electric?.chargingActive == true)
                .put("trunkOpen", trunk.open).put("trunkLocked", trunk.locked)
                .put("chargePortOpen", electric?.chargePortOpen)
                .put("canOpenPort", electric?.availableChargeAction == ChargeAction.OPEN_PORT)
                .put("canClosePort", electric?.canClosePort == true)
                .put("locationIssue", restriction?.name)
                .put("positionAt", position?.let { if (it.lastKnown) last?.positionAt else reportedAt })
                .put("lastKnownPosition", position?.lastKnown).put("approximatePosition", position?.approximate)
                .put("addressKey", addressKey.takeIf { address != null }).put("address", address)
                .put("latitude", position?.coordinates?.first).put("longitude", position?.coordinates?.second)
                .put("moving", (basic?.speed ?: 0) > 0)
                .put("reportedAt", reportedAt).put("checkedAt", checkedAt),
        )
    }

    fun hasFridge(context: Context, selection: WidgetSelection): Boolean =
        read(context, selection, "shortcutSupport")?.optBoolean("fridge") == true

    fun portControl(context: Context, selection: WidgetSelection): Boolean? =
        read(context, selection, "shortcutSupport")?.opt("port") as? Boolean

    fun findCarModes(context: Context, selection: WidgetSelection?, equipment: VehicleCapabilities? = null): Set<FindCarMode> {
        if (selection == null) return emptySet()
        if (equipment?.known == true) return equipment.findCarModes
        val modes = read(context, selection, "shortcutSupport")?.optJSONArray("findCarModes") ?: return emptySet()
        val names = (0 until modes.length()).map { modes.optString(it) }
        return FindCarMode.entries.filterTo(mutableSetOf()) { it.name in names }
    }

    fun climateControl(context: Context, selection: WidgetSelection): Boolean? =
        read(context, selection, "shortcutSupport")?.opt("climate") as? Boolean

    fun sentryControl(context: Context, selection: WidgetSelection): Boolean? =
        read(context, selection, "shortcutSupport")?.opt("sentryControl") as? Boolean

    fun fridgePower(context: Context, selection: WidgetSelection): Boolean? =
        read(context, selection, "fridgePower")?.opt("on") as? Boolean

    fun rememberFridge(context: Context, selection: WidgetSelection, on: Boolean?) =
        write(context, selection, "fridgePower", JSONObject().put("on", on))

    fun observe(context: Context, deps: Deps) {
        val appearance = deps.config.config.map { cfg ->
            WidgetAppearance(
                WidgetSelection.from(cfg), cfg.carNickname, cfg.theme, cfg.distanceUnit,
                cfg.vehiclePaintOverrides[cfg.vin], cfg.vehicleGrilleOverrides[cfg.vin], cfg.vehicleShortcuts[cfg.vin],
            )
        }.distinctUntilChanged()
        deps.appScope.launch {
            combine(appearance, deps.vehicleState.snapshot, deps.capabilities.state) { current, snapshot, capabilities ->
                Triple(current.selection, snapshot, capabilities)
            }.collect { (selection, snapshot, capabilities) ->
                val widgetPlaced = placed(context)
                if (selection != null) {
                    record(context, selection, snapshot, includePosition = widgetPlaced)
                    val caps = capabilities.forVehicle(selection.vin)
                    if (caps.known) write(context, selection, "shortcutSupport",
                        JSONObject().put("fridge", caps.fridge).put("port", caps.chargeCover)
                            .put("findCarModes", JSONArray(caps.findCarModes.map { it.name }))
                            .put("sentryControl", caps.sentry).put("climate", caps.climate))
                }
                if (widgetPlaced) QuickActionWidget.refreshAll(context)
            }
        }
    }

    fun placed(context: Context): Boolean = AppWidgetManager.getInstance(context)
        .getAppWidgetIds(ComponentName(context, QuickActionWidgetReceiver::class.java)).isNotEmpty()

    fun enqueue(context: Context, delayMs: Long = 0L, forSelection: WidgetSelection? = null, locationRetry: Boolean = false) {
        val selection = forSelection ?: run {
            val deps = (context.applicationContext as? DepsHolder)?.deps ?: return
            WidgetSelection.from(deps.config.current()) ?: return
        }
        val request = OneTimeWorkRequestBuilder<WidgetRefreshWorker>()
            .setInputData(androidx.work.workDataOf("selection" to selection.key, "locationRetry" to locationRetry))
            .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        val workName = if (locationRetry) "$WORK-location-${selection.key}" else "$WORK-${selection.key}"
        WorkManager.getInstance(context).enqueueUniqueWork(workName, ExistingWorkPolicy.KEEP, request)
    }

    /** A report can arrive before the settings that allow its coordinates to be displayed. */
    internal suspend fun recordRefresh(
        context: Context, selection: WidgetSelection, snapshot: VehicleSnapshot?,
        vehicleRead: CallResult<*>?, locatorSettings: Deferred<CallResult<*>>, currentSelection: () -> WidgetSelection?,
    ): WidgetRefreshResult {
        val settings = try {
            locatorSettings.await()
        } finally {
            // A settings timeout still leaves a valid battery/range reading. record() applies
            // the last confirmed privacy restriction, including when the parent is cancelled.
            if (currentSelection() == selection) record(context, selection, snapshot)
        }
        if (currentSelection() != selection) return WidgetRefreshResult.UNAVAILABLE
        return when (vehicleRead) {
            is CallResult.Ok -> if (settings is CallResult.Ok) WidgetRefreshResult.UPDATED else WidgetRefreshResult.LOCATION_PENDING
            is CallResult.Err -> if (vehicleRead.transient) WidgetRefreshResult.RETRYABLE else WidgetRefreshResult.UNAVAILABLE
            null -> WidgetRefreshResult.UNAVAILABLE
        }
    }

    suspend fun refresh(context: Context, deps: Deps, selection: WidgetSelection, timeout: Long = 8_000L,
                        worker: Boolean = false, locationRetry: Boolean = false): WidgetRefreshResult {
        if (WidgetSelection.from(deps.config.current()) != selection) return WidgetRefreshResult.UNAVAILABLE
        val capabilityRead = deps.capabilities.ensureLoaded()
        var outcome = WidgetRefreshResult.RETRYABLE
        withTimeoutOrNull(timeout) {
            sync.withLock {
                if (WidgetSelection.from(deps.config.current()) != selection) {
                    outcome = WidgetRefreshResult.UNAVAILABLE
                    return@withLock
                }
                coroutineScope {
                    val locatorSettings = async {
                        val result = deps.control.controlState(selection.vin)
                        if (result is CallResult.Ok && WidgetSelection.from(deps.config.current()) == selection) {
                            rememberControlState(context, selection, result.value)
                        }
                        result
                    }
                    val cached = deps.vehicleState.snapshot.value?.takeIf {
                        locationRetry && it.vin == selection.vin && it.error == null &&
                            waitingForLocation == (selection to it.checkedAt)
                    }
                    launch {
                        val result = cached?.status?.let { CallResult.Ok(it) } ?: deps.vehicleState.refresh(selection.vin)
                        if (WidgetSelection.from(deps.config.current()) != selection) return@launch
                        val report = deps.vehicleState.snapshot.value
                        if (result is CallResult.Ok) {
                            waitingForLocation = selection to report?.checkedAt
                            outcome = WidgetRefreshResult.LOCATION_PENDING
                        }
                        outcome = recordRefresh(context, selection, report, result, locatorSettings) {
                            WidgetSelection.from(deps.config.current())
                        }
                        if (outcome != WidgetRefreshResult.LOCATION_PENDING) waitingForLocation = null
                        if (outcome == WidgetRefreshResult.UPDATED) resolveWidgetAddress(context, deps, selection)
                    }
                    val wantsFridge = deps.config.current().vehicleShortcuts[selection.vin]
                        ?.contains(VehicleShortcut.FRIDGE.name) != false
                    if (cached == null) launch {
                        fun selected() = WidgetSelection.from(deps.config.current()) == selection
                        val hadFridge = wantsFridge && hasFridge(context, selection)
                        val needIdentity = identity(context, selection) == null
                        suspend fun vehicleInfo() = (deps.control.vehicleInfo() as? CallResult.Ok)?.value
                            ?.takeIf { it.vin == selection.vin }
                        // Overlap the two requests for a known fridge without asking every car for identity.
                        val info = if (hadFridge || needIdentity) async { vehicleInfo() } else null
                        var refreshPower = hadFridge
                        var power: Boolean? = null
                        try {
                            if (wantsFridge) capabilityRead?.join()
                            if (!selected()) return@launch
                            val caps = deps.capabilities.state.value.forVehicle(selection.vin)
                            refreshPower = wantsFridge && (caps.fridge || hadFridge)
                            if (!refreshPower && !needIdentity) return@launch
                            val vehicle = (if (info != null) info.await() else vehicleInfo()) ?: return@launch
                            if (!selected()) return@launch
                            rememberIdentity(context, selection, vehicle)
                            if (refreshPower) power = when (caps.fridgeProtocolFor(vehicle)) {
                                FridgeProtocol.ZAJ -> (deps.control.fridgeStatus(selection.vin) as? CallResult.Ok)?.value?.on
                                FridgeProtocol.ZAE -> readFridgeOn(context, selection.key)
                                null -> null
                            }
                        } finally {
                            // A failed or timed-out power read cannot verify the previous icon.
                            if (refreshPower && selected()) rememberFridge(context, selection, power)
                        }
                    }
                }
            }
        }
        if (!worker && outcome == WidgetRefreshResult.LOCATION_PENDING) enqueue(context, forSelection = selection, locationRetry = true)
        return outcome
    }

    /** Resolve the address on refresh even if the launcher has suspended the widget composition. */
    private suspend fun resolveWidgetAddress(context: Context, deps: Deps, selection: WidgetSelection) {
        val report = report(context, selection) ?: return
        val coordinates = report.position?.coordinates ?: return
        val locale = Locale.getDefault()
        val key = carAddressKey(coordinates, locale)
        if (report.moving || (report.addressKey == key && report.address != null)) return
        val address = resolveCarAddress(context, coordinates, locale) ?: return
        if (WidgetSelection.from(deps.config.current()) == selection) rememberAddress(context, selection, key, address)
    }

}

class WidgetRefreshWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val deps = (applicationContext as? DepsHolder)?.deps ?: return Result.success()
        val selection = WidgetSelection.from(deps.config.current()) ?: return Result.success()
        if (inputData.getString("selection") != selection.key || !WidgetVehicle.placed(applicationContext)) return Result.success()
        val result = WidgetVehicle.refresh(applicationContext, deps, selection, worker = true,
            locationRetry = runAttemptCount > 0 || inputData.getBoolean("locationRetry", false))
        if (WidgetSelection.from(deps.config.current()) != selection || !WidgetVehicle.placed(applicationContext)) return Result.success()
        QuickActionWidget.refreshAll(applicationContext)
        return when (result) {
            WidgetRefreshResult.UPDATED -> Result.success()
            WidgetRefreshResult.UNAVAILABLE -> Result.failure()
            WidgetRefreshResult.LOCATION_PENDING, WidgetRefreshResult.RETRYABLE -> if (runAttemptCount < MAX_RETRIES) Result.retry() else Result.failure()
        }
    }

    private companion object {
        const val MAX_RETRIES = 2
    }
}
