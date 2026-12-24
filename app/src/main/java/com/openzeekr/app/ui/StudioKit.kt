package com.openzeekr.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openzeekr.app.ui.theme.Brand

/*
 * Building blocks of the Studio look (theme keys studio_*). Screens use these only inside an
 * `if (Brand.isStudio)` branch; the Classic look keeps its own widgets and must not change.
 *
 * The visual language, so every page reads as one app:
 *  - Page: ground colour Brand.bg, 20dp side gutter, sections spaced apart. A page opens with StudioPageHeader.
 *  - Card: Brand.surface, 6dp corners, 16dp padding (StudioCard). One subject per card.
 *  - Type: Inter for titles, figures and body text.
 *    Sizes: page title 28sp, card title 16sp, row title 15sp, supporting text 12.5-13sp, never under 11sp.
 *  - Colour says state, not decoration: accent = selected or primary action, energy = heat, charging, caution,
 *    good = safe or confirmed, crit = destructive. "On" surfaces are a quiet tint of the colour with a 1dp edge
 *    of it (Brand.tint), never a white or black slab.
 *  - Touch targets are at least 44dp. Nothing has a fixed height that text can outgrow: use heightIn(min = ..),
 *    weights and AutoSizeText, so a larger font or display size reflows instead of clipping.
 *  - No text is written in code: every label comes from strings.xml.
 */

/** The scrolling column a Studio page lives in. */
@Composable
fun StudioPage(
    modifier: Modifier = Modifier,
    scroll: ScrollState = rememberScrollState(),
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = 20.dp).padding(top = 12.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp), content = content,
    )
}

/** Page title with an optional line under it and an optional control or status at the end. */
@Composable
fun StudioPageHeader(title: String, subtitle: String? = null, modifier: Modifier = Modifier, trailing: (@Composable () -> Unit)? = null) {
    Row(modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.headlineMedium, fontFamily = Brand.display,
                fontWeight = FontWeight.Bold, color = Brand.text, modifier = Modifier.semantics { heading() })
            if (subtitle != null) Text(subtitle, fontSize = 13.sp, color = Brand.muted)
        }
        trailing?.invoke()
    }
}

/** A content card. Pass [onClick] to make the whole card one button. */
@Composable
fun StudioCard(
    modifier: Modifier = Modifier,
    padding: PaddingValues = PaddingValues(16.dp),
    spacing: Dp = 12.dp,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier.fillMaxWidth().cardSurface().let { if (onClick != null) it.clickable(role = Role.Button, onClick = onClick) else it }.padding(padding),
        verticalArrangement = Arrangement.spacedBy(spacing), content = content,
    )
}

/** Heading inside a card: title, an optional explanation under it, an optional control or status at the end. */
@Composable
fun StudioCardTitle(title: String, hint: String? = null, modifier: Modifier = Modifier, trailing: (@Composable () -> Unit)? = null) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontFamily = Brand.display,
                fontWeight = FontWeight.SemiBold, color = Brand.text, modifier = Modifier.semantics { heading() })
            if (hint != null) Text(hint, style = MaterialTheme.typography.bodyMedium, color = Brand.muted)
        }
        trailing?.invoke()
    }
}

/** A quiet label that sits on the page ground above a card or a group of cards. */
@Composable
fun StudioGroupLabel(text: String, modifier: Modifier = Modifier) {
    Text(text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Brand.muted,
        modifier = modifier.padding(start = 8.dp, end = 8.dp, top = 6.dp))
}

/** Hairline between rows of one card. */
@Composable
fun StudioDivider(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(1.dp).background(Brand.line))
}

/** A standalone icon for rows and tiles. The tint carries its status. */
@Composable
fun StudioIconDot(icon: ImageVector, modifier: Modifier = Modifier, tint: Color? = null, size: Dp = 40.dp) {
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = tint ?: Brand.text, modifier = Modifier.size(size * 0.5f))
    }
}

/** Rounded tinted icon badge used across Studio rows so Home, Security, Location, Schedule and Settings feel cohesive. */
@Composable
fun StudioRowBadge(
    icon: ImageVector,
    modifier: Modifier = Modifier,
    color: Color = Brand.text,
    highlighted: Boolean = false,
    enabled: Boolean = true,
    size: Dp = 36.dp,
) {
    val shape = RoundedCornerShape(11.dp)
    val fill by animateColorAsState(
        when {
            !enabled -> Brand.surface2
            highlighted -> Brand.tint(color)
            else -> Brand.surface2
        },
        label = "rowBadgeFill",
    )
    val edge by animateColorAsState(
        if (enabled && highlighted) color.copy(alpha = 0.34f) else Color.Transparent,
        label = "rowBadgeEdge",
    )
    val tint by animateColorAsState(
        when {
            !enabled -> Brand.faint
            highlighted -> color
            else -> Brand.text
        },
        label = "rowBadgeTint",
    )
    Box(
        modifier.size(size).clip(shape).background(fill).border(1.dp, edge, shape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(size * 0.54f))
    }
}

