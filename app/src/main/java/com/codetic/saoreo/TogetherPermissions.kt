package com.codetic.saoreo

import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

internal enum class TogetherPermission(val title: String, val actionLabel: String, val detail: String) {
    NOTIFICATIONS("Notifications", "Open notification settings", "Allow SAOREO to show incoming audio and video calls."),
    CALL_CHANNEL("Incoming call notifications", "Open call notification settings", "Enable the Together calls and invites channel."),
    FULL_SCREEN("Full-screen alerts", "Open full-screen alert settings", "Allow the incoming call screen to appear when your phone is locked.");

    fun settingsIntent(context: Context): Intent = when (this) {
        NOTIFICATIONS -> Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        CALL_CHANNEL -> Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            .putExtra(Settings.EXTRA_CHANNEL_ID, TogetherIncomingNotifications.RING_CHANNEL)
        FULL_SCREEN -> Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, packageUri(context))
    }

    fun openSettings(context: Context): Boolean {
        val fallback = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri(context))
        for (intent in listOf(settingsIntent(context), fallback)) {
            try {
                context.startActivity(intent)
                return true
            } catch (_: ActivityNotFoundException) {
                // Some Android builds only expose the application details page.
            } catch (_: SecurityException) {
                // Fall back to the application's settings page.
            }
        }
        return false
    }

    private fun packageUri(context: Context): Uri = Uri.fromParts("package", context.packageName, null)
}

internal fun missingTogetherPermissions(context: Context): List<TogetherPermission> {
    val notifications = context.getSystemService(NotificationManager::class.java)
    return buildList {
        if (!notifications.areNotificationsEnabled()) add(TogetherPermission.NOTIFICATIONS)
        else if (notifications.getNotificationChannel(TogetherIncomingNotifications.RING_CHANNEL)?.importance ==
            NotificationManager.IMPORTANCE_NONE) add(TogetherPermission.CALL_CHANNEL)
        if (Build.VERSION.SDK_INT >= 34 && !notifications.canUseFullScreenIntent()) add(TogetherPermission.FULL_SCREEN)
    }
}

@Composable
internal fun TogetherPermissionsScreen(
    missing: List<TogetherPermission>,
    error: Boolean,
    openSettings: (TogetherPermission) -> Unit,
    close: () -> Unit,
) {
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Column(Modifier.widthIn(max = 440.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("Set up Together", style = MaterialTheme.typography.headlineMedium)
            Text("Enable the permissions below to open Together. Return here after changing them in Settings.",
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            for (permission in missing) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(permission.title, style = MaterialTheme.typography.titleMedium)
                    Text(permission.detail, style = MaterialTheme.typography.bodyMedium)
                    Button(onClick = { openSettings(permission) }) { Text(permission.actionLabel) }
                }
            }
            if (error) Text("Open SAOREO’s app settings to change these permissions.", color = MaterialTheme.colorScheme.error)
            TextButton(onClick = close) { Text("Back") }
        }
    }
}
