---
name: verify
description: Prove a Postbox Android build works by pulling the CI debug APK, Robolectric screenshots and test reports, then checking Hub Connect, the Unified Inbox (zero top pills, 4-icon bottom bar), the Accounts sheet, SMS hiding, WCAG theme tokens and the Rust FFI tests. Use before calling any Postbox Android change done.
---

# Verify a Postbox Android build

Nothing builds on the VPS. Every check reads artifacts from the GitHub Actions run of `.github/workflows/ci.yml` for the commit under test.

## 1. Find the run and download its artifacts

```bash
bash .agents/skills/verify/scripts/verify-ci.sh
```

Pass an explicit commit with `bash .agents/skills/verify/scripts/verify-ci.sh <commit-sha>`, or keep the downloaded artifacts in a chosen folder with `--out <dir>`. The script reads the check-runs REST endpoint for the commit, finds the latest successful `CI` run, downloads `postbox-android-debug-apk`, `postbox-android-test-reports` and `postbox-ffi-android`, and checks the APK, FFI files, JUnit XML, PASS notes and required PNGs. It prints `VERIFY_OK sha=<sha> run=<run_id> out=<out>` and keeps `$out` so screenshots can be inspected.

A check run that is not completed and successful, or a missing required file, fails verification. Never use `gh run watch`.

## 2. Rust FFI tests

Run `gh run view "$run" --log | grep -E "test result|running [0-9]+ tests"` and confirm the `Run Rust unit tests` step reports `test result: ok` with 0 failed. The tests live in `rust/postbox-ffi/src/lib.rs`. They cover Hub URL and token validation, the SQLite store round trip, chat listing, the local archive toggle, archive flags surviving a Hub resync, and SMS hiding.

Confirm the `postbox-ffi-android` artifact holds `jniLibs/arm64-v8a/libpostbox_ffi.so`, `jniLibs/x86_64/libpostbox_ffi.so` and `kotlin/dev/postbox/android/ffi/postbox_ffi.kt`.

## 3. Unit and Robolectric tests

The JUnit XML sits in the test reports artifact under these paths:

```
app/build/test-results/testDebugUnitTest/TEST-dev.postbox.android.PostboxThemeContrastTest.xml
app/build/test-results/testDebugUnitTest/TEST-dev.postbox.android.HubConfigValidatorTest.xml
app/build/test-results/testDebugUnitTest/TEST-dev.postbox.android.PostboxUiScreenshotTest.xml
```

Each file must show `failures="0" errors="0"` and a nonzero `tests` count. The sources are `app/src/test/java/dev/postbox/android/PostboxThemeContrastTest.kt`, `app/src/test/java/dev/postbox/android/HubConfigValidatorTest.kt` and `app/src/test/java/dev/postbox/android/PostboxUiScreenshotTest.kt`.

## 4. Look at every screenshot

The Robolectric run writes PNGs and PASS notes into the report folder:

```
app/build/reports/postbox-m1/hub-connect-insecure-url.png
app/build/reports/postbox-m1/unified-inbox-zincdark.png
app/build/reports/postbox-m1/unified-inbox-amoled.png
app/build/reports/postbox-m1/unified-inbox-light.png
app/build/reports/postbox-m1/accounts-sheet.png
app/build/reports/postbox-m1/*.txt
```

Open each PNG with the Read tool and check it by eye:

- Hub Connect: the title "Connect your Postbox Hub", a Hub URL field, a masked token with an eye toggle, a red-bordered error banner about https, the "Connect & Sync" button, and the theme chip in the header.
- Unified Inbox: the title "Inbox" with a green Hub dot, then Search, Unread-only and Settings icons. No account or filter pills under the top bar. A full-height list with round avatars, corner provider badges (W, S, TG, SG), a rounded `#` avatar for Slack channels, bold unread counts and timestamps. A bottom bar with exactly Inbox, Accounts, Hibernated and Archived.
- Themes: Zinc Dark has a near-black zinc background, AMOLED a pure black background and Light a white one. Text stays readable on each.
- Accounts sheet: "Unified Inbox" with "All live accounts" and a checkmark, then each WhatsApp, Slack, Telegram and Signal account with unread counts. No SMS row.

Every `.txt` note must contain only `PASS` lines.

## 5. Theme tokens

The hex values in `app/src/main/java/dev/postbox/android/ui/theme/PostboxTheme.kt` must match `crates/postbox-ui/src/theme.rs` in postbox-rs at the pinned revision. Provider badge colors must match `crates/postbox-ui/src/desktop.rs`. `PostboxThemeContrastTest` fails the build when any pair drops below 4.5.

## 6. Optional: on the shared QA phone

Only when the phone is reachable (`adb devices` lists it) and nobody else is using it. Run `adb install -r "$out/app-debug.apk"`, launch `dev.postbox.android.debug/dev.postbox.android.MainActivity` and take a screenshot with `adb exec-out screencap -p`. Without a Hub you can only check the Hub Connect screen. Never enter a real token on the shared device.

## Pass bar

Verification passes only when all of these hold: the run is green, every JUnit file has zero failures, every screenshot matches its description above, and the Rust tests report ok.
