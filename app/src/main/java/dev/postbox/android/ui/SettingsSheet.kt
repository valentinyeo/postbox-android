package dev.postbox.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.postbox.android.SettingsActions
import dev.postbox.android.SettingsUiState
import dev.postbox.android.UpdateStatus
import dev.postbox.android.data.DictationLanguage
import dev.postbox.android.data.ThemeMode
import dev.postbox.android.ui.theme.LocalPostboxPalette
import dev.postbox.android.ui.theme.rgb

object SettingsTags {
    const val NOTIFICATIONS_OFF = "settings-notifications-off"
    const val ALLOW_NOTIFICATIONS = "settings-allow-notifications"
    const val BACKGROUND_SYNC = "settings-background-sync"
    const val LIVE_CONNECTION = "settings-live-connection"
    const val UPDATE_CARD = "settings-update-card"
    const val INSTALL_UPDATE = "settings-install-update"
    const val CHECK_UPDATE = "settings-check-update"
    const val UPDATE_PROGRESS = "settings-update-progress"
}

@Composable
internal fun SettingsSheet(
    theme: ThemeMode,
    dictationLanguage: DictationLanguage,
    hubUrl: String,
    coreVersion: String,
    settings: SettingsUiState,
    settingsActions: SettingsActions,
    onThemeChange: (ThemeMode) -> Unit,
    onDictationLanguageChange: (DictationLanguage) -> Unit,
    onDismiss: () -> Unit,
) {
    TriageSheet(onDismiss = onDismiss) {
        SettingsSheetContent(
            theme = theme,
            dictationLanguage = dictationLanguage,
            hubUrl = hubUrl,
            coreVersion = coreVersion,
            settings = settings,
            settingsActions = settingsActions,
            onThemeChange = onThemeChange,
            onDictationLanguageChange = onDictationLanguageChange,
        )
    }
}

@Composable
fun SettingsSheetContent(
    theme: ThemeMode,
    dictationLanguage: DictationLanguage,
    hubUrl: String,
    coreVersion: String,
    settings: SettingsUiState,
    settingsActions: SettingsActions,
    onThemeChange: (ThemeMode) -> Unit,
    onDictationLanguageChange: (DictationLanguage) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPostboxPalette.current
    Column(
        modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 24.dp)
            .testTag(InboxTags.SETTINGS_SHEET),
    ) {
        SettingsHeading("Theme")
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
        SettingsDivider()
        SettingsHeading("Dictation language")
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
        SettingsDivider()
        SettingsHeading("Notifications and sync")
        if (!settings.notificationsAllowed) NotificationsOffRow(settingsActions.onAllowNotifications)
        SwitchRow(
            title = "Background sync",
            hint = "Checks your Hub every 15 minutes",
            checked = settings.backgroundSync,
            tag = SettingsTags.BACKGROUND_SYNC,
            onChange = settingsActions.onToggleBackgroundSync,
        )
        SwitchRow(
            title = "Live connection",
            hint = "Instant messages, uses more battery",
            checked = settings.liveConnection,
            tag = SettingsTags.LIVE_CONNECTION,
            onChange = settingsActions.onToggleLiveConnection,
        )
        SettingsDivider()
        SettingsHeading("App updates")
        UpdateSection(settings, settingsActions)
        if (hubUrl.isNotEmpty()) {
            SettingsDivider()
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

@Composable
private fun SettingsHeading(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold,
        color = rgb(LocalPostboxPalette.current.foreground),
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
    )
}

@Composable
private fun SettingsDivider() {
    HorizontalDivider(color = rgb(LocalPostboxPalette.current.border), modifier = Modifier.padding(vertical = 8.dp))
}

@Composable
private fun NotificationsOffRow(onAllow: () -> Unit) {
    val palette = LocalPostboxPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 6.dp)
            .testTag(SettingsTags.NOTIFICATIONS_OFF),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("Notifications are off", color = rgb(palette.foreground), fontWeight = FontWeight.Medium)
            Text(
                "Allow them to hear about new messages",
                style = MaterialTheme.typography.bodySmall,
                color = rgb(palette.mutedForeground),
            )
        }
        Button(
            onClick = onAllow,
            colors = ButtonDefaults.buttonColors(
                containerColor = rgb(palette.primary),
                contentColor = rgb(palette.primaryForeground),
            ),
            modifier = Modifier.testTag(SettingsTags.ALLOW_NOTIFICATIONS),
        ) {
            Text("Allow")
        }
    }
}

