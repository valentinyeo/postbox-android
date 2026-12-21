# CLAUDE.md

- Hypertask board: 14067, label: Postbox Android.
- Ship lane: fast-pr. Every change lands through a pull request; GitHub Actions (`.github/workflows/ci.yml`) is the only place that builds and tests.
- Never run `gradle`, `./gradlew`, `cargo`, `rustc`, `rustfmt`, `rustup` or Android emulators on the VPS. Push and read the CI run instead.
- Zero code comments in `.kt`, `.kts` and `.rs` files. Run `node tools/check-no-comments.mjs --check` before committing.
- Settled decisions live in `.claude/reference/settled-decisions.json`. Read them before reopening a product or stack question.

## Stack

- Native Kotlin + Jetpack Compose + Material 3 app in `app/`, namespace `dev.postbox.android`, minSdk 26, targetSdk 36, Java 17.
- Thin Rust UniFFI bridge in `rust/postbox-ffi`, reusing `postbox-core`, `postbox-hub` and `postbox-store` from `https://github.com/valentinyeo/postbox-rs.git` at a pinned rev.
- CI cross-compiles `libpostbox_ffi.so` for `arm64-v8a` and `x86_64`, generates the Kotlin bindings (package `dev.postbox.android.ffi`) and hands both to the Android job as the `postbox-ffi-android` artifact. Neither is committed.
- `NativePostboxRepository` calls the generated `PostboxEngine` and fails soft when the native library is missing. `InMemoryPostboxRepository` backs unit tests, Robolectric tests and previews.

## Product rules

- Layout is v2 Unified Feed First: one full-height feed, zero top filter pills, a 4-icon bottom bar (Inbox, Accounts, Hibernated, Archived). The Accounts icon opens a bottom sheet with Unified Inbox (All live accounts) and each account.
- Live v1 providers: WhatsApp business and personal, Slack across multiple workspaces, Telegram, Signal. SMS stays hidden until the Hub ships it.
- The Hub Bearer token and URL are sealed with an Android Keystore AES-256-GCM key. Hub requests should send `User-Agent: postbox-android`. The pinned `postbox-hub` still hardcodes `Postbox/1.0`; see the `user-agent` settled decision.
- Voice notes are Ogg Opus.
- Themes: Zinc Dark (default), AMOLED, Light, copied exactly from `postbox-ui` and held to WCAG AA.

## Checks

- Drive a build: `.agents/skills/verify/SKILL.md`.
- Sync, outbox and archive invariants: `.agents/skills/formal-verify/SKILL.md` and `formal/check.sh`.
