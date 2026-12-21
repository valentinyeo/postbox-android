package dev.postbox.android.data

import dev.postbox.android.ffi.FfiAccount
import dev.postbox.android.ffi.FfiAvatarState
import dev.postbox.android.ffi.FfiChat
import dev.postbox.android.ffi.FfiExtraMedia
import dev.postbox.android.ffi.FfiInboxTab
import dev.postbox.android.ffi.FfiMediaResult
import dev.postbox.android.ffi.FfiMessage
import dev.postbox.android.ffi.FfiMessageHit
import dev.postbox.android.ffi.FfiQuotedReply
import dev.postbox.android.ffi.FfiReaction
import dev.postbox.android.ffi.FfiRemoteArchive
import dev.postbox.android.ffi.FfiSendResult
import dev.postbox.android.ffi.FfiTranscript
import dev.postbox.android.ffi.FfiViewQuery
import dev.postbox.android.ffi.HubProbeSummary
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
    val hibernatedUntil: Long? = null,
) {
    val key: String get() = "${provider.wire}:$accountId"

    val filter: AccountFilter.Single get() = AccountFilter.Single(provider, accountId)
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
    val archivedForever: Boolean = false,
    val hibernatedUntil: Long? = null,
    val hibernatedByWorkspace: Boolean = false,
) {
    val key: String get() = "${provider.wire}:$accountId:$chatId"

    val accountKey: String get() = "${provider.wire}:$accountId"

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

data class ViewQuery(
    val tab: InboxTab,
    val filter: AccountFilter,
    val unreadOnly: Boolean,
    val nowUnix: Long,
)

sealed interface RemoteArchive {
    data object LocalOnly : RemoteArchive

    data object Synced : RemoteArchive

    data class Failed(val reason: String) : RemoteArchive
}

sealed interface AvatarState {
    class Ready(val bytes: ByteArray) : AvatarState

    data object Pending : AvatarState

    data object Missing : AvatarState
}

data class MessageHit(
    val provider: ProviderKind,
    val accountId: String,
    val chatId: String,
    val chatTitle: String,
    val msgId: String,
    val senderName: String,
    val snippet: String,
)

data class SearchResults(val chats: List<ChatItem>, val messages: List<MessageHit>) {
    val isEmpty: Boolean get() = chats.isEmpty() && messages.isEmpty()

    companion object {
        val NONE = SearchResults(emptyList(), emptyList())
    }
}

enum class MessageReadStatus(val wire: String) {
    None("none"),
    Sending("sending"),
    Sent("sent"),
    Delivered("delivered"),
    Read("read"),
    Failed("failed");

    companion object {
        fun fromWire(raw: String): MessageReadStatus =
            entries.firstOrNull { it.wire == raw.trim().lowercase() } ?: None
    }
}

enum class DictationLanguage(val wire: String, val label: String) {
    Auto("auto", "Auto"),
    English("en", "English"),
    German("de", "German");

    companion object {
        fun fromWire(raw: String?): DictationLanguage =
            entries.firstOrNull { it.wire == raw?.trim()?.lowercase() } ?: Auto
    }
}

data class ExtraMediaAttachment(
    val fileIndex: Int,
    val mediaKind: String,
    val mimeType: String? = null,
    val filename: String? = null,
    val fileSize: Long? = null,
)

data class MediaItemDescriptor(
    val msgId: String,
    val fileIndex: Int?,
    val mediaKind: String,
    val mimeType: String?,
    val filename: String?,
    val fileSize: Long?,
) {
    val cacheKey: String get() = if (fileIndex == null) msgId else "$msgId:file:$fileIndex"

    val isImage: Boolean get() = mediaKind == "image" || mediaKind == "gif" || mediaKind == "sticker"

    val isVideo: Boolean get() = mediaKind == "video"

    val isVoice: Boolean get() = mediaKind == "voice" || mediaKind == "audio"
}

sealed interface MediaFetchResult {
    data class Ready(val path: String, val mime: String) : MediaFetchResult

    data object Pending : MediaFetchResult

    data class Unavailable(val status: Int, val message: String) : MediaFetchResult

    data object Gone : MediaFetchResult
}

data class VoiceTranscript(
    val text: String,
    val summary: String? = null,
    val language: String = "auto",
)

data class StagedAttachment(
    val id: String,
    val filePath: String,
    val filename: String,
    val mimeType: String,
    val mediaKind: String,
    val fileSize: Long,
)

data class ReactionItem(val emoji: String, val count: Int, val fromMe: Boolean)

data class QuotedReply(val msgId: String, val senderName: String?, val snippet: String)

data class MessageItem(
    val provider: ProviderKind,
    val accountId: String,
    val chatId: String,
    val msgId: String,
    val senderId: String,
    val senderName: String,
    val fromMe: Boolean,
    val ts: String,
    val body: String,
    val replyToId: String? = null,
    val replyBroadcast: Boolean = false,
    val quoted: QuotedReply? = null,
    val mediaKind: String? = null,
    val mimeType: String? = null,
    val filename: String? = null,
    val fileSize: Long? = null,
    val extraMedia: List<ExtraMediaAttachment> = emptyList(),
    val durationSecs: Int? = null,
    val waveform: List<Float> = emptyList(),
    val reactions: List<ReactionItem> = emptyList(),
    val readStatus: MessageReadStatus = MessageReadStatus.None,
    val deleted: Boolean = false,
    val clientId: String? = null,
) {
    val key: String get() = "${provider.wire}:$accountId:$chatId:$msgId"

    fun allMediaItems(): List<MediaItemDescriptor> {
        val items = mutableListOf<MediaItemDescriptor>()
        if (!mediaKind.isNullOrBlank()) {
            items += MediaItemDescriptor(
                msgId = msgId,
                fileIndex = null,
                mediaKind = mediaKind.lowercase(),
                mimeType = mimeType,
                filename = filename,
                fileSize = fileSize,
            )
        }
        extraMedia.forEach { extra ->
            items += MediaItemDescriptor(
                msgId = msgId,
                fileIndex = extra.fileIndex,
                mediaKind = extra.mediaKind.lowercase(),
                mimeType = extra.mimeType,
                filename = extra.filename,
                fileSize = extra.fileSize,
            )
        }
        return items
    }
}

data class SendResult(
    val clientId: String,
    val msgId: String,
    val ts: String,
    val status: String,
    val message: MessageItem,
)

data class SyncBatch(
    val nextLastEventId: String?,
    val resetRequired: Boolean,
    val eventCount: Int,
    val changedChatIds: List<String>,
)

enum class PostboxErrorKind { InvalidUrl, InvalidToken, Storage, LimitReached, Hub, Internal, NativeUnavailable }

class PostboxException(val kind: PostboxErrorKind, message: String) : Exception(message)

interface PostboxRepository {
    fun validate(credentials: HubCredentials): Result<String>

    fun connectAndSync(credentials: HubCredentials): Result<SyncSummary>

    fun resync(): Result<SyncSummary>

    fun pollEvents(lastEventId: String?, timeoutMs: Long): Result<SyncBatch>

    fun chats(query: ViewQuery): Result<List<ChatItem>>

    fun accounts(nowUnix: Long): Result<List<AccountSummary>>

    fun archive(chat: ChatItem, archived: Boolean): Result<RemoteArchive>

    fun setArchiveForever(chat: ChatItem, forever: Boolean): Result<Unit>

    fun hibernateChat(chat: ChatItem, wakeAtUnix: Long?): Result<Unit>

    fun hibernateWorkspace(account: AccountFilter.Single, wakeAtUnix: Long?): Result<Unit>

    fun togglePin(chat: ChatItem): Result<Boolean>

    fun search(query: String, limit: Int): Result<SearchResults>

    fun saveDraft(chat: ChatItem, text: String): Result<Unit>

    fun loadDraft(chat: ChatItem): Result<String>

    fun cachedAvatar(chat: ChatItem): Result<ByteArray?>

    fun fetchAvatar(chat: ChatItem): Result<AvatarState>

    fun loadMessages(chat: ChatItem, limit: Int = 80, beforeId: String? = null): Result<List<MessageItem>>

    fun sendTextMessage(
        chat: ChatItem,
        text: String,
        replyToId: String? = null,
        threadTs: String? = null,
        replyBroadcast: Boolean = false,
        clientId: String,
    ): Result<SendResult>

    fun reactToMessage(chat: ChatItem, msgId: String, emoji: String, remove: Boolean): Result<Unit>

    fun deleteMessage(chat: ChatItem, msgId: String): Result<Unit>

    fun markChatRead(chat: ChatItem, latestMsgId: String? = null): Result<Unit>

    fun fetchSlackPermalink(chat: ChatItem, msgTs: String): Result<String>

    fun fetchMediaAttachment(
        chat: ChatItem,
        msgId: String,
        fileIndex: Int? = null,
    ): Result<MediaFetchResult>

    fun sendMediaMessage(
        chat: ChatItem,
        filePath: String,
        filename: String,
        caption: String,
        replyToId: String? = null,
        ptt: Boolean = false,
        clientId: String,
    ): Result<SendResult>

    fun encodePcmToOggOpus(pcmSamples: ShortArray, sampleRate: Int = 48_000): Result<ByteArray>

    fun transcribeAudio(oggBytes: ByteArray, language: DictationLanguage): Result<String>

    fun getCachedTranscript(msgKey: String): Result<VoiceTranscript?>

    fun saveCachedTranscript(msgKey: String, transcript: VoiceTranscript): Result<Unit>

    fun getVoicePositionMs(chat: ChatItem, msgId: String): Result<Long>

    fun saveVoicePositionMs(chat: ChatItem, msgId: String, posMs: Long, durMs: Long): Result<Unit>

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
        it.connectAndSyncChats(credentials.hubUrl, credentials.bearerToken).toSyncSummary()
    }

    override fun resync(): Result<SyncSummary> = call { it.resyncAfterReset().toSyncSummary() }

    override fun pollEvents(lastEventId: String?, timeoutMs: Long): Result<SyncBatch> = call { engine ->
        val batch = engine.pollSseOnce(lastEventId, timeoutMs.coerceAtLeast(0).toULong())
        SyncBatch(
            nextLastEventId = batch.nextLastEventId,
            resetRequired = batch.resetRequired,
            eventCount = batch.eventCount.toInt(),
            changedChatIds = batch.changedChatIds,
        )
    }

    override fun chats(query: ViewQuery): Result<List<ChatItem>> = call { engine ->
        val single = query.filter as? AccountFilter.Single
        val view = FfiViewQuery(
            tab = query.tab.toFfi(),
            provider = single?.provider?.wire,
            accountId = single?.accountId,
            unreadOnly = query.unreadOnly,
            nowUnix = query.nowUnix,
        )
        engine.listView(view).mapNotNull { it.toChatItem() }
    }

    override fun accounts(nowUnix: Long): Result<List<AccountSummary>> = call { engine ->
        engine.listCachedAccounts(nowUnix).mapNotNull { it.toAccountSummary() }
    }

    override fun archive(chat: ChatItem, archived: Boolean): Result<RemoteArchive> = call {
        when (val outcome = it.archiveChat(chat.provider.wire, chat.accountId, chat.chatId, archived)) {
            is FfiRemoteArchive.LocalOnly -> RemoteArchive.LocalOnly
            is FfiRemoteArchive.Synced -> RemoteArchive.Synced
            is FfiRemoteArchive.Failed -> RemoteArchive.Failed(outcome.reason)
        }
    }

    override fun setArchiveForever(chat: ChatItem, forever: Boolean): Result<Unit> = call {
        it.setArchiveForever(chat.provider.wire, chat.accountId, chat.chatId, forever)
    }

    override fun hibernateChat(chat: ChatItem, wakeAtUnix: Long?): Result<Unit> = call {
        it.hibernateChat(chat.provider.wire, chat.accountId, chat.chatId, wakeAtUnix)
    }

    override fun hibernateWorkspace(account: AccountFilter.Single, wakeAtUnix: Long?): Result<Unit> = call {
        it.hibernateWorkspace(account.provider.wire, account.accountId, wakeAtUnix)
    }

    override fun togglePin(chat: ChatItem): Result<Boolean> = call {
        it.togglePinChat(chat.provider.wire, chat.accountId, chat.chatId)
    }

    override fun search(query: String, limit: Int): Result<SearchResults> = call { engine ->
        val found = engine.searchLocal(query, limit.coerceAtLeast(1).toUInt())
        SearchResults(
            chats = found.chats.mapNotNull { it.toChatItem() },
            messages = found.messages.mapNotNull { it.toMessageHit() },
        )
    }

    override fun saveDraft(chat: ChatItem, text: String): Result<Unit> = call {
        it.saveDraft(chat.provider.wire, chat.accountId, chat.chatId, text)
    }

    override fun loadDraft(chat: ChatItem): Result<String> = call {
        it.loadDraft(chat.provider.wire, chat.accountId, chat.chatId)
    }

    override fun cachedAvatar(chat: ChatItem): Result<ByteArray?> = call {
        it.getCachedAvatar(chat.provider.wire, chat.accountId, chat.chatId)
    }

    override fun fetchAvatar(chat: ChatItem): Result<AvatarState> = call {
        when (val state = it.fetchAvatarNonblocking(chat.provider.wire, chat.accountId, chat.chatId)) {
            is FfiAvatarState.Ready -> AvatarState.Ready(state.bytes)
            is FfiAvatarState.Pending -> AvatarState.Pending
            is FfiAvatarState.Missing -> AvatarState.Missing
        }
    }

    override fun loadMessages(chat: ChatItem, limit: Int, beforeId: String?): Result<List<MessageItem>> = call { engine ->
        engine.loadMessages(
            chat.provider.wire,
            chat.accountId,
            chat.chatId,
            limit.coerceAtLeast(1).toUInt(),
            beforeId,
        ).mapNotNull { it.toMessageItem() }
    }

    override fun sendTextMessage(
        chat: ChatItem,
        text: String,
        replyToId: String?,
        threadTs: String?,
        replyBroadcast: Boolean,
        clientId: String,
    ): Result<SendResult> = call { engine ->
        engine.sendTextMessage(
            chat.provider.wire,
            chat.accountId,
            chat.chatId,
            text,
            replyToId,
            threadTs,
            replyBroadcast,
            clientId,
        ).toSendResult()
    }

    override fun reactToMessage(chat: ChatItem, msgId: String, emoji: String, remove: Boolean): Result<Unit> = call {
        it.reactToMessage(chat.provider.wire, chat.accountId, chat.chatId, msgId, emoji, remove)
    }

    override fun deleteMessage(chat: ChatItem, msgId: String): Result<Unit> = call {
        it.deleteMessage(chat.provider.wire, chat.accountId, chat.chatId, msgId)
    }

    override fun markChatRead(chat: ChatItem, latestMsgId: String?): Result<Unit> = call {
        it.markChatRead(chat.provider.wire, chat.accountId, chat.chatId, latestMsgId)
    }

    override fun fetchSlackPermalink(chat: ChatItem, msgTs: String): Result<String> = call {
        it.fetchSlackPermalink(chat.accountId, chat.chatId, msgTs)
    }

    override fun fetchMediaAttachment(
        chat: ChatItem,
        msgId: String,
        fileIndex: Int?,
    ): Result<MediaFetchResult> = call { engine ->
        when (val res = engine.fetchMediaAttachment(
            chat.provider.wire,
            chat.accountId,
            chat.chatId,
            msgId,
            fileIndex?.toUInt(),
        )) {
            is FfiMediaResult.Ready -> MediaFetchResult.Ready(res.path, res.mime)
            is FfiMediaResult.Pending -> MediaFetchResult.Pending
            is FfiMediaResult.Unavailable -> MediaFetchResult.Unavailable(res.status.toInt(), res.message)
            is FfiMediaResult.Gone -> MediaFetchResult.Gone
        }
    }

    override fun sendMediaMessage(
        chat: ChatItem,
        filePath: String,
        filename: String,
        caption: String,
        replyToId: String?,
        ptt: Boolean,
        clientId: String,
    ): Result<SendResult> = call { engine ->
        engine.sendMediaMessage(
            chat.provider.wire,
            chat.accountId,
            chat.chatId,
            filePath,
            filename,
            caption,
            replyToId,
            ptt,
            clientId,
        ).toSendResult()
    }

    override fun encodePcmToOggOpus(pcmSamples: ShortArray, sampleRate: Int): Result<ByteArray> = call { engine ->
        engine.encodePcmToOggOpus(pcmSamples.toList(), sampleRate.coerceAtLeast(1).toUInt())
    }

    override fun transcribeAudio(oggBytes: ByteArray, language: DictationLanguage): Result<String> = call { engine ->
        engine.transcribeAudio(oggBytes, language.wire)
    }

    override fun getCachedTranscript(msgKey: String): Result<VoiceTranscript?> = call { engine ->
        engine.getCachedTranscript(msgKey)?.toVoiceTranscript()
    }

    override fun saveCachedTranscript(msgKey: String, transcript: VoiceTranscript): Result<Unit> = call { engine ->
        engine.saveCachedTranscript(msgKey, transcript.language, transcript.text, transcript.summary)
    }

    override fun getVoicePositionMs(chat: ChatItem, msgId: String): Result<Long> = call { engine ->
        engine.getVoicePosition(chat.provider.wire, chat.accountId, chat.chatId, msgId)?.toLong() ?: 0L
    }

    override fun saveVoicePositionMs(chat: ChatItem, msgId: String, posMs: Long, durMs: Long): Result<Unit> = call {
        it.saveVoicePosition(
            chat.provider.wire,
            chat.accountId,
            chat.chatId,
            msgId,
            posMs.coerceAtLeast(0L).toULong(),
            durMs.coerceAtLeast(0L).toULong(),
        )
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
        is PostboxFfiException.LimitReached -> PostboxException(PostboxErrorKind.LimitReached, text)
        is PostboxFfiException.HubException -> PostboxException(PostboxErrorKind.Hub, text)
        is PostboxFfiException.InternalException -> PostboxException(PostboxErrorKind.Internal, text)
        is LinkageError -> PostboxException(PostboxErrorKind.NativeUnavailable, "Native Postbox core is unavailable")
        else -> PostboxException(PostboxErrorKind.Internal, text.ifEmpty { javaClass.simpleName })
    }
}

