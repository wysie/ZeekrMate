package com.openzeekr.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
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
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.LocalParking
import androidx.compose.material.icons.filled.LocationOff
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PauseCircle
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.TurnLeft
import androidx.compose.material.icons.filled.TurnRight
import androidx.compose.material.icons.filled.TurnSlightLeft
import androidx.compose.material.icons.filled.TurnSlightRight
import androidx.compose.material.icons.filled.UTurnLeft
import androidx.compose.material.icons.filled.UTurnRight
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openzeekr.app.R
import com.openzeekr.app.ble.rpa.RpaController
import com.openzeekr.app.ui.theme.Brand
import java.util.Locale

/*
 * The Location tab in the Studio look: the page title with how fresh the position is, the map as one large
 * card with the address and the hand-off to a navigation app under it, and, in developer mode only, the
 * remote-parking card.
 *
 * It is layout only. The position, the address and the remote-parking state arrive resolved in
 * [StudioLocationState]; every tap goes out through [onNavigate] or [RpaActions], which ParkingScreen builds
 * once for both looks, so the two can never drift apart in what they do.
 */

/** Everything the Studio Location page draws, already resolved by ParkingScreen. */
internal class StudioLocationState(
    /** The car's position, or null while the car has reported none. */
    val lat: Double?,
    val lng: Double?,
    /** Street address of that position, where the phone could resolve one. */
    val address: String?,
    /** When the position was reported, ready to show, or null when unknown. */
    val updated: String?,
    val parked: Boolean,
    val approximate: Boolean,
    val locationIssue: Int?,
    /** Developer mode: the remote-parking card is shown. */
    val devMode: Boolean,
    val rpa: RpaController.UiState,
)

@Composable
internal fun StudioLocationPage(
    s: StudioLocationState,
    onNavigate: () -> Unit,
    findEnabled: Boolean,
    findBusy: Boolean,
    onFind: () -> Unit,
    rpa: RpaActions,
    modifier: Modifier = Modifier,
) {
    val lat = s.lat
    val lng = s.lng
    val known = lat != null && lng != null
    val coords = if (lat != null && lng != null) stringResource(R.string.location_coords_fmt, coordinate(lat), coordinate(lng)) else null
    BoxWithConstraints(modifier.fillMaxSize()) {
        // What a card has to lay its content out in: the page less its gutters and the card's own padding.
        val cardWidth = maxWidth - 72.dp
        val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        // The map takes the room the page has: nearly all of it when it is the only card, a good third when the
        // remote-parking card follows, and never so little that the pin has no surroundings.
        val mapHeight = if (s.devMode) (maxHeight * 0.4f).coerceIn(200.dp, 340.dp) else (maxHeight - 280.dp).coerceIn(220.dp, 560.dp)
        val stackActions = maxWidth < 300.dp * fontScale
        StudioPage {
            StudioPageHeader(stringResource(R.string.nav_tab_location))
            if (known) {
                val mapShape = RoundedCornerShape(20.dp)
                val mapEdge = if (Brand.isDark) Brand.line.copy(alpha = 0.55f) else Brand.cardBorder
                Box(Modifier.fillMaxWidth().clip(mapShape).border(1.dp, mapEdge, mapShape)) {
                    CarMap(lat, lng, Modifier.fillMaxWidth(),
                        interactive = true, darkMap = Brand.isDark, showLoadStatus = true, previewHeight = mapHeight)
                    if (s.parked) {
                        Row(
                            Modifier.align(Alignment.TopStart)
                                .padding(12.dp)
                                .clip(CircleShape)
                                .background(Brand.bg.copy(alpha = 0.86f))
                                .border(1.dp, Brand.line.copy(alpha = 0.65f), CircleShape)
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Box(Modifier.size(7.dp).clip(CircleShape).background(Brand.good))
                            Text(
                                stringResource(R.string.vehicle_state_parked),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Brand.text,
                            )
                        }
                    }
                }
            }
            val placeLabel = s.address ?: coords
            val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
            val context = androidx.compose.ui.platform.LocalContext.current
            StudioCard {
                LocationSummary(
                    known = known,
                    place = placeLabel,
                    placeDetail = listOfNotNull(
                        stringResource(R.string.vehicle_state_parked).takeIf { known && s.parked },
                        if (s.approximate) stringResource(R.string.location_approximate) else null,
                        s.locationIssue?.let { stringResource(it) },
                        s.updated?.let { stringResource(R.string.location_updated_fmt, it) },
                    ).joinToString(stringResource(R.string.vehicle_join_dot)),
                    onCopy = placeLabel?.let { label ->
                        {
                            clipboard.setText(androidx.compose.ui.text.AnnotatedString(label))
                            if (android.os.Build.VERSION.SDK_INT < 33)
                                android.widget.Toast.makeText(context, R.string.location_copied, android.widget.Toast.LENGTH_SHORT).show()
                        }
                    },
                )
                if (findEnabled) ButtonPair(
                    stacked = stackActions,
                    first = { m -> StudioButton(stringResource(R.string.design_directions), m,
                        icon = Icons.Filled.Navigation, enabled = known, onClick = onNavigate) },
                    second = { m -> StudioButton(stringResource(R.string.design_find_car), m, StudioButtonStyle.Tonal,
                        icon = Icons.Filled.FlashOn, enabled = findEnabled, busy = findBusy, onClick = onFind) },
                ) else StudioButton(stringResource(R.string.design_directions), Modifier.fillMaxWidth(),
                    icon = Icons.Filled.Navigation, enabled = known, onClick = onNavigate)
            }
            if (s.devMode) {
                RemoteParkingCard(
                    state = s.rpa, a = rpa,
                    // Three tiles to a row where each still gets a comfortable width at the current font size.
                    columns = if (cardWidth >= 264.dp * fontScale) 3 else 2,
                    stackButtons = cardWidth < 280.dp * fontScale,
                )
            }
        }
    }
}

