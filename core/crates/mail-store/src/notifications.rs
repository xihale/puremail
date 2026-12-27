use std::collections::HashSet;

use mail_model::{
    Category, DigestEnqueueItem, DigestItem, NewMessage, Result, StreamNotificationState,
    StreamStateKey, now_millis,
};
use rusqlite::{params, params_from_iter};

use crate::{
    EMAIL_COLUMNS, NEW_MESSAGE_COLUMN_COUNT, StorageResult, Store, new_message_from_row,
    placeholders,
};

const MAX_RECENT_SUBJECTS: usize = 6;
const STREAM_STATE_LOOKUP_CHUNK: usize = 400;
const DELIVERED_DIGEST_RETENTION_MS: i64 = 30 * 24 * 60 * 60 * 1_000;

const PENDING_NOTIFICATIONS_FROM_CLAUSE: &str = "nq.mailbox_id, COALESCE(e.category, nq.category),
   COALESCE(e.signals, 0)
 FROM notification_queue nq
 JOIN email e ON e.id = nq.email_id
 JOIN email_mailbox em ON em.email_id = nq.email_id AND em.mailbox_id = nq.mailbox_id";
const PENDING_NOTIFICATIONS_ORDER_BY: &str = "ORDER BY e.received_at, e.id";

const UPSERT_STREAM_NOTIFICATION_STATE_SQL: &str = "INSERT INTO stream_notification_state
   (account_id, stream_key, window_started_at,
    last_alerted_at, burst_count, summary_notification_id,
    recent_subjects_json, burst_email_ids_json)
 VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)
 ON CONFLICT(account_id, stream_key) DO UPDATE SET
   window_started_at = excluded.window_started_at,
   last_alerted_at = excluded.last_alerted_at,
   burst_count = excluded.burst_count,
   summary_notification_id = excluded.summary_notification_id,
   recent_subjects_json = excluded.recent_subjects_json,
   burst_email_ids_json = excluded.burst_email_ids_json";

const ENQUEUE_DIGEST_ITEM_SQL: &str = "INSERT INTO digest_queue
   (account_id, email_id, stream_key, thread_id, mailbox_id,
    category, enqueued_at, scheduled_for, delivered_at)
 VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, NULL)
 ON CONFLICT(account_id, email_id) DO UPDATE SET
   stream_key = excluded.stream_key,
   scheduled_for = CASE
     WHEN digest_queue.delivered_at IS NULL THEN min(digest_queue.scheduled_for, excluded.scheduled_for)
     ELSE digest_queue.scheduled_for
   END";

fn stream_notification_state_from_row(
    row: &rusqlite::Row<'_>,
) -> rusqlite::Result<StreamNotificationState> {
    let recent_subjects_json: String = row.get(6)?;
    let burst_email_ids_json: String = row.get(7)?;
    Ok(StreamNotificationState {
        account_id: row.get(0)?,
        stream_key: row.get(1)?,
        window_started_at: row.get(2)?,
        last_alerted_at: row.get(3)?,
        burst_count: row.get::<_, i64>(4)?.max(0) as u32,
        summary_notification_id: row.get(5)?,
        recent_subjects: serde_json::from_str(&recent_subjects_json).unwrap_or_default(),
        burst_email_ids: serde_json::from_str(&burst_email_ids_json).unwrap_or_default(),
    })
}

fn serialize_stream_state_json(state: &StreamNotificationState) -> (String, String) {
    let capped_subjects: Vec<&str> = state
        .recent_subjects
        .iter()
        .take(MAX_RECENT_SUBJECTS)
        .map(String::as_str)
        .collect();
    let recent_subjects_json =
        serde_json::to_string(&capped_subjects).unwrap_or_else(|_| "[]".to_owned());
    let burst_email_ids_json =
        serde_json::to_string(&state.burst_email_ids).unwrap_or_else(|_| "[]".to_owned());
    (recent_subjects_json, burst_email_ids_json)
}

impl Store {
    /// Returns all unacknowledged, still-unread inbox notifications persisted in
    /// `notification_queue`, optionally scoped to a single account.
    pub fn pending_notifications(&self, account_id: Option<&str>) -> Result<Vec<NewMessage>> {
        let connection = self.read();
        match account_id {
            Some(account_id) => {
                let mut statement = connection
                    .prepare_cached(&format!(
                        "SELECT {EMAIL_COLUMNS}, {PENDING_NOTIFICATIONS_FROM_CLAUSE}
                         WHERE nq.account_id = ?1 AND em.is_seen = 0
                         {PENDING_NOTIFICATIONS_ORDER_BY}"
                    ))
                    .storage()?;
                statement
                    .query_map([account_id], |row| new_message_from_row(row, 0))
                    .storage()?
                    .collect::<rusqlite::Result<_>>()
                    .storage()
            }
            None => {
                let mut statement = connection
                    .prepare_cached(&format!(
                        "SELECT {EMAIL_COLUMNS}, {PENDING_NOTIFICATIONS_FROM_CLAUSE}
                         WHERE em.is_seen = 0
                         {PENDING_NOTIFICATIONS_ORDER_BY}"
                    ))
                    .storage()?;
                statement
                    .query_map([], |row| new_message_from_row(row, 0))
                    .storage()?
                    .collect::<rusqlite::Result<_>>()
                    .storage()
            }
        }
    }

    /// Removes acknowledged email IDs from `notification_queue`.
    pub fn acknowledge_notifications(&self, email_ids: &[i64]) -> Result<()> {
        if email_ids.is_empty() {
            return Ok(());
        }
        self.write(|transaction| {
            transaction
                .execute(
                    &format!(
                        "DELETE FROM notification_queue WHERE email_id IN ({})",
                        placeholders(email_ids.len())
                    ),
                    params_from_iter(email_ids),
                )
                .storage()?;
            Ok(())
        })
    }

    /// Loads existing `StreamNotificationState` rows for a deduplicated set of
    /// `(account_id, stream_key)` pairs in a single SQLite read query (chunked only
    /// if a caller supplies more than 400 distinct keys).
    pub fn stream_notification_states(
        &self,
        keys: &[StreamStateKey],
    ) -> Result<Vec<StreamNotificationState>> {
        if keys.is_empty() {
            return Ok(Vec::new());
        }
        let mut seen = HashSet::with_capacity(keys.len());
        let mut unique_keys = Vec::with_capacity(keys.len());
        for key in keys {
            if seen.insert((key.account_id.as_str(), key.stream_key.as_str())) {
                unique_keys.push((key.account_id.as_str(), key.stream_key.as_str()));
            }
        }
        if unique_keys.is_empty() {
            return Ok(Vec::new());
        }

        let connection = self.read();
        let mut results = Vec::with_capacity(unique_keys.len());
        for chunk in unique_keys.chunks(STREAM_STATE_LOOKUP_CHUNK) {
            let values_clause = vec!["(?, ?)"; chunk.len()].join(", ");
            let sql = format!(
                "SELECT account_id, stream_key, window_started_at,
                        last_alerted_at, burst_count, summary_notification_id,
                        recent_subjects_json, burst_email_ids_json
                 FROM stream_notification_state
                 WHERE (account_id, stream_key) IN (VALUES {values_clause})"
            );
            let mut statement = connection.prepare(&sql).storage()?;
            let bind_values: Vec<&str> = chunk.iter().flat_map(|(a, s)| [*a, *s]).collect();
            let rows = statement
                .query_map(
                    params_from_iter(bind_values),
                    stream_notification_state_from_row,
                )
                .storage()?
                .collect::<rusqlite::Result<Vec<_>>>()
                .storage()?;
            results.extend(rows);
        }
        Ok(results)
    }

