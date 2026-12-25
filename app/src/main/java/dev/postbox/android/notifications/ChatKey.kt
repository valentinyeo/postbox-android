package dev.postbox.android.notifications

import android.content.Context
import android.content.Intent
import dev.postbox.android.MainActivity
import dev.postbox.android.data.ChatItem
import dev.postbox.android.data.PostboxRepository
import dev.postbox.android.data.ProviderKind
import dev.postbox.android.data.findChat

data class ChatKey(val provider: ProviderKind, val accountId: String, val chatId: String) {
    val encoded: String get() = listOf(provider.wire, accountId, chatId).joinToString(SEPARATOR)

    val notificationId: Int get() = encoded.hashCode()

    fun writeTo(intent: Intent): Intent = intent
        .putExtra(ChatDeepLink.EXTRA_PROVIDER, provider.wire)
        .putExtra(ChatDeepLink.EXTRA_ACCOUNT_ID, accountId)
        .putExtra(ChatDeepLink.EXTRA_CHAT_ID, chatId)

    fun resolve(repository: PostboxRepository, nowUnix: Long): ChatItem =
        repository.findChat(provider, accountId, chatId, nowUnix) ?: ChatItem(
            provider = provider,
            accountId = accountId,
            chatId = chatId,
            title = chatId,
            isGroup = false,
            archived = false,
            pinned = false,
            unreadCount = 0,
            lastMessageTs = "",
            lastMessagePreview = "",
        )

    companion object {
        private const val SEPARATOR = "\u001F"

        fun of(chat: ChatItem): ChatKey = ChatKey(chat.provider, chat.accountId, chat.chatId)

        fun decode(encoded: String): ChatKey? {
            val parts = encoded.split(SEPARATOR)
            if (parts.size != 3) return null
            return create(parts[0], parts[1], parts[2])
        }

        fun create(provider: String?, accountId: String?, chatId: String?): ChatKey? {
            val kind = provider?.let { ProviderKind.fromWire(it) }?.takeIf { it.visibleInV1 } ?: return null
            if (accountId.isNullOrBlank() || chatId.isNullOrBlank()) return null
            return ChatKey(kind, accountId, chatId)
        }
    }
}

object ChatDeepLink {
    const val ACTION_OPEN_CHAT = "dev.postbox.android.action.OPEN_CHAT"
    const val EXTRA_PROVIDER = "provider"
    const val EXTRA_ACCOUNT_ID = "account_id"
    const val EXTRA_CHAT_ID = "chat_id"

    fun intent(context: Context, key: ChatKey): Intent = key.writeTo(
        Intent(context, MainActivity::class.java)
            .setAction(ACTION_OPEN_CHAT)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
    )

    fun fromIntent(intent: Intent?): ChatKey? {
        if (intent == null) return null
        return ChatKey.create(
            intent.getStringExtra(EXTRA_PROVIDER),
            intent.getStringExtra(EXTRA_ACCOUNT_ID),
            intent.getStringExtra(EXTRA_CHAT_ID),
        )
    }
}
