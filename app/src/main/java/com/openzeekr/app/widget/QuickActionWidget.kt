package com.openzeekr.app.widget

import com.openzeekr.app.util.catchingFailure
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.SystemClock
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import com.openzeekr.app.ui.label
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.LinearProgressIndicator
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.currentState
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.ContentScale
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.openzeekr.app.ui.QuickControl
import com.openzeekr.app.ui.ControlTone
import com.openzeekr.app.ui.ActionSource
import com.openzeekr.app.ui.VehicleShortcut
import com.openzeekr.app.ui.vehicleControls
import com.openzeekr.app.ui.selectedControls
import com.openzeekr.app.ui.setShortcutFridge
import com.openzeekr.app.DepsHolder
import com.openzeekr.app.MainActivity
import com.openzeekr.app.R
import com.openzeekr.app.config.SecretsConfig
import com.openzeekr.app.config.Units
import com.openzeekr.app.ui.refreshShortcutSentry
import com.openzeekr.app.ui.runShortcutCommand
import com.openzeekr.app.remote.CallResult
import com.openzeekr.app.remote.Command
import com.openzeekr.app.ui.CarCatalog
import com.openzeekr.app.ui.Hero3dAssets
import com.openzeekr.app.ui.formatLocationTime
import com.openzeekr.app.ui.heroRenderKey
import com.openzeekr.app.ui.carAddressKey
import com.openzeekr.app.ui.rememberCarAddress
import com.openzeekr.app.ui.theme.Palette
import com.openzeekr.app.ui.theme.ThemeKeys
import com.openzeekr.app.ui.theme.paletteFor
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull
import java.text.NumberFormat
import java.util.Locale

/** The same provider is retained so a widget already on the launcher upgrades in place. */
class QuickActionWidget : GlanceAppWidget() {
    override val stateDefinition = PreferencesGlanceStateDefinition
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val fontScale = context.resources.configuration.fontScale.coerceAtLeast(1f)
        provideContent { VehicleWidget(fontScale) }
    }

    companion object {
        suspend fun refreshAll(context: Context) {
            catchingFailure { QuickActionWidget().updateAll(context) }
        }
    }
}

private val RefreshSentryKey = ActionParameters.Key<Boolean>("widget_refresh_sentry")
private val FridgePowerKey = ActionParameters.Key<Boolean>("widget_fridge_power")
private val CommandKey = ActionParameters.Key<String>("widget_vehicle_command")
private val VehicleKey = ActionParameters.Key<String>("widget_vehicle_selection")
private val LabelKey = ActionParameters.Key<String>("widget_vehicle_command_label")
private val FeedbackKey = stringPreferencesKey("widget_vehicle_feedback")
private val FeedbackVehicleKey = stringPreferencesKey("widget_vehicle_feedback_selection")
private val FeedbackTimeKey = longPreferencesKey("widget_vehicle_feedback_at")
private const val FEEDBACK_MAX_AGE_MS = 8_000L
private const val ERROR_FEEDBACK_MAX_AGE_MS = 15_000L
private val FeedbackLifetimeKey = longPreferencesKey("widget_vehicle_feedback_lifetime")

private class WidgetColors(theme: String) {
    private val light = paletteFor(theme, systemDark = false)
    private val dark = paletteFor(theme, systemDark = true)
    private fun color(get: (Palette) -> Color): ColorProvider {
        val day = get(light)
        val night = get(dark)
        return if (day == night) ColorProvider(day) else androidx.glance.color.ColorProvider(day, night)
    }

    private fun blend(a: Color, b: Color, t: Float) = Color(
        a.red + (b.red - a.red) * t,
        a.green + (b.green - a.green) * t,
        a.blue + (b.blue - a.blue) * t,
        1f,
    )
    private fun tint(get: (Palette) -> Color): ColorProvider =
        color { p -> blend(p.surface, get(p), if (p.dark) 0.18f else 0.12f) }

    val card = color { it.bg }
    val surface = color { it.surface }
    val line = color { it.line }
    val text = color { it.text }
    val muted = color { it.muted }
    val accent = color { it.accent }
    val good = color { it.good }
    val warning = color { it.energy }
    val accentTint = tint { it.accent }
    val goodTint = tint { it.good }
    val warningTint = tint { it.energy }
}

