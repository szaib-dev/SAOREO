package com.codetic.saoreo

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MediaTimeline(position: Long, duration: Long, enabled: Boolean, modifier: Modifier = Modifier.fillMaxWidth(),
    onInteract: () -> Unit = {}, onSeek: (Long) -> Unit) {
    var dragged by remember { mutableStateOf<Float?>(null) }
    val progress = dragged ?: if (duration > 0) (position.toDouble() / duration).toFloat().coerceIn(0f, 1f) else 0f
    val foreground = LocalContentColor.current
    val track = foreground.copy(alpha = .23f)
    val active = if (enabled) Lime else foreground.copy(alpha = .62f)
    Column(modifier) {
        VideoSeekBar(progress, enabled && duration > 0, Modifier.fillMaxWidth(), active, track,
            onScrub = { dragged = it; onInteract() },
            onFinished = {
                val target = dragged
                dragged = null
                if (enabled && target != null) onSeek((target.toDouble() * duration).toLong())
                onInteract()
            })
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(playbackTime(dragged?.let { (it.toDouble() * duration).toLong() } ?: position),
                style = MaterialTheme.typography.labelSmall, color = foreground.copy(alpha = .82f))
            Text(if (duration > 0) playbackTime(duration) else "–:––",
                style = MaterialTheme.typography.labelSmall, color = foreground.copy(alpha = .82f))
        }
    }
}


@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VideoSeekBar(
    fraction: Float,
    enabled: Boolean,
    modifier: Modifier,
    active: Color,
    track: Color,
    thumbSize: Dp = 10.dp,
    trackHeight: Dp = 2.dp,
    onScrub: (Float) -> Unit,
    onFinished: () -> Unit,
) {
    val progress = fraction.coerceIn(0f, 1f)
    Box(modifier.height(44.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.matchParentSize()) {
            val radius = (thumbSize.toPx() / 2).coerceAtMost(size.width / 2)
            val reversed = layoutDirection == LayoutDirection.Rtl
            val start = Offset(if (reversed) size.width - radius else radius, center.y)
            val end = Offset(if (reversed) radius else size.width - radius, center.y)
            val thumb = Offset(start.x + (end.x - start.x) * progress, center.y)
            val stroke = trackHeight.toPx()
            drawLine(track, start, end, stroke, StrokeCap.Round)
            if (progress > 0f) drawLine(active, start, thumb, stroke, StrokeCap.Round)
            drawCircle(active, radius, thumb)
        }
        Slider(progress, onScrub, Modifier.matchParentSize()
            .semantics { contentDescription = "Playback position" }, enabled = enabled,
            onValueChangeFinished = onFinished,
            thumb = { Spacer(Modifier.size(thumbSize)) },
            track = { Spacer(Modifier.fillMaxWidth().height(trackHeight)) })
    }
}
