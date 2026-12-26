package com.openzeekr.app.ble

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.TriggerEvent
import android.hardware.TriggerEventListener
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.location.ActivityRecognition
import com.google.android.gms.location.ActivityTransition
import com.google.android.gms.location.ActivityTransitionRequest
import com.google.android.gms.location.DetectedActivity
import com.openzeekr.app.ble.MotionMonitor.Source
import com.openzeekr.app.util.Logx
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Wakelock-free motion state, used to gate how aggressively proximity polls the BLE link, and to WAKE
 * the CPU (via [onMovingEdge]) when the phone starts moving while the proximity loop sleeps. Layered by
 * preference (first available wins):
 *  1. Hardware one-shot trigger sensors [Sensor.TYPE_MOTION_DETECT]/[Sensor.TYPE_STATIONARY_DETECT]:
 *     both must support wake-up and register successfully to gate the scan.
 *  2. WAKE-UP [Sensor.TYPE_STEP_DETECTOR]: sensor-hub backed, fires per step (< 2 s latency) and wakes
 *     the AP without us holding a wakelock. Only fires on real gait. STILL inferred from a no-step timeout.
 *  3. [Sensor.TYPE_SIGNIFICANT_MOTION] (one-shot, so always wake-up) + any step detector: the #21 path
 *     for phones whose step detector is NON-wake-up. Sig-motion wakes the AP on start-of-motion screen-off
 *     (and emits [significantMotion] so the presence scan can escalate); the step detector then tracks the
 *     walk/still once the CPU is up.
 *  4. Non-wake-up [Sensor.TYPE_STEP_DETECTOR] alone: tracks only while the CPU is up (screen on).
 *  5. Play Services **Activity Recognition** transitions (STILL / WALKING / IN_VEHICLE ...): coarse,
 *     confidence-gated, last resort. Needs ACTIVITY_RECOGNITION + Google Play Services.
 *  6. Nothing -> [Motion.UNKNOWN]; callers fall back to RSSI steadiness.
 *
 * [source]/[hasSource] tell the caller which (if any) is active; [Source.wakesPhone] whether it fires
 * screen-off. [onMovingEdge] fires on a STILL->MOVING transition so the caller can break a long idle
 * sleep / re-acquire its wakelock the instant you move.
 */
class MotionMonitor(context: Context) {
    enum class Motion { UNKNOWN, STILL, MOVING }
    enum class Source(val wakesPhone: Boolean = false) {
        NONE, SENSORS(true), STEP(true), SIGMOTION(true), PASSIVE_STEP, PASSIVE_SENSORS, ACTIVITY;

        val paired get() = this == SENSORS || this == PASSIVE_SENSORS
        val usesTimeout get() = this == STEP || this == PASSIVE_STEP || this == SIGMOTION
    }

