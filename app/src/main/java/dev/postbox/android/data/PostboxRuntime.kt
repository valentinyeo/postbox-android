package dev.postbox.android.data

import android.content.Context
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.sync.Mutex

class PostboxRuntime(
    val repository: PostboxRepository,
    private val loadCredentials: () -> HubCredentials?,
) {
    private val connected = AtomicBoolean(false)

    val notificationLock = Mutex()

    fun ensureHub(): Result<Unit> =
        if (connected.get()) Result.success(Unit) else refreshHub().map { }

    fun refreshHub(): Result<SyncSummary> {
        val credentials = runCatching { loadCredentials() }.getOrNull()
            ?: return Result.failure(PostboxException(PostboxErrorKind.InvalidToken, "Connect a Hub first"))
        return repository.connectAndSync(credentials).onSuccess { connected.set(true) }
    }

    fun markConnected() {
        connected.set(true)
    }
}

object PostboxGraph {
    const val DB_NAME = "postbox.db"

    @Volatile
    private var current: PostboxRuntime? = null

    fun runtime(context: Context): PostboxRuntime =
        current ?: synchronized(this) { current ?: create(context.applicationContext).also { current = it } }

    fun install(runtime: PostboxRuntime?) {
        current = runtime
    }

    private fun create(app: Context): PostboxRuntime {
        val repository = NativePostboxRepository(app.getDatabasePath(DB_NAME).absolutePath)
        val credentials = HubCredentialStore.create(app)
        return PostboxRuntime(repository) { credentials.load() }
    }
}

fun PostboxRepository.findChat(
    provider: ProviderKind,
    accountId: String,
    chatId: String,
    nowUnix: Long,
): ChatItem? {
    val account = AccountFilter.Single(provider, accountId)
    return listOf(InboxTab.Inbox, InboxTab.Hibernated, InboxTab.Archived).firstNotNullOfOrNull { tab ->
        chats(ViewQuery(tab, account, unreadOnly = false, nowUnix = nowUnix))
            .getOrNull()
            ?.firstOrNull { it.chatId == chatId }
    }
}