@Composable
private fun SwitchRow(title: String, hint: String, checked: Boolean, tag: String, onChange: (Boolean) -> Unit) {
    val palette = LocalPostboxPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, onValueChange = onChange, role = Role.Switch)
            .padding(horizontal = 20.dp, vertical = 6.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = rgb(palette.foreground))
            Text(hint, style = MaterialTheme.typography.bodySmall, color = rgb(palette.mutedForeground))
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun UpdateSection(settings: SettingsUiState, actions: SettingsActions) {
    val palette = LocalPostboxPalette.current
    val current = if (settings.versionName.isEmpty()) "Postbox" else "Postbox ${settings.versionName}"
    Text(
        current,
        style = MaterialTheme.typography.bodyMedium,
        color = rgb(palette.mutedForeground),
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 2.dp),
    )
    when (val status = settings.update) {
        UpdateStatus.Idle -> CheckButton("Check for updates", actions.onCheckForUpdate)
        UpdateStatus.Checking -> StatusLine("Checking for updates…")
        UpdateStatus.DebugBuild -> StatusLine("Debug build. Updates come with release builds.")
        is UpdateStatus.UpToDate -> {
            StatusLine("You're on the latest version")
            CheckButton("Check again", actions.onCheckForUpdate)
        }
        is UpdateStatus.Available -> UpdateCard(
            title = "Update available",
            versionName = status.manifest.versionName,
            notes = status.manifest.notes,
            button = "Download and install",
        ) { actions.onInstallUpdate(status.manifest) }
        is UpdateStatus.NeedsInstallPermission -> UpdateCard(
            title = "Allow Postbox to install updates",
            versionName = status.manifest.versionName,
            notes = "Turn on \"Allow from this source\", then come back and tap Install.",
            button = "Install",
        ) { actions.onInstallUpdate(status.manifest) }
        is UpdateStatus.Downloading -> Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp)
                .testTag(SettingsTags.UPDATE_PROGRESS),
        ) {
            Text("Downloading ${status.manifest.versionName}…", color = rgb(palette.foreground))
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = { status.progress },
                color = rgb(palette.primary),
                trackColor = rgb(palette.muted),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        is UpdateStatus.Failed -> {
            Text(
                status.message,
                color = rgb(palette.destructive),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            )
            val manifest = status.manifest
            if (manifest == null) {
                CheckButton("Try again", actions.onCheckForUpdate)
            } else {
                CheckButton("Try again") { actions.onInstallUpdate(manifest) }
            }
        }
    }
}

@Composable
private fun StatusLine(text: String) {
    Text(
        text,
        color = rgb(LocalPostboxPalette.current.foreground),
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
    )
}

@Composable
private fun CheckButton(label: String, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        modifier = Modifier
            .padding(horizontal = 20.dp, vertical = 4.dp)
            .testTag(SettingsTags.CHECK_UPDATE),
    ) {
        Text(label, color = rgb(LocalPostboxPalette.current.foreground))
    }
}

@Composable
private fun UpdateCard(title: String, versionName: String, notes: String, button: String, onInstall: () -> Unit) {
    val palette = LocalPostboxPalette.current
    Column(
        Modifier
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(rgb(palette.card))
            .padding(16.dp)
            .testTag(SettingsTags.UPDATE_CARD),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(title, color = rgb(palette.foreground), fontWeight = FontWeight.SemiBold)
        Text("Version $versionName", color = rgb(palette.mutedForeground), style = MaterialTheme.typography.bodySmall)
        if (notes.isNotBlank()) {
            Text(
                notes,
                color = rgb(palette.foreground),
                style = MaterialTheme.typography.bodySmall,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Button(
            onClick = onInstall,
            colors = ButtonDefaults.buttonColors(
                containerColor = rgb(palette.primary),
                contentColor = rgb(palette.primaryForeground),
            ),
            modifier = Modifier.testTag(SettingsTags.INSTALL_UPDATE),
        ) {
            Text(button)
        }
    }
}
