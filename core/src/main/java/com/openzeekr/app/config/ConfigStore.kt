package com.openzeekr.app.config

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import com.openzeekr.app.util.Logx
import java.util.UUID

/** Old installations stored two lists. Preserve the key list order and merge only identical
 * named circles. The next normal write persists just savedLocations, even after deleting all. */
internal fun Json.decodeStoredConfig(raw: String): SecretsConfig {
    val document = parseToJsonElement(raw).jsonObject
    val config = decodeFromJsonElement<SecretsConfig>(document)
    if ("savedLocations" in document) return config

    fun zones(key: String) = document[key]?.let { decodeFromJsonElement<List<GeoZone>>(it) }.orEmpty().toSet()
    val key = zones("proximityExclusionZones")
    val sentry = zones("sentryExclusionZones")
    return config.copy(savedLocations = (key + sentry).map {
        SavedLocation(it, skipSentry = it in sentry, pauseKey = it in key)
    })
}

/**
 * Single source of truth for [SecretsConfig], persisted in
 * EncryptedSharedPreferences. Nothing sensitive is ever compiled in.
 *
 * Supports import/export of the exact `zeekr_secrets.json` shape so an existing
 * dump can be loaded, and the current config saved back out.
 */
class ConfigStore private constructor(private val prefs: SharedPreferences) {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }

    private val _config = MutableStateFlow(load())
    val config: StateFlow<SecretsConfig> = _config.asStateFlow()

    private fun load(): SecretsConfig {
        // First run (nothing persisted yet): seed from the baked build defaults.
        val raw = prefs.getString(KEY_CONFIG, null)
        val loaded = if (raw == null) {
            SecretsConfig.fromBuildDefaults()
        } else {
            runCatching { json.decodeStoredConfig(raw) }.getOrElse {
                // Preserve the original encrypted value before identity alignment
                // or any subsequent update can replace it with defaults.
                check(prefs.edit().putString("unreadable_${UUID.randomUUID()}", raw)
                    .remove(KEY_CONFIG).commit()) { "Unable to preserve damaged settings" }
                SecretsConfig.fromBuildDefaults().signedOut()
            }
        }

        val safe = loaded.withoutPassword()
        if (loaded !== safe) prefs.edit().putString(KEY_CONFIG, json.encodeToString(SecretsConfig.serializer(), safe)).apply()
        return safe.let(::backfillBakedSecrets)
            .let(::ensureDeviceId)
            .let(::migrateDebugLogging)
            .apply {
                // Log validation failures but allow loading (catches bad baked secrets).
                validate().forEach { Logx.w("config", "Load validation warning: $it") }
            }
    }

    /**
     * Fill any app-global secret that is blank in the persisted config from the baked
     * build defaults (secrets.properties). This lets a NEW baked secret (e.g. one added
     * to secrets.properties after an install already exists) reach an upgraded build
     * without wiping the user's stored account. Only blanks are filled — user-set values
     * always win.
     */
    private fun backfillBakedSecrets(cfg: SecretsConfig): SecretsConfig {
        val region = com.openzeekr.app.net.Region.byCode(cfg.regionCode)
        val na = com.openzeekr.app.util.NativeSecrets
        val (access, secret) = na.loginKeys(region)
        val d = SecretsConfig.fromBuildDefaults().copy(
            hmacAccessKey = access,
            hmacSecretKey = secret,
            prodSecret = na.prodSecret(region.extractorRegion),
            baseUrl = region.tspBaseUrl, azureHost = region.azureHost, xchangerHost = region.xchangerHost,
            countryCode = region.countryCode, projectId = region.projectId, snsRegion = region.snsRegion,
        )
        return cfg.copy(
            hmacAccessKey = cfg.hmacAccessKey.ifBlank { d.hmacAccessKey },
            hmacSecretKey = cfg.hmacSecretKey.ifBlank { d.hmacSecretKey },
            passwordPublicKey = cfg.passwordPublicKey.ifBlank { d.passwordPublicKey },
            prodSecret = cfg.prodSecret.ifBlank { d.prodSecret },
            vinKey = cfg.vinKey.ifBlank { d.vinKey },
            vinIv = cfg.vinIv.ifBlank { d.vinIv },
            xchangerSignSecret = cfg.xchangerSignSecret.ifBlank { d.xchangerSignSecret },
            overseasAccessKey = cfg.overseasAccessKey.ifBlank { d.overseasAccessKey },
            overseasSecretKey = cfg.overseasSecretKey.ifBlank { d.overseasSecretKey },
            email = cfg.email.trim().ifBlank { d.email },
            userId = cfg.userId.ifBlank { d.userId },
            accountUuid = cfg.accountUuid.ifBlank { d.accountUuid },
            // Region/host fields: the user's selected region must SURVIVE a restart, so only backfill a
            // blank one from the baked default (a truly fresh/migrated config). Overwriting these every
            // launch reset non-EU users back to the EU gateway and undid the region picker. The picker
            // (setRegion) and Settings remain the only ways to change region.
            baseUrl = cfg.baseUrl.ifBlank { d.baseUrl },
            regionCode = cfg.regionCode.ifBlank { d.regionCode },
            countryCode = cfg.countryCode.ifBlank { d.countryCode },
            projectId = cfg.projectId.ifBlank { d.projectId },
            azureHost = cfg.azureHost.ifBlank { d.azureHost },
            xchangerHost = cfg.xchangerHost.ifBlank { d.xchangerHost },
            snsRegion = cfg.snsRegion.ifBlank { d.snsRegion },
            appInstanceId = cfg.appInstanceId.ifBlank { d.appInstanceId },
        )
    }

    /**
     * One-time migration from the old single [SecretsConfig.debugLogging] toggle to the two
     * independent [SecretsConfig.logHttp] / [SecretsConfig.logBle] gates. A user who had debug
     * logging ON (and neither new gate set yet) keeps BOTH categories on. Only touches config
     * when it applies; otherwise returns it unchanged.
     */
    private fun migrateDebugLogging(cfg: SecretsConfig): SecretsConfig =
        if (cfg.debugLogging && !cfg.logHttp && !cfg.logBle) cfg.copy(logHttp = true, logBle = true)
        else cfg

    /**
     * Sign out = wipe everything that identifies or authenticates the user from this device: the
     * account (email/password), every session token, the VIN, the car nickname, and the device
     * identifiers (so a re-login mints a fresh device slot). Keeps only the region-static extracted
     * app keys (so the app stays configured and can log in again) - NOT the account. The digital key
     * is wiped separately by DkProvisioning, with cloud revocation for a signed-in account.
     */
    @Synchronized
    fun signOut() {
        val editor = prefs.edit()
        prefs.all.keys.filter { it.startsWith("unreadable_") }.forEach { editor.remove(it) }
        persist(ensureDeviceId(current().signedOut()), editor)
    }

    /** Persist the proximity calibration anchors measured during a legacy 4-step walk (dBm).
     *  All-zero clears the calibration (falls back to the fixed sensitivity presets). */
    fun setProximityCalibration(nearRssi: Int, farRssi: Int, insideRssi: Int = 0) =
        update {
            it.copy(
                calibNearRssi = nearRssi,
                calibFarRssi = farRssi,
                calibInsideRssi = insideRssi,
                calibDirectThresholds = false,
            )
        }

    /** Persist direct phone-control unlock/lock RSSI thresholds measured at the user's chosen spots.
     *  Clears any manual dBm overrides and resets presets so the measured spots apply verbatim.
     *  When [expectedVin] / [expectedUserId] are supplied, validates atomically under the store lock. */
    @Synchronized
    fun setPhoneProximityCalibration(
        unlockRssi: Int,
        lockRssi: Int,
        expectedVin: String? = null,
        expectedUserId: String? = null,
    ): Boolean {
        val cur = _config.value
        if (expectedVin != null && cur.vin != expectedVin) return false
        if (expectedUserId != null && cur.userId != expectedUserId) return false
        persist(
            ensureDeviceId(
                cur.copy(
                    calibNearRssi = unlockRssi,
                    calibFarRssi = lockRssi,
                    calibInsideRssi = 0,
                    calibDirectThresholds = true,
                    customUnlockRssi = 0,
                    customLockRssi = 0,
                    proximitySensitivity = "close",
                    lockSensitivity = "close",
                ),
            ),
        )
        return true
    }

    /** Nudge the active approach-unlock threshold by [deltaDb] (+1 = closer, -1 = further).
     *  Always preserves the minimum [SecretsConfig.LOCK_RSSI_GAP_DB] dB gap to walk-away lock. */
    @Synchronized
    fun nudgeUnlockRssi(deltaDb: Int) = update { cur ->
        val nextUnlock = (cur.sensitivityUnlockRssi + deltaDb)
            .coerceIn(SecretsConfig.MIN_UNLOCK_RSSI, SecretsConfig.MAX_UNLOCK_RSSI)
        val curLock = cur.sensitivityLockRssi
        val nextLock = curLock.coerceAtMost(nextUnlock - SecretsConfig.LOCK_RSSI_GAP_DB)
            .coerceAtLeast(SecretsConfig.MIN_LOCK_RSSI)
        cur.copy(
            customUnlockRssi = nextUnlock,
            customLockRssi = if (cur.customLockRssi < 0 || nextLock != curLock) nextLock else cur.customLockRssi,
        )
    }

    /** Nudge the active walk-away lock threshold by [deltaDb] (+1 = closer/sooner, -1 = further/later).
     *  Clamped at least [SecretsConfig.LOCK_RSSI_GAP_DB] dB weaker than the current unlock threshold. */
    @Synchronized
    fun nudgeLockRssi(deltaDb: Int) = update { cur ->
        val maxLock = cur.sensitivityUnlockRssi - SecretsConfig.LOCK_RSSI_GAP_DB
        val nextLock = (cur.sensitivityLockRssi + deltaDb)
            .coerceIn(SecretsConfig.MIN_LOCK_RSSI, maxLock)
        cur.copy(customLockRssi = nextLock)
    }

    /** Clear calibration and manual overrides, turning proximity off until re-enabled. */
    fun clearProximityCalibration() =
        update {
            it.copy(
                calibNearRssi = 0,
                calibFarRssi = 0,
                calibInsideRssi = 0,
                calibDirectThresholds = false,
                customUnlockRssi = 0,
                customLockRssi = 0,
                proximitySensitivity = "close",
                lockSensitivity = "close",
                proximityEnabled = false,
            )
        }

    /** Compare the original entry under the same lock as persistence. A stale editor can't
     * restore a removed location or overwrite a newer selection of rules. */
    @Synchronized
    fun changeLocation(original: SavedLocation?, replacement: SavedLocation?): Boolean {
        val current = _config.value
        val entries = current.savedLocations.toMutableList()
        val index = if (original == null) -1 else entries.indexOf(original)
        if (original != null && index < 0) return false
        if (replacement != null && entries.withIndex().any { (i, item) ->
                i != index && item.zone == replacement.zone
            }) return false
        when {
            replacement == null && index >= 0 -> entries.removeAt(index)
            replacement == null -> return false
            index >= 0 -> entries[index] = replacement
            else -> entries.add(replacement)
        }
        update { it.copy(savedLocations = entries) }
        return true
    }

    /**
     * Switch the ACTIVE car (multi-car). Repoints [SecretsConfig.vin]/isOwner/carNickname to the
     * chosen entry in [SecretsConfig.vehicles], so every cloud call (status, remote-control, inbox)
     * follows the selected car. No-op if the VIN isn't in the list. NOTE: this does NOT move the BLE
     * digital key - that stays provisioned for whichever car it was set up on; switching here is for
     * the cloud features. Callers should refresh vehicle status afterward.
     */
    fun setActiveVehicle(vin: String) = update { cur ->
        val v = cur.vehicles.firstOrNull { it.vin == vin } ?: return@update cur
        cur.copy(vin = v.vin, isOwner = v.isOwner, carNickname = v.name.ifBlank { cur.carNickname.takeIf { v.vin == cur.vin }.orEmpty() })
    }

    /**
     * Reconcile the stored garage with the authoritative vehicle-list from the server. Adds newly
     * shared cars, DROPS cars that are gone (e.g. a share that just ended), and preserves the user's
     * per-car custom names. If the currently-active VIN is no longer on the account (its share ended
     * while it was selected), the active car is repointed to the first surviving car so the top-bar
     * name/VIN don't stay stuck on the removed car. Call only with a validated garage response.
     * An explicitly empty garage clears the selection. Returns true if the active VIN changed.
     */
    @Synchronized
    fun reconcileGarage(fresh: List<VehicleRef>, requestedBy: SecretsConfig, preferredVin: String? = null): Boolean {
        val current = _config.value
        check(current.accessToken.isNotBlank() && current.userId == requestedBy.userId &&
            current.accountUuid == requestedBy.accountUuid && current.baseUrl == requestedBy.baseUrl) { "Account changed" }
        val before = current.vin
        if (fresh.isEmpty()) {
            update { it.copy(vehicles = emptyList(), vin = "", carNickname = "", isOwner = false) }
            return before.isNotEmpty()
        }
        update { cur ->
            // Name resolution per car: the SERVER nickname is authoritative (renames are pushed to the
            // server), so it wins whenever present. Only when the server sends no name do we keep the prior
            // local name - this covers the brief gap after an in-app rename before the server echoes it back
            // (and a rename whose server push failed). `takeUnless(looksLikePlatformCode)` HEALS the old bug
            // where a leaked "CC1E"-style code stuck in the stored name forever and masked the real nickname.
            val merged = fresh.map { f ->
                val prior = cur.vehicles.firstOrNull { it.vin == f.vin }
                    ?.takeUnless { looksLikePlatformCode(it.name) }
                if (f.name.isBlank() && prior != null && prior.name.isNotBlank()) f.copy(name = prior.name) else f
            }
            val selected = preferredVin?.takeIf { cur.vin == requestedBy.vin && fresh.any { car -> car.vin == it } } ?: cur.vin
            val active = merged.firstOrNull { it.vin == selected } ?: merged.first()
            cur.copy(
                vehicles = merged,
                vin = active.vin,
                // Follow the resolved active name; keep the current nickname only when the resolved one is
                // blank (unnamed car / propagation gap) so an in-app rename isn't lost before it echoes -
                // but never resurrect a leaked platform code, so an unnamed car falls back to "My Zeekr".
                isOwner = active.isOwner,
                carNickname = active.name.ifBlank { cur.carNickname.takeIf { active.vin == cur.vin && !looksLikePlatformCode(it) }.orEmpty() },
            )
        }
        return _config.value.vin != before
    }

    /**
     * True for a bare Zeekr internal platform code (e.g. "CC1E", "CC1E-U", "CX1E-EU") - never a real car
     * name. A past bug fell back to this code when a car had no nickname and let it stick as the car name;
     * we drop such values so they're never preserved or displayed as a title.
     */
    private fun looksLikePlatformCode(name: String): Boolean =
        Regex("^[A-Z]{2}\\d[A-Z](-[A-Z0-9]+)?$").matches(name.trim())

    /**
     * Switch the active region: repopulates every region-derived host + identifier
     * ([SecretsConfig.baseUrl] / [SecretsConfig.azureHost] / [SecretsConfig.xchangerHost] /
     * [SecretsConfig.projectId] / [SecretsConfig.regionCode] / [SecretsConfig.snsRegion]) from the
     * static [com.openzeekr.app.net.Region] catalog. countryCode is only overwritten when it still
     * holds the previous region's default, so a user's manual country edit survives a region change.
     * The per-account secrets are NOT touched — the user supplies their region's keys separately.
     * Callers must invoke [com.openzeekr.app.Deps.onEndpointChanged] afterwards to rebuild the HTTP
     * client against the new TSP base URL.
     */
    fun setRegion(code: String) = update { cur ->
        val prev = com.openzeekr.app.net.Region.byCode(cur.regionCode)
        val next = com.openzeekr.app.net.Region.byCode(code)
        // Swap the 3 region-specific SIGNING secrets to the selected region's baked set (keyed by
        // extractorRegion: EU/EM/SEA). Everything else (password key, vin, xchanger, overseas) is
        // shared. `ifBlank { existing }` means: a baked build swaps to the region's keys, but a
        // clean/unbaked build (or an un-extracted region) keeps whatever keys are already set - so we
        // never wipe a user's manually-entered keys with a blank. See [[zeekr-regions]].
        val na = com.openzeekr.app.util.NativeSecrets
        val (access, secret) = na.loginKeys(next)
        cur.copy(
            regionCode = next.code,
            baseUrl = next.tspBaseUrl,
            azureHost = next.azureHost,
            xchangerHost = next.xchangerHost,
            projectId = next.projectId,
            snsRegion = next.snsRegion,
            countryCode = if (cur.countryCode == prev.countryCode) next.countryCode else cur.countryCode,
            hmacAccessKey = access.ifBlank { cur.hmacAccessKey },
            hmacSecretKey = secret.ifBlank { cur.hmacSecretKey },
            prodSecret = na.prodSecret(next.extractorRegion).ifBlank { cur.prodSecret },
        )
    }

    /** Re-apply the baked build defaults (secrets.properties), keeping device id. */
    @Synchronized
    fun resetToBuildDefaults() =
        persist(ensureDeviceId(SecretsConfig.fromBuildDefaults().copy(deviceIdentifier = _config.value.deviceIdentifier)))

    /** Guarantee a stable, app-generated device id (our own, not the OEM's) + app-instance UUID. */
    private fun ensureDeviceId(cfg: SecretsConfig): SecretsConfig {
        var c = cfg
        if (c.deviceIdentifier.isBlank())
            c = c.copy(deviceIdentifier = "OZ-" + UUID.randomUUID().toString().replace("-", "").take(24))
        if (c.appInstanceId.isBlank())
            c = c.copy(appInstanceId = UUID.randomUUID().toString())   // stock X-DEVICE-ID format
        return c
    }

    @Synchronized
    fun expireSession(token: String): Boolean {
        val cfg = _config.value
        if (token.isBlank() || cfg.accessToken != token) return false
        persist(cfg.copy(accessToken = "", azureToken = "", xchangerToken = ""))
        return true
    }

    fun current(): SecretsConfig = _config.value

    @Synchronized
    fun update(transform: (SecretsConfig) -> SecretsConfig) {
        val next = ensureDeviceId(transform(_config.value))
        // Log validation failures but persist anyway so the app doesn't crash on startup
        // housekeeping; the user can fix missing fields in Settings.
        next.validate().forEach { Logx.w("config", "Update validation warning: $it") }
        persist(next)
    }

    fun replace(cfg: SecretsConfig): Result<Unit> = updateChecked { cfg }

    @Synchronized
    fun updateChecked(transform: (SecretsConfig) -> SecretsConfig): Result<Unit> = runCatching {
        val next = ensureDeviceId(transform(_config.value))
        next.check()
        persist(next)
    }

    private fun persist(input: SecretsConfig, editor: SharedPreferences.Editor = prefs.edit()) {
        val next = input.withoutPassword()
        // A change of car, owner or device must never transfer or later revive car control.
        val cfg = if (next.carPassiveKey?.matches(next) == false) next.withPhoneControl(false) else next
        editor.putString(KEY_CONFIG, json.encodeToString(SecretsConfig.serializer(), cfg)).apply()
        _config.value = cfg
    }

    /** Import a JSON blob (zeekr_secrets.json shape). Unknown keys are ignored;
     *  present keys overwrite, absent keys keep their current value. */
    @Synchronized
    fun importJson(text: String): Result<Unit> = runCatching {
        val document = json.parseToJsonElement(text).jsonObject
        val incoming = json.decodeFromJsonElement<SecretsConfig>(document)
        val cur = _config.value
        // Imports are partial. Never combine a different owner's credentials with this
        // account's garage or send restored session tokens to a different region.
        fun conflicts(existing: String, value: String) =
            existing.isNotBlank() && value.isNotBlank() && existing != value
        require(!conflicts(cur.email.trim().lowercase(), incoming.email.trim().lowercase()) &&
            !conflicts(cur.userId, incoming.userId) && !conflicts(cur.accountUuid, incoming.accountUuid)) {
            "This file belongs to another account. Sign out before importing it."
        }
        val restoresSession = incoming.accessToken.isNotBlank() || incoming.azureToken.isNotBlank() ||
            incoming.xchangerToken.isNotBlank() || incoming.xchangerClientId.isNotBlank()
        require(!restoresSession || "regionCode" !in document ||
            incoming.regionCode.equals(cur.regionCode, ignoreCase = true)) {
            "Select the matching region before importing this session."
        }
        val merged = cur.copy(
            hmacAccessKey = incoming.hmacAccessKey.ifBlank { cur.hmacAccessKey },
            hmacSecretKey = incoming.hmacSecretKey.ifBlank { cur.hmacSecretKey },
            passwordPublicKey = incoming.passwordPublicKey.ifBlank { cur.passwordPublicKey },
            prodSecret = incoming.prodSecret.ifBlank { cur.prodSecret },
            vinKey = incoming.vinKey.ifBlank { cur.vinKey },
            vinIv = incoming.vinIv.ifBlank { cur.vinIv },
            xchangerSignSecret = incoming.xchangerSignSecret.ifBlank { cur.xchangerSignSecret },
            overseasAccessKey = incoming.overseasAccessKey.ifBlank { cur.overseasAccessKey },
            overseasSecretKey = incoming.overseasSecretKey.ifBlank { cur.overseasSecretKey },
            email = incoming.email.ifBlank { cur.email },
            password = "",
            vin = incoming.vin.ifBlank { cur.vin },
            accessToken = incoming.accessToken.ifBlank { cur.accessToken },
            azureToken = incoming.azureToken.ifBlank { cur.azureToken },
            xchangerToken = incoming.xchangerToken.ifBlank { cur.xchangerToken },
            xchangerClientId = incoming.xchangerClientId.ifBlank { cur.xchangerClientId },
            // NOTE: region/host fields are intentionally NOT merged here. Their defaults are
            // non-blank (EU), so an absent key in a plain zeekr_secrets.json would deserialize to
            // the EU default and silently clobber the user's selected region. Region is changed only
            // through setRegion() / the Settings picker.
        )
        merged.check() // Strict validation for user-initiated import
        persist(merged)
    }

    /** Share only display preferences and region by default. A transfer including credentials
     *  requires explicit opt-in and always excludes the car-side passive key selection. */
    fun exportJson(includeAccountCredentials: Boolean = false): String {
        val cfg = _config.value
        if (!includeAccountCredentials) return cfg.supportExport().toString()
        return json.encodeToString(SecretsConfig.serializer(), cfg.copy(carPassiveKey = null))
    }

    companion object {
        private const val FILE = "openzeekr_secure_config"
        private const val KEY_CONFIG = "config_json"

        @Volatile private var INSTANCE: ConfigStore? = null

        fun get(context: Context): ConfigStore = INSTANCE ?: synchronized(this) {
            INSTANCE ?: build(context.applicationContext).also { INSTANCE = it }
        }

        private fun build(appCtx: Context): ConfigStore =
            com.openzeekr.app.config.SecurePreferences.open(appCtx, FILE, onRecovered = ConfigStore::signOut) { prefs ->
                ConfigStore(prefs)
            }
    }
}

/** Allow-list only. A future config field must not silently become shareable. */
internal fun SecretsConfig.supportExport() = kotlinx.serialization.json.buildJsonObject {
    put("regionCode", kotlinx.serialization.json.JsonPrimitive(regionCode))
    put("theme", kotlinx.serialization.json.JsonPrimitive(theme))
    put("pressureUnit", kotlinx.serialization.json.JsonPrimitive(pressureUnit))
    put("tempUnit", kotlinx.serialization.json.JsonPrimitive(tempUnit))
    put("distanceUnit", kotlinx.serialization.json.JsonPrimitive(distanceUnit))
}

internal fun SecretsConfig.withoutPassword() = if (password.isEmpty()) this else copy(password = "")
