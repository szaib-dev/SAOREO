package com.codetic.saoreo

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class PairedChatPersistenceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val databaseName = "chat-test-${UUID.randomUUID()}.sqlite"
    private val peer = ChatPeer(randomId(), "a".repeat(64), "b".repeat(64))
    private val backupPassword = "test backup password".toCharArray()
    private fun randomId() = UUID.randomUUID().toString().replace("-", "")
    private fun newChat() = PairedChat(context, databaseName) { _, sender, scope -> testKey(sender, scope) }
    private fun testKey(sender: String, scope: String) = MessageDigest.getInstance("SHA-256").digest("$sender/$scope".encodeToByteArray())

    @Test fun privateMediaCanOnlyBeOpenedThroughTheViewerCache() = runBlocking {
        val chat = newChat()
        val input = File.createTempFile("private-photo", ".png", context.cacheDir)
        val scratch = File(privateChatViewCache(context), randomId())
        try {
            val bitmap = android.graphics.Bitmap.createBitmap(16, 16, android.graphics.Bitmap.Config.ARGB_8888)
            input.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
            val uri = Uri.fromFile(input)
            chat.activate(peer)
            val id = chat.reserveAlbum(peer, listOf(uri), null, null, "", null, privateItems = setOf(uri)).single()
            assertTrue(chat.prepareReserved(peer, id))
            val message = chat.messages.value.single()
            assertTrue(checkNotNull(message.attachment).privateMedia)
            assertTrue(chat.shared(SharedChatTab.Media, 10).isEmpty())
            assertNull(chat.cachedAttachment(peer, message))
            val external = runCatching { chat.openAttachment(peer, message) { error("Unexpected transfer") } }
            assertTrue(external.isFailure)
            val decoded = chat.viewPrivateAttachment(peer, message, scratch) { error("Unexpected transfer") }
            assertEquals(scratch, decoded.parentFile)
            assertArrayEquals(input.readBytes(), decoded.readBytes())
            assertNull(chat.cachedAttachment(peer, message))

            val incoming = checkNotNull(message.attachment).copy(id = randomId())
            val payload = JSONObject().put("id", incoming.id).put("text", incoming.name)
                .put("attachment", incoming.json())
            chat.receiveLive(peer, JSONObject().put("sender", peer.partner).put("id", incoming.id)
                .put("queued", System.currentTimeMillis()).put("envelope",
                    encryptChatEnvelope(testKey(peer.partner, "chat"), payload.toString())))
            assertTrue(chat.messages.value.any { it.id == incoming.id })
            assertTrue(chat.shared(SharedChatTab.Media, 10).isEmpty())
            chat.autoDownload(peer) { error("Private media must only fetch after opening the viewer") }
        } finally {
            scratch.deleteRecursively()
            input.delete()
            chat.activate(null)
            context.deleteDatabase(databaseName)
        }
        Unit
    }

    @Test fun pendingStickerDoesNotBlockTextOrFilesAndLibrarySyncStaysOutOfChat() = runBlocking {
        val input = File(context.cacheDir, randomId() + ".png")
        android.graphics.Bitmap.createBitmap(32, 32, android.graphics.Bitmap.Config.ARGB_8888).let { bitmap ->
            bitmap.setPixel(16, 16, android.graphics.Color.MAGENTA)
            bitmap.setPixel(8, 8, android.graphics.Color.argb(127, 255, 0, 255))
            input.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
        val document = File.createTempFile("sticker-test", ".bin", context.cacheDir).apply { writeText("file") }
        val partnerPeer = ChatPeer(peer.conversation, peer.partner, peer.self)
        val partnerDatabase = "sticker-partner-$databaseName"
        val chat = newChat()
        val partnerStorage = File(context.cacheDir, partnerDatabase).apply { mkdirs() }
        val partnerContext = object : android.content.ContextWrapper(context) {
            override fun getFilesDir() = File(partnerStorage, "files").apply { mkdirs() }
            override fun getCacheDir() = File(partnerStorage, "cache").apply { mkdirs() }
        }
        val partner = PairedChat(partnerContext, partnerDatabase) { _, sender, scope -> testKey(sender, scope) }
        try {
            chat.activate(peer)
            partner.activate(partnerPeer)
            val stickerId = chat.reserveAlbum(peer, listOf(Uri.fromFile(input)), null, null, "", null,
                sticker = true).single()
            val queued = chat.messages.value.single()
            assertEquals(-2, queued.status)
            assertEquals(input, queued.stickerLocalSource())
            assertTrue(chat.prepareReserved(peer, stickerId, sticker = true))
            assertTrue(chat.enqueue(peer, "After sticker"))
            assertTrue(chat.enqueueAttachment(peer, Uri.fromFile(document), 0, emptyList()))
            val documentId = chat.messages.value.single { it.attachment != null && it.attachment.sticker == false }.id

            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val post: suspend (String, JSONObject) -> JSONObject = { route, payload ->
                if (route == "chat-send") partner.receiveLive(partnerPeer,
                    JSONObject(payload.toString()).put("sender", peer.self).put("queued", System.currentTimeMillis()))
                JSONObject()
            }
            val sendingSticker = async {
                chat.sync(peer, post, { request ->
                    when (request.method) {
                        "HEAD" -> "0"
                        "PUT" -> { started.complete(Unit); release.await(); "" }
                        else -> error(request.method)
                    }
                }, mediaOnly = true, stickersOnly = true)
            }
            try {
                withTimeout(5_000) {
                    started.await()
                    chat.flushText(peer, post)
                    chat.sync(peer, post, { request ->
                        assertEquals(documentId, request.id)
                        if (request.method == "HEAD") "0" else ""
                    }, mediaOnly = true)
                    assertEquals(0, chat.messages.value.single { it.id == stickerId }.status)
                    assertFalse(chat.transferProgress.value.containsKey(stickerId))
                    assertTrue(partner.messages.value.any { it.body == "After sticker" })
                    assertTrue(partner.messages.value.any { it.id == documentId })
                    assertTrue(partner.messages.value.none { it.id == stickerId })
                }
            } finally { release.complete(Unit) }
            assertTrue(sendingSticker.await())
            assertTrue(partner.messages.value.single { it.id == stickerId }.attachment?.sticker == true)

            val libraryId = chat.reserveAlbum(peer, listOf(Uri.fromFile(input)), null, null, "", null,
                normalQuality = true, sticker = true, stickerPack = "Imported").single()
            assertTrue(chat.prepareReserved(peer, libraryId, sticker = true))
            val parts = mutableMapOf<Int, String>()
            assertTrue(chat.sync(peer, post, { request ->
                if (request.method == "HEAD") "0" else {
                    parts[request.part] = requireNotNull(request.envelope)
                    ""
                }
            }, mediaOnly = true, stickersOnly = true))
            assertEquals(libraryId, partner.stickerLibrary.value.single().id)
            assertEquals("Imported", partner.stickerLibrary.value.single().body)
            assertTrue(chat.messages.value.none { it.id == libraryId })
            assertTrue(partner.messages.value.none { it.id == libraryId })
            val received = partner.openAttachment(partnerPeer, partner.stickerLibrary.value.single()) { request ->
                if (request.method == "GET") parts.getValue(request.part) else ""
            }
            assertArrayEquals(input.readBytes(), received.readBytes())
            val receivedSticker = partner.stickerLibrary.value.single()
            val saved = SavedChatStickers(partnerContext)
            saved.refresh()
            saved.keep(receivedSticker, received)
            partner.activate(null)
            assertTrue(partner.stickerLibrary.value.isEmpty())
            val newPeer = ChatPeer(randomId(), peer.partner, "c".repeat(64))
            partner.activate(newPeer)
            val restored = SavedChatStickers(partnerContext).refresh().pickerItems(partner.stickerLibrary.value).single()
            assertEquals(libraryId, restored.id)
            val restoredFile = checkNotNull(restored.stickerLocalSource())
            assertArrayEquals(input.readBytes(), restoredFile.readBytes())
            assertEquals(libraryId, partner.reserveAlbum(newPeer, listOf(Uri.fromFile(restoredFile)), null, null,
                "", null, sticker = true, stickerPack = restored.body).single())
            assertTrue(partner.prepareReserved(newPeer, libraryId, sticker = true))
            val newRecipient = ChatPeer(newPeer.conversation, newPeer.partner, newPeer.self)
            chat.activate(newRecipient)
            partner.sync(newPeer, { _, payload ->
                chat.receiveLive(newRecipient, JSONObject(payload.toString())
                    .put("sender", newPeer.self).put("queued", System.currentTimeMillis()))
                JSONObject()
            }, { request -> if (request.method == "HEAD") "0" else "" },
                mediaOnly = true, stickersOnly = true)
            assertEquals(libraryId, chat.stickerLibrary.value.single().id)
            assertTrue(chat.messages.value.isEmpty())
            try {
                saved.remove(setOf(libraryId))
                saved.keep(receivedSticker, received)
                assertTrue(SavedChatStickers(partnerContext).refresh().pickerItems(partner.stickerLibrary.value).isEmpty())
            } finally {
                context.getSharedPreferences("saved-chat-stickers", Context.MODE_PRIVATE).let { preferences ->
                    preferences.edit().putStringSet("removed", preferences.getStringSet("removed", emptySet())
                        .orEmpty() - libraryId).commit()
                }
            }
            val decoded = checkNotNull(android.graphics.BitmapFactory.decodeFile(received.path))
            try {
                assertEquals(0, android.graphics.Color.alpha(decoded.getPixel(0, 0)))
                assertEquals(127, android.graphics.Color.alpha(decoded.getPixel(8, 8)))
                assertEquals(255, android.graphics.Color.alpha(decoded.getPixel(16, 16)))
            } finally { decoded.recycle() }
        } finally {
            chat.activate(null)
            partner.activate(null)
            context.deleteDatabase(databaseName)
            context.deleteDatabase(partnerDatabase)
            partnerStorage.deleteRecursively()
            input.delete()
            document.delete()
        }
        Unit
    }

    @Test fun callSessionPersistsAcrossRepositoryReopenWithoutRemovingMainHistory() = runBlocking {
        val session = "a".repeat(16)
        val first = newChat()
        try {
            first.activate(peer)
            assertTrue(first.enqueue(peer, "normal"))
            assertTrue(first.enqueue(peer, "during call", callSession = session))
            assertEquals(listOf("normal", "during call"), first.messages.value.map { it.body })
            val reopened = newChat()
            reopened.activate(peer)
            assertEquals(listOf("during call"), reopened.callMessages(session).map { it.body })
            assertTrue(reopened.callMessages("b".repeat(16)).isEmpty())
            assertEquals(2, reopened.messages.value.size)
            reopened.activate(null)
        } finally {
            first.activate(null)
            context.deleteDatabase(databaseName)
        }
        Unit
    }

    @Test fun cancelledUploadStopsBeforeNextPartAndCanResume() = runBlocking {
        val input = File.createTempFile("paired-cancel", ".bin", context.cacheDir).apply { writeBytes(ByteArray(80_000)) }
        val chat = newChat()
        try {
            chat.activate(peer)
            assertTrue(chat.enqueueAttachment(peer, Uri.fromFile(input), 0, emptyList()))
            val id = chat.messages.value.single().id
            val parts = mutableListOf<Int>()
            val sent = mutableListOf<String>()
            val post: suspend (String, JSONObject) -> JSONObject = { _, payload -> sent += payload.getString("id"); JSONObject() }
            chat.sync(peer, post, { request ->
                if (request.method == "HEAD") "0" else {
                    parts += request.part
                    chat.cancelUpload(peer, id)
                    ""
                }
            }, mediaOnly = true)
            assertEquals(listOf(0), parts)
            assertTrue(sent.isEmpty())
            assertEquals(-3, chat.messages.value.single().status)
            assertTrue(chat.transferProgress.value.isEmpty())
            chat.retry(id)
            chat.sync(peer, post, { request ->
                if (request.method == "HEAD") "1" else { parts += request.part; "" }
            }, mediaOnly = true)
            assertEquals(listOf(0, 1), parts)
            assertEquals(listOf(id, id), sent)
            assertEquals(1, chat.messages.value.single().status)
        } finally {
            chat.activate(null)
            input.delete()
            context.deleteDatabase(databaseName)
        }
        Unit
    }

    @Test fun entireAlbumIsReservedBeforePreparationAndCancellationIsIndependent() = runBlocking {
        val large = File.createTempFile("album-large", ".mp4", context.cacheDir).apply { writeBytes(ByteArray(100_000)) }
        val small = File.createTempFile("album-small", ".jpg", context.cacheDir).apply { writeBytes(ByteArray(1000)) }
        val chat = newChat()
        try {
            chat.activate(peer)
            val ids = chat.reserveAlbum(peer, listOf(Uri.fromFile(large), Uri.fromFile(small)), "a".repeat(32), null, "", null)
            assertEquals(2, ids.size)
            assertEquals(listOf(-2, -2), chat.messages.value.map { it.status })
            assertEquals(listOf(0, 1), chat.messages.value.map { it.attachment?.albumIndex })
            chat.cancelUpload(peer, ids[0])
            assertTrue(chat.prepareReserved(peer, ids[1]))
            assertEquals(-3, chat.messages.value.first { it.id == ids[0] }.status)
            assertEquals(0, chat.messages.value.first { it.id == ids[1] }.status)
            chat.retry(ids[0])
            assertTrue(chat.prepareReserved(peer, ids[0]))
            assertEquals(ids, chat.messages.value.map { it.id })
        } finally {
            chat.activate(null)
            large.delete(); small.delete()
            context.deleteDatabase(databaseName)
        }
        Unit
    }

    @Test fun voiceNotesQueueOfflineReopenPlayAndRetryWithoutReplacingTheMessage() = runBlocking {
        val pcmBytes = 32_000
        val wave = java.nio.ByteBuffer.allocate(44 + pcmBytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        wave.put("RIFF".encodeToByteArray()).putInt(36 + pcmBytes).put("WAVEfmt ".encodeToByteArray())
            .putInt(16).putShort(1).putShort(1).putInt(16_000).putInt(32_000).putShort(2).putShort(16)
            .put("data".encodeToByteArray()).putInt(pcmBytes)
        repeat(pcmBytes / 2) { sample -> wave.putShort((kotlin.math.sin(sample * .17) * 9000).toInt().toShort()) }
        val input = File.createTempFile("voice-queue", ".wav", context.cacheDir).apply { writeBytes(wave.array()) }
        val first = newChat()
        val reopened = newChat()
        val levels = listOf(5, 22, 80, 43)
        try {
            first.activate(peer)
            assertTrue(first.enqueueAttachment(peer, Uri.fromFile(input), 1000, emptyList()))
            val older = first.messages.value.single()
            val id = checkNotNull(first.reserveVoice(peer, RecordedNote(input, 1000, levels), null, null))
            assertEquals(-2, first.messages.value.last().status)
            assertEquals(levels, first.messages.value.last().attachment?.waveform)
            input.delete()
            first.activate(null)

            reopened.activate(peer)
            assertEquals(listOf(id), reopened.pendingPreparation(peer))
            assertTrue(reopened.prepareReserved(peer, id))
            for (message in listOf(older, reopened.messages.value.last())) {
                val local = reopened.openAttachment(peer, message) { error("Playback must work offline") }
                assertArrayEquals(wave.array(), local.readBytes())
                val player = android.media.MediaPlayer()
                try {
                    player.setDataSource(local.absolutePath)
                    player.prepare()
                    assertEquals(1000, player.duration)
                    player.setVolume(0f, 0f)
                    player.start()
                    player.pause()
                } finally { player.release() }
            }
            val send: suspend (String, JSONObject) -> JSONObject = { _, _ -> JSONObject() }
            try {
                reopened.sync(peer, send, { throw IOException("Offline") }, mediaOnly = true)
                fail("Expected offline upload to defer")
            } catch (_: IOException) {
                assertEquals(0, reopened.messages.value.last().status)
            }
            reopened.sync(peer, send, { request ->
                if (request.id == id) throw ChatHttpError(413)
                if (request.method == "HEAD") "0" else ""
            }, mediaOnly = true)
            assertEquals(-1, reopened.messages.value.last().status)
            reopened.retry(id)
            assertEquals(0, reopened.messages.value.last().status)
            val uploading = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            kotlinx.coroutines.coroutineScope {
                val slow = async {
                    reopened.sync(peer, send, { request ->
                        if (request.method == "HEAD") "0" else {
                            uploading.complete(Unit)
                            release.await()
                            ""
                        }
                    }, mediaOnly = true)
                }
                withTimeout(5000) { uploading.await() }
                assertEquals(0, reopened.messages.value.last().status)
                release.complete(Unit)
                assertTrue(slow.await())
            }
            assertEquals(id, reopened.messages.value.last().id)
            assertEquals(1, reopened.messages.value.last().status)
        } finally {
            first.activate(null)
            reopened.activate(null)
            input.delete()
            context.deleteDatabase(databaseName)
        }
        Unit
    }

    @Test fun newlyPreparedSmallMediaUsesIdleLaneWhileAnotherUploadIsWaiting() = runBlocking {
        val video = File.createTempFile("slow-media", ".bin", context.cacheDir).apply { writeBytes(ByteArray(100_000)) }
        val photo = File.createTempFile("fast-media", ".bin", context.cacheDir).apply { writeBytes(ByteArray(1000)) }
        val chat = newChat()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        try {
            chat.activate(peer)
            assertTrue(chat.enqueueAttachment(peer, Uri.fromFile(video), 0, emptyList()))
            val slowId = chat.messages.value.single().id
            val sync = async {
                chat.sync(peer, { _, _ -> JSONObject() }, { part ->
                    if (part.method == "HEAD") "0" else {
                        if (part.id == slowId && part.part == 0) { started.complete(Unit); release.await() }
                        ""
                    }
                }, mediaOnly = true)
            }
            withTimeout(8000) {
                started.await()
                assertTrue(chat.enqueueAttachment(peer, Uri.fromFile(photo), 0, emptyList()))
                while (chat.messages.value.none { it.id != slowId && it.status == 1 }) delay(50)
                assertEquals(0, chat.messages.value.first { it.id == slowId }.status)
            }
            release.complete(Unit)
            assertTrue(sync.await())
        } finally {
            release.complete(Unit)
            chat.activate(null)
            video.delete(); photo.delete()
            context.deleteDatabase(databaseName)
        }
        Unit
    }

    @Test fun queuesAndRestoresMessageActionsAndAttachments() = runBlocking {
        val input = File.createTempFile("paired-file", ".bin", context.cacheDir).apply {
            writeBytes(ByteArray(101_201) { (it % 217).toByte() })
        }
        val backup = File.createTempFile("paired-backup", ".bin", context.cacheDir)
        val first = newChat()
        try {
            first.activate(peer)
            assertTrue(first.enqueue(peer, "before edit"))
            val original = first.messages.value.single()
            assertTrue(first.act(peer, original, ChatAction.EDIT, "edited text"))
            assertTrue(first.act(peer, original, ChatAction.REACT, "❤️"))
            assertTrue(first.enqueue(peer, "reply text", ChatReference(original.id, true, "edited text")))
            assertTrue(first.enqueueAttachment(peer, Uri.fromFile(input), 0, emptyList()))

            val resumed = newChat()
            resumed.activate(peer)
            assertEquals("edited text", resumed.messages.value.first().body)
            assertEquals(listOf("❤️"), resumed.messages.value.first().reactions)
            assertEquals(original.id, resumed.messages.value[1].reply?.id)
            val fileMessage = resumed.messages.value.last()
            assertArrayEquals(input.readBytes(), resumed.openAttachment(peer, fileMessage) { error("unexpected network") }.readBytes())

            val sent = mutableListOf<JSONObject>()
            val parts = mutableListOf<AttachmentRequest>()
            val incoming = randomId()
            val queued = JSONObject().put("sender", peer.partner).put("id", incoming)
                .put("queued", System.currentTimeMillis()).put("envelope",
                    encryptChatEnvelope(testKey(peer.partner, "chat"), JSONObject().put("id", incoming).put("text", "incoming text").toString()))
            resumed.receiveLive(peer, queued)
            assertEquals(1, resumed.messages.value.count { it.id == incoming })
            resumed.receiveLive(peer, queued)
            assertEquals(1, resumed.messages.value.count { it.id == incoming })
            val route: suspend (String, JSONObject) -> JSONObject = { name, data ->
                if (name == "chat-send") {
                    sent += data
                    JSONObject()
                } else JSONObject().put("inbox", JSONArray().put(queued))
            }
            val transfer: suspend (AttachmentRequest) -> String = {
                parts += it
                if (it.method == "HEAD") "1" else ""
            }
            assertTrue(resumed.sync(peer, route, transfer))
            assertEquals(6, sent.size)
            assertEquals(listOf("HEAD", "PUT", "PUT"), parts.map { it.method })
            assertEquals(listOf(1, 2), parts.filter { it.method == "PUT" }.map { it.part })
            assertEquals(4, resumed.messages.value.size)
            assertEquals(1, resumed.messages.value.count { it.id == incoming })
            assertTrue(resumed.act(peer, original, ChatAction.DELETE, ""))
            assertTrue(resumed.messages.value.first { it.id == original.id }.deleted)

            resumed.exportBackup(peer, Uri.fromFile(backup), backupPassword)
            val restoredPeer = peer.copy(conversation = randomId())
            val restored = newChat()
            restored.activate(restoredPeer)
            restored.restoreBackup(restoredPeer, Uri.fromFile(backup), backupPassword)
            assertEquals(4, restored.messages.value.size)
            val restoredFile = restored.messages.value.single { it.id == fileMessage.id }
            assertArrayEquals(input.readBytes(), restored.openAttachment(restoredPeer, restoredFile) { error("unexpected network") }.readBytes())
        } finally {
            input.delete()
            backup.delete()
            context.deleteDatabase(databaseName)
        }
        Unit
    }
    @Test fun missedCallCursorAndNotificationStateSurviveReopening() = runBlocking {
        try {
            val started = System.currentTimeMillis() - 86_400_000L
            val calls = (1..2).map { suffix ->
                JSONObject().put("id", "deadbeef0000000$suffix").put("kind", "video")
                    .put("incoming", true).put("started", started + suffix)
                    .put("ended", started + suffix + 30_000L).put("outcome", "missed")
            }
            val cursor = "${started + 30_002}:deadbeef00000002"
            val first = newChat()
            first.activate(peer)
            first.sync(peer, { _, request ->
                assertEquals("0:", request.getString("callCursor"))
                JSONObject().put("calls", JSONArray(calls)).put("callCursor", cursor)
            }, { error("Unexpected attachment network request") })
            assertEquals(calls.map { it.getLong("started") }, first.missedCalls(peer).map { it.time })
            first.missedNotified(peer, "deadbeef00000001")
            val restarted = newChat()
            restarted.activate(peer)
            restarted.sync(peer, { _, request ->
                assertEquals(cursor, request.getString("callCursor"))
                JSONObject()
            }, { error("Unexpected attachment network request") })
            assertEquals(listOf("deadbeef00000002"), restarted.missedCalls(peer).map { it.id })
            assertEquals(2, restarted.calls.value.size)
        } finally {
            context.deleteDatabase(databaseName)
        }
        Unit
    }

    @Test fun rejectedUploadCanBeRetriedAndInterruptedUploadResumesAtStoredPart() = runBlocking {
        val input = File.createTempFile("paired-upload", ".bin", context.cacheDir).apply {
            writeBytes(ByteArray(80_000) { (it % 229).toByte() })
        }
        val chat = newChat()
        try {
            chat.activate(peer)
            assertTrue(chat.enqueueAttachment(peer, Uri.fromFile(input), 0, emptyList()))
            assertTrue(chat.enqueueAttachment(peer, Uri.fromFile(input), 0, emptyList()))
            val (rejected, interrupted) = chat.messages.value.map { it.id }
            val sent = mutableListOf<String>()
            val post: suspend (String, JSONObject) -> JSONObject = { name, payload ->
                assertEquals("chat-send", name)
                sent += payload.getString("id")
                JSONObject()
            }
            try {
                chat.sync(peer, post, { request ->
                    when {
                        request.id == rejected -> throw ChatHttpError(404)
                        request.method == "HEAD" -> "0"
                        request.part == 1 -> throw IOException("Connection interrupted")
                        else -> ""
                    }
                }, mediaOnly = true)
                fail("The transient interruption must remain retryable")
            } catch (expected: IOException) {
                assertEquals("Connection interrupted", expected.message)
            }
            assertEquals(-1, chat.messages.value.first { it.id == rejected }.status)
            assertEquals(0, chat.messages.value.first { it.id == interrupted }.status)
            assertTrue(chat.transferProgress.value.isEmpty())
            assertEquals(listOf(interrupted), sent)

            chat.retry(rejected)
            val uploads = mutableListOf<Pair<String, Int>>()
            assertTrue(chat.sync(peer, post, { request ->
                if (request.method == "HEAD") if (request.id == interrupted) "1" else "0"
                else {
                    uploads += request.id to request.part
                    ""
                }
            }, mediaOnly = true))
            assertEquals(setOf(rejected to 0, rejected to 1, interrupted to 1), uploads.toSet())
            assertEquals(setOf(rejected, interrupted), sent.toSet())
            assertTrue(chat.messages.value.all { it.status == 1 })
        } finally {
            chat.activate(null)
            input.delete()
            context.deleteDatabase(databaseName)
        }
        Unit
    }
}
