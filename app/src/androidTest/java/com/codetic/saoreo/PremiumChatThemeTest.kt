package com.codetic.saoreo

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Surface
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import androidx.compose.ui.semantics.SemanticsActions
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class PremiumChatThemeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun captureCurrentChatAndPlayer() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val database = "chat-release-preview-${UUID.randomUUID()}.sqlite"
        val chat = PairedChat(app, database) { _, _, _ -> ByteArray(32) { it.toByte() } }
        val peer = ChatPeer(UUID.randomUUID().toString().replace("-", ""), "a".repeat(64), "b".repeat(64))
        val preferences = app.getSharedPreferences("together-pairing", 0)
        val fixture = mapOf("partner" to "Mira", "chatConversation" to peer.conversation,
            "chatSelf" to peer.self, "chatPartner" to peer.partner)
        val previous = fixture.keys.associateWith { preferences.getString(it, null) }
        preferences.edit().apply { fixture.forEach { (name, value) -> putString(name, value) } }.commit()
        val pairing = try { TogetherPairing(app, chat) } finally {
            preferences.edit().apply { previous.forEach { (name, value) -> putString(name, value) } }.commit()
        }
        val (photo, photoUri) = chatDraftFile(app, ".jpg")
        val document = File(app.cacheDir, "Weekend itinerary.pdf")
        val video = File(app.cacheDir, "saoreo-release-preview.mp4")
        val caption = "The last light over the hills. I saved the longer route and all the stops in the itinerary below."
        try {
            runBlocking {
                chat.activate(peer)
                samplePhoto(photo)
                assertTrue(chat.enqueueAttachment(peer, photoUri, 0, emptyList(), caption = caption))
                document.writeText("%PDF-1.4\n% SAOREO screenshot fixture")
                assertTrue(chat.enqueueAttachment(peer, android.net.Uri.fromFile(document), 0, emptyList()))
                val messages = chat.messages.value
                val image = messages.first { it.attachment?.mime == "image/jpeg" }
                val pdf = messages.first { it.id != image.id }
                app.openOrCreateDatabase(database, 0, null).use { db ->
                    db.execSQL("UPDATE message SET status=3 WHERE id=?", arrayOf(image.id))
                    db.execSQL("UPDATE message SET status=-1 WHERE id=?", arrayOf(pdf.id))
                }
                chat.applyReceipts(peer, JSONArray())
                chat.openAttachment(peer, image) { error("Local fixture expected") }
            }
            compose.activityRule.scenario.onActivity { activity ->
                activity.setContent {
                    PairedConversationTheme(ChatThemeOption(bubble = Color(0xffd5bbff).toArgb())) {
                        Surface(Modifier.fillMaxSize()) {
                            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                                PartnerChatHeader(PairState(partner = "Mira", connected = true), {}, {}, {}, {}, false)
                                PairedChatThread(pairing, Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
            compose.onNodeWithText("Weekend itinerary.pdf").assertIsDisplayed()
            compose.onNodeWithContentDescription("Stickers").assertIsDisplayed()
            compose.onNodeWithText(caption).assertIsDisplayed()
            capture(app, "saoreo-2.10.24-chat.png")
            compose.onNodeWithText(caption).performTouchInput { longClick() }
            compose.onNodeWithContentDescription("React ❤️").assertIsDisplayed()
            capture(app, "saoreo-2.10.24-reactions.png")
            compose.onNodeWithContentDescription("React ❤️").performClick()
            compose.waitForIdle()
            compose.onNodeWithContentDescription("Stickers").performClick()
            compose.onNodeWithText("Import stickers").assertIsDisplayed()
            capture(app, "saoreo-2.10.24-stickers.png")

            InstrumentationRegistry.getInstrumentation().context.assets.open("playback-fixture.mp4").use { input ->
                video.outputStream().use { input.copyTo(it) }
            }
            compose.activityRule.scenario.onActivity { activity ->
                activity.setContent {
                    PairedConversationTheme(ChatThemeOption()) {
                        Surface(Modifier.fillMaxSize()) {
                            ChatViewerVideo(android.net.Uri.fromFile(video), true, {}, {}, textureSurface = true)
                        }
                    }
                }
            }
            compose.waitUntil(15_000) {
                (compose.onAllNodesWithContentDescription("Play video").fetchSemanticsNodes() +
                    compose.onAllNodesWithContentDescription("Pause video").fetchSemanticsNodes()).isNotEmpty()
            }
            capture(app, "saoreo-2.10.24-player.png")
        } finally {
            runBlocking { chat.activate(null) }
            listOf(photo, document, video).forEach(File::delete)
            app.deleteDatabase(database)
        }
    }

    private fun capture(app: Application, name: String) {
        compose.waitForIdle()
        Thread.sleep(500)
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        try {
            assertTrue(File(app.filesDir, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) })
        } finally { bitmap.recycle() }
    }

    @Test fun realConversationAcrossThemes() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val database = "premium-chat-preview-${UUID.randomUUID()}.sqlite"
        val chat = PairedChat(app, database) { _, _, _ -> ByteArray(32) { it.toByte() } }
        val peer = ChatPeer(UUID.randomUUID().toString().replace("-", ""), "a".repeat(64), "b".repeat(64))
        val preferences = app.getSharedPreferences("together-pairing", 0)
        val fixture = mapOf("partner" to "Mira", "chatConversation" to peer.conversation,
            "chatSelf" to peer.self, "chatPartner" to peer.partner)
        val originals = fixture.keys.associateWith { preferences.getString(it, null) }
        preferences.edit().apply { fixture.forEach { (name, value) -> putString(name, value) } }.commit()
        val pairing = TogetherPairing(app, chat)
        preferences.edit().apply { originals.forEach { (name, value) -> putString(name, value) } }.commit()
        val initialTheme = pairing.appearance.theme.value
        val variants = listOf(
            "default-dark" to ChatThemeOption(),
            "green" to ChatThemeOption(bubble = Color(0xff8cc8a1).toArgb()),
            "blue" to ChatThemeOption(bubble = Color(0xff94d9eb).toArgb()),
            "lavender" to ChatThemeOption(bubble = Color(0xffd5bbff).toArgb()),
            "light-blue" to ChatThemeOption(ChatMode.Light, Color(0xff94d9eb).toArgb()),
        )
        val sampleFiles = mutableListOf<File>()
        try {
            runBlocking {
                chat.activate(peer)
                val (photo, photoUri) = chatDraftFile(app, ".jpg")
                sampleFiles += photo
                samplePhoto(photo)
                assertTrue(chat.enqueueAttachment(peer, photoUri, 0, emptyList(), caption = "Aww, look at that sunset"))
                val waveform = List(34) { i -> (17 + 59 * kotlin.math.abs(sin(i * .61)) * (1.0 - i * .019)).toInt() }
                for (seconds in listOf(12, 1, 24)) {
                    val (voice, uri) = chatDraftFile(app, ".wav")
                    sampleFiles += voice
                    sampleVoice(voice, seconds)
                    assertTrue(chat.enqueueAttachment(peer, uri, seconds * 1000L, waveform))
                }
                val messages = chat.messages.value
                val statuses = listOf(2, 1, 2, 3)
                app.openOrCreateDatabase(database, 0, null).use { db ->
                    messages.zip(statuses).forEach { (message, status) ->
                        db.execSQL("UPDATE message SET status=? WHERE conversation=? AND id=?",
                            arrayOf(status, peer.conversation, message.id))
                    }
                }
                chat.applyReceipts(peer, JSONArray())
                messages.forEach { message -> chat.openAttachment(peer, message) { error("Local fixture expected") } }
            }
            lateinit var palette: PremiumChatColors
            compose.activityRule.scenario.onActivity { activity ->
                activity.setContent {
                    val theme = pairing.appearance.theme.collectAsState().value
                    PairedConversationTheme(theme) {
                        val colors = premiumChatColors(outgoing = true)
                        SideEffect { palette = colors }
                        Surface(Modifier.fillMaxSize()) {
                            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                                PartnerChatHeader(PairState(partner = "Mira", connected = true), {}, {}, {}, {}, false)
                                PairedChatThread(pairing, Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
            compose.waitUntil(10000) {
                compose.onAllNodesWithContentDescription("Play voice note").fetchSemanticsNodes().size == 3
            }
            compose.onNodeWithText("Aww, look at that sunset").assertIsDisplayed()
            compose.onNodeWithText("0:01").assertIsDisplayed()
            listOf("Sent", "Delivered", "Read").forEach { status ->
                assertTrue(compose.onAllNodesWithContentDescription(status).fetchSemanticsNodes().isNotEmpty())
            }
            compose.onAllNodesWithContentDescription("Play voice note")[2].performClick()
            compose.onNodeWithContentDescription("Pause voice note").assertIsDisplayed().performClick()
            compose.waitUntil(5000) {
                compose.onAllNodesWithContentDescription("Play voice note").fetchSemanticsNodes().size == 3
            }

            for ((label, theme) in variants) {
                compose.runOnIdle { pairing.appearance.applyTheme(theme) }
                compose.runOnIdle {
                    assertTrue(chatContrastRatio(palette.metadata, palette.voiceSurface) >= 4.5f)
                    assertTrue(chatContrastRatio(palette.metadata, palette.captionSurface) >= 4.5f)
                    assertTrue(chatContrastRatio(palette.waveformActive, palette.voiceSurface) >= 4.5f)
                    assertTrue(chatContrastRatio(palette.waveform, palette.voiceSurface) >= 3f)
                    assertTrue(chatContrastRatio(palette.composerActionTint, palette.composerAction) >= 4.5f)
                }
                compose.onAllNodesWithContentDescription("Voice note playback position")[2]
                    .performSemanticsAction(SemanticsActions.SetProgress) { seek -> seek(.43f) }
                compose.onAllNodesWithContentDescription("Play voice note")[2].performClick()
                compose.onNodeWithContentDescription("Pause voice note").assertIsDisplayed()
                Thread.sleep(650)
                val test = InstrumentationRegistry.getInstrumentation()
                val output = File(app.filesDir, "premium-chat-$label.png")
                val screenshot = test.uiAutomation.takeScreenshot()
                try {
                    assertTrue(output.outputStream().use { screenshot.compress(Bitmap.CompressFormat.PNG, 100, it) })
                } finally {
                    screenshot.recycle()
                }
                compose.onNodeWithContentDescription("Pause voice note").performClick()
            }
        } finally {
            compose.runOnIdle { pairing.appearance.applyTheme(initialTheme) }
            runBlocking { chat.activate(null) }
            sampleFiles.forEach(File::delete)
            app.deleteDatabase(database)
        }
    }

    private fun samplePhoto(file: File) {
        val bitmap = Bitmap.createBitmap(384, 240, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.shader = LinearGradient(0f, 0f, 0f, 240f,
            intArrayOf(0xff223451.toInt(), 0xffbc737d.toInt(), 0xffffc990.toInt()), null, Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, 384f, 240f, paint)
        paint.shader = null
        paint.color = 0xffffdf98.toInt()
        canvas.drawCircle(277f, 122f, 27f, paint)
        for (i in 0..2) {
            paint.color = intArrayOf(0xff7d637c.toInt(), 0xff464c68.toInt(), 0xff243d50.toInt())[i]
            val ridge = android.graphics.Path().apply {
                moveTo(0f, 143f + i * 18)
                lineTo(80f + i * 21, 93f + i * 29)
                lineTo(205f - i * 16, 165f + i * 13)
                lineTo(290f + i * 16, 130f + i * 17)
                lineTo(384f, 176f + i * 20)
                lineTo(384f, 240f)
                lineTo(0f, 240f)
                close()
            }
            canvas.drawPath(ridge, paint)
        }
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        bitmap.recycle()
    }

    private fun sampleVoice(file: File, seconds: Int) {
        val rate = 8000
        val samples = rate * seconds
        val data = ByteBuffer.allocate(44 + samples * 2).order(ByteOrder.LITTLE_ENDIAN)
        data.put("RIFF".toByteArray()).putInt(data.capacity() - 8).put("WAVEfmt ".toByteArray())
        data.putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
        data.put("data".toByteArray()).putInt(samples * 2)
        repeat(samples) { i -> data.putShort((sin(2 * PI * 220 * i / rate) * 800).toInt().toShort()) }
        file.writeBytes(data.array())
    }
}
