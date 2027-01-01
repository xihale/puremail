use std::collections::HashSet;

use mail_model::{DueReminder, ReminderKind, Result};
use rusqlite::{Connection, OptionalExtension, Transaction, params, params_from_iter};

use crate::emails::{mailboxes_of, thread_ids_of};
use crate::threads::refresh_threads;
use crate::{StorageResult, Store, placeholders};

/// Surfaced email IDs, due reminders, newly snoozed email IDs, and affected mailbox IDs.
type SurfacedReminders = (Vec<i64>, Vec<DueReminder>, Vec<i64>, Vec<i64>);

pub(crate) const HAS_DUE_REMINDER_SQL: &str =
    "SELECT EXISTS(SELECT 1 FROM reminder WHERE surfaced_at IS NULL AND remind_at <= ?1)";

pub(crate) fn normalize_message_id(message_id: &str) -> String {
    message_id
        .trim()
        .trim_start_matches('<')
        .trim_end_matches('>')
        .trim()
        .to_owned()
}

fn now_millis() -> i64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|duration| duration.as_millis() as i64)
        .unwrap_or(0)
}

fn thread_email_ids(transaction: &Transaction, thread_ids: &HashSet<i64>) -> Result<Vec<i64>> {
    let mut statement = transaction
        .prepare_cached("SELECT id FROM email WHERE thread_id = ?1")
        .storage()?;
    let mut email_ids = Vec::new();
    for thread_id in thread_ids {
        email_ids.extend(
            statement
                .query_map([thread_id], |row| row.get::<_, i64>(0))
                .storage()?
                .collect::<rusqlite::Result<Vec<_>>>()
                .storage()?,
        );
    }
    Ok(email_ids)
}

fn thread_mailbox_ids(transaction: &Transaction, thread_ids: &HashSet<i64>) -> Result<Vec<i64>> {
    let mut statement = transaction
        .prepare_cached("SELECT DISTINCT mailbox_id FROM mailbox_thread WHERE thread_id = ?1")
        .storage()?;
    let mut mailboxes = HashSet::new();
    for thread_id in thread_ids {
        for mailbox_id in statement
            .query_map([thread_id], |row| row.get::<_, i64>(0))
            .storage()?
            .collect::<rusqlite::Result<Vec<_>>>()
            .storage()?
        {
            mailboxes.insert(mailbox_id);
        }
    }
    let mut result: Vec<i64> = mailboxes.into_iter().collect();
    result.sort_unstable();
    Ok(result)
}

const REMINDER_SYNC_CHUNK_SIZE: usize = 500;

pub(crate) fn sync_email_mailbox_reminder_state(
    transaction: &Transaction,
    email_ids: &[i64],
) -> Result<()> {
    if email_ids.is_empty() {
        return Ok(());
    }
    for chunk in email_ids.chunks(REMINDER_SYNC_CHUNK_SIZE) {
        let id_list = placeholders(chunk.len());
        transaction
            .prepare(&format!(
                "UPDATE email_mailbox
                 SET
                   is_snoozed = COALESCE(
                     (SELECT CASE WHEN r.surfaced_at IS NULL THEN 1 ELSE 0 END
                      FROM reminder r
                      WHERE r.email_id = email_mailbox.email_id),
                     0
                   ),
                   effective_ts = max(
                     (SELECT e.received_at FROM email e WHERE e.id = email_mailbox.email_id),
                     COALESCE(
                       (SELECT CASE WHEN r.surfaced_at IS NOT NULL THEN r.remind_at END
                        FROM reminder r
                        WHERE r.email_id = email_mailbox.email_id),
                       0
                     )
                   )
                 WHERE email_id IN ({id_list})"
            ))
            .storage()?
            .execute(params_from_iter(chunk))
            .storage()?;
    }
    Ok(())
}

fn remove_thread_reminders(transaction: &Transaction, thread_id: i64) -> Result<Vec<i64>> {
    transaction
        .prepare_cached(
            "DELETE FROM reminder WHERE email_id IN (SELECT id FROM email WHERE thread_id = ?1)
             RETURNING email_id",
        )
        .storage()?
        .query_map([thread_id], |row| row.get(0))
        .storage()?
        .collect::<rusqlite::Result<_>>()
        .storage()
}

