package org.webrtc

import kotlin.math.abs
import kotlin.math.min

/** Camera2 normally exposes landscape sensor buffers even when the call is portrait. */
internal data class CallCaptureSize(val width: Int, val height: Int)

/** Prefer a native 16:9 size at the requested envelope, whatever the sensor's orientation. */
internal fun preferredCallCaptureSize(
    available: List<CallCaptureSize>, requestedWidth: Int, requestedHeight: Int,
): CallCaptureSize {
    val longSide = maxOf(requestedWidth, requestedHeight)
    val shortSide = minOf(requestedWidth, requestedHeight)
    val withinEnvelope = available.filter {
        it.width > 0 && it.height > 0 &&
            maxOf(it.width, it.height) <= longSide && minOf(it.width, it.height) <= shortSide
    }
    val wide = withinEnvelope.filter {
        maxOf(it.width, it.height).toLong() * 9 == minOf(it.width, it.height).toLong() * 16
    }
    return (wide.ifEmpty { withinEnvelope }).maxByOrNull { it.width.toLong() * it.height }
        ?: CallCaptureSize(requestedWidth, requestedHeight)
}


/** A camera frame's crop in sensor-buffer coordinates, before WebRTC applies its rotation. */
internal data class PortraitFrameCrop(val x: Int, val y: Int, val width: Int, val height: Int)

internal fun stableDeviceAngle(angle: Int, previous: Int): Int {
    if (angle !in 0..359) return previous
    val difference = abs(angle - previous)
    if (previous >= 0 && min(difference, 360 - difference) < 55) return previous
    return ((angle + 45) / 90 * 90) % 360
}

internal fun portraitFrameRotation(sensorAngle: Int, front: Boolean, deviceAngle: Int): Int =
    (sensorAngle + (if (front) -deviceAngle else deviceAngle) + 360) % 360

internal fun portraitFrameCrop(bufferWidth: Int, bufferHeight: Int, rotation: Int): PortraitFrameCrop? {
    val quarterTurn = rotation % 180 != 0
    val uprightWidth = if (quarterTurn) bufferHeight else bufferWidth
    val uprightHeight = if (quarterTurn) bufferWidth else bufferHeight
    // An even scale and even offsets keep the crop aligned for subsampled YUV too.
    val scale = min(uprightWidth / 9, uprightHeight / 16) / 2 * 2
    if (scale == 0) return null
    val width = scale * if (quarterTurn) 16 else 9
    val height = scale * if (quarterTurn) 9 else 16
    return PortraitFrameCrop((bufferWidth - width) / 4 * 2, (bufferHeight - height) / 4 * 2, width, height)
}

internal class PortraitCameraFrames(private val sensorAngle: Int?, private val front: Boolean) {
    private var previousWidth = 0
    private var previousHeight = 0
    private var previousRotation = -1
    private var crop: PortraitFrameCrop? = null

    fun deliver(frame: VideoFrame, deviceAngle: Int, consumer: (VideoFrame) -> Unit) {
        val rotation = if (deviceAngle < 0 || sensorAngle == null) frame.rotation
            else portraitFrameRotation(sensorAngle, front, deviceAngle)
        val buffer = frame.buffer
        val width = buffer.width
        val height = buffer.height
        if (width != previousWidth || height != previousHeight || rotation != previousRotation) {
            crop = portraitFrameCrop(width, height, rotation)
            previousWidth = width
            previousHeight = height
            previousRotation = rotation
        }
        val bounds = crop
        if ((bounds == null || bounds.width == width && bounds.height == height) && rotation == frame.rotation) {
            consumer(frame)
            return
        }
        val output = if (bounds == null || bounds.width == width && bounds.height == height) {
            buffer.retain()
            buffer
        } else {
            // Texture buffers compose the crop into the existing transform. No readback or resampling.
            buffer.cropAndScale(bounds.x, bounds.y, bounds.width, bounds.height, bounds.width, bounds.height)
        }
        val portrait = VideoFrame(output, rotation, frame.timestampNs)
        try { consumer(portrait) } finally { portrait.release() }
    }
}
