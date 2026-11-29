package com.codetic.saoreo

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.net.URI

@RunWith(AndroidJUnit4::class)
class MediaProxyAuthenticationTest {
    @Test fun proxyCredentialsAreEphemeralAndRedacted() {
        MediaProxy().use { first ->
            MediaProxy().use { second ->
                val a = URI(first.url).userInfo
                val b = URI(second.url).userInfo
                assertTrue(a.startsWith("saoreo:"))
                assertNotEquals(a, b)
                assertFalse(first.redact(first.url).contains(a))
            }
        }
    }
}
