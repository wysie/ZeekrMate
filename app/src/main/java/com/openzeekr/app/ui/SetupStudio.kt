package com.openzeekr.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.BluetoothConnected
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.VpnKey
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openzeekr.app.R
import com.openzeekr.app.config.PassiveEntryMode
import com.openzeekr.app.ble.CalibrationTestController
import com.openzeekr.app.ble.DkProvisioning
import com.openzeekr.app.ble.ProximityController
import com.openzeekr.app.ui.theme.Brand
import kotlin.math.cos
import kotlin.math.sin

/*
 * The Key tab in the Studio look: the key and its state first, the link to the car, then passive entry (the
 * mode selector, optional phone calibration and distance controls, exclusion zones) and the lock-screen
 * shortcut.
 *
 * It is layout only. SetupScreen owns the state, the permission flow, the dialogs and every command for both
 * looks and hands them in through [StudioKeyState] and [StudioKeyActions], so the two can never drift apart in
 * what they do.
 */

/** The Bluetooth link to the car, as the page shows it. */
internal enum class StudioKeyLink { CONNECTED, CONNECTING, ERROR, OFF }

/** Everything the Studio Key page draws, already resolved by SetupScreen. */
internal class StudioKeyState(
    /** A key is provisioned on this phone. */
    val ready: Boolean,
    /** Provisioning is running right now. */
    val busy: Boolean,
    val owner: Boolean,
    val step: DkProvisioning.Step,
    /** Progress or error text from the provisioning code (English), or null. */
    val provMessage: String?,
    /** "Offline lock / unlock", with the end of the key id when there is one. */
    val keyLine: String,
    val link: StudioKeyLink,
    /** The link state as a ready sentence ("Connected - ready at the car", "Error: ..."). */
    val linkText: String,
    val calibrated: Boolean,
    val calibNear: Int,
    val calibFar: Int,
    val mode: PassiveEntryMode,
    val autoUnlock: Boolean,
    val autoLock: Boolean,
    /** The chosen distance presets, as their keys in [PROXIMITY_DISTANCES]. */
    val unlockDistance: String,
    val unlockDistanceHint: String,
    val lockDistance: String,
    /** The phone has a PIN, pattern or password: the lock-screen shortcut may be switched on. */
    val deviceSecure: Boolean,
    val shortcutOn: Boolean,
    val liveRssi: Int? = null,
    val liveDistanceM: Double? = null,
    val liveZone: ProximityController.Zone = ProximityController.Zone.UNKNOWN,
    val unlockThresholdDbm: Int = -65,
    val lockThresholdDbm: Int = -80,
    val insideExclusion: Boolean = false,
    val calibDirect: Boolean = false,
    val hasCarCalibTable: Boolean = false,
    val lockDistanceHint: String = "",
)

internal class StudioKeyActions(
    /** Set up the key, or set it up again. */
    val onProvision: () -> Unit,
    /** Ask before removing the key. */
    val onRemove: () -> Unit,
    /** Connect, or disconnect / stop connecting. */
    val onToggleLink: () -> Unit,
    /** Open the 2-step Phone calibration walk (connects first when there is no session yet). */
    val onCalibrate: () -> Unit,
    val onResetCalibration: () -> Unit,
    val onAutoUnlock: (Boolean) -> Unit,
    val onAutoLock: (Boolean) -> Unit,
    val onUnlockDistance: (String) -> Unit,
    val onLockDistance: (String) -> Unit,
    val onShortcut: (Boolean) -> Unit,
    val onShareToWatch: (() -> Unit)? = null,
    /** Open the 4-step Car-side distance calibration walk (0x0190–0x0194). */
    val onCalibrateCar: () -> Unit = {},
    val onReplayCarCalib: () -> Unit = {},
    /** Nudge active unlock / lock thresholds in dB (+1 = closer, -1 = further). */
    val onNudgeUnlock: (Int) -> Unit = {},
    val onNudgeLock: (Int) -> Unit = {},
)

/**
 * @param zones link to the saved locations shared with Security.
 * @param modeSelector shared selection and explicit car-control setup.
 */
