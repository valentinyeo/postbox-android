package dev.postbox.android

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.core.app.NotificationCompat
import androidx.work.NetworkType
import dev.postbox.android.data.ChatItem
import dev.postbox.android.data.DictationLanguage
import dev.postbox.android.data.HubCredentialStore
import dev.postbox.android.data.HubCredentials
import dev.postbox.android.data.InMemoryPostboxRepository
import dev.postbox.android.data.MessageItem
import dev.postbox.android.data.PostboxFixtures
import dev.postbox.android.data.PostboxRuntime
import dev.postbox.android.data.ProviderKind
import dev.postbox.android.data.ThemeMode
import dev.postbox.android.data.ThemePreferences
import dev.postbox.android.data.ThreadHelpers
import dev.postbox.android.notifications.ChatDeepLink
import dev.postbox.android.notifications.ChatKey
import dev.postbox.android.notifications.ChatNotification
import dev.postbox.android.notifications.NotificationActionHandler
import dev.postbox.android.notifications.NotificationLedger
import dev.postbox.android.notifications.NotificationPolicy
import dev.postbox.android.notifications.NotificationSink
import dev.postbox.android.notifications.NotificationSync
import dev.postbox.android.notifications.PostboxNotifier
import dev.postbox.android.sync.BackgroundSync
import dev.postbox.android.sync.BackgroundSyncOutcome
import dev.postbox.android.sync.PostboxSyncScheduler
import dev.postbox.android.sync.SyncSettings
import dev.postbox.android.ui.SettingsSheetContent
import dev.postbox.android.ui.SettingsTags
import dev.postbox.android.ui.theme.PostboxTheme
import dev.postbox.android.update.ApkChecksum
import dev.postbox.android.update.AppUpdater
import dev.postbox.android.update.UpdateManifest
import dev.postbox.android.update.UpdateManifestParser
import dev.postbox.android.update.UpdateTransport
import java.io.File
import java.security.MessageDigest
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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

class RecordingSink : NotificationSink {
    val posted = mutableListOf<ChatNotification>()
    val cancelled = mutableListOf<ChatKey>()

    override fun post(notification: ChatNotification, quiet: Boolean): Boolean {
        posted += notification
        return true
    }

    override fun cancel(key: ChatKey) {
        cancelled += key
    }
}

class FakeUpdateTransport(var manifestJson: String, var apkBytes: ByteArray) : UpdateTransport {
    val requested = mutableListOf<String>()

    override fun fetchText(url: String): String {
        requested += url
        return manifestJson
    }

    override fun download(url: String, target: File, expectedBytes: Long?, onProgress: (Float) -> Unit) {
        requested += url
        target.writeBytes(apkBytes)
        onProgress(1f)
    }
}

class FakeSettingsPlatform(var allowed: Boolean = true, var canInstall: Boolean = true) : SettingsPlatform {
    var backgroundSync: Boolean? = null
    var liveConnection: Boolean? = null
    var openedInstallPermission = false
    var installed: File? = null

    override fun notificationsAllowed(): Boolean = allowed

    override fun applyBackgroundSync(enabled: Boolean) {
        backgroundSync = enabled
    }

    override fun applyLiveConnection(enabled: Boolean) {
        liveConnection = enabled
    }

    override fun canInstallPackages(): Boolean = canInstall

    override fun openInstallPermission() {
        openedInstallPermission = true
    }

    override fun install(apk: File) {
        installed = apk
    }
}

