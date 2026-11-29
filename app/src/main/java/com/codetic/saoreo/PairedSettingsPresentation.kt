package com.codetic.saoreo

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@Composable
internal fun PairedDetailsTheme(content: @Composable () -> Unit) {
    val current = MaterialTheme.colorScheme
    val selected = Color(LocalPairedTheme.current.bubble)
    val dark = LocalPairedDark.current
    val accent = if (dark && selected.luminance() < .28f) lerp(selected, Color.White, .43f)
        else if (!dark && selected.luminance() > .35f) lerp(selected, Color.Black, .45f) else selected
    MaterialTheme(colorScheme = current.copy(primary = accent,
        onPrimary = if (accent.luminance() > .179f) Color.Black else Color.White,
        primaryContainer = accent.copy(alpha = .16f).compositeOver(current.background),
        onPrimaryContainer = accent,
        surfaceContainer = current.onSurface.copy(alpha = .045f).compositeOver(current.background),
        surfaceContainerHigh = current.onSurface.copy(alpha = .075f).compositeOver(current.background)), content = content)
}

@Composable
internal fun TogetherDetailsHeader(title: String, back: () -> Unit) {
    Row(Modifier.fillMaxWidth().statusBarsPadding().height(58.dp).padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        IconButton(back, Modifier.size(44.dp)) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") }
        Text(title, style = MaterialTheme.typography.titleLarge)
    }
}

@Composable
internal fun TogetherSettingRow(label: String, icon: Int, subtitle: String? = null, destructive: Boolean = false,
    emphasized: Boolean = false, action: (() -> Unit)? = null, trailing: (@Composable () -> Unit)? = null) {
    val colors = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    val shape = RoundedCornerShape(17.dp)
    val fill = when {
        destructive -> colors.error.copy(alpha = .075f).compositeOver(colors.background)
        emphasized -> colors.primary.copy(alpha = .065f).compositeOver(colors.background)
        else -> colors.onSurface.copy(alpha = .035f).compositeOver(colors.background)
    }
    val foreground = if (destructive) colors.error else colors.onSurface
    Surface(Modifier.fillMaxWidth().clip(shape).then(if (action != null) Modifier.clickable {
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); action()
    } else Modifier), shape = shape, color = fill, contentColor = foreground,
        border = BorderStroke(1.dp, (if (destructive) colors.error else if (emphasized) colors.primary else colors.onSurface)
            .copy(alpha = if (destructive || emphasized) .20f else .075f))) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Surface(Modifier.size(36.dp), shape = CircleShape, color = colors.onSurface.copy(alpha = .047f), contentColor = if (destructive) foreground else colors.onSurfaceVariant) {
                Box(contentAlignment = Alignment.Center) { Icon(painterResource(icon), null, Modifier.size(21.dp)) }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(label, color = foreground, style = MaterialTheme.typography.titleSmall)
                if (subtitle != null) Text(subtitle, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
            if (trailing != null) trailing()
            else if (action != null && !destructive) Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null,
                Modifier.size(20.dp), tint = colors.onSurfaceVariant)
        }
    }
}

@Composable
internal fun TogetherSettingToggle(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit, enabled: Boolean = true) {
    Switch(checked, onCheckedChange, modifier = Modifier.scale(.84f).semantics { contentDescription = label }, enabled = enabled)
}

@Composable
internal fun TogetherSettingSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(17.dp),
        color = colors.onSurface.copy(alpha = .035f).compositeOver(colors.background), contentColor = colors.onSurface,
        border = BorderStroke(1.dp, colors.onSurface.copy(alpha = .075f))) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            content()
        }
    }
}
