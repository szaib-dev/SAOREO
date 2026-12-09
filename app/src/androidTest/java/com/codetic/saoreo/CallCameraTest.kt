package com.codetic.saoreo

import android.Manifest
import android.content.pm.ActivityInfo
import android.view.Surface
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.test.core.app.ActivityScenario
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Handler
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.webrtc.VideoSink
import java.util.concurrent.atomic.AtomicInteger

class CallCameraTest {
    /** The emulator host supplies gravity vectors on each CALL_DISPLAY_ANGLE message. */
    @Test fun callAndQueuePreviewsFollowReversePortraitWithAutoRotateOff() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assumeTrue(InstrumentationRegistry.getArguments().getString("driveCallDisplayRotation") == "true")
        val fullCall = mutableStateOf(true)
        val scenario = ActivityScenario.launch(TogetherActivity::class.java)
        try {
            scenario.onActivity { activity ->
                activity.setContent {
                    TogetherWindow(fullscreen = false, callView = fullCall.value, videoCall = fullCall.value,
                        inlinePreview = !fullCall.value, immersiveVideo = fullCall.value) {}
                }
            }
            suspend fun verify(angle: Int, rotation: Int, orientation: Int) {
                android.util.Log.i("SAOREO_ORIENTATION", "CALL_DISPLAY_ANGLE $angle")
                withTimeout(15_000) {
                    var ready = false
                    while (!ready) {
                        scenario.onActivity {
                            ready = it.requestedOrientation == orientation && it.display?.rotation == rotation
                        }
                        if (!ready) delay(100)
                    }
                }
                android.util.Log.i("SAOREO_ORIENTATION", "CALL_DISPLAY_PASS $angle rotation=$rotation")
            }
            verify(0, Surface.ROTATION_0, ActivityInfo.SCREEN_ORIENTATION_PORTRAIT)
            verify(180, Surface.ROTATION_180, ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT)
            scenario.onActivity { fullCall.value = false }
            verify(180, Surface.ROTATION_180, ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT)
            verify(0, Surface.ROTATION_0, ActivityInfo.SCREEN_ORIENTATION_PORTRAIT)
        } finally { scenario.close() }
    }

    /** The emulator host supplies gravity vectors on each CAMERA_ANGLE message. */
    @Test fun physicalRotationsKeepTheCameraTrackUprightAndPortrait() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assumeTrue(InstrumentationRegistry.getArguments().getString("drivePhysicalRotation") == "true")
        val app = ApplicationProvider.getApplicationContext<SaoreoApp>()
        for (permission in listOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)) {
            instrumentation.uiAutomation.grantRuntimePermission(app.packageName, permission)
        }
        val cameras = org.webrtc.Camera2Enumerator(app)
        val lens = cameras.deviceNames.firstOrNull(cameras::isFrontFacing) ?: cameras.deviceNames.first()
        val orientation = app.getSystemService(CameraManager::class.java).getCameraCharacteristics(lens)
            .get(CameraCharacteristics.SENSOR_ORIENTATION) ?: error("Missing sensor orientation")
        val front = cameras.isFrontFacing(lens)

        withContext(Dispatchers.Main) {
            val session = TogetherSession(app)
            val call = session.callController
            val frames = kotlinx.coroutines.channels.Channel<Triple<Int, Int, Int>>(capacity = 16,
                onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST)
            val track = requireNotNull(call.state.value.localVideo)
            val sink = VideoSink { frame ->
                frames.trySend(Triple(frame.rotation, frame.rotatedWidth, frame.rotatedHeight))
            }
            track.addSink(sink)
            try {
                call.start(true)
                for (angle in listOf(0, 90, 180, 270, 0)) {
                    android.util.Log.i("SAOREO_ORIENTATION", "CAMERA_ANGLE $angle")
                    val expected = (orientation + (if (front) -angle else angle) + 360) % 360
                    withTimeout(12_000) {
                        var consecutive = 0
                        while (consecutive < 5) {
                            val (rotation, width, height) = frames.receive()
                            if (rotation == expected) {
                                assertEquals(width * 16, height * 9)
                                consecutive++
                            } else consecutive = 0
                        }
                    }
                    android.util.Log.i("SAOREO_ORIENTATION", "CAMERA_PASS $angle rotation=$expected")
                }
                assertSame(track, call.state.value.localVideo)
                assertNull(call.state.value.error)
            } finally {
                track.removeSink(sink)
                call.close()
                session.leave()
                frames.close()
            }
        }
    }

    @Test fun sharedPauseStopsCameraFramesAndResumesOnlyAnEnabledCamera() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<SaoreoApp>()
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        automation.grantRuntimePermission(app.packageName, Manifest.permission.CAMERA)
        automation.grantRuntimePermission(app.packageName, Manifest.permission.RECORD_AUDIO)
        withContext(Dispatchers.Main) {
            val session = TogetherSession(app)
            val call = session.callController
            val frames = AtomicInteger()
            val landscapeFrames = AtomicInteger()
            val sink = VideoSink { frame ->
                if (frame.rotatedWidth >= frame.rotatedHeight) landscapeFrames.incrementAndGet()
                frames.incrementAndGet()
            }
            val track = requireNotNull(call.state.value.localVideo)
            track.addSink(sink)
            try {
                call.start(true)
                withTimeout(15_000) { while (frames.get() < 3) delay(50) }
                call.setSharedVideoPaused(true)
                assertTrue(call.state.value.videoPaused)
                assertTrue(call.state.value.mic)
                assertFalse(track.enabled())
                call.setSharedVideoPaused(false)
                val before = frames.get()
                withTimeout(15_000) { while (frames.get() < before + 3) delay(50) }
                assertTrue(call.state.value.camera)
                assertEquals(0, landscapeFrames.get())
                call.camera(false)
                call.setSharedVideoPaused(true)
                call.setSharedVideoPaused(false)
                assertFalse(call.state.value.camera)
                assertFalse(track.enabled())
            } finally {
                track.removeSink(sink)
                call.close()
                session.leave()
            }
        }
    }

    @Test fun switchingToTheRearCameraKeepsFlashRequestedAndResumesFramesOnTheSameTrack() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<SaoreoApp>()
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        automation.grantRuntimePermission(app.packageName, Manifest.permission.CAMERA)
        automation.grantRuntimePermission(app.packageName, Manifest.permission.RECORD_AUDIO)
        val manager = app.getSystemService(CameraManager::class.java)
        val characteristics = manager.cameraIdList.associateWith(manager::getCameraCharacteristics)
        val front = characteristics.entries.firstOrNull {
            it.value.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
        }?.key
        val rear = characteristics.entries.firstOrNull {
            it.value.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK &&
                it.value.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        }?.key
        assumeTrue(front != null && rear != null)
        val unavailable = mutableSetOf<String>()
        val availability = object : CameraManager.AvailabilityCallback() {
            override fun onCameraUnavailable(cameraId: String) { unavailable += cameraId }
            override fun onCameraAvailable(cameraId: String) { unavailable -= cameraId }
        }
        manager.registerAvailabilityCallback(availability, Handler(Looper.getMainLooper()))
        withContext(Dispatchers.Main) {
            val session = TogetherSession(app)
            val call = session.callController
            val frames = AtomicInteger()
            val landscapeFrames = AtomicInteger()
            val sink = VideoSink { frame ->
                if (frame.rotatedWidth >= frame.rotatedHeight) landscapeFrames.incrementAndGet()
                frames.incrementAndGet()
            }
            val track = requireNotNull(call.state.value.localVideo)
            track.addSink(sink)
            try {
                call.start(true)
                withTimeout(15_000) { while (front !in unavailable || frames.get() < 3) delay(50) }
                call.torch(true)
                call.flip()
                withTimeout(15_000) { while (rear !in unavailable || front in unavailable) delay(50) }
                val before = frames.get()
                withTimeout(15_000) { while (frames.get() < before + 3) delay(50) }
                assertTrue(call.state.value.active)
                assertTrue(call.state.value.torch)
                assertSame(track, call.state.value.localVideo)
                assertEquals(0, landscapeFrames.get())
                assertNull(call.state.value.error)
                call.torch(false)
                assertFalse(call.state.value.torch)
                call.stop()
                withTimeout(15_000) { while (rear in unavailable) delay(50) }
            } finally {
                track.removeSink(sink)
                call.close()
                session.leave()
                manager.unregisterAvailabilityCallback(availability)
            }
        }
    }
}
