package dev.postbox.android.notifications

import android.content.Context
import android.content.SharedPreferences
import dev.postbox.android.data.AccountFilter
import dev.postbox.android.data.InboxTab
import dev.postbox.android.data.PostboxRepository
import dev.postbox.android.data.ViewQuery

interface NotificationSink {
    fun post(notification: ChatNotification, quiet: Boolean = false): Boolean

    fun cancel(key: ChatKey)
}

class NotificationLedger(private val prefs: SharedPreferences) {
    fun lastNotified(key: ChatKey): String? = prefs.getString(key.encoded, null)

    fun record(key: ChatKey, msgId: String) {
        prefs.edit().putString(key.encoded, msgId).apply()
    }

    fun clear(key: ChatKey) {
        prefs.edit().remove(key.encoded).apply()
    }

    fun tracked(): Set<String> = prefs.all.keys.toSet()

    fun clearEncoded(encoded: String) {
        prefs.edit().remove(encoded).apply()
    }

    companion object {
        const val PREFS_NAME = "postbox_notifications"

        fun create(context: Context): NotificationLedger =
            NotificationLedger(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))
    }
}

class NotificationSync(
    private val repository: PostboxRepository,
    private val ledger: NotificationLedger,
    private val sink: NotificationSink,
    private val clock: () -> Long = { System.currentTimeMillis() / 1000 },
) {
    fun run(): Result<Int> {
        val now = clock()
        val chats = repository.chats(ViewQuery(InboxTab.Inbox, AccountFilter.AllLive, unreadOnly = true, nowUnix = now))
            .getOrElse { return Result.failure(it) }
        val labels = repository.accounts(now).getOrDefault(emptyList()).associate { it.key to it.label }
        val live = mutableSetOf<String>()
        var posted = 0
        chats.filter { it.unreadCount > 0 && NotificationPolicy.chatAllowed(it, now) }.forEach { chat ->
            val key = ChatKey.of(chat)
            live += key.encoded
            val messages = repository.loadMessages(chat, MESSAGE_WINDOW).getOrNull() ?: return@forEach
            val label = labels[chat.accountKey] ?: chat.provider.displayName
            val plan = NotificationPolicy.plan(chat, messages, label, now) ?: return@forEach
            val latest = plan.latestIncomingId ?: return@forEach
            if (ledger.lastNotified(key) == latest) return@forEach
            if (sink.post(plan)) {
                ledger.record(key, latest)
                posted += 1
            }
        }
        ledger.tracked().filterNot { it in live }.forEach { encoded ->
            ChatKey.decode(encoded)?.let(sink::cancel)
            ledger.clearEncoded(encoded)
        }
        return Result.success(posted)
    }

    companion object {
        const val MESSAGE_WINDOW = 20
    }
}
