package dev.postbox.android.data

import dev.postbox.android.ffi.FfiAccount
import dev.postbox.android.ffi.FfiChat
import dev.postbox.android.ffi.PostboxEngine
import dev.postbox.android.ffi.PostboxFfiException
import java.io.File

enum class ProviderKind(val wire: String, val displayName: String, val visibleInV1: Boolean) {
    WhatsApp("whatsapp", "WhatsApp", true),
    Slack("slack", "Slack", true),
    Telegram("telegram", "Telegram", true),
    Signal("signal", "Signal", true),
    Sms("sms", "SMS", false);

    companion object {
        fun fromWire(raw: String): ProviderKind? {
            val normalized = raw.trim().lowercase()
            return entries.firstOrNull { it.wire == normalized }
        }
    }
}

data class AccountSummary(
    val provider: ProviderKind,
    val accountId: String,
    val label: String,
    val state: String,
    val unreadCount: Int,
) {
    val key: String get() = "${provider.wire}:$accountId"
}

data class ChatItem(
    val provider: ProviderKind,
    val accountId: String,
    val chatId: String,
    val title: String,
    val isGroup: Boolean,
    val archived: Boolean,
    val pinned: Boolean,
    val unreadCount: Int,
    val lastMessageTs: String,
    val lastMessagePreview: String,
) {
    val isSlackChannel: Boolean get() = provider == ProviderKind.Slack && isGroup

    fun belongsTo(account: AccountFilter.Single): Boolean =
        provider == account.provider && accountId == account.accountId
}

data class HubCredentials(val hubUrl: String, val bearerToken: String) {
    override fun toString(): String = "HubCredentials(hubUrl=$hubUrl, bearerToken=****)"
}

data class SyncSummary(val normalizedUrl: String, val accountCount: Int, val chatCount: Int)

enum class ThemeMode(val label: String) {
    ZincDark("Zinc Dark"),
    Amoled("AMOLED"),
    Light("Light");

    fun next(): ThemeMode = entries[(ordinal + 1) % entries.size]
}

enum class InboxTab(val label: String) {
    Inbox("Inbox"),
    Accounts("Accounts"),
    Hibernated("Hibernated"),
    Archived("Archived"),
}

sealed interface AccountFilter {
    data object AllLive : AccountFilter

    data class Single(val provider: ProviderKind, val accountId: String) : AccountFilter
}

enum class PostboxErrorKind { InvalidUrl, InvalidToken, Storage, Hub, Internal, NativeUnavailable }

class PostboxException(val kind: PostboxErrorKind, message: String) : Exception(message)

interface PostboxRepository {
    fun validate(credentials: HubCredentials): Result<String>

    fun connectAndSync(credentials: HubCredentials): Result<SyncSummary>

    fun cachedChats(includeArchived: Boolean): Result<List<ChatItem>>

    fun cachedAccounts(): Result<List<AccountSummary>>

    fun archiveLocal(chat: ChatItem, archived: Boolean): Result<Unit>

    fun coreVersion(): String
}

class NativePostboxRepository(private val dbPath: String) : PostboxRepository {
    private val engine: Result<PostboxEngine> by lazy {
        runCatching {
            File(dbPath).parentFile?.mkdirs()
            PostboxEngine(dbPath)
        }
    }

    override fun validate(credentials: HubCredentials): Result<String> = call {
        it.validateHubConfig(credentials.hubUrl, credentials.bearerToken)
    }

    override fun connectAndSync(credentials: HubCredentials): Result<SyncSummary> = call {
        val summary = it.connectAndSyncChats(credentials.hubUrl, credentials.bearerToken)
        SyncSummary(
            normalizedUrl = summary.normalizedUrl,
            accountCount = summary.accountCount.toInt(),
            chatCount = summary.chatCount.toInt(),
        )
    }

    override fun cachedChats(includeArchived: Boolean): Result<List<ChatItem>> = call { engine ->
        engine.listCachedChats(includeArchived).mapNotNull { it.toChatItem() }
    }