@Composable
internal fun StudioKeyPage(
    s: StudioKeyState,
    a: StudioKeyActions,
    zones: @Composable () -> Unit,
    modeSelector: @Composable () -> Unit,
) {
    StudioPage {
        KeyStatusPill(s)

        if (s.ready && !s.busy) KeyActiveAndLinkCard(s, a) else KeyProvisionCard(s, a)

        StudioGroupLabel(stringResource(R.string.setup_passive_entry))
        StudioCard { modeSelector() }
        if (s.mode == PassiveEntryMode.PHONE) {
            KeyPassiveCard(s, a)
            StudioCard {
                KeyDistanceStepper(
                    icon = Icons.Filled.LockOpen,
                    title = stringResource(R.string.setup_toggle_approach_title),
                    subtitle = stringResource(R.string.setup_toggle_approach_sub),
                    checked = s.autoUnlock,
                    onChecked = a.onAutoUnlock,
                    thresholdDbm = s.unlockThresholdDbm,
                    canCloser = s.unlockThresholdDbm < com.openzeekr.app.config.SecretsConfig.MAX_UNLOCK_RSSI,
                    canFurther = s.unlockThresholdDbm > com.openzeekr.app.config.SecretsConfig.MIN_UNLOCK_RSSI,
                    hint = stringResource(R.string.setup_distance_unlock_hint),
                    onNudge = a.onNudgeUnlock,
                )
                StudioDivider()
                KeyDistanceStepper(
                    icon = Icons.Filled.Lock,
                    title = stringResource(R.string.setup_toggle_walkaway_title),
                    subtitle = stringResource(R.string.setup_toggle_walkaway_sub),
                    checked = s.autoLock,
                    onChecked = a.onAutoLock,
                    thresholdDbm = s.lockThresholdDbm,
                    canCloser = s.lockThresholdDbm < s.unlockThresholdDbm - com.openzeekr.app.config.SecretsConfig.LOCK_RSSI_GAP_DB,
                    canFurther = s.lockThresholdDbm > com.openzeekr.app.config.SecretsConfig.MIN_LOCK_RSSI,
                    hint = stringResource(R.string.setup_distance_lock_hint),
                    onNudge = a.onNudgeLock,
                )
            }
        } else if (s.mode == PassiveEntryMode.CAR) {
            KeyCarCalibrationCard(s, a)
        }
        StudioCard { zones() }

        StudioGroupLabel(stringResource(R.string.setup_force_unlock))
        KeyShortcutCard(s, a)
    }
}

// ------------------------------------------------------------------------------------------ the key

@Composable
private fun KeyStatusPill(s: StudioKeyState) {
    val (text, color) = when {
        s.busy -> R.string.setup_provisioning to Brand.accent
        !s.ready -> R.string.setup_studio_pill_not_set_up to Brand.muted
        s.link == StudioKeyLink.CONNECTED -> R.string.setup_studio_pill_connected to Brand.good
        s.link == StudioKeyLink.CONNECTING -> R.string.setup_status_connecting to Brand.accent
        s.link == StudioKeyLink.ERROR -> R.string.setup_status_error_generic to Brand.crit
        else -> R.string.setup_studio_pill_active to Brand.good
    }
    StudioPill(stringResource(text), color)
}

/** The key symbol, a headline and a quiet line: the top of the lead card. [on] = a key exists (green). */
@Composable
private fun KeyLead(title: String, line: String, on: Boolean) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        StudioIconDot(Icons.Filled.VpnKey, tint = if (on) Brand.good else null, size = 48.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, fontFamily = Brand.display, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = Brand.text)
            Text(line, fontSize = 12.5.sp, color = Brand.muted)
        }
    }
}

/** Two buttons side by side that stay the same height when one label wraps. */
@Composable
private fun KeyButtonPair(content: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp), content = content)
}

