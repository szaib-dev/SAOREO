package com.codetic.saoreo

import android.Manifest
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.OrientationEventListener
import android.view.Surface as DisplaySurface
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.LocalActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoTrack

private object TogetherSessionHost {
    private val scope = CoroutineScope(Dispatchers.Main.immediate)
    private var store: ViewModelStore? = null
    private var views = 0
    private var release: Job? = null

    fun acquire(application: android.app.Application): TogetherSession {
        release?.cancel()
        release = null
        val current = store ?: ViewModelStore().also { store = it }
        views++
        return ViewModelProvider(current, ViewModelProvider.AndroidViewModelFactory.getInstance(application))
            .get(TogetherSession::class.java)
    }

    fun detach(session: TogetherSession, changingConfigurations: Boolean) {
        views--
        if (views != 0) return
        val current = store ?: return
        release = scope.launch {
            if (changingConfigurations) delay(2_000)
            session.callController.state.first { !it.active }
            if (views == 0 && store === current) {
                store = null
                current.clear()
            }
        }
    }
}

class TogetherActivity : ComponentActivity() {
    private val pairing get() = (application as SaoreoApp).pairing
    private var pipMode by mutableStateOf(false)
    internal var floatingCall by mutableStateOf(false)
    internal var floatingChatLimitPx by mutableStateOf<Float?>(null)
    internal var expandCallRequest by mutableIntStateOf(0)
        private set
    internal fun expandFloatingCall() {
        floatingCall = false
        expandCallRequest++
    }
    private var unlocked by mutableStateOf(false)
    private var authActive = false
    private val shareLauncher = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) {
        showingExternalPicker = false
    }

    internal fun launchTogetherShare(intent: android.content.Intent) {
        showingExternalPicker = true
        try { shareLauncher.launch(android.content.Intent.createChooser(intent, "Share media")) }
        catch (_: android.content.ActivityNotFoundException) { showingExternalPicker = false }
    }

    private val lockPreferences get() = getSharedPreferences("together-lock", MODE_PRIVATE)

    internal fun authenticateTogether(onSuccess: () -> Unit, onError: (String) -> Unit) {
        if (authActive) return
        val manager = getSystemService(android.hardware.biometrics.BiometricManager::class.java)
        if (manager.canAuthenticate(android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG) !=
            android.hardware.biometrics.BiometricManager.BIOMETRIC_SUCCESS) {
            onError("Set up a strong fingerprint or biometric in Android settings first.")
            return
        }
        authActive = true
        val prompt = android.hardware.biometrics.BiometricPrompt.Builder(this)
            .setTitle("Unlock Together")
            .setAllowedAuthenticators(android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG)
            .setNegativeButton("Cancel", mainExecutor) { _, _ -> authActive = false; onError("Tap Unlock when you’re ready.") }
            .build()
        prompt.authenticate(android.os.CancellationSignal(), mainExecutor,
            object : android.hardware.biometrics.BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: android.hardware.biometrics.BiometricPrompt.AuthenticationResult) {
                    authActive = false
                    onSuccess()
                }
                override fun onAuthenticationError(code: Int, message: CharSequence) {
                    authActive = false
                    onError(if (code == android.hardware.biometrics.BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED ||
                        code == android.hardware.biometrics.BiometricPrompt.BIOMETRIC_ERROR_CANCELED) "Tap Unlock when you’re ready." else message.toString())
                }
            })
    }
    internal var showingExternalPicker = false
    private var currentSession by mutableStateOf<TogetherSession?>(null)
    private var missingCallAccess by mutableStateOf(emptyList<TogetherPermission>())
    private var callAccessSettingsError by mutableStateOf(false)
    private var pendingTogetherIntent: Intent? = null
    private var initialInvite by mutableStateOf("")
    private var pairLink by mutableStateOf<PairLink?>(null)
    private var notificationAnswer by mutableStateOf<String?>(null)
    private var notificationHistory by mutableStateOf(false)
    private var notificationChat by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        pendingTogetherIntent = intent
        refreshCallAccess()
        pipMode = isInPictureInPictureMode
        setContent {
            val app = application as SaoreoApp
            val settings by app.preferences.flow.collectAsStateWithLifecycle(Settings())
            val togetherTheme by pairing.appearance.theme.collectAsStateWithLifecycle()
            AppTheme(settings.copy(theme = togetherTheme.mode.name)) {
                PairedConversationTheme(togetherTheme) {
                    Surface(Modifier.fillMaxSize()) {
                        if (missingCallAccess.isNotEmpty()) {
                            TogetherPermissionsScreen(missingCallAccess, callAccessSettingsError,
                                { callAccessSettingsError = !it.openSettings(this@TogetherActivity) }, ::finish)
                            return@Surface
                        }
                        val session = currentSession ?: return@Surface
                        LaunchedEffect(session) {
                            if (initialInvite.isBlank() && pairLink == null && notificationAnswer == null && !intent.hasExtra(EXTRA_SHOW_RING)) {
                                session.restoreGame()
                            }
                        }
                        Box(Modifier.fillMaxSize()) {
                            val calling by session.callController.state.collectAsState()
                            val room by session.state.collectAsState()
                            val pair by pairing.state.collectAsState()
                            val allowed = !lockPreferences.getBoolean("enabled", false) || unlocked
                            val partner = room.members.firstOrNull { it.id != room.member }
                            val video = calling.active && (room.pairKind == PairKind.VIDEO || calling.videoUpgraded ||
                                calling.camera || partner?.camera == true || calling.remoteSharing || calling.sharing)
                            LaunchedEffect(calling.active) {
                                if (!calling.active) {
                                    floatingCall = false
                                    if (pipMode) finish()
                                }
                            }
                            if (allowed && pipMode) CameraTile(pair.partner ?: partner?.name ?: "Partner", calling.remoteVideo,
                                partner?.camera == true || calling.remoteSharing, session.callController, false,
                                Modifier.fillMaxSize(), rounded = false, showLabel = false, clipVideo = true, fill = !calling.remoteSharing)
                            else if (allowed) {
                                TogetherScreen(session, initialInvite, ::finish, pairing, pairLink, { pairLink = null },
                                    notificationAnswer, { notificationAnswer = null }, pipMode,
                                    notificationHistory, { notificationHistory = false }, notificationChat, { notificationChat = false })
                                FloatingTogetherCall(session.callController, calling,
                                    pair.partner ?: partner?.name ?: "Partner", calling.active && floatingCall && video && pair.vanishSession == null,
                                    partner?.camera == true || calling.remoteSharing, floatingChatLimitPx, ::expandFloatingCall)
                            } else {
                                var lockError by remember { mutableStateOf<String?>(null) }
                                LaunchedEffect(Unit) { authenticateTogether({ unlocked = true }, { lockError = it }) }
                                TogetherUnlockScreen(lockError) { authenticateTogether({ unlocked = true }, { lockError = it }) }
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        currentSession?.let { TogetherSessionHost.detach(it, isChangingConfigurations) }
        currentSession = null
        super.onDestroy()
    }

    internal fun minimizeCall(): Boolean {
        val session = currentSession ?: return false
        val calling = session.callController.state.value
        val room = session.state.value
        if (!calling.active || (lockPreferences.getBoolean("enabled", false) && !unlocked) ||
            !(room.pairKind == PairKind.VIDEO || calling.videoUpgraded || calling.camera || calling.sharing ||
                calling.remoteSharing || room.members.any { it.id != room.member && it.camera }) ||
            pairing.state.value.vanishSession != null ||
            window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0) return false
        return runCatching { enterPictureInPictureMode(android.app.PictureInPictureParams.Builder()
            .setAspectRatio(android.util.Rational(9, 16)).build()) }.getOrDefault(false)
    }

    override fun onPictureInPictureModeChanged(inPictureInPictureMode: Boolean, config: Configuration) {
        super.onPictureInPictureModeChanged(inPictureInPictureMode, config)
        pipMode = inPictureInPictureMode
        currentSession?.callController?.activity(if (inPictureInPictureMode) "pip" else if (lifecycle.currentState == Lifecycle.State.RESUMED) "foreground" else "background")
        if (!inPictureInPictureMode && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
            currentSession?.callController?.state?.value?.active == true) expandFloatingCall()
    }

    override fun onUserLeaveHint() {
        if (showingExternalPicker || !minimizeCall()) super.onUserLeaveHint()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        pendingTogetherIntent = intent
        refreshCallAccess()
        if (intent.action == EXTRA_RESTORE_ACTIVE_CALL && currentSession?.callController?.state?.value?.active == true)
            expandFloatingCall()
    }

    override fun onResume() {
        super.onResume()
        refreshCallAccess()
        if (missingCallAccess.isEmpty()) currentSession?.callController?.background(false)
        pairing.visible(missingCallAccess.isEmpty())
    }

    override fun onPause() {
        if (!showingExternalPicker && !authActive && !pipMode && currentSession?.callController?.state?.value?.active != true)
            unlocked = false
        pairing.visible(false)
        super.onPause()
    }

    private fun refreshCallAccess() {
        missingCallAccess = missingTogetherPermissions(this)
        if (missingCallAccess.isNotEmpty()) {
            setShowWhenLocked(false)
            setTurnScreenOn(false)
            return
        }
        callAccessSettingsError = false
        if (currentSession == null) currentSession = TogetherSessionHost.acquire(application)
        pendingTogetherIntent?.let(::readLink)
        pendingTogetherIntent = null
    }

    private fun readLink(intent: Intent) {
        val noticeId = intent.data?.takeIf { it.scheme == "saoreo-ring" }?.schemeSpecificPart
        val ringing = noticeId != null &&
            (intent.getBooleanExtra(EXTRA_SHOW_RING, false) || intent.getStringExtra(EXTRA_PAIR_ANSWER) == noticeId) &&
            TogetherIncomingNotifications.permitsLockScreen(this, noticeId) && togetherCallPopupAllowed(this)
        setShowWhenLocked(ringing)
        setTurnScreenOn(ringing)
        if (ringing) android.util.Log.i("TogetherDelivery", "event=lock_screen_activity call_id=$noticeId")
        val uri = intent.data?.let { data ->
            val secret = intent.getStringExtra("callSecret")?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{43}")) }
            if (data.fragment == null && secret != null) data.buildUpon().fragment(secret).build() else data
        }
        pairLink = PairLink.parse(uri)
        initialInvite = uri?.takeIf {
            it.isHierarchical && (it.scheme == "saoreo" && it.host == "together" ||
                it.scheme == "https" && it.host == "szaibdev.duckdns.org" && it.port == 8765 && it.path == "/together/join")
        }?.let { if (it.scheme == "saoreo" && it.path == "/join") it.toString() else it.getQueryParameter("invite") }.orEmpty()
        notificationAnswer = pairing.consumeNotificationAnswer(intent.getStringExtra(EXTRA_PAIR_ANSWER), intent.getStringExtra("pairAnswerNonce"))
        notificationHistory = intent.getBooleanExtra("openCallHistory", false)
        notificationChat = intent.getBooleanExtra(EXTRA_OPEN_PAIRED_CHAT, false)
    }
}

@Composable
internal fun TogetherUnlockScreen(message: String?, unlock: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.fillMaxSize().background(colors.background).safeDrawingPadding().padding(horizontal = 32.dp),
        contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 340.dp).fillMaxWidth().verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Text(buildAnnotatedString {
                append("Unlock ")
                withStyle(SpanStyle(color = colors.primary)) { append("Together") }
            }, style = MaterialTheme.typography.headlineMedium, color = colors.onBackground, textAlign = TextAlign.Center)
            Spacer(Modifier.height(12.dp))
            Text("Use your fingerprint to open your conversation.", color = colors.onSurfaceVariant,
                style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
            Spacer(Modifier.height(24.dp))
            Spacer(Modifier.size(24.dp, 3.dp).clip(RoundedCornerShape(2.dp)).background(colors.primary))
            Spacer(Modifier.height(56.dp))
            Text(message ?: "Tap Unlock when you’re ready.", color = colors.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
            Spacer(Modifier.height(20.dp))
            OutlinedButton(unlock, Modifier.fillMaxWidth().heightIn(min = 48.dp),
                shape = RoundedCornerShape(28.dp), border = androidx.compose.foundation.BorderStroke(1.dp, colors.primary.copy(alpha = .6f)),
                colors = ButtonDefaults.outlinedButtonColors(containerColor = colors.primary.copy(alpha = .08f), contentColor = colors.primary)) {
                Text("Unlock", style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

private val reactions = linkedMapOf("heart" to "\u2764\ufe0f", "laugh" to "\ud83d\ude02", "wow" to "\ud83d\ude2e", "clap" to "\ud83d\udc4f", "fire" to "\ud83d\udd25", "kiss" to "\ud83d\ude18")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TogetherScreen(session: TogetherSession, initialInvite: String, finish: () -> Unit,
    pairing: TogetherPairing, pairLink: PairLink?, closePairLink: () -> Unit,
    notificationAnswer: String?, clearNotificationAnswer: () -> Unit, pipMode: Boolean = false,
    openCallHistory: Boolean = false, clearCallHistory: () -> Unit = {},
    openMessageNotification: Boolean = false, clearMessageNotification: () -> Unit = {}) {
    val room by session.state.collectAsStateWithLifecycle()
    val paired by pairing.state.collectAsStateWithLifecycle()
    var pastedPairLink by remember { mutableStateOf<PairLink?>(null) }
    val activePairLink = pairLink ?: pastedPairLink
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current
    val activity = LocalActivity.current as? TogetherActivity
    val call = session.callController
    val calling by call.state.collectAsStateWithLifecycle()
    LaunchedEffect(paired.ring?.id, paired.requesting) {
        if (paired.ring != null || paired.requesting != null) call.prewarmIdentity()
    }
    val gameState by session.games.state.collectAsStateWithLifecycle()
    var partnerSettings by rememberSaveable { mutableStateOf(false) }
    var showSavedCallReports by rememberSaveable { mutableStateOf(false) }
    if (showSavedCallReports) SavedCallReportsSheet { showSavedCallReports = false }
    var pairedPage by rememberSaveable { mutableStateOf<PairedPage?>(null) }
    var returnPage by rememberSaveable { mutableStateOf<PairedPage?>(null) }
    val chatTheme by pairing.appearance.theme.collectAsStateWithLifecycle()
    val partnerPhotoRevision by pairing.appearance.photoRevision.collectAsStateWithLifecycle()
    val partnerPhoto = pairing.appearance.partnerPhoto(pairing.conversationId)
    fun navigatePaired(page: PairedPage, returnTo: PairedPage? = null) {
        pairedPage = page
        returnPage = returnTo
        partnerSettings = false
    }
    fun backPaired() {
        pairedPage = returnPage
        returnPage = null
    }
    LaunchedEffect(openCallHistory, paired.partner) {
        if (openCallHistory && paired.partner != null) {
            navigatePaired(PairedPage.Calls)
            clearCallHistory()
        }
    }
    var manualRoom by rememberSaveable { mutableStateOf(false) }
    var conversationSearch by rememberSaveable { mutableStateOf(false) }
    var conversationDuringCall by rememberSaveable(room.room) { mutableStateOf(false) }
    var showConversation by rememberSaveable { mutableStateOf(false) }
    var showPairingSetup by rememberSaveable { mutableStateOf(false) }
    var activitiesChooser by rememberSaveable { mutableStateOf(false) }
    var openGamesAfterJoin by rememberSaveable { mutableStateOf(false) }
    fun openConversation(search: Boolean = false) {
        manualRoom = false
        showPairingSetup = false
        pairedPage = null
        showConversation = true
        conversationSearch = search
    }
    LaunchedEffect(paired.partner) {
        if (paired.partner != null) showPairingSetup = false
        else showConversation = false
    }
    LaunchedEffect(openMessageNotification, paired.partner) {
        if (openMessageNotification && paired.partner != null) {
            openConversation()
            if (room.pairKind != null && room.room.isNotEmpty()) conversationDuringCall = true
            clearMessageNotification()
        }
    }
    val pairedRoom = room.pairKind != null
    val atTogetherRoot = (room.room.isEmpty() || room.warmingCall) && initialInvite.isBlank() && activePairLink == null
    val conversationPage = paired.partner != null && ((atTogetherRoot && !manualRoom && showConversation) ||
        (conversationDuringCall && pairedRoom && room.room.isNotEmpty()))
    val homePage = atTogetherRoot && !manualRoom && !showPairingSetup && !conversationPage
    var showGames by rememberSaveable(room.room) { mutableStateOf(false) }
    LaunchedEffect(room.room, room.connected, openGamesAfterJoin) {
        if (openGamesAfterJoin && room.connected && room.room.isNotEmpty()) {
            showGames = room.pairKind == PairKind.WATCH || manualRoom
            openGamesAfterJoin = false
        }
    }
    fun browseWithGame() {
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
    }
    val playback = remember(session) { TogetherPlayback(session) }
    var showLeave by remember { mutableStateOf(false) }
    var fullMovie by rememberSaveable { mutableStateOf(false) }
    val standalone = !room.warmingCall && (room.pairKind == PairKind.AUDIO || room.pairKind == PairKind.VIDEO)
    LaunchedEffect(conversationPage, activity?.floatingCall, pairedPage) {
        if (lifecycle.lifecycle.currentState == Lifecycle.State.RESUMED) {
            call.activity(if (conversationPage || activity?.floatingCall == true || pairedPage != null) "in_app" else "foreground")
        }
    }
    val callView = !conversationPage && activity?.floatingCall != true &&
        (standalone || calling.active) && room.showFullCall(standalone)
    fun showStream() {
        if (!room.connected) {
            session.error("Reconnect to Together to switch views.")
            return
        }
        conversationDuringCall = false
        session.fullCall(false)
    }
    LaunchedEffect(activity?.expandCallRequest) {
        if ((activity?.expandCallRequest ?: 0) > 0 && calling.active) {
            conversationDuringCall = false
            pairedPage = null
            showGames = false
            if (room.media != null || room.callViewSelected) session.fullCall(true)
        }
    }
    val fullscreen = fullMovie && !callView && room.media != null
    var expandedCamera by remember(fullscreen, callView) { mutableStateOf<String?>(null) }
    var movieControls by remember(fullscreen, room.media?.id) { mutableStateOf(true) }
    var movieControlsTouched by remember { mutableLongStateOf(0) }
    LaunchedEffect(movieControls, movieControlsTouched, room.timeline.playing, playback.buffering) {
        if (!room.timeline.playing || playback.buffering) movieControls = true
        else if (movieControls) {
            delay(7000)
            movieControls = false
        }
    }

    var callChat by rememberSaveable { mutableStateOf(false) }
    var partnerLeft by rememberSaveable(room.room) { mutableStateOf(false) }
    var partnerSeen by rememberSaveable(room.room) { mutableStateOf(false) }
    val peer = room.members.firstOrNull { it.id != room.member }
    val initializeLegacyCallView = standalone && room.connected && calling.active && peer?.call == true &&
        room.seekRevision == null && room.media == null && !room.callViewSelected &&
        room.members.any { it.id == room.member && it.call && it.ordinal == 0 }
    LaunchedEffect(room.room, initializeLegacyCallView) {
        if (initializeLegacyCallView) session.fullCall(true)
    }
    val connectionNotice = when {
        calling.active && calling.connection != "Connected" -> null
        room.room.isEmpty() -> null
        !room.connected -> "Reconnecting to Together…"
        room.connectionSlow == true -> "Together signaling is slow"
        peer != null && !peer.online -> "Partner reconnecting…"
        else -> null
    }
    fun openFullCall() {
        if (calling.active) {
            if (room.connected && peer?.online == true && peer.call) session.fullCall(true)
            else session.error("Wait for your partner to reconnect before switching views.")
        } else if (paired.partner != null && room.room.isEmpty()) pairing.ring(PairKind.VIDEO)
        else session.error("Have your partner join the Watch call before opening it fullscreen.")
    }

    fun endRoom() { call.stop(); session.leave() }
    var acceptingVideoId by rememberSaveable { mutableStateOf<String?>(null) }
    var acceptingVideoUntil by rememberSaveable { mutableLongStateOf(0L) }
    var videoSetupDeadline by rememberSaveable { mutableLongStateOf(0L) }
    var dismissedVideoId by rememberSaveable { mutableStateOf<String?>(null) }
    fun answerIncomingVideo(ring: PairRing): Boolean {
        if (acceptingVideoId != null || dismissedVideoId == ring.id || SystemClock.elapsedRealtime() >= ring.until) return false
        acceptingVideoId = ring.id
        acceptingVideoUntil = ring.until
        videoSetupDeadline = SystemClock.elapsedRealtime() + 45_000
        call.markLocalAcceptance(ring.id)
        val sent = pairing.answer(ring.id, true)
        if (!sent) acceptingVideoId = null
        return sent
    }
    LaunchedEffect(paired.call, room.pairedCallId) {
        val terminal = paired.call?.takeIf { it.phase.terminal && it.id == room.pairedCallId }
        if (terminal != null) {
            call.revokePairedSession()
        }
    }
    LaunchedEffect(paired.ring?.id, paired.ring?.warmTicket) {
        val ring = paired.ring ?: return@LaunchedEffect
        val ticket = ring.warmTicket ?: return@LaunchedEffect
        val endpoint = pairing.server ?: return@LaunchedEffect
        if (paired.launch == null && SystemClock.elapsedRealtime() < ring.until) {
            session.prewarmCall(ring.id, endpoint, ring.kind, ticket)
        }
    }
    LaunchedEffect(room.warmingCall, room.pairedCallId, paired.ring?.id, paired.launch?.id) {
        val warming = room.pairedCallId?.takeIf { room.warmingCall } ?: return@LaunchedEffect
        val ring = paired.ring?.takeIf { it.id == warming }
        if (paired.launch?.id != warming) {
            delay(if (ring != null) (ring.until - SystemClock.elapsedRealtime()).coerceAtLeast(0L) + 5_000 else 5_000)
            session.discardWarmCall(warming)
        }
    }
    LaunchedEffect(paired.launch?.id) {
        val launch = paired.launch ?: return@LaunchedEffect
        pairedPage = null
        returnPage = null
        if (room.room != launch.ticket.optString("room") &&
            !(launch.kind == PairKind.VIDEO && call.keepsIncomingPreview(launch.id))) call.stop()
        session.enterPair(launch)
        call.markLaunchAcceptance(launch)
    }
    LaunchedEffect(notificationAnswer, paired.ring?.id, paired.connected) {
        val id = notificationAnswer ?: return@LaunchedEffect
        val ring = paired.ring?.takeIf { it.incoming && it.id == id && it.until > SystemClock.elapsedRealtime() }
        if (paired.connected && ring != null) {
            val sent = if (ring.kind == PairKind.VIDEO) answerIncomingVideo(ring) else pairing.answer(id, true)
            if (sent || acceptingVideoId == id) clearNotificationAnswer()
        } else if (paired.connected) clearNotificationAnswer()
    }
    LaunchedEffect(room.room, room.connected, peer?.id, peer?.online, peer?.call) {
        if (room.room.isEmpty()) {
            partnerLeft = false
            partnerSeen = false
            fullMovie = false
        } else if (room.connected) {
            val online = peer?.online == true
            if (partnerSeen && peer == null) {
                if (standalone) {
                    endRoom()
                    session.error("Call ended")
                    return@LaunchedEffect
                } else {
                    partnerLeft = true
                    if (room.wanted) session.playback("pause")
                }
            }
            if (online) partnerLeft = false
            if (peer != null) partnerSeen = partnerSeen || online
        }
    }
    var browseYouTube by rememberSaveable { mutableStateOf(false) }
    var showNetflix by remember { mutableStateOf(false) }
    var showMedia by remember { mutableStateOf(false) }
    var showOutput by remember { mutableStateOf(false) }
    var showRoomOptions by remember { mutableStateOf(false) }
    var showPrivateSource by remember { mutableStateOf(false) }
    var queueNew by remember { mutableStateOf(false) }
    var tab by rememberSaveable { mutableStateOf("Chat") }
    var streamChatStart by rememberSaveable(room.room) { mutableStateOf<Long?>(null) }
    var roomStreamChatStart by rememberSaveable(room.room) { mutableStateOf<Long?>(null) }
    var pickingStreamFile by remember { mutableStateOf(false) }
    val choosingStream = calling.active && !queueNew && (showMedia || browseYouTube || pickingStreamFile)
    LaunchedEffect(room.room, room.connected, choosingStream) {
        if (room.connected && calling.active) {
            session.streamPicker(choosingStream)
            while (choosingStream) {
                delay(5_000)
                session.streamPicker(true)
            }
        }
    }
    LaunchedEffect(room.room, room.media?.id, room.callFullscreen, room.callViewSelected) {
        if (room.media == null) fullMovie = false
        if (calling.active && (room.media != null || room.callViewSelected)) {
            conversationDuringCall = false
            activity?.floatingCall = false
            showGames = false
            pairedPage = null
            callChat = false
            if (!room.callFullscreen) showMedia = false
        }
        if (room.media != null && !room.callFullscreen) {
            if (streamChatStart == null) {
                streamChatStart = System.currentTimeMillis()
                roomStreamChatStart = session.serverNow()
            }
            tab = "Queue"
        }
    }
    val streamMessages = room.chat.filter { it.time >= (roomStreamChatStart ?: Long.MIN_VALUE) }
    var message by rememberSaveable { mutableStateOf("") }
    CallFeedbackTone(
        outgoing = paired.requesting != null || paired.ring?.incoming == false,
        ringing = paired.ring?.delivered == true,
        silent = paired.ring?.silent == true || paired.requestingSilent,
        reconnecting = calling.active && calling.connectedAtMs > 0 && calling.connection == CALL_RECONNECTING,
    )
    var showReactions by remember { mutableStateOf(false) }
    fun sendMessage() {
        if (message.isNotBlank() && session.send("chat", JSONObject().put("text", message.trim()))) message = ""
    }
    var localSource by rememberSaveable(room.media?.id) { mutableStateOf<String?>(null) }
    var loadingFile by remember { mutableStateOf(false) }
    LaunchedEffect(initialInvite) {
        if (initialInvite.isNotBlank() && room.room.isEmpty()) {
            val name = session.preferences.getString("name", null)?.takeIf { it.isNotBlank() } ?: "Guest"
            session.enter(TOGETHER_SERVER, name, invite = initialInvite)
        }
    }
    var pendingCall by remember { mutableStateOf("voice") }
    var pendingCallRoom by remember { mutableStateOf<String?>(null) }
    var outgoingMuted by rememberSaveable { mutableStateOf(false) }
    var outgoingSpeaker by rememberSaveable { mutableStateOf(false) }
    var outgoingMinimized by rememberSaveable { mutableStateOf(false) }
    var outgoingAttempt by rememberSaveable { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val listState = rememberLazyListState()
    val keyboard = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val configuration = LocalConfiguration.current
    val showChatBanner = !partnerLeft && !showGames && when {
        callView -> !callChat
        fullscreen -> true
        else -> tab == "Queue" && (calling.active || room.media != null)
    }
    val roomPreviews = rememberCallChatPreviews(room, showChatBanner, session::serverNow)
    val pairedMessages by pairing.chat.messages.collectAsStateWithLifecycle()
    val pairedPreviews = rememberPairedCallPreviews(pairedMessages, room.room.takeIf { pairedRoom && calling.active },
        showChatBanner && calling.active)
    val chatPreviews = if (pairedRoom) pairedPreviews else roomPreviews
    LaunchedEffect(pairedPreviews, pipMode, conversationPage) {
        if (pairedRoom && !pipMode && !conversationPage && showChatBanner && calling.active &&
            (callView || fullscreen || room.media == null)) pairing.callPreviewPresented(pairedPreviews.map { it.id })
    }
    LaunchedEffect(room.chat.lastOrNull()?.id, keyboard, tab) {
        if (tab == "Chat" && (room.chat.isNotEmpty() || keyboard)) {
            delay(150); val count = listState.layoutInfo.totalItemsCount
            if (count > 0) listState.animateScrollToItem(count - 1)
        }
    }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (pendingCallRoom == null || session.state.value.room != pendingCallRoom) return@rememberLauncherForActivityResult
        val mic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val camera = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        if (!mic) {
            room.pairedCallId?.let { pairing.callMedia(it, 0L, 0L, true) }
            session.failCallStartup("Microphone permission is needed to join the call")
        }
        else if (pendingCall == "camera") {
            if (camera) { TogetherActiveCallService.updateCamera(context, call); call.camera(true) }
            else session.error("Allow camera access to turn video on")
        }
        else if (pendingCall == "unmute") call.microphone(true)
        else {
            if (!TogetherActiveCallService.begin(context, call, camera, pendingCall == "video" && camera,
                    outgoingAttempt && outgoingMuted, outgoingAttempt && outgoingSpeaker))
                session.failCallStartup("Open Together to start the call.")
            outgoingAttempt = false
        }
    }
    fun startCall(video: Boolean) {
        pendingCallRoom = session.state.value.room.takeIf { it.isNotEmpty() } ?: return
        pendingCall = if (video) "video" else "voice"
        val needed = if (video) arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA, Manifest.permission.BLUETOOTH_CONNECT)
            else arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.BLUETOOTH_CONNECT)
        val retainedPreview = session.state.value.pairedCallId?.let(call::keepsIncomingPreview) == true
        val missing = needed.filter {
            !(retainedPreview && it == Manifest.permission.BLUETOOTH_CONNECT) &&
                ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            val camera = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
            if (!TogetherActiveCallService.begin(context, call, camera, video && camera,
                    outgoingAttempt && outgoingMuted, outgoingAttempt && outgoingSpeaker))
                session.failCallStartup("Open Together to start the call.")
            outgoingAttempt = false
        } else permissions.launch(missing.toTypedArray())
    }
    fun toggleCallCamera() {
        if (calling.videoPaused || calling.camera) call.setSharedVideoPaused(!calling.videoPaused)
        else if (room.pairKind == PairKind.AUDIO && !calling.videoUpgraded) call.requestVideoUpgrade()
        else {
            pendingCallRoom = session.state.value.room.takeIf { it.isNotEmpty() } ?: return
            pendingCall = "camera"
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                TogetherActiveCallService.updateCamera(context, call)
                call.camera(true)
            } else permissions.launch(arrayOf(Manifest.permission.CAMERA))
        }
    }
    var askUpgradeCamera by remember(room.room) { mutableStateOf(false) }
    LaunchedEffect(calling.videoUpgraded) { if (calling.videoUpgraded) askUpgradeCamera = true }
    val callLifecycle by lifecycle.lifecycle.currentStateFlow.collectAsState()
    LaunchedEffect(room.room, standalone, room.connected, room.warmingCall, callLifecycle) {
        if ((standalone || room.pairKind == PairKind.WATCH) && callLifecycle == Lifecycle.State.RESUMED &&
            !calling.active && session.requestCallStartup()) {
            startCall(room.pairKind == PairKind.VIDEO && !room.voiceOnly)
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        activity?.showingExternalPicker = false
        pickingStreamFile = false
        if (uri != null) scope.launch {
            loadingFile = true
            try {
                val item = session.shareLocalVideo(context.contentResolver, uri)
                check(session.setMedia(item, queueNew)) { "Reconnect to the room and choose the video again." }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { session.error(e.message ?: "Unable to share this video.") }
            finally { loadingFile = false }
        }
    }
    LaunchedEffect(paired.vanishSession, calling.sharing) {
        if (paired.vanishSession != null && calling.sharing) call.stopScreenShare()
    }
    val projection = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        activity?.showingExternalPicker = false
        val data = result.data
        if (result.resultCode == android.app.Activity.RESULT_OK && data != null) {
            if (pairing.state.value.vanishSession != null) session.error("Exit Vanish Mode before sharing your screen.")
            else if (!TogetherActiveCallService.project(context, call, data)) session.error("Join the call before sharing your screen.")
        }
    }
    fun toggleScreenShare() {
        if (calling.sharing) call.stopScreenShare()
        else if (calling.active && paired.vanishSession == null) {
            val manager = context.getSystemService(android.media.projection.MediaProjectionManager::class.java)
            activity?.showingExternalPicker = true
            projection.launch(manager.createScreenCaptureIntent())
        }
    }
    LaunchedEffect(room.error, calling.error) {
        val error = room.error ?: calling.error
        if (error != null) { snackbar.showSnackbar(error); session.clearError() }
    }
    val callNotificationIssue by TogetherActiveCallService.notificationIssue.collectAsStateWithLifecycle()
    LaunchedEffect(callNotificationIssue) {
        val issue = callNotificationIssue ?: return@LaunchedEffect
        if (snackbar.showSnackbar(issue, actionLabel = "Settings") == SnackbarResult.ActionPerformed) {
            context.startActivity(Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName))
        }
    }
    LaunchedEffect(paired.error) {
        paired.error?.let { snackbar.showSnackbar(it); pairing.error(null) }
    }
    DisposableEffect(lifecycle, call) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                call.activity(if (activity?.isInPictureInPictureMode == true) "pip" else "background")
                if (!call.state.value.active && session.state.value.connected && session.state.value.media != null) {
                    session.playback("pause")
                }
            }
            if (event == Lifecycle.Event.ON_START) { call.background(false); playback.lastStatus = null; playback.report(); call.refreshOutput() }
        }
        lifecycle.lifecycle.addObserver(observer)
        onDispose { lifecycle.lifecycle.removeObserver(observer) }
    }
    BackHandler(room.room.isNotEmpty() && !keyboard && !pipMode) {
        when {
            showGames -> showGames = false
            callView && callChat -> callChat = false
            callView && room.media != null -> showStream()
            callView && calling.active -> {
                activity?.floatingCall = true
                if (pairedRoom && paired.partner != null) conversationDuringCall = true
                if (room.connected) session.fullCall(false)
            }
            callView -> showStream()
            conversationDuringCall -> conversationDuringCall = false
            fullscreen -> fullMovie = false
            gameState.liveGame() -> browseWithGame()
            calling.active -> if (activity?.minimizeCall() == false) activity.moveTaskToBack(true) else Unit
            else -> showLeave = true
        }
    }
    LaunchedEffect(callView) { if (!callView) callChat = false }
    val videoRing = paired.ring?.takeIf { it.incoming && it.kind == PairKind.VIDEO && it.id != dismissedVideoId }
    val videoId = acceptingVideoId ?: videoRing?.id
    val videoUntil = if (acceptingVideoId != null) acceptingVideoUntil else videoRing?.until ?: 0L
    var videoExpired by remember(videoId, videoUntil) { mutableStateOf(false) }
    LaunchedEffect(videoId, videoUntil) {
        if (videoId != null) {
            delay((videoUntil - SystemClock.elapsedRealtime()).coerceAtLeast(0))
            videoExpired = true
        }
    }
    val videoStage = if (videoId == null || activePairLink != null) IncomingVideoStage.Finished else incomingVideoStage(
        videoId, videoRing?.id, acceptingVideoId == videoId, room.pairedCallId.takeUnless { room.warmingCall }, paired.failedIncomingVideo,
        if (videoExpired) videoUntil else SystemClock.elapsedRealtime(), videoUntil,
    )
    LaunchedEffect(videoId, videoStage) {
        if (videoStage == IncomingVideoStage.Finished && acceptingVideoId == videoId) acceptingVideoId = null
    }
    if (videoStage == IncomingVideoStage.Ringing && videoRing != null) {
        IncomingCallAlert(videoRing) { pairing.presentIncomingAlert(videoRing.id) }
    }
    var revealCall by rememberSaveable(videoId) { mutableStateOf(false) }
    val connectingInCallView = videoStage == IncomingVideoStage.Connecting && room.pairedCallId == videoId &&
        calling.active && callView
    LaunchedEffect(connectingInCallView) {
        if (connectingInCallView) revealCall = true
    }
    LaunchedEffect(acceptingVideoId, revealCall) {
        val id = acceptingVideoId ?: return@LaunchedEffect
        if (revealCall) return@LaunchedEffect
        delay((videoSetupDeadline - SystemClock.elapsedRealtime()).coerceAtLeast(0))
        if (acceptingVideoId == id) {
            dismissedVideoId = id
            acceptingVideoId = null
            call.updateIncomingPreview(null)
            if (session.state.value.pairedCallId == id) endRoom()
            session.error("The incoming video call could not be connected.")
        }
    }
    val incomingVideoCoversCall = videoStage != IncomingVideoStage.Finished && !revealCall
    val visibleCall = callView && !incomingVideoCoversCall
    val videoCall = visibleCall &&
        (room.pairKind != PairKind.AUDIO || calling.videoUpgraded || calling.sharing || calling.remoteSharing)
    val inlinePreview = !incomingVideoCoversCall && calling.active && (activity?.floatingCall == true ||
        !conversationPage && !homePage && tab == "Queue") &&
        (calling.camera || peer?.camera == true || calling.sharing || calling.remoteSharing)
    TogetherWindow(fullscreen && !incomingVideoCoversCall, visibleCall, videoCall,
        inlinePreview, videoCall && !callChat) { fullMovie = false }
    val previewAllowed = IncomingVideoPreviewAccess(videoId.takeIf {
        !pipMode && !room.warmingCall && videoStage != IncomingVideoStage.Finished
    }, call)
    val videoPreview = calling.localVideo.takeIf {
        previewAllowed && calling.camera && (calling.incomingPreviewReady || calling.active) && !calling.sharing
    }
    fun endIncomingVideo() {
        if (videoId == null) return
        dismissedVideoId = videoId
        acceptingVideoId = null
        call.updateIncomingPreview(null)
        if (videoStage == IncomingVideoStage.Ringing) pairing.answer(videoId, false)
        if (room.pairedCallId == videoId) endRoom()
    }
    val incoming = paired.ring?.takeIf { it.incoming && it.kind == PairKind.AUDIO }
    var acceptedAudioRing by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(acceptedAudioRing, room.room) {
        if (acceptedAudioRing != null) {
            if (room.room.isNotEmpty()) acceptedAudioRing = null
            else { delay(10_000); acceptedAudioRing = null }
        }
    }
    var incomingChat by remember(incoming?.id) { mutableStateOf(false) }
    var expiredIncoming by remember(incoming?.id) { mutableStateOf(false) }
    LaunchedEffect(incoming?.id) {
        if (incoming != null) {
            delay((incoming.until - SystemClock.elapsedRealtime()).coerceAtLeast(0))
            expiredIncoming = true
        }
    }
    val callActivity = LocalActivity.current
    LaunchedEffect(incoming?.id, expiredIncoming, videoStage, callActivity) {
        if ((incoming == null || expiredIncoming) && videoStage != IncomingVideoStage.Ringing) {
            callActivity?.setShowWhenLocked(false)
            callActivity?.setTurnScreenOn(false)
        }
    }
    val videoPresentation = IncomingVideoPresentation(
        paired.partner ?: "Your partner", partnerPhoto, partnerPhotoRevision, MaterialTheme.colorScheme.primary,
        videoPreview, videoStage == IncomingVideoStage.Ringing,
        ::endIncomingVideo, { videoRing?.let(::answerIncomingVideo) },
    )
    val incomingVideoScreen = remember(videoId, call) {
        movableContentOf<IncomingVideoPresentation, Boolean> { incomingVideo, actionsEnabled ->
            val track = incomingVideo.preview
            val camera: (@Composable BoxScope.() -> Unit)? =
                if (track == null) null else { { IncomingVideoCamera(call, track, Modifier.matchParentSize()) } }
            IncomingVideoCallScreen(incomingVideo.partner, incomingVideo.photo, incomingVideo.photoRevision,
                incomingVideo.accent, incomingVideo.ringing, actionsEnabled, incomingVideo.decline, incomingVideo.accept,
                preview = camera)
        }
    }
    if (incomingVideoCoversCall && !connectingInCallView) {
        incomingVideoScreen(videoPresentation, videoStage == IncomingVideoStage.Ringing || room.pairedCallId == videoId)
        return
    }
    if (acceptedAudioRing != null && room.room.isEmpty() && activePairLink == null) {
        PremiumCallBackground {
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                PremiumCallAvatar(paired.partner ?: "Partner", partnerPhoto, partnerPhotoRevision, true)
                Text(paired.partner ?: "Partner", color = MaterialTheme.colorScheme.onBackground, style = MaterialTheme.typography.headlineMedium)
                Spacer(Modifier.height(8.dp))
                Text(CALL_ESTABLISHING, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.titleMedium)
            }
        }
        return
    }
    if (incoming != null && !expiredIncoming && activePairLink == null && !incomingChat) {
        TogetherIncomingCall(incoming, paired.partner ?: "Your partner",
            alertActive = { pairing.presentIncomingAlert(incoming.id) },
            message = { incomingChat = true; openConversation() }, photo = partnerPhoto, photoRevision = partnerPhotoRevision) { accepted ->
            pairing.answer(incoming.id, accepted).also { sent -> if (sent && accepted) {
                call.markLocalAcceptance(incoming.id)
                acceptedAudioRing = incoming.id
            } }
        }
        return
    }
    val outgoing = paired.ring?.takeIf { !it.incoming && it.kind != PairKind.WATCH }
    val outgoingKind = outgoing?.kind ?: paired.requesting?.takeIf { it != PairKind.WATCH }
    LaunchedEffect(outgoingKind, paired.launch?.id, room.room) {
        if (outgoingKind != null && !outgoingAttempt) {
            outgoingAttempt = true
            outgoingMuted = false
            outgoingSpeaker = false
        }
        if (outgoingKind == null) {
            outgoingMinimized = false
            if (paired.launch == null && room.room.isEmpty()) {
                delay(1100)
                outgoingAttempt = false
            }
        }
    }
    if (outgoingKind != null && !outgoingMinimized && activePairLink == null) {
        TogetherOutgoingCall(outgoingKind, paired.partner ?: "Your partner", outgoing?.delivered == true,
            outgoing?.silent == true, call, calling, outgoingMuted, { outgoingMuted = !outgoingMuted },
            outgoingSpeaker, { outgoingSpeaker = !outgoingSpeaker }, minimize = { outgoingMinimized = true; openConversation() },
            cancel = { if (outgoing != null) pairing.cancel(outgoing.id) else pairing.cancelPendingCall() },
            photo = partnerPhoto, photoRevision = partnerPhotoRevision)
        return
    }
    val canCallPartner = paired.connected && paired.ring == null && paired.launch == null &&
        paired.requesting == null && !calling.active
    val partner = paired.partner
    calling.videoUpgrade?.let { upgrade ->
        val needsAnswer = upgrade.incoming && !upgrade.acceptedLocally
        val dismissUpgrade = { if (needsAnswer) call.answerVideoUpgrade(upgrade.id, false) else call.cancelVideoUpgrade() }
        AlertDialog(onDismissRequest = dismissUpgrade,
            title = { Text(if (needsAnswer) "Switch to video?" else "Video call requested") },
            text = { Text(if (needsAnswer) "${partner ?: "Your partner"} wants to switch to video. Your camera stays off until you choose to turn it on."
                else if (upgrade.acceptedLocally) "Confirming the upgrade. Your audio call continues."
                else "Waiting for your partner to accept. Your audio call continues.") },
            confirmButton = { if (needsAnswer) Button({ call.answerVideoUpgrade(upgrade.id, true) }) { Text("Accept") } },
            dismissButton = { TextButton(dismissUpgrade) {
                Text(if (needsAnswer) "Decline" else "Cancel")
            } })
    }
    if (askUpgradeCamera && calling.active && calling.videoUpgraded) AlertDialog(onDismissRequest = { askUpgradeCamera = false },
        title = { Text("Turn on your camera?") }, text = { Text("You can continue with audio and enable video whenever you’re ready.") },
        confirmButton = { Button({ askUpgradeCamera = false; toggleCallCamera() }) { Text("Turn on camera") } },
        dismissButton = { TextButton({ askUpgradeCamera = false }) { Text("Keep off") } })
    if (pairedPage != null && partner != null) {
        BackHandler { backPaired() }
        PairedConversationTheme(chatTheme) {
            Surface(Modifier.fillMaxSize()) {
                androidx.compose.animation.Crossfade(pairedPage, label = "Together page") { page ->
                when (page) {
                    PairedPage.Info -> PartnerInfoPage(pairing, paired, ::backPaired, { navigatePaired(it, PairedPage.Info) },
                        audio = { pairing.ring(PairKind.AUDIO) }, video = { pairing.ring(PairKind.VIDEO) },
                        search = { openConversation(search = true) }, canCall = canCallPartner,
                        oneTime = if (room.room.isEmpty()) ({ pairedPage = null; manualRoom = true }) else null)
                    PairedPage.Calls -> CallHistoryPage(pairing, partner, ::backPaired, canCallPartner)
                    PairedPage.Shared -> SharedContentPage(pairing, ::backPaired)
                    PairedPage.Theme -> ChatThemePage(pairing.appearance, ::backPaired)
                    PairedPage.Wallpaper -> ChatWallpaperPage(pairing.appearance, ::backPaired)
                    PairedPage.Storage -> PairedStoragePage(pairing, ::backPaired)
                    PairedPage.Notifications -> PairedNotificationsPage(pairing, ::backPaired)
                    PairedPage.Settings -> TogetherSettingsPage(pairing, paired, ::backPaired,
                        { navigatePaired(it, PairedPage.Settings) })
                    null -> Unit
                }
                }
            }
        }
        return
    }
    BackHandler(atTogetherRoot && !keyboard && (conversationPage || manualRoom || showPairingSetup)) {
        when {
            conversationSearch && conversationPage -> conversationSearch = false
            conversationPage -> showConversation = false
            else -> {
                manualRoom = false
                showPairingSetup = false
                openGamesAfterJoin = false
            }
        }
    }
    val conversationSelection = remember(conversationPage, pairing.conversationId) { ChatSelectionState() }
    Scaffold(
        contentWindowInsets = when {
            fullscreen || callView -> WindowInsets(0, 0, 0, 0)
            homePage -> WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
            else -> ScaffoldDefaults.contentWindowInsets
        },
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            if (conversationPage) {
                PairedConversationTheme(chatTheme) {
                    Surface(color = MaterialTheme.colorScheme.background) {
                        PartnerChatHeader(paired, {
                            when {
                                conversationSearch -> conversationSearch = false
                                conversationDuringCall -> conversationDuringCall = false
                                atTogetherRoot -> showConversation = false
                                else -> finish()
                            }
                        }, audio = { pairing.ring(PairKind.AUDIO) },
                            video = { pairing.ring(PairKind.VIDEO) }, settings = { partnerSettings = true },
                            canCall = canCallPartner, profile = { navigatePaired(PairedPage.Info) },
                            photo = partnerPhoto, photoRevision = partnerPhotoRevision, selection = conversationSelection,
                            activeCall = calling.takeIf { it.active }, videoCall = room.pairKind == PairKind.VIDEO || calling.videoUpgraded || calling.camera,
                            restoreCall = {
                                activity?.expandFloatingCall()
                                conversationDuringCall = false
                            })
                    }
                }
            } else if (!homePage && !fullscreen && !callView) Row(
                Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 10.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton({
                    when {
                        gameState.liveGame() -> browseWithGame()
                        room.room.isNotEmpty() -> showLeave = true
                        atTogetherRoot && (manualRoom || showPairingSetup) -> {
                            manualRoom = false
                            showPairingSetup = false
                            openGamesAfterJoin = false
                        }
                        else -> finish()
                    }
                }) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") }
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    connectionNotice?.let {
                        Text(it, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                IconButton({ showSavedCallReports = true }) {
                    Icon(Icons.Outlined.Info, "Saved call reports")
                }
                if (room.room.isNotEmpty()) {
                    IconButton({ showGames = true }) {
                        BadgedBox(badge = { if (gameState.liveGame()) Badge() }) {
                            Icon(painterResource(R.drawable.ic_games_controller),
                                if (gameState.liveGame()) "Return to game" else "Games")
                        }
                    }
                    IconButton({ showRoomOptions = true }) {
                        Icon(painterResource(R.drawable.ic_ui_settings), "Room settings", Modifier.size(20.dp))
                    }
                    if (room.connected && peer == null && paired.ring == null) IconButton({
                        val watchRoom = session.watchRoomFor(pairing.server)
                        if (paired.partner != null && watchRoom != null) pairing.ring(PairKind.WATCH, watchRoom)
                        else shareTogetherLink(context, session.inviteLink(), "Invite your partner")
                    }) { Icon(Icons.Outlined.Share, "Share room") }
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()) {
            if (homePage) {
                val messages by pairing.chat.messages.collectAsStateWithLifecycle()
                val recentCalls by pairing.chat.calls.collectAsStateWithLifecycle()
                val pairedPartner = paired.partner != null
                TogetherHome(
                    partner, paired.connected && paired.online, partnerPhoto, partnerPhotoRevision,
                    messages.lastOrNull(), recentCalls, canCallPartner,
                    back = finish, openSearch = { openConversation(search = true) },
                    openChat = { if (pairedPartner) openConversation() else showPairingSetup = true },
                    openCalls = { if (pairedPartner) navigatePaired(PairedPage.Calls) else showPairingSetup = true },
                    openActivities = { navigatePaired(PairedPage.Settings) },
                    openProfile = { navigatePaired(PairedPage.Info) }, openPairing = { showPairingSetup = true },
                    audioCall = { pairing.ring(PairKind.AUDIO) }, videoCall = { pairing.ring(PairKind.VIDEO) },
                    modifier = togetherPageEntrance(),
                    openCallReports = { showSavedCallReports = true },
                )
            } else if (conversationPage) Column(togetherPageEntrance().fillMaxSize().navigationBarsPadding()) {
                if (outgoingMinimized && outgoingKind != null) TextButton({ outgoingMinimized = false },
                    Modifier.align(Alignment.CenterHorizontally)) { Text(if (outgoing?.delivered == true) "Return to ringing call" else "Return to outgoing call") }
                if (incomingChat && incoming != null && !expiredIncoming) {
                    TextButton({ incomingChat = false }, Modifier.align(Alignment.CenterHorizontally)) {
                        Text("Return to incoming call")
                    }
                }
                PairedChatThread(pairing, Modifier.weight(1f), search = conversationSearch, allowRecording = !calling.active,
                    showCallHistory = { navigatePaired(PairedPage.Calls) }, headerSelection = conversationSelection)
            }
            else if (room.room.isEmpty()) TogetherLobby(session, initialInvite, pairing, paired, manualRoom) { pastedPairLink = it }
            else Column(Modifier.fillMaxSize()) {
                val media = room.media
                val canControl = room.canStartPlayback && playback.ready
                val atEnd = playback.ended || playback.duration > 0 &&
                    playback.position >= playback.duration - 150 && room.timeline.position >= playback.duration - 150
                if (media != null) {
                    val stage = when {
                        callView -> Modifier.fillMaxWidth().height(200.dp)
                        fullscreen -> Modifier.fillMaxWidth().weight(1f)
                        configuration.orientation == Configuration.ORIENTATION_LANDSCAPE && !fullscreen -> Modifier.fillMaxWidth().height(100.dp)
                        else -> Modifier.fillMaxWidth().height(((configuration.screenWidthDp - 32).dp * 9 / 16).coerceAtMost(230.dp))
                    }.then(if (fullscreen || callView) Modifier else Modifier.padding(horizontal = 16.dp).clip(RoundedCornerShape(12.dp)))
                    val showMovieCameras = fullscreen && calling.active &&
                        (peer?.camera == true || calling.camera || calling.sharing || calling.remoteSharing)
                    WatchVideoStage(stage, showMovieCameras, cameras = {
                        FullscreenWatchCameras(call, calling, peer, expandedCamera,
                            onExpand = { expandedCamera = if (expandedCamera == it) null else it })
                    }) {
                            val playbackBounds = Modifier.matchParentSize()
                            TogetherVideo(context, room, session, playback, localSource, playbackBounds)
                            if (!callView && media.kind == "youtube" && !playback.startedPlayback && !room.wanted) {
                                coil.compose.AsyncImage(
                                    model = "https://i.ytimg.com/vi/${media.source}/hqdefault.jpg",
                                    contentDescription = "YouTube preview",
                                    modifier = playbackBounds.background(Color.Black),
                                    contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                                )
                            }
                            if (!callView && playback.error == null && (!playback.ready || playback.buffering ||
                                    room.wanted && (!room.timeline.playing || !playback.startedPlayback))) {
                                Box(Modifier.align(Alignment.Center).size(42.dp)
                                    .background(Color.Black.copy(alpha = .65f), CircleShape), contentAlignment = Alignment.Center) {
                                    CircularProgressIndicator(Modifier.size(24.dp), color = Color.White, strokeWidth = 2.dp)
                                }
                            }
                            if (!callView) {
                                TogetherVideoGestures(playback, session,
                                    canControl && !playback.live && (fullscreen || media.kind != "youtube"),
                                    playbackBounds, onTap = {
                                        expandedCamera = null
                                        movieControls = !movieControls
                                        movieControlsTouched = SystemClock.elapsedRealtime()
                                    })
                            }
                            if (!callView) TogetherChatPreviewStack(chatPreviews,
                                Modifier.align(Alignment.TopCenter)
                                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                                    .padding(horizontal = 12.dp, vertical = 8.dp))
                            if (!callView) {
                                connectionNotice?.let { notice ->
                                    Surface(Modifier.align(Alignment.TopStart)
                                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Start))
                                        .padding(12.dp), color = Color.Black.copy(alpha = .75f), contentColor = Color.White,
                                        shape = RoundedCornerShape(8.dp)) {
                                        Text(notice, Modifier.padding(horizontal = 10.dp, vertical = 7.dp), style = MaterialTheme.typography.labelMedium)
                                    }
                                }
                                androidx.compose.animation.AnimatedVisibility(movieControls, Modifier.align(Alignment.BottomCenter),
                                    enter = fadeIn(), exit = fadeOut()) {
                                Column(
                                    Modifier.fillMaxWidth()
                                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .88f))))
                                        .then(if (fullscreen) Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(
                                            WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)) else Modifier)
                                        .padding(start = 12.dp, end = 8.dp, top = 12.dp),
                                ) {
                                    CompositionLocalProvider(LocalContentColor provides Color.White) {
                                        TogetherPlayerStatus(room, playback, session, canControl)
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        TogetherPlayButton(room, session, canControl, atEnd) {
                                            movieControlsTouched = SystemClock.elapsedRealtime()
                                        }
                                            if (!playback.live && !media.live) {
                                            MediaTimeline(playback.position, playback.duration.takeIf { it > 0 } ?: media.duration, canControl, Modifier.weight(1f),
                                                onInteract = { movieControlsTouched = SystemClock.elapsedRealtime() }) {
                                                    session.playback("seek", it)
                                                }
                                            } else Spacer(Modifier.weight(1f))
                                            if (media.kind == "stream") TogetherQuality(playback)
                                            if (calling.active || paired.partner != null) IconButton(::openFullCall) {
                                                Icon(painterResource(R.drawable.ic_camera), "Switch both to video call", Modifier.size(21.dp))
                                            }
                                            IconButton({ fullMovie = !fullscreen }) {
                                                Icon(painterResource(if (fullscreen) R.drawable.ic_room_exit_fullscreen else R.drawable.ic_room_fullscreen),
                                                    if (fullscreen) "Exit fullscreen" else "Fullscreen", Modifier.size(22.dp))
                                            }
                                        }
                                    }
                                }
                                }
                            }
                    }
                    if (!callView && !fullscreen && !keyboard) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(media.title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                IconButton({ queueNew = false; showMedia = true }) {
                                    Icon(Icons.Outlined.Add, "Change video", Modifier.size(20.dp))
                                }
                            }

                        }
                    }
                } else if (!callView) {
                    Button({ queueNew = false; showMedia = true }, Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                        Icon(Icons.Outlined.Add, null)
                        Spacer(Modifier.width(8.dp))
                        Text("Choose what to watch")
                    }
                }
                if (!fullscreen && !callView && !keyboard) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(if (calling.active) calling.connection else "Watch call", Modifier.weight(1f),
                            maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (!calling.active) {
                            TextButton({ startCall(false) }, enabled = room.connected) {
                                Icon(painterResource(R.drawable.ic_call), null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp)); Text("Voice")
                            }
                            TextButton({ startCall(true) }, enabled = room.connected) {
                                Icon(painterResource(R.drawable.ic_camera), null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp)); Text("Video")
                            }
                        } else {
                            IconButton({ call.microphone(!calling.mic) }) {
                                Icon(painterResource(if (calling.mic) R.drawable.ic_mic else R.drawable.ic_mic_off),
                                    if (calling.mic) "Mute microphone" else "Unmute microphone", Modifier.size(20.dp))
                            }
                            IconButton({
                                toggleCallCamera()
                            }) {
                                Icon(painterResource(if (calling.camera) R.drawable.ic_camera else R.drawable.ic_camera_off),
                                    if (calling.camera) "Turn camera off" else "Turn camera on", Modifier.size(20.dp))
                            }
                            if (calling.retryAvailable) TextButton(call::retryConnection) { Text("Retry") }
                            IconButton(::openFullCall) {
                                Icon(painterResource(R.drawable.ic_room_fullscreen), "Open full call", Modifier.size(20.dp))
                            }
                            IconButton(call::hangUp) {
                                Icon(painterResource(R.drawable.ic_call_end), "End call", Modifier.size(20.dp), tint = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
                if (!fullscreen && !callView) {
                    HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(tab == "Chat", { tab = "Chat" }, { Text("Chat") })
                        FilterChip(tab == "Queue", { tab = "Queue" }, { Text(if (room.queue.isEmpty()) "Queue" else "Queue · ${room.queue.size}") })
                        Spacer(Modifier.weight(1f))
                        if (tab == "Queue") IconButton({ queueNew = true; showMedia = true }) {
                            Icon(Icons.Outlined.Add, "Add to shared queue", Modifier.size(20.dp))
                        }
                    }
                }
                if (!fullscreen && !callView && tab == "Chat" && pairedRoom) {
                    PairedChatThread(pairing, Modifier.weight(1f).navigationBarsPadding(),
                        allowRecording = !calling.active, since = streamChatStart)
                }
                if (!fullscreen && !callView && !(tab == "Chat" && pairedRoom)) LazyColumn(Modifier.fillMaxWidth().weight(1f), state = listState,
                    contentPadding = PaddingValues(bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (tab == "Chat") {
                        if (streamMessages.isEmpty()) item { Text("No messages yet.", Modifier.padding(horizontal = 20.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        items(streamMessages.takeLast(30), key = { it.id }) { item ->
                            val mine = item.sender == room.member
                            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start) {
                                Surface(shape = RoundedCornerShape(18.dp), color = if (mine) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                                    modifier = Modifier.widthIn(max = 320.dp)) {
                                    Column(Modifier.padding(horizontal = 13.dp, vertical = 9.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        Text(if (mine) "You" else item.name, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                                        Text(item.text, style = MaterialTheme.typography.bodyMedium)
                                    }
                                }
                            }
                        }
                    } else {
                        if (calling.active && (peer != null || calling.camera || calling.sharing)) item(key = "call-cameras") {
                            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                val tile = Modifier.weight(1f).heightIn(max = 210.dp).aspectRatio(4f / 5f)
                                CameraTile(peer?.name ?: "Partner", calling.remoteVideo, peer?.camera == true || calling.remoteSharing,
                                    call, false, tile, fill = !calling.remoteSharing, clipVideo = true, showLabel = false)
                                CameraTile(if (calling.sharing) "Your screen" else "You", calling.localVideo,
                                    calling.camera || calling.sharing, call, !calling.sharing, tile, fill = !calling.sharing,
                                    clipVideo = true, showLabel = false)
                            }
                        }
                        if (room.queue.isEmpty()) item { Text("Pick what comes next.", Modifier.padding(horizontal = 20.dp), style = MaterialTheme.typography.bodySmall) }
                        items(room.queue, key = { it.id }) { item ->
                            ListItem(headlineContent = { Text(item.title, maxLines = 2, overflow = TextOverflow.Ellipsis) }, supportingContent = { Text(item.kind.uppercase()) },
                                leadingContent = { IconButton({ session.send("queueSelect", JSONObject().put("id", item.id)) }) { Icon(Icons.Outlined.PlayArrow, "Watch ${item.title}") } },
                                trailingContent = { IconButton({ session.send("queueRemove", JSONObject().put("id", item.id)) }) { Icon(Icons.Outlined.Close, "Remove from queue") } })
                        }
                    }
                }
                if (loadingFile) {
                    LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp))
                    Text("Connecting your shared video", Modifier.padding(12.dp), style = MaterialTheme.typography.labelSmall)
                }
                if (!fullscreen && !callView && tab == "Chat" && !pairedRoom) Row(
                    Modifier.fillMaxWidth().padding(start = 8.dp, end = 16.dp, top = 4.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box {
                        IconButton({ showReactions = true }, enabled = room.connected) {
                            Icon(Icons.Outlined.FavoriteBorder, "Reactions", Modifier.size(20.dp))
                        }
                        DropdownMenu(showReactions, { showReactions = false }) {
                            reactions.entries.chunked(3).forEach { group ->
                                Row(Modifier.padding(horizontal = 4.dp)) {
                                    group.forEach { (key, glyph) ->
                                        IconButton({
                                            session.send("reaction", JSONObject().put("emoji", key))
                                            showReactions = false
                                        }, modifier = Modifier.semantics { contentDescription = key }) {
                                            Text(glyph, fontSize = 23.sp)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    TextField(message, { message = it.take(2000) }, Modifier.weight(1f),
                        placeholder = { Text("Message") }, shape = RoundedCornerShape(12.dp), maxLines = 2,
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                        ),
                        trailingIcon = {
                            IconButton(::sendMessage, enabled = room.connected && message.isNotBlank()) {
                                Icon(Icons.AutoMirrored.Outlined.Send, "Send message", Modifier.size(20.dp))
                            }
                        },
                    )
                }
            }
            if (callView) TogetherCallView(
                room, calling, call, message, { message = it.take(2000) },
                ::sendMessage,
                callChat, { callChat = !callChat }, ::showStream,
                {
                    call.hangUp()
                    callChat = false
                },
                ::toggleCallCamera, Modifier.fillMaxSize(), standaloneKind = if (calling.videoUpgraded && standalone) PairKind.VIDEO else room.pairKind.takeIf { standalone },
                toggleScreenShare = ::toggleScreenShare,
                connectionNotice = if (room.partnerChoosingStream) "${paired.partner ?: peer?.name ?: "Partner"} is choosing a stream…" else connectionNotice,
                chatPreviews = chatPreviews, openStream = {
                    if (room.media != null) {
                        tab = "Queue"
                        showStream()
                    } else {
                        queueNew = false
                        showMedia = true
                    }
                },
                pairedChat = if (pairedRoom) ({
                    val chatId = calling.chatSessionId
                    if (chatId != null) PairedChatThread(pairing, Modifier.fillMaxSize(), allowRecording = false, callSession = chatId)
                    else Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("Connecting secure call chat…") }
                }) else null,
                partnerDisplayName = paired.partner, partnerPhoto = partnerPhoto, partnerPhotoRevision = partnerPhotoRevision,
                onRemoteFrame = call::remoteFrameRendered,
            )
            AnimatedVisibility(connectingInCallView && !revealCall, Modifier.matchParentSize(),
                enter = EnterTransition.None, exit = ExitTransition.None) {
                incomingVideoScreen(videoPresentation, connectingInCallView && !revealCall)
            }
            if (!callView && room.media == null) TogetherChatPreviewStack(chatPreviews,
                Modifier.align(Alignment.TopCenter).padding(horizontal = 12.dp, vertical = 8.dp))
            if (partnerLeft) Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                Column(Modifier.padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center) {
                    Icon(painterResource(R.drawable.ic_nav_together), null, Modifier.size(52.dp))
                    Spacer(Modifier.height(16.dp))
                    Text("Your partner left", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Text("You can wait here or leave the room.", Modifier.padding(vertical = 12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedButton({ partnerLeft = false; call.stop(); session.leave() }) { Text("Quit") }
                        Button({ partnerLeft = false }, colors = ButtonDefaults.buttonColors(containerColor = Lime, contentColor = Ink)) { Text("Wait") }
                    }
                }
            }
            var visibleReaction by remember { mutableStateOf<String?>(null) }
            LaunchedEffect(room.reaction) { room.reaction?.let { visibleReaction = reactions[it.emoji]; delay(1700); visibleReaction = null } }
            AnimatedVisibility(visibleReaction != null, Modifier.align(Alignment.Center), enter = fadeIn() + slideInVertically { it }, exit = fadeOut(tween(400)) + slideOutVertically { -it }) {
                Text(visibleReaction.orEmpty(), fontSize = 84.sp)
            }
        }
    }
    if (activitiesChooser && homePage) {
        AlertDialog(onDismissRequest = { activitiesChooser = false }, title = { Text("Activities") },
            text = { Text("Open a Together room to watch or play with your partner.") },
            confirmButton = {
                if (partner != null) TextButton({
                    activitiesChooser = false
                    openGamesAfterJoin = true
                    pairing.ring(PairKind.WATCH)
                }, enabled = canCallPartner) { Text("Invite partner") }
            },
            dismissButton = {
                TextButton({
                    activitiesChooser = false
                    openGamesAfterJoin = true
                    manualRoom = true
                }) { Text("Open a room") }
            })
    }
    if (partnerSettings && paired.partner != null) ModalBottomSheet({ partnerSettings = false }) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp)) {
            TextButton({ conversationSearch = !conversationSearch; partnerSettings = false }) { Text("Search conversation") }
            if (!calling.active && paired.connected) {
                TextButton({ pairing.ring(PairKind.AUDIO, silent = true); partnerSettings = false }) { Text("Silent audio call") }
                TextButton({ pairing.ring(PairKind.VIDEO, silent = true); partnerSettings = false }) { Text("Silent video call") }
            }
            TextButton({ navigatePaired(PairedPage.Info) }) { Text("Partner information") }
            TextButton({ navigatePaired(PairedPage.Calls) }) { Text("Call history") }
            TextButton({ navigatePaired(PairedPage.Shared) }) { Text("Media, links and files") }
            if (room.room.isEmpty()) TextButton({ manualRoom = true; partnerSettings = false }) { Text("Use a one-time watch room") }
        }
    }
    TogetherPairDialogs(pairing, paired, activePairLink, { pastedPairLink = null; closePairLink() }, session)
    if (showLeave) AlertDialog(onDismissRequest = { showLeave = false }, title = { Text("Leave your room?") }, text = { Text("Playback pauses for your partner and your call ends.") },
        confirmButton = { TextButton({ call.stop(); session.leave(); showLeave = false }) { Text("Leave room") } }, dismissButton = { TextButton({ showLeave = false }) { Text("Stay") } })
    if (showMedia) MediaChooser(
        onDismiss = { showMedia = false },
        onYouTube = { showMedia = false; browseYouTube = true },
        onNetflix = { showMedia = false; showNetflix = true },
        onPickFile = {
            showMedia = false
            activity?.showingExternalPicker = true
            pickingStreamFile = true
            picker.launch(arrayOf("video/mp4", "video/webm", "video/x-matroska"))
        },
        onChoose = { item -> session.setMedia(item, queueNew); showMedia = false },
    )
    val gameKind = gameState.gameKind()
    if (!showGames && gameKind != null && gameState.optString("phase") == "inviting" &&
        gameState.optString("inviter") != room.member) {
        AlertDialog(onDismissRequest = {},
            title = { Text("Play ${gameKind.title}?") },
            text = { Text("${peer?.name ?: "Your partner"} invited you to a game.") },
            confirmButton = { TextButton({
                if (session.games.command("accept")) showGames = true
            }, enabled = room.connected) { Text("Accept") } },
            dismissButton = { TextButton({ session.games.command("decline") }, enabled = room.connected) { Text("Decline") } })
    }
    if (showGames && room.room.isNotEmpty()) TogetherGamesScreen(
        session, room, close = { showGames = false }, startVoice = { startCall(false) },
        toggleCamera = ::toggleCallCamera,
        expandCall = { showGames = false; if (!callView) openFullCall() },
        callAudio = { showOutput = true },
    )
    if (browseYouTube) TogetherYouTubeBrowser(onDismiss = { browseYouTube = false }) { id, live ->
        val queued = session.setMedia(TogetherMedia("", "youtube", id, "YouTube video", 0, live), queueNew)
        if (queued) browseYouTube = false
        else {
            browseYouTube = false
            session.error("Reconnect to your room before choosing a video.")
        }
        queued
    }
    if (showNetflix) AlertDialog(onDismissRequest = { showNetflix = false }, title = { Text("Netflix") },
        text = { Text("Netflix playback can be controlled from the Netflix app. Shared playback controls are unavailable for Netflix.") },
        confirmButton = { TextButton({
            showNetflix = false
            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.netflix.com/browse"))) }
                .onFailure { session.error("Netflix could not be opened.") }
        }) { Text("Open Netflix") } },
        dismissButton = { TextButton({ showNetflix = false }) { Text("Back") } })
    if (showOutput) ModalBottomSheet({ showOutput = false }, dragHandle = null) {
        TogetherCallAudioPanel(calling, call, close = { showOutput = false },
            modifier = Modifier.fillMaxWidth().padding(12.dp).heightIn(max = 480.dp))
        Spacer(Modifier.navigationBarsPadding())
    }
    if (showRoomOptions) ModalBottomSheet({ showRoomOptions = false }) {
        Text("Your room", Modifier.padding(horizontal = 20.dp, vertical = 12.dp), style = MaterialTheme.typography.titleLarge)
        ListItem(headlineContent = { Text("Wait when a player buffers") }, supportingContent = { Text("Keep the moment together") },
            trailingContent = { Switch(room.wait, { session.send("wait", JSONObject().put("enabled", it)) }) })
        if (calling.active) TextButton({ showRoomOptions = false; showOutput = true }, Modifier.padding(horizontal = 16.dp)) { Text("Audio output") }
        if (calling.camera) TextButton({ call.flip(); showRoomOptions = false }, Modifier.padding(horizontal = 16.dp)) { Text("Switch camera") }
        if (room.media?.kind == "stream") TextButton({ showRoomOptions = false; showPrivateSource = true }, Modifier.padding(horizontal = 16.dp)) { Text("Set this phone's private stream URL") }
        if (room.members.firstOrNull { it.id == room.member }?.ordinal == 0) TextButton({ session.send("resetPartner"); showRoomOptions = false }, Modifier.padding(horizontal = 16.dp)) { Text("Reset partner slot and invitation") }
        Text("Calls stop when you leave this screen. Netflix app control is not supported.", Modifier.padding(20.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.navigationBarsPadding().height(16.dp))
    }
    if (showPrivateSource) {
        var url by remember { mutableStateOf("") }
        AlertDialog(onDismissRequest = { showPrivateSource = false }, title = { Text("Private stream source") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Use your own authorized URL for the same program. This URL stays on this phone.", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(url, { url = it }, label = { Text("HTTPS stream URL") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
            }
        }, confirmButton = { TextButton({ if (Uri.parse(url).scheme == "https") { localSource = url; showPrivateSource = false } else session.error("Use an HTTPS stream URL") }) { Text("Use source") } },
            dismissButton = { TextButton({ showPrivateSource = false }) { Text("Cancel") } })
    }
}

@Composable
internal fun TogetherWindow(fullscreen: Boolean, callView: Boolean, videoCall: Boolean, inlinePreview: Boolean,
    immersiveVideo: Boolean, exitFullscreen: () -> Unit) {
    val activity = LocalActivity.current ?: return
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val exit by rememberUpdatedState(exitFullscreen)
    DisposableEffect(activity) {
        val originalOrientation = activity.requestedOrientation
        onDispose { activity.requestedOrientation = originalOrientation }
    }
    var reversePortrait by remember(activity) { mutableStateOf(false) }
    DisposableEffect(activity, videoCall, inlinePreview, fullscreen) {
        if (fullscreen || !(videoCall || inlinePreview)) return@DisposableEffect onDispose {}
        val sensor = object : OrientationEventListener(activity.applicationContext) {
            override fun onOrientationChanged(angle: Int) {
                if (angle == ORIENTATION_UNKNOWN) return
                if (angle in 155..205) reversePortrait = true
                else if (angle <= 25 || angle >= 335) reversePortrait = false
                val requested = if (reversePortrait) ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT
                    else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                if (activity.requestedOrientation != requested) activity.requestedOrientation = requested
            }
        }
        sensor.enable()
        onDispose { sensor.disable() }
    }
    SideEffect {
        val orientation = when {
            fullscreen -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            // Include reverse portrait even on devices whose default policy omits it.
            videoCall || inlinePreview -> if (reversePortrait) ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT
                else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            callView -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            else -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        if (activity.requestedOrientation != orientation) activity.requestedOrientation = orientation
    }
    DisposableEffect(activity, fullscreen, callView, immersiveVideo) {
        val window = activity.window
        val insets = WindowCompat.getInsetsController(window, window.decorView)
        val originalBehavior = insets.systemBarsBehavior
        val hiddenBars = when {
            fullscreen || immersiveVideo -> WindowInsetsCompat.Type.systemBars()
            // Keep Android Back available in the call, including on a fresh install.
            callView -> WindowInsetsCompat.Type.statusBars()
            else -> 0
        }
        if (fullscreen || immersiveVideo) insets.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (hiddenBars != 0) insets.hide(hiddenBars)
        onDispose {
            if (hiddenBars != 0) insets.show(hiddenBars)
            insets.systemBarsBehavior = originalBehavior
        }
    }
    DisposableEffect(activity, lifecycle, fullscreen) {
        if (!fullscreen) return@DisposableEffect onDispose { }
        val rotation = activity.display?.rotation
        val unrotated = rotation == null || rotation == DisplaySurface.ROTATION_0 || rotation == DisplaySurface.ROTATION_180
        val portraitDisplay = activity.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        val naturalPortrait = unrotated == portraitDisplay
        var heldInLandscape = false
        val sensor = object : OrientationEventListener(activity) {
            override fun onOrientationChanged(orientation: Int) {
                if (orientation == ORIENTATION_UNKNOWN) return
                val angle = (orientation + if (naturalPortrait) 0 else 90) % 180
                // Enter fullscreen even if the phone is still upright. Exit after a physical turn back.
                if (angle in 65..115) heldInLandscape = true
                if (heldInLandscape && (angle <= 25 || angle >= 155)) exit()
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> sensor.enable()
                Lifecycle.Event.ON_PAUSE -> sensor.disable()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            sensor.disable()
        }
    }
}

@Composable
private fun TogetherQuality(playback: TogetherPlayback) {
    var show by remember { mutableStateOf(false) }
    Box {
        TextButton({ show = true }) { Text(playback.qualityLimit?.let { "${it}p" } ?: "Auto") }
        DropdownMenu(show, { show = false }) {
            listOf(null, 1080, 720, 480, 360).forEach { height ->
                DropdownMenuItem(text = { Text(height?.let { "Up to ${it}p" } ?: "Auto quality") },
                    onClick = { playback.qualityLimit = height; show = false })
            }
        }
    }
}

@Composable
private fun TogetherPlayButton(room: TogetherState, session: TogetherSession, canControl: Boolean, ended: Boolean,
    onInteract: () -> Unit = {},
) {
    val label = when { room.wanted -> "Pause both"; ended -> "Replay both"; else -> "Play both" }
    IconButton({
        onInteract()
        if (room.wanted) session.playback("pause")
        else if (!ended || session.playback("seek", 0)) session.playback("play")
    }, enabled = room.connected && (room.wanted || canControl)) {
        Icon(painterResource(if (room.wanted) R.drawable.ic_media_pause else R.drawable.ic_media_play),
            label, Modifier.size(24.dp))
    }
}

@Composable
private fun TogetherVideoGestures(playback: TogetherPlayback, session: TogetherSession, canSeek: Boolean, modifier: Modifier, onTap: () -> Unit) {
    var feedback by remember { mutableStateOf<Pair<Long, Long>?>(null) }
    val tap by rememberUpdatedState(onTap)
    fun skip(seconds: Long): Boolean {
        val target = (playback.position + seconds * 1000).coerceAtLeast(0).let {
            if (playback.duration > 0) it.coerceAtMost(playback.duration) else it
        }
        if (!session.playback("seek", target)) return false
        feedback = seconds to SystemClock.elapsedRealtime()
        return true
    }
    LaunchedEffect(feedback) { if (feedback != null) { delay(700); feedback = null } }
    Box(modifier.semantics {
        contentDescription = "Shared video"
        if (canSeek) customActions = listOf(CustomAccessibilityAction("Back 10 seconds") { skip(-10) },
            CustomAccessibilityAction("Forward 10 seconds") { skip(10) })
    }.pointerInput(session, playback, canSeek) {
        detectTapGestures(
            onDoubleTap = if (canSeek) ({ point -> skip(if (point.x < size.width / 2f) -10 else 10) }) else null,
            onTap = { tap() },
        )
    }) {
        feedback?.let { (seconds) ->
            val forward = seconds > 0
            Text(if (forward) "+10s" else "−10s", Modifier.align(if (forward) Alignment.CenterEnd else Alignment.CenterStart)
                .padding(horizontal = 24.dp).background(Color.Black.copy(alpha = .65f), RoundedCornerShape(16.dp)).padding(10.dp),
                color = Color.White, style = MaterialTheme.typography.titleSmall)
        }
    }
}

@Composable
private fun TogetherPlayerStatus(room: TogetherState, playback: TogetherPlayback, session: TogetherSession, canControl: Boolean) {
    val error = playback.error
    if (error != null) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(error, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
            TextButton({ session.status(false); playback.reload++ }) { Text("Retry player") }
        }
    } else if (!canControl || (room.wanted && !room.timeline.playing)) {
        val status = when {
            !room.connected -> "Reconnecting"
            room.members.count { it.online } < 2 -> "Waiting for your partner"
            !playback.ready -> "Loading video…"
            room.members.any { !it.ready } -> "Waiting for your partner’s player"
            room.wanted && !room.timeline.playing -> "Buffering…"
            room.timeline.playing -> "Playing together"
            else -> "Both ready"
        }
        Text(status, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun TogetherLobby(session: TogetherSession, invitation: String, pairing: TogetherPairing, paired: PairState, forceManual: Boolean,
    openPairLink: (PairLink) -> Unit,
) {
    val state by session.state.collectAsStateWithLifecycle()
    var name by rememberSaveable { mutableStateOf(session.preferences.getString("name", "").orEmpty()) }
    var server by rememberSaveable { mutableStateOf(session.preferences.getString("server", TOGETHER_SERVER).orEmpty()) }
    var key by rememberSaveable { mutableStateOf(session.preferences.getString("access", "").orEmpty()) }
    var invite by rememberSaveable(invitation) { mutableStateOf(invitation) }
    var joining by rememberSaveable(invitation) { mutableStateOf(invitation.isNotEmpty()) }
    var manualRoom by rememberSaveable(invitation, forceManual) { mutableStateOf(invitation.isNotEmpty() || forceManual) }
    var settings by rememberSaveable { mutableStateOf(false) }
    var creatingLink by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val manualJoin = manualRoom && joining
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (!manualRoom && paired.partner != null) {
            PairedTogetherActions(pairing, paired)
            TextButton({ manualRoom = true }) { Text("Use a one-time watch room") }
            return@Column
        }
        if (!manualRoom) {
            Text("Pair a device", style = MaterialTheme.typography.headlineSmall)
            Text("Share a link once. When your partner accepts, you can call or watch together from this screen.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(!joining, { joining = false }, { Text("Create a room") })
            FilterChip(joining, { joining = true }, { Text("Join your partner") })
        }
        OutlinedTextField(name, { name = it.take(32) }, Modifier.fillMaxWidth(), label = { Text("Your name") },
            singleLine = true, shape = RoundedCornerShape(18.dp))
        if (manualJoin) OutlinedTextField(invite, { invite = it }, Modifier.fillMaxWidth(),
            label = { Text("Invitation code or message") }, maxLines = 4, shape = RoundedCornerShape(18.dp),
            trailingIcon = { IconButton({ invite = clipboard.getText()?.text.orEmpty() }) { Icon(Icons.Outlined.ContentPaste, "Paste invitation") } })
        else OutlinedTextField(key, { key = it.trim() }, Modifier.fillMaxWidth(), label = { Text("Private server access key") },
            singleLine = true, visualTransformation = PasswordVisualTransformation(), shape = RoundedCornerShape(18.dp))
        TextButton({ settings = !settings }) {
            Icon(painterResource(R.drawable.ic_ui_settings), null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Server connection")
        }
        AnimatedVisibility(settings) {
            OutlinedTextField(server, { server = it }, Modifier.fillMaxWidth(), label = { Text("HTTPS server address") },
                singleLine = true, shape = RoundedCornerShape(18.dp), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
        }
        Button({
            if (manualRoom) {
                if (!joining) session.preferences.edit().putString("access", key).apply()
                session.enter(server, name, if (joining) null else key, if (joining) invite else null)
            } else {
                creatingLink = true
                scope.launch {
                    try {
                        val link = pairing.invite(server, name, key)
                        session.preferences.edit().putString("server", server).putString("name", name).putString("access", key).apply()
                        shareTogetherLink(context, link, "Share pairing link")
                    } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                    catch (error: Exception) { pairing.error(error.message ?: "Couldn’t create a pairing link.") }
                    finally { creatingLink = false }
                }
            }
        }, enabled = !state.connecting && !creatingLink && name.isNotBlank() &&
            (if (manualJoin) invite.isNotBlank() else key.isNotBlank()),
            modifier = Modifier.fillMaxWidth().height(50.dp), colors = ButtonDefaults.buttonColors(containerColor = Lime, contentColor = Ink)) {
            if (state.connecting || creatingLink) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = Ink)
            else Text(if (!manualRoom) "Create pairing link" else if (joining) "Join private room" else "Create private room")
        }
        if (!manualRoom) TextButton({
            val link = PairLink.parse(clipboard.getText()?.text?.trim()?.let(android.net.Uri::parse))
            if (link?.callSecret != null) openPairLink(link)
            else pairing.error("Copy the secure pairing link your partner sent first.")
        }) { Text("Paste a pairing link") }
        TextButton({ manualRoom = !manualRoom }) { Text(if (manualRoom) "Back to pairing" else "Use a one-time watch room") }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MediaChooser(onDismiss: () -> Unit, onYouTube: () -> Unit, onNetflix: () -> Unit,
    onPickFile: () -> Unit, onChoose: (TogetherMedia) -> Unit) {
    var showStream by rememberSaveable { mutableStateOf(false) }
    var input by rememberSaveable { mutableStateOf("") }
    var title by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var live by rememberSaveable { mutableStateOf(false) }
    ModalBottomSheet(onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).imePadding().padding(horizontal = 20.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Choose a source", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            if (!showStream) {
                SourceOption("YouTube", "Browse and tap a video", onYouTube)
                SourceOption("Netflix", "Open Netflix separately", onNetflix)
                SourceOption("Local video", "Stream a video from this phone. Your partner needs no copy.", onPickFile)
                TextButton({ showStream = true }) { Text("Direct stream") }
                return@Column
            }
            TextButton({ showStream = false }) { Text("All sources") }
            Text("YouTube or a public HTTPS video/HLS/DASH link. Each phone streams independently.", style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(input, { input = it; error = null }, Modifier.fillMaxWidth(), label = { Text("Video link") }, maxLines = 3, shape = RoundedCornerShape(18.dp), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
            OutlinedTextField(title, { title = it.take(150) }, Modifier.fillMaxWidth(), label = { Text("Title (optional)") }, singleLine = true, shape = RoundedCornerShape(18.dp))
            Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(live, { live = it }); Text("Live stream", style = MaterialTheme.typography.bodyMedium) }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            Button({
                val youtube = TogetherSources.youtube(input)
                val uri = runCatching { java.net.URI(input.trim()) }.getOrNull()
                if (youtube != null) onChoose(TogetherMedia("", "youtube", youtube, title.ifBlank { "YouTube video" }, 0, live))
                else if (uri?.scheme == "https" && !uri.host.isNullOrBlank() && uri.userInfo == null && !uri.host.endsWith("netflix.com")) {
                    onChoose(TogetherMedia("", "stream", input.trim(), title.ifBlank { "Shared stream" }, 0, live))
                } else error = "Use a YouTube link or a direct HTTPS media URL. Netflix playback cannot be controlled here."
            }, Modifier.fillMaxWidth(), enabled = input.isNotBlank()) { Icon(Icons.Outlined.PlayArrow, null); Text("Select stream") }
            OutlinedButton(onPickFile, Modifier.fillMaxWidth()) { Icon(Icons.Outlined.PlayArrow, null); Spacer(Modifier.width(8.dp)); Text("Choose a local video") }
            Text("Local videos stream from the source phone while it stays in the room.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private data class IncomingVideoPresentation(
    val partner: String,
    val photo: java.io.File?,
    val photoRevision: Int,
    val accent: Color,
    val preview: VideoTrack?,
    val ringing: Boolean,
    val decline: () -> Unit,
    val accept: () -> Unit,
)

@Composable
internal fun WatchVideoStage(
    modifier: Modifier,
    showCameras: Boolean,
    cameras: @Composable () -> Unit,
    playback: @Composable BoxScope.() -> Unit,
) {
    val surround = if (showCameras) Modifier.windowInsetsPadding(WindowInsets.displayCutout).padding(4.dp) else Modifier
    BoxWithConstraints(modifier.background(Color.Black).then(surround).clipToBounds()) {
        val railWidth = minOf(maxWidth * .24f, maxHeight * .47f)
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(if (showCameras) 4.dp else 0.dp)) {
            if (showCameras) Box(Modifier.width(railWidth).fillMaxHeight()) { cameras() }
            val corners = if (showCameras) Modifier.clip(RoundedCornerShape(16.dp)) else Modifier.clipToBounds()
            Box(Modifier.weight(1f).fillMaxHeight().then(corners).background(Color.Black), content = playback)
        }
    }
}

@Composable
internal fun FullscreenWatchCameras(
    call: TogetherCall,
    state: TogetherCallState,
    peer: TogetherMember?,
    expanded: String?,
    onExpand: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val expand by rememberUpdatedState(onExpand)
    Column(Modifier.fillMaxSize().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        fun tile(id: String, label: String): Modifier {
            val selected = expanded == id
            return Modifier.fillMaxWidth().weight(if (selected) 1.25f else 1f)
                .then(if (selected) Modifier.border(1.dp, colors.primary, RoundedCornerShape(20.dp)) else Modifier)
                .semantics { contentDescription = label }
                .pointerInput(id) { detectTapGestures(onDoubleTap = { expand(id) }) }
        }
        val partnerId = peer?.id ?: "partner"
        CameraTile(peer?.name ?: "Partner", state.remoteVideo, peer?.camera == true || state.remoteSharing,
            call, false, tile(partnerId, if (state.remoteSharing) "Partner screen" else "Partner camera"),
            fill = !state.remoteSharing, clipVideo = true, showLabel = false)
        CameraTile(if (state.sharing) "Your screen" else "You", state.localVideo, state.camera || state.sharing,
            call, !state.sharing, tile("self", if (state.sharing) "Your screen preview" else "Your camera preview"),
            fill = !state.sharing, clipVideo = true, showLabel = false)
    }
}

@Composable
internal fun CameraTile(name: String, track: VideoTrack?, enabled: Boolean, call: TogetherCall, mirror: Boolean, modifier: Modifier,
    fill: Boolean = false, rounded: Boolean = true, showLabel: Boolean = true, overlay: Boolean = true,
    clipVideo: Boolean = false,
    onFrameRendered: (() -> Unit)? = null,
    chrome: @Composable BoxScope.() -> Unit = {},
) {
    val context = LocalContext.current
    val callState by call.state.collectAsState()
    val revision = if (track == callState.remoteVideo) callState.videoRenderRevision else 0
    Box(modifier.clip(RoundedCornerShape(if (rounded) 20.dp else 0.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh), contentAlignment = Alignment.Center) {
        if (enabled && track != null) {
            if (clipVideo) {
                var renderAttempt by remember(track) { mutableIntStateOf(0) }
                val renderer = remember(call, rounded, revision, renderAttempt) { RoundedCameraView(context, call.egl.eglBaseContext, rounded) }
                LaunchedEffect(renderer) {
                    while (true) {
                        kotlinx.coroutines.delay(7000)
                        if (renderer.stalled()) { call.rendererRecovered(); renderAttempt++; break }
                    }
                }
                key(renderer) {
                DisposableEffect(renderer, track) {
                    runCatching { track.addSink(renderer) }
                    onDispose { runCatching { track.removeSink(renderer) } }
                }
                AndroidView(factory = { renderer }, update = {
                    it.configure(fill, mirror)
                    it.onRendered = onFrameRendered
                },
                    onRelease = { it.release() }, modifier = Modifier.fillMaxSize())
                }
            } else {
                val renderer = remember(call, fill, overlay, revision) { SurfaceViewRenderer(context).apply {
                    init(call.egl.eglBaseContext, null)
                    setScalingType(if (fill) RendererCommon.ScalingType.SCALE_ASPECT_FILL else RendererCommon.ScalingType.SCALE_ASPECT_FIT)
                    setEnableHardwareScaler(false)
                    setZOrderMediaOverlay(overlay)
                } }
                key(renderer) {
                DisposableEffect(renderer, track) {
                    runCatching { track.addSink(renderer) }
                    onDispose { runCatching { track.removeSink(renderer) } }
                }
                AndroidView(factory = { renderer }, update = { it.setMirror(mirror) },
                    onRelease = { it.release() }, modifier = Modifier.fillMaxSize())
                }
            }
        }
        else Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Icon(painterResource(R.drawable.ic_camera_off), null, Modifier.size(25.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("Camera off", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (showLabel) Surface(Modifier.align(Alignment.BottomStart).padding(7.dp), color = Ink.copy(alpha = .75f), shape = RoundedCornerShape(8.dp)) {
            Text(name, Modifier.padding(horizontal = 7.dp, vertical = 3.dp), color = Color.White, style = MaterialTheme.typography.labelSmall)
        }
        chrome()
    }
}

@Composable
private fun togetherPageEntrance(): Modifier {
    val progress = remember { androidx.compose.animation.core.Animatable(0f) }
    LaunchedEffect(Unit) { progress.animateTo(1f, androidx.compose.animation.core.tween(200)) }
    return Modifier.graphicsLayer {
        alpha = progress.value
        translationX = 12.dp.toPx() * (1f - progress.value)
    }
}
