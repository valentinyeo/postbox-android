---
name: verify
description: Prove a Postbox Android build works by pulling the CI debug APK, Robolectric screenshots and test reports, then checking Hub Connect, the Unified Inbox (zero top pills, 4-icon bottom bar), the Accounts sheet, SMS hiding, inbox triage (swipe archive with Undo, hibernate presets, Wake now, pins, archive forever), chat threads (WhatsApp bubbles, quoted replies, reactions, Slack flat rows, Slack thread sheet with broadcast toggle, message actions sheet, floating pill composer), multi-attachment media grids, MediaLightbox, Telegram 502/410 error cards, native Ogg Opus voice notes with speed toggle and transcript expansion, Hub transcription and dictation, SSE live sync, local FTS search, MessagingStyle notifications with Direct Reply and Mark as read, WorkManager background sync, the Settings update card and signed release APK updater, WCAG theme tokens and the Rust FFI tests. Use before calling any Postbox Android change done.
---

# Verify a Postbox Android build

Nothing builds on the VPS. Every check reads artifacts from the GitHub Actions run of `.github/workflows/ci.yml` for the commit under test.

## 1. Find the run and download its artifacts

```bash
bash .agents/skills/verify/scripts/verify-ci.sh
```

Pass an explicit commit with `bash .agents/skills/verify/scripts/verify-ci.sh <commit-sha>`, or keep the downloaded artifacts in a chosen folder with `--out <dir>`. The script reads the check-runs REST endpoint for the commit, finds the latest successful `CI` run, downloads `postbox-android-debug-apk`, `postbox-android-test-reports` and `postbox-ffi-android`, and checks the APK, FFI files, JUnit XML, PASS notes and required PNGs. It prints `VERIFY_OK sha=<sha> run=<run_id> out=<out>` and keeps `$out` so screenshots can be inspected.

A check run that is not completed and successful, or a missing required file, fails verification. Never use `gh run watch`.

`bash .agents/skills/verify/scripts/verify-ci.sh [sha]` does steps 1 to 4 except the eye check: it waits for the run, downloads the three artifacts, and fails on a missing or failing JUnit file, a missing screenshot, a non-`PASS` note line, a missing FFI file or a missing debug APK. Set `VERIFY_DIR=<folder>` to check artifacts you already downloaded. A green script still leaves the eye check in step 4 to you.

## 2. Rust FFI tests

Run `gh run view "$run" --log | grep -E "test result|running [0-9]+ tests"` and confirm the `Run Rust unit tests` step reports `test result: ok` with 0 failed. The tests live in `rust/postbox-ffi/src/lib.rs` and `rust/postbox-ffi/src/voice.rs`. They cover Hub URL and token validation, the SQLite store round trip, the archive toggle and WhatsApp archive fallback, archive forever, pins and hibernation surviving a Hub resync, chat and workspace hibernation with wake times, the 16-pin cap, unread and account views, FTS search, drafts, quoted reply WhatsApp prefix resolution and `>` quote stripping, outbox `client_id` idempotency and draft clearing on send, Slack `remove: true` versus single-reaction empty-emoji clearing, delete message, mark chat read, Slack permalinks, the SSE cursor rules (resume with `Last-Event-ID`, never move backwards, Reset forces a full resync), avatar Ready, Pending and Missing without sleeping, SMS hiding, pure-Rust 24 kbps mono 48 kHz Ogg Opus encoding (`OggS`, `OpusHead`, `OpusTags`, page CRCs), multi-attachment `?file=<idx>` media fetch with disk cache, `410 Gone` SQLite persistence, retryable `502` handling, multipart `/v1/wazig/send` with `ptt=true` (`voice.ogg`), and `/v1/wazig/transcribe` (`cohere-transcribe-2.0`, `User-Agent: postbox-android`, rejecting empty / oversized >25 MiB / `.m4a`).

Confirm the `postbox-ffi-android` artifact holds `jniLibs/arm64-v8a/libpostbox_ffi.so`, `jniLibs/x86_64/libpostbox_ffi.so` and `kotlin/dev/postbox/android/ffi/postbox_ffi.kt`.

## 3. Unit and Robolectric tests

The JUnit XML sits in the test reports artifact under these paths:

```
app/build/test-results/testDebugUnitTest/TEST-dev.postbox.android.PostboxThemeContrastTest.xml
app/build/test-results/testDebugUnitTest/TEST-dev.postbox.android.HubConfigValidatorTest.xml
app/build/test-results/testDebugUnitTest/TEST-dev.postbox.android.PostboxUiScreenshotTest.xml
app/build/test-results/testDebugUnitTest/TEST-dev.postbox.android.ChatThreadScreenTest.xml
app/build/test-results/testDebugUnitTest/TEST-dev.postbox.android.MediaAndVoiceScreenTest.xml
app/build/test-results/testDebugUnitTest/TEST-dev.postbox.android.InboxTriageViewModelTest.xml
app/build/test-results/testDebugUnitTest/TEST-dev.postbox.android.LiveSyncTest.xml
app/build/test-results/testDebugUnitTest/TEST-dev.postbox.android.NotificationAndUpdateTest.xml
```

