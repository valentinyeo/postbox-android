package dev.postbox.android.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.postbox.android.data.MediaActions
import dev.postbox.android.data.MediaFetchResult
import dev.postbox.android.data.MediaItemDescriptor
import dev.postbox.android.data.MessageItem
import dev.postbox.android.data.VoicePlaybackState
import dev.postbox.android.data.VoiceTranscript
import dev.postbox.android.ui.theme.LocalPostboxPalette
import dev.postbox.android.ui.theme.rgb
import java.io.File

object MediaTags {
    fun grid(msgId: String): String = "media-grid-$msgId"

    fun imageTile(msgId: String, index: Int): String = "media-tile-$msgId-$index"

    fun overflowBadge(msgId: String): String = "media-overflow-$msgId"

    fun videoCard(msgId: String): String = "media-video-$msgId"

    fun fileCard(msgId: String, fileIndex: Int?): String =
        if (fileIndex == null) "media-file-$msgId" else "media-file-$msgId-$fileIndex"

    fun errorCard(msgId: String, fileIndex: Int?): String =
        if (fileIndex == null) "media-error-$msgId" else "media-error-$msgId-$fileIndex"

    fun retryButton(msgId: String, fileIndex: Int?): String =
        if (fileIndex == null) "media-retry-$msgId" else "media-retry-$msgId-$fileIndex"

    fun goneBadge(msgId: String, fileIndex: Int?): String =
        if (fileIndex == null) "media-gone-$msgId" else "media-gone-$msgId-$fileIndex"
}

@Composable
fun MessageMediaContent(
    message: MessageItem,
    mediaStates: Map<String, MediaFetchResult>,
    playback: VoicePlaybackState,
    transcript: VoiceTranscript?,
    transcriptExpanded: Boolean,
    transcribing: Boolean,
    outgoing: Boolean,
    onOpenLightbox: (List<MediaItemDescriptor>, Int, String) -> Unit,
    onRetryMedia: (MediaItemDescriptor) -> Unit,
    onOpenDocument: (MediaItemDescriptor, MediaFetchResult?) -> Unit,
    onPlayVoice: () -> Unit,
    onSeekVoice: (Float) -> Unit,
    onCycleVoiceSpeed: () -> Unit,
    onTranscribeVoice: () -> Unit,
    onToggleTranscript: () -> Unit,
    onCopyTranscript: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val allItems = remember(message.msgId, message.mediaKind, message.extraMedia) {
        message.allMediaItems()
    }
    if (allItems.isEmpty()) return

    val images = allItems.filter { it.isImage }
    val videos = allItems.filter { it.isVideo }
    val voices = allItems.filter { it.isVoice }
    val files = allItems.filterNot { it.isImage || it.isVideo || it.isVoice }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (images.isNotEmpty()) {
            ImageAttachmentGrid(
                msgId = message.msgId,
                images = images,
                mediaStates = mediaStates,
                onOpenIndex = { idx -> onOpenLightbox(images, idx, message.body) },
                onRetry = onRetryMedia,
            )
        }
        videos.forEachIndexed { idx, video ->
            val state = mediaStates[video.cacheKey]
            VideoAttachmentCard(
                message = message,
                video = video,
                state = state,
                onClick = {
                    if (state is MediaFetchResult.Unavailable) {
                        onRetryMedia(video)
                    } else {
                        onOpenLightbox(videos, idx, message.body)
                    }
                },
                onRetry = { onRetryMedia(video) },
            )
        }
        if (voices.isNotEmpty()) {
            val primaryVoice = voices.first()
            VoiceNoteBubble(
                message = message,
                mediaState = mediaStates[primaryVoice.cacheKey],
                playback = playback,
                transcript = transcript,
                transcriptExpanded = transcriptExpanded,
                transcribing = transcribing,
                outgoing = outgoing,
                onPlayPause = onPlayVoice,
                onSeek = onSeekVoice,
                onCycleSpeed = onCycleVoiceSpeed,
                onRetryMedia = { onRetryMedia(primaryVoice) },
                onTranscribe = onTranscribeVoice,
                onToggleTranscript = onToggleTranscript,
                onCopyTranscript = onCopyTranscript,
            )
        }
        files.forEach { fileItem ->
            val state = mediaStates[fileItem.cacheKey]
            DocumentAttachmentCard(
                item = fileItem,
                state = state,
                outgoing = outgoing,
                onClick = { onOpenDocument(fileItem, state) },
                onRetry = { onRetryMedia(fileItem) },
            )
        }
    }
}

