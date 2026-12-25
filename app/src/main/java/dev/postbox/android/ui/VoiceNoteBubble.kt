package dev.postbox.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.postbox.android.data.MediaActions
import dev.postbox.android.data.MediaFetchResult
import dev.postbox.android.data.MessageItem
import dev.postbox.android.data.VoicePlaybackState
import dev.postbox.android.data.VoiceTranscript
import dev.postbox.android.ui.theme.LocalPostboxPalette
import dev.postbox.android.ui.theme.rgb

object VoiceTags {
    fun card(msgId: String): String = "voice-card-$msgId"

    fun playButton(msgId: String): String = "voice-play-$msgId"

    fun speedButton(msgId: String): String = "voice-speed-$msgId"

    fun waveform(msgId: String): String = "voice-waveform-$msgId"

    fun transcribeButton(msgId: String): String = "voice-transcribe-$msgId"

    fun transcriptToggle(msgId: String): String = "voice-transcript-toggle-$msgId"

    fun transcriptBox(msgId: String): String = "voice-transcript-box-$msgId"

    fun copyTranscript(msgId: String): String = "voice-copy-transcript-$msgId"
}

private val FALLBACK_WAVEFORM: List<Float> = listOf(
    0.24f, 0.44f, 0.72f, 0.90f, 0.62f, 0.36f, 0.54f, 0.84f,
    0.94f, 0.68f, 0.42f, 0.30f, 0.56f, 0.80f, 0.88f, 0.60f,
    0.38f, 0.52f, 0.74f, 0.96f, 0.66f, 0.46f, 0.34f, 0.58f,
    0.78f, 0.64f, 0.42f, 0.36f, 0.62f, 0.48f, 0.32f, 0.22f,
)