    /// Atomically upserts all modified `StreamNotificationState` rows and inserts all
    /// queued `digest_queue` items inside a single SQLite write transaction.
    pub fn persist_notification_routing_batch(
        &self,
        stream_states: &[StreamNotificationState],
        digest_items: &[DigestEnqueueItem],
    ) -> Result<()> {
        if stream_states.is_empty() && digest_items.is_empty() {
            return Ok(());
        }
        let enqueued_at = now_millis();

        self.write(|transaction| {
            if !stream_states.is_empty() {
                let mut upsert_stmt = transaction
                    .prepare_cached(UPSERT_STREAM_NOTIFICATION_STATE_SQL)
                    .storage()?;
                for state in stream_states {
                    let (recent_subjects_json, burst_email_ids_json) =
                        serialize_stream_state_json(state);
                    upsert_stmt
                        .execute(params![
                            state.account_id,
                            state.stream_key,
                            state.window_started_at,
                            state.last_alerted_at,
                            i64::from(state.burst_count),
                            state.summary_notification_id,
                            recent_subjects_json,
                            burst_email_ids_json,
                        ])
                        .storage()?;
                }
            }

            if !digest_items.is_empty() {
                let mut digest_stmt = transaction
                    .prepare_cached(ENQUEUE_DIGEST_ITEM_SQL)
                    .storage()?;
                for item in digest_items {
                    digest_stmt
                        .execute(params![
                            item.account_id,
                            item.email_id,
                            item.stream_key,
                            item.thread_id,
                            item.mailbox_id,
                            item.category.code(),
                            enqueued_at,
                            item.scheduled_for,
                        ])
                        .storage()?;
                }
            }

            Ok(())
        })
    }

    /// Removes `handled_email_ids` from active coalesced stream burst windows and returns
    /// `summary_notification_id`s for streams that no longer have any unread inbox emails
    /// remaining in their active burst window.
    pub fn resolve_stale_stream_summary_ids(&self, handled_email_ids: &[i64]) -> Result<Vec<i32>> {
        if handled_email_ids.is_empty() {
            return Ok(Vec::new());
        }
        let handled_set: HashSet<i64> = handled_email_ids.iter().copied().collect();

        // Fast read-first guard: scan only the active-burst partial index and avoid acquiring
        // the exclusive SQLite write lock when no active burst contains a handled email ID.
        let has_intersection = {
            let connection = self.read();
            let mut stmt = connection
                .prepare_cached(
                    "SELECT burst_email_ids_json
                     FROM stream_notification_state
                     WHERE summary_notification_id > 0 AND burst_email_ids_json != '[]'",
                )
                .storage()?;
            let mut rows = stmt.query([]).storage()?;
            let mut found = false;
            while let Some(row) = rows.next().storage()? {
                let burst_json: String = row.get(0).storage()?;
                let burst_ids: Vec<i64> = serde_json::from_str(&burst_json).unwrap_or_default();
                if burst_ids.iter().any(|id| handled_set.contains(id)) {
                    found = true;
                    break;
                }
            }
            found
        };
        if !has_intersection {
            return Ok(Vec::new());
        }

        self.write(|transaction| {
            // Re-query active burst rows inside the write transaction so concurrent background
            // sync updates between the read guard and write lock remain atomic.
            let candidates: Vec<(String, String, i32, Vec<i64>)> = {
                let mut stmt = transaction
                    .prepare_cached(
                        "SELECT account_id, stream_key, summary_notification_id, burst_email_ids_json
                         FROM stream_notification_state
                         WHERE summary_notification_id > 0 AND burst_email_ids_json != '[]'",
                    )
                    .storage()?;
                stmt.query_map([], |row| {
                    let burst_json: String = row.get(3)?;
                    let burst_ids: Vec<i64> =
                        serde_json::from_str(&burst_json).unwrap_or_default();
                    Ok((row.get(0)?, row.get(1)?, row.get(2)?, burst_ids))
                })
                .storage()?
                .collect::<rusqlite::Result<_>>()
                .storage()?
            };

            let mut intersecting = Vec::new();
            let mut all_remaining_ids = HashSet::new();
            for (account_id, stream_key, summary_notification_id, burst_ids) in candidates {
                if !burst_ids.iter().any(|id| handled_set.contains(id)) {
                    continue;
                }
                let remaining: Vec<i64> = burst_ids
                    .into_iter()
                    .filter(|id| !handled_set.contains(id))
                    .collect();
                all_remaining_ids.extend(remaining.iter().copied());
                intersecting.push((account_id, stream_key, summary_notification_id, remaining));
            }
            if intersecting.is_empty() {
                return Ok(Vec::new());
            }

            let unread_ids: HashSet<i64> = if all_remaining_ids.is_empty() {
                HashSet::new()
            } else {
                let remaining_vec: Vec<i64> = all_remaining_ids.into_iter().collect();
                let ids_json = serde_json::to_string(&remaining_vec)
                    .map_err(|error| mail_model::Error::Storage(error.to_string()))?;
                let mut stmt = transaction
                    .prepare_cached(
                        "SELECT DISTINCT e.id
                         FROM email e
                         JOIN json_each(?1) ids ON e.id = ids.value
                         JOIN email_mailbox em ON em.email_id = e.id
                         JOIN mailbox m ON m.id = em.mailbox_id
                         WHERE m.role = 'inbox' AND em.is_seen = 0",
                    )
                    .storage()?;
                stmt.query_map([ids_json], |row| row.get(0))
                    .storage()?
                    .collect::<rusqlite::Result<_>>()
                    .storage()?
            };

            let mut stale_ids = Vec::new();
            let mut seen_summary_ids = HashSet::new();

            for (account_id, stream_key, summary_notification_id, remaining) in intersecting {
                let mut still_unread: Vec<i64> = remaining
                    .into_iter()
                    .filter(|id| unread_ids.contains(id))
                    .collect();
                still_unread.sort_unstable();
                still_unread.dedup();

                if still_unread.is_empty() {
                    transaction
                        .prepare_cached(
                            "UPDATE stream_notification_state
                             SET window_started_at = 0,
                                 last_alerted_at = 0,
                                 burst_count = 0,
                                 recent_subjects_json = '[]',
                                 burst_email_ids_json = '[]'
                             WHERE account_id = ?1 AND stream_key = ?2",
                        )
                        .storage()?
                        .execute(params![account_id, stream_key])
                        .storage()?;
                    if seen_summary_ids.insert(summary_notification_id) {
                        stale_ids.push(summary_notification_id);
                    }
                } else {
                    let remaining_json =
                        serde_json::to_string(&still_unread).unwrap_or_else(|_| "[]".to_owned());
                    transaction
                        .prepare_cached(
                            "UPDATE stream_notification_state
                             SET burst_email_ids_json = ?3
                             WHERE account_id = ?1 AND stream_key = ?2",
                        )
                        .storage()?
                        .execute(params![account_id, stream_key, remaining_json])
                        .storage()?;
                }
            }

            Ok(stale_ids)
        })
    }

    pub fn has_scheduled_digest_activity(&self) -> Result<bool> {
        let connection = self.read();
        let has_rule: bool = connection
            .query_row(
                "SELECT EXISTS(
                   SELECT 1 FROM stream_rule WHERE delivery_mode = 'ScheduledDigest'
                 )",
                [],
                |row| row.get(0),
            )
            .storage()?;
        if has_rule {
            return Ok(true);
        }
        connection
            .query_row(
                "SELECT EXISTS(SELECT 1 FROM digest_queue WHERE delivered_at IS NULL)",
                [],
                |row| row.get(0),
            )
            .storage()
    }

    /// Atomically returns all undelivered, still-unread due digest items (`scheduled_for <= now_ms`),
    /// marks all due rows as delivered at `now_ms`, and prunes delivered rows older than the
    /// retention window.
    pub fn drain_due_digest_items(&self, now_ms: i64) -> Result<Vec<DigestItem>> {
        let prune_before_ms = now_ms.saturating_sub(DELIVERED_DIGEST_RETENTION_MS);
        self.write(|transaction| {
            let items = {
                let mut statement = transaction
                    .prepare_cached(&format!(
                        "SELECT {EMAIL_COLUMNS}, dq.mailbox_id, COALESCE(e.category, dq.category),
                                COALESCE(e.signals, 0),
                                dq.stream_key, dq.enqueued_at, dq.scheduled_for
                         FROM digest_queue dq
                         JOIN email e ON e.id = dq.email_id
                         JOIN email_mailbox em ON em.email_id = dq.email_id AND em.mailbox_id = dq.mailbox_id
                         WHERE dq.delivered_at IS NULL AND dq.scheduled_for <= ?1 AND em.is_seen = 0
                         ORDER BY dq.account_id, e.received_at, e.id"
                    ))
                    .storage()?;
                statement
                    .query_map([now_ms], |row| {
                        Ok(DigestItem {
                            message: new_message_from_row(row, 0)?,
                            stream_key: row.get(NEW_MESSAGE_COLUMN_COUNT)?,
                            enqueued_at: row.get(NEW_MESSAGE_COLUMN_COUNT + 1)?,
                            scheduled_for: row.get(NEW_MESSAGE_COLUMN_COUNT + 2)?,
                        })
                    })
                    .storage()?
                    .collect::<rusqlite::Result<Vec<_>>>()
                    .storage()?
            };

            transaction
                .prepare_cached(
                    "UPDATE digest_queue
                     SET delivered_at = ?1
                     WHERE delivered_at IS NULL AND scheduled_for <= ?1",
                )
                .storage()?
                .execute([now_ms])
                .storage()?;

            transaction
                .prepare_cached(
                    "DELETE FROM digest_queue
                     WHERE delivered_at IS NOT NULL AND delivered_at < ?1",
                )
                .storage()?
                .execute([prune_before_ms])
                .storage()?;

            Ok(items)
        })
    }
}