/**
 * One line of a card: optional icon, title, optional supporting text, optional trailing content. With [onClick]
 * the whole row is a button. Text wraps rather than clipping, and the row grows with it.
 */
@Composable
fun StudioRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: ImageVector? = null,
    iconTint: Color? = null,
    badgeHighlighted: Boolean = false,
    titleColor: Color = Brand.text,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 52.dp).clip(MaterialTheme.shapes.small)
            .let { if (onClick != null) it.clickable(enabled = enabled, role = Role.Button, onClick = onClick) else it }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (icon != null) {
            if (Brand.isStudio) {
                StudioRowBadge(
                    icon = icon,
                    color = iconTint ?: Brand.accent,
                    highlighted = badgeHighlighted || iconTint != null,
                    enabled = enabled,
                )
            } else {
                Icon(icon, null, tint = iconTint ?: Brand.text, modifier = Modifier.size(22.dp))
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = if (enabled) titleColor else Brand.faint)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = if (enabled) Brand.muted else Brand.faint)
        }
        trailing?.invoke(this)
    }
}

/** A row that leads somewhere: [value] (optional, e.g. a count or state) and a chevron at the end. */
@Composable
fun StudioNavRow(
    title: String, modifier: Modifier = Modifier, subtitle: String? = null, icon: ImageVector? = null,
    iconTint: Color? = null, badgeHighlighted: Boolean = false,
    value: String? = null, valueColor: Color = Brand.muted, onClick: () -> Unit,
) {
    StudioRow(title, modifier, subtitle, icon, iconTint = iconTint, badgeHighlighted = badgeHighlighted, onClick = onClick) {
        if (value != null) Text(value, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = valueColor, maxLines = 1)
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Brand.faint, modifier = Modifier.size(22.dp))
    }
}

/** A row with a switch. The whole row toggles, and a screen reader hears it as one switch. */
@Composable
fun StudioSwitchRow(
    title: String, checked: Boolean, modifier: Modifier = Modifier, subtitle: String? = null, icon: ImageVector? = null,
    enabled: Boolean = true, iconTint: Color = if (checked) Brand.accent else Brand.text, onCheckedChange: (Boolean) -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val tint by animateColorAsState(if (enabled) iconTint else Brand.faint, label = "switchIcon")
    Row(
        modifier.fillMaxWidth().heightIn(min = 52.dp).clip(MaterialTheme.shapes.small)
            .toggleable(value = checked, enabled = enabled, role = Role.Switch) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onCheckedChange(it)
            }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (icon != null) {
            if (Brand.isStudio) {
                StudioRowBadge(
                    icon = icon,
                    color = if (checked) iconTint else Brand.text,
                    highlighted = checked,
                    enabled = enabled,
                )
            } else {
                Icon(icon, null, tint = tint, modifier = Modifier.size(22.dp))
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = if (enabled) Brand.text else Brand.faint)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = if (enabled) Brand.muted else Brand.faint)
        }
        Switch(checked = checked, onCheckedChange = null, enabled = enabled, colors = brandSwitchColors())
    }
}

enum class StudioButtonStyle {
    /** The one main action of a card or page: solid accent. */
    Primary,
    /** A secondary action: raised panel, plain text. */
    Tonal,
    /** A quiet alternative: outline only. */
    Outline,
    /** Removes or stops something: red tint. */
    Danger,
}

@Composable
fun StudioButton(
    text: String,
    modifier: Modifier = Modifier,
    style: StudioButtonStyle = StudioButtonStyle.Primary,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    busy: Boolean = false,
    onClick: () -> Unit,
) {
    val shape = MaterialTheme.shapes.small
    val fill = when {
        !enabled -> Brand.surface3
        style == StudioButtonStyle.Primary -> Brand.accent
        style == StudioButtonStyle.Tonal -> Brand.surface2
        style == StudioButtonStyle.Danger -> Brand.tint(Brand.crit)
        else -> Color.Transparent
    }
    val on = when {
        !enabled -> Brand.faint
        style == StudioButtonStyle.Primary -> Brand.onAccent
        style == StudioButtonStyle.Danger -> Brand.crit
        else -> Brand.text
    }
    val edge = when {
        !enabled -> Color.Transparent
        style == StudioButtonStyle.Outline -> Brand.line
        style == StudioButtonStyle.Danger -> Brand.crit.copy(alpha = 0.55f)
        else -> Color.Transparent
    }
    Row(
        modifier.heightIn(min = 50.dp).clip(shape).background(fill).border(1.dp, edge, shape)
            .clickable(enabled = enabled && !busy, role = Role.Button, onClick = onClick).padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        if (busy) CircularProgressIndicator(Modifier.size(18.dp), color = on, strokeWidth = 2.dp)
        else if (icon != null) Icon(icon, null, tint = on, modifier = Modifier.size(19.dp))
        Text(text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = on, textAlign = TextAlign.Center)
    }
}