@Composable
private fun ImageAttachmentGrid(
    msgId: String,
    images: List<MediaItemDescriptor>,
    mediaStates: Map<String, MediaFetchResult>,
    onOpenIndex: (Int) -> Unit,
    onRetry: (MediaItemDescriptor) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(MediaTags.grid(msgId)),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        when (images.size) {
            1 -> {
                ImageGridTile(
                    item = images[0],
                    tileIndex = 0,
                    state = mediaStates[images[0].cacheKey],
                    height = 190.dp,
                    overflowCount = 0,
                    onClick = { onOpenIndex(0) },
                    onRetry = { onRetry(images[0]) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            2 -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    for (i in 0..1) {
                        ImageGridTile(
                            item = images[i],
                            tileIndex = i,
                            state = mediaStates[images[i].cacheKey],
                            height = 136.dp,
                            overflowCount = 0,
                            onClick = { onOpenIndex(i) },
                            onRetry = { onRetry(images[i]) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
            3 -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    ImageGridTile(
                        item = images[0],
                        tileIndex = 0,
                        state = mediaStates[images[0].cacheKey],
                        height = 176.dp,
                        overflowCount = 0,
                        onClick = { onOpenIndex(0) },
                        onRetry = { onRetry(images[0]) },
                        modifier = Modifier.weight(1.3f),
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        ImageGridTile(
                            item = images[1],
                            tileIndex = 1,
                            state = mediaStates[images[1].cacheKey],
                            height = 86.dp,
                            overflowCount = 0,
                            onClick = { onOpenIndex(1) },
                            onRetry = { onRetry(images[1]) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        ImageGridTile(
                            item = images[2],
                            tileIndex = 2,
                            state = mediaStates[images[2].cacheKey],
                            height = 86.dp,
                            overflowCount = 0,
                            onClick = { onOpenIndex(2) },
                            onRetry = { onRetry(images[2]) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
            else -> {
                val overflow = (images.size - 4).coerceAtLeast(0)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    for (i in 0..1) {
                        ImageGridTile(
                            item = images[i],
                            tileIndex = i,
                            state = mediaStates[images[i].cacheKey],
                            height = 112.dp,
                            overflowCount = 0,
                            onClick = { onOpenIndex(i) },
                            onRetry = { onRetry(images[i]) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    ImageGridTile(
                        item = images[2],
                        tileIndex = 2,
                        state = mediaStates[images[2].cacheKey],
                        height = 112.dp,
                        overflowCount = 0,
                        onClick = { onOpenIndex(2) },
                        onRetry = { onRetry(images[2]) },
                        modifier = Modifier.weight(1f),
                    )
                    ImageGridTile(
                        item = images[3],
                        tileIndex = 3,
                        state = mediaStates[images[3].cacheKey],
                        height = 112.dp,
                        overflowCount = overflow,
                        onClick = { onOpenIndex(3) },
                        onRetry = { onRetry(images[3]) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun ImageGridTile(
    item: MediaItemDescriptor,
    tileIndex: Int,
    state: MediaFetchResult?,
    height: Dp,
    overflowCount: Int,
    onClick: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPostboxPalette.current
    if (state is MediaFetchResult.Unavailable || state is MediaFetchResult.Gone) {
        MediaErrorCard(
            msgId = item.msgId,
            fileIndex = item.fileIndex,
            result = state,
            onRetry = onRetry,
            modifier = modifier,
        )
        return
    }
    Box(
        modifier = modifier
            .height(height)
            .clip(RoundedCornerShape(12.dp))
            .background(rgb(palette.muted))
            .clickable(role = Role.Image, onClick = onClick)
            .testTag(MediaTags.imageTile(item.msgId, tileIndex)),
        contentAlignment = Alignment.Center,
    ) {
        when (state) {
            is MediaFetchResult.Ready -> {
                val bitmap = remember(state.path) {
                    val file = File(state.path)
                    if (file.isFile) {
                        runCatching { BitmapFactory.decodeFile(state.path)?.asImageBitmap() }.getOrNull()
                    } else {
                        null
                    }
                }
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap,
                        contentDescription = item.filename ?: "Image",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            Icons.Outlined.Image,
                            contentDescription = null,
                            tint = rgb(palette.mutedForeground),
                            modifier = Modifier.size(28.dp),
                        )
                        if (!item.filename.isNullOrBlank()) {
                            Text(
                                item.filename,
                                style = MaterialTheme.typography.labelSmall,
                                color = rgb(palette.mutedForeground),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 6.dp),
                            )
                        }
                    }
                }
            }
            is MediaFetchResult.Pending, null -> {
                CircularProgressIndicator(
                    color = rgb(palette.foreground),
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(22.dp),
                )
            }
            else -> Unit
        }
        if (overflowCount > 0) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0x9909090B))
                    .testTag(MediaTags.overflowBadge(item.msgId)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "+$overflowCount",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                )
            }
        }
    }
}

@Composable
private fun VideoAttachmentCard(
    message: MessageItem,
    video: MediaItemDescriptor,
    state: MediaFetchResult?,
    onClick: () -> Unit,
    onRetry: () -> Unit,
) {
    val palette = LocalPostboxPalette.current
    if (state is MediaFetchResult.Unavailable || state is MediaFetchResult.Gone) {
        MediaErrorCard(
            msgId = video.msgId,
            fileIndex = video.fileIndex,
            result = state,
            onRetry = onRetry,
        )
        return
    }
    val durationLabel = MediaActions.formatDuration(message.durationSecs ?: 24)
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = rgb(palette.secondary),
        border = BorderStroke(1.dp, rgb(palette.border)),
        modifier = Modifier
            .fillMaxWidth()
            .height(156.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .testTag(MediaTags.videoCard(video.msgId)),
    ) {
        Box(Modifier.fillMaxSize()) {
            Icon(
                Icons.Outlined.Videocam,
                contentDescription = null,
                tint = rgb(palette.mutedForeground).copy(alpha = 0.25f),
                modifier = Modifier.size(64.dp).align(Alignment.Center),
            )
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .align(Alignment.Center)
                    .clip(CircleShape)
                    .background(Color(0xCC09090B)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Filled.PlayArrow,
                    contentDescription = "Play video",
                    tint = Color.White,
                    modifier = Modifier.size(28.dp),
                )
            }
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = Color(0xCC09090B),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(8.dp),
            ) {
                Text(
                    durationLabel,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
            if (!video.filename.isNullOrBlank()) {
                Text(
                    video.filename,
                    style = MaterialTheme.typography.labelSmall,
                    color = rgb(palette.foreground),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = 10.dp, end = 64.dp, bottom = 10.dp),
                )
            }
        }
    }
}

@Composable
private fun DocumentAttachmentCard(
    item: MediaItemDescriptor,
    state: MediaFetchResult?,
    outgoing: Boolean,
    onClick: () -> Unit,
    onRetry: () -> Unit,
) {
    val palette = LocalPostboxPalette.current
    if (state is MediaFetchResult.Unavailable || state is MediaFetchResult.Gone) {
        MediaErrorCard(
            msgId = item.msgId,
            fileIndex = item.fileIndex,
            result = state,
            onRetry = onRetry,
        )
        return
    }
    val cardBg = rgb(if (outgoing) palette.accent else palette.card)
    val fg = rgb(if (outgoing) palette.bubbleOutgoingForeground else palette.foreground)
    val mutedFg = rgb(if (outgoing) palette.bubbleOutgoingMuted else palette.mutedForeground)
    val sizeText = MediaActions.formatFileSize(item.fileSize)
    val statusText = when (state) {
        is MediaFetchResult.Ready -> "Open"
        is MediaFetchResult.Pending, null -> "Tap to download"
        else -> ""
    }
    val subtitle = listOf(sizeText, statusText).filter { it.isNotBlank() }.joinToString(" · ")

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = cardBg,
        border = BorderStroke(1.dp, rgb(palette.border)),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .testTag(MediaTags.fileCard(item.msgId, item.fileIndex)),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(rgb(palette.muted)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Outlined.Description,
                    contentDescription = null,
                    tint = fg,
                    modifier = Modifier.size(20.dp),
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = item.filename ?: "Attachment",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = fg,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (subtitle.isNotBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = mutedFg,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
fun MediaErrorCard(
    msgId: String,
    fileIndex: Int?,
    result: MediaFetchResult,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPostboxPalette.current
    val isGone = result is MediaFetchResult.Gone
    val status = (result as? MediaFetchResult.Unavailable)?.status
    val title = if (isGone) {
        "Media expired"
    } else {
        (result as? MediaFetchResult.Unavailable)?.message?.ifBlank { "Media unavailable on Hub" }
            ?: "Media unavailable on Hub"
    }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = rgb(palette.card),
        border = BorderStroke(1.dp, rgb(palette.border)),
        modifier = modifier
            .fillMaxWidth()
            .testTag(MediaTags.errorCard(msgId, fileIndex)),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                Icons.Outlined.BrokenImage,
                contentDescription = null,
                tint = if (isGone) rgb(palette.mutedForeground) else rgb(palette.destructive),
                modifier = Modifier.size(20.dp),
            )
            Column(Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium,
                    color = rgb(palette.foreground),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (isGone) {
                    Text(
                        text = "410 Gone · Not retryable",
                        style = MaterialTheme.typography.labelSmall,
                        color = rgb(palette.mutedForeground),
                        modifier = Modifier.testTag(MediaTags.goneBadge(msgId, fileIndex)),
                    )
                } else if (status != null && status > 0) {
                    Text(
                        text = "HTTP $status",
                        style = MaterialTheme.typography.labelSmall,
                        color = rgb(palette.mutedForeground),
                    )
                }
            }
            if (!isGone) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = rgb(palette.muted),
                    border = BorderStroke(1.dp, rgb(palette.border)),
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .clickable(role = Role.Button, onClick = onRetry)
                        .testTag(MediaTags.retryButton(msgId, fileIndex)),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            Icons.Outlined.Refresh,
                            contentDescription = null,
                            tint = rgb(palette.foreground),
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            "Retry",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = rgb(palette.foreground),
                        )
                    }
                }
            }
        }
    }
}