#[cfg(test)]
mod tests {
    use std::path::PathBuf;

    use mail_model::{
        Address, Category, DeliveryMode, DigestEnqueueItem, FetchedMessage, Flags, MailboxRole,
        ParsedHeaders, RemoteMailbox, SendingSignals, StreamNotificationState, StreamScopeKind,
        StreamStateKey, now_millis,
    };

    use super::{DELIVERED_DIGEST_RETENTION_MS, MAX_RECENT_SUBJECTS};
    use crate::Store;
    use crate::test_support::{account, store as new_test_store};

    fn setup_store_with_inbox(account_id: &str) -> (PathBuf, Store, i64) {
        let (store, dir) = new_test_store();
        store.insert_account(&account(account_id)).unwrap();
        store
            .replace_mailboxes(
                account_id,
                &[RemoteMailbox {
                    remote_name: "INBOX".into(),
                    name: "Inbox".into(),
                    depth: 0,
                    role: Some(MailboxRole::Inbox),
                    selectable: true,
                }],
            )
            .unwrap();
        let inbox = store
            .mailbox_by_role(account_id, MailboxRole::Inbox)
            .unwrap()
            .unwrap();
        (dir, store, inbox.id)
    }

    fn fetched(uid: u32, subject: &str, received_at: i64, list_id: Option<&str>) -> FetchedMessage {
        FetchedMessage {
            uid,
            flags: Flags::default(),
            internal_date: Some(received_at),
            size: 512,
            headers: ParsedHeaders {
                message_id: Some(format!("<msg-{uid}@example.test>")),
                subject: Some(subject.into()),
                from: vec![Address {
                    name: Some("Notifier".into()),
                    email: "notify@alerts.example.test".into(),
                }],
                signals: SendingSignals {
                    automated: true,
                    bulk: true,
                    ..SendingSignals::default()
                },
                list_id: list_id.map(str::to_owned),
                ..ParsedHeaders::default()
            },
        }
    }

    #[test]
    fn take_new_mail_atomically_enqueues_and_decouples_watermark() {
        let (dir, store, inbox_id) = setup_store_with_inbox("acc-1");
        let now = now_millis();

        store
            .insert_messages(
                "acc-1",
                inbox_id,
                &[
                    fetched(1, "Alert #1", now - 2_000, Some("<ops.example.test>")),
                    fetched(2, "Alert #2", now - 1_000, Some("<ops.example.test>")),
                ],
            )
            .unwrap();

        let taken = store.take_new_mail("acc-1").unwrap();
        assert_eq!(taken.len(), 2);
        assert_eq!(taken[0].list_id.as_deref(), Some("ops.example.test"));
        assert!(taken[0].signals.automated);

        // Watermark advanced so a second take_new_mail returns empty.
        assert!(store.take_new_mail("acc-1").unwrap().is_empty());

        // Simulate process death & reopen: notification_queue still holds both messages!
        drop(store);
        let reopened = Store::open(&dir.join("mail.db")).unwrap();
        let pending = reopened.pending_notifications(Some("acc-1")).unwrap();
        assert_eq!(pending.len(), 2);
        assert_eq!(pending[0].email.subject.as_deref(), Some("Alert #1"));
        assert_eq!(pending[1].email.subject.as_deref(), Some("Alert #2"));

        // Acknowledge first item only; second remains pending.
        reopened
            .acknowledge_notifications(&[pending[0].email.id])
            .unwrap();
        let remaining = reopened.pending_notifications(None).unwrap();
        assert_eq!(remaining.len(), 1);
        assert_eq!(remaining[0].email.id, pending[1].email.id);

        // Acknowledge second item; queue is now empty.
        reopened
            .acknowledge_notifications(&[remaining[0].email.id])
            .unwrap();
        assert!(reopened.pending_notifications(None).unwrap().is_empty());
    }

    #[test]
    fn pending_notifications_filters_by_account_and_preserves_mapped_fields() {
        let (_dir, store, inbox_1) = setup_store_with_inbox("acc-1");
        store.insert_account(&account("acc-2")).unwrap();
        store
            .replace_mailboxes(
                "acc-2",
                &[RemoteMailbox {
                    remote_name: "INBOX".into(),
                    name: "Inbox".into(),
                    depth: 0,
                    role: Some(MailboxRole::Inbox),
                    selectable: true,
                }],
            )
            .unwrap();
        let inbox_2 = store
            .mailbox_by_role("acc-2", MailboxRole::Inbox)
            .unwrap()
            .unwrap()
            .id;

        let now = now_millis();
        store
            .insert_messages(
                "acc-1",
                inbox_1,
                &[fetched(
                    1,
                    "Acc1 Alert",
                    now - 2_000,
                    Some("<ops-1.example.test>"),
                )],
            )
            .unwrap();
        store
            .insert_messages(
                "acc-2",
                inbox_2,
                &[fetched(
                    2,
                    "Acc2 Alert",
                    now - 1_000,
                    Some("<ops-2.example.test>"),
                )],
            )
            .unwrap();

        let taken_1 = store.take_new_mail("acc-1").unwrap();
        let taken_2 = store.take_new_mail("acc-2").unwrap();
        assert_eq!(taken_1.len(), 1);
        assert_eq!(taken_2.len(), 1);

        let pending_1 = store.pending_notifications(Some("acc-1")).unwrap();
        assert_eq!(pending_1.len(), 1);
        assert_eq!(pending_1[0].email.id, taken_1[0].email.id);
        assert_eq!(pending_1[0].email.account_id, "acc-1");
        assert_eq!(pending_1[0].email.subject.as_deref(), Some("Acc1 Alert"));
        assert_eq!(pending_1[0].mailbox_id, inbox_1);
        assert_eq!(pending_1[0].category, taken_1[0].category);
        assert_eq!(pending_1[0].list_id.as_deref(), Some("ops-1.example.test"));
        assert_eq!(pending_1[0].stream_key, taken_1[0].stream_key);
        assert_eq!(pending_1[0].bypass_signals, taken_1[0].bypass_signals);
        assert_eq!(pending_1[0].signals, taken_1[0].signals);
        assert!(pending_1[0].signals.automated);
        assert!(pending_1[0].signals.bulk);

        let pending_2 = store.pending_notifications(Some("acc-2")).unwrap();
        assert_eq!(pending_2.len(), 1);
        assert_eq!(pending_2[0].email.id, taken_2[0].email.id);
        assert_eq!(pending_2[0].email.account_id, "acc-2");
        assert_eq!(pending_2[0].email.subject.as_deref(), Some("Acc2 Alert"));
        assert_eq!(pending_2[0].mailbox_id, inbox_2);
        assert_eq!(pending_2[0].category, taken_2[0].category);
        assert_eq!(pending_2[0].list_id.as_deref(), Some("ops-2.example.test"));
        assert_eq!(pending_2[0].stream_key, taken_2[0].stream_key);
        assert_eq!(pending_2[0].bypass_signals, taken_2[0].bypass_signals);
        assert_eq!(pending_2[0].signals, taken_2[0].signals);

        let pending_all = store.pending_notifications(None).unwrap();
        assert_eq!(pending_all.len(), 2);
        assert_eq!(pending_all[0].email.id, taken_1[0].email.id);
        assert_eq!(pending_all[0].mailbox_id, inbox_1);
        assert_eq!(pending_all[1].email.id, taken_2[0].email.id);
        assert_eq!(pending_all[1].mailbox_id, inbox_2);
    }

