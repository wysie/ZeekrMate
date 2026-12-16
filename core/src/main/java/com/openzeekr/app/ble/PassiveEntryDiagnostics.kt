package com.openzeekr.app.ble

import android.os.SystemClock
import com.openzeekr.app.config.SecretsConfig
import com.openzeekr.app.util.Logx
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicReference

/** Diagnostic evidence only. A key-list flag cannot identify what triggered a lock change. */
internal class PassiveEntryDiagnostics(
    private val config: () -> SecretsConfig,
    private val selected: (SecretsConfig) -> PassiveKeyTarget?,
    private val authenticated: (PassiveKeyTarget) -> Boolean,
    private val read: suspend (PassiveKeyTarget) -> PassiveSettings,
    private val now: () -> Long = SystemClock::elapsedRealtime,
) {
    enum class Event { SESSION_READY, LOCKED, UNLOCKED, APPROACH_ALREADY_UNLOCKED, SETTINGS }

    private class Reading(val key: PassiveKeyTarget, val settings: PassiveSettings, val checkedAt: Long)
    private val checks = Mutex()
    private val last = AtomicReference<Reading?>()

    // The settings screen always makes its own live read, including confirmation after a write.
    // Never wait for a background diagnostic or pass a cached value back to the controls.
    fun onSettingsRead(key: PassiveKeyTarget, settings: PassiveSettings) {
        val cfg = config()
        if (cfg.logBle && Logx.isBleEnabled && selected(cfg) == key) {
            last.set(Reading(key, settings, now()))
            log(context(Event.SETTINGS, cfg, key), settings, "key-list")
        }
    }

    /** Events arrive on a separate coroutine. Coalesce bursts without scheduling any polls. */
    suspend fun record(event: Event, vin: String) {
        val cfg = config()
        if (!cfg.logBle || !Logx.isBleEnabled || cfg.vin != vin) return
        val key = selected(cfg)
        val context = context(event, cfg, key)
        if (key == null) {
            log(context, PassiveSettings(), "no-matching-key")
            return
        }
        val triggeredAt = now()
        fun current() = Logx.isBleEnabled && config().let { it.logBle && selected(it) == key }
        checks.withLock {
            if (!current()) return
            val previous = last.get()
            fun cached(reading: Reading) = log(context, reading.settings,
                "key-list cached ageMs=${now() - reading.checkedAt} eventAgeMs=${now() - triggeredAt}")
            if (previous?.key == key && now() - previous.checkedAt in 0L until 60_000L) {
                cached(previous)
                return
            }
            val result = withTimeoutOrNull(8_000L) { read(key) }
            if (!current()) return
            // An explicit settings check may have finished while the background read was in flight.
            val settings = result ?: PassiveSettings()
            if (!last.compareAndSet(previous, Reading(key, settings, now()))) {
                last.get()?.takeIf { it.key == key }?.let { cached(it) }
                return
            }
            val source = if (result == null) "key-list timeout" else "key-list"
            log(context, settings, "$source eventAgeMs=${now() - triggeredAt}")
        }
    }

    private fun context(event: Event, cfg: SecretsConfig, key: PassiveKeyTarget?) =
        "event=$event mode=${cfg.passiveEntryMode} authenticated=${key != null && authenticated(key)} " +
            "phoneApproachUnlock=${flag(cfg.phoneUnlockEnabled)} phoneWalkAwayLock=${flag(cfg.phoneLockEnabled)}"

    private fun log(context: String, settings: PassiveSettings, source: String) {
        Logx.d("carprox", "$context carApproachUnlock=${flag(settings.approach)} " +
            "carWalkAwayLock=${flag(settings.walkAway)} source=$source")
    }

    private fun flag(value: Boolean?) = when (value) {
        true -> "on"
        false -> "off"
        null -> "unknown"
    }
}
