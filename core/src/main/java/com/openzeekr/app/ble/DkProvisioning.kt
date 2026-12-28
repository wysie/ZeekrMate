package com.openzeekr.app.ble

import com.openzeekr.app.util.catchingFailure
import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import com.openzeekr.app.config.ConfigStore
import com.openzeekr.app.net.ApiClient
import com.openzeekr.app.net.VehicleRequest
import com.openzeekr.app.util.Logx
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import retrofit2.Retrofit
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Query
import retrofit2.http.Tag

/**
 * In-app digital-key provisioning (pure Kotlin — no external tooling).
 *
 * Reverse-engineered shared-account flow (the signed-in account may be a SHARED user):
 *   1. create-app-certificate   (enrol OUR CSR -> our leaf cert for our deviceId)
 *   2. key-list                 (signed userId+deviceId+vin -> dkId + shareStatus)
 *   3a. empty list  -> create-owner-blu-key mints THIS account's own key (owner OR shared:
 *       Zeekr has no in-app "share a key" action, every account mints its own)
 *   3b. existing entry not bound to us -> share-key/repush binds THIS device
 *   4. key-info                 (-> digitalKey, cmacKeyCert, coef*)
 * then persists the credential (DkIdentity) and arms the BLE session.
 *
 * Every signed call signs the SAME message: ASCII userId+deviceId+vin, ECDSA-SHA256,
 * DER, base64(NO_WRAP). Reuses the app's signed TSP transport.
 */
