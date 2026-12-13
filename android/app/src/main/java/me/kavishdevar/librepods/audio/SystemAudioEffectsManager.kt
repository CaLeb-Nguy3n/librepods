package me.kavishdevar.librepods.audio

import android.content.Context
import android.content.SharedPreferences
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.util.Log
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import me.kavishdevar.librepods.protocol.ProtocolDebugBus
import me.kavishdevar.librepods.protocol.ProtocolLogLevel

enum class EqPreset(
    val id: String,
    val label: String,
    val low: Int,
    val mid: Int,
    val high: Int,
    val bassBoostPercent: Int
) {
    FLAT("flat", "Flat", 50, 50, 50, 0),
    BASS_BOOST("bass", "Bass Boost", 80, 52, 55, 45),
    VOCAL("vocal", "Vocal", 42, 74, 62, 0),
    TREBLE("treble", "Treble", 46, 54, 82, 0),
    CINEMA("cinema", "Cinema", 72, 60, 70, 30),
    CUSTOM("custom", "Custom", 50, 50, 50, 0);

    companion object {
        fun fromId(id: String?): EqPreset =
            entries.firstOrNull { it.id == id } ?: CUSTOM
    }
}

data class SystemAudioEffectsState(
    val eqEnabled: Boolean = false,
    val low: Int = 50,
    val mid: Int = 50,
    val high: Int = 50,
    val bassBoostPercent: Int = 0, // 0..100 -> 0..1000 BassBoost strength
    val loudnessPercent: Int = 0,  // 0..100 -> 0..1200 mB (+12 dB)
    val preset: EqPreset = EqPreset.FLAT,
    val equalizerAttached: Boolean = false,
    val bassBoostAttached: Boolean = false,
    val loudnessAttached: Boolean = false,
    val bandCount: Int = 0,
    val lastError: String? = null
)

/**
 * Applies real system-wide Android AudioFX (Equalizer, BassBoost, LoudnessEnhancer)
 * onto the global output mix (audioSessionId = 0) so Non-Root & Rep earbuds get genuine
 * EQ, bass boost, and loudness control across Spotify, YouTube, TikTok, etc.
 */
