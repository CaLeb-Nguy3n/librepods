package me.kavishdevar.librepods.audio

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import me.kavishdevar.librepods.protocol.ProtocolDebugBus
import me.kavishdevar.librepods.protocol.ProtocolLogLevel
import me.kavishdevar.librepods.utils.MediaController
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

data class MicAudioState(
    val conversationAwarenessEnabled: Boolean = false,
    val conversationSensitivity: Int = 55, // 0..100
    val isSpeakingDetected: Boolean = false,
    val liveListenEnabled: Boolean = false,
    val liveListenGainPercent: Int = 45, // 0..100
    val liveListenLowCutEnabled: Boolean = true,
    val micLoopRunning: Boolean = false,
    val liveMicDb: Float = -96f,
    val permissionMissing: Boolean = false,
    val lastError: String? = null
)

/**
 * Single coordinated AudioRecord engine powering both:
 * 1) Software Conversation Awareness (VAD via phone mic -> MediaController.startSpeaking/stopSpeaking)
 * 2) Software Transparency / Live Listen (low-latency mic pass-through with gain & high-pass filter)
 *
 * Sharing one AudioRecord loop prevents microphone resource contention when both features are enabled.
 */
class SoftwareMicAudioEngine(
    private val context: Context,
    private val onMicActiveChanged: (Boolean) -> Unit = {}
) {
    private val appContext = context.applicationContext
    private val prefs: SharedPreferences =
        appContext.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val conversationFlag = AtomicBoolean(false)
    private val liveListenFlag = AtomicBoolean(false)
    private val lowCutFlag = AtomicBoolean(prefs.getBoolean(KEY_LIVE_LISTEN_LOW_CUT, true))
    private val sensitivityPercent = AtomicInteger(prefs.getInt(KEY_CONV_SENSITIVITY, 55).coerceIn(0, 100))
    private val gainPercent = AtomicInteger(prefs.getInt(KEY_LIVE_LISTEN_GAIN, 45).coerceIn(0, 100))

    private var captureJob: Job? = null
    private val vadTracker = VoiceActivityTracker(
        thresholdDb = AudioDspMath.sensitivityToThresholdDb(sensitivityPercent.get())
    )

    private val _state = MutableStateFlow(
        MicAudioState(
            conversationAwarenessEnabled = false,
            conversationSensitivity = sensitivityPercent.get(),
            liveListenEnabled = false,
            liveListenGainPercent = gainPercent.get(),
            liveListenLowCutEnabled = lowCutFlag.get()
        )
    )
    val state: StateFlow<MicAudioState> = _state.asStateFlow()

    fun hasRecordAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    @Synchronized
    fun setConversationAwarenessEnabled(enabled: Boolean): Boolean {
        if (enabled && !hasRecordAudioPermission()) {
            _state.update {
                it.copy(
                    conversationAwarenessEnabled = false,
                    permissionMissing = true,
                    lastError = "RECORD_AUDIO permission required"
                )
            }
            ProtocolDebugBus.log(
                "MicAudio",
                "Cannot enable Software Conversation Awareness: RECORD_AUDIO not granted",
                ProtocolLogLevel.WARN
            )
            return false
        }

        val wasSpeaking = vadTracker.isSpeaking
        conversationFlag.set(enabled)
        prefs.edit { putBoolean(KEY_SW_CONV_AWARENESS, enabled) }
        if (!enabled && wasSpeaking) {
            vadTracker.reset()
            runCatching { MediaController.stopSpeaking() }
        }
        _state.update {
            it.copy(
                conversationAwarenessEnabled = enabled,
                isSpeakingDetected = if (enabled) it.isSpeakingDetected else false,
                permissionMissing = false,
                lastError = null
            )
        }
        reconcileCaptureLoop()
        return true
    }

    @Synchronized
    fun setLiveListenEnabled(enabled: Boolean): Boolean {
        if (enabled && !hasRecordAudioPermission()) {
            _state.update {
                it.copy(
                    liveListenEnabled = false,
                    permissionMissing = true,
                    lastError = "RECORD_AUDIO permission required"
                )
            }
            ProtocolDebugBus.log(
                "MicAudio",
                "Cannot enable Live Listen: RECORD_AUDIO not granted",
                ProtocolLogLevel.WARN
            )
            return false
        }

        liveListenFlag.set(enabled)
        _state.update {
            it.copy(
                liveListenEnabled = enabled,
                permissionMissing = false,
                lastError = null
            )
        }
        reconcileCaptureLoop()
        return true
    }

    fun setConversationSensitivity(percent: Int) {
        val clamped = percent.coerceIn(0, 100)
        sensitivityPercent.set(clamped)
        vadTracker.thresholdDb = AudioDspMath.sensitivityToThresholdDb(clamped)
        prefs.edit { putInt(KEY_CONV_SENSITIVITY, clamped) }
        _state.update { it.copy(conversationSensitivity = clamped) }
    }

    fun setLiveListenGainPercent(percent: Int) {
        val clamped = percent.coerceIn(0, 100)
        gainPercent.set(clamped)
        prefs.edit { putInt(KEY_LIVE_LISTEN_GAIN, clamped) }
        _state.update { it.copy(liveListenGainPercent = clamped) }
    }

    fun setLiveListenLowCutEnabled(enabled: Boolean) {
        lowCutFlag.set(enabled)
        prefs.edit { putBoolean(KEY_LIVE_LISTEN_LOW_CUT, enabled) }
        _state.update { it.copy(liveListenLowCutEnabled = enabled) }
    }

    /**
     * Restores saved Conversation Awareness preference when earbuds connect
     * (Live Listen always starts OFF by default to prevent accidental mic feedback).
     */
    @Synchronized
    fun restoreOnConnect() {
        val savedConv = prefs.getBoolean(KEY_SW_CONV_AWARENESS, false)
        if (savedConv && hasRecordAudioPermission()) {
            setConversationAwarenessEnabled(true)
        }
    }

    @Synchronized
    fun stopAll() {
        conversationFlag.set(false)
        liveListenFlag.set(false)
        if (vadTracker.isSpeaking) {
            vadTracker.reset()
            runCatching { MediaController.stopSpeaking() }
        }
        captureJob?.cancel()
        captureJob = null
        onMicActiveChanged(false)
        _state.update {
            it.copy(
                conversationAwarenessEnabled = false,
                liveListenEnabled = false,
                isSpeakingDetected = false,
                micLoopRunning = false,
                liveMicDb = -96f
            )
        }
    }

    @Synchronized
    fun shutdown() {
        stopAll()
        scope.cancel()
    }

    @Synchronized
    private fun reconcileCaptureLoop() {
        val shouldRun = conversationFlag.get() || liveListenFlag.get()
        if (shouldRun && (captureJob == null || captureJob?.isActive != true)) {
            startCaptureLoop()
        } else if (!shouldRun && captureJob != null) {
            captureJob?.cancel()
            captureJob = null
            onMicActiveChanged(false)
            _state.update {
                it.copy(
                    micLoopRunning = false,
                    isSpeakingDetected = false,
                    liveMicDb = -96f
                )
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun startCaptureLoop() {
        if (!hasRecordAudioPermission()) return

        onMicActiveChanged(true)
        captureJob = scope.launch {
            var recorder: AudioRecord? = null
            var track: AudioTrack? = null
            val filterState = AudioDspMath.HighPassState()

            try {
                val minRecBuf = AudioRecord.getMinBufferSize(
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                )
                if (minRecBuf <= 0) {
                    throw IllegalStateException("AudioRecord.getMinBufferSize failed ($minRecBuf)")
                }

                val recFormat = AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .build()

                recorder = AudioRecord.Builder()
                    .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                    .setAudioFormat(recFormat)
                    .setBufferSizeInBytes(maxOf(minRecBuf * 2, FRAME_SAMPLES * 4))
                    .build()

                if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                    throw IllegalStateException("AudioRecord failed to initialize")
                }

                recorder.startRecording()
                vadTracker.reset()
                _state.update { it.copy(micLoopRunning = true, lastError = null) }
                ProtocolDebugBus.log(
                    "MicAudio",
                    "Mic engine started (conv=${conversationFlag.get()}, liveListen=${liveListenFlag.get()})"
                )

                val buffer = ShortArray(FRAME_SAMPLES)
                var lastUiMeterUpdateMs = 0L

                while (isActive && (conversationFlag.get() || liveListenFlag.get())) {
                    val read = recorder.read(buffer, 0, buffer.size)
                    if (read <= 0) continue

                    val nowMs = SystemClock.uptimeMillis()
                    val rmsDb = AudioDspMath.computeRmsDb(buffer, read)

                    // 1. Software Conversation Awareness (VAD)
                    if (conversationFlag.get()) {
                        val zcr = AudioDspMath.computeZeroCrossingRate(buffer, read)
                        when (vadTracker.processFrame(rmsDb, zcr, nowMs)) {
                            VoiceEvent.SPEAKING_STARTED -> {
                                ProtocolDebugBus.log(
                                    "MicAudio",
                                    "Voice detected (${rmsDb.toInt()} dB) -> ducking/pausing media"
                                )
                                _state.update { it.copy(isSpeakingDetected = true) }
                                runCatching { MediaController.startSpeaking() }
                            }
                            VoiceEvent.SPEAKING_STOPPED -> {
                                ProtocolDebugBus.log("MicAudio", "Voice stopped -> restoring media")
                                _state.update { it.copy(isSpeakingDetected = false) }
                                runCatching { MediaController.stopSpeaking() }
                            }
                            VoiceEvent.NONE -> Unit
                        }
                    } else if (vadTracker.isSpeaking) {
                        vadTracker.reset()
                        _state.update { it.copy(isSpeakingDetected = false) }
                        runCatching { MediaController.stopSpeaking() }
                    }

                    // 2. Software Transparency / Live Listen pass-through
                    if (liveListenFlag.get()) {
                        if (track == null) {
                            track = createLowLatencyTrack()
                            track?.play()
                        }
                        val gain = AudioDspMath.ambientGainPercentToLinear(gainPercent.get())
                        AudioDspMath.processAmbientFrameInPlace(
                            samples = buffer,
                            count = read,
                            gainLinear = gain,
                            highPassEnabled = lowCutFlag.get(),
                            filterState = filterState
                        )
                        track?.write(buffer, 0, read, AudioTrack.WRITE_NON_BLOCKING)
                    } else if (track != null) {
                        runCatching { track?.stop() }
                        runCatching { track?.release() }
                        track = null
                    }

                    // Throttle UI dB meter updates to ~5 Hz
                    if (nowMs - lastUiMeterUpdateMs >= 200L) {
                        lastUiMeterUpdateMs = nowMs
                        _state.update { it.copy(liveMicDb = rmsDb) }
                    }
                }
            } catch (t: Throwable) {
                val msg = t.message ?: t.javaClass.simpleName
                Log.w(TAG, "Mic audio engine error: $msg", t)
                ProtocolDebugBus.log("MicAudio", "Mic engine error: $msg", ProtocolLogLevel.ERROR)
                conversationFlag.set(false)
                liveListenFlag.set(false)
                _state.update {
                    it.copy(
                        conversationAwarenessEnabled = false,
                        liveListenEnabled = false,
                        isSpeakingDetected = false,
                        micLoopRunning = false,
                        lastError = msg
                    )
                }
            } finally {
                if (vadTracker.isSpeaking) {
                    vadTracker.reset()
                    runCatching { MediaController.stopSpeaking() }
                }
                runCatching { recorder?.stop() }
                runCatching { recorder?.release() }
                runCatching { track?.stop() }
                runCatching { track?.release() }
                onMicActiveChanged(false)
                _state.update {
                    it.copy(
                        micLoopRunning = false,
                        isSpeakingDetected = false,
                        liveMicDb = -96f
                    )
                }
                ProtocolDebugBus.log("MicAudio", "Mic engine stopped")
            }
        }
    }

    private fun createLowLatencyTrack(): AudioTrack? {
        return try {
            val minPlayBuf = AudioTrack.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (minPlayBuf <= 0) return null
            val outFormat = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build()
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(outFormat)
                .setBufferSizeInBytes(maxOf(minPlayBuf, FRAME_SAMPLES * 2))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .build()
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to create AudioTrack for Live Listen: ${t.message}")
            null
        }
    }

    companion object {
        private const val TAG = "SoftwareMicAudio"
        private const val SAMPLE_RATE = 16_000
        private const val FRAME_SAMPLES = 640 // 40 ms @ 16 kHz
        private const val KEY_SW_CONV_AWARENESS = "sw_conversation_awareness_enabled"
        private const val KEY_CONV_SENSITIVITY = "sw_conversation_awareness_sensitivity"
        private const val KEY_LIVE_LISTEN_GAIN = "sw_live_listen_gain"
        private const val KEY_LIVE_LISTEN_LOW_CUT = "sw_live_listen_low_cut"
    }
}
