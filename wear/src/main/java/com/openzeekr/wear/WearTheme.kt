package com.openzeekr.wear

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.wear.compose.material.Colors
import androidx.wear.compose.material.MaterialTheme

/** Studio dark colours on a black watch background. */
object Oz {
    val bg = Color(0xFF000000)
    val surface = Color(0xFF1C1F22)
    val surface2 = Color(0xFF25292D)
    val surface3 = Color(0xFF30363C)
    val line = Color(0xFF363B40)
    val text = Color(0xFFF0F2F4)
    val muted = Color(0xFFADB5BD)
    val faint = Color(0xFF8B959F)
    val accent = Color(0xFFA1C6E7)
    val onAccent = Color(0xFF132434)
    val energy = Color(0xFFF1C36F)
    val onEnergy = Color(0xFF342403)
    val good = Color(0xFF83CFAB)
    val onGood = Color(0xFF092A1B)
    val crit = Color(0xFFFF9191)
    val neon = Color(0xFF31E08A)

    /** The soft light the rendered car stands in (the same one as on the phone's dark home screen). */
    val pool = Color(0xFF96ACC4)

    /** A quiet fill of [c] for "this is on" surfaces. */
    fun tint(c: Color): Color = Color(
        surface.red + (c.red - surface.red) * 0.18f,
        surface.green + (c.green - surface.green) * 0.18f,
        surface.blue + (c.blue - surface.blue) * 0.18f,
        1f,
    )

    /** Headline face. One variable font file; every weight used is declared so none is faked. */
    @OptIn(ExperimentalTextApi::class)
    val display: FontFamily = FontFamily(listOf(500, 600, 700).map { w ->
        Font(com.openzeekr.core.R.font.inter_variable, weight = FontWeight(w), variationSettings = FontVariation.Settings(FontVariation.weight(w)))
    })
}

@Composable
fun OzWearTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colors = Colors(
            primary = Oz.accent, primaryVariant = Oz.accent, onPrimary = Oz.onAccent,
            secondary = Oz.good, secondaryVariant = Oz.good, onSecondary = Oz.onGood,
            background = Oz.bg, onBackground = Oz.text,
            surface = Oz.surface, onSurface = Oz.text, onSurfaceVariant = Oz.muted,
            error = Oz.crit, onError = Color(0xFF3D1010),
        ),
        content = content,
    )
}
