package dev.postbox.android.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Event
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Snooze
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import dev.postbox.android.Notice
import dev.postbox.android.ThreadUiState
import dev.postbox.android.data.ChatItem
import dev.postbox.android.data.HibernatePreset
import dev.postbox.android.data.MediaActions
import dev.postbox.android.data.MediaFetchResult
import dev.postbox.android.data.MediaItemDescriptor
import dev.postbox.android.data.MessageItem
import dev.postbox.android.data.MessageReadStatus
import dev.postbox.android.data.ProviderKind
import dev.postbox.android.data.QuotedReply
import dev.postbox.android.data.ReactionItem
import dev.postbox.android.data.RecordingMode
import dev.postbox.android.data.SlackThreadSummary
import dev.postbox.android.data.StagedAttachment
import dev.postbox.android.data.ThreadHelpers
import dev.postbox.android.data.VoicePlaybackState
import dev.postbox.android.data.VoiceRecordingState
import dev.postbox.android.data.VoiceTranscript
import dev.postbox.android.ui.theme.LocalPostboxPalette
import dev.postbox.android.ui.theme.rgb
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

object ThreadTags {
    const val SCREEN = "chat-thread-screen"
    const val TOP_BAR = "thread-top-bar"
    const val BACK = "thread-back"
    const val TITLE = "thread-title"
    const val SUBTITLE = "thread-subtitle"
    const val HIBERNATE = "thread-hibernate"
    const val ARCHIVE = "thread-archive"
    const val LIST = "thread-message-list"
    const val HIBERNATE_SHEET = "thread-hibernate-sheet"

    fun message(msgId: String): String = "msg-$msgId"

    fun quoteCard(msgId: String): String = "msg-quote-$msgId"

    fun reactionPill(msgId: String, emoji: String): String = "reaction-$msgId-$emoji"

    fun slackThreadPill(rootMsgId: String): String = "slack-thread-pill-$rootMsgId"

    fun dateSeparator(label: String): String = "date-sep-$label"
}

class ThreadActions(
    val onBack: () -> Unit = {},
    val onHibernateChat: (ChatItem, HibernatePreset) -> Unit = { _, _ -> },
    val onArchiveChat: (ChatItem) -> Unit = {},
    val onDraftChange: (String) -> Unit = {},
    val onSend: () -> Unit = {},
    val onStartReply: (MessageItem) -> Unit = {},
    val onCancelReply: () -> Unit = {},
    val onToggleReaction: (MessageItem, String) -> Unit = { _, _ -> },
    val onOpenMessageActions: (MessageItem) -> Unit = {},
    val onDismissMessageActions: () -> Unit = {},
    val onOpenReactionPicker: (MessageItem) -> Unit = {},
    val onDismissReactionPicker: () -> Unit = {},
    val onDeleteMessage: (MessageItem) -> Unit = {},
    val onResendMessage: (MessageItem) -> Unit = {},
    val onCopySlackPermalink: (MessageItem, (String) -> Unit) -> Unit = { _, _ -> },
    val onOpenSlackThread: (String) -> Unit = {},
    val onCloseSlackThread: () -> Unit = {},
    val onSlackThreadDraftChange: (String) -> Unit = {},
    val onToggleSlackBroadcast: () -> Unit = {},
    val onSendSlackThreadReply: () -> Unit = {},
    val onStageAttachment: (StagedAttachment) -> Unit = {},
    val onRemoveStagedAttachment: (String) -> Unit = {},
    val onOpenLightbox: (List<MediaItemDescriptor>, Int, String) -> Unit = { _, _, _ -> },
    val onCloseLightbox: () -> Unit = {},
    val onRetryMedia: (MediaItemDescriptor) -> Unit = {},
    val onPlayPauseVoice: (MessageItem) -> Unit = {},
    val onSeekVoice: (MessageItem, Float) -> Unit = { _, _ -> },
    val onCycleVoiceSpeed: () -> Unit = {},
    val onTranscribeVoice: (MessageItem) -> Unit = {},
    val onToggleTranscript: (MessageItem) -> Unit = {},
    val onStartVoiceRecording: (RecordingMode) -> Unit = {},
    val onToggleRecordingLock: () -> Unit = {},
    val onCancelRecording: () -> Unit = {},
    val onFinishRecording: (File) -> Unit = {},
    val onShowNotice: (String) -> Unit = {},
    val onNoticeShown: (Notice) -> Unit = {},
)

private sealed interface TimelineEntry {
    val key: String

