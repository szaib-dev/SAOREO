package com.codetic.saoreo

import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class TogetherResponseLimitsTest {
    @Test fun responseWithinLimitIsPreserved() {
        "{}".toResponseBody().use { assertEquals("{}", it.readTogetherText(2)) }
    }

    @Test fun oversizedResponseIsRejected() {
        "{}".toResponseBody().use {
            assertThrows(IOException::class.java) { it.readTogetherText(1) }
        }
    }
}