    #[test]
    fn digest_queue_persists_across_reopen_and_drains_due_items_only() {
        let (dir, store, inbox_id) = setup_store_with_inbox("acc-1");
        let now = now_millis();

        store
            .insert_messages(
                "acc-1",
                inbox_id,
                &[
                    fetched(10, "Due item", now - 2_000, None),
                    fetched(11, "Future item", now - 1_000, None),
                ],
            )
            .unwrap();
        let taken = store.take_new_mail("acc-1").unwrap();
        assert_eq!(taken.len(), 2);

        store
            .persist_notification_routing_batch(
                &[],
                &[
                    DigestEnqueueItem {
                        account_id: "acc-1".into(),
                        email_id: taken[0].email.id,
                        stream_key: "sender:notify@alerts.example.test|updates|auto".into(),
                        thread_id: taken[0].email.thread_id,
                        mailbox_id: inbox_id,
                        category: Category::Updates,
                        scheduled_for: 1_000,
                    },
                    DigestEnqueueItem {
                        account_id: "acc-1".into(),
                        email_id: taken[1].email.id,
                        stream_key: "sender:notify@alerts.example.test|updates|auto".into(),
                        thread_id: taken[1].email.thread_id,
                        mailbox_id: inbox_id,
                        category: Category::Updates,
                        scheduled_for: 5_000,
                    },
                ],
            )
            .unwrap();
        assert!(store.has_scheduled_digest_activity().unwrap());

        // Reopen database to prove durability across process restarts.
        drop(store);
        let reopened = Store::open(&dir.join("mail.db")).unwrap();

        let due = reopened.drain_due_digest_items(2_000).unwrap();
        assert_eq!(due.len(), 1);
        assert_eq!(due[0].message.email.id, taken[0].email.id);
        assert_eq!(
            due[0].stream_key,
            "sender:notify@alerts.example.test|updates|auto"
        );

        // Draining again at same time returns empty.
        assert!(reopened.drain_due_digest_items(2_000).unwrap().is_empty());

        // Advancing time past second item drains it.
        let due_later = reopened.drain_due_digest_items(6_000).unwrap();
        assert_eq!(due_later.len(), 1);
        assert_eq!(due_later[0].message.email.id, taken[1].email.id);
    }

    #[test]
    fn drain_due_digest_items_prunes_old_delivered_rows_while_preserving_recent_and_future() {
        let (_dir, store, inbox_id) = setup_store_with_inbox("acc-1");
        let base_ts: i64 = 1_700_000_000_000;
        let stream_key = "sender:notify@alerts.example.test|updates|auto";

        store
            .insert_messages(
                "acc-1",
                inbox_id,
                &[
                    fetched(101, "Old delivered", base_ts, None),
                    fetched(102, "Boundary delivered", base_ts + 1_000, None),
                    fetched(103, "Recent delivered", base_ts + 2_000, None),
                    fetched(104, "Future undelivered", base_ts + 3_000, None),
                ],
            )
            .unwrap();
        let taken = store.take_new_mail("acc-1").unwrap();
        assert_eq!(taken.len(), 4);

        let old_email = &taken[0].email;
        let boundary_email = &taken[1].email;
        let recent_email = &taken[2].email;
        let future_email = &taken[3].email;

        let drain_now = base_ts + DELIVERED_DIGEST_RETENTION_MS + 10_000;
        let old_delivered_at = drain_now - DELIVERED_DIGEST_RETENTION_MS - 1;
        let boundary_delivered_at = drain_now - DELIVERED_DIGEST_RETENTION_MS;
        let recent_delivered_at = drain_now - 60_000;
        let future_scheduled_for = drain_now + 60_000;

        // Enqueue and drain the old row so delivered_at = old_delivered_at.
        store
            .persist_notification_routing_batch(
                &[],
                &[DigestEnqueueItem {
                    account_id: "acc-1".into(),
                    email_id: old_email.id,
                    stream_key: stream_key.into(),
                    thread_id: old_email.thread_id,
                    mailbox_id: inbox_id,
                    category: Category::Updates,
                    scheduled_for: old_delivered_at - 1_000,
                }],
            )
            .unwrap();
        assert_eq!(
            store
                .drain_due_digest_items(old_delivered_at)
                .unwrap()
                .len(),
            1
        );

        // Enqueue and drain the exact-boundary row so delivered_at = drain_now - retention.
        store
            .persist_notification_routing_batch(
                &[],
                &[DigestEnqueueItem {
                    account_id: "acc-1".into(),
                    email_id: boundary_email.id,
                    stream_key: stream_key.into(),
                    thread_id: boundary_email.thread_id,
                    mailbox_id: inbox_id,
                    category: Category::Updates,
                    scheduled_for: boundary_delivered_at - 1_000,
                }],
            )
            .unwrap();
        assert_eq!(
            store
                .drain_due_digest_items(boundary_delivered_at)
                .unwrap()
                .len(),
            1
        );

        // Enqueue and drain the recent row so delivered_at = recent_delivered_at.
        store
            .persist_notification_routing_batch(
                &[],
                &[DigestEnqueueItem {
                    account_id: "acc-1".into(),
                    email_id: recent_email.id,
                    stream_key: stream_key.into(),
                    thread_id: recent_email.thread_id,
                    mailbox_id: inbox_id,
                    category: Category::Updates,
                    scheduled_for: recent_delivered_at - 1_000,
                }],
            )
            .unwrap();
        assert_eq!(
            store
                .drain_due_digest_items(recent_delivered_at)
                .unwrap()
                .len(),
            1
        );

        // Enqueue a future undelivered row.
        store
            .persist_notification_routing_batch(
                &[],
                &[DigestEnqueueItem {
                    account_id: "acc-1".into(),
                    email_id: future_email.id,
                    stream_key: stream_key.into(),
                    thread_id: future_email.thread_id,
                    mailbox_id: inbox_id,
                    category: Category::Updates,
                    scheduled_for: future_scheduled_for,
                }],
            )
            .unwrap();

        // Drain at drain_now: no items are due yet, but the expired delivered row must be pruned.
        assert!(store.drain_due_digest_items(drain_now).unwrap().is_empty());

        let remaining_rows: Vec<(i64, Option<i64>)> = {
            let conn = store.read();
            let mut stmt = conn
                .prepare("SELECT email_id, delivered_at FROM digest_queue ORDER BY email_id")
                .unwrap();
            stmt.query_map([], |row| Ok((row.get(0)?, row.get(1)?)))
                .unwrap()
                .collect::<rusqlite::Result<_>>()
                .unwrap()
        };
        assert_eq!(
            remaining_rows,
            vec![
                (boundary_email.id, Some(boundary_delivered_at)),
                (recent_email.id, Some(recent_delivered_at)),
                (future_email.id, None),
            ],
            "only delivered rows strictly older than retention cutoff should be pruned"
        );

        // Re-enqueueing a recently delivered email within the retention window must preserve
        // delivered_at and NOT re-deliver it.
        store
            .persist_notification_routing_batch(
                &[],
                &[DigestEnqueueItem {
                    account_id: "acc-1".into(),
                    email_id: recent_email.id,
                    stream_key: stream_key.into(),
                    thread_id: recent_email.thread_id,
                    mailbox_id: inbox_id,
                    category: Category::Updates,
                    scheduled_for: drain_now,
                }],
            )
            .unwrap();
        assert!(
            store
                .drain_due_digest_items(drain_now + 1)
                .unwrap()
                .is_empty()
        );

        // Advancing time past future_scheduled_for delivers the future undelivered row.
        let due_future = store
            .drain_due_digest_items(future_scheduled_for + 1)
            .unwrap();
        assert_eq!(due_future.len(), 1);
        assert_eq!(due_future[0].message.email.id, future_email.id);
    }

