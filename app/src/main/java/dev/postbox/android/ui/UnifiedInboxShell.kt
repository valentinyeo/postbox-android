package dev.postbox.android.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.outlined.AllInbox
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Email
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material.icons.outlined.People
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Snooze
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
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
import androidx.compose.ui.unit.sp
import dev.postbox.android.InboxUiState
import dev.postbox.android.data.AccountFilter
import dev.postbox.android.data.AccountSummary
import dev.postbox.android.data.ChatItem
import dev.postbox.android.data.InboxQuery
import dev.postbox.android.data.InboxTab
import dev.postbox.android.data.ProviderKind
import dev.postbox.android.data.ThemeMode
import dev.postbox.android.ui.theme.HUB_ONLINE
import dev.postbox.android.ui.theme.LocalPostboxPalette
import dev.postbox.android.ui.theme.ProviderBadges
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
    const val SEARCH_FIELD = "search-field"
    const val LIST = "chat-list"
    const val EMPTY = "inbox-empty"
    const val BOTTOM_BAR = "inbox-bottom-bar"
    const val ACCOUNTS_SHEET = "accounts-sheet"
    const val UNIFIED_ROW = "account-row-unified"
    const val SELECTED_CHECK = "account-selected"
    const val SETTINGS_SHEET = "settings-sheet"
    const val PROVIDER_BADGE = "provider-badge"

    fun tab(tab: InboxTab): String = "tab-${tab.name.lowercase()}"

    fun accountRow(key: String): String = "account-row-$key"

    fun themeOption(mode: ThemeMode): String = "theme-${mode.name.lowercase()}"

    fun chatRow(chat: ChatItem): String = "chat-row-${chat.provider.wire}-${chat.chatId}"
}

@Composable
fun UnifiedInboxShell(
    state: InboxUiState,
    theme: ThemeMode,
    onSelectTab: (InboxTab) -> Unit,
    onSelectFilter: (AccountFilter) -> Unit,
    onToggleUnreadOnly: () -> Unit,
    onQueryChange: (String) -> Unit,
    onThemeChange: (ThemeMode) -> Unit,
    onToggleArchive: (ChatItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    var accountsOpen by rememberSaveable { mutableStateOf(false) }
    var settingsOpen by rememberSaveable { mutableStateOf(false) }
    var searchOpen by rememberSaveable { mutableStateOf(state.query.isNotEmpty()) }
    val palette = LocalPostboxPalette.current
    val chats = InboxQuery.visibleChats(state.chats, state.filter, state.tab, state.unreadOnly, state.query)
    val title = when (state.tab) {
        InboxTab.Archived, InboxTab.Hibernated -> state.tab.label
        InboxTab.Inbox, InboxTab.Accounts -> InboxQuery.title(state.filter, state.accounts)
    }
    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = rgb(palette.background),
        topBar = {
            InboxTopBar(
                title = title,
                hubOnline = state.hubOnline,
                unreadOnly = state.unreadOnly,
                searchOpen = searchOpen,
                query = state.query,
                onToggleSearch = {
                    if (searchOpen) onQueryChange("")
                    searchOpen = !searchOpen
                },
                onQueryChange = onQueryChange,
                onToggleUnreadOnly = onToggleUnreadOnly,
                onOpenSettings = { settingsOpen = true },
            )
        },
        bottomBar = {
            InboxBottomBar(
                selected = if (accountsOpen) InboxTab.Accounts else state.tab,
                onSelect = { tab ->
                    if (tab == InboxTab.Accounts) accountsOpen = true else onSelectTab(tab)
                },
            )
        },
    ) { padding ->
        if (chats.isEmpty()) {
            EmptyState(state.tab, state.unreadOnly, Modifier.padding(padding))
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().testTag(InboxTags.LIST),
                contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding()),
            ) {
                items(chats, key = { "${it.provider.wire}:${it.accountId}:${it.chatId}" }) { chat ->
                    ChatRow(chat, onLongPress = onToggleArchive)
                }
            }
        }
    }
    if (accountsOpen) {
        AccountsSheet(
            accounts = state.accounts,
            filter = state.filter,
            onSelect = { filter ->
                accountsOpen = false
                onSelectFilter(filter)
            },
            onDismiss = { accountsOpen = false },
        )
    }
    if (settingsOpen) {
        SettingsSheet(
            theme = theme,
            hubUrl = state.hubUrl,
            coreVersion = state.coreVersion,
            onThemeChange = onThemeChange,
            onDismiss = { settingsOpen = false },
        )
    }
}

