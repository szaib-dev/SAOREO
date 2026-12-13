package com.codetic.saoreo

import android.os.Build
import android.os.SystemClock
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CallPreparationLifecycleTest {
    @Test fun ringingPreparesAndCancellationCleansUpWithoutAnActivity() = runBlocking<Unit> {
        // The fixture replaces app pairing state, so never run it on someone's paired phone.
        assumeTrue(Build.FINGERPRINT.contains("generic") || Build.MODEL.contains("sdk", ignoreCase = true))
        val app = ApplicationProvider.getApplicationContext<SaoreoApp>()
        val pairing = app.pairing
        @Suppress("UNCHECKED_CAST")
        val source = TogetherPairing::class.java.getDeclaredField("mutable").apply { isAccessible = true }
            .get(pairing) as MutableStateFlow<PairState>
        val before = source.value
        val prefs = app.getSharedPreferences("together-pairing", 0)
        val previousServer = prefs.getString("server", null)
        val store = ViewModelStore()
        lateinit var session: TogetherSession
        try {
            withContext(Dispatchers.Main) {
                source.value = PairState()
                prefs.edit().putString("server", "https://127.0.0.1:1").commit()
                session = TogetherSession(app)
                store.put("preparation", session)
                val ticket = JSONObject().put("room", "test-room").put("member", "test-member")
                    .put("token", "test-token").put("invite", "test-invite")
                source.value = PairState(ring = PairRing("1234567890abcdef", PairKind.VIDEO, true,
                    SystemClock.elapsedRealtime() + 30_000, false, warmTicket = ticket))
            }
            withTimeout(10_000) { session.state.first { it.warmingCall } }
            withContext(Dispatchers.Main) {
                assertFalse(session.requestCallStartup())
                val call = session.callController.state.value
                assertFalse(call.active)
                assertFalse(call.camera)
                assertFalse(call.mic)
                assertFalse(call.localVideo!!.enabled())
                source.value = PairState() // Declined/cancelled with no screen to perform cleanup.
            }
            withTimeout(10_000) { session.state.first { it.room.isEmpty() } }
            assertFalse(session.callController.state.value.active)
        } finally {
            withContext(Dispatchers.Main) {
                source.value = PairState()
                store.clear()
                prefs.edit().apply {
                    if (previousServer == null) remove("server") else putString("server", previousServer)
                }.commit()
                source.value = before
            }
        }
    }
}
