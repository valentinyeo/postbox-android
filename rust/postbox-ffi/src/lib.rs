mod avatar;
mod local;
mod sse;
mod thread;
mod voice;

use avatar::AvatarCache;
use local::LocalFlags;
use postbox_core::archive::{ArchiveEntry, archive_baseline};
use postbox_core::deep_link::build_slack_permalink;
use postbox_core::hibernate::{HibernateRule, HibernateTarget};
use postbox_core::outbox::{
    OutboxPhase, OutboxRecord, SendOutcome, classify_http_outcome, generate_client_id,
    is_valid_client_id,
};
use postbox_core::threads::can_broadcast;
use postbox_core::views::compare_combined_inbox;
use postbox_core::{Account, Chat, ChatKey, Draft, Message, Provider, ReadStatus, ViewTab};
use postbox_hub::{
    ArchiveOutcome, AvatarFetchState, Endpoint, HubChat, HubClient, HubError, MAX_FILE_BYTES,
    MAX_ROWS, SendFileRequest,
};
use postbox_store::{MediaCacheEntry, MessageCursor, SearchHit, Store, StoreError};
use std::collections::{BTreeMap, HashMap};
use std::fs;
use std::future::Future;
use std::path::PathBuf;
use std::sync::{Arc, Mutex, MutexGuard, Once, PoisonError};
use std::time::{Duration, SystemTime, UNIX_EPOCH};
use voice::{HttpMediaOutcome, HubHttpConfig};

uniffi::setup_scaffolding!();

pub const POSTBOX_RS_REV: &str = "40d1025433c0072840e63f885eab7faeb554557f";

const LIST_LIMIT: usize = 2_000;
const IN_MEMORY_PATH: &str = ":memory:";
const LIVE_STATE: &str = "live";
const HUB_NOT_CONNECTED: &str = "hub is not connected";
const MIN_POLL_MS: u64 = 1_000;
const MAX_POLL_MS: u64 = 60_000;
const MESSAGE_PAGE: usize = 40;
const MAX_INGEST_CHATS: usize = 8;
const SEARCH_LIMIT: u32 = 200;

static CRYPTO_PROVIDER: Once = Once::new();

#[derive(Debug, thiserror::Error, uniffi::Error)]
#[uniffi(flat_error)]
pub enum PostboxFfiError {
    #[error("invalid hub url: {0}")]
    InvalidUrl(String),
    #[error("invalid bearer token: {0}")]
    InvalidToken(String),
    #[error("storage error: {0}")]
    StorageError(String),
    #[error("limit reached: {0}")]
    LimitReached(String),
    #[error("hub error: {0}")]
    HubError(String),
    #[error("internal error: {0}")]
    InternalError(String),
}

impl From<postbox_hub::HubError> for PostboxFfiError {
    fn from(err: postbox_hub::HubError) -> Self {
        use postbox_hub::HubError as Hub;
        let text = err.to_string();
        match err {
            Hub::InvalidUrl | Hub::InsecureUrl => Self::InvalidUrl(text),
            Hub::InvalidToken => Self::InvalidToken(text),
            Hub::HttpStatus { status: 401, .. } => Self::InvalidToken(text),
            Hub::HttpStatus { status: 403, .. } => Self::InvalidToken(text),
            _ => Self::HubError(text),
        }
    }
}

