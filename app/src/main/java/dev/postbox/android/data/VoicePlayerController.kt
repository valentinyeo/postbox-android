package dev.postbox.android.data

import android.media.MediaPlayer
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class PlaybackSpeed(val rate: Float, val label: String) {
    X1(1.0f, "1x"),
    X1_5(1.5f, "1.5x"),
    X2(2.0f, "2x");

    fun next(): PlaybackSpeed = entries[(ordinal + 1) % entries.size]
}

data class VoicePlaybackState(
    val activeMsgKey: String? = null,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val speed: PlaybackSpeed = PlaybackSpeed.X1,
    val positionsByMsgKey: Map<String, Long> = emptyMap(),
) {
    fun positionFor(msgKey: String): Long =
        if (activeMsgKey == msgKey) positionMs else positionsByMsgKey[msgKey] ?: 0L

    fun isPlaying(msgKey: String): Boolean = activeMsgKey == msgKey && isPlaying
}

interface VoiceAudioEngine {
    fun loadAndStart(
        filePath: String,
        startPositionMs: Long,
        speed: PlaybackSpeed,
        onCompletion: () -> Unit,
    ): Long

    fun pause()

    fun resume(speed: PlaybackSpeed)

    fun seekTo(positionMs: Long)

    fun setSpeed(speed: PlaybackSpeed)

    fun currentPositionMs(): Long

    fun durationMs(): Long

    fun release()
}

class MediaPlayerVoiceAudioEngine : VoiceAudioEngine {
    private var player: MediaPlayer? = null

    override fun loadAndStart(
        filePath: String,
        startPositionMs: Long,
        speed: PlaybackSpeed,
        onCompletion: () -> Unit,
    ): Long {
        release()
        val mediaPlayer = MediaPlayer().apply {
            setDataSource(filePath)
            prepare()
            setOnCompletionListener { onCompletion() }
            if (startPositionMs > 0L) {
                seekTo(startPositionMs.toInt())
            }
            applySpeed(this, speed)
            start()
        }
        player = mediaPlayer
        return mediaPlayer.duration.toLong().coerceAtLeast(0L)
    }

    override fun pause() {
        runCatching {
            val current = player ?: return
            if (current.isPlaying) current.pause()
        }
    }

    override fun resume(speed: PlaybackSpeed) {
        runCatching {
            val current = player ?: return
            applySpeed(current, speed)
            current.start()
        }
    }

    override fun seekTo(positionMs: Long) {
        runCatching { player?.seekTo(positionMs.toInt().coerceAtLeast(0)) }
    }

    override fun setSpeed(speed: PlaybackSpeed) {
        runCatching {
            val current = player ?: return
            val wasPlaying = current.isPlaying
            applySpeed(current, speed)
            if (!wasPlaying && current.isPlaying) {
                current.pause()
            }
        }
    }

    override fun currentPositionMs(): Long =
        runCatching { player?.currentPosition?.toLong() ?: 0L }.getOrDefault(0L)

    override fun durationMs(): Long =
        runCatching { player?.duration?.toLong() ?: 0L }.getOrDefault(0L)

    override fun release() {
        val current = player ?: return
        player = null
        runCatching {
            if (current.isPlaying) current.stop()
            current.release()
        }
    }

    private fun applySpeed(mediaPlayer: MediaPlayer, speed: PlaybackSpeed) {
        val params = mediaPlayer.playbackParams
        params.speed = speed.rate
        mediaPlayer.playbackParams = params
    }
}

