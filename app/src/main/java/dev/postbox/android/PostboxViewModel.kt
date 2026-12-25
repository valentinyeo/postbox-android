package dev.postbox.android

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.postbox.android.data.AccountFilter
import dev.postbox.android.data.AccountSummary
import dev.postbox.android.data.AndroidAudioRecordSource
import dev.postbox.android.data.AvatarCacheManager
import dev.postbox.android.data.ChatItem
import dev.postbox.android.data.DictationLanguage
import dev.postbox.android.data.HibernatePreset
import dev.postbox.android.data.HibernatePresets
import dev.postbox.android.data.HubConfigValidator
import dev.postbox.android.data.HubCredentialStore
import dev.postbox.android.data.HubCredentials
import dev.postbox.android.data.HubValidation
import dev.postbox.android.data.InboxQuery
import dev.postbox.android.data.InboxTab
import dev.postbox.android.data.MAX_PINS
import dev.postbox.android.data.MediaFetchResult
import dev.postbox.android.data.MediaItemDescriptor
import dev.postbox.android.data.MediaPlayerVoiceAudioEngine
import dev.postbox.android.data.MessageItem
import dev.postbox.android.data.PcmAudioSource
import dev.postbox.android.data.PostboxErrorKind
import dev.postbox.android.data.PostboxException
import dev.postbox.android.data.PostboxRepository
import dev.postbox.android.data.ProviderKind
import dev.postbox.android.data.RecordingMode
import dev.postbox.android.data.RemoteArchive
import dev.postbox.android.data.SearchResults
import dev.postbox.android.data.SseSyncCoordinator
import dev.postbox.android.data.StagedAttachment
import dev.postbox.android.data.SyncStatus
import dev.postbox.android.data.ThemeMode
import dev.postbox.android.data.ThemePreferences
import dev.postbox.android.data.ThreadHelpers
import dev.postbox.android.data.ViewQuery
import dev.postbox.android.data.findChat
import dev.postbox.android.data.VoiceAudioEngine
import dev.postbox.android.data.VoicePlaybackState
import dev.postbox.android.data.VoicePlayerController
import dev.postbox.android.data.VoiceRecorder
import dev.postbox.android.data.VoiceRecordingState
import dev.postbox.android.data.VoiceTranscript
import dev.postbox.android.notifications.ChatKey
import dev.postbox.android.ui.LightboxState
import java.io.File
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class ConnectUiState(
    val hubUrl: String = "",
    val token: String = "",
    val tokenVisible: Boolean = false,
    val connecting: Boolean = false,
    val error: String? = null,
)

data class UndoArchive(val chat: ChatItem, val serial: Long)

data class Notice(val message: String, val serial: Long)

data class SearchUiState(
    val open: Boolean = false,
    val query: String = "",
    val results: SearchResults = SearchResults.NONE,
)

data class InboxUiState(
    val chats: List<ChatItem> = emptyList(),
    val accounts: List<AccountSummary> = emptyList(),
    val filter: AccountFilter = AccountFilter.AllLive,
    val tab: InboxTab = InboxTab.Inbox,
    val unreadOnly: Boolean = false,
    val hubUrl: String = "",
    val hubOnline: Boolean = false,
    val coreVersion: String = "",
    val nowUnix: Long = 0,
    val error: String? = null,
    val undo: UndoArchive? = null,
    val notice: Notice? = null,
    val actionsFor: ChatItem? = null,
    val workspaceFor: AccountFilter.Single? = null,
    val search: SearchUiState = SearchUiState(),
)

data class ThreadUiState(
    val chat: ChatItem,
    val accountLabel: String = "",
    val messages: List<MessageItem> = emptyList(),
    val loading: Boolean = false,
    val draft: String = "",
    val replyTo: MessageItem? = null,
    val activeSlackThreadRootId: String? = null,
    val slackThreadDraft: String = "",
    val slackThreadBroadcast: Boolean = false,
    val actionsFor: MessageItem? = null,
    val reactionPickerFor: MessageItem? = null,
    val recentEmojis: List<String> = ThreadHelpers.DEFAULT_RECENT_EMOJIS,
    val mediaStates: Map<String, MediaFetchResult> = emptyMap(),
    val transcripts: Map<String, VoiceTranscript> = emptyMap(),
    val expandedTranscripts: Set<String> = emptySet(),
    val transcribingMsgKeys: Set<String> = emptySet(),
    val stagedAttachments: List<StagedAttachment> = emptyList(),
    val lightbox: LightboxState? = null,
    val nowUnix: Long = 0,
    val notice: Notice? = null,
)

