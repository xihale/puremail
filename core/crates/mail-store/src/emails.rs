use std::borrow::Cow;
use std::collections::{HashMap, HashSet};
use std::sync::atomic::Ordering;

use mail_model::{
    Address, Attachment, BodyPart, BypassSignals, Category, Error, FetchedMessage, Flags, Keyword,
    NewMessage, ParsedSearchQuery, RenderedBody, Result, SearchHit, StreamKey, ThreadRef,
    Unsubscribe, now_millis,
};
use rusqlite::types::Value;
use rusqlite::{Connection, OptionalExtension, Transaction, params, params_from_iter};

use crate::accounts::advance_notified;
use crate::categories::category_of;
use crate::correspondents::record_received;
use crate::threads::refresh_threads;
use crate::{
    EMAIL_COLUMN_COUNT, EMAIL_COLUMNS, StorageResult, Store, WriteTx, addresses_from_json,
    addresses_to_json, email_from_row, new_message_from_row, placeholders, sender_auth_from_json,
    sender_auth_to_json,
};

const INDEXED_BODY_LIMIT: usize = 20_000;
const SQLITE_IN_CHUNK_SIZE: usize = 500;

pub(crate) const UNVERIFIED_ATTACHMENT_UIDS_SQL: &str = "SELECT em.uid
     FROM email e
     CROSS JOIN email_mailbox em ON em.email_id = e.id
     WHERE em.mailbox_id = ?1 AND e.attachment_verified = 0
     ORDER BY em.uid DESC";

// Allow a small 10-second clock-skew / SMTP transit tolerance on received_at while still
// relying on `e.id > a.notified_email_id` to guarantee every email is notified at most once
// and preventing old historical emails (loaded via LoadOlder) from triggering notifications.
const NEW_MAIL: &str = "FROM email e
     JOIN email_mailbox em ON em.email_id = e.id
     JOIN mailbox m ON m.id = em.mailbox_id
     JOIN account a ON a.id = m.account_id
     JOIN thread t ON t.id = e.thread_id
     WHERE m.account_id = ?1 AND (m.role = 'inbox' OR m.notify_new_mail = 1) AND em.is_seen = 0
       AND e.received_at >= (a.notified_until - 10000) AND e.id > a.notified_email_id
       AND NOT EXISTS (
         SELECT 1 FROM stream_rule sr
         WHERE sr.scope_kind = 'sender'
           AND sr.delivery_mode = 'Block'
           AND (sr.account_id = m.account_id OR sr.account_id IS NULL)
           AND sr.scope_value = lower(COALESCE(NULLIF(trim(e.original_sender), ''), e.sender, ''))
           AND NOT EXISTS (
             SELECT 1 FROM account own
             WHERE LOWER(TRIM(own.email)) = sr.scope_value
           )
       )";

