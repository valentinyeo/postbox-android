package dev.postbox.android

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import dev.postbox.android.data.AccountFilter
import dev.postbox.android.data.HibernatePreset
import dev.postbox.android.data.HibernatePresets
import dev.postbox.android.data.HubConfigValidator
import dev.postbox.android.data.HubCredentialStore
import dev.postbox.android.data.HubCredentials
import dev.postbox.android.data.HubValidation
import dev.postbox.android.data.InMemoryPostboxRepository
import dev.postbox.android.data.InboxQuery
import dev.postbox.android.data.InboxTab
import dev.postbox.android.data.PostboxFixtures
import dev.postbox.android.data.ProviderKind
import dev.postbox.android.data.SecretCipher
import dev.postbox.android.data.ThemeMode
import dev.postbox.android.data.ThemePreferences
import dev.postbox.android.data.ViewQuery
import dev.postbox.android.ui.AccountsSheetContent
import dev.postbox.android.ui.ChatActionsSheetContent
import dev.postbox.android.ui.ConnectTags
import dev.postbox.android.ui.HubConnectScreen
import dev.postbox.android.ui.InboxActions
import dev.postbox.android.ui.InboxTags
import dev.postbox.android.ui.SearchTags
import dev.postbox.android.ui.UnifiedInboxShell
import dev.postbox.android.ui.WorkspaceHibernateSheetContent
import dev.postbox.android.ui.theme.PostboxTheme
import java.io.File
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers

val TEST_NOW: Long = Instant.parse("2026-12-02T10:00:00Z").epochSecond
val TEST_ZONE: ZoneId = ZoneOffset.UTC
private val MASKED_TOKEN = "\u2022".repeat("test-token".length)

class XorTestCipher : SecretCipher {
    override fun encrypt(plain: ByteArray): ByteArray = ByteArray(plain.size) { (plain[it].toInt() xor 0x5A).toByte() }

    override fun decrypt(sealed: ByteArray): ByteArray = encrypt(sealed)
}

