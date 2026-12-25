package dev.postbox.android.notifications

import dev.postbox.android.data.ChatItem
import dev.postbox.android.data.MessageItem
import dev.postbox.android.ui.displayTitle
import java.time.Instant
import java.time.OffsetDateTime

data class NotificationLine(
    val senderKey: String,
    val senderName: String,
    val text: String,
    val timeMillis: Long,
    val fromMe: Boolean = false,
)

data class ChatNotification(
    val key: ChatKey,
    val title: String,
    val providerLabel: String,
    val accountLabel: String,
    val isGroup: Boolean,
    val unreadCount: Int,
    val lines: List<NotificationLine>,
    val latestIncomingId: String?,
) {
    val subText: String
        get() = if (accountLabel.isBlank() || accountLabel == providerLabel) providerLabel else "$providerLabel · $accountLabel"
}

object NotificationPolicy {
    const val MAX_LINES = 6

    fun isHibernated(chat: ChatItem, nowUnix: Long): Boolean = chat.hibernatedUntil?.let { it > nowUnix } == true

    fun chatAllowed(chat: ChatItem, nowUnix: Long): Boolean =
        chat.provider.visibleInV1 && !chat.archived && !chat.archivedForever && !isHibernated(chat, nowUnix)

    fun shouldNotify(chat: ChatItem, message: MessageItem, nowUnix: Long): Boolean =
        chatAllowed(chat, nowUnix) && !message.fromMe && !message.deleted

    fun plan(chat: ChatItem, messages: List<MessageItem>, accountLabel: String, nowUnix: Long): ChatNotification? {
        if (!chatAllowed(chat, nowUnix) || chat.unreadCount <= 0) return null
        val stack = messages
            .takeLastWhile { !it.fromMe }
            .filter { shouldNotify(chat, it, nowUnix) }
            .takeLast(minOf(chat.unreadCount, MAX_LINES))
        if (stack.isEmpty()) return null
        return conversation(chat, stack, accountLabel, nowUnix)
    }

    fun conversation(
        chat: ChatItem,
        messages: List<MessageItem>,
        accountLabel: String,
        nowUnix: Long,
        extra: NotificationLine? = null,
    ): ChatNotification {
        val visible = messages.filterNot { it.deleted }.takeLast(MAX_LINES)
        val lines = visible.map { it.toLine(nowUnix) } + listOfNotNull(extra)
        return ChatNotification(
            key = ChatKey.of(chat),
            title = displayTitle(chat),
            providerLabel = chat.provider.displayName,
            accountLabel = accountLabel,
            isGroup = chat.isGroup,
            unreadCount = chat.unreadCount,
            lines = lines.takeLast(MAX_LINES),
            latestIncomingId = visible.lastOrNull { !it.fromMe }?.msgId,
        )
    }

    fun previewText(message: MessageItem): String {
        if (message.body.isNotBlank()) return message.body.trim()
        return when (message.mediaKind?.lowercase()) {
            "image" -> "Photo"
            "video" -> "Video"
            "voice", "audio" -> "Voice note"
            "sticker" -> "Sticker"
            "gif" -> "GIF"
            null, "" -> "Message"
            else -> message.filename?.takeIf { it.isNotBlank() } ?: "Attachment"
        }
    }

    fun timeMillis(ts: String, fallbackUnix: Long): Long {
        val raw = ts.trim()
        raw.toDoubleOrNull()?.let { return (it * 1_000).toLong() }
        val normalized = raw.replace(' ', 'T')
        val instant = runCatching { Instant.parse(normalized) }.getOrNull()
            ?: runCatching { OffsetDateTime.parse(normalized).toInstant() }.getOrNull()
            ?: runCatching { Instant.parse("${normalized}Z") }.getOrNull()
        return instant?.toEpochMilli() ?: (fallbackUnix * 1_000)
    }

    private fun MessageItem.toLine(nowUnix: Long) = NotificationLine(
        senderKey = senderId.ifBlank { senderName },
        senderName = if (fromMe) "You" else senderName.ifBlank { provider.displayName },
        text = previewText(this),
        timeMillis = timeMillis(ts, nowUnix),
        fromMe = fromMe,
    )
}