@OptIn(ExperimentalCoroutinesApi::class, androidx.compose.ui.InternalComposeUiApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NotificationAndUpdateTest {
    private val scheduler = TestCoroutineScheduler()

    @get:Rule
    val compose = createComposeRule(effectContext = UnconfinedTestDispatcher(scheduler))

    private val reports = File(System.getProperty("postbox.reports") ?: "build/reports/postbox-m1")
    private val context = RuntimeEnvironment.getApplication()
    private val dana = PostboxFixtures.chats.first { it.title == "Dana Customer" }
    private val family = PostboxFixtures.chats.first { it.title == "Family" }
    private val danaKey = ChatKey(ProviderKind.WhatsApp, "biz", "biz:4917@s.whatsapp.net")
    private val apkBytes = "postbox-apk-payload".toByteArray()
    private val apkSha = MessageDigest.getInstance("SHA-256").digest(apkBytes).joinToString("") { "%02x".format(it) }

    @Test
    fun policyNotifiesActiveInboxChatsAndNeverMutedOrOwnMessages() {
        val incoming = message(dana, "in-1", "Dana Customer", "Can we talk?")
        assertTrue(NotificationPolicy.shouldNotify(dana, incoming, TEST_NOW))
        assertFalse(NotificationPolicy.shouldNotify(dana.copy(archived = true), incoming, TEST_NOW))
        assertFalse(NotificationPolicy.shouldNotify(dana.copy(archived = true, archivedForever = true), incoming, TEST_NOW))
        assertFalse(NotificationPolicy.shouldNotify(dana.copy(archivedForever = true), incoming, TEST_NOW))
        assertFalse(NotificationPolicy.shouldNotify(dana.copy(hibernatedUntil = TEST_NOW + 3_600), incoming, TEST_NOW))
        assertFalse(
            NotificationPolicy.shouldNotify(
                dana.copy(hibernatedUntil = TEST_NOW + 3_600, hibernatedByWorkspace = true),
                incoming,
                TEST_NOW,
            ),
        )
        assertTrue(NotificationPolicy.shouldNotify(dana.copy(hibernatedUntil = TEST_NOW - 60), incoming, TEST_NOW))
        assertFalse(NotificationPolicy.shouldNotify(dana, incoming.copy(fromMe = true), TEST_NOW))
        assertFalse(NotificationPolicy.shouldNotify(dana, incoming.copy(deleted = true), TEST_NOW))

        val plan = checkNotNull(NotificationPolicy.plan(dana, listOf(incoming), "WhatsApp Business", TEST_NOW))
        assertEquals("Dana Customer", plan.title)
        assertEquals("WhatsApp", plan.providerLabel)
        assertEquals("WhatsApp · WhatsApp Business", plan.subText)
        assertEquals(listOf("Dana Customer"), plan.lines.map { it.senderName })
        assertEquals("in-1", plan.latestIncomingId)

        val replied = listOf(incoming, message(dana, "out-1", "You", "Sure", fromMe = true))
        assertNull(NotificationPolicy.plan(dana, replied, "WhatsApp Business", TEST_NOW))
        assertNull(NotificationPolicy.plan(dana.copy(hibernatedUntil = TEST_NOW + 60), listOf(incoming), "", TEST_NOW))
        assertNull(NotificationPolicy.plan(dana.copy(archived = true), listOf(incoming), "", TEST_NOW))
        assertNull(NotificationPolicy.plan(dana.copy(unreadCount = 0), listOf(incoming), "", TEST_NOW))
        report(
            "notification-policy",
            "active inbox chat with an incoming message notifies",
            "archived, archived forever, hibernated chat and hibernated workspace never notify",
            "fromMe and deleted messages never notify",
            "provider label WhatsApp and account label in the sub text",
        )
    }

    @Test
    fun syncPostsOnceForUnmutedChatsAndCancelsWhenMuted() {
        val repository = connectedRepository()
        val ledger = NotificationLedger(context.getSharedPreferences("ledger-sync", 0))
        val sink = RecordingSink()
        val sync = NotificationSync(repository, ledger, sink) { TEST_NOW }

        assertTrue(sync.run().isSuccess)
        val keys = sink.posted.map { it.key }
        assertTrue(danaKey in keys)
        assertTrue(ChatKey.of(family) in keys)
        assertTrue(sink.posted.all { plan -> plan.lines.none { it.fromMe } })
        assertTrue(sink.posted.none { it.key.provider == ProviderKind.Sms })
        assertEquals("Got it, looks great! Can we finalize Friday morning?", sink.posted.first { it.key == danaKey }.lines.last().text)

        val firstRound = sink.posted.size
        assertEquals(0, sync.run().getOrThrow())
        assertEquals(firstRound, sink.posted.size)

        repository.hibernateChat(dana, TEST_NOW + 3_600)
        repository.archive(family, true)
        assertEquals(0, sync.run().getOrThrow())
        assertEquals(firstRound, sink.posted.size)
        assertTrue(danaKey in sink.cancelled)
        assertTrue(ChatKey.of(family) in sink.cancelled)
        assertNull(ledger.lastNotified(danaKey))
        report("notification-sync", "unmuted unread chats notify once", "second run does not re-alert", "hibernate and archive cancel")
    }

    @Test
    fun ownMessagesNeverNotify() {
        val chat = dana.copy(unreadCount = 2)
        val repository = InMemoryPostboxRepository(
            chats = listOf(chat),
            initialThreadMessages = mapOf(chat.key to listOf(message(chat, "me-1", "You", "Sent from my laptop", fromMe = true))),
        )
        repository.connectAndSync(CREDENTIALS)
        val sink = RecordingSink()
        NotificationSync(repository, NotificationLedger(context.getSharedPreferences("ledger-own", 0)), sink) { TEST_NOW }.run()
        assertTrue(sink.posted.isEmpty())
    }

    @Test
    fun notifierPostsMessagingStyleWithReplyMarkReadAndDeepLink() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val repository = connectedRepository()
        val messages = repository.loadMessages(dana).getOrThrow()
        val plan = checkNotNull(NotificationPolicy.plan(dana, messages, "WhatsApp Business", TEST_NOW))
        assertTrue(PostboxNotifier(context).post(plan))

        val manager = context.getSystemService(NotificationManager::class.java)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, manager.getNotificationChannel(PostboxNotifier.CHANNEL_MESSAGES).importance)
        val posted = checkNotNull(shadowOf(manager).getNotification(danaKey.notificationId))
        assertEquals(PostboxNotifier.CHANNEL_MESSAGES, posted.channelId)
        assertEquals("WhatsApp · WhatsApp Business", posted.extras.getCharSequence(Notification.EXTRA_SUB_TEXT).toString())
        val style = checkNotNull(NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(posted))
        assertEquals("Dana Customer", style.conversationTitle.toString())
        assertEquals("Dana Customer", style.messages.last().person?.name.toString())
        assertEquals("Got it, looks great! Can we finalize Friday morning?", style.messages.last().text.toString())
        assertEquals(listOf("Reply", "Mark as read"), posted.actions.map { it.title.toString() })
        assertEquals(PostboxNotifier.KEY_REPLY_TEXT, posted.actions[0].remoteInputs.single().resultKey)

        val tap = shadowOf(posted.contentIntent).savedIntent
        assertEquals(MainActivity::class.java.name, tap.component?.className)
        assertEquals(danaKey, ChatDeepLink.fromIntent(tap))
        val replyIntent = shadowOf(posted.actions[0].actionIntent).savedIntent
        assertEquals(danaKey, ChatDeepLink.fromIntent(replyIntent))
        assertTrue(ThreadHelpers.isValidClientId(checkNotNull(replyIntent.getStringExtra(PostboxNotifier.EXTRA_CLIENT_ID))))
        report("notification-messaging-style", "postbox_messages channel at high importance", "MessagingStyle sender and text", "Reply and Mark as read actions", "tap opens MainActivity at the chat")
    }

    @Test
    fun notifierStaysSilentWithoutPermission() {
        shadowOf(context).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val plan = checkNotNull(
            NotificationPolicy.plan(dana, listOf(message(dana, "in-9", "Dana Customer", "Ping")), "WhatsApp Business", TEST_NOW),
        )
        assertFalse(PostboxNotifier.permissionGranted(context))
        assertFalse(PostboxNotifier(context).post(plan))
        assertNull(shadowOf(context.getSystemService(NotificationManager::class.java)).getNotification(danaKey.notificationId))
    }

    @Test
    fun deepLinkIntentCarriesTheExactChatKey() {
        val slack = ChatKey(ProviderKind.Slack, "T001", "slack:T001:C01")
        val intent = ChatDeepLink.intent(context, slack)
        assertEquals("slack", intent.getStringExtra(ChatDeepLink.EXTRA_PROVIDER))
        assertEquals("T001", intent.getStringExtra(ChatDeepLink.EXTRA_ACCOUNT_ID))
        assertEquals("slack:T001:C01", intent.getStringExtra(ChatDeepLink.EXTRA_CHAT_ID))
        assertEquals(slack, ChatDeepLink.fromIntent(intent))
        assertEquals(danaKey, ChatKey.decode(danaKey.encoded))
        assertNull(ChatDeepLink.fromIntent(Intent(intent).apply { removeExtra(ChatDeepLink.EXTRA_CHAT_ID) }))
        assertNull(ChatKey.create("sms", "sms", "sms:+10000000002"))
        assertNull(ChatDeepLink.fromIntent(null))
    }

    @Test
    fun deepLinkOpensTheChatThread() {
        val repository = connectedRepository()
        val model = PostboxViewModel(
            repository,
            HubCredentialStore(context.getSharedPreferences("deeplink-creds", 0), XorTestCipher()).apply { save(CREDENTIALS) },
            ThemePreferences(context.getSharedPreferences("deeplink-theme", 0)),
            io = Dispatchers.Unconfined,
            clock = { TEST_NOW },
            zone = { TEST_ZONE },
        )
        model.onOpenDeepLink(danaKey)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(dana.key, model.state.value.thread?.chat?.key)
    }

    @Test
    fun directReplyIsIdempotentAndUpdatesTheNotification() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val repository = InMemoryPostboxRepository()
        val runtime = PostboxRuntime(repository) { CREDENTIALS }
        val ledger = NotificationLedger(context.getSharedPreferences("ledger-reply", 0))
        val handler = NotificationActionHandler(runtime, PostboxNotifier(context), ledger) { TEST_NOW }
        val clientId = ThreadHelpers.newClientId()

        val first = handler.reply(danaKey, "  On it, sending Friday  ", clientId, "business:3A9DD003")
        val second = handler.reply(danaKey, "On it, sending Friday", clientId, "business:3A9DD003")
        assertTrue(first.isSuccess)
        assertEquals(first.getOrThrow().msgId, second.getOrThrow().msgId)
        val sent = repository.loadMessages(dana).getOrThrow().filter { it.body == "On it, sending Friday" }
        assertEquals(1, sent.size)
        assertEquals(clientId, sent.single().clientId)
        assertTrue(dana.key in repository.markedReadChatKeys)

        val manager = context.getSystemService(NotificationManager::class.java)
        val updated = checkNotNull(shadowOf(manager).getNotification(danaKey.notificationId))
        val style = checkNotNull(NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(updated))
        assertEquals("On it, sending Friday", style.messages.last().text.toString())
        assertNull(style.messages.last().person)
        report("notification-direct-reply", "same client_id sends once", "reply marks the chat read", "notification updated with the reply")
    }

    @Test
    fun markReadClearsTheChatAndTheNotification() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val repository = InMemoryPostboxRepository()
        val notifier = PostboxNotifier(context)
        val runtime = PostboxRuntime(repository) { CREDENTIALS }
        val ledger = NotificationLedger(context.getSharedPreferences("ledger-read", 0))
        repository.connectAndSync(CREDENTIALS)
        val plan = checkNotNull(NotificationPolicy.plan(dana, repository.loadMessages(dana).getOrThrow(), "", TEST_NOW))
        assertTrue(notifier.post(plan))
        ledger.record(danaKey, "business:3A9DD003")

        assertTrue(NotificationActionHandler(runtime, notifier, ledger) { TEST_NOW }.markRead(danaKey, "business:3A9DD003").isSuccess)
        assertTrue(dana.key in repository.markedReadChatKeys)
        assertNull(shadowOf(context.getSystemService(NotificationManager::class.java)).getNotification(danaKey.notificationId))
        assertNull(ledger.lastNotified(danaKey))
    }

    @Test
    fun backgroundSyncPollsHubAndSchedulesEveryFifteenMinutes() {
        val sink = RecordingSink()
        val ledger = NotificationLedger(context.getSharedPreferences("ledger-worker", 0))
        val runtime = PostboxRuntime(InMemoryPostboxRepository()) { CREDENTIALS }
        assertEquals(BackgroundSyncOutcome.Synced, runBlocking { BackgroundSync.run(runtime, ledger, sink) { TEST_NOW } })
        assertTrue(danaKey in sink.posted.map { it.key })

        val signedOut = PostboxRuntime(InMemoryPostboxRepository()) { null }
        assertEquals(BackgroundSyncOutcome.NotConnected, runBlocking { BackgroundSync.run(signedOut, ledger, RecordingSink()) { TEST_NOW } })

        val request = PostboxSyncScheduler.periodicRequest()
        assertEquals(TimeUnit.MINUTES.toMillis(15), request.workSpec.intervalDuration)
        assertEquals(NetworkType.CONNECTED, request.workSpec.constraints.requiredNetworkType)

        val settings = SyncSettings(context.getSharedPreferences("sync-defaults", 0))
        assertTrue(settings.backgroundSync)
        assertFalse(settings.liveConnection)
    }

    @Test
    fun manifestParserReadsReleaseJsonAndComparesVersionCodes() {
        val manifest = UpdateManifestParser.parse(manifestJson(100_042, apkSha.uppercase())).getOrThrow()
        assertEquals(100_042L, manifest.versionCode)
        assertEquals("0.5.42", manifest.versionName)
        assertEquals(APK_URL, manifest.apkUrl)
        assertEquals(apkSha, manifest.sha256)
        assertEquals(apkBytes.size.toLong(), manifest.sizeBytes)
        assertEquals("Direct Reply notifications", manifest.notes)
        assertTrue(UpdateManifestParser.isNewer(manifest, 100_041))
        assertFalse(UpdateManifestParser.isNewer(manifest, 100_042))
        assertFalse(UpdateManifestParser.isNewer(manifest, 100_050))

        assertTrue(UpdateManifestParser.parse(manifestJson(100_042, "not-a-sha")).isFailure)
        assertTrue(UpdateManifestParser.parse(manifestJson(100_042, apkSha.dropLast(1))).isFailure)
        assertTrue(UpdateManifestParser.parse(manifestJson(100_042, apkSha).replace("https://", "http://")).isFailure)
        assertTrue(UpdateManifestParser.parse(manifestJson(0, apkSha)).isFailure)
        assertTrue(UpdateManifestParser.parse("not json").isFailure)
    }

    @Test
    fun updaterDownloadsIntoCacheAndRejectsBadChecksums() {
        val transport = FakeUpdateTransport(manifestJson(100_042, apkSha), apkBytes)
        val updater = AppUpdater(context.cacheDir, currentVersionCode = 100_041, manifestUrl = MANIFEST_URL, transport = transport)
        val manifest = checkNotNull(updater.check().getOrThrow())
        assertEquals(MANIFEST_URL, transport.requested.first())
        assertNull(AppUpdater(context.cacheDir, 100_042, MANIFEST_URL, transport).check().getOrThrow())

        val apk = updater.download(manifest).getOrThrow()
        assertEquals(File(context.cacheDir, AppUpdater.UPDATES_DIR), apk.parentFile)
        assertTrue(ApkChecksum.matches(apk, apkSha))

        transport.apkBytes = "tampered".toByteArray()
        val rejected = updater.download(manifest)
        assertTrue(rejected.isFailure)
        assertTrue(checkNotNull(rejected.exceptionOrNull()?.message).contains("Checksum mismatch"))
        assertTrue(File(context.cacheDir, AppUpdater.UPDATES_DIR).listFiles().orEmpty().isEmpty())
        assertEquals("postbox-android", AppUpdater.USER_AGENT)
        report("update-checksum", "manifest fetched from the release URL", "APK saved under cacheDir/updates", "tampered APK rejected and deleted")
    }

    @Test
    fun settingsViewModelChecksUpdatesAndGatesInstallOnPermission() {
        val platform = FakeSettingsPlatform(canInstall = false)
        val transport = FakeUpdateTransport(manifestJson(100_042, apkSha), apkBytes)
        val model = AppSettingsViewModel(
            settings = SyncSettings(context.getSharedPreferences("settings-vm", 0)),
            updater = AppUpdater(context.cacheDir, 100_041, MANIFEST_URL, transport),
            platform = platform,
            versionName = "0.5.41",
            updatesEnabled = true,
            io = Dispatchers.Unconfined,
        )
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(true, platform.backgroundSync)
        assertNull(platform.liveConnection)
        val available = model.state.value.update as UpdateStatus.Available
        assertEquals("0.5.42", available.manifest.versionName)

        model.onInstallUpdate(available.manifest)
        assertTrue(platform.openedInstallPermission)
        assertTrue(model.state.value.update is UpdateStatus.NeedsInstallPermission)

        platform.canInstall = true
        model.onInstallUpdate(available.manifest)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(ApkChecksum.matches(checkNotNull(platform.installed), apkSha))

        model.onToggleBackgroundSync(false)
        model.onToggleLiveConnection(true)
        assertEquals(false, platform.backgroundSync)
        assertEquals(true, platform.liveConnection)
        val reloaded = SyncSettings(context.getSharedPreferences("settings-vm", 0))
        assertFalse(reloaded.backgroundSync)
        assertTrue(reloaded.liveConnection)
    }

    @Test
    @Config(qualifiers = "w390dp-h1400dp-xhdpi")
    fun settingsShowsUpdateCardNotificationBannerAndSyncToggles() {
        val manifest = UpdateManifestParser.parse(manifestJson(100_042, apkSha)).getOrThrow()
        var installed: UpdateManifest? = null
        var allowTapped = false
        var backgroundSync: Boolean? = null
        val state = SettingsUiState(
            versionName = "0.5.41",
            notificationsAllowed = false,
            backgroundSync = true,
            liveConnection = false,
            update = UpdateStatus.Available(manifest),
        )
        val actions = SettingsActions(
            onAllowNotifications = { allowTapped = true },
            onToggleBackgroundSync = { backgroundSync = it },
            onInstallUpdate = { installed = it },
        )
        compose.setContent {
            PostboxTheme(ThemeMode.ZincDark) {
                Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    SettingsSheetContent(
                        theme = ThemeMode.ZincDark,
                        dictationLanguage = DictationLanguage.Auto,
                        hubUrl = "https://hub.example.invalid",
                        coreVersion = "in-memory fixtures",
                        settings = state,
                        settingsActions = actions,
                        onThemeChange = {},
                        onDictationLanguageChange = {},
                    )
                }
            }
        }
        compose.onNodeWithText("Notifications are off").assertIsDisplayed()
        compose.onNodeWithTag(SettingsTags.BACKGROUND_SYNC).assertIsOn()
        compose.onNodeWithTag(SettingsTags.LIVE_CONNECTION).assertIsOff()
        compose.onNodeWithTag(SettingsTags.UPDATE_CARD).assertIsDisplayed()
        compose.onNodeWithText("Update available").assertIsDisplayed()
        compose.onNodeWithText("Version 0.5.42").assertIsDisplayed()
        capture("settings-update-and-sync")

        compose.onNodeWithTag(SettingsTags.ALLOW_NOTIFICATIONS).performClick()
        compose.onNodeWithTag(SettingsTags.BACKGROUND_SYNC).performClick()
        compose.onNodeWithTag(SettingsTags.INSTALL_UPDATE).performClick()
        compose.waitForIdle()
        assertTrue(allowTapped)
        assertEquals(false, backgroundSync)
        assertEquals(manifest, installed)
        report(
            "settings-update-and-sync",
            "notifications-off banner with Allow",
            "background sync on and live connection off by default",
            "update card shows version 0.5.42 and installs that manifest",
        )
    }

    private fun connectedRepository(): InMemoryPostboxRepository =
        InMemoryPostboxRepository().also { assertNotNull(it.connectAndSync(CREDENTIALS).getOrNull()) }

    private fun message(chat: ChatItem, id: String, sender: String, body: String, fromMe: Boolean = false) = MessageItem(
        provider = chat.provider,
        accountId = chat.accountId,
        chatId = chat.chatId,
        msgId = id,
        senderId = sender.lowercase(),
        senderName = sender,
        fromMe = fromMe,
        ts = "2026-12-02T09:59:00Z",
        body = body,
    )

    private fun manifestJson(versionCode: Long, sha: String): String =
        """
        {"schemaVersion":1,"versionCode":$versionCode,"versionName":"0.5.42","apkUrl":"$APK_URL","sha256":"$sha","sizeBytes":${apkBytes.size},"notes":"Direct Reply notifications","commit":"abc123"}
        """.trimIndent()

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

    private companion object {
        const val MANIFEST_URL = "https://github.com/valentinyeo/postbox-android/releases/download/android-latest/postbox-android-update.json"
        const val APK_URL = "https://github.com/valentinyeo/postbox-android/releases/download/android-latest/postbox-android.apk"
        val CREDENTIALS = HubCredentials("https://hub.example.invalid", "test-token")
    }
}