    #[test]
    fn deletion_cascades_remove_queue_digest_and_stream_state_rows() {
        let (_dir, store, inbox_id) = setup_store_with_inbox("acc-1");
        let now = now_millis();

        store
            .insert_messages(
                "acc-1",
                inbox_id,
                &[
                    fetched(20, "Delete email", now - 2_000, None),
                    fetched(21, "Delete account", now - 1_000, None),
                ],
            )
            .unwrap();
        let taken = store.take_new_mail("acc-1").unwrap();
        assert_eq!(taken.len(), 2);

        let stream_key = "sender:notify@alerts.example.test";
        let digest_items: Vec<DigestEnqueueItem> = taken
            .iter()
            .map(|msg| DigestEnqueueItem {
                account_id: "acc-1".into(),
                email_id: msg.email.id,
                stream_key: stream_key.into(),
                thread_id: msg.email.thread_id,
                mailbox_id: inbox_id,
                category: msg.category,
                scheduled_for: 1_000,
            })
            .collect();
        store
            .persist_notification_routing_batch(
                &[StreamNotificationState {
                    account_id: "acc-1".into(),
                    stream_key: stream_key.into(),
                    window_started_at: now,
                    last_alerted_at: now,
                    burst_count: 3,
                    summary_notification_id: 42_001,
                    recent_subjects: vec!["Delete email".into()],
                    burst_email_ids: vec![taken[0].email.id],
                }],
                &digest_items,
            )
            .unwrap();
        store
            .set_stream_rule(
                Some("acc-1"),
                StreamScopeKind::Stream,
                stream_key,
                DeliveryMode::ScheduledDigest,
                now,
            )
            .unwrap();

        // Removing UID 20 deletes the first email and cascades to notification_queue & digest_queue.
        store.remove_uids(inbox_id, &[20]).unwrap();
        let pending_after_email_delete = store.pending_notifications(Some("acc-1")).unwrap();
        assert_eq!(pending_after_email_delete.len(), 1);
        assert_eq!(pending_after_email_delete[0].email.id, taken[1].email.id);

        // Removing the account cascades to notification_queue, digest_queue, and stream_notification_state.
        store.delete_account("acc-1").unwrap();
        assert!(store.pending_notifications(None).unwrap().is_empty());
        assert!(
            store
                .stream_notification_states(&[StreamStateKey {
                    account_id: "acc-1".into(),
                    stream_key: stream_key.into(),
                }])
                .unwrap()
                .is_empty()
        );
        assert!(!store.has_scheduled_digest_activity().unwrap());
    }

    #[test]
    fn has_scheduled_digest_activity_checks_stream_rule_even_when_queue_empty() {
        let (_dir, store, _inbox_id) = setup_store_with_inbox("acc-1");
        let now = now_millis();

        assert!(!store.has_scheduled_digest_activity().unwrap());

        // Non-digest stream_rule does not activate scheduled digest activity.
        let silent_rule = store
            .set_stream_rule(
                Some("acc-1"),
                StreamScopeKind::Stream,
                "sender:bot@example.test",
                DeliveryMode::SilentInInbox,
                now,
            )
            .unwrap();
        assert!(!store.has_scheduled_digest_activity().unwrap());

        // Adding a ScheduledDigest rule activates digest activity even with empty digest_queue.
        let digest_rule = store
            .set_stream_rule(
                None,
                StreamScopeKind::Category,
                "promotions",
                DeliveryMode::ScheduledDigest,
                now + 1,
            )
            .unwrap();
        assert!(store.has_scheduled_digest_activity().unwrap());

        // Deleting the ScheduledDigest rule clears digest activity when queue is empty.
        assert!(store.delete_stream_rule(digest_rule.id).unwrap());
        assert!(!store.has_scheduled_digest_activity().unwrap());

        // Cleanup check.
        assert!(store.delete_stream_rule(silent_rule.id).unwrap());
    }

    #[test]
    fn stream_notification_state_persists_up_to_six_recent_subjects_across_reopen_and_resets() {
        let (dir, store, _inbox_id) = setup_store_with_inbox("acc-1");
        let stream_key = "list:ci.example.test";
        let now = now_millis();

        store
            .persist_notification_routing_batch(
                &[StreamNotificationState {
                    account_id: "acc-1".into(),
                    stream_key: stream_key.into(),
                    window_started_at: now,
                    last_alerted_at: now,
                    burst_count: 7,
                    summary_notification_id: 205_001,
                    recent_subjects: vec![
                        "Build #7".into(),
                        "Build #6".into(),
                        "Build #5".into(),
                        "Build #4".into(),
                        "Build #3".into(),
                        "Build #2".into(),
                        "Build #1".into(),
                    ],
                    burst_email_ids: vec![101, 102, 103],
                }],
                &[],
            )
            .unwrap();

        // Simulate process death & reopen.
        drop(store);
        let reopened = Store::open(&dir.join("mail.db")).unwrap();
        let loaded = reopened
            .stream_notification_states(&[StreamStateKey {
                account_id: "acc-1".into(),
                stream_key: stream_key.into(),
            }])
            .unwrap()
            .into_iter()
            .next()
            .expect("stream state should survive reopen");
        assert_eq!(
            loaded.recent_subjects,
            vec![
                "Build #7", "Build #6", "Build #5", "Build #4", "Build #3", "Build #2",
            ]
        );
        assert_eq!(loaded.burst_email_ids, vec![101, 102, 103]);

        // Reset on a new burst window.
        reopened
            .persist_notification_routing_batch(
                &[StreamNotificationState {
                    account_id: "acc-1".into(),
                    stream_key: stream_key.into(),
                    window_started_at: now + 3_600_000,
                    last_alerted_at: now + 3_600_000,
                    burst_count: 1,
                    summary_notification_id: 205_001,
                    recent_subjects: vec!["Fresh window #1".into()],
                    burst_email_ids: vec![201],
                }],
                &[],
            )
            .unwrap();

        let after_reset = reopened
            .stream_notification_states(&[StreamStateKey {
                account_id: "acc-1".into(),
                stream_key: stream_key.into(),
            }])
            .unwrap()
            .into_iter()
            .next()
            .unwrap();
        assert_eq!(after_reset.recent_subjects, vec!["Fresh window #1"]);
        assert_eq!(after_reset.burst_email_ids, vec![201]);
    }

    #[test]
    fn migration_0038_upgrades_preexisting_stream_state_without_data_loss() {
        let dir = std::env::temp_dir().join(format!(
            "puremail-mig-0038-{}-{}",
            std::process::id(),
            now_millis()
        ));
        std::fs::create_dir_all(&dir).unwrap();
        let db_path = dir.join("mail.db");

        {
            let conn = rusqlite::Connection::open(&db_path).unwrap();
            conn.pragma_update(None, "foreign_keys", "ON").unwrap();
            let pre_0038_count = 37;
            for (idx, sql) in crate::MIGRATIONS.iter().take(pre_0038_count).enumerate() {
                conn.execute_batch(sql).unwrap();
                conn.pragma_update(None, "user_version", (idx + 1) as i64)
                    .unwrap();
            }
            conn.execute(
                "INSERT INTO account (id, email, display_name, username, imap_host, imap_port, imap_security, smtp_host, smtp_port, smtp_security, color, created_at)
                 VALUES ('acc-legacy', 'legacy@example.test', 'Legacy', 'legacy@example.test', 'imap.example.test', 993, 'tls', 'smtp.example.test', 465, 'tls', 0, 1000)",
                [],
            )
            .unwrap();
            conn.execute(
                "INSERT INTO stream_notification_state
                   (account_id, stream_key, delivery_mode, window_started_at, last_alerted_at, burst_count, summary_notification_id)
                 VALUES ('acc-legacy', 'list:alerts.example.test', 'BURST_COALESCED', 1000, 1000, 2, 204_321)",
                [],
            )
            .unwrap();
        }

        let store = Store::open(&db_path).unwrap();
        let migrated = store
            .stream_notification_states(&[StreamStateKey {
                account_id: "acc-legacy".into(),
                stream_key: "list:alerts.example.test".into(),
            }])
            .unwrap()
            .into_iter()
            .next()
            .expect("legacy stream state row must survive migration 0037");
        assert_eq!(migrated.burst_count, 2);
        assert_eq!(migrated.summary_notification_id, 204_321);
        assert!(migrated.recent_subjects.is_empty());
        assert!(migrated.burst_email_ids.is_empty());
    }

