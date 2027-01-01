use std::collections::HashMap;
use std::path::{Component, Path, PathBuf};
use std::sync::{Arc, LazyLock, Mutex, Weak};
use std::time::Duration;

use mail_sync::Engine;

uniffi::setup_scaffolding!();

#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum CoreError {
    #[error("network: {detail}")]
    Network { detail: String },
    #[error("authentication failed")]
    Auth,
    #[error("server: {detail}")]
    Server { detail: String },
    #[error("storage: {detail}")]
    Storage { detail: String },
    #[error("not found")]
    NotFound,
    #[error("invalid input: {detail}")]
    InvalidInput { detail: String },
    #[error("cancelled")]
    Cancelled,
    #[error("account already added")]
    AccountExists,
}

impl From<mail_model::Error> for CoreError {
    fn from(error: mail_model::Error) -> CoreError {
        use mail_model::Error;
        match error {
            Error::Network(detail) => CoreError::Network { detail },
            Error::Auth => CoreError::Auth,
            Error::Server(detail) => CoreError::Server { detail },
            Error::Storage(detail) => CoreError::Storage { detail },
            Error::NotFound => CoreError::NotFound,
            Error::InvalidInput(detail) => CoreError::InvalidInput { detail },
            Error::Cancelled => CoreError::Cancelled,
            Error::AccountExists => CoreError::AccountExists,
        }
    }
}

type CoreResult<T> = Result<T, CoreError>;

fn parse_id(value: &str) -> CoreResult<i64> {
    value.parse().map_err(|_| CoreError::InvalidInput {
        detail: format!("invalid id: {value}"),
    })
}

fn parse_ids(values: &[String]) -> CoreResult<Vec<i64>> {
    values.iter().map(|value| parse_id(value)).collect()
}