/** A coordinate the way maps write it: dot decimal, five places (about a metre). */
private fun coordinate(v: Double): String = String.format(Locale.US, "%.5f", v)

// -------------------------------------------------------------------------------------------- where the car is

@Composable
private fun LocationSummary(known: Boolean, place: String?, placeDetail: String, onCopy: (() -> Unit)? = null) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        StudioRowBadge(
            icon = if (known) Icons.Filled.Place else Icons.Filled.LocationOff,
            color = if (known) Brand.accent else Brand.muted,
            highlighted = known,
            size = 40.dp,
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(place ?: stringResource(R.string.map_location_unavailable), fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold, color = Brand.text)
            if (placeDetail.isNotEmpty()) Text(placeDetail, fontSize = 13.sp, color = Brand.muted)
        }
        if (onCopy != null) {
            StudioIconButton(
                Icons.Filled.ContentCopy,
                stringResource(R.string.location_copy_address),
                tint = Brand.muted,
                onClick = onCopy,
            )
        }
    }
}

// -------------------------------------------------------------------------------------------- remote parking

/**
 * Remote parking (developer mode). Top to bottom: what the link is doing, connect and stop, the park-in steps,
 * the six ways out of a space, and the hold-to-move pads.
 */
@Composable
private fun RemoteParkingCard(state: RpaController.UiState, a: RpaActions, columns: Int, stackButtons: Boolean) {
    StudioCard(spacing = 14.dp) {
        StudioCardTitle(stringResource(R.string.parking_title), stringResource(R.string.location_rpa_hint)) {
            StudioPill(stringResource(R.string.settings_dev_badge), Brand.energy)
        }
        RpaStatus(state)
        ButtonPair(
            stacked = stackButtons,
            first = { m ->
                StudioButton(
                    stringResource(if (state.connecting) R.string.parking_connecting else R.string.parking_connect), m,
                    icon = Icons.Filled.Bluetooth, enabled = state.canConnect, busy = state.connecting, onClick = a.connect,
                )
            },
            second = { m ->
                StudioButton(stringResource(R.string.parking_stop), m, StudioButtonStyle.Danger, icon = Icons.Filled.Stop,
                    enabled = state.active, onClick = a.stop)
            },
        )

        if (state.mode == null || state.phase == RpaController.Phase.UNCONFIRMED) return@StudioCard
        StudioDivider()
        if (state.offersParkIn) SectionLabel(stringResource(R.string.parking_section_park_in))
        val paused = state.phase == RpaController.Phase.PAUSED
        TileRows(
            columns,
            buildList<@Composable (Modifier) -> Unit> {
                if (state.offersParkIn) add { m -> StudioChoiceTile(Icons.Filled.Search, stringResource(R.string.parking_search), false, m, onClick = a.searchSlot) }
                if (state.offersParkIn) add { m -> StudioChoiceTile(Icons.Filled.LocalParking, stringResource(R.string.parking_park_in), false, m, onClick = a.parkIn) }
                add { m -> StudioChoiceTile(Icons.Filled.PlayArrow, stringResource(R.string.parking_continue), false, m, onClick = a.continueParking) }
                // Lit while the car reports the manoeuvre as paused (the status above says so in words).
                add { m -> StudioChoiceTile(Icons.Filled.Pause, stringResource(R.string.parking_pause), paused, m, Brand.energy, onClick = a.pause) }
                add { m -> StudioChoiceTile(Icons.AutoMirrored.Filled.Undo, stringResource(R.string.parking_undo), false, m, onClick = a.undo) }
            },
        )

        if (state.offersParkOut) {
            SectionLabel(stringResource(R.string.parking_section_park_out))
            // One row per kind of space, the exit to the left on the left of the screen and the exit to the right
            // on the right, whichever way the language reads.
            val ltr = LocalLayoutDirection.current == LayoutDirection.Ltr
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ParkOutKind.entries.forEach { kind ->
                    val pair = ParkOutOptions.filter { it.kind == kind }.sortedBy { if (it.toRight == ltr) 1 else 0 }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        pair.forEach { o ->
                            StudioChoiceTile(parkOutIcon(o), stringResource(o.labelRes), false, Modifier.weight(1f)) { a.parkOut(o.direction) }
                        }
                    }
                }
            }
        }
        if (state.offersMove) {
            SectionLabel(stringResource(R.string.parking_section_hold_to_move), stringResource(R.string.parking_hold_hint))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HoldPad(stringResource(R.string.parking_forward), Icons.Filled.ArrowUpward, Modifier.weight(1f),
                    onHold = { a.holdMove(true) }, onRelease = a.releaseMove)
                HoldPad(stringResource(R.string.parking_backward), Icons.Filled.ArrowDownward, Modifier.weight(1f),
                    onHold = { a.holdMove(false) }, onRelease = a.releaseMove)
            }
        }

    }
}

