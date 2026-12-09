package com.codetic.saoreo

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.unit.sp

private val chatBullet = Regex("""^\s*[-+*•]\s+""")
private val chatNumber = Regex("""^\s*\d+[.)]\s+""")
private val chatHeading = Regex("""^\s*#{1,6}\s+""")
private val chatBold = Regex("""\*\*(?=\S)(.+?)(?<=\S)\*\*|(?<![\w*])\*(?=\S)([^*]+?)(?<=\S)\*(?!\*)""")

internal fun formatChatBody(body: String): AnnotatedString = buildAnnotatedString {
    val lines = body.lines()
    lines.forEachIndexed { index, raw ->
        val bullet = chatBullet.find(raw)
        val numbered = chatNumber.containsMatchIn(raw)
        val heading = chatHeading.find(raw)
        val section = numbered && lines.asSequence().drop(index + 1).firstOrNull { it.isNotBlank() }
            ?.let(chatBullet::containsMatchIn) == true
        val start = length
        val text = when {
            bullet != null -> "• " + raw.substring(bullet.range.last + 1)
            heading != null -> raw.substring(heading.range.last + 1)
            else -> raw
        }
        var position = 0
        for (marker in chatBold.findAll(text)) {
            append(text.substring(position, marker.range.first))
            val emphasis = length
            append((marker.groups[1] ?: marker.groups[2])?.value.orEmpty())
            addStyle(SpanStyle(fontWeight = FontWeight.Bold), emphasis, length)
            position = marker.range.last + 1
        }
        append(text.substring(position))
        if ((heading != null || section) && length > start)
            addStyle(SpanStyle(fontWeight = FontWeight.SemiBold), start, length)
        if (index != lines.lastIndex) append('\n')
        if ((bullet != null || numbered && !section) && length > start) {
            addStyle(ParagraphStyle(textIndent = TextIndent(restLine = if (numbered) 26.sp else 16.sp)),
                start, length)
        }
    }
}
