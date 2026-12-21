use postbox_core::{Account, Chat, ChatKey, Provider};
use postbox_hub::{Endpoint, HubChat, HubClient, MAX_ROWS};
use postbox_store::{Store, StoreError};
use std::collections::BTreeMap;
use std::sync::{Arc, Mutex, MutexGuard, Once, PoisonError};
use std::time::{SystemTime, UNIX_EPOCH};

uniffi::setup_scaffolding!();

pub const POSTBOX_RS_REV: &str = "40d1025433c0072840e63f885eab7faeb554557f";

const LIST_LIMIT: usize = 2_000;
const IN_MEMORY_PATH: &str = ":memory:";
const LIVE_STATE: &str = "live";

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
        Self::StorageError(err.to_string())
    }
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiAccount {
    pub provider: String,
    pub account_id: String,
    pub label: String,
    pub state: String,
    pub unread_count: u32,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiChat {
    pub provider: String,
    pub account_id: String,
    pub chat_id: String,
    pub title: String,
    pub is_group: bool,
    pub archived: bool,
    pub pinned: bool,
    pub unread_count: u32,
    pub last_msg_ts: String,
    pub last_msg_preview: String,
}

impl From<Chat> for FfiChat {
    fn from(chat: Chat) -> Self {
        let archived = chat.is_archived();
        Self {
            provider: chat.key.provider.as_str().to_owned(),
            account_id: chat.key.account,
            chat_id: chat.key.id,
            title: chat.title,
            is_group: chat.is_group,
            archived,
            pinned: chat.pinned,
            unread_count: chat.unread_count,
            last_msg_ts: chat.last_msg_ts,
            last_msg_preview: chat.last_msg_preview,
        }
    }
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
    runtime: tokio::runtime::Runtime,
}

#[uniffi::export]
impl PostboxEngine {
    #[uniffi::constructor]
    pub fn new(db_path: String) -> Result<Arc<Self>, PostboxFfiError> {
        install_crypto_provider();
        let store = Mutex::new(open_store(&db_path)?);
        let runtime = build_runtime()?;
        Ok(Arc::new(Self { store, runtime }))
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
        let normalized_url = endpoint.base_url();
        let hub_chats = self.runtime.block_on(fetch_chats(endpoint, token))?;
        let counts = self.apply_hub_chats(&hub_chats)?;
        Ok(HubProbeSummary {
            normalized_url,
            account_count: counts.accounts,
            chat_count: counts.chats,
        })
    }

    pub fn list_cached_chats(
        &self,
        include_archived: bool,
    ) -> Result<Vec<FfiChat>, PostboxFfiError> {
        let store = self.lock_store()?;
        let chats = store.list_inbox_chats(include_archived, LIST_LIMIT)?;
        let visible = visible_chats(chats);
        Ok(visible.into_iter().map(FfiChat::from).collect())
    }

    pub fn list_cached_accounts(&self) -> Result<Vec<FfiAccount>, PostboxFfiError> {
        let store = self.lock_store()?;
        let accounts = store.list_accounts()?;
        let chats = store.list_inbox_chats(false, LIST_LIMIT)?;
        Ok(summarize_accounts(accounts, &chats))
    }

    pub fn archive_chat_local(
        &self,
        provider: String,
        account_id: String,
        chat_id: String,
        archived: bool,
    ) -> Result<(), PostboxFfiError> {
        let provider = parse_provider(&provider)?;
        let key = ChatKey::new(provider, account_id, chat_id);
        let store = self.lock_store()?;
        let Some(mut chat) = store.get_chat(&key)? else {
            let message = format!("chat {} is not cached", key.id);
            return Err(PostboxFfiError::StorageError(message));
        };
        chat.archived_local = archived;
        store.upsert_chat(&chat, unix_now())?;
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
        Ok(SyncCounts {
            accounts: saturating_u32(accounts.len()),
            chats: saturating_u32(chats.len()),
        })
    }
}

async fn fetch_chats(endpoint: Endpoint, token: String) -> Result<Vec<HubChat>, PostboxFfiError> {
    let client = HubClient::new(endpoint, token)?;
    let chats = client.fetch_archived_and_inbox_chats(MAX_ROWS).await?;
    Ok(chats)
}

#[allow(deprecated)]
fn install_crypto_provider() {
    CRYPTO_PROVIDER.call_once(|| {
        let provider = rustls::crypto::ring::default_provider();
        let _ = provider.install_default();
    });
}

fn open_store(db_path: &str) -> Result<Store, PostboxFfiError> {
    let path = db_path.trim();
    if path.is_empty() || path == IN_MEMORY_PATH {
        return Store::open_in_memory().map_err(PostboxFfiError::from);
    }
    Store::open(path).map_err(PostboxFfiError::from)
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

pub fn visible_in_v1(provider: Provider) -> bool {
    provider != Provider::Sms
}

fn visible_chats(chats: Vec<Chat>) -> Vec<Chat> {
    let visible = |chat: &Chat| visible_in_v1(chat.key.provider);
    chats.into_iter().filter(visible).collect()
}

fn summarize_accounts(accounts: Vec<Account>, chats: &[Chat]) -> Vec<FfiAccount> {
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
        out.push(FfiAccount {
            provider: account.provider.as_str().to_owned(),
            account_id: account.account_id,
            label: account.label,
            state: account.state,
            unread_count,
        });
    }
    out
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

fn poison_error<T>(_: PoisonError<T>) -> PostboxFfiError {
    internal("store lock poisoned")
}

fn runtime_error(err: std::io::Error) -> PostboxFfiError {
    internal(&err.to_string())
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

#[cfg(test)]
mod tests {
    use super::*;

    fn engine() -> Arc<PostboxEngine> {
        PostboxEngine::new(IN_MEMORY_PATH.to_owned()).expect("in-memory engine")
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
        let mut slack = hub_chat(Provider::Slack, "T001", "slack:T001:C1", 3);
        slack.team_name = "Acme".to_owned();
        slack.is_group = true;
        vec![
            hub_chat(Provider::Whatsapp, "biz", "b:491@s.whatsapp.net", 2),
            hub_chat(Provider::Whatsapp, "personal", "p:492@s.whatsapp.net", 0),
            slack,
            hub_chat(Provider::Telegram, "telegram", "telegram:77", 1),
            hub_chat(Provider::Signal, "signal", "signal:+10000000000", 0),
            hub_chat(Provider::Sms, "sms", "sms:+10000000001", 5),
        ]
    }

    fn chat_ids(chats: &[FfiChat]) -> Vec<&str> {
        chats.iter().map(|chat| chat.chat_id.as_str()).collect()
    }

    fn archive(
        engine: &PostboxEngine,
        provider: &str,
        account: &str,
        jid: &str,
        archived: bool,
    ) -> Result<(), PostboxFfiError> {
        let (provider, account) = (provider.to_owned(), account.to_owned());
        engine.archive_chat_local(provider, account, jid.to_owned(), archived)
    }

    #[test]
    fn validates_https_and_normalizes_the_hub_url() {
        let engine = engine();
        let url = " https://hub.example.invalid/ ".to_owned();
        let normalized = engine.validate_hub_config(url, "test-token".to_owned());
        assert_eq!(normalized.unwrap(), "https://hub.example.invalid");
        let custom = "https://hub.example.invalid:8443".to_owned();
        let normalized = engine.validate_hub_config(custom, "test-token".to_owned());
        assert_eq!(normalized.unwrap(), "https://hub.example.invalid:8443");
    }

    #[test]
    fn rejects_plain_http_except_explicit_loopback() {
        let engine = engine();
        let token = || "test-token".to_owned();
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
        let chats = engine.list_cached_chats(false).unwrap();
        assert_eq!(chats.len(), 5);
        let slack = chats.iter().find(|c| c.provider == "slack").unwrap();
        assert_eq!(slack.title, "Chat slack:T001:C1");
        assert!(slack.is_group);
        assert_eq!(slack.unread_count, 3);
        let accounts = engine.list_cached_accounts().unwrap();
        let labels: Vec<&str> = accounts.iter().map(|a| a.label.as_str()).collect();
        assert!(labels.contains(&"Acme"));
        assert!(labels.contains(&"WhatsApp biz"));
        let biz = accounts.iter().find(|a| a.account_id == "biz").unwrap();
        assert_eq!(biz.unread_count, 2);
        assert_eq!(biz.state, "live");
    }

    #[test]
    fn file_backed_store_survives_reopen() {
        let name = format!("postbox-ffi-{}", std::process::id());
        let dir = std::env::temp_dir().join(name);
        std::fs::create_dir_all(&dir).unwrap();
        let path = dir.join("postbox.db").to_string_lossy().into_owned();
        let first = PostboxEngine::new(path.clone()).unwrap();
        first.apply_hub_chats(&fixture()).unwrap();
        drop(first);
        let reopened = PostboxEngine::new(path).unwrap();
        assert_eq!(reopened.list_cached_chats(true).unwrap().len(), 5);
        std::fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn archive_local_toggle_hides_and_restores_a_chat() {
        let engine = engine();
        engine.apply_hub_chats(&fixture()).unwrap();
        archive(&engine, "telegram", "telegram", "telegram:77", true).unwrap();
        let inbox = engine.list_cached_chats(false).unwrap();
        assert!(!chat_ids(&inbox).contains(&"telegram:77"));
        let all = engine.list_cached_chats(true).unwrap();
        let archived = all.iter().find(|c| c.chat_id == "telegram:77").unwrap();
        assert!(archived.archived);
        archive(&engine, "telegram", "telegram", "telegram:77", false).unwrap();
        let inbox = engine.list_cached_chats(false).unwrap();
        assert!(chat_ids(&inbox).contains(&"telegram:77"));
    }

    #[test]
    fn hub_resync_preserves_local_archive_flag() {
        let engine = engine();
        engine.apply_hub_chats(&fixture()).unwrap();
        archive(&engine, "whatsapp", "biz", "b:491@s.whatsapp.net", true).unwrap();
        engine.apply_hub_chats(&fixture()).unwrap();
        let inbox = engine.list_cached_chats(false).unwrap();
        assert!(!chat_ids(&inbox).contains(&"b:491@s.whatsapp.net"));
        let accounts = engine.list_cached_accounts().unwrap();
        let biz = accounts.iter().find(|a| a.account_id == "biz").unwrap();
        assert_eq!(biz.unread_count, 0);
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
        let engine = engine();
        engine.apply_hub_chats(&fixture()).unwrap();
        let chats = engine.list_cached_chats(true).unwrap();
        assert!(chats.iter().all(|chat| chat.provider != "sms"));
        let accounts = engine.list_cached_accounts().unwrap();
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
    }

    #[test]
    fn core_version_names_the_pinned_postbox_rs_revision() {
        let version = engine().core_version();
        assert!(version.starts_with("postbox-ffi "));
        assert!(version.contains(POSTBOX_RS_REV));
    }
}
