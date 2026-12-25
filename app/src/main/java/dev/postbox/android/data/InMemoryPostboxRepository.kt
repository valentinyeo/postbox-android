package dev.postbox.android.data

const val MAX_PINS = 16

data class FixtureMessage(val chatKey: String, val msgId: String, val sender: String, val body: String)

class InMemoryPostboxRepository(
    chats: List<ChatItem> = PostboxFixtures.chats,
    private val accounts: List<AccountSummary> = PostboxFixtures.accounts,
    private val messages: List<FixtureMessage> = PostboxFixtures.messages,
) : PostboxRepository {
    private val chats = chats.associateBy { it.key }.toMutableMap()
    private val chatWakes = mutableMapOf<String, Long>()
    private val workspaceWakes = mutableMapOf<String, Long>()
    private val drafts = mutableMapOf<String, String>()
    private var hubUrl: String? = null

    override fun validate(credentials: HubCredentials): Result<String> =
        when (val check = HubConfigValidator.validate(credentials.hubUrl, credentials.bearerToken)) {
            is HubValidation.Valid -> Result.success(check.normalizedUrl)
            is HubValidation.Invalid -> Result.failure(check.toException())
        }

    override fun connectAndSync(credentials: HubCredentials): Result<SyncSummary> =
        validate(credentials).map { url ->
            hubUrl = url
            SyncSummary(url, accounts.size, chats.size)
        }

    override fun resync(): Result<SyncSummary> {
        val url = hubUrl ?: return hubMissing()
        return Result.success(SyncSummary(url, accounts.size, chats.size))
    }

    override fun pollEvents(lastEventId: String?, timeoutMs: Long): Result<SyncBatch> {
        if (hubUrl == null) return hubMissing()
        return Result.success(SyncBatch(lastEventId, resetRequired = false, eventCount = 0, changedChatIds = emptyList()))
    }

    override fun chats(query: ViewQuery): Result<List<ChatItem>> =
        Result.success(InboxQuery.view(shaped(query.nowUnix), query))

    override fun accounts(nowUnix: Long): Result<List<AccountSummary>> {
        val awake = shaped(nowUnix).filter { !it.archived && it.hibernatedUntil == null }
        val summaries = InboxQuery.visibleAccounts(accounts).map { account ->
            account.copy(
                unreadCount = awake.filter { it.accountKey == account.key }.sumOf { it.unreadCount },
                hibernatedUntil = workspaceWakes[account.key]?.takeIf { it > nowUnix },
            )
        }
        return Result.success(summaries)
    }

    override fun archive(chat: ChatItem, archived: Boolean): Result<RemoteArchive> = edit(chat) {
        it.copy(archived = archived, archivedForever = archived && it.archivedForever)
    }.map {
        when {
            chat.provider != ProviderKind.WhatsApp -> RemoteArchive.LocalOnly
            hubUrl == null -> RemoteArchive.Failed("hub is not connected")
            else -> RemoteArchive.Synced
        }
    }

    override fun setArchiveForever(chat: ChatItem, forever: Boolean): Result<Unit> = edit(chat) {
        if (forever) it.copy(archived = true, archivedForever = true) else it.copy(archivedForever = false)
    }

    override fun hibernateChat(chat: ChatItem, wakeAtUnix: Long?): Result<Unit> {
        if (chat.key !in chats) return notCached("chat")
        if (wakeAtUnix == null) chatWakes.remove(chat.key) else chatWakes[chat.key] = wakeAtUnix
        return Result.success(Unit)
    }

    override fun hibernateWorkspace(account: AccountFilter.Single, wakeAtUnix: Long?): Result<Unit> {
        val key = "${account.provider.wire}:${account.accountId}"
        if (accounts.none { it.key == key }) return notCached("account")
        if (wakeAtUnix == null) workspaceWakes.remove(key) else workspaceWakes[key] = wakeAtUnix
        return Result.success(Unit)
    }

    override fun togglePin(chat: ChatItem): Result<Boolean> {
        val current = chats[chat.key] ?: return notCached("chat")
        if (!current.pinned && chats.values.count { it.pinned } >= MAX_PINS) {
            return Result.failure(PostboxException(PostboxErrorKind.LimitReached, "pin limit reached"))
        }
        chats[chat.key] = current.copy(pinned = !current.pinned)
        return Result.success(!current.pinned)
    }

    override fun search(query: String, limit: Int): Result<SearchResults> {
        val terms = InboxQuery.searchTerms(query)
        if (terms.isEmpty()) return Result.success(SearchResults.NONE)
        val visible = shaped(System.currentTimeMillis() / 1000).filter { it.provider.visibleInV1 }.sortedWith(InboxQuery.combinedOrder)
        val found = visible.filter { InboxQuery.matches("${it.title} ${it.lastMessagePreview}", terms) }
        val titles = visible.associate { it.key to it }
        val hits = messages.mapNotNull { message ->
            val chat = titles[message.chatKey] ?: return@mapNotNull null
            if (!InboxQuery.matches(message.body, terms)) return@mapNotNull null
            MessageHit(
                provider = chat.provider,
                accountId = chat.accountId,
                chatId = chat.chatId,
                chatTitle = chat.title,
                msgId = message.msgId,
                senderName = message.sender,
                snippet = InboxQuery.highlight(message.body, terms),
            )
        }
        return Result.success(SearchResults(found.take(limit), hits.take(limit)))
    }

    override fun saveDraft(chat: ChatItem, text: String): Result<Unit> {
        if (chat.key !in chats) return notCached("chat")
        if (text.isEmpty()) drafts.remove(chat.key) else drafts[chat.key] = text
        return Result.success(Unit)
    }

    override fun loadDraft(chat: ChatItem): Result<String> {
        if (chat.key !in chats) return notCached("chat")
        return Result.success(drafts[chat.key].orEmpty())
    }

    override fun cachedAvatar(chat: ChatItem): Result<ByteArray?> = Result.success(null)

    override fun fetchAvatar(chat: ChatItem): Result<AvatarState> =
        if (hubUrl == null) hubMissing() else Result.success(AvatarState.Missing)

    override fun coreVersion(): String = "in-memory fixtures"

    private fun shaped(nowUnix: Long): List<ChatItem> = chats.values.map { chat ->
        val own = chatWakes[chat.key]?.takeIf { it > nowUnix }
        val workspace = workspaceWakes[chat.accountKey]?.takeIf { it > nowUnix }
        val wake = listOfNotNull(own, workspace).maxOrNull()
        chat.copy(
            hibernatedUntil = wake,
            hibernatedByWorkspace = wake != null && wake == workspace,
        )
    }

    private fun edit(chat: ChatItem, change: (ChatItem) -> ChatItem): Result<Unit> {
        val current = chats[chat.key] ?: return notCached("chat")
        chats[chat.key] = change(current)
        return Result.success(Unit)
    }

    private fun <T> notCached(what: String): Result<T> =
        Result.failure(PostboxException(PostboxErrorKind.Storage, "$what is not cached"))

    private fun <T> hubMissing(): Result<T> =
        Result.failure(PostboxException(PostboxErrorKind.Hub, "hub is not connected"))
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
        chat(ProviderKind.Slack, "T001", "slack:T001:C02", "launch-plan", true, 0, "06:30", "Invoice template attached"),
        chat(ProviderKind.Sms, "sms", "sms:+10000000002", "SMS Bank Alerts", false, 5, "06:00", "Your invoice code is ready"),
        chat(ProviderKind.Telegram, "telegram", "telegram:882", "Old Group", true, 0, "05:00", "Archived thread", archived = true),
    )

    val messages: List<FixtureMessage> = listOf(
        FixtureMessage("whatsapp:biz:biz:4917@s.whatsapp.net", "m1", "Dana Customer", "Can you send the invoice for November?"),
        FixtureMessage("whatsapp:biz:biz:4917@s.whatsapp.net", "m2", "You", "The invoice is attached, thanks Dana"),
        FixtureMessage("slack:T001:slack:T001:C01", "m3", "Priya", "Reminder: the invoice layout needs a review"),
        FixtureMessage("telegram:telegram:telegram:881", "m4", "Alex", "Lunch on Friday?"),
        FixtureMessage("sms:sms:sms:+10000000002", "m5", "Bank", "Your invoice code is 4421"),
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
    val combinedOrder: Comparator<ChatItem> =
        compareByDescending<ChatItem> { it.lastMessageTs }.thenBy { it.key }

    val accountOrder: Comparator<ChatItem> =
        compareByDescending<ChatItem> { it.pinned }
            .thenByDescending { it.lastMessageTs }
            .thenBy { it.title }
            .thenBy { it.chatId }

    fun visibleAccounts(accounts: List<AccountSummary>): List<AccountSummary> =
        accounts.filter { it.provider.visibleInV1 }

    fun view(chats: List<ChatItem>, query: ViewQuery): List<ChatItem> {
        val filter = query.filter
        val visible = chats.filter { chat ->
            chat.provider.visibleInV1 &&
                inTab(chat, query.tab) &&
                (filter !is AccountFilter.Single || chat.belongsTo(filter)) &&
                (!query.unreadOnly || chat.unreadCount > 0)
        }
        val sorted = visible.sortedWith(if (filter is AccountFilter.Single) accountOrder else combinedOrder)
        return if (query.tab == InboxTab.Hibernated) sorted.sortedBy { it.hibernatedUntil } else sorted
    }

    fun title(filter: AccountFilter, accounts: List<AccountSummary>): String = when (filter) {
        AccountFilter.AllLive -> "Inbox"
        is AccountFilter.Single -> accounts.firstOrNull { it.filter == filter }?.label ?: "Inbox"
    }

    fun unifiedUnread(accounts: List<AccountSummary>): Int =
        visibleAccounts(accounts).sumOf { it.unreadCount }

    fun searchTerms(query: String): List<String> =
        query.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }

    fun matches(text: String, terms: List<String>): Boolean {
        val haystack = text.lowercase()
        return terms.isNotEmpty() && terms.all { haystack.contains(it) }
    }

    fun highlight(text: String, terms: List<String>): String {
        val pattern = terms.joinToString("|") { Regex.escape(it) }
        return Regex(pattern, RegexOption.IGNORE_CASE).replace(text) { "[${it.value}]" }
    }

    private fun inTab(chat: ChatItem, tab: InboxTab): Boolean = when (tab) {
        InboxTab.Inbox, InboxTab.Accounts -> !chat.archived && chat.hibernatedUntil == null
        InboxTab.Hibernated -> !chat.archived && chat.hibernatedUntil != null
        InboxTab.Archived -> chat.archived
    }
}
