package dev.postbox.android.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.postbox.android.data.MediaActions
import dev.postbox.android.data.MessageItem
import dev.postbox.android.data.RecordingMode
import dev.postbox.android.data.StagedAttachment
import dev.postbox.android.data.VoiceRecordingState
import dev.postbox.android.ui.theme.LocalPostboxPalette
import dev.postbox.android.ui.theme.rgb
import java.io.File

object ComposerTags {
    const val CONTAINER = "message-composer"
    const val PILL = "composer-pill"
    const val PLUS = "composer-plus"
    const val ATTACHMENT_MENU = "composer-attachment-menu"
    const val PICK_PHOTO = "composer-pick-photo"
    const val PICK_CAMERA = "composer-pick-camera"
    const val PICK_DOCUMENT = "composer-pick-document"
    const val PICK_VOICE_NOTE = "composer-pick-voice-note"
    const val STAGED_STRIP = "composer-staged-strip"
    const val INPUT = "composer-input"
    const val MIC = "composer-mic"
    const val SEND = "composer-send"
    const val REPLY_BANNER = "composer-reply-banner"
    const val REPLY_CANCEL = "composer-reply-cancel"
    const val RECORDING_BAR = "composer-recording-bar"
    const val RECORDING_WAVEFORM = "composer-recording-waveform"
    const val RECORDING_CANCEL = "composer-recording-cancel"
    const val RECORDING_LOCK = "composer-recording-lock"
    const val RECORDING_SEND = "composer-recording-send"

