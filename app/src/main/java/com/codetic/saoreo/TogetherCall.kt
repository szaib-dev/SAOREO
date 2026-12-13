package com.codetic.saoreo

import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.projection.MediaProjection
import android.net.ConnectivityManager
import android.net.Network
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import org.webrtc.*
import org.webrtc.audio.JavaAudioDeviceModule

internal data class VideoUpgrade(val id: String, val incoming: Boolean, val until: Long,
    val acceptedLocally: Boolean = false, val acknowledge: Boolean = false)

internal const val CALL_ESTABLISHING = "Establishing call…"
internal const val CALL_RECONNECTING = "Reconnecting…"

internal data class TogetherCallState(val active: Boolean = false, val mic: Boolean = false, val camera: Boolean = false,
    val connection: String = "Call is off", val localVideo: VideoTrack? = null, val remoteVideo: VideoTrack? = null,
    val output: String = "Phone audio", val input: String = "System default", val sharing: Boolean = false,
    val remoteMuted: Boolean = false, val torch: Boolean = false, val hasTorch: Boolean = false, val error: String? = null, val remoteBackground: Boolean = false, val remoteSharing: Boolean = false,
    val partnerMicMuted: Boolean = false,
    val retryAvailable: Boolean = false, val connectedAtMs: Long = 0L,
    val qualityMode: CallQualityMode = CallQualityMode.AUTOMATIC, val mediaWarning: String? = null,
    val incomingPreviewReady: Boolean = false,
    val outputDeviceId: Int? = null, val inputDeviceId: Int? = null, val audioDeviceRevision: Int = 0,
    val videoUpgraded: Boolean = false, val videoUpgrade: VideoUpgrade? = null, val videoRenderRevision: Int = 0,
    val chatSessionId: String? = null, val videoPaused: Boolean = false, val frontCamera: Boolean = false)