    #[test]
    fn resolve_stale_stream_summary_ids_preserves_card_until_all_burst_emails_handled() {
        let (_dir, store, inbox_id) = setup_store_with_inbox("acc-1");
        let now = now_millis();

        store
            .insert_messages(
                "acc-1",
                inbox_id,
                &[
                    fetched(30, "Burst #1", now - 2_000, Some("<ops.example.test>")),
                    fetched(31, "Burst #2", now - 1_000, Some("<ops.example.test>")),
                ],
            )
            .unwrap();
        let taken = store.take_new_mail("acc-1").unwrap();
        assert_eq!(taken.len(), 2);
        let id1 = taken[0].email.id;
        let id2 = taken[1].email.id;

        store
            .persist_notification_routing_batch(
                &[StreamNotificationState {
                    account_id: "acc-1".into(),
                    stream_key: "list:ops.example.test".into(),
                    window_started_at: now,
                    last_alerted_at: now,
                    burst_count: 2,
                    summary_notification_id: 210_042,
                    recent_subjects: vec!["Burst #2".into(), "Burst #1".into()],
                    burst_email_ids: vec![id1, id2],
                }],
                &[],
            )
            .unwrap();

        // Handling only the first email leaves the second unread in inbox -> do NOT cancel card.
        store
            .set_keywords(&[id1], &[mail_model::Keyword::Seen], &[])
            .unwrap();
        let stale_after_first = store.resolve_stale_stream_summary_ids(&[id1]).unwrap();
        assert!(stale_after_first.is_empty());
        let state_after_first = store
            .stream_notification_states(&[StreamStateKey {
                account_id: "acc-1".into(),
                stream_key: "list:ops.example.test".into(),
            }])
            .unwrap()
            .into_iter()
            .next()
            .unwrap();
        assert_eq!(state_after_first.burst_email_ids, vec![id2]);

        // Handling the second email clears the burst window -> cancel card 210_042.
        store
            .set_keywords(&[id2], &[mail_model::Keyword::Seen], &[])
            .unwrap();
        let stale_after_second = store.resolve_stale_stream_summary_ids(&[id2]).unwrap();
        assert_eq!(stale_after_second, vec![210_042]);
        let state_after_second = store
            .stream_notification_states(&[StreamStateKey {
                account_id: "acc-1".into(),
                stream_key: "list:ops.example.test".into(),
            }])
            .unwrap()
            .into_iter()
            .next()
            .unwrap();
        assert!(state_after_second.burst_email_ids.is_empty());
        assert!(state_after_second.recent_subjects.is_empty());
        assert_eq!(state_after_second.burst_count, 0);
    }

    #[test]
    fn active_burst_query_uses_partial_index_and_skips_write_lock_when_unmatched() {
        let (_dir, store, inbox_id) = setup_store_with_inbox("acc-1");
        let now = now_millis();

        store
            .insert_messages(
                "acc-1",
                inbox_id,
                &[
                    fetched(50, "Active #1", now - 2_000, Some("<ops.example.test>")),
                    fetched(
                        51,
                        "Unrelated #1",
                        now - 1_000,
                        Some("<other.example.test>"),
                    ),
                ],
            )
            .unwrap();
        let taken = store.take_new_mail("acc-1").unwrap();
        let active_email_id = taken[0].email.id;
        let unrelated_email_id = taken[1].email.id;

        // Seed 200 inactive rows so the planner has realistic cardinality alongside the active row.
        let mut states: Vec<StreamNotificationState> = (0..200)
            .map(|i| StreamNotificationState {
                account_id: "acc-1".into(),
                stream_key: format!("list:inactive-{i}.example.test"),
                window_started_at: 0,
                last_alerted_at: 0,
                burst_count: 0,
                summary_notification_id: 220_000 + i,
                recent_subjects: Vec::new(),
                burst_email_ids: Vec::new(),
            })
            .collect();
        states.push(StreamNotificationState {
            account_id: "acc-1".into(),
            stream_key: "list:ops.example.test".into(),
            window_started_at: now,
            last_alerted_at: now,
            burst_count: 1,
            summary_notification_id: 221_001,
            recent_subjects: vec!["Active #1".into()],
            burst_email_ids: vec![active_email_id],
        });
        store
            .persist_notification_routing_batch(&states, &[])
            .unwrap();

        // Verify EXPLAIN QUERY PLAN uses the partial index for both the read guard and write re-query.
        {
            let conn = store.read();
            for query in [
                "EXPLAIN QUERY PLAN
                 SELECT burst_email_ids_json
                 FROM stream_notification_state
                 WHERE summary_notification_id > 0 AND burst_email_ids_json != '[]'",
                "EXPLAIN QUERY PLAN
                 SELECT account_id, stream_key, summary_notification_id, burst_email_ids_json
                 FROM stream_notification_state
                 WHERE summary_notification_id > 0 AND burst_email_ids_json != '[]'",
            ] {
                let details: Vec<String> = conn
                    .prepare(query)
                    .unwrap()
                    .query_map([], |row| row.get::<_, String>(3))
                    .unwrap()
                    .map(|r| r.unwrap())
                    .collect();
                assert!(
                    details
                        .iter()
                        .any(|line| line.contains("stream_notification_state_active_burst")),
                    "expected partial index stream_notification_state_active_burst in query plan, got: {details:?}"
                );
            }
        }

        // Handling an unrelated email must NOT open a SQLite write transaction.
        let writes_before = store.write_transaction_count();
        let reads_before = store.read_query_count();
        let stale = store
            .resolve_stale_stream_summary_ids(&[unrelated_email_id])
            .unwrap();
        assert!(stale.is_empty());
        assert_eq!(
            store.write_transaction_count(),
            writes_before,
            "non-matching triage action must not acquire a write transaction"
        );
        assert_eq!(store.read_query_count(), reads_before + 1);

        // Handling the active burst email enters a single write transaction and clears the burst.
        store
            .set_keywords(&[active_email_id], &[mail_model::Keyword::Seen], &[])
            .unwrap();
        let writes_before_match = store.write_transaction_count();
        let stale_match = store
            .resolve_stale_stream_summary_ids(&[active_email_id])
            .unwrap();
        assert_eq!(stale_match, vec![221_001]);
        assert_eq!(store.write_transaction_count(), writes_before_match + 1);

        // Now that no active bursts exist, subsequent triage actions also skip write locks.
        let writes_after_clear = store.write_transaction_count();
        let stale_empty = store
            .resolve_stale_stream_summary_ids(&[active_email_id])
            .unwrap();
        assert!(stale_empty.is_empty());
        assert_eq!(store.write_transaction_count(), writes_after_clear);
    }

    #[test]
    fn resolve_stale_stream_summary_ids_batches_multiple_streams_and_handles_malformed_json() {
        let (_dir, store, inbox_id) = setup_store_with_inbox("acc-1");
        let now = now_millis();

        store
            .insert_messages(
                "acc-1",
                inbox_id,
                &[
                    fetched(60, "A1", now - 4_000, Some("<a.example.test>")),
                    fetched(61, "A2", now - 3_000, Some("<a.example.test>")),
                    fetched(62, "B1", now - 2_000, Some("<b.example.test>")),
                    fetched(63, "B2", now - 1_000, Some("<b.example.test>")),
                ],
            )
            .unwrap();
        let taken = store.take_new_mail("acc-1").unwrap();
        let (a1, a2, b1, b2) = (
            taken[0].email.id,
            taken[1].email.id,
            taken[2].email.id,
            taken[3].email.id,
        );

        store
            .persist_notification_routing_batch(
                &[
                    StreamNotificationState {
                        account_id: "acc-1".into(),
                        stream_key: "list:a.example.test".into(),
                        window_started_at: now,
                        last_alerted_at: now,
                        burst_count: 2,
                        summary_notification_id: 230_001,
                        recent_subjects: vec!["A2".into(), "A1".into()],
                        // Duplicate/unsorted remaining IDs verify sort + dedup preservation.
                        burst_email_ids: vec![a2, a1, a2],
                    },
                    StreamNotificationState {
                        account_id: "acc-1".into(),
                        stream_key: "list:b.example.test".into(),
                        window_started_at: now,
                        last_alerted_at: now,
                        burst_count: 2,
                        summary_notification_id: 230_002,
                        recent_subjects: vec!["B2".into(), "B1".into()],
                        burst_email_ids: vec![b1, b2],
                    },
                ],
                &[],
            )
            .unwrap();

        // Inject a malformed burst_email_ids_json row to verify unwrap_or_default() resilience.
        store
            .write(|tx| {
                tx.execute(
                    "INSERT INTO stream_notification_state
                       (account_id, stream_key, window_started_at, last_alerted_at, burst_count, summary_notification_id, recent_subjects_json, burst_email_ids_json)
                     VALUES ('acc-1', 'list:corrupt.example.test', 1000, 1000, 1, 230003, '[]', '{not-json')",
                    [],
                )
                .unwrap();
                Ok(())
            })
            .unwrap();

        // Mark a1, b1, b2 as seen; leave a2 unread in inbox.
        store
            .set_keywords(&[a1, b1, b2], &[mail_model::Keyword::Seen], &[])
            .unwrap();

        let stale = store.resolve_stale_stream_summary_ids(&[a1, b1]).unwrap();
        // Stream B has no unread emails remaining (b2 is already seen) -> stale card 230_002.
        // Stream A still has unread a2 -> preserved and deduplicated to [a2].
        assert_eq!(stale, vec![230_002]);

        let state_a = store
            .stream_notification_states(&[StreamStateKey {
                account_id: "acc-1".into(),
                stream_key: "list:a.example.test".into(),
            }])
            .unwrap()
            .into_iter()
            .next()
            .unwrap();
        assert_eq!(state_a.burst_email_ids, vec![a2]);

        let state_b = store
            .stream_notification_states(&[StreamStateKey {
                account_id: "acc-1".into(),
                stream_key: "list:b.example.test".into(),
            }])
            .unwrap()
            .into_iter()
            .next()
            .unwrap();
        assert!(state_b.burst_email_ids.is_empty());
        assert_eq!(state_b.burst_count, 0);
        assert!(state_b.recent_subjects.is_empty());
    }

