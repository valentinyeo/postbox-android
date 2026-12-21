package dev.postbox.android

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import dev.postbox.android.ui.HubConnectScreen
import dev.postbox.android.ui.UnifiedInboxShell
import dev.postbox.android.ui.theme.PostboxTheme

@Composable
fun PostboxApp(viewModel: PostboxViewModel) {
    val state by viewModel.state.collectAsState()
    PostboxTheme(state.theme) {
        if (state.connected) {
            UnifiedInboxShell(
                state = state.inbox,
                theme = state.theme,
                onSelectTab = viewModel::onSelectTab,
                onSelectFilter = viewModel::onSelectFilter,
                onToggleUnreadOnly = viewModel::onToggleUnreadOnly,
                onQueryChange = viewModel::onQueryChange,
                onThemeChange = viewModel::onThemeChange,
                onToggleArchive = viewModel::onToggleArchive,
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