private fun InboxTab.toFfi(): FfiInboxTab = when (this) {
    InboxTab.Inbox, InboxTab.Accounts -> FfiInboxTab.INBOX
    InboxTab.Hibernated -> FfiInboxTab.HIBERNATED
    InboxTab.Archived -> FfiInboxTab.ARCHIVED
}

private fun HubProbeSummary.toSyncSummary() = SyncSummary(
    normalizedUrl = normalizedUrl,
    accountCount = accountCount.toInt(),
    chatCount = chatCount.toInt(),
)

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
        archivedForever = archivedForever,
        hibernatedUntil = hibernatedUntil,
        hibernatedByWorkspace = hibernatedByWorkspace,
    )
}

private fun FfiAccount.toAccountSummary(): AccountSummary? {
    val kind = ProviderKind.fromWire(provider) ?: return null
    return AccountSummary(kind, accountId, label, state, unreadCount.toInt(), hibernatedUntil)
}

private fun FfiMessageHit.toMessageHit(): MessageHit? {
    val kind = ProviderKind.fromWire(provider) ?: return null
    return MessageHit(kind, accountId, chatId, chatTitle, msgId, senderName, snippet)
}

private fun FfiReaction.toReactionItem() = ReactionItem(
    emoji = emoji,
    count = count.toInt(),
    fromMe = fromMe,
)

