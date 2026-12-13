package me.kavishdevar.librepods.audio

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Pure Kotlin DSP & audio-math utilities for:
 * - Mapping LibrePods 3-band EQ (low/mid/high in 0..100) to Android multi-band Equalizer hardware bands.
 * - Voice Activity Detection (RMS dBFS + zero-crossing rate + hysteresis) for Software Conversation Awareness.
 * - Soft-clipped gain & simple 1-pole high-pass filtering for Live Listen / Ambient Sound.
 */
object AudioDspMath {

    /**
     * Maps 3-band UI values (0..100, where 50 = 0 dB flat) onto an arbitrary array of Android
     * Equalizer band center frequencies (in milliHertz, as returned by Equalizer.getCenterFreq).
     */
    fun map3BandToDeviceBands(
        low: Int,
        mid: Int,
        high: Int,
        centerFreqsMilliHz: IntArray,
        minLevelMb: Short,
        maxLevelMb: Short
    ): ShortArray {
        if (centerFreqsMilliHz.isEmpty()) return ShortArray(0)
        val clampedLow = low.coerceIn(0, 100)
        val clampedMid = mid.coerceIn(0, 100)
        val clampedHigh = high.coerceIn(0, 100)

        val logLowRef = ln(250.0)
        val logMidRef = ln(1000.0)
        val logHighRef = ln(4000.0)

        return ShortArray(centerFreqsMilliHz.size) { index ->
            val hz = (centerFreqsMilliHz[index] / 1000.0).coerceAtLeast(20.0)
            val logHz = ln(hz)
            val uiValue: Double = when {
                logHz <= logLowRef -> clampedLow.toDouble()
                logHz < logMidRef -> {
                    val t = (logHz - logLowRef) / (logMidRef - logLowRef)
                    clampedLow + (clampedMid - clampedLow) * t
                }
                logHz < logHighRef -> {
                    val t = (logHz - logMidRef) / (logHighRef - logMidRef)
                    clampedMid + (clampedHigh - clampedMid) * t
                }
                else -> clampedHigh.toDouble()
            }
            uiValueToMillibels(uiValue, minLevelMb, maxLevelMb)
        }
    }

    /**
     * Converts a 0..100 UI slider value (50 = 0 mB) to millibels clamped to [minLevelMb, maxLevelMb].
     */
    fun uiValueToMillibels(uiValue: Double, minLevelMb: Short, maxLevelMb: Short): Short {
        val clamped = uiValue.coerceIn(0.0, 100.0)
        val mb = if (clamped >= 50.0) {
            ((clamped - 50.0) / 50.0) * maxLevelMb.toDouble()
        } else {
            ((50.0 - clamped) / 50.0) * minLevelMb.toDouble()
        }
        return mb.roundToInt()
            .coerceIn(minLevelMb.toInt(), maxLevelMb.toInt())
            .toShort()
    }

    /**
     * Computes RMS level in dBFS (-96.0 to 0.0) for 16-bit PCM samples.
     */
    fun computeRmsDb(samples: ShortArray, count: Int): Float {
        val n = count.coerceIn(0, samples.size)
        if (n == 0) return -96f
        var sumSq = 0.0
        for (i in 0 until n) {
            val normalized = samples[i] / 32768.0
            sumSq += normalized * normalized
        }
        val rms = sqrt(sumSq / n)
        if (rms <= 1e-5) return -96f
        return (20.0 * log10(rms)).toFloat().coerceIn(-96f, 0f)
    }

    /**
     * Computes normalized zero-crossing rate in [0.0, 1.0].
     * At 16 kHz sample rate, voiced human speech typically falls in ~0.015..0.35,
     * while DC hum / low-frequency wind rumble is <0.01 and pure white hiss is >0.45.
     */
    fun computeZeroCrossingRate(samples: ShortArray, count: Int): Float {
        val n = count.coerceIn(0, samples.size)
        if (n < 2) return 0f
        var crossings = 0
        var prev = samples[0].toInt()
        for (i in 1 until n) {
            val cur = samples[i].toInt()
            if ((prev >= 0 && cur < 0) || (prev < 0 && cur >= 0)) {
                crossings++
            }
            prev = cur
        }
        return crossings.toFloat() / (n - 1).toFloat()
    }

