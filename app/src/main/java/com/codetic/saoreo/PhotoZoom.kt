package com.codetic.saoreo

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntSize
import kotlin.math.min

internal class PhotoZoom {
    var scale by mutableStateOf(1f)
        private set
    var translation by mutableStateOf(Offset.Zero)
        private set

    fun transform(next: Float, focus: Offset, pan: Offset, viewport: IntSize, image: Size) {
        val target = next.coerceIn(1f, 5f)
        val center = Offset(viewport.width / 2f, viewport.height / 2f)
        val anchor = focus - center
        val proposed = anchor + (translation - anchor) * (target / scale) + pan
        val fit = if (image.isSpecified && image.width.isFinite() && image.height.isFinite() && image.width > 0 && image.height > 0) {
            val factor = min(viewport.width / image.width, viewport.height / image.height)
            Size(image.width * factor, image.height * factor)
        } else Size(viewport.width.toFloat(), viewport.height.toFloat())
        val limitX = ((fit.width * target - viewport.width) / 2f).coerceAtLeast(0f)
        val limitY = ((fit.height * target - viewport.height) / 2f).coerceAtLeast(0f)
        translation = Offset(proposed.x.coerceIn(-limitX, limitX), proposed.y.coerceIn(-limitY, limitY))
        scale = target
    }

    suspend fun toggle(focus: Offset, viewport: IntSize, image: Size) {
        Animatable(scale).animateTo(if (scale > 1f) 1f else 2.5f, tween(200)) {
            transform(value, focus, Offset.Zero, viewport, image)
        }
    }

    fun reset() {
        translation = Offset.Zero
        scale = 1f
    }

    fun imageLayer() = Modifier.graphicsLayer {
        scaleX = scale
        scaleY = scale
        translationX = translation.x
        translationY = translation.y
    }
}

internal fun Modifier.photoTransform(zoom: PhotoZoom, enabled: Boolean, image: () -> Size, onTransform: () -> Unit = {}) =
    pointerInput(zoom, enabled) {
        if (!enabled) return@pointerInput
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            var transforming = false
            var previous = down.position
            do {
                val event = awaitPointerEvent()
                val active = event.changes.count { it.pressed }
                val position = event.changes.firstOrNull { it.id == down.id }?.position ?: previous
                if (active > 1 || (zoom.scale > 1f && (position - down.position).getDistance() > viewConfiguration.touchSlop)) {
                    transforming = true
                }
                if (transforming && active > 0) {
                    onTransform()
                    val centroid = event.calculateCentroid(useCurrent = false)
                    if (centroid.isSpecified) zoom.transform(zoom.scale * event.calculateZoom(), centroid,
                        event.calculatePan(), size, image())
                    event.changes.forEach { it.consume() }
                }
                previous = position
            } while (event.changes.any { it.pressed })
        }
    }
