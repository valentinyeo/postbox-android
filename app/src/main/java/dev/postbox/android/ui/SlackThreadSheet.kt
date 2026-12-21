package dev.postbox.android.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.postbox.android.data.MessageItem
import dev.postbox.android.ui.theme.LocalPostboxPalette
import dev.postbox.android.ui.theme.rgb
import java.time.ZoneId

object SlackThreadTags {
    const val SHEET = "slack-thread-sheet"
    const val CLOSE = "slack-thread-close"
    const val REPLY_COUNT = "slack-thread-reply-count"
    const val BROADCAST_TOGGLE = "slack-thread-broadcast"
    const val INPUT = "slack-thread-input"
    const val SEND = "slack-thread-send"
}

@Composable
fun SlackThreadSheet(
    channelTitle: String,
    root: MessageItem,
    replies: List<MessageItem>,
    draft: String,
    broadcast: Boolean,
    zone: ZoneId,
    onClose: () -> Unit,
    onDraftChange: (String) -> Unit,
    onToggleBroadcast: () -> Unit,
    onSend: () -> Unit,
    onLongPressMessage: (MessageItem) -> Unit,
    onToggleReaction: (MessageItem, String) -> Unit,
    onRetryFailed: (MessageItem) -> Unit,
    onVoiceClick: () -> Unit,
    onAttachmentStub: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPostboxPalette.current
    BackHandler(onBack = onClose)

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(rgb(palette.background))
            .statusBarsPadding()
            .testTag(SlackThreadTags.SHEET),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
                .padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    "Thread",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = rgb(palette.foreground),
                )
                Text(
                    channelTitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = rgb(palette.mutedForeground),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = onClose, modifier = Modifier.testTag(SlackThreadTags.CLOSE)) {
                Icon(
                    Icons.Outlined.Close,
                    contentDescription = "Close thread",
                    tint = rgb(palette.foreground),
                )
            }
        }
        HorizontalDivider(color = rgb(palette.border))
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "root:${root.key}") {
                SlackMessageRow(
                    message = root,
                    threadSummary = null,
                    channelName = channelTitle,
                    zone = zone,
                    onLongPress = { onLongPressMessage(root) },
                    onToggleReaction = { emoji -> onToggleReaction(root, emoji) },
                    onOpenThread = null,
                    onRetryFailed = { onRetryFailed(root) },
                )
            }
            item(key = "divider") {
                val replyText = when (replies.size) {
                    0 -> "No replies yet"
                    1 -> "1 reply"
                    else -> "${replies.size} replies"
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        replyText,
                        style = MaterialTheme.typography.labelMedium,
                        color = rgb(palette.mutedForeground),
                        modifier = Modifier.testTag(SlackThreadTags.REPLY_COUNT),
                    )
                    Spacer(Modifier.width(10.dp))
                    HorizontalDivider(
                        color = rgb(palette.border),
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            items(replies, key = { "reply:${it.key}" }) { reply ->
                SlackMessageRow(
                    message = reply,
                    threadSummary = null,
                    channelName = channelTitle,
                    zone = zone,
                    onLongPress = { onLongPressMessage(reply) },
                    onToggleReaction = { emoji -> onToggleReaction(reply, emoji) },
                    onOpenThread = null,
                    onRetryFailed = { onRetryFailed(reply) },
                )
            }
        }
        HorizontalDivider(color = rgb(palette.border))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .toggleable(
                    value = broadcast,
                    role = Role.Checkbox,
                    onValueChange = { onToggleBroadcast() },
                )
                .padding(horizontal = 12.dp, vertical = 6.dp)
                .testTag(SlackThreadTags.BROADCAST_TOGGLE),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(
                checked = broadcast,
                onCheckedChange = null,
                colors = CheckboxDefaults.colors(
                    checkedColor = rgb(palette.primary),
                    checkmarkColor = rgb(palette.primaryForeground),
                    uncheckedColor = rgb(palette.mutedForeground),
                ),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                "Also send to $channelTitle",
                style = MaterialTheme.typography.bodySmall,
                color = rgb(palette.foreground),
            )
        }
        MessageComposer(
            text = draft,
            placeholder = "Reply in thread…",
            onTextChange = onDraftChange,
            onSend = onSend,
            onVoiceClick = onVoiceClick,
            onAttachmentStub = onAttachmentStub,
            showPlusButton = false,
            inputTag = SlackThreadTags.INPUT,
            sendTag = SlackThreadTags.SEND,
        )
    }
}