private fun FfiQuotedReply.toQuotedReply() = QuotedReply(
    msgId = msgId,
    senderName = senderName,
    snippet = snippet,
)

private fun FfiExtraMedia.toExtraMediaAttachment() = ExtraMediaAttachment(
    fileIndex = fileIndex.toInt(),
    mediaKind = mediaKind,
    mimeType = mimeType,
    filename = filename,
    fileSize = fileSize?.toLong(),
)

private fun FfiTranscript.toVoiceTranscript() = VoiceTranscript(
    text = text,
    summary = summary,
    language = language,
)

private fun FfiMessage.toMessageItem(): MessageItem? {
    val kind = ProviderKind.fromWire(provider) ?: return null
    return MessageItem(
        provider = kind,
        accountId = accountId,
        chatId = chatId,
        msgId = msgId,
        senderId = senderId,
        senderName = senderName,
        fromMe = fromMe,
        ts = ts,
        body = body,
        replyToId = replyToId,
        replyBroadcast = replyBroadcast,
        quoted = quoted?.toQuotedReply(),
        mediaKind = mediaKind,
        mimeType = mimeType,
        filename = filename,
        fileSize = fileSize?.toLong(),
        extraMedia = extraMedia.map { it.toExtraMediaAttachment() },
        reactions = reactions.map { it.toReactionItem() },
        readStatus = MessageReadStatus.fromWire(readStatus),
        deleted = deleted,
    )
}

private fun FfiSendResult.toSendResult(): SendResult {
    val item = message.toMessageItem()
        ?: throw PostboxException(PostboxErrorKind.Internal, "unknown provider in send result")
    return SendResult(
        clientId = clientId,
        msgId = msgId,
        ts = ts,
        status = status,
        message = item.copy(clientId = clientId),
    )
}
