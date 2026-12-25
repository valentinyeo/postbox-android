package dev.postbox.android.data

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.io.File
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class RecordingMode {
    VoiceNote,
    Dictation,
}

sealed interface VoiceRecordingState {
    data object Idle : VoiceRecordingState

    data class Recording(
        val mode: RecordingMode,
        val elapsedMs: Long,
        val amplitudes: List<Float>,
        val locked: Boolean = false,
    ) : VoiceRecordingState

    data class Processing(val mode: RecordingMode) : VoiceRecordingState
}

interface PcmAudioSource {
    fun start(): Boolean

    fun read(buffer: ShortArray): Int

    fun stop()
}

class AndroidAudioRecordSource(
    private val sampleRate: Int = VOICE_SAMPLE_RATE,
) : PcmAudioSource {
    private var recorder: AudioRecord? = null

    @SuppressLint("MissingPermission")
    override fun start(): Boolean {
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuf <= 0) return false
        val bufferBytes = (minBuf * 2).coerceAtLeast(sampleRate / 5 * 2)
        val created = runCatching {
            AudioRecord(
                MediaRecorder.AudioSource.MIC,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferBytes,
            )
        }.getOrNull() ?: return false
        if (created.state != AudioRecord.STATE_INITIALIZED) {
            created.release()
            return false
        }
        recorder = created
        created.startRecording()
        return true
    }

    override fun read(buffer: ShortArray): Int =
        recorder?.read(buffer, 0, buffer.size) ?: -1

    override fun stop() {
        val current = recorder ?: return
        recorder = null
        runCatching {
            if (current.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                current.stop()
            }
        }
        runCatching { current.release() }
    }

    companion object {
        const val VOICE_SAMPLE_RATE = 48_000
    }
}

class VoiceRecorder(
    private val scope: CoroutineScope,
    private val sourceFactory: () -> PcmAudioSource = { AndroidAudioRecordSource() },
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val mutableState = MutableStateFlow<VoiceRecordingState>(VoiceRecordingState.Idle)
    val state: StateFlow<VoiceRecordingState> = mutableState.asStateFlow()

    private val pcmLock = Any()
    private val captured = ArrayList<Short>(AndroidAudioRecordSource.VOICE_SAMPLE_RATE * 4)
    private var activeSource: PcmAudioSource? = null
    private var recordJob: Job? = null
    private var startedAtMs: Long = 0L

    fun start(mode: RecordingMode): Boolean {
        if (mutableState.value !is VoiceRecordingState.Idle) return false
        synchronized(pcmLock) { captured.clear() }
        val source = sourceFactory()
        if (!source.start()) {
            return false
        }
        activeSource = source
        startedAtMs = System.currentTimeMillis()
        mutableState.value = VoiceRecordingState.Recording(
            mode = mode,
            elapsedMs = 0L,
            amplitudes = emptyList(),
            locked = false,
        )
        recordJob = scope.launch(io) {
            val chunk = ShortArray(CHUNK_SAMPLES)
            val bars = ArrayDeque<Float>(MAX_LIVE_BARS)
            while (isActive) {
                val read = source.read(chunk)
                if (read <= 0) break
                synchronized(pcmLock) {
                    for (i in 0 until read) {
                        captured.add(chunk[i])
                    }
                }
                val amp = normalizedRms(chunk, read)
                if (bars.size >= MAX_LIVE_BARS) bars.removeFirst()
                bars.addLast(amp)
                val current = mutableState.value
                if (current is VoiceRecordingState.Recording) {
                    val elapsed = (System.currentTimeMillis() - startedAtMs).coerceAtLeast(0L)
                    mutableState.value = current.copy(elapsedMs = elapsed, amplitudes = bars.toList())
                }
            }
        }
        return true
    }

    fun toggleLock() {
        val current = mutableState.value as? VoiceRecordingState.Recording ?: return
        mutableState.value = current.copy(locked = !current.locked)
    }

    fun cancel() {
        stopCaptureInternal()
        synchronized(pcmLock) { captured.clear() }
        mutableState.value = VoiceRecordingState.Idle
    }

    suspend fun stopAndCollectPcm(): Pair<RecordingMode, ShortArray>? {
        val current = mutableState.value as? VoiceRecordingState.Recording ?: return null
        mutableState.value = VoiceRecordingState.Processing(current.mode)
        stopCaptureInternal()
        val samples = withContext(io) {
            synchronized(pcmLock) {
                val out = ShortArray(captured.size) { captured[it] }
                captured.clear()
                out
            }
        }
        return current.mode to samples
    }

    fun finishProcessing() {
        mutableState.value = VoiceRecordingState.Idle
    }

    fun injectRecordingStateForTest(state: VoiceRecordingState) {
        mutableState.value = state
    }

    private fun stopCaptureInternal() {
        recordJob?.cancel()
        recordJob = null
        activeSource?.stop()
        activeSource = null
    }

    companion object {
        private const val CHUNK_SAMPLES = 1_920
        private const val MAX_LIVE_BARS = 32

        fun normalizedRms(samples: ShortArray, count: Int): Float {
            if (count <= 0) return 0.1f
            var sumSq = 0.0
            for (i in 0 until count) {
                val s = samples[i].toDouble() / 32768.0
                sumSq += s * s
            }
            val rms = sqrt(sumSq / count)
            return (rms * 3.5).toFloat().coerceIn(0.12f, 1.0f)
        }

        fun writeTempVoiceOgg(context: Context, oggBytes: ByteArray): File {
            val dir = File(context.cacheDir, "staged_attachments").apply { mkdirs() }
            val file = File(dir, "voice-${System.currentTimeMillis()}.ogg")
            file.writeBytes(oggBytes)
            return file
        }
    }
}
