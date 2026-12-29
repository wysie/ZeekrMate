package com.openzeekr.app.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.ParcelUuid
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import com.openzeekr.app.config.SecretsConfig
import com.openzeekr.app.util.Logx
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/**
 * Owns BLE scan/connect to the vehicle and exposes a real [DkSession].
 *
 * Flow: scan (service UUID) or connect by MAC -> request MTU -> discover ->
 * enable notify on 2A11 & 2A13 -> (credential present) establish DK session.
 * Implements [DkTransport]: writes are GATT-fragmented (see [DkFragmenter]) and
 * notifications are reassembled + CRC-checked ([DkReassembler]) into DK frames.
 */
class DkBleManager internal constructor(base: Context, dispatcher: CoroutineDispatcher) : DkTransport {
    constructor(base: Context) : this(base, Dispatchers.IO)

    // Attributed context (API 30+) so BLE scan/GATT ops carry the manifest-declared "proximity" tag and
    // AppOps stops logging "attributionTag not declared". Below R it's the plain context (no attribution).
    private val appContext: Context =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) base.createAttributionContext(ATTRIBUTION_TAG) else base

    enum class State { IDLE, SCANNING, CONNECTING, CONNECTED, SESSION_READY, ERROR }

    private val _state = MutableStateFlow(State.IDLE)
    val state: StateFlow<State> = _state
    @Volatile var lastError: String? = null; private set

    /** True while ProximityService is running its passive-listening loops (approach-unlock and/or
     *  walk-away-lock enabled). Set by the service. Gates the demand-scan handoff: with no passive feature
     *  active there's nothing listening in the background, so a missed demand connect just reports "not in
     *  range" rather than promising to keep watching. */
    @Volatile var passiveListening: Boolean = false

    internal val parkedKey = ParkedKeyPolicy()
    fun useManualKey(): AutoCloseable = parkedKey.useManualKey(::reconcileKeyZone)

    internal fun reconcileKeyZone() {
        if (!parkedKey.allowBeacon) stopPositioningBeacon()
        else if (session.isEstablished) startPositioningBeacon()
        if (!parkedKey.allowLink && (_state.value != State.IDLE || gatt != null || scanCb != null)) {
            Logx.d("ble", "background key paused: releasing digital-key connection")
            disconnect(preserveRangeHint = true)
        }
    }

    /** Emitted when a foreground connect scan times out with no match (the car wasn't advertising its
     *  DK key) AND a passive feature is active. ProximityService hands this to an active WALKING presence
     *  window so we keep listening and connect the moment the car advertises, instead of a dead-end. */
    private val _demandScanMiss = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val demandScanMiss: SharedFlow<Unit> = _demandScanMiss.asSharedFlow()

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private var inboundHandler: ((Int, ByteArray) -> Unit)? = null

    private val adapter: BluetoothAdapter? by lazy {
        (appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
    }
    val bluetoothAvailable: Boolean get() = try {
        adapter?.isEnabled == true
    } catch (_: SecurityException) {
        false
    }

    /**
     * Whether the Bluetooth adapter is currently ON. Driven by [btStateReceiver] (ACTION_STATE_CHANGED)
     * so retry/keep-alive loops can suspend while BT is off and resume when it comes back, instead of
     * hammering a dead stack. Seeded from the live adapter state.
     */
    private val _adapterEnabled = MutableStateFlow(bluetoothAvailable)
    val adapterEnabled: StateFlow<Boolean> = _adapterEnabled

    internal fun refreshAdapterState() {
        val available = bluetoothAvailable
        _adapterEnabled.value = available
        if (!available && (hasPresenceRegistration || _state.value != State.IDLE || gatt != null)) {
            Logx.d("ble", "bluetooth unavailable on refresh - tearing down session and presence scan")
            runCatching { disconnect() }
            runCatching { disarmPresenceScan() }
        }
    }

    /**
     * Reacts to the user toggling Bluetooth. On OFF we tear the session down ONCE (the GATT binder is
     * already dead - Android won't reliably deliver onConnectionStateChange(DISCONNECTED) in this case)
     * and stop the offloaded scan, so nothing keeps retrying against a dead stack. On ON we just flip
     * the flag; keep-alive (already gated on [bluetoothAvailable]) reconnects on its own.
     */
    private val btStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, intent: Intent?) {
            if (intent?.action != BluetoothAdapter.ACTION_STATE_CHANGED) return
            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {
                BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> {
                    val wasEnabled = _adapterEnabled.value
                    _adapterEnabled.value = false
                    if (wasEnabled || hasPresenceRegistration || _state.value != State.IDLE || gatt != null) {
                        Logx.d("ble", "bluetooth turned OFF - tearing down session, stopping retries")
                        runCatching { disconnect() }
                        runCatching { disarmPresenceScan() }
                    }
                }
                BluetoothAdapter.STATE_ON -> {
                    if (!_adapterEnabled.value) {
                        _adapterEnabled.value = true
                        Logx.d("ble", "bluetooth turned ON - keep-alive may reconnect")
                    }
                }
            }
        }
    }

    init {
        runCatching {
            val filter = IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED)
            // Bluetooth may broadcast from its own privileged UID. This filter accepts only the
            // framework-protected adapter state action.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
                appContext.registerReceiver(btStateReceiver, filter, Context.RECEIVER_EXPORTED)
            else
                appContext.registerReceiver(btStateReceiver, filter)
        }.onFailure { Logx.w("ble", "bt state receiver register failed: ${it.message}") }
    }

    // ---- session (stable instance; reads the credential at establish() time) ----
    private val _keyVin = MutableStateFlow<String?>(null)
    internal val keyVin: StateFlow<String?> = _keyVin
    @Volatile private var credential: DkCredential? = null

    /** Per-car vehicle-cert pins (trust-on-first-use), keyed by VIN. The fingerprint is the car's
     *  PUBLIC cert hash (not secret), so plain prefs are fine. Binds the DK session to the specific
     *  car that paired first, so a fake/relay car with any genuine Geely cert can't harvest the key. */
    private val certPins = object : DkTrust.VehicleCertPinStore {
        private val prefs = appContext.getSharedPreferences("dk_cert_pins", Context.MODE_PRIVATE)
        override fun get(vin: String): String? = prefs.getString(vin, null)
        override fun certificate(vin: String): ByteArray? {
            val encoded = prefs.getString("certificate_$vin", null) ?: return null
            return try { java.util.Base64.getDecoder().decode(encoded) } catch (_: IllegalArgumentException) { null }
        }
        @Synchronized override fun put(vin: String, fingerprint: String, certificate: ByteArray?) {
            prefs.edit().putString(vin, fingerprint)
                .putString("certificate_$vin", certificate?.let { java.util.Base64.getEncoder().encodeToString(it) }).apply()
        }
        @Synchronized override fun remove(vin: String) { prefs.edit().remove(vin).remove("certificate_$vin").apply() }
        @Synchronized override fun clear() { prefs.edit().clear().apply() }
    }

    /** Forget the vehicle-cert pin for [vin] (fresh provision) so a re-issued cert / ECU swap re-pins. */
    fun forgetCertPin(vin: String) = certPins.remove(vin)

    /** Forget all vehicle-cert pins (key removed). */
    fun clearCertPins() = certPins.clear()

    /** Single stable session so Deps/controllers capture it once; needs a credential to establish(). */
    val session: DkSession by lazy { RealDkSession(this, { credential }, certPins = certPins) }

    /** Provide provisioned key material (from cloud provisioning / import). */
    @Synchronized
    fun setCredential(cred: DkCredential) {
        val old = credential
        if (old != null && (old.vin != cred.vin || old.cloudDkId != cred.cloudDkId ||
                old.deviceId != cred.deviceId || !old.dkCertDer.contentEquals(cred.dkCertDer) ||
                !old.digitalKey.contentEquals(cred.digitalKey))) {
            clearCredential()
        }
        credential = cred
        _keyVin.value = cred.vin
    }

    @Synchronized
    fun clearCredential() {
        credential = null
        _keyVin.value = null
        cached = null
        setupRetries = 0
        consecutiveScanFailures = 0
        resetHandshakeBackoff()
        disconnect()
        disarmPresenceScan()
        carInRange = false
    }

    fun passiveKeyTarget(config: SecretsConfig): PassiveKeyTarget? {
        val key = credential ?: return null
        if (config.userId.isBlank() || config.accessToken.isBlank() || config.vin.isBlank() ||
            key.vin != config.vin || key.deviceId.isBlank() || key.cloudDkId.isBlank()) return null
        return PassiveKeyTarget(config.userId, config.accountUuid, config.baseUrl, key.vin, key.deviceId, key.cloudDkId)
    }

    /** Recheck the account, vehicle and connected key on every read, including retries. */
    internal fun entryReportsFor(target: PassiveKeyTarget, config: SecretsConfig): StateFlow<BluetoothEntryReport?>? {
        if (state.value != State.SESSION_READY || target != passiveKeyTarget(config)) return null
        return (session as? RealDkSession)?.entryReportsFor(target)
    }

    /** True once a provisioned key is loaded, i.e. a DK session can be established. */
    val hasCredential: Boolean get() = credential != null
    internal fun hasKeyFor(vin: String) = vin.isNotBlank() && credential?.vin == vin

    // ---- live RSSI of the connected car (for proximity and RPA gates) ----
    // A callback is consumed exactly once, carries its capture tick & request sequence, and applies
    // only to its link. Returning the timestamp/sequence atomically with the RSSI avoids any
    // peek-then-consume race with in-flight GATT callbacks.
    internal data class RssiReading(val rssi: Int, val atTickMs: Long, val seq: Long = 0L)
    private class RssiSample(val gatt: BluetoothGatt, val rssi: Int, val atTickMs: Long, val seq: Long)
    private val rssiRequestSeq = java.util.concurrent.atomic.AtomicLong(0L)
    private val rssiResult = java.util.concurrent.atomic.AtomicReference<RssiSample?>(null)
    private val _liveRssi = MutableStateFlow<Int?>(null)
    /** Non-destructive stream of the latest connected-link RSSI for foreground UI (e.g. radar). */
    val liveRssi: StateFlow<Int?> = _liveRssi.asStateFlow()
    @Volatile private var lastControllerRssiRequestTickMs = 0L
    @Volatile private var lastRadarRssiRequestTickMs = 0L
    @Volatile private var lastRssiCallbackTickMs = 0L

    /**
     * Discard any buffered pre-report RSSI and immediately initiate a fresh asynchronous read on
     * the active link. Returns the minimum request sequence a subsequent [pollRemoteRssiSample]
     * must carry to prove it originated from this (or a later) post-report request.
     */
    @SuppressLint("MissingPermission")
    internal fun reprimeRemoteRssi(): Long {
        rssiResult.set(null)
        val seq = rssiRequestSeq.incrementAndGet()
        val link = gatt
        if (link != null && bluetoothAvailable) {
            lastControllerRssiRequestTickMs = SystemClock.elapsedRealtime()
            runCatching { link.readRemoteRssi() }
        }
        return seq
    }

    /** Epoch-ms of the last inbound DK frame from the car. The car pushes status (0x121 VSTATUS_SYNC
     *  etc.) when the vehicle state CHANGES (movement/doors) — bursts with long silent gaps while
     *  parked-still — so a fresh frame after silence means "activity" (e.g. you're getting out). */
    @Volatile var lastInboundMs: Long = 0L
        private set

    /** Fired on EVERY inbound frame from the car, on the BLE callback thread. The proximity
     *  controller uses it to wake instantly from its unlocked idle-wait the moment the car speaks. */
    @Volatile var onInboundActivity: (() -> Unit)? = null

    /**
     * Trigger a remote-RSSI read and return the value (plus capture tick/seq) from the PREVIOUS
     * read's callback atomically. Returns null when the link is not usable or the previous read
     * never called back.
     */
    @SuppressLint("MissingPermission")
    internal fun pollRemoteRssiSample(): RssiReading? {
        // If Bluetooth is OFF (user toggled it, mid-session), don't even attempt the transact — a
        // readRemoteRssi() on the now-dead IBluetoothGatt binder throws DeadObjectException and Android
        // floods logcat ("Too many transaction errors"). Report null so callers treat it as a dead link.
        val previous = rssiResult.getAndSet(null)
        val link = gatt ?: return null
        if (!bluetoothAvailable) return null
        lastControllerRssiRequestTickMs = SystemClock.elapsedRealtime()
        rssiRequestSeq.incrementAndGet()
        if (!runCatching { link.readRemoteRssi() }.getOrDefault(false)) return null
        return previous?.takeIf { it.gatt === link && gatt === link }
            ?.let { RssiReading(it.rssi, it.atTickMs, it.seq) }
    }

    /** Integer-only convenience wrapper for RPA and calibration callers. */
    fun pollRemoteRssi(): Int? = pollRemoteRssiSample()?.rssi

    /**
     * Non-destructive live RSSI refresh for the foreground Digital Key radar. Automatically backs
     * off whenever active controller/calibration polling is running (riding on its callbacks via
     * [liveRssi]), and issues a throttled GATT read only when the controller is idle or slow.
     */
    @SuppressLint("MissingPermission")
    fun requestRadarRssi(minIntervalMs: Long = RADAR_RSSI_MIN_INTERVAL_MS) {
        val link = gatt ?: return
        if (!bluetoothAvailable || _state.value != State.SESSION_READY) return
        val now = SystemClock.elapsedRealtime()
        if (!shouldIssueRadarRssi(
                nowTickMs = now,
                lastControllerReqTickMs = lastControllerRssiRequestTickMs,
                lastRadarReqTickMs = lastRadarRssiRequestTickMs,
                lastCallbackTickMs = lastRssiCallbackTickMs,
                minIntervalMs = minIntervalMs,
            )
        ) return
        lastRadarRssiRequestTickMs = now
        runCatching { link.readRemoteRssi() }
    }

    // ---- GATT state ----
    @Volatile private var gatt: BluetoothGatt? = null
    @Volatile private var chWrite1: BluetoothGattCharacteristic? = null
    @Volatile private var chWrite2: BluetoothGattCharacteristic? = null
    @Volatile private var chNotify1: BluetoothGattCharacteristic? = null
    @Volatile private var chNotify2: BluetoothGattCharacteristic? = null
    private val reasm1 = DkReassembler()
    private val reasm2 = DkReassembler()
    @Volatile private var maxChunk = 20
    private val writeLock = Mutex()
    @Volatile private var writeAck: CompletableDeferred<Boolean>? = null
    @Volatile private var notifyStep: CompletableDeferred<Boolean>? = null

    // The notify-enable + handshake coroutine kicked off in onServicesDiscovered. Tracked so a
    // mid-setup disconnect can CANCEL it — otherwise it blocks ~4 s on the notify-enable timeout and
    // then runs the DK handshake on an already-dead GATT ("write failed for 0x0101").
    @Volatile private var setupJob: Job? = null
    // Guarded by the manager lock, including the requestMtu(false) fallback.
    private var discoveryRequested = false

    // Bound fast retries to unexpected setup drops on this encounter.
    private var retryJob: Job? = null
    private var connectWatchdog: Job? = null
    private var setupRetries = 0

    // ---- scan state ----
    @Volatile private var scanCb: ScanCallback? = null
    @Volatile private var scanJob: Job? = null
    private class Search(trigger: String, val walkAllowed: (() -> Boolean)?) {
        val stats = DiscoveryStats(trigger)
        val started = SystemClock.elapsedRealtime()
    }
    private var search: Search? = null
    @Volatile private var advBroadcastRnd: ByteArray? = null

    // Keep the device (including its random address type), VIN and matching advert together.
    private class Candidate(val device: BluetoothDevice, val vin: String, val random: ByteArray) {
        val seenAt = SystemClock.elapsedRealtime()
    }

    private var cached: Candidate? = null
    private var connectingFromCache = false
    private var lastConnectBackground = false
    private var consecutiveScanFailures = 0
    private var presenceAddress: String? = null
    /** True iff the CURRENT hardware presence registration has delivered FIRST_MATCH for our car.
     *  Cleared on every scan re-registration so a mode switch while walking out of range cannot leave
     *  [carInRange] permanently latched after the old registration stops (making MATCH_LOST impossible). */
    private var presenceConfirmed = false
    /** Elapsed-realtime timestamp of the last mode switch that kept [carInRange] while connected. */
    private var modeSwitchedAtMs = 0L
    /** Monotonic counter incremented on every verified presence match; guards scan timeouts against races. */
    private var presenceGeneration = 0L

    private fun candidate(result: ScanResult, stats: DiscoveryStats): Candidate? {
        val vin = credential?.vin ?: return null
        val random = DkAdvertisement.match(vin, stats) {
            result.scanRecord?.getManufacturerSpecificData(it)
        } ?: return null
        return Candidate(result.device, vin, random)
    }

    // ---------------- connect ----------------

    // ---- handshake-failure backoff ----
    // A car that accepts the GATT link but never completes the DK handshake (e.g. silently ignores
    // CONNECT_CONFIRM) otherwise causes an endless connect -> 8s stall -> status-19 drop -> reconnect
    // thrash (battery + log noise). After a few consecutive establish() failures we back off AUTO
    // reconnects for a short, growing window; a user-initiated connect calls [resetHandshakeBackoff].
    @Volatile private var handshakeFailStreak = 0
    @Volatile private var handshakeBackoffUntilMs = 0L

    private fun inHandshakeBackoff(): Boolean {
        val left = handshakeBackoffUntilMs - android.os.SystemClock.elapsedRealtime()
        if (left > 0) { Logx.d("ble", "handshake backoff active (${left / 1000}s left) - not auto-connecting"); return true }
        return false
    }

    /** Clear the handshake-failure backoff so an explicit user connect isn't delayed. */
    fun resetHandshakeBackoff() { handshakeFailStreak = 0; handshakeBackoffUntilMs = 0L }

    /**
     * Connect to the car: the cached device for a matching [deviceMac], else a scan. [diagnostic] = the
     * user started this from the app's own screen: the scan then runs UNFILTERED (while the screen is on)
     * and records aggregate counts. Background callers always use hardware filters.
     */
    @SuppressLint("MissingPermission")
    @Synchronized
    fun connect(deviceMac: String?, diagnostic: Boolean = false, background: Boolean = false) {
        if (!parkedKey.allowLink) return
        if (inHandshakeBackoff()) return
        // Explicit connections take priority over an opportunistic search.
        cancelWalkDiscovery()
        // Idempotent: a second connect() while we're already scanning/connecting/connected
        // would start a *new* scan on the shared scanner — which resets state to SCANNING and
        // nulls advBroadcastRnd out from under the live session. That's what made proximity +
        // manual lock/unlock collide ("BT goes bunkers"). Only (re)connect from a resting state.
        when (_state.value) {
            State.SCANNING, State.CONNECTING, State.CONNECTED, State.SESSION_READY -> {
                Logx.d("ble", "connect() ignored — already ${_state.value}")
                return
            }
            else -> {}
        }
        lastConnectBackground = background
        Logx.d("ble", "connect: credential=${if (credential != null) "present" else "none"}")
        if (credential?.vin?.length != 17) {
            fail("Set up a digital key for this car before connecting.")
            return
        }
        val a = adapter ?: run { fail("no bluetooth adapter"); return }
        if (!bluetoothAvailable) { fail("Bluetooth disabled or permission missing"); return }
        lastError = null
        // Never hard-crash on a missing runtime permission (BLUETOOTH_SCAN/CONNECT
        // on API 31+) — surface it as an error state instead. The UI requests the
        // permission before calling this, but guard defensively.
        try {
            // Never getRemoteDevice(mac): the car advertises a Resolvable Private Address, which that
            // treats as PUBLIC (connectGatt times out, status=147), and the handshake also needs the
            // broadcast-random that only comes from an advert. So a MAC only selects the cached device
            // (correct address type + its rnd, subject to reconnectLast's age check); anything else
            // goes through the scan. (From PR #25, clydebarrow.)
            val cachedMatch = deviceMac != null && cached?.device?.address.equals(deviceMac, ignoreCase = true)
            if (cachedMatch && reconnectLast(background = background)) return
            if (deviceMac != null) Logx.d("ble", "connect: cached device unavailable, scanning")
            startScan(a, diagnostic, background = background)
        } catch (e: SecurityException) {
            fail("missing Bluetooth permission (grant BLUETOOTH_SCAN/CONNECT): ${e.message}")
        }
    }

    /**
     * Reconnect straight to the LAST matched car — no scan. For a forced reconnect where we already
     * know exactly what we dropped: reuse the cached [BluetoothDevice] (it keeps the correct RANDOM
     * address type, unlike getRemoteDevice(mac)) and its broadcast-random (stable across the car's
     * RPA lifetime, so the DK connect-confirm key still derives). Returns false — so the caller can
     * fall back to [connect] with a scan — if there's no cached device, BT is off, or we're not at
     * rest. If the cached RPA has since rotated the direct connect just errors and the normal
     * error -> keep-alive scan path recovers.
     */
    @SuppressLint("MissingPermission")
    @Synchronized
    fun reconnectLast(background: Boolean = false): Boolean {
        if (!parkedKey.allowLink) return false
        if (inHandshakeBackoff()) return false
        val match = cached?.takeIf { it.vin == credential?.vin } ?: return false
        when (_state.value) {
            State.SCANNING, State.CONNECTING, State.CONNECTED, State.SESSION_READY -> {
                Logx.d("ble", "reconnectLast ignored — already ${_state.value}"); return false
            }
            else -> {}
        }
        // The car's address + broadcast-random rotate together (RPA). An old cache is likely stale: a
        // direct connect then hangs until the watchdog, or connects and stalls at 0x0101 on a wrong rnd.
        // A scan finds the advertising car in ~1 s with both fresh, so prefer it past this age.
        val age = SystemClock.elapsedRealtime() - match.seenAt
        if (age > CACHE_MAX_AGE_MS) {
            Logx.d("ble", "reconnectLast: cached device is ${age / 1000}s old (RPA may have rotated) - scanning instead")
            return false
        }
        if (!bluetoothAvailable) return false
        lastConnectBackground = background
        lastError = null
        return connectDevice(match, fromCache = true)
    }

    /**
     * Engage from an OFFLOADED presence FIRST_MATCH: the hardware-filtered scan saw the car at [mac]
     * with the CPU allowed to sleep. Screen-off the unfiltered ACTIVE scan is unreliable (Android
     * starves app startScan callbacks), so it can sit in SCANNING for minutes without ever seeing the
     * advert. A plain [connect] here would bail with "already SCANNING" and DROP this match - the root
     * cause of the walk-up that never reconnects. The offloaded match is authoritative that the car is
     * in range, so let it PREEMPT the stuck active scan and go straight to the cached device by its
     * broadcast-random ([reconnectLast]); we do NOT need the active scan to re-capture the advert first.
     *
     * Race-safe: a link that's already CONNECTING/CONNECTED/SESSION_READY is left untouched (never tear
     * down a healthy GATT, never open a second client - [connectDevice] also hard-dedupes on that).
     */
    @SuppressLint("MissingPermission")
    @Synchronized
    fun engageFromPresence(mac: String?) {
        if (!parkedKey.automatic() || parkedKey.inZone()) return
        if (mac == null || mac != presenceAddress || !carInRange) return
        when (_state.value) {
            // Already bringing a link up or holding one: this FIRST_MATCH is redundant. Don't preempt a
            // connect that's already in flight and don't tear down a live GATT.
            State.CONNECTING, State.CONNECTED, State.SESSION_READY -> {
                Logx.d("ble", "presence FIRST_MATCH ignored - already ${_state.value}")
                return
            }
            State.SCANNING -> {
                // A stuck/in-progress active scan holds the SCANNING state; cancel it so the connect
                // below isn't dropped with "already SCANNING". We already know the car is in range from
                // the offloaded match, so we don't need this scan to re-capture the advert.
                stopScanInternal(runCatching { adapter?.bluetoothLeScanner }.getOrNull(), "presence")
                _state.value = State.IDLE   // reconnectLast/connect require a resting state
                Logx.d("ble", "presence FIRST_MATCH -> preempting active scan, using verified advertisement")
            }
            else -> {}  // IDLE/ERROR: nothing to preempt - connect normally below
        }
        // Prefer the scan-free path: the cached BluetoothDevice keeps the RANDOM address type (a raw
        // getRemoteDevice(mac) is treated as PUBLIC and times out) and its broadcast-random still
        // derives the DK connect-confirm. BleScanReceiver has normally just refreshed that cache from
        // the offloaded match ([primeFromPresence]), so it's the car's CURRENT address even after a
        // process restart or an RPA rotation. Fall back to a fresh scan-connect if there's nothing cached.
        if (!reconnectLast(background = true)) runCatching { connect(null, background = true) }
    }

    internal data class PresenceMatch(val result: ScanResult, val freshEncounter: Boolean)

    /** Validate before updating range, waking the service or interrupting a foreground scan. */
    @Synchronized
    internal fun primeFromPresence(results: List<ScanResult>): ScanResult? =
        primeFromPresenceDetailed(results)?.result

    /** Validate and atomically compute whether this match starts a fresh encounter (including
     *  returning after a scan-mode switch while connected that went unmatched past the grace window). */
    @Synchronized
    internal fun primeFromPresenceDetailed(results: List<ScanResult>, regId: Long? = null): PresenceMatch? {
        if (regId != null && !matchesPresenceRegistration(regId)) return null
        val stats = DiscoveryStats("presence")
        for (result in results.sortedByDescending { it.rssi }) {
            val match = candidate(result, stats) ?: continue
            val address = match.device.address ?: continue
            val reentryGraceMs = when (presenceMode) {
                PresenceMode.BACKGROUND -> BACKGROUND_SWITCH_REENTRY_MS
                PresenceMode.LONG_WALK -> LONG_WALK_SWITCH_REENTRY_MS
                else -> WALKING_SWITCH_REENTRY_MS
            }
            val staleAfterSwitch = carInRange && !presenceConfirmed &&
                (SystemClock.elapsedRealtime() - modeSwitchedAtMs >= reentryGraceMs)
            val freshEncounter = !carInRange || staleAfterSwitch
            presenceAddress = address
            presenceConfirmed = true
            presenceGeneration++
            consecutiveScanFailures = 0
            // Keep the active link's cache intact. A later callback can report a new address.
            when (_state.value) {
                State.IDLE, State.ERROR, State.SCANNING -> cached = match
                else -> Unit
            }
            if (freshEncounter) resetHandshakeBackoff()
            carInRange = true
            return PresenceMatch(result, freshEncounter)
        }
        Logx.d("ble", stats.summary())
        return null
    }

    /** Read-only range check for the volume shortcut. Never connect, arm proximity or
     * replace a cached advertisement. The hardware filter alone only checks the VIN suffix. */
    @SuppressLint("MissingPermission")
    suspend fun isCarPresent(vin: String): Boolean {
        if (vin.length != 17 || !hasKeyFor(vin) || !bluetoothAvailable) return false
        fun connected() = state.value == State.SESSION_READY && session.establishedVin == vin
        if (connected()) return true
        val scanner = runCatching { adapter?.bluetoothLeScanner }.getOrNull() ?: return false
        val seen = CompletableDeferred<Boolean>()
        val stats = DiscoveryStats("volume")
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                if (!seen.isCompleted && candidate(result, stats)?.vin == vin) seen.complete(true)
            }

            override fun onBatchScanResults(results: MutableList<ScanResult>) {
                results.forEach { onScanResult(ScanSettings.CALLBACK_TYPE_ALL_MATCHES, it) }
            }

            override fun onScanFailed(errorCode: Int) { seen.complete(false) }
        }
        return try {
            val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
            scanner.startScan(carScanFilters(), settings, callback)
            val found = withTimeoutOrNull(2_000L) { seen.await() } == true
            hasKeyFor(vin) && (found || connected())
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: RuntimeException) {
            Logx.w("ble", "Volume shortcut range check unavailable (${e.javaClass.simpleName})")
            false
        } finally {
            seen.cancel()
            runCatching { scanner.stopScan(callback) }
        }
    }

    /** Search once alongside the offloaded listener. Only that listener receives MATCH_LOST,
     * so a match from this search must never latch carInRange. */
    @Synchronized
    internal fun discoverOnWalk(vin: String, allowed: () -> Boolean): Boolean {
        if (_state.value != State.IDLE && _state.value != State.ERROR) return false
        if (carInRange || vin.length != 17 || !hasKeyFor(vin) || !bluetoothAvailable ||
            !parkedKey.automatic() || parkedKey.inZone() || !allowed() || inHandshakeBackoff()) return false
        val a = adapter ?: return false
        startScan(a, diagnostic = false, walkAllowed = allowed)
        return true
    }

    @Synchronized
    internal fun cancelWalkDiscovery() {
        if (search?.walkAllowed == null) return
        stopScanInternal(runCatching { adapter?.bluetoothLeScanner }.getOrNull(), "cancelled")
        _state.value = State.IDLE
    }

    @SuppressLint("MissingPermission")
    private fun startScan(
        a: BluetoothAdapter,
        diagnostic: Boolean,
        walkAllowed: (() -> Boolean)? = null,
        background: Boolean = false,
    ) {
        val walking = walkAllowed != null
        fun scanFailed(reason: String) {
            if (walking) {
                Logx.w("ble", "walk scan: $reason")
                _state.value = State.IDLE
            } else {
                clearUnconfirmedPresence("scan failed")
                if (++consecutiveScanFailures >= MAX_CONSECUTIVE_SCAN_FAILURES && carInRange) {
                    val wasConfirmed = presenceConfirmed
                    val modeToRearm = presenceMode
                    carInRange = false
                    consecutiveScanFailures = 0
                    Logx.w("ble", "presence cleared after $MAX_CONSECUTIVE_SCAN_FAILURES consecutive scan failures")
                    if (wasConfirmed && modeToRearm != null && bluetoothAvailable) {
                        runCatching { rearmPresenceScan(modeToRearm) }
                    }
                }
                fail(reason)
            }
        }
        val scanner = runCatching { a.bluetoothLeScanner }.getOrNull()
            ?: return scanFailed("Bluetooth scanner unavailable")
        // Immediate callbacks also work when a phone in a pocket stops flushing batches.
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        val screenOn = (appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive != false
        val filters = when {
            walking -> walkScanFilters()
            diagnostic && screenOn -> null
            else -> carScanFilters()
        }
        val active = Search(when {
            walking -> "walk"
            diagnostic -> "diagnostic"
            else -> "connect"
        }, walkAllowed)
        val presenceGenAtStart = presenceGeneration
        lateinit var cb: ScanCallback
        fun handleAdvert(result: ScanResult): Boolean = synchronized(this) {
            if (scanCb !== cb || _state.value != State.SCANNING) return true
            val match = candidate(result, active.stats) ?: return false
            // Policy can change between starting the scan and Android delivering the match.
            if (walkAllowed != null && (!parkedKey.automatic() || parkedKey.inZone() || !walkAllowed())) {
                cancelWalkDiscovery()
                return true
            }
            stopScanInternal(scanner, "matched")
            consecutiveScanFailures = 0
            lastError = null
            connectDevice(match, fromCache = false)
            true
        }

        cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) { handleAdvert(result) }
            override fun onBatchScanResults(results: MutableList<ScanResult>) {
                for (r in results) if (handleAdvert(r)) break
            }
            override fun onScanFailed(errorCode: Int) = synchronized(this@DkBleManager) {
                if (scanCb !== this) return
                stopScanInternal(scanner, "failed-$errorCode")
                scanFailed("Bluetooth scan failed ($errorCode)")
            }
        }
        advBroadcastRnd = null
        search = active
        scanCb = cb
        _state.value = State.SCANNING
        Logx.d("ble", "scan=${active.stats.trigger} started, vehicle check required")
        try {
            scanner.startScan(filters, settings, cb)
        } catch (e: RuntimeException) {
            stopScanInternal(scanner, "failed")
            scanFailed("Unable to start Bluetooth scan (${e.javaClass.simpleName})")
            return
        }
        if (scanCb !== cb) return
        scanJob = scope.launch {
            delay(if (walking) WALK_DISCOVERY_MS else SCAN_TIMEOUT_MS)
            synchronized(this@DkBleManager) {
                if (scanCb !== cb || _state.value != State.SCANNING) return@launch
                val matchedAny = search?.stats?.matched ?: 0
                stopScanInternal(scanner, "timeout")
                if (walking) {
                    // Ordinary footsteps away from the vehicle must not trigger another scan or an alert.
                    _state.value = State.IDLE
                } else {
                    consecutiveScanFailures = 0
                    var rearmMode: PresenceMode? = null
                    if (matchedAny == 0 && carInRange && presenceGeneration == presenceGenAtStart) {
                        // A full 20 s LOW_LATENCY scan saw no verified advertisement from our car:
                        // drop any stale presence latch (e.g. a dropped hardware MATCH_LOST) so
                        // keep-alive stops re-scanning every 20 s while far away.
                        val wasConfirmed = presenceConfirmed
                        val modeToRearm = presenceMode
                        carInRange = false
                        Logx.d("ble", "presence cleared: connect scan timed out with no car advertisement")
                        if (wasConfirmed && modeToRearm != null && bluetoothAvailable) {
                            rearmMode = modeToRearm
                        }
                    }
                    if (background) {
                        // Background keep-alive timeout: settle quietly to IDLE without showing an
                        // error banner or opening a 5–30 min sig-active wakelock window.
                        _state.value = State.IDLE
                    } else if (passiveListening) {
                        _demandScanMiss.tryEmit(Unit)
                        fail("Couldn’t detect your car. We’ll keep listening. Touch a door handle to wake the car.")
                    } else {
                        fail("Couldn’t detect your car. Touch a door handle to wake it and try again.")
                    }
                    // If the current hardware registration had already emitted FIRST_MATCH,
                    // re-register it once so a later walk-up can still generate FIRST_MATCH.
                    rearmMode?.let { runCatching { rearmPresenceScan(it) } }
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun stopScanInternal(scanner: android.bluetooth.le.BluetoothLeScanner?, outcome: String = "stopped") {
        scanJob?.cancel(); scanJob = null
        val old = scanCb
        scanCb = null
        search?.let {
            val ms = SystemClock.elapsedRealtime() - it.started
            Logx.d("ble", "${it.stats.summary()} outcome=$outcome elapsedMs=$ms")
        }
        search = null
        if (old != null) runCatching { scanner?.stopScan(old) }
    }

    // Two alternative discovery hints for the short recovery scan only. The UUID is shared
    // with other brands. Every result must still pass candidate() before opening a link.
    private fun walkScanFilters() = listOf(
        ScanFilter.Builder().setManufacturerData(DkAdvertisement.COMPANY_ID, byteArrayOf()).build(),
        ScanFilter.Builder().setServiceUuid(ParcelUuid(UUID.fromString("0000fdfd-0000-1000-8000-00805f9b34fb"))).build(),
    )

    /** Screen-off scans must be filtered. A shared service UUID cannot identify the car. */
    private fun carScanFilters(): List<ScanFilter> {
        val (data, mask) = DkAdvertisement.filter(requireNotNull(credential).vin)
        return listOf(ScanFilter.Builder().setManufacturerData(DkAdvertisement.COMPANY_ID, data, mask).build())
    }

    /** True while a hardware-offloaded presence scan (PendingIntent) is registered. */
    val presenceArmed: Boolean get() = presenceMode != null

    /**
     * How hard the presence scan listens. Screen-off Android downgrades LOW_POWER to 512 ms every 10.24 s
     * (AOSP ScanManager.updateScanModeScreenOff) - far too slow to notice the car on a walk-up with the
     * phone pocketed - while it keeps LOW_LATENCY and keeps BALANCED at 183/730 ms for an app with a
     * foreground service. AGGRESSIVE matching reports "found" after fewer/weaker sightings.
     */
    enum class PresenceMode(val scanMode: Int, val matchMode: Int) {
        /** Always-on fallback when walking can't be detected (no motion sensor / approach off). */
        BACKGROUND(ScanSettings.SCAN_MODE_LOW_POWER, ScanSettings.MATCH_MODE_AGGRESSIVE),
        /** Walking: listen continuously, so the car is found within ~1 s of coming in range. */
        WALKING(ScanSettings.SCAN_MODE_LOW_LATENCY, ScanSettings.MATCH_MODE_AGGRESSIVE),
        /** Still walking after 5 min: 25 % duty, still a few-second detection. */
        LONG_WALK(ScanSettings.SCAN_MODE_BALANCED, ScanSettings.MATCH_MODE_AGGRESSIVE),
    }

    /** Mode of the registered presence scan, null when not armed. */
    private val _registeredScan = MutableStateFlow<PresenceMode?>(null)
    internal val registeredScan: StateFlow<PresenceMode?> = _registeredScan
    val presenceMode: PresenceMode? get() = registeredScan.value

    /**
     * The car is in range per the offloaded presence scan: set on its FIRST_MATCH, cleared on its
     * MATCH_LOST (and whenever the scan is (re)armed or dropped - a new registration knows nothing until
     * its own FIRST_MATCH). MATCH_LOST stops in-range retries and leaves an existing link alone.
     * A new walk can still trigger a bounded search. Neither that search nor a session sets this flag.
     */
    private val _presence = MutableStateFlow(false)
    internal val presence: StateFlow<Boolean> = _presence
    var carInRange: Boolean
        get() = _presence.value
        private set(value) {
            if (!value) {
                presenceAddress = null
                presenceConfirmed = false
            }
            _presence.value = value
        }

    // Offloaded presence PendingIntent registration identity. Each registration gets a unique
    // Intent data URI ("zeekrmate://presence/<regId>") on a request code distinct from legacy
    // v0.4.80, so replacing a hardware scan can never relabel a retired token via FLAG_UPDATE_CURRENT.
    private val presencePrefs by lazy {
        runCatching { appContext.getSharedPreferences(PRESENCE_PREFS, Context.MODE_PRIVATE) }.getOrNull()
    }
    @Volatile private var presenceRegLoaded = false
    @Volatile private var activePresenceRegId: Long = 0L
    @Volatile private var lastPresenceRegId: Long = 0L
    @Volatile private var pendingCleanupRegId: Long = 0L
    @Volatile private var legacyPresenceRetired = false
    private var activePresenceIntent: android.app.PendingIntent? = null
    private var legacyPresenceStopped = false

    @Synchronized
    private fun ensurePresenceRegLoaded() {
        if (presenceRegLoaded) return
        presenceRegLoaded = true
        val prefs = presencePrefs ?: return
        val savedActive = prefs.getLong(KEY_ACTIVE_REG_ID, 0L).coerceAtLeast(0L)
        val savedPending = prefs.getLong(KEY_PENDING_CLEANUP_REG_ID, 0L).coerceAtLeast(0L)
        val savedLast = maxOf(
            prefs.getLong(KEY_LAST_REG_ID, 0L).coerceAtLeast(0L),
            savedActive,
            savedPending,
        )
        activePresenceRegId = savedActive
        pendingCleanupRegId = savedPending
        lastPresenceRegId = savedLast
        legacyPresenceRetired = prefs.getBoolean(KEY_LEGACY_RETIRED, false) || savedLast > 0L
    }

    internal val currentPresenceRegistrationId: Long
        get() {
            ensurePresenceRegLoaded()
            return activePresenceRegId
        }

    /** True when this process armed a scan, or a persisted/legacy scan may still be active in the
     *  Bluetooth controller across a process restart or upgrade and must be reconciled on disarm. */
    internal val hasPresenceRegistration: Boolean
        get() {
            ensurePresenceRegLoaded()
            return presenceArmed || activePresenceRegId > 0L || pendingCleanupRegId > 0L ||
                (!legacyPresenceRetired && lastPresenceRegId == 0L)
        }

    internal fun matchesPresenceRegistration(regId: Long): Boolean {
        ensurePresenceRegLoaded()
        if (regId > 0L) return activePresenceRegId == regId
        // Legacy untagged PendingIntent from before v0.4.81: valid only before retirement/migration.
        return regId == -1L && !legacyPresenceRetired && lastPresenceRegId == 0L && activePresenceRegId == 0L
    }

    private fun persistPresenceReg(
        active: Long,
        last: Long,
        legacyRetired: Boolean,
        pendingCleanup: Long = pendingCleanupRegId,
    ): Boolean {
        val prefs = presencePrefs ?: return true
        return runCatching {
            prefs.edit()
                .putLong(KEY_ACTIVE_REG_ID, active)
                .putLong(KEY_LAST_REG_ID, last)
                .putBoolean(KEY_LEGACY_RETIRED, legacyRetired)
                .putLong(KEY_PENDING_CLEANUP_REG_ID, pendingCleanup)
                .commit()
        }.getOrDefault(false)
    }

    /** MATCH_LOST can lack a scan record. Only the currently matched address may clear presence. */
    @Synchronized
    internal fun onPresenceLost(results: List<ScanResult>, regId: Long? = null): Boolean {
        if (regId != null && !matchesPresenceRegistration(regId)) return false
        val address = presenceAddress ?: return false
        if (results.none { it.device.address == address }) return false
        carInRange = false
        return true
    }

    /**
     * Arm a HARDWARE-OFFLOADED presence scan: the Bluetooth controller watches for the car's
     * advert (same [carScanFilters]) with the CPU asleep and wakes us via [BleScanReceiver] on
     * FIRST_MATCH / MATCH_LOST. This is the zero-CPU idle path — no wakelock, no continuous
     * foreground scan — for "parked at home for hours". Edge-triggered: FIRST_MATCH fires once when
     * the car enters range (again only after a MATCH_LOST), so callers must ALSO do a one-shot
     * foreground probe for the already-in-range case (started right next to the car).
     *
     * Lifecycle is owned by ProximityService: armed for the duration of a walk ([PresenceMode.WALKING],
     * then [PresenceMode.LONG_WALK]) and stopped completely after 30 s still; or armed permanently in
     * [PresenceMode.BACKGROUND] when walking can't be detected. It stays armed while a session is up, so
     * MATCH_LOST can still arrive (stopping it on a match, as we used to, made MATCH_LOST impossible).
     *
     * Idempotent for the same [mode]. A fresh arm, or switching modes while resting (IDLE/ERROR/SCANNING)
     * without [retainRangeHint], resets [carInRange] so stale presence cannot survive a stopped
     * registration whose MATCH_LOST can never arrive. Switching modes while connected — or with
     * [retainRangeHint] = true (Home exclusion / watch handover) — preserves [carInRange] temporarily
     * while clearing [presenceConfirmed] until the new registration delivers its own FIRST_MATCH.
     * Returns true if armed (or already armed in [mode]).
     */
    @SuppressLint("MissingPermission")
    @Synchronized
    fun armPresenceScan(mode: PresenceMode = PresenceMode.BACKGROUND, retainRangeHint: Boolean = false): Boolean {
        if (credential?.vin?.length != 17) return false
        if (presenceArmed && presenceMode == mode) return true
        return registerPresenceScan(mode, retainRangeHint)
    }

    /** Force a fresh hardware registration in [mode] even if already armed in [mode], resetting
     *  the controller's FIRST_MATCH latch without preserving stale presence. */
    @SuppressLint("MissingPermission")
    @Synchronized
    private fun rearmPresenceScan(mode: PresenceMode): Boolean {
        if (credential?.vin?.length != 17) return false
        return registerPresenceScan(mode, retainRangeHint = false)
    }

    @SuppressLint("MissingPermission")
    private fun registerPresenceScan(mode: PresenceMode, retainRangeHint: Boolean): Boolean {
        ensurePresenceRegLoaded()
        val scanner = adapter?.bluetoothLeScanner ?: return false
        if (adapter?.isEnabled != true) return false
        val switching = presenceArmed
        stopPendingCleanup(scanner)
        stopActivePresenceIntent(scanner)
        stopLegacyPresenceIntent(scanner)
        val settings = ScanSettings.Builder()
            // Hardware match: the controller does the watching, not the CPU; mode sets its duty cycle.
            .setScanMode(mode.scanMode)
            .apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    // Edge-triggered: notify once when found, once when lost. STICKY needs more/stronger
                    // sightings (debounces the range edge); AGGRESSIVE reports sooner.
                    setCallbackType(ScanSettings.CALLBACK_TYPE_FIRST_MATCH or ScanSettings.CALLBACK_TYPE_MATCH_LOST)
                    setMatchMode(mode.matchMode)
                    setNumOfMatches(ScanSettings.MATCH_NUM_FEW_ADVERTISEMENT)
                }
            }
            .build()
        val nextRegId = lastPresenceRegId + 1L
        val pending = presencePendingIntent(nextRegId, create = true) ?: return false
        lastPresenceRegId = nextRegId
        activePresenceRegId = nextRegId
        activePresenceIntent = pending
        legacyPresenceRetired = true
        if (!persistPresenceReg(nextRegId, nextRegId, legacyRetired = true)) {
            Logx.w("ble", "presence scan registration id=$nextRegId could not be persisted")
        }
        val res = runCatching { scanner.startScan(carScanFilters(), settings, pending) }
        return if (res.getOrDefault(-1) == 0) {
            val wasConfirmed = presenceConfirmed
            _registeredScan.value = mode
            presenceConfirmed = false
            val resting = _state.value == State.IDLE || _state.value == State.ERROR || _state.value == State.SCANNING
            if (!switching || (resting && !retainRangeHint)) {
                carInRange = false
            } else if (carInRange && wasConfirmed) {
                modeSwitchedAtMs = SystemClock.elapsedRealtime()
            }
            Logx.d("ble", "presence scan ${if (switching) "-> $mode" else "ARMED $mode"} " +
                "(reg=$nextRegId, offloaded vehicle filter, FIRST_MATCH/MATCH_LOST, CPU may sleep)")
            true
        } else {
            activePresenceRegId = 0L
            activePresenceIntent = null
            persistPresenceReg(0L, lastPresenceRegId, legacyRetired = true)
            _registeredScan.value = null; carInRange = false
            Logx.e("ble", "presence scan arm ($mode) failed (${res.exceptionOrNull()?.message ?: "startScan!=0"})")
            false
        }
    }

    @SuppressLint("MissingPermission")
    private fun stopLegacyPresenceIntent(scanner: android.bluetooth.le.BluetoothLeScanner?) {
        if (legacyPresenceStopped || lastPresenceRegId > 0L) return
        if (scanner == null) return
        val pi = presencePendingIntent(0L, create = false)
        if (pi == null) {
            legacyPresenceStopped = true
            return
        }
        if (runCatching { scanner.stopScan(pi) }.isSuccess) {
            legacyPresenceStopped = true
        }
    }

    @SuppressLint("MissingPermission")
    private fun stopPendingCleanup(scanner: android.bluetooth.le.BluetoothLeScanner?) {
        val stale = pendingCleanupRegId
        if (stale <= 0L || scanner == null) return
        val pi = presencePendingIntent(stale, create = false)
        if (pi == null || runCatching { scanner.stopScan(pi) }.isSuccess) {
            pendingCleanupRegId = 0L
        }
    }

    @SuppressLint("MissingPermission")
    private fun stopActivePresenceIntent(scanner: android.bluetooth.le.BluetoothLeScanner?) {
        val regId = activePresenceRegId
        val pi = activePresenceIntent
            ?: regId.takeIf { it > 0L }?.let { presencePendingIntent(it, create = false) }
        activePresenceIntent = null
        if (pi == null) return
        if (scanner == null || runCatching { scanner.stopScan(pi) }.isFailure) {
            if (regId > 0L) pendingCleanupRegId = regId
        }
    }

    /** Drop presence carried across a mode switch once we return to a resting state without
     *  the current hardware registration ever matching the car (so MATCH_LOST can never fire). */
    private fun clearUnconfirmedPresence(reason: String) {
        if (carInRange && !presenceConfirmed) {
            carInRange = false
            Logx.d("ble", "presence cleared ($reason): current presence scan never matched")
        }
    }

    /** Stop the hardware-offloaded presence scan (walk over, Bluetooth off, controller error, shutdown). */
    @SuppressLint("MissingPermission")
    @Synchronized
    fun disarmPresenceScan() {
        ensurePresenceRegLoaded()
        val scanner = runCatching { adapter?.bluetoothLeScanner }.getOrNull()
        stopPendingCleanup(scanner)
        stopLegacyPresenceIntent(scanner)
        val hadLegacy = !legacyPresenceRetired && lastPresenceRegId == 0L
        if (!presenceArmed && activePresenceRegId == 0L && !hadLegacy) return
        stopActivePresenceIntent(scanner)
        activePresenceRegId = 0L
        legacyPresenceRetired = true
        persistPresenceReg(0L, lastPresenceRegId, legacyRetired = true)
        _registeredScan.value = null
        carInRange = false   // no registration = no presence knowledge
        Logx.d("ble", "presence scan DISARMED")
    }

    /**
     * The controller reported an error through the presence PendingIntent: the offloaded scan is gone.
     * Clear [presenceArmed] (otherwise [armPresenceScan] would no-op forever) and stop the dead
     * registration so keep-alive can re-arm cleanly. (From PR #25, clydebarrow.)
     */
    @Synchronized
    fun onPresenceScanDropped(regId: Long? = null): Boolean {
        ensurePresenceRegLoaded()
        if (regId != null && !matchesPresenceRegistration(regId)) return false
        val isValidLegacy = regId == -1L && !legacyPresenceRetired && lastPresenceRegId == 0L && activePresenceRegId == 0L
        if (!presenceArmed && activePresenceRegId == 0L && !isValidLegacy) return false
        disarmPresenceScan()
        Logx.w("ble", "presence scan dropped by controller - will re-arm")
        return true
    }

    /** Broadcast PendingIntent the offloaded scanner fires; delivered to [BleScanReceiver].
     *  Tagged registrations (regId > 0) carry a unique data URI and dedicated request code so
     *  Android never conflates or relabels a retired token with a newer registration. */
    private fun presencePendingIntent(regId: Long, create: Boolean = true): android.app.PendingIntent? {
        val intent = android.content.Intent(appContext, BleScanReceiver::class.java).apply {
            action = BleScanReceiver.ACTION_SCAN_RESULT
            if (regId > 0L) {
                data = runCatching { android.net.Uri.parse("zeekrmate://presence/$regId") }.getOrNull()
                putExtra(BleScanReceiver.EXTRA_PRESENCE_REG_ID, regId)
            }
        }
        // MUTABLE: the framework fills in the scan-result extras. FLAG_MUTABLE is required on API 31+.
        val mutable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
            android.app.PendingIntent.FLAG_MUTABLE
        else 0
        val flags = (if (create) android.app.PendingIntent.FLAG_UPDATE_CURRENT else android.app.PendingIntent.FLAG_NO_CREATE) or mutable
        val requestCode = if (regId > 0L) PRESENCE_TAGGED_REQUEST_CODE else PRESENCE_LEGACY_REQUEST_CODE
        return android.app.PendingIntent.getBroadcast(
            appContext, requestCode, intent, flags
        )
    }

    @SuppressLint("MissingPermission")
    @Synchronized
    private fun connectDevice(match: Candidate, fromCache: Boolean): Boolean {
        if (!parkedKey.allowLink || credential?.vin != match.vin) {
            disconnect(preserveRangeHint = credential?.vin == match.vin)
            return false
        }
        // Only the owner of an actual client may publish CONNECTING. In particular, a rejected
        // duplicate must never leave a phantom CONNECTING that eats the next presence event.
        if (gatt != null) return false
        retryJob?.cancel()
        retryJob = null
        val g = try {
            match.device.connectGatt(appContext, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
        } catch (e: RuntimeException) {
            cached = null
            fail("Bluetooth connection failed: ${e.message}")
            return false
        }
        if (g == null) {
            cached = null
            fail("Bluetooth connection could not start")
            return false
        }
        cached = match
        connectingFromCache = fromCache
        advBroadcastRnd = match.random
        gatt = g
        _state.value = State.CONNECTING
        Logx.d("ble", "connectGatt started (cached=$fromCache)")
        // Cover both a silent address and a missing MTU/service discovery callback.
        // Notification setup and the key handshake have their own timeouts.
        connectWatchdog = scope.launch {
            delay(if (fromCache) CACHED_CONNECT_TIMEOUT_MS else CONNECT_TIMEOUT_MS)
            synchronized(this@DkBleManager) {
                if (gatt !== g || setupJob != null) return@launch
                if (_state.value == State.CONNECTING) {
                    releaseGatt()
                    onConnectFailed("Bluetooth connection timed out")
                } else if (_state.value == State.CONNECTED) {
                    failSetup(g, "Bluetooth service discovery timed out")
                }
            }
        }
        return true
    }

    /**
     * A connect never reached CONNECTED. The address is suspect (rotated RPA), so drop the cache. If the
     * attempt came FROM the cache, re-acquire immediately with a scan (fresh address + rnd) rather than
     * idling until the next keep-alive tick. A connect straight off a fresh scan match just fails normally
     * (keep-alive retries) so a car that won't accept connections can't drive a scan-start storm into
     * Android's 5-scans-per-30s throttle.
     */
    private fun onConnectFailed(reason: String) {
        cached = null
        if (connectingFromCache) {
            connectingFromCache = false
            Logx.w("ble", "$reason (cached device) - dropping it and re-acquiring with a scan")
            _state.value = State.IDLE   // connect() requires a resting state
            connect(null, background = lastConnectBackground)
        } else {
            clearUnconfirmedPresence("connect failed")
            fail(reason)
        }
    }

    private fun recordHandshakeFailure() {
        // Preserve the battery-saving backoff for repeated failures of the actual car.
        handshakeFailStreak = (handshakeFailStreak + 1).coerceAtMost(HANDSHAKE_FAIL_THRESHOLD + 2)
        if (handshakeFailStreak >= HANDSHAKE_FAIL_THRESHOLD) {
            val backoff = (HANDSHAKE_BACKOFF_BASE_MS shl (handshakeFailStreak - HANDSHAKE_FAIL_THRESHOLD))
                .coerceAtMost(HANDSHAKE_BACKOFF_MAX_MS)
            handshakeBackoffUntilMs = android.os.SystemClock.elapsedRealtime() + backoff
            Logx.w("ble", "DK handshake failed ${handshakeFailStreak}x - backing off auto-reconnect ${backoff / 1000}s")
        }
    }

    /** Detach first so callbacks from a retired client cannot affect a replacement.
     * Called under the manager lock, before publishing any retryable state. */
    @SuppressLint("MissingPermission")
    private fun releaseGatt(alreadyDisconnected: Boolean = false) {
        val old = gatt
        gatt = null
        connectWatchdog?.cancel()
        connectWatchdog = null
        setupJob?.cancel()
        setupJob = null
        discoveryRequested = false
        notifyStep?.complete(false)
        notifyStep = null
        writeAck?.complete(false)
        writeAck = null
        // Keep the transport's inbound handler wired for the next connection.
        (session as? RealDkSession)?.reset()
        chWrite1 = null; chWrite2 = null; chNotify1 = null; chNotify2 = null
        advBroadcastRnd = null
        maxChunk = 20
        reasm1.reset(); reasm2.reset()
        rssiResult.set(null)
        _liveRssi.value = null
        lastControllerRssiRequestTickMs = 0L
        lastRadarRssiRequestTickMs = 0L
        lastRssiCallbackTickMs = 0L
        if (old != null) {
            if (!alreadyDisconnected) runCatching { old.disconnect() }
            runCatching { old.close() }
        }
    }

    @Synchronized
    private fun failSetup(g: BluetoothGatt, message: String) {
        if (g !== gatt) return
        cached = null
        connectingFromCache = false
        setupRetries = 0
        releaseGatt()
        clearUnconfirmedPresence("setup failed")
        fail(message)
    }

    @SuppressLint("MissingPermission")
    @Synchronized
    fun disconnect(preserveRangeHint: Boolean = false) {
        retryJob?.cancel()
        retryJob = null
        stopScanInternal(runCatching { adapter?.bluetoothLeScanner }.getOrNull())
        releaseGatt()
        if (!preserveRangeHint) clearUnconfirmedPresence("disconnect")
        _state.value = State.IDLE
    }

    /**
     * Bring up a FRESH DK session on demand - the programmatic equivalent of the user's manual
     * "tap Bluetooth off then on" on the Key tab. Used to recover a session that has gone STALE while
     * the GATT link stayed up: the car appears to time out its cert/handshake epoch after a while, so
     * commands are silently ignored even though we never left SESSION_READY. Dropping the link forces
     * the car to release the stale session; the reconnect runs a clean handshake (fresh rnd + GCM
     * keys). Returns true once SESSION_READY, false on timeout. Requires a provisioned credential.
     */
    suspend fun refreshSession(timeoutMs: Long = 15_000L): Boolean {
        if (!parkedKey.allowLink) return false
        if (!hasCredential) { Logx.w("ble", "refreshSession: no credential"); return false }
        Logx.d("ble", "refreshSession: dropping the link for a fresh DK session")
        disconnect()
        delay(800) // let the stack settle and the car release the stale session before reconnecting
        if (!reconnectLast()) connect(null)
        val result = withTimeoutOrNull(timeoutMs) { state.first { it == State.SESSION_READY || it == State.ERROR } }
        if (result != State.SESSION_READY) Logx.w("ble", "refreshSession ended in ${_state.value}")
        return result == State.SESSION_READY
    }

    // ---------------- GATT callbacks ----------------

    private val gattCallback = object : android.bluetooth.BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            // connectGatt can dispatch on a binder thread before returning its handle.
            synchronized(this@DkBleManager) {
                if (g !== gatt) return
                Logx.d("ble", "onConnectionStateChange status=$status newState=$newState")
                when (newState) {
                    BluetoothProfile.STATE_CONNECTED -> {
                        if (_state.value != State.CONNECTING) return
                        if (status != BluetoothGatt.GATT_SUCCESS) {
                            failSetup(g, "Bluetooth connection failed (status=$status)")
                            return
                        }
                        _state.value = State.CONNECTED
                        if (!runCatching { g.requestMtu(247) }.getOrDefault(false)) discover(g)
                    }
                    BluetoothProfile.STATE_DISCONNECTED -> {
                        val previous = _state.value
                        releaseGatt(alreadyDisconnected = true)
                        clearUnconfirmedPresence("disconnect")
                        when {
                            previous == State.SESSION_READY -> _state.value = State.IDLE
                            previous == State.CONNECTING -> {
                                setupRetries = 0
                                onConnectFailed("connect failed (status=$status)")
                            }
                            cached != null && setupRetries < MAX_SETUP_RETRIES -> {
                                // Only unexpected mid-setup drops come here. Deliberate closes and
                                // handshake failures already detached their client before close().
                                setupRetries++
                                val target = cached
                                _state.value = State.IDLE
                                Logx.w("ble", "setup drop (status=$status) — fast reconnect retry #$setupRetries")
                                retryJob = scope.launch {
                                    delay(SETUP_RETRY_DELAY_MS)
                                    synchronized(this@DkBleManager) {
                                        if (cached === target && _state.value == State.IDLE) {
                                            reconnectLast(background = lastConnectBackground)
                                        }
                                    }
                                }
                            }
                            else -> {
                                setupRetries = 0
                                cached = null
                                recordHandshakeFailure()
                                fail("disconnected (status=$status)")
                            }
                        }
                    }
                }
            }
        }

        @SuppressLint("MissingPermission")
        private fun discover(g: BluetoothGatt) {
            if (discoveryRequested) return
            discoveryRequested = true
            if (!runCatching { g.discoverServices() }.getOrDefault(false)) {
                failSetup(g, "Bluetooth service discovery could not start")
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            synchronized(this@DkBleManager) {
                if (g !== gatt || _state.value != State.CONNECTED || discoveryRequested || setupJob != null) return
                if (status == BluetoothGatt.GATT_SUCCESS) maxChunk = (mtu - 3).coerceAtLeast(20)
                discover(g)
            }
        }

        @SuppressLint("MissingPermission")
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            synchronized(this@DkBleManager) {
                if (g !== gatt || _state.value != State.CONNECTED || setupJob != null) return
                if (!parkedKey.allowLink) return disconnect(preserveRangeHint = true)
                if (status != BluetoothGatt.GATT_SUCCESS) return failSetup(g, "Service discovery failed (status=$status)")
                val svc = g.getService(UUID.fromString(DkProtocol.SERVICE_UUID))
                    ?: return failSetup(g, "DK service not found")
                chWrite1 = svc.getCharacteristic(UUID.fromString(DkProtocol.CHAR_CH1_WRITE))
                chNotify1 = svc.getCharacteristic(UUID.fromString(DkProtocol.CHAR_CH1_NOTIFY))
                chWrite2 = svc.getCharacteristic(UUID.fromString(DkProtocol.CHAR_CH2_WRITE))
                chNotify2 = svc.getCharacteristic(UUID.fromString(DkProtocol.CHAR_CH2_NOTIFY))
                if (chWrite1 == null || chNotify1 == null) return failSetup(g, "DK characteristics missing")
                connectWatchdog?.cancel()
                connectWatchdog = null
                setupJob = scope.launch { setupNotificationsAndEstablish(g) }
            }
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, ch: BluetoothGattCharacteristic, status: Int) {
            synchronized(this@DkBleManager) {
                if (g === gatt) writeAck?.complete(status == BluetoothGatt.GATT_SUCCESS)
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            synchronized(this@DkBleManager) {
                if (g === gatt) notifyStep?.complete(status == BluetoothGatt.GATT_SUCCESS)
            }
        }

        override fun onReadRemoteRssi(g: BluetoothGatt, rssi: Int, status: Int) {
            synchronized(this@DkBleManager) {
                if (g !== gatt) return
                val now = SystemClock.elapsedRealtime()
                lastRssiCallbackTickMs = now
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    _liveRssi.value = rssi
                    rssiResult.set(RssiSample(g, rssi, now, rssiRequestSeq.get()))
                } else {
                    rssiResult.set(null)
                }
            }
        }

        // API < 33
        @Deprecated("Deprecated in API 33")
        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic) {
            if (g !== gatt) return
            @Suppress("DEPRECATION") onNotify(g, ch.uuid, ch.value ?: ByteArray(0))
        }
        // API >= 33
        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray) {
            if (g !== gatt) return
            onNotify(g, ch.uuid, value)
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun setupNotificationsAndEstablish(g: BluetoothGatt) {
        try {
            if (g !== gatt) return
            if (!parkedKey.allowLink) return disconnect(preserveRangeHint = true)
            // Calibration is the only flow that requires a link-layer bond.
            runCatching { clearBond(g.device, "connect cleanup") }
            val primary = chNotify1 ?: return failSetup(g, "DK characteristics missing")
            if (!enableNotify(g, primary)) return failSetup(g, "enable notify 2A11 failed")
            if (g !== gatt) return
            chNotify2?.let { if (!enableNotify(g, it)) Log.w(TAG, "enable notify 2A13 failed (continuing)") }
            if (g !== gatt || _state.value != State.CONNECTED) return
            Logx.d("ble", "starting DK handshake …")
            (session as RealDkSession).establish()
            synchronized(this) {
                if (g !== gatt) return
                Logx.d("ble", "DK session READY")
                setupRetries = 0
                resetHandshakeBackoff()
                _state.value = State.SESSION_READY
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            // A disconnect owns its state transition and must not count as a handshake failure.
            throw e
        } catch (e: Exception) {
            synchronized(this) {
                if (g !== gatt) return
                recordHandshakeFailure()
                failSetup(g, "DK handshake: ${e.message}")
            }
        }
    }

    /**
     * On-demand BLE bond for the CURRENT car link - called ONLY by the calibration flow (the car gates
     * 0x0138 PAIRING_RESP + calibration acceptance on a bonded link). Not called on ordinary connects, so
     * lock/unlock and the proximity auto-connects never trigger a pairing prompt. Returns true if bonded.
     */
    suspend fun ensureBonded(): Boolean {
        val dev = gatt?.device ?: run { Logx.w("ble", "ensureBonded: no active GATT device"); return false }
        return ensureBonded(dev)
    }

    /** The device the last bond attempt was made against, so cleanup works even after the GATT link
     *  dropped and `gatt` is null (the exact case that left a stuck BONDING and caused the buzz). */
    @Volatile private var lastBondDevice: BluetoothDevice? = null

    /**
     * Clear any bond (or stuck in-progress bonding) with [device]. We only ever createBond() to nudge the
     * car into sending 0x0138 during calibration - the STORED bond is useless and actively harmful: the car
     * ROTATES its BLE address, so a persisted/half-formed bond never matches the next session and Android
     * keeps re-attempting the pairing (the "constant pairing request" buzz). cancelBondProcess() aborts a
     * hung BONDING; removeBond() drops a completed one. Both are hidden APIs (no public counterpart to
     * createBond()). Quiet + idempotent: a no-op when already NONE.
     */
    @SuppressLint("MissingPermission")
    private fun clearBond(device: BluetoothDevice?, reason: String) {
        val dev = device ?: return
        val state = dev.bondState
        if (state == BluetoothDevice.BOND_NONE) return
        if (state == BluetoothDevice.BOND_BONDING) {
            runCatching { dev.javaClass.getMethod("cancelBondProcess").invoke(dev) }
                .onSuccess { Logx.d("ble", "cancelBondProcess ${dev.address} ($reason)") }
                .onFailure { Logx.w("ble", "cancelBondProcess failed: ${it.message}") }
        }
        runCatching { dev.javaClass.getMethod("removeBond").invoke(dev) }
            .onSuccess { Logx.d("ble", "removeBond ${dev.address} ($reason)") }
            .onFailure { Logx.w("ble", "removeBond failed: ${it.message}") }
    }

    /** Public entry: clear the transient calibration bond after a calibration run. Uses the live device
     *  or the last bond target, so it still works if the car already dropped the link. */
    fun removeBond() = clearBond(gatt?.device ?: lastBondDevice, "post-calibration")

    /**
     * Ensure a BLE link-layer BOND with the car before calibration. Idempotent: if already BONDED
     * (subsequent sessions) it returns immediately. Otherwise it calls createBond() and waits for the
     * ACTION_BOND_STATE_CHANGED broadcast to reach BONDED (or BOND_NONE = failed), up to [timeoutMs].
     * See the call site for WHY (stock bonds; the car gates 0x0138 + calibration on it).
     */
    @SuppressLint("MissingPermission")
    private suspend fun ensureBonded(device: BluetoothDevice, timeoutMs: Long = 12_000L): Boolean {
        lastBondDevice = device   // remember the target so post-calibration cleanup works even if the link drops
        if (device.bondState == BluetoothDevice.BOND_BONDED) {
            Logx.d("ble", "already bonded ${device.address}"); return true
        }
        val done = CompletableDeferred<Boolean>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                if (intent.action != BluetoothDevice.ACTION_BOND_STATE_CHANGED) return
                @Suppress("DEPRECATION")
                val dev = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                if (dev?.address != device.address) return
                val state = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.BOND_NONE)
                Logx.d("ble", "bond state -> $state for ${device.address}")
                when (state) {
                    BluetoothDevice.BOND_BONDED -> done.complete(device.bondState == BluetoothDevice.BOND_BONDED)
                    BluetoothDevice.BOND_NONE -> done.complete(false)   // BONDING -> NONE = pairing failed
                }
            }
        }
        val filter = IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
            appContext.registerReceiver(receiver, filter, android.Manifest.permission.BLUETOOTH_PRIVILEGED, null, Context.RECEIVER_EXPORTED)
        else appContext.registerReceiver(receiver, filter, android.Manifest.permission.BLUETOOTH_PRIVILEGED, null)
        return try {
            // Force LE transport. Plain createBond() uses TRANSPORT_AUTO, which on a dual-mode device can
            // pick BR/EDR (classic) pairing - the wrong stack for a BLE key and a likely source of the odd
            // pairing prompts. createBond(int transport) is hidden, so call it by reflection; fall back to
            // the default only if that fails.
            Logx.d("ble", "createBond ${device.address} (LE transport)")
            val started = runCatching {
                val m = device.javaClass.getMethod("createBond", Int::class.javaPrimitiveType)
                m.invoke(device, 2) as Boolean   // 2 = BluetoothDevice.TRANSPORT_LE
            }.getOrElse {
                Logx.w("ble", "createBond(LE) reflection failed (${it.message}); using default transport")
                device.createBond()
            }
            if (!started) { Logx.w("ble", "createBond() returned false"); false }
            // The car sends 0x0138 on the ATTEMPT, so a timeout here is non-fatal - calibration proceeds.
            else withTimeoutOrNull(timeoutMs) { done.await() } ?: run { Logx.w("ble", "bond timeout (continuing)"); false }
        } finally {
            runCatching { appContext.unregisterReceiver(receiver) }
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun enableNotify(g: BluetoothGatt, ch: BluetoothGattCharacteristic): Boolean {
        val step = CompletableDeferred<Boolean>()
        synchronized(this) {
            if (g !== gatt || !g.setCharacteristicNotification(ch, true)) return false
            val cccd = ch.getDescriptor(UUID.fromString(DkProtocol.CCCD_UUID)) ?: return false
            notifyStep = step
            val enable = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            val accepted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                g.writeDescriptor(cccd, enable) == android.bluetooth.BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION") run { cccd.value = enable; g.writeDescriptor(cccd) }
            }
            if (!accepted) return false
        }
        return withTimeoutOrNull(4000) { step.await() } ?: false
    }

    @Synchronized
    private fun onNotify(g: BluetoothGatt, uuid: UUID, bytes: ByteArray) {
        if (g !== gatt) return
        val reasm = if (uuid.toString().equals(DkProtocol.CHAR_CH2_NOTIFY, true)) reasm2 else reasm1
        val frameBytes = reasm.feed(bytes, zeekrX = DkProtocol.isZeekrX(credential?.vin)) ?: return
        try {
            val f = DkFrame.decode(frameBytes)
            lastInboundMs = System.currentTimeMillis() // the car is talking = activity
            runCatching { onInboundActivity?.invoke() }
            Logx.d("ble", "<- frame cmd=0x${f.cmdId.toString(16)} ${DkProtocol.name(f.cmdId)} body=${f.body.size}B")
            inboundHandler?.invoke(f.cmdId, f.body)
        } catch (e: DkFrameException) {
            Logx.w("ble", "bad inbound frame: ${e.message} (${frameBytes.size} bytes)")
        }
    }

    // ---------------- DkTransport ----------------

    @SuppressLint("MissingPermission")
    override suspend fun write(cmd: Int, framed: ByteArray): Boolean = writeLock.withLock {
        val g = gatt ?: return false
        val ch = (if (DkProtocol.isChannel2(cmd)) chWrite2 else chWrite1) ?: return false
        Logx.d("ble", "-> frame cmd=0x${cmd.toString(16)} ${DkProtocol.name(cmd)} ${framed.size}B")
        // Keep writes paced by the local callback even for BX1E's write-without-response.
        val isX = framed.getOrNull(1) == DkProtocol.VER_ZEEKR_X
        val writeType = if (isX) BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            else BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        val chunkSize = if (isX) minOf(maxChunk, DkProtocol.X_MAX_CHUNK) else maxChunk
        for (chunk in DkFragmenter.split(framed, chunkSize)) {
            val ack = CompletableDeferred<Boolean>()
            val ok = synchronized(this) {
                if (g !== gatt) return false
                writeAck = ack
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    g.writeCharacteristic(ch, chunk, writeType) == android.bluetooth.BluetoothStatusCodes.SUCCESS
                } else {
                    @Suppress("DEPRECATION") run {
                        ch.writeType = writeType
                        ch.value = chunk
                        g.writeCharacteristic(ch)
                    }
                }
            }
            if (!ok || withTimeoutOrNull(4000) { ack.await() } != true || g !== gatt) return false
        }
        return true
    }

    override fun onInbound(handler: (Int, ByteArray) -> Unit) { inboundHandler = handler }

    override fun broadcastRnd(): ByteArray? = advBroadcastRnd

    // ---- in-cabin positioning beacon (self-cal pos4 + passive entry) ----
    // The phone BROADCASTS a fixed manufacturer advertisement while the DK session is up so the car's
    // anchors can localize it. Captured live from stock (frida, 2026-09-25): stock advertises the SAME
    // stock (m0/c.smali) advertises ONLY via legacy startAdvertising - manufacturer id 0x7F99, data
    // 07 09 43 58, LOW_LATENCY + TX_HIGH + connectable + no timeout, one continuous burst at session-up
    // (NOT per-position). VERIFIED 2026-09-25: the whole stock app has ZERO startAdvertisingSet /
    // AdvertisingSetParameters; the startAdvertisingSet seen in Frida captures was Android's own internal
    // emulation of the legacy call (API 26+), not stock behaviour. So we mirror LEGACY ONLY.
    // Session reset can enter from a GATT callback with the manager lock already held.
    // Beacon lifecycle must never acquire that lock while holding the session lock.
    private val beaconLock = Any()
    private var beaconAdvertiser: BluetoothLeAdvertiser? = null
    private var beaconCallback: AdvertiseCallback? = null

    @SuppressLint("MissingPermission")
    override fun startPositioningBeacon(): Unit = synchronized(beaconLock) {
        if (!parkedKey.allowBeacon) return
        if (beaconCallback != null) return                                    // already advertising
        val a = adapter ?: run { Logx.w("ble", "beacon: no BT adapter"); return }
        if (!a.isEnabled) { Logx.w("ble", "beacon: BT off"); return }
        if (!a.isMultipleAdvertisementSupported) { Logx.w("ble", "beacon: radio has no LE advertising"); return }
        val adv = a.bluetoothLeAdvertiser ?: run { Logx.w("ble", "beacon: no LE advertiser"); return }
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)    // stock mode=2
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)        // stock txPower=3
            // Advertise non-connectably (ADV_NONCONN_IND): passive entry anchors only measure RSSI,
            // and the phone always initiates the DK GATT link as Central. This prevents Bosch head
            // units (e.g. 7X) from connecting into our beacon and wedging wireless Android Auto (#92).
            .setConnectable(false)
            .setTimeout(0)                                                   // stock timeout=0
            .build()
        val data = AdvertiseData.Builder()
            .addManufacturerData(BEACON_MFR_ID, BEACON_MFR_DATA)              // 0x7F99 / 07094358 (stock beacon)
            .setIncludeDeviceName(false)
            .setIncludeTxPowerLevel(false)
            .build()
        val scanResp = AdvertiseData.Builder()                                // stock scanResp = empty
            .setIncludeDeviceName(false).setIncludeTxPowerLevel(false).build()
        val cb = object : AdvertiseCallback() {
            override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
                Logx.d("ble", "beacon: advertising (mfr=0x%04x data=%s)".format(
                    BEACON_MFR_ID, BEACON_MFR_DATA.joinToString("") { "%02x".format(it) }))
            }
            override fun onStartFailure(errorCode: Int) {
                synchronized(beaconLock) {
                    if (beaconCallback === this) { beaconCallback = null; beaconAdvertiser = null }
                }
                Logx.w("ble", "beacon: start failed err=$errorCode")
            }
        }
        beaconAdvertiser = adv
        beaconCallback = cb
        runCatching { adv.startAdvertising(settings, data, scanResp, cb) }
            .onFailure { Logx.w("ble", "beacon: startAdvertising threw ${it.message}"); beaconCallback = null; beaconAdvertiser = null }
        Unit
    }

    @SuppressLint("MissingPermission")
    override fun stopPositioningBeacon(): Unit = synchronized(beaconLock) {
        val adv = beaconAdvertiser; val cb = beaconCallback
        if (adv != null && cb != null) { runCatching { adv.stopAdvertising(cb) }; Logx.d("ble", "beacon: stopped") }
        beaconAdvertiser = null; beaconCallback = null
    }

    override fun close() { stopPositioningBeacon(); inboundHandler = null }

    private fun fail(msg: String) { lastError = msg; Logx.e("ble", msg); _state.value = State.ERROR }

    companion object {
        private const val TAG = "DkBleManager"
        // Must match the <attribution android:tag> declared in the manifest.
        private const val ATTRIBUTION_TAG = "proximity"
        /** In-cabin positioning beacon, captured LIVE from the stock app 2026-09-24:
         *  FactorEngine.genPSBroadcast("null") = 99 7f 07 09 43 58 -> the m0.a splitter takes bytes[0:2]
         *  little-endian as the manufacturer id (0x7F99) and bytes[2:] as the data (07 09 43 58). The
         *  genPSBroadcast argument was "null", so this is a FIXED constant, NOT per-VIN/per-key. The car's
         *  interior passive anchors localize the phone off this advert; without it self-calibration
         *  position 4 -> errCode 8. Advertised (LOW_LATENCY + TX_HIGH + connectable, no timeout) for the
         *  whole DK session via LEGACY startAdvertising only, exactly as stock (m0/c.smali). */
        private const val BEACON_MFR_ID = 0x7F99
        private val BEACON_MFR_DATA = byteArrayOf(0x07, 0x09, 0x43, 0x58)
        /** Legacy v0.4.80 untagged request code (kept separate for upgrade cleanup). */
        private const val PRESENCE_LEGACY_REQUEST_CODE = 0x2ee5  // "ZEE(kr)"
        /** Dedicated request code for URI-scoped tagged presence PendingIntents. */
        private const val PRESENCE_TAGGED_REQUEST_CODE = 0x2ee6
        private const val PRESENCE_PREFS = "dk_presence_reg"
        private const val KEY_ACTIVE_REG_ID = "active_reg_id"
        private const val KEY_LAST_REG_ID = "last_reg_id"
        private const val KEY_LEGACY_RETIRED = "legacy_retired"
        private const val KEY_PENDING_CLEANUP_REG_ID = "pending_cleanup_reg_id"
        private const val SCAN_TIMEOUT_MS = 20_000L
        internal const val WALK_DISCOVERY_MS = 15_000L
        /** Drop stale presence after this many consecutive non-walk scan failures. */
        private const val MAX_CONSECUTIVE_SCAN_FAILURES = 3
        /** Grace window after a connected mode switch before a fresh FIRST_MATCH counts as re-entry.
         *  Scaled by scan mode because screen-off BACKGROUND (LOW_POWER) can take >10 s to match. */
        private const val WALKING_SWITCH_REENTRY_MS = 5_000L
        private const val LONG_WALK_SWITCH_REENTRY_MS = 10_000L
        private const val BACKGROUND_SWITCH_REENTRY_MS = 20_000L
        /** Bound the wait for a Bluetooth connection and its service discovery callbacks. */
        private const val CONNECT_TIMEOUT_MS = 12_000L
        /** Cached RPAs connect quickly when current; fail fast and rescan if the RPA rotated. */
        private const val CACHED_CONNECT_TIMEOUT_MS = 4_000L
        /** Past this age the cached device/rnd is treated as stale (the car's RPA, and with it the
         *  broadcast-random, has probably rotated - BLE's default is 15 min) and reconnects scan instead. */
        private const val CACHE_MAX_AGE_MS = 10 * 60_000L
        // Fast recovery from an unexpected mid-setup drop (status 19): retry reconnectLast this many
        // times, waiting this long between (long enough for the car to release its side, short enough
        // to beat the ~20 s offloaded presence scan). Exhausted → fall back to the scan path.
        private const val MAX_SETUP_RETRIES = 3
        private const val SETUP_RETRY_DELAY_MS = 900L
        // Auto-reconnect backoff after repeated DK-handshake failures (car won't complete the handshake).
        private const val HANDSHAKE_FAIL_THRESHOLD = 3
        private const val HANDSHAKE_BACKOFF_BASE_MS = 30_000L
        private const val HANDSHAKE_BACKOFF_MAX_MS = 120_000L
        private const val RADAR_RSSI_MIN_INTERVAL_MS = 350L
        private const val RADAR_CONTROLLER_YIELD_MS = 750L
        private const val RADAR_CONTROLLER_INFLIGHT_MS = 1_500L
        private const val RADAR_SELF_INFLIGHT_MS = 1_000L

        internal fun shouldIssueRadarRssi(
            nowTickMs: Long,
            lastControllerReqTickMs: Long,
            lastRadarReqTickMs: Long,
            lastCallbackTickMs: Long,
            minIntervalMs: Long = RADAR_RSSI_MIN_INTERVAL_MS,
        ): Boolean {
            if (lastControllerReqTickMs > 0L) {
                val sinceCtrl = nowTickMs - lastControllerReqTickMs
                if (sinceCtrl < RADAR_CONTROLLER_YIELD_MS) return false
                if (lastControllerReqTickMs > lastCallbackTickMs && sinceCtrl < RADAR_CONTROLLER_INFLIGHT_MS) return false
            }
            if (lastCallbackTickMs > 0L && nowTickMs - lastCallbackTickMs < minIntervalMs) return false
            if (lastRadarReqTickMs > 0L) {
                val sinceRadar = nowTickMs - lastRadarReqTickMs
                if (sinceRadar < minIntervalMs) return false
                if (lastRadarReqTickMs > lastCallbackTickMs && sinceRadar < RADAR_SELF_INFLIGHT_MS) return false
            }
            return true
        }
        @Volatile private var INSTANCE: DkBleManager? = null
        fun get(context: Context): DkBleManager =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: DkBleManager(context.applicationContext).also { INSTANCE = it }
            }
    }
}
