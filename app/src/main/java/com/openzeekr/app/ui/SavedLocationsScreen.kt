package com.openzeekr.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.location.Location
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import com.openzeekr.app.R
import com.openzeekr.app.config.GeoZone
import com.openzeekr.app.config.SavedLocation
import com.openzeekr.app.ui.theme.Brand
import com.openzeekr.app.util.catchingFailure
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

@Composable
internal fun SavedLocationsLink(count: Int, onClick: () -> Unit) {
    StudioNavRow(stringResource(R.string.saved_locations), icon = Icons.Filled.LocationOn,
        subtitle = stringResource(R.string.locations_link), value = count.toString(), onClick = onClick)
}

private data class LocationDraft(
    val original: SavedLocation?,
    val value: SavedLocation,
    val pickOnMap: Boolean = false,
    val hasPin: Boolean = true,
)

@Composable
internal fun SavedLocationsScreen(
    locations: List<SavedLocation>,
    fromKey: Boolean,
    supportsSentry: Boolean,
    currentLocation: suspend () -> Location?,
    onChange: (SavedLocation?, SavedLocation?) -> Boolean,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var editor by remember { mutableStateOf<LocationDraft?>(null) }
    var locating by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Int?>(null) }
    val permissions = arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
    fun hasPermission() = permissions.any { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }

    fun add(onMap: Boolean) {
        if (locating) return
        error = null
        locating = true
        scope.launch {
            try {
                // The map also works without a GPS fix. Never prompt for access just to pan it.
                val fix = if (!hasPermission()) null else catchingFailure {
                    if (onMap) withTimeoutOrNull(800) { currentLocation() } else currentLocation()
                }.getOrNull()
                if (!onMap && fix == null) {
                    error = R.string.sec_no_location_fix
                    return@launch
                }
                val zone = GeoZone(lat = fix?.latitude ?: 0.0, lng = fix?.longitude ?: 0.0)
                editor = LocationDraft(null, SavedLocation(zone, skipSentry = !fromKey && supportsSentry, pauseKey = fromKey),
                    pickOnMap = onMap, hasPin = fix != null)
            } finally {
                locating = false
            }
        }
    }
    val requestPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (it.values.any { granted -> granted }) add(false) else error = R.string.sec_location_perm_needed
    }

    StudioPage(modifier) {
        if (locations.isEmpty()) {
            PagesEmptyCard(Icons.Filled.LocationOn, stringResource(R.string.saved_locations),
                stringResource(R.string.locations_empty))
        } else {
            Text(stringResource(R.string.locations_hint), style = MaterialTheme.typography.bodyMedium, color = Brand.muted)
        }
        locations.forEach { place ->
            key(place.zone) {
                LocationCard(place, supportsSentry, canEdit = !locating, onEdit = {
                    error = null
                    editor = LocationDraft(place, place)
                }) { changed ->
                    error = if (onChange(place, changed)) null else R.string.location_changed
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            StudioButton(stringResource(R.string.sec_add_current_location).trim(), Modifier.fillMaxWidth(),
                StudioButtonStyle.Tonal, Icons.Filled.MyLocation, enabled = !locating) {
                if (hasPermission()) add(false) else requestPermission.launch(permissions)
            }
            StudioButton(stringResource(R.string.sec_add_on_map).trim(), Modifier.fillMaxWidth(),
                StudioButtonStyle.Tonal, Icons.Filled.Map, enabled = !locating) { add(true) }
            val status = if (locating) R.string.sec_getting_location else error
            if (status != null) Text(stringResource(status), color = if (locating) Brand.muted else Brand.crit,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
        if (locations.any { it.enabled && it.pauseKey }) {
            Text(stringResource(R.string.location_scope), style = MaterialTheme.typography.bodySmall, color = Brand.muted)
        }
    }

    editor?.let { draft ->
        LocationEditor(draft, supportsSentry, locations, onDismiss = { editor = null }) { replacement ->
            editor = null
            error = if (onChange(draft.original, replacement)) null else R.string.location_changed
        }
    }
}

@Composable
private fun LocationCard(
    place: SavedLocation, supportsSentry: Boolean, canEdit: Boolean, onEdit: () -> Unit, onChange: (SavedLocation) -> Unit,
) {
    val zone = place.zone
    val title = zone.name.ifBlank { stringResource(R.string.sec_unnamed_zone) }
    StudioCard(padding = PaddingValues(horizontal = 16.dp, vertical = 10.dp), spacing = 6.dp) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            StudioSwitchRow(title, place.enabled, Modifier.weight(1f),
                subtitle = stringResource(R.string.sec_zone_coords, "%.4f".format(zone.lat), "%.4f".format(zone.lng),
                    zone.radiusMeters.toInt())) { onChange(place.copy(enabled = it)) }
            StudioIconButton(Icons.Filled.Edit, stringResource(R.string.location_edit_name, title),
                tint = Brand.accent, enabled = canEdit, onClick = onEdit)
        }
        StudioDivider()
        LocationRules(place, supportsSentry, onChange)
    }
}

@Composable
private fun LocationRules(place: SavedLocation, supportsSentry: Boolean, onChange: (SavedLocation) -> Unit) {
    if (supportsSentry || place.skipSentry) {
        StudioSwitchRow(stringResource(R.string.location_skip_sentry), place.skipSentry, enabled = place.enabled) {
            onChange(place.copy(skipSentry = it))
        }
    }
    StudioSwitchRow(stringResource(R.string.location_pause_key), place.pauseKey, enabled = place.enabled) {
        onChange(place.copy(pauseKey = it))
    }
}

@Composable
private fun LocationEditor(
    draft: LocationDraft, supportsSentry: Boolean, locations: List<SavedLocation>,
    onDismiss: () -> Unit, onSave: (SavedLocation?) -> Unit,
) {
    val original = draft.original
    var place by remember { mutableStateOf(draft.value) }
    var name by remember { mutableStateOf(place.zone.name) }
    var radius by remember { mutableStateOf(place.zone.radiusMeters.toInt().toString()) }
    var map by remember { mutableStateOf(draft.pickOnMap) }
    var firstPick by remember { mutableStateOf(draft.pickOnMap) }
    var confirming by remember { mutableStateOf(false) }
    val metres = radius.toIntOrNull()?.takeIf { it > 0 }
    // The old map slider saved fractional metres even though the editor shows whole metres.
    val changedRadius = metres?.takeIf { it != place.zone.radiusMeters.toInt() }
    val zone = place.zone.copy(name = name.trim(), radiusMeters = changedRadius?.toDouble() ?: place.zone.radiusMeters)

    if (map) {
        LocationPinPicker(zone.takeIf { !firstPick || draft.hasPin }, zone.radiusMeters, onDismiss = {
            if (firstPick) onDismiss() else map = false
        }) { lat, lng, selectedRadius ->
            place = place.copy(zone = zone.copy(lat = lat, lng = lng, radiusMeters = selectedRadius))
            radius = selectedRadius.toInt().toString()
            firstPick = false
            map = false
        }
        return
    }
    val duplicate = locations.any { it != original && it.zone == zone }
    StudioSheet(onDismiss, stringResource(if (original == null) R.string.location_add else R.string.location_edit)) {
        StudioCard {
            StudioTextField(name, { name = it }, stringResource(R.string.sec_name_hint))
            StudioTextField(radius, { if (it.length <= 5 && it.all(Char::isDigit)) radius = it },
                stringResource(R.string.sec_radius_label), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                isError = metres == null)
            StudioNavRow(stringResource(R.string.location_move), icon = Icons.Filled.Map,
                subtitle = stringResource(R.string.sec_at_coords, "%.5f".format(zone.lat), "%.5f".format(zone.lng))) {
                map = true
            }
            if (original == null) LocationRules(place, supportsSentry) { place = it }
            if (duplicate) Text(stringResource(R.string.location_duplicate), color = Brand.crit)
        }
        StudioButton(stringResource(R.string.sec_save), Modifier.fillMaxWidth(),
            enabled = name.isNotBlank() && metres != null && !duplicate) { onSave(place.copy(zone = zone)) }
        if (original != null) {
            StudioButton(stringResource(R.string.location_remove), Modifier.fillMaxWidth(),
                StudioButtonStyle.Danger, Icons.Filled.Delete) { confirming = true }
        }
        StudioButton(stringResource(R.string.sec_cancel), Modifier.fillMaxWidth(), StudioButtonStyle.Outline, onClick = onDismiss)
    }
    if (confirming && original != null) {
        AlertDialog(
            onDismissRequest = { confirming = false }, containerColor = Brand.surface,
            title = { Text(stringResource(R.string.location_remove_name, original.zone.name)) },
            text = { Text(stringResource(R.string.location_remove_hint)) },
            dismissButton = { TextButton({ confirming = false }) { Text(stringResource(R.string.sec_cancel)) } },
            confirmButton = { TextButton({ onSave(null) }) { Text(stringResource(R.string.setup_remove), color = Brand.crit) } },
        )
    }
}

@Composable
private fun LocationPinPicker(
    initial: GeoZone?, radius: Double, onDismiss: () -> Unit, onSelect: (Double, Double, Double) -> Unit,
) {
    var pin by remember { mutableStateOf(initial?.let { it.lat to it.lng }) }
    var metres by remember { mutableStateOf(radius) }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(Brand.bg).systemBarsPadding().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.sec_pan_map_hint), color = Brand.muted)
            Box(Modifier.fillMaxWidth().weight(1f)) {
                ZonePickerMap(initial?.lat, initial?.lng, metres, onCenterChange = { lat, lng ->
                    pin = lat to lng
                }, Modifier.matchParentSize())
            }
            Text(stringResource(R.string.sec_radius_value, metres.toInt()), color = Brand.text)
            StudioSlider(metres.toFloat(), { metres = it.toInt().toDouble() }, Modifier.fillMaxWidth(),
                valueRange = minOf(50f, radius.toFloat())..maxOf(500f, radius.toFloat()))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StudioButton(stringResource(R.string.sec_cancel), Modifier.weight(1f), StudioButtonStyle.Outline, onClick = onDismiss)
                StudioButton(stringResource(R.string.location_use_pin), Modifier.weight(1f), enabled = pin != null) {
                    pin?.let { onSelect(it.first, it.second, metres) }
                }
            }
        }
    }
}
