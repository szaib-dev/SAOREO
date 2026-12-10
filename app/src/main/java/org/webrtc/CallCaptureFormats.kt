package org.webrtc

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
