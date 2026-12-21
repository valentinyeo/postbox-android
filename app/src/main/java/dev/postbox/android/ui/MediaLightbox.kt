package dev.postbox.android.ui

import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.postbox.android.data.MediaFetchResult
import dev.postbox.android.data.MediaItemDescriptor
import dev.postbox.android.ui.theme.LocalPostboxPalette
import dev.postbox.android.ui.theme.rgb
import java.io.File

object LightboxTags {
    const val OVERLAY = "media-lightbox"
    const val CLOSE = "lightbox-close"
    const val COUNTER = "lightbox-counter"
    const val FILENAME = "lightbox-filename"
    const val DOWNLOAD = "lightbox-download"
    const val SHARE = "lightbox-share"
    const val PAGER = "lightbox-pager"
    const val CAPTION = "lightbox-caption"
}

data class LightboxState(
    val items: List<MediaItemDescriptor>,
    val initialIndex: Int = 0,
    val caption: String = "",
)

@Composable
fun MediaLightbox(
    state: LightboxState,
    mediaStates: Map<String, MediaFetchResult>,
    onClose: () -> Unit,
    onRetryItem: (MediaItemDescriptor) -> Unit,
    onDownloadItem: (MediaItemDescriptor, String, String) -> Unit,
    onShareItem: (MediaItemDescriptor, String, String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPostboxPalette.current
    val items = state.items
    if (items.isEmpty()) return
    val clampedInitial = state.initialIndex.coerceIn(0, items.lastIndex)
    val pagerState = rememberPagerState(initialPage = clampedInitial, pageCount = { items.size })
    val currentItem = items[pagerState.currentPage]
    val currentState = mediaStates[currentItem.cacheKey]

    BackHandler(onBack = onClose)

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xF509090B))
            .testTag(LightboxTags.OVERLAY),
    ) {
        HorizontalPager(
            state = pagerState,
            modifier = Modifier
                .fillMaxSize()
                .testTag(LightboxTags.PAGER),
        ) { page ->
            val item = items[page]
            val fetch = mediaStates[item.cacheKey]
            LightboxPageContent(
                item = item,
                mediaState = fetch,
                onRetry = { onRetryItem(item) },
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .background(Color(0xB309090B))
                .statusBarsPadding()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onClose, modifier = Modifier.testTag(LightboxTags.CLOSE)) {
                Icon(
                    Icons.Outlined.Close,
                    contentDescription = "Close lightbox",
                    tint = Color.White,
                )
            }
            Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                Text(
                    text = currentItem.filename ?: "Attachment",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag(LightboxTags.FILENAME),
                )
                if (items.size > 1) {
                    Text(
                        text = "${pagerState.currentPage + 1} / ${items.size}",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFFD4D4D8),
                        modifier = Modifier.testTag(LightboxTags.COUNTER),
                    )
                }
            }
            val ready = currentState as? MediaFetchResult.Ready
            IconButton(
                enabled = ready != null,
                onClick = {
                    if (ready != null) {
                        onDownloadItem(currentItem, ready.path, ready.mime)
                    }
                },
                modifier = Modifier.testTag(LightboxTags.DOWNLOAD),
            ) {
                Icon(
                    Icons.Outlined.Download,
                    contentDescription = "Save to gallery",
                    tint = if (ready != null) Color.White else Color(0x66FFFFFF),
                )
            }
            IconButton(
                enabled = ready != null,
                onClick = {
                    if (ready != null) {
                        onShareItem(currentItem, ready.path, ready.mime)
                    }
                },
                modifier = Modifier.testTag(LightboxTags.SHARE),
            ) {
                Icon(
                    Icons.Outlined.Share,
                    contentDescription = "Share media",
                    tint = if (ready != null) Color.White else Color(0x66FFFFFF),
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .background(Color(0xB309090B))
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (state.caption.isNotBlank()) {
                Text(
                    text = state.caption,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth().testTag(LightboxTags.CAPTION),
                )
                Spacer(Modifier.height(8.dp))
            }
            if (items.size > 1) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    repeat(items.size) { index ->
                        val active = index == pagerState.currentPage
                        Box(
                            modifier = Modifier
                                .size(if (active) 8.dp else 6.dp)
                                .clip(CircleShape)
                                .background(
                                    if (active) Color.White else rgb(palette.mutedForeground).copy(alpha = 0.5f),
                                ),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LightboxPageContent(
    item: MediaItemDescriptor,
    mediaState: MediaFetchResult?,
    onRetry: () -> Unit,
) {
    var scale by remember(item.cacheKey) { mutableFloatStateOf(1f) }
    var offset by remember(item.cacheKey) { mutableStateOf(Offset.Zero) }

    LaunchedEffect(mediaState) {
        if (mediaState !is MediaFetchResult.Ready) {
            scale = 1f
            offset = Offset.Zero
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(item.cacheKey) {
                detectTapGestures(
                    onDoubleTap = {
                        if (scale > 1.05f) {
                            scale = 1f
                            offset = Offset.Zero
                        } else {
                            scale = 2.5f
                        }
                    },
                )
            }
            .pointerInput(item.cacheKey) {
                detectTransformGestures { _, pan, zoom, _ ->
                    val nextScale = (scale * zoom).coerceIn(1f, 4f)
                    scale = nextScale
                    if (nextScale <= 1.01f) {
                        offset = Offset.Zero
                    } else {
                        val maxX = size.width * (nextScale - 1f) / 2f
                        val maxY = size.height * (nextScale - 1f) / 2f
                        offset = Offset(
                            x = (offset.x + pan.x).coerceIn(-maxX, maxX),
                            y = (offset.y + pan.y).coerceIn(-maxY, maxY),
                        )
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        when (mediaState) {
            is MediaFetchResult.Ready -> {
                val bitmap = remember(mediaState.path) {
                    val file = File(mediaState.path)
                    if (file.isFile && item.isImage) {
                        runCatching { BitmapFactory.decodeFile(mediaState.path)?.asImageBitmap() }.getOrNull()
                    } else {
                        null
                    }
                }
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap,
                        contentDescription = item.filename ?: "Image preview",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer(
                                scaleX = scale,
                                scaleY = scale,
                                translationX = offset.x,
                                translationY = offset.y,
                            ),
                    )
                } else {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = Color(0xFF18181B),
                    ) {
                        Column(
                            modifier = Modifier.padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(56.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xFF27272A)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    Icons.Filled.PlayArrow,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(34.dp),
                                )
                            }
                            Text(
                                text = item.filename ?: "Media ready",
                                style = MaterialTheme.typography.titleMedium,
                                color = Color.White,
                            )
                            Text(
                                text = mediaState.mime,
                                style = MaterialTheme.typography.labelMedium,
                                color = Color(0xFFA1A1AA),
                            )
                        }
                    }
                }
            }
            is MediaFetchResult.Pending, null -> {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp)
                    Text("Loading media…", style = MaterialTheme.typography.bodySmall, color = Color(0xFFD4D4D8))
                }
            }
            is MediaFetchResult.Unavailable -> {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color(0xFF18181B),
                ) {
                    Column(
                        modifier = Modifier.padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            Icons.Outlined.BrokenImage,
                            contentDescription = null,
                            tint = Color(0xFFF87171),
                            modifier = Modifier.size(40.dp),
                        )
                        Text(
                            text = mediaState.message.ifBlank { "Media unavailable on Hub" },
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White,
                        )
                        Button(
                            onClick = onRetry,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color.White,
                                contentColor = Color(0xFF18181B),
                            ),
                        ) {
                            Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Retry")
                        }
                    }
                }
            }
            is MediaFetchResult.Gone -> {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color(0xFF18181B),
                ) {
                    Column(
                        modifier = Modifier.padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            Icons.Outlined.BrokenImage,
                            contentDescription = null,
                            tint = Color(0xFFA1A1AA),
                            modifier = Modifier.size(40.dp),
                        )
                        Text("Media expired (410 Gone)", style = MaterialTheme.typography.bodyMedium, color = Color.White)
                        Text(
                            "Ask the sender to share it again",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFA1A1AA),
                        )
                    }
                }
            }
        }
    }
}
