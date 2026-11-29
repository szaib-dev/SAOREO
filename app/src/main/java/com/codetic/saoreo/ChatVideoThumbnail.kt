package com.codetic.saoreo

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever

/** Shared first-frame policy; no additional plaintext image files are written. */
internal fun firstVideoThumbnail(retriever: MediaMetadataRetriever, maximum: Int): Bitmap? {
    for (time in longArrayOf(0L, 100_000L, 500_000L, 1_000_000L)) {
        val frame = runCatching {
            retriever.getScaledFrameAtTime(time, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, maximum, maximum)
        }.getOrNull()
        if (frame != null) return frame
    }
    return null
}

internal object ChatThumbnailCache {
    private val bitmaps = object : android.util.LruCache<String, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }
    fun get(key: String): Bitmap? = bitmaps.get(key)
    fun put(key: String, value: Bitmap) { bitmaps.put(key, value) }
    fun clear() = bitmaps.evictAll()
}