#[derive(Debug, Clone, Copy, uniffi::Enum)]
pub enum Security {
    Tls,
    StartTls,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct ServerEndpoint {
    pub host: String,
    pub port: u16,
    pub security: Security,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct ServerConfig {
    pub imap: ServerEndpoint,
    pub smtp: ServerEndpoint,
    pub username: String,
    pub smtp_username: Option<String>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum ConnectionStageStatus {
    Authenticated,
    Reachable,
    Failed,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum ConnectionStageErrorKind {
    Auth,
    Timeout,
    Unreachable,
    Tls,
    Server,
    InvalidInput,
    Network,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ConnectionStageOutcome {
    pub status: ConnectionStageStatus,
    pub error_kind: Option<ConnectionStageErrorKind>,
    pub detail: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ConnectionTestResult {
    pub imap: ConnectionStageOutcome,
    pub smtp: ConnectionStageOutcome,
    pub oauth_issuer: Option<String>,
}

impl From<mail_model::ConnectionStageStatus> for ConnectionStageStatus {
    fn from(status: mail_model::ConnectionStageStatus) -> Self {
        match status {
            mail_model::ConnectionStageStatus::Authenticated => Self::Authenticated,
            mail_model::ConnectionStageStatus::Reachable => Self::Reachable,
            mail_model::ConnectionStageStatus::Failed => Self::Failed,
        }
    }
}

impl From<mail_model::ConnectionStageErrorKind> for ConnectionStageErrorKind {
    fn from(kind: mail_model::ConnectionStageErrorKind) -> Self {
        match kind {
            mail_model::ConnectionStageErrorKind::Auth => Self::Auth,
            mail_model::ConnectionStageErrorKind::Timeout => Self::Timeout,
            mail_model::ConnectionStageErrorKind::Unreachable => Self::Unreachable,
            mail_model::ConnectionStageErrorKind::Tls => Self::Tls,
            mail_model::ConnectionStageErrorKind::Server => Self::Server,
            mail_model::ConnectionStageErrorKind::InvalidInput => Self::InvalidInput,
            mail_model::ConnectionStageErrorKind::Network => Self::Network,
        }
    }
}

impl From<mail_model::ConnectionStageOutcome> for ConnectionStageOutcome {
    fn from(outcome: mail_model::ConnectionStageOutcome) -> Self {
        Self {
            status: outcome.status.into(),
            error_kind: outcome.error_kind.map(Into::into),
            detail: outcome.detail,
        }
    }
}

impl From<mail_model::ConnectionTestResult> for ConnectionTestResult {
    fn from(result: mail_model::ConnectionTestResult) -> Self {
        Self {
            imap: result.imap.into(),
            smtp: result.smtp.into(),
            oauth_issuer: result.oauth_issuer,
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct AccountConfig {
    pub email: String,
    pub display_name: String,
    pub username: String,
    pub smtp_username: Option<String>,
    pub imap: ServerEndpoint,
    pub smtp: ServerEndpoint,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum Authentication {
    Password,
    Microsoft,
    Google,
    Server,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct SignInRequest {
    pub url: String,
    pub redirect_uri: String,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct Account {
    pub id: String,
    pub email: String,
    pub display_name: String,
    pub username: String,
    pub smtp_username: Option<String>,
    pub imap: ServerEndpoint,
    pub smtp: ServerEndpoint,
    pub color: u32,
    pub authentication: Authentication,
    pub sync_window_days: u32,
}

#[derive(Debug, Clone, Copy, uniffi::Enum)]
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

#[derive(Debug, Clone, uniffi::Record)]
pub struct SavedAttachmentResult {
    pub index: u32,
    pub path: Option<String>,
    pub error: Option<String>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct EmailTemplate {
    pub id: String,
    pub title: String,
    pub subject: Option<String>,
    pub body: String,
    pub account_id: Option<String>,
    pub usage_count: u64,
    pub created_at: i64,
    pub updated_at: i64,
}

impl From<mail_model::EmailTemplate> for EmailTemplate {
    fn from(template: mail_model::EmailTemplate) -> EmailTemplate {
        EmailTemplate {
            id: template.id.to_string(),
            title: template.title,
            subject: template.subject,
            body: template.body,
            account_id: template.account_id,
            usage_count: template.usage_count,
            created_at: template.created_at,
            updated_at: template.updated_at,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum InboxRuleMatchMode {
    All,
    Any,
}

impl From<mail_model::InboxRuleMatchMode> for InboxRuleMatchMode {
    fn from(mode: mail_model::InboxRuleMatchMode) -> Self {
        match mode {
            mail_model::InboxRuleMatchMode::All => InboxRuleMatchMode::All,
            mail_model::InboxRuleMatchMode::Any => InboxRuleMatchMode::Any,
        }
    }
}

impl From<InboxRuleMatchMode> for mail_model::InboxRuleMatchMode {
    fn from(mode: InboxRuleMatchMode) -> Self {
        match mode {
            InboxRuleMatchMode::All => mail_model::InboxRuleMatchMode::All,
            InboxRuleMatchMode::Any => mail_model::InboxRuleMatchMode::Any,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum InboxRuleCondition {
    FromContains { value: String },
    FromEquals { value: String },
    ToOrCcContains { value: String },
    SubjectContains { value: String },
    HasAttachment,
}

impl From<mail_model::InboxRuleCondition> for InboxRuleCondition {
    fn from(condition: mail_model::InboxRuleCondition) -> Self {
        match condition {
            mail_model::InboxRuleCondition::FromContains { value } => {
                InboxRuleCondition::FromContains { value }
            }
            mail_model::InboxRuleCondition::FromEquals { value } => {
                InboxRuleCondition::FromEquals { value }
            }
            mail_model::InboxRuleCondition::ToOrCcContains { value } => {
                InboxRuleCondition::ToOrCcContains { value }
            }
            mail_model::InboxRuleCondition::SubjectContains { value } => {
                InboxRuleCondition::SubjectContains { value }
            }
            mail_model::InboxRuleCondition::HasAttachment => InboxRuleCondition::HasAttachment,
        }
    }
}

impl From<InboxRuleCondition> for mail_model::InboxRuleCondition {
    fn from(condition: InboxRuleCondition) -> Self {
        match condition {
            InboxRuleCondition::FromContains { value } => {
                mail_model::InboxRuleCondition::FromContains { value }
            }
            InboxRuleCondition::FromEquals { value } => {
                mail_model::InboxRuleCondition::FromEquals { value }
            }
            InboxRuleCondition::ToOrCcContains { value } => {
                mail_model::InboxRuleCondition::ToOrCcContains { value }
            }
            InboxRuleCondition::SubjectContains { value } => {
                mail_model::InboxRuleCondition::SubjectContains { value }
            }
            InboxRuleCondition::HasAttachment => mail_model::InboxRuleCondition::HasAttachment,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum InboxRuleAction {
    MoveToFolder { mailbox_id: String },
    Archive,
    MarkAsRead,
    Star,
    DeleteToTrash,
}

impl From<mail_model::InboxRuleAction> for InboxRuleAction {
    fn from(action: mail_model::InboxRuleAction) -> Self {
        match action {
            mail_model::InboxRuleAction::MoveToFolder { mailbox_id } => {
                InboxRuleAction::MoveToFolder {
                    mailbox_id: mailbox_id.to_string(),
                }
            }
            mail_model::InboxRuleAction::Archive => InboxRuleAction::Archive,
            mail_model::InboxRuleAction::MarkAsRead => InboxRuleAction::MarkAsRead,
            mail_model::InboxRuleAction::Star => InboxRuleAction::Star,
            mail_model::InboxRuleAction::DeleteToTrash => InboxRuleAction::DeleteToTrash,
        }
    }
}

impl TryFrom<InboxRuleAction> for mail_model::InboxRuleAction {
    type Error = CoreError;

    fn try_from(action: InboxRuleAction) -> CoreResult<Self> {
        Ok(match action {
            InboxRuleAction::MoveToFolder { mailbox_id } => {
                mail_model::InboxRuleAction::MoveToFolder {
                    mailbox_id: parse_id(&mailbox_id)?,
                }
            }
            InboxRuleAction::Archive => mail_model::InboxRuleAction::Archive,
            InboxRuleAction::MarkAsRead => mail_model::InboxRuleAction::MarkAsRead,
            InboxRuleAction::Star => mail_model::InboxRuleAction::Star,
            InboxRuleAction::DeleteToTrash => mail_model::InboxRuleAction::DeleteToTrash,
        })
    }
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct InboxRule {
    pub id: String,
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

impl From<mail_model::InboxRule> for InboxRule {
    fn from(rule: mail_model::InboxRule) -> Self {
        InboxRule {
            id: rule.id.to_string(),
            name: rule.name,
            account_id: rule.account_id,
            priority: rule.priority,
            enabled: rule.enabled,
            match_mode: rule.match_mode.into(),
            stop_processing: rule.stop_processing,
            conditions: rule.conditions.into_iter().map(Into::into).collect(),
            actions: rule.actions.into_iter().map(Into::into).collect(),
            created_at: rule.created_at,
            updated_at: rule.updated_at,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct InboxRuleInput {
    pub name: String,
    pub account_id: Option<String>,
    pub enabled: bool,
    pub match_mode: InboxRuleMatchMode,
    pub stop_processing: bool,
    pub conditions: Vec<InboxRuleCondition>,
    pub actions: Vec<InboxRuleAction>,
}

impl TryFrom<InboxRuleInput> for mail_model::InboxRuleInput {
    type Error = CoreError;

    fn try_from(input: InboxRuleInput) -> CoreResult<Self> {
        let actions = input
            .actions
            .into_iter()
            .map(mail_model::InboxRuleAction::try_from)
            .collect::<CoreResult<Vec<_>>>()?;
        Ok(mail_model::InboxRuleInput {
            name: input.name,
            account_id: input.account_id,
            enabled: input.enabled,
            match_mode: input.match_mode.into(),
            stop_processing: input.stop_processing,
            conditions: input.conditions.into_iter().map(Into::into).collect(),
            actions,
        })
    }
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct InboxRuleUndoEntry {
    pub account_id: String,
    pub email_id: String,
    pub original_mailbox_id: String,
    pub moved_to_mailbox_id: Option<String>,
    pub marked_read: bool,
    pub starred: bool,
}

impl From<mail_model::InboxRuleUndoEntry> for InboxRuleUndoEntry {
    fn from(entry: mail_model::InboxRuleUndoEntry) -> Self {
        InboxRuleUndoEntry {
            account_id: entry.account_id,
            email_id: entry.email_id.to_string(),
            original_mailbox_id: entry.original_mailbox_id.to_string(),
            moved_to_mailbox_id: entry.moved_to_mailbox_id.map(|id| id.to_string()),
            marked_read: entry.marked_read,
            starred: entry.starred,
        }
    }
}

impl TryFrom<InboxRuleUndoEntry> for mail_model::InboxRuleUndoEntry {
    type Error = CoreError;

    fn try_from(entry: InboxRuleUndoEntry) -> CoreResult<Self> {
        Ok(mail_model::InboxRuleUndoEntry {
            account_id: entry.account_id,
            email_id: parse_id(&entry.email_id)?,
            original_mailbox_id: parse_id(&entry.original_mailbox_id)?,
            moved_to_mailbox_id: entry
                .moved_to_mailbox_id
                .as_deref()
                .map(parse_id)
                .transpose()?,
            marked_read: entry.marked_read,
            starred: entry.starred,
        })
    }
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct InboxRuleRunResult {
    pub matched_count: u32,
    pub updated_count: u32,
    pub moved_count: u32,
    pub skipped_missing_folder: bool,
    pub undo_entries: Vec<InboxRuleUndoEntry>,
}

impl From<mail_model::InboxRuleRunResult> for InboxRuleRunResult {
    fn from(result: mail_model::InboxRuleRunResult) -> Self {
        InboxRuleRunResult {
            matched_count: result.matched_count,
            updated_count: result.updated_count,
            moved_count: result.moved_count,
            skipped_missing_folder: result.skipped_missing_folder,
            undo_entries: result.undo_entries.into_iter().map(Into::into).collect(),
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct Mailbox {
    pub id: String,
    pub account_id: String,
    pub name: String,
    pub depth: u32,
    pub parent_id: Option<String>,
    pub role: Option<MailboxRole>,
    pub selectable: bool,
    pub total_count: u32,
    pub unread_count: u32,
    pub remote_unfetched_unread: u32,
    pub sync_in_background: bool,
    pub notify_new_mail: bool,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct Address {
    pub name: Option<String>,
    pub email: String,
}

#[derive(Debug, Clone, Copy, Default, PartialEq, Eq, uniffi::Record)]
pub struct BypassSignals {
    pub otp_code: bool,
    pub security_alert: bool,
    pub has_calendar: bool,
    pub human_correspondent: bool,
    pub user_replied_or_starred: bool,
}

impl From<mail_model::BypassSignals> for BypassSignals {
    fn from(signals: mail_model::BypassSignals) -> BypassSignals {
        BypassSignals {
            otp_code: signals.otp_code,
            security_alert: signals.security_alert,
            has_calendar: signals.has_calendar,
            human_correspondent: signals.human_correspondent,
            user_replied_or_starred: signals.user_replied_or_starred,
        }
    }
}

impl From<BypassSignals> for mail_model::BypassSignals {
    fn from(signals: BypassSignals) -> mail_model::BypassSignals {
        mail_model::BypassSignals {
            otp_code: signals.otp_code,
            security_alert: signals.security_alert,
            has_calendar: signals.has_calendar,
            human_correspondent: signals.human_correspondent,
            user_replied_or_starred: signals.user_replied_or_starred,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum AuthStatus {
    Pass,
    Fail,
    SoftFail,
    Neutral,
    TempError,
    PermError,
    None,
}

impl From<mail_model::AuthStatus> for AuthStatus {
    fn from(status: mail_model::AuthStatus) -> Self {
        match status {
            mail_model::AuthStatus::Pass => AuthStatus::Pass,
            mail_model::AuthStatus::Fail => AuthStatus::Fail,
            mail_model::AuthStatus::SoftFail => AuthStatus::SoftFail,
            mail_model::AuthStatus::Neutral => AuthStatus::Neutral,
            mail_model::AuthStatus::TempError => AuthStatus::TempError,
            mail_model::AuthStatus::PermError => AuthStatus::PermError,
            mail_model::AuthStatus::None => AuthStatus::None,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum AuthVerdict {
    Verified,
    Unverified,
    Failed,
}

impl From<mail_model::AuthVerdict> for AuthVerdict {
    fn from(verdict: mail_model::AuthVerdict) -> Self {
        match verdict {
            mail_model::AuthVerdict::Verified => AuthVerdict::Verified,
            mail_model::AuthVerdict::Unverified => AuthVerdict::Unverified,
            mail_model::AuthVerdict::Failed => AuthVerdict::Failed,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct SenderAuth {
    pub spf: AuthStatus,
    pub dkim: AuthStatus,
    pub dmarc: AuthStatus,
    pub mailed_by: Option<String>,
    pub signed_by: Option<String>,
    pub tls: bool,
    pub verdict: AuthVerdict,
}

impl From<mail_model::SenderAuth> for SenderAuth {
    fn from(auth: mail_model::SenderAuth) -> Self {
        Self {
            spf: auth.spf.into(),
            dkim: auth.dkim.into(),
            dmarc: auth.dmarc.into(),
            mailed_by: auth.mailed_by,
            signed_by: auth.signed_by,
            tls: auth.tls,
            verdict: auth.verdict.into(),
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct EmailSummary {
    pub id: String,
    pub account_id: String,
    pub thread_id: String,
    pub subject: Option<String>,
    pub from: Vec<Address>,
    pub to: Vec<Address>,
    pub cc: Vec<Address>,
    pub reply_to: Vec<Address>,
    pub preview: Option<String>,
    pub received_at: f64,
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
    pub sender_auth: Option<SenderAuth>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Record)]
pub struct BodyCacheStats {
    pub body_count: u64,
    pub body_bytes: u64,
    pub email_count: u64,
    pub database_bytes: u64,
}

impl From<mail_model::BodyCacheStats> for BodyCacheStats {
    fn from(stats: mail_model::BodyCacheStats) -> Self {
        Self {
            body_count: stats.body_count,
            body_bytes: stats.body_bytes,
            email_count: stats.email_count,
            database_bytes: stats.database_bytes,
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct SearchHit {
    pub email: EmailSummary,
    pub mailbox_id: String,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct RemoteSearchResult {
    pub hits: Vec<SearchHit>,
    pub fetched_count: u32,
    pub failed_accounts: Vec<String>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum Category {
    Primary,
    Transactions,
    Updates,
    Promotions,
}

impl From<mail_model::Category> for Category {
    fn from(category: mail_model::Category) -> Category {
        match category {
            mail_model::Category::Primary => Category::Primary,
            mail_model::Category::Transactions => Category::Transactions,
            mail_model::Category::Updates => Category::Updates,
            mail_model::Category::Promotions => Category::Promotions,
        }
    }
}

impl From<Category> for mail_model::Category {
    fn from(category: Category) -> mail_model::Category {
        match category {
            Category::Primary => mail_model::Category::Primary,
            Category::Transactions => mail_model::Category::Transactions,
            Category::Updates => mail_model::Category::Updates,
            Category::Promotions => mail_model::Category::Promotions,
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct ThreadAttachmentPreview {
    pub email_id: String,
    pub index: u32,
    pub filename: String,
    pub mime_type: String,
    pub size: f64,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum ReminderKind {
    Snooze,
    FollowUp,
}

impl From<mail_model::ReminderKind> for ReminderKind {
    fn from(kind: mail_model::ReminderKind) -> ReminderKind {
        match kind {
            mail_model::ReminderKind::Snooze => ReminderKind::Snooze,
            mail_model::ReminderKind::FollowUp => ReminderKind::FollowUp,
        }
    }
}

impl From<ReminderKind> for mail_model::ReminderKind {
    fn from(kind: ReminderKind) -> mail_model::ReminderKind {
        match kind {
            ReminderKind::Snooze => mail_model::ReminderKind::Snooze,
            ReminderKind::FollowUp => mail_model::ReminderKind::FollowUp,
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct ThreadSummary {
    pub key: String,
    pub thread_id: String,
    pub mailbox_id: String,
    pub account_id: String,
    pub latest: EmailSummary,
    pub message_count: u32,
    pub unread_count: u32,
    pub is_flagged: bool,
    pub is_pinned: bool,
    pub pinned_at: Option<f64>,
    pub is_muted: bool,
    pub has_attachment: bool,
    pub attachments: Vec<ThreadAttachmentPreview>,
    pub last_received_at: f64,
    pub category: Category,
    pub remind_at: Option<f64>,
    pub reminded: bool,
    pub reminder_kind: Option<ReminderKind>,
    pub bypass_signals: BypassSignals,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct ThreadReminder {
    pub remind_at: Option<f64>,
    pub reminded: bool,
    pub reminder_kind: Option<ReminderKind>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Record)]
pub struct SendingSignals {
    pub bulk: bool,
    pub automated: bool,
    pub marketing: bool,
    pub one_click: bool,
}

impl From<mail_model::SendingSignals> for SendingSignals {
    fn from(signals: mail_model::SendingSignals) -> SendingSignals {
        SendingSignals {
            bulk: signals.bulk,
            automated: signals.automated,
            marketing: signals.marketing,
            one_click: signals.one_click,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Hash, uniffi::Record)]
pub struct StreamStateKey {
    pub account_id: String,
    pub stream_key: String,
}

impl From<StreamStateKey> for mail_model::StreamStateKey {
    fn from(key: StreamStateKey) -> mail_model::StreamStateKey {
        mail_model::StreamStateKey {
            account_id: key.account_id,
            stream_key: key.stream_key,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct StreamNotificationState {
    pub account_id: String,
    pub stream_key: String,
    pub window_started_at: i64,
    pub last_alerted_at: i64,
    pub burst_count: u32,
    pub summary_notification_id: i32,
    pub recent_subjects: Vec<String>,
    pub burst_email_ids: Vec<String>,
}

impl From<mail_model::StreamNotificationState> for StreamNotificationState {
    fn from(state: mail_model::StreamNotificationState) -> StreamNotificationState {
        StreamNotificationState {
            account_id: state.account_id,
            stream_key: state.stream_key,
            window_started_at: state.window_started_at,
            last_alerted_at: state.last_alerted_at,
            burst_count: state.burst_count,
            summary_notification_id: state.summary_notification_id,
            recent_subjects: state.recent_subjects,
            burst_email_ids: state
                .burst_email_ids
                .into_iter()
                .map(|id| id.to_string())
                .collect(),
        }
    }
}

impl From<StreamNotificationState> for mail_model::StreamNotificationState {
    fn from(state: StreamNotificationState) -> mail_model::StreamNotificationState {
        mail_model::StreamNotificationState {
            account_id: state.account_id,
            stream_key: state.stream_key,
            window_started_at: state.window_started_at,
            last_alerted_at: state.last_alerted_at,
            burst_count: state.burst_count,
            summary_notification_id: state.summary_notification_id,
            recent_subjects: state.recent_subjects,
            burst_email_ids: state
                .burst_email_ids
                .into_iter()
                .filter_map(|id| id.parse::<i64>().ok())
                .collect(),
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct NewMessage {
    pub mailbox_id: String,
    pub email: EmailSummary,
    pub category: Category,
    pub list_id: Option<String>,
    pub stream_key: Option<String>,
    pub bypass_signals: BypassSignals,
    pub signals: SendingSignals,
    pub is_muted: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct DigestEnqueueItem {
    pub account_id: String,
    pub email_id: String,
    pub stream_key: String,
    pub thread_id: String,
    pub mailbox_id: String,
    pub category: Category,
    pub scheduled_for: i64,
}

impl TryFrom<DigestEnqueueItem> for mail_model::DigestEnqueueItem {
    type Error = CoreError;

    fn try_from(item: DigestEnqueueItem) -> CoreResult<mail_model::DigestEnqueueItem> {
        Ok(mail_model::DigestEnqueueItem {
            account_id: item.account_id,
            email_id: parse_id(&item.email_id)?,
            stream_key: item.stream_key,
            thread_id: parse_id(&item.thread_id)?,
            mailbox_id: parse_id(&item.mailbox_id)?,
            category: item.category.into(),
            scheduled_for: item.scheduled_for,
        })
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct DigestItem {
    pub stream_key: String,
    pub enqueued_at: i64,
    pub scheduled_for: i64,
    pub message: NewMessage,
}

impl From<mail_model::DigestItem> for DigestItem {
    fn from(item: mail_model::DigestItem) -> DigestItem {
        DigestItem {
            stream_key: item.stream_key,
            enqueued_at: item.enqueued_at,
            scheduled_for: item.scheduled_for,
            message: item.message.into(),
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct ThreadPage {
    pub threads: Vec<ThreadSummary>,
    pub next_cursor: Option<String>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct InstantStreamRule {
    pub account_id: Option<String>,
    pub stream_key: String,
}

impl From<InstantStreamRule> for mail_model::InstantStreamRule {
    fn from(rule: InstantStreamRule) -> Self {
        Self {
            account_id: rule.account_id,
            stream_key: rule.stream_key,
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct BurstBundleConfig {
    pub window_ms: f64,
    pub min_threads: u32,
    pub unbundled_bundle_ids: Vec<String>,
    pub instant_stream_rules: Vec<InstantStreamRule>,
}

impl From<BurstBundleConfig> for mail_model::BurstBundleConfig {
    fn from(config: BurstBundleConfig) -> Self {
        Self {
            window_ms: config.window_ms as i64,
            min_threads: config.min_threads,
            unbundled_bundle_ids: config.unbundled_bundle_ids,
            instant_stream_rules: config
                .instant_stream_rules
                .into_iter()
                .map(mail_model::InstantStreamRule::from)
                .collect(),
        }
    }
}

// UniFFI 0.31 does not implement Lower/Lift for Box<Record> fields in #[derive(uniffi::Enum)],
// so ThreadSummary must remain unboxed at the FFI boundary to preserve the generated Kotlin schema.
#[allow(clippy::large_enum_variant)]
#[derive(Debug, Clone, uniffi::Enum)]
pub enum InboxListItem {
    SingleThread {
        thread: ThreadSummary,
    },
    BurstBundle {
        bundle_id: String,
        stream_key: String,
        stream_label: String,
        account_id: String,
        mailbox_id: String,
        window_start: f64,
        window_end: f64,
        unread_count: u32,
        total_count: u32,
        summary_rollup: String,
        threads: Vec<ThreadSummary>,
    },
}

impl From<mail_model::InboxListItem> for InboxListItem {
    fn from(item: mail_model::InboxListItem) -> Self {
        match item {
            mail_model::InboxListItem::SingleThread { thread } => InboxListItem::SingleThread {
                thread: (*thread).into(),
            },
            mail_model::InboxListItem::BurstBundle {
                bundle_id,
                stream_key,
                stream_label,
                account_id,
                mailbox_id,
                window_start,
                window_end,
                unread_count,
                total_count,
                summary_rollup,
                threads,
            } => InboxListItem::BurstBundle {
                bundle_id,
                stream_key,
                stream_label,
                account_id,
                mailbox_id: mailbox_id.to_string(),
                window_start: window_start as f64,
                window_end: window_end as f64,
                unread_count,
                total_count,
                summary_rollup,
                threads: convert_all(threads),
            },
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct InboxListPage {
    pub items: Vec<InboxListItem>,
    pub next_cursor: Option<String>,
    pub raw_thread_count: u32,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct Attachment {
    pub index: u32,
    pub filename: String,
    pub mime_type: String,
    pub size: f64,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct RenderedBody {
    pub html: Option<String>,
    pub text: String,
    pub bcc: Vec<Address>,
    pub has_remote_content: bool,
    pub attachments: Vec<Attachment>,
    pub unsubscribe: Option<Unsubscribe>,
    pub calendar: Option<String>,
    pub sender_auth: Option<SenderAuth>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct Unsubscribe {
    pub https_url: Option<String>,
    pub mailto: Option<String>,
    pub one_click: bool,
}

#[derive(Debug, Clone, uniffi::Enum)]
pub enum UnsubscribeOutcome {
    Done,
    OpenInBrowser { url: String },
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct Draft {
    pub account_id: String,
    pub to: Vec<Address>,
    pub cc: Vec<Address>,
    pub bcc: Vec<Address>,
    pub subject: String,
    pub body_text: String,
    pub body_html: Option<String>,
    pub in_reply_to_email_id: Option<String>,
    pub draft_email_id: Option<String>,
    pub attachments: Vec<OutgoingAttachment>,
    pub from: Option<Address>,
    pub reply_to: Option<Address>,
    pub calendar: Option<String>,
    pub follow_up_at: Option<i64>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct SavedMessage {
    pub subject: String,
    pub from: Vec<Address>,
    pub to: Vec<Address>,
    pub cc: Vec<Address>,
    pub reply_to: Vec<Address>,
    pub list_id: Option<String>,
    pub date: Option<i64>,
    pub sender_auth: Option<SenderAuth>,
    pub body: RenderedBody,
}

impl From<mail_model::SavedMessage> for SavedMessage {
    fn from(message: mail_model::SavedMessage) -> SavedMessage {
        SavedMessage {
            subject: message.subject,
            from: message.from.into_iter().map(Into::into).collect(),
            to: message.to.into_iter().map(Into::into).collect(),
            cc: message.cc.into_iter().map(Into::into).collect(),
            reply_to: message.reply_to.into_iter().map(Into::into).collect(),
            list_id: message.list_id,
            date: message.date,
            sender_auth: message.sender_auth.map(Into::into),
            body: message.body.into(),
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct OutgoingAttachment {
    pub path: String,
    pub filename: String,
    pub mime_type: String,
    pub content_id: Option<String>,
    pub is_inline: bool,
}

impl From<mail_model::OutgoingAttachment> for OutgoingAttachment {
    fn from(attachment: mail_model::OutgoingAttachment) -> OutgoingAttachment {
        OutgoingAttachment {
            path: attachment.path,
            filename: attachment.filename,
            mime_type: attachment.mime_type,
            content_id: attachment.content_id,
            is_inline: attachment.is_inline,
        }
    }
}

impl From<mail_model::Draft> for Draft {
    fn from(draft: mail_model::Draft) -> Draft {
        Draft {
            account_id: draft.account_id,
            to: draft.to.into_iter().map(Into::into).collect(),
            cc: draft.cc.into_iter().map(Into::into).collect(),
            bcc: draft.bcc.into_iter().map(Into::into).collect(),
            subject: draft.subject,
            body_text: draft.body_text,
            body_html: draft.body_html,
            in_reply_to_email_id: draft.in_reply_to_email_id.map(|id| id.to_string()),
            draft_email_id: draft.draft_email_id.map(|id| id.to_string()),
            attachments: draft.attachments.into_iter().map(Into::into).collect(),
            from: draft.from.map(Into::into),
            reply_to: draft.reply_to.map(Into::into),
            calendar: draft.calendar,
            follow_up_at: draft.follow_up_at,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum OutboxStatus {
    Scheduled,
    Queued,
    Sending,
    Failed,
}

impl From<mail_model::OutboxStatus> for OutboxStatus {
    fn from(status: mail_model::OutboxStatus) -> OutboxStatus {
        match status {
            mail_model::OutboxStatus::Scheduled => OutboxStatus::Scheduled,
            mail_model::OutboxStatus::Queued => OutboxStatus::Queued,
            mail_model::OutboxStatus::Sending => OutboxStatus::Sending,
            mail_model::OutboxStatus::Failed => OutboxStatus::Failed,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct DueReminder {
    pub email_id: String,
    pub thread_id: String,
    pub account_id: String,
    pub mailbox_id: String,
    pub kind: ReminderKind,
    pub sender: Option<String>,
    pub subject: Option<String>,
    pub snippet: Option<String>,
    pub remind_at: i64,
}

impl From<mail_model::DueReminder> for DueReminder {
    fn from(item: mail_model::DueReminder) -> DueReminder {
        DueReminder {
            email_id: item.email_id.to_string(),
            thread_id: item.thread_id.to_string(),
            account_id: item.account_id,
            mailbox_id: item.mailbox_id.to_string(),
            kind: item.kind.into(),
            sender: item.sender,
            subject: item.subject,
            snippet: item.snippet,
            remind_at: item.remind_at,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct OutboxMessage {
    pub id: String,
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

impl From<mail_model::OutboxMessage> for OutboxMessage {
    fn from(message: mail_model::OutboxMessage) -> OutboxMessage {
        OutboxMessage {
            id: message.id.to_string(),
            account_id: message.account_id,
            recipients: message.recipients,
            subject: message.subject,
            created_at: message.created_at,
            scheduled_at: message.scheduled_at,
            status: message.status.into(),
            attempts: message.attempts,
            last_error: message.last_error,
            in_flight: message.in_flight,
        }
    }
}

#[derive(Debug, Clone, Copy, uniffi::Enum)]
pub enum Keyword {
    Seen,
    Flagged,
    Answered,
    Pinned,
}

#[derive(Debug, Clone, uniffi::Enum)]
pub enum Destination {
    Mailbox { mailbox_id: String },
    Inbox,
    Archive,
    Junk,
    Trash,
    PermanentDelete,
}

impl Destination {
    fn into_engine(self) -> CoreResult<mail_sync::Destination> {
        Ok(match self {
            Destination::Mailbox { mailbox_id } => {
                mail_sync::Destination::Mailbox(parse_id(&mailbox_id)?)
            }
            Destination::Inbox => mail_sync::Destination::Inbox,
            Destination::Archive => mail_sync::Destination::Archive,
            Destination::Junk => mail_sync::Destination::Junk,
            Destination::Trash => mail_sync::Destination::Trash,
            Destination::PermanentDelete => mail_sync::Destination::PermanentDelete,
        })
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct EmailMove {
    pub email_ids: Vec<String>,
    pub from_mailbox_id: String,
    pub destination: Destination,
}

impl TryFrom<EmailMove> for mail_sync::EmailMove {
    type Error = CoreError;

    fn try_from(item: EmailMove) -> CoreResult<Self> {
        Ok(Self {
            email_ids: parse_ids(&item.email_ids)?,
            from_mailbox_id: parse_id(&item.from_mailbox_id)?,
            destination: item.destination.into_engine()?,
        })
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct Relocation {
    pub email_ids: Vec<String>,
    pub target_mailbox_id: Option<String>,
}

impl From<mail_sync::Relocation> for Relocation {
    fn from(relocation: mail_sync::Relocation) -> Self {
        Self {
            email_ids: relocation.email_ids.iter().map(i64::to_string).collect(),
            target_mailbox_id: relocation.target_mailbox_id.map(|id| id.to_string()),
        }
    }
}

#[derive(Debug, Clone, Copy, uniffi::Enum)]
pub enum StreamScopeKind {
    Stream,
    Sender,
    Domain,
    Category,
}

impl From<StreamScopeKind> for mail_model::StreamScopeKind {
    fn from(kind: StreamScopeKind) -> Self {
        match kind {
            StreamScopeKind::Stream => Self::Stream,
            StreamScopeKind::Sender => Self::Sender,
            StreamScopeKind::Domain => Self::Domain,
            StreamScopeKind::Category => Self::Category,
        }
    }
}

impl From<mail_model::StreamScopeKind> for StreamScopeKind {
    fn from(kind: mail_model::StreamScopeKind) -> Self {
        match kind {
            mail_model::StreamScopeKind::Stream => Self::Stream,
            mail_model::StreamScopeKind::Sender => Self::Sender,
            mail_model::StreamScopeKind::Domain => Self::Domain,
            mail_model::StreamScopeKind::Category => Self::Category,
        }
    }
}

#[derive(Debug, Clone, Copy, uniffi::Enum)]
pub enum DeliveryMode {
    Instant,
    BurstCoalesced,
    ScheduledDigest,
    SilentInInbox,
    Block,
}

impl From<DeliveryMode> for mail_model::DeliveryMode {
    fn from(mode: DeliveryMode) -> Self {
        match mode {
            DeliveryMode::Instant => Self::Instant,
            DeliveryMode::BurstCoalesced => Self::BurstCoalesced,
            DeliveryMode::ScheduledDigest => Self::ScheduledDigest,
            DeliveryMode::SilentInInbox => Self::SilentInInbox,
            DeliveryMode::Block => Self::Block,
        }
    }
}

impl From<mail_model::DeliveryMode> for DeliveryMode {
    fn from(mode: mail_model::DeliveryMode) -> Self {
        match mode {
            mail_model::DeliveryMode::Instant => Self::Instant,
            mail_model::DeliveryMode::BurstCoalesced => Self::BurstCoalesced,
            mail_model::DeliveryMode::ScheduledDigest => Self::ScheduledDigest,
            mail_model::DeliveryMode::SilentInInbox => Self::SilentInInbox,
            mail_model::DeliveryMode::Block => Self::Block,
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct StreamRule {
    pub id: String,
    pub account_id: Option<String>,
    pub scope_kind: StreamScopeKind,
    pub scope_value: String,
    pub delivery_mode: DeliveryMode,
    pub updated_at: f64,
}

impl From<mail_model::StreamRule> for StreamRule {
    fn from(rule: mail_model::StreamRule) -> Self {
        Self {
            id: rule.id.to_string(),
            account_id: rule.account_id,
            scope_kind: rule.scope_kind.into(),
            scope_value: rule.scope_value,
            delivery_mode: rule.delivery_mode.into(),
            updated_at: rule.updated_at as f64,
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct ThreadKey {
    pub mailbox_id: String,
    pub thread_id: String,
}

impl TryFrom<ThreadKey> for mail_model::ThreadKey {
    type Error = CoreError;

    fn try_from(key: ThreadKey) -> CoreResult<Self> {
        Ok(Self {
            mailbox_id: parse_id(&key.mailbox_id)?,
            thread_id: parse_id(&key.thread_id)?,
        })
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct ThreadRelocation {
    pub mailbox_id: String,
    pub email_ids: Vec<String>,
    pub target_mailbox_id: Option<String>,
}

impl From<mail_model::ThreadRelocation> for ThreadRelocation {
    fn from(relocation: mail_model::ThreadRelocation) -> Self {
        Self {
            mailbox_id: relocation.mailbox_id.to_string(),
            email_ids: relocation.email_ids.iter().map(i64::to_string).collect(),
            target_mailbox_id: relocation.target_mailbox_id.map(|id| id.to_string()),
        }
    }
}

#[derive(Debug, Clone, uniffi::Enum)]
pub enum ThreadScope {
    Unified,
    UnifiedStarred,
    UnifiedSent,
    UnifiedDrafts,
    UnifiedAllMail,
    Mailbox { mailbox_id: String },
    Snoozed,
    Muted,
}

impl TryFrom<ThreadScope> for mail_model::ThreadScope {
    type Error = CoreError;

    fn try_from(scope: ThreadScope) -> CoreResult<Self> {
        Ok(match scope {
            ThreadScope::Unified => mail_model::ThreadScope::Unified,
            ThreadScope::UnifiedStarred => mail_model::ThreadScope::UnifiedStarred,
            ThreadScope::UnifiedSent => mail_model::ThreadScope::UnifiedSent,
            ThreadScope::UnifiedDrafts => mail_model::ThreadScope::UnifiedDrafts,
            ThreadScope::UnifiedAllMail => mail_model::ThreadScope::UnifiedAllMail,
            ThreadScope::Mailbox { mailbox_id } => {
                mail_model::ThreadScope::Mailbox(parse_id(&mailbox_id)?)
            }
            ThreadScope::Snoozed => mail_model::ThreadScope::Snoozed,
            ThreadScope::Muted => mail_model::ThreadScope::Muted,
        })
    }
}

#[derive(Debug, Clone, Copy, Default, PartialEq, Eq, uniffi::Enum)]
pub enum ThreadSortOrder {
    #[default]
    NewestFirst,
    OldestFirst,
    UnreadFirst,
    StarredFirst,
    SenderAsc,
}

impl From<ThreadSortOrder> for mail_model::ThreadSortOrder {
    fn from(order: ThreadSortOrder) -> Self {
        match order {
            ThreadSortOrder::NewestFirst => Self::NewestFirst,
            ThreadSortOrder::OldestFirst => Self::OldestFirst,
            ThreadSortOrder::UnreadFirst => Self::UnreadFirst,
            ThreadSortOrder::StarredFirst => Self::StarredFirst,
            ThreadSortOrder::SenderAsc => Self::SenderAsc,
        }
    }
}

#[derive(Debug, Clone, Default, uniffi::Record)]
pub struct ThreadFilter {
    pub unread: bool,
    pub flagged: bool,
    pub pinned: bool,
    pub to_me: bool,
    pub cc_me: bool,
    pub with_attachment: bool,
    pub since: Option<f64>,
    pub account_ids: Vec<String>,
    pub keep_thread_ids: Vec<String>,
    pub sort_order: ThreadSortOrder,
}

impl TryFrom<ThreadFilter> for mail_model::ThreadFilter {
    type Error = CoreError;

    fn try_from(filter: ThreadFilter) -> CoreResult<Self> {
        Ok(Self {
            unread: filter.unread,
            flagged: filter.flagged,
            pinned: filter.pinned,
            to_me: filter.to_me,
            cc_me: filter.cc_me,
            with_attachment: filter.with_attachment,
            since: filter.since.map(|since| since as i64),
            account_ids: filter.account_ids,
            keep_thread_ids: parse_ids(&filter.keep_thread_ids)?,
            sort_order: filter.sort_order.into(),
        })
    }
}

#[derive(Debug, Clone, Copy, uniffi::Enum)]
pub enum SyncErrorKind {
    Network,
    Auth,
    Server,
}

#[derive(Debug, Clone, uniffi::Enum)]
pub enum SyncStatus {
    Idle {
        last_synced_at: Option<f64>,
    },
    Syncing,
    Failed {
        kind: SyncErrorKind,
        message: String,
    },
    Offline,
}

#[derive(Clone, uniffi::Enum)]
pub enum CoreEvent {
    MailboxesChanged {
        mailbox_ids: Vec<String>,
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
        failed_op_id: Option<String>,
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
        email_id: String,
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

#[uniffi::export(with_foreign)]
pub trait EventListener: Send + Sync {
    fn on_event(&self, event: CoreEvent);
}

impl From<mail_model::Security> for Security {
    fn from(security: mail_model::Security) -> Security {
        match security {
            mail_model::Security::Tls => Security::Tls,
            mail_model::Security::StartTls => Security::StartTls,
        }
    }
}

impl From<Security> for mail_model::Security {
    fn from(security: Security) -> mail_model::Security {
        match security {
            Security::Tls => mail_model::Security::Tls,
            Security::StartTls => mail_model::Security::StartTls,
        }
    }
}

impl From<mail_model::ServerEndpoint> for ServerEndpoint {
    fn from(endpoint: mail_model::ServerEndpoint) -> ServerEndpoint {
        ServerEndpoint {
            host: endpoint.host,
            port: endpoint.port,
            security: endpoint.security.into(),
        }
    }
}

impl From<ServerEndpoint> for mail_model::ServerEndpoint {
    fn from(endpoint: ServerEndpoint) -> mail_model::ServerEndpoint {
        mail_model::ServerEndpoint {
            host: endpoint.host,
            port: endpoint.port,
            security: endpoint.security.into(),
        }
    }
}

impl From<mail_model::Account> for Account {
    fn from(account: mail_model::Account) -> Account {
        Account {
            id: account.id,
            email: account.email,
            display_name: account.display_name,
            username: account.username,
            smtp_username: account.smtp_username,
            imap: account.imap.into(),
            smtp: account.smtp.into(),
            color: account.color,
            authentication: account.authentication.into(),
            sync_window_days: account.sync_window_days,
        }
    }
}

impl From<mail_model::Authentication> for Authentication {
    fn from(authentication: mail_model::Authentication) -> Authentication {
        match authentication {
            mail_model::Authentication::Password => Authentication::Password,
            mail_model::Authentication::Microsoft => Authentication::Microsoft,
            mail_model::Authentication::Google => Authentication::Google,
            mail_model::Authentication::Server => Authentication::Server,
        }
    }
}

impl From<Authentication> for mail_model::Authentication {
    fn from(authentication: Authentication) -> mail_model::Authentication {
        match authentication {
            Authentication::Password => mail_model::Authentication::Password,
            Authentication::Microsoft => mail_model::Authentication::Microsoft,
            Authentication::Google => mail_model::Authentication::Google,
            Authentication::Server => mail_model::Authentication::Server,
        }
    }
}

impl From<mail_model::MailboxRole> for MailboxRole {
    fn from(role: mail_model::MailboxRole) -> MailboxRole {
        use mail_model::MailboxRole as Role;
        match role {
            Role::Inbox => MailboxRole::Inbox,
            Role::Sent => MailboxRole::Sent,
            Role::Drafts => MailboxRole::Drafts,
            Role::Trash => MailboxRole::Trash,
            Role::Junk => MailboxRole::Junk,
            Role::Archive => MailboxRole::Archive,
            Role::All => MailboxRole::All,
            Role::Flagged => MailboxRole::Flagged,
        }
    }
}

impl From<mail_model::Mailbox> for Mailbox {
    fn from(mailbox: mail_model::Mailbox) -> Mailbox {
        Mailbox {
            id: mailbox.id.to_string(),
            account_id: mailbox.account_id,
            name: mailbox.name,
            depth: mailbox.depth,
            parent_id: mailbox.parent_id.map(|id| id.to_string()),
            role: mailbox.role.map(Into::into),
            selectable: mailbox.selectable,
            total_count: mailbox.total_count,
            unread_count: mailbox.unread_count,
            remote_unfetched_unread: mailbox.remote_unfetched_unread,
            sync_in_background: mailbox.sync_in_background,
            notify_new_mail: mailbox.notify_new_mail,
        }
    }
}

impl From<mail_model::Address> for Address {
    fn from(address: mail_model::Address) -> Address {
        Address {
            name: address.name,
            email: address.email,
        }
    }
}

impl From<Address> for mail_model::Address {
    fn from(address: Address) -> mail_model::Address {
        mail_model::Address {
            name: address.name,
            email: address.email.trim().to_owned(),
        }
    }
}

fn model_draft(draft: Draft) -> CoreResult<mail_model::Draft> {
    let optional_id = |id: Option<String>| id.as_deref().map(parse_id).transpose();
    Ok(mail_model::Draft {
        account_id: draft.account_id,
        to: convert_all(draft.to),
        cc: convert_all(draft.cc),
        bcc: convert_all(draft.bcc),
        subject: draft.subject,
        body_text: draft.body_text,
        body_html: draft.body_html,
        in_reply_to_email_id: optional_id(draft.in_reply_to_email_id)?,
        draft_email_id: optional_id(draft.draft_email_id)?,
        attachments: draft
            .attachments
            .into_iter()
            .map(|attachment| mail_model::OutgoingAttachment {
                path: attachment.path,
                filename: attachment.filename,
                mime_type: attachment.mime_type,
                content_id: attachment.content_id,
                is_inline: attachment.is_inline,
            })
            .collect(),
        from: draft.from.map(Into::into),
        reply_to: draft.reply_to.map(Into::into),
        calendar: draft.calendar,
        follow_up_at: draft.follow_up_at,
    })
}

fn convert_all<From, To: std::convert::From<From>>(addresses: Vec<From>) -> Vec<To> {
    addresses.into_iter().map(Into::into).collect()
}

impl From<mail_model::EmailSummary> for EmailSummary {
    fn from(email: mail_model::EmailSummary) -> EmailSummary {
        EmailSummary {
            id: email.id.to_string(),
            account_id: email.account_id,
            thread_id: email.thread_id.to_string(),
            subject: email.subject,
            from: convert_all(email.from),
            to: convert_all(email.to),
            cc: convert_all(email.cc),
            reply_to: convert_all(email.reply_to),
            preview: email.preview,
            received_at: email.received_at as f64,
            is_seen: email.is_seen,
            is_flagged: email.is_flagged,
            is_answered: email.is_answered,
            is_draft: email.is_draft,
            has_attachment: email.has_attachment,
            original_sender: email.original_sender,
            list_id: email.list_id,
            stream_key: email.stream_key,
            bypass_signals: email.bypass_signals.into(),
            category: email.category.into(),
            sender_auth: email.sender_auth.map(Into::into),
        }
    }
}

fn thread_summary_to_ffi(
    thread: mail_model::ThreadSummary,
    group_by_thread: bool,
) -> ThreadSummary {
    let key = if group_by_thread {
        format!("{}:{}", thread.mailbox_id, thread.thread_id)
    } else {
        format!("{}:email:{}", thread.mailbox_id, thread.latest.id)
    };
    let mut summary = ThreadSummary::from(thread);
    summary.key = key;
    summary
}

fn inbox_list_item_to_ffi(item: mail_model::InboxListItem, group_by_thread: bool) -> InboxListItem {
    if group_by_thread {
        return InboxListItem::from(item);
    }
    match item {
        mail_model::InboxListItem::SingleThread { thread } => InboxListItem::SingleThread {
            thread: thread_summary_to_ffi(*thread, false),
        },
        other => InboxListItem::from(other),
    }
}

impl From<mail_model::ThreadSummary> for ThreadSummary {
    fn from(thread: mail_model::ThreadSummary) -> ThreadSummary {
        ThreadSummary {
            key: format!("{}:{}", thread.mailbox_id, thread.thread_id),
            thread_id: thread.thread_id.to_string(),
            mailbox_id: thread.mailbox_id.to_string(),
            account_id: thread.account_id,
            latest: thread.latest.into(),
            message_count: thread.message_count,
            unread_count: thread.unread_count,
            is_flagged: thread.is_flagged,
            is_pinned: thread.is_pinned,
            pinned_at: thread.pinned_at.map(|at| at as f64),
            is_muted: thread.is_muted,
            has_attachment: thread.has_attachment,
            attachments: thread
                .attachments
                .into_iter()
                .map(|attachment| ThreadAttachmentPreview {
                    email_id: attachment.email_id.to_string(),
                    index: attachment.index,
                    filename: attachment.filename,
                    mime_type: attachment.mime_type,
                    size: attachment.size as f64,
                })
                .collect(),
            last_received_at: thread.last_received_at as f64,
            category: thread.category.into(),
            remind_at: thread.remind_at.map(|at| at as f64),
            reminded: thread.reminded,
            reminder_kind: thread.reminder_kind.map(Into::into),
            bypass_signals: thread.bypass_signals.into(),
        }
    }
}

impl From<mail_model::RenderedBody> for RenderedBody {
    fn from(body: mail_model::RenderedBody) -> RenderedBody {
        RenderedBody {
            html: body.html,
            text: body.text,
            bcc: convert_all(body.bcc),
            has_remote_content: body.has_remote_content,
            attachments: body
                .attachments
                .into_iter()
                .map(|attachment| Attachment {
                    index: attachment.index,
                    filename: attachment.filename,
                    mime_type: attachment.mime_type,
                    size: attachment.size as f64,
                })
                .collect(),
            unsubscribe: body.unsubscribe.map(|unsubscribe| Unsubscribe {
                https_url: unsubscribe.https_url,
                mailto: unsubscribe.mailto,
                one_click: unsubscribe.one_click,
            }),
            calendar: body.calendar,
            sender_auth: body.sender_auth.map(Into::into),
        }
    }
}

impl From<Keyword> for mail_model::Keyword {
    fn from(keyword: Keyword) -> mail_model::Keyword {
        match keyword {
            Keyword::Seen => mail_model::Keyword::Seen,
            Keyword::Flagged => mail_model::Keyword::Flagged,
            Keyword::Answered => mail_model::Keyword::Answered,
            Keyword::Pinned => mail_model::Keyword::Pinned,
        }
    }
}

impl From<mail_model::SyncStatus> for SyncStatus {
    fn from(status: mail_model::SyncStatus) -> SyncStatus {
        use mail_model::SyncStatus as Status;
        match status {
            Status::Idle { last_synced_at } => SyncStatus::Idle {
                last_synced_at: last_synced_at.map(|at| at as f64),
            },
            Status::Syncing => SyncStatus::Syncing,
            Status::Failed { kind, message } => SyncStatus::Failed {
                kind: match kind {
                    mail_model::SyncErrorKind::Network => SyncErrorKind::Network,
                    mail_model::SyncErrorKind::Auth => SyncErrorKind::Auth,
                    mail_model::SyncErrorKind::Server => SyncErrorKind::Server,
                },
                message,
            },
            Status::Offline => SyncStatus::Offline,
        }
    }
}

impl From<mail_model::CoreEvent> for CoreEvent {
    fn from(event: mail_model::CoreEvent) -> CoreEvent {
        use mail_model::CoreEvent as Event;
        match event {
            Event::MailboxesChanged { mailbox_ids } => CoreEvent::MailboxesChanged {
                mailbox_ids: mailbox_ids.iter().map(ToString::to_string).collect(),
            },
            Event::AccountsChanged => CoreEvent::AccountsChanged,
            Event::SyncState { account_id, status } => CoreEvent::SyncState {
                account_id,
                status: status.into(),
            },
            Event::AuthRequired { account_id } => CoreEvent::AuthRequired { account_id },
            Event::OpFailed {
                account_id,
                message,
            } => CoreEvent::OpFailed {
                account_id,
                message,
            },
            Event::OutboxChanged {
                account_id,
                failed_count,
                failed_op_id,
                failed_subject,
                failed_recipient,
                error_message,
            } => CoreEvent::OutboxChanged {
                account_id,
                failed_count,
                failed_op_id: failed_op_id.map(|id| id.to_string()),
                failed_subject,
                failed_recipient,
                error_message,
            },
            Event::SecretChanged { account_id, secret } => {
                CoreEvent::SecretChanged { account_id, secret }
            }
            Event::NewMail { account_id } => CoreEvent::NewMail { account_id },
            Event::DraftSaved {
                account_id,
                email_id,
            } => CoreEvent::DraftSaved {
                account_id,
                email_id: email_id.to_string(),
            },
        }
    }
}

fn keywords(values: Vec<Keyword>) -> Vec<mail_model::Keyword> {
    values.into_iter().map(Into::into).collect()
}

static OPEN_CORES: LazyLock<Mutex<HashMap<PathBuf, Weak<MailCore>>>> =
    LazyLock::new(Default::default);

fn canonical_core_key(path: &Path) -> PathBuf {
    if let Ok(canonical) = std::fs::canonicalize(path) {
        return canonical;
    }
    let normalized = normalize_lexically(path);
    let mut tail = Vec::new();
    let mut current = normalized.as_path();
    while let Some(name) = current.file_name() {
        tail.push(name.to_os_string());
        let Some(parent) = current.parent() else {
            break;
        };
        if parent.as_os_str().is_empty() {
            if let Ok(cwd) = std::env::current_dir().and_then(std::fs::canonicalize) {
                let mut resolved = cwd;
                for part in tail.into_iter().rev() {
                    resolved.push(part);
                }
                return resolved;
            }
            break;
        }
        if let Ok(canonical_parent) = std::fs::canonicalize(parent) {
            let mut resolved = canonical_parent;
            for part in tail.into_iter().rev() {
                resolved.push(part);
            }
            return resolved;
        }
        current = parent;
    }
    normalized
}

fn normalize_lexically(path: &Path) -> PathBuf {
    let mut out = PathBuf::new();
    for component in path.components() {
        match component {
            Component::CurDir => {}
            Component::ParentDir => {
                if !out.pop() {
                    out.push(component.as_os_str());
                }
            }
            other => out.push(other.as_os_str()),
        }
    }
    if out.as_os_str().is_empty() {
        PathBuf::from(".")
    } else {
        out
    }
}

#[derive(Clone, Copy)]
enum LifecycleCommand {
    Foreground,
    Background,
}

#[derive(uniffi::Object)]
pub struct MailCore {
    key: PathBuf,
    engine: Arc<Engine>,
    lifecycle_tx: tokio::sync::mpsc::UnboundedSender<LifecycleCommand>,
    runtime: Option<tokio::runtime::Runtime>,
}

impl Drop for MailCore {
    fn drop(&mut self) {
        if let Ok(mut open_cores) = OPEN_CORES.lock()
            && open_cores
                .get(&self.key)
                .is_some_and(|entry| entry.strong_count() == 0)
        {
            open_cores.remove(&self.key);
        }
        if let Some(runtime) = self.runtime.take() {
            runtime.shutdown_background();
        }
    }
}

impl MailCore {
    async fn blocking<T: Send + 'static>(
        &self,
        work: impl FnOnce(&Engine) -> mail_model::Result<T> + Send + 'static,
    ) -> CoreResult<T> {
        let engine = self.engine.clone();
        self.runtime
            .as_ref()
            .expect("runtime alive while MailCore is alive")
            .spawn_blocking(move || work(&engine))
            .await
            .map_err(|error| CoreError::Storage {
                detail: error.to_string(),
            })?
            .map_err(Into::into)
    }

    async fn asynchronous<T: Send + 'static, F>(
        &self,
        work: impl FnOnce(Arc<Engine>) -> F,
    ) -> CoreResult<T>
    where
        F: Future<Output = mail_model::Result<T>> + Send + 'static,
    {
        self.runtime
            .as_ref()
            .expect("runtime alive while MailCore is alive")
            .spawn(work(self.engine.clone()))
            .await
            .map_err(|error| CoreError::Network {
                detail: error.to_string(),
            })?
            .map_err(Into::into)
    }
}

#[uniffi::export]
impl MailCore {
    #[uniffi::constructor]
    pub fn open(data_directory: String) -> CoreResult<Arc<MailCore>> {
        let key = canonical_core_key(Path::new(&data_directory));
        let mut open_cores = OPEN_CORES
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        open_cores.retain(|_, entry| entry.strong_count() > 0);
        if let Some(core) = open_cores.get(&key).and_then(Weak::upgrade) {
            return Ok(core);
        }
        let worker_threads = std::thread::available_parallelism()
            .map(|n| n.get().clamp(2, 4))
            .unwrap_or(2);
        let runtime = tokio::runtime::Builder::new_multi_thread()
            .worker_threads(worker_threads)
            .max_blocking_threads(16)
            .thread_keep_alive(std::time::Duration::from_secs(15))
            .thread_name("mail-core")
            .enable_all()
            .build()
            .map_err(|error| CoreError::Storage {
                detail: error.to_string(),
            })?;
        let engine = Engine::open(&key, runtime.handle().clone())?;
        let (lifecycle_tx, mut lifecycle_rx) =
            tokio::sync::mpsc::unbounded_channel::<LifecycleCommand>();
        let lifecycle_engine = engine.clone();
        let lifecycle_handle = runtime.handle().clone();
        runtime.spawn(async move {
            while let Some(command) = lifecycle_rx.recv().await {
                let engine = lifecycle_engine.clone();
                let _ = lifecycle_handle
                    .spawn_blocking(move || match command {
                        LifecycleCommand::Foreground => engine.on_foreground(),
                        LifecycleCommand::Background => engine.on_background(),
                    })
                    .await;
            }
        });
        let core = Arc::new(MailCore {
            key: key.clone(),
            engine,
            lifecycle_tx,
            runtime: Some(runtime),
        });
        open_cores.insert(key, Arc::downgrade(&core));
        Ok(core)
    }

    pub fn subscribe(&self, listener: Arc<dyn EventListener>) {
        self.engine.set_event_sink(Arc::new(move |event| {
            listener.on_event(event.into());
        }));
    }

    pub async fn discover(&self, email: String) -> CoreResult<ServerConfig> {
        let config = self
            .asynchronous(async move |engine| engine.discover(&email).await)
            .await?;
        Ok(ServerConfig {
            imap: config.imap.into(),
            smtp: config.smtp.into(),
            username: config.username,
            smtp_username: config.smtp_username,
        })
    }

    pub async fn add_account(
        &self,
        config: AccountConfig,
        secret: String,
        smtp_secret: Option<String>,
    ) -> CoreResult<Account> {
        let config = mail_model::AccountConfig {
            email: config.email,
            display_name: config.display_name,
            username: config.username,
            smtp_username: config.smtp_username,
            imap: config.imap.into(),
            smtp: config.smtp.into(),
        };
        let account = self
            .asynchronous(async move |engine| engine.add_account(config, secret, smtp_secret).await)
            .await?;
        Ok(account.into())
    }

    pub fn begin_sign_in(
        &self,
        provider: Authentication,
        login_hint: Option<String>,
    ) -> CoreResult<SignInRequest> {
        let request = self.engine.begin_sign_in(provider.into(), login_hint)?;
        Ok(SignInRequest {
            url: request.url,
            redirect_uri: request.redirect_uri,
        })
    }

    pub async fn probe_oauth(
        &self,
        email: String,
        imap: ServerEndpoint,
    ) -> CoreResult<Option<String>> {
        let imap: mail_model::ServerEndpoint = imap.into();
        self.asynchronous(async move |engine| engine.probe_oauth(&email, &imap).await)
            .await
    }

    pub async fn test_connection(
        &self,
        email: String,
        servers: ServerConfig,
        secret: Option<String>,
        smtp_secret: Option<String>,
    ) -> CoreResult<ConnectionTestResult> {
        let servers = mail_model::ServerConfig {
            imap: servers.imap.into(),
            smtp: servers.smtp.into(),
            username: servers.username,
            smtp_username: servers.smtp_username,
        };
        let result = self
            .asynchronous(async move |engine| {
                Ok(engine
                    .test_connection(&email, &servers, secret.as_deref(), smtp_secret.as_deref())
                    .await)
            })
            .await?;
        Ok(result.into())
    }

    pub async fn begin_server_sign_in(
        &self,
        email: String,
        servers: ServerConfig,
    ) -> CoreResult<SignInRequest> {
        let servers = mail_model::ServerConfig {
            imap: servers.imap.into(),
            smtp: servers.smtp.into(),
            username: servers.username,
            smtp_username: None,
        };
        let request = self
            .asynchronous(async move |engine| engine.begin_server_sign_in(&email, servers).await)
            .await?;
        Ok(SignInRequest {
            url: request.url,
            redirect_uri: request.redirect_uri,
        })
    }

    pub fn begin_account_sign_in(&self, account_id: String) -> CoreResult<SignInRequest> {
        let request = self.engine.begin_account_sign_in(&account_id)?;
        Ok(SignInRequest {
            url: request.url,
            redirect_uri: request.redirect_uri,
        })
    }

    pub async fn add_oauth_account(
        &self,
        callback_url: String,
        display_name: String,
    ) -> CoreResult<Account> {
        let account = self
            .asynchronous(async move |engine| {
                engine.add_oauth_account(&callback_url, &display_name).await
            })
            .await?;
        Ok(account.into())
    }

    pub async fn reauthorize(&self, account_id: String, callback_url: String) -> CoreResult<()> {
        self.asynchronous(async move |engine| engine.reauthorize(&account_id, &callback_url).await)
            .await
    }

    pub fn unlock_account(&self, account_id: String, secret: String) {
        self.engine.unlock_account(&account_id, secret);
    }

    pub fn unlock_smtp(&self, account_id: String, secret: String) {
        self.engine.unlock_smtp(&account_id, secret);
    }

    pub async fn update_servers(
        &self,
        account_id: String,
        servers: ServerConfig,
        secret: Option<String>,
        smtp_secret: Option<String>,
    ) -> CoreResult<()> {
        let servers = mail_model::ServerConfig {
            imap: servers.imap.into(),
            smtp: servers.smtp.into(),
            username: servers.username,
            smtp_username: servers.smtp_username,
        };
        self.asynchronous(async move |engine| {
            engine
                .update_servers(&account_id, servers, secret, smtp_secret)
                .await
        })
        .await
    }

    pub async fn list_accounts(&self) -> CoreResult<Vec<Account>> {
        Ok(convert_all(
            self.blocking(|engine| engine.list_accounts()).await?,
        ))
    }

    pub async fn rename_account(&self, account_id: String, display_name: String) -> CoreResult<()> {
        self.blocking(move |engine| engine.rename_account(&account_id, &display_name))
            .await
    }

    pub async fn set_account_color(&self, account_id: String, color: u32) -> CoreResult<()> {
        self.blocking(move |engine| engine.set_account_color(&account_id, color))
            .await
    }

    pub async fn set_account_sync_window(
        &self,
        account_id: String,
        sync_window_days: u32,
    ) -> CoreResult<()> {
        self.blocking(move |engine| engine.set_account_sync_window(&account_id, sync_window_days))
            .await
    }

    pub async fn set_mailbox_sync_preferences(
        &self,
        mailbox_id: String,
        sync_in_background: bool,
        notify_new_mail: bool,
    ) -> CoreResult<Mailbox> {
        let mailbox_id = parse_id(&mailbox_id)?;
        self.blocking(move |engine| {
            engine
                .set_mailbox_sync_preferences(mailbox_id, sync_in_background, notify_new_mail)
                .map(Mailbox::from)
        })
        .await
    }

    pub async fn remove_account(&self, account_id: String) -> CoreResult<()> {
        self.blocking(move |engine| engine.remove_account(&account_id))
            .await
    }

    pub async fn list_mailboxes(&self, account_id: Option<String>) -> CoreResult<Vec<Mailbox>> {
        Ok(convert_all(
            self.blocking(move |engine| engine.list_mailboxes(account_id.as_deref()))
                .await?,
        ))
    }

    pub async fn create_mailbox(
        &self,
        account_id: String,
        name: String,
        parent_mailbox_id: Option<String>,
    ) -> CoreResult<Mailbox> {
        let parent_id = parent_mailbox_id.as_deref().map(parse_id).transpose()?;
        self.asynchronous(async move |engine| {
            engine
                .create_mailbox(&account_id, &name, parent_id)
                .await
                .map(Mailbox::from)
        })
        .await
    }

    pub async fn rename_mailbox(
        &self,
        mailbox_id: String,
        new_name: String,
    ) -> CoreResult<Mailbox> {
        let mailbox_id = parse_id(&mailbox_id)?;
        self.asynchronous(async move |engine| {
            engine
                .rename_mailbox(mailbox_id, &new_name)
                .await
                .map(Mailbox::from)
        })
        .await
    }

    pub async fn delete_mailbox(&self, mailbox_id: String) -> CoreResult<()> {
        let mailbox_id = parse_id(&mailbox_id)?;
        self.asynchronous(async move |engine| engine.delete_mailbox(mailbox_id).await)
            .await
    }

    pub async fn list_threads(
        &self,
        scope: ThreadScope,
        filter: ThreadFilter,
        category: Option<Category>,
        cursor: Option<String>,
        limit: u32,
        group_by_thread: bool,
    ) -> CoreResult<ThreadPage> {
        let filter = mail_model::ThreadFilter::try_from(filter)?;
        let scope = mail_model::ThreadScope::try_from(scope)?;
        let page = self
            .blocking(move |engine| {
                engine.list_threads_with_grouping(
                    scope,
                    &filter,
                    category.map(Into::into),
                    cursor.as_deref(),
                    limit,
                    group_by_thread,
                )
            })
            .await?;
        Ok(ThreadPage {
            threads: page
                .threads
                .into_iter()
                .map(|thread| thread_summary_to_ffi(thread, group_by_thread))
                .collect(),
            next_cursor: page.next_cursor,
        })
    }

    pub async fn thread_summaries_by_ids(
        &self,
        thread_ids: Vec<String>,
        account_id: Option<String>,
        preferred_mailbox_id: Option<String>,
    ) -> CoreResult<Vec<ThreadSummary>> {
        if thread_ids.is_empty() {
            return Ok(Vec::new());
        }
        let thread_ids = parse_ids(&thread_ids)?;
        let account_id = account_id.and_then(|id| {
            let trimmed = id.trim();
            (!trimmed.is_empty()).then(|| trimmed.to_owned())
        });
        let preferred_mailbox_id = preferred_mailbox_id
            .as_deref()
            .map(str::trim)
            .filter(|id| !id.is_empty())
            .map(parse_id)
            .transpose()?;
        Ok(convert_all(
            self.blocking(move |engine| {
                engine.thread_summaries_by_ids(
                    &thread_ids,
                    account_id.as_deref(),
                    preferred_mailbox_id,
                )
            })
            .await?,
        ))
    }

    pub async fn unread_categories(
        &self,
        scope: ThreadScope,
        filter: ThreadFilter,
    ) -> CoreResult<Vec<Category>> {
        let filter = mail_model::ThreadFilter::try_from(filter)?;
        let scope = mail_model::ThreadScope::try_from(scope)?;
        Ok(convert_all(
            self.blocking(move |engine| engine.unread_categories(scope, &filter))
                .await?,
        ))
    }

    #[allow(clippy::too_many_arguments)]
    pub async fn list_inbox_items(
        &self,
        scope: ThreadScope,
        filter: ThreadFilter,
        category: Option<Category>,
        cursor: Option<String>,
        limit: u32,
        config: BurstBundleConfig,
        group_by_thread: bool,
    ) -> CoreResult<InboxListPage> {
        let filter = mail_model::ThreadFilter::try_from(filter)?;
        let scope = mail_model::ThreadScope::try_from(scope)?;
        let config = mail_model::BurstBundleConfig::from(config);
        let page = self
            .blocking(move |engine| {
                engine.list_inbox_items_with_grouping(
                    scope,
                    &filter,
                    category.map(Into::into),
                    cursor.as_deref(),
                    limit,
                    &config,
                    group_by_thread,
                )
            })
            .await?;
        Ok(InboxListPage {
            items: page
                .items
                .into_iter()
                .map(|item| inbox_list_item_to_ffi(item, group_by_thread))
                .collect(),
            next_cursor: page.next_cursor,
            raw_thread_count: page.raw_thread_count,
        })
    }

    pub async fn list_pinned_threads(
        &self,
        scope: ThreadScope,
        filter: ThreadFilter,
        category: Option<Category>,
        group_by_thread: bool,
    ) -> CoreResult<Vec<ThreadSummary>> {
        let filter = mail_model::ThreadFilter::try_from(filter)?;
        let scope = mail_model::ThreadScope::try_from(scope)?;
        let threads = self
            .blocking(move |engine| {
                engine.list_pinned_threads_with_grouping(
                    scope,
                    &filter,
                    category.map(Into::into),
                    group_by_thread,
                )
            })
            .await?;
        Ok(threads
            .into_iter()
            .map(|thread| thread_summary_to_ffi(thread, group_by_thread))
            .collect())
    }

    pub async fn starred_thread_count(&self) -> CoreResult<u32> {
        self.blocking(|engine| engine.starred_thread_count()).await
    }

    pub async fn muted_thread_count(&self) -> CoreResult<u32> {
        self.blocking(|engine| engine.muted_thread_count()).await
    }

    pub async fn thread_is_muted(&self, thread_id: String) -> CoreResult<bool> {
        let thread_id = parse_id(&thread_id)?;
        self.blocking(move |engine| engine.thread_is_muted(thread_id))
            .await
    }

    pub async fn set_account_aliases(
        &self,
        account_id: String,
        aliases: Vec<String>,
    ) -> CoreResult<()> {
        self.blocking(move |engine| engine.set_account_aliases(&account_id, &aliases))
            .await
    }

    pub async fn mute_thread(
        &self,
        mailbox_id: String,
        thread_id: String,
        hold_ms: u32,
    ) -> CoreResult<ThreadRelocation> {
        let mailbox_id = parse_id(&mailbox_id)?;
        let thread_id = parse_id(&thread_id)?;
        let hold = Duration::from_millis(hold_ms.into());
        let relocation = self
            .blocking(move |engine| engine.mute_thread(mailbox_id, thread_id, hold))
            .await?;
        Ok(ThreadRelocation::from(relocation))
    }

    pub async fn mute_threads(
        &self,
        threads: Vec<ThreadKey>,
        hold_ms: u32,
    ) -> CoreResult<Vec<ThreadRelocation>> {
        let threads: Vec<mail_model::ThreadKey> = threads
            .into_iter()
            .map(mail_model::ThreadKey::try_from)
            .collect::<CoreResult<_>>()?;
        let hold = Duration::from_millis(hold_ms.into());
        let relocations = self
            .blocking(move |engine| engine.mute_threads(&threads, hold))
            .await?;
        Ok(relocations
            .into_iter()
            .map(ThreadRelocation::from)
            .collect())
    }

    pub async fn unmute_thread(&self, thread_id: String) -> CoreResult<()> {
        let thread_id = parse_id(&thread_id)?;
        self.blocking(move |engine| engine.unmute_thread(thread_id))
            .await
    }

    pub async fn unmute_threads(&self, thread_ids: Vec<String>) -> CoreResult<()> {
        let thread_ids = parse_ids(&thread_ids)?;
        self.blocking(move |engine| engine.unmute_threads(&thread_ids))
            .await
    }

    pub async fn get_burst_bundle(
        &self,
        account_id: String,
        mailbox_id: String,
        stream_key: String,
        bundle_id: String,
        category: Option<Category>,
        config: BurstBundleConfig,
    ) -> CoreResult<Option<InboxListItem>> {
        let mailbox_id = parse_id(&mailbox_id)?;
        let config = mail_model::BurstBundleConfig::from(config);
        let item = self
            .blocking(move |engine| {
                engine.get_burst_bundle(
                    &account_id,
                    mailbox_id,
                    &stream_key,
                    &bundle_id,
                    category.map(Into::into),
                    &config,
                )
            })
            .await?;
        Ok(item.map(Into::into))
    }

    pub async fn thread_emails(
        &self,
        thread_id: String,
        context_mailbox_id: Option<String>,
    ) -> CoreResult<Vec<EmailSummary>> {
        let thread_id = parse_id(&thread_id)?;
        let context_mailbox_id = context_mailbox_id.as_deref().map(parse_id).transpose()?;
        Ok(convert_all(
            self.blocking(move |engine| engine.thread_emails(thread_id, context_mailbox_id))
                .await?,
        ))
    }

    pub async fn check_new_mail(&self, budget_ms: u32) -> CoreResult<Vec<NewMessage>> {
        let budget = Duration::from_millis(budget_ms.into());
        let found = self
            .asynchronous(async move |engine| engine.check_new_mail(budget).await)
            .await?;
        Ok(found.into_iter().map(NewMessage::from).collect())
    }

    pub async fn check_new_mail_for_account(
        &self,
        account_id: String,
        budget_ms: u32,
    ) -> CoreResult<Vec<NewMessage>> {
        let budget = Duration::from_millis(budget_ms.into());
        let found = self
            .asynchronous(async move |engine| {
                engine.check_new_mail_for_account(&account_id, budget).await
            })
            .await?;
        Ok(found.into_iter().map(NewMessage::from).collect())
    }

    pub async fn unread_inbox_email_ids(&self, email_ids: Vec<String>) -> CoreResult<Vec<String>> {
        let ids = parse_ids(&email_ids)?;
        let unread = self
            .blocking(move |engine| engine.unread_inbox_email_ids(&ids))
            .await?;
        Ok(unread.into_iter().map(|id| id.to_string()).collect())
    }

    pub async fn take_new_mail(&self, account_id: String) -> CoreResult<Vec<NewMessage>> {
        let found = self
            .blocking(move |engine| engine.take_new_mail(&account_id))
            .await?;
        Ok(found.into_iter().map(NewMessage::from).collect())
    }

    pub async fn pending_notifications(
        &self,
        account_id: Option<String>,
    ) -> CoreResult<Vec<NewMessage>> {
        let found = self
            .blocking(move |engine| engine.pending_notifications(account_id.as_deref()))
            .await?;
        Ok(found.into_iter().map(NewMessage::from).collect())
    }

    pub async fn acknowledge_notifications(&self, email_ids: Vec<String>) -> CoreResult<()> {
        let ids = parse_ids(&email_ids)?;
        self.blocking(move |engine| engine.acknowledge_notifications(&ids))
            .await
    }

    pub async fn stream_notification_states(
        &self,
        keys: Vec<StreamStateKey>,
    ) -> CoreResult<Vec<StreamNotificationState>> {
        if keys.is_empty() {
            return Ok(Vec::new());
        }
        let model_keys: Vec<mail_model::StreamStateKey> =
            keys.into_iter().map(Into::into).collect();
        let states = self
            .blocking(move |engine| engine.stream_notification_states(&model_keys))
            .await?;
        Ok(states
            .into_iter()
            .map(StreamNotificationState::from)
            .collect())
    }

    pub async fn persist_notification_routing_batch(
        &self,
        stream_states: Vec<StreamNotificationState>,
        digest_items: Vec<DigestEnqueueItem>,
    ) -> CoreResult<()> {
        if stream_states.is_empty() && digest_items.is_empty() {
            return Ok(());
        }
        let model_states: Vec<mail_model::StreamNotificationState> =
            stream_states.into_iter().map(Into::into).collect();
        let model_digests: Vec<mail_model::DigestEnqueueItem> = digest_items
            .into_iter()
            .map(TryInto::try_into)
            .collect::<CoreResult<Vec<_>>>()?;
        self.blocking(move |engine| {
            engine.persist_notification_routing_batch(&model_states, &model_digests)
        })
        .await
    }

    pub async fn resolve_stale_stream_summary_ids(
        &self,
        handled_email_ids: Vec<String>,
    ) -> CoreResult<Vec<i32>> {
        let ids: Vec<i64> = handled_email_ids
            .into_iter()
            .filter_map(|id| id.parse::<i64>().ok())
            .collect();
        if ids.is_empty() {
            return Ok(Vec::new());
        }
        self.blocking(move |engine| engine.resolve_stale_stream_summary_ids(&ids))
            .await
    }

    pub async fn drain_due_digest_items(&self, now_ms: i64) -> CoreResult<Vec<DigestItem>> {
        let items = self
            .blocking(move |engine| engine.drain_due_digest_items(now_ms))
            .await?;
        Ok(items.into_iter().map(DigestItem::from).collect())
    }

    pub async fn body(&self, email_id: String) -> CoreResult<RenderedBody> {
        let email_id = parse_id(&email_id)?;
        Ok(self
            .asynchronous(async move |engine| engine.body(email_id).await)
            .await?
            .into())
    }

    pub async fn unsubscribe(&self, email_id: String) -> CoreResult<UnsubscribeOutcome> {
        let email_id = parse_id(&email_id)?;
        self.blocking(move |engine| {
            engine.unsubscribe(email_id).map(|outcome| match outcome {
                mail_model::UnsubscribeOutcome::Done => UnsubscribeOutcome::Done,
                mail_model::UnsubscribeOutcome::OpenInBrowser { url } => {
                    UnsubscribeOutcome::OpenInBrowser { url }
                }
            })
        })
        .await
    }

    pub async fn read_message_file(&self, path: String) -> CoreResult<SavedMessage> {
        self.blocking(move |_| mail_sync::read_message_file(Path::new(&path)).map(Into::into))
            .await
    }

    pub async fn save_attachment_from_file(
        &self,
        path: String,
        index: u32,
        directory: String,
    ) -> CoreResult<String> {
        let directory = validated_directory(&directory)?;
        self.blocking(move |_| {
            mail_sync::save_attachment_from_file(Path::new(&path), index, &directory)
        })
        .await
    }

    pub async fn save_attachments_from_file(
        &self,
        path: String,
        indices: Vec<u32>,
        directory: String,
    ) -> CoreResult<Vec<SavedAttachmentResult>> {
        let directory = validated_directory(&directory)?;
        let requested = indices.clone();
        let outcomes = self
            .blocking(move |_| {
                mail_sync::save_attachments_from_file(Path::new(&path), &indices, &directory)
            })
            .await?;
        Ok(requested
            .into_iter()
            .zip(outcomes)
            .map(|(index, outcome)| match outcome {
                Ok(path) => SavedAttachmentResult {
                    index,
                    path: Some(path),
                    error: None,
                },
                Err(error) => SavedAttachmentResult {
                    index,
                    path: None,
                    error: Some(error.to_string()),
                },
            })
            .collect())
    }

    pub async fn readable_image(&self, path: String) -> CoreResult<Option<String>> {
        self.blocking(move |_| mail_sync::readable_image(Path::new(&path)))
            .await
    }

    pub async fn save_attachment(
        &self,
        email_id: String,
        index: u32,
        directory: String,
    ) -> CoreResult<String> {
        let email_id = parse_id(&email_id)?;
        let directory = validated_directory(&directory)?;
        self.asynchronous(async move |engine| {
            engine.save_attachment(email_id, index, directory).await
        })
        .await
    }

    pub async fn save_attachments(
        &self,
        email_id: String,
        indices: Vec<u32>,
        directory: String,
    ) -> CoreResult<Vec<SavedAttachmentResult>> {
        let email_id = parse_id(&email_id)?;
        let directory = validated_directory(&directory)?;
        let requested = indices.clone();
        let outcomes = self
            .asynchronous(async move |engine| {
                engine.save_attachments(email_id, indices, directory).await
            })
            .await?;
        Ok(requested
            .into_iter()
            .zip(outcomes)
            .map(|(index, outcome)| match outcome {
                Ok(path) => SavedAttachmentResult {
                    index,
                    path: Some(path),
                    error: None,
                },
                Err(error) => SavedAttachmentResult {
                    index,
                    path: None,
                    error: Some(error.to_string()),
                },
            })
            .collect())
    }

    pub async fn save_source(&self, email_id: String, directory: String) -> CoreResult<String> {
        let email_id = parse_id(&email_id)?;
        let directory = validated_directory(&directory)?;
        self.asynchronous(async move |engine| engine.save_source(email_id, directory).await)
            .await
    }

    pub async fn body_cache_stats(&self) -> CoreResult<BodyCacheStats> {
        self.blocking(|engine| engine.body_cache_stats().map(Into::into))
            .await
    }

    pub async fn evict_bodies(
        &self,
        max_bytes: Option<u64>,
        max_age_days: Option<u32>,
        preserve_flagged_and_unread: bool,
    ) -> CoreResult<u64> {
        let max_age_ms = max_age_days.map(|days| (days as i64) * 24 * 60 * 60 * 1000);
        self.blocking(move |engine| {
            engine.evict_bodies(max_bytes, max_age_ms, preserve_flagged_and_unread)
        })
        .await
    }

    pub async fn clear_all_bodies(&self) -> CoreResult<u64> {
        self.blocking(|engine| engine.clear_all_bodies()).await
    }

    pub async fn compact_database(&self) -> CoreResult<u64> {
        self.blocking(|engine| engine.compact_database()).await
    }

    pub async fn suggest_addresses(&self, query: String, limit: u32) -> CoreResult<Vec<Address>> {
        self.blocking(move |engine| engine.suggest_addresses(&query, limit).map(convert_all))
            .await
    }

    pub async fn search(
        &self,
        query: String,
        limit: u32,
        mailbox_ids: Vec<String>,
    ) -> CoreResult<Vec<SearchHit>> {
        let mailbox_ids = parse_ids(&mailbox_ids)?;
        let hits = self
            .blocking(move |engine| engine.search(&query, limit, &mailbox_ids))
            .await?;
        Ok(hits
            .into_iter()
            .map(|hit| SearchHit {
                email: hit.email.into(),
                mailbox_id: hit.mailbox_id.to_string(),
            })
            .collect())
    }

    pub async fn search_remote(
        &self,
        query: String,
        limit: u32,
        mailbox_ids: Vec<String>,
    ) -> CoreResult<RemoteSearchResult> {
        let mailbox_ids = parse_ids(&mailbox_ids)?;
        let result = self
            .asynchronous(async move |engine| {
                engine.search_remote(&query, limit, &mailbox_ids).await
            })
            .await?;
        Ok(RemoteSearchResult {
            hits: result
                .hits
                .into_iter()
                .map(|hit| SearchHit {
                    email: hit.email.into(),
                    mailbox_id: hit.mailbox_id.to_string(),
                })
                .collect(),
            fetched_count: result.fetched_count,
            failed_accounts: result.failed_accounts,
        })
    }

    pub async fn set_sender_category(&self, sender: String, category: Category) -> CoreResult<()> {
        self.blocking(move |engine| engine.set_sender_category(&sender, category.into()))
            .await
    }

    pub async fn list_stream_rules(
        &self,
        account_id: Option<String>,
    ) -> CoreResult<Vec<StreamRule>> {
        let rules = self
            .blocking(move |engine| engine.list_stream_rules(account_id.as_deref()))
            .await?;
        Ok(rules.into_iter().map(StreamRule::from).collect())
    }

    pub async fn set_stream_rule(
        &self,
        account_id: Option<String>,
        scope_kind: StreamScopeKind,
        scope_value: String,
        delivery_mode: DeliveryMode,
    ) -> CoreResult<StreamRule> {
        let rule = self
            .blocking(move |engine| {
                engine.set_stream_rule(
                    account_id.as_deref(),
                    scope_kind.into(),
                    &scope_value,
                    delivery_mode.into(),
                )
            })
            .await?;
        Ok(rule.into())
    }

    pub async fn delete_stream_rule(&self, rule_id: String) -> CoreResult<bool> {
        let rule_id = parse_id(&rule_id)?;
        self.blocking(move |engine| engine.delete_stream_rule(rule_id))
            .await
    }

    pub async fn list_blocked_senders(
        &self,
        account_id: Option<String>,
    ) -> CoreResult<Vec<StreamRule>> {
        let rules = self
            .blocking(move |engine| engine.list_blocked_senders(account_id.as_deref()))
            .await?;
        Ok(rules.into_iter().map(StreamRule::from).collect())
    }

    pub async fn block_sender(
        &self,
        account_id: Option<String>,
        sender_email: String,
    ) -> CoreResult<StreamRule> {
        let rule = self
            .blocking(move |engine| engine.block_sender(account_id.as_deref(), &sender_email))
            .await?;
        Ok(rule.into())
    }

    pub async fn unblock_sender(
        &self,
        account_id: Option<String>,
        sender_email: String,
    ) -> CoreResult<bool> {
        self.blocking(move |engine| engine.unblock_sender(account_id.as_deref(), &sender_email))
            .await
    }

    pub async fn set_keywords(
        &self,
        email_ids: Vec<String>,
        add: Vec<Keyword>,
        remove: Vec<Keyword>,
    ) -> CoreResult<()> {
        let email_ids = parse_ids(&email_ids)?;
        self.blocking(move |engine| {
            engine.set_keywords(&email_ids, &keywords(add), &keywords(remove))
        })
        .await
    }

    pub async fn set_reminder_with_kind(
        &self,
        email_id: String,
        remind_at: f64,
        kind: ReminderKind,
    ) -> CoreResult<()> {
        let email_id = parse_id(&email_id)?;
        let kind: mail_model::ReminderKind = kind.into();
        self.blocking(move |engine| engine.set_reminder_with_kind(email_id, remind_at as i64, kind))
            .await
    }

    pub async fn clear_thread_reminders(&self, thread_id: String) -> CoreResult<Vec<String>> {
        let thread_id = parse_id(&thread_id)?;
        let email_ids = self
            .blocking(move |engine| engine.clear_thread_reminders(thread_id))
            .await?;
        Ok(email_ids.iter().map(i64::to_string).collect())
    }

    pub async fn surface_due_reminders(&self) -> CoreResult<Vec<String>> {
        let email_ids = self
            .blocking(|engine| engine.surface_due_reminders())
            .await?;
        Ok(email_ids.iter().map(i64::to_string).collect())
    }

    pub async fn surface_due_reminder_details(&self) -> CoreResult<Vec<DueReminder>> {
        let reminders = self
            .blocking(|engine| engine.surface_due_reminder_details())
            .await?;
        Ok(reminders.into_iter().map(Into::into).collect())
    }

    pub async fn acknowledge_reminder_notifications(
        &self,
        email_ids: Vec<String>,
    ) -> CoreResult<()> {
        let email_ids = parse_ids(&email_ids)?;
        self.blocking(move |engine| engine.acknowledge_reminder_notifications(&email_ids))
            .await
    }

    pub async fn next_reminder_at(&self) -> CoreResult<Option<i64>> {
        self.blocking(|engine| engine.next_reminder_at()).await
    }

    pub async fn thread_reminder(
        &self,
        mailbox_id: String,
        thread_id: String,
    ) -> CoreResult<ThreadReminder> {
        let (mailbox_id, thread_id) = (parse_id(&mailbox_id)?, parse_id(&thread_id)?);
        let (remind_at, reminded, reminder_kind) = self
            .blocking(move |engine| engine.thread_reminder_with_kind(mailbox_id, thread_id))
            .await?;
        Ok(ThreadReminder {
            remind_at: remind_at.map(|at| at as f64),
            reminded,
            reminder_kind: reminder_kind.map(Into::into),
        })
    }

    pub async fn thread_category(
        &self,
        mailbox_id: String,
        thread_id: String,
    ) -> CoreResult<Option<Category>> {
        let (mailbox_id, thread_id) = (parse_id(&mailbox_id)?, parse_id(&thread_id)?);
        let category = self
            .blocking(move |engine| engine.thread_category(mailbox_id, thread_id))
            .await?;
        Ok(category.map(Into::into))
    }

    pub async fn pending_reminders(&self) -> CoreResult<Vec<String>> {
        let email_ids = self.blocking(|engine| engine.pending_reminders()).await?;
        Ok(email_ids.iter().map(i64::to_string).collect())
    }

    pub async fn pending_reminder_count(&self) -> CoreResult<u32> {
        self.blocking(|engine| engine.pending_reminder_count())
            .await
    }

    pub async fn set_thread_keywords(
        &self,
        mailbox_id: String,
        thread_id: String,
        add: Vec<Keyword>,
        remove: Vec<Keyword>,
    ) -> CoreResult<()> {
        let (mailbox_id, thread_id) = (parse_id(&mailbox_id)?, parse_id(&thread_id)?);
        self.blocking(move |engine| {
            engine.set_thread_keywords(mailbox_id, thread_id, &keywords(add), &keywords(remove))
        })
        .await
    }

    pub async fn set_threads_keywords(
        &self,
        threads: Vec<ThreadKey>,
        add: Vec<Keyword>,
        remove: Vec<Keyword>,
    ) -> CoreResult<Vec<String>> {
        let threads: Vec<mail_model::ThreadKey> = threads
            .into_iter()
            .map(mail_model::ThreadKey::try_from)
            .collect::<CoreResult<_>>()?;
        let changed = self
            .blocking(move |engine| {
                engine.set_threads_keywords(&threads, &keywords(add), &keywords(remove))
            })
            .await?;
        Ok(changed.iter().map(i64::to_string).collect())
    }

    pub async fn move_thread(
        &self,
        mailbox_id: String,
        thread_id: String,
        destination: Destination,
        hold_ms: u32,
    ) -> CoreResult<Relocation> {
        let (mailbox_id, thread_id) = (parse_id(&mailbox_id)?, parse_id(&thread_id)?);
        let destination = destination.into_engine()?;
        let hold = Duration::from_millis(hold_ms.into());
        self.blocking(move |engine| {
            engine
                .move_thread(mailbox_id, thread_id, destination, hold)
                .map(Relocation::from)
        })
        .await
    }

    pub async fn move_threads(
        &self,
        threads: Vec<ThreadKey>,
        destination: Destination,
        hold_ms: u32,
    ) -> CoreResult<Vec<ThreadRelocation>> {
        let threads: Vec<mail_model::ThreadKey> = threads
            .into_iter()
            .map(mail_model::ThreadKey::try_from)
            .collect::<CoreResult<_>>()?;
        let destination = destination.into_engine()?;
        let hold = Duration::from_millis(hold_ms.into());
        let relocations = self
            .blocking(move |engine| engine.move_threads(&threads, destination, hold))
            .await?;
        Ok(relocations
            .into_iter()
            .map(ThreadRelocation::from)
            .collect())
    }

    pub async fn move_emails(
        &self,
        email_ids: Vec<String>,
        from_mailbox_id: String,
        destination: Destination,
        hold_ms: u32,
    ) -> CoreResult<Relocation> {
        let (email_ids, from_mailbox_id) = (parse_ids(&email_ids)?, parse_id(&from_mailbox_id)?);
        let destination = destination.into_engine()?;
        let hold = Duration::from_millis(hold_ms.into());
        self.blocking(move |engine| {
            engine
                .move_emails(&email_ids, from_mailbox_id, destination, hold)
                .map(Relocation::from)
        })
        .await
    }

    pub async fn move_emails_batch(
        &self,
        moves: Vec<EmailMove>,
        hold_ms: u32,
    ) -> CoreResult<Vec<Relocation>> {
        let moves: Vec<mail_sync::EmailMove> = moves
            .into_iter()
            .map(mail_sync::EmailMove::try_from)
            .collect::<CoreResult<_>>()?;
        let hold = Duration::from_millis(hold_ms.into());
        self.blocking(move |engine| {
            engine
                .move_emails_batch(&moves, hold)
                .map(|relocations| relocations.into_iter().map(Relocation::from).collect())
        })
        .await
    }

    pub async fn empty_mailbox(&self, mailbox_id: String) -> CoreResult<()> {
        let mailbox_id = parse_id(&mailbox_id)?;
        self.blocking(move |engine| engine.empty_mailbox(mailbox_id))
            .await
    }

    pub async fn send(&self, draft: Draft) -> CoreResult<()> {
        let draft = model_draft(draft)?;
        self.blocking(move |engine| engine.send(draft)).await
    }

    pub async fn schedule_send(&self, draft: Draft, scheduled_at: i64) -> CoreResult<String> {
        let draft = model_draft(draft)?;
        self.blocking(move |engine| {
            engine
                .schedule_send(draft, scheduled_at)
                .map(|id| id.to_string())
        })
        .await
    }

    pub async fn list_outbox(&self, account_id: Option<String>) -> CoreResult<Vec<OutboxMessage>> {
        self.blocking(move |engine| {
            engine
                .list_outbox(account_id.as_deref())
                .map(|items| items.into_iter().map(OutboxMessage::from).collect())
        })
        .await
    }

    pub async fn reschedule_outbox_message(
        &self,
        op_id: String,
        scheduled_at: i64,
    ) -> CoreResult<()> {
        let op_id = parse_id(&op_id)?;
        self.blocking(move |engine| engine.reschedule_outbox_message(op_id, scheduled_at))
            .await
    }

    pub async fn cancel_scheduled_send(
        &self,
        op_id: String,
        attachment_directory: String,
    ) -> CoreResult<()> {
        let op_id = parse_id(&op_id)?;
        let directory = validated_directory(&attachment_directory)?;
        self.blocking(move |engine| engine.cancel_scheduled_send(op_id, &directory))
            .await
    }

    pub async fn next_scheduled_send_at(&self) -> CoreResult<Option<i64>> {
        self.blocking(move |engine| engine.next_scheduled_send_at())
            .await
    }

    pub async fn drain_due_sends(&self, budget_ms: u32) -> CoreResult<()> {
        let budget = Duration::from_millis(budget_ms.into());
        self.asynchronous(async move |engine| engine.drain_due_sends(budget).await)
            .await
    }

    pub async fn retry_outbox_message(&self, op_id: String) -> CoreResult<()> {
        let op_id = parse_id(&op_id)?;
        self.blocking(move |engine| engine.retry_outbox_message(op_id))
            .await
    }

    pub async fn retry_outbox_messages(&self, op_ids: Vec<String>) -> CoreResult<()> {
        let op_ids = parse_ids(&op_ids)?;
        if op_ids.is_empty() {
            return Ok(());
        }
        self.blocking(move |engine| engine.retry_outbox_messages(&op_ids))
            .await
    }

    pub async fn cancel_outbox_message(&self, op_id: String) -> CoreResult<()> {
        let op_id = parse_id(&op_id)?;
        self.blocking(move |engine| engine.cancel_outbox_message(op_id))
            .await
    }

    pub async fn edit_outbox_message(
        &self,
        op_id: String,
        attachment_directory: String,
    ) -> CoreResult<Draft> {
        let op_id = parse_id(&op_id)?;
        let directory = validated_directory(&attachment_directory)?;
        self.blocking(move |engine| {
            engine
                .edit_outbox_message(op_id, &directory)
                .map(Draft::from)
        })
        .await
    }

    pub async fn release_outbox_edit(&self, op_id: String) -> CoreResult<()> {
        let op_id = parse_id(&op_id)?;
        self.blocking(move |engine| engine.release_outbox_edit(op_id))
            .await
    }

    pub async fn commit_outbox_edit_send(&self, op_id: String, draft: Draft) -> CoreResult<()> {
        let op_id = parse_id(&op_id)?;
        let draft = model_draft(draft)?;
        self.blocking(move |engine| engine.commit_outbox_edit_send(op_id, draft))
            .await
    }

    pub async fn commit_outbox_edit_schedule_send(
        &self,
        op_id: String,
        draft: Draft,
        scheduled_at: i64,
    ) -> CoreResult<String> {
        let op_id = parse_id(&op_id)?;
        let draft = model_draft(draft)?;
        self.blocking(move |engine| {
            engine
                .commit_outbox_edit_schedule_send(op_id, draft, scheduled_at)
                .map(|id| id.to_string())
        })
        .await
    }

    pub async fn commit_outbox_edit_save_draft(
        &self,
        op_id: String,
        draft: Draft,
    ) -> CoreResult<()> {
        let op_id = parse_id(&op_id)?;
        let draft = model_draft(draft)?;
        self.blocking(move |engine| engine.commit_outbox_edit_save_draft(op_id, draft))
            .await
    }

    pub async fn save_draft(&self, draft: Draft) -> CoreResult<()> {
        let draft = model_draft(draft)?;
        self.blocking(move |engine| engine.save_draft(draft)).await
    }

    pub async fn delete_draft(&self, account_id: String, email_id: String) -> CoreResult<()> {
        let email_id = parse_id(&email_id)?;
        self.blocking(move |engine| engine.delete_draft(&account_id, email_id))
            .await
    }

    pub fn sync_now(&self, account_id: Option<String>) {
        self.engine.sync_now(account_id.as_deref());
    }

    pub async fn open_mailbox(&self, mailbox_id: String) -> CoreResult<()> {
        let mailbox_id = parse_id(&mailbox_id)?;
        self.blocking(move |engine| engine.open_mailbox(mailbox_id))
            .await
    }

    pub async fn load_older(&self, mailbox_id: String) -> CoreResult<()> {
        let mailbox_id = parse_id(&mailbox_id)?;
        self.blocking(move |engine| engine.load_older(mailbox_id))
            .await
    }

    pub fn on_foreground(&self) {
        let _ = self.lifecycle_tx.send(LifecycleCommand::Foreground);
    }

    pub fn on_background(&self) {
        let _ = self.lifecycle_tx.send(LifecycleCommand::Background);
    }

    pub fn set_background_watch(&self, enabled: bool) {
        self.engine.set_background_watch(enabled);
    }

    pub async fn list_templates(
        &self,
        account_id: Option<String>,
    ) -> CoreResult<Vec<EmailTemplate>> {
        self.blocking(move |engine| {
            Ok(engine
                .list_templates(account_id.as_deref())?
                .into_iter()
                .map(EmailTemplate::from)
                .collect())
        })
        .await
    }

    pub async fn create_template(
        &self,
        title: String,
        subject: Option<String>,
        body: String,
        account_id: Option<String>,
    ) -> CoreResult<EmailTemplate> {
        self.blocking(move |engine| {
            engine
                .create_template(&title, subject.as_deref(), &body, account_id.as_deref())
                .map(EmailTemplate::from)
        })
        .await
    }

    pub async fn update_template(
        &self,
        id: String,
        title: String,
        subject: Option<String>,
        body: String,
        account_id: Option<String>,
    ) -> CoreResult<EmailTemplate> {
        let id = parse_id(&id)?;
        self.blocking(move |engine| {
            engine
                .update_template(id, &title, subject.as_deref(), &body, account_id.as_deref())
                .map(EmailTemplate::from)
        })
        .await
    }

    pub async fn delete_template(&self, id: String) -> CoreResult<bool> {
        let id = parse_id(&id)?;
        self.blocking(move |engine| engine.delete_template(id))
            .await
    }

    pub async fn increment_template_usage(&self, id: String) -> CoreResult<EmailTemplate> {
        let id = parse_id(&id)?;
        self.blocking(move |engine| engine.increment_template_usage(id).map(EmailTemplate::from))
            .await
    }

    pub async fn list_inbox_rules(&self, account_id: Option<String>) -> CoreResult<Vec<InboxRule>> {
        self.blocking(move |engine| {
            Ok(engine
                .list_inbox_rules(account_id.as_deref())?
                .into_iter()
                .map(InboxRule::from)
                .collect())
        })
        .await
    }

    pub async fn create_inbox_rule(&self, input: InboxRuleInput) -> CoreResult<InboxRule> {
        let input = mail_model::InboxRuleInput::try_from(input)?;
        self.blocking(move |engine| engine.create_inbox_rule(&input).map(InboxRule::from))
            .await
    }

    pub async fn update_inbox_rule(
        &self,
        id: String,
        input: InboxRuleInput,
    ) -> CoreResult<InboxRule> {
        let id = parse_id(&id)?;
        let input = mail_model::InboxRuleInput::try_from(input)?;
        self.blocking(move |engine| engine.update_inbox_rule(id, &input).map(InboxRule::from))
            .await
    }

    pub async fn set_inbox_rule_enabled(&self, id: String, enabled: bool) -> CoreResult<InboxRule> {
        let id = parse_id(&id)?;
        self.blocking(move |engine| {
            engine
                .set_inbox_rule_enabled(id, enabled)
                .map(InboxRule::from)
        })
        .await
    }

    pub async fn reorder_inbox_rules(
        &self,
        ordered_ids: Vec<String>,
    ) -> CoreResult<Vec<InboxRule>> {
        let ids = ordered_ids
            .iter()
            .map(|id| parse_id(id))
            .collect::<CoreResult<Vec<_>>>()?;
        self.blocking(move |engine| {
            Ok(engine
                .reorder_inbox_rules(&ids)?
                .into_iter()
                .map(InboxRule::from)
                .collect())
        })
        .await
    }

    pub async fn delete_inbox_rule(&self, id: String) -> CoreResult<bool> {
        let id = parse_id(&id)?;
        self.blocking(move |engine| engine.delete_inbox_rule(id))
            .await
    }

    pub async fn run_inbox_rule(&self, id: String) -> CoreResult<InboxRuleRunResult> {
        let id = parse_id(&id)?;
        self.blocking(move |engine| engine.run_inbox_rule(id).map(InboxRuleRunResult::from))
            .await
    }

    pub async fn run_all_inbox_rules(&self) -> CoreResult<InboxRuleRunResult> {
        self.blocking(move |engine| engine.run_all_inbox_rules().map(InboxRuleRunResult::from))
            .await
    }

    pub async fn undo_inbox_rule_run(&self, entries: Vec<InboxRuleUndoEntry>) -> CoreResult<u32> {
        let entries = entries
            .into_iter()
            .map(mail_model::InboxRuleUndoEntry::try_from)
            .collect::<CoreResult<Vec<_>>>()?;
        self.blocking(move |engine| engine.undo_inbox_rule_run(&entries))
            .await
    }
}

#[uniffi::export]
pub fn set_http_proxy(host: Option<String>, port: u32, exclusion_list: Vec<String>) {
    let proxy = match (
        host.filter(|value| !value.trim().is_empty()),
        u16::try_from(port).ok().filter(|value| *value > 0),
    ) {
        (Some(host), Some(port)) => Some(mail_model::HttpProxy {
            host,
            port,
            exclusion_list,
        }),
        _ => None,
    };
    mail_model::set_http_proxy(proxy);
}

fn validated_directory(directory: &str) -> CoreResult<PathBuf> {
    if directory.is_empty() || directory.contains('\0') {
        return Err(CoreError::InvalidInput {
            detail: "invalid target directory".into(),
        });
    }
    Ok(PathBuf::from(directory))
}

impl From<mail_model::NewMessage> for NewMessage {
    fn from(message: mail_model::NewMessage) -> NewMessage {
        NewMessage {
            mailbox_id: message.mailbox_id.to_string(),
            email: message.email.into(),
            category: message.category.into(),
            list_id: message.list_id,
            stream_key: message.stream_key,
            bypass_signals: message.bypass_signals.into(),
            signals: message.signals.into(),
            is_muted: message.is_muted,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn core_event_debug_redacts_secret_changed() {
        let event = CoreEvent::SecretChanged {
            account_id: "acct-1".into(),
            secret: "super-secret-oauth-token-12345".into(),
        };
        let rendered = format!("{event:?}");
        assert!(rendered.contains("acct-1"));
        assert!(rendered.contains("[REDACTED]"));
        assert!(!rendered.contains("super-secret-oauth-token-12345"));
    }

    #[test]
    fn validated_directory_rejects_empty_and_nul() {
        assert!(validated_directory("").is_err());
        assert!(validated_directory("/tmp/foo\0bar").is_err());
        assert!(validated_directory("/tmp/safe").is_ok());
    }

    #[test]
    fn email_move_parses_ids_and_rejects_invalid() {
        let parsed_move = mail_sync::EmailMove::try_from(EmailMove {
            email_ids: vec!["10".into(), "20".into()],
            from_mailbox_id: "4".into(),
            destination: Destination::Mailbox {
                mailbox_id: "1".into(),
            },
        })
        .unwrap();
        assert_eq!(
            parsed_move,
            mail_sync::EmailMove {
                email_ids: vec![10, 20],
                from_mailbox_id: 4,
                destination: mail_sync::Destination::Mailbox(1),
            }
        );
        assert!(
            mail_sync::EmailMove::try_from(EmailMove {
                email_ids: vec!["bad".into()],
                from_mailbox_id: "4".into(),
                destination: Destination::Mailbox {
                    mailbox_id: "1".into(),
                },
            })
            .is_err()
        );
    }

    #[test]
    fn open_cores_canonicalizes_paths_and_evicts_on_drop() {
        let base = std::env::temp_dir().join(format!(
            "mail-ffi-open-cores-{}-{}",
            std::process::id(),
            mail_model::now_millis()
        ));
        std::fs::create_dir_all(&base).unwrap();

        let non_existent = base.join("profile-a");
        let with_dot = base.join(".").join("profile-a");
        let with_slash = format!("{}/", non_existent.display());

        // Non-existent path and its lexical variants resolve to the same canonical key.
        assert_eq!(
            canonical_core_key(&non_existent),
            canonical_core_key(&with_dot)
        );
        assert_eq!(
            canonical_core_key(&non_existent),
            canonical_core_key(Path::new(&with_slash))
        );

        let core1 = MailCore::open(non_existent.to_string_lossy().into_owned()).unwrap();
        let core2 = MailCore::open(with_slash).unwrap();
        let core3 = MailCore::open(with_dot.to_string_lossy().into_owned()).unwrap();
        assert!(Arc::ptr_eq(&core1, &core2));
        assert!(Arc::ptr_eq(&core1, &core3));

        #[cfg(unix)]
        {
            let link = base.join("profile-link");
            std::os::unix::fs::symlink(&non_existent, &link).unwrap();
            let core4 = MailCore::open(link.to_string_lossy().into_owned()).unwrap();
            assert!(Arc::ptr_eq(&core1, &core4));
            drop(core4);
        }

        let key = core1.key.clone();
        drop(core1);
        drop(core2);
        drop(core3);

        {
            let open_cores = OPEN_CORES.lock().unwrap();
            assert!(
                !open_cores.contains_key(&key),
                "OPEN_CORES should evict entry after last Arc<MailCore> is dropped"
            );
        }

        // Re-opening after drop works cleanly.
        let reopened = MailCore::open(non_existent.to_string_lossy().into_owned()).unwrap();
        assert_eq!(reopened.key, key);
        drop(reopened);

        std::fs::remove_dir_all(&base).ok();
    }

    #[test]
    fn save_attachments_from_file_maps_results_and_isolates_errors() {
        let base = std::env::temp_dir().join(format!(
            "mail-ffi-batch-file-{}-{}",
            std::process::id(),
            mail_model::now_millis()
        ));
        std::fs::create_dir_all(&base).unwrap();
        let profile = base.join("profile");
        let out_dir = base.join("out");
        std::fs::create_dir_all(&out_dir).unwrap();
        let eml_path = base.join("multi.eml");
        std::fs::write(
            &eml_path,
            concat!(
                "From: a@example.com\r\n",
                "Subject: Multi\r\n",
                "MIME-Version: 1.0\r\n",
                "Content-Type: multipart/mixed; boundary=\"m\"\r\n\r\n",
                "--m\r\nContent-Type: text/plain\r\n\r\nHi\r\n",
                "--m\r\nContent-Type: text/plain; name=\"a.txt\"\r\n",
                "Content-Disposition: attachment; filename=\"a.txt\"\r\n\r\n",
                "ALPHA\r\n",
                "--m\r\nContent-Type: text/plain; name=\"b.txt\"\r\n",
                "Content-Disposition: attachment; filename=\"b.txt\"\r\n\r\n",
                "BETA\r\n",
                "--m--\r\n",
            ),
        )
        .unwrap();

        let core = MailCore::open(profile.to_string_lossy().into_owned()).unwrap();
        let rt = tokio::runtime::Runtime::new().unwrap();

        let results = rt
            .block_on(core.save_attachments_from_file(
                eml_path.to_string_lossy().into_owned(),
                vec![1, 9, 0],
                out_dir.to_string_lossy().into_owned(),
            ))
            .unwrap();
        assert_eq!(results.len(), 3);
        assert_eq!(results[0].index, 1);
        assert!(results[0].error.is_none());
        assert_eq!(
            std::fs::read(results[0].path.as_deref().unwrap()).unwrap(),
            b"BETA"
        );
        assert_eq!(results[1].index, 9);
        assert!(results[1].path.is_none());
        assert!(results[1].error.is_some());
        assert_eq!(results[2].index, 0);
        assert!(results[2].error.is_none());
        assert_eq!(
            std::fs::read(results[2].path.as_deref().unwrap()).unwrap(),
            b"ALPHA"
        );

        // Invalid directory is rejected at the FFI boundary.
        assert!(
            rt.block_on(core.save_attachments_from_file(
                eml_path.to_string_lossy().into_owned(),
                vec![0],
                String::new(),
            ))
            .is_err()
        );

        // Missing source file propagates as a top-level error.
        assert!(
            rt.block_on(core.save_attachments_from_file(
                base.join("missing.eml").to_string_lossy().into_owned(),
                vec![0],
                out_dir.to_string_lossy().into_owned(),
            ))
            .is_err()
        );

        drop(core);
        std::fs::remove_dir_all(&base).ok();
    }
}