class DkProvisioning(
    private val store: ConfigStore,
    private val identity: DkIdentity,
    private val ble: DkBleManager,
    private val transport: okhttp3.Call.Factory = ApiClient.get(store).transport,
) {
    enum class Step { IDLE, CERT, KEY_LIST, BIND, KEY_INFO, DONE, ERROR }
    data class State(val step: Step = Step.IDLE, val message: String? = null)

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state
    private val keyLifecycle = Mutex()

    init {
        // Deps loads the saved Bluetooth credential before creating this object.
        val saved = store.current().carPassiveKey
        if (saved != null && saved != passiveKeyTarget()) clearCarControl()
    }

    private fun clearCarControl() {
        if (store.current().carPassiveKey != null) store.update { it.withPhoneControl(false) }
    }

    private companion object {
        // Gateway 429 backoff for create-owner-blu-key (mirrors the stock app's ~5s wait+retry).
        const val OWNER_CREATE_ATTEMPTS = 4
        const val OWNER_CREATE_BACKOFF_MS = 5_000L
    }

    // encodeDefaults=true so request bodies include ALL fields the stock app sends (e.g. key-list
    // sends {deviceId, dkType, signature, type} — with defaults dropped we were omitting dkType/type).
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; isLenient = true }
    private var endpoint: String? = null
    private var service: DkApi? = null
    private val api: DkApi
        @Synchronized get() {
            val url = store.current().baseUrl.trimEnd('/') + "/"
            service?.takeIf { url == endpoint }?.let { return it }
            return Retrofit.Builder().baseUrl(url).callFactory(transport)
                .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
                .build().create(DkApi::class.java).also { endpoint = url; service = it }
        }

    private fun ok(code: String?) = code == "000000"

    /**
     * Run the full setup for this device. [owner] = the vehicle-list isOwner flag; it now only
     * tunes which existing key-list entry we pick and the shared-account receive/repush branch. It
     * no longer decides whether we may MINT: an empty key-list always attempts create-owner-blu-key
     * (owner or shared) and lets the server decide. On success the BLE session is credentialed +
     * ready to establish().
     */
    suspend fun provision(owner: Boolean = false): Result<Unit> = keyLifecycle.withLock {
        provisionLocked(owner)
    }

    private suspend fun provisionLocked(owner: Boolean): Result<Unit> = withContext(Dispatchers.IO) {
        catchingFailure {
            val cfg = store.current()
            Logx.d("provision", "=== provision start (owner=$owner) ===")
            val userId = cfg.userId.ifBlank { error("account userId missing (log in first)") }
            val vin = cfg.vin.ifBlank { error("VIN not set (fetch after login)") }
            val deviceId = identity.deviceId
            fun checkOwner() {
                val current = store.current()
                check(current.userId == userId && current.vin == vin && current.accessToken == cfg.accessToken &&
                    current.baseUrl == cfg.baseUrl && identity.deviceId == deviceId) { "Account or vehicle changed" }
            }
            val vehicle = VehicleRequest(vin, userId)
            val sig = { checkOwner(); identity.signDkMessage(userId, vin) }   // userId+deviceId+vin, re-signed per call

            // 1. enrol our cert. The account allows only ONE active device/app at a time; if the
            //    stock Zeekr app is active, TSP returns 401 {"code":"079021","The account is
            //    currently logged in elsewhere."} and the car keeps the other device. Retry a few
            //    times (openzeekr's session may momentarily win), then give a clear instruction.
            _state.value = State(Step.CERT)
            Logx.d("provision", "step 1 create-app-certificate …")
            val cert = run {
                var last: Throwable? = null
                var out: String? = null
                for (attempt in 1..4) {
                    try {
                        checkOwner()
                        val certResp = api.createAppCertificate(CreateCertReq(deviceId, identity.buildCsrPem()), vehicle)
                        checkOwner()
                        out = certResp.data?.cert ?: error("create-app-certificate: ${certResp.code} ${certResp.msg}")
                        break
                    } catch (e: retrofit2.HttpException) {
                        if (e.code() == 401) {
                            last = e
                            Logx.w("provision", "step 1: 401 account-active-elsewhere (079021) — retry $attempt/4 …")
                            kotlinx.coroutines.delay(1500)
                        } else throw e
                    }
                }
                out ?: throw IllegalStateException(
                    "This account is active on another device. Close / log out of the Zeekr app " +
                    "on your other phone, then provision again. (079021 logged-in-elsewhere)", last)
            }
            Logx.d("provision", "step 1 cert OK (${cert.length}B)")

            // 2. key-list — dkType=2 (Bluetooth) for BOTH owner and shared. (dkType is the key
            //    TECHNOLOGY, not the owner/friend tier — the stock owner app also queries dkType=2,
            //    not 1; querying dkType=1 just returned an empty list. Confirmed frida 2026-09-15.)
            _state.value = State(Step.KEY_LIST)
            Logx.d("provision", "step 2 key-list (dkType=2) …")
            val kl = fetchKeyList(deviceId, sig, vehicle)
            Logx.d("provision", "step 2 key-list code=${kl.code} entries=${kl.data?.size ?: 0}")
            if (kl.success == false || !ok(kl.code) || kl.data == null) error("key-list: ${kl.code} ${kl.msg}" +
                if (kl.code == "061203") " (signature vs enrolled cert / userId mismatch)" else "")
            // 2b. Repair a stuck/broken key BEFORE picking one to adopt. A key minted under a phone
            //     model the car no longer supports (our case: Pixel 6a on a Zeekr 7GT) is stranded
            //     server-side and never activates; in key-list it shows dkStatus 6 (half-created,
            //     never advances) or 11 (broken). Captured live 2026-10-09 (stock 3.0.7 +
            //     ms-tsp-dkbs-geely): the ONLY fix is remove-one-key then a FRESH create-owner-blu-key
            //     under a supported model (openzeekr now runs as Pixel 7) — re-creating the SAME dkId
            //     just returns 6 again, so the delete is mandatory. We remove only OUR OWN bound key
            //     (deviceId match), then re-read key-list so the mint path below sees an empty slot.
            //     See [[dk-lifecycle-api-recipe]].
            val broken = kl.data?.firstOrNull { (it.dkStatus == 6 || it.dkStatus == 11) && it.deviceId == deviceId }
            val list = if (broken != null) {
                Logx.w("provision", "step 2b BROKEN key dkId=${broken.dkId} dkStatus=${broken.dkStatus} " +
                    "(minted on an unsupported phone model) — remove-one-key + re-mint")
                _state.value = State(Step.BIND)
                catchingFailure {
                    val rm = api.removeOneKey(RemoveKeyReq(deviceId = deviceId, dkId = broken.dkId, signature = sig()), vehicle)
                    Logx.d("provision", "step 2b remove-one-key -> ${rm.code}")
                }.onFailure { Logx.w("provision", "step 2b remove-one-key failed: ${it.message} (re-minting anyway)") }
                kotlinx.coroutines.delay(1500)   // let the gateway clear the record before re-minting
                val kl2 = fetchKeyList(deviceId, sig, vehicle).also {
                    check(it.success != false && ok(it.code) && it.data != null) { "Key list unavailable" }
                }
                Logx.d("provision", "step 2b key-list after remove: entries=${kl2.data?.size ?: 0}")
                kl2.data
            } else kl.data

            val entry = selectKeyEntry(list, owner, vin, deviceId, userId)

            // 3. bind THIS device to a dkId
            val dkId: String
            var bookId: String? = null
            var shareStatus: Int? = null
            if (entry == null) {
                // Empty key-list = this account has no key on this car yet, so mint one. The MINT
                // endpoint differs by ownership: the OWNER account uses create-owner-blu-key, but a
                // SHARED (non-owner) account is NOT authorized there - the gateway returns 401 079001
                // "[SDK] this interface is not authorized" (live-confirmed on a shared CX1E car). The
                // stock app mints a sharee's key via create-share-key instead (identical body). So we
                // branch on isOwner: owner -> create-owner-blu-key, sharee -> create-share-key.
                _state.value = State(Step.BIND)
                val mintLabel = if (owner) "create-owner-blu-key" else "create-share-key"
                Logx.d("provision", "step 3 $mintLabel (owner=$owner, empty key-list) …")
                val cr = createBluKeyWithRetry(owner, deviceId, vehicle, sig)
                val od = cr.data
                if (od != null) {
                    dkId = od.dkId; bookId = od.bookId
                    Logx.d("provision", "step 3 key created dkId=$dkId")
                } else if (cr.code == "036902") {
                    // "The digital key has been activated on the device" — the key ALREADY EXISTS, so
                    // this is not a failure. It happens when the gateway 429'd our first create's
                    // RESPONSE while the upstream actually created the key, so the backoff-retry collides
                    // with the now-existing key (exactly the 429 -> retry -> 036902 seen in the wild), or
                    // from a prior provisioning run. Re-read key-list and adopt the existing key.
                    Logx.w("provision", "$mintLabel 036902 (already activated) — re-reading key-list to adopt the existing key")
                    val kl2 = fetchKeyList(deviceId, sig, vehicle).also {
                    check(it.success != false && ok(it.code) && it.data != null) { "Key list unavailable" }
                }
                    val e2 = selectKeyEntry(kl2.data, owner, vin, deviceId, userId)
                        ?: error("create reported the key is already activated (036902) but key-list is still empty — wait a few seconds and provision again")
                    dkId = e2.dkId; bookId = e2.bookId; shareStatus = e2.shareStatus
                    Logx.d("provision", "step 3 adopted existing key dkId=$dkId (dkStatus=${e2.dkStatus ?: -1})")
                } else {
                    error("create key failed: ${cr.code} ${cr.msg}" +
                        if (!owner) " (this account is not the registered owner of the car - if the " +
                            "cloud blocks non-owner minting, its error code shows here)" else "")
                }
            } else {
                dkId = entry.dkId; bookId = entry.bookId; shareStatus = entry.shareStatus
                val ds = entry.dkStatus ?: -1
                val boundToUs = entry.deviceId == deviceId
                Logx.d("provision", "step 3 existing entry dkId=$dkId shareStatus=$shareStatus dkStatus=$ds " +
                    "boundDeviceId=${entry.deviceId ?: "none"} boundToUs=$boundToUs")
                // The car only accepts our BLE cert if OUR device is bound to the key and pushed to
                // the vehicle. The gate is whether the key-list entry's deviceId == ours (a fresh
                // share has no deviceId + empty digitalKey). Bind via receiveShareKey (/share-key);
                // that registers our deviceId+cert, generates our key material, and pushes to the car.
                if (!owner) {
                    if (!boundToUs) {
                        _state.value = State(Step.BIND)
                        Logx.d("provision", "step 3 receive-share (share-key) — binding THIS device …")
                        val sk = api.shareKey(ShareKeyReq(deviceId = deviceId, dkId = dkId, signature = sig()), vehicle)
                        if (ok(sk.code)) Logx.d("provision", "step 3 receive-share OK")
                        else Logx.w("provision", "receive-share (share-key): ${sk.code} ${sk.msg} (continuing)")
                        pollCarSync(dkId, vehicle)
                    } else if (ds == 1 || ds == 2 || ds == 4) {
                        // 1=CREATED 2=SYNCED 4=AUTH_FAIL: not yet AUTHED — a repush can move it
                        // toward AUTHED so the car will accept a first-pair.
                        _state.value = State(Step.BIND)
                        Logx.d("provision", "step 3 repush-key-to-vehicle [bound, dkStatus=$ds] …")
                        val rp = api.repushKeyToVehicle(RepushReq(deviceId = deviceId, dkId = dkId, signature = sig()), vehicle)
                        if (ok(rp.code)) pollCarSync(dkId, vehicle)
                        else Logx.w("provision", "repush: ${rp.code} ${rp.msg} (continuing)")
                    } else {
                        // dkStatus=3 DK_AUTHED (ready for BLE first-pair — this is the state the
                        // stock working device connects in) or 5 DK_ACTIVATED. Do NOT call
                        // sync-key-list/repush here: sync-key-list ADVANCES 3(AUTHED)->5(ACTIVATED),
                        // which pushes the key OUT of the first-pair-able state and makes the car
                        // answer 0x1010. Just download the key material for BLE.
                        Logx.d("provision", "step 3 bound to us, dkStatus=$ds (${if (ds==3) "AUTHED — first-pair ready" else if (ds==5) "ACTIVATED" else "?"}) — download only")
                    }
                }
            }

            // 4. key-info -> BLE material. The per-device digitalKey is generated asynchronously
            //    after receiveShareKey binds us, so retry until it appears (or give up).
            _state.value = State(Step.KEY_INFO)
            Logx.d("provision", "step 4 key-info …")
            var d: KeyInfoData? = null
            for (attempt in 1..6) {
                val ki = api.keyInfo(
                    deviceId = deviceId, dkId = dkId, signature = sig(),
                    // Send a real, known Pixel brand/model (ZeekrConst) so phonecoef resolves a
                    // concrete calibration profile instead of the generic "Other/other" fallback.
                    mobileBrand = com.openzeekr.app.net.ZeekrConst.XCHANGER_DEVICE_MANUFACTURE,
                    mobileModel = com.openzeekr.app.net.ZeekrConst.XCHANGER_DEVICE_MODEL, vehicle = vehicle,
                )
                checkOwner()
                val kd = ki.data ?: error("key-info: ${ki.code} ${ki.msg}")
                d = kd
                Logx.d("provision", "step 4 key-info OK digitalKey=${kd.digitalKey?.length ?: 0}B " +
                    "cmacKeyCert=${kd.cmacKeyCert?.length ?: 0}B (attempt $attempt)")
                if (!kd.digitalKey.isNullOrBlank()) break
                if (attempt < 6) { Logx.d("provision", "digitalKey empty — retry key-info in 2s …"); kotlinx.coroutines.delay(2000) }
            }
            val dd = d ?: error("key-info returned no data")
            if (dd.digitalKey.isNullOrBlank())
                error("key-info returned no digitalKey after retries — share not fully bound/pushed yet")

            // 5. demarcate / phonecoef (ResponseNewDemarcateBean): the per-phone-model RSSI calibration
            //    coefficients keyed by mobileBrand+mobileModel. key-info (DkInfoBean) usually already
            //    carries coefBigParam/coefSmallParam/mobileCode, but if it came back blank we fall back
            //    to these so the car can still range this phone for walk-away auto-lock. Best-effort;
            //    stock sends ONLY mobileBrand + mobileModel, NO coefHash — match that shape.
            val demarcate = catchingFailure {
                val pc = api.phoneCoef(
                    com.openzeekr.app.net.ZeekrConst.XCHANGER_DEVICE_MANUFACTURE,
                    com.openzeekr.app.net.ZeekrConst.XCHANGER_DEVICE_MODEL, null, vehicle)
                Logx.d("provision", "step 5 phonecoef code=${pc.code} " +
                    "coefBig=${pc.data?.coefBigParam?.length ?: 0} coefSmall=${pc.data?.coefSmallParam?.length ?: 0}")
                pc.data.takeIf { ok(pc.code) }
            }.onFailure { Logx.w("provision", "phonecoef: ${it.message} (non-fatal)") }.getOrNull()

            // Prefer the key-info value; fall back to the demarcate bean only when key-info was blank.
            fun pick(primary: String?, fallback: String?): String =
                primary?.takeIf { it.isNotBlank() } ?: (fallback ?: "")
            checkOwner()
            identity.saveProvisioned(
                certBase64 = cert, dkId = dkId, bookId = bookId ?: dd.bookId ?: "",
                digitalKeyB64 = dd.digitalKey!!,
                cmacKeyCertHex = dd.cmacKeyCert ?: "",
                coefSmallHex = pick(dd.coefSmallParam, demarcate?.coefSmallParam), vin = vin,
                coefBigHex = pick(dd.coefBigParam, demarcate?.coefBigParam),
                mobileCodeHex = pick(dd.mobileCode, demarcate?.mobileCode),
            )
            // Fresh key for this car: drop its old vehicle-cert pin so a re-issued cert / ECU swap
            // re-pins on the next (possession-verified) handshake instead of being locked out.
            clearCarControl()
            ble.forgetCertPin(vin)
            identity.credential()?.let { ble.setCredential(it) }

            Logx.d("provision", "=== provision DONE dkId=$dkId ===")
            _state.value = State(Step.DONE, "dkId=$dkId" + (shareStatus?.let { " shareStatus=$it" } ?: " (owner)"))
            Unit
        }.onFailure { Logx.e("provision", "=== provision FAILED ===", it); _state.value = State(Step.ERROR, it.message) }
    }

    /**
     * Mint this account's BLE key, retrying the gateway rate-limit. [owner] picks the endpoint:
     * create-owner-blu-key for the owner, create-share-key for a sharee (the owner endpoint is
     * 079001 "not authorized" for non-owners; both take the identical {deviceId, proprietary,
     * signature} body).
     *
     * The APISIX gateway 429s (`00A29` "Requests are too frequent") the FIRST mint when it lands
     * right after the cert/key-list burst — CONFIRMED identical in the stock app (frida capture
     * 2026-09-15): stock's first call also 429s and it simply waits ~5s and retries → 200. It's a
     * short sliding window, not an account/daily cap, and no intervening call "clears" it (a
     * key-list preceded both stock's failed and successful create) — only time. So re-sign (fresh
     * ECDSA signature, like stock) and retry with a ~5s backoff.
     */
    private suspend fun createBluKeyWithRetry(owner: Boolean, deviceId: String, vehicle: VehicleRequest, sign: () -> String): DkResp<KeyItem> {
        val label = if (owner) "create-owner-blu-key" else "create-share-key"
        var last: retrofit2.HttpException? = null
        for (attempt in 1..OWNER_CREATE_ATTEMPTS) {
            try {
                val body = OwnerKeyReq(deviceId = deviceId, proprietary = "", signature = sign())
                return if (owner) api.createOwnerBluKey(body, vehicle) else api.createShareBluKey(body, vehicle)
            } catch (e: retrofit2.HttpException) {
                if (e.code() == 429) {
                    last = e
                    Logx.w("provision", "$label 429 (gateway rate-limit 00A29) — " +
                        "backoff ${OWNER_CREATE_BACKOFF_MS}ms, retry $attempt/$OWNER_CREATE_ATTEMPTS …")
                    if (attempt < OWNER_CREATE_ATTEMPTS) kotlinx.coroutines.delay(OWNER_CREATE_BACKOFF_MS)
                } else throw e
            }
        }
        throw IllegalStateException(
            "$label kept returning 429 (gateway rate-limit). Wait ~10s and try again.", last)
    }

    /**
     * Poll loop-key-status until the vehicle confirms it has synced the key
     * (dkStatus AUTHED(3) or ACTIVATED(5)) — the cloud→car push confirmation the
     * stock app waits for before BLE. Warns (does not hard-fail) on timeout so we
     * still attempt the handshake and surface any 0x0105 for diagnosis.
     */
    private suspend fun pollCarSync(dkId: String, vehicle: VehicleRequest, timeoutMs: Long = 30_000) {
        Logx.d("provision", "polling loop-key-status (waiting for car sync) …")
        val deadline = System.currentTimeMillis() + timeoutMs
        var last = Int.MIN_VALUE
        while (System.currentTimeMillis() < deadline) {
            val r = catchingFailure { api.loopKeyStatus(dkId = dkId, syncType = 1, vehicle = vehicle) }
                .onFailure { Logx.w("provision", "loop-key-status error: ${it.message}") }
                .getOrNull()
            val st = r?.data?.dkStatus ?: -1
            if (st != last) { Logx.d("provision", "loop-key-status dkStatus=$st code=${r?.code}"); last = st }
            if (st == 3 || st == 5) { Logx.d("provision", "car sync confirmed (dkStatus=$st)"); return }
            kotlinx.coroutines.delay(2000)
        }
        Logx.w("provision", "loop-key-status timed out (last dkStatus=$last) — vehicle may not be synced; BLE may 0x0105")
    }

    /**
     * Revoke + fully remove the digital key. Tells the cloud to delete it (the car then forgets it
     * too), drops the BLE session, and wipes ALL local key material — including the keypair and
     * deviceId. A cloud-issued key and account are kept for retry if revocation fails. The caller
     * purges the watch copy after removal succeeds. An explicitly confirmed expired-session
     * sign-out can only wipe the local key. Regular removal always requires revocation.
     */
    suspend fun removeKey(expiredSignOut: Boolean = false): Result<String?> = withContext(Dispatchers.IO) {
        keyLifecycle.withLock {
            catchingFailure {
                val cfg = store.current()
                val credential = identity.credential()
                val localOnly = expiredSignOut && cfg.accessToken.isBlank() && cfg.canSignOut
                if (!localOnly && credential != null && credential.cloudDkId.isNotBlank()) {
                    check(cfg.userId.isNotBlank() && cfg.accessToken.isNotBlank()) {
                        "Sign in again to revoke the digital key"
                    }
                    val vin = credential.vin.ifBlank { cfg.vin }
                    check(vin.isNotBlank() && vin == cfg.vin) {
                        "Select the vehicle linked to this digital key and try again"
                    }
                    val signature = identity.signDkMessage(cfg.userId, vin)
                    val response = api.removeOneKey(
                        RemoveKeyReq(deviceId = credential.deviceId, dkId = credential.cloudDkId, signature = signature),
                        VehicleRequest(vin),
                    )
                    Logx.d("provision", "remove-one-key -> ${response.code}")
                    check(response.success != false && ok(response.code)) { "Cloud revocation failed (code=${response.code}); the digital key is still active" }
                }
                clearCarControl()
                ble.clearCredential()
                identity.wipeAll()
                ble.clearCertPins()
                _state.value = State(Step.IDLE, "key removed")
                Logx.d("provision", "=== key removed ===")
                credential?.dkId
            }.onFailure {
                _state.value = State(Step.ERROR, it.message ?: "remove failed")
                Logx.w("provision", "removeKey failed: ${it.message}")
            }
        }
    }

    /**
     * DEV probe: fetch the CCC / Apple-Wallet owner pairing password for the current VIN - the exact
     * call stock's getCCCPairCode makes (GET .../digital-key-center/pairing-code, no params; the car
     * is selected by the X-VIN header). Returns only the phonePassword (e.g. "04613138"). NOTE: the
     * wallet.apple.com/setup/carkey-pairing URL and its supportedRadioTechnologies (BT,NFC vs UWB)
     * are built by Apple from Zeekr's CCC vehicle registration, not from this call - so this proves
     * what password the car hands out, not which radios are available. Redeem on an iPhone.
     */
    suspend fun fetchCccPairingCode(): Result<String> = withContext(Dispatchers.IO) {
        catchingFailure {
            val r = api.pairingCode()
            if (!ok(r.code)) error("pairing-code: ${r.code} ${r.msg}")
            r.data?.phonePassword?.takeIf { it.isNotBlank() }
                ?: error("pairing-code returned no phonePassword (code=${r.code})")
        }
    }

    fun passiveKeyTarget() = ble.passiveKeyTarget(store.current())

    fun bluetoothEntryReports(target: PassiveKeyTarget): StateFlow<BluetoothEntryReport?>? =
        ble.entryReportsFor(target, store.current())

    private fun authenticatedFor(target: PassiveKeyTarget) =
        ble.state.value == DkBleManager.State.SESSION_READY &&
            (ble.session as? RealDkSession)?.authenticatedFor(target) == true

    /** Revalidate the connected key and the latest report inside the configuration update. */
    fun activateCarControl(target: PassiveKeyTarget, check: CarControlCheck): Boolean {
        var activated = false
        store.update { cfg ->
            val authenticated = ble.passiveKeyTarget(cfg)?.takeIf(::authenticatedFor) ?: return@update cfg
            val live = (ble.session as? RealDkSession)?.entryReportsFor(authenticated)
                ?: return@update cfg
            val report = check.confirmedSettings(live, System.currentTimeMillis()) ?: return@update cfg
            cfg.confirmCarControl(target, authenticated, report).also { activated = it !== cfg }
        }
        return activated
    }

    internal val passiveDiagnostics = PassiveEntryDiagnostics(
        config = store::current,
        selected = ble::passiveKeyTarget,
        authenticated = ::authenticatedFor,
        read = ::readPassiveState,
    )

    suspend fun passiveState(target: PassiveKeyTarget): PassiveSettings =
        readPassiveState(target).also { passiveDiagnostics.onSettingsRead(target, it) }

    /** Select only a key compatible with this vehicle, device, and user (never adopting an
     *  explicitly mismatched VIN, deviceId, or userId). */
    private fun selectKeyEntry(
        list: List<KeyItem>?,
        owner: Boolean,
        vin: String,
        deviceId: String,
        userId: String,
    ): KeyItem? {
        val compatible = list?.filter {
            (it.vin.isNullOrBlank() || it.vin == vin) &&
                (it.deviceId.isNullOrBlank() || it.deviceId == deviceId) &&
                (it.userId.isNullOrBlank() || it.userId == userId)
        }.orEmpty()
        if (compatible.isEmpty()) return null
        if (!owner) {
            return compatible.firstOrNull { it.deviceId == deviceId && it.dkType == 2 }
                ?: compatible.firstOrNull { it.deviceId == deviceId }
                ?: compatible.firstOrNull { it.userId == userId && it.dkType == 2 }
                ?: compatible.firstOrNull()
        }
        val ble = compatible.filter { it.dkType == 2 || it.dkType == null }
        val pool = ble.ifEmpty { compatible }
        return pool.firstOrNull { it.deviceId == deviceId }
            ?: pool.firstOrNull { it.userId == userId }
            ?: pool.firstOrNull()
    }

    /** Fetch key-list with type=2, falling back to type=1 when LA/global returns an empty array
     *  for an active owner key (openzeekr #89). Retrofit finishes and closes the primary response
     *  before the fallback runs. */
    private suspend fun fetchKeyList(
        deviceId: String,
        sign: () -> String,
        vehicle: VehicleRequest,
    ): DkResp<List<KeyItem>> {
        val primary = api.keyList(KeyListReq(deviceId = deviceId, dkType = 2, type = 2, signature = sign()), vehicle)
        if (primary.success != false && ok(primary.code) && primary.data.isNullOrEmpty()) {
            val fallbackSig = sign()
            val fallback = catchingFailure {
                api.keyList(KeyListReq(deviceId = deviceId, dkType = 2, type = 1, signature = fallbackSig), vehicle)
            }.onFailure { Logx.w("provision", "key-list type=1 fallback failed: ${it.message}") }.getOrNull()
            val matching = fallback?.data?.filter { it.vin.isNullOrBlank() || it.vin == vehicle.vin }
            if (fallback != null && fallback.success != false && ok(fallback.code) && !matching.isNullOrEmpty()) {
                Logx.d("provision", "key-list matched ${matching.size} key(s) via type=1 fallback")
                return fallback.copy(data = matching)
            }
        }
        return primary
    }

    private suspend fun readPassiveState(target: PassiveKeyTarget): PassiveSettings = withContext(Dispatchers.IO) {
        catchingFailure {
            if (passiveKeyTarget() != target || identity.deviceId != target.deviceId) return@catchingFailure PassiveSettings()
            val result = fetchKeyList(
                deviceId = target.deviceId,
                sign = { identity.signDkMessage(target.userId, target.vin) },
                vehicle = VehicleRequest(target.vin),
            )
            if (passiveKeyTarget() == target) target.read(result) else PassiveSettings()
        }.getOrElse {
            Logx.w("carprox", "Could not check car-side settings (${it.javaClass.simpleName})")
            PassiveSettings()
        }
    }

}