    override fun cachedAccounts(): Result<List<AccountSummary>> = call { engine ->
        engine.listCachedAccounts().mapNotNull { it.toAccountSummary() }
    }

    override fun archiveLocal(chat: ChatItem, archived: Boolean): Result<Unit> = call {
        it.archiveChatLocal(chat.provider.wire, chat.accountId, chat.chatId, archived)
    }

    override fun coreVersion(): String = call { it.coreVersion() }.getOrElse { "postbox-ffi unavailable" }

    private fun <T> call(block: (PostboxEngine) -> T): Result<T> {
        val ready = engine.getOrElse { return Result.failure(it.toPostboxException()) }
        return try {
            Result.success(block(ready))
        } catch (error: Throwable) {
            Result.failure(error.toPostboxException())
        }
    }
}

internal fun Throwable.toPostboxException(): PostboxException {
    val text = message.orEmpty()
    return when (this) {
        is PostboxException -> this
        is PostboxFfiException.InvalidUrl -> PostboxException(PostboxErrorKind.InvalidUrl, text)
        is PostboxFfiException.InvalidToken -> PostboxException(PostboxErrorKind.InvalidToken, text)
        is PostboxFfiException.StorageException -> PostboxException(PostboxErrorKind.Storage, text)
        is PostboxFfiException.HubException -> PostboxException(PostboxErrorKind.Hub, text)
        is PostboxFfiException.InternalException -> PostboxException(PostboxErrorKind.Internal, text)
        is LinkageError -> PostboxException(PostboxErrorKind.NativeUnavailable, "Native Postbox core is unavailable")
        else -> PostboxException(PostboxErrorKind.Internal, text.ifEmpty { javaClass.simpleName })
    }
}

private fun FfiChat.toChatItem(): ChatItem? {
    val kind = ProviderKind.fromWire(provider) ?: return null
    return ChatItem(
        provider = kind,
        accountId = accountId,
        chatId = chatId,
        title = title,
        isGroup = isGroup,
        archived = archived,
        pinned = pinned,
        unreadCount = unreadCount.toInt(),
        lastMessageTs = lastMsgTs,
        lastMessagePreview = lastMsgPreview,
    )
}

private fun FfiAccount.toAccountSummary(): AccountSummary? {
    val kind = ProviderKind.fromWire(provider) ?: return null
    return AccountSummary(kind, accountId, label, state, unreadCount.toInt())
}

class InMemoryPostboxRepository(
    chats: List<ChatItem> = PostboxFixtures.chats,
    private val accounts: List<AccountSummary> = PostboxFixtures.accounts,
) : PostboxRepository {
    private val chats = chats.toMutableList()

    override fun validate(credentials: HubCredentials): Result<String> =
        when (val check = HubConfigValidator.validate(credentials.hubUrl, credentials.bearerToken)) {
            is HubValidation.Valid -> Result.success(check.normalizedUrl)
            is HubValidation.Invalid -> Result.failure(check.toException())
        }

    override fun connectAndSync(credentials: HubCredentials): Result<SyncSummary> =
        validate(credentials).map { SyncSummary(it, accounts.size, chats.size) }

    override fun cachedChats(includeArchived: Boolean): Result<List<ChatItem>> =
        Result.success(chats.filter { includeArchived || !it.archived })

    override fun cachedAccounts(): Result<List<AccountSummary>> = Result.success(accounts)

    override fun archiveLocal(chat: ChatItem, archived: Boolean): Result<Unit> {
        val index = chats.indexOfFirst { it.provider == chat.provider && it.chatId == chat.chatId }
        if (index < 0) {
            return Result.failure(PostboxException(PostboxErrorKind.Storage, "chat is not cached"))
        }
        chats[index] = chats[index].copy(archived = archived)
        return Result.success(Unit)
    }

    override fun coreVersion(): String = "in-memory fixtures"
}