Each file must show `failures="0" errors="0"` and a nonzero `tests` count. The sources sit next to each other in `app/src/test/java/dev/postbox/android/`. `ChatThreadScreenTest` drives WhatsApp bubbles, quoted reply cards, reactions, the floating pill composer with reply banner, draft restore and clear on send, failed-message resend, Slack flat rows, the Slack thread sheet with broadcast toggle, and the message actions + emoji picker sheets. `MediaAndVoiceScreenTest` drives multi-attachment image grids with `+N` overflow badge, video/document cards, full-screen `MediaLightbox`, Telegram 502 retryable and 410 Gone non-retryable error cards, voice note `1x -> 1.5x -> 2x` speed toggle, expandable transcript + summary, live recording waveform bar, composer dictation with Settings language selector, and staged attachment sending. `InboxTriageViewModelTest` drives archive with Undo, hibernate presets, wake times, workspace hibernation, pins, archive forever and search through the ViewModel. `LiveSyncTest` covers the hibernate presets, the SSE reducer and backoff ladder, and the avatar lanes. `NotificationAndUpdateTest` proves notifications fire for active inbox chats and never for archived, archived-forever, hibernated (chat or workspace), `fromMe` or deleted messages; that the `postbox_messages` channel carries a `MessagingStyle` notification with sender, chat title, provider label, Reply (RemoteInput) and Mark as read actions; that the tap intent opens `MainActivity` with the exact `provider`, `account_id` and `chat_id`; that Direct Reply with one `client_id` sends once, marks the chat read and updates the notification; that background sync posts once per new message, cancels on hibernate or archive, and schedules every 15 minutes on a connected network; that `UpdateManifestParser` reads `postbox-android-update.json`, compares `versionCode` and rejects malformed SHA-256 values; that a tampered APK download is rejected and deleted from `cacheDir/updates/`; and that Settings shows the update card.

## 4. Look at every screenshot

The Robolectric run writes PNGs and PASS notes into the report folder:

```
app/build/reports/postbox-m1/hub-connect-insecure-url.png
app/build/reports/postbox-m1/unified-inbox-zincdark.png
app/build/reports/postbox-m1/unified-inbox-amoled.png
app/build/reports/postbox-m1/unified-inbox-light.png
app/build/reports/postbox-m1/accounts-sheet.png
app/build/reports/postbox-m1/inbox-unread-only.png
app/build/reports/postbox-m1/inbox-swipe-archive.png
app/build/reports/postbox-m1/inbox-undo-snackbar.png
app/build/reports/postbox-m1/chat-actions-sheet.png
app/build/reports/postbox-m1/workspace-hibernate-sheet.png
app/build/reports/postbox-m1/hibernated-wake-now.png
app/build/reports/postbox-m1/search-fts-results.png
app/build/reports/postbox-m1/chat-thread-whatsapp.png
app/build/reports/postbox-m1/chat-thread-slack.png
app/build/reports/postbox-m1/slack-thread-sheet.png
app/build/reports/postbox-m1/message-actions-sheet.png
app/build/reports/postbox-m1/chat-media-grid.png
app/build/reports/postbox-m1/media-lightbox.png
app/build/reports/postbox-m1/chat-voice-note.png
app/build/reports/postbox-m1/chat-telegram-media-error.png
app/build/reports/postbox-m1/settings-update-and-sync.png
app/build/reports/postbox-m1/*.txt
```

Open each PNG with the Read tool and check it by eye:

