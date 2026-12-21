package dev.postbox.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.password
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import dev.postbox.android.ConnectUiState
import dev.postbox.android.data.ThemeMode
import dev.postbox.android.ui.theme.LocalPostboxPalette
import dev.postbox.android.ui.theme.rgb

object ConnectTags {
    const val URL = "hub-url"
    const val TOKEN = "hub-token"
    const val TOKEN_TOGGLE = "hub-token-toggle"
    const val ERROR = "connect-error"
    const val CONNECT = "connect-button"
    const val THEME = "theme-chip"
}

@Composable
fun HubConnectScreen(
    state: ConnectUiState,
    theme: ThemeMode,
    onUrlChange: (String) -> Unit,
    onTokenChange: (String) -> Unit,
    onToggleTokenVisible: () -> Unit,
    onConnect: () -> Unit,
    onCycleTheme: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPostboxPalette.current
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(rgb(palette.background))
            .safeDrawingPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Postbox",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = rgb(palette.foreground),
            )
            Spacer(Modifier.weight(1f))
            AssistChip(
                onClick = onCycleTheme,
                label = { Text(theme.label) },
                leadingIcon = { Icon(Icons.Outlined.Palette, contentDescription = null, modifier = Modifier.size(18.dp)) },
                modifier = Modifier.testTag(ConnectTags.THEME),
            )
        }
        Spacer(Modifier.height(24.dp))
        Text(
            "Connect your Postbox Hub",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold,
            color = rgb(palette.foreground),
        )
        Text(
            "Postbox talks only to your Hub. Your token is sealed with the Android Keystore.",
            style = MaterialTheme.typography.bodyMedium,
            color = rgb(palette.mutedForeground),
        )
        OutlinedTextField(
            value = state.hubUrl,
            onValueChange = onUrlChange,
            label = { Text("Hub URL") },
            placeholder = { Text("https://hub.example.com") },
            singleLine = true,
            enabled = !state.connecting,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
            modifier = Modifier.fillMaxWidth().testTag(ConnectTags.URL),
        )
        OutlinedTextField(
            value = state.token,
            onValueChange = onTokenChange,
            label = { Text("Bearer token") },
            singleLine = true,
            enabled = !state.connecting,
            visualTransformation = if (state.tokenVisible) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(
                keyboardType = if (state.tokenVisible) KeyboardType.Ascii else KeyboardType.Password,
                imeAction = ImeAction.Done,
            ),
            trailingIcon = {
                IconButton(onClick = onToggleTokenVisible, modifier = Modifier.testTag(ConnectTags.TOKEN_TOGGLE)) {
                    Icon(
                        if (state.tokenVisible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                        contentDescription = if (state.tokenVisible) "Hide token" else "Show token",
                    )
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .testTag(ConnectTags.TOKEN)
                .semantics { if (!state.tokenVisible) password() },
        )
        state.error?.let { message -> ErrorBanner(message) }
        Button(
            onClick = onConnect,
            enabled = !state.connecting,
            modifier = Modifier.fillMaxWidth().height(48.dp).testTag(ConnectTags.CONNECT),
        ) {
            if (state.connecting) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = rgb(palette.primaryForeground),
                )
                Spacer(Modifier.width(10.dp))
                Text("Connecting…")
            } else {
                Text("Connect & Sync")
            }
        }
    }
}

@Composable
private fun ErrorBanner(message: String) {
    val palette = LocalPostboxPalette.current
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = rgb(palette.card),
        border = BorderStroke(1.dp, rgb(palette.destructive)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(ConnectTags.ERROR)
            .semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Text(
            message,
            color = rgb(palette.destructive),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(12.dp),
        )
    }
}
