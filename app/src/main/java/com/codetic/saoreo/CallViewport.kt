package com.codetic.saoreo

/** Call chat must not change the camera's aspect-fit/fill policy. */
internal fun mainCallVideoFill(portraitWindow: Boolean, screenSharing: Boolean): Boolean =
    portraitWindow && !screenSharing

internal data class CallViewport(val renderAspect: Float, val scaleX: Float, val scaleY: Float)

/** Resolution-independent viewport geometry; dimensions are already rotation-adjusted. */
internal fun callViewport(viewWidth: Int, viewHeight: Int, sourceAspect: Float, fill: Boolean): CallViewport {
    val viewport = viewWidth.coerceAtLeast(1).toFloat() / viewHeight.coerceAtLeast(1)
    val source = sourceAspect.takeIf { it.isFinite() && it > 0 } ?: viewport
    return if (fill) CallViewport(viewport, 1f, 1f)
    else CallViewport(source, minOf(1f, source / viewport), minOf(1f, viewport / source))
}
