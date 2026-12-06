package com.codetic.saoreo

import android.content.Context
import android.provider.Settings
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class TogetherPermissionsTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun missingAccessPageShowsTheRelevantSettingsActions() {
        val clicked = mutableListOf<TogetherPermission>()
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                MaterialTheme {
                    TogetherPermissionsScreen(
                        listOf(TogetherPermission.NOTIFICATIONS, TogetherPermission.FULL_SCREEN),
                        false, { clicked.add(it) }, {},
                    )
                }
            }
        }
        compose.onNodeWithText("Set up Together").assertIsDisplayed()
        compose.onNodeWithText("Open notification settings").performClick()
        compose.onNodeWithText("Open full-screen alert settings").performClick()
        compose.runOnIdle {
            assertEquals(listOf(TogetherPermission.NOTIFICATIONS, TogetherPermission.FULL_SCREEN), clicked)
        }
    }

    @Test fun settingsActionsTargetThisAppAndTheIncomingCallChannel() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val notifications = TogetherPermission.NOTIFICATIONS.settingsIntent(context)
        assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, notifications.action)
        assertEquals(context.packageName, notifications.getStringExtra(Settings.EXTRA_APP_PACKAGE))
        val channel = TogetherPermission.CALL_CHANNEL.settingsIntent(context)
        assertEquals(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS, channel.action)
        assertEquals(TogetherIncomingNotifications.RING_CHANNEL, channel.getStringExtra(Settings.EXTRA_CHANNEL_ID))
        val fullScreen = TogetherPermission.FULL_SCREEN.settingsIntent(context)
        assertEquals(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, fullScreen.action)
        assertEquals(context.packageName, fullScreen.data?.schemeSpecificPart)
    }
}