// ---------------- DK cloud API (relative to baseUrl) ----------------

private const val DKC = "ms-tsp-dkbs-geely/api/v1.0/app/digital-key-center"
private const val CERT = "ms-tsp-dkbs-geely/api/v1.0/app/certificatecenter"

interface DkApi {
    @POST("$CERT/create-app-certificate")
    suspend fun createAppCertificate(@Body body: CreateCertReq, @Tag vehicle: VehicleRequest): DkResp<CertData>

    @POST("$DKC/key-list")
    suspend fun keyList(@Body body: KeyListReq, @Tag vehicle: VehicleRequest? = null): DkResp<List<KeyItem>>

    /** receive/accept a shared key on THIS device (the shared-account bind). */
    @POST("$DKC/share-key")
    suspend fun shareKey(@Body body: ShareKeyReq, @Tag vehicle: VehicleRequest): DkResp<kotlinx.serialization.json.JsonElement>

    /** Mint the OWNER account's own BLE key (proprietary=""). Used when the key-list is empty and
     *  this account owns the car. A non-owner must use [createShareBluKey] instead. */
    @POST("$DKC/create-owner-blu-key")
    suspend fun createOwnerBluKey(@Body body: OwnerKeyReq, @Tag vehicle: VehicleRequest): DkResp<KeyItem>

