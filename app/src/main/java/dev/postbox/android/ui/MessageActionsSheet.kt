package dev.postbox.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Reply
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AddReaction
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.postbox.android.data.ChatItem
import dev.postbox.android.data.MessageItem
import dev.postbox.android.data.MessageReadStatus
import dev.postbox.android.data.ProviderKind
import dev.postbox.android.data.ThreadHelpers
import dev.postbox.android.ui.theme.LocalPostboxPalette
import dev.postbox.android.ui.theme.rgb

object MessageActionTags {
    const val SHEET = "message-actions-sheet"
    const val REPLY = "msg-action-reply"
    const val REACT = "msg-action-react"
    const val COPY_TEXT = "msg-action-copy-text"
    const val COPY_LINK = "msg-action-copy-link"
    const val COPY_SLACK_PERMALINK = "msg-action-copy-slack-permalink"
    const val DELETE = "msg-action-delete"
    const val RESEND = "msg-action-resend"
    const val EMOJI_PICKER = "emoji-picker-sheet"
    const val EMOJI_MORE = "msg-action-emoji-more"

    fun quickEmoji(emoji: String): String = "quick-emoji-$emoji"

    fun recentEmoji(emoji: String): String = "recent-emoji-$emoji"

    fun pickerEmoji(emoji: String): String = "picker-emoji-$emoji"
}

@Composable
fun MessageActionsSheetContent(
    chat: ChatItem,
    message: MessageItem,
    onReply: () -> Unit,
    onOpenReactionPicker: () -> Unit,
    onQuickReact: (String) -> Unit,
    onCopyText: () -> Unit,
    onCopyLink: (String) -> Unit,
    onCopySlackPermalink: () -> Unit,
    onDelete: () -> Unit,
    onResend: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPostboxPalette.current
    val url = if (message.deleted) null else ThreadHelpers.firstUrl(message.body)
    val canCopyText = !message.deleted && message.body.isNotBlank()
    val isSlack = chat.provider == ProviderKind.Slack
    val canSlackPermalink = isSlack && !message.deleted && message.readStatus != MessageReadStatus.Failed
    val canDelete = message.fromMe && !message.deleted
    val isFailed = message.readStatus == MessageReadStatus.Failed

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(bottom = 24.dp)
            .testTag(MessageActionTags.SHEET),
    ) {
        if (!message.deleted) {
            QuickReactionBar(
                message = message,
                onReact = onQuickReact,
                onOpenMore = onOpenReactionPicker,
            )
            HorizontalDivider(color = rgb(palette.border), modifier = Modifier.padding(vertical = 6.dp))
        }
        val replyLabel = if (chat.isSlackChannel) "Reply in thread" else "Reply"
        val replyIcon = if (chat.isSlackChannel) Icons.Outlined.Forum else Icons.AutoMirrored.Outlined.Reply
        MessageActionRow(
            title = replyLabel,
            icon = replyIcon,
            tag = MessageActionTags.REPLY,
            onClick = onReply,
        )
        if (!message.deleted) {
            MessageActionRow(
                title = "React",
                icon = Icons.Outlined.AddReaction,
                tag = MessageActionTags.REACT,
                onClick = onOpenReactionPicker,
            )
        }
        if (canCopyText) {
            MessageActionRow(
                title = "Copy text",
                icon = Icons.Outlined.ContentCopy,
                tag = MessageActionTags.COPY_TEXT,
                onClick = onCopyText,
            )
        }
        if (url != null) {
            MessageActionRow(
                title = "Copy link",
                subtitle = url,
                icon = Icons.Outlined.Link,
                tag = MessageActionTags.COPY_LINK,
                onClick = { onCopyLink(url) },
            )
        }
        if (canSlackPermalink) {
            MessageActionRow(
                title = "Copy Slack permalink",
                icon = Icons.Outlined.Link,
                tag = MessageActionTags.COPY_SLACK_PERMALINK,
                onClick = onCopySlackPermalink,
            )
        }
        if (isFailed) {
            MessageActionRow(
                title = "Resend failed message",
                icon = Icons.Outlined.Refresh,
                tag = MessageActionTags.RESEND,
                onClick = onResend,
            )
        }
        if (canDelete) {
            HorizontalDivider(color = rgb(palette.border), modifier = Modifier.padding(vertical = 4.dp))
            MessageActionRow(
                title = "Delete for everyone",
                icon = Icons.Outlined.DeleteOutline,
                tag = MessageActionTags.DELETE,
                destructive = true,
                onClick = onDelete,
            )
        }
    }
}