fn new_mail(connection: &Connection, account_id: &str) -> Result<Vec<NewMessage>> {
    let mut statement = connection
        .prepare_cached(&format!(
            "SELECT {EMAIL_COLUMNS}, m.id, COALESCE(e.category, 0), COALESCE(e.signals, 0), COALESCE(t.is_muted, 0) {NEW_MAIL} ORDER BY e.received_at, e.id"
        ))
        .storage()?;
    statement
        .query_map([account_id], |row| new_message_from_row(row, 0))
        .storage()?
        .collect::<rusqlite::Result<_>>()
        .storage()
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct MessageLocation {
    pub email_id: i64,
    pub mailbox_id: i64,
    pub uid: Option<u32>,
}

#[derive(Debug, Clone)]
pub struct ReplyContext {
    pub account_id: String,
    pub message_id: Option<String>,
    pub references: Vec<String>,
    pub subject: Option<String>,
    pub from: Vec<Address>,
    pub reply_to: Vec<Address>,
}

impl Store {
    pub fn email_thread_id(&self, email_id: i64) -> Result<Option<i64>> {
        let connection = self.read();
        connection
            .prepare_cached("SELECT thread_id FROM email WHERE id = ?1")
            .storage()?
            .query_row([email_id], |row| row.get(0))
            .optional()
            .storage()
    }

    pub fn local_uids(&self, mailbox_id: i64) -> Result<Vec<u32>> {
        let connection = self.read();
        let mut statement = connection
            .prepare_cached(
                "SELECT uid FROM email_mailbox WHERE mailbox_id = ?1 AND uid IS NOT NULL",
            )
            .storage()?;
        statement
            .query_map([mailbox_id], |row| row.get(0))
            .storage()?
            .collect::<rusqlite::Result<_>>()
            .storage()
    }

    pub fn email_ids_for_uids(&self, mailbox_id: i64, uids: &[u32]) -> Result<Vec<i64>> {
        if uids.is_empty() {
            return Ok(Vec::new());
        }
        let connection = self.read();
        let mut out = Vec::new();
        for chunk in uids.chunks(SQLITE_IN_CHUNK_SIZE) {
            let mut statement = connection
                .prepare(&format!(
                    "SELECT email_id FROM email_mailbox
                     WHERE mailbox_id = ?1 AND uid IN ({})",
                    placeholders(chunk.len())
                ))
                .storage()?;
            let params: Vec<Value> = std::iter::once(Value::Integer(mailbox_id))
                .chain(chunk.iter().map(|&uid| Value::Integer(i64::from(uid))))
                .collect();
            let rows = statement
                .query_map(params_from_iter(params), |row| row.get::<_, i64>(0))
                .storage()?;
            for row in rows {
                out.push(row.storage()?);
            }
        }
        Ok(out)
    }

    pub fn email_id_map_for_uids(
        &self,
        mailbox_id: i64,
        uids: &[u32],
    ) -> Result<HashMap<u32, i64>> {
        if uids.is_empty() {
            return Ok(HashMap::new());
        }
        let connection = self.read();
        let mut out = HashMap::with_capacity(uids.len());
        for chunk in uids.chunks(SQLITE_IN_CHUNK_SIZE) {
            let mut statement = connection
                .prepare(&format!(
                    "SELECT uid, email_id FROM email_mailbox
                     WHERE mailbox_id = ?1 AND uid IN ({})",
                    placeholders(chunk.len())
                ))
                .storage()?;
            let params: Vec<Value> = std::iter::once(Value::Integer(mailbox_id))
                .chain(chunk.iter().map(|&uid| Value::Integer(i64::from(uid))))
                .collect();
            let rows = statement
                .query_map(params_from_iter(params), |row| {
                    Ok((row.get::<_, i64>(0)?, row.get::<_, i64>(1)?))
                })
                .storage()?;
            for row in rows {
                let (uid, email_id) = row.storage()?;
                if let Ok(uid_u32) = u32::try_from(uid) {
                    out.insert(uid_u32, email_id);
                }
            }
        }
        Ok(out)
    }

    pub fn local_uid_count(&self, mailbox_id: i64) -> Result<u32> {
        let connection = self.read();
        connection
            .query_row(
                "SELECT COUNT(*) FROM email_mailbox WHERE mailbox_id = ?1 AND uid IS NOT NULL",
                [mailbox_id],
                |row| row.get(0),
            )
            .storage()
    }

    pub fn local_unread_count(&self, mailbox_id: i64) -> Result<u32> {
        let connection = self.read();
        connection
            .query_row(
                "SELECT COUNT(*) FROM email_mailbox WHERE mailbox_id = ?1 AND is_seen = 0",
                [mailbox_id],
                |row| row.get(0),
            )
            .storage()
    }

    pub fn ignored_uids(&self, mailbox_id: i64) -> Result<Vec<u32>> {
        let connection = self.read();
        let mut statement = connection
            .prepare_cached("SELECT uid FROM ignored_uid WHERE mailbox_id = ?1")
            .storage()?;
        statement
            .query_map([mailbox_id], |row| row.get(0))
            .storage()?
            .collect::<rusqlite::Result<_>>()
            .storage()
    }

    pub fn ignore_uids(&self, mailbox_id: i64, uids: &[u32], reason: &str) -> Result<()> {
        if uids.is_empty() {
            return Ok(());
        }
        self.write(|transaction| {
            let mut statement = transaction
                .prepare_cached(
                    "INSERT INTO ignored_uid (mailbox_id, uid, reason) VALUES (?1, ?2, ?3)
                     ON CONFLICT (mailbox_id, uid) DO UPDATE SET reason = excluded.reason",
                )
                .storage()?;
            for uid in uids {
                statement
                    .execute(params![mailbox_id, uid, reason])
                    .storage()?;
            }
            Ok(())
        })
    }

    pub fn clear_ignored_uids(&self, mailbox_id: i64) -> Result<()> {
        self.write(|transaction| {
            transaction
                .execute(
                    "DELETE FROM ignored_uid WHERE mailbox_id = ?1",
                    [mailbox_id],
                )
                .storage()?;
            Ok(())
        })
    }

    pub fn prune_ignored_uids(&self, mailbox_id: i64, uids: &[u32]) -> Result<()> {
        if uids.is_empty() {
            return Ok(());
        }
        self.write(|transaction| {
            let mut statement = transaction
                .prepare_cached("DELETE FROM ignored_uid WHERE mailbox_id = ?1 AND uid = ?2")
                .storage()?;
            for uid in uids {
                statement.execute(params![mailbox_id, uid]).storage()?;
            }
            Ok(())
        })
    }

    pub fn insert_messages(
        &self,
        account_id: &str,
        mailbox_id: i64,
        messages: &[FetchedMessage],
    ) -> Result<()> {
        self.insert_messages_tracking_duplicates(account_id, mailbox_id, messages)?;
        Ok(())
    }

    pub fn insert_messages_tracking_duplicates(
        &self,
        account_id: &str,
        mailbox_id: i64,
        messages: &[FetchedMessage],
    ) -> Result<Vec<u32>> {
        self.write(|transaction| {
            let mut touched_threads = HashSet::new();
            let mut flag_sync_email_ids = Vec::new();
            let mut rejected_duplicate_uids = Vec::new();
            let mut next_email_id: i64 = transaction
                .query_row("SELECT COALESCE(MAX(id), 0) + 1 FROM email", [], |row| {
                    row.get(0)
                })
                .storage()?;
            let account_email: String = transaction
                .query_row(
                    "SELECT email FROM account WHERE id = ?1",
                    [account_id],
                    |row| row.get(0),
                )
                .storage()?;
            let mailbox_role: Option<String> = transaction
                .query_row("SELECT role FROM mailbox WHERE id = ?1", [mailbox_id], |row| {
                    row.get(0)
                })
                .optional()
                .storage()?
                .flatten();
            let unified = i64::from(mailbox_role.as_deref() == Some("inbox"));
            let now_ms = now_millis();
            let wakes_snoozed = !matches!(
                mailbox_role.as_deref(),
                Some("trash" | "junk" | "drafts")
            );
            let mut pending_follow_up_ids: HashSet<String> = transaction
                .prepare_cached("SELECT message_id FROM pending_follow_up WHERE account_id = ?1")
                .storage()?
                .query_map([account_id], |row| row.get(0))
                .storage()?
                .collect::<rusqlite::Result<_>>()
                .storage()?;
            let mut active_reminder_threads: HashSet<i64> = if wakes_snoozed {
                transaction
                    .prepare_cached(
                        "SELECT e.thread_id
                         FROM reminder r
                         CROSS JOIN email e ON e.id = r.email_id
                         WHERE e.account_id = ?1
                           AND (r.cancel_on_reply = 1 OR r.surfaced_at IS NULL)",
                    )
                    .storage()?
                    .query_map([account_id], |row| row.get(0))
                    .storage()?
                    .collect::<rusqlite::Result<_>>()
                    .storage()?
            } else {
                HashSet::new()
            };
            let mut existing_link = transaction
                .prepare_cached(
                    "SELECT uid FROM email_mailbox WHERE mailbox_id = ?1 AND email_id = ?2",
                )
                .storage()?;
            let mut link_mailbox = transaction
                .prepare_cached(&format!(
                    "INSERT INTO email_mailbox (
                       mailbox_id, email_id, uid, is_seen, is_flagged, is_answered, is_draft, is_pinned,
                       effective_ts, unified, is_muted, is_snoozed, pinned_at, mailbox_role, sender_sort_key
                     )
                     SELECT
                       ?1, e.id, ?3, ?4, ?5, ?6, ?7, ?8,
                       max(e.received_at, COALESCE(CASE WHEN r.surfaced_at IS NOT NULL THEN r.remind_at END, 0)),
                       ?9,
                       t.is_muted,
                       CASE WHEN r.email_id IS NOT NULL AND r.surfaced_at IS NULL THEN 1 ELSE 0 END,
                       ?10,
                       ?11,
                       {sender_sort_expr}
                     FROM email e
                     JOIN thread t ON t.id = e.thread_id
                     LEFT JOIN reminder r ON r.email_id = e.id
                     WHERE e.id = ?2
                     ON CONFLICT (mailbox_id, email_id) DO UPDATE SET
                       uid = CASE
                         WHEN email_mailbox.uid IS NULL OR excluded.uid > email_mailbox.uid
                         THEN excluded.uid
                         ELSE email_mailbox.uid
                       END,
                       is_seen = CASE
                         WHEN email_mailbox.uid IS NULL OR excluded.uid >= email_mailbox.uid
                         THEN excluded.is_seen
                         ELSE email_mailbox.is_seen
                       END,
                       is_flagged = CASE
                         WHEN email_mailbox.uid IS NULL OR excluded.uid >= email_mailbox.uid
                         THEN excluded.is_flagged
                         ELSE email_mailbox.is_flagged
                       END,
                       is_answered = CASE
                         WHEN email_mailbox.uid IS NULL OR excluded.uid >= email_mailbox.uid
                         THEN excluded.is_answered
                         ELSE email_mailbox.is_answered
                       END,
                       is_draft = CASE
                         WHEN email_mailbox.uid IS NULL OR excluded.uid >= email_mailbox.uid
                         THEN excluded.is_draft
                         ELSE email_mailbox.is_draft
                       END,
                       is_pinned = CASE
                         WHEN (email_mailbox.uid IS NULL OR excluded.uid >= email_mailbox.uid)
                           AND excluded.is_pinned != 0
                         THEN 1
                         ELSE email_mailbox.is_pinned
                       END,
                       effective_ts = excluded.effective_ts,
                       unified = excluded.unified,
                       is_muted = excluded.is_muted,
                       is_snoozed = excluded.is_snoozed,
                       pinned_at = CASE
                         WHEN (email_mailbox.uid IS NULL OR excluded.uid >= email_mailbox.uid)
                           AND excluded.is_pinned != 0
                         THEN COALESCE(email_mailbox.pinned_at, excluded.pinned_at)
                         ELSE email_mailbox.pinned_at
                       END,
                       mailbox_role = excluded.mailbox_role,
                       sender_sort_key = excluded.sender_sort_key",
                    sender_sort_expr = crate::threads::SENDER_SORT_EXPR,
                ))
                .storage()?;
            let mut ignore_duplicate = transaction
                .prepare_cached(
                    "INSERT INTO ignored_uid (mailbox_id, uid, reason, canonical_email_id)
                     VALUES (?1, ?2, 'duplicate', ?3)
                     ON CONFLICT (mailbox_id, uid) DO UPDATE SET
                       reason = excluded.reason,
                       canonical_email_id = excluded.canonical_email_id",
                )
                .storage()?;
            for message in messages {
                let existing = find_by_message_id(transaction, account_id, message)?;
                let (email_id, thread_id) = match existing {
                    Some(found) => found,
                    None => {
                        let (category, bypass_signals) =
                            category_of(transaction, &account_email, &message.headers)?;
                        let email_id = next_email_id;
                        next_email_id += 1;
                        let (inserted_email_id, inserted_thread_id, inserted_received_at) =
                            insert_email(
                                transaction,
                                email_id,
                                account_id,
                                mailbox_id,
                                message,
                                category,
                                bypass_signals,
                            )?;
                        record_received(
                            transaction,
                            &account_email,
                            &message.headers.from,
                            message.internal_date.unwrap_or_default(),
                        )?;
                        if !pending_follow_up_ids.is_empty()
                            && let Some(normalized_id) = message
                                .headers
                                .message_id
                                .as_deref()
                                .map(crate::reminders::normalize_message_id)
                                .filter(|id| !id.is_empty() && pending_follow_up_ids.contains(id))
                        {
                            pending_follow_up_ids.remove(&normalized_id);
                            if crate::reminders::bind_pending_follow_up_in_tx(
                                transaction,
                                account_id,
                                &account_email,
                                inserted_email_id,
                                inserted_thread_id,
                                Some(&normalized_id),
                            )? {
                                active_reminder_threads.insert(inserted_thread_id);
                            }
                        }
                        if wakes_snoozed && active_reminder_threads.contains(&inserted_thread_id) {
                            wake_snoozed_thread_on_reply(
                                transaction,
                                &account_email,
                                inserted_thread_id,
                                inserted_email_id,
                                inserted_received_at,
                                &message.headers.from,
                            )?;
                        }
                        (inserted_email_id, inserted_thread_id)
                    }
                };
                let previous_uid: Option<u32> = if existing.is_some() {
                    existing_link
                        .query_row(params![mailbox_id, email_id], |row| row.get(0))
                        .optional()
                        .storage()?
                        .flatten()
                } else {
                    None
                };
                let kept_older_duplicate = previous_uid.is_some_and(|uid| uid > message.uid);
                let displaced_older_uid = previous_uid.filter(|&uid| uid < message.uid);
                let flags = Flags {
                    deleted: false,
                    ..message.flags
                };
                let pinned_at = flags.pinned.then_some(now_ms);
                link_mailbox
                    .execute(params![
                        mailbox_id,
                        email_id,
                        message.uid,
                        flags.seen,
                        flags.flagged,
                        flags.answered,
                        flags.draft,
                        flags.pinned,
                        unified,
                        pinned_at,
                        mailbox_role.as_deref(),
                    ])
                    .storage()?;
                if kept_older_duplicate {
                    ignore_duplicate
                        .execute(params![mailbox_id, message.uid, email_id])
                        .storage()?;
                    rejected_duplicate_uids.push(message.uid);
                } else {
                    if let Some(old_uid) = displaced_older_uid {
                        ignore_duplicate
                            .execute(params![mailbox_id, old_uid, email_id])
                            .storage()?;
                    }
                    if existing.is_some() {
                        flag_sync_email_ids.push(email_id);
                    }
                }
                touched_threads.insert(thread_id);
            }
            drop(existing_link);
            drop(link_mailbox);
            drop(ignore_duplicate);
            sync_email_flag_projections(transaction, &flag_sync_email_ids)?;
            refresh_threads(transaction, &touched_threads)?;
            Ok(rejected_duplicate_uids)
        })
    }

    pub fn update_flags(&self, mailbox_id: i64, updates: &[(u32, Flags)]) -> Result<bool> {
        self.update_flags_with_pinned(mailbox_id, updates, true)
    }

    pub fn update_flags_with_pinned(
        &self,
        mailbox_id: i64,
        updates: &[(u32, Flags)],
        sync_pinned: bool,
    ) -> Result<bool> {
        self.write(|transaction| {
            let now_ms = now_millis();
            let mut changed_email_ids = Vec::new();
            let sql = if sync_pinned {
                "UPDATE email_mailbox
                 SET is_seen = ?3, is_flagged = ?4, is_answered = ?5, is_draft = ?6, is_pinned = ?7,
                     pinned_at = CASE WHEN ?7 != 0 THEN COALESCE(pinned_at, ?8) ELSE NULL END
                 WHERE mailbox_id = ?1 AND uid = ?2
                   AND (is_seen != ?3 OR is_flagged != ?4 OR is_answered != ?5 OR is_draft != ?6 OR is_pinned != ?7)
                 RETURNING email_id"
            } else {
                "UPDATE email_mailbox
                 SET is_seen = ?3, is_flagged = ?4, is_answered = ?5, is_draft = ?6,
                     is_pinned = CASE WHEN ?7 != 0 THEN 1 ELSE is_pinned END,
                     pinned_at = CASE WHEN ?7 != 0 THEN COALESCE(pinned_at, ?8) ELSE pinned_at END
                 WHERE mailbox_id = ?1 AND uid = ?2
                   AND (is_seen != ?3 OR is_flagged != ?4 OR is_answered != ?5 OR is_draft != ?6
                        OR (?7 != 0 AND is_pinned = 0))
                 RETURNING email_id"
            };
            let mut update = transaction.prepare_cached(sql).storage()?;
            for (uid, flags) in updates {
                let incoming = Flags {
                    deleted: false,
                    ..*flags
                };
                if let Some(email_id) = update
                    .query_row(
                        params![
                            mailbox_id,
                            uid,
                            incoming.seen,
                            incoming.flagged,
                            incoming.answered,
                            incoming.draft,
                            incoming.pinned,
                            now_ms,
                        ],
                        |row| row.get::<_, i64>(0),
                    )
                    .optional()
                    .storage()?
                {
                    changed_email_ids.push(email_id);
                }
            }
            drop(update);
            if changed_email_ids.is_empty() {
                return Ok(false);
            }
            sync_email_flag_projections(transaction, &changed_email_ids)?;
            let touched_threads = thread_ids_of(transaction, &changed_email_ids)?;
            refresh_threads(transaction, &touched_threads)?;
            Ok(!touched_threads.is_empty())
        })
    }

    pub fn remove_uids(&self, mailbox_id: i64, uids: &[u32]) -> Result<()> {
        if uids.is_empty() {
            return Ok(());
        }
        self.write(|transaction| {
            let mut email_ids = Vec::with_capacity(uids.len());
            let mut statement = transaction
                .prepare_cached("DELETE FROM email_mailbox WHERE mailbox_id = ?1 AND uid = ?2 RETURNING email_id")
                .storage()?;
            for uid in uids {
                let email_id: Option<i64> =
                    statement.query_row(params![mailbox_id, uid], |row| row.get(0)).optional().storage()?;
                email_ids.extend(email_id);
            }
            if !email_ids.is_empty() {
                let mut clear_duplicate = transaction
                    .prepare_cached(
                        "DELETE FROM ignored_uid
                         WHERE mailbox_id = ?1
                           AND reason = 'duplicate'
                           AND (canonical_email_id IS NULL OR canonical_email_id = ?2)",
                    )
                    .storage()?;
                for email_id in &email_ids {
                    clear_duplicate
                        .execute(params![mailbox_id, email_id])
                        .storage()?;
                }
            }
            remove_orphans(transaction, &email_ids)
        })
    }

    pub fn clear_mailbox(&self, mailbox_id: i64) -> Result<()> {
        self.write(|transaction| clear_mailbox_tx(transaction, mailbox_id))
    }

    pub fn clear_unconfirmed_links(&self, mailbox_id: i64) -> Result<bool> {
        self.write(|transaction| {
            let unconfirmed: Vec<i64> = transaction
                .prepare_cached(
                    "SELECT email_id FROM email_mailbox WHERE mailbox_id = ?1 AND uid IS NULL",
                )
                .storage()?
                .query_map([mailbox_id], |row| row.get(0))
                .storage()?
                .collect::<rusqlite::Result<_>>()
                .storage()?;
            if unconfirmed.is_empty() {
                return Ok(false);
            }
            let protected = protected_move_email_ids(transaction, mailbox_id)?;
            let mut deleted = Vec::new();
            let mut delete = transaction
                .prepare_cached(
                    "DELETE FROM email_mailbox
                     WHERE mailbox_id = ?1 AND email_id = ?2 AND uid IS NULL
                     RETURNING email_id",
                )
                .storage()?;
            for email_id in unconfirmed {
                if protected.contains(&email_id) {
                    continue;
                }
                if let Some(id) = delete
                    .query_row(params![mailbox_id, email_id], |row| row.get(0))
                    .optional()
                    .storage()?
                {
                    deleted.push(id);
                }
            }
            remove_orphans(transaction, &deleted)?;
            Ok(!deleted.is_empty())
        })
    }

    pub fn thread_email_ids(&self, mailbox_id: i64, thread_id: i64) -> Result<Vec<i64>> {
        let connection = self.read();
        let mut statement = connection
            .prepare_cached(
                "SELECT e.id FROM email e
                 WHERE e.thread_id = ?2
                   AND EXISTS (SELECT 1 FROM email_mailbox em WHERE em.mailbox_id = ?1 AND em.email_id = e.id)",
            )
            .storage()?;
        statement
            .query_map([mailbox_id, thread_id], |row| row.get(0))
            .storage()?
            .collect::<rusqlite::Result<_>>()
            .storage()
    }

    pub fn set_keywords(
        &self,
        email_ids: &[i64],
        add: &[Keyword],
        remove: &[Keyword],
    ) -> Result<Vec<i64>> {
        let (mailboxes, _) = self.set_keywords_returning_changed(email_ids, add, remove)?;
        Ok(mailboxes)
    }

    pub fn set_keywords_returning_changed(
        &self,
        email_ids: &[i64],
        add: &[Keyword],
        remove: &[Keyword],
    ) -> Result<(Vec<i64>, Vec<i64>)> {
        if email_ids.is_empty() {
            return Ok((Vec::new(), Vec::new()));
        }
        self.write(|transaction| set_keywords_tx(transaction, email_ids, add, remove))
    }

    pub fn threads_email_ids(&self, threads: &[ThreadRef]) -> Result<Vec<Vec<i64>>> {
        if threads.is_empty() {
            return Ok(Vec::new());
        }
        let mut by_mailbox: HashMap<i64, Vec<i64>> = HashMap::new();
        for thread in threads {
            by_mailbox
                .entry(thread.mailbox_id)
                .or_default()
                .push(thread.thread_id);
        }
        let connection = self.read();
        let mut resolved: HashMap<ThreadRef, Vec<i64>> = HashMap::with_capacity(threads.len());
        for (mailbox_id, mut thread_ids) in by_mailbox {
            thread_ids.sort_unstable();
            thread_ids.dedup();
            for chunk in thread_ids.chunks(SQLITE_IN_CHUNK_SIZE) {
                let id_list = placeholders(chunk.len());
                let mut statement = connection
                    .prepare(&format!(
                        "SELECT e.thread_id, e.id FROM email e
                         WHERE EXISTS (SELECT 1 FROM email_mailbox em WHERE em.mailbox_id = ? AND em.email_id = e.id)
                           AND e.thread_id IN ({id_list})"
                    ))
                    .storage()?;
                let rows = statement
                    .query_map(
                        params_from_iter(std::iter::once(mailbox_id).chain(chunk.iter().copied())),
                        |row| Ok((row.get::<_, i64>(0)?, row.get::<_, i64>(1)?)),
                    )
                    .storage()?;
                for row in rows {
                    let (thread_id, email_id) = row.storage()?;
                    resolved
                        .entry(ThreadRef {
                            mailbox_id,
                            thread_id,
                        })
                        .or_default()
                        .push(email_id);
                }
            }
        }
        Ok(threads
            .iter()
            .map(|thread| resolved.get(thread).cloned().unwrap_or_default())
            .collect())
    }

    pub fn accounts_of_emails(&self, email_ids: &[i64]) -> Result<HashMap<i64, String>> {
        if email_ids.is_empty() {
            return Ok(HashMap::new());
        }
        let connection = self.read();
        let mut accounts = HashMap::with_capacity(email_ids.len());
        for chunk in email_ids.chunks(SQLITE_IN_CHUNK_SIZE) {
            let mut statement = connection
                .prepare(&format!(
                    "SELECT id, account_id FROM email WHERE id IN ({})",
                    placeholders(chunk.len())
                ))
                .storage()?;
            let rows = statement
                .query_map(params_from_iter(chunk), |row| {
                    Ok((row.get::<_, i64>(0)?, row.get::<_, String>(1)?))
                })
                .storage()?;
            for row in rows {
                let (email_id, account_id) = row.storage()?;
                accounts.insert(email_id, account_id);
            }
        }
        Ok(accounts)
    }

    pub fn move_emails(
        &self,
        email_ids: &[i64],
        from_mailbox_id: i64,
        to_mailbox_id: Option<i64>,
    ) -> Result<Vec<MessageLocation>> {
        self.write(|transaction| {
            move_emails_tx(transaction, email_ids, from_mailbox_id, to_mailbox_id)
        })
    }

    pub fn fetch_location(&self, email_id: i64) -> Result<(String, u32)> {
        let (remote_name, uid, _) = self.fetch_location_with_size(email_id)?;
        Ok((remote_name, uid))
    }

    pub fn fetch_location_with_size(&self, email_id: i64) -> Result<(String, u32, u64)> {
        let connection = self.read();
        connection
            .query_row(
                "SELECT m.remote_name, em.uid, e.size
                 FROM email_mailbox em
                 JOIN mailbox m ON m.id = em.mailbox_id
                 JOIN email e ON e.id = em.email_id
                 WHERE em.email_id = ?1 AND em.uid IS NOT NULL
                 ORDER BY CASE m.role WHEN 'inbox' THEN 0 ELSE 1 END LIMIT 1",
                [email_id],
                |row| {
                    let size: i64 = row.get(2)?;
                    Ok((row.get(0)?, row.get(1)?, u64::try_from(size).unwrap_or(0)))
                },
            )
            .optional()
            .storage()?
            .ok_or(Error::NotFound)
    }

    pub fn fetch_location_with_size_and_bodystructure(
        &self,
        email_id: i64,
    ) -> Result<(String, u32, u64, Option<Vec<BodyPart>>)> {
        let connection = self.read();
        connection
            .query_row(
                "SELECT m.remote_name, em.uid, e.size, eb.parts_json
                 FROM email_mailbox em
                 JOIN mailbox m ON m.id = em.mailbox_id
                 JOIN email e ON e.id = em.email_id
                 LEFT JOIN email_bodystructure eb ON eb.email_id = em.email_id
                 WHERE em.email_id = ?1 AND em.uid IS NOT NULL
                 ORDER BY CASE m.role WHEN 'inbox' THEN 0 ELSE 1 END LIMIT 1",
                [email_id],
                |row| {
                    let size: i64 = row.get(2)?;
                    let parts_json: Option<String> = row.get(3)?;
                    Ok((
                        row.get(0)?,
                        row.get(1)?,
                        u64::try_from(size).unwrap_or(0),
                        body_parts_from_json(parts_json),
                    ))
                },
            )
            .optional()
            .storage()?
            .ok_or(Error::NotFound)
    }

    pub fn bodystructure(&self, email_id: i64) -> Result<Option<Vec<BodyPart>>> {
        let connection = self.read();
        let parts_json: Option<String> = connection
            .prepare_cached("SELECT parts_json FROM email_bodystructure WHERE email_id = ?1")
            .storage()?
            .query_row([email_id], |row| row.get(0))
            .optional()
            .storage()?;
        Ok(body_parts_from_json(parts_json))
    }

    pub fn save_bodystructure(&self, email_id: i64, parts: &[BodyPart]) -> Result<()> {
        if parts.is_empty() {
            return Ok(());
        }
        let json = serde_json::to_string(parts).map_err(|err| Error::Storage(err.to_string()))?;
        self.write(|transaction| {
            transaction
                .prepare_cached(
                    "INSERT INTO email_bodystructure (email_id, parts_json)
                     SELECT id, ?2 FROM email WHERE id = ?1
                     ON CONFLICT(email_id) DO UPDATE SET parts_json = excluded.parts_json",
                )
                .storage()?
                .execute(params![email_id, json])
                .storage()?;
            Ok(())
        })
    }

    pub fn save_bodystructures_for_uids(
        &self,
        mailbox_id: i64,
        entries: &[(u32, Vec<BodyPart>)],
    ) -> Result<()> {
        if entries.is_empty() {
            return Ok(());
        }
        let mut serialized = Vec::with_capacity(entries.len());
        for (uid, parts) in entries {
            if parts.is_empty() {
                continue;
            }
            let json =
                serde_json::to_string(parts).map_err(|err| Error::Storage(err.to_string()))?;
            serialized.push((*uid, json));
        }
        if serialized.is_empty() {
            return Ok(());
        }
        self.write(|transaction| {
            let mut lookup = transaction
                .prepare_cached(
                    "SELECT email_id FROM email_mailbox WHERE mailbox_id = ?1 AND uid = ?2",
                )
                .storage()?;
            let mut upsert = transaction
                .prepare_cached(
                    "INSERT INTO email_bodystructure (email_id, parts_json)
                     SELECT id, ?2 FROM email WHERE id = ?1
                     ON CONFLICT(email_id) DO UPDATE SET parts_json = excluded.parts_json",
                )
                .storage()?;
            for (uid, json) in &serialized {
                if let Some(email_id) = lookup
                    .query_row(params![mailbox_id, uid], |row| row.get::<_, i64>(0))
                    .optional()
                    .storage()?
                {
                    upsert.execute(params![email_id, json]).storage()?;
                }
            }
            Ok(())
        })
    }

    pub fn delete_bodystructure(&self, email_id: i64) -> Result<()> {
        self.write(|transaction| {
            transaction
                .prepare_cached("DELETE FROM email_bodystructure WHERE email_id = ?1")
                .storage()?
                .execute([email_id])
                .storage()?;
            Ok(())
        })
    }

    pub fn clear_mailbox_bodystructures(&self, mailbox_id: i64) -> Result<()> {
        self.write(|transaction| {
            transaction
                .prepare_cached(
                    "DELETE FROM email_bodystructure
                     WHERE email_id IN (
                       SELECT email_id FROM email_mailbox WHERE mailbox_id = ?1
                     )",
                )
                .storage()?
                .execute([mailbox_id])
                .storage()?;
            Ok(())
        })
    }

    pub fn locations(&self, email_ids: &[i64]) -> Result<Vec<MessageLocation>> {
        let connection = self.read();
        let mut statement = connection
            .prepare(&format!(
                "SELECT email_id, mailbox_id, uid FROM email_mailbox WHERE email_id IN ({})",
                placeholders(email_ids.len())
            ))
            .storage()?;
        statement
            .query_map(params_from_iter(email_ids), |row| {
                Ok(MessageLocation {
                    email_id: row.get(0)?,
                    mailbox_id: row.get(1)?,
                    uid: row.get(2)?,
                })
            })
            .storage()?
            .collect::<rusqlite::Result<_>>()
            .storage()
    }

    pub fn account_of_email(&self, email_id: i64) -> Result<String> {
        let connection = self.read();
        connection
            .query_row(
                "SELECT account_id FROM email WHERE id = ?1",
                [email_id],
                |row| row.get(0),
            )
            .optional()
            .storage()?
            .ok_or(Error::NotFound)
    }

    pub fn take_new_mail(&self, account_id: &str) -> Result<Vec<NewMessage>> {
        self.write(|transaction| {
            let found = new_mail(transaction, account_id)?;
            if !found.is_empty() {
                let enqueued_at = now_millis();
                let mut enqueue_stmt = transaction
                    .prepare_cached(
                        "INSERT OR IGNORE INTO notification_queue
                           (account_id, email_id, mailbox_id, category, enqueued_at)
                         VALUES (?1, ?2, ?3, ?4, ?5)",
                    )
                    .storage()?;
                for message in &found {
                    enqueue_stmt
                        .execute(params![
                            message.email.account_id,
                            message.email.id,
                            message.mailbox_id,
                            message.category.code(),
                            enqueued_at,
                        ])
                        .storage()?;
                }
            }
            advance_notified(transaction, account_id)?;
            Ok(found)
        })
    }

    pub fn unread_inbox_email_ids(&self, email_ids: &[i64]) -> Result<Vec<i64>> {
        if email_ids.is_empty() {
            return Ok(Vec::new());
        }
        let connection = self.read();
        let mut statement = connection
            .prepare(&format!(
                "SELECT DISTINCT e.id FROM email e
                 JOIN email_mailbox em ON em.email_id = e.id
                 JOIN mailbox m ON m.id = em.mailbox_id
                 WHERE (m.role = 'inbox' OR m.notify_new_mail = 1) AND em.is_seen = 0 AND e.id IN ({})
                 ORDER BY e.id",
                placeholders(email_ids.len())
            ))
            .storage()?;
        statement
            .query_map(params_from_iter(email_ids), |row| row.get(0))
            .storage()?
            .collect::<rusqlite::Result<_>>()
            .storage()
    }

    pub fn has_new_mail(&self, account_id: &str) -> Result<bool> {
        self.read()
            .query_row(
                &format!("SELECT EXISTS(SELECT 1 {NEW_MAIL})"),
                [account_id],
                |row| row.get(0),
            )
            .storage()
    }

    pub fn email_message_ids(&self, email_ids: &[i64]) -> Result<HashMap<i64, String>> {
        if email_ids.is_empty() {
            return Ok(HashMap::new());
        }
        let ids_json =
            serde_json::to_string(email_ids).map_err(|error| Error::Storage(error.to_string()))?;
        let connection = self.read();
        let mut statement = connection
            .prepare_cached(
                "SELECT DISTINCT e.id, e.message_id
                 FROM email e
                 JOIN json_each(?1) ids ON e.id = ids.value
                 WHERE e.message_id IS NOT NULL",
            )
            .storage()?;
        let rows = statement
            .query_map([ids_json], |row| {
                Ok((row.get::<_, i64>(0)?, row.get::<_, String>(1)?))
            })
            .storage()?;
        let mut result = HashMap::with_capacity(email_ids.len());
        for row in rows {
            let (id, message_id) = row.storage()?;
            result.insert(id, message_id);
        }
        Ok(result)
    }

    pub fn email_id_by_message_id(
        &self,
        account_id: &str,
        mailbox_id: i64,
        message_id: &str,
    ) -> Result<Option<i64>> {
        self.read()
            .query_row(
                "SELECT e.id FROM email e
                 JOIN email_mailbox em ON em.email_id = e.id
                 WHERE e.account_id = ?1 AND em.mailbox_id = ?2 AND e.message_id = ?3
                 ORDER BY e.id DESC LIMIT 1",
                params![account_id, mailbox_id, message_id],
                |row| row.get(0),
            )
            .optional()
            .storage()
    }

    pub fn reply_context(&self, email_id: i64) -> Result<ReplyContext> {
        let connection = self.read();
        connection
            .query_row(
                "SELECT account_id, message_id, references_header, subject, from_json, reply_to_json
                 FROM email WHERE id = ?1",
                [email_id],
                |row| {
                    Ok(ReplyContext {
                        account_id: row.get(0)?,
                        message_id: row.get(1)?,
                        references: row
                            .get::<_, Option<String>>(2)?
                            .map(|header| header.split_whitespace().map(str::to_owned).collect())
                            .unwrap_or_default(),
                        subject: row.get(3)?,
                        from: addresses_from_json(&row.get::<_, String>(4)?),
                        reply_to: addresses_from_json(&row.get::<_, String>(5)?),
                    })
                },
            )
            .optional()
            .storage()?
            .ok_or(Error::NotFound)
    }

    pub fn body(&self, email_id: i64) -> Result<Option<RenderedBody>> {
        self.body_reads.fetch_add(1, Ordering::Relaxed);
        let connection = self.read();
        connection
            .query_row(
                "SELECT b.html, b.text, m.attachments_json, m.has_remote_content, m.unsubscribe_json, m.calendar, m.bcc_json, e.sender_auth_json
                 FROM email_body b
                 JOIN email_body_meta m ON m.email_id = b.email_id
                 JOIN email e ON e.id = b.email_id
                 WHERE b.email_id = ?1",
                [email_id],
                |row| {
                    Ok(RenderedBody {
                        html: row.get(0)?,
                        text: row.get(1)?,
                        bcc: row
                            .get::<_, Option<String>>(6)?
                            .map(|json| addresses_from_json(&json))
                            .unwrap_or_default(),
                        attachments: serde_json::from_str(&row.get::<_, String>(2)?).unwrap_or_default(),
                        has_remote_content: row.get(3)?,
                        unsubscribe: row
                            .get::<_, Option<String>>(4)?
                            .and_then(|json| serde_json::from_str(&json).ok()),
                        calendar: row.get(5)?,
                        sender_auth: sender_auth_from_json(
                            row.get::<_, Option<String>>(7)?.as_deref(),
                        ),
                    })
                },
            )
            .optional()
            .storage()
    }

    pub fn body_attachment(&self, email_id: i64, index: u32) -> Result<Option<Attachment>> {
        let connection = self.read();
        let attachments_json: Option<String> = connection
            .prepare_cached("SELECT attachments_json FROM email_body_meta WHERE email_id = ?1")
            .storage()?
            .query_row([email_id], |row| row.get(0))
            .optional()
            .storage()?
            .flatten();
        Ok(attachments_json
            .and_then(|json| serde_json::from_str::<Vec<Attachment>>(&json).ok())
            .and_then(|attachments| attachments.into_iter().find(|att| att.index == index)))
    }

    pub fn body_unsubscribe(&self, email_id: i64) -> Result<Option<Unsubscribe>> {
        let connection = self.read();
        let unsubscribe_json: Option<String> = connection
            .prepare_cached("SELECT unsubscribe_json FROM email_body_meta WHERE email_id = ?1")
            .storage()?
            .query_row([email_id], |row| row.get(0))
            .optional()
            .storage()?
            .flatten();
        Ok(unsubscribe_json.and_then(|json| serde_json::from_str(&json).ok()))
    }

    pub fn save_body(&self, email_id: i64, body: &RenderedBody) -> Result<Vec<i64>> {
        self.write(|transaction| {
            struct SaveBodyEmailRow {
                has_attachment: bool,
                has_calendar: bool,
                bypass_signals: i64,
                thread_id: i64,
                search_key: Option<i64>,
                subject: Option<String>,
                from_json: String,
                to_json: String,
                cc_json: String,
                sender_auth_json: Option<String>,
            }
            let SaveBodyEmailRow {
                has_attachment: previous_has_attachment,
                has_calendar: previous_has_calendar,
                bypass_signals: previous_bypass_signals,
                thread_id,
                search_key,
                subject,
                from_json,
                to_json,
                cc_json,
                sender_auth_json: previous_sender_auth_json,
            } = transaction
                .prepare_cached(
                    "SELECT has_attachment, has_calendar, bypass_signals, thread_id, search_key, subject, from_json, to_json, cc_json, sender_auth_json
                     FROM email WHERE id = ?1",
                )
                .storage()?
                .query_row([email_id], |row| {
                    Ok(SaveBodyEmailRow {
                        has_attachment: row.get(0)?,
                        has_calendar: row.get(1)?,
                        bypass_signals: row.get(2)?,
                        thread_id: row.get(3)?,
                        search_key: row.get(4)?,
                        subject: row.get(5)?,
                        from_json: row.get(6)?,
                        to_json: row.get(7)?,
                        cc_json: row.get(8)?,
                        sender_auth_json: row.get(9)?,
                    })
                })
                .storage()?;
            let has_attachment = !body.attachments.is_empty();
            let has_calendar = previous_has_calendar || body.calendar.is_some();
            let next_bypass_signals = if has_calendar {
                previous_bypass_signals | BypassSignals::HAS_CALENDAR_BIT
            } else {
                previous_bypass_signals
            };
            let attachments_json =
                serde_json::to_string(&body.attachments).unwrap_or_else(|_| "[]".into());
            let unsubscribe_json = body
                .unsubscribe
                .as_ref()
                .and_then(|unsubscribe| serde_json::to_string(unsubscribe).ok());
            let bcc_json = addresses_to_json(&body.bcc);
            let byte_size = (body.html.as_deref().map_or(0, str::len)
                + body.text.len()
                + attachments_json.len()
                + unsubscribe_json.as_deref().map_or(0, str::len)
                + body.calendar.as_deref().map_or(0, str::len)
                + bcc_json.len()) as i64;
            let accessed_at = mail_model::now_millis();
            transaction
                .prepare_cached(
                    "INSERT OR REPLACE INTO email_body (email_id, html, text)
                     VALUES (?1, ?2, ?3)",
                )
                .storage()?
                .execute(params![email_id, body.html, body.text])
                .storage()?;
            transaction
                .prepare_cached(
                    "INSERT OR REPLACE INTO email_body_meta (email_id, attachments_json, has_remote_content, unsubscribe_json, calendar, bcc_json, last_accessed_at, byte_size)
                     VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)",
                )
                .storage()?
                .execute(params![
                    email_id,
                    attachments_json,
                    body.has_remote_content,
                    unsubscribe_json,
                    body.calendar,
                    bcc_json,
                    accessed_at,
                    byte_size,
                ])
                .storage()?;
            let backfilled_sender_auth_json = if previous_sender_auth_json.is_none() {
                sender_auth_to_json(body.sender_auth.as_ref())
            } else {
                None
            };
            let next_sender_auth_json = backfilled_sender_auth_json
                .as_deref()
                .or(previous_sender_auth_json.as_deref());
            transaction
                .prepare_cached(
                    "UPDATE email SET body_state = 2, has_attachment = ?2, attachment_verified = 1, has_calendar = ?3, bypass_signals = ?4, sender_auth_json = ?5 WHERE id = ?1",
                )
                .storage()?
                .execute(params![
                    email_id,
                    has_attachment,
                    has_calendar,
                    next_bypass_signals,
                    next_sender_auth_json,
                ])
                .storage()?;
            let mut changed_mailboxes = Vec::new();
            if previous_has_attachment != has_attachment
                || previous_has_calendar != has_calendar
                || previous_bypass_signals != next_bypass_signals
                || backfilled_sender_auth_json.is_some()
            {
                let mut touched = HashSet::new();
                touched.insert(thread_id);
                refresh_threads(transaction, &touched)?;
                changed_mailboxes = transaction
                    .prepare_cached("SELECT mailbox_id FROM email_mailbox WHERE email_id = ?1")
                    .storage()?
                    .query_map([email_id], |row| row.get(0))
                    .storage()?
                    .collect::<rusqlite::Result<_>>()
                    .storage()?;
            }
            if let Some(search_key) = search_key {
                let indexed_body = truncate_chars(&body.text, INDEXED_BODY_LIMIT);
                transaction
                    .prepare_cached("DELETE FROM email_fts WHERE rowid = ?1")
                    .storage()?
                    .execute([search_key])
                    .storage()?;
                let participants = participants_from_json(&from_json, &to_json, &cc_json);
                transaction
                    .prepare_cached(
                        "INSERT INTO email_fts (rowid, subject, participants, body) VALUES (?1, ?2, ?3, ?4)",
                    )
                    .storage()?
                    .execute(params![
                        search_key,
                        subject.as_deref().map(searchable),
                        searchable(&participants),
                        searchable(indexed_body),
                    ])
                    .storage()?;
            }
            Ok(changed_mailboxes)
        })
    }

    pub fn unverified_attachment_uids(&self, mailbox_id: i64) -> Result<Vec<u32>> {
        let connection = self.read();
        let mut statement = connection
            .prepare_cached(UNVERIFIED_ATTACHMENT_UIDS_SQL)
            .storage()?;
        statement
            .query_map([mailbox_id], |row| row.get(0))
            .storage()?
            .collect::<rusqlite::Result<_>>()
            .storage()
    }

    pub fn set_attachment_flags(&self, mailbox_id: i64, updates: &[(u32, bool)]) -> Result<bool> {
        if updates.is_empty() {
            return Ok(false);
        }
        self.write(|transaction| {
            let mut lookup = transaction
                .prepare_cached(
                    "SELECT e.id, e.thread_id, e.has_attachment
                     FROM email_mailbox em
                     JOIN email e ON e.id = em.email_id
                     WHERE em.mailbox_id = ?1 AND em.uid = ?2",
                )
                .storage()?;
            let mut update = transaction
                .prepare_cached(
                    "UPDATE email SET has_attachment = ?2, attachment_verified = 1 WHERE id = ?1",
                )
                .storage()?;
            let mut touched_threads = HashSet::new();
            let mut changed = false;
            for &(uid, has_attachment) in updates {
                let row: Option<(i64, i64, bool)> = lookup
                    .query_row(params![mailbox_id, uid], |row| {
                        Ok((row.get(0)?, row.get(1)?, row.get(2)?))
                    })
                    .optional()
                    .storage()?;
                if let Some((email_id, thread_id, previous)) = row {
                    update
                        .execute(params![email_id, has_attachment])
                        .storage()?;
                    if previous != has_attachment {
                        touched_threads.insert(thread_id);
                        changed = true;
                    }
                }
            }
            if !touched_threads.is_empty() {
                refresh_threads(transaction, &touched_threads)?;
            }
            Ok(changed)
        })
    }

    pub fn search(&self, query: &str, limit: u32, mailbox_ids: &[i64]) -> Result<Vec<SearchHit>> {
        let parsed = ParsedSearchQuery::parse(query);
        let match_expression = fts_match_expression(&parsed);
        if match_expression.is_empty() && !parsed.has_structured_filters() {
            return Ok(Vec::new());
        }
        let connection = self.read();
        let prefer_mailbox_scan = !mailbox_ids.is_empty()
            && match_expression.is_empty()
            && scoped_mailbox_count_is_small(&connection, mailbox_ids)?;
        let (sql, values) = build_search_query_for_parsed(
            &parsed,
            match_expression,
            limit,
            mailbox_ids,
            prefer_mailbox_scan,
        );
        let mut statement = connection.prepare_cached(&sql).storage()?;
        let rows = statement
            .query_map(params_from_iter(values), |row| {
                let mailbox_id: Option<i64> = row.get(EMAIL_COLUMN_COUNT)?;
                match mailbox_id {
                    Some(mailbox_id) => Ok(Some(SearchHit {
                        email: email_from_row(row, 0)?,
                        mailbox_id,
                    })),
                    None => Ok(None),
                }
            })
            .storage()?;
        let mut hits = Vec::new();
        for row in rows {
            if let Some(hit) = row.storage()? {
                hits.push(hit);
            }
        }
        Ok(hits)
    }
}

