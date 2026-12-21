package dev.postbox.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MarkEmailUnread
import androidx.compose.material.icons.outlined.AllInbox
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material.icons.outlined.MarkEmailUnread
import androidx.compose.material.icons.outlined.People
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Snooze
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.postbox.android.InboxUiState
import dev.postbox.android.Notice
import dev.postbox.android.UndoArchive
import dev.postbox.android.data.AccountFilter
import dev.postbox.android.data.AccountSummary
import dev.postbox.android.data.ChatItem
import dev.postbox.android.data.DictationLanguage
import dev.postbox.android.data.HibernatePreset
import dev.postbox.android.data.InboxTab
import dev.postbox.android.data.ThemeMode
import dev.postbox.android.title
import dev.postbox.android.ui.theme.HUB_ONLINE
import dev.postbox.android.ui.theme.LocalPostboxPalette
import dev.postbox.android.ui.theme.rgb
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

object InboxTags {
    const val TOP_BAR = "inbox-top-bar"
    const val TITLE = "inbox-title"
    const val HUB_STATUS = "hub-status"
    const val SEARCH = "action-search"
    const val UNREAD = "action-unread"
    const val SETTINGS = "action-settings"
    const val LIST = "chat-list"
    const val EMPTY = "inbox-empty"
    const val BOTTOM_BAR = "inbox-bottom-bar"
    const val SNACKBAR = "inbox-snackbar"
    const val ACCOUNTS_SHEET = "accounts-sheet"
    const val UNIFIED_ROW = "account-row-unified"
    const val SELECTED_CHECK = "account-selected"
    const val SETTINGS_SHEET = "settings-sheet"
    const val PROVIDER_BADGE = "provider-badge"
    const val SWIPE_ARCHIVE = "swipe-archive-action"
    const val ACTIONS_SHEET = "chat-actions-sheet"
    const val WORKSPACE_SHEET = "workspace-hibernate-sheet"
    const val HIBERNATE_WORKSPACE = "action-hibernate-workspace"
    const val PIN = "action-pin"
    const val ARCHIVE = "action-archive"
    const val ARCHIVE_FOREVER = "action-archive-forever"

    fun tab(tab: InboxTab): String = "tab-${tab.name.lowercase()}"

    fun accountRow(key: String): String = "account-row-$key"

    fun themeOption(mode: ThemeMode): String = "theme-${mode.name.lowercase()}"

    fun dictationLanguageOption(language: DictationLanguage): String = "dictation-lang-${language.wire}"

    fun chatRow(chat: ChatItem): String = "chat-row-${chat.provider.wire}-${chat.chatId}"

    fun wakeNow(chat: ChatItem): String = "wake-now-${chat.key}"

    fun wakeBadge(chat: ChatItem): String = "wake-badge-${chat.key}"

    fun unarchive(chat: ChatItem): String = "unarchive-${chat.key}"

    fun foreverBadge(chat: ChatItem): String = "forever-badge-${chat.key}"

    fun preset(preset: HibernatePreset): String = "preset-${preset.name}"

    fun workspacePreset(preset: HibernatePreset): String = "workspace-preset-${preset.name}"
}

class InboxActions(
    val onSelectTab: (InboxTab) -> Unit = {},
    val onSelectFilter: (AccountFilter) -> Unit = {},
    val onToggleUnreadOnly: () -> Unit = {},
    val onThemeChange: (ThemeMode) -> Unit = {},
    val onDictationLanguageChange: (DictationLanguage) -> Unit = {},
    val onSwipeArchive: (ChatItem) -> Unit = {},
    val onUndoArchive: (UndoArchive) -> Unit = {},
    val onUndoShown: (UndoArchive) -> Unit = {},
    val onNoticeShown: (Notice) -> Unit = {},
    val onOpenActions: (ChatItem) -> Unit = {},
    val onDismissActions: () -> Unit = {},
    val onOpenWorkspace: (AccountFilter.Single) -> Unit = {},
    val onDismissWorkspace: () -> Unit = {},
    val onHibernate: (ChatItem, HibernatePreset) -> Unit = { _, _ -> },
    val onHibernateWorkspace: (AccountFilter.Single, HibernatePreset) -> Unit = { _, _ -> },
    val onWakeNow: (ChatItem) -> Unit = {},
    val onTogglePin: (ChatItem) -> Unit = {},
    val onArchive: (ChatItem) -> Unit = {},
    val onArchiveForever: (ChatItem) -> Unit = {},
    val onUnarchive: (ChatItem) -> Unit = {},
    val onOpenSearch: () -> Unit = {},
    val onCloseSearch: () -> Unit = {},
    val onSearchQueryChange: (String) -> Unit = {},
    val onSearchResult: (AccountFilter.Single) -> Unit = {},
    val onOpenChat: (ChatItem) -> Unit = {},
)