@Composable
private fun VehicleWidget(fontScale: Float) {
    val hostSize = LocalSize.current
    val padding = if (hostSize.width < 160.dp) 8.dp else 12.dp
    val buttonsPerRow = ((hostSize.width - padding * 2 + 4.dp).value / 52).toInt().coerceIn(2, 6)
    val shortHeight = (hostSize.width * 0.455f).coerceIn(136.dp, 178.dp) + 44.dp * (fontScale - 1f)
    // A launcher can assign a tall grid slot even to a short widget. Only use extra height
    // when the user expands a layout that needs a second row of shortcuts.
    val heightLimit = if (hostSize.height >= 230.dp && buttonsPerRow < 6) shortHeight + 54.dp else shortHeight
    val size = DpSize(hostSize.width, minOf(hostSize.height, heightLimit))
    Box(GlanceModifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        VehicleWidgetContent(size, padding, buttonsPerRow, fontScale)
    }
}

@Composable
private fun VehicleWidgetContent(size: DpSize, padding: Dp, buttonsPerRow: Int, fontScale: Float) {
    val context = LocalContext.current
    val deps = (context.applicationContext as? DepsHolder)?.deps
    val cfg = deps?.config?.config?.collectAsState()?.value
    val selection = cfg?.let(WidgetSelection::from)
    val colors = WidgetColors(cfg?.theme ?: ThemeKeys.DEFAULT)
    val prefs = currentState<Preferences>()
    // Preferences provide feedback per widget; the vehicle report and identity are shared by all instances.
    val revision = WidgetVehicle.revision.collectAsState().value
    val report = remember(selection, revision) { selection?.let { WidgetVehicle.report(context, it) } }
    val identity = remember(selection, revision) { selection?.let { WidgetVehicle.identity(context, it) } }
    val feedback = widgetFeedback(prefs, selection)
    val openApp = actionStartActivity<MainActivity>()
    val card = GlanceModifier.fillMaxWidth().height(size.height).background(colors.card).cornerRadius(24.dp)

    if (cfg == null || selection == null) {
        Column(card.clickable(openApp).padding(padding), verticalAlignment = Alignment.CenterVertically) {
            Text(context.getString(R.string.app_name), style = TextStyle(color = colors.text, fontWeight = FontWeight.Bold, fontSize = 14.sp))
            Text(context.getString(R.string.widget_status_sign_in), maxLines = 2, style = TextStyle(color = colors.muted, fontSize = 12.sp))
        }
        return
    }

    val shortcuts = selectedControls(cfg, vehicleControls(context, selection, report, cfg.slideToUnlock))
    val stacked = size.height >= 136.dp || (size.width >= 224.dp && size.height >= 102.dp)
    val rich = stacked && size.width >= 204.dp
    val visible = shortcuts.take(buttonsPerRow)
    val remaining = if (size.height >= 190.dp) shortcuts.drop(buttonsPerRow).take(buttonsPerRow) else emptyList()
    val headerSpace = size.height - if (remaining.isNotEmpty()) 54.dp else 0.dp
    val shortHeader = headerSpace < 130.dp
    val denseHeader = headerSpace < 116.dp
    val showProgress = headerSpace >= 144.dp && (rich || feedback == null)
    val battery = report?.battery?.let { NumberFormat.getPercentInstance().format(it / 100.0) }
        ?: context.getString(R.string.vehicle_dash)
    val name = cfg.carNickname.ifBlank { identity?.let { CarCatalog.findModel(it.model, null, null)?.displayName } ?: context.getString(R.string.app_name) }
    val range = report?.rangeKm?.let { Units.distance(it, cfg.distanceUnit) }
    val charging = report?.charging == true
    val chargeStatus = context.getString(R.string.vehicle_charging).takeIf { charging }
    val updated = report?.reportedAt?.let {
        context.getString(R.string.location_updated_fmt, formatLocationTime(context, it))
    } ?: report?.checkedAt?.let {
        context.getString(R.string.vehicle_status_checked_at, formatLocationTime(context, it))
    }

    if (!stacked) {
        val capacity = ((size.width - padding * 2 - 58.dp).value / 44).toInt().coerceIn(1, 4)
        val shown = shortcuts.take(capacity)
        Row(card.padding(horizontal = padding, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(GlanceModifier.defaultWeight().fillMaxHeight().clickable(openApp), verticalAlignment = Alignment.CenterVertically) {
                Text(battery, maxLines = 1, style = TextStyle(color = colors.text, fontWeight = FontWeight.Bold,
                    fontSize = if (size.width < 160.dp) 18.sp else 22.sp))
                if (size.width >= 184.dp) Text(feedback ?: range ?: name, maxLines = 1,
                    style = TextStyle(color = colors.muted, fontSize = 10.sp))
            }
            if (size.width >= 124.dp) Spacer(GlanceModifier.width(8.dp))
            val dockWidth = 42.dp * shown.size + 2.dp * (shown.size - 1).coerceAtLeast(0) + 6.dp
            Box(GlanceModifier.width(dockWidth).height(48.dp), contentAlignment = Alignment.Center) {
                Box(GlanceModifier.fillMaxWidth().height(42.dp).background(colors.surface).cornerRadius(16.dp)) {}
                Row(
                    GlanceModifier.fillMaxWidth().height(48.dp).padding(horizontal = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    shown.forEachIndexed { index, shortcut ->
                        if (index > 0) Spacer(GlanceModifier.width(2.dp))
                        ShortcutButton(shortcut, colors, selection, GlanceModifier.width(42.dp))
                    }
                }
            }
        }
        return
    }

    val fix = report?.position?.takeIf { rich }
    val position = fix?.coordinates
    val addressKey = position?.let { carAddressKey(it, Locale.getDefault()) }
    val savedAddress = report?.address?.takeIf { report.addressKey == addressKey }
    val address = savedAddress ?: rememberCarAddress(context, position, allowLookup = report?.moving != true)
    LaunchedEffect(selection, addressKey, address) {
        if (address != null && addressKey != null && savedAddress == null) {
            WidgetVehicle.rememberAddress(context, selection, addressKey, address)
        }
    }
    val location = position?.let { (lat, lng) ->
        val label = address ?: context.getString(R.string.location_coords_fmt,
            String.format(Locale.US, "%.4f", lat), String.format(Locale.US, "%.4f", lng))
        when {
            fix.lastKnown && report.positionAt != null -> context.getString(
                R.string.widget_location_aged,
                android.text.format.DateUtils.getRelativeTimeSpanString(report.positionAt, System.currentTimeMillis(),
                    android.text.format.DateUtils.MINUTE_IN_MILLIS, android.text.format.DateUtils.FORMAT_ABBREV_RELATIVE),
                label,
            )
            fix.lastKnown -> context.getString(R.string.widget_location_last_known, label)
            fix.approximate -> context.getString(R.string.location_near_fmt, label)
            else -> label
        }
    }
    val subtitle = location ?: (if (rich) report?.locationIssue?.let { context.getString(it.label) } else null) ?: chargeStatus ?: when {
        updated == null -> context.getString(R.string.widget_waiting_for_status)
        rich -> context.getString(R.string.map_location_unavailable)
        else -> updated
    }
    val caption = chargeStatus?.takeIf { location != null } ?: updated
    // Reserve a full tap target while retaining space for the range and the car.
    val showRefresh = rich && headerSpace >= 120.dp && size.width >= 282.dp
    val captionSize = if (denseHeader) 10.sp else 11.sp

    val topPadding = when { denseHeader -> 2.dp; shortHeader || rich -> 4.dp; else -> 8.dp }
    // ShortcutRow is 48dp tall for full touch targets around its 42dp visual dock (+3dp top/bottom),
    // so 7dp bottom padding keeps the exact 10dp visual margin between the dock and widget edge.
    Column(card.padding(start = padding, end = padding, top = topPadding, bottom = if (denseHeader) 3.dp else 7.dp)) {
        Row(GlanceModifier.fillMaxWidth().defaultWeight(), verticalAlignment = Alignment.CenterVertically) {
            Column(GlanceModifier.defaultWeight().clickable(openApp), verticalAlignment = Alignment.CenterVertically) {
                Text(name, maxLines = 1, style = TextStyle(color = colors.text, fontWeight = FontWeight.Medium,
                    fontSize = if (shortHeader) 11.sp else 12.sp))
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(battery, maxLines = 1, style = TextStyle(color = colors.text, fontWeight = FontWeight.Bold,
                        fontSize = when { denseHeader -> 18.sp; shortHeader -> 20.sp; else -> 28.sp }))
                    if (range != null && size.width >= 205.dp) {
                        Spacer(GlanceModifier.width(6.dp))
                        Text(range, maxLines = 1, modifier = GlanceModifier.padding(bottom = if (shortHeader) 2.dp else 4.dp),
                            style = TextStyle(color = colors.muted, fontSize = 11.sp))
                    }
                }
                if (report?.battery != null && showProgress) {
                    LinearProgressIndicator(
                        progress = report.battery / 100f, modifier = GlanceModifier.width(92.dp).height(3.dp).cornerRadius(2.dp),
                        color = if (report.charging) colors.good else colors.accent, backgroundColor = colors.line,
                    )
                    Spacer(GlanceModifier.height(4.dp))
                }
                if (subtitle != null) Row(verticalAlignment = Alignment.CenterVertically) {
                    if (location != null) {
                        Image(
                            ImageProvider(R.drawable.ic_widget_location),
                            context.getString(R.string.map_cd_car_location),
                            modifier = GlanceModifier.size(11.dp), colorFilter = ColorFilter.tint(colors.muted),
                        )
                        Spacer(GlanceModifier.width(4.dp))
                    }
                    Text(subtitle, maxLines = 1, style = TextStyle(
                        color = if (location == null && charging) colors.good else colors.muted,
                        fontSize = captionSize,
                    ))
                }
            }
            if (rich && (identity != null || showRefresh)) {
                val refreshWidth = if (showRefresh) 48.dp else 0.dp
                val halfWidth = (size.width - padding * 2 - refreshWidth) / 2
                val artworkWidth = when {
                    identity == null -> 0.dp
                    showRefresh && size.width < 340.dp -> minOf(halfWidth, (halfWidth * 2 - 124.dp * fontScale).coerceAtLeast(60.dp))
                    else -> halfWidth
                }
                Row(GlanceModifier.width(artworkWidth + refreshWidth).fillMaxHeight(), verticalAlignment = Alignment.CenterVertically) {
                    val roofInset = when { denseHeader -> 6.dp; shortHeader -> 10.dp; else -> 16.dp }
                    val floorInset = if (denseHeader) 2.dp else 6.dp
                    val noseInset = if (shortHeader) 8.dp else 12.dp
                    val tailInset = if (showRefresh) 4.dp else 6.dp
                    if (identity != null) {
                        Box(
                            GlanceModifier.defaultWeight().fillMaxHeight().clickable(openApp)
                                .padding(start = noseInset, end = tailInset, top = roofInset, bottom = floorInset),
                            contentAlignment = Alignment.Center,
                        ) { VehicleArtwork(cfg, selection, identity) }
                    }
                    if (showRefresh) {
                        Image(
                            ImageProvider(R.drawable.ic_widget_refresh), context.getString(R.string.widget_refresh),
                            modifier = GlanceModifier.size(48.dp).clickable(refreshAction(selection)).padding(13.dp),
                            colorFilter = ColorFilter.tint(colors.muted),
                        )
                    }
                }
            }
        }
        if (rich) {
            // Both states occupy one caption line, leaving the same height for the car.
            Row(GlanceModifier.fillMaxWidth().clickable(openApp)) {
                Text(feedback.orEmpty(), modifier = GlanceModifier.defaultWeight(), maxLines = 1,
                    style = TextStyle(color = colors.text, fontSize = captionSize))
                if (caption != null && (feedback == null || size.width >= 360.dp)) {
                    Text(caption, maxLines = 1, style = TextStyle(
                        color = if (caption == chargeStatus) colors.good else colors.muted,
                        fontSize = captionSize, textAlign = TextAlign.End,
                    ))
                }
            }
        } else if (feedback != null) {
            Text(feedback, modifier = GlanceModifier.fillMaxWidth().padding(bottom = 3.dp), maxLines = 1,
                style = TextStyle(color = colors.text, fontSize = 11.sp))
        }
        ShortcutRow(visible, colors, selection)
        if (remaining.isNotEmpty()) {
            Spacer(GlanceModifier.height(6.dp))
            ShortcutRow(remaining, colors, selection)
        }
    }
}

@Composable
private fun VehicleArtwork(cfg: SecretsConfig, selection: WidgetSelection, identity: WidgetIdentity) {
    val context = LocalContext.current
    val model = CarCatalog.findModel(identity.model, null, null) ?: return
    val grille = cfg.vehicleGrilleOverrides[cfg.vin] ?: identity.grille
    val render = model.heroRenderKey(grille)
    val paint = WidgetVehicle.artworkColor(cfg, identity)
    key(selection, render, paint) {
        val bitmap = produceState<Bitmap?>(null) {
            value = Hero3dAssets.thumbnail(context, render, paint, model.renderAsset)
        }.value
        if (bitmap != null) Image(
            ImageProvider(bitmap), contentDescription = null,
            modifier = GlanceModifier.fillMaxSize(), contentScale = ContentScale.Fit,
        )
    }
}

@Composable
private fun ShortcutRow(shortcuts: List<QuickControl>, colors: WidgetColors, selection: WidgetSelection) {
    Box(GlanceModifier.fillMaxWidth().height(48.dp), contentAlignment = Alignment.Center) {
        Box(GlanceModifier.fillMaxWidth().height(42.dp).background(colors.surface).cornerRadius(16.dp)) {}
        Row(
            GlanceModifier.fillMaxWidth().height(48.dp).padding(horizontal = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            shortcuts.forEachIndexed { index, shortcut ->
                Row(GlanceModifier.defaultWeight(), verticalAlignment = Alignment.CenterVertically) {
                    if (index > 0) Spacer(GlanceModifier.width(2.dp))
                    ShortcutButton(shortcut, colors, selection, GlanceModifier.defaultWeight())
                }
            }
        }
    }
}

@Composable
private fun ShortcutButton(shortcut: QuickControl, colors: WidgetColors, selection: WidgetSelection, modifier: GlanceModifier) {
    val context = LocalContext.current
    val action = when {
        shortcut.id == VehicleShortcut.SENTRY && shortcut.active == null ->
            actionRunCallback<WidgetRefreshCallback>(actionParametersOf(VehicleKey to selection.key, RefreshSentryKey to true))
        shortcut.opensSheet -> actionStartActivity(
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(MainActivity.EXTRA_SHORTCUT_SELECTION, selection.key)
                .putExtra(MainActivity.EXTRA_SHORTCUT_NAME, shortcut.id.name),
        )
        shortcut.id == VehicleShortcut.FRIDGE && shortcut.active != null ->
            actionRunCallback<CommandActionCallback>(actionParametersOf(
                FridgePowerKey to !shortcut.active, VehicleKey to selection.key, LabelKey to shortcut.actionLabel,
            ))
        shortcut.id == VehicleShortcut.FIND -> actionStartActivity(
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(MainActivity.EXTRA_FIND_CAR_SELECTION, selection.key),
        )
        shortcut.command != null -> actionRunCallback<CommandActionCallback>(actionParametersOf(
            CommandKey to shortcut.command.name, VehicleKey to selection.key, LabelKey to shortcut.actionLabel,
        ))
        else -> refreshAction(selection)
    }
    val description = if (shortcut.state == shortcut.actionLabel) {
        shortcut.actionLabel
    } else {
        context.getString(R.string.widget_shortcut_description, shortcut.state, shortcut.actionLabel)
    }
    val bg = when (shortcut.tone) {
        ControlTone.ACTIVE -> colors.accentTint
        ControlTone.GOOD -> colors.goodTint
        ControlTone.WARNING -> colors.warningTint
        ControlTone.IDLE -> null
    }
    val tint = when (shortcut.tone) {
        ControlTone.ACTIVE -> colors.accent
        ControlTone.GOOD -> colors.good
        ControlTone.WARNING -> colors.warning
        ControlTone.IDLE -> colors.text
    }
    val pill = GlanceModifier.fillMaxWidth().height(36.dp).cornerRadius(13.dp)
    Box(
        modifier.height(48.dp).clickable(action),
        contentAlignment = Alignment.Center,
    ) {
        Box(if (bg != null) pill.background(bg) else pill, contentAlignment = Alignment.Center) {
            Image(
                ImageProvider(shortcut.icon), description,
                modifier = GlanceModifier.size(20.dp), colorFilter = ColorFilter.tint(tint),
            )
        }
    }
}

private fun refreshAction(selection: WidgetSelection): Action =
    actionRunCallback<WidgetRefreshCallback>(actionParametersOf(VehicleKey to selection.key))

class WidgetRefreshCallback : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val deps = (context.applicationContext as? DepsHolder)?.deps ?: return
        val selection = WidgetSelection.from(deps.config.current()) ?: return
        if (selection.key != parameters[VehicleKey]) return
        updateFeedback(context, glanceId, selection, context.getString(R.string.widget_refreshing))
        val message = if (parameters[RefreshSentryKey] == true) {
            when (val result = withTimeoutOrNull(8_000L) { refreshShortcutSentry(context, deps, selection) }) {
                is CallResult.Ok -> context.getString(result.value)
                is CallResult.Err -> result.message
                null -> context.getString(R.string.sec_refresh_sentry)
            }
        } else {
            val result = WidgetVehicle.refresh(context, deps, selection)
            when (result) {
                WidgetRefreshResult.UPDATED -> ""
                WidgetRefreshResult.LOCATION_PENDING -> context.getString(R.string.widget_retrying_location)
                else -> context.getString(R.string.widget_refresh_failed)
            }
        }
        if (WidgetSelection.from(deps.config.current()) != selection) return
        updateFeedback(context, glanceId, selection, message, lifetimeMs = ERROR_FEEDBACK_MAX_AGE_MS)
        if (parameters[RefreshSentryKey] == true) QuickActionWidget.refreshAll(context)
    }
}