- Hub Connect: the title "Connect your Postbox Hub", a Hub URL field, a masked token with an eye toggle, a red-bordered error banner about https, the "Connect & Sync" button, and the theme chip in the header.
- Unified Inbox: the title "Inbox" with a green Hub dot, then Search, Unread-only and Settings icons. No account or filter pills under the top bar. A full-height list with round avatars, corner provider badges (W, S, TG, SG), a rounded `#` avatar for Slack channels, bold unread counts and timestamps. A bottom bar with exactly Inbox, Accounts, Hibernated and Archived.
- Themes: Zinc Dark has a near-black zinc background, AMOLED a pure black background and Light a white one. Text stays readable on each.
- Accounts sheet: "Unified Inbox" with "All live accounts" and a checkmark, then each WhatsApp, Slack, Telegram and Signal account with unread counts. No SMS row. Side Project reads "Slack · Hibernated, wakes Mon 09:00".
- Unread only: the envelope icon in the top bar sits on a filled primary circle and only chats with an unread count show.
- Swipe archive: the Dana Customer row is pulled left over a green panel that reads "Archive" with an archive icon.
- Undo snackbar: Dana Customer is gone from the list and a snackbar at the bottom reads "Archived Dana Customer" with an "Undo" action.
- Chat actions sheet: a "Hibernate" group with Later today (In 2 hours), Tomorrow morning (09:00), Next Monday (09:00) and "Hibernate whole WhatsApp Business workspace", then Pin to top of account view, Archive, and a red "Archive forever".
- Workspace sheet: "Hibernate Acme Workspace" with the same three presets.
- Hibernated tab: title "Hibernated", Alex with a "Wakes today 12:00" badge above Dana Customer with "Wakes Mon 09:00", each with a "Wake now" button.
- Search: a search field holding "invoice", a "Chats" group with Dana Customer and #launch-plan, then a "Messages (SQLite FTS)" group with three snippets where "invoice" is highlighted. No SMS result.
- Chat thread (WhatsApp): top bar with back arrow, Dana Customer avatar + WhatsApp badge, "WhatsApp · Business" subtitle, Hibernate and Archive icons; Yesterday and Today date separators; incoming and outgoing bubbles with inline highlighted link, inset quoted reply card with stripped `>` prefix, `✓✓` read checkmarks, reaction pills, detachable "Replying to Dana Customer" banner above the floating pill composer (`+`, text field, mic, send).
- Chat thread (Slack): top bar with `#` avatar + Slack badge, "#design-review" title and "Slack · Acme" subtitle; flat Slack-style rows with square-rounded sender avatars, bold sender names, timestamps, inline link, reaction pills, and the clickable "2 replies · Last reply 09:30 ›" thread pill.
- Slack thread sheet: full-height Thread sheet for `#design-review` showing the root message, "2 replies" divider, thread replies, checked "Also send to #design-review" broadcast toggle, and thread pill composer.
- Message actions sheet: quick emoji reaction row with `+`, then Reply in thread, React, Copy text, Copy link, Copy Slack permalink, and destructive Delete for everyone.
- Media grid: Slack thread showing a 2x2 multi-image grid with `+1` overflow badge on the 4th tile, a video thumbnail card with play icon and `0:24` duration badge, and a document card for `Q4-Design-Spec.pdf`.
- Media lightbox: full-screen dark overlay showing `hero-screen.png`, `1 / 5` counter, Close, Save to gallery, Share icons, caption bar, and pager dots.
- Voice note: Telegram thread showing an inline voice card with play/pause button, interactive 32-bar waveform, `2x` speed toggle pill, expanded Transcript section with Summary + transcript text + Copy transcript button, and a live recording waveform bar in the composer.
- Telegram media error: Telegram thread showing a compact error card reading "Media unavailable on Hub" with `HTTP 502` and a `Retry` button, above a second expired card reading "Media expired" and "410 Gone · Not retryable" with no Retry button.

- Settings update and sync: the Theme and Dictation language groups, then "Notifications and sync" with a "Notifications are off" row and an "Allow" button, a "Background sync" switch that is on ("Checks your Hub every 15 minutes") and a "Live connection" switch that is off ("Instant messages, uses more battery"), then "App updates" with "Postbox 0.5.41" and a card reading "Update available", "Version 0.5.42", the notes "Direct Reply notifications" and a "Download and install" button, then the Hub URL.

Every `.txt` note must contain only `PASS` lines.

## 5. Theme tokens

The hex values in `app/src/main/java/dev/postbox/android/ui/theme/PostboxTheme.kt` must match `crates/postbox-ui/src/theme.rs` in postbox-rs at the pinned revision. Provider badge colors must match `crates/postbox-ui/src/desktop.rs`. `PostboxThemeContrastTest` fails the build when any pair drops below 4.5.

## 6. Release workflow

`.github/workflows/release.yml` runs on every push to `main` and on `workflow_dispatch`. After a merge, run `gh run list -R valentinyeo/postbox-android --workflow release.yml -L 1`. When the four `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS` and `ANDROID_KEY_PASSWORD` secrets exist, the run signs the APK and publishes `postbox-android.apk` and `postbox-android-update.json` to the `android-latest` release. Check the manifest with `curl -sL https://github.com/valentinyeo/postbox-android/releases/download/android-latest/postbox-android-update.json | jq .` and confirm its `sha256` matches `sha256sum` of the published APK. Without the secrets, a push builds an unsigned APK as a workflow artifact, logs a notice and leaves `android-latest` untouched; a manual dispatch fails.

## 7. Optional: on the shared QA phone

Only when the phone is reachable (`adb devices` lists it) and nobody else is using it. Run `adb install -r "$out/app-debug.apk"`, launch `dev.postbox.android.debug/dev.postbox.android.MainActivity` and take a screenshot with `adb exec-out screencap -p`. Without a Hub you can only check the Hub Connect screen. Never enter a real token on the shared device. On Android 13 and later, the first launch has notifications off until you tap Allow in Settings.

## Pass bar

Verification passes only when all of these hold: the run is green, every JUnit file has zero failures, every screenshot matches its description above, and the Rust tests report ok.
