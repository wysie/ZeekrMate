package com.openzeekr.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Timeline
import androidx.compose.material.icons.filled.VpnKey
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openzeekr.app.R
import com.openzeekr.app.config.GeoZone
import com.openzeekr.app.ui.theme.Brand

/*
 * The Security tab in the Studio look: the Sentry state with its arm / disarm button, the auto-arm card with
 * its exclusion zones, the owner's access switches, the links to the journey log and car sharing, and the
 * full-page zone picker.
 *
 * It is layout only. SecurityScreen owns the state, the commands, the permission flow and the dialogs for both
 * looks and hands them in here, so the two can never drift apart in what they do.
 */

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

/**
 * The auto-arm card: the "arm Sentry when the car locks" switch and, while it is on, the zones where Sentry
 * is not armed.
 */
@Composable
internal fun StudioSentryAutoArm(
    enabled: Boolean,
    onEnabled: (Boolean) -> Unit,
    zones: List<GeoZone>,
    /** Progress or result of adding a zone ("Getting your location…", "Saved …"); blank = nothing to say. */
    message: String,
    onRemove: (GeoZone) -> Unit,
    onAddCurrent: () -> Unit,
    onAddOnMap: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        StudioSwitchRow(stringResource(R.string.sec_auto_sentry_title), enabled,
            subtitle = stringResource(R.string.sec_auto_sentry_sub), onCheckedChange = onEnabled)
        if (enabled) {
            StudioZoneList(
                title = stringResource(R.string.sec_exclusion_zones_sentry), emptyHint = stringResource(R.string.sec_no_zones_sentry),
                zones = zones, message = message, onRemove = onRemove, onAddCurrent = onAddCurrent, onAddOnMap = onAddOnMap,
            )
        }
    }
}

/**
 * A list of exclusion zones with its two "add" buttons. It has no card of its own, so it can sit inside the
 * card of whatever it belongs to (the auto-arm card here, the passive-entry card in the Key tab).
 */
@Composable
internal fun StudioZoneList(
    title: String,
    /** Shown instead of the rows while there are no zones. */
    emptyHint: String,
    zones: List<GeoZone>,
    message: String,
    onRemove: (GeoZone) -> Unit,
    onAddCurrent: () -> Unit,
    onAddOnMap: () -> Unit,
    modifier: Modifier = Modifier,
    /** An explanation of what the zones do and do not cover. */
    note: String? = null,
) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Brand.muted)
        if (note != null) StudioNote(note, icon = Icons.Outlined.Info)
        if (zones.isEmpty()) Text(emptyHint, fontSize = 12.5.sp, color = Brand.muted)
        else zones.forEach { zone -> ZoneRow(zone) { onRemove(zone) } }
        // One under the other: the labels are long in most languages.
        StudioButton(stringResource(R.string.sec_add_current_location).trim(), Modifier.fillMaxWidth(), StudioButtonStyle.Tonal,
            icon = Icons.Filled.MyLocation, onClick = onAddCurrent)
        StudioButton(stringResource(R.string.sec_add_on_map).trim(), Modifier.fillMaxWidth(), StudioButtonStyle.Tonal,
            icon = Icons.Filled.Map, onClick = onAddOnMap)
        if (message.isNotBlank()) Text(message, fontSize = 12.5.sp, color = Brand.muted,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    }
}

@Composable
private fun ZoneRow(zone: GeoZone, onRemove: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(MaterialTheme.shapes.small).background(Brand.surface2)
            .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(Icons.Filled.Place, null, tint = Brand.muted, modifier = Modifier.size(20.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(zoneTitle(zone), fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Brand.text)
            Text(zoneSummary(zone), fontSize = 12.5.sp, color = Brand.muted)
        }
        StudioIconButton(Icons.Filled.Delete, stringResource(R.string.sec_remove_zone), tint = Brand.crit, onClick = onRemove)
    }
}

/**
 * The full-page zone picker: the map with its fixed pin, then the name, the radius and the two buttons. The
 * map itself is [map] (ZonePickerMap, handed in by the dialog that owns the picked position).
 *
 * Upright, the map takes whatever height the panel leaves, and the panel scrolls once it would need more
 * than its share (a large font, the keyboard open). On a wide and low window (a phone on its side) they
 * stand side by side.
 */