class CommandActionCallback : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val deps = (context.applicationContext as? DepsHolder)?.deps ?: return
        val selection = WidgetSelection.from(deps.config.current())
        // RemoteViews can outlive a login or vehicle change. Only act on the car shown by the old view.
        if (selection == null || selection.key != parameters[VehicleKey]) {
            QuickActionWidget.refreshAll(context)
            return
        }
        if (parameters[CommandKey] == Command.FLASH_HORN.name) {
            QuickActionWidget().update(context, glanceId)
            return
        }
        val cmd = allowedCommands.firstOrNull { it.name == parameters[CommandKey] }
        if (cmd == Command.UNLOCK && (deps.config.current().slideToUnlock || WidgetVehicle.report(context, selection)?.locked != true)) {
            QuickActionWidget.refreshAll(context)
            return
        }
        val fridgeOn = parameters[FridgePowerKey]
        if (cmd == null && fridgeOn == null) return
        if (!sending.tryLock()) return
        val timeout = if (fridgeOn != null) 24_000L else COMMAND_TIMEOUT_MS
        try {
            val label = parameters[LabelKey] ?: cmd?.title ?: context.getString(R.string.vehicle_fridge)
            updateFeedback(
                context, glanceId, selection, context.getString(R.string.vehicle_cmd_progress, label),
                lifetimeMs = timeout,
            )
            val deadline = SystemClock.elapsedRealtime() + timeout
            val result = withTimeoutOrNull(timeout) {
                if (cmd != null) runShortcutCommand(context, deps, selection, cmd, source = ActionSource.WIDGET)
                else setShortcutFridge(context, deps, selection, requireNotNull(fridgeOn), source = ActionSource.WIDGET)
            } ?: CallResult.Ok(R.string.result_unconfirmed)
            if (WidgetSelection.from(deps.config.current()) != selection) return
            val message = when (result) {
                is CallResult.Ok -> context.getString(result.value)
                is CallResult.Err -> result.message
            }
            updateFeedback(
                context, glanceId, selection, message,
                lifetimeMs = if (result is CallResult.Err) ERROR_FEEDBACK_MAX_AGE_MS else FEEDBACK_MAX_AGE_MS,
            )
            if (result is CallResult.Ok) {
                if (result.value == R.string.result_unconfirmed || cmd == Command.SENTINEL_ON || cmd == Command.SENTINEL_OFF) {
                    WidgetVehicle.enqueue(context, delayMs = 4_000, forSelection = selection)
                }
                WidgetVehicle.refresh(context, deps, selection, timeout = (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0))
                QuickActionWidget.refreshAll(context)
            }
        } finally {
            sending.unlock()
        }
    }

    private companion object {
        private const val COMMAND_TIMEOUT_MS = 21_000L
        private val sending = Mutex()
        private val allowedCommands = listOf(
            Command.LOCK, Command.UNLOCK, Command.AC_ON, Command.AC_OFF,
            Command.CHARGE_LID_OPEN, Command.CHARGE_LID_CLOSE, Command.SENTINEL_ON, Command.SENTINEL_OFF,
        )
    }
}