    data class DayHeader(val label: String, override val key: String) : TimelineEntry

    data class MessageRow(val message: MessageItem, override val key: String) : TimelineEntry
}

@Composable
fun ChatThreadScreen(
    state: ThreadUiState,
    actions: ThreadActions,
    modifier: Modifier = Modifier,
    avatar: ByteArray? = null,
    voicePlayback: VoicePlaybackState = VoicePlaybackState(),
    voiceRecording: VoiceRecordingState = VoiceRecordingState.Idle,
    zone: ZoneId = ZoneId.systemDefault(),
) {
    val palette = LocalPostboxPalette.current
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    var hibernateOpen by rememberSaveable { mutableStateOf(false) }
    var pendingCameraFile by remember { mutableStateOf<File?>(null) }
    var pendingMicMode by remember { mutableStateOf<RecordingMode?>(null) }

    val copyToClipboard: (String, String) -> Unit = remember(context) {
        { text, label ->
            val manager = context.getSystemService(ClipboardManager::class.java)
            manager?.setPrimaryClip(ClipData.newPlainText("Postbox", text))
            actions.onShowNotice(label)
        }
    }

    val mediaPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            MediaActions.stageUriToCache(context, uri)
                .onSuccess(actions.onStageAttachment)
                .onFailure { actions.onShowNotice(it.message ?: "Could not attach media") }
        }
    }

    val documentPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            MediaActions.stageUriToCache(context, uri)
                .onSuccess(actions.onStageAttachment)
                .onFailure { actions.onShowNotice(it.message ?: "Could not attach file") }
        }
    }

    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { captured ->
        val file = pendingCameraFile
        pendingCameraFile = null
        if (captured && file != null && file.isFile && file.length() > 0L) {
            actions.onStageAttachment(
                StagedAttachment(
                    id = UUID.randomUUID().toString(),
                    filePath = file.absolutePath,
                    filename = file.name,
                    mimeType = "image/jpeg",
                    mediaKind = "image",
                    fileSize = file.length(),
                ),
            )
        }
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val mode = pendingMicMode
        pendingMicMode = null
        if (granted && mode != null) {
            actions.onStartVoiceRecording(mode)
        } else if (!granted) {
            actions.onShowNotice("Microphone permission is required for voice")
        }
    }

    val startRecordingWithPermission: (RecordingMode) -> Unit = { mode ->
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) {
            actions.onStartVoiceRecording(mode)
        } else {
            pendingMicMode = mode
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    val launchCamera: () -> Unit = {
        runCatching {
            val (file, uri) = MediaActions.createCameraCaptureFile(context)
            pendingCameraFile = file
            cameraLauncher.launch(uri)
        }.onFailure { actions.onShowNotice(it.message ?: "Camera unavailable") }
    }

    BackHandler {
        when {
            state.lightbox != null -> actions.onCloseLightbox()
            state.activeSlackThreadRootId != null -> actions.onCloseSlackThread()
            else -> actions.onBack()
        }
    }

    LaunchedEffect(state.notice) {
        val notice = state.notice ?: return@LaunchedEffect
        snackbar.showSnackbar(notice.message, withDismissAction = true, duration = SnackbarDuration.Short)
        actions.onNoticeShown(notice)
    }

    val isSlack = state.chat.provider == ProviderKind.Slack
    val (visibleMessages, threadSummaries) = remember(state.messages, isSlack) {
        if (isSlack) ThreadHelpers.buildSlackThreads(state.messages) else state.messages to emptyMap()
    }
    val timeline = remember(visibleMessages, state.nowUnix, zone) {
        buildTimelineEntries(visibleMessages, state.nowUnix, zone)
    }
    val listState = rememberLazyListState()

    Box(modifier.fillMaxSize().testTag(ThreadTags.SCREEN)) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = rgb(palette.background),
            snackbarHost = { SnackbarHost(snackbar) },
            topBar = {
                ThreadTopBar(
                    chat = state.chat,
                    accountLabel = state.accountLabel,
                    avatar = avatar,
                    onBack = actions.onBack,
                    onHibernate = { hibernateOpen = true },
                    onArchive = { actions.onArchiveChat(state.chat) },
                )
            },
            bottomBar = {
                MessageComposer(
                    text = state.draft,
                    placeholder = "Message ${displayTitle(state.chat)}",
                    onTextChange = actions.onDraftChange,
                    onSend = actions.onSend,
                    onVoiceClick = { startRecordingWithPermission(RecordingMode.Dictation) },
                    replyTo = state.replyTo,
                    onCancelReply = actions.onCancelReply,
                    stagedAttachments = state.stagedAttachments,
                    onRemoveStagedAttachment = actions.onRemoveStagedAttachment,
                    onPickPhotoVideo = {
                        mediaPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                    },
                    onPickCamera = launchCamera,
                    onPickDocument = { documentPicker.launch(arrayOf("*/*")) },
                    onStartVoiceNoteRecording = { startRecordingWithPermission(RecordingMode.VoiceNote) },
                    recordingState = voiceRecording,
                    onCancelRecording = actions.onCancelRecording,
                    onToggleRecordingLock = actions.onToggleRecordingLock,
                    onFinishRecording = { actions.onFinishRecording(context.cacheDir) },
                )
            },
        ) { padding ->
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .testTag(ThreadTags.LIST),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(if (isSlack) 12.dp else 8.dp),
            ) {
                items(timeline, key = { it.key }) { entry ->
                    when (entry) {
                        is TimelineEntry.DayHeader -> DateSeparatorPill(entry.label)
                        is TimelineEntry.MessageRow -> {
                            val msg = entry.message
                            val onOpenDoc: (MediaItemDescriptor, MediaFetchResult?) -> Unit = { item, fetch ->
                                when (fetch) {
                                    is MediaFetchResult.Ready -> {
                                        MediaActions.shareMediaFile(context, fetch.path, fetch.mime)
                                            .onFailure { actions.onShowNotice(it.message ?: "Could not open file") }
                                    }
                                    is MediaFetchResult.Unavailable, is MediaFetchResult.Pending, null -> {
                                        actions.onRetryMedia(item)
                                    }
                                    is MediaFetchResult.Gone -> Unit
                                }
                            }
                            if (isSlack) {
                                SlackMessageRow(
                                    message = msg,
                                    threadSummary = threadSummaries[msg.msgId],
                                    channelName = displayTitle(state.chat),
                                    zone = zone,
                                    onLongPress = { actions.onOpenMessageActions(msg) },
                                    onToggleReaction = { emoji -> actions.onToggleReaction(msg, emoji) },
                                    onOpenThread = { actions.onOpenSlackThread(msg.msgId) },
                                    onRetryFailed = { actions.onResendMessage(msg) },
                                    mediaStates = state.mediaStates,
                                    voicePlayback = voicePlayback,
                                    transcript = state.transcripts[msg.key],
                                    transcriptExpanded = msg.key in state.expandedTranscripts,
                                    transcribing = msg.key in state.transcribingMsgKeys,
                                    onOpenLightbox = actions.onOpenLightbox,
                                    onRetryMedia = actions.onRetryMedia,
                                    onOpenDocument = onOpenDoc,
                                    onPlayVoice = { actions.onPlayPauseVoice(msg) },
                                    onSeekVoice = { frac -> actions.onSeekVoice(msg, frac) },
                                    onCycleVoiceSpeed = actions.onCycleVoiceSpeed,
                                    onTranscribeVoice = { actions.onTranscribeVoice(msg) },
                                    onToggleTranscript = { actions.onToggleTranscript(msg) },
                                    onCopyTranscript = { txt -> copyToClipboard(txt, "Copied transcript") },
                                )
                            } else {
                                BubbleMessageRow(
                                    message = msg,
                                    isGroup = state.chat.isGroup,
                                    zone = zone,
                                    onLongPress = { actions.onOpenMessageActions(msg) },
                                    onToggleReaction = { emoji -> actions.onToggleReaction(msg, emoji) },
                                    onRetryFailed = { actions.onResendMessage(msg) },
                                    mediaStates = state.mediaStates,
                                    voicePlayback = voicePlayback,
                                    transcript = state.transcripts[msg.key],
                                    transcriptExpanded = msg.key in state.expandedTranscripts,
                                    transcribing = msg.key in state.transcribingMsgKeys,
                                    onOpenLightbox = actions.onOpenLightbox,
                                    onRetryMedia = actions.onRetryMedia,
                                    onOpenDocument = onOpenDoc,
                                    onPlayVoice = { actions.onPlayPauseVoice(msg) },
                                    onSeekVoice = { frac -> actions.onSeekVoice(msg, frac) },
                                    onCycleVoiceSpeed = actions.onCycleVoiceSpeed,
                                    onTranscribeVoice = { actions.onTranscribeVoice(msg) },
                                    onToggleTranscript = { actions.onToggleTranscript(msg) },
                                    onCopyTranscript = { txt -> copyToClipboard(txt, "Copied transcript") },
                                )
                            }
                        }
                    }
                }
            }
        }

        state.lightbox?.let { lightboxState ->
            MediaLightbox(
                state = lightboxState,
                mediaStates = state.mediaStates,
                onClose = actions.onCloseLightbox,
                onRetryItem = actions.onRetryMedia,
                onDownloadItem = { item, path, mime ->
                    MediaActions.saveMediaToGallery(context, path, item.filename ?: "media", mime)
                        .onSuccess { savedName -> actions.onShowNotice("Saved $savedName") }
                        .onFailure { actions.onShowNotice(it.message ?: "Could not save media") }
                },
                onShareItem = { _, path, mime ->
                    MediaActions.shareMediaFile(context, path, mime)
                        .onFailure { actions.onShowNotice(it.message ?: "Could not share media") }
                },
            )
        }

        state.activeSlackThreadRootId?.let { rootId ->
            val (root, replies) = remember(state.messages, rootId) {
                ThreadHelpers.slackThreadMessages(state.messages, rootId)
            }
            if (root != null) {
                SlackThreadSheet(
                    channelTitle = displayTitle(state.chat),
                    root = root,
                    replies = replies,
                    draft = state.slackThreadDraft,
                    broadcast = state.slackThreadBroadcast,
                    zone = zone,
                    onClose = actions.onCloseSlackThread,
                    onDraftChange = actions.onSlackThreadDraftChange,
                    onToggleBroadcast = actions.onToggleSlackBroadcast,
                    onSend = actions.onSendSlackThreadReply,
                    onLongPressMessage = actions.onOpenMessageActions,
                    onToggleReaction = actions.onToggleReaction,
                    onRetryFailed = actions.onResendMessage,
                    onVoiceClick = { startRecordingWithPermission(RecordingMode.Dictation) },
                    onAttachmentStub = { label -> actions.onShowNotice("Use main composer for $label") },
                )
            }
        }
    }

    if (hibernateOpen) {
        TriageSheet(onDismiss = { hibernateOpen = false }) {
            ThreadHibernateSheetContent(
                chat = state.chat,
                onSelect = { preset ->
                    hibernateOpen = false
                    actions.onHibernateChat(state.chat, preset)
                },
            )
        }
    }

    state.actionsFor?.let { msg ->
        TriageSheet(onDismiss = actions.onDismissMessageActions) {
            MessageActionsSheetContent(
                chat = state.chat,
                message = msg,
                onReply = { actions.onStartReply(msg) },
                onOpenReactionPicker = { actions.onOpenReactionPicker(msg) },
                onQuickReact = { emoji -> actions.onToggleReaction(msg, emoji) },
                onCopyText = {
                    actions.onDismissMessageActions()
                    copyToClipboard(msg.body, "Copied text")
                },
                onCopyLink = { url ->
                    actions.onDismissMessageActions()
                    copyToClipboard(url, "Copied link")
                },
                onCopySlackPermalink = {
                    actions.onCopySlackPermalink(msg) { url ->
                        val manager = context.getSystemService(ClipboardManager::class.java)
                        manager?.setPrimaryClip(ClipData.newPlainText("Postbox", url))
                    }
                },
                onDelete = { actions.onDeleteMessage(msg) },
                onResend = { actions.onResendMessage(msg) },
            )
        }
    }

    state.reactionPickerFor?.let { msg ->
        TriageSheet(onDismiss = actions.onDismissReactionPicker) {
            EmojiReactionPickerContent(
                message = msg,
                recentEmojis = state.recentEmojis,
                onSelectEmoji = { emoji -> actions.onToggleReaction(msg, emoji) },
            )
        }
    }
}