fn protected_move_email_ids(transaction: &Transaction, mailbox_id: i64) -> Result<HashSet<i64>> {
    let payloads: Vec<String> = transaction
        .prepare_cached(
            "SELECT po.payload
             FROM pending_op po
             JOIN mailbox m ON m.account_id = po.account_id
             WHERE m.id = ?1 AND po.kind = 'move'",
        )
        .storage()?
        .query_map([mailbox_id], |row| row.get(0))
        .storage()?
        .collect::<rusqlite::Result<_>>()
        .storage()?;
    let mut protected = HashSet::new();
    for payload in payloads {
        let Ok(value) = serde_json::from_str::<serde_json::Value>(&payload) else {
            continue;
        };
        if value.get("target_mailbox_id").and_then(|v| v.as_i64()) != Some(mailbox_id) {
            continue;
        }
        if let Some(sources) = value.get("sources").and_then(|v| v.as_array()) {
            for source in sources {
                if let Some(email_id) = source.get("email_id").and_then(|v| v.as_i64()) {
                    protected.insert(email_id);
                }
            }
        }
    }
    Ok(protected)
}

fn find_by_message_id(
    transaction: &Transaction,
    account_id: &str,
    message: &FetchedMessage,
) -> Result<Option<(i64, i64)>> {
    let Some(message_id) = &message.headers.message_id else {
        return Ok(None);
    };
    transaction
        .prepare_cached(
            "SELECT id, thread_id FROM email WHERE account_id = ?1 AND message_id = ?2 LIMIT 1",
        )
        .storage()?
        .query_row(params![account_id, message_id], |row| {
            Ok((row.get(0)?, row.get(1)?))
        })
        .optional()
        .storage()
}

