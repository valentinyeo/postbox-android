package dev.postbox.android

import android.os.Looper
import dev.postbox.android.data.AccountFilter
import dev.postbox.android.data.ChatItem
import dev.postbox.android.data.HibernatePreset
import dev.postbox.android.data.HubCredentialStore
import dev.postbox.android.data.HubCredentials
import dev.postbox.android.data.InMemoryPostboxRepository
import dev.postbox.android.data.InboxTab
import dev.postbox.android.data.MAX_PINS
import dev.postbox.android.data.PostboxFixtures
import dev.postbox.android.data.ProviderKind
import dev.postbox.android.data.SearchResults
import dev.postbox.android.data.ThemePreferences
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class InboxTriageViewModelTest {
    private var now = TEST_NOW
    private val acme = AccountFilter.Single(ProviderKind.Slack, "T001")

    private val inbox: InboxUiState get() = model.state.value.inbox

    private lateinit var model: PostboxViewModel

    @Test
    fun startsConnectedOnTheUnifiedInboxWithoutSmsOrArchivedChats() {
        start()
        assertTrue(model.state.value.connected)
        assertTrue(inbox.hubOnline)
        assertEquals(
            listOf("Dana Customer", "design-review", "Alex", "Family", "Sam", "Jordan", "launch-plan"),
            titles(),
        )
        assertTrue(inbox.accounts.none { it.provider == ProviderKind.Sms })
        assertEquals("Inbox", inbox.title())
    }

    @Test
    fun swipeArchiveIsOptimisticAndUndoRestoresTheChat() {
        start()
        val dana = fixture("Dana Customer")
        model.onSwipeArchive(dana)
        assertFalse("Dana Customer" in titles())
        val undo = checkNotNull(inbox.undo)
        assertEquals(dana.key, undo.chat.key)

        model.onSelectTab(InboxTab.Archived)
        idle()
        assertTrue("Dana Customer" in titles())
        model.onSelectTab(InboxTab.Inbox)
        idle()

        model.onUndoArchive(undo)
        idle()
        assertNull(inbox.undo)
        assertEquals("Dana Customer", titles().first())
    }

    @Test
    fun undoShownClearsOnlyTheMatchingSnackbar() {
        start()
        model.onSwipeArchive(fixture("Dana Customer"))
        val first = checkNotNull(inbox.undo)
        model.onSwipeArchive(fixture("Alex"))
        model.onUndoShown(first)
        assertEquals("Alex", inbox.undo?.chat?.title)
    }

    @Test
    fun unreadOnlyKeepsOnlyUnreadChats() {
        start()
        model.onToggleUnreadOnly()
        idle()
        assertEquals(listOf("Dana Customer", "design-review", "Alex", "Family"), titles())
        assertTrue(inbox.chats.all { it.unreadCount > 0 })
        model.onToggleUnreadOnly()
        idle()
        assertTrue("Sam" in titles())
    }

    @Test
    fun hibernatePresetMovesTheChatAndWakeNowBringsItBack() {
        start()
        model.onOpenActions(fixture("Dana Customer"))
        assertEquals("Dana Customer", inbox.actionsFor?.title)
        model.onHibernate(fixture("Dana Customer"), HibernatePreset.NextMonday)
        idle()
        assertNull(inbox.actionsFor)
        assertFalse("Dana Customer" in titles())

        model.onSelectTab(InboxTab.Hibernated)
        idle()
        val sleeping = inbox.chats.single()
        assertEquals(Instant.parse("2026-12-07T09:00:00Z").epochSecond, sleeping.hibernatedUntil)
        assertFalse(sleeping.hibernatedByWorkspace)

        model.onWakeNow(sleeping)
        idle()
        assertTrue(inbox.chats.isEmpty())
        model.onSelectTab(InboxTab.Inbox)
        idle()
        assertTrue("Dana Customer" in titles())
    }

    @Test
    fun hibernatedTabSortsBySoonestWake() {
        start()
        model.onHibernate(fixture("Dana Customer"), HibernatePreset.NextMonday)
        model.onHibernate(fixture("Sam"), HibernatePreset.TomorrowMorning)
        model.onHibernate(fixture("Alex"), HibernatePreset.LaterToday)
        idle()
        model.onSelectTab(InboxTab.Hibernated)
        idle()
        assertEquals(listOf("Alex", "Sam", "Dana Customer"), titles())
    }

    @Test
    fun expiredHibernationReturnsOnTheScheduledReload() {
        start()
        model.onHibernate(fixture("Alex"), HibernatePreset.LaterToday)
        idle()
        assertFalse("Alex" in titles())

        now += Duration.ofHours(2).seconds + 1
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofHours(2).plusSeconds(1))
        assertTrue("Alex" in titles())
    }

    @Test
    fun workspaceHibernationHidesTheAccountAndMarksItsSummary() {
        start()
        model.onOpenWorkspace(acme)
        assertEquals(acme, inbox.workspaceFor)
        model.onHibernateWorkspace(acme, HibernatePreset.TomorrowMorning)
        idle()
        assertNull(inbox.workspaceFor)
        assertFalse("design-review" in titles())
        assertFalse("launch-plan" in titles())
        val summary = inbox.accounts.first { it.filter == acme }
        assertEquals(Instant.parse("2026-12-03T09:00:00Z").epochSecond, summary.hibernatedUntil)
        assertEquals(0, summary.unreadCount)

        model.onSelectTab(InboxTab.Hibernated)
        idle()
        assertEquals(setOf("design-review", "launch-plan"), titles().toSet())
        assertTrue(inbox.chats.all { it.hibernatedByWorkspace })

        model.onWakeNow(inbox.chats.first())
        idle()
        assertTrue(inbox.chats.isEmpty())
    }

    @Test
    fun pinsSortFirstInTheAccountViewOnly() {
        start()
        model.onTogglePin(fixture("launch-plan"))
        idle()
        assertTrue(titles().indexOf("design-review") < titles().indexOf("launch-plan"))
        model.onSelectFilter(acme)
        idle()
        assertEquals("Acme Workspace", inbox.title())
        assertEquals(listOf("launch-plan", "design-review"), titles())
    }

    @Test
    fun seventeenthPinShowsTheLimitNotice() {
        val chats = (1..MAX_PINS + 1).map { index ->
            fixture("Alex").copy(chatId = "telegram:$index", title = "Chat $index")
        }
        start(InMemoryPostboxRepository(chats = chats))
        chats.take(MAX_PINS).forEach { model.onTogglePin(it) }
        idle()
        assertNull(inbox.notice)
        model.onTogglePin(chats.last())
        idle()
        assertEquals("You can pin up to 16 chats. Unpin one first.", inbox.notice?.message)
        model.onNoticeShown(checkNotNull(inbox.notice))
        assertNull(inbox.notice)
    }

    @Test
    fun archiveForeverShowsInArchivedAndUnarchiveClearsIt() {
        start()
        model.onArchiveForever(fixture("Dana Customer"))
        idle()
        assertFalse("Dana Customer" in titles())
        model.onSelectTab(InboxTab.Archived)
        idle()
        val archived = inbox.chats.first { it.title == "Dana Customer" }
        assertTrue(archived.archivedForever)
        assertFalse(inbox.chats.first { it.title == "Old Group" }.archivedForever)

        model.onUnarchive(archived)
        idle()
        assertFalse("Dana Customer" in titles())
        model.onSelectTab(InboxTab.Inbox)
        idle()
        assertFalse(inbox.chats.first { it.title == "Dana Customer" }.archivedForever)
    }

    @Test
    fun searchGroupsChatsAndMessagesAndOpensTheAccount() {
        start()
        model.onOpenSearch()
        assertTrue(inbox.search.open)
        model.onSearchQueryChange("invoice")
        idle()
        val results = inbox.search.results
        assertEquals(listOf("Dana Customer", "launch-plan"), results.chats.map { it.title })
        assertEquals(listOf("m1", "m2", "m3"), results.messages.map { it.msgId })
        assertEquals("Can you send the [invoice] for November?", results.messages.first().snippet)

        model.onSearchQueryChange("  ")
        assertEquals(SearchResults.NONE, inbox.search.results)

        model.onSearchResult(acme)
        idle()
        assertFalse(inbox.search.open)
        assertEquals(acme, inbox.filter)
        assertEquals(listOf("design-review", "launch-plan"), titles())
    }

    @Test
    fun draftsPersistPerChatAndClearWhenEmptied() {
        val repository = InMemoryPostboxRepository()
        start(repository)
        val dana = fixture("Dana Customer")
        val sam = fixture("Sam")
        model.onDraftChange(dana, "Invoice is on the way")
        model.onDraftChange(dana, "Invoice is on the way, sorry for the delay")
        idle()
        assertEquals("Invoice is on the way, sorry for the delay", repository.loadDraft(dana).getOrThrow())
        assertEquals("", repository.loadDraft(sam).getOrThrow())

        start(repository)
        assertEquals("Invoice is on the way, sorry for the delay", runBlocking { model.loadDraft(dana) })

        model.onDraftChange(dana, "")
        idle()
        assertEquals("", runBlocking { model.loadDraft(dana) })
    }

    private fun start(repository: InMemoryPostboxRepository = InMemoryPostboxRepository()) {
        val context = RuntimeEnvironment.getApplication()
        val store = HubCredentialStore(context.getSharedPreferences(HubCredentialStore.PREFS_NAME, 0), XorTestCipher())
        store.save(HubCredentials("https://hub.example.invalid", "test-token"))
        val themes = ThemePreferences(context.getSharedPreferences(ThemePreferences.PREFS_NAME, 0))
        model = PostboxViewModel(
            repository,
            store,
            themes,
            io = Dispatchers.Unconfined,
            clock = { now },
            zone = { TEST_ZONE },
        )
        idle()
    }

    private fun titles(): List<String> = inbox.chats.map { it.title }

    private fun fixture(title: String): ChatItem = PostboxFixtures.chats.first { it.title == title }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
}