    #[test]
    fn benchmark_resolve_stale_stream_summary_ids_1000_inactive_rows() {
        let (_dir, store, _inbox_id) = setup_store_with_inbox("acc-1");

        // Seed 1,000 inactive stream_notification_state rows (typical long-lived mailbox).
        let inactive_states: Vec<StreamNotificationState> = (0..1_000)
            .map(|i| StreamNotificationState {
                account_id: "acc-1".into(),
                stream_key: format!("list:inactive-stream-{i}.example.test"),
                window_started_at: 0,
                last_alerted_at: 0,
                burst_count: 0,
                summary_notification_id: 240_000 + i,
                recent_subjects: Vec::new(),
                burst_email_ids: Vec::new(),
            })
            .collect();
        store
            .persist_notification_routing_batch(&inactive_states, &[])
            .unwrap();

        const ITERATIONS: usize = 50;

        // After: partial index + read-first guard (zero write transactions on unmatched triage).
        let writes_before = store.write_transaction_count();
        let after_start = std::time::Instant::now();
        for i in 0..ITERATIONS {
            let stale = store
                .resolve_stale_stream_summary_ids(&[900_000 + i as i64])
                .unwrap();
            assert!(stale.is_empty());
        }
        let after_elapsed = after_start.elapsed();
        assert_eq!(store.write_transaction_count(), writes_before);

        // Before baseline: drop partial index and simulate unconditional write tx + full table scan.
        store
            .write(|tx| {
                tx.execute_batch("DROP INDEX IF EXISTS stream_notification_state_active_burst;")
                    .unwrap();
                Ok(())
            })
            .unwrap();

        let before_start = std::time::Instant::now();
        for _ in 0..ITERATIONS {
            store
                .write(|tx| {
                    let mut stmt = tx
                        .prepare_cached(
                            "SELECT account_id, stream_key, summary_notification_id, burst_email_ids_json
                             FROM stream_notification_state
                             WHERE summary_notification_id > 0 AND burst_email_ids_json != '[]'",
                        )
                        .unwrap();
                    let count = stmt.query_map([], |_| Ok(())).unwrap().count();
                    assert_eq!(count, 0);
                    Ok(())
                })
                .unwrap();
        }
        let before_elapsed = before_start.elapsed();

        eprintln!(
            "[BENCH resolve_stale_stream_summary_ids 1000 inactive rows x {ITERATIONS}] before (unindexed write-lock scan): {:?} | after (partial index + read-first guard): {:?}",
            before_elapsed, after_elapsed
        );
    }

    #[test]
    fn batch_stream_states_and_routing_persist_survive_reopen_and_preserve_conflicts() {
        let (dir, store, inbox_id) = setup_store_with_inbox("acc-1");
        let now = now_millis();

        store
            .insert_messages(
                "acc-1",
                inbox_id,
                &[
                    fetched(40, "Digest #1", now - 3_000, Some("<news.example.test>")),
                    fetched(41, "Digest #2", now - 2_000, Some("<news.example.test>")),
                    fetched(42, "Burst #1", now - 1_000, Some("<ci.example.test>")),
                ],
            )
            .unwrap();
        let taken = store.take_new_mail("acc-1").unwrap();
        assert_eq!(taken.len(), 3);

        // Empty batch calls are no-ops.
        assert!(store.stream_notification_states(&[]).unwrap().is_empty());
        store.persist_notification_routing_batch(&[], &[]).unwrap();

        let state_ci = StreamNotificationState {
            account_id: "acc-1".into(),
            stream_key: "list:ci.example.test".into(),
            window_started_at: now,
            last_alerted_at: now,
            burst_count: 7,
            summary_notification_id: 210_100,
            recent_subjects: (1..=8).map(|i| format!("CI #{i}")).collect(),
            burst_email_ids: vec![taken[2].email.id],
        };
        let state_ops = StreamNotificationState {
            account_id: "acc-1".into(),
            stream_key: "list:ops.example.test".into(),
            window_started_at: now - 5_000,
            last_alerted_at: now - 5_000,
            burst_count: 2,
            summary_notification_id: 210_101,
            recent_subjects: vec!["Ops #2".into(), "Ops #1".into()],
            burst_email_ids: vec![taken[0].email.id],
        };
        let digest_items = vec![
            DigestEnqueueItem {
                account_id: "acc-1".into(),
                email_id: taken[0].email.id,
                stream_key: "list:news.example.test".into(),
                thread_id: taken[0].email.thread_id,
                mailbox_id: inbox_id,
                category: Category::Updates,
                scheduled_for: 5_000,
            },
            DigestEnqueueItem {
                account_id: "acc-1".into(),
                email_id: taken[1].email.id,
                stream_key: "list:news.example.test".into(),
                thread_id: taken[1].email.thread_id,
                mailbox_id: inbox_id,
                category: Category::Updates,
                scheduled_for: 9_000,
            },
        ];

        store
            .persist_notification_routing_batch(&[state_ci, state_ops], &digest_items)
            .unwrap();

        // Re-enqueue first digest item with an earlier scheduled_for and a later scheduled_for
        // to prove ON CONFLICT preserves min(scheduled_for) for undelivered rows, and upsert state_ops.
        store
            .persist_notification_routing_batch(
                &[StreamNotificationState {
                    account_id: "acc-1".into(),
                    stream_key: "list:ops.example.test".into(),
                    window_started_at: now - 5_000,
                    last_alerted_at: now,
                    burst_count: 3,
                    summary_notification_id: 210_101,
                    recent_subjects: vec!["Ops #3".into(), "Ops #2".into(), "Ops #1".into()],
                    burst_email_ids: vec![taken[0].email.id, taken[1].email.id],
                }],
                &[
                    DigestEnqueueItem {
                        account_id: "acc-1".into(),
                        email_id: taken[0].email.id,
                        stream_key: "list:news.example.test".into(),
                        thread_id: taken[0].email.thread_id,
                        mailbox_id: inbox_id,
                        category: Category::Updates,
                        scheduled_for: 2_000,
                    },
                    DigestEnqueueItem {
                        account_id: "acc-1".into(),
                        email_id: taken[1].email.id,
                        stream_key: "list:news.example.test".into(),
                        thread_id: taken[1].email.thread_id,
                        mailbox_id: inbox_id,
                        category: Category::Updates,
                        scheduled_for: 20_000,
                    },
                ],
            )
            .unwrap();

        // Simulate reopen to verify durability across restart.
        drop(store);
        let reopened = Store::open(&dir.join("mail.db")).unwrap();

        // Deduplicated batch lookup ignores missing keys and duplicates.
        let loaded = reopened
            .stream_notification_states(&[
                StreamStateKey {
                    account_id: "acc-1".into(),
                    stream_key: "list:ci.example.test".into(),
                },
                StreamStateKey {
                    account_id: "acc-1".into(),
                    stream_key: "list:ci.example.test".into(),
                },
                StreamStateKey {
                    account_id: "acc-1".into(),
                    stream_key: "list:ops.example.test".into(),
                },
                StreamStateKey {
                    account_id: "acc-1".into(),
                    stream_key: "list:missing.example.test".into(),
                },
            ])
            .unwrap();
        assert_eq!(loaded.len(), 2);

        let ci = loaded
            .iter()
            .find(|s| s.stream_key == "list:ci.example.test")
            .unwrap();
        assert_eq!(ci.burst_count, 7);
        assert_eq!(
            ci.recent_subjects,
            vec!["CI #1", "CI #2", "CI #3", "CI #4", "CI #5", "CI #6"]
        );
        assert_eq!(ci.burst_email_ids, vec![taken[2].email.id]);

        let ops = loaded
            .iter()
            .find(|s| s.stream_key == "list:ops.example.test")
            .unwrap();
        assert_eq!(ops.burst_count, 3);
        assert_eq!(ops.recent_subjects, vec!["Ops #3", "Ops #2", "Ops #1"]);
        assert_eq!(
            ops.burst_email_ids,
            vec![taken[0].email.id, taken[1].email.id]
        );

        // Digest conflict semantics: email 0 moved earlier to 2_000; email 1 stayed at 9_000 (not 20_000).
        let due_at_3000 = reopened.drain_due_digest_items(3_000).unwrap();
        assert_eq!(due_at_3000.len(), 1);
        assert_eq!(due_at_3000[0].message.email.id, taken[0].email.id);
        assert_eq!(due_at_3000[0].scheduled_for, 2_000);

        let due_at_10000 = reopened.drain_due_digest_items(10_000).unwrap();
        assert_eq!(due_at_10000.len(), 1);
        assert_eq!(due_at_10000[0].message.email.id, taken[1].email.id);
        assert_eq!(due_at_10000[0].scheduled_for, 9_000);
    }