fn sync_email_flag_projections(transaction: &Transaction, email_ids: &[i64]) -> Result<()> {
    if email_ids.is_empty() {
        return Ok(());
    }
    for chunk in email_ids.chunks(SQLITE_IN_CHUNK_SIZE) {
        let id_list = placeholders(chunk.len());
        transaction
            .prepare(&format!(
                "UPDATE email
                 SET
                   is_seen = agg.min_seen,
                   is_flagged = agg.max_flagged,
                   is_answered = agg.max_answered,
                   is_draft = agg.max_draft
                 FROM (
                   SELECT
                     email_id,
                     MIN(is_seen) AS min_seen,
                     MAX(is_flagged) AS max_flagged,
                     MAX(is_answered) AS max_answered,
                     MAX(is_draft) AS max_draft
                   FROM email_mailbox
                   WHERE email_id IN ({id_list})
                   GROUP BY email_id
                 ) AS agg
                 WHERE email.id = agg.email_id"
            ))
            .storage()?
            .execute(params_from_iter(chunk))
            .storage()?;
    }
    Ok(())
}

fn wake_snoozed_thread_on_reply(
    transaction: &Transaction,
    account_email: &str,
    thread_id: i64,
    new_email_id: i64,
    new_received_at: i64,
    from_addresses: &[Address],
) -> Result<()> {
    let is_self_sender = from_addresses
        .iter()
        .any(|addr| addr.email.trim().eq_ignore_ascii_case(account_email.trim()));

    let mut affected_reminder_emails = Vec::new();
    if !is_self_sender {
        let deleted: Vec<i64> = transaction
            .prepare_cached(
                "DELETE FROM reminder
                 WHERE cancel_on_reply = 1
                   AND email_id IN (
                     SELECT id FROM email
                     WHERE thread_id = ?1
                       AND id != ?2
                       AND (received_at < ?3 OR (received_at = ?3 AND id < ?2))
                   )
                 RETURNING email_id",
            )
            .storage()?
            .query_map(params![thread_id, new_email_id, new_received_at], |row| {
                row.get(0)
            })
            .storage()?
            .collect::<rusqlite::Result<_>>()
            .storage()?;
        affected_reminder_emails.extend(deleted);
    }

    let has_older_pending_snooze: bool = transaction
        .prepare_cached(
            "SELECT EXISTS(
               SELECT 1 FROM reminder r
               JOIN email e ON e.id = r.email_id
               WHERE e.thread_id = ?1
                 AND r.surfaced_at IS NULL
                 AND r.cancel_on_reply = 0
                 AND r.email_id != ?2
                 AND (e.received_at < ?3 OR (e.received_at = ?3 AND e.id < ?2))
             )",
        )
        .storage()?
        .query_row(params![thread_id, new_email_id, new_received_at], |row| {
            row.get(0)
        })
        .storage()?;
    if !has_older_pending_snooze {
        crate::reminders::sync_email_mailbox_reminder_state(
            transaction,
            &affected_reminder_emails,
        )?;
        return Ok(());
    }
    let deleted_snoozes: Vec<i64> = transaction
        .prepare_cached(
            "DELETE FROM reminder
             WHERE surfaced_at IS NULL
               AND cancel_on_reply = 0
               AND email_id IN (SELECT id FROM email WHERE thread_id = ?1)
             RETURNING email_id",
        )
        .storage()?
        .query_map([thread_id], |row| row.get(0))
        .storage()?
        .collect::<rusqlite::Result<_>>()
        .storage()?;
    affected_reminder_emails.extend(deleted_snoozes);
    transaction
        .prepare_cached(
            "INSERT INTO reminder (email_id, remind_at, surfaced_at, kind, cancel_on_reply)
             VALUES (?1, ?2, ?2, 'snooze', 0)
             ON CONFLICT (email_id) DO UPDATE SET
               remind_at = excluded.remind_at,
               surfaced_at = excluded.surfaced_at,
               kind = excluded.kind,
               cancel_on_reply = excluded.cancel_on_reply",
        )
        .storage()?
        .execute(params![new_email_id, new_received_at])
        .storage()?;
    affected_reminder_emails.push(new_email_id);
    crate::reminders::sync_email_mailbox_reminder_state(transaction, &affected_reminder_emails)?;
    Ok(())
}

fn insert_email(
    transaction: &Transaction,
    email_id: i64,
    account_id: &str,
    mailbox_id: i64,
    message: &FetchedMessage,
    category: Category,
    bypass_signals: BypassSignals,
) -> Result<(i64, i64, i64)> {
    let headers = &message.headers;
    let root = headers
        .thread_root()
        .map(str::to_owned)
        .unwrap_or_else(|| format!("local:{mailbox_id}:{}", message.uid));
    let thread_id: i64 = transaction
        .prepare_cached(
            "INSERT INTO thread (account_id, root) VALUES (?1, ?2)
             ON CONFLICT (account_id, root) DO UPDATE SET root = excluded.root RETURNING id",
        )
        .storage()?
        .query_row(params![account_id, root], |row| row.get(0))
        .storage()?;
    let received_at = message
        .internal_date
        .or(headers.date)
        .unwrap_or_else(now_millis);
    let search_key = (received_at << 20) | (email_id & 0xF_FFFF);
    let references = (!headers.references.is_empty()).then(|| headers.references.join(" "));
    let effective_sender = headers.effective_sender().map(str::to_lowercase);
    let list_id = headers.normalized_list_id();
    let stream_key = StreamKey::derive_from_headers(headers).map(StreamKey::into_string);
    let sender_auth_json = sender_auth_to_json(headers.sender_auth.as_ref());
    transaction
        .prepare_cached(
            "INSERT INTO email (id, account_id, thread_id, message_id, references_header, subject, from_json, to_json,
               cc_json, reply_to_json, received_at, search_key, size, preview, has_attachment, attachment_verified, is_seen,
               is_flagged, is_answered, is_draft, category, sender, signals, original_sender, list_id, stream_key,
               has_calendar, bypass_signals, sender_auth_json)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, ?15, 1, ?16, ?17, ?18, ?19, ?20, ?21, ?22, ?23, ?24, ?25, ?26, ?27, ?28)",
        )
        .storage()?
        .execute(params![
            email_id,
            account_id,
            thread_id,
            headers.message_id,
            references,
            headers.subject,
            addresses_to_json(&headers.from),
            addresses_to_json(&headers.to),
            addresses_to_json(&headers.cc),
            addresses_to_json(&headers.reply_to),
            received_at,
            search_key,
            message.size,
            headers.preview,
            headers.has_attachment,
            message.flags.seen,
            message.flags.flagged,
            message.flags.answered,
            message.flags.draft,
            category.code(),
            effective_sender,
            headers.signals.bits(),
            headers.original_sender,
            list_id,
            stream_key,
            headers.has_calendar,
            bypass_signals.bits(),
            sender_auth_json,
        ])
        .storage()?;
    let participants = headers
        .from
        .iter()
        .chain(&headers.to)
        .chain(&headers.cc)
        .flat_map(|address| address.name.iter().chain(std::iter::once(&address.email)))
        .cloned()
        .collect::<Vec<_>>()
        .join(" ");
    transaction
        .prepare_cached(
            "INSERT INTO email_fts (rowid, subject, participants, body) VALUES (?1, ?2, ?3, ?4)",
        )
        .storage()?
        .execute(params![
            search_key,
            headers.subject.as_deref().map(searchable),
            searchable(&participants),
            headers.preview.as_deref().map(searchable)
        ])
        .storage()?;
    Ok((email_id, thread_id, received_at))
}

