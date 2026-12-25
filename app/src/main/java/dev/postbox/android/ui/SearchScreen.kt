package dev.postbox.android.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import dev.postbox.android.SearchUiState
import dev.postbox.android.data.AccountFilter
import dev.postbox.android.data.ChatItem
import dev.postbox.android.data.MessageHit
import dev.postbox.android.ui.theme.LocalPostboxPalette
import dev.postbox.android.ui.theme.rgb

object SearchTags {
    const val SCREEN = "search-screen"
    const val FIELD = "search-field"
    const val CLOSE = "search-close"
    const val CHATS_HEADER = "search-chats-header"
    const val MESSAGES_HEADER = "search-messages-header"
    const val EMPTY = "search-empty"
    const val HIGHLIGHT = "search-highlight"

    fun chat(chat: ChatItem): String = "search-chat-${chat.key}"

    fun message(hit: MessageHit): String = "search-message-${hit.msgId}"
}

@Composable
fun SearchScreen(
    state: SearchUiState,
    avatars: Map<String, ByteArray>,
    onQueryChange: (String) -> Unit,
    onClose: () -> Unit,
    onOpen: (AccountFilter.Single) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPostboxPalette.current
    val focus = remember { FocusRequester() }
    BackHandler(onBack = onClose)
    LaunchedEffect(Unit) { focus.requestFocus() }
    Column(
        modifier
            .fillMaxSize()
            .background(rgb(palette.background))
            .statusBarsPadding()
            .testTag(SearchTags.SCREEN),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 12.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onClose, modifier = Modifier.testTag(SearchTags.CLOSE)) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Close search", tint = rgb(palette.foreground))
            }
            OutlinedTextField(
                value = state.query,
                onValueChange = onQueryChange,
                placeholder = { Text("Search chats and messages") },
                leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                trailingIcon = {
                    if (state.query.isNotEmpty()) {
                        IconButton(onClick = { onQueryChange("") }) {
                            Icon(Icons.Outlined.Close, contentDescription = "Clear search")
                        }
                    }
                },
                singleLine = true,
                modifier = Modifier.weight(1f).focusRequester(focus).testTag(SearchTags.FIELD),
            )
        }
        val results = state.results
        if (results.isEmpty) {
            val message = if (state.query.isBlank()) {
                "Search every chat and message stored on this phone"
            } else {
                "No matches for “${state.query.trim()}”"
            }
            Text(
                message,
                color = rgb(palette.mutedForeground),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(24.dp).testTag(SearchTags.EMPTY),
            )
            return@Column
        }
        LazyColumn(Modifier.fillMaxSize()) {
            if (results.chats.isNotEmpty()) {
                item { GroupHeader("Chats", results.chats.size, SearchTags.CHATS_HEADER) }
                items(results.chats, key = { "chat:${it.key}" }) { chat ->
                    ChatResult(chat, avatars[chat.key], onOpen)
                }
            }
            if (results.messages.isNotEmpty()) {
                item { GroupHeader("Messages (SQLite FTS)", results.messages.size, SearchTags.MESSAGES_HEADER) }
                items(results.messages, key = { "msg:${it.provider.wire}:${it.accountId}:${it.chatId}:${it.msgId}" }) { hit ->
                    MessageResult(hit, onOpen)
                }
            }
        }
    }
}

@Composable
private fun GroupHeader(title: String, count: Int, tag: String) {
    val palette = LocalPostboxPalette.current
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 6.dp).testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = rgb(palette.mutedForeground),
            modifier = Modifier.weight(1f),
        )
        Text(count.toString(), style = MaterialTheme.typography.labelMedium, color = rgb(palette.mutedForeground))
    }
}

@Composable
private fun ChatResult(chat: ChatItem, avatar: ByteArray?, onOpen: (AccountFilter.Single) -> Unit) {
    val palette = LocalPostboxPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onOpen(AccountFilter.Single(chat.provider, chat.accountId)) }
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .testTag(SearchTags.chat(chat)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ChatAvatar(chat, avatar, size = 36)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                displayTitle(chat),
                color = rgb(palette.foreground),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                chat.lastMessagePreview,
                color = rgb(palette.mutedForeground),
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun MessageResult(hit: MessageHit, onOpen: (AccountFilter.Single) -> Unit) {
    val palette = LocalPostboxPalette.current
    val highlight = SpanStyle(
        color = rgb(palette.selectionForeground),
        background = rgb(palette.selectionFill),
        fontWeight = FontWeight.SemiBold,
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onOpen(AccountFilter.Single(hit.provider, hit.accountId)) }
            .padding(horizontal = 20.dp, vertical = 8.dp)
            .testTag(SearchTags.message(hit)),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ProviderBadge(hit.provider, size = 14)
            Spacer(Modifier.width(8.dp))
            Text(
                "${hit.chatTitle} · ${hit.senderName}",
                color = rgb(palette.foreground),
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(2.dp))
        Text(
            highlightSnippet(hit.snippet, highlight),
            color = rgb(palette.mutedForeground),
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.testTag(SearchTags.HIGHLIGHT),
        )
    }
}

fun highlightSnippet(snippet: String, style: SpanStyle): AnnotatedString = buildAnnotatedString {
    var rest = snippet
    while (rest.isNotEmpty()) {
        val open = rest.indexOf('[')
        val close = if (open < 0) -1 else rest.indexOf(']', open + 1)
        if (open < 0 || close < 0) {
            append(rest)
            return@buildAnnotatedString
        }
        append(rest.substring(0, open))
        withStyle(style) { append(rest.substring(open + 1, close)) }
        rest = rest.substring(close + 1)
    }
}
