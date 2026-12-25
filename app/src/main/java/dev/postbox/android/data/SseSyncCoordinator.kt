package dev.postbox.android.data

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

enum class SyncStatus { Live, Reconnecting, Stopped }

data class SyncDecision(val resync: Boolean, val reload: Boolean, val nextCursor: String?)

object SyncReducer {
    val BACKOFF_SECONDS: List<Long> = listOf(1, 2, 4, 8, 15, 30)

    fun decide(cursor: String?, batch: SyncBatch): SyncDecision {
        val resync = batch.resetRequired || (cursor == null && batch.eventCount > 0)
        return SyncDecision(
            resync = resync,
            reload = resync || batch.eventCount > 0,
            nextCursor = batch.nextLastEventId ?: cursor,
        )
    }

    fun backoffMillis(failures: Int): Long {
        val step = (failures - 1).coerceIn(0, BACKOFF_SECONDS.lastIndex)
        return BACKOFF_SECONDS[step] * 1_000
    }

    fun isFatal(error: Throwable): Boolean {
        val kind = (error as? PostboxException)?.kind
        return kind == PostboxErrorKind.InvalidToken || kind == PostboxErrorKind.NativeUnavailable
    }
}

class SseSyncCoordinator(
    private val repository: PostboxRepository,
    private val onChanged: suspend (SyncBatch) -> Unit,
    private val onStatus: (SyncStatus) -> Unit,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val pollTimeoutMs: Long = POLL_TIMEOUT_MS,
) {
    var cursor: String? = null
        private set

    suspend fun run() {
        var failures = 0
        while (true) {
            val error = step().exceptionOrNull()
            if (error == null) {
                failures = 0
                onStatus(SyncStatus.Live)
                continue
            }
            if (SyncReducer.isFatal(error)) {
                onStatus(SyncStatus.Stopped)
                return
            }
            failures += 1
            onStatus(SyncStatus.Reconnecting)
            delay(SyncReducer.backoffMillis(failures))
        }
    }

    suspend fun step(): Result<SyncDecision> {
        val from = cursor
        val batch = withContext(io) { repository.pollEvents(from, pollTimeoutMs) }
            .getOrElse { return Result.failure(it) }
        val decision = SyncReducer.decide(from, batch)
        if (decision.resync) {
            withContext(io) { repository.resync() }.onFailure { return Result.failure(it) }
        }
        cursor = decision.nextCursor
        if (decision.reload) onChanged(batch)
        return Result.success(decision)
    }

    companion object {
        const val POLL_TIMEOUT_MS = 25_000L
    }
}
