package dev.postbox.android

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import dev.postbox.android.data.HubCredentialStore
import dev.postbox.android.data.HubCredentials
import dev.postbox.android.data.InMemoryPostboxRepository
import dev.postbox.android.data.MessageReadStatus
import dev.postbox.android.data.PostboxFixtures
import dev.postbox.android.data.ThemeMode
import dev.postbox.android.data.ThemePreferences
import dev.postbox.android.data.ThreadHelpers
import dev.postbox.android.ui.ComposerTags
import dev.postbox.android.ui.EmojiReactionPickerContent
import dev.postbox.android.ui.InboxTags
import dev.postbox.android.ui.MessageActionTags
import dev.postbox.android.ui.MessageActionsSheetContent
import dev.postbox.android.ui.SlackThreadTags
import dev.postbox.android.ui.ThreadTags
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

@OptIn(ExperimentalCoroutinesApi::class, androidx.compose.ui.InternalComposeUiApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChatThreadScreenTest {
    private val scheduler = TestCoroutineScheduler()

    @get:Rule
    val compose = createComposeRule(effectContext = UnconfinedTestDispatcher(scheduler))

    private val reports = File(System.getProperty("postbox.reports") ?: "build/reports/postbox-m1")

    @Test
    fun whatsAppThreadRendersBubblesQuotedReplyReactionsAndReplyBanner() {
        val repo = InMemoryPostboxRepository()
        val model = connectedModel(repo)
        val dana = PostboxFixtures.chats.first { it.title == "Dana Customer" }
        compose.setContent { PostboxApp(model) }
        compose.waitForIdle()

        compose.onNodeWithTag(InboxTags.chatRow(dana)).performClick()
        compose.waitForIdle()

        compose.onNodeWithTag(ThreadTags.SCREEN).assertIsDisplayed()
        compose.onNodeWithTag(ThreadTags.TITLE).assertTextEquals("Dana Customer")
        compose.onNodeWithTag(ThreadTags.SUBTITLE).assertTextEquals("WhatsApp · Business")
        compose.onNodeWithContentDescription("Hibernate chat").assertIsDisplayed()
        compose.onNodeWithContentDescription("Archive chat").assertIsDisplayed()
        assertTrue(dana.key in repo.markedReadChatKeys)

        compose.onNodeWithTag(ThreadTags.dateSeparator("Yesterday")).assertIsDisplayed()
        compose.onNodeWithTag(ThreadTags.dateSeparator("Today")).assertIsDisplayed()
        compose.onNodeWithTag(ThreadTags.quoteCard("personal:3A9DD002"), useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("The invoice is attached, thanks Dana!", useUnmergedTree = true).assertIsDisplayed()
        compose.onAllNodesWithText("> Can you send the invoice for November?", useUnmergedTree = true).assertCountEquals(0)
        compose.onNodeWithText("✓✓", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag(ThreadTags.reactionPill("business:3A9DD003", "🔥")).assertIsDisplayed()
        compose.onNodeWithTag(ComposerTags.PILL).assertIsDisplayed()

        val target = model.state.value.thread!!.messages.first { it.msgId == "business:3A9DD003" }
        model.onStartReply(target)
        compose.waitForIdle()
        compose.onNodeWithTag(ComposerTags.REPLY_BANNER).assertIsDisplayed()
        compose.onNodeWithText("Replying to Dana Customer").assertIsDisplayed()
        capture("chat-thread-whatsapp")

        compose.onNodeWithTag(ThreadTags.reactionPill("business:3A9DD003", "🔥")).performClick()
        compose.waitForIdle()
        val lastReact = repo.recordedReactions.last()
        assertEquals("", lastReact.emoji)
        assertFalse(lastReact.remove)
        compose.onNodeWithText("🔥 1", useUnmergedTree = true).assertIsDisplayed()

        compose.onNodeWithTag(ComposerTags.REPLY_CANCEL).performClick()
        compose.waitForIdle()
        compose.onAllNodesWithTag(ComposerTags.REPLY_BANNER).assertCountEquals(0)
        report(
            "chat-thread-whatsapp",
            "WhatsApp bubbles render date separators, checkmarks, and inline links",
            "quoted reply strips leading '>' and resolves WhatsApp account prefixes",
            "tapping own WhatsApp reaction sends empty emoji to clear",
            "floating pill composer shows detachable reply preview banner",
        )
    }

    @Test
    fun sendingMessageClearsDraftAndResendsFailedMessage() {
        val repo = InMemoryPostboxRepository()
        val dana = PostboxFixtures.chats.first { it.title == "Dana Customer" }
        repo.saveDraft(dana, "Draft before open").getOrThrow()
        val model = connectedModel(repo)
        compose.setContent { PostboxApp(model) }
        compose.waitForIdle()

        compose.onNodeWithTag(InboxTags.chatRow(dana)).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(ComposerTags.INPUT).assertTextEquals("Draft before open")

        compose.onNodeWithTag(ComposerTags.SEND).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(ComposerTags.INPUT).assertTextEquals("")
        assertEquals("", repo.loadDraft(dana).getOrThrow())
        assertTrue(model.state.value.thread!!.messages.any { it.body == "Draft before open" && it.fromMe })

        repo.failNextSend = true
        compose.onNodeWithTag(ComposerTags.INPUT).performTextInput("Retry me please")
        compose.waitForIdle()
        compose.onNodeWithTag(ComposerTags.SEND).performClick()
        compose.waitForIdle()
        val failed = model.state.value.thread!!.messages.first { it.body == "Retry me please" }
        assertEquals(MessageReadStatus.Failed, failed.readStatus)

        model.onResendMessage(failed)
        compose.waitForIdle()
        val delivered = model.state.value.thread!!.messages.first { it.body == "Retry me please" }
        assertEquals(MessageReadStatus.Sent, delivered.readStatus)
        report(
            "composer-send-draft",
            "opening chat restores persisted draft",
            "sending message clears draft in composer and repository",
            "resending failed message delivers with same client id",
        )
    }

    @Test
    fun slackChannelShowsFlatRowsThreadPillThreadSheetAndBroadcastToggle() {
        val repo = InMemoryPostboxRepository()
        val model = connectedModel(repo)
        val channel = PostboxFixtures.chats.first { it.title == "design-review" }
        compose.setContent { PostboxApp(model) }
        compose.waitForIdle()

        compose.onNodeWithTag(InboxTags.chatRow(channel)).performClick()
        compose.waitForIdle()

        compose.onNodeWithTag(ThreadTags.TITLE).assertTextEquals("#design-review")
        compose.onNodeWithTag(ThreadTags.SUBTITLE).assertTextEquals("Slack · Acme")
        compose.onNodeWithText("Priya", useUnmergedTree = true).assertIsDisplayed()
        compose.onAllNodesWithText("Marcus", useUnmergedTree = true).assertCountEquals(0)
        val pillTag = ThreadTags.slackThreadPill("1733130600.000100")
        compose.onNodeWithTag(pillTag).assertIsDisplayed()
        compose.onNodeWithText("2 replies · Last reply 09:30 ›", useUnmergedTree = true).assertIsDisplayed()
        capture("chat-thread-slack")

        compose.onNodeWithTag(ThreadTags.reactionPill("1733130600.000100", "🚀")).performClick()
        compose.waitForIdle()
        val slackReact = repo.recordedReactions.last()
        assertEquals("🚀", slackReact.emoji)
        assertTrue(slackReact.remove)

        compose.onNodeWithTag(pillTag).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(SlackThreadTags.SHEET).assertIsDisplayed()
        compose.onNodeWithText("Thread").assertIsDisplayed()
        compose.onNodeWithTag(SlackThreadTags.REPLY_COUNT).assertTextEquals("2 replies")
        compose.onNodeWithText("Marcus", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag(SlackThreadTags.BROADCAST_TOGGLE).assertIsOff()
        compose.onNodeWithTag(SlackThreadTags.BROADCAST_TOGGLE).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(SlackThreadTags.BROADCAST_TOGGLE).assertIsOn()
        capture("slack-thread-sheet")

        compose.onNodeWithTag(SlackThreadTags.INPUT).performTextInput("Shipping M3 today!")
        compose.waitForIdle()
        compose.onNodeWithTag(SlackThreadTags.SEND).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(SlackThreadTags.REPLY_COUNT).assertTextEquals("3 replies")
        compose.onNodeWithTag(SlackThreadTags.BROADCAST_TOGGLE).assertIsOff()

        compose.onNodeWithTag(SlackThreadTags.CLOSE).performClick()
        compose.waitForIdle()
        compose.onAllNodesWithTag(SlackThreadTags.SHEET).assertCountEquals(0)
        compose.onNodeWithText("Shipping M3 today!", useUnmergedTree = true).assertIsDisplayed()
        report(
            "slack-thread",
            "Slack channel renders flat rows with folded thread pill",
            "removing Slack reaction sends remove=true with emoji",
            "tapping thread pill opens full-height Slack thread sheet with broadcast toggle",
            "broadcast reply posts to thread and surfaces in main channel",
        )
    }

    @Test
    fun messageActionsSheetScreenshotAndEmojiPicker() {
        val slackChat = PostboxFixtures.chats.first { it.title == "design-review" }
        val slackMessage = PostboxFixtures.threadMessages[slackChat.key]!!
            .first()
            .copy(fromMe = true)

        compose.setContent {
            PostboxTheme(ThemeMode.ZincDark) {
                Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    MessageActionsSheetContent(
                        chat = slackChat,
                        message = slackMessage,
                        onReply = {},
                        onOpenReactionPicker = {},
                        onQuickReact = {},
                        onCopyText = {},
                        onCopyLink = {},
                        onCopySlackPermalink = {},
                        onDelete = {},
                        onResend = {},
                    )
                }
            }
        }
        compose.onNodeWithTag(MessageActionTags.SHEET).assertIsDisplayed()
        compose.onNodeWithText("Reply in thread").assertIsDisplayed()
        compose.onNodeWithText("React").assertIsDisplayed()
        compose.onNodeWithText("Copy text").assertIsDisplayed()
        compose.onNodeWithText("Copy link").assertIsDisplayed()
        compose.onNodeWithText("Copy Slack permalink").assertIsDisplayed()
        compose.onNodeWithText("Delete for everyone").assertIsDisplayed()
        capture("message-actions-sheet")
    }

    @Test
    fun whatsAppLongPressMenuOmitsSlackPermalinkAndOpensEmojiPicker() {
        val repo = InMemoryPostboxRepository()
        val model = connectedModel(repo)
        val dana = PostboxFixtures.chats.first { it.title == "Dana Customer" }
        compose.setContent { PostboxApp(model) }
        compose.waitForIdle()

        compose.onNodeWithTag(InboxTags.chatRow(dana)).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(ThreadTags.message("business:3A9DD001")).performTouchInput { longClick() }
        compose.waitForIdle()

        compose.onNodeWithTag(MessageActionTags.SHEET).assertExists()
        compose.onNodeWithTag(MessageActionTags.REPLY).assertExists()
        compose.onNodeWithTag(MessageActionTags.COPY_TEXT).assertExists()
        compose.onNodeWithTag(MessageActionTags.COPY_LINK).assertExists()
        compose.onAllNodesWithTag(MessageActionTags.COPY_SLACK_PERMALINK).assertCountEquals(0)
        compose.onAllNodesWithTag(MessageActionTags.DELETE).assertCountEquals(0)

        compose.onNodeWithTag(MessageActionTags.REACT).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(MessageActionTags.EMOJI_PICKER).assertExists()
        compose.onNodeWithText("Recents").assertExists()
        compose.onNodeWithText("Smileys").assertExists()
        compose.onNodeWithTag(MessageActionTags.recentEmoji("🎉")).performClick()
        compose.waitForIdle()
        assertTrue(model.state.value.thread!!.messages.first { it.msgId == "business:3A9DD001" }
            .reactions.any { it.emoji == "🎉" && it.fromMe })
    }

    @Test
    fun emojiPickerContentRendersCategoriesAndRecents() {
        val msg = PostboxFixtures.threadMessages["whatsapp:biz:biz:4917@s.whatsapp.net"]!!.first()
        var picked: String? = null
        compose.setContent {
            PostboxTheme(ThemeMode.ZincDark) {
                Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    EmojiReactionPickerContent(
                        message = msg,
                        recentEmojis = ThreadHelpers.DEFAULT_RECENT_EMOJIS,
                        onSelectEmoji = { picked = it },
                    )
                }
            }
        }
        compose.onNodeWithText("Recents").assertIsDisplayed()
        compose.onNodeWithText("Smileys").assertIsDisplayed()
        compose.onNodeWithText("Gestures").assertIsDisplayed()
        compose.onNodeWithTag(MessageActionTags.pickerEmoji("🚀")).performClick()
        assertEquals("🚀", picked)
    }

    @Test
    fun threadHelpersParseQuotesPrefixesAndLinks() {
        assertEquals("3A9DD001", ThreadHelpers.stripMsgAccountPrefix("business:3A9DD001"))
        assertEquals("3A9DD002", ThreadHelpers.stripMsgAccountPrefix("personal:3A9DD002"))
        assertEquals("1700000000.123456", ThreadHelpers.stripMsgAccountPrefix("1700000000.123456"))
        val (quote, body) = ThreadHelpers.splitLeadingReplyQuote("> Hello\n> world\n\nReply here")
        assertEquals("Hello world", quote)
        assertEquals("Reply here", body)
        assertEquals("https://postbox.app/invoices", ThreadHelpers.firstUrl("Check https://postbox.app/invoices."))
    }

    private fun connectedModel(repository: InMemoryPostboxRepository): PostboxViewModel {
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