/** One peer connection per private room; signaling travels through the authenticated room socket. */
internal class TogetherCall(private val context: Context, private val session: TogetherSession, private val forceRelay: Boolean = false,
    private val identity: CallIdentity = CallIdentity(context),
) : AutoCloseable {
    private val main = Handler(Looper.getMainLooper())
    private fun callTransportNeeded() = mutable.value.active || session.state.value.warmingCall
    private val qualityPreferences = context.getSharedPreferences("saoreo_call_video", Context.MODE_PRIVATE)
    private val initialQuality = CallQualityMode.entries.firstOrNull {
        it.name == qualityPreferences.getString("mode", null)
    } ?: if (qualityPreferences.getString("mode", null) == "MAXIMUM") CallQualityMode.FHD else CallQualityMode.AUTOMATIC
    private val mutable = MutableStateFlow(TogetherCallState(qualityMode = initialQuality))
    private val diagnosticsState = MutableStateFlow<String?>(context.getSharedPreferences("saoreo_call_diagnostics", Context.MODE_PRIVATE).getString("recent", null))
    val videoDiagnostics = diagnosticsState.asStateFlow()
    val state = mutable.asStateFlow()
    internal fun activeChatSession(): String? {
        val room = session.state.value
        return mutable.value.chatSessionId?.takeIf { mutable.value.active && room.pairKind != null }
    }
    val egl: EglBase = EglBase.create()
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val proximityLock = context.getSystemService(PowerManager::class.java).let { power ->
        if (power.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)) runCatching {
            power.newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, "${context.packageName}:call-proximity").apply { setReferenceCounted(false) }
        }.getOrNull() else null
    }
    private fun updateProximity() {
        val state = mutable.value
        val room = session.state.value
        val remoteCamera = room.members.any { it.id != room.member && it.camera }
        val enabled = useCallProximity(state.active, room.pairKind == PairKind.AUDIO && !state.videoUpgraded,
            state.camera || remoteCamera, state.sharing || state.remoteSharing,
            audioManager.communicationDevice?.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE)
        runCatching {
            proximityLock?.let { lock ->
                if (enabled && !lock.isHeld) lock.acquire()
                else if (!enabled && lock.isHeld) lock.release()
            }
        }
    }
    private val routeListener = AudioManager.OnCommunicationDeviceChangedListener { refreshOutput() }
    private val audioActivityState = MutableStateFlow(0f)
    val audioActivity = audioActivityState.asStateFlow()
    private var activityVisible = false
    private var activityEpoch = 0
    private val sampleAudio = object : Runnable {
        override fun run() {
            if (!activityVisible || !mutable.value.active) return
            val current = peer
            if (current == null) { main.postDelayed(this, 300); return }
            val generation = peerGeneration
            val epoch = activityEpoch
            val audioState = mutable.value
            current.getStats { report ->
                val level = report.statsMap.values.asSequence().filter {
                    (it.members["kind"] ?: it.members["mediaType"]) == "audio" &&
                        (it.type == "media-source" && audioState.mic || it.type == "inbound-rtp" && !audioState.remoteMuted)
                }.mapNotNull { (it.members["audioLevel"] as? Number)?.toFloat() }.filter { it.isFinite() }.maxOrNull() ?: 0f
                main.post {
                    if (activityVisible && epoch == activityEpoch && mutable.value.active) {
                        audioActivityState.value = if (generation == peerGeneration)
                            (kotlin.math.sqrt(level.coerceIn(0f, 1f)) * 1.6f).coerceIn(0f, 1f) else 0f
                        main.postDelayed(this, 220)
                    }
                }
            }
        }
    }
    fun showAudioActivity(visible: Boolean) {
        activityVisible = visible
        activityEpoch++
        main.removeCallbacks(sampleAudio)
        if (visible) main.post(sampleAudio) else audioActivityState.value = 0f
    }
    private val oldMode = audioManager.mode
    private val adm: JavaAudioDeviceModule
    private val factory: PeerConnectionFactory
    private val audioSource: AudioSource
    private var remoteAudio: AudioTrack? = null
    private val audioTrack: AudioTrack
    private val videoSource: VideoSource
    private val videoTrack: VideoTrack
    private val incomingTrack: VideoTrack
    private val incomingPreview = IncomingPreviewLease()
    private var continuedIncomingPreview = false
    private var capturer: TorchCamera2Capturer? = null
    private var cameraName: String? = null
    private var switchingCamera = false
    private var texture: SurfaceTextureHelper? = null
    private var screenCapturer: ScreenCapturerAndroid? = null
    private var screenTexture: SurfaceTextureHelper? = null
    private var screenSource: VideoSource? = null
    private var screenTrack: VideoTrack? = null
    private var videoSender: RtpSender? = null
    private var audioSender: RtpSender? = null
    private val audioWatchdog = CallAudioWatchdog()
    private var outgoingAudioObserved = false
    private var selectedOutput: Int? = null
    private var prefersVideoSpeaker = false
    private var selectedInput: Int? = null
    private var peer: PeerConnection? = null
    private var remoteId: String? = null
    private var closed = false
    private var offerer = false
    private var negotiationId: String? = null
    private var negotiating = false
    private var remoteSdp: String? = null
    private var localSdp: JSONObject? = null
    private val remoteCandidates = mutableListOf<IceCandidate>()
    private val localCandidates = mutableListOf<JSONObject>()
    private var hasRemoteDescription = false
    private var signalingOnline = false
    private var callFlagsMayBeStale = false
    private var waitForCallFlagsUntil = 0L
    private val checkCallFlags = Runnable { members(session.state.value) }
    private var recoveryAttempts = 0
    private var recovering = false
    private var peerRestartRequested = false
    private var lastPeerRestart = -30_000L
    private var wasConnected = false
    private var checkedNetwork: Network? = null
    private var monitoringNetwork = false
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val recover = Runnable { recoveryStep() }
    private val networkChanged = Runnable {
        if (mutable.value.active) {
            session.checkSignaling()
            if (peer != null && !mediaConnected()) scheduleRecovery(0)
        }
    }
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            main.post {
                if (!monitoringNetwork) return@post
                if (checkedNetwork != network) {
                    main.removeCallbacks(networkChanged)
                    main.postDelayed(networkChanged, 1500)
                }
                checkedNetwork = network
            }
        }
    }
    private var statsSampler = CallStatsSampler()
    private var latestVideoStats: CallNetworkStats? = null
    private var latestVideoStatsAt = 0L
    private val initialMediaTimeout = InitialMediaTimeout()
    private var authHelloObserved = false
    private val videoWatchdog = VideoFlowWatchdog()
    private val journal = CallDiagnosticJournal()
    private val diagnosticPrefs = context.getSharedPreferences("saoreo_call_diagnostics", Context.MODE_PRIVATE)
    private var lastNetworkDiagnostics: String? = null
    private var lastDiagnosticsSavedAt = 0L
    private val savedCallReports = CallDiagnosticReports.get(context)
    private var activeDiagnosticReport: ActiveCallDiagnosticReport? = null
    private var lastReportCheckpointAt = 0L
    private var diagnosticStart = SystemClock.elapsedRealtime()
    private data class Acceptance(val id: String, val time: Long, val estimated: Boolean)
    private var pendingAcceptance: Acceptance? = null
    private var activeAcceptance: Acceptance? = null
    private var firstAudioObserved = false
    internal fun markLocalAcceptance(id: String) {
        pendingAcceptance = Acceptance(id, SystemClock.elapsedRealtime(), estimated = false)
    }

    internal fun markLaunchAcceptance(launch: PairLaunch) {
        if (pendingAcceptance?.id == launch.id) return
        pendingAcceptance = launch.estimatedAcceptanceAt?.let { Acceptance(launch.id, it, estimated = true) }
    }

    private fun timeSinceAcceptance(observedAt: Long): String {
        val acceptance = activeAcceptance ?: return ""
        val origin = if (acceptance.estimated) "server_estimate" else "local"
        return "accept_to_observed_ms=${(observedAt - acceptance.time).coerceAtLeast(0L)}; origin=$origin"
    }
    private var lastQualityEvent = ""
    private var cameraRequested = false
    private var cameraAttempts = 0
    private var cameraRecovering = false
    private var cameraTeardown = false
    private var recoveryLens: String? = null
    @Volatile private var lastCaptureFrame = 0L
    @Volatile private var captureHasFrame = false
    @Volatile private var lastRemoteFrame = 0L
    private var remoteVideoSending: Boolean? = null
    private var remoteVideoHealthAt = 0L
    private var lastVideoHealth: Boolean? = null
    private var lastVideoHealthAt = 0L
    private val remoteVideoRecovery = RemoteVideoRecovery()
    private var lastRequestedCameraRestart = -30_000L
    private var lastRefresh = -30_000L
    private var senderRecoveryDeadline = 0L
    @Volatile private var remoteFirstFrame = false
    private val remoteFrameSink = VideoSink {
        val observedAt = SystemClock.elapsedRealtime()
        lastRemoteFrame = observedAt
        if (!remoteFirstFrame) {
            remoteFirstFrame = true
            val generation = peerGeneration
            main.post {
                if (mutable.value.active && generation == peerGeneration)
                    record("FIRST_REMOTE_VIDEO_FRAME", timeSinceAcceptance(observedAt))
            }
        }
    }
    private fun record(event: String, details: String = "") {
        val elapsed = SystemClock.elapsedRealtime() - diagnosticStart
        journal.record(elapsed, event, details)
        activeDiagnosticReport?.timeline?.event(elapsed, event, details)
        diagnosticPrefs.edit().putString("recent", diagnosticReport()).apply()
        checkpointCallReport()
    }
    private fun checkpointCallReport(force: Boolean = false, ended: Boolean = false) {
        val report = activeDiagnosticReport ?: return
        val now = SystemClock.elapsedRealtime()
        if (force || lastReportCheckpointAt == 0L || now - lastReportCheckpointAt >= 10_000) {
            savedCallReports.save(report.checkpoint(now - diagnosticStart, ended))
            lastReportCheckpointAt = now
        }
    }
    private fun diagnosticReport(): String = lastNetworkDiagnostics?.let { "$it\n\nRecent events:\n${journal.recent()}" }
        ?: journal.recent()
    private val restartCamera = Runnable {
        if (closed || !cameraRequested || !mutable.value.active || mutable.value.sharing) return@Runnable
        if (cameraTeardown) return@Runnable
        recoveryLens = cameraName ?: recoveryLens
        val oldCamera = capturer
        val oldTexture = texture
        capturer = null
        texture = null
        switchingCamera = false
        captureHasFrame = false
        lastCaptureFrame = 0L
        videoTrack.setEnabled(false)
        videoSender?.let { sender ->
            runCatching { sender.setTrack(null, false) }
        }
        cameraTeardown = true
        // Camera2 stopCapture may wait on a camera handler. Keep audio, UI and ICE responsive.
        Thread({
            runCatching { oldCamera?.stopCapture() }
            runCatching { oldCamera?.dispose() }
            runCatching { oldTexture?.dispose() }
            main.post {
                cameraTeardown = false
                if (closed) releaseNativeResources()
                else if (cameraRequested && mutable.value.active && !mutable.value.sharing) setCamera(true, recovering = true)
            }
        }, "SAOREO-camera-recovery").start()
    }
    private fun requestCameraRecovery(reason: String) {
        if (incomingPreview.id != null) {
            failIncomingPreview()
            return
        }
        if (closed || !cameraRequested || !mutable.value.active || mutable.value.sharing) return
        if (cameraTeardown || main.hasCallbacks(restartCamera)) return
        if (context.checkSelfPermission(android.Manifest.permission.CAMERA) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            record("CAMERA_PERMISSION_REVOKED")
            setCamera(false)
            reportError("Camera permission unavailable")
            return
        }
        record(reason, "attempt=${cameraAttempts + 1}")
        cameraRecovering = true
        mutable.value = mutable.value.copy(mediaWarning = "Recovering camera…")
        main.postDelayed(restartCamera, CameraRecoveryPolicy.backoff(cameraAttempts++))
    }
    private val cameraWatch = object : Runnable {
        override fun run() {
            if (closed || !mutable.value.active) return
            val now = SystemClock.elapsedRealtime()
            if (CameraRecoveryPolicy.stalled(cameraRequested, now, lastCaptureFrame)) requestCameraRecovery("CAMERA_FRAME_STALL")
            else if (cameraRequested && captureHasFrame && now - lastCaptureFrame < 2500 && cameraRecovering && !main.hasCallbacks(restartCamera)) {
                cameraRecovering = false
                record("CAMERA_RECOVERED")
            }
            if (!cameraRecovering && cameraRequested && captureHasFrame && now - lastCaptureFrame < 2500) cameraAttempts = 0
            main.postDelayed(this, 2000)
        }
    }
    private fun refreshVideoSender(): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (now - lastRefresh < 4_000 || !mutable.value.active || !mediaConnected()) return false
        val track = screenTrack ?: videoTrack
        if (screenTrack == null && (!cameraRequested || cameraRecovering || videoQuality.profile.height == 0)) return false
        val sender = videoSender ?: return false
        val detached = runCatching { sender.setTrack(null, false) }.getOrDefault(false)
        if (!detached) {
            record("VIDEO_SENDER_REFRESH_FAILED")
            if (track === videoTrack) requestCameraRecovery("VIDEO_SENDER_RECOVERY")
            return false
        }
        lastRefresh = now
        val restored = runCatching { sender.setTrack(track, false) }.getOrDefault(false)
        record("VIDEO_SENDER_REFRESH", "restored=$restored")
        if (restored) configureVideoSender() else retryVideoAttachment(sender, track, 0)
        if (track === videoTrack) senderRecoveryDeadline = now + 4500
        return restored
    }
    private fun retryVideoAttachment(sender: RtpSender, track: VideoTrack, attempt: Int) {
        main.postDelayed({
            if (closed || !mutable.value.active || sender !== videoSender || track !== (screenTrack ?: videoTrack))
                return@postDelayed
            if (track === videoTrack && !cameraRequested) return@postDelayed
            if (runCatching { sender.setTrack(track, false) }.getOrDefault(false)) configureVideoSender()
            else if (attempt < 2) retryVideoAttachment(sender, track, attempt + 1)
            else {
                record("VIDEO_SENDER_RESTORE_EXHAUSTED")
                requestCameraRecovery("VIDEO_SENDER_RECOVERY")
            }
        }, 400L shl attempt)
    }

    @Volatile private var capturedSize: Pair<Int, Int>? = null
    private var captureHeight = 720
    private var videoQuality = CallVideoQuality(initialQuality, captureHeight)
    private var appliedProfile: CallVideoProfile? = null
    private val warningFilter = CallWarningFilter()

    fun selectVideoQuality(mode: CallQualityMode) {
        if (mode == mutable.value.qualityMode) return
        qualityPreferences.edit().putString("mode", mode.name).apply()
        mutable.value = mutable.value.copy(qualityMode = mode)
        resetVideoEnvelope()
    }

    private fun resetVideoEnvelope(preserve: Boolean = false) {
        videoQuality = CallVideoQuality(mutable.value.qualityMode, captureHeight, videoQuality.profile.takeIf { preserve })
        configureVideoSender()
    }

    private val sampleStats = object : Runnable {
        override fun run() {
            if (!mutable.value.active) return
            val pc = peer ?: return
            val run = peerGeneration
            pc.getStats { report -> main.post {
                if (run != peerGeneration || closed) return@post
                val stats = statsSampler.read(report)
                latestVideoStats = stats
                latestVideoStatsAt = SystemClock.elapsedRealtime()
                if (!firstAudioObserved && stats.receivedAudio) {
                    firstAudioObserved = true
                    record("FIRST_AUDIO_RTP_OBSERVED", timeSinceAcceptance(SystemClock.elapsedRealtime()))
                }
                if ((stats.audio.sentPerSecond ?: 0.0) > 0) outgoingAudioObserved = true
                val remoteMember = session.state.value.members.firstOrNull { it.id != session.state.value.member }
                val current = mutable.value
                audioWatchdog.sample(SystemClock.elapsedRealtime(), mediaConnected() && !negotiating,
                    current.mic, remoteMember?.mic == true, !current.remoteMuted, stats.audio)?.let { fault ->
                    record("AUDIO_PATH_STALL", fault.name)
                    when (fault) {
                        AudioStall.Capture, AudioStall.Send -> {
                            if (current.mic && context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
                                android.content.pm.PackageManager.PERMISSION_GRANTED) {
                                audioSender?.setTrack(audioTrack, false)
                                applyInput()
                            }
                        }
                        AudioStall.Playout -> routeAudio()
                        AudioStall.Receive -> {
                            if (offerer) requestPeerIceRestart()
                            else sendAuthenticated(JSONObject().put("type", "restartRequest"))
                        }
                    }
                }
                refreshInputRoute()
                if (!negotiating && mediaConnected() && (!wasConnected || recovering)) connected()
                if (mutable.value.camera && screenTrack == null && mediaConnected()) {
                    capturedSize?.let { (width, height) ->
                        val actualHeight = minOf(width, height)
                        if (actualHeight != captureHeight) {
                            captureHeight = actualHeight
                            resetVideoEnvelope(preserve = true)
                        }
                    }
                    videoQuality.update(stats.copy(audioImpaired = audioWatchdog.impaired), SystemClock.elapsedRealtime())
                    if (videoQuality.profile != appliedProfile) configureVideoSender()
                }
                val warning = when {
                    audioWatchdog.impaired -> "Call audio is interrupted"
                    cameraRecovering -> "Recovering camera…"
                    !mediaConnected() || !mutable.value.camera || screenTrack != null -> null
                    stats.encoderLimited -> "This device is limiting outgoing video"
                    stats.limitation == "bandwidth" || videoQuality.profile.height == 144 ->
                        "Limited bandwidth for outgoing video"
                    else -> null
                }
                val visibleWarning = warningFilter.update(warning, SystemClock.elapsedRealtime())
                if (mutable.value.mediaWarning != visibleWarning) {
                    mutable.value = mutable.value.copy(mediaWarning = visibleWarning)
                }
                val capture = capturedSize?.let { (w, h) -> "${w}×$h" } ?: "Unavailable"
                val profileLabel = when {
                    screenTrack != null -> "Screen sharing"
                    !mutable.value.camera -> "Camera off"
                    else -> appliedProfile?.label ?: "Awaiting sender settings"
                }
                val qualityEvent = "$profileLabel / ${stats.limitation ?: "none"} / ${stats.flow.route}"
                if (qualityEvent != lastQualityEvent) {
                    lastQualityEvent = qualityEvent
                    record("VIDEO_QUALITY", "$qualityEvent; bps=${stats.availableVideoBps?.toLong()}; rttMs=${stats.rttMs?.toLong()}; loss=${stats.loss}; route=${stats.flow.route}; ${stats.diagnostic.lineSequence().take(2).joinToString("; ")}")
                }
                val sending = screenTrack != null || cameraRequested && !cameraRecovering && videoQuality.profile.height > 0
                val now = SystemClock.elapsedRealtime()
                if ((lastVideoHealth != sending || now - lastVideoHealthAt >= 8_000) &&
                    sendAuthenticated(JSONObject().put("type", "videoHealth").put("sending", sending)
                        .put("revision", videoPauseRevision).put("paused", mutable.value.videoPaused))) {
                    lastVideoHealth = sending
                    lastVideoHealthAt = now
                }
                if (senderRecoveryDeadline != 0L) {
                    when {
                        !sending || screenTrack != null -> senderRecoveryDeadline = 0L
                        (stats.flow.encodedFrames ?: 0.0) > 0 && (stats.flow.sentBytes ?: 0.0) > 0 -> {
                            senderRecoveryDeadline = 0L
                            record("VIDEO_SENDER_RTP_RECOVERED")
                        }
                        now >= senderRecoveryDeadline -> {
                            senderRecoveryDeadline = 0L
                            requestCameraRecovery("VIDEO_SENDER_NO_RTP_AFTER_REFRESH")
                        }
                    }
                }
                val remote = session.state.value.members.firstOrNull { it.id != session.state.value.member }
                val remotePaused = remoteVideoSending == false && now - remoteVideoHealthAt < 24_000
                val expectsRemoteVideo = remote?.camera == true || mutable.value.remoteSharing
                val mediaReady = firstMediaTick > 0L
                val stalls = videoWatchdog.sample(now, mediaConnected(), sending, now - lastCaptureFrame < 3000,
                    !remotePaused && expectsRemoteVideo, now - lastRemoteFrame < 4000, stats.availableVideoBps, stats.flow,
                    mediaReady = mediaReady, encoderNetworkLimited = stats.limitation == "bandwidth")
                remoteVideoRecovery.update(now, lastRemoteFrame, mediaReady && mediaConnected() && !remotePaused && expectsRemoteVideo,
                    VideoStall.DECODER in stalls || VideoStall.INBOUND_SILENCE in stalls) { restart ->
                    sendAuthenticated(JSONObject().put("type", "videoRefreshRequest").put("restartCamera", restart)).also { sent ->
                        if (sent) record(if (restart) "REMOTE_CAMERA_RESTART_REQUESTED" else "REMOTE_VIDEO_REFRESH_REQUESTED")
                    }
                }
                stalls.forEach { stall ->
                    record("VIDEO_${stall.name}", "route=${stats.flow.route}")
                    when (stall) {
                        VideoStall.ENCODER, VideoStall.OUTBOUND_SILENCE -> {
                            if (senderRecoveryDeadline == 0L) refreshVideoSender()
                        }
                        VideoStall.DECODER, VideoStall.INBOUND_SILENCE -> Unit
                        VideoStall.TRACK_DELIVERY -> {
                            mutable.value.remoteVideo?.let { track ->
                                runCatching { track.removeSink(remoteFrameSink); track.addSink(remoteFrameSink) }
                            }
                            mutable.value = mutable.value.copy(videoRenderRevision = mutable.value.videoRenderRevision + 1)
                        }
                    }
                }
                lastNetworkDiagnostics = "Camera capture: $capture\nOutgoing profile: $profileLabel\n${stats.diagnostic}"
                diagnosticsState.value = diagnosticReport()
                if (now - lastDiagnosticsSavedAt >= 10_000) {
                    lastDiagnosticsSavedAt = now
                    diagnosticPrefs.edit().putString("recent", diagnosticsState.value).apply()
                    activeDiagnosticReport?.timeline?.sample(now - diagnosticStart, requireNotNull(lastNetworkDiagnostics))
                    checkpointCallReport(force = true)
                }
            } }
            val activityNow = SystemClock.elapsedRealtime()
            if (activityNow - lastActivityAnnouncementAt >= 8_000) announceActivity()
            if (mutable.value.remoteBackground && activityNow - lastRemoteActivityAt >= 22_000) {
                mutable.value = mutable.value.copy(remoteBackground = false)
            }
            main.postDelayed(this, if (!firstAudioObserved && SystemClock.elapsedRealtime() - diagnosticStart < 5_000) 200 else 2000)
        }
    }
    private var peerGeneration = 0
    private val identityWarming = java.util.concurrent.atomic.AtomicBoolean()
    private var authentication: CallAuthentication? = null
    private var authenticatingRoom: String? = null
    private var authenticatingPeer: String? = null
    private var authenticatingRoomSecret: String? = null
    private var approval: JSONObject? = null
    private var authenticationStarted = 0L
    private val retryAuthentication = object : Runnable {
        override fun run() {
            val exchange = authentication ?: return
            if (!callTransportNeeded() || exchange.ready) return
            if (runCatching { sendSignal(exchange.hello); approval?.let(::sendSignal) }.isFailure) {
                resetAuthentication()
                reportError("Android couldn't sign the call verification message.")
                return
            }
            if (!exchange.ready && android.os.SystemClock.elapsedRealtime() - authenticationStarted > 15_000 &&
                mutable.value.connection == "Verifying call identity") {
                mutable.value = mutable.value.copy(connection = "Waiting for verified device",
                    error = "Both phones need the updated app and the same secure pairing or room invitation.")
            }
            main.postDelayed(this, if (SystemClock.elapsedRealtime() - authenticationStarted < 2_000) 350L else 1_000L)
        }
    }

    init {
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(context).createInitializationOptions())
        if (forceRelay) Logging.enableLogToDebugOutput(Logging.Severity.LS_WARNING)
        adm = JavaAudioDeviceModule.builder(context).setUseHardwareAcousticEchoCanceler(true)
            .setUseHardwareNoiseSuppressor(true).createAudioDeviceModule()
        val emulator = android.os.Build.FINGERPRINT.contains("generic") || android.os.Build.MODEL.contains("sdk_gphone")
        val encoderFactory = DefaultVideoEncoderFactory(egl.eglBaseContext, true, true)
        val hardwareCodecs = HardwareVideoEncoderFactory(egl.eglBaseContext, true, true).supportedCodecs.toSet()
        val preferredEncoderFactory = object : VideoEncoderFactory by encoderFactory {
            override fun getSupportedCodecs(): Array<VideoCodecInfo> =
                encoderFactory.supportedCodecs.sortedBy { it !in hardwareCodecs }.toTypedArray()
        }
        factory = PeerConnectionFactory.builder().setOptions(PeerConnectionFactory.Options().apply {
            // Emulator synthetic cellular handles reject bindSocket and can replace a working Wi-Fi pair.
            // Physical devices retain native network monitoring and continual ICE gathering.
            disableNetworkMonitor = emulator
            networkIgnoreMask = networkIgnoreMask or PeerConnectionFactory.Options.ADAPTER_TYPE_LOOPBACK
        }).setAudioDeviceModule(adm)
            .setVideoEncoderFactory(preferredEncoderFactory)
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(egl.eglBaseContext)).createPeerConnectionFactory()
        audioSource = factory.createAudioSource(MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("googEchoCancellation", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("googNoiseSuppression", "true"))
        })
        audioTrack = factory.createAudioTrack("saoreo-audio", audioSource).also { it.setEnabled(false) }
        videoSource = factory.createVideoSource(false)
        videoTrack = factory.createVideoTrack("saoreo-camera", videoSource).also { it.setEnabled(false) }
        incomingTrack = factory.createVideoTrack("saoreo-incoming-preview", videoSource).also { it.setEnabled(false) }
        mutable.value = mutable.value.copy(localVideo = videoTrack)
        session.onSignal = ::signal
        session.onConnectionLost = ::networkLost
        session.onSignalingDiagnostic = { event, details -> if (mutable.value.active) record(event, details) }
        session.callOnReconnect = ::callTransportNeeded
    }

    fun prewarmIdentity() {
        if (!identityWarming.compareAndSet(false, true)) return
        Thread({
            if (runCatching { identity.warmUp() }.isFailure) identityWarming.set(false)
        }, "SAOREO-call-identity").start()
    }

    fun start(camera: Boolean, microphoneEnabled: Boolean = true, speaker: Boolean = false) {
        if (closed) return
        if (mutable.value.active || session.state.value.warmingCall) return
        continuedIncomingPreview = camera && incomingPreview.takeForCall(session.state.value.pairedCallId)
        if (!continuedIncomingPreview) updateIncomingPreview(null)
        audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
        mutable.value = mutable.value.copy(active = true, mic = microphoneEnabled, connection = CALL_ESTABLISHING, error = null)
        diagnosticStart = SystemClock.elapsedRealtime()
        activeDiagnosticReport = ActiveCallDiagnosticReport()
        lastReportCheckpointAt = 0L
        lastNetworkDiagnostics = null
        lastDiagnosticsSavedAt = 0L
        journal.clear()
        relayTransport = false
        peerRebuilt = false
        advertisePeerRebuild = false
        lastQualityEvent = ""
        record("CALL_STARTED")
        activeAcceptance = pendingAcceptance?.takeIf { it.id == session.state.value.pairedCallId }
        pendingAcceptance = null
        activeAcceptance?.takeUnless { it.estimated }?.let { record("LOCAL_ACCEPT_TO_START", "ms=${diagnosticStart - it.time}") }
        firstAudioObserved = false
        outgoingAudioObserved = false
        if (session.attachTime > 0) record("ROOM_ATTACH_TO_START", "ms=${diagnosticStart-session.attachTime}")
        if (session.socketOpenTime > 0) record("ROOM_SOCKET_OPEN", "ms=${session.socketOpenTime-session.attachTime}")
        if (session.roomReadyTime > 0) record("ROOM_STATE_READY", "ms=${session.roomReadyTime-session.attachTime}")
        remoteFirstFrame = false
        firstRemoteFrameRendered = false
        main.post(cameraWatch)
        audioTrack.setEnabled(false)
        prefersVideoSpeaker = speaker || camera || session.state.value.pairKind == PairKind.VIDEO
        if (!monitoringNetwork) {
            checkedNetwork = connectivity.activeNetwork
            monitoringNetwork = runCatching { connectivity.registerDefaultNetworkCallback(networkCallback) }.isSuccess
        }
        routeAudio()
        peer?.setAudioRecording(true)
        peer?.setAudioPlayout(true)
        remoteAudio?.setEnabled(!mutable.value.remoteMuted)
        if (authentication?.ready == true && peer != null) session.reportCallProgress("verified")
        if (mediaConnected()) {
            record("TRANSPORT_READY_AT_ACCEPT")
            connected()
        }
        if (peer != null) {
            main.removeCallbacks(sampleStats)
            main.post(sampleStats)
        }
        announce()
        members(session.state.value)
        // Identity verification and signaling can progress before a slow camera opens.
        if (camera) camera(true)
    }
    private var localActivity = "foreground"
    private var lastRemoteActivityAt = 0L
    private var lastActivityAnnouncementAt = 0L
    fun background(enabled: Boolean) = activity(if (enabled) "background" else "foreground")

    fun activity(value: String) {
        localActivity = value
        announceActivity()
    }

    private fun announceActivity() {
        lastActivityAnnouncementAt = SystemClock.elapsedRealtime()
        sendAuthenticated(JSONObject().put("type", "background")
            .put("enabled", localActivity == "background").put("activity", localActivity))
    }
    fun muteRemote(enabled: Boolean) {
        mutable.value = mutable.value.copy(remoteMuted = enabled)
        remoteAudio?.setEnabled(!enabled)
    }
    fun microphone(enabled: Boolean) {
        audioTrack.setEnabled(enabled && mutable.value.active && mediaConnected())
        mutable.value = mutable.value.copy(mic = enabled && mutable.value.active)
        announce()
    }
    fun previewBeforeCall(enabled: Boolean) {
        if (!callTransportNeeded() && peer == null && incomingPreview.id == null) setCamera(enabled, preview = true)
    }

    fun keepsIncomingPreview(id: String) = incomingPreview.id == id && !mutable.value.active

    fun updateIncomingPreview(id: String?) {
        if (closed || mutable.value.active || peer != null || id == incomingPreview.id) return
        if (incomingPreview.id != null) {
            incomingPreview.clear()
            setCamera(false, preview = true)
        }
        if (id != null && incomingPreview.open(id)) {
            if (capturer != null) setCamera(false, preview = true)
            setCamera(true, preview = true)
            if (capturer == null) incomingPreview.fail(id)
        }
    }

    private fun failIncomingPreview() {
        val id = incomingPreview.id ?: return
        incomingPreview.fail(id)
        setCamera(false, preview = true)
    }

    private var videoPauseRevision = 0L
    private var pausedLens: String? = null
    private var lastManualRefreshAt = -10_000L

    fun camera(enabled: Boolean) {
        if (enabled && mutable.value.videoPaused) return
        if (!enabled) pausedLens = null
        setCamera(enabled)
    }

    fun setSharedVideoPaused(paused: Boolean) {
        if (!mutable.value.active || paused == mutable.value.videoPaused) return
        applyVideoPause(videoPauseRevision + 1, paused)
        sendAuthenticated(JSONObject().put("type", "videoPause")
            .put("revision", videoPauseRevision).put("paused", paused))
    }

    private fun applyVideoPause(revision: Long, paused: Boolean) {
        if (!mutable.value.active || revision !in 1..Int.MAX_VALUE.toLong() ||
            revision < videoPauseRevision ||
            revision == videoPauseRevision && (!paused || mutable.value.videoPaused)) return
        videoPauseRevision = revision
        if (paused == mutable.value.videoPaused) return
        mutable.value = mutable.value.copy(videoPaused = paused)
        if (paused) {
            pausedLens = if (cameraRequested && !mutable.value.sharing) cameraName ?: recoveryLens ?: "" else null
            if (pausedLens != null) setCamera(false)
        } else {
            val lens = pausedLens
            pausedLens = null
            if (lens != null && !mutable.value.sharing) {
                cameraRequested = true
                recoveryLens = lens.takeIf { it.isNotEmpty() }
                setCamera(true, recovering = true)
            }
        }
        announce()
    }

    fun fixPartnerVideo(): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (!mutable.value.active || mutable.value.videoPaused || mutable.value.remoteSharing ||
            now - lastManualRefreshAt < 8_000) return false
        if (!sendAuthenticated(JSONObject().put("type", "videoRefreshRequest").put("restartCamera", true).put("manual", true))) return false
        lastManualRefreshAt = now
        record("MANUAL_PEER_VIDEO_REFRESH")
        return true
    }

    private fun setCamera(enabled: Boolean, preview: Boolean = false, recovering: Boolean = false) {
        if (enabled && (!mutable.value.active || mutable.value.videoPaused) && !preview) return
        if (enabled && !preview && session.state.value.pairKind == PairKind.AUDIO && !mutable.value.videoUpgraded) return
        if (enabled && mutable.value.sharing) stopScreenShare()
        if (!recovering) {
            cameraRequested = enabled
            main.removeCallbacks(restartCamera)
            cameraRecovering = false
            cameraAttempts = 0
            recoveryLens = null
        }
        if (enabled && context.checkSelfPermission(android.Manifest.permission.CAMERA) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            setCamera(false, preview = preview)
            record("CAMERA_PERMISSION_DENIED")
            if (!preview) mutable.value = mutable.value.copy(camera = false, error = "Camera permission unavailable")
            return
        }
        if (enabled && cameraTeardown) {
            mutable.value = mutable.value.copy(camera = true, mediaWarning = "Recovering camera…")
            return
        }
        try {
            if (enabled && capturer == null) {
                val enumerator = Camera2Enumerator(context)
                val names = enumerator.deviceNames
                val name = recoveryLens?.takeIf { it in names } ?: names.firstOrNull(enumerator::isFrontFacing)
                    ?: if (incomingPreview.id != null) error("No front camera is available")
                    else names.firstOrNull() ?: error("No camera is available")
                releaseStandaloneTorch()
                cameraName = name
                lateinit var capture: TorchCamera2Capturer
                capture = TorchCamera2Capturer(context, name, object : CameraVideoCapturer.CameraEventsHandler {
                    override fun onFirstFrameAvailable() {
                        main.post {
                            if (capturer !== capture || closed) return@post
                            record("CAMERA_FIRST_FRAME")
                            if (incomingPreview.id != null) mutable.value = mutable.value.copy(incomingPreviewReady = true)
                            else updateStandaloneTorch()
                        }
                    }
                    override fun onCameraOpening(cameraName: String) = Unit
                    override fun onCameraError(errorDescription: String) {
                        main.post { if (capturer === capture) requestCameraRecovery("CAMERA_ERROR") }
                    }
                    override fun onCameraDisconnected() { main.post { if (capturer === capture) requestCameraRecovery("CAMERA_DISCONNECTED") } }
                    override fun onCameraFreezed(errorDescription: String) { main.post { if (capturer === capture) requestCameraRecovery("CAMERA_FREEZE") } }
                    override fun onCameraClosed() = Unit
                }, flashCameras) {
                    main.post { if (capturer === capture && !closed) reportError("The camera couldn't change its flashlight.") }
                }
                capturer = capture
                texture = SurfaceTextureHelper.create("SAOREO-camera", egl.eglBaseContext)
                val observer = videoSource.capturerObserver
                capture.initialize(requireNotNull(texture), context, object : CapturerObserver by observer {
                    override fun onCapturerStarted(success: Boolean) {
                        observer.onCapturerStarted(success)
                        if (!success) main.post { if (capturer === capture) requestCameraRecovery("CAMERA_START_FAILED") }
                    }
                    override fun onFrameCaptured(frame: VideoFrame) {
                        captureHasFrame = true
                        lastCaptureFrame = SystemClock.elapsedRealtime()
                        val width = frame.buffer.width
                        val height = frame.buffer.height
                        val size = capturedSize
                        if (size?.first != width || size.second != height) capturedSize = width to height
                        observer.onFrameCaptured(frame)
                    }
                })
                capture.setTorch(mutable.value.torch)
                // The capturer chooses a native size per lens. The measured frame size
                // determines sender scaling once camera frames arrive.
                captureHeight = 720
                capturedSize = null
                resetVideoEnvelope(preserve = recovering)
                captureHasFrame = false
                lastCaptureFrame = SystemClock.elapsedRealtime()
                capture.startCapture(1920, 1080, 30)
                if (!preview && (recovering || videoSender?.track() == null)) {
                    videoSender?.let { retryVideoAttachment(it, videoTrack, 0) }
                }
            } else if (!enabled && capturer != null) {
                if (!preview) torch(false)
                releaseCameraCapture()
            }
            val localOnly = enabled && incomingPreview.id != null
            val localTrack = localOnly || continuedIncomingPreview
            incomingTrack.setEnabled(enabled && localTrack)
            videoTrack.setEnabled(enabled && !localOnly)
            mutable.value = mutable.value.copy(camera = enabled || recovering && cameraRequested, error = null,
                frontCamera = enabled && cameraName?.let { Camera2Enumerator(context).isFrontFacing(it) } == true,
                mediaWarning = if (cameraRecovering) "Recovering camera…" else null,
                localVideo = when {
                    mutable.value.sharing -> screenTrack
                    localTrack -> incomingTrack
                    else -> videoTrack
                },
                incomingPreviewReady = localOnly && mutable.value.incomingPreviewReady)
        } catch (e: Exception) {
            releaseCameraCapture()
            incomingTrack.setEnabled(false)
            videoTrack.setEnabled(false)
            if (incomingPreview.id != null) {
                mutable.value = mutable.value.copy(camera = false, incomingPreviewReady = false, mediaWarning = null)
            } else {
                lastCaptureFrame = SystemClock.elapsedRealtime()
                mutable.value = mutable.value.copy(camera = cameraRequested, error = "Camera unavailable")
                requestCameraRecovery("CAMERA_EXCEPTION")
            }
        }
        if (!preview && !(recovering && !enabled)) announce()
    }
    private fun releaseCameraCapture() {
        val capture = capturer
        capturer = null
        val oldTexture = texture
        capturedSize = null
        texture = null
        if (capture != null || oldTexture != null) {
            cameraTeardown = true
            Thread({
                runCatching { capture?.stopCapture() }
                runCatching { capture?.dispose() }
                runCatching { oldTexture?.dispose() }
                main.post {
                    cameraTeardown = false
                    if (closed) releaseNativeResources()
                    else if (cameraRequested && !mutable.value.sharing) {
                        val preview = incomingPreview.id != null
                        if (preview || mutable.value.active) setCamera(true, preview = preview, recovering = true)
                    }
                }
            }, "SAOREO-camera-release").start()
        }
        cameraName = null
        switchingCamera = false
        captureHasFrame = false
        lastCaptureFrame = 0L
    }

    private val cameraManager = context.getSystemService(CameraManager::class.java)
    private val flashCameras = runCatching {
        cameraManager.cameraIdList.filter { id ->
            runCatching {
                cameraManager.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }.getOrDefault(false)
        }.toSet()
    }.getOrDefault(emptySet())
    private val standaloneTorchId = flashCameras.firstOrNull { Camera2Enumerator(context).isBackFacing(it) }
        ?: flashCameras.firstOrNull()
    private var standaloneTorchOn = false
    private val torchCallback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            if (!closed && cameraId == standaloneTorchId && !enabled) {
                standaloneTorchOn = false
                updateStandaloneTorch()
            }
        }
        override fun onTorchModeUnavailable(cameraId: String) {
            if (cameraId == standaloneTorchId) standaloneTorchOn = false
        }
    }
    init {
        mutable.value = mutable.value.copy(hasTorch = flashCameras.isNotEmpty())
        cameraManager.registerTorchCallback(torchCallback, main)
    }
    fun torch(enabled: Boolean) {
        if (enabled && (!mutable.value.active || !mutable.value.hasTorch)) return
        mutable.value = mutable.value.copy(torch = enabled)
        capturer?.setTorch(enabled)
        if (enabled) updateStandaloneTorch() else releaseStandaloneTorch()
    }
    private fun updateStandaloneTorch() {
        val id = standaloneTorchId ?: return
        if (!mutable.value.active || !mutable.value.torch || switchingCamera || cameraName in flashCameras || standaloneTorchOn) return
        standaloneTorchOn = runCatching { cameraManager.setTorchMode(id, true) }.isSuccess
    }
    private fun releaseStandaloneTorch() {
        if (standaloneTorchOn) {
            runCatching { cameraManager.setTorchMode(requireNotNull(standaloneTorchId), false) }
            standaloneTorchOn = false
        }
    }
    fun flip() {
        val camera = capturer ?: return
        val current = cameraName ?: return
        if (switchingCamera) return
        val enumerator = Camera2Enumerator(context)
        val candidates = enumerator.deviceNames.filter { it != current }
        val target = if (enumerator.isFrontFacing(current))
            candidates.firstOrNull { enumerator.isBackFacing(it) && it in flashCameras }
                ?: candidates.firstOrNull(enumerator::isBackFacing) ?: candidates.firstOrNull()
        else candidates.firstOrNull(enumerator::isFrontFacing) ?: candidates.firstOrNull()
        if (target == null) return
        switchingCamera = true
        releaseStandaloneTorch()
        camera.switchCamera(object : CameraVideoCapturer.CameraSwitchHandler {
            override fun onCameraSwitchDone(isFrontCamera: Boolean) {
                main.post {
                    if (capturer !== camera || closed) return@post
                    switchingCamera = false
                    cameraName = target
                    mutable.value = mutable.value.copy(frontCamera = isFrontCamera)
                    camera.setTorch(mutable.value.torch)
                    updateStandaloneTorch()
                    // The frame observer supplies the new lens size without another camera restart.
                }
            }
            override fun onCameraSwitchError(errorDescription: String) {
                main.post {
                    if (capturer !== camera || closed) return@post
                    switchingCamera = false
                    updateStandaloneTorch()
                    reportError(errorDescription)
                }
            }
        }, target)
    }
    fun devices(): List<AudioDeviceInfo> = audioManager.availableCommunicationDevices
    fun inputs(): List<AudioDeviceInfo> = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS).filter {
        it.type in setOf(AudioDeviceInfo.TYPE_BUILTIN_MIC, AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_USB_DEVICE)
    }.distinctBy { it.type to it.productName }
    fun output(device: AudioDeviceInfo?) {
        selectedOutput = device?.id
        routeAudio()
    }
    fun input(device: AudioDeviceInfo?) {
        selectedInput = device?.id
        applyInput()
    }
    private fun routeAudio() {
        if (!mutable.value.active) return
        val devices = devices()
        val requested = devices.firstOrNull { it.id == selectedOutput }
        if (requested == null) selectedOutput = null
        val accessories = setOf(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_HEARING_AID, AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE)
        val builtIn = if (prefersVideoSpeaker || mutable.value.videoUpgraded) AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
            else AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
        val target = requested ?: devices.firstOrNull { it.type in accessories } ?: devices.firstOrNull { it.type == builtIn }
        if (target == null) audioManager.clearCommunicationDevice()
        else if (!audioManager.setCommunicationDevice(target) && requested != null) reportError("Audio output is unavailable")
        applyInput()
        refreshOutput()
    }
    private fun applyInput() {
        val device = inputs().firstOrNull { it.id == selectedInput }
        if (device == null) selectedInput = null
        adm.setPreferredInputDevice(device)
        refreshInputRoute()
    }
    private fun refreshInputRoute() {
        if (!mutable.value.active) return
        val config = audioManager.activeRecordingConfigurations.singleOrNull {
            it.clientAudioSource == android.media.MediaRecorder.AudioSource.VOICE_COMMUNICATION && !it.isClientSilenced
        }
        val actual = config?.audioDevice
        val requested = inputs().firstOrNull { it.id == selectedInput }
        val label = when {
            actual != null && requested != null && actual.id != requested.id ->
                "${outputName(actual)} · requested route unavailable"
            actual != null -> outputName(actual)
            requested != null -> "${outputName(requested)} · awaiting confirmation"
            else -> "System default"
        }
        mutable.value = mutable.value.copy(input = label, inputDeviceId = actual?.id)
    }
    fun refreshOutput() {
        val device = audioManager.communicationDevice
        mutable.value = mutable.value.copy(output = device?.let(::outputName) ?: "Phone audio", outputDeviceId = device?.id)
        updateProximity()
    }
    private val deviceCallback = object : android.media.AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) { audioDevicesChanged() }
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) { audioDevicesChanged() }

        private fun audioDevicesChanged() {
            routeAudio()
            mutable.value = mutable.value.copy(audioDeviceRevision = mutable.value.audioDeviceRevision + 1)
        }
    }
    init {
        audioManager.registerAudioDeviceCallback(deviceCallback, main)
        audioManager.addOnCommunicationDeviceChangedListener(androidx.core.content.ContextCompat.getMainExecutor(context), routeListener)
    }

    private fun announce() {
        val s = mutable.value
        updateProximity()
        session.send("call", JSONObject().put("active", callTransportNeeded()).put("mic", s.active && s.mic).put("camera", s.active && (s.camera || s.sharing)))
    }
    private fun announceScreenShare() {
        sendAuthenticated(JSONObject().put("type", "screenShare").put("enabled", mutable.value.sharing))
    }

    fun members(room: TogetherState) {
        if (closed) return
        updateProximity()
        val me = room.members.firstOrNull { it.id == room.member }
        val other = room.members.firstOrNull { it.id != room.member }
        if (!room.connected || !callTransportNeeded()) return
        val partnerMicMuted = other != null && other.online && other.call && !other.mic
        if (mutable.value.partnerMicMuted != partnerMicMuted)
            mutable.value = mutable.value.copy(partnerMicMuted = partnerMicMuted)
        if (session.roomReadyTime > 0 && !signalingOnline && peer == null)
            record("ROOM_CONNECTED", "attachMs=${session.roomReadyTime-session.attachTime}")
        if (me?.call == false) {
            announce()
            return
        }
        if (other?.online == false) {
            signalingOnline = false
            callFlagsMayBeStale = true
            if (peer != null && !mediaConnected()) scheduleRecovery()
            return
        }
        if (callFlagsMayBeStale) {
            callFlagsMayBeStale = false
            waitForCallFlagsUntil = android.os.SystemClock.elapsedRealtime() + 7000
        }
        if (other?.call == false && peer != null) {
            val remaining = waitForCallFlagsUntil - android.os.SystemClock.elapsedRealtime()
            if (remaining > 0) {
                main.removeCallbacks(checkCallFlags)
                main.postDelayed(checkCallFlags, remaining)
                return
            }
            if (waitForCallFlagsUntil > 0 && wasConnected && mediaConnected()) return
        }
        if (other == null || !other.call) {
            if (peer != null && wasConnected) partnerEnded()
            else {
                if (authentication != null || peer != null) resetAuthentication()
                if (mutable.value.connection != "Partner ended the call") {
                    mutable.value = mutable.value.copy(connection =
                        if (room.pairedCallId != null) CALL_ESTABLISHING else "Waiting for your partner")
                }
            }
            return
        }
        main.removeCallbacks(checkCallFlags)
        waitForCallFlagsUntil = 0
        if (authenticatingRoom != room.room || authenticatingPeer != other.id || authenticatingRoomSecret != session.roomCallSecret) {
            resetAuthentication()
            val roomSecret = session.roomCallSecret
            val exchange = runCatching {
                if (roomSecret == null && room.pairKind == null) null
                else identity.exchange(room.pairedCallId?.let { "${room.room}:$it:${room.pairKind?.wire}" } ?: room.room,
                    room.member, other.id, roomSecret)
            }.getOrElse {
                mutable.value = mutable.value.copy(connection = "Verification unavailable", error = "Android could not open the device’s call key.")
                return
            }
            if (exchange == null) {
                if (mutable.value.connection != "Secure pairing required") {
                    mutable.value = mutable.value.copy(connection = "Secure pairing required",
                        error = "Join through a new secure room link, or securely pair both phones before calling.")
                }
                return
            }
            authentication = exchange
            authenticatingRoom = room.room
            authenticatingPeer = other.id
            authenticatingRoomSecret = roomSecret
            authenticationStarted = android.os.SystemClock.elapsedRealtime()
            authHelloObserved = false
            record("IDENTITY_HANDSHAKE_STARTED")
            mutable.value = mutable.value.copy(connection = "Verifying call identity")
            createPeer(other.id, me?.ordinal == 0)
            retryAuthentication.run()
        }
        if (authentication?.ready != true) return
        if (mutable.value.chatSessionId == null) {
            record("IDENTITY_VERIFIED", "ms=${SystemClock.elapsedRealtime() - authenticationStarted}")
            session.reportCallProgress("verified")
            val chatId = room.pairedCallId?.takeIf(::validCallChatSession) ?: authentication?.chatSessionIdentifier()
            mutable.value = mutable.value.copy(chatSessionId = chatId)
        }
        val signalingRestored = !signalingOnline
        if (remoteId != other.id || peer == null) {
            createPeer(other.id, me?.ordinal == 0)
        }
        signalingOnline = true
        armInitialMediaRecovery()
        if (offerer && negotiationId == null && !negotiating) createOffer(restart = false)
        if (signalingRestored) {
            record("SIGNALING_RESTORED")
            lastVideoHealth = null
            remoteVideoSending = null
            resendDescription()
            announce()
            announceScreenShare()
            announceActivity()
            if (recovering) scheduleRecovery(0)
        }
    }

    private var relayTransport = false
    private var peerRebuilt = false
    private var advertisePeerRebuild = false

    private fun createPeer(id: String, initiatesOffers: Boolean) {
        check(callTransportNeeded() && authentication != null && incomingPreview.id == null)
        record("PEER_INITIALIZING")
        disposePeer()
        remoteId = id
        offerer = initiatesOffers
        val servers = session.iceServers.objects().map { obj ->
            val urls = obj.getJSONArray("urls").let { a -> (0 until a.length()).map(a::getString) }
            PeerConnection.IceServer.builder(urls).setUsername(obj.optString("username"))
                .setPassword(obj.optString("credential")).createIceServer()
        }
        val config = PeerConnection.RTCConfiguration(servers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
            turnPortPrunePolicy = PeerConnection.PortPrunePolicy.NO_PRUNE
            iceCandidatePoolSize = if (servers.isEmpty()) 0 else 1
            if (forceRelay || relayTransport) iceTransportsType = PeerConnection.IceTransportsType.RELAY
        }
        val run = peerGeneration
        peer = factory.createPeerConnection(config, object : PeerConnection.Observer {
            override fun onSignalingChange(state: PeerConnection.SignalingState) {}
            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {
                main.post {
                    if (run != peerGeneration || closed) return@post
                    record("ICE_${state.name}")
                    when (state) {
                        PeerConnection.IceConnectionState.FAILED -> scheduleRecovery(0)
                        PeerConnection.IceConnectionState.DISCONNECTED -> scheduleRecovery()
                        PeerConnection.IceConnectionState.CONNECTED, PeerConnection.IceConnectionState.COMPLETED ->
                            if (mediaConnected()) connected()
                        else -> Unit
                    }
                }
            }
            override fun onIceConnectionReceivingChange(receiving: Boolean) {}
            override fun onConnectionChange(state: PeerConnection.PeerConnectionState) {
                main.post {
                    if (run != peerGeneration || closed) return@post
                    record("PEER_${state.name}")
                    when (state) {
                        PeerConnection.PeerConnectionState.CONNECTED -> if (mediaConnected()) connected()
                        PeerConnection.PeerConnectionState.DISCONNECTED -> scheduleRecovery()
                        PeerConnection.PeerConnectionState.FAILED -> scheduleRecovery(0)
                        else -> Unit
                    }
                }
            }
            override fun onSelectedCandidatePairChanged(event: CandidatePairChangeEvent) {
                main.post { if (run == peerGeneration && !closed && mediaConnected()) connected() }
            }
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) {}
            override fun onIceCandidate(candidate: IceCandidate) {
                main.post {
                    if (run != peerGeneration || closed || localCandidates.size >= 128) return@post
                    val payload = JSONObject().put("type", "candidate").put("candidate", candidate.sdp)
                        .put("mid", candidate.sdpMid).put("line", candidate.sdpMLineIndex).put("negotiation", negotiationId)
                    localCandidates.add(payload)
                    if (localSdp != null) sendAuthenticated(payload)
                }
            }
            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) {}
            override fun onAddStream(stream: MediaStream) {}
            override fun onRemoveStream(stream: MediaStream) {}
            override fun onDataChannel(channel: DataChannel) { channel.close() }
            override fun onRenegotiationNeeded() {}
            override fun onAddTrack(receiver: RtpReceiver, mediaStreams: Array<out MediaStream>) {
                val track = receiver.track()
                if (track is AudioTrack) main.post {
                    if (run == peerGeneration && !closed) {
                        remoteAudio = track
                        track.setEnabled(mutable.value.active && !mutable.value.remoteMuted)
                    }
                }
                if (track is VideoTrack) main.post { if (run == peerGeneration && !closed) {
                    mutable.value.remoteVideo?.let { runCatching { it.removeSink(remoteFrameSink) } }
                    track.addSink(remoteFrameSink)
                    mutable.value = mutable.value.copy(remoteVideo = track)
                } }
            }
        }) ?: error("Unable to create call connection")
        if (session.state.value.warmingCall) {
            peer?.setAudioRecording(false)
            peer?.setAudioPlayout(false)
            audioTrack.setEnabled(false)
            videoTrack.setEnabled(false)
        }
        audioSender = peer?.addTrack(audioTrack, listOf("saoreo-call"))
        videoSender = peer?.addTrack(screenTrack ?: videoTrack, listOf("saoreo-call"))
        configureVideoSender()
        mutable.value = mutable.value.copy(connection = CALL_ESTABLISHING, error = null, retryAvailable = false)
        main.post(sampleStats)
        if (activityVisible) showAudioActivity(true)
        // Also cover initial setup where signaling or ICE stalls without emitting FAILED.
        armInitialMediaRecovery()
    }

    private fun armInitialMediaRecovery() {
        val now = SystemClock.elapsedRealtime()
        initialMediaTimeout.arm(now, mutable.value.active, authentication?.ready == true, wasConnected)?.let { deadline ->
            main.removeCallbacks(recover)
            main.postDelayed(recover, deadline - now)
            record("INITIAL_MEDIA_TIMEOUT_ARMED", "timeoutMs=15000")
        }
    }

    private fun configureVideoSender() {
        val sender = videoSender ?: return
        val params = sender.parameters
        val sharing = screenTrack != null
        val mode = mutable.value.qualityMode
        val profile = videoQuality.profile
        params.degradationPreference = if (sharing || mode != CallQualityMode.AUTOMATIC)
            RtpParameters.DegradationPreference.MAINTAIN_RESOLUTION else RtpParameters.DegradationPreference.BALANCED
        val profileCap = callVideoBitrateCap(profile)
        params.encodings.forEach {
            it.active = sharing || profile.height > 0
            it.maxBitrateBps = if (sharing) 2_500_000 else minOf(mode.bitrateCap, profileCap)
            it.maxFramerate = if (sharing) 15 else profile.fps.coerceAtLeast(1)
            it.scaleResolutionDownBy = if (sharing || profile.height == 0) 1.0
                else (captureHeight.toDouble() / profile.height).coerceAtLeast(1.0)
        }
        val accepted = sender.setParameters(params)
        if (!accepted) android.util.Log.w("TogetherCall", "Could not apply outgoing video settings")
        appliedProfile = profile.takeIf { accepted && !sharing }
    }

    internal fun diagnostics(callback: (String) -> Unit) {
        diagnosticsState.value?.let(callback)
    }
    internal fun rendererRecovered() {
        if (mutable.value.active) record("VIDEO_RENDERER_RECREATED")
    }

    private fun mediaConnected(): Boolean = peer?.let {
        it.connectionState() == PeerConnection.PeerConnectionState.CONNECTED &&
            it.iceConnectionState() in setOf(PeerConnection.IceConnectionState.CONNECTED, PeerConnection.IceConnectionState.COMPLETED)
    } == true

    private var firstRemoteFrameRendered = false

    fun remoteFrameRendered() {
        if (!mutable.value.active || firstRemoteFrameRendered) return
        firstRemoteFrameRendered = true
        record("FIRST_REMOTE_FRAME_RENDERED", timeSinceAcceptance(SystemClock.elapsedRealtime()))
    }

    private var firstMediaWallTime = 0L
    private var firstMediaTick = 0L

    private fun connected() {
        if (!mediaConnected() || !mutable.value.active) return
        if (authentication?.ready == true && mutable.value.mic && !audioTrack.enabled()) audioTrack.setEnabled(true)
        if (peerRestartRequested || negotiating ||
            recovering && offerer && peer?.signalingState() != PeerConnection.SignalingState.STABLE) return
        val remote = session.state.value.members.firstOrNull { it.id != session.state.value.member }
        val mediaObserved = firstAudioObserved || remote?.mic == false &&
            (outgoingAudioObserved || !mutable.value.mic)
        if (firstMediaTick == 0L && !mediaObserved) {
            mutable.value = mutable.value.copy(connection = "Connecting media…")
            return
        }
        if (!wasConnected || recovering) record(if (wasConnected) "MEDIA_RECOVERED" else "MEDIA_CONNECTED")
        if (mutable.value.connectedAtMs == 0L && firstMediaWallTime == 0L) {
            firstMediaWallTime = System.currentTimeMillis()
            firstMediaTick = android.os.SystemClock.elapsedRealtime()
            session.state.value.pairedCallId?.let { id ->
                (context.applicationContext as? SaoreoApp)?.pairing?.callMedia(id, firstMediaWallTime, 0L, false)
            }
        }
        wasConnected = true
        recovering = false
        recoveryAttempts = 0
        main.removeCallbacks(recover)
        session.reportCallProgress("connected")
        mutable.value = mutable.value.copy(connection = "Connected", retryAvailable = false,
            connectedAtMs = firstMediaTick.takeIf { it > 0 } ?: SystemClock.elapsedRealtime())
    }

    fun retryConnection() {
        peerRebuilt = false
        if (!mutable.value.active || peer == null) return
        recoveryAttempts = 0
        recovering = false
        mutable.value = mutable.value.copy(retryAvailable = false)
        scheduleRecovery(0)
    }

    private fun requestPeerIceRestart(): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (recovering || now - lastPeerRestart < 12_000) return false
        lastPeerRestart = now
        peerRestartRequested = true
        scheduleRecovery(0)
        return true
    }

    private fun scheduleRecovery(delayMs: Long = 2500) {
        if (!mutable.value.active || closed || peer == null) return
        if (!wasConnected && authentication?.ready != true) return
        val starting = !recovering
        if (starting && wasConnected && !mediaConnected()) session.reportCallProgress("reconnecting")
        recovering = true
        mutable.value = mutable.value.copy(connection = CALL_RECONNECTING, retryAvailable = false, mediaWarning = null)
        if (!main.hasCallbacks(recover) || starting || delayMs == 0L) {
            main.removeCallbacks(recover)
            main.postDelayed(recover, delayMs)
        }
    }

    private fun recoveryStep() {
        val pc = peer ?: return
        val signalingReady = session.state.value.connected && signalingOnline && connectivity.activeNetwork != null
        when (CallRecoveryPolicy.action(mutable.value.active && !closed, mediaConnected() && !negotiating && !peerRestartRequested, signalingReady)) {
            CallRecoveryAction.STOP -> return
            CallRecoveryAction.CONNECTED -> { connected(); return }
            CallRecoveryAction.WAIT -> {
                recovering = true
                mutable.value = mutable.value.copy(connection = "Waiting for connection", mediaWarning = null)
                main.postDelayed(recover, 2000)
                return
            }
            CallRecoveryAction.RESTART -> Unit
        }
        recovering = true
        mutable.value = mutable.value.copy(connection = CALL_RECONNECTING, mediaWarning = null,
            retryAvailable = recoveryAttempts >= CallRecoveryPolicy.lastBackoffIndex)
        val delayMs = CallRecoveryPolicy.delay(recoveryAttempts++)
        peerRestartRequested = false
        record("ICE_RECOVERY_ATTEMPT", "attempt=$recoveryAttempts; offerer=$offerer")
        if (offerer) {
            if (recoveryAttempts >= 4 && !peerRebuilt && remoteId != null) {
                val id = checkNotNull(remoteId)
                peerRebuilt = true
                relayTransport = session.iceServers.objects().any { server ->
                    val urls = server.getJSONArray("urls")
                    (0 until urls.length()).any { urls.getString(it).startsWith("turn:") || urls.getString(it).startsWith("turns:") }
                }
                record("ICE_REBUILD", "relay=$relayTransport")
                createPeer(id, true)
                recovering = true
                signalingOnline = true
                recoveryAttempts = 4
                advertisePeerRebuild = true
                createOffer(restart = false)
                main.postDelayed(recover, delayMs)
                return
            }
            when {
                pc.signalingState() == PeerConnection.SignalingState.STABLE && !negotiating -> createOffer(restart = true)
                pc.signalingState() == PeerConnection.SignalingState.HAVE_LOCAL_OFFER &&
                    recoveryAttempts % 5 == 0 -> {
                    negotiating = true
                    pc.setLocalDescription(sdpObserver(onSet = {
                        negotiating = false
                        createOffer(restart = true)
                    }), SessionDescription(SessionDescription.Type.ROLLBACK, ""))
                }
                else -> resendDescription()
            }
        } else {
            sendAuthenticated(JSONObject().put("type", "restartRequest"))
            resendDescription()
        }
        if (recoveryAttempts < CallRecoveryPolicy.lastBackoffIndex + 3) {
            main.postDelayed(recover, delayMs)
        } else {
            mutable.value = mutable.value.copy(retryAvailable = true)
            record("ICE_RECOVERY_EXHAUSTED")
        }
    }

    private fun beginDescription(id: String?) {
        negotiationId = id
        negotiating = true
        hasRemoteDescription = false
        remoteSdp = null
        localSdp = null
        localCandidates.clear()
        remoteCandidates.clear()
    }

    private fun createOffer(restart: Boolean) {
        val pc = peer ?: return
        beginDescription(java.util.UUID.randomUUID().toString())
        if (restart) pc.restartIce()
        pc.createOffer(sdpObserver(onCreated = ::localDescription), MediaConstraints())
    }

    private fun resendDescription() {
        val description = localSdp ?: return
        if (sendAuthenticated(description)) localCandidates.forEach(::sendAuthenticated)
    }

    private fun signal(data: JSONObject) {
        if (!callTransportNeeded() || closed) return
        val room = session.state.value
        members(room)
        val exchange = authentication ?: return
        when (data.optString("type")) {
            "authHello" -> {
                if (!exchange.receiveHello(data)) return
                if (!authHelloObserved) {
                    authHelloObserved = true
                    record("AUTH_HELLO_VERIFIED", "ms=${SystemClock.elapsedRealtime() - authenticationStarted}")
                }
                val pinned = identity.pairedFingerprint()
                if (authenticatingRoomSecret != null || pinned == exchange.remoteFingerprint ||
                    pinned == null && identity.rememberPaired(exchange)) {
                    approve(exchange)
                } else if (mutable.value.connection != "Partner device key changed") {
                    mutable.value = mutable.value.copy(connection = "Partner device key changed",
                        error = "This paired device’s key changed. Securely pair the devices again before calling.")
                }
                return
            }
            "authReady" -> {
                val alreadyReady = exchange.ready
                if (!exchange.receiveApproval(data)) return
                if (!alreadyReady) record("AUTH_PEER_APPROVED", "ms=${SystemClock.elapsedRealtime() - authenticationStarted}")
                if (!alreadyReady) approval?.let(::sendSignal)
                members(room)
                return
            }
            "authenticatedSignal" -> Unit
            else -> return
        }
        val payload = exchange.open(data) ?: return
        var pc = peer ?: return
        when (payload.optString("type")) {
            "videoHealth" -> {
                remoteVideoSending = payload.optBoolean("sending")
                remoteVideoHealthAt = SystemClock.elapsedRealtime()
                applyVideoPause(payload.optLong("revision"), payload.optBoolean("paused"))
            }
            "videoPause" -> applyVideoPause(payload.optLong("revision"), payload.optBoolean("paused"))
            "videoRefreshRequest" -> {
                record("PEER_VIDEO_REFRESH_REQUEST")
                val now = SystemClock.elapsedRealtime()
                if (!mutable.value.videoPaused && (cameraRequested || screenTrack != null)) {
                    val stats = latestVideoStats?.takeIf { now - latestVideoStatsAt < 6_000 }
                    val networkLimited = stats?.let { it.limitation == "bandwidth" ||
                        (it.availableVideoBps ?: Double.MAX_VALUE) < 180_000 || (it.loss ?: 0.0) >= .08 } == true
                    when (peerVideoRepair(screenTrack == null && CameraRecoveryPolicy.stalled(true, now, lastCaptureFrame),
                        networkLimited, payload.optBoolean("manual"))) {
                        PeerVideoRepair.DeferForNetwork -> record("PEER_VIDEO_REFRESH_DEFERRED", "reason=network; captureFresh=true")
                        PeerVideoRepair.RefreshSender -> refreshVideoSender()
                        PeerVideoRepair.RestartCamera -> if (now - lastRequestedCameraRestart >= 30_000L) {
                            lastRequestedCameraRestart = now
                            requestCameraRecovery("VIDEO_PEER_CAPTURE_STALLED")
                        }
                    }
                }
            }
            "screenShare" -> { mutable.value = mutable.value.copy(remoteSharing = payload.optBoolean("enabled")); updateProximity() }
            "videoUpgradeRequest", "videoUpgradeAnswer", "videoUpgradeConfirm", "videoUpgradeAck", "videoUpgradeCancel" -> receiveVideoUpgrade(payload)
            "background" -> {
                lastRemoteActivityAt = SystemClock.elapsedRealtime()
                val remote = payload.optString("activity")
                mutable.value = mutable.value.copy(remoteBackground = partnerIsAway(remote, payload.optBoolean("enabled")))
            }
            "hangup" -> partnerEnded()
            "restartRequest" -> {
                if (offerer) {
                    if (requestPeerIceRestart()) record("PEER_ICE_RECOVERY_REQUEST")
                    else resendDescription()
                }
            }
            "offer", "answer" -> {
                val offer = payload.optString("type") == "offer"
                val description = payload.optString("sdp")
                val id = payload.optString("negotiation").takeIf { it.isNotEmpty() }
                if (!secureFingerprint.containsMatchIn(description) || offer == offerer) return
                if (offer && description == remoteSdp) {
                    resendDescription()
                    return
                }
                if (offer) {
                    if (payload.optBoolean("rebuiltPeer") && !peerRebuilt) {
                        val remote = remoteId ?: return
                        peerRebuilt = true
                        record("ICE_PEER_REBUILD")
                        createPeer(remote, false)
                        recovering = true
                        signalingOnline = true
                        pc = peer ?: return
                    }
                    if (pc.signalingState() != PeerConnection.SignalingState.STABLE || negotiating) return
                    beginDescription(id)
                } else if (pc.signalingState() != PeerConnection.SignalingState.HAVE_LOCAL_OFFER ||
                    id != null && id != negotiationId || description == remoteSdp) return
                remoteSdp = description
                pc.setRemoteDescription(sdpObserver(onSet = {
                    hasRemoteDescription = true
                    remoteCandidates.forEach { pc.addIceCandidate(it) }
                    remoteCandidates.clear()
                    if (offer) pc.createAnswer(sdpObserver(onCreated = ::localDescription), MediaConstraints())
                    else {
                        negotiating = false
                        if (mediaConnected()) connected()
                    }
                }), SessionDescription(if (offer) SessionDescription.Type.OFFER else SessionDescription.Type.ANSWER, description))
            }
            "candidate" -> {
                val id = payload.optString("negotiation")
                if (id.isNotEmpty() && id != negotiationId) return
                val candidate = IceCandidate(payload.optString("mid"), payload.getInt("line"), payload.getString("candidate"))
                if (hasRemoteDescription) pc.addIceCandidate(candidate)
                else if (remoteCandidates.size < 128) remoteCandidates.add(candidate)
            }
        }
    }

    private fun localDescription(description: SessionDescription) {
        record("LOCAL_SDP_CREATED", "type=${description.type.name}")
        if (!secureFingerprint.containsMatchIn(description.description)) {
            stop()
            reportError("The call cannot negotiate a SHA-256 media fingerprint.")
            return
        }
        peer?.setLocalDescription(sdpObserver(onSet = {
            localSdp = JSONObject().put("type", description.type.canonicalForm())
                .put("sdp", description.description).put("negotiation", negotiationId)
            if (advertisePeerRebuild && description.type == SessionDescription.Type.OFFER) {
                localSdp?.put("rebuiltPeer", true)
                advertisePeerRebuild = false
            }
            resendDescription()
            if (description.type == SessionDescription.Type.ANSWER) {
                negotiating = false
                if (mediaConnected()) connected()
            }
        }), description)
    }
    private fun sendSignal(payload: JSONObject) = session.send("signal", JSONObject().put("payload", payload))

    private fun sendAuthenticated(payload: JSONObject): Boolean {
        val exchange = authentication?.takeIf { it.ready } ?: return false
        return runCatching { sendSignal(exchange.seal(payload)) }.getOrElse {
            resetAuthentication()
            reportError("Signing the call setup failed. End and rejoin the call.")
            false
        }
    }

    private val expireVideoUpgrade = Runnable {
        val pending = mutable.value.videoUpgrade
        clearVideoUpgrade()
        if (pending != null && (!pending.incoming || pending.acceptedLocally)) reportError("Video request expired. Audio call continues.")
    }
    private fun clearVideoUpgrade() {
        main.removeCallbacks(expireVideoUpgrade)
        main.removeCallbacks(retryVideoUpgrade)
        if (mutable.value.videoUpgrade != null) mutable.value = mutable.value.copy(videoUpgrade = null)
    }

    private fun canUpgrade(): Boolean = mutable.value.active && !mutable.value.videoUpgraded &&
        session.state.value.pairKind == PairKind.AUDIO && authentication?.ready == true && peer != null

    private var lastIncomingUpgrade: String? = null
    private var lastDeclinedUpgrade: String? = null
    private val retryVideoUpgrade = object : Runnable {
        override fun run() {
            val pending = mutable.value.videoUpgrade ?: return
            if (pending.until <= SystemClock.elapsedRealtime()) return
            when {
                !pending.incoming && !pending.acceptedLocally ->
                    sendAuthenticated(JSONObject().put("type", "videoUpgradeRequest").put("id", pending.id).put("acknowledge", true))
                pending.incoming && pending.acceptedLocally ->
                    sendAuthenticated(JSONObject().put("type", "videoUpgradeAnswer").put("id", pending.id)
                        .put("accepted", true).put("acknowledge", pending.acknowledge))
                !pending.incoming && pending.acknowledge ->
                    sendAuthenticated(JSONObject().put("type", "videoUpgradeConfirm").put("id", pending.id))
            }
            main.postDelayed(this, 1500)
        }
    }

    private fun setVideoUpgrade(id: String, incoming: Boolean, acknowledge: Boolean = false) {
        clearVideoUpgrade()
        mutable.value = mutable.value.copy(videoUpgrade = VideoUpgrade(id, incoming, SystemClock.elapsedRealtime() + 30_000, acknowledge = acknowledge))
        main.postDelayed(expireVideoUpgrade, 30_000)
        main.postDelayed(retryVideoUpgrade, 1500)
    }

    fun requestVideoUpgrade() {
        if (!canUpgrade() || mutable.value.videoUpgrade != null) return
        val id = java.util.UUID.randomUUID().toString()
        setVideoUpgrade(id, false)
        sendAuthenticated(JSONObject().put("type", "videoUpgradeRequest").put("id", id).put("acknowledge", true))
    }

    fun answerVideoUpgrade(id: String, accepted: Boolean) {
        val pending = mutable.value.videoUpgrade ?: return
        if (!canUpgrade() || pending.acceptedLocally || !pending.canAnswer(id, true, SystemClock.elapsedRealtime())) return
        if (accepted) {
            mutable.value = mutable.value.copy(videoUpgrade = pending.copy(acceptedLocally = true))
        } else {
            lastDeclinedUpgrade = id
            clearVideoUpgrade()
        }
        sendAuthenticated(JSONObject().put("type", "videoUpgradeAnswer").put("id", id).put("accepted", accepted)
            .put("acknowledge", pending.acknowledge))
    }

    fun cancelVideoUpgrade() {
        val pending = mutable.value.videoUpgrade ?: return
        sendAuthenticated(JSONObject().put("type", "videoUpgradeCancel").put("id", pending.id))
        clearVideoUpgrade()
    }

    private fun receiveVideoUpgrade(payload: JSONObject) {
        val id = payload.optString("id")
        if (!id.matches(Regex("[a-f0-9-]{36}"))) return
        val type = payload.optString("type")
        if (type == "videoUpgradeConfirm" && id == lastIncomingUpgrade && mutable.value.videoUpgraded) {
            sendAuthenticated(JSONObject().put("type", "videoUpgradeAck").put("id", id))
            return
        }
        if (type == "videoUpgradeRequest" && id == lastDeclinedUpgrade) {
            sendAuthenticated(JSONObject().put("type", "videoUpgradeAnswer").put("id", id).put("accepted", false))
            return
        }
        if (!canUpgrade()) return
        val pending = mutable.value.videoUpgrade
        val now = SystemClock.elapsedRealtime()
        when (type) {
            "videoUpgradeRequest" -> if (pending == null || !pending.incoming && !pending.acceptedLocally && id < pending.id)
                setVideoUpgrade(id, true, payload.optBoolean("acknowledge"))
            "videoUpgradeAnswer" -> if (pending?.canAnswer(id, false, now) == true && !pending.acceptedLocally) {
                if (!payload.optBoolean("accepted")) {
                    clearVideoUpgrade()
                    reportError("Video request declined. Audio call continues.")
                } else if (payload.optBoolean("acknowledge")) {
                    mutable.value = mutable.value.copy(videoUpgrade = pending.copy(acceptedLocally = true, acknowledge = true))
                    main.removeCallbacks(retryVideoUpgrade)
                    main.post(retryVideoUpgrade)
                } else if (sendAuthenticated(JSONObject().put("type", "videoUpgradeConfirm").put("id", id))) {
                    clearVideoUpgrade()
                    completeVideoUpgrade()
                }
            }
            "videoUpgradeConfirm" -> if (pending?.canAnswer(id, true, now) == true && pending.acceptedLocally) {
                if (pending.acknowledge) {
                    if (!sendAuthenticated(JSONObject().put("type", "videoUpgradeAck").put("id", id))) return
                    lastIncomingUpgrade = id
                }
                clearVideoUpgrade()
                completeVideoUpgrade()
            }
            "videoUpgradeAck" -> if (pending?.canAnswer(id, false, now) == true &&
                pending.acceptedLocally && pending.acknowledge) {
                clearVideoUpgrade()
                completeVideoUpgrade()
            }
            "videoUpgradeCancel" -> if (pending?.id == id) clearVideoUpgrade()
        }
    }

    private fun completeVideoUpgrade() {
        // The authenticated session stays open. Each device must still explicitly enable its camera.
        mutable.value = mutable.value.copy(videoUpgraded = true)
        routeAudio()
        updateProximity()
    }

    private fun approve(exchange: CallAuthentication) {
        if (approval == null) {
            exchange.confirm()
            approval = exchange.approval()
            record("AUTH_LOCAL_APPROVED", "ms=${SystemClock.elapsedRealtime() - authenticationStarted}")
            sendSignal(exchange.hello)
            approval?.let(::sendSignal)
        }
        members(session.state.value)
        announceActivity()
    }

    private fun resetAuthentication() {
        clearVideoUpgrade()
        main.removeCallbacks(retryAuthentication)
        authentication = null
        authenticatingRoom = null
        authenticatingPeer = null
        authenticatingRoomSecret = null
        approval = null
        disposePeer()
    }
    private fun sdpObserver(onCreated: (SessionDescription) -> Unit = {}, onSet: () -> Unit = {}): SdpObserver {
        val run = peerGeneration
        return object : SdpObserver {
            override fun onCreateSuccess(description: SessionDescription) { main.post { if (run == peerGeneration && !closed) onCreated(description) } }
            override fun onSetSuccess() { main.post { if (run == peerGeneration && !closed) onSet() } }
            override fun onCreateFailure(error: String) { failed(error) }
            override fun onSetFailure(error: String) { failed(error) }
            private fun failed(error: String) { main.post {
                if (run != peerGeneration || closed) return@post
                record("SDP_NEGOTIATION_FAILED")
                remoteSdp = null
                negotiating = false
                scheduleRecovery()
            } }
        }
    }

    private fun disposePeer() {
        main.removeCallbacks(recover)
        main.removeCallbacks(sampleStats)
        main.removeCallbacks(checkCallFlags)
        callFlagsMayBeStale = false; waitForCallFlagsUntil = 0
        videoSender = null
        audioSender = null
        remoteAudio = null
        audioWatchdog.reset()
        mutable.value.remoteVideo?.let { runCatching { it.removeSink(remoteFrameSink) } }
        videoWatchdog.reset()
        remoteVideoRecovery.reset()
        lastRemoteFrame = 0L
        lastRequestedCameraRestart = -30_000L
        remoteVideoSending = null
        lastVideoHealth = null
        lastRefresh = -30_000L
        senderRecoveryDeadline = 0L
        peerGeneration++; peer?.close(); peer?.dispose(); peer = null; remoteId = null
        negotiationId = null; negotiating = false; hasRemoteDescription = false
        remoteSdp = null; localSdp = null; remoteCandidates.clear(); localCandidates.clear()
        signalingOnline = false; recovering = false; wasConnected = false; recoveryAttempts = 0
        peerRestartRequested = false
        lastPeerRestart = -30_000L
        statsSampler = CallStatsSampler()
        latestVideoStats = null
        latestVideoStatsAt = 0L
        initialMediaTimeout.reset()
        diagnosticsState.value = diagnosticReport().takeIf { it.isNotBlank() } ?: diagnosticPrefs.getString("recent", null)
        appliedProfile = null
        warningFilter.reset()
        mutable.value = mutable.value.copy(remoteVideo = null, remoteSharing = false, retryAvailable = false,
            connectedAtMs = firstMediaTick.takeIf { mutable.value.active } ?: 0L, mediaWarning = null)
    }
    private fun partnerEnded() {
        stopCall(notifyPartner = false)
        if (session.state.value.pairedCallId != null) session.leave(notify = false)
        mutable.value = mutable.value.copy(connection = "Partner ended the call")
    }

    fun startupFailed(message: String) = session.failCallStartup(message)

    fun stop() = stopCall(notifyPartner = true)

    fun terminatePairedCall(id: String) {
        if (session.state.value.pairedCallId == id) revokePairedSession()
    }

    fun revokePairedSession() {
        if (session.state.value.pairKind != null) {
            stopCall(notifyPartner = false)
            session.leave(notify = false)
        }
    }

    private fun stopCall(notifyPartner: Boolean) {
        val wasActive = mutable.value.active
        if (mutable.value.active) TogetherVibration.callEnded(context)
        if (mutable.value.active) record(if (notifyPartner) "LOCAL_CALL_END" else "REMOTE_OR_REVOKED_CALL_END")
        if (wasActive) {
            checkpointCallReport(force = true, ended = true)
            activeDiagnosticReport = null
        }
        main.removeCallbacks(cameraWatch)
        main.removeCallbacks(restartCamera)
        if (mutable.value.active) session.state.value.pairedCallId?.let { id ->
            val connected = firstMediaTick
            val duration = if (connected > 0) (android.os.SystemClock.elapsedRealtime() - connected).coerceAtLeast(0L) else 0L
            (context.applicationContext as? SaoreoApp)?.pairing?.callMedia(id, firstMediaWallTime, duration, true)
        }
        firstMediaWallTime = 0L
        firstMediaTick = 0L
        lastIncomingUpgrade = null
        lastDeclinedUpgrade = null
        activeAcceptance = null
        main.removeCallbacks(networkChanged)
        if (monitoringNetwork) {
            connectivity.unregisterNetworkCallback(networkCallback)
            monitoringNetwork = false
        }
        checkedNetwork = null
        if (notifyPartner && mutable.value.active) {
            sendAuthenticated(JSONObject().put("type", "hangup"))
            (context.applicationContext as? SaoreoApp)?.pairing?.finishCall(session.state.value.pairedCallId, "end")
        }
        mutable.value = mutable.value.copy(active = false, videoUpgraded = false, chatSessionId = null)
        updateProximity()
        showAudioActivity(false)
        muteRemote(false)
        remoteAudio = null
        torch(false)
        stopScreenShare()
        incomingPreview.clear()
        continuedIncomingPreview = false
        videoPauseRevision = 0
        lastManualRefreshAt = -10_000L
        camera(false); audioTrack.setEnabled(false); resetAuthentication()
        mutable.value = mutable.value.copy(active = false, mic = false, camera = false, partnerMicMuted = false,
            connection = "Call is off", error = null, videoPaused = false, frontCamera = false)
        announce()
        if (wasActive) session.endCallStream()
        TogetherActiveCallService.end(context, this)
        selectedOutput = null
        selectedInput = null
        adm.setPreferredInputDevice(null)
        audioManager.clearCommunicationDevice(); audioManager.mode = oldMode
    }
    internal fun notificationRingId(): String? = session.state.value.pairedCallId

    fun hangUp() {
        stop()
        if (session.state.value.pairedCallId != null) session.leave()
    }
    fun reportError(error: String) { mutable.value = mutable.value.copy(error = error) }

    fun shareScreen(result: Intent) {
        check(mutable.value.active && screenCapturer == null)
        val capture = ScreenCapturerAndroid(result, object : MediaProjection.Callback() {
            override fun onStop() { main.post { stopScreenShare() } }
        })
        screenCapturer = capture
        try {
            val source = factory.createVideoSource(true).also { screenSource = it }
            val helper = SurfaceTextureHelper.create("SAOREO-screen", egl.eglBaseContext).also { screenTexture = it }
            capture.initialize(helper, context, source.capturerObserver)
            val metrics = context.resources.displayMetrics
            val scale = minOf(1f, 1280f / maxOf(metrics.widthPixels, metrics.heightPixels))
            capture.startCapture((metrics.widthPixels * scale).toInt(), (metrics.heightPixels * scale).toInt(), 15)
            val track = factory.createVideoTrack("saoreo-screen", source).also { screenTrack = it }
            check(videoSender?.setTrack(track, false) == true)
            camera(false)
            configureVideoSender()
            mutable.value = mutable.value.copy(sharing = true, localVideo = track)
            announceScreenShare()
            announce()
        } catch (error: RuntimeException) {
            stopScreenShare()
            throw error
        }
    }

    fun stopScreenShare() {
        val capture = screenCapturer ?: return
        screenCapturer = null
        videoSender?.setTrack(videoTrack, false)
        runCatching { capture.stopCapture() }
        capture.dispose()
        screenTrack?.dispose(); screenTrack = null
        configureVideoSender()
        screenSource?.dispose(); screenSource = null
        screenTexture?.dispose(); screenTexture = null
        mutable.value = mutable.value.copy(sharing = false, localVideo = if (continuedIncomingPreview) incomingTrack else videoTrack)
        TogetherActiveCallService.projectionEnded(this)
        announceScreenShare()
        announce()
    }
    private fun networkLost() {
        if (closed) return
        if (mutable.value.active) record("SIGNALING_LOST", "mediaConnected=${mediaConnected()}")
        signalingOnline = false
        callFlagsMayBeStale = true
        if (mutable.value.partnerMicMuted) mutable.value = mutable.value.copy(partnerMicMuted = false)
        if (mutable.value.active && peer != null && !mediaConnected()) scheduleRecovery()
    }
    override fun close() {
        if (closed) return
        stop(); closed = true; session.onSignal = null; session.onConnectionLost = null; session.onSignalingDiagnostic = null; session.callOnReconnect = null
        cameraManager.unregisterTorchCallback(torchCallback)
        audioManager.unregisterAudioDeviceCallback(deviceCallback)
        audioManager.removeOnCommunicationDeviceChangedListener(routeListener)
        if (!cameraTeardown) releaseNativeResources()
    }
    private fun releaseNativeResources() {
        audioTrack.dispose(); audioSource.dispose(); incomingTrack.dispose(); videoTrack.dispose(); videoSource.dispose()
        factory.dispose(); adm.release(); egl.release()
    }
    companion object {
        private val secureFingerprint = Regex("(?mi)^a=fingerprint:sha-256 (?:[0-9a-f]{2}:){31}[0-9a-f]{2}\\r?$")
        fun outputName(device: AudioDeviceInfo): String = when (device.type) {
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Speaker"
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "Earpiece"
            AudioDeviceInfo.TYPE_BUILTIN_MIC -> "Phone microphone"
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET -> "Bluetooth headset"
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET -> "Headphones"
            else -> device.productName.toString()
        }
    }
}
