package dev.postbox.android

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import dev.postbox.android.ui.ChatThreadScreen
import dev.postbox.android.ui.HubConnectScreen
import dev.postbox.android.ui.InboxActions
import dev.postbox.android.ui.ThreadActions
import dev.postbox.android.ui.UnifiedInboxShell
import dev.postbox.android.ui.theme.PostboxTheme

@Composable
fun PostboxApp(viewModel: PostboxViewModel) {
    val state by viewModel.state.collectAsState()
    val avatars by viewModel.avatars.collectAsState()
    val inboxActions = remember(viewModel) { viewModel.inboxActions() }
    val threadActions = remember(viewModel) { viewModel.threadActions() }
    PostboxTheme(state.theme) {
        when {
            !state.connected -> HubConnectScreen(
                state = state.connect,
                theme = state.theme,
                onUrlChange = viewModel::onHubUrlChange,
                onTokenChange = viewModel::onTokenChange,
                onToggleTokenVisible = viewModel::onToggleTokenVisible,
                onConnect = viewModel::onConnect,
                onCycleTheme = { viewModel.onThemeChange(state.theme.next()) },
            )
            state.thread != null -> {
                val thread = checkNotNull(state.thread)
                ChatThreadScreen(
                    state = thread,
                    actions = threadActions,
                    avatar = avatars[thread.chat.key],
                    zone = viewModel.currentZone(),
                )
            }
            else -> UnifiedInboxShell(
                state = state.inbox,
                theme = state.theme,
                actions = inboxActions,
                avatars = avatars,
                zone = viewModel.currentZone(),
            )
        }
    }
}

fun PostboxViewModel.inboxActions(): InboxActions = InboxActions(
    onSelectTab = ::onSelectTab,
    onSelectFilter = ::onSelectFilter,
    onToggleUnreadOnly = ::onToggleUnreadOnly,
    onThemeChange = ::onThemeChange,
    onSwipeArchive = ::onSwipeArchive,
    onUndoArchive = ::onUndoArchive,
    onUndoShown = ::onUndoShown,
    onNoticeShown = ::onNoticeShown,
    onOpenActions = ::onOpenActions,
    onDismissActions = ::onDismissActions,
    onOpenWorkspace = ::onOpenWorkspace,
    onDismissWorkspace = ::onDismissWorkspace,
    onHibernate = ::onHibernate,
    onHibernateWorkspace = ::onHibernateWorkspace,
    onWakeNow = ::onWakeNow,
    onTogglePin = ::onTogglePin,
    onArchive = ::onArchiveFromSheet,
    onArchiveForever = ::onArchiveForever,
    onUnarchive = ::onUnarchive,
    onOpenSearch = ::onOpenSearch,
    onCloseSearch = ::onCloseSearch,
    onSearchQueryChange = ::onSearchQueryChange,
    onSearchResult = ::onSearchResult,
    onOpenChat = ::onOpenChat,
)

fun PostboxViewModel.threadActions(): ThreadActions = ThreadActions(
    onBack = ::onCloseChat,
    onHibernateChat = ::onHibernateOpenChat,
    onArchiveChat = ::onArchiveOpenChat,
    onDraftChange = ::onThreadDraftChange,
    onSend = ::onSendMessage,
    onStartReply = ::onStartReply,
    onCancelReply = ::onCancelReply,
    onToggleReaction = ::onToggleReaction,
    onOpenMessageActions = ::onOpenMessageActions,
    onDismissMessageActions = ::onDismissMessageActions,
    onOpenReactionPicker = ::onOpenReactionPicker,
    onDismissReactionPicker = ::onDismissReactionPicker,
    onDeleteMessage = ::onDeleteMessage,
    onResendMessage = ::onResendMessage,
    onCopySlackPermalink = ::onCopySlackPermalink,
    onOpenSlackThread = ::onOpenSlackThread,
    onCloseSlackThread = ::onCloseSlackThread,
    onSlackThreadDraftChange = ::onSlackThreadDraftChange,
    onToggleSlackBroadcast = ::onToggleSlackBroadcast,
    onSendSlackThreadReply = ::onSendSlackThreadReply,
    onShowNotice = ::onShowThreadNotice,
    onNoticeShown = ::onThreadNoticeShown,
)