    /** Mint a SHAREE's own BLE key on a car shared to this (non-owner) account. The owner endpoint
     *  create-owner-blu-key returns 401 079001 "[SDK] this interface is not authorized" for
     *  non-owners (live-confirmed); the stock app uses create-share-key here. Identical body
     *  ({deviceId, proprietary, signature}) so we reuse [OwnerKeyReq]. */
    @POST("$DKC/create-share-key")
    suspend fun createShareBluKey(@Body body: OwnerKeyReq, @Tag vehicle: VehicleRequest): DkResp<KeyItem>

    @GET("$DKC/key-info")
    suspend fun keyInfo(
        @Query("deviceId") deviceId: String,
        @Query("dkId") dkId: String,
        @Query("mobileBrand") mobileBrand: String,
        @Query("mobileModel") mobileModel: String,
        @Query("signature") signature: String,
        @Tag vehicle: VehicleRequest,
    ): DkResp<KeyInfoData>

    /** Ask the TSP to push THIS device's key down to the vehicle (endpoint name is
     *  misspelled "vechile" in the real API — keep it). Without this the car never
     *  learns our deviceId and BLE cert exchange returns 0x0105. Body {deviceId,dkId,sign}. */
    @POST("$DKC/repush-key-to-vechile")
    suspend fun repushKeyToVehicle(@Body body: RepushReq, @Tag vehicle: VehicleRequest): DkResp<kotlinx.serialization.json.JsonElement>

