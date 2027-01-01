mod accounts;
mod categories;
mod correspondents;
mod emails;
mod inbox_rules;
mod mailboxes;
mod notifications;
mod operations;
mod reminders;
mod stream_rules;
mod templates;
mod threads;

use std::path::Path;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Mutex, MutexGuard, TryLockError};

use mail_model::{
    Address, BypassSignals, Category, EmailSummary, Error, NewMessage, Result, SenderAuth,
    SendingSignals,
};
use rusqlite::{Connection, Row, Transaction};

pub use emails::{MessageLocation, ReplyContext};
pub use inbox_rules::{
    INBOX_RULE_BATCH_SIZE, InboxMailboxTarget, InboxRuleBatchCandidate, InboxRuleCandidate,
};
pub use mailboxes::MailboxSyncState;
pub use operations::{
    OperationRewrite, OutboxOperation, PendingOperation, ReleaseOutboxEditOutcome,
};

const MIGRATIONS: &[&str] = &[
    include_str!("migrations/0001_initial.sql"),
    include_str!("migrations/0002_search_by_date.sql"),
    include_str!("migrations/0003_unsubscribe.sql"),
    include_str!("migrations/0004_correspondents.sql"),
    include_str!("migrations/0005_notified_until.sql"),
    include_str!("migrations/0006_categories.sql"),
    include_str!("migrations/0007_unknown_signals.sql"),
    include_str!("migrations/0008_store_settings.sql"),
    include_str!("migrations/0009_stored_signals.sql"),
    include_str!("migrations/0010_render_html_again.sql"),
    include_str!("migrations/0011_authentication.sql"),
    include_str!("migrations/0012_oauth_server.sql"),
    include_str!("migrations/0013_original_sender.sql"),
    include_str!("migrations/0014_alias_senders.sql"),
    include_str!("migrations/0015_smtp_username.sql"),
    include_str!("migrations/0016_body_calendar.sql"),
    include_str!("migrations/0017_body_bcc.sql"),
    include_str!("migrations/0018_future_notified_until.sql"),
    include_str!("migrations/0019_reminders.sql"),
    include_str!("migrations/0020_unread_indexes.sql"),
    include_str!("migrations/0021_recompute_has_attachment.sql"),
    include_str!("migrations/0022_perf_indexes.sql"),
    include_str!("migrations/0023_body_cache_meta.sql"),
    include_str!("migrations/0024_sync_integrity.sql"),
    include_str!("migrations/0025_per_mailbox_flags.sql"),
    include_str!("migrations/0026_ignored_uid_canonical.sql"),
    include_str!("migrations/0027_stream_key_and_list_id.sql"),
    include_str!("migrations/0028_bypass_signals.sql"),
    include_str!("migrations/0029_notification_coalescing.sql"),
    include_str!("migrations/0030_stream_rules.sql"),
    include_str!("migrations/0031_body_cache_covering_index.sql"),
    include_str!("migrations/0032_unread_all_category_indexes.sql"),
    include_str!("migrations/0033_email_account_received_at.sql"),
    include_str!("migrations/0034_effective_sender_index.sql"),
    include_str!("migrations/0035_search_indexes.sql"),
    include_str!("migrations/0036_pending_op_blob.sql"),
    include_str!("migrations/0037_stream_burst_state.sql"),
    include_str!("migrations/0038_unify_stream_rules.sql"),
    include_str!("migrations/0039_snoozed_thread_indexes.sql"),
    include_str!("migrations/0040_remove_fts5_prefix_indexes.sql"),
    include_str!("migrations/0041_stream_rule_block_mode.sql"),
    include_str!("migrations/0042_drop_redundant_email_indexes.sql"),
    include_str!("migrations/0043_pending_op_edit_paused.sql"),
    include_str!("migrations/0044_stream_notification_active_burst_index.sql"),
    include_str!("migrations/0045_fk_cascade_indexes.sql"),
    include_str!("migrations/0046_email_templates.sql"),
    include_str!("migrations/0047_pinned_threads.sql"),
    include_str!("migrations/0048_follow_up_reminders.sql"),
    include_str!("migrations/0049_split_email_body_meta.sql"),
    include_str!("migrations/0050_reminder_notifications.sql"),
    include_str!("migrations/0051_inbox_rules.sql"),
    include_str!("migrations/0052_sync_window_and_folder_controls.sql"),
    include_str!("migrations/0053_unified_pinned_index.sql"),
    include_str!("migrations/0054_unified_smart_folder_indexes.sql"),
    include_str!("migrations/0055_sender_auth.sql"),
    include_str!("migrations/0056_muted_threads.sql"),
    include_str!("migrations/0057_mailbox_thread_role_indexes.sql"),
    include_str!("migrations/0058_email_bodystructure.sql"),
    include_str!("migrations/0059_email_mailbox_unthreaded_indexes.sql"),
    include_str!("migrations/0060_sort_order_indexes.sql"),
    include_str!("migrations/0061_email_mailbox_role_indexes.sql"),
];