@Composable
private fun KeyActiveAndLinkCard(s: StudioKeyState, a: StudioKeyActions) {
    val color = when (s.link) {
        StudioKeyLink.CONNECTED -> Brand.good
        StudioKeyLink.CONNECTING -> Brand.accent
        StudioKeyLink.ERROR -> Brand.crit
        StudioKeyLink.OFF -> Brand.muted
    }
    StudioCard {
        KeyLead(stringResource(R.string.setup_key_active), s.keyLine, on = true)
        KeyButtonPair {
            StudioButton(stringResource(R.string.setup_reprovision), Modifier.weight(1f).fillMaxHeight(), StudioButtonStyle.Tonal, onClick = a.onProvision)
            StudioButton(stringResource(R.string.setup_remove_key_btn), Modifier.weight(1f).fillMaxHeight(), StudioButtonStyle.Danger, onClick = a.onRemove)
        }
        a.onShareToWatch?.let { share ->
            StudioButton(stringResource(com.openzeekr.core.R.string.share_watch_key),
                Modifier.fillMaxWidth(), StudioButtonStyle.Tonal, onClick = share)
        }
        StudioDivider()
        KeyProximityRadar(s)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            when (s.link) {
                StudioKeyLink.CONNECTED -> StudioIconDot(Icons.Filled.BluetoothConnected, tint = Brand.good)
                StudioKeyLink.CONNECTING -> Box(Modifier.size(40.dp).clip(CircleShape).background(Brand.surface2), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(18.dp), color = Brand.accent, strokeWidth = 2.dp)
                }
                StudioKeyLink.ERROR -> StudioIconDot(Icons.Filled.Warning, tint = Brand.crit)
                StudioKeyLink.OFF -> StudioIconDot(Icons.Filled.Bluetooth)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(stringResource(R.string.setup_at_the_car), fontFamily = Brand.display, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Brand.text)
                Text(s.linkText, fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = color)
            }
        }
        // Connect is the thing to do here until the link is up; after that the button steps back.
        val idle = s.link == StudioKeyLink.OFF || s.link == StudioKeyLink.ERROR
        StudioButton(
            stringResource(when (s.link) {
                StudioKeyLink.CONNECTED -> R.string.setup_cd_disconnect
                StudioKeyLink.CONNECTING -> R.string.setup_cancel
                else -> R.string.setup_cd_connect
            }),
            Modifier.fillMaxWidth(), if (idle) StudioButtonStyle.Primary else StudioButtonStyle.Tonal,
            icon = if (idle) Icons.Filled.Bluetooth else null, onClick = a.onToggleLink,
        )
    }
}

/**
 * Live BLE proximity radar: plots the phone's smoothed RSSI against the active unlock (inner green ring)
 * and walk-away lock (outer amber ring) thresholds. Works on every Zeekr model.
 */