data class PostboxUiState(
    val connected: Boolean = false,
    val theme: ThemeMode = ThemeMode.ZincDark,
    val dictationLanguage: DictationLanguage = DictationLanguage.Auto,
    val connect: ConnectUiState = ConnectUiState(),
    val inbox: InboxUiState = InboxUiState(),
    val thread: ThreadUiState? = null,
)

class PostboxViewModel(
    private val repository: PostboxRepository,
    private val credentials: HubCredentialStore,
    private val themes: ThemePreferences,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = { System.currentTimeMillis() / 1000 },
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
    voiceAudioEngine: VoiceAudioEngine = MediaPlayerVoiceAudioEngine(),
    pcmAudioSourceFactory: () -> PcmAudioSource = { AndroidAudioRecordSource() },
) : ViewModel() {
    private val mutableState = MutableStateFlow(
        PostboxUiState(
            theme = themes.load(),
            dictationLanguage = themes.loadDictationLanguage(),
        ),
    )
    val state: StateFlow<PostboxUiState> = mutableState.asStateFlow()

    private val avatarCache = AvatarCacheManager(repository, viewModelScope, io)
    val avatars: StateFlow<Map<String, ByteArray>> = avatarCache.avatars

    private val voicePlayer = VoicePlayerController(repository, viewModelScope, voiceAudioEngine, io)
    val voicePlayback: StateFlow<VoicePlaybackState> = voicePlayer.state

    val voiceRecorder = VoiceRecorder(viewModelScope, pcmAudioSourceFactory, io)
    val voiceRecording: StateFlow<VoiceRecordingState> = voiceRecorder.state

    private val hubReady = CompletableDeferred<Unit>()
    private val hubLoaded = CompletableDeferred<Unit>()
    private val liveSync = SseSyncCoordinator(
        repository = repository,
        onChanged = {
            reloadCache()
            refreshOpenThread()
        },
        onStatus = { status -> updateInbox { it.copy(hubOnline = status == SyncStatus.Live) } },
        io = io,
    )
    private var serial = 0L
    private var wakeTimer: Job? = null
    private var searchJob: Job? = null
    private val draftLock = Mutex()

    init {
        viewModelScope.launch {
            val saved = withContext(io) { credentials.load() }
            if (saved == null) {
                hubLoaded.complete(Unit)
                return@launch
            }
            mutableState.update {
                it.copy(
                    connected = true,
                    connect = it.connect.copy(hubUrl = saved.hubUrl),
                    inbox = it.inbox.copy(hubUrl = saved.hubUrl),
                )
            }
            reloadCache()
            hubLoaded.complete(Unit)
            sync(saved)
        }
    }

    fun currentZone(): ZoneId = zone()

    suspend fun runLiveSync() {
        hubReady.await()
        liveSync.run()
    }

    fun onHubUrlChange(value: String) = updateConnect { it.copy(hubUrl = value, error = null) }

    fun onTokenChange(value: String) = updateConnect { it.copy(token = value, error = null) }

    fun onToggleTokenVisible() = updateConnect { it.copy(tokenVisible = !it.tokenVisible) }

    fun onConnect() {
        val form = mutableState.value.connect
        if (form.connecting) return
        when (val check = HubConfigValidator.validate(form.hubUrl, form.token)) {
            is HubValidation.Invalid -> updateConnect { it.copy(error = check.message) }
            is HubValidation.Valid -> connect(HubCredentials(check.normalizedUrl, check.token))
        }
    }

    fun onThemeChange(mode: ThemeMode) {
        themes.save(mode)
        mutableState.update { it.copy(theme = mode) }
    }

    fun onDictationLanguageChange(language: DictationLanguage) {
        themes.saveDictationLanguage(language)
        mutableState.update { it.copy(dictationLanguage = language) }
    }

    override fun onCleared() {
        voicePlayer.release()
        voiceRecorder.cancel()
        super.onCleared()
    }

    fun onSelectTab(tab: InboxTab) = refreshAfter { it.copy(tab = tab) }

    fun onSelectFilter(filter: AccountFilter) = refreshAfter { it.copy(filter = filter, tab = InboxTab.Inbox) }

    fun onToggleUnreadOnly() = refreshAfter { it.copy(unreadOnly = !it.unreadOnly) }

    fun onSwipeArchive(chat: ChatItem) {
        val token = nextSerial()
        updateInbox { inbox ->
            inbox.copy(chats = inbox.chats.filterNot { it.key == chat.key }, undo = UndoArchive(chat, token))
        }
        archive(chat, archived = true)
    }

    fun onUndoArchive(undo: UndoArchive) {
        updateInbox { if (it.undo == undo) it.copy(undo = null) else it }
        archive(undo.chat, archived = false)
    }

    fun onUndoShown(undo: UndoArchive) = updateInbox { if (it.undo == undo) it.copy(undo = null) else it }

    fun onNoticeShown(notice: Notice) = updateInbox { if (it.notice == notice) it.copy(notice = null) else it }

    fun onOpenActions(chat: ChatItem) = updateInbox { it.copy(actionsFor = chat) }

    fun onDismissActions() = updateInbox { it.copy(actionsFor = null) }

    fun onOpenWorkspace(account: AccountFilter.Single) = updateInbox { it.copy(actionsFor = null, workspaceFor = account) }

    fun onDismissWorkspace() = updateInbox { it.copy(workspaceFor = null) }

    fun onHibernate(chat: ChatItem, preset: HibernatePreset) {
        val wake = HibernatePresets.wakeAt(preset, clock(), zone())
        mutate(close = true) { repository.hibernateChat(chat, wake) }
    }

    fun onHibernateWorkspace(account: AccountFilter.Single, preset: HibernatePreset) {
        val wake = HibernatePresets.wakeAt(preset, clock(), zone())
        mutate(close = true) { repository.hibernateWorkspace(account, wake) }
    }

    fun onWakeNow(chat: ChatItem) = mutate {
        repository.hibernateChat(chat, null).mapCatching {
            if (chat.hibernatedByWorkspace) {
                val account = AccountFilter.Single(chat.provider, chat.accountId)
                repository.hibernateWorkspace(account, null).getOrThrow()
            }
        }
    }

    fun onTogglePin(chat: ChatItem) = mutate(close = true) { repository.togglePin(chat) }

    fun onArchiveFromSheet(chat: ChatItem) {
        updateInbox { it.copy(actionsFor = null) }
        onSwipeArchive(chat)
    }

    fun onArchiveForever(chat: ChatItem) = mutate(close = true) { repository.setArchiveForever(chat, true) }

    fun onUnarchive(chat: ChatItem) = archive(chat, archived = false)

    fun onOpenSearch() = updateInbox { it.copy(search = SearchUiState(open = true)) }

    fun onCloseSearch() {
        searchJob?.cancel()
        updateInbox { it.copy(search = SearchUiState()) }
    }

    fun onSearchQueryChange(query: String) {
        updateInbox { it.copy(search = it.search.copy(query = query)) }
        searchJob?.cancel()
        if (query.isBlank()) {
            updateInbox { it.copy(search = it.search.copy(results = SearchResults.NONE)) }
            return
        }
        searchJob = viewModelScope.launch {
            val found = withContext(io) { repository.search(query, SEARCH_LIMIT) }
            found.onSuccess { results ->
                updateInbox { if (it.search.query == query) it.copy(search = it.search.copy(results = results)) else it }
            }.onFailure { showNotice(it.userMessage()) }
        }
    }

    fun onDraftChange(chat: ChatItem, text: String) {
        viewModelScope.launch {
            draftLock.withLock { withContext(io) { repository.saveDraft(chat, text) } }
                .onFailure { showNotice(it.userMessage()) }
        }
    }

    suspend fun loadDraft(chat: ChatItem): String =
        draftLock.withLock { withContext(io) { repository.loadDraft(chat) } }.getOrDefault("")

    fun onSearchResult(account: AccountFilter.Single) {
        onCloseSearch()
        refreshAfter { it.copy(filter = account, tab = InboxTab.Inbox) }
    }

    fun onOpenChat(chat: ChatItem) {
        val label = mutableState.value.inbox.accounts
            .firstOrNull { it.provider == chat.provider && it.accountId == chat.accountId }
            ?.label
            ?: chat.accountId
        val now = clock()
        mutableState.update {
            it.copy(
                thread = ThreadUiState(
                    chat = chat,
                    accountLabel = label,
                    loading = true,
                    nowUnix = now,
                ),
            )
        }
        viewModelScope.launch {
            val draft = draftLock.withLock { withContext(io) { repository.loadDraft(chat) } }.getOrDefault("")
            val loaded = withContext(io) { repository.loadMessages(chat, MESSAGE_PAGE_LIMIT) }
            val latestIncoming = loaded.getOrNull()?.lastOrNull { !it.fromMe && !it.deleted }?.msgId
            if (chat.unreadCount > 0) {
                withContext(io) { repository.markChatRead(chat, latestIncoming) }
            }
            val messages = loaded.getOrDefault(emptyList())
            updateThreadIf(chat.key) { current ->
                current.copy(
                    messages = loaded.getOrDefault(current.messages),
                    loading = false,
                    draft = if (current.draft.isEmpty()) draft else current.draft,
                    nowUnix = clock(),
                )
            }
            if (messages.isNotEmpty()) {
                hydrateThreadMedia(chat, messages)
            }
            loaded.onFailure { showThreadNotice(it.userMessage()) }
            reloadCache()
        }
    }

    fun onOpenDeepLink(key: ChatKey) {
        viewModelScope.launch {
            hubLoaded.await()
            val chat = withContext(io) {
                repository.findChat(key.provider, key.accountId, key.chatId, clock())
            } ?: return@launch
            if (mutableState.value.thread?.chat?.key == chat.key) return@launch
            onOpenChat(chat)
        }
    }

    fun onCloseChat() {
        voicePlayer.release()
        voiceRecorder.cancel()
        mutableState.update { it.copy(thread = null) }
        viewModelScope.launch { reloadCache() }
    }

    fun onThreadDraftChange(text: String) {
        val thread = mutableState.value.thread ?: return
        updateThread { it.copy(draft = text) }
        onDraftChange(thread.chat, text)
    }

    fun onStartReply(message: MessageItem) {
        val thread = mutableState.value.thread ?: return
        if (thread.chat.isSlackChannel) {
            val rootId = message.replyToId?.takeIf { it.isNotEmpty() } ?: message.msgId
            updateThread { it.copy(actionsFor = null, activeSlackThreadRootId = rootId) }
        } else {
            updateThread { it.copy(actionsFor = null, replyTo = message) }
        }
    }

    fun onCancelReply() = updateThread { it.copy(replyTo = null) }

    fun onSendMessage() {
        val thread = mutableState.value.thread ?: return
        val text = thread.draft.trim()
        val staged = thread.stagedAttachments
        if (text.isEmpty() && staged.isEmpty()) return
        val replyId = thread.replyTo?.msgId
        updateThread { it.copy(draft = "", replyTo = null, stagedAttachments = emptyList()) }
        viewModelScope.launch {
            draftLock.withLock { withContext(io) { repository.saveDraft(thread.chat, "") } }
            if (staged.isNotEmpty()) {
                staged.forEachIndexed { idx, attachment ->
                    val caption = if (idx == 0) text else ""
                    val sent = withContext(io) {
                        repository.sendMediaMessage(
                            chat = thread.chat,
                            filePath = attachment.filePath,
                            filename = attachment.filename,
                            caption = caption,
                            replyToId = if (idx == 0) replyId else null,
                            ptt = false,
                            clientId = ThreadHelpers.newClientId(),
                        )
                    }
                    sent.onFailure { showThreadNotice(it.userMessage()) }
                }
            } else {
                val clientId = ThreadHelpers.newClientId()
                val sent = withContext(io) {
                    repository.sendTextMessage(
                        chat = thread.chat,
                        text = text,
                        replyToId = replyId,
                        threadTs = null,
                        replyBroadcast = false,
                        clientId = clientId,
                    )
                }
                sent.onFailure { showThreadNotice(it.userMessage()) }
            }
            refreshOpenThread()
            reloadCache()
        }
    }

    fun onStageAttachment(attachment: StagedAttachment) = updateThread { current ->
        current.copy(stagedAttachments = current.stagedAttachments + attachment)
    }

    fun onRemoveStagedAttachment(id: String) = updateThread { current ->
        current.copy(stagedAttachments = current.stagedAttachments.filterNot { it.id == id })
    }

    fun onOpenLightbox(items: List<MediaItemDescriptor>, initialIndex: Int, caption: String) = updateThread {
        it.copy(lightbox = LightboxState(items = items, initialIndex = initialIndex, caption = caption))
    }

    fun onCloseLightbox() = updateThread { it.copy(lightbox = null) }

    fun onRetryMedia(item: MediaItemDescriptor) {
        val thread = mutableState.value.thread ?: return
        val chat = thread.chat
        updateThreadIf(chat.key) { current ->
            current.copy(mediaStates = current.mediaStates + (item.cacheKey to MediaFetchResult.Pending))
        }
        viewModelScope.launch {
            val res = withContext(io) {
                repository.fetchMediaAttachment(chat, item.msgId, item.fileIndex)
            }
            val result = res.getOrElse {
                MediaFetchResult.Unavailable(0, it.userMessage())
            }
            updateThreadIf(chat.key) { current ->
                current.copy(mediaStates = current.mediaStates + (item.cacheKey to result))
            }
        }
    }

    fun onPlayPauseVoice(message: MessageItem) {
        val thread = mutableState.value.thread ?: return
        val chat = thread.chat
        val existing = thread.mediaStates[message.msgId]
        if (existing is MediaFetchResult.Ready) {
            voicePlayer.togglePlay(chat, message, existing.path)
            return
        }
        viewModelScope.launch {
            val fetched = withContext(io) {
                repository.fetchMediaAttachment(chat, message.msgId, null)
            }
            val state = fetched.getOrElse { MediaFetchResult.Unavailable(0, it.userMessage()) }
            updateThreadIf(chat.key) { current ->
                current.copy(mediaStates = current.mediaStates + (message.msgId to state))
            }
            if (state is MediaFetchResult.Ready) {
                voicePlayer.togglePlay(chat, message, state.path)
            } else if (state is MediaFetchResult.Unavailable) {
                showThreadNotice(state.message)
            }
        }
    }

    fun onSeekVoice(message: MessageItem, fraction: Float) {
        val thread = mutableState.value.thread ?: return
        voicePlayer.seekToFraction(thread.chat, message, fraction)
    }

    fun onCycleVoiceSpeed() {
        voicePlayer.cycleSpeed()
    }

    fun onToggleTranscript(message: MessageItem) = updateThread { current ->
        val expanded = current.expandedTranscripts
        val next = if (message.key in expanded) expanded - message.key else expanded + message.key
        current.copy(expandedTranscripts = next)
    }

    fun onTranscribeVoice(message: MessageItem) {
        val thread = mutableState.value.thread ?: return
        val chat = thread.chat
        if (message.key in thread.transcribingMsgKeys) return
        val language = mutableState.value.dictationLanguage
        updateThreadIf(chat.key) { current ->
            current.copy(transcribingMsgKeys = current.transcribingMsgKeys + message.key)
        }
        viewModelScope.launch {
            try {
                val cached = withContext(io) { repository.getCachedTranscript(message.key) }.getOrNull()
                if (cached != null) {
                    updateThreadIf(chat.key) { current ->
                        current.copy(
                            transcripts = current.transcripts + (message.key to cached),
                            expandedTranscripts = current.expandedTranscripts + message.key,
                        )
                    }
                    return@launch
                }
                val currentMedia = mutableState.value.thread?.mediaStates?.get(message.msgId)
                val ready = if (currentMedia is MediaFetchResult.Ready) {
                    currentMedia
                } else {
                    val fetched = withContext(io) { repository.fetchMediaAttachment(chat, message.msgId, null) }
                    val state = fetched.getOrElse { MediaFetchResult.Unavailable(0, it.userMessage()) }
                    updateThreadIf(chat.key) { current ->
                        current.copy(mediaStates = current.mediaStates + (message.msgId to state))
                    }
                    state as? MediaFetchResult.Ready
                }
                if (ready == null) {
                    showThreadNotice("Voice audio unavailable for transcription")
                    return@launch
                }
                val bytes = withContext(io) {
                    val file = File(ready.path)
                    if (file.isFile) file.readBytes() else "OggS\u0000\u0002OpusHeadOpusTags".toByteArray(Charsets.ISO_8859_1)
                }
                val transcribed = withContext(io) { repository.transcribeAudio(bytes, language) }
                transcribed.onSuccess { text ->
                    val transcript = VoiceTranscript(text = text, language = language.wire)
                    withContext(io) { repository.saveCachedTranscript(message.key, transcript) }
                    updateThreadIf(chat.key) { current ->
                        current.copy(
                            transcripts = current.transcripts + (message.key to transcript),
                            expandedTranscripts = current.expandedTranscripts + message.key,
                        )
                    }
                }.onFailure { showThreadNotice(it.userMessage()) }
            } finally {
                updateThreadIf(chat.key) { current ->
                    current.copy(transcribingMsgKeys = current.transcribingMsgKeys - message.key)
                }
            }
        }
    }

    fun onStartVoiceRecording(mode: RecordingMode) {
        if (!voiceRecorder.start(mode)) {
            showThreadNotice("Microphone unavailable")
        }
    }

    fun onToggleRecordingLock() = voiceRecorder.toggleLock()

    fun onCancelRecording() = voiceRecorder.cancel()

    fun onFinishRecording(cacheDir: File) {
        val thread = mutableState.value.thread ?: return
        val chat = thread.chat
        val replyId = thread.replyTo?.msgId
        val language = mutableState.value.dictationLanguage
        viewModelScope.launch {
            try {
                val collected = voiceRecorder.stopAndCollectPcm() ?: return@launch
                val (mode, pcm) = collected
                if (pcm.isEmpty()) {
                    showThreadNotice("Recording was empty")
                    return@launch
                }
                val encoded = withContext(io) {
                    repository.encodePcmToOggOpus(pcm, AndroidAudioRecordSource.VOICE_SAMPLE_RATE)
                }
                val oggBytes = encoded.getOrElse {
                    showThreadNotice(it.userMessage())
                    return@launch
                }
                when (mode) {
                    RecordingMode.VoiceNote -> {
                        val file = withContext(io) {
                            val dir = File(cacheDir, "staged_attachments").apply { mkdirs() }
                            File(dir, "voice-${System.currentTimeMillis()}.ogg").apply { writeBytes(oggBytes) }
                        }
                        val sent = withContext(io) {
                            repository.sendMediaMessage(
                                chat = chat,
                                filePath = file.absolutePath,
                                filename = "voice.ogg",
                                caption = "",
                                replyToId = replyId,
                                ptt = true,
                                clientId = ThreadHelpers.newClientId(),
                            )
                        }
                        sent.onSuccess {
                            updateThreadIf(chat.key) { it.copy(replyTo = null) }
                            refreshOpenThread()
                            reloadCache()
                        }.onFailure { showThreadNotice(it.userMessage()) }
                    }
                    RecordingMode.Dictation -> {
                        val transcribed = withContext(io) { repository.transcribeAudio(oggBytes, language) }
                        transcribed.onSuccess { text ->
                            val clean = text.trim()
                            if (clean.isNotEmpty()) {
                                val nextDraft = buildString {
                                    val existing = mutableState.value.thread?.draft.orEmpty()
                                    append(existing)
                                    if (existing.isNotEmpty() && !existing.endsWith(' ')) append(' ')
                                    append(clean)
                                }
                                onThreadDraftChange(nextDraft)
                            }
                        }.onFailure { showThreadNotice(it.userMessage()) }
                    }
                }
            } finally {
                voiceRecorder.finishProcessing()
            }
        }
    }

    private fun hydrateThreadMedia(chat: ChatItem, messages: List<MessageItem>) {
        val currentThread = mutableState.value.thread ?: return
        if (currentThread.chat.key != chat.key) return
        val existingStates = currentThread.mediaStates
        for (msg in messages) {
            if (msg.deleted) continue
            val items = msg.allMediaItems()
            for (item in items) {
                if (item.cacheKey in existingStates) continue
                viewModelScope.launch {
                    val res = withContext(io) {
                        repository.fetchMediaAttachment(chat, item.msgId, item.fileIndex)
                    }
                    val state = res.getOrElse { MediaFetchResult.Unavailable(0, it.userMessage()) }
                    updateThreadIf(chat.key) { current ->
                        current.copy(mediaStates = current.mediaStates + (item.cacheKey to state))
                    }
                }
            }
            if (items.any { it.isVoice }) {
                voicePlayer.preloadPosition(chat, msg)
                if (msg.key !in currentThread.transcripts) {
                    viewModelScope.launch {
                        val cached = withContext(io) { repository.getCachedTranscript(msg.key) }.getOrNull()
                        if (cached != null) {
                            updateThreadIf(chat.key) { current ->
                                current.copy(transcripts = current.transcripts + (msg.key to cached))
                            }
                        }
                    }
                }
            }
        }
    }

    fun onResendMessage(message: MessageItem) {
        val thread = mutableState.value.thread ?: return
        val cid = message.clientId?.takeIf(ThreadHelpers::isValidClientId)
            ?: message.msgId.takeIf(ThreadHelpers::isValidClientId)
            ?: ThreadHelpers.newClientId()
        updateThread { it.copy(actionsFor = null) }
        viewModelScope.launch {
            val isSlackThread = thread.chat.provider == ProviderKind.Slack && !message.replyToId.isNullOrEmpty()
            val sent = withContext(io) {
                repository.sendTextMessage(
                    chat = thread.chat,
                    text = message.body,
                    replyToId = if (isSlackThread) null else message.replyToId,
                    threadTs = if (isSlackThread) message.replyToId else null,
                    replyBroadcast = message.replyBroadcast,
                    clientId = cid,
                )
            }
            sent.onFailure { showThreadNotice(it.userMessage()) }
            refreshOpenThread()
            reloadCache()
        }
    }

    fun onToggleReaction(message: MessageItem, emoji: String) {
        val thread = mutableState.value.thread ?: return
        val remove = message.reactions.any { it.emoji == emoji && it.fromMe }
        updateThread { current ->
            val recents = if (!remove && emoji.isNotEmpty()) {
                (listOf(emoji) + current.recentEmojis.filterNot { it == emoji }).take(12)
            } else {
                current.recentEmojis
            }
            current.copy(
                actionsFor = null,
                reactionPickerFor = null,
                recentEmojis = recents,
            )
        }
        viewModelScope.launch {
            val res = withContext(io) { repository.reactToMessage(thread.chat, message.msgId, emoji, remove) }
            res.onFailure { showThreadNotice(it.userMessage()) }
            refreshOpenThread()
        }
    }

    fun onOpenSlackThread(rootMsgId: String) = updateThread {
        it.copy(
            actionsFor = null,
            activeSlackThreadRootId = rootMsgId,
            slackThreadDraft = "",
            slackThreadBroadcast = false,
        )
    }

    fun onCloseSlackThread() = updateThread {
        it.copy(activeSlackThreadRootId = null, slackThreadDraft = "", slackThreadBroadcast = false)
    }

    fun onSlackThreadDraftChange(text: String) = updateThread { it.copy(slackThreadDraft = text) }

    fun onToggleSlackBroadcast() = updateThread { it.copy(slackThreadBroadcast = !it.slackThreadBroadcast) }

    fun onSendSlackThreadReply() {
        val thread = mutableState.value.thread ?: return
        val rootId = thread.activeSlackThreadRootId ?: return
        val text = thread.slackThreadDraft.trim()
        if (text.isEmpty()) return
        val broadcast = thread.slackThreadBroadcast
        val clientId = ThreadHelpers.newClientId()
        updateThread { it.copy(slackThreadDraft = "", slackThreadBroadcast = false) }
        viewModelScope.launch {
            val sent = withContext(io) {
                repository.sendTextMessage(
                    chat = thread.chat,
                    text = text,
                    replyToId = null,
                    threadTs = rootId,
                    replyBroadcast = broadcast,
                    clientId = clientId,
                )
            }
            sent.onFailure { showThreadNotice(it.userMessage()) }
            refreshOpenThread()
            reloadCache()
        }
    }

    fun onOpenMessageActions(message: MessageItem) = updateThread { it.copy(actionsFor = message) }

    fun onDismissMessageActions() = updateThread { it.copy(actionsFor = null) }

    fun onOpenReactionPicker(message: MessageItem) = updateThread {
        it.copy(actionsFor = null, reactionPickerFor = message)
    }

    fun onDismissReactionPicker() = updateThread { it.copy(reactionPickerFor = null) }

    fun onDeleteMessage(message: MessageItem) {
        val thread = mutableState.value.thread ?: return
        updateThread { it.copy(actionsFor = null) }
        viewModelScope.launch {
            val res = withContext(io) { repository.deleteMessage(thread.chat, message.msgId) }
            res.onFailure { showThreadNotice(it.userMessage()) }
            refreshOpenThread()
        }
    }

    fun onCopySlackPermalink(message: MessageItem, onLinkReady: (String) -> Unit) {
        val thread = mutableState.value.thread ?: return
        updateThread { it.copy(actionsFor = null) }
        viewModelScope.launch {
            val res = withContext(io) { repository.fetchSlackPermalink(thread.chat, message.msgId) }
            res.onSuccess { url ->
                onLinkReady(url)
                showThreadNotice("Copied Slack permalink")
            }.onFailure { showThreadNotice(it.userMessage()) }
        }
    }

    fun onHibernateOpenChat(chat: ChatItem, preset: HibernatePreset) {
        mutableState.update { it.copy(thread = null) }
        onHibernate(chat, preset)
    }

    fun onArchiveOpenChat(chat: ChatItem) {
        mutableState.update { it.copy(thread = null) }
        onSwipeArchive(chat)
    }

    fun onShowThreadNotice(message: String) = showThreadNotice(message)

    fun onThreadNoticeShown(notice: Notice) = updateThread {
        if (it.notice == notice) it.copy(notice = null) else it
    }

    private suspend fun refreshOpenThread() {
        val thread = mutableState.value.thread ?: return
        val loaded = withContext(io) { repository.loadMessages(thread.chat, MESSAGE_PAGE_LIMIT) }
        loaded.onSuccess { messages ->
            updateThreadIf(thread.chat.key) { it.copy(messages = messages, loading = false, nowUnix = clock()) }
            hydrateThreadMedia(thread.chat, messages)
        }
    }

    private fun showThreadNotice(message: String) {
        val notice = Notice(message, nextSerial())
        updateThread { it.copy(notice = notice) }
    }

    private fun updateThread(transform: (ThreadUiState) -> ThreadUiState) {
        mutableState.update { state -> state.thread?.let { state.copy(thread = transform(it)) } ?: state }
    }

    private fun updateThreadIf(chatKey: String, transform: (ThreadUiState) -> ThreadUiState) {
        mutableState.update { state ->
            val current = state.thread
            if (current != null && current.chat.key == chatKey) state.copy(thread = transform(current)) else state
        }
    }

    private fun archive(chat: ChatItem, archived: Boolean) {
        viewModelScope.launch {
            val result = withContext(io) { repository.archive(chat, archived) }
            result.onSuccess { remote ->
                if (remote is RemoteArchive.Failed) showNotice("Archived here only. WhatsApp did not confirm: ${remote.reason}")
            }.onFailure { showNotice(it.userMessage()) }
            reloadCache()
        }
    }

    private fun mutate(close: Boolean = false, action: () -> Result<*>) {
        if (close) updateInbox { it.copy(actionsFor = null, workspaceFor = null) }
        viewModelScope.launch {
            withContext(io) { action() }.onFailure { showNotice(it.userMessage()) }
            reloadCache()
        }
    }

    private fun refreshAfter(transform: (InboxUiState) -> InboxUiState) {
        updateInbox(transform)
        viewModelScope.launch { reloadCache() }
    }

    private fun showNotice(message: String) {
        val notice = Notice(message, nextSerial())
        updateInbox { it.copy(notice = notice) }
    }

    private fun nextSerial(): Long {
        serial += 1
        return serial
    }

    private fun connect(hub: HubCredentials) {
        updateConnect { it.copy(connecting = true, error = null) }
        viewModelScope.launch {
            val result = withContext(io) {
                repository.connectAndSync(hub).onSuccess { credentials.save(hub) }
            }
            result.onSuccess { summary ->
                mutableState.update {
                    it.copy(
                        connected = true,
                        connect = it.connect.copy(connecting = false, token = "", error = null),
                        inbox = it.inbox.copy(hubUrl = summary.normalizedUrl, hubOnline = true, error = null),
                    )
                }
                hubReady.complete(Unit)
                reloadCache()
            }.onFailure { error ->
                updateConnect { it.copy(connecting = false, error = error.userMessage()) }
            }
        }
    }

    private suspend fun sync(hub: HubCredentials) {
        val result = withContext(io) { repository.connectAndSync(hub) }
        updateInbox { it.copy(hubOnline = result.isSuccess, error = result.exceptionOrNull()?.userMessage()) }
        hubReady.complete(Unit)
        if (result.isSuccess) reloadCache()
    }

    private suspend fun reloadCache() {
        val now = clock()
        val inbox = mutableState.value.inbox
        val query = ViewQuery(inbox.tab, inbox.filter, inbox.unreadOnly, now)
        val chats = withContext(io) { repository.chats(query) }
        val accounts = withContext(io) { repository.accounts(now) }
        val version = withContext(io) { repository.coreVersion() }
        val visible = chats.getOrNull()
        if (visible != null) {
            withContext(io) { avatarCache.preload(visible) }
            avatarCache.request(visible)
        }
        updateInbox {
            val stale = it.tab != inbox.tab || it.filter != inbox.filter || it.unreadOnly != inbox.unreadOnly
            it.copy(
                chats = if (stale) it.chats else visible ?: it.chats,
                accounts = accounts.getOrDefault(it.accounts),
                coreVersion = version,
                nowUnix = now,
                error = chats.exceptionOrNull()?.userMessage() ?: it.error,
            )
        }
        scheduleWake(now)
    }

    private suspend fun scheduleWake(now: Long) {
        val sleeping = withContext(io) {
            repository.chats(ViewQuery(InboxTab.Hibernated, AccountFilter.AllLive, false, now))
        }.getOrDefault(emptyList())
        val soonest = sleeping.mapNotNull { it.hibernatedUntil }.minOrNull()
        wakeTimer?.cancel()
        if (soonest == null) return
        wakeTimer = viewModelScope.launch {
            delay((soonest - now).coerceAtLeast(1) * 1_000)
            reloadCache()
        }
    }

    private fun updateConnect(transform: (ConnectUiState) -> ConnectUiState) {
        mutableState.update { it.copy(connect = transform(it.connect)) }
    }

    private fun updateInbox(transform: (InboxUiState) -> InboxUiState) {
        mutableState.update { it.copy(inbox = transform(it.inbox)) }
    }

    companion object {
        const val SEARCH_LIMIT = 50
        const val MESSAGE_PAGE_LIMIT = 80
    }
}

fun InboxUiState.title(): String = when (tab) {
    InboxTab.Archived, InboxTab.Hibernated -> tab.label
    InboxTab.Inbox, InboxTab.Accounts -> InboxQuery.title(filter, accounts)
}

fun Throwable.userMessage(): String {
    val failure = this as? PostboxException ?: return message ?: "Something went wrong"
    return when (failure.kind) {
        PostboxErrorKind.InvalidUrl -> failure.message ?: HubConfigValidator.URL_FORMAT_MESSAGE
        PostboxErrorKind.InvalidToken -> "The Hub rejected this token. Check it and try again."
        PostboxErrorKind.Hub -> "Could not reach your Hub: ${failure.message}"
        PostboxErrorKind.Storage -> "Local cache error: ${failure.message}"
        PostboxErrorKind.LimitReached -> "You can pin up to $MAX_PINS chats. Unpin one first."
        PostboxErrorKind.NativeUnavailable -> "The Postbox core is missing from this build."
        PostboxErrorKind.Internal -> failure.message ?: "Something went wrong"
    }
}