object PostboxFixtures {
    val accounts: List<AccountSummary> = listOf(
        AccountSummary(ProviderKind.WhatsApp, "biz", "WhatsApp Business", "live", 3),
        AccountSummary(ProviderKind.WhatsApp, "personal", "WhatsApp Personal", "live", 1),
        AccountSummary(ProviderKind.Slack, "T001", "Acme Workspace", "live", 4),
        AccountSummary(ProviderKind.Slack, "T002", "Side Project", "live", 0),
        AccountSummary(ProviderKind.Telegram, "telegram", "Telegram", "live", 2),
        AccountSummary(ProviderKind.Signal, "signal", "Signal", "live", 0),
        AccountSummary(ProviderKind.Sms, "sms", "Phone SMS", "live", 5),
    )

    val chats: List<ChatItem> = listOf(
        chat(ProviderKind.WhatsApp, "biz", "biz:4917@s.whatsapp.net", "Dana Customer", false, 3, "10:42", "Can you send the invoice?"),
        chat(ProviderKind.Slack, "T001", "slack:T001:C01", "design-review", true, 4, "10:31", "New mockups are up"),
        chat(ProviderKind.Telegram, "telegram", "telegram:881", "Alex", false, 2, "09:58", "Voice note (0:14)"),
        chat(ProviderKind.WhatsApp, "personal", "personal:4915@s.whatsapp.net", "Family", true, 1, "09:12", "Dinner at 7?"),
        chat(ProviderKind.Signal, "signal", "signal:+10000000001", "Sam", false, 0, "08:40", "Sounds good"),
        chat(ProviderKind.Slack, "T002", "slack:T002:D02", "Jordan", false, 0, "07:05", "Shipped the fix"),
        chat(ProviderKind.Sms, "sms", "sms:+10000000002", "SMS Bank Alerts", false, 5, "06:00", "Your code is ready"),
        chat(ProviderKind.Telegram, "telegram", "telegram:882", "Old Group", true, 0, "05:00", "Archived thread", archived = true),
    )

    private fun chat(
        provider: ProviderKind,
        accountId: String,
        chatId: String,
        title: String,
        isGroup: Boolean,
        unread: Int,
        time: String,
        preview: String,
        archived: Boolean = false,
    ) = ChatItem(
        provider = provider,
        accountId = accountId,
        chatId = chatId,
        title = title,
        isGroup = isGroup,
        archived = archived,
        pinned = false,
        unreadCount = unread,
        lastMessageTs = "2026-12-01T$time:00Z",
        lastMessagePreview = preview,
    )
}

object InboxQuery {
    fun visibleAccounts(accounts: List<AccountSummary>): List<AccountSummary> =
        accounts.filter { it.provider.visibleInV1 }

    fun visibleChats(
        chats: List<ChatItem>,
        filter: AccountFilter,
        tab: InboxTab,
        unreadOnly: Boolean,
        query: String,
    ): List<ChatItem> {
        val needle = query.trim()
        return chats.filter { chat ->
            chat.provider.visibleInV1 &&
                matchesTab(chat, tab) &&
                (filter !is AccountFilter.Single || chat.belongsTo(filter)) &&
                (!unreadOnly || chat.unreadCount > 0) &&
                (needle.isEmpty() || chat.matches(needle))
        }
    }

    fun title(filter: AccountFilter, accounts: List<AccountSummary>): String = when (filter) {
        AccountFilter.AllLive -> "Inbox"
        is AccountFilter.Single -> accounts.firstOrNull {
            it.provider == filter.provider && it.accountId == filter.accountId
        }?.label ?: "Inbox"
    }

    fun unifiedUnread(accounts: List<AccountSummary>): Int =
        visibleAccounts(accounts).sumOf { it.unreadCount }

    private fun matchesTab(chat: ChatItem, tab: InboxTab): Boolean = when (tab) {
        InboxTab.Inbox, InboxTab.Accounts -> !chat.archived
        InboxTab.Archived -> chat.archived
        InboxTab.Hibernated -> false
    }

    private fun ChatItem.matches(needle: String): Boolean =
        title.contains(needle, ignoreCase = true) || lastMessagePreview.contains(needle, ignoreCase = true)
}
