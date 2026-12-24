use std::collections::{HashMap, HashSet};

use mail_model::{
    BurstStreamSummary, DEFAULT_BURST_THRESHOLD, DEFAULT_BURST_WINDOW_MINUTES,
    MAX_BURST_WINDOW_MINUTES, MIN_BURST_WINDOW_MINUTES, Result, is_burst_bypass_subject_or_preview,
    now_millis,
};
use rusqlite::params;

use crate::{StorageResult, Store};

impl Store {
    /// Detects active temporal bursts within a sliding window for a single `(account_id, mailbox_id)`.
    ///
    /// - `window_minutes` defaults to 20 and is clamped to `[15, 30]`.
    /// - `min_threads` defaults to 3 distinct threads per `stream_key`.
    /// - Never mutates threads, mailboxes, or email rows.
    /// - Enforces strict bypass exclusions for Primary, OTP/verification codes, time-sensitive
    ///   security alerts, calendar invites, answered threads, and flagged threads.
    pub fn list_active_bursts(
        &self,
        account_id: &str,
        mailbox_id: i64,
        window_minutes: Option<u32>,
        min_threads: Option<u32>,
        now_ms: Option<i64>,
    ) -> Result<Vec<BurstStreamSummary>> {
        let clamped_minutes = window_minutes
            .unwrap_or(DEFAULT_BURST_WINDOW_MINUTES)
            .clamp(MIN_BURST_WINDOW_MINUTES, MAX_BURST_WINDOW_MINUTES);
        let threshold = min_threads.unwrap_or(DEFAULT_BURST_THRESHOLD).max(1) as usize;
        let now = now_ms.unwrap_or_else(now_millis);
        let window_start = now.saturating_sub(i64::from(clamped_minutes) * 60_000);

        let connection = self.read();

        // Fetch candidate emails in the sliding window scoped strictly to (account_id, mailbox_id),
        // excluding any thread that contains a Primary, persisted bypass signal, answered, flagged,
        // or calendar email.
        let mut statement = connection
            .prepare_cached(
                "SELECT e.stream_key, e.list_id, e.thread_id, e.received_at, e.subject, e.preview
                 FROM email e
                 JOIN email_mailbox em ON em.email_id = e.id
                 JOIN mailbox m ON m.id = em.mailbox_id
                 JOIN mailbox_thread mt ON mt.mailbox_id = em.mailbox_id AND mt.thread_id = e.thread_id
                 LEFT JOIN email_body eb ON eb.email_id = e.id
                 WHERE e.account_id = ?1
                   AND m.account_id = ?1
                   AND em.mailbox_id = ?2
                   AND e.stream_key IS NOT NULL
                   AND e.received_at >= ?3
                   AND e.received_at <= ?4
                   AND COALESCE(e.category, 0) != 0
                   AND COALESCE(mt.category, 0) != 0
                   AND COALESCE(mt.bypass_signals, 0) = 0
                   AND mt.is_flagged = 0
                   AND COALESCE(em.is_flagged, e.is_flagged) = 0
                   AND COALESCE(em.is_answered, e.is_answered) = 0
                   AND e.has_calendar = 0
                   AND eb.calendar IS NULL
                   AND lower(COALESCE(eb.attachments_json, '')) NOT LIKE '%text/calendar%'
                   AND NOT EXISTS (
                     SELECT 1
                     FROM email te
                     JOIN email_mailbox tem ON tem.email_id = te.id
                     LEFT JOIN email_body teb ON teb.email_id = te.id
                     WHERE te.thread_id = e.thread_id
                       AND tem.mailbox_id = em.mailbox_id
                       AND (
                         COALESCE(te.category, 0) = 0
                         OR COALESCE(tem.is_answered, te.is_answered) != 0
                         OR COALESCE(tem.is_flagged, te.is_flagged) != 0
                         OR te.has_calendar != 0
                         OR teb.calendar IS NOT NULL
                         OR lower(COALESCE(teb.attachments_json, '')) LIKE '%text/calendar%'
                       )
                   )
                 ORDER BY e.received_at DESC, e.id DESC",
            )
            .storage()?;

        struct CandidateRow {
            stream_key: String,
            list_id: Option<String>,
            thread_id: i64,
            received_at: i64,
            subject: Option<String>,
            preview: Option<String>,
        }

        let rows: Vec<CandidateRow> = statement
            .query_map(params![account_id, mailbox_id, window_start, now], |row| {
                Ok(CandidateRow {
                    stream_key: row.get(0)?,
                    list_id: row.get(1)?,
                    thread_id: row.get(2)?,
                    received_at: row.get(3)?,
                    subject: row.get(4)?,
                    preview: row.get(5)?,
                })
            })
            .storage()?
            .collect::<rusqlite::Result<_>>()
            .storage()?;

        if rows.is_empty() {
            return Ok(Vec::new());
        }

        // Also check ALL subjects and previews in any candidate thread (in this mailbox) so a
        // thread containing an OTP or time-sensitive security alert is completely excluded.
        let candidate_threads: HashSet<i64> = rows.iter().map(|row| row.thread_id).collect();
        let mut bypassed_threads: HashSet<i64> = HashSet::new();
        for row in &rows {
            if is_burst_bypass_subject_or_preview(row.subject.as_deref(), row.preview.as_deref()) {
                bypassed_threads.insert(row.thread_id);
            }
        }
        let mut thread_subject_stmt = connection
            .prepare_cached(
                "SELECT e.subject, e.preview
                 FROM email e
                 JOIN email_mailbox em ON em.email_id = e.id
                 WHERE e.thread_id = ?1 AND em.mailbox_id = ?2",
            )
            .storage()?;
        for &thread_id in &candidate_threads {
            if bypassed_threads.contains(&thread_id) {
                continue;
            }
            let messages = thread_subject_stmt
                .query_map(params![thread_id, mailbox_id], |row| {
                    Ok((
                        row.get::<_, Option<String>>(0)?,
                        row.get::<_, Option<String>>(1)?,
                    ))
                })
                .storage()?;
            for message in messages {
                let (subject, preview) = message.storage()?;
                if is_burst_bypass_subject_or_preview(subject.as_deref(), preview.as_deref()) {
                    bypassed_threads.insert(thread_id);
                    break;
                }
            }
        }

        struct StreamAccumulator {
            list_id: Option<String>,
            threads: HashMap<i64, i64>,
            message_count: u32,
            latest_received_at: i64,
        }

        let mut grouped: HashMap<String, StreamAccumulator> = HashMap::new();
        for row in rows {
            if bypassed_threads.contains(&row.thread_id) {
                continue;
            }
            let entry = grouped
                .entry(row.stream_key)
                .or_insert_with(|| StreamAccumulator {
                    list_id: row.list_id.clone(),
                    threads: HashMap::new(),
                    message_count: 0,
                    latest_received_at: row.received_at,
                });
            if entry.list_id.is_none() {
                entry.list_id = row.list_id;
            }
            entry.message_count += 1;
            if row.received_at > entry.latest_received_at {
                entry.latest_received_at = row.received_at;
            }
            entry
                .threads
                .entry(row.thread_id)
                .and_modify(|latest| {
                    if row.received_at > *latest {
                        *latest = row.received_at;
                    }
                })
                .or_insert(row.received_at);
        }

        let mut bursts: Vec<BurstStreamSummary> = grouped
            .into_iter()
            .filter(|(_, acc)| acc.threads.len() >= threshold)
            .map(|(stream_key, acc)| {
                let mut ordered_threads: Vec<(i64, i64)> = acc.threads.into_iter().collect();
                ordered_threads.sort_by(|a, b| b.1.cmp(&a.1).then_with(|| b.0.cmp(&a.0)));
                let thread_ids: Vec<i64> = ordered_threads.into_iter().map(|(id, _)| id).collect();
                let thread_count = thread_ids.len() as u32;
                BurstStreamSummary {
                    account_id: account_id.to_owned(),
                    mailbox_id,
                    stream_key,
                    list_id: acc.list_id,
                    thread_ids,
                    thread_count,
                    message_count: acc.message_count,
                    latest_received_at: acc.latest_received_at,
                    window_start_at: window_start,
                }
            })
            .collect();

        bursts.sort_by(|a, b| {
            b.latest_received_at
                .cmp(&a.latest_received_at)
                .then_with(|| a.stream_key.cmp(&b.stream_key))
        });

        Ok(bursts)
    }
}

#[cfg(test)]
#[path = "../../../tests/mail_store/bursts.rs"]
mod tests;