@Composable
private fun InboxTopBar(
    title: String,
    hubOnline: Boolean,
    unreadOnly: Boolean,
    searchOpen: Boolean,
    query: String,
    onToggleSearch: () -> Unit,
    onQueryChange: (String) -> Unit,
    onToggleUnreadOnly: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val palette = LocalPostboxPalette.current
    Column(
        Modifier
            .fillMaxWidth()
            .background(rgb(palette.background))
            .statusBarsPadding()
            .testTag(InboxTags.TOP_BAR),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().height(56.dp).padding(start = 16.dp, end = 4.dp),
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
            Spacer(Modifier.weight(1f))
            IconButton(onClick = onToggleSearch, modifier = Modifier.testTag(InboxTags.SEARCH)) {
                Icon(Icons.Outlined.Search, contentDescription = "Search", tint = rgb(palette.foreground))
            }
            IconToggleButton(
                checked = unreadOnly,
                onCheckedChange = { onToggleUnreadOnly() },
                modifier = Modifier.testTag(InboxTags.UNREAD),
            ) {
                Icon(
                    if (unreadOnly) Icons.Filled.Email else Icons.Outlined.Email,
                    contentDescription = "Unread only",
                    tint = rgb(palette.foreground),
                )
            }
            IconButton(onClick = onOpenSettings, modifier = Modifier.testTag(InboxTags.SETTINGS)) {
                Icon(Icons.Outlined.Settings, contentDescription = "Settings", tint = rgb(palette.foreground))
            }
        }
        if (searchOpen) {
            OutlinedTextField(
                value = query,
                onValueChange = onQueryChange,
                placeholder = { Text("Search chats") },
                leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp)
                    .testTag(InboxTags.SEARCH_FIELD),
            )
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChatRow(chat: ChatItem, onLongPress: (ChatItem) -> Unit) {
    val palette = LocalPostboxPalette.current
    val unread = chat.unreadCount > 0
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClickLabel = "Open chat",
                onLongClickLabel = if (chat.archived) "Unarchive" else "Archive",
                onLongClick = { onLongPress(chat) },
                onClick = {},
            )
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .testTag(InboxTags.chatRow(chat)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ChatAvatar(chat)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    displayTitle(chat),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (unread) FontWeight.Bold else FontWeight.Medium,
                    color = rgb(palette.foreground),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    shortTime(chat.lastMessageTs),
                    style = MaterialTheme.typography.labelSmall,
                    color = rgb(if (unread) palette.foreground else palette.mutedForeground),
                )
            }
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    chat.lastMessagePreview,
                    style = MaterialTheme.typography.bodyMedium,
                    color = rgb(if (unread) palette.foreground else palette.mutedForeground),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (unread) {
                    Spacer(Modifier.width(8.dp))
                    UnreadCount(chat.unreadCount)
                }
            }
        }
    }
}

@Composable
private fun ChatAvatar(chat: ChatItem) {
    val palette = LocalPostboxPalette.current
    val shape = if (chat.isSlackChannel) RoundedCornerShape(10.dp) else CircleShape
    Box(Modifier.size(46.dp)) {
        Box(
            modifier = Modifier.size(44.dp).clip(shape).background(rgb(palette.accent)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                if (chat.isSlackChannel) "#" else initials(chat.title),
                fontWeight = FontWeight.SemiBold,
                color = rgb(palette.foreground),
            )
        }
        ProviderBadge(chat.provider, Modifier.align(Alignment.BottomEnd))
    }
}

