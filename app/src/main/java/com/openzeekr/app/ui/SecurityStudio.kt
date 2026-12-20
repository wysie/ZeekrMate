package com.openzeekr.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Timeline
import androidx.compose.material.icons.filled.VpnKey
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openzeekr.app.R
import com.openzeekr.app.ui.theme.Brand

@Composable
internal fun StudioSecurity(
    onOpenLock: () -> Unit, locked: Boolean?, owner: Boolean, onJourney: () -> Unit, onCarSharing: () -> Unit,
    onDigitalKey: () -> Unit, modifier: Modifier = Modifier, protection: @Composable () -> Unit,
) {
    StudioPage(modifier) {
        StudioPageHeader(stringResource(R.string.nav_tab_security))

        val lockLabel = stringResource(when (locked) {
            true -> R.string.vehicle_status_locked
            false -> R.string.vehicle_status_unlocked
            null -> R.string.vehicle_lock_state_unknown
        })
        val lockTint = when (locked) { true -> Brand.good; false -> Brand.energy; null -> Brand.muted }
        StudioCard(onClick = onOpenLock, padding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(if (locked == false) Icons.Filled.LockOpen else Icons.Filled.Lock, contentDescription = null,
                    tint = lockTint, modifier = Modifier.size(26.dp))
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(lockLabel, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Brand.text)
                    Text(stringResource(R.string.design_vehicle_lock), fontSize = 13.sp, color = Brand.muted)
                }
            }
        }

        StudioCardTitle(stringResource(R.string.sec_studio_access_title))
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            StudioNavRow(stringResource(R.string.setup_digital_key), subtitle = stringResource(R.string.sec_digital_key_sub),
                icon = Icons.Filled.VpnKey, onClick = onDigitalKey)
            if (owner) {
                StudioNavRow(stringResource(R.string.sec_car_sharing), subtitle = stringResource(R.string.sec_car_sharing_sub),
                    icon = Icons.Filled.Group, onClick = onCarSharing)
                StudioNavRow(stringResource(R.string.sec_journey_log), subtitle = stringResource(R.string.sec_journey_sub),
                    icon = Icons.Filled.Timeline, onClick = onJourney)
            }
        }

        protection()
    }
}
