mod category;
mod proxy;
mod stream;

pub use category::{
    BypassSignals, CLASSIFIER_VERSION, Category, SendingSignals, classify, detect_bypass_signals,
    is_burst_bypass_subject, is_burst_bypass_subject_or_preview,
};
pub use proxy::{HttpProxy, http_proxy_for, http_proxy_url_for, set_http_proxy};
pub use stream::{
    StreamKey, extract_structural_subject_token, normalize_list_id, normalize_mailing_list,
    stream_display_label,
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

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ConnectionStageStatus {
    Authenticated,
    Reachable,
    Failed,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ConnectionErrorKind {
    Network,
    Auth,
    Server,
    InvalidInput,
    Timeout,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ConnectionStageResult {
    pub status: ConnectionStageStatus,
    pub error_kind: Option<ConnectionErrorKind>,
    pub detail: Option<String>,
}

impl ConnectionStageResult {
    pub fn authenticated() -> Self {
        Self {
            status: ConnectionStageStatus::Authenticated,
            error_kind: None,
            detail: None,
        }
    }

    pub fn reachable() -> Self {
        Self {
            status: ConnectionStageStatus::Reachable,
            error_kind: None,
            detail: None,
        }
    }

    pub fn timed_out() -> Self {
        Self {
            status: ConnectionStageStatus::Failed,
            error_kind: Some(ConnectionErrorKind::Timeout),
            detail: None,
        }
    }

    pub fn from_error(error: Error) -> Self {
        let (error_kind, detail) = match error {
            Error::Auth => (ConnectionErrorKind::Auth, None),
            Error::Network(message) => {
                let kind = if message.to_ascii_lowercase().contains("timed out") {
                    ConnectionErrorKind::Timeout
                } else {
                    ConnectionErrorKind::Network
                };
                (kind, Some(message.chars().take(200).collect()))
            }
            Error::Server(message) => (
                ConnectionErrorKind::Server,
                Some(message.chars().take(200).collect()),
            ),
            Error::InvalidInput(message) => (
                ConnectionErrorKind::InvalidInput,
                Some(message.chars().take(200).collect()),
            ),
            Error::Storage(message) => (
                ConnectionErrorKind::Server,
                Some(message.chars().take(200).collect()),
            ),
            Error::NotFound | Error::Cancelled | Error::AccountExists => {
                (ConnectionErrorKind::Server, None)
            }
        };
        Self {
            status: ConnectionStageStatus::Failed,
            error_kind: Some(error_kind),
            detail,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ConnectionTestResult {
    pub imap: ConnectionStageResult,
    pub smtp: ConnectionStageResult,
    pub oauth_issuer: Option<String>,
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
    pub is_draft: bool,
    pub has_attachment: bool,
    pub original_sender: Option<String>,
    pub list_id: Option<String>,
    pub stream_key: Option<String>,
    pub bypass_signals: BypassSignals,
    pub category: Category,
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

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub struct ThreadRef {
    pub mailbox_id: i64,
    pub thread_id: i64,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ThreadScope {
    Unified,
    Mailbox(i64),
    Snoozed,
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

#[derive(Debug, Clone, PartialEq, Eq, Hash)]
pub struct StreamStateKey {
    pub account_id: String,
    pub stream_key: String,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct StreamNotificationState {
    pub account_id: String,
    pub stream_key: String,
    pub window_started_at: i64,
    pub last_alerted_at: i64,
    pub burst_count: u32,
    pub summary_notification_id: i32,
    pub recent_subjects: Vec<String>,
    pub burst_email_ids: Vec<i64>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DigestEnqueueItem {
    pub account_id: String,
    pub email_id: i64,
    pub stream_key: String,
    pub thread_id: i64,
    pub mailbox_id: i64,
    pub category: Category,
    pub scheduled_for: i64,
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

/// Canonical stream-scoped unbundle key independent of mutable cluster timestamps.
pub fn stream_unbundle_key(account_id: &str, mailbox_id: i64, stream_key: &str) -> String {
    format!("burst:{account_id}:{mailbox_id}:{stream_key}")
}

#[derive(Debug, Clone, PartialEq, Eq, Hash)]
pub struct InstantStreamRule {
    pub account_id: Option<String>,
    pub stream_key: String,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct BurstBundleConfig {
    pub window_ms: i64,
    pub min_threads: u32,
    pub unbundled_bundle_ids: Vec<String>,
    pub instant_stream_rules: Vec<InstantStreamRule>,
}

impl BurstBundleConfig {
    pub fn is_stream_instant(&self, account_id: &str, stream_key: &str) -> bool {
        self.instant_stream_rules.iter().any(|rule| {
            rule.stream_key == stream_key
                && rule
                    .account_id
                    .as_deref()
                    .is_none_or(|rule_account_id| rule_account_id == account_id)
        })
    }
}

impl Default for BurstBundleConfig {
    fn default() -> Self {
        Self {
            window_ms: DEFAULT_BURST_WINDOW_MS,
            min_threads: DEFAULT_BURST_MIN_THREADS,
            unbundled_bundle_ids: Vec::new(),
            instant_stream_rules: Vec::new(),
        }
    }
}

#[derive(Debug, Clone)]
pub enum InboxListItem {
    SingleThread {
        thread: Box<ThreadSummary>,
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

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum OutboxStatus {
    Scheduled,
    Queued,
    Sending,
    Failed,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct OutboxMessage {
    pub id: i64,
    pub account_id: String,
    pub recipients: Vec<String>,
    pub subject: String,
    pub created_at: i64,
    pub scheduled_at: Option<i64>,
    pub status: OutboxStatus,
    pub attempts: u32,
    pub last_error: Option<String>,
    pub in_flight: bool,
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
    OutboxChanged {
        account_id: Option<String>,
        failed_count: u32,
        failed_op_id: Option<i64>,
        failed_subject: Option<String>,
        failed_recipient: Option<String>,
        error_message: Option<String>,
    },
    SecretChanged {
        account_id: String,
        secret: String,
    },
    NewMail {
        account_id: String,
    },
    DraftSaved {
        account_id: String,
        email_id: i64,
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
            Self::OutboxChanged {
                account_id,
                failed_count,
                failed_op_id,
                failed_subject,
                failed_recipient,
                error_message,
            } => f
                .debug_struct("OutboxChanged")
                .field("account_id", account_id)
                .field("failed_count", failed_count)
                .field("failed_op_id", failed_op_id)
                .field("failed_subject", failed_subject)
                .field("failed_recipient", failed_recipient)
                .field("error_message", error_message)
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
            Self::DraftSaved {
                account_id,
                email_id,
            } => f
                .debug_struct("DraftSaved")
                .field("account_id", account_id)
                .field("email_id", email_id)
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
    Block,
}

impl DeliveryMode {
    pub fn as_str(self) -> &'static str {
        match self {
            DeliveryMode::Instant => "Instant",
            DeliveryMode::BurstCoalesced => "BurstCoalesced",
            DeliveryMode::ScheduledDigest => "ScheduledDigest",
            DeliveryMode::SilentInInbox => "SilentInInbox",
            DeliveryMode::Block => "Block",
        }
    }

    pub fn parse(value: &str) -> Option<DeliveryMode> {
        match value.trim() {
            "Instant" | "instant" => Some(DeliveryMode::Instant),
            "BurstCoalesced" | "burst_coalesced" => Some(DeliveryMode::BurstCoalesced),
            "ScheduledDigest" | "scheduled_digest" => Some(DeliveryMode::ScheduledDigest),
            "SilentInInbox" | "silent_in_inbox" => Some(DeliveryMode::SilentInInbox),
            "Block" | "block" => Some(DeliveryMode::Block),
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

/// Resolves the effective [DeliveryMode] using block-first precedence:
/// 0. Active `sender` `DeliveryMode::Block` rule (global or scoped to `account_id`) always wins
///    over any cadence rule so blocking a sender silences notifications reliably.
/// 1. `stream` (exact normalized stream key)
/// 2. `sender` (exact normalized sender email)
/// 3. `domain` (sender domain)
/// 4. `category` (lowercase category name)
/// 5. default `DeliveryMode::BurstCoalesced`
///
/// At each non-block precedence tier, a rule scoped to `account_id` takes precedence over a
/// global rule (`account_id: None`), while rules for other accounts are ignored.
pub fn resolve_delivery_mode(
    account_id: &str,
    stream_key: Option<&str>,
    sender_email: Option<&str>,
    category: Category,
    rules: &[StreamRule],
) -> DeliveryMode {
    let normalized_account_id = account_id.trim();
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

    let has_active_sender_block = normalized_sender.as_deref().is_some_and(|sender| {
        rules.iter().any(|rule| {
            rule.scope_kind == StreamScopeKind::Sender
                && rule.delivery_mode == DeliveryMode::Block
                && normalize_stream_scope_value(&rule.scope_value) == sender
                && match rule
                    .account_id
                    .as_deref()
                    .map(str::trim)
                    .filter(|value| !value.is_empty())
                {
                    None => true,
                    Some(rule_account) => {
                        !normalized_account_id.is_empty() && rule_account == normalized_account_id
                    }
                }
        })
    });
    if has_active_sender_block {
        return DeliveryMode::Block;
    }

    let find_match = |kind: StreamScopeKind, target: &str| -> Option<DeliveryMode> {
        let mut global_match = None;
        for rule in rules {
            if rule.scope_kind != kind || rule.scope_value != target {
                continue;
            }
            match rule.account_id.as_deref() {
                Some(rule_account) if rule_account == account_id => {
                    return Some(rule.delivery_mode);
                }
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

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct SearchDate {
    pub year: i32,
    pub month: u32,
    pub day: u32,
}

impl SearchDate {
    pub fn parse(value: &str) -> Option<SearchDate> {
        let trimmed = value.trim();
        let sep = if trimmed.contains('-') {
            '-'
        } else if trimmed.contains('/') {
            '/'
        } else {
            return None;
        };
        let mut parts = trimmed.split(sep);
        let year: i32 = parts.next()?.parse().ok()?;
        let month: u32 = parts.next()?.parse().ok()?;
        let day: u32 = parts.next()?.parse().ok()?;
        if parts.next().is_some() {
            return None;
        }
        if !(1970..=9999).contains(&year) || !(1..=12).contains(&month) {
            return None;
        }
        let max_day = days_in_month(year, month);
        if day < 1 || day > max_day {
            return None;
        }
        Some(SearchDate { year, month, day })
    }

    /// Returns UTC start-of-day (00:00:00.000 UTC) in Unix epoch milliseconds.
    pub fn to_utc_millis(self) -> i64 {
        days_from_civil(self.year, self.month, self.day) * 86_400_000
    }

    /// Formats as IMAP date string `DD-Mon-YYYY` (RFC 3501).
    pub fn to_imap_date(self) -> String {
        const MONTHS: [&str; 12] = [
            "Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec",
        ];
        let month_name = MONTHS[(self.month.saturating_sub(1) as usize).min(11)];
        format!("{:02}-{month_name}-{:04}", self.day, self.year)
    }
}

fn is_leap_year(year: i32) -> bool {
    (year % 4 == 0 && year % 100 != 0) || (year % 400 == 0)
}

fn days_in_month(year: i32, month: u32) -> u32 {
    match month {
        1 | 3 | 5 | 7 | 8 | 10 | 12 => 31,
        4 | 6 | 9 | 11 => 30,
        2 => {
            if is_leap_year(year) {
                29
            } else {
                28
            }
        }
        _ => 0,
    }
}

/// Howard Hinnant's algorithm: days since 1970-01-01 from proleptic Gregorian civil date.
fn days_from_civil(year: i32, month: u32, day: u32) -> i64 {
    let y = i64::from(year) - if month <= 2 { 1 } else { 0 };
    let era = if y >= 0 { y } else { y - 399 } / 400;
    let yoe = y - era * 400;
    let m = i64::from(month);
    let d = i64::from(day);
    let doy = (153 * (m + if m > 2 { -3 } else { 9 }) + 2) / 5 + d - 1;
    let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
    era * 146_097 + doe - 719_468
}

#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct ParsedSearchQuery {
    pub terms: Vec<String>,
    pub from: Vec<String>,
    pub to: Vec<String>,
    pub has_attachment: bool,
    pub is_unread: Option<bool>,
    pub is_starred: bool,
    pub before: Option<SearchDate>,
    pub after: Option<SearchDate>,
}

impl ParsedSearchQuery {
    pub fn parse(raw: &str) -> ParsedSearchQuery {
        let mut parsed = ParsedSearchQuery::default();
        for token in tokenize_search_query(raw) {
            if let Some((prefix, value)) = split_operator(&token) {
                let value = unquote(value).trim();
                if value.is_empty() {
                    continue;
                }
                match prefix.to_ascii_lowercase().as_str() {
                    "from" => {
                        parsed.from.push(value.to_owned());
                        continue;
                    }
                    "to" => {
                        parsed.to.push(value.to_owned());
                        continue;
                    }
                    "has" => {
                        if value.eq_ignore_ascii_case("attachment")
                            || value.eq_ignore_ascii_case("attachments")
                        {
                            parsed.has_attachment = true;
                            continue;
                        }
                    }
                    "is" => {
                        if value.eq_ignore_ascii_case("unread") {
                            parsed.is_unread = Some(true);
                            continue;
                        }
                        if value.eq_ignore_ascii_case("read") {
                            parsed.is_unread = Some(false);
                            continue;
                        }
                        if value.eq_ignore_ascii_case("starred")
                            || value.eq_ignore_ascii_case("flagged")
                        {
                            parsed.is_starred = true;
                            continue;
                        }
                    }
                    "before" => {
                        if let Some(date) = SearchDate::parse(value) {
                            parsed.before = Some(date);
                            continue;
                        }
                    }
                    "after" => {
                        if let Some(date) = SearchDate::parse(value) {
                            parsed.after = Some(date);
                            continue;
                        }
                    }
                    _ => {}
                }
            }
            let cleaned = unquote(&token).trim().to_owned();
            if !cleaned.is_empty() {
                parsed.terms.push(cleaned);
            }
        }
        parsed
    }

    pub fn has_structured_filters(&self) -> bool {
        !self.from.is_empty()
            || !self.to.is_empty()
            || self.has_attachment
            || self.is_unread.is_some()
            || self.is_starred
            || self.before.is_some()
            || self.after.is_some()
    }

    pub fn is_empty(&self) -> bool {
        self.terms.is_empty() && !self.has_structured_filters()
    }
}

fn tokenize_search_query(raw: &str) -> Vec<String> {
    let mut tokens = Vec::new();
    let mut current = String::new();
    let mut in_quotes = false;
    for ch in raw.chars() {
        match ch {
            '"' => {
                in_quotes = !in_quotes;
                current.push(ch);
            }
            c if c.is_whitespace() && !in_quotes => {
                if !current.is_empty() {
                    tokens.push(std::mem::take(&mut current));
                }
            }
            c => current.push(c),
        }
    }
    if !current.is_empty() {
        tokens.push(current);
    }
    tokens
}

fn split_operator(token: &str) -> Option<(&str, &str)> {
    let colon = token.find(':')?;
    if colon == 0 {
        return None;
    }
    let prefix = &token[..colon];
    if !prefix.bytes().all(|b| b.is_ascii_alphabetic()) {
        return None;
    }
    Some((prefix, &token[colon + 1..]))
}

fn unquote(value: &str) -> &str {
    let trimmed = value.trim();
    if trimmed.len() >= 2 && trimmed.starts_with('"') && trimmed.ends_with('"') {
        &trimmed[1..trimmed.len() - 1]
    } else {
        trimmed
    }
}

#[derive(Debug, Clone)]
pub struct RemoteSearchResult {
    pub hits: Vec<SearchHit>,
    pub fetched_count: u32,
    pub failed_accounts: Vec<String>,
}

#[cfg(test)]
mod search_query_tests {
    use super::*;

    #[test]
    fn parses_all_structured_operators_and_free_text() {
        let parsed = ParsedSearchQuery::parse(
            r#"invoice from:alice@example.com to:"Bob Smith" has:attachment is:unread is:starred after:2026-01-15 before:2026-06-01 "airline receipt""#,
        );
        assert_eq!(parsed.terms, vec!["invoice", "airline receipt"]);
        assert_eq!(parsed.from, vec!["alice@example.com"]);
        assert_eq!(parsed.to, vec!["Bob Smith"]);
        assert!(parsed.has_attachment);
        assert_eq!(parsed.is_unread, Some(true));
        assert!(parsed.is_starred);
        assert_eq!(
            parsed.after,
            Some(SearchDate {
                year: 2026,
                month: 1,
                day: 15
            })
        );
        assert_eq!(
            parsed.before,
            Some(SearchDate {
                year: 2026,
                month: 6,
                day: 1
            })
        );
        assert!(!parsed.is_empty());
        assert!(parsed.has_structured_filters());
    }

    #[test]
    fn unknown_prefixes_and_invalid_dates_fall_back_to_free_text() {
        let parsed = ParsedSearchQuery::parse("re:hello before:lunch after:2026-02-30");
        assert_eq!(
            parsed.terms,
            vec!["re:hello", "before:lunch", "after:2026-02-30"]
        );
        assert!(!parsed.has_structured_filters());
    }

    #[test]
    fn date_converts_to_utc_millis_and_imap_date() {
        let d = SearchDate::parse("2026-03-05").expect("valid date");
        assert_eq!(d.to_imap_date(), "05-Mar-2026");
        // 1970-01-01 == 0
        assert_eq!(SearchDate::parse("1970-01-01").unwrap().to_utc_millis(), 0);
        // 1970-01-02 == 86_400_000
        assert_eq!(
            SearchDate::parse("1970-01-02").unwrap().to_utc_millis(),
            86_400_000
        );
        // Leap day 2024-02-29 valid, 2025-02-29 invalid
        assert!(SearchDate::parse("2024-02-29").is_some());
        assert!(SearchDate::parse("2025-02-29").is_none());
    }
}

#[cfg(test)]
mod delivery_mode_tests {
    use super::*;

    fn rule(
        id: i64,
        account_id: Option<&str>,
        scope_kind: StreamScopeKind,
        scope_value: &str,
        delivery_mode: DeliveryMode,
    ) -> StreamRule {
        StreamRule {
            id,
            account_id: account_id.map(str::to_string),
            scope_kind,
            scope_value: scope_value.to_string(),
            delivery_mode,
            updated_at: 1,
        }
    }

    #[test]
    fn sender_block_beats_stream_sender_domain_and_category_rules() {
        let stream_instant = rule(
            1,
            Some("acc-1"),
            StreamScopeKind::Stream,
            "list:promo.example.org",
            DeliveryMode::Instant,
        );
        let domain_digest = rule(
            2,
            Some("acc-1"),
            StreamScopeKind::Domain,
            "example.org",
            DeliveryMode::ScheduledDigest,
        );
        let category_silent = rule(
            3,
            None,
            StreamScopeKind::Category,
            "updates",
            DeliveryMode::SilentInInbox,
        );
        let sender_block = rule(
            4,
            Some("acc-1"),
            StreamScopeKind::Sender,
            "spammer@example.org",
            DeliveryMode::Block,
        );

        let rules = vec![
            stream_instant.clone(),
            domain_digest.clone(),
            category_silent.clone(),
            sender_block.clone(),
        ];

        assert_eq!(
            resolve_delivery_mode(
                "acc-1",
                Some("list:promo.example.org"),
                Some("Spammer@Example.Org"),
                Category::Updates,
                &rules,
            ),
            DeliveryMode::Block
        );

        // Account-scoped block does not affect other accounts.
        assert_eq!(
            resolve_delivery_mode(
                "acc-2",
                Some("list:promo.example.org"),
                Some("spammer@example.org"),
                Category::Updates,
                &rules,
            ),
            DeliveryMode::SilentInInbox
        );

        // Removing the block restores the preserved stream cadence rule.
        let unblocked_rules = vec![stream_instant, domain_digest, category_silent];
        assert_eq!(
            resolve_delivery_mode(
                "acc-1",
                Some("list:promo.example.org"),
                Some("spammer@example.org"),
                Category::Updates,
                &unblocked_rules,
            ),
            DeliveryMode::Instant
        );
    }

    #[test]
    fn global_sender_block_applies_to_all_accounts_even_with_account_cadence_rules() {
        let rules = vec![
            rule(
                1,
                Some("acc-1"),
                StreamScopeKind::Stream,
                "sender:spammer@example.org",
                DeliveryMode::Instant,
            ),
            rule(
                2,
                Some("acc-1"),
                StreamScopeKind::Sender,
                "spammer@example.org",
                DeliveryMode::Instant,
            ),
            rule(
                3,
                None,
                StreamScopeKind::Sender,
                "spammer@example.org",
                DeliveryMode::Block,
            ),
        ];

        assert_eq!(
            resolve_delivery_mode(
                "acc-1",
                Some("sender:spammer@example.org"),
                Some("spammer@example.org"),
                Category::Primary,
                &rules,
            ),
            DeliveryMode::Block
        );
        assert_eq!(
            resolve_delivery_mode(
                "acc-2",
                Some("sender:spammer@example.org"),
                Some("spammer@example.org"),
                Category::Primary,
                &rules,
            ),
            DeliveryMode::Block
        );
    }

    #[test]
    fn connection_stage_result_classifies_errors_without_leaking_auth_details() {
        let auth = ConnectionStageResult::from_error(Error::Auth);
        assert_eq!(auth.status, ConnectionStageStatus::Failed);
        assert_eq!(auth.error_kind, Some(ConnectionErrorKind::Auth));
        assert_eq!(auth.detail, None);

        let timeout = ConnectionStageResult::from_error(Error::Network("connect timed out".into()));
        assert_eq!(timeout.status, ConnectionStageStatus::Failed);
        assert_eq!(timeout.error_kind, Some(ConnectionErrorKind::Timeout));

        let refused =
            ConnectionStageResult::from_error(Error::Network("connection refused".into()));
        assert_eq!(refused.status, ConnectionStageStatus::Failed);
        assert_eq!(refused.error_kind, Some(ConnectionErrorKind::Network));
    }
}
