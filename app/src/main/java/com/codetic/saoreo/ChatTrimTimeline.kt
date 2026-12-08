package com.codetic.saoreo

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlin.math.abs

internal data class DraftTrimRange(val start: Long, val end: Long) {
    val duration get() = (end - start).coerceAtLeast(0L)
}

internal enum class DraftTrimEdge { START, END, SCRUB }
internal data class DraftPreviewSeek(val position: Long, val revision: Long)

internal fun moveTrimEdge(range: DraftTrimRange, edge: DraftTrimEdge, position: Long, duration: Long): DraftTrimRange {
    val total = duration.coerceAtLeast(0L)
    val gap = minOf(500L, total)
    return when (edge) {
        DraftTrimEdge.START -> range.copy(start = position.coerceIn(0L, (range.end - gap).coerceAtLeast(0L)))
        DraftTrimEdge.END -> range.copy(end = position.coerceIn((range.start + gap).coerceAtMost(total), total))
        DraftTrimEdge.SCRUB -> range
    }
}

internal fun previousTrimKeyframe(position: Long, keyframes: List<Long>): Long =
    keyframes.lastOrNull { it <= position } ?: 0L

internal fun draftTrimTime(milliseconds: Long): String {
    val time = milliseconds.coerceAtLeast(0L)
    val tenths = (time % 1000) / 100
    return chatMediaDuration(time) + if (tenths > 0) ".$tenths" else ""
}

internal fun estimateTrimBytes(original: Long, duration: Long, range: DraftTrimRange, buckets: LongArray, bucketMillis: Long): Long {
    if (duration <= 0L || range.duration >= duration) return original
    if (buckets.isEmpty() || bucketMillis <= 0L) return (original.toDouble() * range.duration / duration).toLong().coerceAtLeast(1L)
    val payload = buckets.sum().coerceAtLeast(1L)
    var selected = 0.0
    buckets.forEachIndexed { index, bytes ->
        val start = index * bucketMillis
        val end = minOf(duration, start + bucketMillis)
        val overlap = (minOf(range.end, end) - maxOf(range.start, start)).coerceAtLeast(0L)
        if (end > start && overlap > 0) selected += bytes.toDouble() * overlap / (end - start)
    }
    // MP4 container tables are written only when applying the trim. Estimate their overhead separately.
    val overhead = (original - payload).coerceAtLeast(0L).toDouble() * range.duration / duration
    return (selected + overhead).toLong().coerceIn(1L, original.coerceAtLeast(1L))
}