@Composable
fun UnifiedInboxShell(
    state: InboxUiState,
    theme: ThemeMode,
    actions: InboxActions,
    modifier: Modifier = Modifier,
    dictationLanguage: DictationLanguage = DictationLanguage.Auto,
    avatars: Map<String, ByteArray> = emptyMap(),
    zone: ZoneId = ZoneId.systemDefault(),
) {
    var accountsOpen by rememberSaveable { mutableStateOf(false) }
    var settingsOpen by rememberSaveable { mutableStateOf(false) }
    val palette = LocalPostboxPalette.current
    val snackbar = remember { SnackbarHostState() }
    val rowContext = RowContext(state.tab, state.filter is AccountFilter.Single, state.nowUnix, zone)
    UndoSnackbarEffect(state.undo, snackbar, actions)
    NoticeSnackbarEffect(state.notice, snackbar, actions)
    Box(modifier.fillMaxSize()) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = rgb(palette.background),
            snackbarHost = { SnackbarHost(snackbar, modifier = Modifier.testTag(InboxTags.SNACKBAR)) },
            topBar = {
                InboxTopBar(
                    title = state.title(),
                    hubOnline = state.hubOnline,
                    unreadOnly = state.unreadOnly,
                    onOpenSearch = actions.onOpenSearch,
                    onToggleUnreadOnly = actions.onToggleUnreadOnly,
                    onOpenSettings = { settingsOpen = true },
                )
            },
            bottomBar = {
                InboxBottomBar(
                    selected = if (accountsOpen) InboxTab.Accounts else state.tab,
                    onSelect = { tab ->
                        if (tab == InboxTab.Accounts) accountsOpen = true else actions.onSelectTab(tab)
                    },
                )
            },
        ) { padding ->
            if (state.chats.isEmpty()) {
                EmptyState(state.tab, state.unreadOnly, Modifier.padding(padding))
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize().testTag(InboxTags.LIST),
                    contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding()),
                ) {
                    items(state.chats, key = { it.key }) { chat ->
                        InboxChatRow(chat, rowContext, avatars[chat.key], actions)
                    }
                }
            }
        }
        if (state.search.open) {
            SearchScreen(
                state = state.search,
                avatars = avatars,
                onQueryChange = actions.onSearchQueryChange,
                onClose = actions.onCloseSearch,
                onOpen = actions.onSearchResult,
            )
        }
    }
    if (accountsOpen) {
        TriageSheet(onDismiss = { accountsOpen = false }) {
            AccountsSheetContent(
                accounts = state.accounts,
                filter = state.filter,
                onSelect = { filter ->
                    accountsOpen = false
                    actions.onSelectFilter(filter)
                },
                onLongPress = { account ->
                    accountsOpen = false
                    actions.onOpenWorkspace(account)
                },
                nowUnix = state.nowUnix,
                zone = zone,
            )
        }
    }
    state.actionsFor?.let { chat ->
        TriageSheet(onDismiss = actions.onDismissActions) {
            ChatActionsSheetContent(chat, accountLabel(state.accounts, chat.provider.displayName, chat), actions)
        }
    }
    state.workspaceFor?.let { account ->
        TriageSheet(onDismiss = actions.onDismissWorkspace) {
            val label = state.accounts.firstOrNull { it.filter == account }?.label ?: account.provider.displayName
            WorkspaceHibernateSheetContent(account, label, actions.onHibernateWorkspace)
        }
    }
    if (settingsOpen) {
        SettingsSheet(
            theme = theme,
            dictationLanguage = dictationLanguage,
            hubUrl = state.hubUrl,
            coreVersion = state.coreVersion,
            onThemeChange = actions.onThemeChange,
            onDictationLanguageChange = actions.onDictationLanguageChange,
            onDismiss = { settingsOpen = false },
        )
    }
}

