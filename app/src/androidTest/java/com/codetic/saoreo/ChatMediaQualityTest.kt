package com.codetic.saoreo

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChatMediaQualityTest {
    @Test fun normalAndHdPersistThroughTheEncryptedAttachmentQueue() = runBlocking<Unit> {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val database = "quality-${UUID.randomUUID()}.db"
        val peer = ChatPeer(UUID.randomUUID().toString().replace("-", ""), "a".repeat(64), "b".repeat(64))
        fun openChat() = PairedChat(context, database) { _, sender, scope ->
            MessageDigest.getInstance("SHA-256").digest("$sender/$scope".encodeToByteArray())
        }
        val (small, smallUri) = chatDraftFile(context, ".jpg")
        val (large, largeUri) = chatDraftFile(context, ".jpg")
        val (video, videoUri) = chatDraftFile(context, ".mp4")
        val first = openChat()
        val second = openChat()
        try {
            val random = java.util.Random(72)
            val bitmap = Bitmap.createBitmap(1800, 1500, Bitmap.Config.ARGB_8888)
            val pixels = IntArray(1800 * 1500) { random.nextInt() or 0xff000000.toInt() }
            bitmap.setPixels(pixels, 0, 1800, 0, 0, 1800, 1500)
            large.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 100, it)) }
            small.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 65, it)) }
            bitmap.recycle()
            assertTrue(large.length() > 2_000_000 && small.length() <= 2_000_000)
            instrumentation.context.assets.open("playback-fixture.mp4").use { input ->
                video.outputStream().use { input.copyTo(it) }
            }
            first.activate(peer)
            val normal = first.reserveAlbum(peer, listOf(largeUri, smallUri, videoUri), "1".repeat(32), null, "", null,
                normalQuality = true)
            val hd = first.reserveAlbum(peer, listOf(largeUri, videoUri), "2".repeat(32), null, "", null)
            first.activate(null)
            second.activate(peer)
            assertEquals(3, normal.size)
            assertEquals(2, hd.size)
            for (id in normal + hd) assertTrue("Failed to prepare $id", second.prepareReserved(peer, id))
            suspend fun read(id: String): File = second.openAttachment(peer, second.messages.value.single { it.id == id }) {
                error("Expected outgoing media to be available locally")
            }
            assertArrayEquals(small.readBytes(), read(normal[1]).readBytes())
            assertArrayEquals(video.readBytes(), read(normal[2]).readBytes())
            assertArrayEquals(large.readBytes(), read(hd[0]).readBytes())
            assertArrayEquals(video.readBytes(), read(hd[1]).readBytes())
            val compressed = read(normal[0])
            assertTrue(compressed.length() < large.length() * .9)
            val dimensions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(compressed.path, dimensions)
            assertEquals(1800, dimensions.outWidth)
            assertEquals(1500, dimensions.outHeight)
        } finally {
            first.activate(null); second.activate(null)
            listOf(small, large, video).forEach(File::delete)
            context.deleteDatabase(database)
        }
    }

    @Test fun normalVideoCapsResolutionAndRetainsAudio() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val (source, _) = chatDraftFile(context, ".mp4")
        try {
            assertTrue(FfmpegRuntime.runLocal(context, listOf("-nostdin", "-loglevel", "error", "-y",
                "-f", "lavfi", "-i", "color=c=blue:s=2560x1440:r=15",
                "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000", "-t", "0.8",
                "-c:v", "libx264", "-threads", "2", "-preset", "ultrafast", "-c:a", "aac", source.absolutePath)))
            val normal = withContext(Dispatchers.IO) {
                prepareNormalChatMedia(context, Uri.fromFile(source), "video/mp4") { true }
            }
            assertNotNull(normal)
            try {
                MediaMetadataRetriever().use { reader ->
                    reader.setDataSource(normal!!.absolutePath)
                    assertEquals("1920", reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH))
                    assertEquals("1080", reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT))
                    assertEquals("yes", reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO))
                }
            } finally { normal?.delete() }
        } finally { source.delete() }
    }
}