    // Attributed context (API 30+) so the step-detector / sensor ops carry the manifest-declared
    // "proximity" tag — otherwise the continuously-registered wake-up sensor floods AppOps with
    // "attributionTag not declared". Below R it's the plain application context.
    private val appCtx: Context = context.applicationContext.let {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) it.createAttributionContext(ATTRIBUTION_TAG) else it
    }
    private val sensors = appCtx.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private fun preferredTrigger(type: Int) = sensors?.getDefaultSensor(type, true) ?: sensors?.getDefaultSensor(type)
    private val motionDetect = preferredTrigger(Sensor.TYPE_MOTION_DETECT)
    private val stationaryDetect = preferredTrigger(Sensor.TYPE_STATIONARY_DETECT)
    private val stepDetectorWake = sensors?.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR, true)
    private val plainStep = sensors?.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR, false)
    private val sigMotionSensor = sensors?.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION)

    private val _state = MutableStateFlow(Motion.UNKNOWN)
    val state: StateFlow<Motion> = _state.asStateFlow()

    /** True while a moving-vehicle activity is detected (IN_VEHICLE), from Activity Recognition. */
    private val _inVehicle = MutableStateFlow(false)
    val inVehicle: StateFlow<Boolean> = _inVehicle.asStateFlow()

    /**
     * Emits once on each significant-motion wake (tier [Source.SIGMOTION] only). ProximityService
     * collects this to ESCALATE the offloaded presence scan to LOW_LATENCY on start-of-movement, so a
     * car already in range re-fires FIRST_MATCH the instant the scan restarts. Buffered (capacity 1) so a
     * wake is never dropped if the collector is momentarily busy.
     */
    private val _significantMotion = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val significantMotion: SharedFlow<Unit> = _significantMotion.asSharedFlow()

    // Gate screen-off scanning on the registered source, never on unused sensor hardware.
    private val _source = MutableStateFlow(Source.NONE)
    internal val sources = _source.asStateFlow()
    val source get() = sources.value
    internal val requiresMotionFallback get() = hasSource && !source.wakesPhone

    /**
     * True when screen-off movement can go unreported: passive-only sensors (no wake-up trigger at all)
     * OR [Source.SIGMOTION] (whose one-shot hardware trigger can remain silent on Samsung devices while
     * [plainStep] is non-wake-up). Callers use this for zero-wakelock idle re-checks while a BLE link is
     * already up, without holding a perpetual wakelock while parked.
     */
    internal val requiresIdleRecheck get() = requiresMotionFallback || source == Source.SIGMOTION
    val hasSource: Boolean get() = source != Source.NONE

    /** Invoked once on each STILL→MOVING edge (any source). Lets the caller cancel a long idle sleep. */
    @Volatile var onMovingEdge: (() -> Unit)? = null

    @Volatile private var running = false
    private var arPendingIntent: PendingIntent? = null
    private val failedSources = mutableSetOf<Source>()

    // Both edges start armed. A one-shot listener only needs rearming after it has fired.
    private var motionArmed = false
    private var stationaryArmed = false
    private val onMotion: TriggerEventListener = object : TriggerEventListener() {
        override fun onTrigger(event: TriggerEvent?) {
            if (!running || !source.paired) return
            motionArmed = false
            setMoving()
            if (!armStationary()) fallBack()
        }
    }
    private val onStationary: TriggerEventListener = object : TriggerEventListener() {
        override fun onTrigger(event: TriggerEvent?) {
            if (!running || !source.paired) return
            stationaryArmed = false
            setStill()
            if (!armMotion()) fallBack()
        }
    }

    // Significant motion (one-shot wake-up): fires on start-of-sustained-motion, screen-off, no wakelock.
    // Treated as a MOVING edge (wakes the controller's far-still sleep via [onMovingEdge]) AND signals
    // ProximityService to escalate the presence scan. One-shot, so we re-arm immediately for next time.
    private val onSigMotion: TriggerEventListener = object : TriggerEventListener() {
        override fun onTrigger(event: TriggerEvent?) {
            if (!running || source != Source.SIGMOTION) return
            Logx.d("motion", "significant-motion trigger -> MOVING + escalate")
            setMoving()
            _significantMotion.tryEmit(Unit)
            // With no step detector, nothing would ever re-arm STILL, so fall back to the no-step timeout;
            // with one, onStep keeps re-posting it while you walk.
            scheduleStillness()
            if (!armSignificantMotion()) fallBack()
        }
    }

    // Step detector: each step = MOVING and re-arms a no-step timeout; the timeout firing = STILL. The
    // timeout runs on the main looper — while moving the caller holds a wakelock so it fires on time; a
    // stop lets the CPU sleep and it fires on the next wake, which is fine (we just linger MOVING a bit).
    private val stillHandler = Handler(Looper.getMainLooper())
    private val stepStillRunnable = Runnable {
        if (running && source.usesTimeout) setStill()
    }
    private val onStep: SensorEventListener = object : SensorEventListener {
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        override fun onSensorChanged(event: SensorEvent) {
            if (!running || !source.usesTimeout) return
            setMoving()
            scheduleStillness()
        }
    }

    fun start() {
        if (running) return
        running = true
        failedSources.clear()
        // A process kill can leave a Play Services registration from the previous run.
        arPendingIntent = existingActivityPendingIntent()
        stopActivityRecognition()
        logSensorInventory()   // one-time, so a tester's log shows exactly which tier this phone lands on
        startSource()
    }

    private fun scheduleStillness() {
        stillHandler.removeCallbacks(stepStillRunnable)
        stillHandler.postDelayed(stepStillRunnable, STEP_STILL_TIMEOUT_MS)
    }

    private fun fallBack() {
        Logx.w("motion", "Could not re-arm $source, switching motion source")
        failedSources.add(source)
        stopSensors()
        stopActivityRecognition()
        _state.value = Motion.UNKNOWN
        startSource()
    }

    private fun startSource() {
        var arBackup = false
        val selected = selectMotionSource(
            motionDetect?.isWakeUpSensor, stationaryDetect?.isWakeUpSensor,
            stepDetectorWake != null, sigMotionSensor?.isWakeUpSensor == true, plainStep != null,
        ) { candidate ->
            if (candidate in failedSources) return@selectMotionSource false
            when (candidate) {
                Source.SENSORS, Source.PASSIVE_SENSORS -> {
                    val armed = armMotion() && armStationary()
                    if (!armed) stopSensors()
                    armed
                }
                Source.STEP -> registerSteps(stepDetectorWake)
                Source.SIGMOTION -> {
                    if (!armSignificantMotion()) return@selectMotionSource false
                    // The wake trigger works even without step permission. Its timeout still expires.
                    registerSteps(plainStep)
                    // Co-run Play Services Activity Recognition (zero wakelock, sensor-hub/CHRE wake)
                    // because Samsung's one-shot SIGNIFICANT_MOTION trigger can stay silent on walks.
                    arBackup = startActivityRecognition()
                    true
                }
                Source.PASSIVE_STEP -> registerSteps(plainStep)
                Source.ACTIVITY -> startActivityRecognition()
                Source.NONE -> false
            }
        }
        _source.value = selected
        // An exit/scan-miss can open a window even before the first movement event.
        if (selected.usesTimeout) scheduleStillness()
        val extra = if (selected == Source.SIGMOTION) " arBackup=$arBackup" else ""
        Logx.d("motion", "started via $selected wakeUp=${selected.wakesPhone}$extra")
    }

    private fun registerSteps(sensor: Sensor?): Boolean = sensor != null && runCatching {
        sensors?.registerListener(onStep, sensor, SensorManager.SENSOR_DELAY_NORMAL) == true
    }.getOrDefault(false)

    /** One-time dump of the motion-relevant sensors + their wake-up flags, so a tester's shared log pins
     *  down exactly which tier a given phone (e.g. a #21 Fold8/Pixel 10a) resolves to. */
    private fun logSensorInventory() {
        fun d(s: Sensor?) = if (s == null) "absent" else "present(wakeUp=${s.isWakeUpSensor})"
        Logx.d(
            "motion",
            "sensor inventory: MOTION_DETECT=${d(motionDetect)} STATIONARY_DETECT=${d(stationaryDetect)} " +
                "STEP_DETECTOR_wake=${d(stepDetectorWake)} STEP_DETECTOR_any=${d(stepDetectorWake ?: plainStep)} " +
                "SIGNIFICANT_MOTION=${d(sigMotionSensor)}",
        )
    }

    fun stop() {
        if (!running) return
        running = false
        stopSensors()
        stopActivityRecognition()
        active = null
        _source.value = Source.NONE
        _state.value = Motion.UNKNOWN
        _inVehicle.value = false
    }

    private fun stopSensors() {
        runCatching { motionDetect?.let { sensors?.cancelTriggerSensor(onMotion, it) } }
        runCatching { stationaryDetect?.let { sensors?.cancelTriggerSensor(onStationary, it) } }
        runCatching { sigMotionSensor?.let { sensors?.cancelTriggerSensor(onSigMotion, it) } }
        runCatching { sensors?.unregisterListener(onStep) }
        stillHandler.removeCallbacks(stepStillRunnable)
        motionArmed = false
        stationaryArmed = false
    }

    private fun arm(listener: TriggerEventListener, sensor: Sensor?): Boolean = sensor != null && runCatching {
        sensors?.requestTriggerSensor(listener, sensor) == true
    }.getOrDefault(false)

    private fun armMotion(): Boolean {
        if (!motionArmed) motionArmed = arm(onMotion, motionDetect)
        return motionArmed
    }

    private fun armStationary(): Boolean {
        if (!stationaryArmed) stationaryArmed = arm(onStationary, stationaryDetect)
        return stationaryArmed
    }

    private fun armSignificantMotion(): Boolean = arm(onSigMotion, sigMotionSensor)

    private fun setMoving() {
        if (_state.value != Motion.MOVING) { _state.value = Motion.MOVING; Logx.d("motion", "-> MOVING"); onMovingEdge?.invoke() }
    }
    private fun setStill() {
        if (_state.value != Motion.STILL) { _state.value = Motion.STILL; _inVehicle.value = false; Logx.d("motion", "-> STILL") }
    }

    // ---------------- Activity Recognition layer ----------------

    @SuppressLint("MissingPermission")
    private fun startActivityRecognition(): Boolean {
        if (!hasActivityPermission()) { Logx.w("motion", "AR: ACTIVITY_RECOGNITION not granted"); return false }
        if (GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(appCtx) != ConnectionResult.SUCCESS) {
            Logx.w("motion", "AR: Google Play Services unavailable"); return false
        }
        return try {
            val transitions = intArrayOf(
                DetectedActivity.STILL, DetectedActivity.WALKING, DetectedActivity.ON_FOOT,
                DetectedActivity.RUNNING, DetectedActivity.IN_VEHICLE, DetectedActivity.ON_BICYCLE,
            ).map {
                ActivityTransition.Builder()
                    .setActivityType(it)
                    .setActivityTransition(ActivityTransition.ACTIVITY_TRANSITION_ENTER)
                    .build()
            }
            val pi = activityPendingIntent()
            arPendingIntent = pi
            active = this
            ActivityRecognition.getClient(appCtx)
                .requestActivityTransitionUpdates(ActivityTransitionRequest(transitions), pi)
                .addOnFailureListener {
                    Logx.w("motion", "AR request failed: ${it.message}")
                    if (arPendingIntent === pi) {
                        arPendingIntent = null
                        if (running && source == Source.ACTIVITY) {
                            _source.value = Source.NONE
                            _state.value = Motion.UNKNOWN
                        }
                    }
                }
            true
        } catch (e: Exception) {
            Logx.w("motion", "AR start error: ${e.message}"); false
        }
    }

    @SuppressLint("MissingPermission")
    private fun stopActivityRecognition() {
        val pi = arPendingIntent ?: return
        runCatching { ActivityRecognition.getClient(appCtx).removeActivityTransitionUpdates(pi) }
        runCatching { pi.cancel() }
        arPendingIntent = null
    }

    private fun existingActivityPendingIntent(): PendingIntent? {
        val intent = Intent(appCtx, ActivityRecognitionReceiver::class.java).setAction(ActivityRecognitionReceiver.ACTION)
        val flags = PendingIntent.FLAG_NO_CREATE or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
        return PendingIntent.getBroadcast(appCtx, AR_REQUEST_CODE, intent, flags)
    }

    private fun activityPendingIntent(): PendingIntent {
        val intent = Intent(appCtx, ActivityRecognitionReceiver::class.java).setAction(ActivityRecognitionReceiver.ACTION)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
        return PendingIntent.getBroadcast(appCtx, AR_REQUEST_CODE, intent, flags)
    }

    private fun hasActivityPermission(): Boolean {
        val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) Manifest.permission.ACTIVITY_RECOGNITION
        else "com.google.android.gms.permission.ACTIVITY_RECOGNITION"
        return ContextCompat.checkSelfPermission(appCtx, perm) == PackageManager.PERMISSION_GRANTED
    }

    /** Called (via [ActivityRecognitionReceiver] → [deliver]) for each detected transition. */
    private fun onActivity(activityType: Int) {
        if (!running) return
        when (source) {
            Source.ACTIVITY -> when (activityType) {
                DetectedActivity.STILL -> setStill()
                DetectedActivity.IN_VEHICLE -> { _inVehicle.value = true; setMoving() }
                DetectedActivity.WALKING, DetectedActivity.ON_FOOT,
                DetectedActivity.RUNNING, DetectedActivity.ON_BICYCLE -> { _inVehicle.value = false; setMoving() }
            }
            Source.SIGMOTION -> when (activityType) {
                // Keep step-detector stillness authoritative; only wake on movement/vehicle transitions.
                DetectedActivity.IN_VEHICLE -> {
                    _inVehicle.value = true
                    setMoving()
                    scheduleStillness()
                }
                DetectedActivity.WALKING, DetectedActivity.ON_FOOT,
                DetectedActivity.RUNNING, DetectedActivity.ON_BICYCLE -> {
                    _inVehicle.value = false
                    Logx.d("motion", "AR wake backup ($activityType) -> MOVING + escalate")
                    setMoving()
                    _significantMotion.tryEmit(Unit)
                    scheduleStillness()
                }
            }
            else -> return
        }
    }

    companion object {
        // Must match the <attribution android:tag> declared in the manifest.
        private const val ATTRIBUTION_TAG = "proximity"
        private const val STEP_STILL_TIMEOUT_MS = 5_000L // no step for this long ⇒ back to STILL
        private const val AR_REQUEST_CODE = 0x2ee6
        @Volatile private var active: MotionMonitor? = null
        /** Route an Activity Recognition transition (from the receiver) to the live monitor. */
        internal fun deliver(activityType: Int) { active?.onActivity(activityType) }
    }
}

/** A one-sided trigger cannot report a completed walk. Try the next tier on registration failure. */
internal fun selectMotionSource(
    motionWakes: Boolean?,
    stationaryWakes: Boolean?,
    wakeSteps: Boolean,
    significant: Boolean,
    plainSteps: Boolean,
    register: (Source) -> Boolean,
): Source {
    val wakePair = motionWakes == true && stationaryWakes == true
    return when {
        wakePair && register(Source.SENSORS) -> Source.SENSORS
        wakeSteps && register(Source.STEP) -> Source.STEP
        significant && register(Source.SIGMOTION) -> Source.SIGMOTION
        plainSteps && register(Source.PASSIVE_STEP) -> Source.PASSIVE_STEP
        !wakePair && motionWakes != null && stationaryWakes != null && register(Source.PASSIVE_SENSORS) -> Source.PASSIVE_SENSORS
        register(Source.ACTIVITY) -> Source.ACTIVITY
        else -> Source.NONE
    }
}