@Composable
internal fun ChatTrimTimeline(frames: List<Bitmap>, duration: Long, range: DraftTrimRange, enabled: Boolean,
    onRangeChange: (DraftTrimRange, DraftTrimEdge) -> Unit, onSeek: (Long) -> Unit,
    onFinish: (DraftTrimRange, DraftTrimEdge) -> Unit, modifier: Modifier = Modifier,
    onDraggingChanged: (Boolean) -> Unit = {}) {
    val accent = MaterialTheme.colorScheme.primary
    val gripColor = MaterialTheme.colorScheme.onPrimary
    val haptic = LocalHapticFeedback.current
    val latestRange by rememberUpdatedState(range)
    val latestChange by rememberUpdatedState(onRangeChange)
    val latestSeek by rememberUpdatedState(onSeek)
    val latestFinish by rememberUpdatedState(onFinish)
    val latestDragging by rememberUpdatedState(onDraggingChanged)
    val total = duration.coerceAtLeast(1L)
    fun accessibleMove(edge: DraftTrimEdge, delta: Long): Boolean {
        if (!enabled) return false
        val current = latestRange
        val target = (if (edge == DraftTrimEdge.START) current.start else current.end) + delta
        val next = moveTrimEdge(current, edge, target, duration)
        latestChange(next, edge)
        latestFinish(next, edge)
        return true
    }
    Box(modifier.testTag("chat-trim-timeline").fillMaxWidth().height(48.dp).clip(RoundedCornerShape(10.dp))
        .background(Color(0xff27292d))
        .semantics {
            contentDescription = "Video trim timeline, ${draftTrimTime(range.start)} to ${draftTrimTime(range.end)}"
            customActions = listOf(
                CustomAccessibilityAction("Move start earlier") { accessibleMove(DraftTrimEdge.START, -500) },
                CustomAccessibilityAction("Move start later") { accessibleMove(DraftTrimEdge.START, 500) },
                CustomAccessibilityAction("Move end earlier") { accessibleMove(DraftTrimEdge.END, -500) },
                CustomAccessibilityAction("Move end later") { accessibleMove(DraftTrimEdge.END, 500) })
        }
        .then(if (enabled) Modifier.systemGestureExclusion() else Modifier)
        .pointerInput(duration, enabled) {
            if (!enabled) return@pointerInput
            awaitEachGesture {
                val down = awaitFirstDown(pass = PointerEventPass.Initial)
                val inset = 8.5.dp.toPx().coerceAtMost(size.width / 2f)
                val travel = (size.width - 2 * inset).coerceAtLeast(1f)
                var working = latestRange
                val left = inset + travel * working.start.toFloat() / total
                val right = inset + travel * working.end.toFloat() / total
                val hit = 26.dp.toPx()
                val startDistance = abs(down.position.x - left)
                val endDistance = abs(down.position.x - right)
                val edge = when {
                    startDistance <= hit && startDistance <= endDistance -> DraftTrimEdge.START
                    endDistance <= hit -> DraftTrimEdge.END
                    else -> DraftTrimEdge.SCRUB
                }
                val anchor = when (edge) {
                    DraftTrimEdge.START -> left
                    DraftTrimEdge.END -> right
                    DraftTrimEdge.SCRUB -> down.position.x
                }
                var dragging = false
                if (edge != DraftTrimEdge.SCRUB) down.consume()
                try {
                    val pass = if (edge == DraftTrimEdge.SCRUB) PointerEventPass.Main else PointerEventPass.Initial
                    do {
                        val change = awaitPointerEvent(pass).changes.firstOrNull { it.id == down.id } ?: break
                        if (change.isConsumed) break
                        val delta = change.position.x - down.position.x
                        val position = ((anchor + delta - inset) / travel * total).toLong().coerceIn(0L, duration)
                        if (!change.pressed) {
                            if (dragging && edge != DraftTrimEdge.SCRUB) latestFinish(working, edge)
                            else if (!dragging) latestSeek(position.coerceIn(working.start, working.end))
                            change.consume()
                            break
                        }
                        if (!dragging && abs(delta) >= if (edge == DraftTrimEdge.SCRUB) viewConfiguration.touchSlop else 2.dp.toPx()) {
                            dragging = true
                            latestDragging(true)
                            if (edge != DraftTrimEdge.SCRUB)
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                        if (dragging) {
                            change.consume()
                            if (edge == DraftTrimEdge.SCRUB) latestSeek(position.coerceIn(working.start, working.end))
                            else {
                                working = moveTrimEdge(working, edge, position, duration)
                                latestChange(working, edge)
                            }
                        }
                    } while (true)
                } finally {
                    if (dragging) latestDragging(false)
                }
            }
        }) {
        if (frames.isNotEmpty()) Row(Modifier.fillMaxSize()) {
            frames.forEach { frame -> Image(frame.asImageBitmap(), null, Modifier.weight(1f).fillMaxHeight(), contentScale = ContentScale.Crop) }
        }
        Canvas(Modifier.fillMaxSize()) {
            val handleWidth = 17.dp.toPx().coerceAtMost(size.width)
            val inset = handleWidth / 2
            val travel = size.width - handleWidth
            val left = inset + travel * range.start.toFloat() / total
            val right = inset + travel * range.end.toFloat() / total
            drawRect(Color.Black.copy(alpha = .68f), size = Size(left, size.height))
            drawRect(Color.Black.copy(alpha = .68f), Offset(right, 0f), Size(size.width - right, size.height))
            val stroke = 2.dp.toPx()
            drawRoundRect(accent, topLeft = Offset(left + stroke / 2, stroke / 2),
                size = Size((right - left - stroke).coerceAtLeast(0f), size.height - stroke),
                cornerRadius = CornerRadius(8.dp.toPx()), style = Stroke(stroke))
            val handleHeight = size.height - 4.dp.toPx()
            val y = (size.height - handleHeight) / 2
            for (x in listOf(left - handleWidth / 2, right - handleWidth / 2)) {
                val at = x.coerceIn(0f, (size.width - handleWidth).coerceAtLeast(0f))
                drawRoundRect(accent, Offset(at, y), Size(handleWidth, handleHeight), CornerRadius(8.dp.toPx()))
                for (delta in listOf(-2.dp.toPx(), 2.dp.toPx())) {
                    val grip = at + handleWidth / 2 + delta
                    drawLine(gripColor, Offset(grip, size.height * .36f), Offset(grip, size.height * .64f),
                        2.dp.toPx(), StrokeCap.Round)
                }
            }
        }
    }
}
