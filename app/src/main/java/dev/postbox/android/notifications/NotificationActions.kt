package dev.postbox.android.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput
import dev.postbox.android.data.PostboxErrorKind
import dev.postbox.android.data.PostboxException
import dev.postbox.android.data.PostboxGraph
import dev.postbox.android.data.PostboxRuntime
import dev.postbox.android.data.SendResult
import dev.postbox.android.data.ThreadHelpers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class NotificationActionHandler(
    private val runtime: PostboxRuntime,
    private val sink: NotificationSink,
    private val ledger: NotificationLedger,
    private val clock: () -> Long = { System.currentTimeMillis() / 1000 },
) {
    fun reply(key: ChatKey, text: String, clientId: String, latestIncomingId: String?): Result<SendResult> {
        val body = text.trim()
        if (body.isEmpty()) return Result.failure(PostboxException(PostboxErrorKind.Internal, "Reply is empty"))
        val repository = runtime.repository
        val now = clock()
        val target = key.resolve(repository, now)
        val sent = runtime.ensureHub().mapCatching {
            repository.sendTextMessage(chat = target, text = body, clientId = clientId).getOrThrow()
        }
        sent.onSuccess { repository.markChatRead(target, latestIncomingId) }
        val chat = if (sent.isSuccess) target.copy(unreadCount = 0) else target
        val messages = repository.loadMessages(chat, NotificationSync.MESSAGE_WINDOW).getOrDefault(emptyList())
        val label = repository.accounts(now).getOrDefault(emptyList())
            .firstOrNull { it.key == chat.accountKey }?.label ?: chat.provider.displayName
        val reply = sent.getOrNull()
        val shown = if (reply == null || messages.any { it.msgId == reply.msgId }) messages else messages + reply.message
        val failure = if (reply == null) {
            NotificationLine("me", "You", "Not sent: $body", now * 1_000, fromMe = true)
        } else {
            null
        }
        sink.post(NotificationPolicy.conversation(chat, shown, label, now, failure), quiet = true)
        if (reply != null) ledger.clear(key)
        return sent
    }

    fun markRead(key: ChatKey, latestIncomingId: String?): Result<Unit> {
        val repository = runtime.repository
        val chat = key.resolve(repository, clock())
        val result = runtime.ensureHub().mapCatching { repository.markChatRead(chat, latestIncomingId).getOrThrow() }
        sink.cancel(key)
        ledger.clear(key)
        return result
    }

    companion object {
        fun create(context: Context): NotificationActionHandler = NotificationActionHandler(
            runtime = PostboxGraph.runtime(context),
            sink = PostboxNotifier(context),
            ledger = NotificationLedger.create(context),
        )
    }
}

class DirectReplyReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val key = ChatDeepLink.fromIntent(intent) ?: return
        val text = RemoteInput.getResultsFromIntent(intent)
            ?.getCharSequence(PostboxNotifier.KEY_REPLY_TEXT)
            ?.toString()
            .orEmpty()
        val clientId = intent.getStringExtra(PostboxNotifier.EXTRA_CLIENT_ID)
            ?.takeIf(ThreadHelpers::isValidClientId)
            ?: ThreadHelpers.newClientId()
        val latest = intent.getStringExtra(PostboxNotifier.EXTRA_LATEST_MSG_ID)
        val app = context.applicationContext
        runAsync { NotificationActionHandler.create(app).reply(key, text, clientId, latest) }
    }
}

class MarkReadReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val key = ChatDeepLink.fromIntent(intent) ?: return
        val latest = intent.getStringExtra(PostboxNotifier.EXTRA_LATEST_MSG_ID)
        val app = context.applicationContext
        runAsync { NotificationActionHandler.create(app).markRead(key, latest) }
    }
}

private const val RECEIVER_BUDGET_MS = 25_000L

private fun BroadcastReceiver.runAsync(block: () -> Unit) {
    val pending: BroadcastReceiver.PendingResult? = goAsync()
    CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
        try {
            withTimeoutOrNull(RECEIVER_BUDGET_MS) { block() }
        } finally {
            pending?.finish()
        }
    }
}
