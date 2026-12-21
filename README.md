# Postbox Android

Postbox for Android: one unified feed for WhatsApp (business and personal), Slack (multiple workspaces), Telegram and Signal, served by your own Postbox Hub.

The app is native Kotlin with Jetpack Compose and Material 3. The sync, storage and Hub client come from [postbox-rs](https://github.com/valentinyeo/postbox-rs) through a thin Rust UniFFI bridge.

## Layout

```
app/                     Kotlin + Compose app (dev.postbox.android)
rust/postbox-ffi/        UniFFI bridge over postbox-core, postbox-hub, postbox-store
formal/                  TLA+ model of Hub sync, outbox retries and local archive flags
tools/                   Repo checks (no code comments)
.github/workflows/ci.yml Rust, formal model and Android jobs
```

## Milestone 1

- First-run Hub Connect screen: Hub URL, masked Bearer token, inline errors, Connect & Sync.
- Hub URL and token sealed with an Android Keystore AES-256-GCM key.
- Unified Feed First inbox: zero top pills, a 4-icon bottom bar, an Accounts bottom sheet, SMS hidden until the Hub ships it.
- Zinc Dark, AMOLED and Light themes with WCAG AA contrast.
- Rust bridge: Hub validation, chat sync into the postbox-store SQLite cache, cached chat and account lists, local archive toggle.

## Building

Builds run on GitHub Actions only. Every push to `main` and every pull request runs:

1. `rust-core-and-ffi`: `cargo fmt --check`, `cargo clippy -D warnings` and `cargo test`. Then it cross-compiles `libpostbox_ffi.so` for `arm64-v8a` and `x86_64` with `cargo-ndk`, generates the Kotlin bindings and uploads both as `postbox-ffi-android`.
2. `formal-model`: TLC over `formal/SyncOutbox.tla`, plus mutation checks that prove the invariants catch real bugs.
3. `android-build-and-test`: the comment and secret checks, then `./gradlew testDebugUnitTest assembleDebug`. It uploads the debug APK and the test reports with screenshots.

To build on your own machine you need the Android SDK and NDK, Java 17 and Rust stable. Run the same steps as `.github/workflows/ci.yml`: build the `.so` files into `app/src/main/jniLibs/`, generate the bindings into `app/src/main/java/`, then run `./gradlew assembleDebug`.

## License

MIT