    fun removeStaged(id: String): String = "composer-remove-staged-$id"
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MessageComposer(
    text: String,
    placeholder: String,
    onTextChange: (String) -> Unit,
    onSend: () -> Unit,
    onVoiceClick: () -> Unit,
    onAttachmentStub: (String) -> Unit = {},
    modifier: Modifier = Modifier,
    replyTo: MessageItem? = null,
    onCancelReply: (() -> Unit)? = null,
    stagedAttachments: List<StagedAttachment> = emptyList(),
    onRemoveStagedAttachment: (String) -> Unit = {},
    onPickPhotoVideo: (() -> Unit)? = null,
    onPickCamera: (() -> Unit)? = null,
    onPickDocument: (() -> Unit)? = null,
    onStartVoiceNoteRecording: (() -> Unit)? = null,
    recordingState: VoiceRecordingState = VoiceRecordingState.Idle,
    onCancelRecording: () -> Unit = {},
    onToggleRecordingLock: () -> Unit = {},
    onFinishRecording: () -> Unit = {},
    showPlusButton: Boolean = true,
    inputTag: String = ComposerTags.INPUT,
    sendTag: String = ComposerTags.SEND,
    applySystemInsets: Boolean = true,
) {
    val palette = LocalPostboxPalette.current
    var menuOpen by remember { mutableStateOf(false) }
    val sendReady = text.isNotBlank() || stagedAttachments.isNotEmpty()
    val containerModifier = modifier
        .fillMaxWidth()
        .background(rgb(palette.background))
        .let { if (applySystemInsets) it.navigationBarsPadding().imePadding() else it }
        .padding(horizontal = 12.dp, vertical = 8.dp)
        .testTag(ComposerTags.CONTAINER)

    Column(
        modifier = containerModifier,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (menuOpen) {
            AttachmentMenu(
                onPhotoVideo = {
                    menuOpen = false
                    if (onPickPhotoVideo != null) onPickPhotoVideo() else onAttachmentStub("Photo or video")
                },
                onCamera = {
                    menuOpen = false
                    if (onPickCamera != null) onPickCamera() else onAttachmentStub("Camera")
                },
                onDocument = {
                    menuOpen = false
                    if (onPickDocument != null) onPickDocument() else onAttachmentStub("Document")
                },
                onVoiceNote = {
                    menuOpen = false
                    if (onStartVoiceNoteRecording != null) onStartVoiceNoteRecording() else onVoiceClick()
                },
            )
        }
        if (stagedAttachments.isNotEmpty()) {
            StagedAttachmentsStrip(
                attachments = stagedAttachments,
                onRemove = onRemoveStagedAttachment,
            )
        }
        if (replyTo != null && onCancelReply != null) {
            ReplyPreviewBanner(replyTo = replyTo, onCancel = onCancelReply)
        }
        when (recordingState) {
            is VoiceRecordingState.Recording -> {
                RecordingBar(
                    state = recordingState,
                    onCancel = onCancelRecording,
                    onToggleLock = onToggleRecordingLock,
                    onFinish = onFinishRecording,
                )
            }
            is VoiceRecordingState.Processing -> {
                ProcessingAudioBar(mode = recordingState.mode)
            }
            VoiceRecordingState.Idle -> {
                Surface(
                    shape = RoundedCornerShape(26.dp),
                    color = rgb(palette.card),
                    border = BorderStroke(1.dp, rgb(palette.border)),
                    modifier = Modifier.fillMaxWidth().testTag(ComposerTags.PILL),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 6.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.Bottom,
                    ) {
                        if (showPlusButton) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .background(rgb(palette.muted))
                                    .clickable { menuOpen = !menuOpen }
                                    .testTag(ComposerTags.PLUS),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    if (menuOpen) Icons.Outlined.Close else Icons.Outlined.Add,
                                    contentDescription = if (menuOpen) "Close attachments" else "Add attachment",
                                    tint = rgb(palette.foreground),
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                        } else {
                            Spacer(Modifier.width(10.dp))
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .padding(vertical = 8.dp),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            if (text.isEmpty()) {
                                Text(
                                    placeholder,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = rgb(palette.mutedForeground),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            BasicTextField(
                                value = text,
                                onValueChange = onTextChange,
                                textStyle = MaterialTheme.typography.bodyMedium.copy(color = rgb(palette.foreground)),
                                cursorBrush = SolidColor(rgb(palette.foreground)),
                                maxLines = 5,
                                modifier = Modifier.fillMaxWidth().testTag(inputTag),
                            )
                        }
                        Spacer(Modifier.width(4.dp))
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .combinedClickable(
                                    onClick = onVoiceClick,
                                    onLongClick = onStartVoiceNoteRecording ?: onVoiceClick,
                                    onLongClickLabel = "Record voice note",
                                )
                                .testTag(ComposerTags.MIC),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Outlined.Mic,
                                contentDescription = "Dictate or hold for voice note",
                                tint = rgb(palette.mutedForeground),
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        Spacer(Modifier.width(4.dp))
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(rgb(if (sendReady) palette.primary else palette.muted))
                                .clickable(enabled = sendReady, onClick = onSend)
                                .testTag(sendTag),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.Send,
                                contentDescription = "Send",
                                tint = rgb(if (sendReady) palette.primaryForeground else palette.mutedForeground),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RecordingBar(
    state: VoiceRecordingState.Recording,
    onCancel: () -> Unit,
    onToggleLock: () -> Unit,
    onFinish: () -> Unit,
) {
    val palette = LocalPostboxPalette.current
    val isVoiceNote = state.mode == RecordingMode.VoiceNote
    var dragAccumulated by remember { mutableFloatStateOf(0f) }
    val liveBars = if (state.amplitudes.isNotEmpty()) {
        state.amplitudes
    } else {
        listOf(0.22f, 0.45f, 0.72f, 0.50f, 0.85f, 0.38f, 0.62f, 0.44f, 0.78f, 0.30f)
    }

    Surface(
        shape = RoundedCornerShape(26.dp),
        color = rgb(palette.card),
        border = BorderStroke(1.dp, rgb(palette.destructive)),
        modifier = Modifier
            .fillMaxWidth()
            .pointerInput(state.locked) {
                detectHorizontalDragGestures(
                    onDragEnd = { dragAccumulated = 0f },
                    onHorizontalDrag = { _, dragAmount ->
                        if (!state.locked) {
                            dragAccumulated += dragAmount
                            if (dragAccumulated < -120f) {
                                dragAccumulated = 0f
                                onCancel()
                            }
                        }
                    },
                )
            }
            .testTag(ComposerTags.RECORDING_BAR),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            IconButton(
                onClick = onCancel,
                modifier = Modifier.size(34.dp).testTag(ComposerTags.RECORDING_CANCEL),
            ) {
                Icon(
                    Icons.Outlined.DeleteOutline,
                    contentDescription = "Cancel recording",
                    tint = rgb(palette.destructive),
                    modifier = Modifier.size(20.dp),
                )
            }
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(rgb(palette.destructive)),
            )
            Column(Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = if (isVoiceNote) "Voice note (Ogg Opus)" else "Dictating…",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = rgb(palette.foreground),
                    )
                    Text(
                        text = MediaActions.formatDurationMs(state.elapsedMs),
                        style = MaterialTheme.typography.labelSmall,
                        color = rgb(palette.mutedForeground),
                    )
                }
                Spacer(Modifier.height(4.dp))
                VoiceWaveformBars(
                    bars = liveBars,
                    progress = 1f,
                    playedColor = rgb(palette.destructive),
                    unplayedColor = rgb(palette.mutedForeground),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(22.dp)
                        .testTag(ComposerTags.RECORDING_WAVEFORM),
                )
            }
            if (isVoiceNote) {
                IconButton(
                    onClick = onToggleLock,
                    modifier = Modifier.size(34.dp).testTag(ComposerTags.RECORDING_LOCK),
                ) {
                    Icon(
                        if (state.locked) Icons.Outlined.Lock else Icons.Outlined.LockOpen,
                        contentDescription = if (state.locked) "Recording locked" else "Lock recording",
                        tint = rgb(if (state.locked) palette.primary else palette.mutedForeground),
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(rgb(palette.primary))
                    .clickable(role = Role.Button, onClick = onFinish)
                    .testTag(ComposerTags.RECORDING_SEND),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (isVoiceNote) Icons.AutoMirrored.Filled.Send else Icons.Outlined.Check,
                    contentDescription = if (isVoiceNote) "Send voice note" else "Transcribe dictation",
                    tint = rgb(palette.primaryForeground),
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun ProcessingAudioBar(mode: RecordingMode) {
    val palette = LocalPostboxPalette.current
    Surface(
        shape = RoundedCornerShape(26.dp),
        color = rgb(palette.card),
        border = BorderStroke(1.dp, rgb(palette.border)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            CircularProgressIndicator(
                color = rgb(palette.primary),
                strokeWidth = 2.dp,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = if (mode == RecordingMode.VoiceNote) "Encoding Ogg Opus…" else "Transcribing dictation…",
                style = MaterialTheme.typography.bodySmall,
                color = rgb(palette.foreground),
            )
        }
    }
}

@Composable
private fun StagedAttachmentsStrip(
    attachments: List<StagedAttachment>,
    onRemove: (String) -> Unit,
) {
    val palette = LocalPostboxPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .testTag(ComposerTags.STAGED_STRIP),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        attachments.forEach { item ->
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = rgb(palette.card),
                border = BorderStroke(1.dp, rgb(palette.border)),
            ) {
                Row(
                    modifier = Modifier.padding(start = 8.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val thumb = remember(item.filePath) {
                        if (item.mediaKind == "image" && File(item.filePath).isFile) {
                            runCatching { BitmapFactory.decodeFile(item.filePath)?.asImageBitmap() }.getOrNull()
                        } else {
                            null
                        }
                    }
                    if (thumb != null) {
                        Image(
                            bitmap = thumb,
                            contentDescription = item.filename,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.size(36.dp).clip(RoundedCornerShape(8.dp)),
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(rgb(palette.muted)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                if (item.mediaKind == "image") Icons.Outlined.Image else Icons.Outlined.Description,
                                contentDescription = null,
                                tint = rgb(palette.foreground),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    Column(Modifier.widthIn(max = 140.dp)) {
                        Text(
                            item.filename,
                            style = MaterialTheme.typography.labelMedium,
                            color = rgb(palette.foreground),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            MediaActions.formatFileSize(item.fileSize),
                            style = MaterialTheme.typography.labelSmall,
                            color = rgb(palette.mutedForeground),
                        )
                    }
                    IconButton(
                        onClick = { onRemove(item.id) },
                        modifier = Modifier.size(28.dp).testTag(ComposerTags.removeStaged(item.id)),
                    ) {
                        Icon(
                            Icons.Outlined.Close,
                            contentDescription = "Remove attachment",
                            tint = rgb(palette.mutedForeground),
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ReplyPreviewBanner(replyTo: MessageItem, onCancel: () -> Unit) {
    val palette = LocalPostboxPalette.current
    val sender = if (replyTo.fromMe) "You" else replyTo.senderName.ifBlank { "Message" }
    val snippet = replyTo.body.ifBlank { replyTo.filename ?: "[Media]" }
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = rgb(palette.card),
        border = BorderStroke(1.dp, rgb(palette.border)),
        modifier = Modifier.fillMaxWidth().testTag(ComposerTags.REPLY_BANNER),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .width(3.dp)
                    .height(34.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(rgb(palette.primary)),
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "Replying to $sender",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = rgb(palette.foreground),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    snippet,
                    style = MaterialTheme.typography.bodySmall,
                    color = rgb(palette.mutedForeground),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(
                onClick = onCancel,
                modifier = Modifier.size(32.dp).testTag(ComposerTags.REPLY_CANCEL),
            ) {
                Icon(
                    Icons.Outlined.Close,
                    contentDescription = "Cancel reply",
                    tint = rgb(palette.mutedForeground),
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun AttachmentMenu(
    onPhotoVideo: () -> Unit,
    onCamera: () -> Unit,
    onDocument: () -> Unit,
    onVoiceNote: () -> Unit,
) {
    val palette = LocalPostboxPalette.current
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = rgb(palette.popover),
        border = BorderStroke(1.dp, rgb(palette.border)),
        modifier = Modifier.fillMaxWidth().testTag(ComposerTags.ATTACHMENT_MENU),
    ) {
        Column(Modifier.padding(vertical = 4.dp)) {
            AttachmentMenuRow(
                title = "Photo or video",
                subtitle = "Pick from gallery",
                icon = Icons.Outlined.Image,
                tag = ComposerTags.PICK_PHOTO,
                onClick = onPhotoVideo,
            )
            AttachmentMenuRow(
                title = "Camera",
                subtitle = "Take a photo now",
                icon = Icons.Outlined.PhotoCamera,
                tag = ComposerTags.PICK_CAMERA,
                onClick = onCamera,
            )
            AttachmentMenuRow(
                title = "Document",
                subtitle = "Attach any file",
                icon = Icons.Outlined.AttachFile,
                tag = ComposerTags.PICK_DOCUMENT,
                onClick = onDocument,
            )
            AttachmentMenuRow(
                title = "Voice note",
                subtitle = "Record 24 kbps Ogg Opus",
                icon = Icons.Outlined.GraphicEq,
                tag = ComposerTags.PICK_VOICE_NOTE,
                onClick = onVoiceNote,
            )
        }
    }
}

@Composable
private fun AttachmentMenuRow(
    title: String,
    subtitle: String,
    icon: ImageVector,
    tag: String,
    onClick: () -> Unit,
) {
    val palette = LocalPostboxPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = rgb(palette.foreground), modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(12.dp))
        Column {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = rgb(palette.foreground))
            Text(subtitle, style = MaterialTheme.typography.labelSmall, color = rgb(palette.mutedForeground))
        }
    }
}
