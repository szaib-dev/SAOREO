package com.codetic.saoreo

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test

class CallDiagnosticReportsTest {
    @Test fun endingACallArchivesItsEventsWithoutAnyPartnerOrServerChange() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<SaoreoApp>()
        val archive = CallDiagnosticReports.get(app)
        val before = archive.reports.value.map { it.id }.toSet()
        withContext(Dispatchers.Main) {
            val session = TogetherSession(app)
            val call = session.callController
            try {
                call.start(camera = false, microphoneEnabled = false)
                call.stop()
            } finally { call.close(); session.leave() }
        }
        archive.awaitSaved()
        val report = CallDiagnosticReports.reopenForTest(app).reports.value.first { it.id !in before }
        assertNotNull(report.endedAt)
        assertTrue(report.text.contains("CALL_STARTED"))
        assertTrue(report.text.contains("LOCAL_CALL_END"))
        assertTrue(report.text.contains("No audio, video, chat content or credentials included"))
    }

    @Test fun onlyTheReportExportDirectoryIsSharedThroughTheProvider() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val directory = java.io.File(app.cacheDir, "call-report-exports").apply { mkdirs() }
        val file = java.io.File(directory, "report-${java.util.UUID.randomUUID()}.txt")
        try {
            file.writeText("Route: TURN relay\nRTT: 400ms")
            val uri = androidx.core.content.FileProvider.getUriForFile(app, app.packageName + ".transcripts", file)
            val text = app.contentResolver.openInputStream(uri)!!.bufferedReader().use { it.readText() }
            assertEquals(file.readText(), text)
            assertTrue(uri.toString().contains("call-reports"))
        } finally { file.delete() }
    }

    @Test fun interruptedAndEndedReportsSurviveReopeningAndAnotherCall() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val key = "diagnostic-report-test-${java.util.UUID.randomUUID()}"
        val prefs = app.getSharedPreferences(key, Context.MODE_PRIVATE)
        val context = object : ContextWrapper(app) {
            override fun getSharedPreferences(name: String, mode: Int) = prefs
        }
        val store = CallDiagnosticReports.reopenForTest(context)
        try {
            store.save(SavedCallReport("interrupted", 100, null, "Route: TURN relay\nPacket loss before interruption"))
            store.awaitSaved()
            val restored = CallDiagnosticReports.reopenForTest(context)
            assertEquals("interrupted", restored.reports.value.single().id)
            assertNull(restored.reports.value.single().endedAt)
            restored.save(SavedCallReport("next", 200, 300, "Route: Direct P2P\nLOCAL_CALL_END"))
            restored.awaitSaved()
            val final = CallDiagnosticReports.reopenForTest(context).reports.value
            assertEquals(listOf("next", "interrupted"), final.map { it.id })
            assertTrue(final.last().text.contains("Packet loss before interruption"))
            assertEquals(300L, final.first().endedAt)
            repeat(10) { restored.save(SavedCallReport("extra-$it", 400L + it, 500L + it, "Safe diagnostic metrics")) }
            restored.awaitSaved()
            assertEquals(6, CallDiagnosticReports.reopenForTest(context).reports.value.size)
        } finally { prefs.edit().clear().commit() }
    }
}
