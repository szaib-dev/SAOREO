package com.codetic.saoreo

import android.media.AudioManager
import android.media.ToneGenerator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.delay

@Composable
internal fun CallFeedbackTone(outgoing: Boolean, ringing: Boolean, silent: Boolean, reconnecting: Boolean) {
    val tone = when {
        outgoing && !silent && ringing -> ToneGenerator.TONE_SUP_RINGTONE
        outgoing && !silent -> ToneGenerator.TONE_PROP_BEEP
        reconnecting -> ToneGenerator.TONE_PROP_BEEP2
        else -> return
    }
    LaunchedEffect(tone) {
        val generator = runCatching { ToneGenerator(AudioManager.STREAM_VOICE_CALL, 36) }.getOrNull()
            ?: return@LaunchedEffect
        try {
            while (true) {
                generator.startTone(tone, if (ringing) 1200 else 280)
                delay(if (ringing) 3200 else 2100)
            }
        } finally {
            generator.stopTone()
            generator.release()
        }
    }
}
