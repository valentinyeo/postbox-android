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
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import dev.postbox.android.data.AccountFilter
import dev.postbox.android.data.HubConfigValidator
import dev.postbox.android.data.HubCredentialStore
import dev.postbox.android.data.HubValidation
import dev.postbox.android.data.InMemoryPostboxRepository
import dev.postbox.android.data.InboxQuery
import dev.postbox.android.data.InboxTab
import dev.postbox.android.data.PostboxFixtures
import dev.postbox.android.data.ProviderKind
import dev.postbox.android.data.SecretCipher
import dev.postbox.android.data.ThemeMode
import dev.postbox.android.data.ThemePreferences
import dev.postbox.android.ui.AccountsSheetContent
import dev.postbox.android.ui.ConnectTags
import dev.postbox.android.ui.HubConnectScreen
import dev.postbox.android.ui.InboxTags
import dev.postbox.android.ui.UnifiedInboxShell
import dev.postbox.android.ui.theme.PostboxTheme
import java.io.File
import java.time.Duration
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

    private val fixtureInbox = InboxUiState(
        chats = PostboxFixtures.chats,
        accounts = PostboxFixtures.accounts,
        hubUrl = "https://hub.example.invalid",
        hubOnline = true,
        coreVersion = "in-memory fixtures",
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
        val visible = InboxQuery.visibleChats(PostboxFixtures.chats, AccountFilter.AllLive, InboxTab.Inbox, false, "")
        compose.onAllNodesWithTag(InboxTags.PROVIDER_BADGE, useUnmergedTree = true).assertCountEquals(visible.size)
        compose.onAllNodes(hasContentDescription("Slack") and hasTestTag(InboxTags.PROVIDER_BADGE), useUnmergedTree = true)
            .assertCountEquals(2)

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
        compose.setContent { Inbox(state, ThemeMode.ZincDark, onFilter = { state = state.copy(filter = it) }) }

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
        compose.setContent { Inbox(state, ThemeMode.ZincDark, onTab = { state = state.copy(tab = it) }) }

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
        compose.setContent {
            PostboxTheme(ThemeMode.ZincDark) {
                Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    AccountsSheetContent(PostboxFixtures.accounts, AccountFilter.AllLive, onSelect = {})
                }
            }
        }
        compose.onNodeWithText("Unified Inbox").assertIsDisplayed()
        compose.onAllNodesWithText("Phone SMS").assertCountEquals(0)
        capture("accounts-sheet")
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
                onSelectTab = onTab,
                onSelectFilter = onFilter,
                onToggleUnreadOnly = {},
                onQueryChange = {},
                onThemeChange = onTheme,
                onToggleArchive = {},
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
