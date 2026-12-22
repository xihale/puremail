mod category;
mod proxy;
mod stream;

pub use category::{
    BypassSignals, CLASSIFIER_VERSION, Category, SendingSignals, StreamIdentity, classify,
    derive_stream_identity, detect_bypass_signals, is_burst_bypass_subject,
    is_burst_bypass_subject_or_preview,
};
pub use proxy::{HttpProxy, http_proxy_for, http_proxy_url_for, set_http_proxy};
pub use stream::{
    DEFAULT_BURST_THRESHOLD, DEFAULT_BURST_WINDOW_MINUTES, MAX_BURST_WINDOW_MINUTES,
    MIN_BURST_WINDOW_MINUTES, StreamKey, extract_structural_subject_token, normalize_list_id,
    normalize_mailing_list,
};

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, thiserror::Error)]
pub enum Error {
    #[error("network: {0}")]
    Network(String),
    #[error("authentication failed")]
    Auth,
    #[error("server: {0}")]
    Server(String),
    #[error("storage: {0}")]
    Storage(String),
    #[error("not found")]
    NotFound,
    #[error("invalid input: {0}")]
    InvalidInput(String),
    #[error("cancelled")]
    Cancelled,
    #[error("account already added")]
    AccountExists,
}

pub type Result<T> = std::result::Result<T, Error>;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum Security {
    Tls,
    StartTls,
}

