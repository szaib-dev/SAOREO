package com.codetic.saoreo

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class ChatThemePersistenceTest {
    @Test fun legacyLimeMigratesAndThemeSelectionUpdatesAndPersists() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val prefName = "chat-theme-test-${UUID.randomUUID()}"
        val context = object : ContextWrapper(app) {
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences =
                app.getSharedPreferences(prefName, mode)
        }
        try {
            context.getSharedPreferences(prefName, Context.MODE_PRIVATE).edit()
                .putInt("bubble", 0xffc9ee65.toInt()).commit()
            val appearance = PairedAppearance(context)
            val vibrant = appearance.theme.value
            assertTrue(vibrant.isVibrant)
            assertEquals(0xff30492f.toInt(), vibrant.bubble)
            assertEquals(0xffc9e98d.toInt(), vibrant.accent)

            val alternate = vibrant.copy(mode = ChatMode.Light, bubble = 0xff94d9eb.toInt())
            appearance.applyTheme(alternate)
            assertEquals(alternate, appearance.theme.value)
            assertEquals(alternate, PairedAppearance(context).theme.value)

            appearance.applyTheme(vibrant)
            assertEquals(vibrant, appearance.theme.value)
            assertEquals(vibrant, PairedAppearance(context).theme.value)
        } finally {
            app.deleteSharedPreferences(prefName)
        }
    }
}
