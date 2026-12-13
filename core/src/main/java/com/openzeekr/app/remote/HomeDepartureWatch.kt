package com.openzeekr.app.remote

import com.openzeekr.app.config.GeoZone
import com.openzeekr.app.config.SecretsConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.firstOrNull

/** Identifies a read across token refreshes, but never across accounts, cars or zone edits. */
internal data class ParkingTarget(
    val user: String, val account: String, val server: String, val vin: String, val zones: List<GeoZone>,
) {
    companion object {
        fun from(cfg: SecretsConfig): ParkingTarget? {
            if (!cfg.isAutoProximityEnabled || cfg.accessToken.isBlank() ||
                cfg.vin.isBlank() || cfg.proximityExclusionZones.isEmpty()
            ) return null
            return ParkingTarget(cfg.userId, cfg.accountUuid, cfg.baseUrl, cfg.vin, cfg.proximityExclusionZones)
        }
    }
}

/** One possible departure per encounter. Only the vehicle report may clear the parked zone. */
internal object HomeDepartureWatch {
    fun target(
        cfg: SecretsConfig, excluded: Boolean, keyAvailable: Boolean, inRange: Boolean, report: VehicleSnapshot?,
    ): ParkingTarget? {
        if (!excluded || !keyAvailable || !inRange || !cfg.presenceOffloadEnabled ||
            report?.vin != cfg.vin || report.error != null || report.locked != false
        ) return null
        return ParkingTarget.from(cfg)
    }

    suspend fun observe(
        targets: Flow<ParkingTarget?>,
        fixes: (List<GeoZone>) -> Flow<SentryAutoArmer.NearbyZoneFix>,
        verify: (ParkingTarget) -> Unit,
    ) {
        // New status timestamps must not restart listening while the car stays unlocked.
        targets.distinctUntilChanged().collectLatest { target ->
            if (target == null) return@collectLatest
            fixes(target.zones).firstOrNull { !it.inside && it.clearlyAway } ?: return@collectLatest
            verify(target)
        }
    }
}