@Composable
private fun widgetFeedback(prefs: Preferences, selection: WidgetSelection?): String? {
    if (selection == null || prefs[FeedbackVehicleKey] != selection.key) return null
    val message = prefs[FeedbackKey]?.takeIf { it.isNotBlank() } ?: return null
    val sentAt = prefs[FeedbackTimeKey] ?: return null
    val lifetime = prefs[FeedbackLifetimeKey] ?: FEEDBACK_MAX_AGE_MS
    return key(sentAt, lifetime, message) {
        // An already-rendered RemoteView only changes when Glance sends a new one.
        val remaining = (lifetime - (System.currentTimeMillis() - sentAt)).coerceIn(0, lifetime)
        val visible by produceState(remaining > 0) {
            if (remaining > 0) delay(remaining)
            value = false
        }
        message.takeIf { visible }
    }
}

private suspend fun updateFeedback(
    context: Context,
    id: GlanceId,
    selection: WidgetSelection,
    message: String,
    lifetimeMs: Long = FEEDBACK_MAX_AGE_MS,
) {
    val stamp = System.currentTimeMillis()
    updateAppWidgetState(context, id) { prefs ->
        prefs[FeedbackKey] = message
        prefs[FeedbackVehicleKey] = selection.key
        prefs[FeedbackTimeKey] = stamp
        prefs[FeedbackLifetimeKey] = lifetimeMs
    }
    // The launcher retains the last RemoteViews even if Glance stops the composition.
    // Schedule a local redraw only, never a network refresh. An older timer cannot clear
    // a newer command's result because the render checks that result's own timestamp.
    if (message.isNotBlank()) {
        val widgetId = androidx.glance.appwidget.GlanceAppWidgetManager(context).getAppWidgetId(id)
        val request = androidx.work.OneTimeWorkRequestBuilder<WidgetFeedbackExpiryWorker>()
            .setInputData(androidx.work.workDataOf("widget_id" to widgetId))
            .setInitialDelay(lifetimeMs, java.util.concurrent.TimeUnit.MILLISECONDS).build()
        androidx.work.WorkManager.getInstance(context).enqueueUniqueWork(
            "widget_feedback_$widgetId", androidx.work.ExistingWorkPolicy.REPLACE, request)
    }
    QuickActionWidget().update(context, id)
}

class WidgetFeedbackExpiryWorker(context: Context, params: androidx.work.WorkerParameters) :
    androidx.work.CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val target = inputData.getInt("widget_id", -1)
        val manager = androidx.glance.appwidget.GlanceAppWidgetManager(applicationContext)
        val id = manager.getGlanceIds(QuickActionWidget::class.java)
            .firstOrNull { manager.getAppWidgetId(it) == target } ?: return Result.success()
        QuickActionWidget().update(applicationContext, id)
        return Result.success()
    }
}

class QuickActionWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = QuickActionWidget()

    override fun onUpdate(context: Context, manager: AppWidgetManager, appWidgetIds: IntArray) {
        super.onUpdate(context, manager, appWidgetIds)
        WidgetVehicle.enqueue(context)
    }
}
