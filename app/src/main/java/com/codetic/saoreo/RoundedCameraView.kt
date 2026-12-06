package com.codetic.saoreo

import android.content.Context
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.SurfaceTexture
import android.view.TextureView
import android.view.View
import android.view.ViewOutlineProvider
import org.webrtc.EglBase
import org.webrtc.EglRenderer
import org.webrtc.GlRectDrawer
import org.webrtc.VideoFrame
import org.webrtc.VideoSink

/** A texture is composited with the surrounding view, including the preview's rounded outline. */
internal class RoundedCameraView(context: Context, eglContext: EglBase.Context, rounded: Boolean = true) :
    TextureView(context), TextureView.SurfaceTextureListener, VideoSink {
    private val renderer = EglRenderer("Together rounded preview")
    private var fill = false
    private var released = false
    @Volatile private var sourceAspect = 0f
    @Volatile private var lastFrame = 0L
    @Volatile private var continuousFramesSince = 0L
    private var lastSurfaceUpdate = 0L
    var onRendered: (() -> Unit)? = null

    init {
        renderer.init(eglContext, EglBase.CONFIG_PLAIN, GlRectDrawer())
        surfaceTextureListener = this
        clipToOutline = rounded
        val radius = 20 * resources.displayMetrics.density
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, radius)
            }
        }
    }

    fun configure(fill: Boolean, mirror: Boolean) {
        renderer.setMirror(mirror)
        if (this.fill != fill) {
            this.fill = fill
            updateLayout()
        }
    }

    override fun onFrame(frame: VideoFrame) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (continuousFramesSince == 0L || now - lastFrame >= 2000) continuousFramesSince = now
        lastFrame = now
        val aspect = frame.rotatedWidth.toFloat() / frame.rotatedHeight.coerceAtLeast(1)
        if (kotlin.math.abs(aspect - sourceAspect) > .015f) {
            sourceAspect = aspect
            post(::updateLayout)
        }
        renderer.onFrame(frame)
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        if (!released) {
            lastSurfaceUpdate = android.os.SystemClock.elapsedRealtime()
            updateLayout()
            renderer.createEglSurface(texture)
        }
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = updateLayout()
    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {
        lastSurfaceUpdate = android.os.SystemClock.elapsedRealtime()
        onRendered?.invoke()
    }
    fun stalled(): Boolean {
        val now = android.os.SystemClock.elapsedRealtime()
        val progressSince = maxOf(lastSurfaceUpdate, continuousFramesSince)
        return !released && isAvailable && isShown && lastFrame > 0 &&
            now - lastFrame < 2000 && progressSince > 0 && now - progressSince >= 7000
    }

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        if (released) return true
        renderer.releaseEglSurface { texture.release() }
        return false
    }

    private fun updateLayout() {
        if (released || width == 0 || height == 0) return
        val geometry = callViewport(width, height, sourceAspect, fill)
        renderer.setLayoutAspectRatio(geometry.renderAspect)
        setTransform(Matrix().apply { setScale(geometry.scaleX, geometry.scaleY, width / 2f, height / 2f) })
    }

    fun release() {
        released = true
        renderer.release()
    }
}