    /** Revoke this device's key cloud-side; the vehicle then forgets it too. Body
     *  {deviceId, dkId, signature} (captured stock flow, OWNER_KEY_429_FINDINGS.md §6). */
    @POST("$DKC/remove-one-key")
    suspend fun removeOneKey(
        @Body body: RemoveKeyReq,
        @Tag vehicle: VehicleRequest? = null,
    ): DkResp<kotlinx.serialization.json.JsonElement>

    /** Tell the cloud to (re)sync the whole key list down to the VEHICLE. This is the call the
     *  stock app makes from its BLE connect flow (ZeekrBleClient.getDksOfCem) and, unlike
     *  repush-key-to-vechile, it is NOT rejected when the key is already "activated" (036809).
     *  Same request bean + signature as key-list. */
    @POST("$DKC/sync-key-list")
    suspend fun syncKeyList(@Body body: KeyListReq): DkResp<kotlinx.serialization.json.JsonElement>

    /** Poll whether the vehicle has synced the key (deprecated single-shot). */
    @GET("$DKC/key-status")
    suspend fun keyStatus(
        @Query("dkId") dkId: String,
        @Query("syncType") syncType: Int,
    ): DkResp<kotlinx.serialization.json.JsonElement>

    /** Poll the cloud→vehicle sync status; returns dkStatus (AUTHED=3 / ACTIVATED=5 = car has it). */
    @GET("$DKC/loop-key-status")
    suspend fun loopKeyStatus(
        @Query("dkId") dkId: String,
        @Query("syncType") syncType: Int,
        @Tag vehicle: VehicleRequest,
    ): DkResp<DkStatusData>

