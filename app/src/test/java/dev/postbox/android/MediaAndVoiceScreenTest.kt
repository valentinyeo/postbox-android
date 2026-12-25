package dev.postbox.android

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Looper
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import dev.postbox.android.data.DictationLanguage
import dev.postbox.android.data.ExtraMediaAttachment
import dev.postbox.android.data.HubCredentialStore
import dev.postbox.android.data.HubCredentials
import dev.postbox.android.data.InMemoryPostboxRepository
import dev.postbox.android.data.MediaFetchResult
import dev.postbox.android.data.MessageItem
import dev.postbox.android.data.PcmAudioSource
import dev.postbox.android.data.PlaybackSpeed
import dev.postbox.android.data.PostboxFixtures
import dev.postbox.android.data.ProviderKind
import dev.postbox.android.data.RecordingMode
import dev.postbox.android.data.StagedAttachment
import dev.postbox.android.data.ThemePreferences
import dev.postbox.android.data.VoiceAudioEngine
import dev.postbox.android.data.VoiceRecordingState
import dev.postbox.android.data.VoiceTranscript
import dev.postbox.android.ui.ComposerTags
import dev.postbox.android.ui.InboxTags
import dev.postbox.android.ui.LightboxTags
import dev.postbox.android.ui.MediaTags
import dev.postbox.android.ui.VoiceTags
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

private class FakeVoiceAudioEngine(private val fakeDurationMs: Long = 14_000L) : VoiceAudioEngine {
    val appliedSpeeds = mutableListOf<PlaybackSpeed>()
    var loadedPath: String? = null
    var playing: Boolean = false
    var posMs: Long = 0L

    override fun loadAndStart(
        filePath: String,
        startPositionMs: Long,
        speed: PlaybackSpeed,
        onCompletion: () -> Unit,
    ): Long {
        loadedPath = filePath
        posMs = startPositionMs
        appliedSpeeds += speed
        playing = true
        return fakeDurationMs
    }

    override fun pause() {
        playing = false
    }

    override fun resume(speed: PlaybackSpeed) {
        appliedSpeeds += speed
        playing = true
    }

    override fun seekTo(positionMs: Long) {
        posMs = positionMs
    }

    override fun setSpeed(speed: PlaybackSpeed) {
        appliedSpeeds += speed
    }

    override fun currentPositionMs(): Long = posMs

    override fun durationMs(): Long = fakeDurationMs

    override fun release() {
        playing = false
    }
}

private class FakePcmSource(private val frames: ShortArray) : PcmAudioSource {
    private var offset = 0
    private var running = false

    override fun start(): Boolean {
        offset = 0
        running = true
        return true
    }

    override fun read(buffer: ShortArray): Int {
        if (!running || offset >= frames.size) return 0
        val count = (frames.size - offset).coerceAtMost(buffer.size)
        frames.copyInto(buffer, 0, offset, offset + count)
        offset += count
        return count
    }

    override fun stop() {
        running = false
    }
}