@Composable
fun VoiceNoteBubble(
    message: MessageItem,
    mediaState: MediaFetchResult?,
    playback: VoicePlaybackState,
    transcript: VoiceTranscript?,
    transcriptExpanded: Boolean,
    transcribing: Boolean,
    outgoing: Boolean,
    onPlayPause: () -> Unit,
    onSeek: (Float) -> Unit,
    onCycleSpeed: () -> Unit,
    onRetryMedia: () -> Unit,
    onTranscribe: () -> Unit,
    onToggleTranscript: () -> Unit,
    onCopyTranscript: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPostboxPalette.current
    val fg = rgb(if (outgoing) palette.bubbleOutgoingForeground else palette.foreground)
    val mutedFg = rgb(if (outgoing) palette.bubbleOutgoingMuted else palette.mutedForeground)
    val surfaceBg = rgb(if (outgoing) palette.accent else palette.card)
    val pillBg = rgb(if (outgoing) palette.secondary else palette.muted)
    val playedColor = rgb(if (outgoing) palette.bubbleOutgoingForeground else palette.primary)
    val unplayedColor = mutedFg.copy(alpha = 0.45f)

    if (mediaState is MediaFetchResult.Unavailable || mediaState is MediaFetchResult.Gone) {
        MediaErrorCard(
            msgId = message.msgId,
            fileIndex = null,
            result = mediaState,
            onRetry = onRetryMedia,
            modifier = modifier,
        )
        return
    }

    val isPlaying = playback.isPlaying(message.key)
    val positionMs = playback.positionFor(message.key)
    val totalMs = when {
        playback.activeMsgKey == message.key && playback.durationMs > 0L -> playback.durationMs
        (message.durationSecs ?: 0) > 0 -> (message.durationSecs ?: 0) * 1000L
        else -> 14_000L
    }
    val progress = if (totalMs > 0L) (positionMs.toFloat() / totalMs.toFloat()).coerceIn(0f, 1f) else 0f
    val bars = if (message.waveform.isNotEmpty()) message.waveform else FALLBACK_WAVEFORM
    val timeLabel = if (positionMs > 0L || isPlaying) {
        "${MediaActions.formatDurationMs(positionMs)} / ${MediaActions.formatDurationMs(totalMs)}"
    } else {
        MediaActions.formatDurationMs(totalMs)
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = surfaceBg,
        border = BorderStroke(1.dp, rgb(palette.border)),
        modifier = modifier
            .fillMaxWidth()
            .testTag(VoiceTags.card(message.msgId)),
    ) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(rgb(palette.primary))
                        .clickable(role = Role.Button, onClick = onPlayPause)
                        .testTag(VoiceTags.playButton(message.msgId)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        contentDescription = if (isPlaying) "Pause voice note" else "Play voice note",
                        tint = rgb(palette.primaryForeground),
                        modifier = Modifier.size(22.dp),
                    )
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    VoiceWaveformBars(
                        bars = bars,
                        progress = progress,
                        playedColor = playedColor,
                        unplayedColor = unplayedColor,
                        onSeek = onSeek,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(28.dp)
                            .testTag(VoiceTags.waveform(message.msgId)),
                    )
                    Spacer(Modifier.height(4.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = if (mediaState is MediaFetchResult.Pending) "Loading…" else timeLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = mutedFg,
                        )
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = pillBg,
                            border = BorderStroke(1.dp, rgb(palette.border)),
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .clickable(role = Role.Button, onClick = onCycleSpeed)
                                .testTag(VoiceTags.speedButton(message.msgId)),
                        ) {
                            Text(
                                text = playback.speed.label,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = fg,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (transcript == null) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = pillBg,
                        border = BorderStroke(1.dp, rgb(palette.border)),
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .clickable(enabled = !transcribing, role = Role.Button, onClick = onTranscribe)
                            .testTag(VoiceTags.transcribeButton(message.msgId)),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                Icons.Outlined.GraphicEq,
                                contentDescription = null,
                                tint = fg,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = if (transcribing) "Transcribing…" else "Transcribe",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Medium,
                                color = fg,
                            )
                        }
                    }
                } else {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = pillBg,
                        border = BorderStroke(1.dp, rgb(palette.border)),
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .clickable(role = Role.Button, onClick = onToggleTranscript)
                            .testTag(VoiceTags.transcriptToggle(message.msgId)),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = "Transcript",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Medium,
                                color = fg,
                            )
                            Icon(
                                if (transcriptExpanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                                contentDescription = if (transcriptExpanded) "Collapse transcript" else "Expand transcript",
                                tint = fg,
                                modifier = Modifier.size(15.dp),
                            )
                        }
                    }
                }
            }

            if (transcript != null && transcriptExpanded) {
                Spacer(Modifier.height(8.dp))
                HorizontalDivider(color = rgb(palette.border))
                Spacer(Modifier.height(8.dp))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(VoiceTags.transcriptBox(message.msgId)),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (!transcript.summary.isNullOrBlank()) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = pillBg,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
                                Text(
                                    "Summary",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = mutedFg,
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    transcript.summary,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = fg,
                                )
                            }
                        }
                    }
                    Text(
                        transcript.text,
                        style = MaterialTheme.typography.bodySmall,
                        color = fg,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .clickable(role = Role.Button) { onCopyTranscript(transcript.text) }
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                                .testTag(VoiceTags.copyTranscript(message.msgId)),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                Icons.Outlined.ContentCopy,
                                contentDescription = null,
                                tint = mutedFg,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                "Copy transcript",
                                style = MaterialTheme.typography.labelSmall,
                                color = mutedFg,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun VoiceWaveformBars(
    bars: List<Float>,
    progress: Float,
    playedColor: Color,
    unplayedColor: Color,
    onSeek: ((Float) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val seekModifier = if (onSeek != null) {
        modifier.pointerInput(bars.size) {
            detectTapGestures { offset ->
                if (size.width > 0) {
                    onSeek((offset.x / size.width.toFloat()).coerceIn(0f, 1f))
                }
            }
        }
    } else {
        modifier
    }
    Canvas(modifier = seekModifier) {
        if (bars.isEmpty() || size.width <= 0f || size.height <= 0f) return@Canvas
        val count = bars.size
        val slotWidth = size.width / count
        val barWidth = (slotWidth * 0.58f).coerceAtLeast(2f)
        val radius = CornerRadius(barWidth / 2f, barWidth / 2f)
        for (i in 0 until count) {
            val amp = bars[i].coerceIn(0.12f, 1.0f)
            val barHeight = (size.height * amp).coerceAtLeast(4f)
            val x = i * slotWidth + (slotWidth - barWidth) / 2f
            val y = (size.height - barHeight) / 2f
            val frac = (i + 0.5f) / count.toFloat()
            val color = if (frac <= progress) playedColor else unplayedColor
            drawRoundRect(
                color = color,
                topLeft = Offset(x, y),
                size = Size(barWidth, barHeight),
                cornerRadius = radius,
            )
        }
    }
}