    /** Fetch the phone approach-unlock coefficient (the one call the stock app makes that we didn't).
     *  Returns a "demarcate" bean; also finalises the phone-coef side of setup. Best-effort. */
    @GET("$DKC/phonecoef")
    suspend fun phoneCoef(
        @Query("mobileBrand") mobileBrand: String,
        @Query("mobileModel") mobileModel: String,
        @Query("coefHash") coefHash: String?,   // null => omitted (stock sends no coefHash)
        @Tag vehicle: VehicleRequest,
    ): DkResp<DemarcateData>

    /** DEV/CCC probe - the exact call stock's getCCCPairCode makes: GET pairing-code with NO
     *  params. The car is selected by the X-VIN header the signed client injects. Returns ONLY
     *  phonePassword (e.g. "04613138"). The wallet.apple.com/setup/carkey-pairing URL and its
     *  supportedRadioTechnologies are assembled by Apple from Zeekr's CCC vehicle registration,
     *  NOT by this call - so the radio set is a fixed property of the car, not something we send. */
    @GET("$DKC/pairing-code")
    suspend fun pairingCode(): DkResp<PairCodeData>
}

@Serializable data class DkStatusData(val dkStatus: Int? = null)
@Serializable data class PairCodeData(val phonePassword: String? = null)