@Composable
private fun KeyProximityRadar(s: StudioKeyState) {
    val connected = s.link == StudioKeyLink.CONNECTED
    val liveRssi = s.liveRssi
    val signalColor by animateColorAsState(
        when {
            !connected -> Brand.muted
            liveRssi != null && liveRssi >= s.unlockThresholdDbm -> Brand.good
            liveRssi != null && liveRssi <= s.lockThresholdDbm -> Brand.energy
            else -> Brand.accent
        },
        tween(400),
        label = "radarSignalColor",
    )
    // Map RSSI into a normalized radial fraction:
    // 0.24 = at the car, 0.48 = unlock threshold ring, 0.80 = walk-away lock ring, 0.94 = beyond far.
    val targetRadiusFraction = when {
        !connected || liveRssi == null -> 0.64f
        else -> {
            val unlock = s.unlockThresholdDbm.toFloat()
            val lock = s.lockThresholdDbm.toFloat().coerceAtMost(unlock - 4f)
            val span = (unlock - lock).coerceAtLeast(4f)
            when {
                liveRssi >= unlock -> {
                    val closer = ((liveRssi - unlock) / 20f).coerceIn(0f, 1f)
                    0.46f - closer * 0.22f
                }
                liveRssi >= lock -> {
                    val t = ((unlock - liveRssi) / span).coerceIn(0f, 1f)
                    0.48f + t * 0.32f
                }
                else -> {
                    val further = ((lock - liveRssi) / 18f).coerceIn(0f, 1f)
                    0.82f + further * 0.12f
                }
            }
        }
    }
    val dotRadiusFraction by animateFloatAsState(targetRadiusFraction, tween(450), label = "radarDotRadius")
    val pulseLoop = if (connected || s.link == StudioKeyLink.CONNECTING) rememberInfiniteTransition(label = "radarPulse") else null
    val pulse = pulseLoop?.animateFloat(
        initialValue = 0.22f,
        targetValue = 0.92f,
        animationSpec = infiniteRepeatable(tween(2400, easing = LinearEasing), RepeatMode.Restart),
        label = "radarWave",
    )

    val stageShape = RoundedCornerShape(16.dp)
    val stageBg = if (Brand.isDark) Brand.bg.copy(alpha = 0.65f) else Brand.surface2.copy(alpha = 0.65f)
    val unlockRing = Brand.good
    val lockRing = Brand.energy
    val trackRing = Brand.line
    val hubBg = if (connected) Brand.tint(signalColor) else Brand.surface2
    val hubEdge = if (connected) signalColor.copy(alpha = 0.55f) else Brand.line

    Column(
        Modifier.fillMaxWidth()
            .clip(stageShape)
            .background(stageBg)
            .border(1.dp, Brand.line.copy(alpha = 0.6f), stageShape)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.fillMaxWidth().height(156.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                val cx = size.width / 2f
                val cy = size.height / 2f
                val maxR = minOf(size.width, size.height) * 0.47f
                if (maxR <= 0f) return@Canvas

                // Soft ambient center glow
                drawCircle(
                    brush = Brush.radialGradient(
                        0f to signalColor.copy(alpha = if (connected) 0.16f else 0.05f),
                        0.65f to signalColor.copy(alpha = if (connected) 0.04f else 0f),
                        1f to Color.Transparent,
                        center = Offset(cx, cy),
                        radius = maxR,
                    ),
                    radius = maxR,
                    center = Offset(cx, cy),
                )

                // Expanding subtle radar wave while connected/connecting
                pulse?.value?.let { p ->
                    val waveAlpha = (1f - p).coerceIn(0f, 1f) * 0.24f
                    drawCircle(
                        color = signalColor.copy(alpha = waveAlpha),
                        radius = maxR * p,
                        center = Offset(cx, cy),
                        style = Stroke(1.5.dp.toPx()),
                    )
                }

                // Outer decorative boundary
                drawCircle(
                    color = trackRing.copy(alpha = 0.45f),
                    radius = maxR,
                    center = Offset(cx, cy),
                    style = Stroke(1.dp.toPx()),
                )

                // Walk-away lock threshold ring (amber dashed)
                val lockDash = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx()))
                drawCircle(
                    color = lockRing.copy(alpha = if (connected) 0.55f else 0.30f),
                    radius = maxR * 0.80f,
                    center = Offset(cx, cy),
                    style = Stroke(1.2.dp.toPx(), pathEffect = lockDash),
                )

                // Approach unlock threshold ring (green dashed)
                val unlockDash = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()))
                drawCircle(
                    color = unlockRing.copy(alpha = if (connected) 0.65f else 0.32f),
                    radius = maxR * 0.48f,
                    center = Offset(cx, cy),
                    style = Stroke(1.3.dp.toPx(), pathEffect = unlockDash),
                )

                // Live phone position beacon (placed at -38 deg upper-right for balanced visual read)
                if (connected && liveRssi != null) {
                    val angleRad = Math.toRadians(-38.0)
                    val dist = maxR * dotRadiusFraction
                    val px = cx + (cos(angleRad) * dist).toFloat()
                    val py = cy + (sin(angleRad) * dist).toFloat()
                    drawLine(
                        color = signalColor.copy(alpha = 0.35f),
                        start = Offset(cx, cy),
                        end = Offset(px, py),
                        strokeWidth = 1.2.dp.toPx(),
                    )
                    drawCircle(color = signalColor.copy(alpha = 0.26f), radius = 10.dp.toPx(), center = Offset(px, py))
                    drawCircle(color = signalColor, radius = 4.5.dp.toPx(), center = Offset(px, py))
                }
            }

            Box(
                Modifier.size(40.dp).clip(CircleShape).background(hubBg).border(1.dp, hubEdge, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Filled.DirectionsCar, null, tint = if (connected) signalColor else Brand.muted, modifier = Modifier.size(20.dp))
            }
        }

        val dash = stringResource(R.string.vehicle_dash)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            RadarStat(
                label = stringResource(R.string.vehicle_unlock),
                value = stringResource(R.string.setup_studio_dbm, s.unlockThresholdDbm),
                color = Brand.good,
                align = TextAlign.Start,
                modifier = Modifier.weight(1f),
            )
            RadarStat(
                label = s.liveDistanceM?.let { stringResource(R.string.setup_studio_distance_m, it) }
                    ?: stringResource(if (connected) R.string.setup_studio_pill_connected else R.string.setup_status_not_connected),
                value = liveRssi?.let { stringResource(R.string.setup_studio_dbm, it) } ?: dash,
                color = if (liveRssi != null) signalColor else Brand.muted,
                align = TextAlign.Center,
                modifier = Modifier.weight(1f),
            )
            RadarStat(
                label = stringResource(R.string.vehicle_lock),
                value = stringResource(R.string.setup_studio_dbm, s.lockThresholdDbm),
                color = Brand.energy,
                align = TextAlign.End,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun RadarStat(label: String, value: String, color: Color, align: TextAlign, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        AutoSizeText(label, color = Brand.muted, maxFontSize = 11.sp, minFontSize = 9.sp, textAlign = align, modifier = Modifier.fillMaxWidth())
        AutoSizeText(value, color = color, maxFontSize = 13.5.sp, minFontSize = 10.sp, fontWeight = FontWeight.SemiBold, textAlign = align, modifier = Modifier.fillMaxWidth())
    }
}