fn truncate_chars(text: &str, max_chars: usize) -> &str {
    match text.char_indices().nth(max_chars) {
        Some((idx, _)) => &text[..idx],
        None => text,
    }
}

fn participants_from_json(from: &str, to: &str, cc: &str) -> String {
    [from, to, cc]
        .iter()
        .flat_map(|json| addresses_from_json(json))
        .flat_map(|address| {
            address
                .name
                .into_iter()
                .chain(std::iter::once(address.email))
        })
        .collect::<Vec<_>>()
        .join(" ")
}

fn participants_of_email(transaction: &Transaction, email_id: i64) -> Result<String> {
    let (from, to, cc): (String, String, String) = transaction
        .prepare_cached("SELECT from_json, to_json, cc_json FROM email WHERE id = ?1")
        .storage()?
        .query_row([email_id], |row| {
            Ok((row.get(0)?, row.get(1)?, row.get(2)?))
        })
        .storage()?;
    Ok(participants_from_json(&from, &to, &cc))
}

pub(crate) fn thread_ids_of(transaction: &Transaction, email_ids: &[i64]) -> Result<HashSet<i64>> {
    if email_ids.is_empty() {
        return Ok(HashSet::new());
    }
    let mut threads = HashSet::new();
    for chunk in email_ids.chunks(SQLITE_IN_CHUNK_SIZE) {
        let mut statement = transaction
            .prepare(&format!(
                "SELECT DISTINCT thread_id FROM email WHERE id IN ({})",
                placeholders(chunk.len())
            ))
            .storage()?;
        let rows = statement
            .query_map(params_from_iter(chunk), |row| row.get::<_, i64>(0))
            .storage()?;
        for row in rows {
            threads.insert(row.storage()?);
        }
    }
    Ok(threads)
}

pub(crate) fn mailboxes_of(transaction: &Transaction, email_ids: &[i64]) -> Result<Vec<i64>> {
    if email_ids.is_empty() {
        return Ok(Vec::new());
    }
    let mut mailboxes = HashSet::new();
    for chunk in email_ids.chunks(SQLITE_IN_CHUNK_SIZE) {
        let mut statement = transaction
            .prepare(&format!(
                "SELECT DISTINCT mailbox_id FROM email_mailbox WHERE email_id IN ({})",
                placeholders(chunk.len())
            ))
            .storage()?;
        let rows = statement
            .query_map(params_from_iter(chunk), |row| row.get::<_, i64>(0))
            .storage()?;
        for row in rows {
            mailboxes.insert(row.storage()?);
        }
    }
    Ok(mailboxes.into_iter().collect())
}

impl WriteTx<'_> {
    pub fn set_keywords(
        &mut self,
        email_ids: &[i64],
        add: &[Keyword],
        remove: &[Keyword],
    ) -> Result<Vec<i64>> {
        let (mailboxes, _) = set_keywords_tx(self.transaction, email_ids, add, remove)?;
        Ok(mailboxes)
    }

    pub fn set_keywords_returning_changed(
        &mut self,
        email_ids: &[i64],
        add: &[Keyword],
        remove: &[Keyword],
    ) -> Result<(Vec<i64>, Vec<i64>)> {
        set_keywords_tx(self.transaction, email_ids, add, remove)
    }

    pub fn move_emails(
        &mut self,
        email_ids: &[i64],
        from_mailbox_id: i64,
        to_mailbox_id: Option<i64>,
    ) -> Result<Vec<MessageLocation>> {
        move_emails_tx(self.transaction, email_ids, from_mailbox_id, to_mailbox_id)
    }

    pub fn clear_mailbox(&mut self, mailbox_id: i64) -> Result<()> {
        clear_mailbox_tx(self.transaction, mailbox_id)
    }
}

fn body_parts_from_json(raw: Option<String>) -> Option<Vec<BodyPart>> {
    let json = raw?;
    serde_json::from_str::<Vec<BodyPart>>(&json)
        .ok()
        .filter(|parts| !parts.is_empty())
}

fn clear_mailbox_tx(transaction: &Transaction, mailbox_id: i64) -> Result<()> {
    transaction
        .prepare_cached(
            "DELETE FROM email_bodystructure
             WHERE email_id IN (
               SELECT email_id FROM email_mailbox WHERE mailbox_id = ?1
             )",
        )
        .storage()?
        .execute([mailbox_id])
        .storage()?;
    let email_ids: Vec<i64> = transaction
        .prepare_cached("DELETE FROM email_mailbox WHERE mailbox_id = ?1 RETURNING email_id")
        .storage()?
        .query_map([mailbox_id], |row| row.get(0))
        .storage()?
        .collect::<rusqlite::Result<_>>()
        .storage()?;
    transaction
        .execute(
            "DELETE FROM ignored_uid WHERE mailbox_id = ?1",
            [mailbox_id],
        )
        .storage()?;
    transaction
        .execute(
            "UPDATE mailbox
             SET total_count = 0, unread_count = 0, remote_unfetched_unread = 0
             WHERE id = ?1",
            [mailbox_id],
        )
        .storage()?;
    if !email_ids.is_empty() {
        remove_orphans(transaction, &email_ids)?;
    }
    Ok(())
}

fn set_keywords_tx(
    transaction: &Transaction,
    email_ids: &[i64],
    add: &[Keyword],
    remove: &[Keyword],
) -> Result<(Vec<i64>, Vec<i64>)> {
    if email_ids.is_empty() {
        return Ok((Vec::new(), Vec::new()));
    }
    let now_ms = now_millis();
    let mut touched_emails = HashSet::new();
    let changes = add
        .iter()
        .map(|keyword| (*keyword, true))
        .chain(remove.iter().map(|keyword| (*keyword, false)));
    for (keyword, value) in changes {
        let column = keyword.column();
        let mut mailbox_deltas: HashMap<i64, i64> = HashMap::new();
        for chunk in email_ids.chunks(SQLITE_IN_CHUNK_SIZE) {
            let id_list = placeholders(chunk.len());
            let changed_links: Vec<(i64, i64)> = if keyword == Keyword::Pinned {
                if value {
                    transaction
                        .prepare(&format!(
                            "UPDATE email_mailbox SET is_pinned = 1, pinned_at = COALESCE(pinned_at, ?1)
                             WHERE is_pinned != 1 AND email_id IN ({id_list})
                             RETURNING mailbox_id, email_id"
                        ))
                        .storage()?
                        .query_map(
                            params_from_iter(std::iter::once(now_ms).chain(chunk.iter().copied())),
                            |row| Ok((row.get(0)?, row.get(1)?)),
                        )
                        .storage()?
                        .collect::<rusqlite::Result<_>>()
                        .storage()?
                } else {
                    transaction
                        .prepare(&format!(
                            "UPDATE email_mailbox SET is_pinned = 0, pinned_at = NULL
                             WHERE is_pinned != 0 AND email_id IN ({id_list})
                             RETURNING mailbox_id, email_id"
                        ))
                        .storage()?
                        .query_map(params_from_iter(chunk.iter().copied()), |row| {
                            Ok((row.get(0)?, row.get(1)?))
                        })
                        .storage()?
                        .collect::<rusqlite::Result<_>>()
                        .storage()?
                }
            } else {
                transaction
                    .prepare(&format!(
                        "UPDATE email_mailbox SET {column} = ?1
                         WHERE {column} != ?1 AND email_id IN ({id_list})
                         RETURNING mailbox_id, email_id"
                    ))
                    .storage()?
                    .query_map(
                        params_from_iter(
                            std::iter::once(value as i64).chain(chunk.iter().copied()),
                        ),
                        |row| Ok((row.get(0)?, row.get(1)?)),
                    )
                    .storage()?
                    .collect::<rusqlite::Result<_>>()
                    .storage()?
            };
            if keyword == Keyword::Seen && !changed_links.is_empty() {
                let delta = if value { -1 } else { 1 };
                for (mailbox_id, _) in &changed_links {
                    *mailbox_deltas.entry(*mailbox_id).or_default() += delta;
                }
            }
            for (_, email_id) in changed_links {
                touched_emails.insert(email_id);
            }
        }
        if keyword == Keyword::Seen && !mailbox_deltas.is_empty() {
            let mut update_unread = transaction
                .prepare_cached(
                    "UPDATE mailbox SET unread_count = MAX(unread_count + ?2, 0) WHERE id = ?1",
                )
                .storage()?;
            for (mailbox_id, total_delta) in mailbox_deltas {
                update_unread
                    .execute(params![mailbox_id, total_delta])
                    .storage()?;
            }
        }
    }
    let mut changed_email_ids: Vec<i64> = Vec::with_capacity(touched_emails.len());
    for email_id in email_ids {
        if touched_emails.remove(email_id) {
            changed_email_ids.push(*email_id);
        }
    }
    if !changed_email_ids.is_empty() {
        sync_email_flag_projections(transaction, &changed_email_ids)?;
        let touched_threads = thread_ids_of(transaction, &changed_email_ids)?;
        refresh_threads(transaction, &touched_threads)?;
    }
    let changed_mailboxes = if changed_email_ids.is_empty() {
        Vec::new()
    } else {
        mailboxes_of(transaction, &changed_email_ids)?
    };
    Ok((changed_mailboxes, changed_email_ids))
}

fn move_emails_tx(
    transaction: &Transaction,
    email_ids: &[i64],
    from_mailbox_id: i64,
    to_mailbox_id: Option<i64>,
) -> Result<Vec<MessageLocation>> {
    if email_ids.is_empty() {
        return Ok(Vec::new());
    }
    struct MovedEmail {
        location: MessageLocation,
        flags: Flags,
        effective_ts: i64,
        is_muted: i64,
        is_snoozed: i64,
        pinned_at: Option<i64>,
        sender_sort_key: String,
    }
    let mut sources: Vec<MovedEmail> = Vec::new();
    for chunk in email_ids.chunks(SQLITE_IN_CHUNK_SIZE) {
        let id_list = placeholders(chunk.len());
        let mut statement = transaction
            .prepare(&format!(
                "DELETE FROM email_mailbox WHERE mailbox_id = ? AND email_id IN ({id_list})
                 RETURNING email_id, uid, is_seen, is_flagged, is_answered, is_draft, is_pinned,
                   effective_ts, is_muted, is_snoozed, pinned_at, sender_sort_key"
            ))
            .storage()?;
        let rows = statement
            .query_map(
                params_from_iter(std::iter::once(from_mailbox_id).chain(chunk.iter().copied())),
                |row| {
                    Ok(MovedEmail {
                        location: MessageLocation {
                            email_id: row.get(0)?,
                            mailbox_id: from_mailbox_id,
                            uid: row.get(1)?,
                        },
                        flags: Flags {
                            seen: row.get(2)?,
                            flagged: row.get(3)?,
                            answered: row.get(4)?,
                            draft: row.get(5)?,
                            deleted: false,
                            pinned: row.get(6)?,
                        },
                        effective_ts: row.get(7)?,
                        is_muted: row.get(8)?,
                        is_snoozed: row.get(9)?,
                        pinned_at: row.get(10)?,
                        sender_sort_key: row.get(11)?,
                    })
                },
            )
            .storage()?;
        for row in rows {
            sources.push(row.storage()?);
        }
    }
    let moved = sources.len() as i64;
    let moved_unread = sources.iter().filter(|m| !m.flags.seen).count() as i64;
    adjust_counts(transaction, from_mailbox_id, -moved, -moved_unread)?;
    let moved_ids: Vec<i64> = sources.iter().map(|m| m.location.email_id).collect();
    match to_mailbox_id {
        Some(target) => {
            let target_role: Option<String> = transaction
                .prepare_cached("SELECT role FROM mailbox WHERE id = ?1")
                .storage()?
                .query_row([target], |row| row.get(0))
                .optional()
                .storage()?
                .flatten();
            let target_unified = i64::from(target_role.as_deref() == Some("inbox"));
            let mut link = transaction
                .prepare_cached(
                    "INSERT INTO email_mailbox (
                       mailbox_id, email_id, uid, is_seen, is_flagged, is_answered, is_draft, is_pinned,
                       effective_ts, unified, is_muted, is_snoozed, pinned_at, mailbox_role, sender_sort_key
                     )
                     VALUES (?1, ?2, NULL, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14)
                     ON CONFLICT DO NOTHING",
                )
                .storage()?;
            for moved_email in &sources {
                link.execute(params![
                    target,
                    moved_email.location.email_id,
                    moved_email.flags.seen,
                    moved_email.flags.flagged,
                    moved_email.flags.answered,
                    moved_email.flags.draft,
                    moved_email.flags.pinned,
                    moved_email.effective_ts,
                    target_unified,
                    moved_email.is_muted,
                    moved_email.is_snoozed,
                    moved_email.pinned_at,
                    target_role.as_deref(),
                    moved_email.sender_sort_key,
                ])
                .storage()?;
            }
            adjust_counts(transaction, target, moved, moved_unread)?;
            refresh_threads(transaction, &thread_ids_of(transaction, &moved_ids)?)?;
        }
        None => remove_orphans(transaction, &moved_ids)?,
    }
    Ok(sources.into_iter().map(|m| m.location).collect())
}

fn remove_orphans(transaction: &Transaction, email_ids: &[i64]) -> Result<()> {
    let touched_threads = thread_ids_of(transaction, email_ids)?;
    let mut delete = transaction
        .prepare_cached("DELETE FROM email WHERE id = ?1 AND NOT EXISTS (SELECT 1 FROM email_mailbox WHERE email_id = ?1)")
        .storage()?;
    for email_id in email_ids {
        delete.execute([email_id]).storage()?;
    }
    refresh_threads(transaction, &touched_threads)
}

