package dev.postbox.android.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.AllInbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.postbox.android.data.AccountFilter
import dev.postbox.android.data.AccountSummary
import dev.postbox.android.data.HibernatePresets
import dev.postbox.android.data.InboxQuery
import dev.postbox.android.ui.theme.LocalPostboxPalette
import dev.postbox.android.ui.theme.rgb
import java.time.ZoneId

@Composable
fun AccountsSheetContent(
    accounts: List<AccountSummary>,
    filter: AccountFilter,
    onSelect: (AccountFilter) -> Unit,
    modifier: Modifier = Modifier,
    onLongPress: (AccountFilter.Single) -> Unit = {},
    nowUnix: Long = 0,
    zone: ZoneId = ZoneId.systemDefault(),
) {
    val palette = LocalPostboxPalette.current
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
            onLongClick = null,
        ) {
            Box(
                Modifier.size(36.dp).clip(CircleShape).background(rgb(palette.accent)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Outlined.AllInbox, contentDescription = null, tint = rgb(palette.foreground))
            }
        }
        HorizontalDivider(color = rgb(palette.border), modifier = Modifier.padding(vertical = 4.dp))
        InboxQuery.visibleAccounts(accounts).forEach { account ->
            val target = account.filter
            val wake = account.hibernatedUntil
            val subtitle = if (wake == null) {
                account.provider.displayName
            } else {
                "${account.provider.displayName} · Hibernated, ${HibernatePresets.wakeLabel(wake, nowUnix, zone).replaceFirstChar { it.lowercase() }}"
            }
            AccountRow(
                title = account.label,
                subtitle = subtitle,
                unread = account.unreadCount,
                selected = filter == target,
                tag = InboxTags.accountRow(account.key),
                onClick = { onSelect(target) },
                onLongClick = { onLongPress(target) },
            ) {
                ProviderBadge(account.provider, size = 32)
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AccountRow(
    title: String,
    subtitle: String,
    unread: Int,
    selected: Boolean,
    tag: String,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)?,
    leading: @Composable () -> Unit,
) {
    val palette = LocalPostboxPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics { this.selected = selected }
            .combinedClickable(
                role = Role.RadioButton,
                onLongClickLabel = if (onLongClick != null) "Hibernate workspace" else null,
                onLongClick = onLongClick,
                onClick = onClick,
            )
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