@Composable
internal fun StudioZonePicker(
    name: String,
    onName: (String) -> Unit,
    radius: Float,
    onRadius: (Float) -> Unit,
    canSave: Boolean,
    onDismiss: () -> Unit,
    onSave: () -> Unit,
    map: @Composable BoxScope.() -> Unit,
) {
    // One layout that places the same three parts either way, so the map is never rebuilt (and never loses the
    // spot the user panned to) when the window changes shape, e.g. when the keyboard opens on a tablet.
    Layout(
        content = {
            StudioSheetHeader(stringResource(R.string.sec_add_exclusion_zone)) {
                StudioIconButton(Icons.Filled.Close, stringResource(R.string.sec_close), onClick = onDismiss)
            }
            PickerMap(map)
            PickerPanel(name, onName, radius, onRadius, canSave, onDismiss, onSave)
        },
        modifier = Modifier.fillMaxSize().background(Brand.bg).systemBarsPadding().imePadding().padding(horizontal = 12.dp).padding(top = 10.dp, bottom = 12.dp),
    ) { measurables, constraints ->
        val (header, mapFrame, panel) = measurables
        val gap = 12.dp.roundToPx()
        val w = constraints.maxWidth
        val h = constraints.maxHeight
        if (w >= 560.dp.roundToPx() && w > h) {
            // Wide and low: the map on the start side, the title and the panel beside it.
            val col = ((w - gap) / 2).coerceAtLeast(0)
            val headerP = header.measure(Constraints(minWidth = col, maxWidth = col, maxHeight = h))
            val panelP = panel.measure(Constraints(minWidth = col, maxWidth = col, maxHeight = (h - headerP.height - gap).coerceAtLeast(0)))
            val mapP = mapFrame.measure(Constraints.fixed(col, h))
            layout(w, h) {
                mapP.placeRelative(0, 0)
                headerP.placeRelative(col + gap, 0)
                panelP.placeRelative(col + gap, headerP.height + gap)
            }
        } else {
            // Upright: title, map, panel. The panel gets at most 60 % of the height; the map takes the rest.
            val headerP = header.measure(Constraints(minWidth = w, maxWidth = w, maxHeight = h))
            val panelP = panel.measure(Constraints(minWidth = w, maxWidth = w, maxHeight = (h * 0.6f).toInt()))
            val mapH = (h - headerP.height - panelP.height - 2 * gap).coerceAtLeast(0)
            val mapP = mapFrame.measure(Constraints.fixed(w, mapH))
            layout(w, h) {
                headerP.placeRelative(0, 0)
                mapP.placeRelative(0, headerP.height + gap)
                panelP.placeRelative(0, headerP.height + gap + mapH + gap)
            }
        }
    }
}

/** The map in a rounded frame, with the "pan the map" hint lying over its top edge so it costs no height. */
@Composable
private fun PickerMap(map: @Composable BoxScope.() -> Unit) {
    val shape = MaterialTheme.shapes.small
    Box(Modifier.clip(shape).background(Brand.surface2).border(1.dp, Brand.line, shape)) {
        map()
        Text(
            stringResource(R.string.sec_pan_map_hint), fontSize = 12.5.sp, color = Brand.text, textAlign = TextAlign.Center,
            modifier = Modifier.align(Alignment.TopCenter).padding(10.dp).clip(MaterialTheme.shapes.small)
                .background(Brand.surface.copy(alpha = 0.92f)).padding(horizontal = 12.dp, vertical = 8.dp),
        )
    }
}

@Composable
private fun PickerPanel(
    name: String, onName: (String) -> Unit, radius: Float, onRadius: (Float) -> Unit, canSave: Boolean,
    onDismiss: () -> Unit, onSave: () -> Unit, modifier: Modifier = Modifier,
) {
    Column(
        modifier.fillMaxWidth().cardSurface().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        StudioTextField(name, onName, stringResource(R.string.sec_name_hint))
        Column {
            Text(stringResource(R.string.sec_radius_value, radius.toInt()), fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Brand.text)
            StudioSlider(radius, onRadius, Modifier.fillMaxWidth(), valueRange = 50f..500f)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StudioButton(stringResource(R.string.sec_cancel), Modifier.weight(1f), StudioButtonStyle.Outline, onClick = onDismiss)
            StudioButton(stringResource(R.string.sec_save), Modifier.weight(1f), enabled = canSave, onClick = onSave)
        }
    }
}