@Composable
fun ProviderBadge(provider: ProviderKind, modifier: Modifier = Modifier, size: Int = 18) {
    val palette = LocalPostboxPalette.current
    Box(
        modifier = modifier
            .offset(x = 2.dp, y = 2.dp)
            .size(size.dp)
            .clip(CircleShape)
            .background(rgb(ProviderBadges.color(provider)))
            .border(1.5.dp, rgb(palette.background), CircleShape)
            .testTag(InboxTags.PROVIDER_BADGE)
            .semantics { contentDescription = provider.displayName },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            ProviderBadges.glyph(provider),
            color = rgb(ProviderBadges.foreground(provider)),
            fontSize = (size / 2).sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
    }
}

@Composable
private fun UnreadCount(count: Int) {
    val palette = LocalPostboxPalette.current
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(rgb(palette.primary))
            .padding(horizontal = 7.dp, vertical = 1.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            if (count > 99) "99+" else count.toString(),
            color = rgb(palette.primaryForeground),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
        )
    }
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AccountsSheet(
    accounts: List<AccountSummary>,
    filter: AccountFilter,
    onSelect: (AccountFilter) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalPostboxPalette.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = rgb(palette.popover),
    ) {
        AccountsSheetContent(accounts, filter, onSelect)
    }
}

@Composable
fun AccountsSheetContent(
    accounts: List<AccountSummary>,
    filter: AccountFilter,
    onSelect: (AccountFilter) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPostboxPalette.current
    val visible = InboxQuery.visibleAccounts(accounts)
    Column(modifier.fillMaxWidth().padding(bottom = 24.dp).testTag(InboxTags.ACCOUNTS_SHEET)) {
        Text(
            "Accounts",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = rgb(palette.foreground),
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
        )
        AccountRow(
            title = "Unified Inbox",
            subtitle = "All live accounts",
            unread = InboxQuery.unifiedUnread(accounts),
            selected = filter == AccountFilter.AllLive,
            tag = InboxTags.UNIFIED_ROW,
            onClick = { onSelect(AccountFilter.AllLive) },
        ) {
            Box(
                Modifier.size(36.dp).clip(CircleShape).background(rgb(palette.accent)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Outlined.AllInbox, contentDescription = null, tint = rgb(palette.foreground))
            }
        }
        HorizontalDivider(color = rgb(palette.border), modifier = Modifier.padding(vertical = 4.dp))
        visible.forEach { account ->
            val target = AccountFilter.Single(account.provider, account.accountId)
            AccountRow(
                title = account.label,
                subtitle = account.provider.displayName,
                unread = account.unreadCount,
                selected = filter == target,
                tag = InboxTags.accountRow(account.key),
                onClick = { onSelect(target) },
            ) {
                ProviderBadge(account.provider, size = 32)
            }
        }
    }
}

@Composable
private fun AccountRow(
    title: String,
    subtitle: String,
    unread: Int,
    selected: Boolean,
    tag: String,
    onClick: () -> Unit,
    leading: @Composable () -> Unit,
) {
    val palette = LocalPostboxPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, onClick = onClick, role = Role.RadioButton)
            .padding(horizontal = 20.dp, vertical = 10.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading()
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = rgb(palette.foreground), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text(subtitle, color = rgb(palette.mutedForeground), style = MaterialTheme.typography.bodySmall)
        }
        if (unread > 0) {
            UnreadCount(unread)
            Spacer(Modifier.width(8.dp))
        }
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            if (selected) {
                Icon(
                    Icons.Filled.Check,
                    contentDescription = "Selected",
                    tint = rgb(palette.foreground),
                    modifier = Modifier.testTag(InboxTags.SELECTED_CHECK),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsSheet(
    theme: ThemeMode,
    hubUrl: String,
    coreVersion: String,
    onThemeChange: (ThemeMode) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalPostboxPalette.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = rgb(palette.popover),
    ) {
        Column(Modifier.fillMaxWidth().padding(bottom = 24.dp).testTag(InboxTags.SETTINGS_SHEET)) {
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