impl From<StoreError> for PostboxFfiError {
    fn from(err: StoreError) -> Self {
        let text = err.to_string();
        match err {
            StoreError::PinLimitReached | StoreError::DraftLimitReached => Self::LimitReached(text),
            _ => Self::StorageError(text),
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiAccount {
    pub provider: String,
    pub account_id: String,
    pub label: String,
    pub state: String,
    pub unread_count: u32,
    pub hibernated_until: Option<i64>,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiChat {
    pub provider: String,
    pub account_id: String,
    pub chat_id: String,
    pub title: String,
    pub is_group: bool,
    pub archived: bool,
    pub archived_forever: bool,
    pub pinned: bool,
    pub unread_count: u32,
    pub last_msg_ts: String,
    pub last_msg_preview: String,
    pub hibernated_until: Option<i64>,
    pub hibernated_by_workspace: bool,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiInboxTab {
    Inbox,
    Hibernated,
    Archived,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiViewQuery {
    pub tab: FfiInboxTab,
    pub provider: Option<String>,
    pub account_id: Option<String>,
    pub unread_only: bool,
    pub now_unix: i64,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum FfiRemoteArchive {
    LocalOnly,
    Synced,
    Failed { reason: String },
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum FfiAvatarState {
    Ready { bytes: Vec<u8> },
    Pending,
    Missing,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiMessageHit {
    pub provider: String,
    pub account_id: String,
    pub chat_id: String,
    pub chat_title: String,
    pub msg_id: String,
    pub sender_name: String,
    pub snippet: String,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiSearchResult {
    pub chats: Vec<FfiChat>,
    pub messages: Vec<FfiMessageHit>,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiSyncBatch {
    pub next_last_event_id: Option<String>,
    pub reset_required: bool,
    pub event_count: u32,
    pub changed_chat_ids: Vec<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiReaction {
    pub emoji: String,
    pub count: u32,
    pub from_me: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiQuotedReply {
    pub msg_id: String,
    pub sender_name: Option<String>,
    pub snippet: String,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiExtraMedia {
    pub file_index: u32,
    pub media_kind: String,
    pub mime_type: Option<String>,
    pub filename: Option<String>,
    pub file_size: Option<u64>,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum FfiMediaResult {
    Ready { path: String, mime: String },
    Pending,
    Unavailable { status: u16, message: String },
    Gone,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiTranscript {
    pub text: String,
    pub summary: Option<String>,
    pub language: String,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiMessage {
    pub provider: String,
    pub account_id: String,
    pub chat_id: String,
    pub msg_id: String,
    pub sender_id: String,
    pub sender_name: String,
    pub from_me: bool,
    pub ts: String,
    pub body: String,
    pub reply_to_id: Option<String>,
    pub reply_broadcast: bool,
    pub quoted: Option<FfiQuotedReply>,
    pub media_kind: Option<String>,
    pub mime_type: Option<String>,
    pub filename: Option<String>,
    pub file_size: Option<u64>,
    pub extra_media: Vec<FfiExtraMedia>,
    pub reactions: Vec<FfiReaction>,
    pub read_status: String,
    pub deleted: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiSendResult {
    pub client_id: String,
    pub msg_id: String,
    pub ts: String,
    pub status: String,
    pub message: FfiMessage,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct HubProbeSummary {
    pub normalized_url: String,
    pub account_count: u32,
    pub chat_count: u32,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
struct SyncCounts {
    accounts: u32,
    chats: u32,
}

#[derive(uniffi::Object)]
pub struct PostboxEngine {
    store: Mutex<Store>,
    hub: Mutex<Option<HubClient>>,
    hub_http: Mutex<Option<HubHttpConfig>>,
    confirmed_sends: Mutex<HashMap<String, FfiSendResult>>,
    avatars: AvatarCache,
    media_dir: PathBuf,
    runtime: tokio::runtime::Runtime,
}

#[uniffi::export]
impl PostboxEngine {
    #[uniffi::constructor]
    pub fn new(db_path: String) -> Result<Arc<Self>, PostboxFfiError> {
        install_crypto_provider();
        let path = storage_path(&db_path);
        let mut store = open_store(path)?;
        let _ = store.recover_uncertain_on_startup()?;
        let store = Mutex::new(store);
        let avatars = AvatarCache::new(path);
        let media_dir = voice::media_cache_dir(path);
        let runtime = build_runtime()?;
        Ok(Arc::new(Self {
            store,
            hub: Mutex::new(None),
            hub_http: Mutex::new(None),
            confirmed_sends: Mutex::new(HashMap::new()),
            avatars,
            media_dir,
            runtime,
        }))
    }

    pub fn validate_hub_config(
        &self,
        url: String,
        token: String,
    ) -> Result<String, PostboxFfiError> {
        let (endpoint, _) = validate_hub(&url, &token)?;
        Ok(endpoint.base_url())
    }

    pub fn connect_and_sync_chats(
        &self,
        url: String,
        token: String,
    ) -> Result<HubProbeSummary, PostboxFfiError> {
        let (endpoint, token) = validate_hub(&url, &token)?;
        let client = HubClient::new(endpoint.clone(), &token)?;
        *self.lock_hub()? = Some(client.clone());
        *self.lock_hub_http()? = Some(HubHttpConfig { endpoint, token });
        self.sync_summary(&client)
    }

    pub fn resync_after_reset(&self) -> Result<HubProbeSummary, PostboxFfiError> {
        let client = self.require_hub()?;
        self.sync_summary(&client)
    }

    pub fn poll_sse_once(
        &self,
        last_event_id: Option<String>,
        timeout_ms: u64,
    ) -> Result<FfiSyncBatch, PostboxFfiError> {
        let cursor = last_event_id.filter(|id| !id.is_empty());
        if let Some(id) = cursor.as_deref() {
            postbox_hub::valid_last_event_id(id)?;
        }
        let client = self.require_hub()?;
        let window = Duration::from_millis(timeout_ms.clamp(MIN_POLL_MS, MAX_POLL_MS));
        let polled = self.block(sse::read_events(&client, cursor.as_deref(), window))?;
        let batch = sse::into_batch(cursor, polled);
        if batch.event_count > 0 && !batch.reset_required {
            self.refresh_from_hub(&client, &batch.changed_chat_ids)?;
        }
        Ok(batch)
    }

    pub fn list_view(&self, query: FfiViewQuery) -> Result<Vec<FfiChat>, PostboxFfiError> {
        let view = view_tab(query.provider, query.account_id)?;
        let archived_only = query.tab == FfiInboxTab::Archived;
        let unread_only = query.unread_only;
        let store = self.lock_store()?;
        let flags = load_flags(&store, query.now_unix)?;
        let chats = store.list_chats_filtered(
            &view,
            archived_only,
            archived_only,
            unread_only,
            LIST_LIMIT,
        )?;
        drop(store);
        Ok(shape_view(chats, &flags, query.tab))
    }

    pub fn list_cached_accounts(&self, now_unix: i64) -> Result<Vec<FfiAccount>, PostboxFfiError> {
        let store = self.lock_store()?;
        let flags = load_flags(&store, now_unix)?;
        let accounts = store.list_accounts()?;
        let mut chats = store.list_inbox_chats(false, LIST_LIMIT)?;
        drop(store);
        chats.retain(|chat| flags.hibernation(&chat.key).is_none());
        Ok(summarize_accounts(accounts, &chats, &flags))
    }

    pub fn archive_chat(
        &self,
        provider: String,
        account_id: String,
        chat_id: String,
        archived: bool,
    ) -> Result<FfiRemoteArchive, PostboxFfiError> {
        let key = chat_key(&provider, account_id, chat_id)?;
        self.write_archived(&key, archived, None)?;
        if key.provider != Provider::Whatsapp {
            return Ok(FfiRemoteArchive::LocalOnly);
        }
        let client = self.lock_hub()?.clone();
        let Some(client) = client else {
            return Ok(remote_failed(HUB_NOT_CONNECTED));
        };
        match self.block(client.archive(&key.id, archived)) {
            Ok(ArchiveOutcome::Completed) => {
                self.write_archived(&key, archived, Some(archived))?;
                Ok(FfiRemoteArchive::Synced)
            }
            Ok(ArchiveOutcome::ManagedLocally) => Ok(FfiRemoteArchive::LocalOnly),
            Err(err) => Ok(remote_failed(&err.to_string())),
        }
    }

    pub fn set_archive_forever(
        &self,
        provider: String,
        account_id: String,
        chat_id: String,
        forever: bool,
    ) -> Result<(), PostboxFfiError> {
        let key = chat_key(&provider, account_id, chat_id)?;
        let store = self.lock_store()?;
        if !forever {
            store.delete_archive_entry(&key)?;
            return Ok(());
        }
        let mut chat = cached_chat(&store, &key)?;
        chat.archived_local = true;
        store.upsert_chat(&chat, unix_now())?;
        store.upsert_archive_entry(&kept_entry(&chat))?;
        Ok(())
    }

    pub fn hibernate_chat(
        &self,
        provider: String,
        account_id: String,
        chat_id: String,
        wake_at_unix: Option<i64>,
    ) -> Result<(), PostboxFfiError> {
        let key = chat_key(&provider, account_id, chat_id)?;
        let store = self.lock_store()?;
        let label = cached_chat(&store, &key)?.title;
        write_hibernation(&store, HibernateTarget::Chat(key), wake_at_unix, label)
    }

    pub fn hibernate_workspace(
        &self,
        provider: String,
        account_id: String,
        wake_at_unix: Option<i64>,
    ) -> Result<(), PostboxFfiError> {
        let provider = parse_provider(&provider)?;
        let store = self.lock_store()?;
        let label = account_label_of(&store, provider, &account_id)?;
        let target = HibernateTarget::Workspace {
            provider,
            account: account_id,
        };
        write_hibernation(&store, target, wake_at_unix, label)
    }

    pub fn toggle_pin_chat(
        &self,
        provider: String,
        account_id: String,
        chat_id: String,
    ) -> Result<bool, PostboxFfiError> {
        let key = chat_key(&provider, account_id, chat_id)?;
        let mut store = self.lock_store()?;
        cached_chat(&store, &key)?;
        if store.is_pinned(&key)? {
            store.unpin_chat(&key)?;
            return Ok(false);
        }
        store.pin_chat(&key, unix_now())?;
        Ok(true)
    }

    pub fn search_local(
        &self,
        query: String,
        limit: u32,
    ) -> Result<FfiSearchResult, PostboxFfiError> {
        let limit = usize::try_from(limit.clamp(1, SEARCH_LIMIT)).unwrap_or(1);
        let terms = search_terms(&query);
        let store = self.lock_store()?;
        let flags = load_flags(&store, unix_now())?;
        let chats = store.list_inbox_chats(true, LIST_LIMIT)?;
        let hits = store.search_messages_fts(&query, limit)?;
        drop(store);
        Ok(search_result(chats, hits, &terms, &flags, limit))
    }

    pub fn save_draft(
        &self,
        provider: String,
        account_id: String,
        chat_id: String,
        text: String,
    ) -> Result<(), PostboxFfiError> {
        let key = chat_key(&provider, account_id, chat_id)?;
        let store = self.lock_store()?;
        if text.is_empty() {
            store.delete_draft(&key)?;
            return Ok(());
        }
        let draft = Draft {
            chat: key,
            text_body: text,
            reply_to_id: None,
            staged_image_path: None,
            updated_at: unix_now(),
        };
        store.save_draft(&draft)?;
        Ok(())
    }

    pub fn load_draft(
        &self,
        provider: String,
        account_id: String,
        chat_id: String,
    ) -> Result<String, PostboxFfiError> {
        let key = chat_key(&provider, account_id, chat_id)?;
        let draft = self.lock_store()?.load_draft(&key)?;
        Ok(draft.map(|draft| draft.text_body).unwrap_or_default())
    }

    pub fn get_cached_avatar(
        &self,
        provider: String,
        account_id: String,
        chat_id: String,
    ) -> Result<Option<Vec<u8>>, PostboxFfiError> {
        let key = chat_key(&provider, account_id, chat_id)?;
        self.avatars.read(&key).map_err(io_error)
    }

    pub fn fetch_avatar_nonblocking(
        &self,
        provider: String,
        account_id: String,
        chat_id: String,
    ) -> Result<FfiAvatarState, PostboxFfiError> {
        let key = chat_key(&provider, account_id, chat_id)?;
        let client = self.require_hub()?;
        let state = self.block(client.fetch_avatar_state(&key.id))?;
        match state {
            AvatarFetchState::Ready(bytes) => {
                self.avatars.write(&key, &bytes).map_err(io_error)?;
                Ok(FfiAvatarState::Ready { bytes })
            }
            AvatarFetchState::Pending => Ok(FfiAvatarState::Pending),
            AvatarFetchState::Missing => Ok(FfiAvatarState::Missing),
        }
    }

    pub fn load_messages(
        &self,
        provider: String,
        account_id: String,
        chat_id: String,
        limit: u32,
        before_id: Option<String>,
    ) -> Result<Vec<FfiMessage>, PostboxFfiError> {
        let key = chat_key(&provider, account_id, chat_id)?;
        let limit = usize::try_from(limit.clamp(1, 500)).unwrap_or(1);
        let (cursor, hub_before, is_group) = self.message_page_context(&key, before_id)?;
        if let Some(client) = self.lock_hub()?.clone() {
            let page = client.fetch_messages(&key.id, limit, hub_before.as_deref());
            if let Ok(fetched) = self.block(page) {
                let mut rows = Vec::with_capacity(fetched.len());
                for item in &fetched {
                    if postbox_hub::is_real_message(item) {
                        rows.push(item.to_core_message(&key, is_group));
                    }
                }
                if !rows.is_empty() {
                    let mut store = self.lock_store()?;
                    store.upsert_messages_batch(&rows)?;
                    for item in &fetched {
                        if !item.extra_files.is_empty() || item.raw.get("files").is_some() {
                            let id = &item.msg_id;
                            let files = &item.extra_files;
                            store.upsert_message_extra_media(&key, id, files)?;
                        }
                    }
                }
            }
        }
        let store = self.lock_store()?;
        let messages = store.list_messages(&key, limit, cursor.as_ref())?;
        let extra_media = store.list_extra_media_for_chat(&key)?;
        drop(store);
        Ok(thread::to_ffi_messages(&messages, &extra_media))
    }

    #[allow(clippy::too_many_arguments)]
    pub fn send_text_message(
        &self,
        provider: String,
        account_id: String,
        chat_id: String,
        text: String,
        reply_to_id: Option<String>,
        thread_ts: Option<String>,
        reply_broadcast: bool,
        client_id: String,
    ) -> Result<FfiSendResult, PostboxFfiError> {
        let client_id = client_id.trim().to_owned();
        if let Some(cached) = self.lock_confirmed()?.get(&client_id).cloned() {
            return Ok(cached);
        }
        let key = chat_key(&provider, account_id, chat_id)?;
        if !is_valid_client_id(&client_id) {
            return Err(internal("invalid client_id"));
        }
        postbox_hub::valid_text(&text)?;
        if text.trim().is_empty() {
            return Err(internal("message text cannot be empty"));
        }
        let thread_target = thread_ts.filter(|id| !id.is_empty());
        let reply_target = thread_target.or_else(|| reply_to_id.filter(|id| !id.is_empty()));
        if reply_broadcast && !can_broadcast(key.provider, reply_target.as_deref(), false) {
            return Err(internal("reply_broadcast requires a Slack thread target"));
        }
        let now_ms = unix_now_ms();
        let now_iso = thread::format_utc_iso(unix_now());
        let optimistic = optimistic_message(
            &key,
            &client_id,
            &now_iso,
            &text,
            reply_target.clone(),
            reply_broadcast,
        );
        let claimed = self.prepare_outbox_send(
            &key,
            &client_id,
            &text,
            reply_target.clone(),
            reply_broadcast,
            now_ms,
            &optimistic,
        )?;
        let Some(client) = self.lock_hub()?.clone() else {
            let reason = HUB_NOT_CONNECTED;
            self.record_send_failure(&key, &client_id, claimed, &optimistic, 0, reason)?;
            return Err(hub_missing());
        };
        let send = client.send_text(
            &key.id,
            &text,
            reply_target.as_deref(),
            reply_broadcast,
            &client_id,
        );
        match self.block(send) {
            Ok(reply) => {
                let final_id = if reply.msg_id.is_empty() {
                    client_id.clone()
                } else {
                    reply.msg_id.clone()
                };
                let final_ts = if reply.ts.is_empty() {
                    now_iso
                } else {
                    reply.ts.clone()
                };
                let mut confirmed = optimistic;
                confirmed.msg_id = final_id.clone();
                confirmed.ts = final_ts.clone();
                confirmed.read_status = ReadStatus::Sent;
                let message = self
                    .finish_outbox_send(&key, &client_id, claimed, &confirmed, &final_ts, &text)?;
                let result = FfiSendResult {
                    client_id: client_id.clone(),
                    msg_id: final_id,
                    ts: final_ts,
                    status: reply.status,
                    message,
                };
                self.lock_confirmed()?.insert(client_id, result.clone());
                Ok(result)
            }
            Err(err) => {
                let status = match &err {
                    HubError::HttpStatus { status, .. } => *status,
                    _ => 0,
                };
                let detail = err.to_string();
                self.record_send_failure(&key, &client_id, claimed, &optimistic, status, &detail)?;
                Err(PostboxFfiError::from(err))
            }
        }
    }

    pub fn react_to_message(
        &self,
        provider: String,
        account_id: String,
        chat_id: String,
        msg_id: String,
        emoji: String,
        remove: bool,
    ) -> Result<(), PostboxFfiError> {
        let key = chat_key(&provider, account_id, chat_id)?;
        let client = self.require_hub()?;
        let (wire_emoji, wire_remove) = thread::reaction_wire_args(key.provider, &emoji, remove);
        let client_id = new_client_id()?;
        let req = client.react_with_remove(&key.id, &msg_id, &wire_emoji, wire_remove, &client_id);
        self.block(req)?;
        let mut store = self.lock_store()?;
        if let Some(mut msg) = store.get_message(&key, &msg_id)? {
            thread::apply_local_reaction(&mut msg.reactions, key.provider, &emoji, remove);
            store.upsert_message(&msg)?;
        }
        Ok(())
    }

    pub fn delete_message(
        &self,
        provider: String,
        account_id: String,
        chat_id: String,
        msg_id: String,
    ) -> Result<(), PostboxFfiError> {
        let key = chat_key(&provider, account_id, chat_id)?;
        let client = self.require_hub()?;
        let client_id = new_client_id()?;
        self.block(client.delete_message(&key.id, &msg_id, &client_id))?;
        let mut store = self.lock_store()?;
        if let Some(mut msg) = store.get_message(&key, &msg_id)? {
            msg.deleted = true;
            msg.body.clear();
            msg.reactions.clear();
            store.upsert_message(&msg)?;
        }
        Ok(())
    }

    pub fn mark_chat_read(
        &self,
        provider: String,
        account_id: String,
        chat_id: String,
        latest_msg_id: Option<String>,
    ) -> Result<(), PostboxFfiError> {
        let key = chat_key(&provider, account_id, chat_id)?;
        let msg_id = {
            let store = self.lock_store()?;
            if let Some(mut chat) = store.get_chat(&key)? {
                chat.unread_count = 0;
                store.upsert_chat(&chat, unix_now())?;
            }
            resolve_mark_read_id(&store, &key, latest_msg_id)?
        };
        if let Some(client) = self.lock_hub()?.clone() {
            self.block(client.mark_read(&key.id, &msg_id))?;
        }
        Ok(())
    }

    pub fn fetch_slack_permalink(
        &self,
        account_id: String,
        channel_id: String,
        msg_ts: String,
    ) -> Result<String, PostboxFfiError> {
        let chat_id = if channel_id.starts_with("slack:") {
            channel_id
        } else {
            format!("slack:{account_id}:{channel_id}")
        };
        let key = ChatKey::new(Provider::Slack, account_id, chat_id);
        let store = self.lock_store()?;
        let workspace_url = store.get_account_workspace_url(Provider::Slack, &key.account)?;
        let cached = store.get_message(&key, &msg_ts)?;
        drop(store);
        let thread_root = cached.as_ref().and_then(|msg| msg.reply_to_id.as_deref());
        let link = build_slack_permalink(&key, &msg_ts, thread_root, workspace_url.as_deref());
        link.ok_or_else(|| internal("no Slack permalink available for this message"))
    }

    pub fn fetch_media_attachment(
        &self,
        provider: String,
        account_id: String,
        chat_id: String,
        msg_id: String,
        file_index: Option<u32>,
    ) -> Result<FfiMediaResult, PostboxFfiError> {
        let key = chat_key(&provider, account_id, chat_id)?;
        let path = voice::build_media_path(&key.id, &msg_id, file_index)?;
        let eff_id = voice::effective_media_id(&msg_id, file_index);
        let cache_key = voice::media_cache_key(&key, &eff_id);
        let (cached_meta, msg_hint) = {
            let store = self.lock_store()?;
            if store.is_media_gone(&key, &eff_id)? {
                return Ok(FfiMediaResult::Gone);
            }
            let cached = store.get_media_cache(&cache_key)?;
            let hint = store.get_message(&key, &msg_id)?;
            (cached, hint)
        };
        if let Some(entry) = cached_meta {
            let full = self.media_dir.join(&entry.rel_path);
            if full.is_file() {
                let _ = self.lock_store()?.touch_media_cache(&cache_key, unix_now());
                return Ok(FfiMediaResult::Ready {
                    path: full.to_string_lossy().into_owned(),
                    mime: entry.mime_type,
                });
            }
        }
        let cfg = self.require_hub_http()?;
        let outcome = self.block(voice::fetch_media_http(&cfg, &path))?;
        match outcome {
            HttpMediaOutcome::Ready { bytes, mime } => {
                let filename = msg_hint.as_ref().and_then(|m| m.filename.as_deref());
                let kind = msg_hint.as_ref().and_then(|m| m.media_kind);
                let ext = voice::resolve_media_extension(filename, Some(&mime), kind);
                let dir = &self.media_dir;
                let saved = voice::write_cached_media(dir, &cache_key, &ext, &bytes)?;
                let (full_path, rel_path) = saved;
                let entry = MediaCacheEntry {
                    cache_key,
                    sha256: voice::sha256_hex(&bytes),
                    rel_path,
                    mime_type: mime.clone(),
                    byte_size: bytes.len() as u64,
                    last_accessed_at: unix_now(),
                };
                self.lock_store()?.upsert_media_cache(&entry)?;
                Ok(FfiMediaResult::Ready {
                    path: full_path,
                    mime,
                })
            }
            HttpMediaOutcome::Pending => Ok(FfiMediaResult::Pending),
            HttpMediaOutcome::Gone => {
                self.lock_store()?
                    .mark_media_gone(&key, &eff_id, unix_now())?;
                Ok(FfiMediaResult::Gone)
            }
            HttpMediaOutcome::Unavailable { status, message } => {
                Ok(FfiMediaResult::Unavailable { status, message })
            }
        }
    }

    #[allow(clippy::too_many_arguments)]
    pub fn send_media_message(
        &self,
        provider: String,
        account_id: String,
        chat_id: String,
        file_path: String,
        filename: String,
        caption: String,
        reply_to_id: Option<String>,
        ptt: bool,
        client_id: String,
    ) -> Result<FfiSendResult, PostboxFfiError> {
        let client_id = client_id.trim().to_owned();
        if let Some(cached) = self.lock_confirmed()?.get(&client_id).cloned() {
            return Ok(cached);
        }
        let key = chat_key(&provider, account_id, chat_id)?;
        if !is_valid_client_id(&client_id) {
            return Err(internal("invalid client_id"));
        }
        postbox_hub::valid_text(&caption)?;
        let bytes = fs::read(&file_path).map_err(io_error)?;
        if bytes.is_empty() {
            return Err(internal("attachment file cannot be empty"));
        }
        if bytes.len() > MAX_FILE_BYTES {
            return Err(internal("attachment exceeds 64 MiB limit"));
        }
        let wire_name = if ptt {
            voice::validate_transcribe_payload(&bytes, "voice.ogg")?;
            "voice.ogg".to_owned()
        } else {
            let trimmed = filename.trim();
            if trimmed.is_empty() {
                "attachment.bin".to_owned()
            } else {
                trimmed.to_owned()
            }
        };
        let (media_kind, mime_type) = voice::infer_media_kind(&wire_name, ptt);
        let reply_target = reply_to_id.filter(|id| !id.is_empty());
        let now_iso = thread::format_utc_iso(unix_now());
        let mut optimistic = optimistic_message(
            &key,
            &client_id,
            &now_iso,
            &caption,
            reply_target.clone(),
            false,
        );
        optimistic.media_kind = Some(media_kind);
        optimistic.mime_type = Some(mime_type.clone());
        optimistic.filename = Some(wire_name.clone());
        optimistic.file_size = Some(bytes.len() as u64);
        {
            let mut store = self.lock_store()?;
            store.upsert_message(&optimistic)?;
            store.delete_draft(&key)?;
        }
        let Some(client) = self.lock_hub()?.clone() else {
            let mut failed = optimistic;
            failed.read_status = ReadStatus::Failed;
            self.lock_store()?.upsert_message(&failed)?;
            return Err(hub_missing());
        };
        let send_req = SendFileRequest {
            chat: &key.id,
            text: &caption,
            reply_to: reply_target.as_deref().unwrap_or(""),
            client_id: &client_id,
            ptt,
            filename: &wire_name,
            bytes: &bytes,
        };
        match self.block(client.send_file(send_req)) {
            Ok(reply) => {
                let final_id = if reply.msg_id.is_empty() {
                    client_id.clone()
                } else {
                    reply.msg_id.clone()
                };
                let final_ts = if reply.ts.is_empty() {
                    now_iso
                } else {
                    reply.ts.clone()
                };
                let mut confirmed = optimistic;
                confirmed.msg_id = final_id.clone();
                confirmed.ts = final_ts.clone();
                confirmed.read_status = ReadStatus::Sent;
                let preview = if caption.trim().is_empty() {
                    if ptt {
                        "Voice note".to_owned()
                    } else {
                        wire_name.clone()
                    }
                } else {
                    caption.clone()
                };
                let cache_key = voice::media_cache_key(&key, &final_id);
                let ext = voice::resolve_media_extension(
                    Some(&wire_name),
                    Some(&mime_type),
                    Some(media_kind),
                );
                let dir = &self.media_dir;
                let saved = voice::write_cached_media(dir, &cache_key, &ext, &bytes);
                if let Ok((_, rel_path)) = saved {
                    let entry = MediaCacheEntry {
                        cache_key,
                        sha256: voice::sha256_hex(&bytes),
                        rel_path,
                        mime_type,
                        byte_size: bytes.len() as u64,
                        last_accessed_at: unix_now(),
                    };
                    let _ = self.lock_store()?.upsert_media_cache(&entry);
                }
                let message = self
                    .finish_outbox_send(&key, &client_id, None, &confirmed, &final_ts, &preview)?;
                let result = FfiSendResult {
                    client_id: client_id.clone(),
                    msg_id: final_id,
                    ts: final_ts,
                    status: reply.status,
                    message,
                };
                self.lock_confirmed()?.insert(client_id, result.clone());
                Ok(result)
            }
            Err(err) => {
                let mut failed = optimistic;
                failed.read_status = ReadStatus::Failed;
                self.lock_store()?.upsert_message(&failed)?;
                Err(PostboxFfiError::from(err))
            }
        }
    }

    pub fn encode_pcm_to_ogg_opus(
        &self,
        pcm_samples: Vec<i16>,
        sample_rate: u32,
    ) -> Result<Vec<u8>, PostboxFfiError> {
        voice::encode_pcm_to_ogg_opus(&pcm_samples, sample_rate)
    }

    pub fn transcribe_audio(
        &self,
        ogg_bytes: Vec<u8>,
        language: String,
    ) -> Result<String, PostboxFfiError> {
        voice::validate_transcribe_payload(&ogg_bytes, voice::TRANSCRIBE_FILENAME)?;
        let cfg = self.require_hub_http()?;
        self.block(voice::post_transcribe_http(&cfg, &ogg_bytes, &language))
    }

    pub fn get_cached_transcript(
        &self,
        msg_key: String,
    ) -> Result<Option<FfiTranscript>, PostboxFfiError> {
        let store = self.lock_store()?;
        let rec = store.get_transcript_record(&msg_key)?;
        Ok(rec.map(|item| FfiTranscript {
            text: item.raw_text,
            summary: item.formatted_text,
            language: item.language,
        }))
    }

    pub fn save_cached_transcript(
        &self,
        msg_key: String,
        language: String,
        text: String,
        summary: Option<String>,
    ) -> Result<(), PostboxFfiError> {
        let now = unix_now();
        let store = self.lock_store()?;
        let _ = store.cache_raw_transcript(&msg_key, &language, &text, now)?;
        if let Some(formatted) = summary.filter(|s| !s.trim().is_empty()) {
            let _ = store.save_formatted_transcript(&msg_key, &formatted, now)?;
        }
        Ok(())
    }

    pub fn get_voice_position(
        &self,
        provider: String,
        account_id: String,
        chat_id: String,
        msg_id: String,
    ) -> Result<Option<u64>, PostboxFfiError> {
        let key = chat_key(&provider, account_id, chat_id)?;
        let found = self.lock_store()?.get_voice_position(&key, &msg_id)?;
        Ok(found.map(|(pos_ms, _)| pos_ms))
    }

    pub fn save_voice_position(
        &self,
        provider: String,
        account_id: String,
        chat_id: String,
        msg_id: String,
        pos_ms: u64,
        dur_ms: u64,
    ) -> Result<(), PostboxFfiError> {
        let key = chat_key(&provider, account_id, chat_id)?;
        let mut store = self.lock_store()?;
        store.save_voice_position(&key, &msg_id, pos_ms, dur_ms, unix_now())?;
        Ok(())
    }

    pub fn core_version(&self) -> String {
        let ffi = env!("CARGO_PKG_VERSION");
        format!("postbox-ffi {ffi} (postbox-rs {POSTBOX_RS_REV})")
    }
}

impl PostboxEngine {
    fn lock_store(&self) -> Result<MutexGuard<'_, Store>, PostboxFfiError> {
        self.store.lock().map_err(poison_error)
    }

    fn lock_hub(&self) -> Result<MutexGuard<'_, Option<HubClient>>, PostboxFfiError> {
        self.hub.lock().map_err(poison_error)
    }

    fn lock_hub_http(&self) -> Result<MutexGuard<'_, Option<HubHttpConfig>>, PostboxFfiError> {
        self.hub_http.lock().map_err(poison_error)
    }

    fn lock_confirmed(
        &self,
    ) -> Result<MutexGuard<'_, HashMap<String, FfiSendResult>>, PostboxFfiError> {
        self.confirmed_sends.lock().map_err(poison_error)
    }

    fn message_page_context(
        &self,
        key: &ChatKey,
        before_id: Option<String>,
    ) -> Result<(Option<MessageCursor>, Option<String>, bool), PostboxFfiError> {
        let store = self.lock_store()?;
        let is_group = store.get_chat(key)?.is_some_and(|chat| chat.is_group);
        let before = before_id.filter(|id| !id.is_empty());
        let cursor = match before.as_deref() {
            Some(id) => match store.get_message(key, id)? {
                Some(msg) => Some(MessageCursor::from_message(&msg)),
                None => MessageCursor::parse_hub_before_cursor(id),
            },
            None => None,
        };
        let hub_before = cursor.as_ref().map(MessageCursor::to_hub_before_cursor);
        Ok((cursor, hub_before, is_group))
    }

    #[allow(clippy::too_many_arguments)]
    fn prepare_outbox_send(
        &self,
        key: &ChatKey,
        client_id: &str,
        text: &str,
        reply_target: Option<String>,
        reply_broadcast: bool,
        now_ms: i64,
        optimistic: &Message,
    ) -> Result<Option<u64>, PostboxFfiError> {
        let mut store = self.lock_store()?;
        let rec = OutboxRecord::new_text(
            client_id.to_owned(),
            key.clone(),
            text.to_owned(),
            reply_target,
            reply_broadcast,
            now_ms,
        );
        match store.get_outbox(client_id)? {
            None => store.enqueue_outbox(&rec)?,
            Some(existing) if existing.phase == OutboxPhase::Uncertain => {
                return Err(internal("send is already in flight"));
            }
            Some(existing) if existing.phase == OutboxPhase::Held => {
                store.discard_outbox(client_id)?;
                store.enqueue_outbox(&rec)?;
            }
            Some(_) => {}
        }
        store.upsert_message(optimistic)?;
        store.delete_draft(key)?;
        let outbox = store.get_outbox(client_id)?;
        let ready_at = outbox.map_or(now_ms, |r| r.not_before_ms);
        let claim_at = now_ms.max(ready_at);
        let next = store.next_ready_outbox(claim_at)?;
        let serial = if next.is_some_and(|r| r.client_id == client_id) {
            let claimed = store.claim_next_ready_outbox(claim_at)?;
            let matched = claimed.filter(|r| r.client_id == client_id);
            matched.map(|r| r.attempt_serial)
        } else {
            None
        };
        Ok(serial)
    }

    fn finish_outbox_send(
        &self,
        key: &ChatKey,
        client_id: &str,
        claimed_serial: Option<u64>,
        confirmed: &Message,
        final_ts: &str,
        text: &str,
    ) -> Result<FfiMessage, PostboxFfiError> {
        let mut store = self.lock_store()?;
        store.replace_optimistic_message(key, client_id, confirmed)?;
        if let Some(serial) = claimed_serial {
            store.acknowledge_outbox(client_id, serial)?;
        } else {
            store.discard_outbox(client_id)?;
        }
        store.delete_draft(key)?;
        if let Some(mut chat) = store.get_chat(key)? {
            chat.last_msg_ts = final_ts.to_owned();
            chat.last_msg_preview = text.to_owned();
            store.upsert_chat(&chat, unix_now())?;
        }
        let recent = store.list_messages(key, MESSAGE_PAGE, None)?;
        let extra_media = store.list_extra_media_for_chat(key)?;
        drop(store);
        let shaped = thread::to_ffi_messages(&recent, &extra_media);
        let found = shaped.into_iter().find(|m| m.msg_id == confirmed.msg_id);
        let fallback = || {
            let one = std::slice::from_ref(confirmed);
            let list = thread::to_ffi_messages(one, &extra_media);
            list.into_iter().next().unwrap()
        };
        Ok(found.unwrap_or_else(fallback))
    }

    fn record_send_failure(
        &self,
        key: &ChatKey,
        client_id: &str,
        claimed_serial: Option<u64>,
        optimistic: &Message,
        http_status: u16,
        detail: &str,
    ) -> Result<(), PostboxFfiError> {
        let classified = classify_http_outcome(key.provider, false, http_status, false, detail);
        let reason = classified.reason.as_deref().unwrap_or(detail);
        let mut store = self.lock_store()?;
        if let Some(serial) = claimed_serial {
            if classified.outcome == SendOutcome::Held {
                store.mark_outbox_held(client_id, serial, classified.ambiguous, reason)?;
            } else {
                store.mark_outbox_retryable(
                    client_id,
                    serial,
                    classified.ambiguous,
                    reason,
                    unix_now_ms(),
                )?;
            }
        }
        let mut failed = optimistic.clone();
        failed.read_status = ReadStatus::Failed;
        store.upsert_message(&failed)?;
        Ok(())
    }

    fn require_hub(&self) -> Result<HubClient, PostboxFfiError> {
        let client = self.lock_hub()?.clone();
        client.ok_or_else(hub_missing)
    }

    fn require_hub_http(&self) -> Result<HubHttpConfig, PostboxFfiError> {
        let cfg = self.lock_hub_http()?.clone();
        cfg.ok_or_else(hub_missing)
    }

    fn block<F: Future>(&self, future: F) -> F::Output {
        self.runtime.block_on(future)
    }

    fn sync_summary(&self, client: &HubClient) -> Result<HubProbeSummary, PostboxFfiError> {
        let counts = self.refresh_from_hub(client, &[])?;
        Ok(HubProbeSummary {
            normalized_url: client.endpoint().base_url(),
            account_count: counts.accounts,
            chat_count: counts.chats,
        })
    }

    fn refresh_from_hub(
        &self,
        client: &HubClient,
        changed: &[String],
    ) -> Result<SyncCounts, PostboxFfiError> {
        let hub_chats = self.block(client.fetch_archived_and_inbox_chats(MAX_ROWS))?;
        let counts = self.apply_hub_chats(&hub_chats)?;
        self.ingest_messages(client, &hub_chats, changed);
        Ok(counts)
    }

    fn ingest_messages(&self, client: &HubClient, hub_chats: &[HubChat], changed: &[String]) {
        let touched = hub_chats.iter().filter(|c| changed.contains(&c.jid));
        for hub_chat in touched.take(MAX_INGEST_CHATS) {
            let page = client.fetch_messages(&hub_chat.jid, MESSAGE_PAGE, None);
            let Ok(fetched) = self.block(page) else {
                continue;
            };
            let key = hub_chat.chat_key();
            let messages: Vec<Message> = fetched
                .iter()
                .map(|message| message.to_core_message(&key, hub_chat.is_group))
                .collect();
            if let Ok(mut store) = self.lock_store() {
                let _ = store.upsert_messages_batch(&messages);
            }
        }
    }

    fn apply_hub_chats(&self, hub_chats: &[HubChat]) -> Result<SyncCounts, PostboxFfiError> {
        let mut store = self.lock_store()?;
        let mut accounts: BTreeMap<(Provider, String), Account> = BTreeMap::new();
        let mut chats = Vec::with_capacity(hub_chats.len());
        for hub_chat in hub_chats {
            let key = hub_chat.chat_key();
            let cached = store.get_chat(&key)?;
            let archived_local = cached.is_some_and(|chat| chat.archived_local);
            chats.push(hub_chat.to_core_chat(archived_local, false));
            let sort_order = i32::try_from(accounts.len()).unwrap_or(i32::MAX);
            let entry = accounts.entry((key.provider, key.account));
            entry.or_insert_with(|| account_for(hub_chat, sort_order));
        }
        store.upsert_chats_batch(&chats, unix_now())?;
        for account in accounts.values() {
            store.upsert_account(account)?;
        }
        for hub_chat in hub_chats {
            let team_url = hub_chat.team_url.trim();
            if hub_chat.provider == Provider::Slack && !team_url.is_empty() {
                store.set_account_workspace_url(
                    Provider::Slack,
                    &hub_chat.view_account,
                    team_url,
                )?;
            }
        }
        Ok(SyncCounts {
            accounts: saturating_u32(accounts.len()),
            chats: saturating_u32(chats.len()),
        })
    }

    fn write_archived(
        &self,
        key: &ChatKey,
        archived: bool,
        remote: Option<bool>,
    ) -> Result<(), PostboxFfiError> {
        let store = self.lock_store()?;
        let mut chat = cached_chat(&store, key)?;
        chat.archived_local = archived;
        chat.archived_remote = remote.unwrap_or(chat.archived_remote && archived);
        store.upsert_chat(&chat, unix_now())?;
        if !archived {
            store.delete_archive_entry(key)?;
        }
        Ok(())
    }
}

#[allow(deprecated)]
fn install_crypto_provider() {
    CRYPTO_PROVIDER.call_once(|| {
        let provider = rustls::crypto::ring::default_provider();
        let _ = provider.install_default();
    });
}

fn storage_path(db_path: &str) -> Option<&str> {
    let path = db_path.trim();
    let in_memory = path.is_empty() || path == IN_MEMORY_PATH;
    (!in_memory).then_some(path)
}

fn open_store(path: Option<&str>) -> Result<Store, PostboxFfiError> {
    match path {
        Some(path) => Store::open(path).map_err(PostboxFfiError::from),
        None => Store::open_in_memory().map_err(PostboxFfiError::from),
    }
}

fn build_runtime() -> Result<tokio::runtime::Runtime, PostboxFfiError> {
    let mut builder = tokio::runtime::Builder::new_multi_thread();
    builder.worker_threads(2);
    builder.enable_all();
    builder.build().map_err(runtime_error)
}

fn validate_hub(url: &str, token: &str) -> Result<(Endpoint, String), PostboxFfiError> {
    let endpoint = Endpoint::parse(url, true)?;
    let token = token.trim();
    postbox_hub::valid_token(token)?;
    Ok((endpoint, token.to_owned()))
}

fn parse_provider(raw: &str) -> Result<Provider, PostboxFfiError> {
    match Provider::parse(raw) {
        Some(provider) => Ok(provider),
        None => Err(internal(&format!("unknown provider {raw}"))),
    }
}

fn chat_key(provider: &str, account: String, chat: String) -> Result<ChatKey, PostboxFfiError> {
    let provider = parse_provider(provider)?;
    Ok(ChatKey::new(provider, account, chat))
}

fn view_tab(provider: Option<String>, account: Option<String>) -> Result<ViewTab, PostboxFfiError> {
    match (provider, account) {
        (None, None) => Ok(ViewTab::CombinedInbox),
        (Some(provider), Some(account)) => {
            let provider = parse_provider(&provider)?;
            let label = String::new();
            Ok(ViewTab::Account {
                provider,
                account,
                label,
            })
        }
        _ => Err(internal("a view needs both provider and account")),
    }
}

fn cached_chat(store: &Store, key: &ChatKey) -> Result<Chat, PostboxFfiError> {
    match store.get_chat(key)? {
        Some(chat) => Ok(chat),
        None => Err(not_cached("chat", &key.id)),
    }
}

fn account_label_of(
    store: &Store,
    provider: Provider,
    account_id: &str,
) -> Result<String, PostboxFfiError> {
    let accounts = store.list_accounts()?;
    let mut candidates = accounts.into_iter();
    let found = candidates.find(|account| is_account(account, provider, account_id));
    match found {
        Some(account) => Ok(account.label),
        None => Err(not_cached("account", account_id)),
    }
}

fn is_account(account: &Account, provider: Provider, account_id: &str) -> bool {
    account.provider == provider && account.account_id == account_id
}

fn load_flags(store: &Store, now_unix: i64) -> Result<LocalFlags, PostboxFfiError> {
    let archive = store.load_archive_table()?;
    let hibernations = store.list_active_hibernations(now_unix)?;
    Ok(LocalFlags {
        archive,
        hibernations,
    })
}

fn write_hibernation(
    store: &Store,
    target: HibernateTarget,
    wake_at_unix: Option<i64>,
    label: String,
) -> Result<(), PostboxFfiError> {
    let now = unix_now();
    store.prune_expired_hibernations(now)?;
    let Some(wake_at_unix) = wake_at_unix.filter(|wake| *wake > now) else {
        store.delete_hibernation(&target)?;
        return Ok(());
    };
    let rule = HibernateRule {
        target,
        wake_at_unix,
        created_at_unix: now,
        label,
    };
    store.upsert_hibernation(&rule)?;
    Ok(())
}

fn kept_entry(chat: &Chat) -> ArchiveEntry {
    let baseline_ts = archive_baseline(&chat.last_msg_ts, unix_now());
    ArchiveEntry {
        key: chat.key.clone(),
        baseline_ts,
        keep: true,
        checked_unix: 0,
        returned: false,
        phone: false,
        held: false,
        held_ts: String::new(),
    }
}

pub fn visible_in_v1(provider: Provider) -> bool {
    provider != Provider::Sms
}

fn ffi_chat(chat: Chat, flags: &LocalFlags) -> FfiChat {
    let archived = chat.is_archived();
    let archived_forever = flags.is_forever(&chat.key);
    let hibernation = flags.hibernation(&chat.key);
    FfiChat {
        provider: chat.key.provider.as_str().to_owned(),
        account_id: chat.key.account,
        chat_id: chat.key.id,
        title: chat.title,
        is_group: chat.is_group,
        archived,
        archived_forever,
        pinned: chat.pinned,
        unread_count: chat.unread_count,
        last_msg_ts: chat.last_msg_ts,
        last_msg_preview: chat.last_msg_preview,
        hibernated_until: hibernation.map(|found| found.wake_at_unix),
        hibernated_by_workspace: hibernation.is_some_and(|found| found.workspace),
    }
}

fn shape_view(chats: Vec<Chat>, flags: &LocalFlags, tab: FfiInboxTab) -> Vec<FfiChat> {
    let mut out = Vec::with_capacity(chats.len());
    for chat in chats {
        if !visible_in_v1(chat.key.provider) {
            continue;
        }
        let shaped = ffi_chat(chat, flags);
        if in_tab(&shaped, tab) {
            out.push(shaped);
        }
    }
    if tab == FfiInboxTab::Hibernated {
        out.sort_by_key(|chat| chat.hibernated_until);
    }
    out
}

fn in_tab(chat: &FfiChat, tab: FfiInboxTab) -> bool {
    match tab {
        FfiInboxTab::Inbox => chat.hibernated_until.is_none(),
        FfiInboxTab::Hibernated => chat.hibernated_until.is_some(),
        FfiInboxTab::Archived => true,
    }
}

fn summarize_accounts(
    accounts: Vec<Account>,
    chats: &[Chat],
    flags: &LocalFlags,
) -> Vec<FfiAccount> {
    let mut unread: BTreeMap<(Provider, &str), u32> = BTreeMap::new();
    for chat in chats {
        let key = (chat.key.provider, chat.key.account.as_str());
        let total = unread.entry(key).or_insert(0);
        *total = total.saturating_add(chat.unread_count);
    }
    let mut out = Vec::with_capacity(accounts.len());
    for account in accounts {
        if !visible_in_v1(account.provider) {
            continue;
        }
        let key = (account.provider, account.account_id.as_str());
        let unread_count = unread.get(&key).copied().unwrap_or(0);
        let hibernated_until = flags.workspace_wake(account.provider, &account.account_id);
        out.push(FfiAccount {
            provider: account.provider.as_str().to_owned(),
            account_id: account.account_id,
            label: account.label,
            state: account.state,
            unread_count,
            hibernated_until,
        });
    }
    out
}

fn search_terms(query: &str) -> Vec<String> {
    let lowered = query.to_lowercase();
    let mut terms = Vec::new();
    for word in lowered.split(|ch: char| !ch.is_alphanumeric()) {
        if !word.is_empty() {
            terms.push(word.to_owned());
        }
    }
    terms
}

fn matches_terms(chat: &Chat, terms: &[String]) -> bool {
    let text = format!("{} {}", chat.title, chat.last_msg_preview);
    let haystack = text.to_lowercase();
    !terms.is_empty() && terms.iter().all(|term| haystack.contains(term.as_str()))
}

fn search_result(
    mut chats: Vec<Chat>,
    hits: Vec<SearchHit>,
    terms: &[String],
    flags: &LocalFlags,
    limit: usize,
) -> FfiSearchResult {
    chats.retain(|chat| visible_in_v1(chat.key.provider));
    chats.sort_by(compare_combined_inbox);
    let mut titles = BTreeMap::new();
    for chat in &chats {
        titles.insert(chat.key.clone(), chat.title.clone());
    }
    let mut messages = Vec::new();
    for hit in hits {
        if let Some(found) = message_hit(hit, &titles) {
            messages.push(found);
        }
    }
    let mut found = Vec::new();
    for chat in chats {
        if found.len() < limit && matches_terms(&chat, terms) {
            found.push(ffi_chat(chat, flags));
        }
    }
    FfiSearchResult {
        chats: found,
        messages,
    }
}

fn message_hit(hit: SearchHit, titles: &BTreeMap<ChatKey, String>) -> Option<FfiMessageHit> {
    let chat_title = titles.get(&hit.chat)?.clone();
    Some(FfiMessageHit {
        provider: hit.chat.provider.as_str().to_owned(),
        account_id: hit.chat.account,
        chat_id: hit.chat.id,
        chat_title,
        msg_id: hit.msg_id,
        sender_name: hit.sender_name,
        snippet: hit.snippet,
    })
}

fn account_for(hub_chat: &HubChat, sort_order: i32) -> Account {
    Account {
        provider: hub_chat.provider,
        account_id: hub_chat.view_account.clone(),
        label: account_label(hub_chat),
        state: LIVE_STATE.to_owned(),
        sort_order,
        last_event_at: None,
    }
}

fn account_label(hub_chat: &HubChat) -> String {
    let team = hub_chat.team_name.trim();
    if !team.is_empty() {
        return team.to_owned();
    }
    let name = provider_display_name(hub_chat.provider);
    format!("{name} {}", hub_chat.view_account)
}

pub fn provider_display_name(provider: Provider) -> &'static str {
    match provider {
        Provider::Whatsapp => "WhatsApp",
        Provider::Slack => "Slack",
        Provider::Telegram => "Telegram",
        Provider::Signal => "Signal",
        Provider::Sms => "SMS",
    }
}

fn remote_failed(reason: &str) -> FfiRemoteArchive {
    FfiRemoteArchive::Failed {
        reason: reason.to_owned(),
    }
}

fn hub_missing() -> PostboxFfiError {
    PostboxFfiError::HubError(HUB_NOT_CONNECTED.to_owned())
}

fn not_cached(what: &str, id: &str) -> PostboxFfiError {
    PostboxFfiError::StorageError(format!("{what} {id} is not cached"))
}

fn poison_error<T>(_: PoisonError<T>) -> PostboxFfiError {
    internal("engine lock poisoned")
}

fn runtime_error(err: std::io::Error) -> PostboxFfiError {
    internal(&err.to_string())
}

fn io_error(err: std::io::Error) -> PostboxFfiError {
    PostboxFfiError::StorageError(err.to_string())
}

fn internal(message: &str) -> PostboxFfiError {
    PostboxFfiError::InternalError(message.to_owned())
}

fn saturating_u32(value: usize) -> u32 {
    u32::try_from(value).unwrap_or(u32::MAX)
}

fn unix_now() -> i64 {
    let now = SystemTime::now().duration_since(UNIX_EPOCH);
    let secs = now.map(|elapsed| elapsed.as_secs()).unwrap_or(0);
    i64::try_from(secs).unwrap_or(i64::MAX)
}

fn unix_now_ms() -> i64 {
    let now = SystemTime::now().duration_since(UNIX_EPOCH);
    let millis = now.map(|elapsed| elapsed.as_millis()).unwrap_or(0);
    i64::try_from(millis).unwrap_or(i64::MAX)
}

fn new_client_id() -> Result<String, PostboxFfiError> {
    generate_client_id().map_err(|err| internal(&err.to_string()))
}

fn optimistic_message(
    key: &ChatKey,
    client_id: &str,
    ts: &str,
    text: &str,
    reply_to_id: Option<String>,
    reply_broadcast: bool,
) -> Message {
    Message {
        chat: key.clone(),
        msg_id: client_id.to_owned(),
        sender_id: "me".to_owned(),
        sender_name: "You".to_owned(),
        from_me: true,
        ts: ts.to_owned(),
        body: text.to_owned(),
        reply_to_id,
        reply_broadcast,
        media_kind: None,
        mime_type: None,
        filename: None,
        file_size: None,
        reactions: Vec::new(),
        read_status: ReadStatus::Sending,
        deleted: false,
    }
}

fn resolve_mark_read_id(
    store: &Store,
    key: &ChatKey,
    latest_msg_id: Option<String>,
) -> Result<String, PostboxFfiError> {
    if let Some(id) = latest_msg_id.filter(|id| !id.is_empty()) {
        return Ok(id);
    }
    let recent = store.list_messages(key, MESSAGE_PAGE, None)?;
    let mut iter = recent.iter().rev();
    let incoming = iter.find(|msg| !msg.from_me && !msg.deleted);
    Ok(incoming.map(|msg| msg.msg_id.clone()).unwrap_or_default())
}

#[cfg(test)]
mod tests {
    use super::*;
    use postbox_hub::SseEvent;
    use std::io::{Read, Write};
    use std::net::{TcpListener, TcpStream};
    use std::time::Instant;

    const BIZ: &str = "b:491@s.whatsapp.net";
    const SLACK: &str = "slack:T001:C1";
    const TELEGRAM: &str = "telegram:77";
    const SIGNAL: &str = "signal:+10000000000";
    const TOKEN: &str = "test-token";

    type Requests = Arc<Mutex<Vec<String>>>;

    fn engine() -> Arc<PostboxEngine> {
        PostboxEngine::new(IN_MEMORY_PATH.to_owned()).expect("in-memory engine")
    }

    fn synced() -> Arc<PostboxEngine> {
        let engine = engine();
        engine.apply_hub_chats(&fixture()).unwrap();
        engine
    }

    fn hub_chat(provider: Provider, account: &str, jid: &str, unread: u32) -> HubChat {
        HubChat {
            jid: jid.to_owned(),
            provider,
            view_account: account.to_owned(),
            source_account: account.to_owned(),
            team_name: String::new(),
            team_url: String::new(),
            name: format!("Chat {jid}"),
            last_message_ts: "2026-12-01T10:00:00Z".to_owned(),
            last_message_preview: "hello".to_owned(),
            unread: unread > 0,
            unread_count: unread,
            archived: false,
            is_group: false,
            saved: false,
            avatar_hash: None,
            raw: serde_json::Value::Null,
        }
    }

    fn fixture() -> Vec<HubChat> {
        let mut slack = hub_chat(Provider::Slack, "T001", SLACK, 3);
        slack.team_name = "Acme".to_owned();
        slack.is_group = true;
        vec![
            hub_chat(Provider::Whatsapp, "biz", BIZ, 2),
            hub_chat(Provider::Whatsapp, "personal", "p:492@s.whatsapp.net", 0),
            slack,
            hub_chat(Provider::Telegram, "telegram", TELEGRAM, 1),
            hub_chat(Provider::Signal, "signal", SIGNAL, 0),
            hub_chat(Provider::Sms, "sms", "sms:+10000000001", 5),
        ]
    }

    fn query(tab: FfiInboxTab, now_unix: i64) -> FfiViewQuery {
        FfiViewQuery {
            tab,
            provider: None,
            account_id: None,
            unread_only: false,
            now_unix,
        }
    }

    fn account_query(provider: &str, account: &str) -> FfiViewQuery {
        let mut scoped = query(FfiInboxTab::Inbox, unix_now());
        scoped.provider = Some(provider.to_owned());
        scoped.account_id = Some(account.to_owned());
        scoped
    }

    fn list_at(engine: &PostboxEngine, tab: FfiInboxTab, now_unix: i64) -> Vec<FfiChat> {
        engine.list_view(query(tab, now_unix)).unwrap()
    }

    fn list(engine: &PostboxEngine, tab: FfiInboxTab) -> Vec<FfiChat> {
        list_at(engine, tab, unix_now())
    }

    fn inbox(engine: &PostboxEngine) -> Vec<FfiChat> {
        list(engine, FfiInboxTab::Inbox)
    }

    fn ids(chats: &[FfiChat]) -> Vec<&str> {
        chats.iter().map(|chat| chat.chat_id.as_str()).collect()
    }

    fn find<'a>(chats: &'a [FfiChat], id: &str) -> &'a FfiChat {
        chats.iter().find(|chat| chat.chat_id == id).unwrap()
    }

    fn archive(
        engine: &PostboxEngine,
        provider: &str,
        account: &str,
        jid: &str,
        archived: bool,
    ) -> Result<FfiRemoteArchive, PostboxFfiError> {
        let (provider, account) = (provider.to_owned(), account.to_owned());
        engine.archive_chat(provider, account, jid.to_owned(), archived)
    }

    fn forever(engine: &PostboxEngine, provider: &str, account: &str, jid: &str, on: bool) {
        let (provider, account) = (provider.to_owned(), account.to_owned());
        let result = engine.set_archive_forever(provider, account, jid.to_owned(), on);
        result.unwrap();
    }

    fn hibernate(
        engine: &PostboxEngine,
        provider: &str,
        account: &str,
        jid: &str,
        wake_at_unix: Option<i64>,
    ) -> Result<(), PostboxFfiError> {
        let (provider, account) = (provider.to_owned(), account.to_owned());
        engine.hibernate_chat(provider, account, jid.to_owned(), wake_at_unix)
    }

    fn pin(engine: &PostboxEngine, provider: &str, account: &str, jid: &str) -> bool {
        let (provider, account) = (provider.to_owned(), account.to_owned());
        let pinned = engine.toggle_pin_chat(provider, account, jid.to_owned());
        pinned.unwrap()
    }

    fn pin_result(engine: &PostboxEngine, jid: &str) -> Result<bool, PostboxFfiError> {
        let (provider, account) = ("telegram".to_owned(), "telegram".to_owned());
        engine.toggle_pin_chat(provider, account, jid.to_owned())
    }

    fn save_draft(engine: &PostboxEngine, jid: &str, text: &str) {
        let (provider, account) = ("telegram".to_owned(), "telegram".to_owned());
        let result = engine.save_draft(provider, account, jid.to_owned(), text.to_owned());
        result.unwrap();
    }

    fn load_draft(engine: &PostboxEngine, jid: &str) -> String {
        let (provider, account) = ("telegram".to_owned(), "telegram".to_owned());
        let draft = engine.load_draft(provider, account, jid.to_owned());
        draft.unwrap()
    }

    fn cached_avatar(engine: &PostboxEngine, jid: &str) -> Option<Vec<u8>> {
        let (provider, account) = ("whatsapp".to_owned(), "biz".to_owned());
        let cached = engine.get_cached_avatar(provider, account, jid.to_owned());
        cached.unwrap()
    }

    fn fetch_avatar(engine: &PostboxEngine, jid: &str) -> FfiAvatarState {
        let (provider, account) = ("whatsapp".to_owned(), "biz".to_owned());
        let state = engine.fetch_avatar_nonblocking(provider, account, jid.to_owned());
        state.unwrap()
    }

    fn message(key: &ChatKey, id: &str, body: &str) -> Message {
        Message {
            chat: key.clone(),
            msg_id: id.to_owned(),
            sender_id: "u1".to_owned(),
            sender_name: "Alex".to_owned(),
            from_me: false,
            ts: "2026-12-01T10:00:00Z".to_owned(),
            body: body.to_owned(),
            reply_to_id: None,
            reply_broadcast: false,
            media_kind: None,
            mime_type: None,
            filename: None,
            file_size: None,
            reactions: Vec::new(),
            read_status: ReadStatus::None,
            deleted: false,
        }
    }

    fn event(id: u64, kind: &str, chat: &str) -> SseEvent {
        SseEvent {
            id,
            account: String::new(),
            chat: chat.to_owned(),
            ts: String::new(),
            kind: kind.to_owned(),
        }
    }

    fn polled(events: Vec<SseEvent>, last: Option<&str>) -> sse::Polled {
        let last_event_id = last.map(str::to_owned);
        sse::Polled {
            events,
            last_event_id,
        }
    }

    fn http(status: &str, kind: &str, body: &str) -> String {
        let head = format!("HTTP/1.1 {status}\r\nContent-Type: {kind}\r\n");
        let length = format!("Content-Length: {}\r\n", body.len());
        format!("{head}{length}Connection: close\r\n\r\n{body}")
    }

    fn read_head(stream: &mut TcpStream) -> String {
        let mut head = Vec::new();
        let mut byte = [0_u8; 1];
        while !head.ends_with(b"\r\n\r\n") {
            match stream.read(&mut byte) {
                Ok(1) => head.push(byte[0]),
                _ => break,
            }
        }
        let head_str = String::from_utf8_lossy(&head).into_owned();
        let length = content_length(&head_str);
        if length == 0 {
            return head_str;
        }
        let mut body = vec![0_u8; length];
        if stream.read_exact(&mut body).is_ok() {
            let body_str = String::from_utf8_lossy(&body);
            return format!("{head_str}{body_str}");
        }
        head_str
    }

    fn content_length(head: &str) -> usize {
        for line in head.lines() {
            let lower = line.to_ascii_lowercase();
            if let Some(rest) = lower.strip_prefix("content-length:") {
                return rest.trim().parse().unwrap_or(0);
            }
        }
        0
    }

    fn serve_dynamic<F>(handler: F) -> (String, Requests)
    where
        F: Fn(&str, usize) -> String + Send + 'static,
    {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let url = format!("http://{}", listener.local_addr().unwrap());
        let requests: Requests = Arc::default();
        let log = Arc::clone(&requests);
        std::thread::spawn(move || {
            for (index, mut stream) in listener.incoming().flatten().enumerate() {
                let req = read_head(&mut stream);
                let response = handler(&req, index);
                log.lock().unwrap().push(req);
                let _ = stream.write_all(response.as_bytes());
            }
        });
        (url, requests)
    }

    fn respond(routes: &[(&str, String)], head: &str) -> String {
        let route = routes.iter().find(|(path, _)| head.contains(path));
        let fallback = || http("404 Not Found", "text/plain", "");
        route.map_or_else(fallback, |(_, response)| response.clone())
    }

    fn serve(routes: Vec<(&'static str, String)>) -> (String, Requests) {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let url = format!("http://{}", listener.local_addr().unwrap());
        let requests: Requests = Arc::default();
        let log = Arc::clone(&requests);
        std::thread::spawn(move || {
            for mut stream in listener.incoming().flatten() {
                let head = read_head(&mut stream);
                let response = respond(&routes, &head);
                log.lock().unwrap().push(head);
                let _ = stream.write_all(response.as_bytes());
            }
        });
        (url, requests)
    }

    fn empty_chats() -> (&'static str, String) {
        (
            "GET /v1/wazig/chats",
            http("200 OK", "application/json", "[]"),
        )
    }

    fn connected(routes: Vec<(&'static str, String)>) -> (Arc<PostboxEngine>, Requests) {
        let (url, requests) = serve(routes);
        let engine = engine();
        let summary = engine.connect_and_sync_chats(url, TOKEN.to_owned());
        assert_eq!(summary.unwrap().chat_count, 0);
        (engine, requests)
    }

    fn requested(requests: &Requests, path: &str) -> Vec<String> {
        let seen = requests.lock().unwrap();
        let matching = seen.iter().filter(|head| head.contains(path));
        matching.cloned().collect()
    }

    #[test]
    fn validates_https_and_normalizes_the_hub_url() {
        let engine = engine();
        let url = " https://hub.example.invalid/ ".to_owned();
        let normalized = engine.validate_hub_config(url, TOKEN.to_owned());
        assert_eq!(normalized.unwrap(), "https://hub.example.invalid");
        let custom = "https://hub.example.invalid:8443".to_owned();
        let normalized = engine.validate_hub_config(custom, TOKEN.to_owned());
        assert_eq!(normalized.unwrap(), "https://hub.example.invalid:8443");
    }

    #[test]
    fn rejects_plain_http_except_explicit_loopback() {
        let engine = engine();
        let token = || TOKEN.to_owned();
        let remote = engine.validate_hub_config("http://hub.example.invalid".into(), token());
        assert!(matches!(remote, Err(PostboxFfiError::InvalidUrl(_))));
        let loopback = engine.validate_hub_config("http://127.0.0.1:9000".into(), token());
        assert_eq!(loopback.unwrap(), "http://127.0.0.1:9000");
        let path = engine.validate_hub_config("https://hub.example.invalid/x".into(), token());
        assert!(matches!(path, Err(PostboxFfiError::InvalidUrl(_))));
        let scheme = engine.validate_hub_config("hub.example.invalid".into(), token());
        assert!(matches!(scheme, Err(PostboxFfiError::InvalidUrl(_))));
    }

    #[test]
    fn rejects_tokens_outside_printable_ascii_and_trims_whitespace() {
        let engine = engine();
        let url = || "https://hub.example.invalid".to_owned();
        let spaced = engine.validate_hub_config(url(), "bad token".to_owned());
        assert!(matches!(spaced, Err(PostboxFfiError::InvalidToken(_))));
        let empty = engine.validate_hub_config(url(), "   ".to_owned());
        assert!(matches!(empty, Err(PostboxFfiError::InvalidToken(_))));
        let unicode = engine.validate_hub_config(url(), "tök".to_owned());
        assert!(matches!(unicode, Err(PostboxFfiError::InvalidToken(_))));
        let padded = engine.validate_hub_config(url(), "  test-token\n".to_owned());
        assert!(padded.is_ok());
    }

    #[test]
    fn sqlite_store_roundtrips_synced_chats_and_accounts() {
        let engine = engine();
        let counts = engine.apply_hub_chats(&fixture()).unwrap();
        assert_eq!(counts.chats, 6);
        assert_eq!(counts.accounts, 6);
        let chats = inbox(&engine);
        assert_eq!(chats.len(), 5);
        let slack = find(&chats, SLACK);
        assert_eq!(slack.title, "Chat slack:T001:C1");
        assert!(slack.is_group);
        assert_eq!(slack.unread_count, 3);
        assert_eq!(slack.hibernated_until, None);
        let accounts = engine.list_cached_accounts(unix_now()).unwrap();
        let labels: Vec<&str> = accounts.iter().map(|a| a.label.as_str()).collect();
        assert!(labels.contains(&"Acme"));
        assert!(labels.contains(&"WhatsApp biz"));
        let biz = accounts.iter().find(|a| a.account_id == "biz").unwrap();
        assert_eq!(biz.unread_count, 2);
        assert_eq!(biz.state, "live");
        assert_eq!(biz.hibernated_until, None);
    }

    #[test]
    fn file_backed_store_keeps_chats_drafts_and_avatars_across_reopen() {
        let name = format!("postbox-ffi-{}", std::process::id());
        let dir = std::env::temp_dir().join(name);
        std::fs::create_dir_all(&dir).unwrap();
        let path = dir.join("postbox.db").to_string_lossy().into_owned();
        let first = PostboxEngine::new(path.clone()).unwrap();
        first.apply_hub_chats(&fixture()).unwrap();
        save_draft(&first, TELEGRAM, "see you at 9");
        let key = ChatKey::new(Provider::Whatsapp, "biz", BIZ);
        first.avatars.write(&key, b"jpeg").unwrap();
        drop(first);
        let reopened = PostboxEngine::new(path).unwrap();
        assert_eq!(inbox(&reopened).len(), 5);
        assert_eq!(load_draft(&reopened, TELEGRAM), "see you at 9");
        assert_eq!(cached_avatar(&reopened, BIZ), Some(b"jpeg".to_vec()));
        assert_eq!(cached_avatar(&reopened, "b:000@s.whatsapp.net"), None);
        std::fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn archive_toggle_hides_and_restores_a_chat() {
        let engine = synced();
        let outcome = archive(&engine, "telegram", "telegram", TELEGRAM, true).unwrap();
        assert_eq!(outcome, FfiRemoteArchive::LocalOnly);
        assert!(!ids(&inbox(&engine)).contains(&TELEGRAM));
        let archived = list(&engine, FfiInboxTab::Archived);
        assert_eq!(ids(&archived), [TELEGRAM]);
        assert!(archived[0].archived);
        assert!(!archived[0].archived_forever);
        archive(&engine, "telegram", "telegram", TELEGRAM, false).unwrap();
        assert!(ids(&inbox(&engine)).contains(&TELEGRAM));
        assert!(list(&engine, FfiInboxTab::Archived).is_empty());
    }

    #[test]
    fn whatsapp_archive_stays_local_when_the_hub_is_not_connected() {
        let engine = synced();
        let outcome = archive(&engine, "whatsapp", "biz", BIZ, true).unwrap();
        assert!(matches!(outcome, FfiRemoteArchive::Failed { .. }));
        assert!(!ids(&inbox(&engine)).contains(&BIZ));
    }

    #[test]
    fn hub_resync_preserves_archive_forever_pins_and_hibernation() {
        let engine = synced();
        let wake = unix_now() + 3_600;
        archive(&engine, "whatsapp", "biz", BIZ, true).unwrap();
        forever(&engine, "whatsapp", "biz", BIZ, true);
        archive(&engine, "telegram", "telegram", TELEGRAM, true).unwrap();
        assert!(pin(&engine, "slack", "T001", SLACK));
        hibernate(&engine, "signal", "signal", SIGNAL, Some(wake)).unwrap();
        let mut newer = fixture();
        for chat in &mut newer {
            chat.last_message_ts = "2026-12-02T10:00:00Z".to_owned();
            chat.unread_count += 1;
        }
        engine.apply_hub_chats(&newer).unwrap();
        let archived = list(&engine, FfiInboxTab::Archived);
        assert!(find(&archived, BIZ).archived_forever);
        assert!(!find(&archived, TELEGRAM).archived_forever);
        let live = inbox(&engine);
        assert!(find(&live, SLACK).pinned);
        assert!(!ids(&live).contains(&SIGNAL));
        let hibernated = list(&engine, FfiInboxTab::Hibernated);
        assert_eq!(ids(&hibernated), [SIGNAL]);
        assert_eq!(hibernated[0].hibernated_until, Some(wake));
        let accounts = engine.list_cached_accounts(unix_now()).unwrap();
        let biz = accounts.iter().find(|a| a.account_id == "biz").unwrap();
        assert_eq!(biz.unread_count, 0);
    }

    #[test]
    fn unarchive_clears_archive_forever() {
        let engine = synced();
        forever(&engine, "telegram", "telegram", TELEGRAM, true);
        let archived = list(&engine, FfiInboxTab::Archived);
        assert!(find(&archived, TELEGRAM).archived_forever);
        archive(&engine, "telegram", "telegram", TELEGRAM, false).unwrap();
        assert!(ids(&inbox(&engine)).contains(&TELEGRAM));
        archive(&engine, "telegram", "telegram", TELEGRAM, true).unwrap();
        let archived = list(&engine, FfiInboxTab::Archived);
        assert!(!find(&archived, TELEGRAM).archived_forever);
        forever(&engine, "telegram", "telegram", TELEGRAM, true);
        forever(&engine, "telegram", "telegram", TELEGRAM, false);
        let archived = list(&engine, FfiInboxTab::Archived);
        assert!(find(&archived, TELEGRAM).archived);
        assert!(!find(&archived, TELEGRAM).archived_forever);
    }

    #[test]
    fn hibernated_chat_wakes_by_itself_at_its_wake_time() {
        let engine = synced();
        let now = unix_now();
        hibernate(&engine, "telegram", "telegram", TELEGRAM, Some(now + 3_600)).unwrap();
        let inbox_now = list_at(&engine, FfiInboxTab::Inbox, now);
        assert!(!ids(&inbox_now).contains(&TELEGRAM));
        let sleeping = list_at(&engine, FfiInboxTab::Hibernated, now);
        assert_eq!(ids(&sleeping), [TELEGRAM]);
        assert_eq!(sleeping[0].hibernated_until, Some(now + 3_600));
        assert!(!sleeping[0].hibernated_by_workspace);
        let later = now + 3_601;
        let inbox_later = list_at(&engine, FfiInboxTab::Inbox, later);
        assert!(ids(&inbox_later).contains(&TELEGRAM));
        assert!(list_at(&engine, FfiInboxTab::Hibernated, later).is_empty());
    }

    #[test]
    fn wake_now_and_past_wake_times_clear_a_hibernation() {
        let engine = synced();
        let now = unix_now();
        hibernate(&engine, "telegram", "telegram", TELEGRAM, Some(now + 3_600)).unwrap();
        hibernate(&engine, "telegram", "telegram", TELEGRAM, None).unwrap();
        assert!(ids(&inbox(&engine)).contains(&TELEGRAM));
        hibernate(&engine, "telegram", "telegram", TELEGRAM, Some(now - 10)).unwrap();
        assert!(ids(&inbox(&engine)).contains(&TELEGRAM));
        assert!(list(&engine, FfiInboxTab::Hibernated).is_empty());
        let missing = hibernate(&engine, "telegram", "telegram", "telegram:0", None);
        assert!(matches!(missing, Err(PostboxFfiError::StorageError(_))));
    }

    #[test]
    fn workspace_hibernation_hides_every_chat_and_unread_of_that_account() {
        let engine = engine();
        let mut chats = fixture();
        let second = hub_chat(Provider::Whatsapp, "biz", "b:493@s.whatsapp.net", 4);
        chats.push(second);
        engine.apply_hub_chats(&chats).unwrap();
        let now = unix_now();
        let wake = now + 7_200;
        let (provider, account) = ("whatsapp".to_owned(), "biz".to_owned());
        let slept = engine.hibernate_workspace(provider, account, Some(wake));
        slept.unwrap();
        let inbox_now = list_at(&engine, FfiInboxTab::Inbox, now);
        assert!(inbox_now.iter().all(|chat| chat.account_id != "biz"));
        let sleeping = list_at(&engine, FfiInboxTab::Hibernated, now);
        assert_eq!(sleeping.len(), 2);
        assert!(sleeping.iter().all(|chat| chat.hibernated_by_workspace));
        let until: Vec<Option<i64>> = sleeping.iter().map(|c| c.hibernated_until).collect();
        assert_eq!(until, [Some(wake), Some(wake)]);
        let accounts = engine.list_cached_accounts(now).unwrap();
        let biz = accounts.iter().find(|a| a.account_id == "biz").unwrap();
        assert_eq!(biz.hibernated_until, Some(wake));
        assert_eq!(biz.unread_count, 0);
        let (provider, account) = ("whatsapp".to_owned(), "biz".to_owned());
        engine.hibernate_workspace(provider, account, None).unwrap();
        let awake = list_at(&engine, FfiInboxTab::Inbox, now);
        let biz_chats = awake.iter().filter(|chat| chat.account_id == "biz");
        assert_eq!(biz_chats.count(), 2);
        let (provider, account) = ("slack".to_owned(), "T404".to_owned());
        let unknown = engine.hibernate_workspace(provider, account, Some(wake));
        assert!(matches!(unknown, Err(PostboxFfiError::StorageError(_))));
    }

    #[test]
    fn pins_lead_the_account_view_but_not_the_unified_inbox() {
        let engine = engine();
        let mut older = hub_chat(Provider::Slack, "T001", "slack:T001:C2", 0);
        older.last_message_ts = "2026-11-30T09:00:00Z".to_owned();
        let newer = hub_chat(Provider::Slack, "T001", SLACK, 0);
        let other = hub_chat(Provider::Telegram, "telegram", TELEGRAM, 0);
        engine.apply_hub_chats(&[older, newer, other]).unwrap();
        assert!(pin(&engine, "slack", "T001", "slack:T001:C2"));
        let account = engine.list_view(account_query("slack", "T001")).unwrap();
        assert_eq!(ids(&account), ["slack:T001:C2", SLACK]);
        assert!(account[0].pinned);
        let unified = inbox(&engine);
        assert_eq!(unified.len(), 3);
        assert_eq!(unified[2].chat_id, "slack:T001:C2");
        assert!(unified[2].pinned);
        assert!(!pin(&engine, "slack", "T001", "slack:T001:C2"));
        let account = engine.list_view(account_query("slack", "T001")).unwrap();
        assert_eq!(ids(&account), [SLACK, "slack:T001:C2"]);
    }

    #[test]
    fn pinning_stops_at_sixteen_chats() {
        let engine = engine();
        let mut chats = Vec::new();
        for n in 0..17 {
            let id = format!("telegram:{n}");
            chats.push(hub_chat(Provider::Telegram, "telegram", &id, 0));
        }
        engine.apply_hub_chats(&chats).unwrap();
        for n in 0..16 {
            assert!(pin_result(&engine, &format!("telegram:{n}")).unwrap());
        }
        let over = pin_result(&engine, "telegram:16");
        assert!(matches!(over, Err(PostboxFfiError::LimitReached(_))));
        assert!(!pin_result(&engine, "telegram:0").unwrap());
        assert!(pin_result(&engine, "telegram:16").unwrap());
    }

    #[test]
    fn unread_only_and_account_views_filter_the_list() {
        let engine = synced();
        let mut unread = query(FfiInboxTab::Inbox, unix_now());
        unread.unread_only = true;
        let chats = engine.list_view(unread).unwrap();
        assert_eq!(ids(&chats).len(), 3);
        assert!(chats.iter().all(|chat| chat.unread_count > 0));
        let biz = engine.list_view(account_query("whatsapp", "biz")).unwrap();
        assert_eq!(ids(&biz), [BIZ]);
        let mut half = query(FfiInboxTab::Inbox, unix_now());
        half.provider = Some("slack".to_owned());
        let invalid = engine.list_view(half);
        assert!(matches!(invalid, Err(PostboxFfiError::InternalError(_))));
    }

    #[test]
    fn local_search_finds_chat_titles_and_fts_message_snippets() {
        let engine = synced();
        let telegram = ChatKey::new(Provider::Telegram, "telegram", TELEGRAM);
        let sms = ChatKey::new(Provider::Sms, "sms", "sms:+10000000001");
        let rows = [
            message(&telegram, "m1", "The invoice is attached"),
            message(&sms, "m2", "Invoice from the bank"),
        ];
        let mut store = engine.lock_store().unwrap();
        store.upsert_messages_batch(&rows).unwrap();
        drop(store);
        let result = engine.search_local("invoice".to_owned(), 20).unwrap();
        assert_eq!(result.messages.len(), 1);
        let hit = &result.messages[0];
        assert_eq!(hit.chat_id, TELEGRAM);
        assert_eq!(hit.chat_title, "Chat telegram:77");
        assert_eq!(hit.sender_name, "Alex");
        assert!(hit.snippet.contains("[invoice]"));
        let by_title = engine.search_local("slack".to_owned(), 20).unwrap();
        assert_eq!(ids(&by_title.chats), [SLACK]);
        assert!(by_title.messages.is_empty());
        let empty = engine.search_local("  ?! ".to_owned(), 20).unwrap();
        assert!(empty.chats.is_empty());
        assert!(empty.messages.is_empty());
    }

    #[test]
    fn drafts_persist_per_chat_and_clear_when_empty() {
        let engine = synced();
        save_draft(&engine, TELEGRAM, "half-written reply");
        assert_eq!(load_draft(&engine, TELEGRAM), "half-written reply");
        assert_eq!(load_draft(&engine, "telegram:404"), "");
        save_draft(&engine, TELEGRAM, "   ");
        assert_eq!(load_draft(&engine, TELEGRAM), "   ");
        save_draft(&engine, TELEGRAM, "");
        assert_eq!(load_draft(&engine, TELEGRAM), "");
    }

    #[test]
    fn empty_poll_keeps_the_cursor() {
        let batch = sse::into_batch(Some("41".to_owned()), polled(Vec::new(), None));
        assert_eq!(batch.next_last_event_id.as_deref(), Some("41"));
        assert!(!batch.reset_required);
        assert_eq!(batch.event_count, 0);
        assert!(batch.changed_chat_ids.is_empty());
    }

    #[test]
    fn events_advance_the_cursor_and_dedupe_changed_chats() {
        let events = vec![
            event(42, "msg", "c1"),
            event(43, "read", "c1"),
            event(44, "msg", "c2"),
        ];
        let batch = sse::into_batch(Some("41".to_owned()), polled(events, Some("44")));
        assert_eq!(batch.next_last_event_id.as_deref(), Some("44"));
        assert_eq!(batch.changed_chat_ids, ["c1", "c2"]);
        assert_eq!(batch.event_count, 3);
        assert!(!batch.reset_required);
    }

    #[test]
    fn cursor_never_moves_backwards_without_a_reset() {
        let events = vec![event(7, "msg", "c1")];
        let batch = sse::into_batch(Some("41".to_owned()), polled(events, Some("7")));
        assert_eq!(batch.next_last_event_id.as_deref(), Some("41"));
        let first = sse::into_batch(None, polled(vec![event(3, "msg", "c1")], Some("3")));
        assert_eq!(first.next_last_event_id.as_deref(), Some("3"));
    }

    #[test]
    fn reset_event_requires_a_full_resync_and_adopts_the_hub_cursor() {
        let events = vec![event(3, "reset", ""), event(4, "msg", "c1")];
        let batch = sse::into_batch(Some("41".to_owned()), polled(events, Some("4")));
        assert!(batch.reset_required);
        assert_eq!(batch.next_last_event_id.as_deref(), Some("4"));
        assert_eq!(batch.changed_chat_ids, ["c1"]);
    }

    #[test]
    fn hub_calls_fail_cleanly_before_connecting() {
        let engine = synced();
        let poll = engine.poll_sse_once(None, 1_000);
        assert!(matches!(poll, Err(PostboxFfiError::HubError(_))));
        let resync = engine.resync_after_reset();
        assert!(matches!(resync, Err(PostboxFfiError::HubError(_))));
        let (provider, account) = ("whatsapp".to_owned(), "biz".to_owned());
        let avatar = engine.fetch_avatar_nonblocking(provider, account, BIZ.to_owned());
        assert!(matches!(avatar, Err(PostboxFfiError::HubError(_))));
        let bad_cursor = engine.poll_sse_once(Some("abc".to_owned()), 1_000);
        assert!(matches!(bad_cursor, Err(PostboxFfiError::HubError(_))));
    }

    #[test]
    fn poll_sse_once_resumes_from_the_cursor_and_flags_reset() {
        let body = "id: 9\ndata: {\"id\":9,\"kind\":\"reset\"}\n\n";
        let stream = http("200 OK", "text/event-stream", body);
        let routes = vec![empty_chats(), ("GET /v1/wazig/events", stream)];
        let (engine, requests) = connected(routes);
        let batch = engine.poll_sse_once(Some("7".to_owned()), 5_000).unwrap();
        assert!(batch.reset_required);
        assert_eq!(batch.next_last_event_id.as_deref(), Some("9"));
        let events = requested(&requests, "/v1/wazig/events");
        assert_eq!(events.len(), 1);
        assert!(events[0].to_ascii_lowercase().contains("last-event-id: 7"));
        assert_eq!(requested(&requests, "/v1/wazig/chats").len(), 2);
        engine.resync_after_reset().unwrap();
        assert_eq!(requested(&requests, "/v1/wazig/chats").len(), 4);
    }

    #[test]
    fn poll_sse_once_refreshes_chats_after_live_events() {
        let body = "id: 12\ndata: {\"id\":12,\"kind\":\"msg\",\"chat\":\"c1\"}\n\n";
        let stream = http("200 OK", "text/event-stream", body);
        let routes = vec![empty_chats(), ("GET /v1/wazig/events", stream)];
        let (engine, requests) = connected(routes);
        let batch = engine.poll_sse_once(None, 5_000).unwrap();
        assert!(!batch.reset_required);
        assert_eq!(batch.next_last_event_id.as_deref(), Some("12"));
        assert_eq!(batch.changed_chat_ids, ["c1"]);
        let events = requested(&requests, "/v1/wazig/events");
        assert!(!events[0].to_ascii_lowercase().contains("last-event-id"));
        assert_eq!(requested(&requests, "/v1/wazig/chats").len(), 4);
    }

    #[test]
    fn avatar_pending_returns_at_once_instead_of_sleeping() {
        let pending = http("202 Accepted", "text/plain", "");
        let routes = vec![empty_chats(), ("GET /v1/wazig/avatar/", pending)];
        let (engine, requests) = connected(routes);
        let started = Instant::now();
        assert_eq!(fetch_avatar(&engine, BIZ), FfiAvatarState::Pending);
        assert!(started.elapsed() < Duration::from_millis(900));
        assert_eq!(requested(&requests, "/v1/wazig/avatar/").len(), 1);
        assert_eq!(cached_avatar(&engine, BIZ), None);
    }

    #[test]
    fn ready_avatar_is_cached_for_synchronous_reads() {
        let ready = http("200 OK", "image/jpeg", "jpeg-bytes");
        let routes = vec![empty_chats(), ("GET /v1/wazig/avatar/", ready)];
        let (engine, _) = connected(routes);
        let state = fetch_avatar(&engine, BIZ);
        let bytes = b"jpeg-bytes".to_vec();
        assert_eq!(cached_avatar(&engine, BIZ), Some(bytes.clone()));
        assert_eq!(state, FfiAvatarState::Ready { bytes });
    }

    #[test]
    fn missing_avatar_reports_missing() {
        let gone = http("404 Not Found", "text/plain", "");
        let routes = vec![empty_chats(), ("GET /v1/wazig/avatar/", gone)];
        let (engine, _) = connected(routes);
        assert_eq!(fetch_avatar(&engine, BIZ), FfiAvatarState::Missing);
    }

    #[test]
    fn archiving_unknown_chats_or_providers_fails_cleanly() {
        let engine = engine();
        let missing = archive(&engine, "signal", "signal", "nope", true);
        assert!(matches!(missing, Err(PostboxFfiError::StorageError(_))));
        let unknown = archive(&engine, "fax", "a", "b", true);
        assert!(matches!(unknown, Err(PostboxFfiError::InternalError(_))));
    }

    #[test]
    fn sms_is_hidden_from_v1_chats_and_accounts() {
        assert!(!visible_in_v1(Provider::Sms));
        assert!(visible_in_v1(Provider::Whatsapp));
        assert!(visible_in_v1(Provider::Slack));
        assert!(visible_in_v1(Provider::Telegram));
        assert!(visible_in_v1(Provider::Signal));
        let engine = synced();
        let chats = inbox(&engine);
        assert!(chats.iter().all(|chat| chat.provider != "sms"));
        let accounts = engine.list_cached_accounts(unix_now()).unwrap();
        assert!(accounts.iter().all(|account| account.provider != "sms"));
        assert_eq!(accounts.len(), 5);
    }

    #[test]
    fn hub_errors_map_to_ffi_errors() {
        use postbox_hub::HubError as Hub;
        let insecure = PostboxFfiError::from(Hub::InsecureUrl);
        assert!(matches!(insecure, PostboxFfiError::InvalidUrl(_)));
        let body = String::new();
        let unauthorized = PostboxFfiError::from(Hub::HttpStatus { status: 401, body });
        assert!(matches!(unauthorized, PostboxFfiError::InvalidToken(_)));
        let transport = PostboxFfiError::from(Hub::Transport("reset".to_owned()));
        assert!(matches!(transport, PostboxFfiError::HubError(_)));
        let pins = PostboxFfiError::from(StoreError::PinLimitReached);
        assert!(matches!(pins, PostboxFfiError::LimitReached(_)));
    }

    #[test]
    fn core_version_names_the_pinned_postbox_rs_revision() {
        let version = engine().core_version();
        assert!(version.starts_with("postbox-ffi "));
        assert!(version.contains(POSTBOX_RS_REV));
    }

    #[test]
    fn quoted_reply_resolves_whatsapp_prefixes_and_strips_leading_quote_block() {
        let engine = synced();
        let key = ChatKey::new(Provider::Whatsapp, "biz", BIZ);
        let mut first = message(&key, "business:3A9DD001", "Can you send the invoice?");
        first.sender_name = "Dana".to_owned();
        first.ts = "2026-12-01T10:00:00Z".to_owned();

        let quoted_body = "> Can you send the invoice?\n\nSent!";
        let mut second = message(&key, "personal:3A9DD002", quoted_body);
        second.sender_name = "You".to_owned();
        second.from_me = true;
        second.ts = "2026-12-01T10:01:00Z".to_owned();
        second.reply_to_id = Some("3A9DD001".to_owned());

        let mut third = message(&key, "3A9DD003", "Got it, thanks");
        third.sender_name = "Dana".to_owned();
        third.ts = "2026-12-01T10:02:00Z".to_owned();
        third.reply_to_id = Some("personal:3A9DD002".to_owned());

        let mut store = engine.lock_store().unwrap();
        store
            .upsert_messages_batch(&[first, second, third])
            .unwrap();
        drop(store);

        let loaded = engine.load_messages("whatsapp".into(), "biz".into(), BIZ.into(), 50, None);
        let loaded = loaded.unwrap();
        assert_eq!(loaded.len(), 3);
        assert_eq!(loaded[1].body, "Sent!");
        let q1 = loaded[1].quoted.as_ref().unwrap();
        assert_eq!(q1.msg_id, "business:3A9DD001");
        assert_eq!(q1.sender_name.as_deref(), Some("Dana"));
        assert_eq!(q1.snippet, "Can you send the invoice?");

        let q2 = loaded[2].quoted.as_ref().unwrap();
        assert_eq!(q2.msg_id, "personal:3A9DD002");
        assert_eq!(q2.sender_name.as_deref(), Some("You"));
        assert_eq!(q2.snippet, "Sent!");
    }

    #[test]
    fn send_text_message_is_idempotent_by_client_id_and_clears_draft() {
        let send_attempts = Arc::new(Mutex::new(0usize));
        let attempts_ref = Arc::clone(&send_attempts);
        let (url, requests) = serve_dynamic(move |req, _| {
            if req.contains("GET /v1/wazig/chats") {
                return http("200 OK", "application/json", "[]");
            }
            if req.contains("POST /v1/wazig/send") {
                let mut count = attempts_ref.lock().unwrap();
                *count += 1;
                if *count == 1 {
                    return http("500 Internal Server Error", "text/plain", "boom");
                }
                let body = concat!(
                    r#"{"client_id":"0123456789abcdef0123456789abcdef","#,
                    r#""msg_id":"srv-99","ts":"2026-12-02T10:05:00Z","status":"sent"}"#,
                );
                return http("200 OK", "application/json", body);
            }
            http("404 Not Found", "text/plain", "")
        });

        let engine = engine();
        let summary = engine.connect_and_sync_chats(url, TOKEN.to_owned());
        summary.unwrap();
        engine.apply_hub_chats(&fixture()).unwrap();
        save_draft(&engine, TELEGRAM, "draft before send");
        assert_eq!(load_draft(&engine, TELEGRAM), "draft before send");

        let cid = "0123456789abcdef0123456789abcdef".to_owned();
        let failed = engine.send_text_message(
            "telegram".into(),
            "telegram".into(),
            TELEGRAM.into(),
            "Hello world".into(),
            None,
            None,
            false,
            cid.clone(),
        );
        assert!(matches!(failed, Err(PostboxFfiError::HubError(_))));
        assert_eq!(load_draft(&engine, TELEGRAM), "");

        let retry = engine.send_text_message(
            "telegram".into(),
            "telegram".into(),
            TELEGRAM.into(),
            "Hello world".into(),
            None,
            None,
            false,
            cid.clone(),
        );
        let retry = retry.unwrap();
        assert_eq!(retry.msg_id, "srv-99");
        assert_eq!(retry.client_id, cid);
        assert_eq!(retry.message.read_status, "sent");

        let duplicate = engine.send_text_message(
            "telegram".into(),
            "telegram".into(),
            TELEGRAM.into(),
            "Hello world".into(),
            None,
            None,
            false,
            cid.clone(),
        );
        let duplicate = duplicate.unwrap();
        assert_eq!(duplicate.msg_id, "srv-99");

        let sends = requested(&requests, "POST /v1/wazig/send");
        assert_eq!(sends.len(), 2);
        assert!(sends[0].contains(&cid));
        assert!(sends[1].contains(&cid));

        let (p, a) = ("telegram".into(), "telegram".into());
        let loaded = engine.load_messages(p, a, TELEGRAM.into(), 20, None);
        let loaded = loaded.unwrap();
        assert_eq!(loaded.len(), 1);
        assert_eq!(loaded[0].msg_id, "srv-99");
    }

    #[test]
    fn slack_and_whatsapp_reactions_use_provider_removal_semantics() {
        let ok = http("200 OK", "application/json", r#"{"ok":true}"#);
        let routes = vec![empty_chats(), ("POST /v1/wazig/react", ok)];
        let (engine, requests) = connected(routes);
        engine.apply_hub_chats(&fixture()).unwrap();

        let slack_key = ChatKey::new(Provider::Slack, "T001", SLACK);
        let wa_key = ChatKey::new(Provider::Whatsapp, "biz", BIZ);
        let rows = [
            message(&slack_key, "1700000000.123456", "Slack post"),
            message(&wa_key, "wa-1", "WA msg"),
        ];
        let mut store = engine.lock_store().unwrap();
        store.upsert_messages_batch(&rows).unwrap();
        drop(store);

        let r1 = engine.react_to_message(
            "slack".into(),
            "T001".into(),
            SLACK.into(),
            "1700000000.123456".into(),
            "👍".into(),
            false,
        );
        r1.unwrap();
        let r2 = engine.react_to_message(
            "slack".into(),
            "T001".into(),
            SLACK.into(),
            "1700000000.123456".into(),
            "👍".into(),
            true,
        );
        r2.unwrap();
        let r3 = engine.react_to_message(
            "whatsapp".into(),
            "biz".into(),
            BIZ.into(),
            "wa-1".into(),
            "❤️".into(),
            false,
        );
        r3.unwrap();
        let r4 = engine.react_to_message(
            "whatsapp".into(),
            "biz".into(),
            BIZ.into(),
            "wa-1".into(),
            "❤️".into(),
            true,
        );
        r4.unwrap();

        let reacts = requested(&requests, "POST /v1/wazig/react");
        assert_eq!(reacts.len(), 4);
        assert!(reacts[0].contains("\"emoji\":\"👍\""));
        assert!(!reacts[0].contains("\"remove\""));
        assert!(reacts[1].contains("\"emoji\":\"👍\""));
        assert!(reacts[1].contains("\"remove\":true"));
        assert!(reacts[2].contains("\"emoji\":\"❤️\""));
        assert!(!reacts[2].contains("\"remove\""));
        assert!(reacts[3].contains("\"emoji\":\"\""));
        assert!(!reacts[3].contains("\"remove\""));

        let (p, a) = ("slack".into(), "T001".into());
        let slack_msgs = engine.load_messages(p, a, SLACK.into(), 20, None);
        let slack_msgs = slack_msgs.unwrap();
        assert!(slack_msgs[0].reactions.is_empty());
        let wa_msgs = engine.load_messages("whatsapp".into(), "biz".into(), BIZ.into(), 20, None);
        let wa_msgs = wa_msgs.unwrap();
        assert!(wa_msgs[0].reactions.is_empty());
    }

    #[test]
    fn delete_message_mark_chat_read_and_slack_permalink_round_trip() {
        let ok = http("200 OK", "application/json", r#"{"ok":true}"#);
        let routes = vec![
            empty_chats(),
            ("POST /v1/wazig/delete", ok.clone()),
            ("POST /v1/wazig/mark-read", ok),
        ];
        let (engine, requests) = connected(routes);
        let mut chats = fixture();
        chats[2].team_url = "https://acme.slack.com".to_owned();
        engine.apply_hub_chats(&chats).unwrap();

        let slack_key = ChatKey::new(Provider::Slack, "T001", SLACK);
        let root = message(&slack_key, "1700000000.123456", "Root post");
        let mut reply = message(&slack_key, "1700000005.654321", "Thread reply");
        reply.reply_to_id = Some("1700000000.123456".to_owned());
        let mut store = engine.lock_store().unwrap();
        store.upsert_messages_batch(&[root, reply]).unwrap();
        drop(store);

        let root_ts = "1700000000.123456".into();
        let root_link = engine.fetch_slack_permalink("T001".into(), "C1".into(), root_ts);
        let root_link = root_link.unwrap();
        assert_eq!(
            root_link,
            "https://acme.slack.com/archives/C1/p1700000000123456"
        );
        let reply_ts = "1700000005.654321".into();
        let reply_link = engine.fetch_slack_permalink("T001".into(), SLACK.into(), reply_ts);
        let reply_link = reply_link.unwrap();
        let expected_reply = concat!(
            "https://acme.slack.com/archives/C1/p1700000005654321",
            "?thread_ts=1700000000.123456&cid=C1",
        );
        assert_eq!(reply_link, expected_reply);

        let marked = engine.mark_chat_read("slack".into(), "T001".into(), SLACK.into(), None);
        marked.unwrap();
        assert_eq!(find(&inbox(&engine), SLACK).unread_count, 0);
        assert_eq!(requested(&requests, "POST /v1/wazig/mark-read").len(), 1);

        let deleted = engine.delete_message(
            "slack".into(),
            "T001".into(),
            SLACK.into(),
            "1700000005.654321".into(),
        );
        deleted.unwrap();
        let msgs = engine.load_messages("slack".into(), "T001".into(), SLACK.into(), 20, None);
        let msgs = msgs.unwrap();
        let found = msgs.iter().find(|m| m.msg_id == "1700000005.654321");
        assert!(found.unwrap().deleted);
        assert_eq!(requested(&requests, "POST /v1/wazig/delete").len(), 1);
    }

    #[test]
    fn fetch_media_attachment_handles_ready_cache_file_index_410_gone_and_502() {
        let attempts_502 = Arc::new(Mutex::new(0usize));
        let attempts_ref = Arc::clone(&attempts_502);
        let (url, requests) = serve_dynamic(move |req, _| {
            if req.contains("GET /v1/wazig/chats") {
                return http("200 OK", "application/json", "[]");
            }
            if req.contains("GET /v1/wazig/media/slack%3AT001%3AC1/1700.1?file=1 ") {
                return http("200 OK", "image/png", "PNGDATA1");
            }
            if req.contains("GET /v1/wazig/media/telegram%3A77/tg-gone ") {
                return http("410 Gone", "text/plain", "expired");
            }
            if req.contains("GET /v1/wazig/media/telegram%3A77/tg-502 ") {
                let mut count = attempts_ref.lock().unwrap();
                *count += 1;
                if *count == 1 {
                    return http("502 Bad Gateway", "text/plain", "telegram error");
                }
                return http("200 OK", "image/jpeg", "JPGDATA");
            }
            if req.contains("GET /v1/wazig/media/telegram%3A77/tg-pending ") {
                return http("202 Accepted", "text/plain", "");
            }
            http("404 Not Found", "text/plain", "")
        });

        let engine = engine();
        engine
            .connect_and_sync_chats(url, TOKEN.to_owned())
            .unwrap();
        engine.apply_hub_chats(&fixture()).unwrap();

        let fetch = |p: &str, a: &str, c: &str, m: &str, idx: Option<u32>| {
            let res = engine.fetch_media_attachment(p.into(), a.into(), c.into(), m.into(), idx);
            res.unwrap()
        };

        let r1 = fetch("slack", "T001", SLACK, "1700.1", Some(1));
        let path1 = match r1 {
            FfiMediaResult::Ready { path, mime } => {
                assert_eq!(mime, "image/png");
                assert_eq!(fs::read(&path).unwrap(), b"PNGDATA1");
                path
            }
            other => panic!("expected Ready, got {other:?}"),
        };
        let r1_cached = fetch("slack", "T001", SLACK, "1700.1", Some(1));
        assert_eq!(
            r1_cached,
            FfiMediaResult::Ready {
                path: path1,
                mime: "image/png".to_owned(),
            }
        );
        assert_eq!(requested(&requests, "1700.1?file=1").len(), 1);

        let gone1 = fetch("telegram", "telegram", TELEGRAM, "tg-gone", None);
        assert_eq!(gone1, FfiMediaResult::Gone);
        let gone2 = fetch("telegram", "telegram", TELEGRAM, "tg-gone", None);
        assert_eq!(gone2, FfiMediaResult::Gone);
        assert_eq!(requested(&requests, "tg-gone").len(), 1);

        let err502 = fetch("telegram", "telegram", TELEGRAM, "tg-502", None);
        assert!(matches!(
            err502,
            FfiMediaResult::Unavailable { status: 502, .. }
        ));
        let retry502 = fetch("telegram", "telegram", TELEGRAM, "tg-502", None);
        assert!(matches!(retry502, FfiMediaResult::Ready { .. }));

        let pend = fetch("telegram", "telegram", TELEGRAM, "tg-pending", None);
        assert_eq!(pend, FfiMediaResult::Pending);
    }

    #[test]
    fn send_voice_note_and_transcribe_use_ogg_opus_and_android_user_agent() {
        let send_ok = concat!(
            r#"{"client_id":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","#,
            r#""msg_id":"voice-srv-1","ts":"2026-12-02T10:15:00Z","status":"sent"}"#,
        );
        let transcribe_resp = http(
            "200 OK",
            "application/json",
            r#"{"text":"  Hallo Postbox  "}"#,
        );
        let routes = vec![
            empty_chats(),
            (
                "POST /v1/wazig/send",
                http("200 OK", "application/json", send_ok),
            ),
            ("POST /v1/wazig/transcribe", transcribe_resp),
        ];
        let (engine, requests) = connected(routes);
        engine.apply_hub_chats(&fixture()).unwrap();

        let pcm: Vec<i16> = (0..4_800)
            .map(|i| {
                let phase = 2.0 * std::f32::consts::PI * 300.0 * (i as f32) / 48_000.0;
                (phase.sin() * 12_000.0) as i16
            })
            .collect();
        let ogg = engine.encode_pcm_to_ogg_opus(pcm, 48_000).unwrap();
        assert!(ogg.starts_with(b"OggS"));
        assert!(ogg.windows(8).any(|w| w == b"OpusHead"));
        assert!(ogg.windows(8).any(|w| w == b"OpusTags"));

        let text = engine.transcribe_audio(ogg.clone(), "de".into()).unwrap();
        assert_eq!(text, "Hallo Postbox");
        let transcribe_reqs = requested(&requests, "POST /v1/wazig/transcribe");
        assert_eq!(transcribe_reqs.len(), 1);
        let lower_req = transcribe_reqs[0].to_ascii_lowercase();
        assert!(lower_req.contains("user-agent: postbox-android"));
        assert!(lower_req.contains("authorization: bearer test-token"));
        assert!(transcribe_reqs[0].contains("cohere-transcribe-2.0"));
        assert!(transcribe_reqs[0].contains("filename=\"audio.ogg\""));

        let tmp = std::env::temp_dir().join(format!("pb-voice-{}.ogg", std::process::id()));
        fs::write(&tmp, &ogg).unwrap();
        let cid = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa".to_owned();
        let sent = engine.send_media_message(
            "telegram".into(),
            "telegram".into(),
            TELEGRAM.into(),
            tmp.to_string_lossy().into_owned(),
            "ignored.m4a".into(),
            String::new(),
            None,
            true,
            cid.clone(),
        );
        let sent = sent.unwrap();
        let _ = fs::remove_file(&tmp);
        assert_eq!(sent.msg_id, "voice-srv-1");
        assert_eq!(sent.message.media_kind.as_deref(), Some("voice"));
        assert_eq!(sent.message.filename.as_deref(), Some("voice.ogg"));

        let dup = engine.send_media_message(
            "telegram".into(),
            "telegram".into(),
            TELEGRAM.into(),
            "/nonexistent".into(),
            "voice.ogg".into(),
            String::new(),
            None,
            true,
            cid,
        );
        let dup = dup.unwrap();
        assert_eq!(dup.msg_id, "voice-srv-1");

        let send_reqs = requested(&requests, "POST /v1/wazig/send");
        assert_eq!(send_reqs.len(), 1);
        assert!(send_reqs[0].contains("name=\"ptt\"\r\n\r\ntrue\r\n"));
        assert!(send_reqs[0].contains("filename=\"voice.ogg\""));

        let key = "telegram:telegram:telegram:77:voice-srv-1".to_owned();
        let summary = Some("Short summary".to_owned());
        let saved = engine.save_cached_transcript(key.clone(), "de".into(), text, summary.clone());
        saved.unwrap();
        let cached = engine.get_cached_transcript(key).unwrap().unwrap();
        assert_eq!(cached.text, "Hallo Postbox");
        assert_eq!(cached.summary, summary);
        assert_eq!(cached.language, "de");

        let saved_pos = engine.save_voice_position(
            "telegram".into(),
            "telegram".into(),
            TELEGRAM.into(),
            "voice-srv-1".into(),
            4_500,
            14_000,
        );
        saved_pos.unwrap();
        let pos = engine.get_voice_position(
            "telegram".into(),
            "telegram".into(),
            TELEGRAM.into(),
            "voice-srv-1".into(),
        );
        assert_eq!(pos.unwrap(), Some(4_500));
    }
}