@Composable
private fun ThreadTopBar(
    chat: ChatItem,
    accountLabel: String,
    avatar: ByteArray?,
    onBack: () -> Unit,
    onHibernate: () -> Unit,
    onArchive: () -> Unit,
) {
    val palette = LocalPostboxPalette.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(rgb(palette.background))
            .statusBarsPadding()
            .testTag(ThreadTags.TOP_BAR),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(60.dp)
                .padding(start = 4.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack, modifier = Modifier.testTag(ThreadTags.BACK)) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back",
                    tint = rgb(palette.foreground),
                )
            }
            ChatAvatar(chat, avatar, size = 36)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    displayTitle(chat),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = rgb(palette.foreground),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag(ThreadTags.TITLE),
                )
                Text(
                    workspaceSubtitle(chat, accountLabel),
                    style = MaterialTheme.typography.labelSmall,
                    color = rgb(palette.mutedForeground),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag(ThreadTags.SUBTITLE),
                )
            }
            IconButton(onClick = onHibernate, modifier = Modifier.testTag(ThreadTags.HIBERNATE)) {
                Icon(
                    Icons.Outlined.Snooze,
                    contentDescription = "Hibernate chat",
                    tint = rgb(palette.foreground),
                )
            }
            IconButton(onClick = onArchive, modifier = Modifier.testTag(ThreadTags.ARCHIVE)) {
                Icon(
                    Icons.Outlined.Archive,
                    contentDescription = "Archive chat",
                    tint = rgb(palette.foreground),
                )
            }
        }
        HorizontalDivider(color = rgb(palette.border))
    }
}

