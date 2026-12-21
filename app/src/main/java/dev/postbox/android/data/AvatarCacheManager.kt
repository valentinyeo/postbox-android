package dev.postbox.android.data

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

class AvatarCacheManager(
    private val repository: PostboxRepository,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val pendingRetryMs: List<Long> = PENDING_RETRY_MS,
) {
    private val fastLane = Semaphore(FAST_LANE_WIDTH)
    private val whatsAppLane = Semaphore(WHATSAPP_LANE_WIDTH)
    private val requested: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val images = MutableStateFlow<Map<String, ByteArray>>(emptyMap())

    val avatars: StateFlow<Map<String, ByteArray>> = images.asStateFlow()

    fun preload(chats: List<ChatItem>) {
        val known = images.value
        val found = chats.filter { it.key !in known }.mapNotNull { chat ->
            repository.cachedAvatar(chat).getOrNull()?.let { chat.key to it }
        }
        if (found.isNotEmpty()) images.update { it + found }
    }

    fun request(chats: List<ChatItem>) {
        for (chat in chats) {
            if (chat.key in images.value || !requested.add(chat.key)) continue
            val lane = if (chat.provider == ProviderKind.WhatsApp) whatsAppLane else fastLane
            scope.launch(io) { fetch(chat, lane) }
        }
    }

    private suspend fun fetch(chat: ChatItem, lane: Semaphore) {
        for (attempt in 0..pendingRetryMs.size) {
            val state = lane.withPermit { repository.fetchAvatar(chat) }.getOrElse {
                requested.remove(chat.key)
                return
            }
            when (state) {
                is AvatarState.Ready -> {
                    images.update { it + (chat.key to state.bytes) }
                    return
                }
                AvatarState.Missing -> return
                AvatarState.Pending -> pendingRetryMs.getOrNull(attempt)?.let { delay(it) }
            }
        }
    }

    companion object {
        const val FAST_LANE_WIDTH = 4
        const val WHATSAPP_LANE_WIDTH = 2
        val PENDING_RETRY_MS: List<Long> = listOf(1_500, 3_000, 6_000, 12_000)
    }
}
