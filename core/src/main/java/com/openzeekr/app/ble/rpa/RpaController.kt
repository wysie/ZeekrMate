package com.openzeekr.app.ble.rpa

import com.openzeekr.app.ble.DkOpcodes
import com.openzeekr.app.ble.DkProtocol
import com.openzeekr.app.ble.DkSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Drives a remote-parking maneuver over the BLE DK session.
 *
 * Every phone→car frame is the single opcode CMD_A2V_RPA_REQ (0x0113) carrying a
 * 4-byte control block — `[rpaControl, rspaControl, outMode, phoneStatus]` — which
 * [DkSession.sendFrame] prepends nSeq/ts to and GCM-encrypts (same session crypto
 * as lock/unlock). Direction lives in **rspaControl**: FORWARD=0x03 / BACKWARD=0x02,
 * finger-up=BOTTOM_RELEASE(0x04). The move is a dead-man's switch: the control frame
 * is resent every 500 ms while held and the car halts the moment one is missed.
 *
 * The car issues CMD_V2A_RPA_CHALLENGE (0x0115) each round; we auto-answer with
 * CMD_A2V_RPA_ANSWER (0x0116) using the recovered getAnswer grid. RSSI is streamed
 * via CMD_A2V_RSSI_SYNC (0x0158) so the car's proximity gate keeps the maneuver live.
 */
