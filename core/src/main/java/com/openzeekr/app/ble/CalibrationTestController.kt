package com.openzeekr.app.ble

import android.content.Context
import com.openzeekr.app.util.Logx
import com.openzeekr.app.util.catchingFailure
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/**
 * Drives the two separate proximity calibration flows:
 *  - **Phone calibration** ([runPhoneCalibration]): 2-step live RSSI walk (unlock spot, lock spot)
 *    with a short pocket countdown; saves direct Phone-control unlock/lock thresholds without
 *    bonding or running the car's 0x0190/0x0192 protocol.
 *  - **Car calibration** ([runCalibration]): Zeekr's 4-position distance calibration (0x0190–0x0199)
 *    that saves the car's 200-byte 0x0194 table for Car-control mode without touching Phone-control
 *    thresholds.
 * Car-side locking preferences are changed separately by explicit requests from the key screen.
 */
class CalibrationTestController(
    context: Context,
    private val ble: DkBleManager,
    private val scope: CoroutineScope,
    private val store: com.openzeekr.app.config.ConfigStore,
    private val phonePrepSeconds: Int = DEFAULT_PHONE_PREP_SECONDS,
    private val phoneMeasureSeconds: Int = DEFAULT_PHONE_MEASURE_SECONDS,
    private val phoneSampleIntervalMs: Long = DEFAULT_PHONE_SAMPLE_INTERVAL_MS,
    private val pollRssi: () -> Int? = ble::pollRemoteRssi,
    private val reprimeRssi: () -> Unit = { ble.reprimeRemoteRssi() },
) {
    enum class Mode { NONE, PHONE, CAR }
    enum class Phase { IDLE, CONNECTING, RUNNING, DONE, ERROR }

    data class State(
        val mode: Mode = Mode.NONE,
        val phase: Phase = Phase.IDLE,
        val busy: Boolean = false,
        val changingPassiveSetting: Boolean = false,
        val message: String = "",
        /** True once a 200-byte car table has been captured + persisted (replay is then possible). */
        val hasTable: Boolean = false,
        /** Key target identity (`userId|accountUuid|vin|deviceId|dkId`) that owns the saved table. */
        val tableTargetKey: String? = null,
        /** Step 1..totalSteps while a walk is active (0 = not stepping). */
        val step: Int = 0,
        val totalSteps: Int = 0,
        /** True during the short pocket/hand prep countdown before [measuring] starts. */
        val preparing: Boolean = false,
        /** True while measuring the current position — the UI disables Continue and shows [secondsLeft]. */
        val measuring: Boolean = false,
        /** Countdown (s) shown while [preparing] or [measuring]. */
        val secondsLeft: Int = 0,
        /** Latest live BLE RSSI reading during phone calibration, or null when unavailable. */
        val liveRssi: Int? = null,
        /** Median RSSI captured in Phone calibration step 1 (unlock spot). */
        val measuredUnlockRssi: Int? = null,
        /** Median RSSI captured in Phone calibration step 2 (lock spot). */
        val measuredLockRssi: Int? = null,
    ) {
        /** True while either calibration walk owns the BLE link (proximity stands down). */
        val isCalibrating: Boolean get() = busy && !changingPassiveSetting

        /** True only when a valid 200-byte car table belongs to [target]. */
        fun hasTableFor(target: PassiveKeyTarget?): Boolean =
            hasTable && target != null && tableTargetKey == targetKey(target)
    }

    val isCalibrating: Boolean get() = _state.value.isCalibrating

    private val _state = MutableStateFlow(State(hasTable = false))
    val state: StateFlow<State> = _state

    /** Persisted captured table (plaintext 200B), hash (4B), and target binding metadata. */
    private val tableFile = File(context.filesDir, "selfcalib_table.bin")
    private val hashFile = File(context.filesDir, "selfcalib_hash.bin")
    private val metaFile = File(context.filesDir, "selfcalib_meta.txt")

    private val operation = Mutex()
    @Volatile private var job: Job? = null

    private fun launchCalibration(mode: Mode, block: suspend CoroutineScope.() -> Unit) {
        if (!operation.tryLock()) return
        setState {
            State(
                mode = mode,
                phase = Phase.RUNNING,
                busy = true,
                hasTable = it.hasTable,
                tableTargetKey = it.tableTargetKey,
            )
        }
        val task = scope.launch(start = CoroutineStart.LAZY, block = block)
        job = task
        task.invokeOnCompletion { failure ->
            stepGate = null
            setState {
                when (failure) {
                    is kotlinx.coroutines.CancellationException -> State(
                        mode = mode,
                        hasTable = it.hasTable,
                        tableTargetKey = it.tableTargetKey,
                        message = "Cancelled.",
                    )
                    null -> it.copy(busy = false, preparing = false, measuring = false, secondsLeft = 0)
                    else -> State(
                        mode = mode,
                        phase = Phase.ERROR,
                        hasTable = it.hasTable,
                        tableTargetKey = it.tableTargetKey,
                        message = "Calibration interrupted.",
                    )
                }
            }
            job = null
            operation.unlock()
        }
        task.start()
    }

    init {
        val meta = runCatching {
            if (tableFile.exists() && tableFile.length() == CAR_TABLE_BYTES.toLong() && metaFile.exists()) {
                metaFile.readText().trim().ifBlank { null }
            } else null
        }.getOrNull()
        _state.value = _state.value.copy(hasTable = meta != null, tableTargetKey = meta)
    }

    /**
     * The stock 4-step positions, in the REAL order observed running stock smart-calibration at the
     * car (2026-09-20, owner). The type byte we send with each 0x0192 (calibLoc) is the 1-based index
     * IN THIS ORDER, so the order matters: the car labels each RSSI measurement by position, and a
     * mislabelled position poisons the fitted table.
     *
     * The four points fit the phone's RSSI->distance+direction model:
     *  1 door handle  = the passive-entry "at the handle" near threshold (ties to the 0x182 handle
     *                   ranging round) - the DRIVER's door, ~0 m.
     *  2 6 m driver-side = far-field on the driver's side (distance decay + left/right direction). Phrased
     *                   as "driver's side", NOT "left", so it is correct for LHD (left) AND RHD (right).
     *  3 6 m rear     = far-field, behind (front/back direction).
     *  4 charger      = "inside the cabin" reference (don't-lock / allow-drive threshold).
     */
    val stepPrompts: List<String> = listOf(
        "1/4  Hold the back of your phone against the driver's door handle, with the screen facing you. Tap Continue, then keep it still while measuring.",
        "2/4  Walk ~1 car length (7–8 steps / ~6 m) straight out on the DRIVER'S SIDE of the car. Then tap Continue.",
        "3/4  Walk ~1 car length (7–8 steps / ~6 m) straight behind the REAR bumper. Then tap Continue.",
        "4/4  Sit inside the car and place your phone on the WIRELESS CHARGING pad. Then tap Continue.",
    )

    val phoneStepPrompts: List<String> = listOf(
        "1/2  Stand where you want the car to UNLOCK. Tap Continue, then hold or pocket your phone as usual during the short countdown.",
        "2/2  Walk to where you want the car to LOCK. Tap Continue, then hold or pocket your phone as usual during the short countdown.",
    )

    /** Signalled by the UI when the tester has reached the current position (advances [runCalibration]). */
    @Volatile private var stepGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null

    /** Tester tapped "Continue" / "I'm in position" for the current calibration step. */
    fun advanceStep() { stepGate?.complete(Unit) }

    /**
     * The 0x0190 CALIBRATION_START type byte - the one value static RE could not recover (it lives in
     * the stock UI, not the SDK). [runCalibration] sends this (proven value = 1 from the wire capture).
     * Settable from the UI so, once the sweep finds the value the car answers, Run uses it.
     */
    // The exact stock CALIBRATION_START sequence, from the FULL decrypted BLE capture (frida_ble_all.js,
    // 2026-09-23, stock spoofed Pixel 6a): stock sends 0x0190 exactly ONCE with type=1, then 4x 0x0192
    // types 1..4, then the car pushes 0x0194 (pos4 -> errCode 7 + 200B table). The earlier "double 0x0190"
    // (startSelfCalibration 2 then 1) was misread from the btsnoop header-only log; an extra 0x0190
    // desyncs the car's phase counter and is why our pos4 landed on errCode 8 (error) not 7 (finalize).
    @Volatile var startType: Byte = 1       // 0x0190 start type (single), proven from the wire capture

    // Stock walks 4 positions with loc types 1,2,3,4 (our types already match). See dk-selfcalib-test-harness.
    @Volatile var stepCount: Int = 4

    // ---------------- phone-control 2-step RSSI calibration ----------------

    /**
     * Measure this phone's live BLE RSSI at two user-chosen spots (unlock spot, then lock spot)
     * and save them directly as Phone-control thresholds. Never bonds, never touches the car's
     * 0x0190/0x0194 table, and gives a short prep countdown so the user can pocket their phone.
     */
    fun runPhoneCalibration() {
        launchCalibration(Mode.PHONE) launch@{
            if (!ensureSession()) return@launch
            val startCfg = store.current()
            val vin = ble.session.establishedVin
            if (vin == null || vin != startCfg.vin) {
                finishErr("Connected key does not match the selected car.")
                return@launch
            }
            val startUserId = startCfg.userId
            fun sameSelection() = store.current().let { it.vin == vin && it.userId == startUserId }
            setState { it.copy(phase = Phase.RUNNING, totalSteps = phoneStepPrompts.size) }
            val captured = arrayOfNulls<Int>(phoneStepPrompts.size)
            for (i in phoneStepPrompts.indices) {
                val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
                stepGate = gate
                setState {
                    it.copy(
                        step = i + 1,
                        preparing = false,
                        measuring = false,
                        secondsLeft = 0,
                        message = phoneStepPrompts[i],
                    )
                }
                val preview = launch {
                    while (isActive) {
                        if (ble.state.value == DkBleManager.State.SESSION_READY) {
                            pollRssi()?.takeIf { it in VALID_RSSI_RANGE }?.let { rssi -> setState { it.copy(liveRssi = rssi) } }
                        }
                        delay(phoneSampleIntervalMs)
                    }
                }
                val proceeded = withTimeoutOrNull(180_000) { gate.await(); true } == true
                preview.cancelAndJoin()
                stepGate = null
                if (!proceeded) {
                    finishErr("Timed out waiting for step ${i + 1}.")
                    return@launch
                }
                if (!sameSelection()) {
                    finishErr("Selected car or account changed during calibration.")
                    return@launch
                }
                if (ble.state.value != DkBleManager.State.SESSION_READY || ble.session.establishedVin != vin) {
                    finishErr("Bluetooth connection lost. Stand near the car and try again.")
                    return@launch
                }
                // Short countdown so the user can drop the phone into their pocket / natural carry.
                if (phonePrepSeconds > 0) {
                    setState {
                        it.copy(
                            preparing = true,
                            measuring = false,
                            secondsLeft = phonePrepSeconds,
                            message = "Carry your phone as usual (pocket/hand)…",
                        )
                    }
                    for (s in phonePrepSeconds downTo 1) {
                        setState { it.copy(secondsLeft = s) }
                        delay(1_000L)
                        if (!sameSelection()) {
                            finishErr("Selected car or account changed during calibration.")
                            return@launch
                        }
                        if (ble.state.value != DkBleManager.State.SESSION_READY || ble.session.establishedVin != vin) {
                            finishErr("Bluetooth connection lost. Stand near the car and try again.")
                            return@launch
                        }
                    }
                }
                setState {
                    it.copy(
                        preparing = false,
                        measuring = true,
                        secondsLeft = phoneMeasureSeconds.coerceAtLeast(1),
                        message = if (i == 0) "Measuring unlock spot — hold still…" else "Measuring lock spot — hold still…",
                    )
                }
                // Flush any sample captured while tapping Continue before sampling the real carry spot.
                reprimeRssi()
                val samples = mutableListOf<Int>()
                val totalMs = phoneMeasureSeconds.coerceAtLeast(1) * 1_000L
                val intervalMs = phoneSampleIntervalMs.coerceAtLeast(50L)
                var elapsedMs = 0L
                while (elapsedMs < totalMs) {
                    delay(intervalMs)
                    elapsedMs += intervalMs
                    if (!sameSelection()) {
                        finishErr("Selected car or account changed during calibration.")
                        return@launch
                    }
                    if (ble.state.value != DkBleManager.State.SESSION_READY || ble.session.establishedVin != vin) {
                        finishErr("Bluetooth connection lost during measurement. Try again.")
                        return@launch
                    }
                    pollRssi()?.takeIf { it in VALID_RSSI_RANGE }?.let { rssi ->
                        samples += rssi
                        setState { it.copy(liveRssi = rssi) }
                    }
                    val remaining = (((totalMs - elapsedMs) + 999L) / 1_000L).toInt().coerceAtLeast(1)
                    if (_state.value.secondsLeft != remaining) setState { it.copy(secondsLeft = remaining) }
                }
                val med = if (samples.size >= MIN_PHONE_SAMPLES) median(samples) else null
                if (med == null) {
                    finishErr("Not enough valid Bluetooth signal readings received. Stay connected to the car and try again.")
                    return@launch
                }
                captured[i] = med
                setState {
                    it.copy(
                        measuring = false,
                        secondsLeft = 0,
                        measuredUnlockRssi = if (i == 0) med else it.measuredUnlockRssi,
                        measuredLockRssi = if (i == 1) med else it.measuredLockRssi,
                    )
                }
                Logx.d("carprox", "phone-cal step ${i + 1} -> median=$med (${samples.size} samples)")
            }
            val unlock = captured[0] ?: return@launch
            val lock = captured[1] ?: return@launch
            if ((unlock - lock) < com.openzeekr.app.config.SecretsConfig.CALIB_MIN_SPAN_DB) {
                finishErr("Lock spot ($lock dBm) wasn't clearly weaker than unlock spot ($unlock dBm). Step a bit further away for step 2 and try again.")
                return@launch
            }
            if (!store.setPhoneProximityCalibration(
                    unlockRssi = unlock,
                    lockRssi = lock,
                    expectedVin = vin,
                    expectedUserId = startUserId,
                )
            ) {
                finishErr("Selected car or account changed before calibration could be saved.")
                return@launch
            }
            val effectiveLock = store.current().sensitivityLockRssi
            val summary = if (effectiveLock == lock) {
                "Phone calibration saved · Unlock $unlock dBm · Lock $lock dBm"
            } else {
                "Phone calibration saved · Unlock $unlock dBm · Lock $effectiveLock dBm (kept ${com.openzeekr.app.config.SecretsConfig.LOCK_RSSI_GAP_DB} dB gap from unlock)"
            }
            setState {
                it.copy(
                    phase = Phase.DONE,
                    step = 0,
                    preparing = false,
                    measuring = false,
                    secondsLeft = 0,
                    message = summary,
                )
            }
            Logx.d("carprox", "phone calibration SAVED unlock=$unlock lock=$lock effectiveLock=$effectiveLock")
        }
    }

    // ---------------- car-side 4-step table calibration (0x0190-0x0199) ----------------

    /**
     * Drive Zeekr's 4-position car-side calibration and persist the 0x0194 table the car computes.
     * Steps are user-paced: at each position we wait for [advanceStep] (the UI "Continue" button),
     * then send 0x0192 for that position. After the last step we wait for the 0x0194 result.
     * Intentionally does NOT overwrite Phone-control RSSI thresholds.
     */
    fun runCalibration() {
        launchCalibration(Mode.CAR) launch@{
            if (!ensureSession()) return@launch
            val session = realSession() ?: return@launch
            val target = ble.passiveKeyTarget(store.current())
            val vin = session.establishedVin
            if (target == null || vin == null || vin != target.vin) {
                finishErr("Connected key does not match the selected car.")
                return@launch
            }
            session.resetCalibTableLatch()   // drop any stale 0x0194 from a previous run before we start
            val steps = stepCount.coerceIn(1, stepPrompts.size)
            // BOND the link NOW (calibration is the only flow that needs it: the car gates 0x0138
            // PAIRING_RESP + position acceptance on a bonded link). Done here, not in the handshake, so
            // ordinary/proximity connects never trigger a pairing prompt. May pop a one-time system
            // pairing dialog - accept it. Non-fatal: proceed even if it times out (the car may already
            // be bonded from a prior calibration).
            setState { it.copy(phase = Phase.RUNNING, busy = true, message = "Pairing with the car (bond)…", totalSteps = steps) }
            var entered = false
            try {
                catchingFailure { ble.ensureBonded() }
                    .onSuccess { Logx.d("carprox", "calib bond -> $it") }
                    .onFailure { Logx.w("carprox", "calib bond error: ${it.message}") }
                // STOCK BRACKETS THE WALK (IWALL_VS_KOTLIN.md, n0/g.c1): 0x0199 model=1 to ENTER calibration
                // mode BEFORE 0x0190, then 0x0190 type=2 (stop/flush) + 0x0199 model=0 to EXIT after. openzeekr
                // used to send model=1 only at the END and never the stop/exit - so the car never finalised
                // (errCode 8) and never cleared its calibrating state (=> "once tagged, always 8" persistence).
                setState { it.copy(phase = Phase.RUNNING, busy = true, message = "Entering calibration mode (0x0199 model=1)…", totalSteps = steps) }
                if (session.establishedVin != vin || ble.session !== session) return@launch
                entered = true
                catchingFailure { session.calibSendModel(1) }
                    .onSuccess { Logx.d("carprox", "calib ENTER: 0x0199 model=1 -> $it") }
                    .onFailure { Logx.w("carprox", "calib ENTER model=1 failed: ${it.message}") }
                delay(400)

                // 2) 0x0190 START, then the user-paced 0x0192 walk.
                setState { it.copy(message = "Starting calibration (0x0190 type=1)…") }
                val startErr = session.calibStart(startType)
                Logx.d("carprox", "calib 0x0190 start type=0x%02x -> errCode=$startErr".format(startType.toInt() and 0xFF))
                if (startErr < 0) {
                    finishErr("No 0x0191 reply to 0x0190 start. Check BLE log / connection."); return@launch
                }
                setState { it.copy(message = "Started (0x0190 errCode $startErr) - walking positions…") }
                for (i in 0 until steps) {
                    val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
                    stepGate = gate
                    setState { it.copy(step = i + 1, message = stepPrompts[i]) }
                    if (withTimeoutOrNull(180_000) { gate.await() } == null) {
                        finishErr("Timed out waiting for position ${i + 1}."); return@launch
                    }
                    stepGate = null
                    setState { it.copy(measuring = true, secondsLeft = 10,
                        message = "Measuring position ${i + 1}/$steps - hold still…") }
                    val ticker = launch { for (s in 9 downTo 0) { delay(1000); setState { it.copy(secondsLeft = s) } } }
                    // Stock sends 0x0192 ONCE per position and waits ~8-10s for 0x0193 (stock_calib_adv.log:
                    // 0x192 @49.254 -> 0x193 @57.566). The car samples the full window; no retransmit.
                    val locErr = session.calibLoc((i + 1).toByte(), 15_000)
                    ticker.cancel()
                    setState { it.copy(measuring = false, secondsLeft = 0) }
                    Logx.d("carprox", "self-cal position ${i + 1} -> 0x0193 errCode=$locErr")
                    delay(400)
                }
                // 3) The car pushes the finished 200-byte table (0x0194).
                setState { it.copy(step = 0, message = "Waiting for the car to compute the table (0x0194)…") }
                val result = session.calibAwaitTable(30_000)
                if (result == null || result.first.size != CAR_TABLE_BYTES) {
                    finishErr("The car did not return a full calibration table (0x0194) yet - check the BLE log."); return@launch
                }
                if (ble.passiveKeyTarget(store.current()) != target || session.establishedVin != vin) {
                    finishErr("Selected car or key changed during calibration."); return@launch
                }
                val (table, hash) = result
                val keyTag = targetKey(target)
                catchingFailure {
                    // Delete previous ownership metadata first so an interrupted write can never
                    // pair a new vehicle's table with an older vehicle's metadata.
                    if (metaFile.exists()) check(metaFile.delete()) { "Could not remove old calibration metadata" }
                    writeAtomically(tableFile, table)
                    if (hash.isNotEmpty()) writeAtomically(hashFile, hash)
                    writeAtomically(metaFile, keyTag.toByteArray(Charsets.UTF_8))
                }.onFailure {
                    finishErr("Could not save the calibration on this phone.")
                    return@launch
                }
                setState { it.copy(phase = Phase.DONE, hasTable = true, tableTargetKey = keyTag, step = 0,
                    message = "Distance calibration saved.") }
                Logx.d("carprox", "Saved distance calibration (${table.size} bytes)")
            } finally {
                finishCalibration(
                    sameSession = { ble.session === session && session.establishedVin == vin },
                    entered = entered,
                    stop = { session.calibStart(2, 2500L) },
                    exit = { session.calibSendModel(0) },
                    clearBond = { ble.removeBond() },
                )
            }
        }
    }

    // ---------------- replay a captured table (no walking) ----------------

    /** Upload only the saved table when it matches the currently authenticated key target. */
    fun replayCalibration() {
        launchCalibration(Mode.CAR) launch@{
            val target = ble.passiveKeyTarget(store.current())
            if (target == null) { finishErr("No matching digital key for the selected car."); return@launch }
            val expectedKey = targetKey(target)
            if (!_state.value.hasTableFor(target) || !tableFile.exists()) {
                finishErr("No saved car calibration for this vehicle and key — run Car calibration first.")
                return@launch
            }
            if (!ensureSession()) return@launch
            val session = realSession() ?: return@launch
            if (session.establishedVin != target.vin || ble.passiveKeyTarget(store.current()) != target) {
                finishErr("Connected key does not match the selected car.")
                return@launch
            }
            val meta = runCatching { metaFile.readText().trim() }.getOrNull()
            val table = runCatching { tableFile.readBytes() }.getOrNull()
            if (meta != expectedKey || table == null || table.size != CAR_TABLE_BYTES) {
                finishErr("Stored car calibration is missing or belongs to another key — run Car calibration again.")
                return@launch
            }
            setState { it.copy(phase = Phase.RUNNING, busy = true, message = "Sending distance calibration…") }
            if (!catchingFailure { session.calibSendSelfData(table) }.getOrDefault(false)) {
                finishErr("Could not send the saved calibration.")
                return@launch
            }
            setState { it.copy(phase = Phase.DONE, message = "Distance calibration sent.") }
        }
    }

    /** Called only for an explicit change in the car-side settings. A write is not confirmation. */
    suspend fun sendPassiveSetting(target: PassiveKeyTarget, setting: PassiveSetting, enabled: Boolean): Boolean {
        if (ble.passiveKeyTarget(store.current()) != target || !operation.tryLock()) return false
        val previous = _state.value
        setState { it.copy(busy = true, changingPassiveSetting = true) }
        return try {
            // Never queue a preference change to run after a later reconnect.
            if (ble.state.value != DkBleManager.State.SESSION_READY || ble.passiveKeyTarget(store.current()) != target) false
            else catchingFailure {
                realSession()?.sendCustomCommand(target, setting, enabled) == true
            }.getOrDefault(false)
        } finally {
            _state.value = previous
            operation.unlock()
        }
    }

    fun cancel() {
        job?.cancel() // Keep ownership until both cleanup commands have finished.
    }

    // ---------------- helpers ----------------

    /** Median of a small RSSI sample list, or null if empty. */
    private fun median(xs: List<Int>): Int? =
        if (xs.isEmpty()) null else xs.sorted()[xs.size / 2]

    private fun writeAtomically(target: File, bytes: ByteArray) {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        try {
            tmp.writeBytes(bytes)
            check(tmp.renameTo(target)) { "Atomic replace failed for ${target.name}" }
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    private fun realSession(): RealDkSession? =
        (ble.session as? RealDkSession) ?: run { finishErr("No DK session type."); null }

    /** Ensure we have a live, established DK session; kick a connect + wait up to ~25 s if needed. */
    private suspend fun ensureSession(): Boolean {
        if (ble.state.value == DkBleManager.State.SESSION_READY) return true
        if (!ble.hasCredential) { finishErr("No DK key provisioned - provision the key first (Setup)."); return false }
        setState { it.copy(phase = Phase.CONNECTING, busy = true, message = "Connecting to the car over BLE…") }
        if (ble.state.value == DkBleManager.State.IDLE || ble.state.value == DkBleManager.State.ERROR) {
            runCatching { if (!ble.reconnectLast()) ble.connect(null) }
        }
        val ready = withTimeoutOrNull(25_000) {
            ble.state.first { it == DkBleManager.State.SESSION_READY }
            true
        } ?: false
        if (!ready) finishErr("Could not establish a DK session (state=${ble.state.value}, ${ble.lastError ?: "no error"}). " +
            "Stand next to the car and make sure Bluetooth is on.")
        return ready
    }

    private fun finishErr(msg: String) {
        setState { it.copy(phase = Phase.ERROR, step = 0, preparing = false, measuring = false, secondsLeft = 0, message = msg) }
        Logx.w("carprox", "calib test: $msg")
    }

    private inline fun setState(transform: (State) -> State) { _state.value = transform(_state.value) }

    companion object {
        const val DEFAULT_PHONE_PREP_SECONDS = 3
        const val DEFAULT_PHONE_MEASURE_SECONDS = 4
        const val DEFAULT_PHONE_SAMPLE_INTERVAL_MS = 250L
        const val MIN_PHONE_SAMPLES = 2
        const val CAR_TABLE_BYTES = 200
        val VALID_RSSI_RANGE = -127..-1

        internal fun targetKey(t: PassiveKeyTarget): String =
            "${t.userId}|${t.accountUuid}|${t.vin}|${t.deviceId}|${t.cloudKeyId}"
    }
}

/** Give each cleanup step its own budget. Even a failed STOP must not prevent EXIT. */
internal suspend fun finishCalibration(
    sameSession: () -> Boolean,
    entered: Boolean,
    stop: suspend () -> Unit,
    exit: suspend () -> Unit,
    clearBond: suspend () -> Unit,
) = withContext(NonCancellable) {
    val steps = if (entered) listOf(stop, exit, clearBond) else listOf(clearBond)
    for (step in steps) {
        if (!sameSession()) break
        try {
            withTimeoutOrNull(3_000L) { step() }
        } catch (_: Exception) {
            // A disconnected transport may also cancel its own pending response.
        }
    }
}
