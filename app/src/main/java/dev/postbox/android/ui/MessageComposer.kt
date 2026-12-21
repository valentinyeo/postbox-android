package dev.postbox.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.postbox.android.data.MessageItem
import dev.postbox.android.ui.theme.LocalPostboxPalette
import dev.postbox.android.ui.theme.rgb

object ComposerTags {
    const val CONTAINER = "message-composer"
    const val PILL = "composer-pill"
    const val PLUS = "composer-plus"
    const val ATTACHMENT_MENU = "composer-attachment-menu"
    const val INPUT = "composer-input"
    const val MIC = "composer-mic"
    const val SEND = "composer-send"
    const val REPLY_BANNER = "composer-reply-banner"
    const val REPLY_CANCEL = "composer-reply-cancel"
}

@Composable
fun MessageComposer(
    text: String,
    placeholder: String,
    onTextChange: (String) -> Unit,
    onSend: () -> Unit,
    onVoiceClick: () -> Unit,
    onAttachmentStub: (String) -> Unit,
    modifier: Modifier = Modifier,
    replyTo: MessageItem? = null,
    onCancelReply: (() -> Unit)? = null,
    showPlusButton: Boolean = true,
    inputTag: String = ComposerTags.INPUT,
    sendTag: String = ComposerTags.SEND,
    applySystemInsets: Boolean = true,
) {
    val palette = LocalPostboxPalette.current
    var menuOpen by remember { mutableStateOf(false) }
    val sendReady = text.isNotBlank()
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
            AttachmentMenuStub(
                onSelect = { label ->
                    menuOpen = false
                    onAttachmentStub(label)
                },
            )
        }
        if (replyTo != null && onCancelReply != null) {
            ReplyPreviewBanner(replyTo = replyTo, onCancel = onCancelReply)
        }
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
                        .clickable(onClick = onVoiceClick)
                        .testTag(ComposerTags.MIC),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Outlined.Mic,
                        contentDescription = "Voice or dictation",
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
private fun AttachmentMenuStub(onSelect: (String) -> Unit) {
    val palette = LocalPostboxPalette.current
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = rgb(palette.popover),
        border = BorderStroke(1.dp, rgb(palette.border)),
        modifier = Modifier.fillMaxWidth().testTag(ComposerTags.ATTACHMENT_MENU),
    ) {
        Column(Modifier.padding(vertical = 4.dp)) {
            AttachmentStubRow("Photo or video", "Media sharing arrives in M4", Icons.Outlined.Image) {
                onSelect("Photo or video")
            }
            AttachmentStubRow("Document", "File attachments arrive in M4", Icons.Outlined.AttachFile) {
                onSelect("Document")
            }
        }
    }
}

@Composable
private fun AttachmentStubRow(
    title: String,
    subtitle: String,
    icon: ImageVector,
    onClick: () -> Unit,
) {
    val palette = LocalPostboxPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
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