/** The phase as a word in its colour with an icon, and under it whatever the controller last said. */
@Composable
private fun RpaStatus(state: RpaController.UiState) {
    val (label, phaseColor) = rpaPhaseStyle(state.phase)
    // Idle is "nothing happening": secondary text colour rather than the faint dot colour, so the word stays readable.
    val color = if (state.phase == RpaController.Phase.IDLE) Brand.muted else phaseColor
    val icon = when (state.phase) {
        RpaController.Phase.READY -> Icons.Filled.CheckCircle
        RpaController.Phase.MOVING, RpaController.Phase.PARKING_IN, RpaController.Phase.PARKING_OUT -> Icons.Filled.DirectionsCar
        RpaController.Phase.PAUSED -> Icons.Filled.PauseCircle
        RpaController.Phase.DONE -> Icons.Filled.DoneAll
        RpaController.Phase.ERROR -> Icons.Filled.ErrorOutline
        else -> Icons.Filled.LocalParking
    }
    val shape = MaterialTheme.shapes.small
    Row(
        Modifier.fillMaxWidth().clip(shape).background(Brand.tint(color)).border(1.dp, color.copy(alpha = 0.45f), shape).padding(12.dp)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            if (state.connecting) CircularProgressIndicator(Modifier.size(20.dp), color = color, strokeWidth = 2.dp)
            else Icon(icon, null, tint = color, modifier = Modifier.size(22.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = color)
            state.message?.let { Text(it, fontSize = 12.5.sp, color = Brand.text) }
        }
    }
}

private fun parkOutIcon(o: ParkOutOption): ImageVector = when (o.kind) {
    ParkOutKind.PARALLEL -> if (o.toRight) Icons.Filled.TurnSlightRight else Icons.Filled.TurnSlightLeft
    ParkOutKind.HEAD_PERPENDICULAR -> if (o.toRight) Icons.Filled.TurnRight else Icons.Filled.TurnLeft
    ParkOutKind.TAIL_PERPENDICULAR -> if (o.toRight) Icons.Filled.UTurnRight else Icons.Filled.UTurnLeft
}

// -------------------------------------------------------------------------------------------- pieces

/** A quiet heading for a group of controls inside a card, with an optional explanation under it. */
@Composable
private fun SectionLabel(text: String, hint: String? = null) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Brand.muted)
        if (hint != null) Text(hint, fontSize = 12.5.sp, color = Brand.muted)
    }
}

/** Two buttons of equal weight: side by side, or one above the other where the labels would not fit. */
@Composable
private fun ButtonPair(stacked: Boolean, first: @Composable (Modifier) -> Unit, second: @Composable (Modifier) -> Unit) {
    if (stacked) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            first(Modifier.fillMaxWidth())
            second(Modifier.fillMaxWidth())
        }
    } else {
        // Same height for both even when one label wraps.
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            first(Modifier.weight(1f).fillMaxHeight())
            second(Modifier.weight(1f).fillMaxHeight())
        }
    }
}

/** Tiles laid out [columns] to a row; the tiles of a short last row share it, so nothing is left hanging. */
@Composable
private fun TileRows(columns: Int, tiles: List<@Composable (Modifier) -> Unit>) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        tiles.chunked(columns).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { tile -> tile(Modifier.weight(1f)) }
            }
        }
    }
}

/**
 * A dead-man's pad: the car moves while a finger is on it and stops when the finger lifts. It lights up while
 * held. [onRelease] also runs when the press is cancelled (the page scrolled, the screen went away), so a hold
 * can never outlive the touch.
 */
@Composable
private fun HoldPad(label: String, icon: ImageVector, modifier: Modifier, onHold: () -> Unit, onRelease: () -> Unit) {
    var held by remember { mutableStateOf(false) }
    val shape = MaterialTheme.shapes.small
    val tint = if (held) Brand.accent else Brand.text
    Column(
        modifier.heightIn(min = 96.dp).clip(shape).background(if (held) Brand.tint(Brand.accent) else Brand.surface2)
            .border(1.dp, if (held) Brand.accent else Color.Transparent, shape)
            .parkingHold(onHold = { held = true; onHold() }, onRelease = { held = false; onRelease() })
            .padding(horizontal = 8.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
    ) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(28.dp))
        AutoSizeText(label, color = tint, maxFontSize = 14.sp, minFontSize = 10.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.fillMaxWidth())
    }
}