pub(crate) fn refetch_undecoded(connection: &Connection) -> Result<()> {
    let done: bool = connection
        .query_row(
            "SELECT count(*) > 0 FROM store_setting WHERE key = 'decoder'",
            [],
            |row| row.get(0),
        )
        .storage()?;
    if done {
        return Ok(());
    }
    let transaction = connection.unchecked_transaction().storage()?;
    let unlinked: Vec<(i64, i64)> = transaction
        .prepare(
            r"DELETE FROM email_mailbox WHERE email_id IN (
                SELECT id FROM email WHERE
                  instr(subject, char(65533)) OR instr(subject, char(27))
                  OR instr(preview, char(65533)) OR instr(preview, char(27))
                  OR instr(from_json, char(65533)) OR instr(from_json, '\u001b')
                  OR instr(to_json, char(65533)) OR instr(to_json, '\u001b'))
              RETURNING email_id, mailbox_id",
        )
        .storage()?
        .query_map([], |row| Ok((row.get(0)?, row.get(1)?)))
        .storage()?
        .collect::<rusqlite::Result<_>>()
        .storage()?;
    let mut email_ids: Vec<i64> = unlinked.iter().map(|(email_id, _)| *email_id).collect();
    email_ids.sort_unstable();
    email_ids.dedup();
    remove_orphans(&transaction, &email_ids)?;
    let mut unsynced = transaction
        .prepare("UPDATE mailbox SET synced_at = NULL WHERE id = ?1")
        .storage()?;
    for (_, mailbox_id) in &unlinked {
        unsynced.execute([mailbox_id]).storage()?;
    }
    drop(unsynced);
    transaction
        .execute(
            "INSERT INTO store_setting (key, value) VALUES ('decoder', 1)",
            [],
        )
        .storage()?;
    transaction.commit().storage()
}

fn adjust_counts(
    transaction: &Transaction,
    mailbox_id: i64,
    total_delta: i64,
    unread_delta: i64,
) -> Result<()> {
    transaction
        .prepare_cached(
            "UPDATE mailbox SET total_count = MAX(total_count + ?2, 0), unread_count = MAX(unread_count + ?3, 0)
             WHERE id = ?1",
        )
        .storage()?
        .execute(params![mailbox_id, total_delta, unread_delta])
        .storage()?;
    Ok(())
}

const MAX_SEARCH_KEY_MILLIS: i64 = i64::MAX >> 20;
const SMALL_MAILBOX_SCAN_THRESHOLD: i64 = 500;
const SCOPED_MAILBOX_COUNT_PROBE_SQL: &str = "SELECT COUNT(*) FROM (
    SELECT 1
    FROM (SELECT DISTINCT value FROM json_each(?1)) j
    CROSS JOIN email_mailbox em ON em.mailbox_id = j.value
    LIMIT ?2
)";

fn scoped_mailbox_count_is_small(connection: &Connection, mailbox_ids: &[i64]) -> Result<bool> {
    let scope = serde_json::to_string(mailbox_ids).unwrap_or_else(|_| "[]".to_owned());
    let count: i64 = connection
        .prepare_cached(SCOPED_MAILBOX_COUNT_PROBE_SQL)
        .storage()?
        .query_row(params![scope, SMALL_MAILBOX_SCAN_THRESHOLD + 1], |row| {
            row.get(0)
        })
        .storage()?;
    Ok(count <= SMALL_MAILBOX_SCAN_THRESHOLD)
}

#[cfg(test)]
pub(crate) fn build_search_query(
    query: &str,
    limit: u32,
    mailbox_ids: &[i64],
    prefer_mailbox_scan: bool,
) -> Option<(String, Vec<Value>)> {
    let parsed = ParsedSearchQuery::parse(query);
    let match_expression = fts_match_expression(&parsed);
    if match_expression.is_empty() && !parsed.has_structured_filters() {
        return None;
    }
    Some(build_search_query_for_parsed(
        &parsed,
        match_expression,
        limit,
        mailbox_ids,
        prefer_mailbox_scan,
    ))
}

fn build_search_query_for_parsed(
    parsed: &ParsedSearchQuery,
    match_expression: String,
    limit: u32,
    mailbox_ids: &[i64],
    prefer_mailbox_scan: bool,
) -> (String, Vec<Value>) {
    let mut values: Vec<Value> = Vec::new();
    values.push(Value::Integer(i64::from(limit)));

    let (cte_prefix, scope_clause) = if mailbox_ids.is_empty() {
        ("WITH ", "")
    } else {
        let scope = serde_json::to_string(mailbox_ids).unwrap_or_else(|_| "[]".to_owned());
        values.push(Value::Text(scope));
        (
            "WITH scoped_mailboxes(id) AS MATERIALIZED (SELECT value FROM json_each(?2)), ",
            "AND em.mailbox_id IN (SELECT id FROM scoped_mailboxes)",
        )
    };

    let matched_subquery = if !match_expression.is_empty() {
        values.push(Value::Text(match_expression));
        let fts_param = values.len();
        let structured = build_structured_predicates("fe", parsed, &mut values);
        format!(
            "SELECT email_fts.rowid
             FROM email_fts
             CROSS JOIN email fe ON fe.search_key = email_fts.rowid
             WHERE email_fts MATCH ?{fts_param}
               {structured}
               AND EXISTS (
                 SELECT 1 FROM email_mailbox em
                 WHERE em.email_id = fe.id {scope_clause}
               )
             ORDER BY email_fts.rowid DESC
             LIMIT ?1"
        )
    } else if prefer_mailbox_scan && !mailbox_ids.is_empty() {
        let structured = build_structured_predicates("e", parsed, &mut values);
        format!(
            "SELECT DISTINCT e.search_key
             FROM scoped_mailboxes sm
             CROSS JOIN email_mailbox em ON em.mailbox_id = sm.id
             CROSS JOIN email e ON e.id = em.email_id
             WHERE 1 = 1
               {structured}
             ORDER BY e.search_key DESC
             LIMIT ?1"
        )
    } else {
        let structured = build_structured_predicates("e", parsed, &mut values);
        format!(
            "SELECT e.search_key
             FROM email e
             WHERE 1 = 1
               {structured}
               AND EXISTS (
                 SELECT 1 FROM email_mailbox em
                 WHERE em.email_id = e.id {scope_clause}
               )
             ORDER BY e.search_key DESC
             LIMIT ?1"
        )
    };

    let sql = format!(
        "{cte_prefix}matched(search_key) AS MATERIALIZED ({matched_subquery})
         SELECT {EMAIL_COLUMNS},
           (SELECT em.mailbox_id FROM email_mailbox em JOIN mailbox m ON m.id = em.mailbox_id
            WHERE em.email_id = e.id {scope_clause}
            ORDER BY m.role = 'inbox' DESC LIMIT 1) AS hit_mailbox_id
         FROM matched
         JOIN email e ON e.search_key = matched.search_key
         ORDER BY matched.search_key DESC"
    );

    (sql, values)
}

fn build_structured_predicates(
    alias: &str,
    parsed: &ParsedSearchQuery,
    values: &mut Vec<Value>,
) -> String {
    let mut clauses = String::new();
    for sender in &parsed.from {
        values.push(Value::Text(sender.to_lowercase()));
        let idx = values.len();
        clauses.push_str(&format!(" AND instr(lower({alias}.from_json), ?{idx}) > 0"));
    }
    for recipient in &parsed.to {
        values.push(Value::Text(recipient.to_lowercase()));
        let idx = values.len();
        clauses.push_str(&format!(" AND instr(lower({alias}.to_json), ?{idx}) > 0"));
    }
    if parsed.has_attachment {
        clauses.push_str(&format!(" AND {alias}.has_attachment = 1"));
    }
    if let Some(unread) = parsed.is_unread {
        if unread {
            clauses.push_str(&format!(" AND {alias}.is_seen = 0"));
        } else {
            clauses.push_str(&format!(" AND {alias}.is_seen = 1"));
        }
    }
    if parsed.is_starred {
        clauses.push_str(&format!(" AND {alias}.is_flagged = 1"));
    }
    if let Some(after) = parsed.after {
        let millis = after.to_utc_millis();
        values.push(Value::Integer(millis));
        let idx = values.len();
        clauses.push_str(&format!(" AND {alias}.received_at >= ?{idx}"));
        if (0..=MAX_SEARCH_KEY_MILLIS).contains(&millis) {
            values.push(Value::Integer(millis << 20));
            let key_idx = values.len();
            clauses.push_str(&format!(" AND {alias}.search_key >= ?{key_idx}"));
        }
    }
    if let Some(before) = parsed.before {
        let millis = before.to_utc_millis();
        values.push(Value::Integer(millis));
        let idx = values.len();
        clauses.push_str(&format!(" AND {alias}.received_at < ?{idx}"));
        if (0..=MAX_SEARCH_KEY_MILLIS).contains(&millis) {
            values.push(Value::Integer(millis << 20));
            let key_idx = values.len();
            clauses.push_str(&format!(" AND {alias}.search_key < ?{key_idx}"));
        }
    }
    clauses
}

fn fts_match_expression(parsed: &ParsedSearchQuery) -> String {
    let text_terms = fts_query_terms(&parsed.terms);
    let participant_terms = fts_participant_terms(&parsed.from, &parsed.to);
    match (text_terms.is_empty(), participant_terms.is_empty()) {
        (true, true) => String::new(),
        (false, true) => text_terms,
        (true, false) => participant_terms,
        (false, false) => format!("{text_terms} {participant_terms}"),
    }
}

fn fts_query_terms(terms: &[String]) -> String {
    terms
        .iter()
        .flat_map(|term| term.split_whitespace())
        .map(|term| searchable(&term.replace('"', "")).trim().to_owned())
        .filter(|term| !term.is_empty())
        .map(|term| format!("\"{term}\"*"))
        .collect::<Vec<_>>()
        .join(" ")
}

fn fts_participant_terms(from: &[String], to: &[String]) -> String {
    let mut clauses = Vec::new();
    for raw in from.iter().chain(to.iter()) {
        let normalized = searchable(raw).replace('"', "");
        let omit_tld = normalized
            .split_once('@')
            .and_then(|(_, domain)| domain.rsplit_once('.'))
            .is_some_and(|(domain_prefix, tld)| {
                domain_prefix.chars().any(char::is_alphanumeric)
                    && tld.chars().any(char::is_alphanumeric)
            });
        let mut tokens: Vec<&str> = normalized
            .split(|c: char| !c.is_alphanumeric())
            .filter(|token| !token.is_empty())
            .collect();
        if omit_tld && tokens.len() > 1 {
            tokens.pop();
        }
        match tokens.as_slice() {
            [] => {}
            [single] => clauses.push(format!("participants : \"{single}\"*")),
            multiple => {
                for token in multiple {
                    clauses.push(format!("participants : \"{token}\""));
                }
            }
        }
    }
    clauses.join(" ")
}

fn written_without_spaces(character: char) -> bool {
    matches!(
        character,
        '\u{0E00}'..='\u{0EFF}'
            | '\u{1000}'..='\u{109F}'
            | '\u{1780}'..='\u{17FF}'
            | '\u{3040}'..='\u{30FF}'
            | '\u{31F0}'..='\u{31FF}'
            | '\u{3400}'..='\u{4DBF}'
            | '\u{4E00}'..='\u{9FFF}'
            | '\u{AC00}'..='\u{D7AF}'
            | '\u{F900}'..='\u{FAFF}'
            | '\u{FF66}'..='\u{FF9F}'
            | '\u{20000}'..='\u{3134F}'
    )
}

fn full_width(character: char) -> bool {
    ('\u{FF01}'..='\u{FF5E}').contains(&character)
}

fn indexed_differently(text: &str) -> bool {
    !text.is_ascii()
        && text
            .chars()
            .any(|character| written_without_spaces(character) || full_width(character))
}

fn searchable(text: &str) -> Cow<'_, str> {
    if !indexed_differently(text) {
        return Cow::Borrowed(text);
    }
    let mut out = String::with_capacity(text.len() * 2);
    for character in text.chars() {
        if written_without_spaces(character) {
            out.push(' ');
            out.push(character);
            out.push(' ');
        } else if full_width(character) {
            out.push(char::from_u32(character as u32 - 0xFEE0).unwrap_or(character));
        } else {
            out.push(character);
        }
    }
    Cow::Owned(out)
}

const REINDEX_BATCH: usize = 500;