/** An icon-only button. [description] is what a screen reader says. */
@Composable
fun StudioIconButton(icon: ImageVector, description: String, modifier: Modifier = Modifier, tint: Color = Brand.text, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        modifier.size(48.dp).clip(MaterialTheme.shapes.small)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick).semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, null, tint = if (enabled) tint else Brand.faint, modifier = Modifier.size(22.dp)) }
}

/** A small status word in its colour, e.g. "Armed", "Open", "DEV". */
@Composable
fun StudioPill(text: String, color: Color = Brand.muted, modifier: Modifier = Modifier) {
    Text(
        text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = color, maxLines = 1,
        modifier = modifier.clip(CircleShape).background(Brand.tint(color)).padding(horizontal = 10.dp, vertical = 4.dp),
    )
}

/** One choice out of a few, side by side (units, distances, modes). Labels shrink to fit their share. */
@Composable
fun StudioSegmented(
    options: List<String>,
    selected: Int,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    indicatorColors: List<Color?> = emptyList(),
    onSelect: (Int) -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    Row(modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(Brand.surface2).padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        options.forEachIndexed { i, label ->
            val on = i == selected
            val shape = MaterialTheme.shapes.small
            val bg by animateColorAsState(if (on) Brand.tint(Brand.accent) else Color.Transparent, label = "segBg")
            val border by animateColorAsState(if (on) Brand.accent else Color.Transparent, label = "segBorder")
            val dot = indicatorColors.getOrNull(i)
            Row(
                Modifier.weight(1f).heightIn(min = 44.dp).clip(shape)
                    .background(bg)
                    .border(1.dp, border, shape)
                    .selectable(selected = on, enabled = enabled, role = Role.RadioButton) {
                        if (!on) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onSelect(i)
                    }.padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
            ) {
                if (dot != null) Box(Modifier.size(6.dp).clip(CircleShape).background(dot))
                AutoSizeText(label, color = if (on) Brand.accent else if (enabled) Brand.muted else Brand.faint, maxFontSize = 13.5.sp,
                    minFontSize = 10.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f, fill = false))
            }
        }
    }
}

/**
 * A tile that is one of a set of states or actions (window open / vent / close, a mode). On = a tint of [color]
 * with its edge; off = a plain card.
 */
@Composable
fun StudioChoiceTile(
    icon: ImageVector, label: String, selected: Boolean, modifier: Modifier = Modifier, color: Color = Brand.accent,
    onClick: () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val shape = MaterialTheme.shapes.medium
    val tint by animateColorAsState(if (selected) color else Brand.text, label = "tileTint")
    val bg by animateColorAsState(if (selected) Brand.tint(color) else Brand.surface2, label = "tileBg")
    val edge by animateColorAsState(if (selected) color else Color.Transparent, label = "tileEdge")
    Column(
        modifier.heightIn(min = 76.dp).clip(shape).background(bg)
            .border(1.dp, edge, shape)
            .selectable(selected = selected, role = Role.Button) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            }.padding(horizontal = 6.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
    ) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(22.dp))
        AutoSizeText(label, color = tint, maxFontSize = 13.sp, minFontSize = 9.5.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.fillMaxWidth())
    }
}

/** Minus, a value, plus. [minusDescription] / [plusDescription] are what a screen reader says for the buttons. */
@Composable
fun StudioStepper(
    value: String, minus: String, plus: String, minusDescription: String, plusDescription: String, modifier: Modifier = Modifier,
    minusEnabled: Boolean = true, plusEnabled: Boolean = true, onMinus: () -> Unit, onPlus: () -> Unit,
) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        StudioStepButton(minus, minusDescription, minusEnabled, onMinus)
        Text(value, fontFamily = Brand.display, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Brand.text,
            textAlign = TextAlign.Center, maxLines = 1, softWrap = false, modifier = Modifier.defaultMinSize(minWidth = 76.dp))
        StudioStepButton(plus, plusDescription, plusEnabled, onPlus)
    }
}

@Composable
private fun StudioStepButton(symbol: String, description: String, enabled: Boolean, onClick: () -> Unit) {
    val haptic = LocalHapticFeedback.current
    Box(
        Modifier.size(48.dp).clip(MaterialTheme.shapes.small).background(Brand.surface2)
            .clickable(enabled = enabled, role = Role.Button) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            }.semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) { Text(symbol, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = if (enabled) Brand.text else Brand.faint) }
}

