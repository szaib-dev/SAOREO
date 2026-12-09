package com.codetic.saoreo

import android.app.NotificationManager
import android.content.Context
import android.media.AudioManager
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.VibratorManager

internal object TogetherVibration {
    val incomingPattern get() = longArrayOf(0, 340, 150, 340, 1370)

    fun inVibrateMode(context: Context): Boolean =
        context.getSystemService(AudioManager::class.java).ringerMode == AudioManager.RINGER_MODE_VIBRATE

    fun allowed(context: Context): Boolean = inVibrateMode(context) &&
        context.getSystemService(NotificationManager::class.java).currentInterruptionFilter ==
        NotificationManager.INTERRUPTION_FILTER_ALL

    fun recordingUsesHaptics(context: Context): Boolean =
        context.getSystemService(AudioManager::class.java).ringerMode != AudioManager.RINGER_MODE_NORMAL

    fun recordingStarted(context: Context) {
        vibrate(context, VibrationEffect.createOneShot(22, 110), VibrationAttributes.USAGE_TOUCH, recording = true)
    }

    fun recordingReleased(context: Context) {
        if (recordingUsesHaptics(context))
            vibrate(context, VibrationEffect.createOneShot(14, 90), VibrationAttributes.USAGE_TOUCH, recording = true)
    }

    fun callEnded(context: Context) {
        vibrate(context, VibrationEffect.createWaveform(longArrayOf(0, 75, 85, 40), -1),
            VibrationAttributes.USAGE_COMMUNICATION_REQUEST)
    }

    fun incoming(context: Context): (() -> Unit)? =
        vibrate(context, VibrationEffect.createWaveform(incomingPattern, 0), VibrationAttributes.USAGE_RINGTONE)

    private fun vibrate(context: Context, effect: VibrationEffect, usage: Int, recording: Boolean = false): (() -> Unit)? {
        if (!recording && !allowed(context)) return null
        val vibrator = context.getSystemService(VibratorManager::class.java).defaultVibrator
        if (!vibrator.hasVibrator()) return null
        val attributes = VibrationAttributes.Builder().setUsage(usage).build()
        if (runCatching { vibrator.vibrate(effect, attributes) }.isFailure) return null
        return { vibrator.cancel() }
    }
}