impl Store {
    pub fn index_text_without_spaces(&self) -> Result<bool> {
        self.write(|transaction| {
            let after: i64 = transaction
                .query_row(
                    "SELECT value FROM store_setting WHERE key = 'search_text'",
                    [],
                    |row| row.get(0),
                )
                .optional()
                .storage()?
                .unwrap_or(0);
            if after == i64::MAX {
                return Ok(false);
            }
            type Row = (i64, Option<i64>, Option<String>, String, Option<String>);
            let rows: Vec<Row> = transaction
                .prepare_cached(
                    "SELECT e.id, e.search_key, e.subject, e.from_json || e.to_json || e.cc_json,
                       COALESCE(substr(b.text, 1, ?1), e.preview)
                     FROM email e LEFT JOIN email_body b ON b.email_id = e.id
                     WHERE e.id > ?2 ORDER BY e.id LIMIT ?3",
                )
                .storage()?
                .query_map(
                    params![INDEXED_BODY_LIMIT as i64, after, REINDEX_BATCH as i64],
                    |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?, row.get(3)?, row.get(4)?)),
                )
                .storage()?
                .collect::<rusqlite::Result<_>>()
                .storage()?;
            let changed = rows.iter().filter_map(|(email_id, search_key, subject, addresses, body)| {
                let differs = [subject.as_deref(), Some(addresses.as_str()), body.as_deref()]
                    .into_iter()
                    .flatten()
                    .any(indexed_differently);
                let search_key = (*search_key)?;
                differs.then_some((*email_id, search_key, subject, body))
            });
            for (email_id, search_key, subject, body) in changed {
                transaction
                    .prepare_cached("DELETE FROM email_fts WHERE rowid = ?1")
                    .storage()?
                    .execute([search_key])
                    .storage()?;
                transaction
                    .prepare_cached(
                        "INSERT INTO email_fts (rowid, subject, participants, body) VALUES (?1, ?2, ?3, ?4)",
                    )
                    .storage()?
                    .execute(params![
                        search_key,
                        subject.as_deref().map(searchable),
                        searchable(&participants_of_email(transaction, email_id)?),
                        body.as_deref().map(searchable)
                    ])
                    .storage()?;
            }
            let next = match rows.last() {
                Some((email_id, ..)) if rows.len() == REINDEX_BATCH => *email_id,
                _ => i64::MAX,
            };
            transaction
                .execute(
                    "INSERT INTO store_setting (key, value) VALUES ('search_text', ?1)
                     ON CONFLICT (key) DO UPDATE SET value = excluded.value",
                    [next],
                )
                .storage()?;
            Ok(next != i64::MAX)
        })
    }

    /// Batch-updates `last_accessed_at` for cached bodies in a single transaction,
    /// preserving the 1-hour cooldown per email to avoid write amplification.
    pub fn touch_body_access_batch(&self, touches: &[(i64, i64)]) -> Result<()> {
        if touches.is_empty() {
            return Ok(());
        }
        const TOUCH_COOLDOWN_MS: i64 = 60 * 60 * 1000;
        self.write(|transaction| {
            let mut statement = transaction
                .prepare_cached(
                    "UPDATE email_body_meta
                     SET last_accessed_at = ?2
                     WHERE email_id = ?1 AND last_accessed_at < ?3",
                )
                .storage()?;
            for &(email_id, now_ms) in touches {
                let stale_before = now_ms.saturating_sub(TOUCH_COOLDOWN_MS);
                statement
                    .execute(params![email_id, now_ms, stale_before])
                    .storage()?;
            }
            Ok(())
        })
    }

    pub fn body_last_accessed_at(&self, email_id: i64) -> Result<Option<i64>> {
        let connection = self.read();
        connection
            .prepare_cached("SELECT last_accessed_at FROM email_body_meta WHERE email_id = ?1")
            .storage()?
            .query_row([email_id], |row| row.get(0))
            .optional()
            .storage()
    }

    #[doc(hidden)]
    pub fn set_body_last_accessed_at(&self, email_id: i64, accessed_at: i64) -> Result<()> {
        self.write(|transaction| {
            transaction
                .prepare_cached(
                    "UPDATE email_body_meta SET last_accessed_at = ?2 WHERE email_id = ?1",
                )
                .storage()?
                .execute(params![email_id, accessed_at])
                .storage()?;
            Ok(())
        })
    }

    pub fn body_cache_stats(&self) -> Result<mail_model::BodyCacheStats> {
        let connection = self.read();
        let (body_count, body_bytes): (i64, i64) = connection
            .query_row(
                "SELECT COUNT(*), COALESCE(SUM(byte_size), 0) FROM email_body_meta",
                [],
                |row| Ok((row.get(0)?, row.get(1)?)),
            )
            .storage()?;
        let email_count: i64 = connection
            .query_row("SELECT COUNT(*) FROM email", [], |row| row.get(0))
            .storage()?;
        let page_count: i64 = connection
            .query_row("PRAGMA page_count", [], |row| row.get(0))
            .storage()?;
        let page_size: i64 = connection
            .query_row("PRAGMA page_size", [], |row| row.get(0))
            .storage()?;
        Ok(mail_model::BodyCacheStats {
            body_count: body_count.max(0) as u64,
            body_bytes: body_bytes.max(0) as u64,
            email_count: email_count.max(0) as u64,
            database_bytes: page_count.max(0).saturating_mul(page_size.max(0)) as u64,
        })
    }

    /// Evicts cached email bodies by age (`max_age_ms`) and/or total size budget (`max_bytes`)
    /// in LRU order (`last_accessed_at ASC`). Headers, threads, and pending operations remain intact.
    pub fn evict_bodies(
        &self,
        max_bytes: Option<u64>,
        max_age_ms: Option<i64>,
        preserve_flagged_and_unread: bool,
    ) -> Result<u64> {
        let now_ms = mail_model::now_millis();
        self.write(|transaction| {
            let mut evicted_ids: Vec<i64> = Vec::new();

            if let Some(age_ms) = max_age_ms.filter(|&v| v > 0) {
                let cutoff = now_ms.saturating_sub(age_ms);
                let sql = if preserve_flagged_and_unread {
                    "SELECT b.email_id
                     FROM email_body_meta b
                     CROSS JOIN email e ON e.id = b.email_id
                     WHERE b.last_accessed_at < ?1
                       AND e.received_at < ?1
                       AND e.is_flagged = 0
                       AND e.is_seen = 1"
                } else {
                    "SELECT b.email_id
                     FROM email_body_meta b
                     CROSS JOIN email e ON e.id = b.email_id
                     WHERE b.last_accessed_at < ?1
                       AND e.received_at < ?1"
                };
                let mut stmt = transaction.prepare_cached(sql).storage()?;
                let ids: Vec<i64> = stmt
                    .query_map([cutoff], |row| row.get(0))
                    .storage()?
                    .collect::<rusqlite::Result<_>>()
                    .storage()?;
                evicted_ids.extend(ids);
            }

            delete_evicted_bodies(transaction, &evicted_ids)?;
            let mut removed = evicted_ids.len() as u64;

            if let Some(limit) = max_bytes {
                let mut total_bytes: i64 = transaction
                    .query_row(
                        "SELECT COALESCE(SUM(byte_size), 0) FROM email_body_meta",
                        [],
                        |row| row.get(0),
                    )
                    .storage()?;
                if total_bytes.max(0) as u64 > limit {
                    let sql = if preserve_flagged_and_unread {
                        "SELECT b.email_id, b.byte_size
                         FROM email_body_meta b
                         CROSS JOIN email e ON e.id = b.email_id
                         WHERE e.is_flagged = 0 AND e.is_seen = 1
                         ORDER BY b.last_accessed_at ASC, e.received_at ASC"
                    } else {
                        "SELECT b.email_id, b.byte_size
                         FROM email_body_meta b
                         CROSS JOIN email e ON e.id = b.email_id
                         ORDER BY b.last_accessed_at ASC, e.received_at ASC"
                    };
                    let mut size_evicted_ids: Vec<i64> = Vec::new();
                    {
                        let mut stmt = transaction.prepare_cached(sql).storage()?;
                        let mut rows = stmt
                            .query_map([], |row| Ok((row.get::<_, i64>(0)?, row.get::<_, i64>(1)?)))
                            .storage()?;
                        while total_bytes.max(0) as u64 > limit {
                            let Some(row) = rows.next() else {
                                break;
                            };
                            let (email_id, size) = row.storage()?;
                            size_evicted_ids.push(email_id);
                            total_bytes = total_bytes.saturating_sub(size.max(0));
                        }
                    }
                    delete_evicted_bodies(transaction, &size_evicted_ids)?;
                    removed += size_evicted_ids.len() as u64;
                }
            }

            Ok(removed)
        })
    }

    pub fn clear_all_bodies(&self) -> Result<u64> {
        self.write(|transaction| {
            let deleted = transaction
                .execute("DELETE FROM email_body", [])
                .storage()? as u64;
            transaction
                .execute("DELETE FROM email_body_meta", [])
                .storage()?;
            transaction
                .execute("UPDATE email SET body_state = 0 WHERE body_state != 0", [])
                .storage()?;
            Ok(deleted)
        })
    }

    pub fn compact_database(&self) -> Result<u64> {
        let connection = self
            .writer
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        connection
            .execute_batch("VACUUM; PRAGMA wal_checkpoint(TRUNCATE); PRAGMA optimize;")
            .storage()?;
        let page_count: i64 = connection
            .query_row("PRAGMA page_count", [], |row| row.get(0))
            .storage()?;
        let page_size: i64 = connection
            .query_row("PRAGMA page_size", [], |row| row.get(0))
            .storage()?;
        Ok(page_count.max(0).saturating_mul(page_size.max(0)) as u64)
    }
}

const EVICT_BATCH_SIZE: usize = 500;

