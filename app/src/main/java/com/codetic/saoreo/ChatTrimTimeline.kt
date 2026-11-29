package com.codetic.saoreo

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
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
        .pointerInput(duration, enabled) {
            if (!enabled) return@pointerInput
            detectTapGestures { touch ->
                val position = (touch.x / size.width.coerceAtLeast(1) * total).toLong()
                latestSeek(position.coerceIn(latestRange.start, latestRange.end))
            }
        }
        .pointerInput(duration, enabled) {
            if (!enabled) return@pointerInput
            var edge = DraftTrimEdge.SCRUB
            var working = latestRange
            detectDragGestures(onDragStart = { touch ->
                latestDragging(true)
                working = latestRange
                val left = size.width * working.start.toFloat() / total
                val right = size.width * working.end.toFloat() / total
                val leftDistance = abs(touch.x - left)
                val rightDistance = abs(touch.x - right)
                val hit = 26.dp.toPx()
                edge = when {
                    leftDistance <= hit && leftDistance <= rightDistance -> DraftTrimEdge.START
                    rightDistance <= hit -> DraftTrimEdge.END
                    else -> DraftTrimEdge.SCRUB
                }
                if (edge != DraftTrimEdge.SCRUB) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            }, onDragEnd = {
                if (edge != DraftTrimEdge.SCRUB) latestFinish(working, edge)
                latestDragging(false)
            }, onDragCancel = {
                if (edge != DraftTrimEdge.SCRUB) latestFinish(working, edge)
                latestDragging(false)
            }) { change, _ ->
                change.consume()
                val position = (change.position.x / size.width.coerceAtLeast(1) * total).toLong().coerceIn(0L, duration)
                if (edge == DraftTrimEdge.SCRUB) latestSeek(position.coerceIn(working.start, working.end))
                else {
                    working = moveTrimEdge(working, edge, position, duration)
                    latestChange(working, edge)
                }
            }
        }) {
        if (frames.isNotEmpty()) Row(Modifier.fillMaxSize()) {
            frames.forEach { frame -> Image(frame.asImageBitmap(), null, Modifier.weight(1f).fillMaxHeight(), contentScale = ContentScale.Crop) }
        }
        Canvas(Modifier.fillMaxSize()) {
            val left = (size.width * range.start.toDouble() / total).toFloat().coerceIn(0f, size.width)
            val right = (size.width * range.end.toDouble() / total).toFloat().coerceIn(left, size.width)
            drawRect(Color.Black.copy(alpha = .68f), size = Size(left, size.height))
            drawRect(Color.Black.copy(alpha = .68f), Offset(right, 0f), Size(size.width - right, size.height))
            val stroke = 2.dp.toPx()
            drawRoundRect(accent, topLeft = Offset(left + stroke / 2, stroke / 2),
                size = Size((right - left - stroke).coerceAtLeast(0f), size.height - stroke),
                cornerRadius = CornerRadius(8.dp.toPx()), style = Stroke(stroke))
            val handleWidth = 17.dp.toPx()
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
