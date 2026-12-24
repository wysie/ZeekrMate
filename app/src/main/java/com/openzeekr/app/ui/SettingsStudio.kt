package com.openzeekr.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Contrast
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Straighten
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.SystemUpdateAlt
import androidx.compose.material.icons.filled.Troubleshoot
import androidx.compose.material.icons.filled.Widgets
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openzeekr.app.R
import com.openzeekr.app.net.model.GrilleFinish
import com.openzeekr.app.ui.theme.Brand

internal enum class SettingsDestination(val title: Int) {
    Home(R.string.nav_tab_settings),
    Account(R.string.design_account),
    Vehicle(R.string.settings_vehicle_appearance),
    Shortcuts(R.string.settings_shortcuts_widget),
    Theme(R.string.settings_appearance),
    Units(R.string.settings_units),
    Diagnostics(R.string.settings_studio_diagnostics),
    Updates(R.string.settings_app_updates),
    About(R.string.settings_about_zeekrmate),
}

/** All themes use the same destinations and visibility rules. */
@Composable
internal fun SettingsHome(
    modifier: Modifier,
    scroll: ScrollState,
    accountSummary: String,
    vehicleTitle: String,
    paintName: String?,
    hasGrille: Boolean,
    hasCar: Boolean,
    slideToUnlock: Boolean,
    themeName: String,
    unitSummary: String,
    version: String,
    updateAvailable: Boolean,
    onOpen: (SettingsDestination) -> Unit,
    onSlideToUnlock: (Boolean) -> Unit,
    onAndroidAuto: () -> Unit,
    onVehicleUpdates: (() -> Unit)?,
) {
    StudioPage(modifier, scroll) {
        StudioPageHeader(stringResource(R.string.nav_tab_settings))
        StudioCard(padding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)) {
            StudioNavRow(
                stringResource(R.string.design_account),
                subtitle = accountSummary,
                icon = Icons.Filled.Person,
                iconTint = Brand.accent,
                badgeHighlighted = true,
            ) {
                onOpen(SettingsDestination.Account)
            }
        }

        SettingsGroup(vehicleTitle) {
            var hasRows = false
            if (paintName != null) {
                val label = if (hasGrille) R.string.settings_paint_grille else R.string.settings_vehicle_paint
                SettingsLink(label, Icons.Filled.DirectionsCar, paintName) {
                    onOpen(SettingsDestination.Vehicle)
                }
                hasRows = true
            }
            if (hasCar) {
                if (hasRows) StudioDivider()
                StudioNavRow(stringResource(R.string.settings_shortcuts_widget), icon = Icons.Filled.Widgets) {
                    onOpen(SettingsDestination.Shortcuts)
                }
                hasRows = true
            }
            if (hasRows) StudioDivider()
            val hint = stringResource(R.string.settings_slide_to_unlock_hint)
            StudioSwitchRow(
                stringResource(R.string.settings_slide_to_unlock), slideToUnlock,
                modifier = Modifier.semantics { onClick(label = hint, action = null) },
                icon = Icons.Filled.LockOpen, iconTint = Brand.accent, onCheckedChange = onSlideToUnlock,
            )
            onVehicleUpdates?.let {
                StudioDivider()
                StudioNavRow(stringResource(R.string.settings_vehicle_updates), icon = Icons.Filled.SystemUpdateAlt, onClick = it)
            }
        }

        SettingsGroup(stringResource(R.string.design_preferences)) {
            SettingsLink(R.string.settings_appearance, Icons.Filled.Contrast, themeName) { onOpen(SettingsDestination.Theme) }
            StudioDivider()
            SettingsLink(R.string.settings_units, Icons.Filled.Straighten, unitSummary) { onOpen(SettingsDestination.Units) }
            StudioDivider()
            StudioNavRow(stringResource(R.string.nav_tab_android_auto), icon = Icons.Filled.Cast, onClick = onAndroidAuto)
        }

        SettingsGroup(stringResource(R.string.settings_support)) {
            StudioNavRow(stringResource(R.string.settings_studio_diagnostics), icon = Icons.Filled.Troubleshoot) {
                onOpen(SettingsDestination.Diagnostics)
            }
            StudioDivider()
            SettingsLink(
                R.string.settings_app_updates, Icons.Filled.SystemUpdate,
                if (updateAvailable) stringResource(R.string.settings_update_available) else version,
                highlight = updateAvailable,
            ) { onOpen(SettingsDestination.Updates) }
            StudioDivider()
            StudioNavRow(stringResource(R.string.settings_about_zeekrmate), icon = Icons.Filled.Info) {
                onOpen(SettingsDestination.About)
            }
        }
    }
}

