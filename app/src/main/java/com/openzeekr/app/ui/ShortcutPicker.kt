package com.openzeekr.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.openzeekr.app.config.ConfigStore
import com.openzeekr.app.config.SecretsConfig
import com.openzeekr.app.widget.WidgetSelection
import com.openzeekr.app.widget.WidgetVehicle
import androidx.compose.ui.platform.LocalContext
import com.openzeekr.app.R
import com.openzeekr.app.ui.theme.Brand

@Composable
internal fun ShortcutBar(controls: List<QuickControl>, busy: VehicleShortcut?, edit: () -> Unit, tap: (QuickControl) -> Unit) {
    val editLabel = stringResource(R.string.shortcut_edit)
    val haptic = LocalHapticFeedback.current
    if (!Brand.isStudio) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            controls.forEach { item ->
                val description = if (item.state == item.actionLabel) item.state else
                    stringResource(R.string.widget_shortcut_description, item.state, item.actionLabel)
                Box(Modifier.weight(1f).heightIn(min = 48.dp).combinedClickable(
                    role = Role.Button, onLongClickLabel = editLabel, onLongClick = edit,
                    onClick = { if (busy == null) tap(item) },
                ), contentAlignment = Alignment.Center) {
                    if (item.id == busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    else Icon(painterResource(item.icon), description, Modifier.size(24.dp), tint = when (item.tone) {
                        ControlTone.ACTIVE -> Brand.accent
                        ControlTone.GOOD -> Brand.good
                        ControlTone.WARNING -> Brand.energy
                        ControlTone.IDLE -> Brand.muted
                    })
                }
            }
        }
        return
    }
    val dockShape = RoundedCornerShape(16.dp)
    val itemShape = RoundedCornerShape(12.dp)
    val dockEdge = if (Brand.isDark) Color.Transparent else Brand.cardBorder
    Row(
        Modifier.fillMaxWidth().clip(dockShape).background(Brand.surface).border(1.dp, dockEdge, dockShape).padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        controls.forEach { item ->
            val description = if (item.state == item.actionLabel) item.state else
                stringResource(R.string.widget_shortcut_description, item.state, item.actionLabel)
            val toneColor = when (item.tone) {
                ControlTone.ACTIVE -> Brand.accent
                ControlTone.GOOD -> Brand.good
                ControlTone.WARNING -> Brand.energy
                ControlTone.IDLE -> Brand.muted
            }
            val highlighted = item.tone != ControlTone.IDLE
            val bg by animateColorAsState(if (highlighted) Brand.tint(toneColor) else Color.Transparent, label = "scBg")
            val edge by animateColorAsState(
                if (highlighted) toneColor.copy(alpha = 0.34f) else Color.Transparent,
                label = "scEdge",
            )
            val tint by animateColorAsState(if (highlighted) toneColor else Brand.text, label = "scTint")
            Column(
                Modifier.weight(1f).heightIn(min = 58.dp).clip(itemShape).background(bg).border(1.dp, edge, itemShape)
                    .combinedClickable(
                        role = Role.Button,
                        onLongClickLabel = editLabel,
                        onLongClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            edit()
                        },
                        onClick = {
                            if (busy == null) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                tap(item)
                            }
                        },
                    )
                    .semantics(mergeDescendants = true) { contentDescription = description }
                    .padding(horizontal = 4.dp, vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
            ) {
                Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                    if (item.id == busy) CircularProgressIndicator(Modifier.size(20.dp), color = tint, strokeWidth = 2.dp)
                    else Icon(painterResource(item.icon), null, Modifier.size(22.dp), tint = tint)
                }
                AutoSizeText(
                    stringResource(item.id.shortLabel),
                    color = if (highlighted) tint else Brand.muted,
                    maxFontSize = 11.sp,
                    minFontSize = 9.5.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ShortcutPicker(
    controls: List<QuickControl>, selected: List<QuickControl>, dismiss: () -> Unit, save: (List<String>) -> Unit,
) {
    val pinned = selected.map { it.id }
    val available = controls.filterNot { it.id in pinned }
    var picked by remember { mutableStateOf<VehicleShortcut?>(null) }
    var adding by remember { mutableStateOf(false) }
    var dragging by remember { mutableStateOf<VehicleShortcut?>(null) }
    var pointer by remember { mutableStateOf(Offset.Zero) }
    var origin by remember { mutableStateOf(Offset.Zero) }
    val bounds = remember { mutableMapOf<VehicleShortcut?, Rect>() }
    var pinnedRow by remember { mutableStateOf(Rect.Zero) }
    fun overRemovalArea(id: VehicleShortcut?, at: Offset): Boolean =
        pinned.size > 1 && id in pinned && pinnedRow.height > 0 &&
            at.y >= pinnedRow.bottom && at.x >= pinnedRow.left && at.x <= pinnedRow.right

    fun remove(id: VehicleShortcut) {
        if (pinned.size <= 1 || id !in pinned) return
        picked = null
        adding = false
        save((pinned - id).map { it.name })
    }

    val appendSlot = pinned.size < MAX_SHORTCUTS && available.isNotEmpty()
    val slots = if (appendSlot) pinned + listOf(null) else pinned
    val target = if (dragging == null) -1 else slots.indexOfFirst { bounds[it]?.contains(pointer) == true }
    val chosen = picked?.takeIf { id -> controls.any { it.id == id } }

    fun place(source: VehicleShortcut, index: Int) {
        picked = null
        adding = false
        if (index !in slots.indices || controls.none { it.id == source }) return
        val next = pinned.toMutableList()
        if (source in next) {
            next.remove(source)
            next.add(index.coerceAtMost(next.size), source)
        } else if (index == next.size) next.add(source) else next[index] = source
        if (next != pinned) save(next.map { it.name })
    }

    fun choose(id: VehicleShortcut?) {
        val index = slots.indexOf(id)
        when {
            adding && id != null && id in pinned -> {
                adding = false
                picked = id
            }
            adding && id != null && appendSlot -> place(id, pinned.size)
            id == null && chosen == null -> adding = !adding
            id == chosen && id != null -> picked = null
            chosen != null && index >= 0 -> place(chosen, index)
            chosen in pinned && id != null -> place(id, pinned.indexOf(chosen))
            id == null -> picked = null
            else -> picked = id
        }
    }

    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = dismiss, sheetState = state, containerColor = Brand.bg,
        dragHandle = null,
    ) {
        Box(Modifier.fillMaxWidth().onGloballyPositioned { origin = it.positionInRoot() }) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding()
                .padding(horizontal = 12.dp, vertical = 12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                        if (chosen != null && chosen in pinned && pinned.size > 1 && dragging == null) {
                            IconButton(onClick = { remove(chosen) }) {
                                Icon(Icons.Filled.RemoveCircleOutline, stringResource(R.string.shortcut_remove,
                                    stringResource(chosen.label)), tint = Brand.muted)
                            }
                        }
                    }
                    Text(stringResource(R.string.shortcut_customize), Modifier.weight(1f), textAlign = TextAlign.Center,
                        color = Brand.text, style = MaterialTheme.typography.titleMedium)
                    IconButton(onClick = dismiss) {
                        Icon(Icons.Filled.Check, stringResource(R.string.shortcut_done), tint = Brand.text)
                    }
                }
                val instruction = when {
                    overRemovalArea(dragging, pointer) -> R.string.shortcut_release_remove
                    dragging in pinned && pinned.size > 1 -> R.string.shortcut_drag_remove
                    adding -> R.string.shortcut_choose_add
                    chosen != null && chosen !in pinned -> R.string.shortcut_choose_slot
                    chosen != null -> R.string.shortcut_choose_control
                    pinned.size > 1 -> R.string.shortcut_drag_or_remove
                    else -> R.string.shortcut_drag
                }
                Text(stringResource(instruction), Modifier.fillMaxWidth(), textAlign = TextAlign.Center,
                    color = Brand.muted, style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(16.dp))

                // Keep the pointer and hit targets in root coordinates, including while the sheet scrolls.
                val trackDrag: (VehicleShortcut, Offset) -> Unit = { id, position ->
                    picked = null
                    adding = false
                    dragging = id
                    pointer = position
                }
                val drop: (VehicleShortcut, Offset) -> Unit = { id, position ->
                    val index = slots.indexOfFirst { bounds[it]?.contains(position) == true }
                    if (index >= 0) place(id, index)
                    else if (overRemovalArea(id, position)) remove(id)
                    dragging = null
                }
                Row(Modifier.fillMaxWidth().onGloballyPositioned { pinnedRow = it.boundsInRoot() }) {
                    slots.forEachIndexed { index, id ->
                        key(id) {
                            ShortcutCell(selected.getOrNull(index), Modifier.weight(1f),
                                highlighted = index == target || (chosen != null && chosen == id) || (adding && id == null),
                                faded = dragging != null && dragging == id,
                                bounds = { bounds[id] = it }, click = { choose(id) },
                                drag = trackDrag, drop = drop, cancel = { dragging = null })
                        }
                    }
                }
                if (available.isEmpty() && pinned.size > 1) Spacer(Modifier.height(48.dp))
                if (available.isNotEmpty()) {
                    Spacer(Modifier.height(14.dp))
                    HorizontalDivider(color = if (overRemovalArea(dragging, pointer)) Brand.accent else Brand.line)
                    Spacer(Modifier.height(10.dp))
                    available.chunked(4).forEach { row ->
                        Row(Modifier.fillMaxWidth()) {
                            row.forEach { item ->
                                key(item.id) {
                                    ShortcutCell(item, Modifier.weight(1f), highlighted = chosen == item.id,
                                        faded = dragging == item.id, bounds = {}, click = { choose(item.id) },
                                        drag = trackDrag, drop = drop, cancel = { dragging = null })
                                }
                            }
                            repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            }
            val lifted = controls.firstOrNull { it.id == dragging }
            if (lifted != null) {
                Icon(painterResource(lifted.icon), null, Modifier.absoluteOffset {
                    val center = pointer - origin
                    IntOffset(center.x.roundToInt() - 16.dp.roundToPx(), center.y.roundToInt() - 16.dp.roundToPx())
                }.size(32.dp), tint = Brand.accent)
            }
        }
    }
}

@Composable
private fun ShortcutCell(
    item: QuickControl?, modifier: Modifier, highlighted: Boolean, faded: Boolean,
    bounds: (Rect) -> Unit, click: () -> Unit,
    drag: (VehicleShortcut, Offset) -> Unit, drop: (VehicleShortcut, Offset) -> Unit, cancel: () -> Unit,
) {
    val id = item?.id
    val currentDrag by rememberUpdatedState(drag)
    val currentDrop by rememberUpdatedState(drop)
    val currentCancel by rememberUpdatedState(cancel)
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val label = if (id == null) stringResource(R.string.shortcut_add) else stringResource(id.label)
    Column(modifier.heightIn(min = 80.dp)
        .onGloballyPositioned { coordinates = it; bounds(it.boundsInRoot()) }
        .then(if (id == null) Modifier else Modifier.pointerInput(id) {
            var last = Offset.Zero
            fun move(local: Offset) {
                val layout = coordinates?.takeIf { it.isAttached } ?: return
                last = layout.localToRoot(local)
                currentDrag(id, last)
            }
            detectDragGestures(onDragStart = ::move, onDragEnd = { currentDrop(id, last) },
                onDragCancel = { currentCancel() }) { change, _ ->
                change.consume()
                move(change.position)
            }
        }).clip(MaterialTheme.shapes.small)
        .background(if (highlighted) Brand.tint(Brand.accent) else Color.Transparent)
        .clickable(role = Role.Button, onClick = click)
        .semantics { selected = highlighted }
        .padding(horizontal = 2.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
    ) {
        val tint = when { faded -> Brand.faint; highlighted -> Brand.accent; else -> Brand.text }
        if (item == null) Icon(Icons.Filled.Add, null, Modifier.size(24.dp), tint = tint)
        else Icon(painterResource(item.icon), null, Modifier.size(24.dp), tint = tint)
        Text(label, textAlign = TextAlign.Center, color = Brand.muted, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
internal fun rememberControls(selection: WidgetSelection?, slideToUnlock: Boolean): List<QuickControl> {
    val context = LocalContext.current
    val revision by WidgetVehicle.revision.collectAsState()
    return remember(selection, revision, slideToUnlock) {
        if (selection == null) emptyList() else vehicleControls(context, selection,
            WidgetVehicle.report(context, selection), slideToUnlock)
    }
}

@Composable
internal fun VehicleShortcutSettings(store: ConfigStore, cfg: SecretsConfig, dismiss: () -> Unit) {
    val selection = WidgetSelection.from(cfg) ?: return
    val options = rememberControls(selection, cfg.slideToUnlock)
    key(selection) {
        ShortcutPicker(options, selectedControls(cfg, options), dismiss) { ids ->
            store.update { current ->
                if (WidgetSelection.from(current) != selection) current
                else current.copy(vehicleShortcuts = current.vehicleShortcuts + (selection.vin to ids))
            }
        }
    }
}