@Serializable data class RepushReq(val deviceId: String, val dkId: String, val signature: String)
@Serializable data class RemoveKeyReq(val deviceId: String, val dkId: String, val signature: String)

@Serializable data class DkResp<T>(val code: String? = null, val msg: String? = null, val data: T? = null, val success: Boolean? = null)
@Serializable data class CreateCertReq(val deviceId: String, val csr: String)
@Serializable data class CertData(val id: String? = null, val cert: String? = null)
@Serializable data class KeyListReq(
    val deviceId: String, val signature: String, val dkType: Int = 2, val type: Int = 2,
)
@Serializable data class ShareKeyReq(val deviceId: String, val dkId: String, val signature: String)
@Serializable data class OwnerKeyReq(val deviceId: String, val proprietary: String = "", val signature: String)
@Serializable data class KeyItem(
    val dkId: String, val bookId: String? = null, val vin: String? = null,
    val deviceId: String? = null,
    val dkStatus: Int? = null, val shareStatus: Int? = null, val keyType: Int? = null,
    val dkType: Int? = null, val ownerId: String? = null, val userId: String? = null,
    // Per-key passive-entry state the car reports back (1 = on, 0 = off). Stock's DK-management
    // switches read these; the values are on the key-list entry, NOT the vehicle status.
    val approachUnlock: Int? = null, val walkAwayLock: Int? = null,
)
@Serializable data class KeyInfoData(
    val dkId: String? = null, val bookId: String? = null,
    val digitalKey: String? = null, val cmacKeyCert: String? = null,
    val phoneCoef: String? = null, val mobileCode: String? = null,
    val coefSmallParam: String? = null, val coefBigParam: String? = null, val coefHash: String? = null,
)

/** ResponseNewDemarcateBean — the /phonecoef (demarcate) response: per-phone-model RSSI calibration
 *  coefficients keyed by mobileBrand+mobileModel. Fallback source for coef when key-info is blank. */
@Serializable data class DemarcateData(
    val coefBigParam: String? = null, val coefSmallParam: String? = null,
    val mobileCode: String? = null, val coefHash: String? = null, val phoneCoef: String? = null,
)
