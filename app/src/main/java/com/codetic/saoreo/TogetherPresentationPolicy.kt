package com.codetic.saoreo

internal fun partnerIsAway(activity: String, legacyBackground: Boolean): Boolean =
    if (activity.isEmpty()) legacyBackground else activity == "background"

internal fun presentPartnerActivity(connected: Boolean, background: Boolean): Boolean =
    connected && background

internal fun vanishPullProgress(progress: Float, unconsumedY: Float, threshold: Float): Float =
    (progress - unconsumedY / threshold).coerceIn(0f, 1f)