class VoicePlayerController(
    private val repository: PostboxRepository,
    private val scope: CoroutineScope,
    private val engine: VoiceAudioEngine = MediaPlayerVoiceAudioEngine(),
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val mutableState = MutableStateFlow(VoicePlaybackState())
    val state: StateFlow<VoicePlaybackState> = mutableState.asStateFlow()

    private var activeChat: ChatItem? = null
    private var activeMsgId: String? = null
    private var tickerJob: Job? = null

    fun preloadPosition(chat: ChatItem, message: MessageItem) {
        scope.launch {
            val saved = withContext(io) { repository.getVoicePositionMs(chat, message.msgId) }.getOrDefault(0L)
            if (saved > 0L) {
                mutableState.update { current ->
                    current.copy(positionsByMsgKey = current.positionsByMsgKey + (message.key to saved))
                }
            }
        }
    }

    fun togglePlay(chat: ChatItem, message: MessageItem, filePath: String) {
        val current = mutableState.value
        if (current.activeMsgKey == message.key) {
            if (current.isPlaying) {
                pauseCurrent()
            } else {
                engine.resume(current.speed)
                mutableState.update { it.copy(isPlaying = true) }
                startTicker()
            }
            return
        }
        persistCurrentPosition()
        tickerJob?.cancel()
        val resumeMs = current.positionsByMsgKey[message.key] ?: 0L
        val fallbackDurationMs = (message.durationSecs ?: 0) * 1000L
        val durationMs = runCatching {
            engine.loadAndStart(
                filePath = filePath,
                startPositionMs = resumeMs,
                speed = current.speed,
                onCompletion = { handleCompleted(chat, message) },
            )
        }.getOrElse { fallbackDurationMs }.coerceAtLeast(fallbackDurationMs)
        activeChat = chat
        activeMsgId = message.msgId
        mutableState.update {
            it.copy(
                activeMsgKey = message.key,
                isPlaying = true,
                positionMs = resumeMs.coerceAtMost(durationMs),
                durationMs = durationMs,
            )
        }
        startTicker()
    }

    fun seekToFraction(chat: ChatItem, message: MessageItem, fraction: Float) {
        val clamped = fraction.coerceIn(0f, 1f)
        val current = mutableState.value
        val durMs = if (current.activeMsgKey == message.key && current.durationMs > 0L) {
            current.durationMs
        } else {
            ((message.durationSecs ?: 0) * 1000L).coerceAtLeast(1_000L)
        }
        val targetMs = (durMs * clamped).toLong()
        if (current.activeMsgKey == message.key) {
            engine.seekTo(targetMs)
            mutableState.update {
                it.copy(
                    positionMs = targetMs,
                    positionsByMsgKey = it.positionsByMsgKey + (message.key to targetMs),
                )
            }
        } else {
            mutableState.update {
                it.copy(positionsByMsgKey = it.positionsByMsgKey + (message.key to targetMs))
            }
        }
        scope.launch(io) { repository.saveVoicePositionMs(chat, message.msgId, targetMs, durMs) }
    }

    fun cycleSpeed(): PlaybackSpeed {
        val next = mutableState.value.speed.next()
        mutableState.update { it.copy(speed = next) }
        if (mutableState.value.activeMsgKey != null) {
            engine.setSpeed(next)
        }
        return next
    }

    fun release() {
        persistCurrentPosition()
        tickerJob?.cancel()
        tickerJob = null
        engine.release()
        mutableState.update { it.copy(activeMsgKey = null, isPlaying = false) }
    }

    private fun pauseCurrent() {
        engine.pause()
        tickerJob?.cancel()
        tickerJob = null
        val pos = engine.currentPositionMs().coerceAtLeast(mutableState.value.positionMs)
        val key = mutableState.value.activeMsgKey
        mutableState.update { current ->
            val updatedMap = if (key != null) current.positionsByMsgKey + (key to pos) else current.positionsByMsgKey
            current.copy(isPlaying = false, positionMs = pos, positionsByMsgKey = updatedMap)
        }
        persistCurrentPosition()
    }

    private fun handleCompleted(chat: ChatItem, message: MessageItem) {
        tickerJob?.cancel()
        tickerJob = null
        mutableState.update { current ->
            current.copy(
                activeMsgKey = null,
                isPlaying = false,
                positionMs = 0L,
                positionsByMsgKey = current.positionsByMsgKey - message.key,
            )
        }
        scope.launch(io) { repository.saveVoicePositionMs(chat, message.msgId, 0L, 0L) }
    }

    private fun persistCurrentPosition() {
        val chat = activeChat ?: return
        val msgId = activeMsgId ?: return
        val current = mutableState.value
        val pos = current.positionMs
        val dur = current.durationMs
        scope.launch(io) { repository.saveVoicePositionMs(chat, msgId, pos, dur) }
    }

    private fun startTicker() {
        tickerJob?.cancel()
        tickerJob = scope.launch {
            while (isActive && mutableState.value.isPlaying) {
                val pos = engine.currentPositionMs()
                val dur = engine.durationMs().coerceAtLeast(mutableState.value.durationMs)
                val key = mutableState.value.activeMsgKey
                mutableState.update { current ->
                    val map = if (key != null) current.positionsByMsgKey + (key to pos) else current.positionsByMsgKey
                    current.copy(positionMs = pos, durationMs = dur, positionsByMsgKey = map)
                }
                delay(200)
            }
        }
    }
}
