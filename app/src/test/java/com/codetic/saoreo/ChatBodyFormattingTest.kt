package com.codetic.saoreo

import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import org.junit.Assert.*
import org.junit.Test

class ChatBodyFormattingTest {
    @Test fun formatsHeadingsBulletsAndBoldWithoutChangingLineBreaks() {
        val formatted = formatChatBody("1. Stickers\n\n- Keep **full alpha**\n- Show *bold* here")
        assertEquals("1. Stickers\n\n• Keep full alpha\n• Show bold here", formatted.text)
        assertTrue(formatted.spanStyles.any { it.item.fontWeight == FontWeight.SemiBold &&
            formatted.text.substring(it.start, it.end) == "1. Stickers" })
        assertEquals(listOf("full alpha", "bold"), formatted.spanStyles
            .filter { it.item.fontWeight == FontWeight.Bold }.map { formatted.text.substring(it.start, it.end) })
        assertEquals(listOf(16.sp, 16.sp), formatted.paragraphStyles.map { it.item.textIndent?.restLine })
    }

    @Test fun lavenderDarkIsTheDefaultChatTheme() {
        val theme = ChatThemeOption()
        assertEquals(ChatMode.Dark, theme.mode)
        assertEquals(0xffd5bbff.toInt(), theme.bubble)
    }
}