@Composable
private fun SettingsGroup(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        StudioCardTitle(title)
        SettingsRows(content)
    }
}

@Composable
internal fun SettingsRows(content: @Composable ColumnScope.() -> Unit) {
    StudioCard(
        padding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
        spacing = 4.dp,
        content = content,
    )
}

/** Long values fall below the title instead of squeezing it into a narrow column. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SettingsLink(
    title: Int, icon: ImageVector? = null, value: String, highlight: Boolean = false, onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(MaterialTheme.shapes.small)
            .clickable(role = Role.Button, onClick = onClick).padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            if (Brand.isStudio) {
                StudioRowBadge(icon = icon, color = Brand.accent, highlighted = highlight)
            } else {
                Icon(icon, null, tint = Brand.text, modifier = Modifier.size(22.dp))
            }
        }
        FlowRow(
            Modifier.weight(1f), horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(stringResource(title), Modifier.align(Alignment.CenterVertically).padding(end = 8.dp),
                fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Brand.text)
            if (highlight) StudioPill(value, Brand.accent, Modifier.align(Alignment.CenterVertically))
            else Text(value, Modifier.align(Alignment.CenterVertically), fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                color = Brand.muted)
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Brand.faint, modifier = Modifier.size(22.dp))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsDetail(
    modifier: Modifier, title: String, onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier.fillMaxSize().semantics { paneTitle = title }) {
        CenterAlignedTopAppBar(
            title = { Text(title) },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.nav_back))
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = Brand.bg),
            // The parent scaffold has already applied the status bar inset.
            windowInsets = WindowInsets(0, 0, 0, 0),
        )
        StudioPage(Modifier.weight(1f).imePadding(), content = content)
    }
}

@Composable
internal fun SettingsVehiclePreview(model: CarModel, paint: PaintColor, grille: GrilleFinish) {
    val context = LocalContext.current.applicationContext
    val renderKey = model.heroRenderKey(grille)
    var image by remember(model.key) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(renderKey, paint.color, model.renderAsset) {
        image = Hero3dAssets.preview(context, renderKey, paint.color, model.renderAsset)?.asImageBitmap()
    }
    // Reserve the preview space before decoding to avoid moving the pickers under a tap.
    if (model.renderAsset != null || image != null) {
        Box(Modifier.fillMaxWidth().heightIn(max = 240.dp).aspectRatio(1.9f), contentAlignment = Alignment.Center) {
            image?.let { Image(it, contentDescription = model.displayName, modifier = Modifier.fillMaxSize()) }
        }
    }
}

// ----------------------------------------------------------------------------------------------- region

@Composable
internal fun StudioRegionCard(
    codes: List<String>,
    selected: Int,
    name: String,
    verified: Boolean,
    /** The full note about per-region servers and keys. */
    description: String,
    /** Show [description] on the card itself rather than under "Advanced". */
    descriptionAlwaysShown: Boolean,
    showAdvanced: Boolean,
    onToggleAdvanced: () -> Unit,
    hostFields: List<SettingsField>,
    onSelect: (Int) -> Unit,
) {
    StudioCard {
        StudioCardTitle(stringResource(R.string.settings_region), stringResource(R.string.settings_studio_region_hint))
        StudioSegmented(codes, selected, onSelect = onSelect)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(name, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Brand.text, modifier = Modifier.weight(1f))
            StudioPill(
                stringResource(if (verified) R.string.settings_studio_region_verified else R.string.settings_studio_region_experimental),
                if (verified) Brand.good else Brand.energy,
            )
        }
        if (!verified) StudioNote(stringResource(R.string.settings_region_unverified_warn), color = Brand.energy)
        if (descriptionAlwaysShown) Text(description, fontSize = 12.5.sp, color = Brand.muted)
        ExpandRow(stringResource(R.string.settings_advanced_hosts), showAdvanced, onToggleAdvanced)
        if (showAdvanced) {
            if (!descriptionAlwaysShown) Text(description, fontSize = 12.5.sp, color = Brand.muted)
            hostFields.forEach { SettingsTextField(it) }
            Text(stringResource(R.string.settings_region_reset_note), fontSize = 12.5.sp, color = Brand.muted)
        }
    }
}

// ------------------------------------------------------------------------ clean builds: secrets, import