    #[test]
    fn persist_notification_routing_batch_rolls_back_atomically_on_error() {
        let (_dir, store, inbox_id) = setup_store_with_inbox("acc-1");
        let now = now_millis();

        // Include a valid stream state upsert alongside a digest item referencing a nonexistent email_id
        // (violating the foreign key constraint) to prove the entire transaction rolls back.
        let err = store.persist_notification_routing_batch(
            &[StreamNotificationState {
                account_id: "acc-1".into(),
                stream_key: "list:atomic.example.test".into(),
                window_started_at: now,
                last_alerted_at: now,
                burst_count: 1,
                summary_notification_id: 210_999,
                recent_subjects: vec!["Should rollback".into()],
                burst_email_ids: vec![999_999],
            }],
            &[DigestEnqueueItem {
                account_id: "acc-1".into(),
                email_id: 999_999,
                stream_key: "list:atomic.example.test".into(),
                thread_id: 1,
                mailbox_id: inbox_id,
                category: Category::Updates,
                scheduled_for: now + 60_000,
            }],
        );
        assert!(
            err.is_err(),
            "invalid FK in digest_queue must fail the batch"
        );
        assert!(
            store
                .stream_notification_states(&[StreamStateKey {
                    account_id: "acc-1".into(),
                    stream_key: "list:atomic.example.test".into(),
                }])
                .unwrap()
                .is_empty(),
            "stream state upsert must be rolled back when digest insert fails"
        );
    }

    #[test]
    fn benchmark_sequential_vs_batch_notification_persistence_50_messages_5_streams() {
        let (_dir_seq, store_seq, inbox_seq) = setup_store_with_inbox("acc-1");
        let (_dir_bat, store_bat, inbox_bat) = setup_store_with_inbox("acc-1");
        let now = now_millis();

        let make_messages = || -> Vec<FetchedMessage> {
            (1..=50u32)
                .map(|i| {
                    let stream_idx = ((i - 1) % 5) + 1;
                    fetched(
                        100 + i,
                        &format!("Stream {stream_idx} alert #{i}"),
                        now + i64::from(i) * 100,
                        Some(&format!("<stream-{stream_idx}.example.test>")),
                    )
                })
                .collect()
        };

        store_seq
            .insert_messages("acc-1", inbox_seq, &make_messages())
            .unwrap();
        let taken_seq = store_seq.take_new_mail("acc-1").unwrap();
        assert_eq!(taken_seq.len(), 50);

        store_bat
            .insert_messages("acc-1", inbox_bat, &make_messages())
            .unwrap();
        let taken_bat = store_bat.take_new_mail("acc-1").unwrap();
        assert_eq!(taken_bat.len(), 50);

        // Baseline: sequential per-message read + per-message WAL write (50 reads + 50 writes).
        let seq_start = std::time::Instant::now();
        for (idx, msg) in taken_seq.iter().enumerate() {
            let stream_key = msg.stream_key.as_deref().unwrap();
            let existing = store_seq
                .stream_notification_states(&[StreamStateKey {
                    account_id: "acc-1".into(),
                    stream_key: stream_key.into(),
                }])
                .unwrap()
                .into_iter()
                .next();
            let mut subjects = existing
                .as_ref()
                .map(|s| s.recent_subjects.clone())
                .unwrap_or_default();
            subjects.insert(0, msg.email.subject.clone().unwrap_or_default());
            subjects.truncate(MAX_RECENT_SUBJECTS);
            let mut email_ids = existing
                .as_ref()
                .map(|s| s.burst_email_ids.clone())
                .unwrap_or_default();
            email_ids.push(msg.email.id);
            let updated = StreamNotificationState {
                account_id: "acc-1".into(),
                stream_key: stream_key.into(),
                window_started_at: existing.as_ref().map_or(now, |s| s.window_started_at),
                last_alerted_at: now,
                burst_count: existing.as_ref().map_or(1, |s| s.burst_count + 1),
                summary_notification_id: 210_000 + (idx % 5) as i32,
                recent_subjects: subjects,
                burst_email_ids: email_ids,
            };
            store_seq
                .persist_notification_routing_batch(&[updated], &[])
                .unwrap();
        }
        let seq_elapsed = seq_start.elapsed();

        // Batched: 1 deduplicated batch read + in-memory fold + 1 atomic WAL write.
        let bat_start = std::time::Instant::now();
        let keys: Vec<StreamStateKey> = taken_bat
            .iter()
            .map(|msg| StreamStateKey {
                account_id: "acc-1".into(),
                stream_key: msg.stream_key.clone().unwrap(),
            })
            .collect();
        let mut states_by_key: std::collections::HashMap<String, StreamNotificationState> =
            store_bat
                .stream_notification_states(&keys)
                .unwrap()
                .into_iter()
                .map(|s| (s.stream_key.clone(), s))
                .collect();
        for (idx, msg) in taken_bat.iter().enumerate() {
            let stream_key = msg.stream_key.as_deref().unwrap();
            let existing = states_by_key.get(stream_key);
            let mut subjects = existing
                .map(|s| s.recent_subjects.clone())
                .unwrap_or_default();
            subjects.insert(0, msg.email.subject.clone().unwrap_or_default());
            subjects.truncate(MAX_RECENT_SUBJECTS);
            let mut email_ids = existing
                .map(|s| s.burst_email_ids.clone())
                .unwrap_or_default();
            email_ids.push(msg.email.id);
            let updated = StreamNotificationState {
                account_id: "acc-1".into(),
                stream_key: stream_key.into(),
                window_started_at: existing.map_or(now, |s| s.window_started_at),
                last_alerted_at: now,
                burst_count: existing.map_or(1, |s| s.burst_count + 1),
                summary_notification_id: 210_000 + (idx % 5) as i32,
                recent_subjects: subjects,
                burst_email_ids: email_ids,
            };
            states_by_key.insert(stream_key.to_owned(), updated);
        }
        let folded: Vec<StreamNotificationState> = states_by_key.into_values().collect();
        store_bat
            .persist_notification_routing_batch(&folded, &[])
            .unwrap();
        let bat_elapsed = bat_start.elapsed();

        eprintln!(
            "[BENCH 50 msgs / 5 streams] sequential (50 reads + 50 WAL writes): {:?} | batched (1 read + 1 WAL write): {:?}",
            seq_elapsed, bat_elapsed
        );

        // Verify identical final persisted state across all 5 streams.
        for stream_idx in 1..=5 {
            let key = StreamStateKey {
                account_id: "acc-1".into(),
                stream_key: format!("list:stream-{stream_idx}.example.test"),
            };
            let s_seq = store_seq
                .stream_notification_states(std::slice::from_ref(&key))
                .unwrap()
                .into_iter()
                .next()
                .unwrap();
            let s_bat = store_bat
                .stream_notification_states(&[key])
                .unwrap()
                .into_iter()
                .next()
                .unwrap();
            assert_eq!(s_seq.burst_count, 10);
            assert_eq!(s_bat.burst_count, 10);
            assert_eq!(s_seq.recent_subjects, s_bat.recent_subjects);
            assert_eq!(s_seq.burst_email_ids.len(), 10);
            assert_eq!(s_bat.burst_email_ids.len(), 10);
        }
    }
}
