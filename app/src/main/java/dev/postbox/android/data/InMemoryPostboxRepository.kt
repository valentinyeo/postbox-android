package dev.postbox.android.data

const val MAX_PINS = 16

data class FixtureMessage(val chatKey: String, val msgId: String, val sender: String, val body: String)

data class RecordedReaction(
    val chatKey: String,
    val msgId: String,
    val emoji: String,
    val remove: Boolean,
)

data class RecordedMediaSend(
    val chatKey: String,
    val filePath: String,
    val filename: String,
    val caption: String,
    val ptt: Boolean,
    val clientId: String,
)

class InMemoryPostboxRepository(
    chats: List<ChatItem> = PostboxFixtures.chats,
    private val accounts: List<AccountSummary> = PostboxFixtures.accounts,
    private val messages: List<FixtureMessage> = PostboxFixtures.messages,
    initialThreadMessages: Map<String, List<MessageItem>> = PostboxFixtures.threadMessages,
    initialMedia: Map<String, MediaFetchResult> = emptyMap(),
    initialTranscripts: Map<String, VoiceTranscript> = emptyMap(),
) : PostboxRepository {
    private val chats = chats.associateBy { it.key }.toMutableMap()
    private val chatWakes = mutableMapOf<String, Long>()
    private val workspaceWakes = mutableMapOf<String, Long>()
    private val drafts = mutableMapOf<String, String>()
    private val threadStore = initialThreadMessages.mapValues { (_, list) -> list.toMutableList() }.toMutableMap()
    private val sentByClientId = mutableMapOf<String, SendResult>()
    private val mediaStates = initialMedia.toMutableMap()
    private val transcripts = initialTranscripts.toMutableMap()
    private val voicePositions = mutableMapOf<String, Long>()
    private var nextSeq = 100
    private var hubUrl: String? = null

    val recordedReactions: MutableList<RecordedReaction> = mutableListOf()
    val recordedMediaSends: MutableList<RecordedMediaSend> = mutableListOf()
    val recordedTranscriptions: MutableList<Pair<Int, DictationLanguage>> = mutableListOf()
    val markedReadChatKeys: MutableList<String> = mutableListOf()
    var failNextSend: Boolean = false
    var nextTranscriptionText: String = "Transcribed voice message"
    var mediaFetchHandler: ((ChatItem, String, Int?) -> MediaFetchResult)? = null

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

    override fun loadMessages(chat: ChatItem, limit: Int, beforeId: String?): Result<List<MessageItem>> {
        val list = threadStore[chat.key].orEmpty()
        val cut = if (beforeId.isNullOrEmpty()) {
            list
        } else {
            val idx = list.indexOfFirst { it.msgId == beforeId }
            if (idx > 0) list.subList(0, idx) else emptyList()
        }
        val page = cut.takeLast(limit.coerceAtLeast(1))
        return Result.success(ThreadHelpers.resolveQuotedMessages(page))
    }

    override fun sendTextMessage(
        chat: ChatItem,
        text: String,
        replyToId: String?,
        threadTs: String?,
        replyBroadcast: Boolean,
        clientId: String,
    ): Result<SendResult> {
        sentByClientId[clientId]?.let { return Result.success(it) }
        if (text.isBlank()) {
            return Result.failure(PostboxException(PostboxErrorKind.Internal, "message text cannot be empty"))
        }
        val targetReply = threadTs?.takeIf { it.isNotEmpty() } ?: replyToId?.takeIf { it.isNotEmpty() }
        if (replyBroadcast && (chat.provider != ProviderKind.Slack || targetReply == null)) {
            return Result.failure(PostboxException(PostboxErrorKind.Internal, "reply_broadcast requires a Slack thread"))
        }
        drafts.remove(chat.key)
        val bucket = threadStore.getOrPut(chat.key) { mutableListOf() }
        val ts = if (chat.provider == ProviderKind.Slack) {
            "1733134200.%06d".format(nextSeq)
        } else {
            "2026-12-02T10:%02d:00Z".format((nextSeq % 59).coerceAtLeast(1))
        }
        if (failNextSend) {
            failNextSend = false
            val failed = MessageItem(
                provider = chat.provider,
                accountId = chat.accountId,
                chatId = chat.chatId,
                msgId = clientId,
                senderId = "me",
                senderName = "You",
                fromMe = true,
                ts = ts,
                body = text,
                replyToId = targetReply,
                replyBroadcast = replyBroadcast,
                readStatus = MessageReadStatus.Failed,
                clientId = clientId,
            )
            bucket.removeAll { it.msgId == clientId || it.clientId == clientId }
            bucket += failed
            return Result.failure(PostboxException(PostboxErrorKind.Hub, "hub temporarily unavailable"))
        }
        nextSeq += 1
        val serverId = if (chat.provider == ProviderKind.Slack) ts else "srv-$nextSeq"
        val confirmed = MessageItem(
            provider = chat.provider,
            accountId = chat.accountId,
            chatId = chat.chatId,
            msgId = serverId,
            senderId = "me",
            senderName = "You",
            fromMe = true,
            ts = ts,
            body = text,
            replyToId = targetReply,
            replyBroadcast = replyBroadcast,
            readStatus = MessageReadStatus.Sent,
            clientId = clientId,
        )
        bucket.removeAll { it.msgId == clientId || it.clientId == clientId }
        bucket += confirmed
        chats[chat.key]?.let { existing ->
            chats[chat.key] = existing.copy(lastMessageTs = ts, lastMessagePreview = text)
        }
        val resolved = ThreadHelpers.resolveQuotedMessages(bucket).last { it.msgId == serverId }
        val result = SendResult(clientId, serverId, ts, "sent", resolved)
        sentByClientId[clientId] = result
        return Result.success(result)
    }

    override fun reactToMessage(chat: ChatItem, msgId: String, emoji: String, remove: Boolean): Result<Unit> {
        val bucket = threadStore[chat.key] ?: return notCached("chat")
        val idx = bucket.indexOfFirst { it.msgId == msgId }
        if (idx < 0) return notCached("message")
        val wireEmoji = if (chat.provider != ProviderKind.Slack && remove) "" else emoji
        val wireRemove = chat.provider == ProviderKind.Slack && remove
        recordedReactions += RecordedReaction(chat.key, msgId, wireEmoji, wireRemove)
        val current = bucket[idx]
        val updated = ThreadHelpers.applyReaction(current.reactions, chat.provider, emoji, remove)
        bucket[idx] = current.copy(reactions = updated)
        return Result.success(Unit)
    }

    override fun deleteMessage(chat: ChatItem, msgId: String): Result<Unit> {
        val bucket = threadStore[chat.key] ?: return notCached("chat")
        val idx = bucket.indexOfFirst { it.msgId == msgId }
        if (idx < 0) return notCached("message")
        bucket[idx] = bucket[idx].copy(deleted = true, body = "", reactions = emptyList())
        return Result.success(Unit)
    }

    override fun markChatRead(chat: ChatItem, latestMsgId: String?): Result<Unit> {
        markedReadChatKeys += chat.key
        chats[chat.key]?.let { existing ->
            chats[chat.key] = existing.copy(unreadCount = 0)
        }
        return Result.success(Unit)
    }

    override fun fetchSlackPermalink(chat: ChatItem, msgTs: String): Result<String> {
        if (chat.provider != ProviderKind.Slack) {
            return Result.failure(PostboxException(PostboxErrorKind.Internal, "Slack permalink is only for Slack chats"))
        }
        val channelId = chat.chatId.removePrefix("slack:").substringAfter(':', chat.chatId)
        val digits = msgTs.replace(".", "")
        val base = if (chat.accountId == "T001") "https://acme.slack.com" else "https://app.slack.com"
        val msg = threadStore[chat.key]?.firstOrNull { it.msgId == msgTs }
        val rootId = msg?.replyToId?.takeIf { it.isNotEmpty() && it != msgTs }
        val url = if (rootId != null) {
            "$base/archives/$channelId/p$digits?thread_ts=$rootId&cid=$channelId"
        } else {
            "$base/archives/$channelId/p$digits"
        }
        return Result.success(url)
    }

    fun setMediaResult(chat: ChatItem, msgId: String, fileIndex: Int? = null, result: MediaFetchResult) {
        val effId = if (fileIndex == null) msgId else "$msgId:file:$fileIndex"
        mediaStates["${chat.key}:$effId"] = result
    }

    override fun fetchMediaAttachment(
        chat: ChatItem,
        msgId: String,
        fileIndex: Int?,
    ): Result<MediaFetchResult> {
        mediaFetchHandler?.let { handler ->
            return Result.success(handler(chat, msgId, fileIndex))
        }
        val effId = if (fileIndex == null) msgId else "$msgId:file:$fileIndex"
        val key = "${chat.key}:$effId"
        val found = mediaStates[key] ?: mediaStates[effId]
            ?: MediaFetchResult.Unavailable(404, "Media unavailable on Hub")
        return Result.success(found)
    }

    override fun sendMediaMessage(
        chat: ChatItem,
        filePath: String,
        filename: String,
        caption: String,
        replyToId: String?,
        ptt: Boolean,
        clientId: String,
    ): Result<SendResult> {
        sentByClientId[clientId]?.let { return Result.success(it) }
        val wireFilename = if (ptt) "voice.ogg" else filename.ifBlank { "attachment.bin" }
        val kind = if (ptt) "voice" else MediaActions.inferMediaKind(wireFilename, null)
        val mime = if (ptt) "audio/ogg" else MediaActions.inferMimeType(wireFilename)
        recordedMediaSends += RecordedMediaSend(chat.key, filePath, wireFilename, caption, ptt, clientId)
        drafts.remove(chat.key)
        nextSeq += 1
        val ts = if (chat.provider == ProviderKind.Slack) {
            "1733134200.%06d".format(nextSeq)
        } else {
            "2026-12-02T10:%02d:00Z".format((nextSeq % 59).coerceAtLeast(1))
        }
        val serverId = if (chat.provider == ProviderKind.Slack) ts else "media-srv-$nextSeq"
        val confirmed = MessageItem(
            provider = chat.provider,
            accountId = chat.accountId,
            chatId = chat.chatId,
            msgId = serverId,
            senderId = "me",
            senderName = "You",
            fromMe = true,
            ts = ts,
            body = caption,
            replyToId = replyToId,
            mediaKind = kind,
            mimeType = mime,
            filename = wireFilename,
            durationSecs = if (ptt) 4 else null,
            waveform = if (ptt) DEFAULT_WAVEFORM else emptyList(),
            readStatus = MessageReadStatus.Sent,
            clientId = clientId,
        )
        val bucket = threadStore.getOrPut(chat.key) { mutableListOf() }
        bucket += confirmed
        mediaStates["${chat.key}:$serverId"] = MediaFetchResult.Ready(filePath, mime)
        chats[chat.key]?.let { existing ->
            val preview = caption.ifBlank { if (ptt) "Voice note" else wireFilename }
            chats[chat.key] = existing.copy(lastMessageTs = ts, lastMessagePreview = preview)
        }
        val result = SendResult(clientId, serverId, ts, "sent", confirmed)
        sentByClientId[clientId] = result
        return Result.success(result)
    }

    override fun encodePcmToOggOpus(pcmSamples: ShortArray, sampleRate: Int): Result<ByteArray> {
        if (pcmSamples.isEmpty() || sampleRate <= 0) {
            return Result.failure(PostboxException(PostboxErrorKind.Internal, "invalid pcm input"))
        }
        val header = "OggS\u0000\u0002OpusHeadOpusTags".toByteArray(Charsets.ISO_8859_1)
        val pad = ByteArray(32) { (it and 0xFF).toByte() }
        return Result.success(header + pad)
    }

    override fun transcribeAudio(oggBytes: ByteArray, language: DictationLanguage): Result<String> {
        if (oggBytes.size < 4 || String(oggBytes.copyOfRange(0, 4), Charsets.ISO_8859_1) != "OggS") {
            return Result.failure(PostboxException(PostboxErrorKind.Internal, "audio must be Ogg Opus"))
        }
        recordedTranscriptions += oggBytes.size to language
        return Result.success(nextTranscriptionText)
    }

    override fun getCachedTranscript(msgKey: String): Result<VoiceTranscript?> =
        Result.success(transcripts[msgKey])

    override fun saveCachedTranscript(msgKey: String, transcript: VoiceTranscript): Result<Unit> {
        transcripts[msgKey] = transcript
        return Result.success(Unit)
    }

    override fun getVoicePositionMs(chat: ChatItem, msgId: String): Result<Long> =
        Result.success(voicePositions["${chat.key}:$msgId"] ?: 0L)

    override fun saveVoicePositionMs(chat: ChatItem, msgId: String, posMs: Long, durMs: Long): Result<Unit> {
        val key = "${chat.key}:$msgId"
        if (posMs <= 0L || (durMs > 0L && durMs - posMs <= 500L)) {
            voicePositions.remove(key)
        } else {
            voicePositions[key] = posMs
        }
        return Result.success(Unit)
    }

    override fun coreVersion(): String = "in-memory fixtures"

    companion object {
        val DEFAULT_WAVEFORM: List<Float> = listOf(
            0.25f, 0.42f, 0.78f, 0.92f, 0.64f, 0.35f, 0.50f, 0.88f,
            0.96f, 0.72f, 0.45f, 0.30f, 0.58f, 0.84f, 0.90f, 0.62f,
            0.40f, 0.55f, 0.76f, 0.98f, 0.70f, 0.48f, 0.34f, 0.60f,
            0.82f, 0.68f, 0.44f, 0.38f, 0.66f, 0.52f, 0.36f, 0.24f,
        )
    }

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

    val threadMessages: Map<String, List<MessageItem>> = mapOf(
        "whatsapp:biz:biz:4917@s.whatsapp.net" to listOf(
            MessageItem(
                provider = ProviderKind.WhatsApp,
                accountId = "biz",
                chatId = "biz:4917@s.whatsapp.net",
                msgId = "business:3A9DD000",
                senderId = "dana",
                senderName = "Dana Customer",
                fromMe = false,
                ts = "2026-12-01T16:20:00Z",
                body = "Hey! Quick check on the Q4 contract before we close out.",
            ),
            MessageItem(
                provider = ProviderKind.WhatsApp,
                accountId = "biz",
                chatId = "biz:4917@s.whatsapp.net",
                msgId = "business:3A9DD001",
                senderId = "dana",
                senderName = "Dana Customer",
                fromMe = false,
                ts = "2026-12-02T09:15:00Z",
                body = "Can you send the invoice for November? Portal is https://postbox.app/invoices",
            ),
            MessageItem(
                provider = ProviderKind.WhatsApp,
                accountId = "biz",
                chatId = "biz:4917@s.whatsapp.net",
                msgId = "personal:3A9DD002",
                senderId = "me",
                senderName = "You",
                fromMe = true,
                ts = "2026-12-02T09:18:00Z",
                body = "> Can you send the invoice for November?\n\nThe invoice is attached, thanks Dana!",
                replyToId = "3A9DD001",
                reactions = listOf(
                    ReactionItem("👍", 1, fromMe = false),
                    ReactionItem("❤️", 1, fromMe = true),
                ),
                readStatus = MessageReadStatus.Read,
            ),
            MessageItem(
                provider = ProviderKind.WhatsApp,
                accountId = "biz",
                chatId = "biz:4917@s.whatsapp.net",
                msgId = "business:3A9DD003",
                senderId = "dana",
                senderName = "Dana Customer",
                fromMe = false,
                ts = "2026-12-02T09:42:00Z",
                body = "Got it, looks great! Can we finalize Friday morning?",
                reactions = listOf(ReactionItem("🔥", 2, fromMe = true)),
            ),
        ),
        "whatsapp:personal:personal:4915@s.whatsapp.net" to listOf(
            MessageItem(
                provider = ProviderKind.WhatsApp,
                accountId = "personal",
                chatId = "personal:4915@s.whatsapp.net",
                msgId = "fam-1",
                senderId = "mom",
                senderName = "Mom",
                fromMe = false,
                ts = "2026-12-02T08:50:00Z",
                body = "Dinner at 7 tonight?",
            ),
            MessageItem(
                provider = ProviderKind.WhatsApp,
                accountId = "personal",
                chatId = "personal:4915@s.whatsapp.net",
                msgId = "fam-2",
                senderId = "leo",
                senderName = "Leo",
                fromMe = false,
                ts = "2026-12-02T09:12:00Z",
                body = "Count me in!",
            ),
        ),
        "slack:T001:slack:T001:C01" to listOf(
            MessageItem(
                provider = ProviderKind.Slack,
                accountId = "T001",
                chatId = "slack:T001:C01",
                msgId = "1733130600.000100",
                senderId = "U01",
                senderName = "Priya",
                fromMe = false,
                ts = "2026-12-02T09:10:00Z",
                body = "New mockups are up at https://figma.com/file/postbox-m3 — take a look!",
                reactions = listOf(
                    ReactionItem("👀", 2, fromMe = false),
                    ReactionItem("🚀", 1, fromMe = true),
                ),
            ),
            MessageItem(
                provider = ProviderKind.Slack,
                accountId = "T001",
                chatId = "slack:T001:C01",
                msgId = "1733131200.000200",
                senderId = "U02",
                senderName = "Marcus",
                fromMe = false,
                ts = "2026-12-02T09:20:00Z",
                body = "Love the floating pill composer and the inset reply banner.",
                replyToId = "1733130600.000100",
            ),
            MessageItem(
                provider = ProviderKind.Slack,
                accountId = "T001",
                chatId = "slack:T001:C01",
                msgId = "1733131800.000300",
                senderId = "U01",
                senderName = "Priya",
                fromMe = false,
                ts = "2026-12-02T09:30:00Z",
                body = "Updated the quote card spacing too, ready for Android.",
                replyToId = "1733130600.000100",
            ),
            MessageItem(
                provider = ProviderKind.Slack,
                accountId = "T001",
                chatId = "slack:T001:C01",
                msgId = "1733132400.000400",
                senderId = "me",
                senderName = "You",
                fromMe = true,
                ts = "2026-12-02T09:40:00Z",
                body = "Reminder: the invoice layout needs a quick review before 11.",
                readStatus = MessageReadStatus.Sent,
            ),
        ),
        "telegram:telegram:telegram:881" to listOf(
            MessageItem(
                provider = ProviderKind.Telegram,
                accountId = "telegram",
                chatId = "telegram:881",
                msgId = "tg-1",
                senderId = "alex",
                senderName = "Alex",
                fromMe = false,
                ts = "2026-12-02T09:58:00Z",
                body = "Lunch on Friday?",
            ),
        ),
        "signal:signal:signal:+10000000001" to listOf(
            MessageItem(
                provider = ProviderKind.Signal,
                accountId = "signal",
                chatId = "signal:+10000000001",
                msgId = "sig-1",
                senderId = "sam",
                senderName = "Sam",
                fromMe = false,
                ts = "2026-12-02T08:40:00Z",
                body = "Sounds good",
            ),
        ),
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