/** No key yet (or one is being made): what will happen, how far it is, and the one button that starts it. */
@Composable
private fun KeyProvisionCard(s: StudioKeyState, a: StudioKeyActions) {
    val failed = s.step == DkProvisioning.Step.ERROR
    StudioCard {
        KeyLead(stringResource(R.string.setup_provision_phone),
            stringResource(if (s.owner) R.string.setup_owner_note else R.string.setup_shared_note), on = false)
        // In the order the steps really run. After a failure nothing is ticked: which step failed is not known.
        Column(
            Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).background(Brand.surface2).padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            listOf(
                DkProvisioning.Step.CERT to R.string.setup_step_enrol_cert,
                DkProvisioning.Step.KEY_LIST to R.string.setup_step_key_list,
                DkProvisioning.Step.BIND to R.string.setup_step_bind,
                DkProvisioning.Step.KEY_INFO to R.string.setup_step_key_info,
            ).forEach { (step, label) ->
                KeyStepRow(stringResource(label), if (failed) ProvStepMark.TODO else provStepMark(s.step, step))
            }
        }
        s.provMessage?.takeIf { it.isNotBlank() }?.let { msg ->
            if (failed) StudioNote(msg, color = Brand.crit, icon = Icons.Filled.Warning)
            else Text(msg, fontSize = 12.5.sp, color = Brand.muted)
        }
        StudioButton(
            stringResource(if (s.busy) R.string.setup_provisioning else R.string.setup_setup_key_btn),
            Modifier.fillMaxWidth(), enabled = !s.busy, busy = s.busy, onClick = a.onProvision,
        )
    }
}

@Composable
private fun KeyStepRow(label: String, mark: ProvStepMark) {
    Row(Modifier.fillMaxWidth().heightIn(min = 30.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
            when (mark) {
                ProvStepMark.DONE -> Icon(Icons.Filled.CheckCircle, null, tint = Brand.good, modifier = Modifier.size(20.dp))
                ProvStepMark.ACTIVE -> CircularProgressIndicator(Modifier.size(16.dp), color = Brand.accent, strokeWidth = 2.dp)
                ProvStepMark.TODO -> Box(Modifier.size(14.dp).clip(CircleShape).border(1.5.dp, Brand.faint, CircleShape))
            }
        }
        Text(
            label, fontSize = 14.sp, modifier = Modifier.weight(1f),
            fontWeight = if (mark == ProvStepMark.ACTIVE) FontWeight.SemiBold else FontWeight.Normal,
            color = if (mark == ProvStepMark.TODO) Brand.muted else Brand.text,
        )
    }
}

