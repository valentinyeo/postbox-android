package dev.postbox.android.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.Event
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.material.icons.outlined.Workspaces
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.postbox.android.data.AccountFilter
import dev.postbox.android.data.ChatItem
import dev.postbox.android.data.HibernatePreset
import dev.postbox.android.ui.theme.LocalPostboxPalette
import dev.postbox.android.ui.theme.rgb

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TriageSheet(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = rgb(LocalPostboxPalette.current.popover),
    ) {
        content()
    }
}

@Composable
fun ChatActionsSheetContent(
    chat: ChatItem,
    accountLabel: String,
    actions: InboxActions,
    modifier: Modifier = Modifier,
) {
    val account = AccountFilter.Single(chat.provider, chat.accountId)
    Column(modifier.fillMaxWidth().padding(bottom = 24.dp).testTag(InboxTags.ACTIONS_SHEET)) {
        SheetHeader(displayTitle(chat), "${chat.provider.displayName} · $accountLabel")
        SectionLabel("Hibernate")
        HibernatePreset.entries.forEach { preset ->
            SheetAction(preset.label, preset.hint, presetIcon(preset), InboxTags.preset(preset)) {
                actions.onHibernate(chat, preset)
            }
        }
        SheetAction(
            "Hibernate whole $accountLabel workspace",
            "Pick when every chat here wakes up",
            Icons.Outlined.Workspaces,
            InboxTags.HIBERNATE_WORKSPACE,
        ) {
            actions.onOpenWorkspace(account)
        }
        HorizontalDivider(color = rgb(LocalPostboxPalette.current.border), modifier = Modifier.padding(vertical = 4.dp))
        SectionLabel("Chat actions")
        SheetAction(
            if (chat.pinned) "Unpin from account view" else "Pin to top of account view",
            "Sorts first in $accountLabel, not in the Unified Inbox",
            Icons.Outlined.PushPin,
            InboxTags.PIN,
        ) {
            actions.onTogglePin(chat)
        }
        SheetAction("Archive", "Undo from the snackbar", Icons.Outlined.Archive, InboxTags.ARCHIVE) {
            actions.onArchive(chat)
        }
        SheetAction(
            "Archive forever",
            "Stays archived through every resync",
            Icons.Outlined.DeleteForever,
            InboxTags.ARCHIVE_FOREVER,
            destructive = true,
        ) {
            actions.onArchiveForever(chat)
        }
    }
}

@Composable
fun WorkspaceHibernateSheetContent(
    account: AccountFilter.Single,
    accountLabel: String,
    onPreset: (AccountFilter.Single, HibernatePreset) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth().padding(bottom = 24.dp).testTag(InboxTags.WORKSPACE_SHEET)) {
        SheetHeader("Hibernate $accountLabel", "Every chat in this workspace leaves the inbox until it wakes")
        HibernatePreset.entries.forEach { preset ->
            SheetAction(preset.label, preset.hint, presetIcon(preset), InboxTags.workspacePreset(preset)) {
                onPreset(account, preset)
            }
        }
    }
}

@Composable
private fun SheetHeader(title: String, subtitle: String) {
    val palette = LocalPostboxPalette.current
    Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
        Text(
            title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = rgb(palette.foreground),
        )
        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = rgb(palette.mutedForeground))
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = rgb(LocalPostboxPalette.current.mutedForeground),
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 2.dp),
    )
}

@Composable
private fun SheetAction(
    title: String,
    hint: String,
    icon: ImageVector,
    tag: String,
    destructive: Boolean = false,
    onClick: () -> Unit,
) {
    val palette = LocalPostboxPalette.current
    val tint = rgb(if (destructive) palette.destructive else palette.foreground)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 10.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = tint, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text(hint, color = rgb(palette.mutedForeground), style = MaterialTheme.typography.bodySmall)
        }
    }
}

private fun presetIcon(preset: HibernatePreset): ImageVector = when (preset) {
    HibernatePreset.LaterToday -> Icons.Outlined.Schedule
    HibernatePreset.TomorrowMorning -> Icons.Outlined.WbSunny
    HibernatePreset.NextMonday -> Icons.Outlined.Event
}
