package com.codetic.saoreo

import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.assertIsDisplayed
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class CallDiagnosticReportsUiTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun savedReportOpensAndCopiesAfterTheCallHasEnded() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val text = "Route: TURN relay\nCall ended. Diagnostic checkpoint retained."
        val archive = CallDiagnosticReports.get(app)
        archive.save(SavedCallReport("ui-${java.util.UUID.randomUUID()}", System.currentTimeMillis(), System.currentTimeMillis(), text))
        compose.activity.setContent { MaterialTheme {
            var show by remember { mutableStateOf(false) }
            TogetherHome(null, false, null, 0, null, emptyList(), false,
                back = {}, openSearch = {}, openChat = {}, openCalls = {}, openActivities = {},
                openProfile = {}, openPairing = {}, audioCall = {}, videoCall = {}, openCallReports = { show = true })
            if (show) SavedCallReportsSheet { show = false }
        } }
        compose.onNodeWithContentDescription("Saved call reports").performClick()
        compose.onAllNodesWithText("Open report").onFirst().performClick()
        compose.onNodeWithText("Share TXT").assertIsDisplayed()
        compose.onNodeWithText("Copy report").performClick()
        compose.runOnIdle {
            assertEquals(text, app.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString())
        }
    }
}
