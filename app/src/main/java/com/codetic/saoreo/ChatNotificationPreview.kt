package com.codetic.saoreo

internal enum class NotificationMedia(val singular: String, val plural: String) {
    Photo("Photo", "Photos"),
    Video("Video", "Videos"),
    Voice("Voice message", "Voice messages"),
    Private("Private media", "private attachments"),
    Attachment("Attachment", "Attachments");

    fun label(count: Int, mixed: Boolean) = when {
        count > 1 -> "$count $plural"
        mixed -> "1 $singular"
        else -> "$singular"
    }

    companion object {
        fun from(mime: String?, voice: Boolean): NotificationMedia? = when {
            mime == null -> null
            voice -> Voice
            mime == "application/x-saoreo-private" -> Private
            mime.startsWith("image/") -> Photo
            mime.startsWith("video/") -> Video
            else -> Attachment
        }
    }
}

internal data class NotificationMessage(
    val sequence: Long,
    val id: String,
    val time: Long,
    val text: String,
    val media: NotificationMedia?,
    val album: String?,
    val notifiedAlbum: Boolean,
)

internal data class NotificationLine(val text: String, val time: Long)

internal data class ChatNotificationSnapshot(
    val after: Long,
    val through: Long,
    val unreadCount: Int,
    val lines: List<NotificationLine>,
    val alert: Boolean,
)

internal fun chatNotificationSnapshot(
    messages: List<NotificationMessage>,
    unreadCount: Int,
    dismissedThrough: Long,
    announcedThrough: Long,
): ChatNotificationSnapshot {
    val unread = messages.filter { it.sequence > dismissedThrough }.distinctBy { it.id }
    val lines = unread.groupBy { it.album ?: "message:${it.id}" }.values.map { group ->
        val latest = group.last()
        val counts = group.mapNotNull { it.media }.groupingBy { it }.eachCount()
        val content = if (counts.isEmpty()) latest.text else NotificationMedia.entries.mapNotNull { medium ->
            counts[medium]?.let { medium.label(it, mixed = counts.size > 1) }
        }.joinToString("  ·  ")
        NotificationLine(content, latest.time)
    }.sortedBy { it.time }.takeLast(10)
    return ChatNotificationSnapshot(
        dismissedThrough,
        unread.maxOfOrNull { it.sequence } ?: dismissedThrough,
        unreadCount,
        lines,
        unread.any { it.sequence > announcedThrough && !it.notifiedAlbum },
    )
}
