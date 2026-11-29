package com.codetic.saoreo

import org.junit.Assert.*
import org.junit.Test

class ChatWebLinksTest {
    @Test fun recognizesMultipleLinksWithSeparatorsAndBalancedParentheses() {
        val text = "See (https://example.com/A_(route)?id=42&mode=full#top), then www.example.org/path."
        val links = chatWebLinks(text)
        assertEquals(listOf("https://example.com/A_(route)?id=42&mode=full#top", "https://www.example.org/path"),
            links.map { it.destination })
        assertEquals("www.example.org/path", text.substring(links.last().start, links.last().end))
    }

    @Test fun onlyOffersValidWebDestinations() {
        for (value in listOf("javascript:alert(1)", "file:///etc/passwd", "intent://example.com", "content://media/1",
            "http://bad_host/", "https://trusted.example@elsewhere.example/", "https://example.com:70000/", "www.word",
            "https://example.com\\@elsewhere.test")) assertNull(value, validateChatWebLink(value))
        assertTrue(chatWebLinks("somewordwww.example.com https://) name@www.example.com").isEmpty())
        assertEquals("http://[::1]:8080/path", validateChatWebLink("http://[::1]:8080/path"))
    }
}