// ------------------------------------------------------------------------------------ passive entry

@Composable
private fun KeyPassiveCard(s: StudioKeyState, a: StudioKeyActions) {
    StudioCard {
        StudioCardTitle(stringResource(R.string.setup_phone_calib_title)) {
            if (s.calibrated) StudioPill(stringResource(R.string.setup_studio_calibrated), Brand.good)
        }
        if (s.calibrated) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                StudioStat(stringResource(R.string.setup_phone_calib_unlock_stat), stringResource(R.string.setup_studio_dbm, s.unlockThresholdDbm), Modifier.weight(1f))
                StudioStat(stringResource(R.string.setup_phone_calib_lock_stat), stringResource(R.string.setup_studio_dbm, s.lockThresholdDbm), Modifier.weight(1f))
            }
            KeyButtonPair {
                StudioButton(stringResource(R.string.setup_recalibrate), Modifier.weight(1f).fillMaxHeight(), StudioButtonStyle.Tonal, onClick = a.onCalibrate)
                StudioButton(stringResource(R.string.setup_reset), Modifier.weight(1f).fillMaxHeight(), StudioButtonStyle.Danger, onClick = a.onResetCalibration)
            }
        } else {
            StudioNote(stringResource(R.string.setup_calibration_recommended), color = Brand.muted)
            StudioButton(stringResource(R.string.setup_phone_calib_btn), Modifier.fillMaxWidth(), onClick = a.onCalibrate)
        }
        Text(stringResource(R.string.setup_proximity_footnote), fontSize = 12.sp, color = Brand.muted)
    }
}

@Composable
private fun KeyCarCalibrationCard(s: StudioKeyState, a: StudioKeyActions) {
    StudioCard {
        StudioCardTitle(stringResource(R.string.setup_car_calib_title)) {
            if (s.hasCarCalibTable) StudioPill(stringResource(R.string.setup_car_calib_saved), Brand.good)
        }
        StudioNote(stringResource(R.string.setup_car_calib_card_hint), color = Brand.muted)
        StudioButton(stringResource(R.string.setup_car_calib_btn), Modifier.fillMaxWidth(),
            if (s.hasCarCalibTable) StudioButtonStyle.Tonal else StudioButtonStyle.Primary,
            onClick = a.onCalibrateCar)
        if (s.hasCarCalibTable) {
            StudioButton(stringResource(R.string.setup_car_calib_replay), Modifier.fillMaxWidth(),
                StudioButtonStyle.Outline, onClick = a.onReplayCarCalib)
        }
    }
}

/** One half of passive entry: its switch, live threshold readout, and unified +/- 1 dB fine-tune stepper. */
@Composable
private fun KeyDistanceStepper(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onChecked: (Boolean) -> Unit,
    thresholdDbm: Int,
    canCloser: Boolean,
    canFurther: Boolean,
    hint: String,
    onNudge: (Int) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        StudioSwitchRow(title, checked, subtitle = subtitle, icon = icon, onCheckedChange = onChecked)
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(stringResource(R.string.setup_studio_dbm, thresholdDbm), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Brand.accent)
        }
        KeyButtonPair {
            StudioButton(
                stringResource(R.string.setup_distance_closer),
                Modifier.weight(1f).fillMaxHeight(),
                StudioButtonStyle.Tonal,
                enabled = canCloser,
            ) { onNudge(+1) }
            StudioButton(
                stringResource(R.string.setup_distance_further),
                Modifier.weight(1f).fillMaxHeight(),
                StudioButtonStyle.Tonal,
                enabled = canFurther,
            ) { onNudge(-1) }
        }
        Text(hint, fontSize = 12.5.sp, color = Brand.muted)
    }
}

/** The car’s own settings for the selected key. */
@Composable
internal fun StudioCarSideCard(controls: @Composable () -> Unit) {
    StudioCard {
        controls()
        StudioNote(stringResource(R.string.setup_carside_zone_warning), color = Brand.energy, icon = Icons.Filled.Warning)
    }
}

// -------------------------------------------------------------------------- lock-screen shortcut