fn has_newer_non_self_reply(
    transaction: &Transaction,
    thread_id: i64,
    email_id: i64,
    account_email: &str,
) -> Result<bool> {
    let sent_received_at: i64 = transaction
        .prepare_cached("SELECT received_at FROM email WHERE id = ?1")
        .storage()?
        .query_row([email_id], |row| row.get(0))
        .storage()?;
    let mut statement = transaction
        .prepare_cached(
            "SELECT from_json FROM email
             WHERE thread_id = ?1
               AND id != ?2
               AND (received_at > ?3 OR (received_at = ?3 AND id > ?2))
               AND EXISTS (
                 SELECT 1 FROM email_mailbox em
                 JOIN mailbox m ON m.id = em.mailbox_id
                 WHERE em.email_id = email.id
                   AND (m.role IS NULL OR m.role NOT IN ('trash', 'junk', 'drafts'))
               )",
        )
        .storage()?;
    let rows = statement
        .query_map(params![thread_id, email_id, sent_received_at], |row| {
            row.get::<_, String>(0)
        })
        .storage()?;
    for row in rows {
        let from_json = row.storage()?;
        let from = crate::addresses_from_json(&from_json);
        let is_self = from
            .iter()
            .any(|addr| addr.email.trim().eq_ignore_ascii_case(account_email.trim()));
        if !is_self {
            return Ok(true);
        }
    }
    Ok(false)
}

pub(crate) fn bind_pending_follow_up_in_tx(
    transaction: &Transaction,
    account_id: &str,
    account_email: &str,
    email_id: i64,
    thread_id: i64,
    message_id: Option<&str>,
) -> Result<bool> {
    let Some(raw_message_id) = message_id else {
        return Ok(false);
    };
    let normalized = normalize_message_id(raw_message_id);
    if normalized.is_empty() {
        return Ok(false);
    }
    let pending_remind_at: Option<i64> = transaction
        .prepare_cached(
            "DELETE FROM pending_follow_up
             WHERE account_id = ?1 AND message_id = ?2
             RETURNING remind_at",
        )
        .storage()?
        .query_row(params![account_id, normalized], |row| row.get(0))
        .optional()
        .storage()?;
    let Some(remind_at) = pending_remind_at else {
        return Ok(false);
    };
    if has_newer_non_self_reply(transaction, thread_id, email_id, account_email)? {
        return Ok(false);
    }
    let mut affected_emails = remove_thread_reminders(transaction, thread_id)?;
    transaction
        .prepare_cached(
            "INSERT INTO reminder (email_id, remind_at, kind, cancel_on_reply)
             VALUES (?1, ?2, 'follow_up', 1)",
        )
        .storage()?
        .execute(params![email_id, remind_at])
        .storage()?;
    affected_emails.push(email_id);
    sync_email_mailbox_reminder_state(transaction, &affected_emails)?;
    Ok(true)
}

fn load_unnotified_due_reminders(connection: &Connection) -> Result<Vec<DueReminder>> {
    let mut statement = connection
        .prepare_cached(
            "SELECT
               r.email_id,
               e.thread_id,
               e.account_id,
               COALESCE(
                 (SELECT mt.mailbox_id
                  FROM mailbox_thread mt
                  JOIN mailbox m ON m.id = mt.mailbox_id
                  WHERE mt.thread_id = e.thread_id
                    AND (m.role IS NULL OR m.role NOT IN ('trash', 'junk', 'drafts'))
                  ORDER BY
                    CASE m.role
                      WHEN 'inbox' THEN 0
                      WHEN 'sent' THEN 1
                      WHEN 'archive' THEN 2
                      WHEN 'all' THEN 3
                      ELSE 4
                    END,
                    mt.mailbox_id ASC
                  LIMIT 1),
                 (SELECT em.mailbox_id
                  FROM email_mailbox em
                  JOIN mailbox m ON m.id = em.mailbox_id
                  WHERE em.email_id = e.id
                    AND (m.role IS NULL OR m.role NOT IN ('trash', 'junk', 'drafts'))
                  ORDER BY
                    CASE m.role
                      WHEN 'inbox' THEN 0
                      WHEN 'sent' THEN 1
                      WHEN 'archive' THEN 2
                      WHEN 'all' THEN 3
                      ELSE 4
                    END,
                    em.mailbox_id ASC
                  LIMIT 1),
                 (SELECT em.mailbox_id
                  FROM email_mailbox em
                  WHERE em.email_id = e.id
                  ORDER BY em.mailbox_id ASC
                  LIMIT 1),
                 0
               ) AS mailbox_id,
               r.kind,
               e.from_json,
               e.subject,
               e.preview,
               r.remind_at
             FROM reminder r
             JOIN email e ON e.id = r.email_id
             WHERE r.surfaced_at IS NOT NULL
               AND r.notified_at IS NULL
             ORDER BY r.remind_at ASC, r.email_id ASC",
        )
        .storage()?;
    statement
        .query_map([], |row| {
            let kind_str: String = row.get(4)?;
            let from_json: String = row.get(5)?;
            let from = crate::addresses_from_json(&from_json);
            let sender = from.first().and_then(|addr| {
                addr.name
                    .as_deref()
                    .map(str::trim)
                    .filter(|name| !name.is_empty())
                    .map(str::to_owned)
                    .or_else(|| {
                        let email = addr.email.trim();
                        (!email.is_empty()).then(|| email.to_owned())
                    })
            });
            Ok(DueReminder {
                email_id: row.get(0)?,
                thread_id: row.get(1)?,
                account_id: row.get(2)?,
                mailbox_id: row.get(3)?,
                kind: ReminderKind::parse(&kind_str).unwrap_or(ReminderKind::Snooze),
                sender,
                subject: row.get(6)?,
                snippet: row.get(7)?,
                remind_at: row.get(8)?,
            })
        })
        .storage()?
        .collect::<rusqlite::Result<_>>()
        .storage()
}

