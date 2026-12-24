package com.openzeekr.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openzeekr.app.Deps
import com.openzeekr.app.R
import com.openzeekr.app.config.SecretsConfig
import com.openzeekr.app.net.model.TrafficReport
import com.openzeekr.app.remote.CallResult
import com.openzeekr.app.remote.SimDataAllowance
import com.openzeekr.app.remote.SimStoreBalance
import com.openzeekr.app.ui.theme.Brand
import java.text.NumberFormat
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

@Composable
internal fun VehicleConnectivitySection(deps: Deps, config: SecretsConfig, modifier: Modifier = Modifier) {
    val vin = config.vin
    val signedIn = vin.isNotBlank() && config.accessToken.isNotBlank()
    val canReadStore = signedIn && config.overseasReady && config.azureToken.isNotBlank()
    var usage by remember(vin, config.userId, config.regionCode) { mutableStateOf<TrafficReport?>(null) }
    var balance by remember(vin, config.userId, config.regionCode) { mutableStateOf<SimStoreBalance?>(null) }
    var storeError by remember(vin, config.userId, config.regionCode) { mutableStateOf<String?>(null) }
    var refreshing by remember(vin, config.userId, config.regionCode) { mutableStateOf(canReadStore) }
    var refresh by remember(vin, config.userId, config.regionCode) { mutableIntStateOf(0) }
    val timedOut = stringResource(R.string.vehicle_sim_unavailable)

    LaunchedEffect(vin, config.userId, config.regionCode, signedIn, canReadStore, refresh) {
        if (!signedIn) return@LaunchedEffect
        refreshing = canReadStore
        storeError = null
        if (!canReadStore) balance = null
        coroutineScope {
            launch {
                val result = deps.control.trafficReport(vin)
                if (result is CallResult.Ok) usage = result.value
            }
            if (canReadStore) {
                when (val result = withTimeoutOrNull(23_000L) { deps.simStore.balance(vin) }) {
                    is CallResult.Ok -> balance = result.value
                    is CallResult.Err -> storeError = result.message
                    null -> storeError = timedOut
                }
                refreshing = false
            }
        }
    }

    if (!signedIn || (!canReadStore && usage == null)) return
    Column(
        modifier.fillMaxWidth().cardSurface().padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Text(stringResource(R.string.vehicle_sim_balance), fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Brand.text)
            if (canReadStore) {
                if (refreshing) {
                    Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(Modifier.size(16.dp), color = Brand.accent, strokeWidth = 2.dp)
                    }
                } else {
                    VehicleReadButton(onRefresh = { refresh++ })
                }
            }
        }
        val reported = balance
        if (reported != null) {
            SimAllowanceReadout(reported.allowance)
            if (storeError != null) {
                Text(stringResource(R.string.vehicle_sim_last_balance), color = Brand.muted, fontSize = 12.sp)
            }
            reported.activePlans?.takeIf { it.isNotEmpty() }?.let { plans ->
                StudioDivider()
                Text(stringResource(R.string.vehicle_sim_active_plans), fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Brand.muted)
                plans.forEachIndexed { idx, plan ->
                    if (idx > 0) StudioDivider()
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(plan.name, color = Brand.text, fontWeight = FontWeight.Medium, fontSize = 13.5.sp)
                        SimAllowanceReadout(plan.allowance, compact = true)
                    }
                }
            }
        } else {
            usage?.let { legacy ->
                Text(stringResource(R.string.vehicle_sim_vehicle_usage), color = Brand.muted, fontSize = 13.sp)
                SimAllowanceReadout(SimDataAllowance(legacy.total.gbToMb(), legacy.remain.gbToMb(), null, false))
            }
            val note = when {
                refreshing -> null
                storeError != null -> storeError
                else -> stringResource(R.string.vehicle_sim_unavailable)
            }
            if (note != null) Text(note, color = Brand.muted, fontSize = 12.sp)
        }
    }
}

private fun String?.gbToMb(): Double? = this?.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 }?.times(1024.0)

@Composable
private fun SimAllowanceReadout(allowance: SimDataAllowance, compact: Boolean = false) {
    val total = simDataAmount(allowance.totalMb, allowance.unlimited)
    val remaining = simDataAmount(allowance.remainingMb, allowance.unlimited)
    val totalMb = allowance.totalMb
    val remainingMb = allowance.remainingMb
    val fraction = if (!allowance.unlimited && totalMb != null && totalMb > 0.0 && remainingMb != null) {
        (remainingMb / totalMb).toFloat().coerceIn(0f, 1f)
    } else null
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SimStat(stringResource(R.string.vehicle_stat_total), total, compact, Modifier.weight(1f))
            SimStat(stringResource(R.string.vehicle_stat_remaining), remaining, compact, Modifier.weight(1f))
            allowance.expiresOn?.let {
                SimStat(stringResource(R.string.vehicle_sim_expires), it.toString(), compact, Modifier.weight(1.25f))
            }
        }
        if (fraction != null) {
            val fill = if (fraction < 0.15f) Brand.energy else Brand.accent
            Box(Modifier.fillMaxWidth().height(if (compact) 4.dp else 5.dp).clip(CircleShape).background(Brand.surface3)) {
                Box(Modifier.fillMaxWidth(fraction).height(if (compact) 4.dp else 5.dp).clip(CircleShape).background(fill))
            }
        }
    }
}

@Composable
private fun SimStat(label: String, value: String, compact: Boolean, modifier: Modifier) {
    Column(modifier) {
        Text(label, color = Brand.muted, fontSize = 12.sp)
        Text(value, color = Brand.text, fontSize = if (compact) 13.sp else 16.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun simDataAmount(megabytes: Double?, unlimited: Boolean): String {
    if (unlimited) return stringResource(R.string.vehicle_sim_unlimited)
    if (megabytes == null) return stringResource(R.string.vehicle_dash)
    val formatter = remember { NumberFormat.getNumberInstance().apply { maximumFractionDigits = 1 } }
    return if (megabytes >= 1_024.0) stringResource(R.string.vehicle_gb, formatter.format(megabytes / 1_024.0))
    else stringResource(R.string.vehicle_sim_mb, formatter.format(megabytes))
}