class RpaController(
    private val session: DkSession,
    private val scope: CoroutineScope,
    /** Live phone-status byte packed into each frame (in-call / background gate). */
    private val phoneStatus: () -> Byte = { PhoneStatus.NORMAL.code.toByte() },
    /** Latest measured BLE RSSI of the car (dBm), streamed to its proximity gate. */
    private val rssi: (() -> Int?)? = null,
) {
    enum class Phase { IDLE, CONNECTING, READY, PARKING_IN, PARKING_OUT, MOVING, PAUSED, UNCONFIRMED, STOPPING, DONE, ERROR }

    data class UiState(
        val phase: Phase = Phase.IDLE,
        val mode: Int? = null,
        val lastStatus: Byte? = null,
        val message: String? = null,
    ) {
        val offersParkIn get() = mode == RpaConst.MODE_RPA || mode == RpaConst.MODE_RPA_PLUS
        val offersParkOut get() = mode == RpaConst.MODE_RPA_OUT
        val offersMove get() = mode == RpaConst.MODE_RSPA
    }

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state

    @Volatile private var sessionEpoch: Long? = null
    private var connectTimeout: Job? = null
    private class PendingCommand(val control: Byte, val expected: Phase) {
        var timedOut = false
    }
    private var feedbackTimeout: Job? = null
    private var pending: PendingCommand? = null
    private var offerWatchdog: Job? = null
    private var wasIdleWhenOfferExpired = false
    @Volatile private var lastOfferMs: Long? = null
    private fun elapsedMs() = android.os.SystemClock.elapsedRealtime()
    private fun clearPending() {
        pending = null
        feedbackTimeout?.cancel()
    }

    private fun forgetOffer() {
        wasIdleWhenOfferExpired = false
        lastOfferMs = null
        offerWatchdog?.cancel()
        offerWatchdog = null
    }

    private fun renewOffer() {
        lastOfferMs = elapsedMs()
        if (offerWatchdog?.isActive == true) return
        offerWatchdog = scope.launch {
            while (isActive) {
                val remaining = RPA_IDLE_MS - (elapsedMs() - (lastOfferMs ?: return@launch))
                if (remaining <= 0 || !currentSession()) break
                delay(remaining)
            }
            wasIdleWhenOfferExpired = _state.value.phase == Phase.READY && pending == null && gesture == 0.toByte()
            val missingPause = pending?.expected == Phase.PAUSED
            stopHeartbeat()
            stopRssiStream()
            gesture = 0
            clearPending()
            lastOfferMs = null
            _state.update { it.copy(phase = Phase.UNCONFIRMED, mode = null,
                message = if (missingPause) "The car hasn’t confirmed the pause. Check the car."
                    else "Parking status is unavailable. Check the car.") }
        }
    }
    private var heartbeat: Job? = null
    private fun currentSession() = session.isEstablished && sessionEpoch == session.establishedAtMs
    private fun canAct() = currentSession() && _state.value.phase != Phase.UNCONFIRMED && _state.value.mode != null &&
        lastOfferMs?.let { elapsedMs() - it < RPA_IDLE_MS } == true
    private var rssiJob: Job? = null
    private var reqModeJob: Job? = null
    /** Current move direction (rspaControl), echoed as the challenge-answer gesture. */
    @Volatile private var gesture: Byte = 0
    /** Last RPA frame either way (our 0x0113/0x0116, the car's 0x0114/0x0115/0x0117/0x0118). */
    @Volatile private var lastRpaTrafficMs = 0L

    /**
     * True while a remote-parking session is genuinely live: an active phase AND RPA frames flowing in
     * the last [RPA_IDLE_MS] (the car streams 0x0117 SYNC every 500 ms during a session). Proximity uses
     * this to stand down - a liveness reconnect, a link reset or an auto lock/unlock mid-maneuver would
     * drop or contend the link the maneuver depends on. The traffic bound means a phase left stale in the
     * UI (screen closed mid-session) can't disable proximity forever.
     */
    val isBusy: Boolean get() =
        _state.value.phase in BUSY_PHASES && System.currentTimeMillis() - lastRpaTrafficMs < RPA_IDLE_MS

    private fun markTraffic() { lastRpaTrafficMs = System.currentTimeMillis() }

    init {
        session.onInbound { cmd, payload ->
            val epoch = session.establishedAtMs
            scope.launch {
                if (session.establishedAtMs == epoch) handleInbound(cmd, payload)
            }
        }
    }

    /** The 4-byte RPA control block: rpaControl | rspaControl | outMode | phoneStatus. */
    private fun block(rpaCtrl: Byte, rspaCtrl: Byte = 0, outMode: Byte = 0): ByteArray =
        byteArrayOf(rpaCtrl, rspaCtrl, outMode, phoneStatus())

    /**
     * Establish the DK session and open an RPA session the way the stock app does:
     * send **REQ_MODE alone** (`rpaControl=REQ_MODE, rspaControl=0, outMode=0`) on a
     * 1 Hz repeating poll, and do nothing else until the car answers with a 0x0117
     * RPA_SYNC. The stock `BleConnectDialog` polls REQ_MODE every 1000 ms and ignores
     * NAKs (0x100a) until that SYNC arrives — it never sets both control lanes.
     *
     * (Our previous opener set rpaControl=REQ_MODE **and** rspaControl=RSPA_REQUEST in
     * one frame, an illegal both-lanes combo that matches no car command → 0x100a
     * EEC_cmdMatchErr, exactly what we saw at the car. See RPA_SEQUENCE_FINDINGS.md.)
     */
    fun begin() {
        scope.launch {
            if (_state.value.phase in BUSY_PHASES) return@launch
            sessionEpoch = null
            connectTimeout?.cancel()
            _state.value = UiState(phase = Phase.CONNECTING, message = "Waiting for an available parking maneuver…")
            runCatching { if (!session.isEstablished) session.establish() }
                .onFailure { fail(it); return@launch }
            if (_state.value.phase != Phase.CONNECTING) return@launch
            sessionEpoch = session.establishedAtMs
            startRssiStream()
            startReqModePoll()
            // Watchdog: don't spin on "connecting" forever. If the car never opens the
            // session (no 0x0117 SYNC), stop and surface the real reason. On this platform
            // the car NAKs REQ_MODE (0x100a) until remote parking is ARMED on the head unit
            // — see RPA_SEQUENCE_FINDINGS.md. Cancelled implicitly once phase leaves CONNECTING.
            connectTimeout = launch {
                delay(CONNECT_TIMEOUT_MS)
                if (_state.value.phase == Phase.CONNECTING) {
                    stopReqModePoll(); stopRssiStream()
                    _state.value = _state.value.copy(
                        phase = Phase.ERROR,
                        message = "The car didn't open a remote-parking session. Enable Remote Parking on " +
                            "the car's centre screen first, then retry — the car ignores the request until " +
                            "RPA is armed in-car.")
                }
            }
        }
    }

    /**
     * Spam REQ_MODE(1,0,0) at 1 Hz until the car opens the session with a 0x0117
     * SYNC (handled in [handleInbound]). NAKs are expected and non-fatal while the
     * car's RPA function is not yet armed on the head unit.
     */
    private fun startReqModePoll() {
        if (reqModeJob?.isActive == true) return
        reqModeJob = scope.launch {
            while (isActive && _state.value.phase == Phase.CONNECTING) {
                // Stop the moment the session is gone (e.g. the user turned Bluetooth off mid-session):
                // don't keep polling a dead link forever.
                if (!session.isEstablished) {
                    fail(IllegalStateException("Bluetooth/link lost - remote parking stopped"))
                    return@launch
                }
                runCatching {
                    val blk = block(RpaReq.CMD_RPA_REQ_MODE, RpaReq.CMD_NONE)
                    com.openzeekr.app.util.Logx.d("dk", "RPA REQ_MODE block=" +
                        blk.joinToString("") { "%02x".format(it) } +
                        " (phoneStatus=%02x)".format(blk[3]))
                    session.sendFrame(DkOpcodes.CMD_A2V_RPA_REQ, blk)
                    markTraffic()
                } // ignore NAK/0x100a — keep polling until the car sends 0x0117 SYNC
                delay(REQ_MODE_POLL_MS)
            }
        }
    }

    private fun stopReqModePoll() { reqModeJob?.cancel(); reqModeJob = null }

    fun startParkIn() = oneShot(RpaReq.CMD_RPA_START_PARKING_IN)
    fun searchSlot() = oneShot(RpaReq.CMD_RPA_START_SEARCHING_SLOT)
    fun continueParking() = oneShot(RpaReq.CMD_RPA_CONTINUE)
    fun pause() {
        stopHeartbeat()
        gesture = 0
        oneShot(RpaReq.CMD_RPA_PAUSE)
    }
    fun undo() = oneShot(RpaReq.CMD_RPA_UNDO)

    fun stop() {
        stopHeartbeat(); stopRssiStream(); stopReqModePoll(); gesture = 0
        connectTimeout?.cancel()
        clearPending()
        forgetOffer()
        if (!currentSession()) {
            sessionEpoch = null
            _state.value = UiState(message = "Parking connection ended. Check the car.")
            return
        }
        val waiting = _state.value.copy(phase = Phase.STOPPING, mode = null, message = "Waiting for the car to confirm stop.")
        _state.value = waiting
        scope.launch {
            val accepted = runCatching { session.sendFrame(DkOpcodes.CMD_A2V_RPA_REQ, block(RpaReq.CMD_RPA_STOP)) }
                .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }.getOrDefault(false)
            if (!accepted) {
                _state.compareAndSet(waiting, waiting.copy(message = "Couldn’t send Stop. Check the car and retry."))
            } else {
                markTraffic()
                delay(5_000)
                _state.compareAndSet(waiting, waiting.copy(message = "Stop is unconfirmed. Check the car and retry."))
            }
        }
    }

    /** Set park-out direction then start the park-out maneuver. */
    fun startParkOut(direction: Byte) = oneShot(RpaReq.CMD_RPA_START_PARKING_OUT, direction)

    // ---- RSPA hold-to-move (dead-man's switch) ----

    /** Press-and-hold: begins the 500 ms heartbeat with rspaControl = FORWARD/BACKWARD. */
    fun holdMove(forward: Boolean) {
        if (!canAct() || !_state.value.offersMove || heartbeat?.isActive == true) return
        val rspa = if (forward) RpaReq.CMD_RSPA_FORWARD else RpaReq.CMD_RSPA_BACKWARD
        gesture = rspa
        startRssiStream()
        heartbeat = scope.launch {
            while (isActive && canAct() && _state.value.offersMove) {
                runCatching {
                    check(session.sendFrame(DkOpcodes.CMD_A2V_RPA_REQ,
                        block(rpaCtrl = RpaReq.CMD_NONE, rspaCtrl = rspa))) { "Couldn’t send the parking command." }
                    markTraffic()
                }.onFailure { fail(it); return@launch }
                delay(RpaConst.HEARTBEAT_MS)
            }
        }
    }

    /** Finger-up: send BOTTOM_RELEASE and cancel the heartbeat (car halts). */
    fun releaseMove() {
        stopHeartbeat()
        gesture = 0
        scope.launch {
            val epoch = sessionEpoch
            val sent = runCatching {
                session.sendFrame(DkOpcodes.CMD_A2V_RPA_REQ,
                    block(RpaReq.CMD_NONE, RpaReq.CMD_RSPA_BOTTOM_RELEASE))
            }.onFailure { fail(it) }.getOrNull() ?: return@launch
            if (!sent && currentSession() && sessionEpoch == epoch) {
                _state.update { it.copy(message = "Bluetooth couldn’t send the release. Check the car.") }
            }
        }
    }

    /** Send one RSSI-sync frame (header + int32 BE, GCM). */
    fun reportRssi(rssiDbm: Int) {
        scope.launch {
            runCatching { session.sendFrame(DkOpcodes.CMD_A2V_RSSI_SYNC, intToBytes(rssiDbm)) }
        }
    }

    // ---- internals ----

    private fun startRssiStream() {
        val provider = rssi ?: return
        if (rssiJob?.isActive == true) return
        rssiJob = scope.launch {
            // Stop when the session drops (Bluetooth off / link lost) instead of spinning a dead poll.
            while (isActive && session.isEstablished) {
                provider()?.let { reportRssi(it) }
                delay(RpaConst.HEARTBEAT_MS)
            }
        }
    }

    private fun stopRssiStream() { rssiJob?.cancel(); rssiJob = null }

    private fun oneShot(ctrl: Byte, direction: Byte? = null) {
        scope.launch {
            val before = _state.value
            if (!canAct()) return@launch
            val expected = when (ctrl) {
                RpaReq.CMD_RPA_START_PARKING_IN, RpaReq.CMD_RPA_START_SEARCHING_SLOT ->
                    if (before.offersParkIn) Phase.PARKING_IN else return@launch
                RpaReq.CMD_RPA_START_PARKING_OUT -> if (before.offersParkOut && direction != null) Phase.PARKING_OUT else return@launch
                RpaReq.CMD_RPA_CONTINUE -> if (before.offersParkOut) Phase.PARKING_OUT else Phase.PARKING_IN
                RpaReq.CMD_RPA_PAUSE -> Phase.PAUSED
                RpaReq.CMD_RPA_UNDO -> Phase.READY
                else -> return@launch
            }
            val previous = pending
            if (previous != null && !previous.timedOut &&
                (previous.control == ctrl || (ctrl != RpaReq.CMD_RPA_PAUSE && ctrl != RpaReq.CMD_RPA_UNDO))) return@launch
            clearPending()
            val request = PendingCommand(ctrl, expected)
            pending = request
            val pausing = ctrl == RpaReq.CMD_RPA_PAUSE
            _state.update { it.copy(message = if (pausing) "Waiting for the car to confirm pause."
                else "Waiting for the car to confirm the maneuver.") }
            feedbackTimeout = scope.launch {
                delay(5_000)
                if (pending === request) {
                    request.timedOut = true
                    _state.update { it.copy(message = if (pausing) "The car hasn’t confirmed the pause. Check the car."
                        else "The car hasn’t confirmed the maneuver. Check the car.") }
                }
            }
            val epoch = sessionEpoch
            val accepted = try {
                if (direction == null) {
                    session.sendFrame(DkOpcodes.CMD_A2V_RPA_REQ, block(ctrl))
                } else {
                    val directionSent = session.sendFrame(DkOpcodes.CMD_A2V_RPA_REQ,
                        block(RpaReq.CMD_RPA_OUT_MODE_SET, outMode = direction))
                    directionSent && pending === request && !request.timedOut && sessionEpoch == epoch &&
                        canAct() && _state.value.offersParkOut && session.sendFrame(DkOpcodes.CMD_A2V_RPA_REQ, block(ctrl))
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                false
            }
            if (pending !== request || !currentSession() || sessionEpoch != epoch) return@launch
            if (accepted) markTraffic() else {
                clearPending()
                _state.update { it.copy(message = "Bluetooth couldn’t send the command. Check the car and try again.") }
            }
        }
    }

    private fun handleInbound(cmd: Int, payload: ByteArray) {
        when (cmd) {
            DkOpcodes.CMD_V2A_RPA_STATUS, DkOpcodes.CMD_V2A_RPA_CHALLENGE,
            DkOpcodes.CMD_V2A_RPA_SYNC, DkProtocol.CMD_V2A_RPA_SYNC2 -> markTraffic()
        }
        when (cmd) {
            DkOpcodes.CMD_V2A_RPA_SYNC -> {
                if (!currentSession() || _state.value.phase !in BUSY_PHASES || _state.value.phase == Phase.STOPPING) return
                val offered = offeredMode(payload)
                if (offered == null) {
                    forgetOffer()
                    clearPending()
                    if (_state.value.mode != null) {
                        stopHeartbeat(); stopRssiStream(); gesture = 0
                        if (_state.value.phase == Phase.READY) {
                            sessionEpoch = null
                            _state.value = UiState(message = "The car withdrew the parking maneuver.")
                        } else {
                            _state.update { it.copy(phase = Phase.UNCONFIRMED, mode = null, message = "The car withdrew the parking maneuver. Check the car.") }
                        }
                    }
                    return
                }
                if (_state.value.mode != null && _state.value.mode != offered) {
                    stopHeartbeat()
                    clearPending()
                    gesture = 0
                }
                renewOffer()
                stopReqModePoll()
                connectTimeout?.cancel()
                _state.update {
                    if (it.phase == Phase.CONNECTING || (it.phase == Phase.UNCONFIRMED && wasIdleWhenOfferExpired))
                        it.copy(phase = Phase.READY, mode = offered, message = null)
                    else if (it.mode != null || it.phase == Phase.UNCONFIRMED) it.copy(mode = offered) else it
                }
                wasIdleWhenOfferExpired = false
            }
            DkOpcodes.CMD_V2A_RPA_CHALLENGE -> {
                // Auto-answer the per-round anti-relay challenge. The session strips the
                // nSeq/ts header, so payload = randX | randY | authStatus | …
                //
                // Only answer a REAL (non-zero) challenge. While no maneuver is armed on
                // the head unit the car streams a dummy challenge randX=randY=0x00 (verified
                // in a stock :dkservice capture: every 0x0115 is "…6aaf771a 00 00 00"). The
                // STOCK app does NOT answer these — across the whole idle capture it sends
                // 0x0113 REQ_MODE and never a single 0x0116. We used to answer the dummy and
                // the car NAK'd it 0x0116 100a. Match stock: ignore the dummy, answer only a
                // live challenge. See dk-rpa-remote-parking.md.
                if (payload.size >= 2 && (payload[0].toInt() != 0 || payload[1].toInt() != 0)) {
                    val x = payload[0].toInt() and 0xff
                    val y = payload[1].toInt() and 0xff
                    scope.launch {
                        runCatching {
                            val ans = session.answerChallenge(x, y) // answer, 2 bytes BE
                            // 0x0116: phoneStatus | randX | randY | answer(2 BE) | gesture
                            val tail = byteArrayOf(
                                phoneStatus(), x.toByte(), y.toByte(),
                                ans.getOrElse(0) { 0 }, ans.getOrElse(1) { 0 }, gesture,
                            )
                            session.sendFrame(DkOpcodes.CMD_A2V_RPA_ANSWER, tail)
                        }.onFailure { fail(it) }
                    }
                }
            }
            // ONLY the car's RPA telemetry carries an RPA status byte. This handler is the session's sole
            // inbound sink, so it also sees 0x0121 status, 0x0152, 0x0159 and the ~2-5 s 0x0182 keepalive
            // (passed through as raw ciphertext). A bare `else` read their first byte as a status: about
            // 3/256 per 0x0182 matched COMPLETED/OUT_OF_DISTANCE/SUSPEND and stopped the hold-to-move
            // heartbeat or flipped the UI to DONE mid-maneuver.
            DkOpcodes.CMD_V2A_RPA_STATUS -> {
                if (!currentSession() || payload.size != 2 || _state.value.phase !in BUSY_PHASES) return
                val status = payload[0]
                val next = when (status) {
                    RpaConst.RPA_PREPARED -> Phase.READY
                    RpaConst.RPA_SUSPEND -> Phase.PAUSED
                    RpaConst.RPA_PARKING_IN -> Phase.PARKING_IN
                    RpaConst.RPA_PARKING_OUT -> Phase.PARKING_OUT
                    RpaConst.RPA_COMPLETED -> Phase.DONE
                    RpaConst.RPA_OFF, RpaConst.RPA_QUIT, RpaConst.RPA_CANCEL -> Phase.IDLE
                    RpaConst.RPA_OUT_OF_DISTANCE -> Phase.ERROR
                    else -> null
                }
                if (next in setOf(Phase.ERROR, Phase.IDLE, Phase.DONE)) {
                    stopHeartbeat(); stopRssiStream(); stopReqModePoll(); connectTimeout?.cancel()
                    forgetOffer(); clearPending()
                    sessionEpoch = null
                    gesture = 0
                    _state.value = UiState(phase = requireNotNull(next), lastStatus = status,
                        message = if (next == Phase.ERROR) "Move closer to the car and reconnect." else null)
                } else if (_state.value.mode != null && next != null) {
                    if (next == Phase.PAUSED) { stopHeartbeat(); gesture = 0 }
                    if (next == pending?.expected) clearPending()
                    _state.update { if (it.mode != null) it.copy(phase = next, lastStatus = status, message = it.message.takeIf { pending != null }) else it }
                }
            }
        }
    }

    // The session removes the six-byte header from both stock RpaSyncParkPayload layouts.
    private fun offeredMode(payload: ByteArray): Int? {
        val validIndex = when (payload.size) {
            61 -> 57
            63 -> 59
            else -> return null
        }
        if (payload[validIndex].toInt() != 1) return null
        return payload[validIndex + 1].toInt().takeIf {
            it in setOf(RpaConst.MODE_RPA, RpaConst.MODE_RSPA, RpaConst.MODE_RPA_PLUS, RpaConst.MODE_RPA_OUT)
        }
    }

    private fun stopHeartbeat() { heartbeat?.cancel(); heartbeat = null }

    private fun fail(t: Throwable) {
        // Never surface structured cancellation as an error. runCatching {} catches EVERYTHING,
        // including the CancellationException/JobCancellationException thrown when a job or the
        // scope is cancelled (screen left, session torn down) - which otherwise renders as the
        // useless "StandaloneCoroutine was cancelled" in the RPA card. Rethrow it so the coroutine
        // machinery handles it and the UI stays clean.
        if (t is kotlinx.coroutines.CancellationException) throw t
        stopHeartbeat(); stopRssiStream(); stopReqModePoll()
        connectTimeout?.cancel()
        forgetOffer(); clearPending()
        sessionEpoch = null
        _state.value = UiState(phase = Phase.ERROR, message = t.message ?: t.javaClass.simpleName)
    }

    private fun intToBytes(v: Int): ByteArray =
        byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())

    private companion object {
        /** REQ_MODE poll cadence while opening (matches stock BleConnectDialog 1 Hz). */
        const val REQ_MODE_POLL_MS = 1000L
        /** Give up "connecting" after this long with no 0x0117 SYNC from the car. */
        const val CONNECT_TIMEOUT_MS = 20_000L
        /** [isBusy] lapses after this long without RPA traffic (the car's SYNC stream is 500 ms). */
        const val RPA_IDLE_MS = 5_000L
        val BUSY_PHASES = setOf(Phase.CONNECTING, Phase.READY, Phase.PARKING_IN, Phase.PARKING_OUT,
            Phase.MOVING, Phase.PAUSED, Phase.UNCONFIRMED, Phase.STOPPING)
    }
}