impl Store {
    pub fn set_reminder(&self, email_id: i64, remind_at: i64) -> Result<Vec<i64>> {
        self.set_reminder_with_kind(email_id, remind_at, ReminderKind::Snooze)
    }

    pub fn set_reminder_with_kind(
        &self,
        email_id: i64,
        remind_at: i64,
        kind: ReminderKind,
    ) -> Result<Vec<i64>> {
        let cancel_on_reply = kind == ReminderKind::FollowUp;
        self.write(|transaction| {
            let threads = thread_ids_of(transaction, &[email_id])?;
            let mut affected_emails = Vec::new();
            for thread_id in &threads {
                affected_emails.extend(remove_thread_reminders(transaction, *thread_id)?);
            }
            transaction
                .execute(
                    "INSERT INTO reminder (email_id, remind_at, kind, cancel_on_reply)
                     VALUES (?1, ?2, ?3, ?4)",
                    params![
                        email_id,
                        remind_at,
                        kind.as_str(),
                        i64::from(cancel_on_reply)
                    ],
                )
                .storage()?;
            affected_emails.push(email_id);
            sync_email_mailbox_reminder_state(transaction, &affected_emails)?;
            refresh_threads(transaction, &threads)?;
            mailboxes_of(transaction, &thread_email_ids(transaction, &threads)?)
        })
    }

    pub fn register_pending_follow_up(
        &self,
        account_id: &str,
        message_id: &str,
        remind_at: i64,
    ) -> Result<Vec<i64>> {
        let normalized = normalize_message_id(message_id);
        if normalized.is_empty() {
            return Ok(Vec::new());
        }
        self.write(|transaction| {
            let existing: Option<(i64, i64)> = transaction
                .prepare_cached(
                    "SELECT id, thread_id FROM email
                     WHERE account_id = ?1
                       AND (message_id = ?2 OR message_id = ?3)
                     LIMIT 1",
                )
                .storage()?
                .query_row(
                    params![account_id, normalized, format!("<{normalized}>")],
                    |row| Ok((row.get(0)?, row.get(1)?)),
                )
                .optional()
                .storage()?;
            if let Some((email_id, thread_id)) = existing {
                let account_email: String = transaction
                    .query_row(
                        "SELECT email FROM account WHERE id = ?1",
                        [account_id],
                        |row| row.get(0),
                    )
                    .storage()?;
                if has_newer_non_self_reply(transaction, thread_id, email_id, &account_email)? {
                    return Ok(Vec::new());
                }
                let mut affected_emails = remove_thread_reminders(transaction, thread_id)?;
                transaction
                    .execute(
                        "INSERT INTO reminder (email_id, remind_at, kind, cancel_on_reply)
                         VALUES (?1, ?2, 'follow_up', 1)",
                        params![email_id, remind_at],
                    )
                    .storage()?;
                affected_emails.push(email_id);
                sync_email_mailbox_reminder_state(transaction, &affected_emails)?;
                let threads = HashSet::from([thread_id]);
                refresh_threads(transaction, &threads)?;
                return thread_mailbox_ids(transaction, &threads);
            }
            transaction
                .prepare_cached(
                    "INSERT INTO pending_follow_up (account_id, message_id, remind_at, created_at)
                     VALUES (?1, ?2, ?3, ?4)
                     ON CONFLICT (account_id, message_id) DO UPDATE SET
                       remind_at = excluded.remind_at,
                       created_at = excluded.created_at",
                )
                .storage()?
                .execute(params![account_id, normalized, remind_at, now_millis()])
                .storage()?;
            Ok(Vec::new())
        })
    }

