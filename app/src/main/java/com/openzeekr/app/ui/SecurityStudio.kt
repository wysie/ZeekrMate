package com.openzeekr.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Timeline
import androidx.compose.material.icons.filled.VpnKey
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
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
        val lockBg by animateColorAsState(
            when (locked) {
                false -> Brand.tint(Brand.energy)
                true -> Brand.tint(Brand.good)
                null -> Brand.surface
            },
            label = "secLockBg",
        )
        val lockEdge by animateColorAsState(
            when (locked) {
                false -> Brand.energy.copy(alpha = 0.45f)
                true -> Brand.good.copy(alpha = 0.35f)
                null -> if (Brand.isDark) Brand.line.copy(alpha = 0.50f) else Brand.cardBorder
            },
            label = "secLockEdge",
        )
        val lockShape = RoundedCornerShape(20.dp)
        Row(
            Modifier.fillMaxWidth().clip(lockShape).background(lockBg).border(1.dp, lockEdge, lockShape)
                .clickable(role = Role.Button, onClick = onOpenLock)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            StudioRowBadge(
                icon = if (locked == false) Icons.Filled.LockOpen else Icons.Filled.Lock,
                color = lockTint,
                highlighted = locked != null,
                size = 44.dp,
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(lockLabel, fontSize = 19.sp, fontWeight = FontWeight.SemiBold, color = Brand.text)
                Text(stringResource(R.string.design_vehicle_lock), fontSize = 13.sp, color = Brand.muted)
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null,
                tint = Brand.faint, modifier = Modifier.size(22.dp))
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            StudioCardTitle(stringResource(R.string.sec_studio_access_title))
            StudioCard(padding = PaddingValues(horizontal = 14.dp, vertical = 6.dp), spacing = 4.dp) {
                StudioNavRow(
                    stringResource(R.string.setup_digital_key),
                    subtitle = stringResource(R.string.sec_digital_key_sub),
                    icon = Icons.Filled.VpnKey,
                    iconTint = Brand.accent,
                    badgeHighlighted = true,
                    onClick = onDigitalKey,
                )
                if (owner) {
                    StudioDivider()
                    StudioNavRow(
                        stringResource(R.string.sec_car_sharing),
                        subtitle = stringResource(R.string.sec_car_sharing_sub),
                        icon = Icons.Filled.Group,
                        onClick = onCarSharing,
                    )
                    StudioDivider()
                    StudioNavRow(
                        stringResource(R.string.sec_journey_log),
                        subtitle = stringResource(R.string.sec_journey_sub),
                        icon = Icons.Filled.Timeline,
                        onClick = onJourney,
                    )
                }
            }
        }

        protection()
    }
}