    /**
     * Maps user sensitivity percentage (0..100) to voice detection threshold in dBFS.
     * - 0% (low sensitivity / loud room) -> -20 dB
     * - 50% (default) -> -31 dB
     * - 100% (high sensitivity / quiet room) -> -42 dB
     */
    fun sensitivityToThresholdDb(sensitivityPercent: Int): Float {
        val s = sensitivityPercent.coerceIn(0, 100) / 100f
        return -20f - (22f * s)
    }

    /**
     * Maps ambient gain percentage (0..100) to linear gain [0.6x .. 3.2x].
     */
    fun ambientGainPercentToLinear(percent: Int): Float {
        val p = percent.coerceIn(0, 100) / 100f
        return 0.6f + (2.6f * p)
    }

    /**
     * Applies optional 1-pole high-pass filter (cuts low wind/rumble ~160 Hz at 16 kHz)
     * and soft-clipped gain in place so Live Listen stays clear and avoids harsh digital clipping.
     */
    fun processAmbientFrameInPlace(
        samples: ShortArray,
        count: Int,
        gainLinear: Float,
        highPassEnabled: Boolean,
        filterState: HighPassState
    ) {
        val n = count.coerceIn(0, samples.size)
        val alpha = 0.935f
        var prevIn = filterState.prevIn
        var prevOut = filterState.prevOut

        for (i in 0 until n) {
            val x = samples[i] / 32768f
            val filtered = if (highPassEnabled) {
                val y = alpha * (prevOut + x - prevIn)
                prevIn = x
                prevOut = y
                y
            } else {
                x
            }
            val boosted = filtered * gainLinear
            val softClipped = if (abs(boosted) > 0.75f) {
                tanh(boosted.toDouble()).toFloat()
            } else {
                boosted
            }
            samples[i] = (softClipped * 32767f)
                .roundToInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
        }

        filterState.prevIn = prevIn
        filterState.prevOut = prevOut
    }

    data class HighPassState(
        var prevIn: Float = 0f,
        var prevOut: Float = 0f
    )
}

enum class VoiceEvent {
    NONE,
    SPEAKING_STARTED,
    SPEAKING_STOPPED
}

/**
 * Pure Kotlin Voice Activity Detector with frame confirmation & hold timer.
 */
class VoiceActivityTracker(
    var thresholdDb: Float = -31f,
    private val holdMillis: Long = 2800L,
    private val triggerFrames: Int = 3
) {
    private var consecutiveVoiceFrames = 0
    private var lastVoiceTimestampMs = 0L
    var isSpeaking: Boolean = false
        private set

    fun reset() {
        consecutiveVoiceFrames = 0
        lastVoiceTimestampMs = 0L
        isSpeaking = false
    }

    fun processFrame(rmsDb: Float, zeroCrossingRate: Float, nowMs: Long): VoiceEvent {
        val looksLikeSpeech = rmsDb >= thresholdDb &&
            zeroCrossingRate in 0.012f..0.42f

        if (looksLikeSpeech) {
            consecutiveVoiceFrames++
            lastVoiceTimestampMs = nowMs
            if (!isSpeaking && consecutiveVoiceFrames >= triggerFrames) {
                isSpeaking = true
                return VoiceEvent.SPEAKING_STARTED
            }
        } else {
            consecutiveVoiceFrames = 0
            if (isSpeaking && (nowMs - lastVoiceTimestampMs) >= holdMillis) {
                isSpeaking = false
                return VoiceEvent.SPEAKING_STOPPED
            }
        }
        return VoiceEvent.NONE
    }
}
