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
pub enum ConnectionStageErrorKind {
    Auth,
    Timeout,
    Unreachable,
    Tls,
    Server,
    InvalidInput,
    Network,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ConnectionStageOutcome {
    pub status: ConnectionStageStatus,
    pub error_kind: Option<ConnectionStageErrorKind>,
    pub detail: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ConnectionTestResult {
    pub imap: ConnectionStageOutcome,
    pub smtp: ConnectionStageOutcome,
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

pub const DEFAULT_SYNC_WINDOW_DAYS: u32 = 30;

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
    pub sync_window_days: u32,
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
    pub sync_in_background: bool,
    pub notify_new_mail: bool,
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
    Pinned,
}

impl Keyword {
    pub fn imap_flag(self) -> &'static str {
        match self {
            Keyword::Seen => "\\Seen",
            Keyword::Flagged => "\\Flagged",
            Keyword::Answered => "\\Answered",
            Keyword::Pinned => "$Pinned",
        }
    }

    pub fn column(self) -> &'static str {
        match self {
            Keyword::Seen => "is_seen",
            Keyword::Flagged => "is_flagged",
            Keyword::Answered => "is_answered",
            Keyword::Pinned => "is_pinned",
        }
    }

    pub fn is_custom_keyword(self) -> bool {
        matches!(self, Keyword::Pinned)
    }
}

#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct Flags {
    pub seen: bool,
    pub flagged: bool,
    pub answered: bool,
    pub draft: bool,
    pub deleted: bool,
    pub pinned: bool,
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

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum ReminderKind {
    Snooze,
    FollowUp,
}

