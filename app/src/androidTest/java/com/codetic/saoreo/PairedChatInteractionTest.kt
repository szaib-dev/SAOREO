package com.codetic.saoreo

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PairedChatInteractionTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun aSingleLineWithALinkDoesNotShowReadMore() {
        val message = "Check this https://example.com/" + "abc".repeat(75)
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                MaterialTheme {
                    ChatLongMessage(message, MaterialTheme.typography.bodyMedium, MaterialTheme.colorScheme.primary,
                        MaterialTheme.colorScheme.surface, Modifier.width(90.dp))
                }
            }
        }
        compose.onNodeWithText(message, useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("Read more", substring = true).assertDoesNotExist()
    }

    @Test fun openingPrivateMediaSecuresTheWindowAndHidesExportActions() {
        val app = ApplicationProvider.getApplicationContext<SaoreoApp>()
        val pairing = TogetherPairing(app)
        val item = ChatAttachment("4".repeat(32), "private.png", "image/png", 32, "a".repeat(64),
            false, 0, emptyList(), privateMedia = true)
        val message = PairedMessage(item.id, item.name, false, 1, 2, item)
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent { MaterialTheme { ChatMediaViewer(pairing, message) {} } }
        }
        compose.onNodeWithContentDescription("Close media").assertIsDisplayed()
        compose.onNodeWithContentDescription("Save to gallery").assertDoesNotExist()
        compose.onNodeWithContentDescription("Share").assertDoesNotExist()
        compose.activityRule.scenario.onActivity {
            assertTrue(it.window.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE != 0)
        }
    }

    @Test fun fullscreenWatchFitsAnEvenLeftCameraRailBesideThePlayer() {
        lateinit var session: TogetherSession
        compose.activityRule.scenario.onActivity { activity ->
            session = TogetherSession(activity.application)
            activity.setContent {
                MaterialTheme {
                    WatchVideoStage(Modifier.size(350.dp, 210.dp).testTag("Fullscreen stage"), showCameras = true,
                        cameras = { FullscreenWatchCameras(session.callController, TogetherCallState(), null, null, {}) }) {
                        Box(Modifier.matchParentSize().testTag("Playback panel"))
                    }
                }
            }
        }
        try {
            val stage = compose.onNodeWithTag("Fullscreen stage").fetchSemanticsNode().boundsInRoot
            val partner = compose.onNodeWithContentDescription("Partner camera", useUnmergedTree = true)
                .fetchSemanticsNode().boundsInRoot
            val self = compose.onNodeWithContentDescription("Your camera preview", useUnmergedTree = true)
                .fetchSemanticsNode().boundsInRoot
            val player = compose.onNodeWithTag("Playback panel").fetchSemanticsNode().boundsInRoot
            assertTrue(partner.left >= stage.left && partner.right < stage.center.x)
            assertEquals(partner.left, self.left, 1f)
            assertEquals(partner.right, self.right, 1f)
            assertEquals(partner.height, self.height, 1f)
            assertTrue(partner.top > player.top)
            assertTrue(self.bottom < player.bottom)
            assertTrue((self.top - partner.bottom) in 1f..(stage.height * .04f))
            assertTrue((player.left - partner.right) in 1f..(stage.width * .03f))
            assertTrue(player.width > stage.width * .70f)
        } finally {
            compose.activityRule.scenario.onActivity { session.callController.close(); session.leave() }
        }
    }

    @Test fun stickerTransparencyCompositesAgainstTheWallpaper() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val sticker = java.io.File.createTempFile("alpha-sticker", ".png", context.cacheDir)
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        try {
            for (x in 16 until 48) for (y in 16 until 48) {
                bitmap.setPixel(x, y, if (y < 32) Color.RED else Color.argb(128, 255, 0, 0))
            }
            sticker.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            compose.activityRule.scenario.onActivity { activity ->
                activity.setContent {
                    MaterialTheme {
                        ChatStickerImage(sticker, Modifier.size(96.dp)
                            .background(androidx.compose.ui.graphics.Color.Blue).testTag("Sticker pixels"))
                    }
                }
            }
            val node = compose.onNodeWithTag("Sticker pixels")
            compose.waitUntil(timeoutMillis = 8_000) {
                val pixels = node.captureToImage().toPixelMap()
                pixels[pixels.width / 2, pixels.height * 3 / 8].red > .95f
            }
            val pixels = node.captureToImage().toPixelMap()
            val clear = pixels[pixels.width / 8, pixels.height / 8]
            val translucent = pixels[pixels.width / 2, pixels.height * 5 / 8]
            assertTrue(clear.blue > .98f && clear.red < .02f)
            assertTrue(translucent.red in 0.45f..0.55f && translucent.blue in 0.45f..0.55f)
        } finally {
            bitmap.recycle()
            sticker.delete()
        }
    }

    @Test fun emojiPickerRemembersTabAndShowsLocalRecents() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val databaseName = "picker-interaction-" + UUID.randomUUID() + ".sqlite"
        val chat = PairedChat(app, databaseName) { _, _, _ -> ByteArray(32) }
        val pairing = TogetherPairing(app, chat)
        val prefs = app.getSharedPreferences("paired-chat-picker", Application.MODE_PRIVATE)
        val prefix = pairing.conversationId.orEmpty()
        val tabKey = "$prefix:emoji-tab"
        val emojiKey = "$prefix:emoji"
        val oldTab = prefs.all[tabKey] as? Boolean
        val oldEmoji = prefs.getString(emojiKey, null)
        prefs.edit().remove(tabKey).remove(emojiKey).apply()
        try {
            compose.activityRule.scenario.onActivity { activity ->
                activity.setContent { MaterialTheme { PairedChatThread(pairing, Modifier.fillMaxSize()) } }
            }
            compose.onNodeWithContentDescription("Stickers and emoji").performClick()
            compose.onNodeWithText("Stickers").assertIsSelected()
            compose.onNodeWithText("Emoji").performClick()
            compose.onNodeWithText("Emoji").assertIsSelected()
            compose.onNodeWithText(chatEmojiGroups.getValue("Faces").first(), useUnmergedTree = true)
                .performTouchInput { click() }
            compose.onNodeWithText("Recently used").assertIsDisplayed()
            compose.onNodeWithContentDescription("Message").assertTextContains(chatEmojiGroups.getValue("Faces").first())
            compose.onRoot().performTouchInput { click(center.copy(y = height / 5f)) }
            compose.onNodeWithText("Emoji").assertDoesNotExist()
            compose.onNodeWithContentDescription("Stickers and emoji").performClick()
            compose.onNodeWithText("Emoji").assertIsSelected()
            compose.onNodeWithText("Recently used").assertIsDisplayed()
        } finally {
            prefs.edit().apply {
                if (oldTab == null) remove(tabKey) else putBoolean(tabKey, oldTab)
                putString(emojiKey, oldEmoji)
            }.apply()
            app.deleteDatabase(databaseName)
        }
    }

    @Test fun mediaRepliesJumpToOriginalAndSelectionKeepsMessagePosition() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val databaseName = "chat-interaction-${UUID.randomUUID()}.sqlite"
        val key = ByteArray(32) { it.toByte() }
        val chat = PairedChat(app, databaseName) { _, _, _ -> key }
        val pairingPreferences = app.getSharedPreferences("together-pairing", Application.MODE_PRIVATE)
        val previousName = pairingPreferences.getString("partner", null)
        pairingPreferences.edit().putString("partner", "Zack").apply()
        val pairing = TogetherPairing(app, chat)
        pairingPreferences.edit().putString("partner", previousName).apply()
        val peer = ChatPeer(UUID.randomUUID().toString().replace("-", ""), "a".repeat(64), "b".repeat(64))
        val album = "5".repeat(32)
        val thumbnail = ByteArrayOutputStream().use { output ->
            val bitmap = Bitmap.createBitmap(24, 16, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.BLUE)
            bitmap.compress(Bitmap.CompressFormat.JPEG, 85, output)
            bitmap.recycle()
            Base64.getEncoder().encodeToString(output.toByteArray())
        }
        val video = ChatAttachment("1".repeat(32), "VID-1203.mp4", "video/mp4", 1000, "d".repeat(64),
            false, 28_000, emptyList(), thumbnail)
        val photo = video.copy(id = "2".repeat(32), name = "IMG-9346.jpg", mime = "image/jpeg", duration = 0)
        val voice = video.copy(id = "3".repeat(32), name = "recording.m4a", mime = "audio/mp4",
            voice = true, duration = 12_000, waveform = listOf(10, 45, 90, 20, 55, 15), thumbnail = null)
        val now = System.currentTimeMillis() - 10_000
        suspend fun incoming(id: String, body: String, offset: Long, attachment: ChatAttachment? = null) {
            val payload = JSONObject().put("id", id).put("text", body).putOpt("attachment", attachment?.json())
            chat.receiveLive(peer, JSONObject().put("sender", peer.partner).put("id", id).put("queued", now + offset)
                .put("envelope", encryptChatEnvelope(key, payload.toString())))
        }

        try {
            runBlocking {
                chat.activate(peer)
                incoming(video.id, "Original video caption", 0, video)
                repeat(80) { index -> incoming((100 + index).toString(16).padStart(32, '0'), "Earlier message ${index + 1}", 1L + index) }
                incoming(photo.id, "Original album caption", 90, photo.copy(album = album))
                val secondPhoto = photo.copy(id = "4".repeat(32), album = album)
                incoming(secondPhoto.id, secondPhoto.name, 91, secondPhoto)
                incoming(voice.id, voice.name, 92, voice)
                for ((body, item) in listOf("Video reply" to video, "Photo reply" to secondPhoto, "Voice reply" to voice)) {
                    assertTrue(chat.enqueue(peer, body, ChatReference(item.id, false, item.name)))
                }
                assertTrue(chat.messages.value.none { it.id == video.id })
            }
            val selection = ChatSelectionState()
            compose.activityRule.scenario.onActivity { activity ->
                activity.setContent {
                    MaterialTheme {
                        Column(Modifier.fillMaxSize()) {
                            PartnerChatHeader(PairState(partner = "Zack"), {}, {}, {}, {}, false, selection = selection)
                            PairedChatThread(pairing, Modifier.weight(1f), headerSelection = selection)
                        }
                    }
                }
            }
            compose.onNode(hasScrollToIndexAction()).performScrollToIndex(55)
            val middle = compose.onNodeWithText("Earlier message 63", useUnmergedTree = true)
            middle.assertIsDisplayed()
            val middleBounds = middle.fetchSemanticsNode().boundsInRoot
            middle.performTouchInput { longClick(durationMillis = 650) }
            compose.onNodeWithText("1 selected").assertIsDisplayed()
            assertEquals(middleBounds, middle.fetchSemanticsNode().boundsInRoot)
            compose.onNodeWithContentDescription("Clear selection").performClick()
            assertEquals(middleBounds, middle.fetchSemanticsNode().boundsInRoot)

            compose.onNodeWithContentDescription("Jump to latest").performClick()
            compose.onNodeWithContentDescription("Video thumbnail", useUnmergedTree = true).assertIsDisplayed()
            val renderedPhoto = compose.onNodeWithContentDescription("Photo thumbnail", useUnmergedTree = true)
                .captureToImage().toPixelMap()
            val thumbnailCenter = renderedPhoto[renderedPhoto.width / 2, renderedPhoto.height / 2]
            assertTrue(thumbnailCenter.blue > .8f && thumbnailCenter.red < .2f)
            compose.onNodeWithContentDescription("Voice note waveform", useUnmergedTree = true).assertIsDisplayed()
            compose.onNodeWithText("Video · 0:28", useUnmergedTree = true).assertIsDisplayed()
            compose.onNode(hasText("Zack") and hasText("Video · 0:28")).assertIsDisplayed()
            compose.onNode(hasText("0:12") and hasContentDescription("Voice note waveform")).assertIsDisplayed()
            compose.onNodeWithText(video.name).assertDoesNotExist()

            val reply = compose.onNodeWithText("Video reply", useUnmergedTree = true)
            val initialBounds = reply.fetchSemanticsNode().boundsInRoot
            reply.performTouchInput { longClick(durationMillis = 650) }
            compose.onNodeWithText("1 selected").assertIsDisplayed()
            compose.onNodeWithContentDescription("Audio call").assertDoesNotExist()
            compose.onNode(isSelected() and hasAnyDescendant(hasText("Video reply")), useUnmergedTree = true)
                .assertIsDisplayed()
            assertEquals(initialBounds, reply.fetchSemanticsNode().boundsInRoot)
            compose.onNodeWithContentDescription("Clear selection").performClick()
            assertEquals(initialBounds, reply.fetchSemanticsNode().boundsInRoot)

            compose.onNodeWithText("Photo", useUnmergedTree = true).performTouchInput { click() }
            val albumCaption = compose.onNodeWithText("Original album caption", useUnmergedTree = true)
            albumCaption.assertIsDisplayed()
            albumCaption.performTouchInput { longClick(durationMillis = 650) }
            compose.onNodeWithText("2 selected").assertIsDisplayed()
            compose.onNodeWithContentDescription("Clear selection").performClick()
            albumCaption.performTouchInput { click() }
            compose.onNodeWithText("2 media").assertIsDisplayed()
            compose.onNodeWithTag("Album media " + photo.id).performTouchInput { longClick(durationMillis = 650) }
            compose.onNodeWithText("React").assertIsDisplayed()
            compose.onNodeWithText("Delete media").assertIsDisplayed()
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
            compose.onNodeWithText("Video · 0:28", useUnmergedTree = true).performTouchInput { click() }
            compose.onNodeWithText("Original video caption", useUnmergedTree = true).assertIsDisplayed()
            assertTrue(chat.messages.value.any { it.id == video.id })
        } finally {
            runBlocking { chat.activate(null) }
            app.deleteDatabase(databaseName)
        }
    }
}