@Composable
private fun KeyShortcutCard(s: StudioKeyState, a: StudioKeyActions) {
    StudioCard {
        StudioSwitchRow(
            stringResource(R.string.setup_force_title), s.shortcutOn, subtitle = stringResource(R.string.setup_force_subtitle),
            icon = Icons.AutoMirrored.Filled.VolumeUp, enabled = s.deviceSecure, onCheckedChange = a.onShortcut,
        )
        if (!s.deviceSecure) StudioNote(stringResource(R.string.setup_force_needs_secure), color = Brand.energy, icon = Icons.Filled.Lock)
        else Text(stringResource(R.string.setup_force_explain), fontSize = 12.5.sp, color = Brand.muted)
    }
}

// ------------------------------------------------------------------------------- calibration walks

/**
 * 2-step Phone-control distance calibration sheet: live RSSI + unlock spot + lock spot with
 * pocket-friendly countdown and haptic completion buzz.
 */
@Composable
internal fun StudioPhoneCalibrationSheet(
    cs: CalibrationTestController.State,
    onStep: () -> Unit, onStart: () -> Unit, onLeave: () -> Unit, onDismiss: () -> Unit,
) {
    val active = cs.mode == CalibrationTestController.Mode.PHONE
    val view = if (active) cs else CalibrationTestController.State(hasTable = cs.hasTable)
    val failed = view.phase == CalibrationTestController.Phase.ERROR
    val done = view.phase == CalibrationTestController.Phase.DONE
    val stepping = view.step in 1..view.totalSteps
    val haptic = LocalHapticFeedback.current
    var wasMeasuring by remember { mutableStateOf(false) }
    LaunchedEffect(view.measuring) {
        if (wasMeasuring && !view.measuring && active && view.phase != CalibrationTestController.Phase.IDLE) {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        }
        wasMeasuring = view.measuring
    }
    StudioSheet(onDismiss, stringResource(R.string.setup_phone_calib_title), trailing = {
        val liveRssi = view.liveRssi
        when {
            liveRssi != null && view.busy -> StudioPill(stringResource(R.string.setup_studio_dbm, liveRssi), Brand.accent)
            view.busy -> StudioPill(stringResource(R.string.setup_calib_running), Brand.accent)
            failed -> StudioPill(stringResource(R.string.setup_status_error_generic), Brand.crit)
            done -> StudioPill(stringResource(R.string.setup_studio_calibrated), Brand.good)
        }
    }) {
        StudioCard {
            Text(stringResource(R.string.setup_phone_calib_desc), fontSize = 13.sp, color = Brand.muted)
            if (stepping) CalibrationSteps(view.step, view.totalSteps)
            if (view.measuredUnlockRssi != null || view.measuredLockRssi != null) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    view.measuredUnlockRssi?.let {
                        StudioStat(stringResource(R.string.setup_phone_calib_unlock_stat), stringResource(R.string.setup_studio_dbm, it), Modifier.weight(1f))
                    }
                    view.measuredLockRssi?.let {
                        StudioStat(stringResource(R.string.setup_phone_calib_lock_stat), stringResource(R.string.setup_studio_dbm, it), Modifier.weight(1f))
                    }
                }
            }
            if (view.message.isNotBlank()) StudioNote(
                view.message,
                color = if (failed) Brand.crit else if (done) Brand.good else Brand.accent,
                icon = if (failed) Icons.Filled.Warning else null,
            )
            if (stepping) {
                when {
                    view.preparing -> StudioButton(
                        stringResource(R.string.setup_phone_calib_preparing, view.secondsLeft),
                        Modifier.fillMaxWidth(), enabled = false, busy = true,
                    ) {}
                    view.measuring -> StudioButton(
                        stringResource(R.string.setup_calib_measuring, view.secondsLeft),
                        Modifier.fillMaxWidth(), enabled = false, busy = true,
                    ) {}
                    else -> StudioButton(stringResource(R.string.setup_calib_in_position), Modifier.fillMaxWidth(), onClick = onStep)
                }
            }
            if (!cs.busy) StudioButton(
                stringResource(if (done) R.string.setup_calib_again else R.string.setup_calib_start),
                Modifier.fillMaxWidth(),
                if (stepping) StudioButtonStyle.Tonal else StudioButtonStyle.Primary,
                onClick = onStart,
            )
            StudioButton(
                stringResource(if (view.busy) R.string.setup_cancel else R.string.setup_close),
                Modifier.fillMaxWidth(), StudioButtonStyle.Outline, onClick = onLeave,
            )
        }
        Text(
            stringResource(R.string.setup_phone_calib_footnote),
            fontSize = 12.sp, color = Brand.muted,
            modifier = Modifier.padding(horizontal = 8.dp),
        )
    }
}