pub struct Store {
    writer: Mutex<Connection>,
    readers: [Mutex<Connection>; 2],
    write_transactions: AtomicU64,
    read_queries: AtomicU64,
    body_reads: AtomicU64,
}

pub struct WriteTx<'a> {
    pub(crate) transaction: &'a Transaction<'a>,
}

impl Store {
    pub fn open(path: &Path) -> Result<Store> {
        let writer = open_connection(path, true)?;
        migrate(&writer)?;
        let reader_primary = open_connection(path, false)?;
        let reader_secondary = open_connection(path, false)?;
        Ok(Store {
            writer: Mutex::new(writer),
            readers: [Mutex::new(reader_primary), Mutex::new(reader_secondary)],
            write_transactions: AtomicU64::new(0),
            read_queries: AtomicU64::new(0),
            body_reads: AtomicU64::new(0),
        })
    }

    pub fn write_transaction_count(&self) -> u64 {
        self.write_transactions.load(Ordering::Relaxed)
    }

    pub fn read_query_count(&self) -> u64 {
        self.read_queries.load(Ordering::Relaxed)
    }

    pub fn body_read_count(&self) -> u64 {
        self.body_reads.load(Ordering::Relaxed)
    }

    pub fn write_tx<T>(&self, operation: impl FnOnce(&mut WriteTx<'_>) -> Result<T>) -> Result<T> {
        self.write(|transaction| {
            let mut tx = WriteTx { transaction };
            operation(&mut tx)
        })
    }

    fn read(&self) -> MutexGuard<'_, Connection> {
        self.read_queries.fetch_add(1, Ordering::Relaxed);
        match self.readers[0].try_lock() {
            Ok(guard) => return guard,
            Err(TryLockError::Poisoned(poisoned)) => return poisoned.into_inner(),
            Err(TryLockError::WouldBlock) => {}
        }
        self.readers[1]
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    fn write<T>(&self, operation: impl FnOnce(&Transaction) -> Result<T>) -> Result<T> {
        let mut connection = self
            .writer
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        let transaction = connection.transaction().storage()?;
        let result = operation(&transaction)?;
        transaction.commit().storage()?;
        self.write_transactions.fetch_add(1, Ordering::Relaxed);
        Ok(result)
    }

    #[doc(hidden)]
    pub fn with_writer_lock<T>(&self, operation: impl FnOnce() -> T) -> T {
        let _guard = self
            .writer
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        operation()
    }
}

fn open_connection(path: &Path, configure_wal: bool) -> Result<Connection> {
    let connection = Connection::open(path).storage()?;
    if configure_wal {
        connection
            .execute_batch(
                "PRAGMA journal_mode = WAL;
                 PRAGMA synchronous = NORMAL;
                 PRAGMA foreign_keys = ON;
                 PRAGMA temp_store = MEMORY;
                 PRAGMA busy_timeout = 5000;
                 PRAGMA cache_size = -16000;
                 PRAGMA mmap_size = 67108864;",
            )
            .storage()?;
    } else {
        connection
            .execute_batch(
                "PRAGMA query_only = ON;
                 PRAGMA synchronous = NORMAL;
                 PRAGMA foreign_keys = ON;
                 PRAGMA temp_store = MEMORY;
                 PRAGMA busy_timeout = 5000;
                 PRAGMA cache_size = -8000;
                 PRAGMA mmap_size = 67108864;",
            )
            .storage()?;
    }
    Ok(connection)
}

fn migrate(connection: &Connection) -> Result<()> {
    migrate_with(connection, MIGRATIONS)?;
    add_notified_email_id(connection)?;
    categories::classify_again(connection)?;
    emails::refetch_undecoded(connection)
}

fn add_notified_email_id(connection: &Connection) -> Result<()> {
    let present: bool = connection
        .query_row(
            "SELECT count(*) > 0 FROM pragma_table_info('account') WHERE name = 'notified_email_id'",
            [],
            |row| row.get(0),
        )
        .storage()?;
    if !present {
        connection
            .execute_batch(
                "ALTER TABLE account ADD COLUMN notified_email_id INTEGER NOT NULL DEFAULT 0",
            )
            .storage()?;
    }
    Ok(())
}

fn migrate_with(connection: &Connection, migrations: &[&str]) -> Result<()> {
    let version: i64 = connection
        .query_row("PRAGMA user_version", [], |row| row.get(0))
        .storage()?;
    let mut applied = false;
    for (index, migration) in migrations.iter().enumerate().skip(version as usize) {
        let transaction = connection.unchecked_transaction().storage()?;
        transaction.execute_batch(migration).storage()?;
        transaction
            .pragma_update(None, "user_version", index as i64 + 1)
            .storage()?;
        transaction.commit().storage()?;
        applied = true;
    }
    if applied {
        let _ = connection.execute_batch("PRAGMA analysis_limit = 400; PRAGMA optimize;");
    }
    Ok(())
}

pub(crate) trait StorageResult<T> {
    fn storage(self) -> Result<T>;
}

impl<T> StorageResult<T> for rusqlite::Result<T> {
    fn storage(self) -> Result<T> {
        self.map_err(|error| Error::Storage(error.to_string()))
    }
}

pub(crate) const EMAIL_COLUMN_COUNT: usize = 21;
pub(crate) const NEW_MESSAGE_COLUMN_COUNT: usize = EMAIL_COLUMN_COUNT + 4;

pub(crate) const EMAIL_COLUMNS: &str = "e.id, e.account_id, e.thread_id, e.subject, e.from_json, e.to_json, \
     e.cc_json, e.preview, e.received_at, e.is_seen, e.is_flagged, e.is_answered, e.has_attachment, \
     e.original_sender, e.reply_to_json, e.list_id, e.stream_key, e.bypass_signals, e.is_draft, \
     COALESCE(e.category, 0), e.sender_auth_json";

pub(crate) const SCOPED_EMAIL_COLUMNS: &str = "e.id, e.account_id, e.thread_id, e.subject, e.from_json, e.to_json, \
     e.cc_json, e.preview, e.received_at, COALESCE(em.is_seen, e.is_seen), COALESCE(em.is_flagged, e.is_flagged), \
     COALESCE(em.is_answered, e.is_answered), e.has_attachment, e.original_sender, e.reply_to_json, \
     e.list_id, e.stream_key, e.bypass_signals, COALESCE(em.is_draft, e.is_draft), \
     COALESCE(e.category, 0), e.sender_auth_json";

pub(crate) fn email_from_row(row: &Row, offset: usize) -> rusqlite::Result<EmailSummary> {
    Ok(EmailSummary {
        id: row.get(offset)?,
        account_id: row.get(offset + 1)?,
        thread_id: row.get(offset + 2)?,
        subject: row.get(offset + 3)?,
        from: addresses_from_json(&row.get::<_, String>(offset + 4)?),
        to: addresses_from_json(&row.get::<_, String>(offset + 5)?),
        cc: addresses_from_json(&row.get::<_, String>(offset + 6)?),
        reply_to: addresses_from_json(&row.get::<_, String>(offset + 14)?),
        preview: row.get(offset + 7)?,
        received_at: row.get(offset + 8)?,
        is_seen: row.get(offset + 9)?,
        is_flagged: row.get(offset + 10)?,
        is_answered: row.get(offset + 11)?,
        is_draft: row.get(offset + 18)?,
        has_attachment: row.get(offset + 12)?,
        original_sender: row.get(offset + 13)?,
        list_id: row.get(offset + 15)?,
        stream_key: row.get(offset + 16)?,
        bypass_signals: BypassSignals::from_bits(row.get(offset + 17)?),
        category: Category::from_code(row.get(offset + 19)?),
        sender_auth: sender_auth_from_json(row.get::<_, Option<String>>(offset + 20)?.as_deref()),
    })
}

pub(crate) fn new_message_from_row(row: &Row, offset: usize) -> rusqlite::Result<NewMessage> {
    let email = email_from_row(row, offset)?;
    let list_id = email.list_id.clone();
    let stream_key = email.stream_key.clone();
    let bypass_signals = email.bypass_signals;
    Ok(NewMessage {
        email,
        mailbox_id: row.get(offset + EMAIL_COLUMN_COUNT)?,
        category: Category::from_code(row.get(offset + EMAIL_COLUMN_COUNT + 1)?),
        list_id,
        stream_key,
        bypass_signals,
        signals: SendingSignals::from_bits(row.get(offset + EMAIL_COLUMN_COUNT + 2)?),
        is_muted: row.get(offset + EMAIL_COLUMN_COUNT + 3)?,
    })
}

pub(crate) fn addresses_to_json(addresses: &[Address]) -> String {
    serde_json::to_string(addresses).unwrap_or_else(|_| "[]".to_owned())
}

pub(crate) fn addresses_from_json(json: &str) -> Vec<Address> {
    serde_json::from_str(json).unwrap_or_default()
}

pub(crate) fn sender_auth_to_json(auth: Option<&SenderAuth>) -> Option<String> {
    auth.and_then(|value| serde_json::to_string(value).ok())
}

pub(crate) fn sender_auth_from_json(json: Option<&str>) -> Option<SenderAuth> {
    json.and_then(|value| serde_json::from_str(value).ok())
}

pub(crate) fn placeholders(count: usize) -> String {
    vec!["?"; count].join(",")
}

#[cfg(test)]
#[path = "../../../tests/mail_store/test_support.rs"]
pub(crate) mod test_support;

#[cfg(test)]
#[path = "../../../tests/mail_store/migration_tests.rs"]
mod migration_tests;

#[cfg(test)]
#[path = "../../../tests/mail_store/cached_html_tests.rs"]
mod cached_html_tests;

#[cfg(test)]
#[path = "../../../tests/mail_store/cached_invitation_tests.rs"]
mod cached_invitation_tests;

#[cfg(test)]
#[path = "../../../tests/mail_store/search_text_tests.rs"]
mod search_text_tests;

#[cfg(test)]
#[path = "../../../tests/mail_store/undecoded_tests.rs"]
mod undecoded_tests;

#[cfg(test)]
#[path = "../../../tests/mail_store/interrupted_migration_tests.rs"]
mod interrupted_migration_tests;

#[cfg(test)]
#[path = "../../../tests/mail_store/early_notified_until_tests.rs"]
mod early_notified_until_tests;

#[cfg(test)]
#[path = "../../../tests/mail_store/correspondent_migration_tests.rs"]
mod correspondent_migration_tests;

#[cfg(test)]
#[path = "../../../tests/mail_store/emails_regression_tests.rs"]
mod emails_regression_tests;
