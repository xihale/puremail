use std::collections::HashSet;

use mail_model::{
    Category, DigestItem, NewMessage, Result, SendingSignals, StreamNotificationState, now_millis,
};
use rusqlite::{OptionalExtension, params, params_from_iter};

use crate::{EMAIL_COLUMNS, StorageResult, Store, email_from_row, placeholders};

const MAX_RECENT_SUBJECTS: usize = 6;

impl Store {
    /// Returns all unacknowledged, still-unread inbox notifications persisted in
    /// `notification_queue`, optionally scoped to a single account.
    pub fn pending_notifications(&self, account_id: Option<&str>) -> Result<Vec<NewMessage>> {
        let connection = self.read();
        match account_id {
            Some(account_id) => {
                let mut statement = connection
                    .prepare_cached(&format!(
                        "SELECT {EMAIL_COLUMNS}, nq.mailbox_id, COALESCE(e.category, nq.category),
                                COALESCE(e.signals, 0)
                         FROM notification_queue nq
                         JOIN email e ON e.id = nq.email_id
                         JOIN email_mailbox em ON em.email_id = nq.email_id AND em.mailbox_id = nq.mailbox_id
                         WHERE nq.account_id = ?1 AND em.is_seen = 0
                         ORDER BY e.received_at, e.id"
                    ))
                    .storage()?;
                statement
                    .query_map([account_id], |row| {
                        let email = email_from_row(row, 0)?;
                        let list_id = email.list_id.clone();
                        let stream_key = email.stream_key.clone();
                        let bypass_signals = email.bypass_signals;
                        Ok(NewMessage {
                            email,
                            mailbox_id: row.get(20)?,
                            category: Category::from_code(row.get(21)?),
                            list_id,
                            stream_key,
                            bypass_signals,
                            signals: SendingSignals::from_bits(row.get(22)?),
                        })
                    })
                    .storage()?
                    .collect::<rusqlite::Result<_>>()
                    .storage()
            }
            None => {
                let mut statement = connection
                    .prepare_cached(&format!(
                        "SELECT {EMAIL_COLUMNS}, nq.mailbox_id, COALESCE(e.category, nq.category),
                                COALESCE(e.signals, 0)
                         FROM notification_queue nq
                         JOIN email e ON e.id = nq.email_id
                         JOIN email_mailbox em ON em.email_id = nq.email_id AND em.mailbox_id = nq.mailbox_id
                         WHERE em.is_seen = 0
                         ORDER BY e.received_at, e.id"
                    ))
                    .storage()?;
                statement
                    .query_map([], |row| {
                        let email = email_from_row(row, 0)?;
                        let list_id = email.list_id.clone();
                        let stream_key = email.stream_key.clone();
                        let bypass_signals = email.bypass_signals;
                        Ok(NewMessage {
                            email,
                            mailbox_id: row.get(20)?,
                            category: Category::from_code(row.get(21)?),
                            list_id,
                            stream_key,
                            bypass_signals,
                            signals: SendingSignals::from_bits(row.get(22)?),
                        })
                    })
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

    pub fn stream_notification_state(
        &self,
        account_id: &str,
        stream_key: &str,
    ) -> Result<Option<StreamNotificationState>> {
        self.read()
            .prepare_cached(
                "SELECT account_id, stream_key, window_started_at,
                        last_alerted_at, burst_count, summary_notification_id,
                        recent_subjects_json, burst_email_ids_json
                 FROM stream_notification_state
                 WHERE account_id = ?1 AND stream_key = ?2",
            )
            .storage()?
            .query_row(params![account_id, stream_key], |row| {
                let recent_subjects_json: String = row.get(6)?;
                let burst_email_ids_json: String = row.get(7)?;
                Ok(StreamNotificationState {
                    account_id: row.get(0)?,
                    stream_key: row.get(1)?,
                    window_started_at: row.get(2)?,
                    last_alerted_at: row.get(3)?,
                    burst_count: row.get::<_, i64>(4)?.max(0) as u32,
                    summary_notification_id: row.get(5)?,
                    recent_subjects: serde_json::from_str(&recent_subjects_json)
                        .unwrap_or_default(),
                    burst_email_ids: serde_json::from_str(&burst_email_ids_json)
                        .unwrap_or_default(),
                })
            })
            .optional()
            .storage()
    }

    pub fn upsert_stream_notification_state(&self, state: &StreamNotificationState) -> Result<()> {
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

        self.write(|transaction| {
            transaction
                .prepare_cached(
                    "INSERT INTO stream_notification_state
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
                       burst_email_ids_json = excluded.burst_email_ids_json",
                )
                .storage()?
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

        self.write(|transaction| {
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

            let mut stale_ids = Vec::new();
            let mut seen_summary_ids = HashSet::new();

            for (account_id, stream_key, summary_notification_id, burst_ids) in candidates {
                if !burst_ids.iter().any(|id| handled_set.contains(id)) {
                    continue;
                }
                let remaining: Vec<i64> = burst_ids
                    .into_iter()
                    .filter(|id| !handled_set.contains(id))
                    .collect();

                let still_unread: Vec<i64> = if remaining.is_empty() {
                    Vec::new()
                } else {
                    let mut stmt = transaction
                        .prepare(&format!(
                            "SELECT DISTINCT e.id FROM email e
                             JOIN email_mailbox em ON em.email_id = e.id
                             JOIN mailbox m ON m.id = em.mailbox_id
                             WHERE m.role = 'inbox' AND em.is_seen = 0 AND e.id IN ({})
                             ORDER BY e.id",
                            placeholders(remaining.len())
                        ))
                        .storage()?;
                    stmt.query_map(params_from_iter(&remaining), |row| row.get(0))
                        .storage()?
                        .collect::<rusqlite::Result<_>>()
                        .storage()?
                };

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

    #[allow(clippy::too_many_arguments)]
    pub fn enqueue_digest_item(
        &self,
        account_id: &str,
        email_id: i64,
        stream_key: &str,
        thread_id: i64,
        mailbox_id: i64,
        category: Category,
        scheduled_for: i64,
    ) -> Result<()> {
        let enqueued_at = now_millis();
        self.write(|transaction| {
            transaction
                .prepare_cached(
                    "INSERT INTO digest_queue
                       (account_id, email_id, stream_key, thread_id, mailbox_id,
                        category, enqueued_at, scheduled_for, delivered_at)
                     VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, NULL)
                     ON CONFLICT(account_id, email_id) DO UPDATE SET
                       stream_key = excluded.stream_key,
                       scheduled_for = CASE
                         WHEN digest_queue.delivered_at IS NULL THEN min(digest_queue.scheduled_for, excluded.scheduled_for)
                         ELSE digest_queue.scheduled_for
                       END",
                )
                .storage()?
                .execute(params![
                    account_id,
                    email_id,
                    stream_key,
                    thread_id,
                    mailbox_id,
                    category.code(),
                    enqueued_at,
                    scheduled_for,
                ])
                .storage()?;
            Ok(())
        })
    }

    /// Atomically returns all undelivered, still-unread due digest items (`scheduled_for <= now_ms`)
    /// and marks all due rows as delivered at `now_ms`.
    pub fn drain_due_digest_items(&self, now_ms: i64) -> Result<Vec<DigestItem>> {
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
                        let email = email_from_row(row, 0)?;
                        let list_id = email.list_id.clone();
                        let stream_key = email.stream_key.clone();
                        let bypass_signals = email.bypass_signals;
                        Ok(DigestItem {
                            message: NewMessage {
                                email,
                                mailbox_id: row.get(20)?,
                                category: Category::from_code(row.get(21)?),
                                list_id,
                                stream_key,
                                bypass_signals,
                                signals: SendingSignals::from_bits(row.get(22)?),
                            },
                            stream_key: row.get(23)?,
                            enqueued_at: row.get(24)?,
                            scheduled_for: row.get(25)?,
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

            Ok(items)
        })
    }
}

#[cfg(test)]
mod tests {
    use std::path::PathBuf;

    use mail_model::{
        Address, Category, DeliveryMode, FetchedMessage, Flags, MailboxRole, ParsedHeaders,
        RemoteMailbox, SendingSignals, StreamNotificationState, StreamScopeKind, now_millis,
    };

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
            .enqueue_digest_item(
                "acc-1",
                taken[0].email.id,
                "sender:notify@alerts.example.test|updates|auto",
                taken[0].email.thread_id,
                inbox_id,
                Category::Updates,
                1_000,
            )
            .unwrap();
        store
            .enqueue_digest_item(
                "acc-1",
                taken[1].email.id,
                "sender:notify@alerts.example.test|updates|auto",
                taken[1].email.thread_id,
                inbox_id,
                Category::Updates,
                5_000,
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
        store
            .upsert_stream_notification_state(&StreamNotificationState {
                account_id: "acc-1".into(),
                stream_key: stream_key.into(),
                window_started_at: now,
                last_alerted_at: now,
                burst_count: 3,
                summary_notification_id: 42_001,
                recent_subjects: vec!["Delete email".into()],
                burst_email_ids: vec![taken[0].email.id],
            })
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
        for msg in &taken {
            store
                .enqueue_digest_item(
                    "acc-1",
                    msg.email.id,
                    stream_key,
                    msg.email.thread_id,
                    inbox_id,
                    msg.category,
                    1_000,
                )
                .unwrap();
        }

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
                .stream_notification_state("acc-1", stream_key)
                .unwrap()
                .is_none()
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
            .upsert_stream_notification_state(&StreamNotificationState {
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
            })
            .unwrap();

        // Simulate process death & reopen.
        drop(store);
        let reopened = Store::open(&dir.join("mail.db")).unwrap();
        let loaded = reopened
            .stream_notification_state("acc-1", stream_key)
            .unwrap()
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
            .upsert_stream_notification_state(&StreamNotificationState {
                account_id: "acc-1".into(),
                stream_key: stream_key.into(),
                window_started_at: now + 3_600_000,
                last_alerted_at: now + 3_600_000,
                burst_count: 1,
                summary_notification_id: 205_001,
                recent_subjects: vec!["Fresh window #1".into()],
                burst_email_ids: vec![201],
            })
            .unwrap();

        let after_reset = reopened
            .stream_notification_state("acc-1", stream_key)
            .unwrap()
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
            let pre_0038_count = crate::MIGRATIONS.len() - 1;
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
            .stream_notification_state("acc-legacy", "list:alerts.example.test")
            .unwrap()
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
            .upsert_stream_notification_state(&StreamNotificationState {
                account_id: "acc-1".into(),
                stream_key: "list:ops.example.test".into(),
                window_started_at: now,
                last_alerted_at: now,
                burst_count: 2,
                summary_notification_id: 210_042,
                recent_subjects: vec!["Burst #2".into(), "Burst #1".into()],
                burst_email_ids: vec![id1, id2],
            })
            .unwrap();

        // Handling only the first email leaves the second unread in inbox -> do NOT cancel card.
        store
            .set_keywords(&[id1], &[mail_model::Keyword::Seen], &[])
            .unwrap();
        let stale_after_first = store.resolve_stale_stream_summary_ids(&[id1]).unwrap();
        assert!(stale_after_first.is_empty());
        let state_after_first = store
            .stream_notification_state("acc-1", "list:ops.example.test")
            .unwrap()
            .unwrap();
        assert_eq!(state_after_first.burst_email_ids, vec![id2]);

        // Handling the second email clears the burst window -> cancel card 210_042.
        store
            .set_keywords(&[id2], &[mail_model::Keyword::Seen], &[])
            .unwrap();
        let stale_after_second = store.resolve_stale_stream_summary_ids(&[id2]).unwrap();
        assert_eq!(stale_after_second, vec![210_042]);
        let state_after_second = store
            .stream_notification_state("acc-1", "list:ops.example.test")
            .unwrap()
            .unwrap();
        assert!(state_after_second.burst_email_ids.is_empty());
        assert!(state_after_second.recent_subjects.is_empty());
        assert_eq!(state_after_second.burst_count, 0);
    }
}
