package dev.postbox.android.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AlarmOn
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Bedtime
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Unarchive
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxDefaults
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.postbox.android.data.ChatItem
import dev.postbox.android.data.HibernatePresets
import dev.postbox.android.data.InboxTab
import dev.postbox.android.data.ProviderKind
import dev.postbox.android.ui.theme.ARCHIVE_SWIPE
import dev.postbox.android.ui.theme.ARCHIVE_SWIPE_FOREGROUND
import dev.postbox.android.ui.theme.LocalPostboxPalette
import dev.postbox.android.ui.theme.ProviderBadges
import dev.postbox.android.ui.theme.rgb
import java.time.ZoneId

class RowContext(
    val tab: InboxTab,
    val showPins: Boolean,
    val nowUnix: Long,
    val zone: ZoneId,
)

@Composable
fun InboxChatRow(
    chat: ChatItem,
    context: RowContext,
    avatar: ByteArray?,
    actions: InboxActions,
) {
    when (context.tab) {
        InboxTab.Inbox, InboxTab.Accounts -> SwipeArchiveRow(chat, onArchive = actions.onSwipeArchive) {
            ChatRowBody(chat, context, avatar, onClick = actions.onOpenChat, onLongPress = actions.onOpenActions)
        }
        InboxTab.Hibernated -> ChatRowBody(chat, context, avatar, onClick = actions.onOpenChat, onLongPress = actions.onOpenActions) {
            FilledTonalButton(
                onClick = { actions.onWakeNow(chat) },
                contentPadding = PaddingValues(horizontal = 12.dp),
                modifier = Modifier.height(32.dp).testTag(InboxTags.wakeNow(chat)),
            ) {
                Icon(Icons.Outlined.AlarmOn, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Wake now", style = MaterialTheme.typography.labelMedium)
            }
        }
        InboxTab.Archived -> ChatRowBody(chat, context, avatar, onClick = actions.onOpenChat, onLongPress = null) {
            OutlinedButton(
                onClick = { actions.onUnarchive(chat) },
                contentPadding = PaddingValues(horizontal = 12.dp),
                modifier = Modifier.height(32.dp).testTag(InboxTags.unarchive(chat)),
            ) {
                Icon(Icons.Outlined.Unarchive, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Unarchive", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
private fun SwipeArchiveRow(chat: ChatItem, onArchive: (ChatItem) -> Unit, content: @Composable () -> Unit) {
    val state = rememberSwipeToDismissBoxState(
        initialValue = SwipeToDismissBoxValue.Settled,
        positionalThreshold = SwipeToDismissBoxDefaults.positionalThreshold,
    )
    LaunchedEffect(chat.key, chat.archived) {
        if (!chat.archived && state.currentValue != SwipeToDismissBoxValue.Settled) {
            state.snapTo(SwipeToDismissBoxValue.Settled)
        }
    }
    SwipeToDismissBox(
        state = state,
        backgroundContent = { ArchiveBackground(state.dismissDirection == SwipeToDismissBoxValue.EndToStart) },
        modifier = Modifier.semantics {
            customActions = listOf(CustomAccessibilityAction("Archive") { onArchive(chat); true })
        },
        enableDismissFromStartToEnd = false,
        enableDismissFromEndToStart = true,
        onDismiss = { value -> if (value == SwipeToDismissBoxValue.EndToStart) onArchive(chat) },
    ) {
        content()
    }
}

@Composable
private fun ArchiveBackground(visible: Boolean) {
    Row(
        modifier = Modifier
            .fillMaxSize()
            .background(rgb(if (visible) ARCHIVE_SWIPE else LocalPostboxPalette.current.background))
            .padding(horizontal = 24.dp)
            .testTag(InboxTags.SWIPE_ARCHIVE),
        horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (visible) {
            Text("Archive", color = rgb(ARCHIVE_SWIPE_FOREGROUND), fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.width(8.dp))
            Icon(Icons.Outlined.Archive, contentDescription = null, tint = rgb(ARCHIVE_SWIPE_FOREGROUND))
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChatRowBody(
    chat: ChatItem,
    context: RowContext,
    avatar: ByteArray?,
    onClick: (ChatItem) -> Unit,
    onLongPress: ((ChatItem) -> Unit)?,
    trailing: (@Composable () -> Unit)? = null,
) {
    val palette = LocalPostboxPalette.current
    val unread = chat.unreadCount > 0
    val muted = rgb(palette.mutedForeground)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(rgb(palette.background))
            .combinedClickable(
                onClickLabel = "Open chat",
                onLongClickLabel = if (onLongPress != null) "Chat actions" else null,
                onLongClick = onLongPress?.let { open -> { open(chat) } },
                onClick = { onClick(chat) },
            )
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .testTag(InboxTags.chatRow(chat)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ChatAvatar(chat, avatar)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    displayTitle(chat),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (unread) FontWeight.Bold else FontWeight.Medium,
                    color = rgb(palette.foreground),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (context.showPins && chat.pinned) {
                    Icon(
                        Icons.Outlined.PushPin,
                        contentDescription = "Pinned",
                        tint = muted,
                        modifier = Modifier.padding(start = 6.dp).size(14.dp),
                    )
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    shortTime(chat.lastMessageTs, context.zone),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (unread) rgb(palette.foreground) else muted,
                )
            }
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    chat.lastMessagePreview,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (unread) rgb(palette.foreground) else muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (unread) {
                    Spacer(Modifier.width(8.dp))
                    UnreadCount(chat.unreadCount)
                }
            }
            StatusBadges(chat, context)
        }
        if (trailing != null) {
            Spacer(Modifier.width(10.dp))
            trailing()
        }
    }
}

@Composable
private fun StatusBadges(chat: ChatItem, context: RowContext) {
    val palette = LocalPostboxPalette.current
    val wake = chat.hibernatedUntil
    if (wake != null && context.tab == InboxTab.Hibernated) {
        val label = HibernatePresets.wakeLabel(wake, context.nowUnix, context.zone)
        val suffix = if (chat.hibernatedByWorkspace) " · workspace" else ""
        Spacer(Modifier.height(6.dp))
        StatusPill(label + suffix, Icons.Outlined.Bedtime, palette.primary, InboxTags.wakeBadge(chat))
    }
    if (chat.archivedForever && context.tab == InboxTab.Archived) {
        Spacer(Modifier.height(6.dp))
        StatusPill("Archived forever", Icons.Outlined.DeleteForever, palette.destructive, InboxTags.foreverBadge(chat))
    }
}

@Composable
private fun StatusPill(text: String, icon: ImageVector, tint: Int, tag: String) {
    val palette = LocalPostboxPalette.current
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(rgb(palette.accent))
            .padding(horizontal = 8.dp, vertical = 2.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = rgb(tint), modifier = Modifier.size(12.dp))
        Spacer(Modifier.width(4.dp))
        Text(text, style = MaterialTheme.typography.labelSmall, color = rgb(palette.foreground))
    }
}

@Composable
fun ChatAvatar(chat: ChatItem, avatar: ByteArray?, size: Int = 44) {
    val palette = LocalPostboxPalette.current
    val shape = if (chat.isSlackChannel) RoundedCornerShape(10.dp) else CircleShape
    val image = remember(avatar) { avatar?.let(::decodeAvatar) }
    Box(Modifier.size((size + 2).dp)) {
        Box(
            modifier = Modifier.size(size.dp).clip(shape).background(rgb(palette.accent)),
            contentAlignment = Alignment.Center,
        ) {
            if (image != null) {
                Image(image, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            } else {
                Text(
                    if (chat.isSlackChannel) "#" else initials(chat.title),
                    fontWeight = FontWeight.SemiBold,
                    color = rgb(palette.foreground),
                )
            }
        }
        ProviderBadge(chat.provider, Modifier.align(Alignment.BottomEnd))
    }
}

private fun decodeAvatar(bytes: ByteArray): ImageBitmap? =
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()

@Composable
fun ProviderBadge(provider: ProviderKind, modifier: Modifier = Modifier, size: Int = 18) {
    val palette = LocalPostboxPalette.current
    Box(
        modifier = modifier
            .offset(x = 2.dp, y = 2.dp)
            .size(size.dp)
            .clip(CircleShape)
            .background(rgb(ProviderBadges.color(provider)))
            .border(1.5.dp, rgb(palette.background), CircleShape)
            .testTag(InboxTags.PROVIDER_BADGE)
            .semantics { contentDescription = provider.displayName },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            ProviderBadges.glyph(provider),
            color = rgb(ProviderBadges.foreground(provider)),
            fontSize = (size / 2).sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
    }
}

@Composable
fun UnreadCount(count: Int) {
    val palette = LocalPostboxPalette.current
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(rgb(palette.primary))
            .padding(horizontal = 7.dp, vertical = 1.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            if (count > 99) "99+" else count.toString(),
            color = rgb(palette.primaryForeground),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
        )
    }
}