impl Security {
    pub fn as_str(self) -> &'static str {
        match self {
            Security::Tls => "tls",
            Security::StartTls => "starttls",
        }
    }

    pub fn parse(value: &str) -> Security {
        if value == "starttls" {
            Security::StartTls
        } else {
            Security::Tls
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Authentication {
    Password,
    Microsoft,
    Google,
    Server,
}

impl Authentication {
    pub fn as_str(self) -> &'static str {
        match self {
            Authentication::Password => "password",
            Authentication::Microsoft => "microsoft",
            Authentication::Google => "google",
            Authentication::Server => "server",
        }
    }

    pub fn parse(value: &str) -> Authentication {
        match value {
            "microsoft" => Authentication::Microsoft,
            "google" => Authentication::Google,
            "server" => Authentication::Server,
            _ => Authentication::Password,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct OAuthServer {
    pub issuer: String,
    pub authorization_endpoint: String,
    pub token_endpoint: String,
    pub client_id: String,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Credential {
    Password(String),
    AccessToken(String),
    OAuthBearer(String),
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ServerEndpoint {
    pub host: String,
    pub port: u16,
    pub security: Security,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ServerConfig {
    pub imap: ServerEndpoint,
    pub smtp: ServerEndpoint,
    pub username: String,
    pub smtp_username: Option<String>,
}

#[derive(Debug, Clone)]
pub struct AccountConfig {
    pub email: String,
    pub display_name: String,
    pub username: String,
    pub smtp_username: Option<String>,
    pub imap: ServerEndpoint,
    pub smtp: ServerEndpoint,
}

#[derive(Debug, Clone)]
pub struct Account {
    pub id: String,
    pub email: String,
    pub display_name: String,
    pub username: String,
    pub smtp_username: Option<String>,
    pub imap: ServerEndpoint,
    pub smtp: ServerEndpoint,
    pub color: u32,
    pub created_at: i64,
    pub authentication: Authentication,
    pub oauth_server: Option<OAuthServer>,
}

impl Account {
    pub fn outgoing_username(&self) -> &str {
        self.smtp_username.as_deref().unwrap_or(&self.username)
    }

    pub fn is_gmail(&self) -> bool {
        self.imap.host.ends_with("gmail.com") || self.imap.host.ends_with("googlemail.com")
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum MailboxRole {
    Inbox,
    Sent,
    Drafts,
    Trash,
    Junk,
    Archive,
    All,
    Flagged,
}

impl MailboxRole {
    pub fn as_str(self) -> &'static str {
        match self {
            MailboxRole::Inbox => "inbox",
            MailboxRole::Sent => "sent",
            MailboxRole::Drafts => "drafts",
            MailboxRole::Trash => "trash",
            MailboxRole::Junk => "junk",
            MailboxRole::Archive => "archive",
            MailboxRole::All => "all",
            MailboxRole::Flagged => "flagged",
        }
    }

    pub fn parse(value: &str) -> Option<MailboxRole> {
        Some(match value {
            "inbox" => MailboxRole::Inbox,
            "sent" => MailboxRole::Sent,
            "drafts" => MailboxRole::Drafts,
            "trash" => MailboxRole::Trash,
            "junk" => MailboxRole::Junk,
            "archive" => MailboxRole::Archive,
            "all" => MailboxRole::All,
            "flagged" => MailboxRole::Flagged,
            _ => return None,
        })
    }

    pub fn is_synced_in_background(self) -> bool {
        !matches!(self, MailboxRole::All | MailboxRole::Flagged)
    }
}

#[derive(Debug, Clone)]
pub struct Mailbox {
    pub id: i64,
    pub account_id: String,
    pub remote_name: String,
    pub name: String,
    pub depth: u32,
    pub parent_id: Option<i64>,
    pub role: Option<MailboxRole>,
    pub selectable: bool,
    pub total_count: u32,
    pub unread_count: u32,
    pub remote_unfetched_unread: u32,
}

#[derive(Debug, Clone)]
pub struct RemoteMailbox {
    pub remote_name: String,
    pub name: String,
    pub depth: u32,
    pub role: Option<MailboxRole>,
    pub selectable: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Address {
    pub name: Option<String>,
    pub email: String,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum Keyword {
    Seen,
    Flagged,
    Answered,
}

impl Keyword {
    pub fn imap_flag(self) -> &'static str {
        match self {
            Keyword::Seen => "\\Seen",
            Keyword::Flagged => "\\Flagged",
            Keyword::Answered => "\\Answered",
        }
    }

    pub fn column(self) -> &'static str {
        match self {
            Keyword::Seen => "is_seen",
            Keyword::Flagged => "is_flagged",
            Keyword::Answered => "is_answered",
        }
    }
}

#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct Flags {
    pub seen: bool,
    pub flagged: bool,
    pub answered: bool,
    pub draft: bool,
    pub deleted: bool,
}

#[derive(Debug, Clone)]
pub struct SearchHit {
    pub email: EmailSummary,
    pub mailbox_id: i64,
}

#[derive(Debug, Clone)]
pub struct EmailSummary {
    pub id: i64,
    pub account_id: String,
    pub thread_id: i64,
    pub subject: Option<String>,
    pub from: Vec<Address>,
    pub to: Vec<Address>,
    pub cc: Vec<Address>,
    pub reply_to: Vec<Address>,
    pub preview: Option<String>,
    pub received_at: i64,
    pub is_seen: bool,
    pub is_flagged: bool,
    pub is_answered: bool,
    pub has_attachment: bool,
    pub original_sender: Option<String>,
    pub list_id: Option<String>,
    pub stream_key: Option<String>,
    pub bypass_signals: BypassSignals,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ThreadAttachmentPreview {
    pub email_id: i64,
    pub index: u32,
    pub filename: String,
    pub mime_type: String,
    pub size: u64,
}

#[derive(Debug, Clone)]
pub struct ThreadSummary {
    pub thread_id: i64,
    pub mailbox_id: i64,
    pub account_id: String,
    pub latest: EmailSummary,
    pub message_count: u32,
    pub unread_count: u32,
    pub is_flagged: bool,
    pub has_attachment: bool,
    pub attachments: Vec<ThreadAttachmentPreview>,
    pub last_received_at: i64,
    pub category: Category,
    pub remind_at: Option<i64>,
    pub reminded: bool,
    pub bypass_signals: BypassSignals,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ThreadScope {
    Unified,
    Mailbox(i64),
}

#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct ThreadFilter {
    pub unread: bool,
    pub flagged: bool,
    pub to_me: bool,
    pub cc_me: bool,
    pub with_attachment: bool,
    pub since: Option<i64>,
    pub account_ids: Vec<String>,
    pub keep_thread_ids: Vec<i64>,
}

#[derive(Debug, Clone)]
pub struct NewMessage {
    pub mailbox_id: i64,
    pub email: EmailSummary,
    pub category: Category,
    pub list_id: Option<String>,
    pub stream_key: Option<String>,
    pub bypass_signals: BypassSignals,
    pub signals: SendingSignals,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct BurstStreamSummary {
    pub account_id: String,
    pub mailbox_id: i64,
    pub stream_key: String,
    pub list_id: Option<String>,
    pub thread_ids: Vec<i64>,
    pub thread_count: u32,
    pub message_count: u32,
    pub latest_received_at: i64,
    pub window_start_at: i64,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum StreamDeliveryMode {
    Instant,
    BurstCoalesced,
    ScheduledDigest,
    Silent,
}

impl StreamDeliveryMode {
    pub fn as_str(self) -> &'static str {
        match self {
            StreamDeliveryMode::Instant => "INSTANT",
            StreamDeliveryMode::BurstCoalesced => "BURST_COALESCED",
            StreamDeliveryMode::ScheduledDigest => "SCHEDULED_DIGEST",
            StreamDeliveryMode::Silent => "SILENT",
        }
    }

    pub fn parse(value: &str) -> StreamDeliveryMode {
        match value {
            "INSTANT" => StreamDeliveryMode::Instant,
            "SCHEDULED_DIGEST" => StreamDeliveryMode::ScheduledDigest,
            "SILENT" => StreamDeliveryMode::Silent,
            _ => StreamDeliveryMode::BurstCoalesced,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct StreamNotificationState {
    pub account_id: String,
    pub stream_key: String,
    pub delivery_mode: StreamDeliveryMode,
    pub window_started_at: i64,
    pub last_alerted_at: i64,
    pub burst_count: u32,
    pub summary_notification_id: i32,
}

#[derive(Debug, Clone)]
pub struct DigestItem {
    pub stream_key: String,
    pub enqueued_at: i64,
    pub scheduled_for: i64,
    pub message: NewMessage,
}

#[derive(Debug, Clone)]
pub struct ThreadPage {
    pub threads: Vec<ThreadSummary>,
    pub next_cursor: Option<String>,
}

pub const DEFAULT_BURST_WINDOW_MS: i64 = 30 * 60 * 1000;
pub const DEFAULT_BURST_MIN_THREADS: u32 = 3;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct BurstBundleConfig {
    pub window_ms: i64,
    pub min_threads: u32,
    pub unbundled_bundle_ids: Vec<String>,
    pub instant_stream_keys: Vec<String>,
}

impl Default for BurstBundleConfig {
    fn default() -> Self {
        Self {
            window_ms: DEFAULT_BURST_WINDOW_MS,
            min_threads: DEFAULT_BURST_MIN_THREADS,
            unbundled_bundle_ids: Vec::new(),
            instant_stream_keys: Vec::new(),
        }
    }
}

#[derive(Debug, Clone)]
pub enum InboxListItem {
    SingleThread {
        thread: ThreadSummary,
    },
    BurstBundle {
        bundle_id: String,
        stream_key: String,
        stream_label: String,
        account_id: String,
        mailbox_id: i64,
        window_start: i64,
        window_end: i64,
        unread_count: u32,
        total_count: u32,
        summary_rollup: String,
        threads: Vec<ThreadSummary>,
    },
}

#[derive(Debug, Clone)]
pub struct InboxListPage {
    pub items: Vec<InboxListItem>,
    pub next_cursor: Option<String>,
    pub raw_thread_count: u32,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Attachment {
    pub index: u32,
    pub filename: String,
    pub mime_type: String,
    pub size: u64,
}

#[derive(Debug, Clone)]
pub struct RenderedBody {
    pub html: Option<String>,
    pub text: String,
    pub bcc: Vec<Address>,
    pub has_remote_content: bool,
    pub attachments: Vec<Attachment>,
    pub unsubscribe: Option<Unsubscribe>,
    pub calendar: Option<String>,
}

#[derive(Debug, Clone)]
pub struct SavedMessage {
    pub subject: String,
    pub from: Vec<Address>,
    pub to: Vec<Address>,
    pub cc: Vec<Address>,
    pub date: Option<i64>,
    pub body: RenderedBody,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Unsubscribe {
    pub https_url: Option<String>,
    pub mailto: Option<String>,
    pub one_click: bool,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum UnsubscribeOutcome {
    Done,
    OpenInBrowser { url: String },
}

pub const MAX_ATTACHMENTS_BYTES: u64 = 26_214_400;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct OutgoingAttachment {
    pub path: String,
    pub filename: String,
    pub mime_type: String,
}

#[derive(Debug, Clone)]
pub struct Draft {
    pub account_id: String,
    pub to: Vec<Address>,
    pub cc: Vec<Address>,
    pub bcc: Vec<Address>,
    pub subject: String,
    pub body_text: String,
    pub body_html: Option<String>,
    pub in_reply_to_email_id: Option<i64>,
    pub draft_email_id: Option<i64>,
    pub attachments: Vec<OutgoingAttachment>,
    pub from: Option<Address>,
    pub calendar: Option<String>,
}

#[derive(Debug, Clone)]
pub struct FetchedMessage {
    pub uid: u32,
    pub flags: Flags,
    pub internal_date: Option<i64>,
    pub size: u32,
    pub headers: ParsedHeaders,
}

#[derive(Debug, Clone, Default)]
pub struct ParsedHeaders {
    pub message_id: Option<String>,
    pub in_reply_to: Option<String>,
    pub references: Vec<String>,
    pub subject: Option<String>,
    pub from: Vec<Address>,
    pub to: Vec<Address>,
    pub cc: Vec<Address>,
    pub reply_to: Vec<Address>,
    pub date: Option<i64>,
    pub has_attachment: bool,
    pub has_calendar: bool,
    pub preview: Option<String>,
    pub signals: SendingSignals,
    pub original_sender: Option<String>,
    pub list_id: Option<String>,
    pub mailing_list: Option<String>,
}

impl ParsedHeaders {
    pub fn thread_root(&self) -> Option<&str> {
        self.references
            .first()
            .map(String::as_str)
            .or(self.in_reply_to.as_deref())
            .or(self.message_id.as_deref())
    }

    pub fn effective_sender(&self) -> Option<&str> {
        self.original_sender
            .as_deref()
            .map(str::trim)
            .filter(|sender| !sender.is_empty())
            .or_else(|| {
                self.from
                    .first()
                    .map(|address| address.email.trim())
                    .filter(|sender| !sender.is_empty())
            })
    }

    pub fn normalized_list_id(&self) -> Option<String> {
        self.list_id
            .as_deref()
            .and_then(normalize_list_id)
            .or_else(|| {
                self.mailing_list
                    .as_deref()
                    .and_then(normalize_mailing_list)
            })
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum SyncErrorKind {
    Network,
    Auth,
    Server,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum SyncStatus {
    Idle {
        last_synced_at: Option<i64>,
    },
    Syncing,
    Failed {
        kind: SyncErrorKind,
        message: String,
    },
    Offline,
}

#[derive(Clone, PartialEq, Eq)]
pub enum CoreEvent {
    MailboxesChanged {
        mailbox_ids: Vec<i64>,
    },
    AccountsChanged,
    SyncState {
        account_id: String,
        status: SyncStatus,
    },
    AuthRequired {
        account_id: String,
    },
    OpFailed {
        account_id: String,
        message: String,
    },
    SecretChanged {
        account_id: String,
        secret: String,
    },
    NewMail {
        account_id: String,
    },
}

impl std::fmt::Debug for CoreEvent {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::MailboxesChanged { mailbox_ids } => f
                .debug_struct("MailboxesChanged")
                .field("mailbox_ids", mailbox_ids)
                .finish(),
            Self::AccountsChanged => write!(f, "AccountsChanged"),
            Self::SyncState { account_id, status } => f
                .debug_struct("SyncState")
                .field("account_id", account_id)
                .field("status", status)
                .finish(),
            Self::AuthRequired { account_id } => f
                .debug_struct("AuthRequired")
                .field("account_id", account_id)
                .finish(),
            Self::OpFailed {
                account_id,
                message,
            } => f
                .debug_struct("OpFailed")
                .field("account_id", account_id)
                .field("message", message)
                .finish(),
            Self::SecretChanged { account_id, .. } => f
                .debug_struct("SecretChanged")
                .field("account_id", account_id)
                .field("secret", &"[REDACTED]")
                .finish(),
            Self::NewMail { account_id } => f
                .debug_struct("NewMail")
                .field("account_id", account_id)
                .finish(),
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct BodyCacheStats {
    pub body_count: u64,
    pub body_bytes: u64,
    pub email_count: u64,
    pub database_bytes: u64,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub enum StreamScopeKind {
    Stream,
    Sender,
    Domain,
    Category,
}

impl StreamScopeKind {
    pub fn as_str(self) -> &'static str {
        match self {
            StreamScopeKind::Stream => "stream",
            StreamScopeKind::Sender => "sender",
            StreamScopeKind::Domain => "domain",
            StreamScopeKind::Category => "category",
        }
    }

    pub fn parse(value: &str) -> Option<StreamScopeKind> {
        match value.trim().to_ascii_lowercase().as_str() {
            "stream" => Some(StreamScopeKind::Stream),
            "sender" => Some(StreamScopeKind::Sender),
            "domain" => Some(StreamScopeKind::Domain),
            "category" => Some(StreamScopeKind::Category),
            _ => None,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub enum DeliveryMode {
    Instant,
    BurstCoalesced,
    ScheduledDigest,
    SilentInInbox,
}

impl DeliveryMode {
    pub fn as_str(self) -> &'static str {
        match self {
            DeliveryMode::Instant => "Instant",
            DeliveryMode::BurstCoalesced => "BurstCoalesced",
            DeliveryMode::ScheduledDigest => "ScheduledDigest",
            DeliveryMode::SilentInInbox => "SilentInInbox",
        }
    }

    pub fn parse(value: &str) -> Option<DeliveryMode> {
        match value.trim() {
            "Instant" | "instant" => Some(DeliveryMode::Instant),
            "BurstCoalesced" | "burst_coalesced" => Some(DeliveryMode::BurstCoalesced),
            "ScheduledDigest" | "scheduled_digest" => Some(DeliveryMode::ScheduledDigest),
            "SilentInInbox" | "silent_in_inbox" => Some(DeliveryMode::SilentInInbox),
            _ => None,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct StreamRule {
    pub id: i64,
    pub account_id: Option<String>,
    pub scope_kind: StreamScopeKind,
    pub scope_value: String,
    pub delivery_mode: DeliveryMode,
    pub updated_at: i64,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub struct ThreadKey {
    pub mailbox_id: i64,
    pub thread_id: i64,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ThreadRelocation {
    pub mailbox_id: i64,
    pub email_ids: Vec<i64>,
    pub target_mailbox_id: Option<i64>,
}

pub fn normalize_stream_scope_value(value: &str) -> String {
    value.trim().to_lowercase()
}

/// Resolves the effective [DeliveryMode] in strict precedence order:
/// 1. `stream` (exact normalized stream key)
/// 2. `sender` (exact normalized sender email)
/// 3. `domain` (sender domain)
/// 4. `category` (lowercase category name)
/// 5. default `DeliveryMode::BurstCoalesced`
///
/// At each precedence tier, a rule scoped to `account_id` takes precedence over a
/// global rule (`account_id: None`), while rules for other accounts are ignored.
pub fn resolve_delivery_mode(
    account_id: &str,
    stream_key: Option<&str>,
    sender_email: Option<&str>,
    category: Category,
    rules: &[StreamRule],
) -> DeliveryMode {
    let normalized_stream = stream_key
        .map(normalize_stream_scope_value)
        .filter(|value| !value.is_empty());
    let normalized_sender = sender_email
        .map(normalize_stream_scope_value)
        .filter(|value| !value.is_empty());
    let normalized_domain = normalized_sender
        .as_deref()
        .and_then(|email| email.rsplit_once('@').map(|(_, domain)| domain.to_string()))
        .filter(|domain| !domain.is_empty());
    let category_value = match category {
        Category::Primary => "primary",
        Category::Transactions => "transactions",
        Category::Updates => "updates",
        Category::Promotions => "promotions",
    };

    let find_match = |kind: StreamScopeKind, target: &str| -> Option<DeliveryMode> {
        let mut global_match = None;
        for rule in rules {
            if rule.scope_kind != kind || rule.scope_value != target {
                continue;
            }
            match rule.account_id.as_deref() {
                Some(rule_account) if rule_account == account_id => return Some(rule.delivery_mode),
                None => global_match = Some(rule.delivery_mode),
                Some(_) => {}
            }
        }
        global_match
    };

    if let Some(stream) = normalized_stream.as_deref()
        && let Some(mode) = find_match(StreamScopeKind::Stream, stream)
    {
        return mode;
    }
    if let Some(sender) = normalized_sender.as_deref()
        && let Some(mode) = find_match(StreamScopeKind::Sender, sender)
    {
        return mode;
    }
    if let Some(domain) = normalized_domain.as_deref()
        && let Some(mode) = find_match(StreamScopeKind::Domain, domain)
    {
        return mode;
    }
    if let Some(mode) = find_match(StreamScopeKind::Category, category_value) {
        return mode;
    }
    DeliveryMode::BurstCoalesced
}

pub fn now_millis() -> i64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|duration| duration.as_millis() as i64)
        .unwrap_or_default()
}