@Composable
private fun QuickReactionBar(
    message: MessageItem,
    onReact: (String) -> Unit,
    onOpenMore: () -> Unit,
) {
    val palette = LocalPostboxPalette.current
    val mine = message.reactions.filter { it.fromMe }.map { it.emoji }.toSet()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ThreadHelpers.QUICK_REACTIONS.forEach { emoji ->
            val selected = emoji in mine
            Surface(
                shape = CircleShape,
                color = rgb(if (selected) palette.accent else palette.muted),
                border = if (selected) BorderStroke(1.dp, rgb(palette.primary)) else null,
                modifier = Modifier
                    .size(40.dp)
                    .clickable(role = Role.Button) { onReact(emoji) }
                    .testTag(MessageActionTags.quickEmoji(emoji)),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(emoji, fontSize = 20.sp)
                }
            }
        }
        Surface(
            shape = CircleShape,
            color = rgb(palette.muted),
            modifier = Modifier
                .size(40.dp)
                .clickable(role = Role.Button, onClick = onOpenMore)
                .testTag(MessageActionTags.EMOJI_MORE),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    Icons.Outlined.Add,
                    contentDescription = "More reactions",
                    tint = rgb(palette.foreground),
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun MessageActionRow(
    title: String,
    icon: ImageVector,
    tag: String,
    subtitle: String? = null,
    destructive: Boolean = false,
    onClick: () -> Unit,
) {
    val palette = LocalPostboxPalette.current
    val tint = rgb(if (destructive) palette.destructive else palette.foreground)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 12.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = tint, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            if (subtitle != null) {
                Text(
                    subtitle,
                    color = rgb(palette.mutedForeground),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EmojiReactionPickerContent(
    message: MessageItem,
    recentEmojis: List<String>,
    onSelectEmoji: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPostboxPalette.current
    val mine = message.reactions.filter { it.fromMe }.map { it.emoji }.toSet()
    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp)
            .padding(bottom = 24.dp)
            .testTag(MessageActionTags.EMOJI_PICKER),
    ) {
        Text(
            "React",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = rgb(palette.foreground),
        )
        Spacer(Modifier.height(12.dp))
        if (recentEmojis.isNotEmpty()) {
            PickerSectionTitle("Recents")
            Spacer(Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                recentEmojis.forEach { emoji ->
                    EmojiChoiceButton(
                        emoji = emoji,
                        selected = emoji in mine,
                        tag = MessageActionTags.recentEmoji(emoji),
                    ) { onSelectEmoji(emoji) }
                }
            }
            Spacer(Modifier.height(14.dp))
        }
        ThreadHelpers.EMOJI_CATEGORIES.forEach { category ->
            PickerSectionTitle(category.title)
            Spacer(Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                category.emojis.forEach { emoji ->
                    EmojiChoiceButton(
                        emoji = emoji,
                        selected = emoji in mine,
                        tag = MessageActionTags.pickerEmoji(emoji),
                    ) { onSelectEmoji(emoji) }
                }
            }
            Spacer(Modifier.height(14.dp))
        }
    }
}

@Composable
private fun PickerSectionTitle(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.labelLarge,
        color = rgb(LocalPostboxPalette.current.mutedForeground),
    )
}

@Composable
private fun EmojiChoiceButton(
    emoji: String,
    selected: Boolean,
    tag: String,
    onClick: () -> Unit,
) {
    val palette = LocalPostboxPalette.current
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = rgb(if (selected) palette.accent else palette.muted),
        border = if (selected) BorderStroke(1.dp, rgb(palette.primary)) else null,
        modifier = Modifier
            .size(42.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .testTag(tag),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(emoji, fontSize = 20.sp)
        }
    }
}