    pub fn clear_thread_reminders(&self, thread_id: i64) -> Result<(Vec<i64>, Vec<i64>)> {
        self.write(|transaction| {
            let threads = HashSet::from([thread_id]);
            let mut mailboxes: HashSet<i64> = thread_mailbox_ids(transaction, &threads)?
                .into_iter()
                .collect();
            let email_ids = remove_thread_reminders(transaction, thread_id)?;
            sync_email_mailbox_reminder_state(transaction, &email_ids)?;
            refresh_threads(transaction, &threads)?;
            mailboxes.extend(mailboxes_of(
                transaction,
                &thread_email_ids(transaction, &threads)?,
            )?);
            let mut sorted: Vec<i64> = mailboxes.into_iter().collect();
            sorted.sort_unstable();
            Ok((email_ids, sorted))
        })
    }

    pub fn surface_due_reminders(&self, now: i64) -> Result<(Vec<i64>, Vec<i64>)> {
        let (all_email_ids, _, mailboxes) = self.surface_due_reminders_split(now)?;
        Ok((all_email_ids, mailboxes))
    }

    pub fn surface_due_reminders_split(&self, now: i64) -> Result<(Vec<i64>, Vec<i64>, Vec<i64>)> {
        let (newly_surfaced_ids, _, snooze_email_ids, mailboxes) =
            self.surface_due_reminders_internal(now, false)?;
        Ok((newly_surfaced_ids, snooze_email_ids, mailboxes))
    }

    /// Surfaces any pending reminders whose `remind_at <= now` (marking `surfaced_at` once),
    /// refreshes affected thread projections, and returns all surfaced reminders whose
    /// notification has not yet been acknowledged (`notified_at IS NULL`), along with the
    /// newly surfaced snooze email IDs (which should be marked unread) and changed mailbox IDs.
    pub fn surface_due_reminders_with_details(
        &self,
        now: i64,
    ) -> Result<(Vec<DueReminder>, Vec<i64>, Vec<i64>)> {
        let (_, due_reminders, snooze_email_ids, mailboxes) =
            self.surface_due_reminders_internal(now, true)?;
        Ok((due_reminders, snooze_email_ids, mailboxes))
    }

    fn surface_due_reminders_internal(
        &self,
        now: i64,
        include_details: bool,
    ) -> Result<SurfacedReminders> {
        // Fast read-first guard: check the covering `reminder_pending` index on a WAL reader
        // and avoid acquiring the exclusive SQLite write lock when no reminders are due.
        let fast_path_result = {
            let connection = self.read();
            let has_due: bool = connection
                .prepare_cached(HAS_DUE_REMINDER_SQL)
                .storage()?
                .query_row([now], |row| row.get(0))
                .storage()?;
            if !has_due {
                let due_reminders = if include_details {
                    load_unnotified_due_reminders(&connection)?
                } else {
                    Vec::new()
                };
                Some((Vec::new(), due_reminders, Vec::new(), Vec::new()))
            } else {
                None
            }
        };
        if let Some(result) = fast_path_result {
            return Ok(result);
        }

        self.write(|transaction| {
            let surfaced: Vec<(i64, String)> = transaction
                .prepare_cached(
                    "UPDATE reminder SET surfaced_at = ?1 WHERE surfaced_at IS NULL AND remind_at <= ?1
                     RETURNING email_id, kind",
                )
                .storage()?
                .query_map([now], |row| Ok((row.get(0)?, row.get(1)?)))
                .storage()?
                .collect::<rusqlite::Result<_>>()
                .storage()?;

            let (email_ids, snooze_email_ids, sorted_mailboxes) = if surfaced.is_empty() {
                (Vec::new(), Vec::new(), Vec::new())
            } else {
                let email_ids: Vec<i64> = surfaced.iter().map(|(id, _)| *id).collect();
                let snooze_email_ids: Vec<i64> = surfaced
                    .iter()
                    .filter(|(_, kind)| kind != ReminderKind::FollowUp.as_str())
                    .map(|(id, _)| *id)
                    .collect();
                sync_email_mailbox_reminder_state(transaction, &email_ids)?;
                let threads = thread_ids_of(transaction, &email_ids)?;
                refresh_threads(transaction, &threads)?;
                let mut mailboxes: HashSet<i64> =
                    mailboxes_of(transaction, &thread_email_ids(transaction, &threads)?)?
                        .into_iter()
                        .collect();
                mailboxes.extend(thread_mailbox_ids(transaction, &threads)?);
                let mut sorted_mailboxes: Vec<i64> = mailboxes.into_iter().collect();
                sorted_mailboxes.sort_unstable();
                (email_ids, snooze_email_ids, sorted_mailboxes)
            };

            let due_reminders = if include_details {
                load_unnotified_due_reminders(transaction)?
            } else {
                Vec::new()
            };
            Ok((email_ids, due_reminders, snooze_email_ids, sorted_mailboxes))
        })
    }