fn delete_evicted_bodies(transaction: &Transaction, email_ids: &[i64]) -> Result<()> {
    if email_ids.is_empty() {
        return Ok(());
    }
    for chunk in email_ids.chunks(EVICT_BATCH_SIZE) {
        let id_list = placeholders(chunk.len());
        transaction
            .prepare(&format!(
                "DELETE FROM email_body WHERE email_id IN ({id_list})"
            ))
            .storage()?
            .execute(params_from_iter(chunk.iter()))
            .storage()?;
        transaction
            .prepare(&format!(
                "DELETE FROM email_body_meta WHERE email_id IN ({id_list})"
            ))
            .storage()?
            .execute(params_from_iter(chunk.iter()))
            .storage()?;
        transaction
            .prepare(&format!(
                "UPDATE email SET body_state = 0 WHERE id IN ({id_list})"
            ))
            .storage()?
            .execute(params_from_iter(chunk.iter()))
            .storage()?;
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::test_support::{account, store};
    use mail_model::{
        Address, FetchedMessage, Flags, Keyword, MailboxRole, ParsedHeaders, RemoteMailbox,
    };

    fn remote_mailbox(name: &str, role: MailboxRole) -> RemoteMailbox {
        RemoteMailbox {
            remote_name: name.into(),
            name: name.into(),
            depth: 0,
            role: Some(role),
            selectable: true,
        }
    }

    fn setup_search_store() -> (Store, std::path::PathBuf, i64, i64) {
        setup_mailboxes()
    }

    fn setup_mailboxes() -> (Store, std::path::PathBuf, i64, i64) {
        let (store, dir) = store();
        store.insert_account(&account("alice")).unwrap();
        store
            .replace_mailboxes(
                "alice",
                &[
                    remote_mailbox("INBOX", MailboxRole::Inbox),
                    remote_mailbox("Archive", MailboxRole::Archive),
                ],
            )
            .unwrap();
        let inbox = store
            .mailbox_by_role("alice", MailboxRole::Inbox)
            .unwrap()
            .unwrap()
            .id;
        let archive = store
            .mailbox_by_role("alice", MailboxRole::Archive)
            .unwrap()
            .unwrap()
            .id;
        (store, dir, inbox, archive)
    }

    #[test]
    fn fts_participant_terms_handles_prefixes_emails_cjk_and_punctuation() {
        assert_eq!(
            fts_participant_terms(&["alice".into()], &[]),
            "participants : \"alice\"*"
        );
        assert_eq!(
            fts_participant_terms(&["sender199@example.com".into()], &[]),
            "participants : \"sender199\" participants : \"example\""
        );
        assert_eq!(
            fts_participant_terms(&["sender199@sub.example.co.uk".into()], &[]),
            "participants : \"sender199\" participants : \"sub\" participants : \"example\" participants : \"co\""
        );
        assert_eq!(
            fts_participant_terms(&["山田太郎".into()], &[]),
            "participants : \"山\" participants : \"田\" participants : \"太\" participants : \"郎\""
        );
        assert_eq!(fts_participant_terms(&["@@@".into()], &["---".into()]), "");
        assert_eq!(
            fts_participant_terms(&["\"alice\"".into()], &["bob@example.org".into()]),
            "participants : \"alice\"* participants : \"bob\" participants : \"example\""
        );
    }

    #[test]
    fn participant_search_enforces_field_isolation_prefixes_cjk_punctuation_and_combined_queries() {
        let (store, dir, inbox, _archive) = setup_search_store();
        let base_ts = 1_750_000_000_000_i64;
        let messages = vec![
            FetchedMessage {
                uid: 1,
                flags: Flags::default(),
                internal_date: Some(base_ts + 1_000),
                size: 100,
                headers: ParsedHeaders {
                    message_id: Some("<m1@example.com>".into()),
                    subject: Some("Monthly invoice".into()),
                    from: vec![Address {
                        name: Some("Sender 199".into()),
                        email: "sender199@example.com".into(),
                    }],
                    to: vec![Address {
                        name: Some("Primary Recipient".into()),
                        email: "recipient1@example.org".into(),
                    }],
                    cc: vec![Address {
                        name: Some("Carbon Copy".into()),
                        email: "cconly@example.net".into(),
                    }],
                    preview: Some("Invoice attached".into()),
                    ..ParsedHeaders::default()
                },
            },
            FetchedMessage {
                uid: 2,
                flags: Flags::default(),
                internal_date: Some(base_ts + 2_000),
                size: 100,
                headers: ParsedHeaders {
                    message_id: Some("<m2@example.com>".into()),
                    subject: Some("Reply thread".into()),
                    from: vec![Address {
                        name: Some("Other Person".into()),
                        email: "other@example.org".into(),
                    }],
                    to: vec![Address {
                        name: Some("Sender 199".into()),
                        email: "sender199@example.com".into(),
                    }],
                    cc: vec![Address {
                        name: Some("Sender 199".into()),
                        email: "sender199@example.com".into(),
                    }],
                    preview: Some("Following up".into()),
                    ..ParsedHeaders::default()
                },
            },
            FetchedMessage {
                uid: 3,
                flags: Flags::default(),
                internal_date: Some(base_ts + 3_000),
                size: 100,
                headers: ParsedHeaders {
                    message_id: Some("<m3@example.com>".into()),
                    subject: Some("CC leak check".into()),
                    from: vec![Address {
                        name: Some("Another".into()),
                        email: "another@example.org".into(),
                    }],
                    to: vec![Address {
                        name: Some("Someone".into()),
                        email: "someone@example.org".into(),
                    }],
                    cc: vec![Address {
                        name: Some("Sender 199".into()),
                        email: "sender199@example.com".into(),
                    }],
                    preview: Some("CC only".into()),
                    ..ParsedHeaders::default()
                },
            },
            FetchedMessage {
                uid: 4,
                flags: Flags::default(),
                internal_date: Some(base_ts + 4_000),
                size: 100,
                headers: ParsedHeaders {
                    message_id: Some("<m4@example.com>".into()),
                    subject: Some("会議のお知らせ".into()),
                    from: vec![Address {
                        name: Some("山田太郎".into()),
                        email: "taro@example.jp".into(),
                    }],
                    to: vec![Address {
                        name: Some("佐藤花子".into()),
                        email: "hanako@example.jp".into(),
                    }],
                    preview: Some("明日の会議について".into()),
                    ..ParsedHeaders::default()
                },
            },
        ];
        store.insert_messages("alice", inbox, &messages).unwrap();

        // Full email address in from: must not leak messages where address is only in to/cc.
        let from_exact = store.search("from:sender199@example.com", 20, &[]).unwrap();
        assert_eq!(from_exact.len(), 1);
        assert_eq!(
            from_exact[0].email.subject.as_deref(),
            Some("Monthly invoice")
        );

        // Full email address in to: must not leak messages where address is only in from/cc.
        let to_exact = store.search("to:sender199@example.com", 20, &[]).unwrap();
        assert_eq!(to_exact.len(), 1);
        assert_eq!(to_exact[0].email.subject.as_deref(), Some("Reply thread"));

        // CC-only address must not match from: or to:.
        assert!(
            store
                .search("from:cconly@example.net", 20, &[])
                .unwrap()
                .is_empty()
        );
        assert!(
            store
                .search("to:cconly@example.net", 20, &[])
                .unwrap()
                .is_empty()
        );

        // Partial prefixes work for both from: and to:.
        let from_prefix = store.search("from:send", 20, &[]).unwrap();
        assert_eq!(from_prefix.len(), 1);
        assert_eq!(
            from_prefix[0].email.subject.as_deref(),
            Some("Monthly invoice")
        );
        let to_prefix = store.search("to:recip", 20, &[]).unwrap();
        assert_eq!(to_prefix.len(), 1);
        assert_eq!(
            to_prefix[0].email.subject.as_deref(),
            Some("Monthly invoice")
        );

        // CJK names work for from: and to:.
        let from_cjk = store.search("from:山田太郎", 20, &[]).unwrap();
        assert_eq!(from_cjk.len(), 1);
        assert_eq!(from_cjk[0].email.subject.as_deref(), Some("会議のお知らせ"));
        let to_cjk = store.search("to:花子", 20, &[]).unwrap();
        assert_eq!(to_cjk.len(), 1);
        assert_eq!(to_cjk[0].email.subject.as_deref(), Some("会議のお知らせ"));

        // Punctuation-only filters fall back safely without FTS5 syntax errors.
        assert!(store.search("from:@@@", 20, &[]).unwrap().is_empty());
        assert!(store.search("to:---", 20, &[]).unwrap().is_empty());

        // Combined free-text + from: query.
        let combined = store
            .search("invoice from:sender199@example.com", 20, &[])
            .unwrap();
        assert_eq!(combined.len(), 1);
        assert_eq!(
            combined[0].email.subject.as_deref(),
            Some("Monthly invoice")
        );
        assert!(
            store
                .search("nonexistent from:sender199@example.com", 20, &[])
                .unwrap()
                .is_empty()
        );

        std::fs::remove_dir_all(&dir).ok();
    }

    #[test]
    fn folder_scoped_has_attachment_works_for_small_and_large_folders() {
        let (store, dir, inbox, archive) = setup_search_store();
        let base_ts = 1_750_000_000_000_i64;

        // Large folder (> 500 emails) in inbox.
        let large_batch: Vec<FetchedMessage> = (1..=520u32)
            .map(|i| FetchedMessage {
                uid: i,
                flags: Flags::default(),
                internal_date: Some(base_ts + i64::from(i) * 1_000),
                size: 100,
                headers: ParsedHeaders {
                    message_id: Some(format!("<inbox-{i}@example.com>")),
                    subject: Some(format!("Inbox message {i}")),
                    has_attachment: i % 100 == 0,
                    ..ParsedHeaders::default()
                },
            })
            .collect();
        store.insert_messages("alice", inbox, &large_batch).unwrap();

        // Small folder (<= 500 emails) in archive.
        let small_batch: Vec<FetchedMessage> = (1..=12u32)
            .map(|i| FetchedMessage {
                uid: i,
                flags: Flags::default(),
                internal_date: Some(base_ts + 1_000_000 + i64::from(i) * 1_000),
                size: 100,
                headers: ParsedHeaders {
                    message_id: Some(format!("<archive-{i}@example.com>")),
                    subject: Some(format!("Archive message {i}")),
                    has_attachment: i % 4 == 0,
                    ..ParsedHeaders::default()
                },
            })
            .collect();
        store
            .insert_messages("alice", archive, &small_batch)
            .unwrap();

        {
            let conn = store.read();
            assert!(scoped_mailbox_count_is_small(&conn, &[archive]).unwrap());
            assert!(!scoped_mailbox_count_is_small(&conn, &[inbox]).unwrap());
        }

        let small_hits = store.search("has:attachment", 50, &[archive]).unwrap();
        assert_eq!(small_hits.len(), 3);
        assert_eq!(
            small_hits
                .iter()
                .map(|h| h.email.subject.as_deref().unwrap())
                .collect::<Vec<_>>(),
            vec![
                "Archive message 12",
                "Archive message 8",
                "Archive message 4"
            ]
        );
        assert!(small_hits.iter().all(|h| h.mailbox_id == archive));

        let large_hits = store.search("has:attachment", 50, &[inbox]).unwrap();
        assert_eq!(large_hits.len(), 5);
        assert_eq!(
            large_hits
                .iter()
                .map(|h| h.email.subject.as_deref().unwrap())
                .collect::<Vec<_>>(),
            vec![
                "Inbox message 500",
                "Inbox message 400",
                "Inbox message 300",
                "Inbox message 200",
                "Inbox message 100",
            ]
        );
        assert!(large_hits.iter().all(|h| h.mailbox_id == inbox));

        std::fs::remove_dir_all(&dir).ok();
    }

    #[test]
    fn search_query_plan_uses_fts_for_participants_and_mailbox_first_for_small_folders() {
        let (store, dir, inbox, archive) = setup_search_store();
        let base_ts = 1_750_000_000_000_i64;
        let batch: Vec<FetchedMessage> = (1..=20u32)
            .map(|i| FetchedMessage {
                uid: i,
                flags: Flags::default(),
                internal_date: Some(base_ts + i64::from(i) * 1_000),
                size: 100,
                headers: ParsedHeaders {
                    message_id: Some(format!("<plan-{i}@example.com>")),
                    subject: Some(format!("Plan test {i}")),
                    from: vec![Address {
                        name: Some(format!("Sender {i}")),
                        email: format!("sender{i}@example.com"),
                    }],
                    to: vec![Address {
                        name: Some("Alice".into()),
                        email: "alice@example.com".into(),
                    }],
                    has_attachment: i % 5 == 0,
                    ..ParsedHeaders::default()
                },
            })
            .collect();
        store.insert_messages("alice", inbox, &batch).unwrap();

        let conn = store.read();
        let explain =
            |query: &str, mailbox_ids: &[i64], prefer_mailbox_scan: bool| -> Vec<String> {
                let (sql, values) =
                    build_search_query(query, 50, mailbox_ids, prefer_mailbox_scan).unwrap();
                let mut stmt = conn.prepare(&format!("EXPLAIN QUERY PLAN {sql}")).unwrap();
                stmt.query_map(params_from_iter(values), |row| row.get::<_, String>(3))
                    .unwrap()
                    .map(|r| r.unwrap())
                    .collect()
            };

        let from_plan = explain("from:sender1@example.com", &[], false);
        assert!(
            from_plan
                .iter()
                .any(|line| line.contains("email_fts VIRTUAL TABLE")),
            "from: query should use email_fts, got:\n{}",
            from_plan.join("\n")
        );

        let to_plan = explain("to:alice@example.com", &[], false);
        assert!(
            to_plan
                .iter()
                .any(|line| line.contains("email_fts VIRTUAL TABLE")),
            "to: query should use email_fts, got:\n{}",
            to_plan.join("\n")
        );

        let small_folder_plan = explain("has:attachment", &[archive], true);
        let small_joined = small_folder_plan.join("\n");
        let em_idx = small_folder_plan
            .iter()
            .position(|line| line.contains("SEARCH em USING") && line.contains("(mailbox_id=?)"));
        let email_idx = small_folder_plan
            .iter()
            .position(|line| line.contains("SEARCH e USING INTEGER PRIMARY KEY (rowid=?)"));
        assert!(
            em_idx.is_some() && email_idx.is_some() && em_idx < email_idx,
            "small folder-scoped has:attachment should drive from email_mailbox before email, got:\n{small_joined}"
        );

        let large_folder_plan = explain("has:attachment", &[inbox], false);
        assert!(
            large_folder_plan
                .iter()
                .any(|line| line.contains("email_attachment_by_search_key")),
            "large folder-scoped has:attachment should keep email_attachment_by_search_key, got:\n{}",
            large_folder_plan.join("\n")
        );

        let probe_plan: Vec<String> = conn
            .prepare(&format!(
                "EXPLAIN QUERY PLAN {SCOPED_MAILBOX_COUNT_PROBE_SQL}"
            ))
            .unwrap()
            .query_map(
                params![format!("[{archive}]"), SMALL_MAILBOX_SCAN_THRESHOLD + 1],
                |row| row.get::<_, String>(3),
            )
            .unwrap()
            .map(|r| r.unwrap())
            .collect();
        assert!(
            probe_plan
                .iter()
                .any(|line| line.contains("SEARCH em USING") && line.contains("(mailbox_id=?)")),
            "bounded count probe should use email_mailbox index on mailbox_id, got:\n{}",
            probe_plan.join("\n")
        );

        std::fs::remove_dir_all(&dir).ok();
    }

    fn fetched(
        uid: u32,
        message_id: &str,
        subject: &str,
        received_at: i64,
        flags: Flags,
    ) -> FetchedMessage {
        FetchedMessage {
            uid,
            flags,
            internal_date: Some(received_at),
            size: 128,
            headers: ParsedHeaders {
                message_id: Some(message_id.into()),
                subject: Some(subject.into()),
                from: vec![Address {
                    name: Some("Bob".into()),
                    email: "bob@example.com".into(),
                }],
                preview: Some(format!("Preview for {subject}")),
                ..ParsedHeaders::default()
            },
        }
    }

    #[test]
    fn single_pass_insert_preserves_search_key_and_fts_rowid_parity() {
        let (store, dir, inbox, _) = setup_mailboxes();

        // Seed an initial message and then insert a batch so MAX(id) + 1 starts > 1.
        store
            .insert_messages(
                "alice",
                inbox,
                &[fetched(
                    1,
                    "<seed@example.com>",
                    "Seed message",
                    1_700_000_000_000,
                    Flags::default(),
                )],
            )
            .unwrap();

        let batch: Vec<FetchedMessage> = (2..=25)
            .map(|i| {
                fetched(
                    i,
                    &format!("<msg-{i}@example.com>"),
                    &format!("Quarterly report {i}"),
                    1_700_000_000_000 + i64::from(i) * 1_000,
                    Flags::default(),
                )
            })
            .collect();
        store.insert_messages("alice", inbox, &batch).unwrap();

        let rows: Vec<(i64, i64, i64, Option<i64>)> = store
            .write(|tx| {
                let mut stmt = tx
                    .prepare(
                        "SELECT e.id, e.received_at, e.search_key, f.rowid
                         FROM email e
                         LEFT JOIN email_fts f ON f.rowid = e.search_key
                         ORDER BY e.id ASC",
                    )
                    .storage()?;
                let mapped = stmt
                    .query_map([], |row| {
                        Ok((row.get(0)?, row.get(1)?, row.get(2)?, row.get(3)?))
                    })
                    .storage()?
                    .collect::<rusqlite::Result<Vec<_>>>()
                    .storage()?;
                Ok(mapped)
            })
            .unwrap();

        assert_eq!(rows.len(), 25);
        for (idx, (id, received_at, search_key, fts_rowid)) in rows.into_iter().enumerate() {
            assert_eq!(id, (idx + 1) as i64);
            let expected_key = (received_at << 20) | (id & 0xF_FFFF);
            assert_eq!(search_key, expected_key);
            assert_eq!(fts_rowid, Some(expected_key));
        }

        let hits = store.search("Quarterly", 50, &[inbox]).unwrap();
        assert_eq!(hits.len(), 24);
        assert_eq!(
            hits[0].email.subject.as_deref(),
            Some("Quarterly report 25")
        );
        assert_eq!(
            hits[23].email.subject.as_deref(),
            Some("Quarterly report 2")
        );

        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn batched_flag_projections_aggregate_across_mailboxes_for_insert_update_and_keywords() {
        let (store, dir, inbox, archive) = setup_mailboxes();

        // Insert into inbox: seen=true, flagged=false, answered=true, draft=false
        store
            .insert_messages(
                "alice",
                inbox,
                &[fetched(
                    10,
                    "<shared@example.com>",
                    "Shared message",
                    1_700_000_010_000,
                    Flags {
                        seen: true,
                        flagged: false,
                        answered: true,
                        draft: false,
                        deleted: false,
                        pinned: false,
                    },
                )],
            )
            .unwrap();

        // Insert duplicate into archive: seen=false, flagged=true, answered=false, draft=true
        let rejected = store
            .insert_messages_tracking_duplicates(
                "alice",
                archive,
                &[fetched(
                    20,
                    "<shared@example.com>",
                    "Shared message",
                    1_700_000_010_000,
                    Flags {
                        seen: false,
                        flagged: true,
                        answered: false,
                        draft: true,
                        deleted: false,
                        pinned: false,
                    },
                )],
            )
            .unwrap();
        assert!(rejected.is_empty());

        let email_flags = |store: &Store| -> (i64, bool, bool, bool, bool) {
            store
                .write(|tx| {
                    tx.query_row(
                        "SELECT id, is_seen, is_flagged, is_answered, is_draft
                         FROM email WHERE message_id = '<shared@example.com>'",
                        [],
                        |row| {
                            Ok((
                                row.get(0)?,
                                row.get(1)?,
                                row.get(2)?,
                                row.get(3)?,
                                row.get(4)?,
                            ))
                        },
                    )
                    .storage()
                })
                .unwrap()
        };

        // MIN(seen)=false, MAX(flagged)=true, MAX(answered)=true, MAX(draft)=true
        let (email_id, seen, flagged, answered, draft) = email_flags(&store);
        assert!(!seen);
        assert!(flagged);
        assert!(answered);
        assert!(draft);

        // Update archive flags via update_flags so archive is now seen=true, all others false.
        let changed = store
            .update_flags(
                archive,
                &[(
                    20,
                    Flags {
                        seen: true,
                        flagged: false,
                        answered: false,
                        draft: false,
                        deleted: false,
                        pinned: false,
                    },
                )],
            )
            .unwrap();
        assert!(changed);

        // Now MIN(seen)=true, MAX(flagged)=false, MAX(answered)=true (from inbox), MAX(draft)=false.
        let (_, seen, flagged, answered, draft) = email_flags(&store);
        assert!(seen);
        assert!(!flagged);
        assert!(answered);
        assert!(!draft);

        // Update keywords via WriteTx::set_keywords_returning_changed.
        let (changed_mailboxes, changed_emails) = store
            .write_tx(|tx| {
                tx.set_keywords_returning_changed(
                    &[email_id],
                    &[Keyword::Flagged],
                    &[Keyword::Seen],
                )
            })
            .unwrap();
        assert_eq!(changed_emails, vec![email_id]);
        assert_eq!(changed_mailboxes.len(), 2);

        let (_, seen, flagged, answered, draft) = email_flags(&store);
        assert!(!seen);
        assert!(flagged);
        assert!(answered);
        assert!(!draft);

        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn sync_email_flag_projections_preserves_flags_when_email_has_no_mailbox_links() {
        let (store, dir, inbox, _) = setup_mailboxes();

        store
            .insert_messages(
                "alice",
                inbox,
                &[fetched(
                    1,
                    "<orphan-flags@example.com>",
                    "No links",
                    1_700_000_020_000,
                    Flags {
                        seen: true,
                        flagged: true,
                        answered: true,
                        draft: true,
                        deleted: false,
                        pinned: false,
                    },
                )],
            )
            .unwrap();

        let flags = store
            .write(|tx| {
                let email_id: i64 = tx
                    .query_row(
                        "SELECT id FROM email WHERE message_id = '<orphan-flags@example.com>'",
                        [],
                        |row| row.get(0),
                    )
                    .storage()?;
                tx.execute("DELETE FROM email_mailbox WHERE email_id = ?1", [email_id])
                    .storage()?;
                sync_email_flag_projections(tx, &[email_id])?;
                tx.query_row(
                    "SELECT is_seen, is_flagged, is_answered, is_draft FROM email WHERE id = ?1",
                    [email_id],
                    |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?, row.get(3)?)),
                )
                .storage()
            })
            .unwrap();

        assert_eq!(flags, (true, true, true, true));

        let _ = std::fs::remove_dir_all(dir);
    }
}