class SystemAudioEffectsManager(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private var equalizer: Equalizer? = null
    private var bassBoost: BassBoost? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null
    private var bandCenterFreqs: IntArray = IntArray(0)
    private var minLevelMb: Short = -1500
    private var maxLevelMb: Short = 1500

    private val _state = MutableStateFlow(loadSavedState())
    val state: StateFlow<SystemAudioEffectsState> = _state.asStateFlow()

    @Synchronized
    fun applySavedIfEnabled() {
        val current = _state.value
        if (current.eqEnabled || current.bassBoostPercent > 0 || current.loudnessPercent > 0) {
            applyCurrentState()
        }
    }

    @Synchronized
    fun setEqEnabled(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_EQ_ENABLED, enabled) }
        _state.update { it.copy(eqEnabled = enabled) }
        applyCurrentState()
    }

    @Synchronized
    fun set3BandEq(low: Int, mid: Int, high: Int, preset: EqPreset = EqPreset.CUSTOM) {
        val cLow = low.coerceIn(0, 100)
        val cMid = mid.coerceIn(0, 100)
        val cHigh = high.coerceIn(0, 100)
        prefs.edit {
            putInt(KEY_EQ_LOW, cLow)
            putInt(KEY_EQ_MID, cMid)
            putInt(KEY_EQ_HIGH, cHigh)
            putString(KEY_EQ_PRESET, preset.id)
        }
        _state.update {
            it.copy(
                low = cLow,
                mid = cMid,
                high = cHigh,
                preset = preset
            )
        }
        applyCurrentState()
    }

    @Synchronized
    fun applyPreset(preset: EqPreset) {
        if (preset == EqPreset.CUSTOM) {
            prefs.edit { putString(KEY_EQ_PRESET, preset.id) }
            _state.update { it.copy(preset = preset) }
            return
        }
        val enableEq = preset != EqPreset.FLAT || _state.value.eqEnabled
        prefs.edit {
            putBoolean(KEY_EQ_ENABLED, enableEq)
            putInt(KEY_EQ_LOW, preset.low)
            putInt(KEY_EQ_MID, preset.mid)
            putInt(KEY_EQ_HIGH, preset.high)
            putInt(KEY_BASS_BOOST, preset.bassBoostPercent)
            putString(KEY_EQ_PRESET, preset.id)
        }
        _state.update {
            it.copy(
                eqEnabled = enableEq,
                low = preset.low,
                mid = preset.mid,
                high = preset.high,
                bassBoostPercent = preset.bassBoostPercent,
                preset = preset
            )
        }
        applyCurrentState()
    }

    @Synchronized
    fun setBassBoostPercent(percent: Int) {
        val clamped = percent.coerceIn(0, 100)
        prefs.edit { putInt(KEY_BASS_BOOST, clamped) }
        _state.update { it.copy(bassBoostPercent = clamped) }
        applyCurrentState()
    }

    @Synchronized
    fun setLoudnessPercent(percent: Int) {
        val clamped = percent.coerceIn(0, 100)
        prefs.edit { putInt(KEY_LOUDNESS, clamped) }
        _state.update { it.copy(loudnessPercent = clamped) }
        applyCurrentState()
    }

    @Synchronized
    fun resetAll() {
        prefs.edit {
            putInt(KEY_EQ_LOW, 50)
            putInt(KEY_EQ_MID, 50)
            putInt(KEY_EQ_HIGH, 50)
            putInt(KEY_BASS_BOOST, 0)
            putInt(KEY_LOUDNESS, 0)
            putString(KEY_EQ_PRESET, EqPreset.FLAT.id)
        }
        _state.update {
            it.copy(
                low = 50,
                mid = 50,
                high = 50,
                bassBoostPercent = 0,
                loudnessPercent = 0,
                preset = EqPreset.FLAT
            )
        }
        applyCurrentState()
    }

    @Synchronized
    private fun applyCurrentState() {
        val s = _state.value
        val needAnyEffect = s.eqEnabled || s.bassBoostPercent > 0 || s.loudnessPercent > 0
        if (!needAnyEffect) {
            disableEffectsWithoutReleasing()
            return
        }

        var lastErr: String? = null

        // 1. Equalizer
        try {
            if (equalizer == null && s.eqEnabled) {
                val eq = Equalizer(0, 0)
                val numBands = eq.numberOfBands.toInt().coerceAtLeast(0)
                val range = eq.bandLevelRange
                if (range != null && range.size >= 2) {
                    minLevelMb = range[0]
                    maxLevelMb = range[1]
                }
                bandCenterFreqs = IntArray(numBands) { band ->
                    eq.getCenterFreq(band.toShort())
                }
                equalizer = eq
                ProtocolDebugBus.log(
                    "AudioFX",
                    "Attached system Equalizer ($numBands bands, ${minLevelMb}..${maxLevelMb} mB)"
                )
            }
            equalizer?.let { eq ->
                eq.enabled = s.eqEnabled
                if (s.eqEnabled && bandCenterFreqs.isNotEmpty()) {
                    val levels = AudioDspMath.map3BandToDeviceBands(
                        low = s.low,
                        mid = s.mid,
                        high = s.high,
                        centerFreqsMilliHz = bandCenterFreqs,
                        minLevelMb = minLevelMb,
                        maxLevelMb = maxLevelMb
                    )
                    for (i in levels.indices) {
                        eq.setBandLevel(i.toShort(), levels[i])
                    }
                }
            }
        } catch (t: Throwable) {
            lastErr = "Equalizer unavailable: ${t.message}"
            Log.w(TAG, lastErr, t)
            releaseEqualizer()
        }

        // 2. BassBoost
        try {
            if (bassBoost == null && s.bassBoostPercent > 0) {
                bassBoost = BassBoost(0, 0)
                ProtocolDebugBus.log("AudioFX", "Attached system BassBoost")
            }
            bassBoost?.let { bb ->
                val enable = s.bassBoostPercent > 0
                bb.enabled = enable
                if (enable && bb.strengthSupported) {
                    val strength = (s.bassBoostPercent * 10).coerceIn(0, 1000).toShort()
                    bb.setStrength(strength)
                }
            }
        } catch (t: Throwable) {
            lastErr = "BassBoost unavailable: ${t.message}"
            Log.w(TAG, lastErr, t)
            releaseBassBoost()
        }

        // 3. LoudnessEnhancer
        try {
            if (loudnessEnhancer == null && s.loudnessPercent > 0) {
                loudnessEnhancer = LoudnessEnhancer(0)
                ProtocolDebugBus.log("AudioFX", "Attached system LoudnessEnhancer")
            }
            loudnessEnhancer?.let { le ->
                val enable = s.loudnessPercent > 0
                le.enabled = enable
                if (enable) {
                    // Cap at +12 dB (1200 mB) to avoid severe speaker/earbud distortion
                    val gainMb = (s.loudnessPercent * 12).coerceIn(0, 1200)
                    le.setTargetGain(gainMb)
                }
            }
        } catch (t: Throwable) {
            lastErr = "LoudnessEnhancer unavailable: ${t.message}"
            Log.w(TAG, lastErr, t)
            releaseLoudness()
        }

        if (lastErr != null) {
            ProtocolDebugBus.log("AudioFX", lastErr, ProtocolLogLevel.WARN)
        }

        _state.update {
            it.copy(
                equalizerAttached = equalizer != null,
                bassBoostAttached = bassBoost != null,
                loudnessAttached = loudnessEnhancer != null,
                bandCount = bandCenterFreqs.size,
                lastError = lastErr
            )
        }
    }

    private fun disableEffectsWithoutReleasing() {
        runCatching { equalizer?.enabled = false }
        runCatching { bassBoost?.enabled = false }
        runCatching { loudnessEnhancer?.enabled = false }
    }

    private fun releaseEqualizer() {
        runCatching { equalizer?.enabled = false }
        runCatching { equalizer?.release() }
        equalizer = null
        bandCenterFreqs = IntArray(0)
    }

    private fun releaseBassBoost() {
        runCatching { bassBoost?.enabled = false }
        runCatching { bassBoost?.release() }
        bassBoost = null
    }

    private fun releaseLoudness() {
        runCatching { loudnessEnhancer?.enabled = false }
        runCatching { loudnessEnhancer?.release() }
        loudnessEnhancer = null
    }

    @Synchronized
    fun release() {
        releaseEqualizer()
        releaseBassBoost()
        releaseLoudness()
        _state.update {
            it.copy(
                equalizerAttached = false,
                bassBoostAttached = false,
                loudnessAttached = false,
                bandCount = 0
            )
        }
    }

    private fun loadSavedState(): SystemAudioEffectsState {
        return SystemAudioEffectsState(
            eqEnabled = prefs.getBoolean(KEY_EQ_ENABLED, false),
            low = prefs.getInt(KEY_EQ_LOW, 50).coerceIn(0, 100),
            mid = prefs.getInt(KEY_EQ_MID, 50).coerceIn(0, 100),
            high = prefs.getInt(KEY_EQ_HIGH, 50).coerceIn(0, 100),
            bassBoostPercent = prefs.getInt(KEY_BASS_BOOST, 0).coerceIn(0, 100),
            loudnessPercent = prefs.getInt(KEY_LOUDNESS, 0).coerceIn(0, 100),
            preset = EqPreset.fromId(prefs.getString(KEY_EQ_PRESET, EqPreset.FLAT.id))
        )
    }

    companion object {
        private const val TAG = "SystemAudioFX"
        private const val KEY_EQ_ENABLED = "sys_fx_eq_enabled"
        private const val KEY_EQ_LOW = "sys_fx_eq_low"
        private const val KEY_EQ_MID = "sys_fx_eq_mid"
        private const val KEY_EQ_HIGH = "sys_fx_eq_high"
        private const val KEY_BASS_BOOST = "sys_fx_bass_boost"
        private const val KEY_LOUDNESS = "sys_fx_loudness"
        private const val KEY_EQ_PRESET = "sys_fx_eq_preset"
    }
}