@Composable
private fun DateSeparatorPill(label: String) {
    val palette = LocalPostboxPalette.current
    Box(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(50),
            color = rgb(palette.muted),
            modifier = Modifier.testTag(ThreadTags.dateSeparator(label)),
        ) {
            Text(
                label,
                style = MaterialTheme.typography.labelSmall,
                color = rgb(palette.mutedForeground),
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BubbleMessageRow(
    message: MessageItem,
    isGroup: Boolean,
    zone: ZoneId,
    onLongPress: () -> Unit,
    onToggleReaction: (String) -> Unit,
    onRetryFailed: () -> Unit,
    mediaStates: Map<String, MediaFetchResult> = emptyMap(),
    voicePlayback: VoicePlaybackState = VoicePlaybackState(),
    transcript: VoiceTranscript? = null,
    transcriptExpanded: Boolean = false,
    transcribing: Boolean = false,
    onOpenLightbox: (List<MediaItemDescriptor>, Int, String) -> Unit = { _, _, _ -> },
    onRetryMedia: (MediaItemDescriptor) -> Unit = {},
    onOpenDocument: (MediaItemDescriptor, MediaFetchResult?) -> Unit = { _, _ -> },
    onPlayVoice: () -> Unit = {},
    onSeekVoice: (Float) -> Unit = {},
    onCycleVoiceSpeed: () -> Unit = {},
    onTranscribeVoice: () -> Unit = {},
    onToggleTranscript: () -> Unit = {},
    onCopyTranscript: (String) -> Unit = {},
) {
    val palette = LocalPostboxPalette.current
    val bubbleBgInt = if (message.fromMe) palette.bubbleOutgoing else palette.bubbleIncoming
    val textColor = rgb(if (message.fromMe) palette.bubbleOutgoingForeground else palette.foreground)
    val metaColor = rgb(if (message.fromMe) palette.bubbleOutgoingMuted else palette.mutedForeground)
    val linkColor = rgb(palette.linkColor(bubbleBgInt))
    val hasMedia = !message.deleted && message.allMediaItems().isNotEmpty()
    val showBodyText = !message.deleted && message.body.isNotBlank() &&
        (!hasMedia || !isMediaPlaceholder(message.mediaKind, message.body))
    val shape = if (message.fromMe) {
        RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomStart = 16.dp, bottomEnd = 4.dp)
    } else {
        RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomStart = 4.dp, bottomEnd = 16.dp)
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (message.fromMe) Alignment.End else Alignment.Start,
    ) {
        Surface(
            shape = shape,
            color = rgb(bubbleBgInt),
            border = if (message.fromMe) null else BorderStroke(1.dp, rgb(palette.border)),
            modifier = Modifier
                .widthIn(max = 310.dp)
                .clip(shape)
                .combinedClickable(
                    onClick = {},
                    onLongClick = onLongPress,
                    onLongClickLabel = "Message actions",
                )
                .testTag(ThreadTags.message(message.msgId)),
        ) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                if (isGroup && !message.fromMe && message.senderName.isNotBlank()) {
                    Text(
                        message.senderName,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = linkColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                }
                if (!message.deleted && message.quoted != null) {
                    InsetQuotedReplyCard(
                        quoted = message.quoted,
                        msgId = message.msgId,
                        outgoing = message.fromMe,
                        accentColor = linkColor,
                        textColor = textColor,
                        mutedColor = metaColor,
                    )
                    Spacer(Modifier.height(6.dp))
                }
                if (hasMedia) {
                    MessageMediaContent(
                        message = message,
                        mediaStates = mediaStates,
                        playback = voicePlayback,
                        transcript = transcript,
                        transcriptExpanded = transcriptExpanded,
                        transcribing = transcribing,
                        outgoing = message.fromMe,
                        onOpenLightbox = onOpenLightbox,
                        onRetryMedia = onRetryMedia,
                        onOpenDocument = onOpenDocument,
                        onPlayVoice = onPlayVoice,
                        onSeekVoice = onSeekVoice,
                        onCycleVoiceSpeed = onCycleVoiceSpeed,
                        onTranscribeVoice = onTranscribeVoice,
                        onToggleTranscript = onToggleTranscript,
                        onCopyTranscript = onCopyTranscript,
                    )
                    if (showBodyText) {
                        Spacer(Modifier.height(6.dp))
                    }
                }
                if (message.deleted) {
                    Text(
                        "Message deleted",
                        style = MaterialTheme.typography.bodyMedium,
                        fontStyle = FontStyle.Italic,
                        color = metaColor,
                    )
                } else if (showBodyText || !hasMedia) {
                    Text(
                        buildLinkedAnnotatedString(message.body, linkColor),
                        style = MaterialTheme.typography.bodyMedium,
                        color = textColor,
                    )
                }
                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier.align(Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        ThreadHelpers.messageClock(message.ts, zone),
                        style = MaterialTheme.typography.labelSmall,
                        color = metaColor,
                    )
                    if (message.fromMe && !message.deleted) {
                        ReadReceiptLabel(message.readStatus, metaColor, linkColor)
                    }
                }
                if (message.readStatus == MessageReadStatus.Failed) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Failed · Tap to resend",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = rgb(palette.destructive),
                        modifier = Modifier.clickable(onClick = onRetryFailed),
                    )
                }
            }
        }
        if (message.reactions.isNotEmpty() && !message.deleted) {
            Spacer(Modifier.height(4.dp))
            ReactionPillsRow(
                msgId = message.msgId,
                reactions = message.reactions,
                onToggle = onToggleReaction,
            )
        }
    }
}

