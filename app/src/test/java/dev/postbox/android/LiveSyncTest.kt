package dev.postbox.android

import dev.postbox.android.data.AvatarCacheManager
import dev.postbox.android.data.AvatarState
import dev.postbox.android.data.ChatItem
import dev.postbox.android.data.HibernatePreset
import dev.postbox.android.data.HibernatePresets
import dev.postbox.android.data.InMemoryPostboxRepository
import dev.postbox.android.data.PostboxErrorKind
import dev.postbox.android.data.PostboxException
import dev.postbox.android.data.PostboxFixtures
import dev.postbox.android.data.PostboxRepository
import dev.postbox.android.data.ProviderKind
import dev.postbox.android.data.SseSyncCoordinator
import dev.postbox.android.data.SyncBatch
import dev.postbox.android.data.SyncReducer
import dev.postbox.android.data.SyncStatus
import dev.postbox.android.data.SyncSummary
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LiveSyncTest {
    private val wednesday = Instant.parse("2026-12-02T10:00:00Z").epochSecond
    private val utc = ZoneId.of("UTC")

    @Test
    fun presetsMatchTheSheetLabels() {
        assertEquals(wednesday + 2 * 3600, HibernatePresets.wakeAt(HibernatePreset.LaterToday, wednesday, utc))
        assertEquals(epoch("2026-12-03T09:00:00Z"), HibernatePresets.wakeAt(HibernatePreset.TomorrowMorning, wednesday, utc))
        assertEquals(epoch("2026-12-07T09:00:00Z"), HibernatePresets.wakeAt(HibernatePreset.NextMonday, wednesday, utc))
    }

    @Test
    fun nextMondayOnAMondayIsAWeekLater() {
        val monday = epoch("2026-12-07T08:00:00Z")
        assertEquals(epoch("2026-12-14T09:00:00Z"), HibernatePresets.wakeAt(HibernatePreset.NextMonday, monday, utc))
    }

    @Test
    fun presetsUseTheLocalZone() {
        val berlin = ZoneId.of("Europe/Berlin")
        val lateEvening = epoch("2026-12-02T23:30:00Z")
        assertEquals(epoch("2026-12-04T08:00:00Z"), HibernatePresets.wakeAt(HibernatePreset.TomorrowMorning, lateEvening, berlin))
    }

    @Test
    fun wakeLabelsReadLikeTheBadge() {
        val label = { at: String -> HibernatePresets.wakeLabel(epoch(at), wednesday, utc, Locale.US) }
        assertEquals("Wakes today 12:00", label("2026-12-02T12:00:00Z"))
        assertEquals("Wakes tomorrow 09:00", label("2026-12-03T09:00:00Z"))
        assertEquals("Wakes Fri 09:00", label("2026-12-04T09:00:00Z"))
        assertEquals("Wakes 15 Dec 09:00", label("2026-12-15T09:00:00Z"))
    }

    @Test
    fun reducerResyncsOnResetAndOnTheFirstEventsWithoutACursor() {
        val events = SyncBatch("9", resetRequired = false, eventCount = 2, changedChatIds = listOf("a"))
        assertEquals(true, SyncReducer.decide(null, events).resync)
        assertEquals(false, SyncReducer.decide("7", events).resync)
        assertEquals("9", SyncReducer.decide("7", events).nextCursor)

        val reset = SyncBatch("12", resetRequired = true, eventCount = 1, changedChatIds = emptyList())
        val decision = SyncReducer.decide("7", reset)
        assertTrue(decision.resync && decision.reload)
        assertEquals("12", decision.nextCursor)

        val quiet = SyncBatch(null, resetRequired = false, eventCount = 0, changedChatIds = emptyList())
        assertFalse(SyncReducer.decide("7", quiet).reload)
        assertEquals("7", SyncReducer.decide("7", quiet).nextCursor)
    }

    @Test
    fun backoffClimbsTheLadderAndCapsAtThirtySeconds() {
        val ladder = (1..8).map { SyncReducer.backoffMillis(it) / 1_000 }
        assertEquals(listOf(1L, 2L, 4L, 8L, 15L, 30L, 30L, 30L), ladder)
        assertTrue(SyncReducer.isFatal(PostboxException(PostboxErrorKind.InvalidToken, "nope")))
        assertFalse(SyncReducer.isFatal(PostboxException(PostboxErrorKind.Hub, "offline")))
    }

    @Test
    fun cursorOnlyAdvancesAfterASuccessfulResync() = runTest {
        val hub = ScriptedHub()
        val changes = mutableListOf<SyncBatch>()
        val coordinator = SseSyncCoordinator(hub, { changes += it }, {}, UnconfinedTestDispatcher(testScheduler))

        hub.polls += Result.success(SyncBatch("7", false, 2, listOf("c1")))
        assertTrue(coordinator.step().getOrThrow().resync)
        assertEquals("7", coordinator.cursor)
        assertEquals(1, hub.resyncs)

        hub.polls += Result.success(SyncBatch("9", false, 1, listOf("c2")))
        assertFalse(coordinator.step().getOrThrow().resync)
        assertEquals("9", coordinator.cursor)
        assertEquals(listOf(null, "7"), hub.cursorsSent)

        hub.polls += Result.success(SyncBatch("40", true, 1, emptyList()))
        hub.resyncResult = Result.failure(PostboxException(PostboxErrorKind.Hub, "offline"))
        assertTrue(coordinator.step().isFailure)
        assertEquals("9", coordinator.cursor)

        hub.polls += Result.success(SyncBatch("40", true, 1, emptyList()))
        hub.resyncResult = Result.success(SyncSummary("https://hub.example.invalid", 1, 1))
        assertTrue(coordinator.step().isSuccess)
        assertEquals("40", coordinator.cursor)
        assertEquals(listOf(null, "7", "9", "9"), hub.cursorsSent)
        assertEquals(3, changes.size)
    }

    @Test
    fun runBacksOffOnHubErrorsAndStopsOnARejectedToken() = runTest {
        val hub = ScriptedHub()
        val statuses = mutableListOf<SyncStatus>()
        val coordinator = SseSyncCoordinator(hub, {}, { statuses += it }, UnconfinedTestDispatcher(testScheduler))
        hub.polls += Result.failure(PostboxException(PostboxErrorKind.Hub, "offline"))
        hub.polls += Result.failure(PostboxException(PostboxErrorKind.Hub, "offline"))
        hub.polls += Result.success(SyncBatch("3", false, 0, emptyList()))
        hub.polls += Result.failure(PostboxException(PostboxErrorKind.InvalidToken, "revoked"))

        coordinator.run()

        assertEquals(
            listOf(SyncStatus.Reconnecting, SyncStatus.Reconnecting, SyncStatus.Live, SyncStatus.Stopped),
            statuses,
        )
        assertEquals(3_000L, currentTime)
        assertEquals("3", coordinator.cursor)
    }

    @Test
    fun pendingAvatarsRetryUntilReady() = runTest {
        val calls = AtomicInteger()
        val repository = object : PostboxRepository by InMemoryPostboxRepository() {
            override fun fetchAvatar(chat: ChatItem): Result<AvatarState> = Result.success(
                if (calls.incrementAndGet() < 3) AvatarState.Pending else AvatarState.Ready(byteArrayOf(7)),
            )
        }
        val slack = PostboxFixtures.chats.first { it.title == "design-review" }
        val manager = AvatarCacheManager(repository, backgroundScope, StandardTestDispatcher(testScheduler), listOf(1_000, 2_000))

        manager.request(listOf(slack, slack))
        advanceUntilIdle()

        assertEquals(3, calls.get())
        assertEquals(3_000L, currentTime)
        assertEquals(listOf<Byte>(7), manager.avatars.value[slack.key]?.toList())
    }

    @Test
    fun missingAvatarIsNotRequestedAgain() = runTest {
        val calls = AtomicInteger()
        val repository = object : PostboxRepository by InMemoryPostboxRepository() {
            override fun fetchAvatar(chat: ChatItem): Result<AvatarState> {
                calls.incrementAndGet()
                return Result.success(AvatarState.Missing)
            }
        }
        val chat = PostboxFixtures.chats.first()
        val manager = AvatarCacheManager(repository, backgroundScope, StandardTestDispatcher(testScheduler))
        manager.request(listOf(chat))
        advanceUntilIdle()
        manager.request(listOf(chat))
        advanceUntilIdle()
        assertEquals(1, calls.get())
        assertNull(manager.avatars.value[chat.key])
    }

    @Test
    fun blockedWhatsAppFetchesNeverStallFastProviders() = runBlocking {
        val gate = CountDownLatch(1)
        val repository = object : PostboxRepository by InMemoryPostboxRepository() {
            override fun fetchAvatar(chat: ChatItem): Result<AvatarState> {
                if (chat.provider == ProviderKind.WhatsApp) gate.await(10, TimeUnit.SECONDS)
                return Result.success(AvatarState.Ready(byteArrayOf(1)))
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val manager = AvatarCacheManager(repository, scope, Dispatchers.IO)
        val template = PostboxFixtures.chats.first { it.provider == ProviderKind.WhatsApp }
        val whatsApp = (1..AvatarCacheManager.FAST_LANE_WIDTH + 2).map { template.copy(chatId = "wa:$it") }
        val fast = PostboxFixtures.chats.filter { it.provider != ProviderKind.WhatsApp && it.provider.visibleInV1 }

        manager.request(whatsApp + fast)
        withTimeout(5_000) { manager.avatars.first { loaded -> fast.all { it.key in loaded } } }
        assertTrue(whatsApp.none { it.key in manager.avatars.value })

        gate.countDown()
        withTimeout(5_000) { manager.avatars.first { loaded -> whatsApp.all { it.key in loaded } } }
        scope.cancel()
    }

    private fun epoch(at: String): Long = Instant.parse(at).epochSecond

    private class ScriptedHub : PostboxRepository by InMemoryPostboxRepository() {
        val polls = ArrayDeque<Result<SyncBatch>>()
        val cursorsSent = mutableListOf<String?>()
        var resyncResult: Result<SyncSummary> = Result.success(SyncSummary("https://hub.example.invalid", 1, 1))
        var resyncs = 0

        override fun pollEvents(lastEventId: String?, timeoutMs: Long): Result<SyncBatch> {
            cursorsSent += lastEventId
            return polls.removeFirstOrNull() ?: Result.failure(PostboxException(PostboxErrorKind.InvalidToken, "done"))
        }

        override fun resync(): Result<SyncSummary> {
            resyncs += 1
            return resyncResult
        }
    }
}
