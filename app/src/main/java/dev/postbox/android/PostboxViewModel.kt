package dev.postbox.android

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.postbox.android.data.AccountFilter
import dev.postbox.android.data.AccountSummary
import dev.postbox.android.data.ChatItem
import dev.postbox.android.data.HubConfigValidator
import dev.postbox.android.data.HubCredentialStore
import dev.postbox.android.data.HubCredentials
import dev.postbox.android.data.HubValidation
import dev.postbox.android.data.InboxTab
import dev.postbox.android.data.PostboxErrorKind
import dev.postbox.android.data.PostboxException
import dev.postbox.android.data.PostboxRepository
import dev.postbox.android.data.ThemeMode
import dev.postbox.android.data.ThemePreferences
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ConnectUiState(
    val hubUrl: String = "",
    val token: String = "",
    val tokenVisible: Boolean = false,
    val connecting: Boolean = false,
    val error: String? = null,
)

data class InboxUiState(
    val chats: List<ChatItem> = emptyList(),
    val accounts: List<AccountSummary> = emptyList(),
    val filter: AccountFilter = AccountFilter.AllLive,
    val tab: InboxTab = InboxTab.Inbox,
    val unreadOnly: Boolean = false,
    val query: String = "",
    val hubUrl: String = "",
    val hubOnline: Boolean = false,
    val coreVersion: String = "",
    val error: String? = null,
)

data class PostboxUiState(
    val connected: Boolean = false,
    val theme: ThemeMode = ThemeMode.ZincDark,
    val connect: ConnectUiState = ConnectUiState(),
    val inbox: InboxUiState = InboxUiState(),
)

class PostboxViewModel(
    private val repository: PostboxRepository,
    private val credentials: HubCredentialStore,
    private val themes: ThemePreferences,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    private val mutableState = MutableStateFlow(PostboxUiState(theme = themes.load()))
    val state: StateFlow<PostboxUiState> = mutableState.asStateFlow()

    init {
        viewModelScope.launch {
            val saved = withContext(io) { credentials.load() } ?: return@launch
            mutableState.update {
                it.copy(
                    connected = true,
                    connect = it.connect.copy(hubUrl = saved.hubUrl),
                    inbox = it.inbox.copy(hubUrl = saved.hubUrl),
                )
            }
            reloadCache()
            sync(saved)
        }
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

    fun onSelectTab(tab: InboxTab) = updateInbox { it.copy(tab = tab) }

    fun onSelectFilter(filter: AccountFilter) = updateInbox { it.copy(filter = filter, tab = InboxTab.Inbox) }

    fun onToggleUnreadOnly() = updateInbox { it.copy(unreadOnly = !it.unreadOnly) }

    fun onQueryChange(query: String) = updateInbox { it.copy(query = query) }

    fun onToggleArchive(chat: ChatItem) {
        viewModelScope.launch {
            val result = withContext(io) { repository.archiveLocal(chat, !chat.archived) }
            result.onFailure { error -> updateInbox { it.copy(error = error.userMessage()) } }
            reloadCache()
        }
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
                reloadCache()
            }.onFailure { error ->
                updateConnect { it.copy(connecting = false, error = error.userMessage()) }
            }
        }
    }

    private suspend fun sync(hub: HubCredentials) {
        val result = withContext(io) { repository.connectAndSync(hub) }
        updateInbox { it.copy(hubOnline = result.isSuccess, error = result.exceptionOrNull()?.userMessage()) }
        if (result.isSuccess) reloadCache()
    }

    private suspend fun reloadCache() {
        val chats = withContext(io) { repository.cachedChats(includeArchived = true) }
        val accounts = withContext(io) { repository.cachedAccounts() }
        val version = withContext(io) { repository.coreVersion() }
        updateInbox {
            it.copy(
                chats = chats.getOrDefault(it.chats),
                accounts = accounts.getOrDefault(it.accounts),
                coreVersion = version,
            )
        }
    }

    private fun updateConnect(transform: (ConnectUiState) -> ConnectUiState) {
        mutableState.update { it.copy(connect = transform(it.connect)) }
    }

    private fun updateInbox(transform: (InboxUiState) -> InboxUiState) {
        mutableState.update { it.copy(inbox = transform(it.inbox)) }
    }
}

fun Throwable.userMessage(): String {
    val failure = this as? PostboxException ?: return message ?: "Something went wrong"
    return when (failure.kind) {
        PostboxErrorKind.InvalidUrl -> failure.message ?: HubConfigValidator.URL_FORMAT_MESSAGE
        PostboxErrorKind.InvalidToken -> "The Hub rejected this token. Check it and try again."
        PostboxErrorKind.Hub -> "Could not reach your Hub: ${failure.message}"
        PostboxErrorKind.Storage -> "Local cache error: ${failure.message}"
        PostboxErrorKind.NativeUnavailable -> "The Postbox core is missing from this build."
        PostboxErrorKind.Internal -> failure.message ?: "Something went wrong"
    }
}
