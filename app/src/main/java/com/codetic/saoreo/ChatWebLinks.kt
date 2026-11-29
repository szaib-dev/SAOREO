package com.codetic.saoreo

import java.net.URI

internal data class ChatWebLink(val start: Int, val end: Int, val destination: String)

private val webCandidate = Regex("""(?i)(?<![\p{L}\p{N}_@./:\-])(?:https?://|www\.)[^\s\p{Z}\p{C}<>"“”]+""")

internal fun chatWebLinks(text: String): List<ChatWebLink> = webCandidate.findAll(text).mapNotNull { match ->
    var value = match.value
    while (value.isNotEmpty()) {
        val tail = value.last()
        val excessClosing = when (tail) {
            ')' -> value.count { it == ')' } > value.count { it == '(' }
            ']' -> value.count { it == ']' } > value.count { it == '[' }
            '}' -> value.count { it == '}' } > value.count { it == '{' }
            else -> false
        }
        if (!excessClosing && tail !in ".,!?;:'’") break
        value = value.dropLast(1)
    }
    val destination = validateChatWebLink(value) ?: return@mapNotNull null
    ChatWebLink(match.range.first, match.range.first + value.length, destination)
}.toList()

internal fun validateChatWebLink(value: String): String? {
    if (value.isEmpty() || '\\' in value || value.any { it.isISOControl() || it.isWhitespace() }) return null
    val url = if (value.startsWith("www.", ignoreCase = true)) "https://$value" else value
    val parsed = runCatching { URI(url) }.getOrNull() ?: return null
    val host = parsed.host ?: return null
    if (parsed.scheme?.lowercase() !in setOf("http", "https") || parsed.rawUserInfo != null ||
        parsed.port !in -1..65535 || host.isBlank() ||
        value.startsWith("www.", ignoreCase = true) && host.trimEnd('.').count { it == '.' } < 2) return null
    return url
}