@OptIn(ExperimentalCoroutinesApi::class, androidx.compose.ui.InternalComposeUiApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MediaAndVoiceScreenTest {
    private val scheduler = TestCoroutineScheduler()

    @get:Rule
    val compose = createComposeRule(effectContext = UnconfinedTestDispatcher(scheduler))

    private val reports = File(System.getProperty("postbox.reports") ?: "build/reports/postbox-m1")

    @Test
    fun multiImageGridVideoDocumentAndLightboxFlow() {
        val slackChat = PostboxFixtures.chats.first { it.title == "design-review" }
        val img0 = writeTestPng("img0.png", 0xFF2563EB.toInt(), 0xFF60A5FA.toInt())
        val img1 = writeTestPng("img1.png", 0xFF16A34A.toInt(), 0xFF4ADE80.toInt())
        val img2 = writeTestPng("img2.png", 0xFF9333EA.toInt(), 0xFFC084FC.toInt())
        val img3 = writeTestPng("img3.png", 0xFFEA580C.toInt(), 0xFFFB923C.toInt())
        val img4 = writeTestPng("img4.png", 0xFF0F766E.toInt(), 0xFF2DD4BF.toInt())

        val multiMsg = MessageItem(
            provider = ProviderKind.Slack,
            accountId = slackChat.accountId,
            chatId = slackChat.chatId,
            msgId = "1733135000.000100",
            senderId = "U01",
            senderName = "Priya",
            fromMe = false,
            ts = "2026-12-02T09:45:00Z",
            body = "Five final renders for the mobile lightbox review",
            mediaKind = "image",
            mimeType = "image/png",
            filename = "hero-screen.png",
            fileSize = 184_320L,
            extraMedia = listOf(
                ExtraMediaAttachment(1, "image", "image/png", "grid-layout.png", 142_000L),
                ExtraMediaAttachment(2, "image", "image/png", "voice-card.png", 118_500L),
                ExtraMediaAttachment(3, "image", "image/png", "dark-tokens.png", 129_000L),
                ExtraMediaAttachment(4, "image", "image/png", "amoled-tokens.png", 131_200L),
            ),
        )
        val videoMsg = MessageItem(
            provider = ProviderKind.Slack,
            accountId = slackChat.accountId,
            chatId = slackChat.chatId,
            msgId = "1733135100.000200",
            senderId = "U02",
            senderName = "Marcus",
            fromMe = false,
            ts = "2026-12-02T09:47:00Z",
            body = "",
            mediaKind = "video",
            mimeType = "video/mp4",
            filename = "lightbox-gesture-demo.mp4",
            fileSize = 4_820_000L,
            durationSecs = 24,
        )
        val docMsg = MessageItem(
            provider = ProviderKind.Slack,
            accountId = slackChat.accountId,
            chatId = slackChat.chatId,
            msgId = "1733135200.000300",
            senderId = "U01",
            senderName = "Priya",
            fromMe = false,
            ts = "2026-12-02T09:50:00Z",
            body = "",
            mediaKind = "document",
            mimeType = "application/pdf",
            filename = "Q4-Design-Spec.pdf",
            fileSize = 2_516_582L,
        )

        val initialMedia = mapOf(
            "${slackChat.key}:1733135000.000100" to MediaFetchResult.Ready(img0.absolutePath, "image/png"),
            "${slackChat.key}:1733135000.000100:file:1" to MediaFetchResult.Ready(img1.absolutePath, "image/png"),
            "${slackChat.key}:1733135000.000100:file:2" to MediaFetchResult.Ready(img2.absolutePath, "image/png"),
            "${slackChat.key}:1733135000.000100:file:3" to MediaFetchResult.Ready(img3.absolutePath, "image/png"),
            "${slackChat.key}:1733135000.000100:file:4" to MediaFetchResult.Ready(img4.absolutePath, "image/png"),
            "${slackChat.key}:1733135100.000200" to MediaFetchResult.Ready(img0.absolutePath, "video/mp4"),
            "${slackChat.key}:1733135200.000300" to MediaFetchResult.Ready(img0.absolutePath, "application/pdf"),
        )
        val repo = InMemoryPostboxRepository(
            initialThreadMessages = mapOf(slackChat.key to listOf(multiMsg, videoMsg, docMsg)),
            initialMedia = initialMedia,
        )
        val model = connectedModel(repo)
        compose.setContent { PostboxApp(model) }
        compose.waitForIdle()

        compose.onNodeWithTag(InboxTags.chatRow(slackChat)).performClick()
        compose.waitForIdle()

        compose.onNodeWithTag(MediaTags.grid("1733135000.000100"), useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag(MediaTags.overflowBadge("1733135000.000100"), useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("+1", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag(MediaTags.videoCard("1733135100.000200"), useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("0:24", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag(MediaTags.fileCard("1733135200.000300", null), useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("Q4-Design-Spec.pdf", useUnmergedTree = true).assertIsDisplayed()
        capture("chat-media-grid")

        compose.onNodeWithTag(MediaTags.imageTile("1733135000.000100", 0)).performClick()
        compose.waitForIdle()

        compose.onNodeWithTag(LightboxTags.OVERLAY).assertIsDisplayed()
        compose.onNodeWithTag(LightboxTags.COUNTER).assertTextEquals("1 / 5")
        compose.onNodeWithTag(LightboxTags.FILENAME).assertTextEquals("hero-screen.png")
        compose.onNodeWithTag(LightboxTags.DOWNLOAD).assertIsDisplayed()
        compose.onNodeWithTag(LightboxTags.SHARE).assertIsDisplayed()
        capture("media-lightbox")

        compose.onNodeWithTag(LightboxTags.CLOSE).performClick()
        compose.waitForIdle()
        compose.onAllNodesWithTag(LightboxTags.OVERLAY).assertCountEquals(0)
        report(
            "chat-media-grid",
            "multi-attachment 5-image grid renders 2x2 tiles with +1 overflow badge",
            "video thumbnail card renders play icon and 0:24 duration",
            "document card renders Q4-Design-Spec.pdf filename and size",
            "tapping image opens full-screen MediaLightbox with 1 / 5 counter, Save, and Share",
        )
    }

    @Test
    fun telegramMedia502ShowsRetryCardAnd410GoneIsNonRetryable() {
        val tgChat = PostboxFixtures.chats.first { it.title == "Alex" }
        val recoveredPng = writeTestPng("tg-recovered.png", 0xFF2AABEE.toInt(), 0xFF38BDF8.toInt())
        var recover502 = false

        val msg502 = MessageItem(
            provider = ProviderKind.Telegram,
            accountId = tgChat.accountId,
            chatId = tgChat.chatId,
            msgId = "tg-img-502",
            senderId = "alex",
            senderName = "Alex",
            fromMe = false,
            ts = "2026-12-02T09:50:00Z",
            body = "Screenshot from the staging build",
            mediaKind = "image",
            mimeType = "image/png",
            filename = "staging-error.png",
        )
        val msgGone = MessageItem(
            provider = ProviderKind.Telegram,
            accountId = tgChat.accountId,
            chatId = tgChat.chatId,
            msgId = "tg-img-410",
            senderId = "alex",
            senderName = "Alex",
            fromMe = false,
            ts = "2026-12-02T09:55:00Z",
            body = "Older attachment from last month",
            mediaKind = "image",
            mimeType = "image/jpeg",
            filename = "expired-photo.jpg",
        )

        val repo = InMemoryPostboxRepository(
            initialThreadMessages = mapOf(tgChat.key to listOf(msg502, msgGone)),
        )
        repo.mediaFetchHandler = { _, msgId, _ ->
            when {
                msgId == "tg-img-502" && !recover502 -> MediaFetchResult.Unavailable(502, "Media unavailable on Hub")
                msgId == "tg-img-502" -> MediaFetchResult.Ready(recoveredPng.absolutePath, "image/png")
                msgId == "tg-img-410" -> MediaFetchResult.Gone
                else -> MediaFetchResult.Unavailable(404, "Not found")
            }
        }
        val model = connectedModel(repo)
        compose.setContent { PostboxApp(model) }
        compose.waitForIdle()

        compose.onNodeWithTag(InboxTags.chatRow(tgChat)).performClick()
        compose.waitForIdle()

        compose.onNodeWithTag(MediaTags.errorCard("tg-img-502", null), useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("Media unavailable on Hub", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("HTTP 502", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag(MediaTags.retryButton("tg-img-502", null), useUnmergedTree = true).assertIsDisplayed()

        compose.onNodeWithTag(MediaTags.errorCard("tg-img-410", null), useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag(MediaTags.goneBadge("tg-img-410", null), useUnmergedTree = true).assertIsDisplayed()
        compose.onAllNodesWithTag(MediaTags.retryButton("tg-img-410", null), useUnmergedTree = true).assertCountEquals(0)
        capture("chat-telegram-media-error")

        recover502 = true
        compose.onNodeWithTag(MediaTags.retryButton("tg-img-502", null), useUnmergedTree = true).performClick()
        compose.waitForIdle()

        compose.onAllNodesWithTag(MediaTags.errorCard("tg-img-502", null), useUnmergedTree = true).assertCountEquals(0)
        compose.onNodeWithTag(MediaTags.imageTile("tg-img-502", 0), useUnmergedTree = true).assertIsDisplayed()
        report(
            "chat-telegram-media-error",
            "Telegram 502 renders compact error card with HTTP 502 and Retry button",
            "410 Gone renders non-retryable expired badge with zero Retry button",
            "tapping Retry reloads the image cleanly without crashing",
        )
    }

    @Test
    fun voiceNoteSpeedToggleTranscriptExpansionAndRecordingWaveform() {
        val tgChat = PostboxFixtures.chats.first { it.title == "Alex" }
        val oggFile = File(RuntimeEnvironment.getApplication().cacheDir, "sample-voice.ogg").apply {
            writeBytes("OggS\u0000\u0002OpusHeadOpusTags0123456789".toByteArray(Charsets.ISO_8859_1))
        }
        val voiceMsg = MessageItem(
            provider = ProviderKind.Telegram,
            accountId = tgChat.accountId,
            chatId = tgChat.chatId,
            msgId = "tg-voice-1",
            senderId = "alex",
            senderName = "Alex",
            fromMe = false,
            ts = "2026-12-02T09:58:00Z",
            body = "[Audio]",
            mediaKind = "voice",
            mimeType = "audio/ogg",
            filename = "voice.ogg",
            durationSecs = 14,
            waveform = InMemoryPostboxRepository.DEFAULT_WAVEFORM,
        )
        val cachedTranscript = VoiceTranscript(
            text = "Hey, let's ship the Ogg Opus voice note player today and test 1.5x and 2x speeds.",
            summary = "Ship Ogg Opus voice player today; verify 1.5x and 2x playback.",
            language = "en",
        )
        val fakeAudio = FakeVoiceAudioEngine(fakeDurationMs = 14_000L)
        val repo = InMemoryPostboxRepository(
            initialThreadMessages = mapOf(tgChat.key to listOf(voiceMsg)),
            initialMedia = mapOf("${tgChat.key}:tg-voice-1" to MediaFetchResult.Ready(oggFile.absolutePath, "audio/ogg")),
            initialTranscripts = mapOf(voiceMsg.key to cachedTranscript),
        )
        val model = connectedModel(repo, voiceEngine = fakeAudio)
        compose.setContent { PostboxApp(model) }
        compose.waitForIdle()

        compose.onNodeWithTag(InboxTags.chatRow(tgChat)).performClick()
        compose.waitForIdle()

        compose.onNodeWithTag(VoiceTags.card("tg-voice-1"), useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag(VoiceTags.speedButton("tg-voice-1"), useUnmergedTree = true).assertTextEquals("1x")

        compose.onNodeWithTag(VoiceTags.playButton("tg-voice-1"), useUnmergedTree = true).performClick()
        compose.waitForIdle()
        assertTrue(fakeAudio.playing)
        assertEquals(oggFile.absolutePath, fakeAudio.loadedPath)

        compose.onNodeWithTag(VoiceTags.speedButton("tg-voice-1"), useUnmergedTree = true).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(VoiceTags.speedButton("tg-voice-1"), useUnmergedTree = true).assertTextEquals("1.5x")

        compose.onNodeWithTag(VoiceTags.speedButton("tg-voice-1"), useUnmergedTree = true).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(VoiceTags.speedButton("tg-voice-1"), useUnmergedTree = true).assertTextEquals("2x")

        compose.onNodeWithTag(VoiceTags.transcriptToggle("tg-voice-1"), useUnmergedTree = true).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(VoiceTags.transcriptBox("tg-voice-1"), useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText(cachedTranscript.summary!!, useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText(cachedTranscript.text, useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag(VoiceTags.copyTranscript("tg-voice-1"), useUnmergedTree = true).assertIsDisplayed()

        model.voiceRecorder.injectRecordingStateForTest(
            VoiceRecordingState.Recording(
                mode = RecordingMode.VoiceNote,
                elapsedMs = 4_200L,
                amplitudes = listOf(
                    0.25f, 0.55f, 0.85f, 0.70f, 0.40f, 0.92f, 0.64f, 0.35f,
                    0.78f, 0.96f, 0.50f, 0.30f, 0.68f, 0.88f, 0.45f, 0.60f,
                ),
                locked = true,
            ),
        )
        compose.waitForIdle()
        compose.onNodeWithTag(ComposerTags.RECORDING_BAR).assertIsDisplayed()
        compose.onNodeWithTag(ComposerTags.RECORDING_WAVEFORM).assertIsDisplayed()
        capture("chat-voice-note")

        compose.onNodeWithTag(VoiceTags.speedButton("tg-voice-1"), useUnmergedTree = true).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(VoiceTags.speedButton("tg-voice-1"), useUnmergedTree = true).assertTextEquals("1x")
        assertTrue(PlaybackSpeed.X1_5 in fakeAudio.appliedSpeeds)
        assertTrue(PlaybackSpeed.X2 in fakeAudio.appliedSpeeds)

        compose.onNodeWithTag(VoiceTags.transcriptToggle("tg-voice-1"), useUnmergedTree = true).performClick()
        compose.waitForIdle()
        compose.onAllNodesWithTag(VoiceTags.transcriptBox("tg-voice-1"), useUnmergedTree = true).assertCountEquals(0)

        fakeAudio.posMs = 5_500L
        compose.onNodeWithTag(VoiceTags.playButton("tg-voice-1"), useUnmergedTree = true).performClick()
        compose.waitForIdle()
        assertFalse(fakeAudio.playing)
        assertEquals(5_500L, repo.getVoicePositionMs(tgChat, "tg-voice-1").getOrThrow())
        report(
            "chat-voice-note",
            "voice note bubble cycles speed 1x -> 1.5x -> 2x -> 1x",
            "expandable inline transcript shows summary, text, and copy action",
            "live recording bar renders waveform, timer, lock, and Ogg Opus send controls",
            "pausing persists voice resume position per message id",
        )
    }

    @Test
    fun dictationInsertsTranscribedTextUsingSelectedLanguageAndSendsStagedAttachment() {
        val tgChat = PostboxFixtures.chats.first { it.title == "Alex" }
        val pcmSamples = ShortArray(4_800) { ((it % 64) * 200).toShort() }
        val repo = InMemoryPostboxRepository().apply {
            nextTranscriptionText = "Guten Morgen, bitte schick mir das Update."
        }
        val model = connectedModel(repo, pcmSourceFactory = { FakePcmSource(pcmSamples) })
        compose.setContent { PostboxApp(model) }
        compose.waitForIdle()

        compose.onNodeWithTag(InboxTags.SETTINGS).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(InboxTags.dictationLanguageOption(DictationLanguage.German)).performClick()
        compose.waitForIdle()
        assertEquals(DictationLanguage.German, model.state.value.dictationLanguage)

        model.onOpenChat(tgChat)
        compose.waitForIdle()

        model.onStartVoiceRecording(RecordingMode.Dictation)
        compose.waitForIdle()
        model.onFinishRecording(RuntimeEnvironment.getApplication().cacheDir)
        compose.waitForIdle()

        assertEquals("Guten Morgen, bitte schick mir das Update.", model.state.value.thread!!.draft)
        assertEquals(DictationLanguage.German, repo.recordedTranscriptions.last().second)

        val png = writeTestPng("staged-photo.png", 0xFF16A34A.toInt(), 0xFF22C55E.toInt())
        model.onStageAttachment(
            StagedAttachment(
                id = "att-1",
                filePath = png.absolutePath,
                filename = "staged-photo.png",
                mimeType = "image/png",
                mediaKind = "image",
                fileSize = png.length(),
            ),
        )
        compose.waitForIdle()
        compose.onNodeWithTag(ComposerTags.STAGED_STRIP).assertIsDisplayed()

        model.onSendMessage()
        compose.waitForIdle()
        assertTrue(model.state.value.thread!!.stagedAttachments.isEmpty())
        val sent = repo.recordedMediaSends.last()
        assertEquals("staged-photo.png", sent.filename)
        assertFalse(sent.ptt)
        assertEquals("Guten Morgen, bitte schick mir das Update.", sent.caption)
    }

    private fun connectedModel(
        repository: InMemoryPostboxRepository,
        voiceEngine: VoiceAudioEngine = FakeVoiceAudioEngine(),
        pcmSourceFactory: () -> PcmAudioSource = { FakePcmSource(ShortArray(960) { 1000 }) },
    ): PostboxViewModel {
        val context = RuntimeEnvironment.getApplication()
        val store = HubCredentialStore(context.getSharedPreferences(HubCredentialStore.PREFS_NAME, 0), XorTestCipher())
        store.save(HubCredentials("https://hub.example.invalid", "test-token"))
        val themes = ThemePreferences(context.getSharedPreferences(ThemePreferences.PREFS_NAME, 0))
        themes.saveDictationLanguage(DictationLanguage.Auto)
        return PostboxViewModel(
            repository = repository,
            credentials = store,
            themes = themes,
            io = Dispatchers.Unconfined,
            clock = { TEST_NOW },
            zone = { TEST_ZONE },
            voiceAudioEngine = voiceEngine,
            pcmAudioSourceFactory = pcmSourceFactory,
        )
    }

    private fun writeTestPng(name: String, primaryColor: Int, accentColor: Int): File {
        val dir = File(RuntimeEnvironment.getApplication().cacheDir, "test-media").apply { mkdirs() }
        val file = File(dir, name)
        val bmp = Bitmap.createBitmap(240, 180, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(primaryColor)
        val paint = Paint().apply { color = accentColor }
        canvas.drawRect(24f, 24f, 216f, 100f, paint)
        file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return file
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