@Composable
private fun UndoSnackbarEffect(undo: UndoArchive?, host: SnackbarHostState, actions: InboxActions) {
    LaunchedEffect(undo) {
        if (undo == null) return@LaunchedEffect
        val result = host.showSnackbar(
            message = "Archived ${displayTitle(undo.chat)}",
            actionLabel = "Undo",
            withDismissAction = false,
            duration = SnackbarDuration.Long,
        )
        if (result == SnackbarResult.ActionPerformed) actions.onUndoArchive(undo) else actions.onUndoShown(undo)
    }
}

@Composable
private fun NoticeSnackbarEffect(notice: Notice?, host: SnackbarHostState, actions: InboxActions) {
    LaunchedEffect(notice) {
        if (notice == null) return@LaunchedEffect
        host.showSnackbar(message = notice.message, withDismissAction = true, duration = SnackbarDuration.Short)
        actions.onNoticeShown(notice)
    }
}

private fun accountLabel(accounts: List<AccountSummary>, fallback: String, chat: ChatItem): String =
    accounts.firstOrNull { it.provider == chat.provider && it.accountId == chat.accountId }?.label ?: fallback

@Composable
private fun InboxTopBar(
    title: String,
    hubOnline: Boolean,
    unreadOnly: Boolean,
    onOpenSearch: () -> Unit,
    onToggleUnreadOnly: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val palette = LocalPostboxPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(rgb(palette.background))
            .statusBarsPadding()
            .height(56.dp)
            .padding(start = 16.dp, end = 4.dp)
            .testTag(InboxTags.TOP_BAR),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = rgb(palette.foreground),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false).testTag(InboxTags.TITLE),
            )
            Spacer(Modifier.width(8.dp))
            Box(
                Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(rgb(if (hubOnline) HUB_ONLINE else palette.mutedForeground))
                    .testTag(InboxTags.HUB_STATUS)
                    .semantics { contentDescription = if (hubOnline) "Hub connected" else "Hub offline" },
            )
        }
        IconButton(onClick = onOpenSearch, modifier = Modifier.testTag(InboxTags.SEARCH)) {
            Icon(Icons.Outlined.Search, contentDescription = "Search", tint = rgb(palette.foreground))
        }
        IconToggleButton(
            checked = unreadOnly,
            onCheckedChange = { onToggleUnreadOnly() },
            colors = IconButtonDefaults.iconToggleButtonColors(
                contentColor = rgb(palette.foreground),
                checkedContentColor = rgb(palette.primaryForeground),
                checkedContainerColor = rgb(palette.primary),
            ),
            modifier = Modifier.testTag(InboxTags.UNREAD),
        ) {
            Icon(
                if (unreadOnly) Icons.Filled.MarkEmailUnread else Icons.Outlined.MarkEmailUnread,
                contentDescription = "Unread only",
            )
        }
        IconButton(onClick = onOpenSettings, modifier = Modifier.testTag(InboxTags.SETTINGS)) {
            Icon(Icons.Outlined.Settings, contentDescription = "Settings", tint = rgb(palette.foreground))
        }
    }
}

@Composable
private fun InboxBottomBar(selected: InboxTab, onSelect: (InboxTab) -> Unit) {
    val palette = LocalPostboxPalette.current
    NavigationBar(containerColor = rgb(palette.sidebar), modifier = Modifier.testTag(InboxTags.BOTTOM_BAR)) {
        InboxTab.entries.forEach { tab ->
            NavigationBarItem(
                selected = selected == tab,
                onClick = { onSelect(tab) },
                icon = { Icon(tabIcon(tab), contentDescription = null) },
                label = { Text(tab.label) },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = rgb(palette.foreground),
                    selectedTextColor = rgb(palette.foreground),
                    indicatorColor = rgb(palette.accent),
                    unselectedIconColor = rgb(palette.mutedForeground),
                    unselectedTextColor = rgb(palette.mutedForeground),
                ),
                modifier = Modifier.testTag(InboxTags.tab(tab)),
            )
        }
    }
}

private fun tabIcon(tab: InboxTab): ImageVector = when (tab) {
    InboxTab.Inbox -> Icons.Outlined.Inbox
    InboxTab.Accounts -> Icons.Outlined.People
    InboxTab.Hibernated -> Icons.Outlined.Snooze
    InboxTab.Archived -> Icons.Outlined.Archive
}