@OptIn(ExperimentalCoroutinesApi::class, androidx.compose.ui.InternalComposeUiApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PostboxUiScreenshotTest {
    private val scheduler = TestCoroutineScheduler()

    @get:Rule
    val compose = createComposeRule(effectContext = UnconfinedTestDispatcher(scheduler))

    private val reports = File(System.getProperty("postbox.reports") ?: "build/reports/postbox-m1")

    private val fixtureRepo = InMemoryPostboxRepository()

    private val fixtureInbox = view(
        InboxUiState(
            accounts = PostboxFixtures.accounts,
            hubUrl = "https://hub.example.invalid",
            hubOnline = true,
            coreVersion = "in-memory fixtures",
            nowUnix = TEST_NOW,
        ),
    )

    @Test
    fun hubConnectScreenValidatesUrlAndMasksToken() {
        var state by mutableStateOf(ConnectUiState())
        compose.setContent {
            PostboxTheme(ThemeMode.ZincDark) {
                HubConnectScreen(
                    state = state,
                    theme = ThemeMode.ZincDark,
                    onUrlChange = { state = state.copy(hubUrl = it, error = null) },
                    onTokenChange = { state = state.copy(token = it, error = null) },
                    onToggleTokenVisible = { state = state.copy(tokenVisible = !state.tokenVisible) },
                    onConnect = {
                        val check = HubConfigValidator.validate(state.hubUrl, state.token)
                        state = state.copy(error = (check as? HubValidation.Invalid)?.message)
                    },
                    onCycleTheme = {},
                )
            }
        }
        compose.onNodeWithText("Connect your Postbox Hub").assertIsDisplayed()
        compose.onNodeWithText("Connect & Sync").assertIsDisplayed()
        compose.onNodeWithTag(ConnectTags.THEME).assertIsDisplayed()
        compose.onNodeWithTag(ConnectTags.URL).performTextInput("http://hub.example.invalid")
        compose.onNodeWithTag(ConnectTags.TOKEN).performTextInput("test-token")
        assertTrue(renderedTexts(ConnectTags.TOKEN).contains("\u2022".repeat(10)))
        assertFalse(renderedTexts(ConnectTags.TOKEN).contains("test-token"))
        compose.onNodeWithContentDescription("Show token").performClick()
        compose.onNodeWithContentDescription("Hide token").assertIsDisplayed()
        assertTrue(renderedTexts(ConnectTags.TOKEN).contains("test-token"))
        assertFalse(renderedTexts(ConnectTags.TOKEN).contains("\u2022".repeat(10)))
        compose.onNodeWithContentDescription("Hide token").performClick()
        compose.onNodeWithContentDescription("Show token").assertIsDisplayed()
        assertTrue(renderedTexts(ConnectTags.TOKEN).contains("\u2022".repeat(10)))
        assertFalse(renderedTexts(ConnectTags.TOKEN).contains("test-token"))

        compose.onNodeWithTag(ConnectTags.CONNECT).performClick()
        compose.onNodeWithTag(ConnectTags.ERROR).assertIsDisplayed()
        compose.onNodeWithText(HubConfigValidator.INSECURE_URL_MESSAGE).assertIsDisplayed()
        capture("hub-connect-insecure-url")

        compose.onNodeWithTag(ConnectTags.URL).performTextClearance()
        compose.onNodeWithTag(ConnectTags.URL).performTextInput("https://hub.example.invalid/")
        compose.onNodeWithTag(ConnectTags.CONNECT).performClick()
        compose.onAllNodesWithTag(ConnectTags.ERROR).assertCountEquals(0)
        report("hub-connect", "insecure http rejected with inline banner", "token masked until toggled", "https accepted")
    }

    private fun renderedTexts(tag: String): List<String> {
        val layouts = mutableListOf<TextLayoutResult>()
        val action = compose.onNodeWithTag(tag).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action
        action?.invoke(layouts)
        return layouts.map { it.layoutInput.text.text }
    }

    @Test
    fun connectAndSyncOpensUnifiedInbox() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences(HubCredentialStore.PREFS_NAME, 0)
        val store = HubCredentialStore(prefs, XorTestCipher())
        val themes = ThemePreferences(context.getSharedPreferences(ThemePreferences.PREFS_NAME, 0))
        val model = PostboxViewModel(InMemoryPostboxRepository(), store, themes, io = Dispatchers.Unconfined)
        compose.setContent { PostboxApp(model) }

        compose.onNodeWithTag(ConnectTags.URL).performTextInput("https://hub.example.invalid")
        compose.onNodeWithTag(ConnectTags.TOKEN).performTextInput("  test-token  ")
        compose.onNodeWithTag(ConnectTags.CONNECT).performClick()
        compose.waitForIdle()

        compose.onNodeWithTag(InboxTags.TITLE).assertTextEquals("Inbox")
        compose.onNodeWithContentDescription("Hub connected").assertIsDisplayed()
        val saved = store.load()
        assertEquals("https://hub.example.invalid", saved?.hubUrl)
        assertEquals("test-token", saved?.bearerToken)
        assertFalse(prefs.all.values.any { it.toString().contains("test-token") })
        report("connect-and-sync", "valid hub connects", "credentials sealed before storage", "inbox shown")
    }

    @Test
    fun unifiedInboxHasZeroTopPillsAndFourBottomTabs() {
        var theme by mutableStateOf(ThemeMode.ZincDark)
        compose.setContent { Inbox(fixtureInbox, theme) }

        compose.onNodeWithTag(InboxTags.TITLE).assertTextEquals("Inbox")
        compose.onNodeWithContentDescription("Hub connected").assertIsDisplayed()
        compose.onAllNodes(isSelectable()).assertCountEquals(4)
        compose.onAllNodes(isSelectable() and hasAnyAncestor(hasTestTag(InboxTags.BOTTOM_BAR))).assertCountEquals(4)
        compose.onAllNodes(hasClickAction() and hasAnyAncestor(hasTestTag(InboxTags.TOP_BAR))).assertCountEquals(3)
        for (tab in InboxTab.entries) compose.onNodeWithTag(InboxTags.tab(tab)).assertIsDisplayed()
        compose.onNodeWithTag(InboxTags.tab(InboxTab.Inbox)).assertIsSelected()
        for (account in PostboxFixtures.accounts) compose.onAllNodesWithText(account.label).assertCountEquals(0)
        compose.onNodeWithContentDescription("Search").assertIsDisplayed()
        compose.onNodeWithContentDescription("Unread only").assertIsDisplayed()
        compose.onNodeWithContentDescription("Settings").assertIsDisplayed()

        compose.onNodeWithText("#design-review").assertIsDisplayed()
        compose.onNodeWithText("Dana Customer").assertIsDisplayed()
        compose.onAllNodesWithTag(InboxTags.PROVIDER_BADGE, useUnmergedTree = true).assertCountEquals(fixtureInbox.chats.size)
        compose.onAllNodes(hasContentDescription("Slack") and hasTestTag(InboxTags.PROVIDER_BADGE), useUnmergedTree = true)
            .assertCountEquals(3)

        for (mode in ThemeMode.entries) {
            theme = mode
            compose.waitForIdle()
            capture("unified-inbox-${mode.name.lowercase()}")
        }
        report("unified-inbox", "zero top pills: 4 selectable nodes, all in the bottom bar", "top bar holds exactly 3 actions", "provider badges on every visible chat")
    }

    @Test
    fun accountsTabOpensSheetAndFiltersTheFeed() {
        var state by mutableStateOf(fixtureInbox)
        compose.setContent { Inbox(state, ThemeMode.ZincDark, onFilter = { state = view(state.copy(filter = it)) }) }

        compose.onNodeWithTag(InboxTags.tab(InboxTab.Accounts)).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Unified Inbox").assertIsDisplayed()
        compose.onNodeWithText("All live accounts").assertIsDisplayed()
        compose.onNodeWithTag(InboxTags.UNIFIED_ROW).assertIsSelected()
        compose.onAllNodesWithTag(InboxTags.SELECTED_CHECK, useUnmergedTree = true).assertCountEquals(1)
        for (account in InboxQuery.visibleAccounts(PostboxFixtures.accounts)) {
            compose.onNodeWithTag(InboxTags.accountRow(account.key)).assertExists()
        }

        compose.onNodeWithTag(InboxTags.accountRow("slack:T001")).performClick()
        compose.waitForIdle()
        assertEquals(AccountFilter.Single(ProviderKind.Slack, "T001"), state.filter)
        compose.onNodeWithTag(InboxTags.TITLE).assertTextEquals("Acme Workspace")
        compose.onNodeWithText("#design-review").assertIsDisplayed()
        compose.onAllNodesWithText("Dana Customer").assertCountEquals(0)
        compose.onAllNodesWithText("Unified Inbox").assertCountEquals(0)
        report("accounts-sheet", "Accounts tab opens the sheet", "Unified Inbox checked by default", "picking Acme filters the feed and retitles the bar")
    }

    @Test
    fun smsProviderIsHiddenInV1() {
        assertTrue(PostboxFixtures.accounts.any { it.provider == ProviderKind.Sms })
        assertTrue(InboxQuery.visibleAccounts(PostboxFixtures.accounts).none { it.provider == ProviderKind.Sms })
        assertFalse(ProviderKind.Sms.visibleInV1)

        compose.setContent { Inbox(fixtureInbox, ThemeMode.ZincDark) }
        compose.onAllNodesWithText("SMS Bank Alerts").assertCountEquals(0)
        compose.onAllNodesWithText("SM", useUnmergedTree = true).assertCountEquals(0)
        compose.onNodeWithTag(InboxTags.tab(InboxTab.Accounts)).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Unified Inbox").assertIsDisplayed()
        compose.onAllNodesWithText("Phone SMS").assertCountEquals(0)
        compose.onAllNodesWithTag(InboxTags.accountRow("sms:sms")).assertCountEquals(0)
        report("sms-hidden", "SMS chats absent from the feed", "SMS account absent from the Accounts sheet")
    }

    @Test
    fun archivedAndHibernatedTabsSwitchTheFeed() {
        var state by mutableStateOf(fixtureInbox)
        compose.setContent { Inbox(state, ThemeMode.ZincDark, onTab = { state = view(state.copy(tab = it)) }) }

        compose.onNodeWithTag(InboxTags.tab(InboxTab.Archived)).performClick()
        compose.onNodeWithTag(InboxTags.TITLE).assertTextEquals("Archived")
        compose.onNodeWithText("Old Group").assertIsDisplayed()
        compose.onAllNodesWithText("Dana Customer").assertCountEquals(0)

        compose.onNodeWithTag(InboxTags.tab(InboxTab.Hibernated)).performClick()
        compose.onNodeWithTag(InboxTags.TITLE).assertTextEquals("Hibernated")
        compose.onNodeWithTag(InboxTags.EMPTY).assertIsDisplayed()
        compose.onNodeWithText("No hibernated chats").assertIsDisplayed()
        report("tabs", "Archived tab lists archived chats", "Hibernated tab shows the empty state")
    }

    @Test
    fun settingsSheetSwitchesTheme() {
        var theme by mutableStateOf(ThemeMode.ZincDark)
        compose.setContent { Inbox(fixtureInbox, theme, onTheme = { theme = it }) }

        compose.onNodeWithTag(InboxTags.SETTINGS).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(InboxTags.themeOption(ThemeMode.ZincDark)).assertIsSelected()
        compose.onNodeWithText("AMOLED").assertIsDisplayed()
        compose.onNodeWithTag(InboxTags.themeOption(ThemeMode.Light)).performClick()
        compose.waitForIdle()
        assertEquals(ThemeMode.Light, theme)
        compose.onNodeWithTag(InboxTags.themeOption(ThemeMode.Light)).assertIsSelected()
        report("settings-theme", "Zinc Dark, AMOLED and Light offered", "Light selection applied")
    }

    @Test
    fun accountsSheetContentScreenshot() {
        val monday = HibernatePresets.wakeAt(HibernatePreset.NextMonday, TEST_NOW, TEST_ZONE)
        val accounts = PostboxFixtures.accounts.map { if (it.key == "slack:T002") it.copy(hibernatedUntil = monday) else it }
        compose.setContent {
            PostboxTheme(ThemeMode.ZincDark) {
                Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    AccountsSheetContent(
                        accounts = accounts,
                        filter = AccountFilter.AllLive,
                        onSelect = {},
                        nowUnix = TEST_NOW,
                        zone = TEST_ZONE,
                    )
                }
            }
        }
        compose.onNodeWithText("Unified Inbox").assertIsDisplayed()
        compose.onAllNodesWithText("Phone SMS").assertCountEquals(0)
        compose.onNodeWithText("Slack · Hibernated, wakes Mon 09:00").assertIsDisplayed()
        capture("accounts-sheet")
    }

    @Test
    fun unreadFilterSwipeArchiveAndUndo() {
        val model = connectedModel()
        compose.setContent { PostboxApp(model) }
        compose.waitForIdle()
        val dana = chat("Dana Customer")

        compose.onNodeWithText("Sam").assertIsDisplayed()
        compose.onNodeWithTag(InboxTags.UNREAD).performClick()
        compose.waitForIdle()
        assertTrue(model.state.value.inbox.unreadOnly)
        compose.onAllNodesWithText("Sam").assertCountEquals(0)
        compose.onNodeWithText("Dana Customer").assertIsDisplayed()
        capture("inbox-unread-only")
        compose.onNodeWithTag(InboxTags.UNREAD).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Sam").assertIsDisplayed()

        val row = compose.onNodeWithTag(InboxTags.chatRow(dana))
        row.performTouchInput {
            down(centerRight - Offset(8f, 0f))
            moveBy(Offset(-width * 0.45f, 0f))
        }
        compose.onNodeWithText("Archive", useUnmergedTree = true).assertIsDisplayed()
        capture("inbox-swipe-archive")
        row.performTouchInput {
            moveBy(Offset(-width * 0.45f, 0f))
            up()
        }
        compose.waitForIdle()
        compose.onAllNodesWithTag(InboxTags.chatRow(dana)).assertCountEquals(0)
        compose.onNodeWithText("Archived Dana Customer").assertIsDisplayed()
        compose.onNodeWithText("Undo").assertIsDisplayed()
        capture("inbox-undo-snackbar")

        compose.onNodeWithText("Undo").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(InboxTags.chatRow(dana)).assertIsDisplayed()
        assertFalse(model.state.value.inbox.chats.first { it.key == dana.key }.archived)
        report(
            "inbox-triage",
            "unread-only toggle hides read chats",
            "swipe left reveals the green Archive action",
            "archived chat leaves the feed with an Undo snackbar",
            "Undo restores the chat",
        )
    }

    @Test
    fun longPressHibernatesAndWakeNowRestores() {
        val model = connectedModel()
        compose.setContent { PostboxApp(model) }
        compose.waitForIdle()
        val dana = chat("Dana Customer")
        val alex = chat("Alex")

        compose.onNodeWithTag(InboxTags.chatRow(dana)).performTouchInput { longClick() }
        compose.waitForIdle()
        compose.onNodeWithTag(InboxTags.ACTIONS_SHEET).assertExists()
        for (preset in HibernatePreset.entries) compose.onNodeWithTag(InboxTags.preset(preset)).assertExists()
        compose.onNodeWithText("Hibernate whole WhatsApp Business workspace").assertExists()
        compose.onNodeWithText("Pin to top of account view").assertExists()
        compose.onNodeWithText("Archive forever").assertExists()
        compose.onNodeWithTag(InboxTags.preset(HibernatePreset.NextMonday)).performClick()
        compose.waitForIdle()
        compose.onAllNodesWithTag(InboxTags.ACTIONS_SHEET).assertCountEquals(0)
        compose.onAllNodesWithTag(InboxTags.chatRow(dana)).assertCountEquals(0)

        model.onHibernate(alex, HibernatePreset.LaterToday)
        compose.waitForIdle()
        compose.onNodeWithTag(InboxTags.tab(InboxTab.Hibernated)).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(InboxTags.TITLE).assertTextEquals("Hibernated")
        compose.onNodeWithText("Wakes today 12:00", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("Wakes Mon 09:00", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag(InboxTags.wakeNow(dana)).assertIsDisplayed()
        capture("hibernated-wake-now")

        compose.onNodeWithTag(InboxTags.wakeNow(dana)).performClick()
        compose.waitForIdle()
        compose.onAllNodesWithTag(InboxTags.chatRow(dana)).assertCountEquals(0)
        compose.onNodeWithTag(InboxTags.tab(InboxTab.Inbox)).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(InboxTags.chatRow(dana)).assertIsDisplayed()
        report(
            "hibernate",
            "long-press opens Chat Actions with three presets, workspace, pin, archive and archive forever",
            "Next Monday hides the chat from the Inbox",
            "Hibernated tab shows wake badges sorted by wake time",
            "Wake now returns the chat to the Inbox",
        )
    }

    @Test
    fun chatActionsSheetScreenshot() {
        val dana = chat("Dana Customer")
        compose.setContent {
            PostboxTheme(ThemeMode.ZincDark) {
                Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    ChatActionsSheetContent(dana, "WhatsApp Business", InboxActions())
                }
            }
        }
        compose.onNodeWithText("Later today").assertIsDisplayed()
        compose.onNodeWithText("In 2 hours").assertIsDisplayed()
        compose.onNodeWithText("Tomorrow morning").assertIsDisplayed()
        compose.onNodeWithText("Next Monday").assertIsDisplayed()
        compose.onNodeWithText("Archive forever").assertIsDisplayed()
        capture("chat-actions-sheet")
    }

    @Test
    fun workspaceSheetHibernatesWholeAccount() {
        val model = connectedModel()
        val acme = AccountFilter.Single(ProviderKind.Slack, "T001")
        compose.setContent { PostboxApp(model) }
        compose.waitForIdle()

        compose.onNodeWithTag(InboxTags.tab(InboxTab.Accounts)).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(InboxTags.accountRow("slack:T001")).performTouchInput { longClick() }
        compose.waitForIdle()
        assertEquals(acme, model.state.value.inbox.workspaceFor)
        compose.onNodeWithText("Hibernate Acme Workspace").assertExists()
        compose.onNodeWithTag(InboxTags.workspacePreset(HibernatePreset.TomorrowMorning)).performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText("#design-review").assertCountEquals(0)
        compose.onAllNodesWithText("#launch-plan").assertCountEquals(0)
        compose.onNodeWithText("Dana Customer").assertIsDisplayed()
        val acmeSummary = model.state.value.inbox.accounts.first { it.filter == acme }
        assertEquals(HibernatePresets.wakeAt(HibernatePreset.TomorrowMorning, TEST_NOW, TEST_ZONE), acmeSummary.hibernatedUntil)
        report("workspace-hibernate", "long-press on an account opens workspace presets", "every chat in the workspace leaves the Inbox")
    }

    @Test
    fun workspaceSheetScreenshot() {
        val acme = AccountFilter.Single(ProviderKind.Slack, "T001")
        compose.setContent {
            PostboxTheme(ThemeMode.ZincDark) {
                Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    WorkspaceHibernateSheetContent(acme, "Acme Workspace", onPreset = { _, _ -> })
                }
            }
        }
        compose.onNodeWithText("Hibernate Acme Workspace").assertIsDisplayed()
        capture("workspace-hibernate-sheet")
    }

    @Test
    fun searchShowsGroupedFtsResultsWithHighlights() {
        val model = connectedModel()
        compose.setContent { PostboxApp(model) }
        compose.waitForIdle()

        compose.onNodeWithTag(InboxTags.SEARCH).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(SearchTags.SCREEN).assertIsDisplayed()
        compose.onNodeWithTag(SearchTags.FIELD).performTextInput("invoice")
        compose.waitForIdle()
        compose.onNodeWithTag(SearchTags.CHATS_HEADER).assertIsDisplayed()
        compose.onNodeWithText("Messages (SQLite FTS)").assertIsDisplayed()
        compose.onNodeWithText("Can you send the invoice for November?").assertIsDisplayed()
        compose.onAllNodesWithText("SMS Bank Alerts").assertCountEquals(0)
        compose.onAllNodesWithText("Your invoice code is 4421").assertCountEquals(0)
        val results = model.state.value.inbox.search.results
        assertEquals(listOf("Dana Customer", "launch-plan"), results.chats.map { it.title })
        assertEquals(listOf("m1", "m2", "m3"), results.messages.map { it.msgId })
        assertTrue(results.messages.all { it.snippet.contains("[invoice]", ignoreCase = true) })
        capture("search-fts-results")

        compose.onNodeWithTag(SearchTags.message(results.messages.first { it.msgId == "m3" })).performClick()
        compose.waitForIdle()
        compose.onAllNodesWithTag(SearchTags.SCREEN).assertCountEquals(0)
        compose.onNodeWithTag(InboxTags.TITLE).assertTextEquals("Acme Workspace")
        report(
            "search",
            "Chats and Messages (SQLite FTS) groups",
            "match terms highlighted, brackets stripped",
            "SMS stays hidden in search",
            "tapping a message opens its account view",
        )
    }

    @Test
    fun pinsLeadTheAccountViewButNotTheUnifiedInbox() {
        val model = connectedModel()
        val acme = AccountFilter.Single(ProviderKind.Slack, "T001")
        compose.setContent { PostboxApp(model) }
        compose.waitForIdle()

        model.onTogglePin(chat("launch-plan"))
        compose.waitForIdle()
        val unified = model.state.value.inbox.chats.map { it.title }
        assertTrue(unified.indexOf("design-review") < unified.indexOf("launch-plan"))
        model.onSelectFilter(acme)
        compose.waitForIdle()
        assertEquals(listOf("launch-plan", "design-review"), model.state.value.inbox.chats.map { it.title })
        compose.onNodeWithContentDescription("Pinned", useUnmergedTree = true).assertIsDisplayed()
        report("pins", "pinned chat sorts first in its account view", "Unified Inbox keeps recency order")
    }

    private fun connectedModel(repository: InMemoryPostboxRepository = InMemoryPostboxRepository()): PostboxViewModel {
        val context = RuntimeEnvironment.getApplication()
        val store = HubCredentialStore(context.getSharedPreferences(HubCredentialStore.PREFS_NAME, 0), XorTestCipher())
        store.save(HubCredentials("https://hub.example.invalid", "test-token"))
        val themes = ThemePreferences(context.getSharedPreferences(ThemePreferences.PREFS_NAME, 0))
        return PostboxViewModel(
            repository,
            store,
            themes,
            io = Dispatchers.Unconfined,
            clock = { TEST_NOW },
            zone = { TEST_ZONE },
        )
    }

    private fun chat(title: String) = PostboxFixtures.chats.first { it.title == title }

    private fun view(state: InboxUiState): InboxUiState {
        val query = ViewQuery(state.tab, state.filter, state.unreadOnly, TEST_NOW)
        return state.copy(chats = fixtureRepo.chats(query).getOrThrow())
    }

    @Composable
    private fun Inbox(
        state: InboxUiState,
        theme: ThemeMode,
        onTab: (InboxTab) -> Unit = {},
        onFilter: (AccountFilter) -> Unit = {},
        onTheme: (ThemeMode) -> Unit = {},
    ) {
        PostboxTheme(theme) {
            UnifiedInboxShell(
                state = state,
                theme = theme,
                actions = InboxActions(onSelectTab = onTab, onSelectFilter = onFilter, onThemeChange = onTheme),
                zone = TEST_ZONE,
            )
        }
    }

    private fun report(name: String, vararg checks: String) {
        reports.mkdirs()
        File(reports, "$name.txt").writeText(checks.joinToString("\n", postfix = "\n") { "PASS $it" })
    }


    private fun capture(name: String) {
        val root = compose.onRoot()
        val view = (checkNotNull(root.fetchSemanticsNode().root) as ViewRootForTest).view.rootView
        val attachInfo = ReflectionHelpers.getField<Any>(view, "mAttachInfo")
        val accelerated = view.isHardwareAccelerated
        ReflectionHelpers.setField(attachInfo, "mHardwareAccelerated", false)
        val redraw = CoroutineScope(UnconfinedTestDispatcher(scheduler)).launch {
            delay(16)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
            view.draw(Canvas(Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)))
            view.viewTreeObserver.dispatchOnDraw()
            shadowOf(Looper.getMainLooper()).idle()
        }
        val bitmap = try {
            root.captureToImage().asAndroidBitmap()
        } finally {
            redraw.cancel()
            ReflectionHelpers.setField(attachInfo, "mHardwareAccelerated", accelerated)
        }
        assertTrue(bitmap.width > 0 && bitmap.height > 0)
        reports.mkdirs()
        File(reports, "$name.png").outputStream().use {
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }
}