@Composable
internal fun StudioSecretsCard(expanded: Boolean, onToggle: () -> Unit, fields: List<SettingsField>, status: String?, onSave: () -> Unit) {
    StudioCard {
        ExpandRow(stringResource(R.string.settings_app_secrets), expanded, onToggle, hint = stringResource(R.string.settings_app_secrets_desc), heading = true)
        if (expanded) {
            fields.forEach { SettingsTextField(it) }
            StudioButton(stringResource(R.string.settings_save_secrets), Modifier.fillMaxWidth(), onClick = onSave)
        }
        if (status != null) SettingsStatusNote(status)
    }
}

@Composable
internal fun StudioImportExportCard(
    importText: String,
    onImportText: (String) -> Unit,
    includeCredentials: Boolean,
    onIncludeCredentials: (Boolean) -> Unit,
    message: String,
    onImport: () -> Unit,
    onExport: () -> Unit,
) {
    StudioCard {
        StudioCardTitle(stringResource(R.string.settings_import_export))
        StudioTextField(importText, onImportText, stringResource(R.string.settings_import_hint), Modifier.heightIn(min = 112.dp), singleLine = false)
        StudioButton(stringResource(R.string.settings_import_btn), Modifier.fillMaxWidth(), StudioButtonStyle.Tonal, onClick = onImport)
        // The account password and the session tokens stay out of the export unless this is on.
        StudioSwitchRow(stringResource(R.string.settings_export_include_credentials), includeCredentials, onCheckedChange = onIncludeCredentials)
        StudioButton(stringResource(R.string.settings_export_btn), Modifier.fillMaxWidth(), StudioButtonStyle.Outline, onClick = onExport)
        if (message.isNotBlank()) SettingsStatusNote(message)
    }
}

// -------------------------------------------------------------------------------------------- live log

/** The on-device log, inside the diagnostics card: [lines] is the tail that is shown, [count] the size of the whole log. */
@Composable
internal fun StudioLogPanel(count: Int, lines: List<String>, message: String, onShare: () -> Unit, onCopy: () -> Unit, onClear: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).background(Brand.surface2).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(stringResource(R.string.settings_logs_count, count), fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Brand.text)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LogAction(Icons.Filled.Share, stringResource(R.string.settings_log_share), Modifier.weight(1f), onShare)
            LogAction(Icons.Filled.ContentCopy, stringResource(R.string.settings_log_copy), Modifier.weight(1f), onCopy)
            LogAction(Icons.Filled.DeleteOutline, stringResource(R.string.settings_log_clear), Modifier.weight(1f), onClear)
        }
        // The result of the last share or copy, or else how to send a log.
        Text(message.ifBlank { stringResource(R.string.settings_log_share_hint) }, fontSize = 12.sp, color = Brand.muted,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        LogTextArea(lines)
    }
}

/** One of the three log actions: an icon over a label that shrinks to fit a third of the row. */
@Composable
private fun LogAction(icon: ImageVector, label: String, modifier: Modifier, onClick: () -> Unit) {
    Column(
        modifier.heightIn(min = 56.dp).clip(MaterialTheme.shapes.small).background(Brand.surface)
            .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 6.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
    ) {
        Icon(icon, null, tint = Brand.text, modifier = Modifier.size(20.dp))
        AutoSizeText(label, color = Brand.text, maxFontSize = 13.sp, minFontSize = 9.5.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.fillMaxWidth())
    }
}

// ---------------------------------------------------------------------------------------- small pieces

/** The result of an action, shown in the card that caused it; a screen reader announces it when it changes. */
@Composable
internal fun SettingsStatusNote(text: String) {
    StudioNote(text, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
}

/** A row that opens and closes the part of the card under it. [heading] draws the title as a card title. */
@Composable
private fun ExpandRow(title: String, expanded: Boolean, onToggle: () -> Unit, hint: String? = null, heading: Boolean = false) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(MaterialTheme.shapes.small)
            .clickable(role = Role.Button, onClick = onToggle)
            // Lets a screen reader say "expanded" / "collapsed" in its own words.
            .semantics { if (expanded) collapse { onToggle(); true } else expand { onToggle(); true } },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (heading) Text(title, fontFamily = Brand.display, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Brand.text)
            else Text(title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Brand.text)
            if (hint != null) Text(hint, fontSize = 12.5.sp, color = Brand.muted)
        }
        Icon(if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, null, tint = Brand.muted, modifier = Modifier.size(24.dp))
    }
}

/** A host override or a secret as a Studio text field. Secrets are masked and may wrap, as in the Classic layout. */
@Composable
private fun SettingsTextField(f: SettingsField) {
    StudioTextField(
        f.value, f.onChange, f.label, singleLine = !f.secret, isError = f.isError,
        visualTransformation = if (f.secret) PasswordVisualTransformation() else VisualTransformation.None,
        supportingText = f.supportingText,
    )
}