@Composable
private fun InsetQuotedReplyCard(
    quoted: QuotedReply,
    msgId: String,
    outgoing: Boolean,
    accentColor: Color,
    textColor: Color,
    mutedColor: Color,
) {
    val palette = LocalPostboxPalette.current
    val cardColor = rgb(if (outgoing) palette.accent else palette.muted)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(cardColor)
            .padding(horizontal = 8.dp, vertical = 6.dp)
            .testTag(ThreadTags.quoteCard(msgId)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .width(3.dp)
                .height(30.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(accentColor),
        )
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            if (!quoted.senderName.isNullOrBlank()) {
                Text(
                    quoted.senderName,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = accentColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                quoted.snippet,
                style = MaterialTheme.typography.bodySmall,
                color = if (quoted.senderName.isNullOrBlank()) textColor else mutedColor,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SlackMessageRow(
    message: MessageItem,
    threadSummary: SlackThreadSummary?,
    channelName: String,
    zone: ZoneId,
    onLongPress: () -> Unit,
    onToggleReaction: (String) -> Unit,
    onOpenThread: (() -> Unit)?,
    onRetryFailed: () -> Unit,
    modifier: Modifier = Modifier,
    mediaStates: Map<String, MediaFetchResult> = emptyMap(),
    voicePlayback: VoicePlaybackState = VoicePlaybackState(),
    transcript: VoiceTranscript? = null,
    transcriptExpanded: Boolean = false,
    transcribing: Boolean = false,
    onOpenLightbox: (List<MediaItemDescriptor>, Int, String) -> Unit = { _, _, _ -> },
    onRetryMedia: (MediaItemDescriptor) -> Unit = {},
    onOpenDocument: (MediaItemDescriptor, MediaFetchResult?) -> Unit = { _, _ -> },
    onPlayVoice: () -> Unit = {},
    onSeekVoice: (Float) -> Unit = {},
    onCycleVoiceSpeed: () -> Unit = {},
    onTranscribeVoice: () -> Unit = {},
    onToggleTranscript: () -> Unit = {},
    onCopyTranscript: (String) -> Unit = {},
) {
    val palette = LocalPostboxPalette.current
    val linkColor = rgb(palette.linkColor(palette.background))
    val senderLabel = if (message.fromMe) "You" else message.senderName.ifBlank { "Member" }
    val hasMedia = !message.deleted && message.allMediaItems().isNotEmpty()
    val showBodyText = !message.deleted && message.body.isNotBlank() &&
        (!hasMedia || !isMediaPlaceholder(message.mediaKind, message.body))

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .combinedClickable(
                onClick = {},
                onLongClick = onLongPress,
                onLongClickLabel = "Message actions",
            )
            .padding(horizontal = 6.dp, vertical = 4.dp)
            .testTag(ThreadTags.message(message.msgId)),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(rgb(palette.accent)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                initials(senderLabel),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = rgb(palette.foreground),
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    senderLabel,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                    color = rgb(palette.foreground),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    ThreadHelpers.messageClock(message.ts, zone),
                    style = MaterialTheme.typography.labelSmall,
                    color = rgb(palette.mutedForeground),
                )
            }
            if (message.replyBroadcast) {
                Spacer(Modifier.height(2.dp))
                Text(
                    "Replied to a thread · Also sent to $channelName",
                    style = MaterialTheme.typography.labelSmall,
                    color = rgb(palette.mutedForeground),
                )
            }
            Spacer(Modifier.height(2.dp))
            if (message.deleted) {
                Text(
                    "Message deleted",
                    style = MaterialTheme.typography.bodyMedium,
                    fontStyle = FontStyle.Italic,
                    color = rgb(palette.mutedForeground),
                )
            } else {
                if (showBodyText || !hasMedia) {
                    Text(
                        buildLinkedAnnotatedString(message.body, linkColor),
                        style = MaterialTheme.typography.bodyMedium,
                        color = rgb(palette.foreground),
                    )
                }
                if (hasMedia) {
                    if (showBodyText) Spacer(Modifier.height(6.dp))
                    MessageMediaContent(
                        message = message,
                        mediaStates = mediaStates,
                        playback = voicePlayback,
                        transcript = transcript,
                        transcriptExpanded = transcriptExpanded,
                        transcribing = transcribing,
                        outgoing = false,
                        onOpenLightbox = onOpenLightbox,
                        onRetryMedia = onRetryMedia,
                        onOpenDocument = onOpenDocument,
                        onPlayVoice = onPlayVoice,
                        onSeekVoice = onSeekVoice,
                        onCycleVoiceSpeed = onCycleVoiceSpeed,
                        onTranscribeVoice = onTranscribeVoice,
                        onToggleTranscript = onToggleTranscript,
                        onCopyTranscript = onCopyTranscript,
                    )
                }
            }
            if (message.readStatus == MessageReadStatus.Failed) {
                Spacer(Modifier.height(4.dp))
                Text(
                    "Failed · Tap to resend",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = rgb(palette.destructive),
                    modifier = Modifier.clickable(onClick = onRetryFailed),
                )
            }
            if (message.reactions.isNotEmpty() && !message.deleted) {
                Spacer(Modifier.height(6.dp))
                ReactionPillsRow(
                    msgId = message.msgId,
                    reactions = message.reactions,
                    onToggle = onToggleReaction,
                )
            }
            if (threadSummary != null && onOpenThread != null) {
                Spacer(Modifier.height(6.dp))
                val count = threadSummary.replies.size
                val replyWord = if (count == 1) "reply" else "replies"
                val lastClock = ThreadHelpers.messageClock(threadSummary.lastReplyTs, zone)
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = rgb(palette.card),
                    border = BorderStroke(1.dp, rgb(palette.border)),
                    modifier = Modifier
                        .clickable(role = Role.Button, onClick = onOpenThread)
                        .testTag(ThreadTags.slackThreadPill(message.msgId)),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Outlined.Forum,
                            contentDescription = null,
                            tint = linkColor,
                            modifier = Modifier.size(15.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "$count $replyWord · Last reply $lastClock ›",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = linkColor,
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ReactionPillsRow(
    msgId: String,
    reactions: List<ReactionItem>,
    onToggle: (String) -> Unit,
) {
    val palette = LocalPostboxPalette.current
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        reactions.forEach { reaction ->
            val bg = rgb(if (reaction.fromMe) palette.accent else palette.card)
            val border = rgb(if (reaction.fromMe) palette.primary else palette.border)
            val fg = rgb(if (reaction.fromMe) palette.foreground else palette.mutedForeground)
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(bg)
                    .border(1.dp, border, RoundedCornerShape(50))
                    .clickable(role = Role.Button) { onToggle(reaction.emoji) }
                    .padding(horizontal = 8.dp, vertical = 3.dp)
                    .testTag(ThreadTags.reactionPill(msgId, reaction.emoji)),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "${reaction.emoji} ${reaction.count}",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = if (reaction.fromMe) FontWeight.SemiBold else FontWeight.Medium,
                    color = fg,
                )
            }
        }
    }
}

@Composable
private fun ReadReceiptLabel(status: MessageReadStatus, mutedColor: Color, readColor: Color) {
    val (glyph, color) = when (status) {
        MessageReadStatus.Sending -> "…" to mutedColor
        MessageReadStatus.Sent -> "✓" to mutedColor
        MessageReadStatus.Delivered -> "✓✓" to mutedColor
        MessageReadStatus.Read -> "✓✓" to readColor
        MessageReadStatus.Failed -> "!" to rgb(LocalPostboxPalette.current.destructive)
        MessageReadStatus.None -> return
    }
    Text(glyph, style = MaterialTheme.typography.labelSmall, color = color, fontWeight = FontWeight.SemiBold)
}

@Composable
private fun ThreadHibernateSheetContent(chat: ChatItem, onSelect: (HibernatePreset) -> Unit) {
    val palette = LocalPostboxPalette.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 24.dp)
            .testTag(ThreadTags.HIBERNATE_SHEET),
    ) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
            Text(
                "Hibernate ${displayTitle(chat)}",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = rgb(palette.foreground),
            )
            Text(
                "Leaves the inbox until it wakes",
                style = MaterialTheme.typography.bodySmall,
                color = rgb(palette.mutedForeground),
            )
        }
        HibernatePreset.entries.forEach { preset ->
            val icon: ImageVector = when (preset) {
                HibernatePreset.LaterToday -> Icons.Outlined.Schedule
                HibernatePreset.TomorrowMorning -> Icons.Outlined.WbSunny
                HibernatePreset.NextMonday -> Icons.Outlined.Event
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(role = Role.Button) { onSelect(preset) }
                    .padding(horizontal = 20.dp, vertical = 10.dp)
                    .testTag(InboxTags.preset(preset)),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(icon, contentDescription = null, tint = rgb(palette.foreground), modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(16.dp))
                Column {
                    Text(preset.label, color = rgb(palette.foreground), style = MaterialTheme.typography.bodyLarge)
                    Text(preset.hint, color = rgb(palette.mutedForeground), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

internal fun buildLinkedAnnotatedString(text: String, linkColor: Color): AnnotatedString {
    val ranges = ThreadHelpers.extractUrlRanges(text)
    if (ranges.isEmpty()) return AnnotatedString(text)
    return buildAnnotatedString {
        var cursor = 0
        for (range in ranges) {
            if (range.first > cursor) append(text.substring(cursor, range.first))
            withStyle(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline)) {
                append(text.substring(range))
            }
            cursor = range.last + 1
        }
        if (cursor < text.length) append(text.substring(cursor))
    }
}

internal fun workspaceSubtitle(chat: ChatItem, accountLabel: String): String {
    val provider = chat.provider.displayName
    val cleanLabel = accountLabel.trim()
        .removePrefix(provider)
        .removeSuffix("Workspace")
        .trim()
    return when {
        cleanLabel.isNotEmpty() && !cleanLabel.equals(provider, ignoreCase = true) -> "$provider · $cleanLabel"
        chat.provider == ProviderKind.WhatsApp -> "$provider · ${chat.accountId.replaceFirstChar { it.uppercase() }}"
        else -> provider
    }
}

private fun isMediaPlaceholder(mediaKind: String?, body: String): Boolean {
    val trimmed = body.trim()
    if (trimmed.isEmpty()) return true
    val kind = mediaKind?.trim()?.lowercase() ?: return false
    if (trimmed.equals("Sent $kind", ignoreCase = true) || trimmed.equals("[$kind]", ignoreCase = true)) {
        return true
    }
    return kind == "voice" && (trimmed.equals("Sent audio", ignoreCase = true) || trimmed.equals("[Audio]", ignoreCase = true))
}

private fun buildTimelineEntries(
    messages: List<MessageItem>,
    nowUnix: Long,
    zone: ZoneId,
): List<TimelineEntry> {
    val entries = mutableListOf<TimelineEntry>()
    var previousDay: LocalDate? = null
    for (msg in messages) {
        val day = ThreadHelpers.dayKey(msg.ts, zone)
        if (day != null && day != previousDay) {
            val label = ThreadHelpers.daySeparatorLabel(day, nowUnix, zone)
            entries += TimelineEntry.DayHeader(label = label, key = "day:$day")
            previousDay = day
        }
        entries += TimelineEntry.MessageRow(message = msg, key = "msg:${msg.key}")
    }
    return entries
}