/** A small label over a value: one figure of a row of figures. The value shrinks to stay on one line. */
@Composable
fun StudioStat(label: String, value: String, modifier: Modifier = Modifier, color: Color = Brand.text, sub: String? = null) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(label, fontSize = 12.sp, color = Brand.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        AutoSizeText(value, color = color, maxFontSize = 16.sp, minFontSize = 11.sp, fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Start, modifier = Modifier.fillMaxWidth())
        if (sub != null) Text(sub, fontSize = 12.sp, color = Brand.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** A tinted note: an explanation, a warning ([color] = energy) or an error ([color] = crit). */
@Composable
fun StudioNote(text: String, modifier: Modifier = Modifier, color: Color = Brand.accent, icon: ImageVector? = null) {
    val shape = MaterialTheme.shapes.small
    Row(
        modifier.fillMaxWidth().clip(shape).background(Brand.tint(color)).border(1.dp, color.copy(alpha = 0.45f), shape).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (icon != null) Icon(icon, null, tint = color, modifier = Modifier.size(20.dp))
        Text(text, fontSize = 13.sp, color = Brand.text, modifier = Modifier.weight(1f))
    }
}

/** The app's slider: accent track and a round thumb ringed in the card colour. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StudioSlider(
    value: Float, onValueChange: (Float) -> Unit, modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f, steps: Int = 0, enabled: Boolean = true,
    color: Color = Brand.accent, onValueChangeFinished: (() -> Unit)? = null,
) {
    Slider(
        value = value, onValueChange = onValueChange, modifier = modifier, enabled = enabled, valueRange = valueRange, steps = steps,
        onValueChangeFinished = onValueChangeFinished,
        colors = SliderDefaults.colors(thumbColor = color, activeTrackColor = color, inactiveTrackColor = Brand.surface3),
        thumb = {
            Box(Modifier.size(24.dp).clip(CircleShape).background(Brand.surface).padding(3.dp).clip(CircleShape)
                .background(if (enabled) color else Brand.faint))
        },
        track = { st ->
            val span = (st.valueRange.endInclusive - st.valueRange.start).takeIf { it > 0f } ?: 1f
            val f = ((st.value - st.valueRange.start) / span).coerceIn(0f, 1f)
            Box(Modifier.fillMaxWidth().height(6.dp).clip(CircleShape).background(Brand.surface3)) {
                Box(Modifier.fillMaxWidth(f).height(6.dp).clip(CircleShape).background(if (enabled) color else Brand.faint))
            }
        },
    )
}

/** The app's text field: rounded, filled with the raised panel colour, accent outline when focused. */
@Composable
fun StudioTextField(
    value: String, onValueChange: (String) -> Unit, label: String, modifier: Modifier = Modifier,
    singleLine: Boolean = true, enabled: Boolean = true, isError: Boolean = false,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    supportingText: String? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
) {
    OutlinedTextField(
        value = value, onValueChange = onValueChange, modifier = modifier.fillMaxWidth(), singleLine = singleLine, enabled = enabled,
        isError = isError, label = { Text(label) }, keyboardOptions = keyboardOptions, visualTransformation = visualTransformation,
        supportingText = supportingText?.let { { Text(it) } }, trailingIcon = trailingIcon, shape = MaterialTheme.shapes.small,
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = Brand.surface2, unfocusedContainerColor = Brand.surface2, disabledContainerColor = Brand.surface2,
            errorContainerColor = Brand.surface2,
            focusedBorderColor = Brand.accent, unfocusedBorderColor = Color.Transparent, disabledBorderColor = Color.Transparent,
            errorBorderColor = Brand.crit,
            focusedLabelColor = Brand.accent, unfocusedLabelColor = Brand.muted, cursorColor = Brand.accent,
            focusedTextColor = Brand.text, unfocusedTextColor = Brand.text,
        ),
    )
}

/**
 * A bottom sheet in the Studio look: page-coloured ground so the cards inside stand out, a title row, content
 * that scrolls and stays clear of the system navigation bar.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StudioSheet(
    onDismiss: () -> Unit, title: String, subtitle: String? = null,
    trailing: (@Composable () -> Unit)? = null, content: @Composable ColumnScope.() -> Unit,
) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss, sheetState = sheet,
        containerColor = Brand.bg, shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = 12.dp).padding(bottom = 22.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            StudioSheetHeader(title, subtitle, trailing)
            content()
        }
    }
}

/** The title row of a sheet (for sheets that build their own ModalBottomSheet). */
@Composable
fun StudioSheetHeader(title: String, subtitle: String? = null, trailing: (@Composable () -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, fontFamily = Brand.display, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Brand.text)
            if (subtitle != null) Text(subtitle, fontSize = 13.sp, color = Brand.muted)
        }
        trailing?.invoke()
    }
}
