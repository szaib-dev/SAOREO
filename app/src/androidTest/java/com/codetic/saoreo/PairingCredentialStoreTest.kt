package com.codetic.saoreo

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import android.content.Context
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PairingCredentialStoreTest {
    @Test fun gameTicketCanBeProtectedAndRestored() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = PairingCredentialStore(context.getSharedPreferences("credential-migration-test", 0))
        val ticket = "test-room-ticket"
        val protected = store.protectGameTicket(ticket)
        assertNotEquals(ticket, protected)
        assertEquals(ticket, store.openGameTicket(protected))
    }

    @Test fun existingCredentialSurvivesMigrationAndReload() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val preferences = context.getSharedPreferences("credential-migration-test", 0)
        val server = "https://example.invalid"
        val existing = newCallPairingSecret()
        preferences.edit().clear().putString("credential:$server", existing).commit()
        try {
            assertEquals(existing, PairingCredentialStore(preferences).token(server))
            assertFalse(preferences.contains("credential:$server"))
            assertNotEquals(existing, preferences.getString("protected:credential:$server", null))
            assertEquals(existing, PairingCredentialStore(preferences).token(server))
        } finally {
            preferences.edit().clear().commit()
        }
    }
}