impl ReminderKind {
    pub fn as_str(self) -> &'static str {
        match self {
            ReminderKind::Snooze => "snooze",
            ReminderKind::FollowUp => "follow_up",
        }
    }

    pub fn parse(value: &str) -> Option<ReminderKind> {
        match value {
            "snooze" => Some(ReminderKind::Snooze),
            "follow_up" => Some(ReminderKind::FollowUp),
            _ => None,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DueReminder {
    pub email_id: i64,
    pub thread_id: i64,
    pub account_id: String,
    pub mailbox_id: i64,
    pub kind: ReminderKind,
    pub sender: Option<String>,
    pub subject: Option<String>,
    pub snippet: Option<String>,
    pub remind_at: i64,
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
    pub is_pinned: bool,
    pub pinned_at: Option<i64>,
    pub has_attachment: bool,
    pub attachments: Vec<ThreadAttachmentPreview>,
    pub last_received_at: i64,
    pub category: Category,
    pub remind_at: Option<i64>,
    pub reminded: bool,
    pub reminder_kind: Option<ReminderKind>,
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
    UnifiedStarred,
    UnifiedSent,
    UnifiedDrafts,
    UnifiedAllMail,
    Mailbox(i64),
    Snoozed,
}

#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct ThreadFilter {
    pub unread: bool,
    pub flagged: bool,
    pub pinned: bool,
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
    pub content_id: Option<String>,
    pub is_inline: bool,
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
    pub reply_to: Option<Address>,
    pub calendar: Option<String>,
    pub follow_up_at: Option<i64>,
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

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct EmailTemplate {
    pub id: i64,
    pub title: String,
    pub subject: Option<String>,
    pub body: String,
    pub account_id: Option<String>,
    pub usage_count: u64,
    pub created_at: i64,
    pub updated_at: i64,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum InboxRuleMatchMode {
    All,
    Any,
}

impl InboxRuleMatchMode {
    pub fn as_str(self) -> &'static str {
        match self {
            InboxRuleMatchMode::All => "all",
            InboxRuleMatchMode::Any => "any",
        }
    }

    pub fn parse(value: &str) -> Option<InboxRuleMatchMode> {
        match value.trim().to_ascii_lowercase().as_str() {
            "all" => Some(InboxRuleMatchMode::All),
            "any" => Some(InboxRuleMatchMode::Any),
            _ => None,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "snake_case")]
pub enum InboxRuleCondition {
    FromContains { value: String },
    FromEquals { value: String },
    ToOrCcContains { value: String },
    SubjectContains { value: String },
    HasAttachment,
}

pub trait InboxRuleMessageView {
    fn subject(&self) -> Option<&str>;
    fn original_sender(&self) -> Option<&str>;
    fn sender_addresses(&self) -> &[Address];
    fn to_addresses(&self) -> &[Address];
    fn cc_addresses(&self) -> &[Address];
    fn has_attachment(&self) -> bool;
}

impl InboxRuleMessageView for ParsedHeaders {
    fn subject(&self) -> Option<&str> {
        self.subject.as_deref()
    }

    fn original_sender(&self) -> Option<&str> {
        self.original_sender.as_deref()
    }

    fn sender_addresses(&self) -> &[Address] {
        &self.from
    }

    fn to_addresses(&self) -> &[Address] {
        &self.to
    }

    fn cc_addresses(&self) -> &[Address] {
        &self.cc
    }

    fn has_attachment(&self) -> bool {
        self.has_attachment
    }
}

#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct InboxRuleFieldMask {
    pub need_from: bool,
    pub need_to_or_cc: bool,
    pub need_subject: bool,
    pub need_has_attachment: bool,
}

impl InboxRuleFieldMask {
    pub const ALL: Self = Self {
        need_from: true,
        need_to_or_cc: true,
        need_subject: true,
        need_has_attachment: true,
    };

    pub fn from_rules<'a>(rules: impl IntoIterator<Item = &'a InboxRule>) -> Self {
        let mut mask = Self::default();
        for rule in rules {
            for condition in &rule.conditions {
                match condition {
                    InboxRuleCondition::FromContains { .. }
                    | InboxRuleCondition::FromEquals { .. } => mask.need_from = true,
                    InboxRuleCondition::ToOrCcContains { .. } => mask.need_to_or_cc = true,
                    InboxRuleCondition::SubjectContains { .. } => mask.need_subject = true,
                    InboxRuleCondition::HasAttachment => mask.need_has_attachment = true,
                }
            }
        }
        mask
    }
}

impl InboxRuleCondition {
    pub fn normalized(&self) -> Option<InboxRuleCondition> {
        match self {
            InboxRuleCondition::FromContains { value } => {
                let trimmed = value.trim();
                (!trimmed.is_empty()).then(|| InboxRuleCondition::FromContains {
                    value: trimmed.to_owned(),
                })
            }
            InboxRuleCondition::FromEquals { value } => {
                let trimmed = value.trim();
                (!trimmed.is_empty()).then(|| InboxRuleCondition::FromEquals {
                    value: trimmed.to_owned(),
                })
            }
            InboxRuleCondition::ToOrCcContains { value } => {
                let trimmed = value.trim();
                (!trimmed.is_empty()).then(|| InboxRuleCondition::ToOrCcContains {
                    value: trimmed.to_owned(),
                })
            }
            InboxRuleCondition::SubjectContains { value } => {
                let trimmed = value.trim();
                (!trimmed.is_empty()).then(|| InboxRuleCondition::SubjectContains {
                    value: trimmed.to_owned(),
                })
            }
            InboxRuleCondition::HasAttachment => Some(InboxRuleCondition::HasAttachment),
        }
    }

    pub fn matches(&self, headers: &ParsedHeaders) -> bool {
        self.matches_view(headers)
    }

    pub fn matches_view<M: InboxRuleMessageView + ?Sized>(&self, message: &M) -> bool {
        match self {
            InboxRuleCondition::FromContains { value } => {
                let needle = value.trim().to_lowercase();
                if needle.is_empty() {
                    return false;
                }
                if message
                    .original_sender()
                    .map(str::trim)
                    .filter(|sender| !sender.is_empty())
                    .is_some_and(|sender| sender.to_lowercase().contains(&needle))
                {
                    return true;
                }
                message.sender_addresses().iter().any(|address| {
                    address.email.to_lowercase().contains(&needle)
                        || address
                            .name
                            .as_deref()
                            .is_some_and(|name| name.to_lowercase().contains(&needle))
                })
            }
            InboxRuleCondition::FromEquals { value } => {
                let needle = value.trim().to_lowercase();
                if needle.is_empty() {
                    return false;
                }
                if message
                    .original_sender()
                    .map(str::trim)
                    .filter(|sender| !sender.is_empty())
                    .is_some_and(|sender| sender.to_lowercase() == needle)
                {
                    return true;
                }
                message
                    .sender_addresses()
                    .iter()
                    .any(|address| address.email.trim().to_lowercase() == needle)
            }
            InboxRuleCondition::ToOrCcContains { value } => {
                let needle = value.trim().to_lowercase();
                if needle.is_empty() {
                    return false;
                }
                let matches_addr = |address: &Address| {
                    address.email.to_lowercase().contains(&needle)
                        || address
                            .name
                            .as_deref()
                            .is_some_and(|name| name.to_lowercase().contains(&needle))
                };
                if message.to_addresses().iter().any(matches_addr) {
                    return true;
                }
                message.cc_addresses().iter().any(matches_addr)
            }
            InboxRuleCondition::SubjectContains { value } => {
                let needle = value.trim().to_lowercase();
                if needle.is_empty() {
                    return false;
                }
                message
                    .subject()
                    .is_some_and(|subject| subject.to_lowercase().contains(&needle))
            }
            InboxRuleCondition::HasAttachment => message.has_attachment(),
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "snake_case")]
pub enum InboxRuleAction {
    MoveToFolder { mailbox_id: i64 },
    Archive,
    MarkAsRead,
    Star,
    DeleteToTrash,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct InboxRule {
    pub id: i64,
    pub name: String,
    pub account_id: Option<String>,
    pub priority: i32,
    pub enabled: bool,
    pub match_mode: InboxRuleMatchMode,
    pub stop_processing: bool,
    pub conditions: Vec<InboxRuleCondition>,
    pub actions: Vec<InboxRuleAction>,
    pub created_at: i64,
    pub updated_at: i64,
}

impl InboxRule {
    pub fn matches(&self, headers: &ParsedHeaders) -> bool {
        self.matches_view(headers)
    }

    pub fn matches_view<M: InboxRuleMessageView + ?Sized>(&self, message: &M) -> bool {
        if self.conditions.is_empty() {
            return false;
        }
        match self.match_mode {
            InboxRuleMatchMode::All => self
                .conditions
                .iter()
                .all(|condition| condition.matches_view(message)),
            InboxRuleMatchMode::Any => self
                .conditions
                .iter()
                .any(|condition| condition.matches_view(message)),
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct InboxRuleInput {
    pub name: String,
    pub account_id: Option<String>,
    pub enabled: bool,
    pub match_mode: InboxRuleMatchMode,
    pub stop_processing: bool,
    pub conditions: Vec<InboxRuleCondition>,
    pub actions: Vec<InboxRuleAction>,
}

impl InboxRuleInput {
    pub fn validate_and_normalize(&self) -> Result<InboxRuleInput> {
        let name = self.name.trim();
        if name.is_empty() {
            return Err(Error::InvalidInput("rule name cannot be empty".into()));
        }
        let account_id = self
            .account_id
            .as_deref()
            .map(str::trim)
            .filter(|value| !value.is_empty())
            .map(ToOwned::to_owned);
        let mut conditions = Vec::with_capacity(self.conditions.len());
        for condition in &self.conditions {
            let normalized = condition.normalized().ok_or_else(|| {
                Error::InvalidInput("rule condition value cannot be empty".into())
            })?;
            conditions.push(normalized);
        }
        if conditions.is_empty() {
            return Err(Error::InvalidInput(
                "rule must have at least one valid condition".into(),
            ));
        }
        if self.actions.is_empty() {
            return Err(Error::InvalidInput(
                "rule must have at least one action".into(),
            ));
        }
        Ok(InboxRuleInput {
            name: name.to_owned(),
            account_id,
            enabled: self.enabled,
            match_mode: self.match_mode,
            stop_processing: self.stop_processing,
            conditions,
            actions: self.actions.clone(),
        })
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct InboxRuleUndoEntry {
    pub account_id: String,
    pub email_id: i64,
    pub original_mailbox_id: i64,
    pub moved_to_mailbox_id: Option<i64>,
    pub marked_read: bool,
    pub starred: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, Default, Serialize, Deserialize)]
pub struct InboxRuleRunResult {
    pub matched_count: u32,
    pub updated_count: u32,
    pub moved_count: u32,
    pub skipped_missing_folder: bool,
    pub undo_entries: Vec<InboxRuleUndoEntry>,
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
mod inbox_rule_tests {
    use super::*;

    fn sample_headers() -> ParsedHeaders {
        ParsedHeaders {
            subject: Some("Monthly Invoice #42".into()),
            from: vec![Address {
                name: Some("Acme Billing".into()),
                email: "Billing@Acme.com".into(),
            }],
            to: vec![Address {
                name: Some("Ops Team".into()),
                email: "ops@team.io".into(),
            }],
            cc: vec![Address {
                name: Some("Finance".into()),
                email: "finance@team.io".into(),
            }],
            has_attachment: true,
            original_sender: Some("bounce-billing@acme.com".into()),
            ..ParsedHeaders::default()
        }
    }

    #[test]
    fn matches_all_supported_predicates_case_insensitively() {
        let headers = sample_headers();
        assert!(
            InboxRuleCondition::FromContains {
                value: "acme.com".into()
            }
            .matches(&headers)
        );
        assert!(
            InboxRuleCondition::FromContains {
                value: "acme billing".into()
            }
            .matches(&headers)
        );
        assert!(
            InboxRuleCondition::FromEquals {
                value: "billing@acme.com".into()
            }
            .matches(&headers)
        );
        assert!(
            InboxRuleCondition::FromEquals {
                value: "bounce-billing@acme.com".into()
            }
            .matches(&headers)
        );
        assert!(
            !InboxRuleCondition::FromEquals {
                value: "acme.com".into()
            }
            .matches(&headers)
        );
        assert!(
            InboxRuleCondition::ToOrCcContains {
                value: "ops@team.io".into()
            }
            .matches(&headers)
        );
        assert!(
            InboxRuleCondition::ToOrCcContains {
                value: "FINANCE@TEAM.IO".into()
            }
            .matches(&headers)
        );
        assert!(
            InboxRuleCondition::SubjectContains {
                value: "invoice #42".into()
            }
            .matches(&headers)
        );
        assert!(InboxRuleCondition::HasAttachment.matches(&headers));

        let mut no_attach = headers;
        no_attach.has_attachment = false;
        assert!(!InboxRuleCondition::HasAttachment.matches(&no_attach));
    }

    #[test]
    fn match_mode_all_and_any_evaluate_correctly() {
        let headers = sample_headers();
        let mut rule = InboxRule {
            id: 1,
            name: "Receipts".into(),
            account_id: None,
            priority: 0,
            enabled: true,
            match_mode: InboxRuleMatchMode::All,
            stop_processing: false,
            conditions: vec![
                InboxRuleCondition::FromContains {
                    value: "billing@acme.com".into(),
                },
                InboxRuleCondition::SubjectContains {
                    value: "nonexistent".into(),
                },
            ],
            actions: vec![InboxRuleAction::Archive],
            created_at: 0,
            updated_at: 0,
        };
        assert!(!rule.matches(&headers));
        rule.match_mode = InboxRuleMatchMode::Any;
        assert!(rule.matches(&headers));
        rule.conditions.clear();
        assert!(!rule.matches(&headers));
    }

    #[test]
    fn validate_and_normalize_rejects_invalid_inputs() {
        let valid = InboxRuleInput {
            name: "  Receipts  ".into(),
            account_id: Some("  acc-1 ".into()),
            enabled: true,
            match_mode: InboxRuleMatchMode::All,
            stop_processing: true,
            conditions: vec![InboxRuleCondition::FromContains {
                value: "  billing@acme.com ".into(),
            }],
            actions: vec![InboxRuleAction::MarkAsRead],
        };
        let normalized = valid.validate_and_normalize().expect("valid rule");
        assert_eq!(normalized.name, "Receipts");
        assert_eq!(normalized.account_id.as_deref(), Some("acc-1"));
        assert_eq!(
            normalized.conditions,
            vec![InboxRuleCondition::FromContains {
                value: "billing@acme.com".into(),
            }]
        );

        let mut empty_name = valid.clone();
        empty_name.name = "   ".into();
        assert!(empty_name.validate_and_normalize().is_err());

        let mut empty_conditions = valid.clone();
        empty_conditions.conditions.clear();
        assert!(empty_conditions.validate_and_normalize().is_err());

        let mut blank_condition = valid.clone();
        blank_condition.conditions =
            vec![InboxRuleCondition::SubjectContains { value: "  ".into() }];
        assert!(blank_condition.validate_and_normalize().is_err());

        let mut empty_actions = valid;
        empty_actions.actions.clear();
        assert!(empty_actions.validate_and_normalize().is_err());
    }
}
