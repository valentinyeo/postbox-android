---
name: formal-verify
description: Model-check Postbox Android Hub sync with TLC. Covers the connection lifecycle, SSE Last-Event-ID replay versus Reset full resync, outbox retries that must stay idempotent per client_id, and local archive and hibernate flags that a Hub resync must never overwrite. Use before changing sync, outbox, archive or hibernate code in rust/postbox-ffi or the Android app, and after bumping the postbox-rs pin.
---

# Formal verify: Hub sync, outbox and local flags

The model is `formal/SyncOutbox.tla` with bounds in `formal/SyncOutbox.cfg`. `formal/check.sh` runs it under TLC. The script downloads TLC 1.7.4, pins its sha256 and needs only Java 17. CI runs it in the `formal-model` job of `.github/workflows/ci.yml`. Running it on the VPS is fine because it is not a Gradle or cargo build:

```bash
bash formal/check.sh
```

The script runs the model, then makes three planted bugs and requires TLC to catch each one. A model that passes the planted bugs is broken, so a missed mutation fails the script.

## What the model covers

1. **Connection lifecycle.** offline, connecting, live, and drop at any point. A drop moves every in-flight send to uncertain, the way a reset socket does.
2. **SSE cursor.** `lastEventId` only advances (`CursorMonotonic`) and never passes the Hub head (`CursorNeverAhead`). This mirrors the postbox-hub `SseParser` rule: advance `last_event_id` only after an event fully validates.
3. **Replay versus Reset.** A reconnect inside the Hub retention window resumes from `Last-Event-ID`. A cursor older than the window must take a Reset: a full chat refetch that jumps the cursor to the head. `CaughtUpMeansConsistent` says a live client whose cursor equals the head has the same chat versions as the Hub.
4. **Outbox idempotency.** Each send carries a `client_id`. Retries reuse it, and replies can be lost after the Hub accepted the send. `SendsAreIdempotent` says the Hub delivers each `client_id` at most once. `ConfirmedWasDelivered` and `ConfirmedIsFinal` say a confirmed send really reached the Hub and never moves again. Sends that run out of attempts end up held, never silently resent.
5. **Local archive and hibernate.** `SyncKeepsLocalFlags` says Reset, Resume, event delivery and the safety poll never change `archivedLocal` or `hibernated`. `LocallyHiddenNeverInInbox` keeps those chats out of the inbox. In code, `apply_hub_chats` in `rust/postbox-ffi/src/lib.rs` reads each cached chat's `archived_local` before the batch upsert. The Rust test `hub_resync_preserves_archive_forever_pins_and_hibernation` checks the same rule, and `poll_sse_once_resumes_from_the_cursor_and_flags_reset` with `cursor_never_moves_backwards_without_a_reset` cover the cursor side. On Android, `SyncReducer` in `app/src/main/java/dev/postbox/android/data/SseSyncCoordinator.kt` saves the new cursor only after `resync_after_reset` succeeds.

## Planted bugs the script must catch

| Mutation | Real bug it stands for | Expected TLC result |
|---|---|---|
| `no-client-id-dedup` | Hub or client resends without `client_id` dedup | `SendsAreIdempotent` violated |
| `resume-past-retention` | Reconnect skips Reset after the cursor fell out of the replay window | `CaughtUpMeansConsistent` violated |
| `reset-clears-archive` | Resync overwrites `archived_local` with the Hub value | `SyncKeepsLocalFlags` violated |

## Bounds

2 chats, 2 client ids, at most 3 Hub events, a retention window of 1 event and 2 send attempts. A full run explores about 667,000 distinct states and takes about 30 seconds on 2 cores. These bounds reach every branch: a resume inside and outside the window, a lost reply followed by a retry, and a resync after a local archive. Raise them in `formal/SyncOutbox.cfg` when the protocol gains a branch the bounds cannot reach.

## Keeping the model true to the code

- If you change `apply_hub_chats`, `archive_chat`, `write_archived`, `poll_sse_once`, `rust/postbox-ffi/src/sse.rs` or the chat upsert in `rust/postbox-ffi/src/lib.rs`, re-read the matching action (`Reset`, `SafetyPoll`, `ArchiveLocal`) and rerun the script.
- If you bump the postbox-rs pin, diff `crates/postbox-hub/src/sse.rs`, `crates/postbox-hub/src/sync.rs` and `crates/postbox-core/src/outbox.rs` between the old and new revisions. Update the model before trusting a green run.
- Notification Direct Reply is a second outbox caller. `PostboxNotifier` puts one `client_id` into the reply PendingIntent each time it posts, and `NotificationActionHandler.reply` in `app/src/main/java/dev/postbox/android/notifications/NotificationActions.kt` sends with that id, so a redelivered broadcast is a retry under `SendsAreIdempotent`. `NotificationPolicy.chatAllowed` is the notification side of `LocallyHiddenNeverInInbox`: archived, archived-forever and hibernated chats never notify. `NotificationAndUpdateTest` covers both.
- Add a new invariant together with a mutation in `formal/check.sh` that breaks it. An invariant no mutation can break proves nothing.