    pub fn acknowledge_reminder_notifications(&self, email_ids: &[i64], now: i64) -> Result<()> {
        if email_ids.is_empty() {
            return Ok(());
        }
        const CHUNK_SIZE: usize = 400;
        self.write(|transaction| {
            for chunk in email_ids.chunks(CHUNK_SIZE) {
                let sql = format!(
                    "UPDATE reminder SET notified_at = ?
                     WHERE notified_at IS NULL AND email_id IN ({})",
                    placeholders(chunk.len())
                );
                let mut statement = transaction.prepare(&sql).storage()?;
                let mut values = Vec::with_capacity(chunk.len() + 1);
                values.push(now);
                values.extend_from_slice(chunk);
                statement.execute(params_from_iter(values)).storage()?;
            }
            Ok(())
        })
    }

    pub fn next_reminder_at(&self) -> Result<Option<i64>> {
        let connection = self.read();
        connection
            .query_row(
                "SELECT MIN(remind_at) FROM (
                   SELECT MIN(remind_at) AS remind_at FROM reminder WHERE surfaced_at IS NULL
                   UNION ALL
                   SELECT MIN(remind_at) AS remind_at FROM pending_follow_up
                 ) WHERE remind_at IS NOT NULL",
                [],
                |row| row.get(0),
            )
            .optional()
            .storage()
            .map(Option::flatten)
    }

    pub fn thread_reminder(&self, mailbox_id: i64, thread_id: i64) -> Result<(Option<i64>, bool)> {
        let (remind_at, reminded, _) = self.thread_reminder_with_kind(mailbox_id, thread_id)?;
        Ok((remind_at, reminded))
    }

    pub fn thread_reminder_with_kind(
        &self,
        mailbox_id: i64,
        thread_id: i64,
    ) -> Result<(Option<i64>, bool, Option<ReminderKind>)> {
        let connection = self.read();
        Ok(connection
            .query_row(
                "SELECT remind_at, reminded, reminder_kind
                 FROM mailbox_thread
                 WHERE mailbox_id = ?1 AND thread_id = ?2",
                params![mailbox_id, thread_id],
                |row| {
                    let kind = row
                        .get::<_, Option<String>>(2)?
                        .as_deref()
                        .and_then(ReminderKind::parse);
                    Ok((row.get(0)?, row.get(1)?, kind))
                },
            )
            .optional()
            .storage()?
            .unwrap_or((None, false, None)))
    }

    pub fn pending_reminders(&self) -> Result<Vec<i64>> {
        let connection = self.read();
        let mut statement = connection
            .prepare_cached("SELECT email_id FROM reminder WHERE surfaced_at IS NULL")
            .storage()?;
        statement
            .query_map([], |row| row.get(0))
            .storage()?
            .collect::<rusqlite::Result<_>>()
            .storage()
    }

    pub fn pending_reminder_count(&self) -> Result<u32> {
        let connection = self.read();
        connection
            .prepare_cached("SELECT COUNT(*) FROM reminder WHERE surfaced_at IS NULL")
            .storage()?
            .query_row([], |row| row.get(0))
            .storage()
    }
}

#[cfg(test)]
#[path = "../../../tests/mail_store/reminders.rs"]
mod tests;