@Composable
private fun EmptyState(tab: InboxTab, unreadOnly: Boolean, modifier: Modifier = Modifier) {
    val palette = LocalPostboxPalette.current
    val message = when {
        tab == InboxTab.Archived -> "No archived chats"
        tab == InboxTab.Hibernated -> "No hibernated chats"
        unreadOnly -> "No unread chats"
        else -> "You're all caught up"
    }
    Column(
        modifier = modifier.fillMaxSize().testTag(InboxTags.EMPTY),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Outlined.AllInbox, contentDescription = null, tint = rgb(palette.mutedForeground))
        Spacer(Modifier.height(12.dp))
        Text(message, color = rgb(palette.mutedForeground), style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun SettingsSheet(
    theme: ThemeMode,
    dictationLanguage: DictationLanguage,
    hubUrl: String,
    coreVersion: String,
    onThemeChange: (ThemeMode) -> Unit,
    onDictationLanguageChange: (DictationLanguage) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalPostboxPalette.current
    TriageSheet(onDismiss = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 24.dp)
                .testTag(InboxTags.SETTINGS_SHEET),
        ) {
            Text(
                "Theme",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = rgb(palette.foreground),
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
            ThemeMode.entries.forEach { mode ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .selectable(selected = mode == theme, onClick = { onThemeChange(mode) }, role = Role.RadioButton)
                        .padding(horizontal = 20.dp, vertical = 8.dp)
                        .testTag(InboxTags.themeOption(mode)),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = mode == theme, onClick = null)
                    Spacer(Modifier.width(12.dp))
                    Text(mode.label, color = rgb(palette.foreground))
                }
            }
            HorizontalDivider(color = rgb(palette.border), modifier = Modifier.padding(vertical = 8.dp))
            Text(
                "Dictation language",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = rgb(palette.foreground),
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
            )
            DictationLanguage.entries.forEach { lang ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .selectable(
                            selected = lang == dictationLanguage,
                            onClick = { onDictationLanguageChange(lang) },
                            role = Role.RadioButton,
                        )
                        .padding(horizontal = 20.dp, vertical = 6.dp)
                        .testTag(InboxTags.dictationLanguageOption(lang)),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = lang == dictationLanguage, onClick = null)
                    Spacer(Modifier.width(12.dp))
                    Text(lang.label, color = rgb(palette.foreground))
                }
            }
            if (hubUrl.isNotEmpty()) {
                HorizontalDivider(color = rgb(palette.border), modifier = Modifier.padding(vertical = 8.dp))
                Text(
                    "Hub",
                    style = MaterialTheme.typography.labelLarge,
                    color = rgb(palette.mutedForeground),
                    modifier = Modifier.padding(horizontal = 20.dp),
                )
                Text(hubUrl, color = rgb(palette.foreground), modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
            }
            if (coreVersion.isNotEmpty()) {
                Text(
                    coreVersion,
                    style = MaterialTheme.typography.labelSmall,
                    color = rgb(palette.mutedForeground),
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                )
            }
        }
    }
}

internal fun displayTitle(chat: ChatItem): String =
    if (chat.isSlackChannel && !chat.title.trimStart().startsWith("#")) "#${chat.title}" else chat.title

internal fun initials(title: String): String {
    val words = title.split(' ', '-', '_').filter { it.isNotBlank() }
    val letters = words.take(2).mapNotNull { word -> word.firstOrNull { it.isLetterOrDigit() } }
    return letters.joinToString("").uppercase().ifEmpty { "?" }
}

internal fun shortTime(ts: String, zone: ZoneId = ZoneId.systemDefault(), today: LocalDate = LocalDate.now(zone)): String {
    val instant = parseInstant(ts) ?: return ts.take(10)
    val local = instant.atZone(zone)
    return if (local.toLocalDate() == today) {
        "%02d:%02d".format(Locale.ROOT, local.hour, local.minute)
    } else {
        DateTimeFormatter.ofPattern("MMM d", Locale.getDefault()).format(local)
    }
}

private fun parseInstant(ts: String): Instant? {
    val normalized = ts.trim().replace(' ', 'T')
    if (normalized.isEmpty()) return null
    return runCatching { Instant.parse(normalized) }.getOrNull()
        ?: runCatching { OffsetDateTime.parse(normalized).toInstant() }.getOrNull()
        ?: runCatching { Instant.parse("${normalized}Z") }.getOrNull()
}
