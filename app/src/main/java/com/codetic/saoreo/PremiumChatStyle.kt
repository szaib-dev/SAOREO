package com.codetic.saoreo

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance

internal data class PremiumChatColors(
    val voiceSurface: Color,
    val captionSurface: Color,
    val composerSurface: Color,
    val outline: Color,
    val text: Color,
    val metadata: Color,
    val receipt: Color,
    val waveform: Color,
    val waveformActive: Color,
    val control: Color,
    val controlActive: Color,
    val controlTint: Color,
    val chip: Color,
    val composerAction: Color,
    val composerActionTint: Color,
)

internal fun premiumChatColors(scheme: ColorScheme, dark: Boolean, outgoing: Boolean): PremiumChatColors {
    val base = scheme.surfaceContainer
    val accent = scheme.primary
    val secondary = scheme.secondary
    val voice = accent.copy(alpha = if (outgoing) .11f else .045f).compositeOver(base)
    val caption = secondary.copy(alpha = if (outgoing) .085f else .04f).compositeOver(base)
    val composer = secondary.copy(alpha = if (dark) .065f else .04f).compositeOver(scheme.surfaceContainerHigh)
    val stronger = accent.copy(alpha = if (dark) .23f else .17f).compositeOver(voice)
    val quieter = secondary.copy(alpha = .085f).compositeOver(voice)
    val chip = secondary.copy(alpha = .09f).compositeOver(voice)
    val action = lerp(accent, composer, if (dark) .23f else .12f)
    val text = scheme.onSurface
    return PremiumChatColors(
        voiceSurface = voice,
        captionSurface = caption,
        composerSurface = composer,
        outline = accent.copy(alpha = if (dark) .22f else .26f),
        text = text,
        metadata = chatContrast(scheme.onSurfaceVariant, text, 4.5f, listOf(voice, caption, chip, composer)),
        receipt = chatContrast(accent, text, 4.5f, listOf(voice, caption)),
        waveform = chatContrast(secondary.copy(alpha = .38f).compositeOver(voice), text, 3f, listOf(voice)),
        waveformActive = chatContrast(accent, text, 4.5f, listOf(voice)),
        control = quieter,
        controlActive = stronger,
        controlTint = chatContrast(accent, text, 4.5f, listOf(quieter, stronger, composer)),
        chip = chip,
        composerAction = action,
        composerActionTint = if (chatContrastRatio(Color.Black, action) >= 4.5f) Color.Black else Color.White,
    )
}

private fun chatContrast(color: Color, fallback: Color, ratio: Float, surfaces: List<Color>): Color {
    for (step in 0..10) {
        val blended = lerp(color, fallback, step / 10f)
        if (surfaces.all { chatContrastRatio(blended, it) >= ratio }) return blended
    }
    return fallback
}

internal fun chatContrastRatio(a: Color, b: Color): Float {
    val first = a.luminance()
    val second = b.luminance()
    return (maxOf(first, second) + .05f) / (minOf(first, second) + .05f)
}

@Composable
internal fun premiumChatColors(outgoing: Boolean = false) =
    premiumChatColors(MaterialTheme.colorScheme, LocalPairedDark.current, outgoing)