/**
 * Zeekr's 4-step car-side distance calibration walk as a Studio sheet (0x0190–0x0194).
 */
@Composable
internal fun StudioCalibrationSheet(
    cs: CalibrationTestController.State,
    hasTableForCar: Boolean = cs.hasTable,
    onStep: () -> Unit, onStart: () -> Unit, onReplay: () -> Unit = {}, onLeave: () -> Unit, onDismiss: () -> Unit,
) {
    val active = cs.mode == CalibrationTestController.Mode.CAR
    val view = if (active) cs else CalibrationTestController.State(hasTable = cs.hasTable, tableTargetKey = cs.tableTargetKey)
    val failed = view.phase == CalibrationTestController.Phase.ERROR
    val done = view.phase == CalibrationTestController.Phase.DONE
    val stepping = view.step in 1..view.totalSteps
    StudioSheet(onDismiss, stringResource(R.string.setup_car_calib_title), trailing = {
        if (view.busy) StudioPill(stringResource(R.string.setup_calib_running), Brand.accent)
        else if (failed) StudioPill(stringResource(R.string.setup_status_error_generic), Brand.crit)
        else if (hasTableForCar) StudioPill(stringResource(R.string.setup_car_calib_saved), Brand.good)
    }) {
        StudioCard {
            Text(stringResource(R.string.setup_car_calib_desc), fontSize = 13.sp, color = Brand.muted)
            if (stepping) CalibrationSteps(view.step, view.totalSteps)
            if (view.message.isNotBlank()) StudioNote(view.message, color = if (failed) Brand.crit else Brand.accent,
                icon = if (failed) Icons.Filled.Warning else null)
            if (stepping) {
                if (view.measuring) StudioButton(stringResource(R.string.setup_calib_measuring, view.secondsLeft), Modifier.fillMaxWidth(),
                    enabled = false, busy = true) {}
                else StudioButton(stringResource(R.string.setup_calib_in_position), Modifier.fillMaxWidth(), onClick = onStep)
            }
            // While a walk runs the pill above says so, and the only way out is the button below.
            if (!cs.busy) {
                StudioButton(
                    stringResource(if (done) R.string.setup_calib_again else R.string.setup_calib_start), Modifier.fillMaxWidth(),
                    if (stepping) StudioButtonStyle.Tonal else StudioButtonStyle.Primary, onClick = onStart,
                )
                if (hasTableForCar) {
                    StudioButton(stringResource(R.string.setup_car_calib_replay), Modifier.fillMaxWidth(),
                        StudioButtonStyle.Tonal, onClick = onReplay)
                }
            }
            StudioButton(stringResource(if (view.busy) R.string.setup_cancel else R.string.setup_close), Modifier.fillMaxWidth(),
                StudioButtonStyle.Outline, onClick = onLeave)
        }
        Text(stringResource(R.string.setup_calib_walk_footnote), fontSize = 12.sp, color = Brand.muted,
            modifier = Modifier.padding(horizontal = 8.dp))
    }
}

/** One bar per position of the walk: done, the current one, still to come. */
@Composable
private fun CalibrationSteps(step: Int, total: Int) {
    Row(
        Modifier.fillMaxWidth().semantics {
            progressBarRangeInfo = ProgressBarRangeInfo(step.toFloat(), 0f..total.toFloat(), (total - 1).coerceAtLeast(0))
        },
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        repeat(total) { i ->
            Box(Modifier.weight(1f).height(6.dp).clip(CircleShape).background(
                when { i < step - 1 -> Brand.good; i == step - 1 -> Brand.accent; else -> Brand.surface3 },
            ))
        }
    }
}
