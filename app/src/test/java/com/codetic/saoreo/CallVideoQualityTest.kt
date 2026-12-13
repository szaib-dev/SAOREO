package com.codetic.saoreo

import org.junit.Assert.assertEquals
import org.junit.Test

class CallVideoQualityTest {
    @Test fun qualityCanRecoverWhenTheSenderCeilingBoundsBandwidthProbes() {
        val quality = CallVideoQuality(CallQualityMode.AUTOMATIC, 1080)
        repeat(2) { quality.update(sample(85_800.0)) }
        assertEquals(CallVideoProfile(144, 5), quality.profile)
        repeat(40) { quality.update(sample(callVideoBitrateCap(quality.profile).toDouble())) }
        assertEquals(CallVideoProfile(1080, 30), quality.profile)
    }

    @Test fun actualCallLowUploadNeverCreatesTheTwentySecondBlankVideoLoop() {
        val quality = CallVideoQuality(CallQualityMode.AUTOMATIC, 1080)
        val actualEstimates = listOf(98_960.0, 79_000.0, 92_727.0, 99_917.0, 117_513.0,
            130_660.0, 66_493.0, 92_516.0, 135_990.0, 145_362.0, 105_962.0, 89_503.0, 62_199.0)
        repeat(120) { i ->
            val profile = quality.update(sample(actualEstimates[i % actualEstimates.size]).copy(
                audio = CallAudioFlow(loss = .137, jitterMs = 21.0)), i * 2_000L)
            org.junit.Assert.assertTrue("User-enabled video must stay enabled at the low-bandwidth envelope", profile.height > 0 && profile.fps > 0)
        }
        repeat(28) { quality.update(sample(6_000_000.0), 240_000 + it * 2_000L) }
        assertEquals(CallVideoProfile(1080, 30), quality.profile)
    }

    @Test fun normalStatsCallbackJitterDoesNotHalveQualityRecoverySpeed() {
        val quality = CallVideoQuality(CallQualityMode.AUTOMATIC, 1080)
        repeat(4) { quality.update(sample(5_000_000.0), it * 1_990L) }
        assertEquals(CallVideoProfile(1080, 15), quality.profile)
    }

    private val sampleTimes = java.util.IdentityHashMap<CallVideoQuality, Long>()
    private fun CallVideoQuality.update(stats: CallNetworkStats): CallVideoProfile {
        val time = (sampleTimes[this] ?: -2_000L) + 2_000L
        sampleTimes[this] = time
        return update(stats, time)
    }

    @Test fun fastAudioPollingDoesNotAccelerateVideoAdaptationOrPauseVideo() {
        val quality = CallVideoQuality(CallQualityMode.AUTOMATIC, 1080)
        quality.update(sample(100_000.0), 0)
        repeat(8) { quality.update(sample(100_000.0), (it + 1) * 200L) }
        assertEquals(CallVideoProfile(720, 18), quality.profile)
        quality.update(sample(5_000_000.0), 2_000)
        assertEquals(CallVideoProfile(720, 18), quality.profile)
        quality.update(sample(100_000.0), 4_000)
        quality.update(sample(100_000.0), 6_000)
        assertEquals(144, quality.profile.height)
        repeat(9) { quality.update(sample(100_000.0), 6_000 + (it + 1) * 200L) }
        assertEquals(144, quality.profile.height)
    }

    private fun sample(bps: Double?, loss: Double = 0.0, cpu: Boolean = false) =
        CallNetworkStats(90.0, loss, 55.0, bps, cpu, if (cpu) "cpu" else null, "")

    @Test fun fullHdLowersFrameRateBeforeResolutionAndRecovers() {
        val quality = CallVideoQuality(CallQualityMode.AUTOMATIC, 1080)
        repeat(12) { quality.update(sample(5_000_000.0)) }
        assertEquals(CallVideoProfile(1080, 30), quality.profile)
        repeat(2) { quality.update(sample(2_100_000.0)) }
        assertEquals(CallVideoProfile(1080, 24), quality.profile)
        repeat(2) { quality.update(sample(2_100_000.0)) }
        assertEquals(CallVideoProfile(1080, 15), quality.profile)
        repeat(2) { quality.update(sample(1_000_000.0)) }
        assertEquals(CallVideoProfile(720, 18), quality.profile)
        repeat(8) { quality.update(sample(5_000_000.0)) }
        assertEquals(CallVideoProfile(1080, 24), quality.profile)
    }

