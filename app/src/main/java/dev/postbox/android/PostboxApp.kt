package dev.postbox.android

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import dev.postbox.android.ui.HubConnectScreen
import dev.postbox.android.ui.InboxActions
import dev.postbox.android.ui.UnifiedInboxShell
import dev.postbox.android.ui.theme.PostboxTheme

@Composable
fun PostboxApp(viewModel: PostboxViewModel) {
    val state by viewModel.state.collectAsState()
    val avatars by viewModel.avatars.collectAsState()
    val actions = remember(viewModel) { viewModel.inboxActions() }
    PostboxTheme(state.theme) {
        if (state.connected) {
            UnifiedInboxShell(
                state = state.inbox,
                theme = state.theme,
                actions = actions,
                avatars = avatars,
                zone = viewModel.currentZone(),
            )
        } else {
            HubConnectScreen(
                state = state.connect,
                theme = state.theme,
                onUrlChange = viewModel::onHubUrlChange,
                onTokenChange = viewModel::onTokenChange,
                onToggleTokenVisible = viewModel::onToggleTokenVisible,
                onConnect = viewModel::onConnect,
                onCycleTheme = { viewModel.onThemeChange(state.theme.next()) },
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
)
