package me.kavishdevar.librepods.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

class AudioDspMathTest {

    private val fiveBandFreqsMilliHz = intArrayOf(60_000, 230_000, 910_000, 3_600_000, 14_000_000)

    @Test
    fun map3Band_flatProducesZeroMillibels() {
        val levels = AudioDspMath.map3BandToDeviceBands(
            low = 50,
            mid = 50,
            high = 50,
            centerFreqsMilliHz = fiveBandFreqsMilliHz,
            minLevelMb = -1500,
            maxLevelMb = 1500
        )
        assertEquals(5, levels.size)
        levels.forEach { assertEquals(0.toShort(), it) }
    }

    @Test
    fun map3Band_bassBoostMapsLowBandsPositiveAndHighFlat() {
        val levels = AudioDspMath.map3BandToDeviceBands(
            low = 100,
            mid = 50,
            high = 50,
            centerFreqsMilliHz = fiveBandFreqsMilliHz,
            minLevelMb = -1500,
            maxLevelMb = 1500
        )
        assertEquals(1500.toShort(), levels[0]) // 60 Hz
        assertEquals(1500.toShort(), levels[1]) // 230 Hz
        assertTrue("910 Hz should be near mid (0..250 mB)", levels[2] in 0..250)
        assertEquals(0.toShort(), levels[3])    // 3.6 kHz
        assertEquals(0.toShort(), levels[4])    // 14 kHz
    }

    @Test
    fun map3Band_trebleCutMapsHighBandsNegative() {
        val levels = AudioDspMath.map3BandToDeviceBands(
            low = 50,
            mid = 50,
            high = 0,
            centerFreqsMilliHz = fiveBandFreqsMilliHz,
            minLevelMb = -1500,
            maxLevelMb = 1500
        )
        assertEquals(0.toShort(), levels[0])
        assertEquals(0.toShort(), levels[1])
        assertEquals(0.toShort(), levels[2])
        assertTrue("3.6 kHz should be strongly cut", levels[3] < -1200)
        assertEquals((-1500).toShort(), levels[4])
    }

    @Test
    fun rmsDb_silenceAndSineWave() {
        val silence = ShortArray(640) { 0 }
        assertEquals(-96f, AudioDspMath.computeRmsDb(silence, silence.size), 0.1f)

        val sine = ShortArray(640) { i ->
            (sin(2.0 * PI * 1000.0 * i / 16000.0) * 32767.0).roundToInt().toShort()
        }
        val db = AudioDspMath.computeRmsDb(sine, sine.size)
        assertEquals(-3.01f, db, 0.25f)

        val zcr = AudioDspMath.computeZeroCrossingRate(sine, sine.size)
        assertEquals(0.125f, zcr, 0.015f)
    }

    @Test
    fun voiceActivityTracker_triggersAfterConsecutiveFramesAndHoldsThenStops() {
        val tracker = VoiceActivityTracker(thresholdDb = -30f, holdMillis = 2000L, triggerFrames = 3)

        // Single transient click should NOT trigger
        assertEquals(VoiceEvent.NONE, tracker.processFrame(-15f, 0.10f, 100L))
        assertEquals(VoiceEvent.NONE, tracker.processFrame(-50f, 0.05f, 140L))
        assertFalse(tracker.isSpeaking)

        // Steady DC/wind hum (very low ZCR) should NOT trigger even if loud
        assertEquals(VoiceEvent.NONE, tracker.processFrame(-10f, 0.002f, 200L))
        assertEquals(VoiceEvent.NONE, tracker.processFrame(-10f, 0.002f, 240L))
        assertEquals(VoiceEvent.NONE, tracker.processFrame(-10f, 0.002f, 280L))
        assertFalse(tracker.isSpeaking)

        // 3 consecutive voice-like frames -> SPEAKING_STARTED
        assertEquals(VoiceEvent.NONE, tracker.processFrame(-22f, 0.10f, 500L))
        assertEquals(VoiceEvent.NONE, tracker.processFrame(-20f, 0.12f, 540L))
        assertEquals(VoiceEvent.SPEAKING_STARTED, tracker.processFrame(-18f, 0.11f, 580L))
        assertTrue(tracker.isSpeaking)

        // Short pause (1000ms < 2000ms hold) -> stays speaking
        assertEquals(VoiceEvent.NONE, tracker.processFrame(-60f, 0.02f, 1580L))
        assertTrue(tracker.isSpeaking)

        // Silence past holdMillis -> SPEAKING_STOPPED
        assertEquals(VoiceEvent.SPEAKING_STOPPED, tracker.processFrame(-60f, 0.02f, 2600L))
        assertFalse(tracker.isSpeaking)
    }

    @Test
    fun ambientProcessing_softClipsAndRemovesDcOffset() {
        val dcSamples = ShortArray(640) { 10000 }
        val state = AudioDspMath.HighPassState()
        AudioDspMath.processAmbientFrameInPlace(
            samples = dcSamples,
            count = dcSamples.size,
            gainLinear = 1.0f,
            highPassEnabled = true,
            filterState = state
        )
        // High-pass filter should drive steady DC near 0 by the end of the buffer
        assertTrue("Expected DC tail < 500, got ${dcSamples.last()}", kotlin.math.abs(dcSamples.last().toInt()) < 500)

        // Loud signal with 3x gain should stay cleanly within Short bounds (soft-clipped, no wrap)
        val loud = ShortArray(32) { 28000 }
        AudioDspMath.processAmbientFrameInPlace(
            samples = loud,
            count = loud.size,
            gainLinear = 3.0f,
            highPassEnabled = false,
            filterState = AudioDspMath.HighPassState()
        )
        loud.forEach { sample ->
            assertTrue("Expected positive soft-clipped sample, got $sample", sample > 25000)
        }
    }
}