    @Test fun weakUploadDoesNotChangePartnersOutgoingProfile() {
        val weak = CallVideoQuality(CallQualityMode.FHD, 1080)
        val strong = CallVideoQuality(CallQualityMode.FHD, 1080)
        repeat(12) {
            weak.update(sample(450_000.0))
            strong.update(sample(6_000_000.0))
        }
        assertEquals(CallVideoProfile(480, 12), weak.profile)
        assertEquals(CallVideoProfile(1080, 30), strong.profile)
        repeat(2) { weak.update(sample(250_000.0)) }
        assertEquals(CallVideoProfile(360, 8), weak.profile)
        repeat(2) { weak.update(sample(100_000.0)) }
        assertEquals(CallVideoProfile(144, 5), weak.profile)
        repeat(4) { weak.update(sample(6_000_000.0, loss = .2)) }
        assertEquals(CallVideoProfile(144, 5), weak.profile)
        repeat(28) { weak.update(sample(6_000_000.0)) }
        assertEquals(CallVideoProfile(1080, 30), weak.profile)
        assertEquals(5_000_000, CallQualityMode.FHD.bitrateCap)
    }

    @Test fun sustainedHighLossAndRttDropTo360pEvenWithAnOptimisticBandwidthEstimate() {
        val quality = CallVideoQuality(CallQualityMode.AUTOMATIC, 1080)
        repeat(12) { quality.update(sample(5_000_000.0)) }
        val congested = sample(5_000_000.0, loss = .18).copy(rttMs = 500.0)
        repeat(2) { quality.update(congested) }
        assertEquals(CallVideoProfile(360, 8), quality.profile)
        repeat(3) { quality.update(sample(5_000_000.0)) }
        assertEquals(CallVideoProfile(360, 8), quality.profile)
        assertEquals(CallVideoProfile(480, 12), quality.update(sample(5_000_000.0)))
    }

    @Test fun alternatingSamplesDoNotCauseFlappingAndMissingEstimateDoesNotStrandVideo() {
        val quality = CallVideoQuality(CallQualityMode.AUTOMATIC, 1080)
        repeat(10) {
            quality.update(sample(100_000.0, .15))
            quality.update(sample(5_000_000.0))
        }
        assertEquals(CallVideoProfile(720, 18), quality.profile)
        repeat(2) { quality.update(sample(100_000.0)) }
        repeat(5) { quality.update(sample(null)) }
        assertEquals(CallVideoProfile(144, 5), quality.profile)
    }

    @Test fun cameraAndManualCeilingsAreRespectedAndCpuCanDegrade() {
        val limitedCamera = CallVideoQuality(CallQualityMode.FHD, 720)
        val manual = CallVideoQuality(CallQualityMode.SD, 1080)
        repeat(20) {
            limitedCamera.update(sample(6_000_000.0))
            manual.update(sample(6_000_000.0))
        }
        assertEquals(720, limitedCamera.profile.height)
        assertEquals(480, manual.profile.height)
        repeat(2) { manual.update(sample(null, cpu = true)) }
        assertEquals(360, manual.profile.height)
    }

    @Test fun automaticAndFixedQualityRespectEveryResolutionCeiling() {
        for (mode in CallQualityMode.entries) {
            val quality = CallVideoQuality(mode, 2160)
            repeat(28) { quality.update(sample(20_000_000.0)) }
            assertEquals(mode.maxHeight, quality.profile.height)
        }
        assertEquals(listOf(1080, 240, 360, 480, 720, 1080), CallQualityMode.entries.map { it.maxHeight })
    }

    @Test fun weakVideoStaysEnabledWithoutForcingAMinimumBitrate() {
        val quality = CallVideoQuality(CallQualityMode.FHD, 2160)
        repeat(2) { quality.update(sample(100_000.0)) }
        assertEquals(144, quality.profile.height)
        repeat(10) { quality.update(sample(100_000.0)) }
        assertEquals(CallVideoProfile(144, 5), quality.profile)
    }

    @Test fun captureSizeChangePreservesFeasibleAdaptiveTier() {
        val original = CallVideoQuality(CallQualityMode.FHD, 2160)
        repeat(20) { original.update(sample(7_500_000.0)) }
        assertEquals(CallVideoProfile(1080, 30), original.profile)
        assertEquals(CallVideoProfile(720, 18), CallVideoQuality(CallQualityMode.FHD, 720, original.profile).profile)
    }

    @Test fun staleFeedbackDoesNotStrandAVideoSenderInADisabledState() {
        val quality = CallVideoQuality(CallQualityMode.AUTOMATIC, 1080)
        val weak = sample(100_000.0, loss = .2).copy(rttMs = 600.0)
        repeat(2) { quality.update(weak) }
        repeat(20) { quality.update(weak.copy(audioImpaired = true)) }
        assertEquals(144, quality.profile.height)
        repeat(9) { quality.update(weak) }
        assertEquals(144, quality.profile.height)
        assertEquals(CallVideoProfile(144, 5), quality.update(weak.copy(rttMs = null)))
    }

    @Test fun weakVideoRecoversTo240pWhenCapacityPermits() {
        val quality = CallVideoQuality(CallQualityMode.AUTOMATIC, 1080)
        repeat(2) { quality.update(sample(100_000.0)) }
        assertEquals(144, quality.profile.height)
        repeat(4) { quality.update(sample(180_000.0)) }
        assertEquals(CallVideoProfile(240, 8), quality.profile)
    }
}
