package com.openzeekr.app.ble

import com.openzeekr.app.config.SecretsConfig
import kotlinx.serialization.Serializable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/** A key-list lookup is scoped to the selected account, service, vehicle and phone key. */
@Serializable
data class PassiveKeyTarget(
    val userId: String, val accountUuid: String, val baseUrl: String,
    val vin: String, val deviceId: String, val cloudKeyId: String,
) {
    internal fun matches(config: SecretsConfig): Boolean =
        userId.isNotBlank() && userId == config.userId && accountUuid == config.accountUuid &&
            baseUrl == config.baseUrl && vin.isNotBlank() && vin == config.vin &&
            deviceId.isNotBlank() && cloudKeyId.isNotBlank()

    internal fun read(response: DkResp<List<KeyItem>>): PassiveSettings {
        if (response.success == false || response.code != "000000") return PassiveSettings()
        val key = response.data?.singleOrNull {
            it.dkId == cloudKeyId && (it.vin.isNullOrBlank() || it.vin == vin) &&
                (it.deviceId.isNullOrBlank() || it.deviceId == deviceId)
        } ?: return PassiveSettings()
        return PassiveSettings(flag(key.approachUnlock), flag(key.walkAwayLock))
    }

    private fun flag(value: Int?): Boolean? = when (value) {
        0 -> false
        1 -> true
        else -> null
    }
}

enum class PassiveSetting(internal val commandType: Byte) {
    APPROACH(DkProtocol.CUST_TYPE_APPROACH_UNLOCK),
    WALK_AWAY(DkProtocol.CUST_TYPE_WALK_AWAY_LOCK),
}

data class PassiveSettings(val approach: Boolean? = null, val walkAway: Boolean? = null) {
    val bothEnabled get() = approach == true && walkAway == true

    operator fun get(setting: PassiveSetting): Boolean? = when (setting) {
        PassiveSetting.APPROACH -> approach
        PassiveSetting.WALK_AWAY -> walkAway
    }
}

/** A combined display from separate reads is never enough to hand off control. */
internal fun SecretsConfig.confirmCarControl(
    expected: PassiveKeyTarget,
    authenticated: PassiveKeyTarget?,
    report: PassiveSettings,
): SecretsConfig {
    if (!report.bothEnabled || expected != authenticated || !expected.matches(this) || accessToken.isBlank()) return this
    return copy(proximityEnabled = false, carPassiveKey = expected)
}

enum class PassiveChangeResult { CONFIRMED, UNCONFIRMED, SEND_FAILED }

data class PassiveChange(val result: PassiveChangeResult, val reading: PassiveSettings = PassiveSettings()) {
    /** Merge only within the same key. A missing read-back cannot confirm the requested change. */
    fun updated(previous: PassiveSettings, setting: PassiveSetting): PassiveSettings {
        if (result == PassiveChangeResult.SEND_FAILED) return previous
        return when (setting) {
            PassiveSetting.APPROACH -> reading.copy(walkAway = reading.walkAway ?: previous.walkAway)
            PassiveSetting.WALK_AWAY -> reading.copy(approach = reading.approach ?: previous.approach)
        }
    }
}

/** Submit once. Only a matching read-back for the same key confirms the change. */
suspend fun changePassiveSetting(
    setting: PassiveSetting,
    enabled: Boolean,
    stillSelected: () -> Boolean,
    send: suspend () -> Boolean,
    read: suspend () -> PassiveSettings,
    wait: suspend (Long) -> Unit = { delay(it) },
): PassiveChange {
    var latest = PassiveSettings()
    // One deadline for the entire tap, including time spent waiting for the Bluetooth writer.
    // A timeout after starting a write is inconclusive. Never resend it automatically.
    val result = withTimeoutOrNull(12_000L) {
        if (!stillSelected() || !send()) return@withTimeoutOrNull PassiveChangeResult.SEND_FAILED
        for (backoff in listOf(0L, 1_000L, 2_000L, 3_000L)) {
            if (backoff > 0) wait(backoff)
            if (!stillSelected()) break
            latest = read()
            if (!stillSelected()) break
            if (latest[setting] == enabled) return@withTimeoutOrNull PassiveChangeResult.CONFIRMED
        }
        PassiveChangeResult.UNCONFIRMED
    } ?: PassiveChangeResult.UNCONFIRMED
    if (result != PassiveChangeResult.SEND_FAILED && !stillSelected()) return PassiveChange(PassiveChangeResult.UNCONFIRMED)
    return PassiveChange(result, latest)
}
