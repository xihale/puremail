use std::collections::{HashMap, HashSet};
use std::time::{SystemTime, UNIX_EPOCH};

use mail_model::{
    BurstBundleConfig, BypassSignals, Category, EmailSummary, InboxListItem, InboxListPage,
    ReminderKind, Result, SendingSignals, StreamKey, ThreadAttachmentPreview, ThreadFilter,
    ThreadPage, ThreadScope, ThreadSortOrder, ThreadSummary, is_burst_bypass_subject_or_preview,
    stream_display_label, stream_unbundle_key,
};
use rusqlite::{OptionalExtension, ToSql, Transaction, params, params_from_iter};
use serde::Deserialize;

use crate::categories::THREAD_CATEGORY;
use crate::{SCOPED_EMAIL_COLUMNS, StorageResult, Store, WriteTx, email_from_row, placeholders};

const NO_MAILBOX: i64 = -1;
const MAX_THREAD_ATTACHMENT_PREVIEWS: usize = 10;
const MAX_BURST_LOOKAHEAD_ROWS: u32 = 50;
const ATTACHMENT_HYDRATION_CHUNK_SIZE: usize = 500;
const THREAD_LOOKUP_CHUNK_SIZE: usize = 500;

#[derive(Deserialize)]
struct StoredAttachmentMeta {
    #[serde(default)]
    index: Option<u32>,
    #[serde(default)]
    filename: String,
    #[serde(default)]
    mime_type: String,
    #[serde(default)]
    size: u64,
}

fn is_ignored_signature_mime(mime_type: &str) -> bool {
    let trimmed = mime_type.trim();
    trimmed.eq_ignore_ascii_case("application/pgp-signature")
        || trimmed.eq_ignore_ascii_case("application/pkcs7-signature")
        || trimmed.eq_ignore_ascii_case("application/x-pkcs7-signature")
        || trimmed.eq_ignore_ascii_case("application/pgp-encrypted")
}

fn build_burst_summary_rollup(threads: &[ThreadSummary]) -> String {
    let mut seen = HashSet::new();
    let mut parts = Vec::new();
    for thread in threads {
        let candidate = thread
            .latest
            .subject
            .as_deref()
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .or_else(|| {
                thread
                    .latest
                    .preview
                    .as_deref()
                    .map(str::trim)
                    .filter(|s| !s.is_empty())
            });
        if let Some(text) = candidate {
            let normalized = text.to_ascii_lowercase();
            if seen.insert(normalized) {
                parts.push(text);
                if parts.len() >= 3 {
                    break;
                }
            }
        }
    }
    parts.join(" · ")
}
fn now_millis() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|duration| duration.as_millis() as i64)
        .unwrap_or(0)
}

fn refresh_thread_upsert_sql(id_list: &str, now_param_idx: usize) -> String {
    format!(
        "WITH thread_messages AS (
           SELECT em.mailbox_id, e.thread_id, e.account_id, COALESCE(m.role = 'inbox', 0) AS unified,
             m.role AS mailbox_role,
             e.id, e.received_at, em.is_seen, em.is_flagged, em.is_pinned, t.is_muted, e.has_attachment, e.category,
             e.bypass_signals, em.is_answered, em.sender_sort_key, r.remind_at, r.surfaced_at, r.kind AS reminder_kind,
             ROW_NUMBER() OVER (PARTITION BY em.mailbox_id, e.thread_id ORDER BY e.received_at DESC, e.id DESC) AS rn
           FROM email e
           JOIN thread t ON t.id = e.thread_id
           JOIN email_mailbox em ON em.email_id = e.id
           JOIN mailbox m ON m.id = em.mailbox_id
           LEFT JOIN reminder r ON r.email_id = e.id
           WHERE e.thread_id IN ({id_list})
         )
         INSERT INTO mailbox_thread (mailbox_id, thread_id, account_id, unified, mailbox_role, latest_email_id,
           last_received_at, message_count, unread_count, is_flagged, is_pinned, pinned_at,
           is_muted, has_attachment, category, remind_at, reminded, reminder_kind, bypass_signals,
           sender_sort_key)
         SELECT e.mailbox_id, e.thread_id, e.account_id, e.unified, e.mailbox_role,
           MAX(CASE WHEN e.rn = 1 THEN e.id END),
           max(MAX(e.received_at), COALESCE(MAX(CASE WHEN e.surfaced_at IS NOT NULL THEN e.remind_at END), 0)),
           COUNT(*), SUM(1 - e.is_seen), SUM(e.is_flagged) > 0, SUM(e.is_pinned) > 0,
           CASE WHEN SUM(e.is_pinned) > 0 THEN ?{now_param_idx} ELSE NULL END,
           MAX(e.is_muted) > 0,
           SUM(e.has_attachment) > 0,
           {THREAD_CATEGORY},
           MIN(CASE WHEN e.surfaced_at IS NULL THEN e.remind_at END),
           MAX(CASE WHEN e.surfaced_at IS NOT NULL AND (e.reminder_kind = 'follow_up' OR e.is_seen = 0) THEN 1 ELSE 0 END),
           COALESCE(
             MAX(CASE WHEN e.surfaced_at IS NULL THEN e.reminder_kind END),
             MAX(CASE WHEN e.surfaced_at IS NOT NULL AND (e.reminder_kind = 'follow_up' OR e.is_seen = 0) THEN e.reminder_kind END)
           ),
           (CASE WHEN SUM((e.bypass_signals & 1) != 0) > 0 THEN 1 ELSE 0 END)
           | (CASE WHEN SUM((e.bypass_signals & 2) != 0) > 0 THEN 2 ELSE 0 END)
           | (CASE WHEN SUM((e.bypass_signals & 4) != 0) > 0 THEN 4 ELSE 0 END)
           | (CASE WHEN SUM((e.bypass_signals & 8) != 0) > 0 THEN 8 ELSE 0 END)
           | (CASE WHEN SUM(e.is_flagged) > 0 OR SUM(e.is_answered) > 0 THEN 16 ELSE 0 END),
           COALESCE(MAX(CASE WHEN e.rn = 1 THEN e.sender_sort_key END), '')
         FROM thread_messages e
         GROUP BY e.mailbox_id, e.thread_id
         ON CONFLICT (mailbox_id, thread_id) DO UPDATE SET
           unified = excluded.unified,
           mailbox_role = excluded.mailbox_role,
           latest_email_id = excluded.latest_email_id,
           last_received_at = excluded.last_received_at,
           message_count = excluded.message_count,
           unread_count = excluded.unread_count,
           is_flagged = excluded.is_flagged,
           is_pinned = excluded.is_pinned,
           pinned_at = CASE
             WHEN excluded.is_pinned != 0 THEN COALESCE(mailbox_thread.pinned_at, excluded.pinned_at)
             ELSE NULL
           END,
           is_muted = excluded.is_muted,
           has_attachment = excluded.has_attachment,
           category = excluded.category,
           remind_at = excluded.remind_at,
           reminded = excluded.reminded,
           reminder_kind = excluded.reminder_kind,
           bypass_signals = excluded.bypass_signals,
           sender_sort_key = excluded.sender_sort_key"
    )
}

fn project_surfaced_follow_ups_to_inbox(
    transaction: &Transaction,
    chunk: &[i64],
    id_list: &str,
) -> Result<()> {
    let surfaced: Vec<(i64, i64, i64)> = transaction
        .prepare(&format!(
            "SELECT e.thread_id, MIN(im.id), MAX(r.remind_at)
             FROM reminder r
             CROSS JOIN email e ON e.id = r.email_id
             JOIN mailbox im ON im.account_id = e.account_id AND im.role = 'inbox'
             WHERE r.kind = 'follow_up'
               AND r.surfaced_at IS NOT NULL
               AND e.thread_id IN ({id_list})
             GROUP BY e.thread_id"
        ))
        .storage()?
        .query_map(params_from_iter(chunk), |row| {
            Ok((row.get(0)?, row.get(1)?, row.get(2)?))
        })
        .storage()?
        .collect::<rusqlite::Result<_>>()
        .storage()?;
    for (thread_id, inbox_id, remind_at) in surfaced {
        let updated = transaction
            .prepare_cached(
                "UPDATE mailbox_thread
                 SET last_received_at = max(last_received_at, ?3),
                     reminded = 1,
                     reminder_kind = 'follow_up'
                 WHERE mailbox_id = ?1 AND thread_id = ?2",
            )
            .storage()?
            .execute(params![inbox_id, thread_id, remind_at])
            .storage()?;
        if updated > 0 {
            continue;
        }
        let insert_sql = format!(
            "WITH thread_emails AS (
               SELECT e.thread_id, e.account_id, e.id, e.received_at, e.is_seen, e.is_flagged,
                 t.is_muted, e.has_attachment, e.category, e.bypass_signals, e.is_answered,
                 e.from_json,
                 ROW_NUMBER() OVER (ORDER BY e.received_at DESC, e.id DESC) AS rn
               FROM email e
               JOIN thread t ON t.id = e.thread_id
               WHERE e.thread_id = ?2
                 AND EXISTS (
                   SELECT 1 FROM email_mailbox xm JOIN mailbox m ON m.id = xm.mailbox_id
                   WHERE xm.email_id = e.id
                     AND (m.role IS NULL OR m.role NOT IN ('trash', 'junk', 'drafts'))
                 )
             )
             INSERT INTO mailbox_thread (mailbox_id, thread_id, account_id, unified, mailbox_role, latest_email_id,
               last_received_at, message_count, unread_count, is_flagged, is_muted, has_attachment, category,
               remind_at, reminded, reminder_kind, bypass_signals, sender_sort_key)
             SELECT ?1, e.thread_id, e.account_id, 1, 'inbox',
               MAX(CASE WHEN e.rn = 1 THEN e.id END),
               max(MAX(e.received_at), ?3),
               COUNT(*), SUM(1 - e.is_seen), SUM(e.is_flagged) > 0, MAX(e.is_muted) > 0, SUM(e.has_attachment) > 0,
               {THREAD_CATEGORY},
               NULL,
               1,
               'follow_up',
               (CASE WHEN SUM((e.bypass_signals & 1) != 0) > 0 THEN 1 ELSE 0 END)
               | (CASE WHEN SUM((e.bypass_signals & 2) != 0) > 0 THEN 2 ELSE 0 END)
               | (CASE WHEN SUM((e.bypass_signals & 4) != 0) > 0 THEN 4 ELSE 0 END)
               | (CASE WHEN SUM((e.bypass_signals & 8) != 0) > 0 THEN 8 ELSE 0 END)
               | (CASE WHEN SUM(e.is_flagged) > 0 OR SUM(e.is_answered) > 0 THEN 16 ELSE 0 END),
               COALESCE(MAX(CASE WHEN e.rn = 1 THEN {SENDER_SORT_EXPR} END), '')
             FROM thread_emails e
             GROUP BY e.thread_id"
        );
        transaction
            .prepare_cached(&insert_sql)
            .storage()?
            .execute(params![inbox_id, thread_id, remind_at])
            .storage()?;
    }
    Ok(())
}

pub(crate) fn refresh_threads(transaction: &Transaction, thread_ids: &HashSet<i64>) -> Result<()> {
    if thread_ids.is_empty() {
        return Ok(());
    }
    let now_ms = now_millis();
    let has_surfaced_follow_up: bool = transaction
        .prepare_cached(
            "SELECT EXISTS(SELECT 1 FROM reminder WHERE kind = 'follow_up' AND surfaced_at IS NOT NULL)",
        )
        .storage()?
        .query_row([], |row| row.get(0))
        .storage()?;
    let ids: Vec<i64> = thread_ids.iter().copied().collect();
    for chunk in ids.chunks(THREAD_LOOKUP_CHUNK_SIZE) {
        let id_list = placeholders(chunk.len());
        transaction
            .prepare(&format!(
                "DELETE FROM mailbox_thread
                 WHERE thread_id IN ({id_list})
                   AND NOT EXISTS (
                     SELECT 1 FROM email_mailbox em
                     JOIN email e ON e.id = em.email_id
                     WHERE e.thread_id = mailbox_thread.thread_id
                       AND em.mailbox_id = mailbox_thread.mailbox_id
                   )"
            ))
            .storage()?
            .execute(params_from_iter(chunk))
            .storage()?;
        let upsert_sql = refresh_thread_upsert_sql(&id_list, chunk.len() + 1);
        let mut upsert_params: Vec<i64> = Vec::with_capacity(chunk.len() + 1);
        upsert_params.extend_from_slice(chunk);
        upsert_params.push(now_ms);
        transaction
            .prepare(&upsert_sql)
            .storage()?
            .execute(params_from_iter(upsert_params))
            .storage()?;
        if has_surfaced_follow_up {
            project_surfaced_follow_ups_to_inbox(transaction, chunk, &id_list)?;
        }
        transaction
            .prepare(&format!(
                "DELETE FROM thread
                 WHERE id IN ({id_list})
                   AND NOT EXISTS (SELECT 1 FROM email WHERE thread_id = thread.id)"
            ))
            .storage()?
            .execute(params_from_iter(chunk))
            .storage()?;
    }
    Ok(())
}

pub(crate) const SENDER_SORT_EXPR: &str = "lower(COALESCE(NULLIF(trim(json_extract(e.from_json, '$[0].name')), ''), NULLIF(trim(json_extract(e.from_json, '$[0].email')), ''), ''))";

#[derive(Debug, Clone, PartialEq, Eq)]
enum CursorPos {
    None,
    Timestamp {
        ts: i64,
        row_id: i64,
    },
    FlaggedBucket {
        bucket: i64,
        ts: i64,
        row_id: i64,
    },
    Sender {
        sender: String,
        ts: i64,
        row_id: i64,
    },
}

fn effective_sort_order(scope: ThreadScope, filter: &ThreadFilter) -> ThreadSortOrder {
    if scope == ThreadScope::Snoozed {
        ThreadSortOrder::NewestFirst
    } else {
        filter.sort_order
    }
}

fn sender_sort_key(thread: &ThreadSummary) -> String {
    thread
        .latest
        .from
        .first()
        .and_then(|addr| {
            addr.name
                .as_deref()
                .map(|s| s.trim_matches(' '))
                .filter(|s| !s.is_empty())
                .or_else(|| {
                    let email = addr.email.trim_matches(' ');
                    (!email.is_empty()).then_some(email)
                })
        })
        .unwrap_or("")
        .to_ascii_lowercase()
}

fn parse_cursor(
    scope: ThreadScope,
    sort_order: ThreadSortOrder,
    cursor: Option<&str>,
) -> CursorPos {
    let Some(value) = cursor else {
        return CursorPos::None;
    };
    if scope == ThreadScope::Snoozed {
        return value
            .split_once(':')
            .and_then(|(ts, row_id)| {
                Some(CursorPos::Timestamp {
                    ts: ts.parse().ok()?,
                    row_id: row_id.parse().ok()?,
                })
            })
            .unwrap_or(CursorPos::None);
    }
    match sort_order {
        ThreadSortOrder::NewestFirst => value
            .split_once(':')
            .and_then(|(ts, row_id)| {
                Some(CursorPos::Timestamp {
                    ts: ts.parse().ok()?,
                    row_id: row_id.parse().ok()?,
                })
            })
            .unwrap_or(CursorPos::None),
        ThreadSortOrder::OldestFirst => {
            let trimmed = value.strip_prefix("o:").unwrap_or(value);
            trimmed
                .split_once(':')
                .and_then(|(ts, row_id)| {
                    Some(CursorPos::Timestamp {
                        ts: ts.parse().ok()?,
                        row_id: row_id.parse().ok()?,
                    })
                })
                .unwrap_or(CursorPos::None)
        }
        ThreadSortOrder::UnreadFirst => {
            let Some(rest) = value.strip_prefix("u:") else {
                return CursorPos::None;
            };
            let mut parts = rest.splitn(3, ':');
            let (Some(bucket), Some(ts), Some(row_id)) = (parts.next(), parts.next(), parts.next())
            else {
                return CursorPos::None;
            };
            let (Ok(bucket), Ok(ts), Ok(row_id)) = (bucket.parse(), ts.parse(), row_id.parse())
            else {
                return CursorPos::None;
            };
            CursorPos::FlaggedBucket { bucket, ts, row_id }
        }
        ThreadSortOrder::StarredFirst => {
            let Some(rest) = value.strip_prefix("s:") else {
                return CursorPos::None;
            };
            let mut parts = rest.splitn(3, ':');
            let (Some(bucket), Some(ts), Some(row_id)) = (parts.next(), parts.next(), parts.next())
            else {
                return CursorPos::None;
            };
            let (Ok(bucket), Ok(ts), Ok(row_id)) = (bucket.parse(), ts.parse(), row_id.parse())
            else {
                return CursorPos::None;
            };
            CursorPos::FlaggedBucket { bucket, ts, row_id }
        }
        ThreadSortOrder::SenderAsc => {
            let Some(rest) = value.strip_prefix("a:") else {
                return CursorPos::None;
            };
            let mut parts = rest.splitn(3, ':');
            let (Some(ts), Some(row_id), Some(sender)) = (parts.next(), parts.next(), parts.next())
            else {
                return CursorPos::None;
            };
            let (Ok(ts), Ok(row_id)) = (ts.parse(), row_id.parse()) else {
                return CursorPos::None;
            };
            CursorPos::Sender {
                sender: sender.to_owned(),
                ts,
                row_id,
            }
        }
    }
}

fn cursor_pos_for_thread(
    scope: ThreadScope,
    sort_order: ThreadSortOrder,
    thread: &ThreadSummary,
    row_id: i64,
) -> CursorPos {
    if scope == ThreadScope::Snoozed {
        return CursorPos::Timestamp {
            ts: thread.remind_at.unwrap_or(thread.last_received_at),
            row_id,
        };
    }
    match sort_order {
        ThreadSortOrder::NewestFirst | ThreadSortOrder::OldestFirst => CursorPos::Timestamp {
            ts: thread.last_received_at,
            row_id,
        },
        ThreadSortOrder::UnreadFirst => CursorPos::FlaggedBucket {
            bucket: i64::from(thread.unread_count > 0),
            ts: thread.last_received_at,
            row_id,
        },
        ThreadSortOrder::StarredFirst => CursorPos::FlaggedBucket {
            bucket: i64::from(thread.is_flagged),
            ts: thread.last_received_at,
            row_id,
        },
        ThreadSortOrder::SenderAsc => CursorPos::Sender {
            sender: sender_sort_key(thread),
            ts: thread.last_received_at,
            row_id,
        },
    }
}

fn format_cursor(
    scope: ThreadScope,
    sort_order: ThreadSortOrder,
    pos: &CursorPos,
) -> Option<String> {
    if scope == ThreadScope::Snoozed {
        return match pos {
            CursorPos::Timestamp { ts, row_id } => Some(format!("{ts}:{row_id}")),
            _ => None,
        };
    }
    match (sort_order, pos) {
        (ThreadSortOrder::NewestFirst, CursorPos::Timestamp { ts, row_id }) => {
            Some(format!("{ts}:{row_id}"))
        }
        (ThreadSortOrder::OldestFirst, CursorPos::Timestamp { ts, row_id }) => {
            Some(format!("o:{ts}:{row_id}"))
        }
        (ThreadSortOrder::UnreadFirst, CursorPos::FlaggedBucket { bucket, ts, row_id }) => {
            Some(format!("u:{bucket}:{ts}:{row_id}"))
        }
        (ThreadSortOrder::StarredFirst, CursorPos::FlaggedBucket { bucket, ts, row_id }) => {
            Some(format!("s:{bucket}:{ts}:{row_id}"))
        }
        (ThreadSortOrder::SenderAsc, CursorPos::Sender { sender, ts, row_id }) => {
            Some(format!("a:{ts}:{row_id}:{sender}"))
        }
        _ => None,
    }
}

fn thread_summary_from_row(
    row: &rusqlite::Row<'_>,
    offset: usize,
    email_offset: usize,
) -> rusqlite::Result<ThreadSummary> {
    let latest = email_from_row(row, email_offset)?;
    Ok(ThreadSummary {
        thread_id: row.get(offset)?,
        mailbox_id: row.get(offset + 1)?,
        account_id: latest.account_id.clone(),
        message_count: row.get(offset + 2)?,
        unread_count: row.get(offset + 3)?,
        is_flagged: row.get(offset + 4)?,
        is_pinned: row.get(offset + 5)?,
        pinned_at: row.get(offset + 6)?,
        is_muted: row.get(offset + 7)?,
        has_attachment: row.get(offset + 8)?,
        attachments: Vec::new(),
        last_received_at: row.get(offset + 9)?,
        category: Category::from_code(row.get(offset + 10)?),
        remind_at: row.get(offset + 11)?,
        reminded: row.get(offset + 12)?,
        reminder_kind: row
            .get::<_, Option<String>>(offset + 13)?
            .as_deref()
            .and_then(ReminderKind::parse),
        bypass_signals: BypassSignals::from_bits(row.get(offset + 14)?),
        latest,
    })
}

fn with_filtered_statement<T>(
    connection: &rusqlite::Connection,
    filter: &ThreadFilter,
    sql: &str,
    run: impl FnOnce(&mut rusqlite::Statement<'_>) -> Result<T>,
) -> Result<T> {
    if !filter.account_ids.is_empty() || !filter.keep_thread_ids.is_empty() {
        let mut statement = connection.prepare(sql).storage()?;
        run(&mut statement)
    } else {
        let mut statement = connection.prepare_cached(sql).storage()?;
        run(&mut statement)
    }
}

fn scope_requires_mailbox_join(scope: ThreadScope) -> bool {
    matches!(
        scope,
        ThreadScope::UnifiedStarred | ThreadScope::UnifiedAllMail | ThreadScope::Muted
    )
}

/// Unthreaded scope predicates reference `m.role` for these scopes, so the mailbox
/// cross join is required for them even though the threaded `mailbox_role`
/// denormalization removed the join for Sent/Drafts.
fn unthreaded_scope_requires_mailbox_join(scope: ThreadScope) -> bool {
    matches!(
        scope,
        ThreadScope::UnifiedStarred
            | ThreadScope::UnifiedSent
            | ThreadScope::UnifiedDrafts
            | ThreadScope::UnifiedAllMail
            | ThreadScope::Muted
    )
}

fn scope_disables_burst_bundling(scope: ThreadScope) -> bool {
    matches!(
        scope,
        ThreadScope::UnifiedStarred
            | ThreadScope::UnifiedSent
            | ThreadScope::UnifiedDrafts
            | ThreadScope::UnifiedAllMail
            | ThreadScope::Muted
    )
}

fn scope_predicate(scope: ThreadScope) -> (&'static str, i64) {
    match scope {
        ThreadScope::Unified => (
            "mt.unified = 1 AND mt.remind_at IS NULL AND mt.is_muted = 0",
            0,
        ),
        ThreadScope::UnifiedStarred => (
            "mt.is_flagged = 1 AND (m.role IS NULL OR m.role NOT IN ('trash', 'junk')) AND mt.rowid = (SELECT mt2.rowid FROM mailbox_thread mt2 JOIN mailbox m2 ON m2.id = mt2.mailbox_id WHERE mt2.thread_id = mt.thread_id AND mt2.is_flagged = 1 AND (m2.role IS NULL OR m2.role NOT IN ('trash', 'junk')) ORDER BY mt2.unified DESC, mt2.last_received_at DESC, mt2.rowid DESC LIMIT 1)",
            0,
        ),
        ThreadScope::UnifiedSent => (
            "mt.mailbox_role = 'sent' AND mt.rowid = (SELECT mt2.rowid FROM mailbox_thread mt2 WHERE mt2.thread_id = mt.thread_id AND mt2.mailbox_role = 'sent' ORDER BY mt2.last_received_at DESC, mt2.rowid DESC LIMIT 1)",
            0,
        ),
        ThreadScope::UnifiedDrafts => (
            "mt.mailbox_role = 'drafts' AND mt.rowid = (SELECT mt2.rowid FROM mailbox_thread mt2 WHERE mt2.thread_id = mt.thread_id AND mt2.mailbox_role = 'drafts' ORDER BY mt2.last_received_at DESC, mt2.rowid DESC LIMIT 1)",
            0,
        ),
        ThreadScope::UnifiedAllMail => (
            "(m.role IS NULL OR m.role NOT IN ('trash', 'junk')) AND mt.rowid = (SELECT mt2.rowid FROM mailbox_thread mt2 JOIN mailbox m2 ON m2.id = mt2.mailbox_id WHERE mt2.thread_id = mt.thread_id AND (m2.role IS NULL OR m2.role NOT IN ('trash', 'junk')) ORDER BY mt2.unified DESC, mt2.last_received_at DESC, mt2.rowid DESC LIMIT 1)",
            0,
        ),
        ThreadScope::Mailbox(mailbox_id) => (
            "mt.mailbox_id = ?1 AND (mt.unified = 0 OR (mt.remind_at IS NULL AND mt.is_muted = 0))",
            mailbox_id,
        ),
        ThreadScope::Snoozed => (
            "mt.remind_at IS NOT NULL AND mt.rowid = (SELECT mt2.rowid FROM mailbox_thread mt2 WHERE mt2.thread_id = mt.thread_id AND mt2.remind_at IS NOT NULL ORDER BY mt2.unified DESC, mt2.rowid ASC LIMIT 1)",
            0,
        ),
        ThreadScope::Muted => (
            "mt.is_muted = 1 AND (m.role IS NULL OR m.role NOT IN ('trash', 'junk')) AND mt.rowid = (SELECT mt2.rowid FROM mailbox_thread mt2 JOIN mailbox m2 ON m2.id = mt2.mailbox_id WHERE mt2.thread_id = mt.thread_id AND mt2.is_muted = 1 AND (m2.role IS NULL OR m2.role NOT IN ('trash', 'junk')) ORDER BY mt2.unified DESC, mt2.last_received_at DESC, mt2.rowid DESC LIMIT 1)",
            0,
        ),
    }
}

impl CursorPos {
    fn ts_and_row_id(&self) -> (i64, i64) {
        match self {
            CursorPos::None => (0, 0),
            CursorPos::Timestamp { ts, row_id }
            | CursorPos::FlaggedBucket { ts, row_id, .. }
            | CursorPos::Sender { ts, row_id, .. } => (*ts, *row_id),
        }
    }
}

const THREADED_SUMMARY_COLUMNS: &str = "mt.thread_id, mt.mailbox_id, mt.message_count, mt.unread_count, mt.is_flagged,
           mt.is_pinned, mt.pinned_at, mt.is_muted, mt.has_attachment, mt.last_received_at, mt.category,
           mt.remind_at, mt.reminded, mt.reminder_kind, mt.bypass_signals";

const UNTHREADED_SUMMARY_COLUMNS: &str = "e.thread_id, em.mailbox_id, 1, (1 - em.is_seen), em.is_flagged,
           em.is_pinned, em.pinned_at, em.is_muted, e.has_attachment, em.effective_ts,
           COALESCE(e.category, 0),
           CASE WHEN r.surfaced_at IS NULL THEN r.remind_at ELSE NULL END,
           CASE WHEN r.surfaced_at IS NOT NULL AND (r.kind = 'follow_up' OR em.is_seen = 0) THEN 1 ELSE 0 END,
           CASE
             WHEN r.surfaced_at IS NULL THEN r.kind
             WHEN r.surfaced_at IS NOT NULL AND (r.kind = 'follow_up' OR em.is_seen = 0) THEN r.kind
             ELSE NULL
           END,
           COALESCE(e.bypass_signals, 0) | (CASE WHEN em.is_flagged != 0 OR em.is_answered != 0 THEN 16 ELSE 0 END)";

#[derive(Clone, Copy)]
enum QueryGrouping {
    Threaded,
    Unthreaded,
}

struct GroupingDescriptor {
    unread: &'static str,
    unread_fallback: &'static str,
    flagged: &'static str,
    flagged_priority: &'static str,
    flagged_fallback: &'static str,
    sender_sort_key: &'static str,
    account_id: &'static str,
    pinned: &'static str,
    has_attachment: &'static str,
    since_ts: &'static str,
    thread_id: &'static str,
    category: &'static str,
    row_id: &'static str,
    sort_row_id: &'static str,
    snoozed_ts: &'static str,
    flagged_bucket: &'static str,
    cursor_ts_lt: &'static str,
    cursor_ts_gt: &'static str,
    summary_columns: &'static str,
    from_table: &'static str,
    joins: &'static str,
    mailbox_join: &'static str,
    pinned_predicate: &'static str,
    pinned_order: &'static str,
}

impl QueryGrouping {
    const THREADED: GroupingDescriptor = GroupingDescriptor {
        unread: "mt.unread_count > 0",
        unread_fallback: "mt.unread_count = 0",
        flagged: "mt.is_flagged",
        flagged_priority: "mt.is_flagged = 1",
        flagged_fallback: "mt.is_flagged = 0",
        sender_sort_key: "mt.sender_sort_key",
        account_id: "mt.account_id",
        pinned: "mt.is_pinned",
        has_attachment: "mt.has_attachment",
        since_ts: "mt.last_received_at",
        thread_id: "mt.thread_id",
        category: "mt.category",
        row_id: "mt.rowid",
        sort_row_id: "mt.rowid",
        snoozed_ts: "mt.remind_at",
        flagged_bucket: "mt.is_flagged != 0",
        cursor_ts_lt: "(mt.last_received_at < ?2 OR (mt.last_received_at = ?2 AND mt.rowid < ?3))",
        cursor_ts_gt: "(mt.last_received_at > ?2 OR (mt.last_received_at = ?2 AND mt.rowid > ?3))",
        summary_columns: THREADED_SUMMARY_COLUMNS,
        from_table: "mailbox_thread mt",
        joins: "JOIN email e ON e.id = mt.latest_email_id
         LEFT JOIN email_mailbox em ON em.mailbox_id = mt.mailbox_id AND em.email_id = e.id",
        mailbox_join: "\n         JOIN mailbox m ON m.id = mt.mailbox_id",
        pinned_predicate: "mt.unified = 1 AND mt.is_pinned = 1",
        pinned_order: "mt.pinned_at DESC, mt.rowid DESC",
    };

    const UNTHREADED: GroupingDescriptor = GroupingDescriptor {
        unread: "em.is_seen = 0",
        unread_fallback: "em.is_seen != 0",
        flagged: "em.is_flagged != 0",
        flagged_priority: "em.is_flagged = 1",
        flagged_fallback: "em.is_flagged = 0",
        sender_sort_key: "em.sender_sort_key",
        account_id: "e.account_id",
        pinned: "em.is_pinned != 0",
        has_attachment: "e.has_attachment != 0",
        since_ts: "em.effective_ts",
        thread_id: "e.thread_id",
        category: "COALESCE(e.category, 0)",
        row_id: "e.id",
        sort_row_id: "em.email_id",
        snoozed_ts: "r.remind_at",
        flagged_bucket: "em.is_flagged != 0",
        cursor_ts_lt: "(em.effective_ts, em.email_id) < (?2, ?3)",
        cursor_ts_gt: "(em.effective_ts, em.email_id) > (?2, ?3)",
        summary_columns: UNTHREADED_SUMMARY_COLUMNS,
        from_table: "email_mailbox em",
        joins: "JOIN email e ON e.id = em.email_id
         LEFT JOIN reminder r ON r.email_id = e.id",
        mailbox_join: "\n         CROSS JOIN mailbox m ON m.id = em.mailbox_id",
        pinned_predicate: "em.unified = 1 AND em.is_pinned = 1",
        pinned_order: "em.pinned_at DESC, em.email_id DESC",
    };

    fn from_grouped(group_by_thread: bool) -> Self {
        if group_by_thread {
            Self::Threaded
        } else {
            Self::Unthreaded
        }
    }

    fn descriptor(self) -> &'static GroupingDescriptor {
        match self {
            Self::Threaded => &Self::THREADED,
            Self::Unthreaded => &Self::UNTHREADED,
        }
    }

    fn scope_predicate(self, scope: ThreadScope) -> (&'static str, i64) {
        match self {
            Self::Threaded => scope_predicate(scope),
            Self::Unthreaded => unthreaded_scope_predicate(scope),
        }
    }

    fn scope_requires_mailbox_join(self, scope: ThreadScope) -> bool {
        match self {
            Self::Threaded => scope_requires_mailbox_join(scope),
            Self::Unthreaded => unthreaded_scope_requires_mailbox_join(scope),
        }
    }

    fn addressed_to_account(self, column: &str) -> String {
        match self {
            Self::Threaded => format!(
                "EXISTS (SELECT 1 FROM email x CROSS JOIN email_mailbox xm ON xm.email_id = x.id
           CROSS JOIN account a ON a.id = x.account_id, json_each(x.{column}) j
           WHERE x.thread_id = mt.thread_id AND xm.mailbox_id = mt.mailbox_id
             AND lower(json_extract(j.value, '$.email')) = lower(a.email))"
            ),
            Self::Unthreaded => format!(
                "EXISTS (SELECT 1 FROM account a, json_each(e.{column}) j
           WHERE a.id = e.account_id
             AND lower(json_extract(j.value, '$.email')) = lower(a.email))"
            ),
        }
    }
}

fn cursor_and_order(
    grouping: QueryGrouping,
    scope: ThreadScope,
    sort_order: ThreadSortOrder,
    cursor_pos: &CursorPos,
    values: &mut Vec<Box<dyn ToSql>>,
) -> (String, String) {
    let d = grouping.descriptor();
    if scope == ThreadScope::Snoozed {
        let cursor_clause = match cursor_pos {
            CursorPos::Timestamp { .. } => {
                format!(
                    "({0} > ?2 OR ({0} = ?2 AND {1} > ?3))",
                    d.snoozed_ts, d.row_id
                )
            }
            _ => "1".to_owned(),
        };
        return (
            cursor_clause,
            format!("ORDER BY {} ASC, {} ASC", d.snoozed_ts, d.row_id),
        );
    }

    match sort_order {
        ThreadSortOrder::NewestFirst => {
            let cursor_clause = match cursor_pos {
                CursorPos::Timestamp { .. } => d.cursor_ts_lt.to_owned(),
                _ => "1".to_owned(),
            };
            (
                cursor_clause,
                format!("ORDER BY {} DESC, {} DESC", d.since_ts, d.sort_row_id),
            )
        }
        ThreadSortOrder::OldestFirst => {
            let cursor_clause = match cursor_pos {
                CursorPos::Timestamp { .. } => d.cursor_ts_gt.to_owned(),
                _ => "1".to_owned(),
            };
            (
                cursor_clause,
                format!("ORDER BY {} ASC, {} ASC", d.since_ts, d.sort_row_id),
            )
        }
        ThreadSortOrder::UnreadFirst => {
            let cursor_clause = match cursor_pos {
                CursorPos::FlaggedBucket { bucket, .. } => {
                    let p_bucket = values.len() + 1;
                    values.push(Box::new(*bucket));
                    format!(
                        "(({0}) < ?{p_bucket} OR (({0}) = ?{p_bucket} AND {1}))",
                        d.unread, d.cursor_ts_lt
                    )
                }
                _ => "1".to_owned(),
            };
            (
                cursor_clause,
                format!(
                    "ORDER BY ({}) DESC, {} DESC, {} DESC",
                    d.unread, d.since_ts, d.sort_row_id
                ),
            )
        }
        ThreadSortOrder::StarredFirst => {
            let cursor_clause = match cursor_pos {
                CursorPos::FlaggedBucket { bucket, .. } => {
                    let p_bucket = values.len() + 1;
                    values.push(Box::new(*bucket));
                    format!(
                        "(({0}) < ?{p_bucket} OR (({0}) = ?{p_bucket} AND {1}))",
                        d.flagged_bucket, d.cursor_ts_lt
                    )
                }
                _ => "1".to_owned(),
            };
            (
                cursor_clause,
                format!(
                    "ORDER BY ({}) DESC, {} DESC, {} DESC",
                    d.flagged_bucket, d.since_ts, d.sort_row_id
                ),
            )
        }
        ThreadSortOrder::SenderAsc => {
            let cursor_clause = match cursor_pos {
                CursorPos::Sender { sender, .. } => {
                    let p_sender = values.len() + 1;
                    values.push(Box::new(sender.clone()));
                    format!(
                        "({0} >= ?{p_sender} AND ({0} > ?{p_sender} OR ({0} = ?{p_sender} AND {1})))",
                        d.sender_sort_key, d.cursor_ts_lt
                    )
                }
                _ => "1".to_owned(),
            };
            (
                cursor_clause,
                format!(
                    "ORDER BY {} ASC, {} DESC, {} DESC",
                    d.sender_sort_key, d.since_ts, d.sort_row_id
                ),
            )
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum BucketFilter {
    None,
    UnreadPriority,
    UnreadFallback,
    StarredPriority,
    StarredFallback,
}

impl BucketFilter {
    fn predicate_sql(self, d: &GroupingDescriptor) -> String {
        match self {
            Self::None => String::new(),
            Self::UnreadPriority => format!("\n               AND {}", d.unread),
            Self::UnreadFallback => format!("\n               AND {}", d.unread_fallback),
            Self::StarredPriority => format!("\n               AND {}", d.flagged_priority),
            Self::StarredFallback => format!("\n               AND {}", d.flagged_fallback),
        }
    }
}

fn bucket_phases(
    scope: ThreadScope,
    sort_order: ThreadSortOrder,
    cursor_pos: &CursorPos,
) -> Option<Vec<(BucketFilter, CursorPos)>> {
    if scope == ThreadScope::Snoozed {
        return None;
    }
    let (priority, fallback) = match sort_order {
        ThreadSortOrder::UnreadFirst => {
            (BucketFilter::UnreadPriority, BucketFilter::UnreadFallback)
        }
        ThreadSortOrder::StarredFirst => {
            (BucketFilter::StarredPriority, BucketFilter::StarredFallback)
        }
        ThreadSortOrder::NewestFirst
        | ThreadSortOrder::OldestFirst
        | ThreadSortOrder::SenderAsc => return None,
    };
    let phases = match cursor_pos {
        CursorPos::FlaggedBucket { bucket, ts, row_id } => {
            if *bucket > 1 {
                vec![(priority, CursorPos::None), (fallback, CursorPos::None)]
            } else if *bucket == 1 {
                vec![
                    (
                        priority,
                        CursorPos::Timestamp {
                            ts: *ts,
                            row_id: *row_id,
                        },
                    ),
                    (fallback, CursorPos::None),
                ]
            } else if *bucket == 0 {
                vec![(
                    fallback,
                    CursorPos::Timestamp {
                        ts: *ts,
                        row_id: *row_id,
                    },
                )]
            } else {
                Vec::new()
            }
        }
        _ => vec![(priority, CursorPos::None), (fallback, CursorPos::None)],
    };
    Some(phases)
}

fn bound_list<T: ToSql + Clone + 'static>(items: &[T], values: &mut Vec<Box<dyn ToSql>>) -> String {
    let start = values.len() + 1;
    values.extend(
        items
            .iter()
            .map(|item| Box::new(item.clone()) as Box<dyn ToSql>),
    );
    (start..start + items.len())
        .map(|index| format!("?{index}"))
        .collect::<Vec<_>>()
        .join(", ")
}

fn build_filter_sql(
    grouping: QueryGrouping,
    filter: &ThreadFilter,
    values: &mut Vec<Box<dyn ToSql>>,
) -> String {
    let cols = grouping.descriptor();
    let any =
        |clauses: Vec<String>| (!clauses.is_empty()).then(|| format!("({})", clauses.join(" OR ")));
    let include = any([
        filter.unread.then(|| cols.unread.to_owned()),
        filter.flagged.then(|| cols.flagged.to_owned()),
    ]
    .into_iter()
    .flatten()
    .collect());
    let addressed = any([
        filter
            .to_me
            .then(|| grouping.addressed_to_account("to_json")),
        filter
            .cc_me
            .then(|| grouping.addressed_to_account("cc_json")),
    ]
    .into_iter()
    .flatten()
    .collect());
    let accounts = (!filter.account_ids.is_empty()).then(|| {
        format!(
            "{} IN ({})",
            cols.account_id,
            bound_list(&filter.account_ids, values)
        )
    });
    let criteria: Vec<String> = [
        include,
        addressed,
        filter.pinned.then(|| cols.pinned.to_owned()),
        filter
            .with_attachment
            .then(|| cols.has_attachment.to_owned()),
        filter
            .since
            .map(|since| format!("{} >= {}", cols.since_ts, bound_list(&[since], values))),
        accounts,
    ]
    .into_iter()
    .flatten()
    .collect();
    let criteria = if criteria.is_empty() {
        "1".to_owned()
    } else {
        criteria.join(" AND ")
    };
    if filter.keep_thread_ids.is_empty() {
        format!("({criteria})")
    } else {
        format!(
            "({} IN ({}) OR ({criteria}))",
            cols.thread_id,
            bound_list(&filter.keep_thread_ids, values)
        )
    }
}

fn unthreaded_scope_predicate(scope: ThreadScope) -> (&'static str, i64) {
    match scope {
        ThreadScope::Unified => (
            "em.unified = 1 AND em.is_snoozed = 0 AND em.is_muted = 0",
            0,
        ),
        ThreadScope::UnifiedStarred => (
            "em.is_flagged = 1 AND (m.role IS NULL OR m.role NOT IN ('trash', 'junk')) AND em.mailbox_id = (SELECT em2.mailbox_id FROM email_mailbox em2 JOIN mailbox m2 ON m2.id = em2.mailbox_id WHERE em2.email_id = em.email_id AND em2.is_flagged = 1 AND (m2.role IS NULL OR m2.role NOT IN ('trash', 'junk')) ORDER BY em2.unified DESC, em2.mailbox_id DESC LIMIT 1)",
            0,
        ),
        ThreadScope::UnifiedSent => (
            "m.role = 'sent' AND em.mailbox_id = (SELECT em2.mailbox_id FROM email_mailbox em2 JOIN mailbox m2 ON m2.id = em2.mailbox_id WHERE em2.email_id = em.email_id AND m2.role = 'sent' ORDER BY em2.mailbox_id DESC LIMIT 1)",
            0,
        ),
        ThreadScope::UnifiedDrafts => (
            "m.role = 'drafts' AND em.mailbox_id = (SELECT em2.mailbox_id FROM email_mailbox em2 JOIN mailbox m2 ON m2.id = em2.mailbox_id WHERE em2.email_id = em.email_id AND m2.role = 'drafts' ORDER BY em2.mailbox_id DESC LIMIT 1)",
            0,
        ),
        ThreadScope::UnifiedAllMail => (
            "(m.role IS NULL OR m.role NOT IN ('trash', 'junk')) AND em.mailbox_id = (SELECT em2.mailbox_id FROM email_mailbox em2 JOIN mailbox m2 ON m2.id = em2.mailbox_id WHERE em2.email_id = em.email_id AND (m2.role IS NULL OR m2.role NOT IN ('trash', 'junk')) ORDER BY em2.unified DESC, em2.mailbox_id DESC LIMIT 1)",
            0,
        ),
        ThreadScope::Mailbox(mailbox_id) => (
            "em.mailbox_id = ?1 AND em.is_muted = 0 AND (em.unified = 0 OR em.is_snoozed = 0)",
            mailbox_id,
        ),
        ThreadScope::Snoozed => (
            "em.is_snoozed = 1 AND r.email_id IS NOT NULL AND r.surfaced_at IS NULL AND em.mailbox_id = (SELECT em2.mailbox_id FROM email_mailbox em2 WHERE em2.email_id = em.email_id ORDER BY em2.unified DESC, em2.mailbox_id ASC LIMIT 1)",
            0,
        ),
        ThreadScope::Muted => (
            "em.is_muted = 1 AND (m.role IS NULL OR m.role NOT IN ('trash', 'junk'))",
            0,
        ),
    }
}

#[allow(clippy::too_many_arguments)]
fn build_list_query(
    grouping: QueryGrouping,
    scope: ThreadScope,
    filter: &ThreadFilter,
    category: Option<Category>,
    cursor_pos: &CursorPos,
    limit: u32,
    bucket_filter: BucketFilter,
    extra_columns: &[&str],
) -> (String, Vec<Box<dyn ToSql>>) {
    let d = grouping.descriptor();
    let sort_order = if bucket_filter != BucketFilter::None {
        ThreadSortOrder::NewestFirst
    } else {
        effective_sort_order(scope, filter)
    };
    let (scope_filter, scope_value) = grouping.scope_predicate(scope);
    let (cursor_ts, cursor_row_id) = cursor_pos.ts_and_row_id();
    let mut values: Vec<Box<dyn ToSql>> = vec![
        Box::new(scope_value),
        Box::new(cursor_ts),
        Box::new(cursor_row_id),
        Box::new(limit),
    ];
    let category_sql = match category {
        Some(category) => {
            let idx = values.len() + 1;
            values.push(Box::new(category.code()));
            format!("\n               AND {} = ?{idx}", d.category)
        }
        None => String::new(),
    };
    let filter_sql = build_filter_sql(grouping, filter, &mut values);
    let bucket_sql = bucket_filter.predicate_sql(d);
    let (cursor_clause, order_clause) =
        cursor_and_order(grouping, scope, sort_order, cursor_pos, &mut values);
    let pinned_exclusion_sql =
        if !filter.pinned && matches!(scope, ThreadScope::Unified | ThreadScope::Mailbox(_)) {
            format!("\n               AND NOT ({})", d.pinned_predicate)
        } else {
            String::new()
        };
    let mailbox_join_sql = if grouping.scope_requires_mailbox_join(scope) {
        d.mailbox_join
    } else {
        ""
    };
    let extra_projection = if extra_columns.is_empty() {
        String::new()
    } else {
        format!("{}, ", extra_columns.join(", "))
    };
    let sql = format!(
        "SELECT {row_id}, {summary_columns}, {extra_projection}{SCOPED_EMAIL_COLUMNS}
         FROM {from_table}{mailbox_join_sql}
         {joins}
         WHERE {scope_filter}
           AND {filter_sql}{category_sql}{bucket_sql}{pinned_exclusion_sql}
           AND {cursor_clause}
         {order_clause}
         LIMIT ?4",
        row_id = d.row_id,
        summary_columns = d.summary_columns,
        from_table = d.from_table,
        joins = d.joins,
    );
    (sql, values)
}

#[cfg(test)]
fn list_threads_query(
    scope: ThreadScope,
    filter: &ThreadFilter,
    category: Option<Category>,
    cursor: Option<&str>,
    limit: u32,
) -> (String, Vec<Box<dyn ToSql>>) {
    list_threads_query_with_grouping(scope, filter, category, cursor, limit, true)
}

#[cfg(test)]
fn list_threads_query_with_grouping(
    scope: ThreadScope,
    filter: &ThreadFilter,
    category: Option<Category>,
    cursor: Option<&str>,
    limit: u32,
    group_by_thread: bool,
) -> (String, Vec<Box<dyn ToSql>>) {
    let sort_order = effective_sort_order(scope, filter);
    let cursor_pos = parse_cursor(scope, sort_order, cursor);
    build_list_query(
        QueryGrouping::from_grouped(group_by_thread),
        scope,
        filter,
        category,
        &cursor_pos,
        limit,
        BucketFilter::None,
        &[],
    )
}

#[cfg(test)]
fn list_threads_phase_queries_with_grouping(
    scope: ThreadScope,
    filter: &ThreadFilter,
    category: Option<Category>,
    cursor: Option<&str>,
    limit: u32,
    group_by_thread: bool,
) -> Vec<(String, Vec<Box<dyn ToSql>>)> {
    let grouping = QueryGrouping::from_grouped(group_by_thread);
    let sort_order = effective_sort_order(scope, filter);
    let cursor_pos = parse_cursor(scope, sort_order, cursor);
    if let Some(phases) = bucket_phases(scope, sort_order, &cursor_pos) {
        phases
            .into_iter()
            .map(|(bucket_filter, phase_cursor)| {
                build_list_query(
                    grouping,
                    scope,
                    filter,
                    category,
                    &phase_cursor,
                    limit,
                    bucket_filter,
                    &[],
                )
            })
            .collect()
    } else {
        vec![build_list_query(
            grouping,
            scope,
            filter,
            category,
            &cursor_pos,
            limit,
            BucketFilter::None,
            &[],
        )]
    }
}

fn unread_categories_query(
    scope: ThreadScope,
    filter: &ThreadFilter,
) -> (String, Vec<Box<dyn ToSql>>) {
    let (scope_filter, scope_value) = scope_predicate(scope);
    let mut values: Vec<Box<dyn ToSql>> = match scope {
        ThreadScope::Mailbox(_) => vec![Box::new(scope_value)],
        ThreadScope::Unified
        | ThreadScope::UnifiedStarred
        | ThreadScope::UnifiedSent
        | ThreadScope::UnifiedDrafts
        | ThreadScope::UnifiedAllMail
        | ThreadScope::Snoozed
        | ThreadScope::Muted => Vec::new(),
    };
    let mailbox_join_sql = if scope_requires_mailbox_join(scope) {
        " JOIN mailbox m ON m.id = mt.mailbox_id"
    } else {
        ""
    };
    let mut unread_filter = filter.clone();
    unread_filter.unread = true;
    let filter_sql = build_filter_sql(QueryGrouping::Threaded, &unread_filter, &mut values);
    let categories = [
        Category::Primary,
        Category::Transactions,
        Category::Updates,
        Category::Promotions,
    ];
    let probes = categories
        .iter()
        .map(|category| {
            format!(
                "EXISTS (SELECT 1 FROM mailbox_thread mt{mailbox_join_sql} WHERE {scope_filter} AND {filter_sql} AND mt.category = {})",
                category.code()
            )
        })
        .collect::<Vec<_>>()
        .join(",\n         ");
    let sql = format!("SELECT\n         {probes}");
    (sql, values)
}

#[cfg(test)]
fn list_inbox_items_query(
    scope: ThreadScope,
    filter: &ThreadFilter,
    category: Option<Category>,
    cursor: Option<&str>,
    limit: u32,
) -> (String, Vec<Box<dyn ToSql>>) {
    let sort_order = effective_sort_order(scope, filter);
    list_inbox_items_query_from_pos(
        scope,
        filter,
        category,
        &parse_cursor(scope, sort_order, cursor),
        limit,
    )
}

#[cfg(test)]
fn list_inbox_items_query_from_pos(
    scope: ThreadScope,
    filter: &ThreadFilter,
    category: Option<Category>,
    cursor_pos: &CursorPos,
    limit: u32,
) -> (String, Vec<Box<dyn ToSql>>) {
    list_inbox_items_query_from_pos_with_grouping(scope, filter, category, cursor_pos, limit, true)
}

#[cfg(test)]
fn list_inbox_items_query_from_pos_with_grouping(
    scope: ThreadScope,
    filter: &ThreadFilter,
    category: Option<Category>,
    cursor_pos: &CursorPos,
    limit: u32,
    group_by_thread: bool,
) -> (String, Vec<Box<dyn ToSql>>) {
    build_list_query(
        QueryGrouping::from_grouped(group_by_thread),
        scope,
        filter,
        category,
        cursor_pos,
        limit,
        BucketFilter::None,
        &["COALESCE(e.signals, 0)", "e.list_id"],
    )
}

fn list_pinned_threads_query_with_grouping(
    scope: ThreadScope,
    filter: &ThreadFilter,
    category: Option<Category>,
    group_by_thread: bool,
) -> (String, Vec<Box<dyn ToSql>>) {
    let grouping = QueryGrouping::from_grouped(group_by_thread);
    let d = grouping.descriptor();
    let (scope_filter, scope_value) = grouping.scope_predicate(scope);
    let mut values: Vec<Box<dyn ToSql>> = match scope {
        ThreadScope::Mailbox(_) => vec![Box::new(scope_value)],
        ThreadScope::Unified
        | ThreadScope::UnifiedStarred
        | ThreadScope::UnifiedSent
        | ThreadScope::UnifiedDrafts
        | ThreadScope::UnifiedAllMail
        | ThreadScope::Snoozed
        | ThreadScope::Muted => Vec::new(),
    };
    let category_sql = match category {
        Some(category) => {
            let index = values.len() + 1;
            values.push(Box::new(category.code()));
            format!("\n           AND {} = ?{index}", d.category)
        }
        None => String::new(),
    };
    let filter_sql = build_filter_sql(grouping, filter, &mut values);
    let sql = format!(
        "SELECT {summary_columns}, {SCOPED_EMAIL_COLUMNS}
         FROM {from_table}
         {joins}
         WHERE {scope_filter}
           AND {pinned_predicate}
           AND {filter_sql}{category_sql}
         ORDER BY {pinned_order}",
        summary_columns = d.summary_columns,
        from_table = d.from_table,
        joins = d.joins,
        pinned_predicate = d.pinned_predicate,
        pinned_order = d.pinned_order,
    );
    (sql, values)
}

impl Store {
    pub fn unread_categories(
        &self,
        scope: ThreadScope,
        filter: &ThreadFilter,
    ) -> Result<Vec<Category>> {
        let (sql, values) = unread_categories_query(scope, filter);
        let connection = self.read();
        let flags: [bool; 4] = with_filtered_statement(&connection, filter, &sql, |statement| {
            statement
                .query_row(params_from_iter(values.iter()), |row| {
                    Ok([row.get(0)?, row.get(1)?, row.get(2)?, row.get(3)?])
                })
                .storage()
        })?;
        let categories = [
            Category::Primary,
            Category::Transactions,
            Category::Updates,
            Category::Promotions,
        ];
        Ok(categories
            .into_iter()
            .zip(flags)
            .filter_map(|(category, has_unread)| has_unread.then_some(category))
            .collect())
    }

    pub fn list_threads(
        &self,
        scope: ThreadScope,
        filter: &ThreadFilter,
        category: Option<Category>,
        cursor: Option<&str>,
        limit: u32,
    ) -> Result<ThreadPage> {
        self.list_threads_with_grouping(scope, filter, category, cursor, limit, true)
    }

    pub fn list_threads_with_grouping(
        &self,
        scope: ThreadScope,
        filter: &ThreadFilter,
        category: Option<Category>,
        cursor: Option<&str>,
        limit: u32,
        group_by_thread: bool,
    ) -> Result<ThreadPage> {
        if limit == 0 {
            return Ok(ThreadPage {
                threads: Vec::new(),
                next_cursor: None,
            });
        }
        let sort_order = effective_sort_order(scope, filter);
        let grouping = QueryGrouping::from_grouped(group_by_thread);
        let cursor_pos = parse_cursor(scope, sort_order, cursor);
        let connection = self.read();
        let mut last_position = None;
        let mut threads: Vec<ThreadSummary> = Vec::new();
        let run_phase = |bucket_filter: BucketFilter,
                         phase_cursor: &CursorPos,
                         phase_limit: u32,
                         threads: &mut Vec<ThreadSummary>,
                         last_position: &mut Option<CursorPos>|
         -> Result<()> {
            let (sql, values) = build_list_query(
                grouping,
                scope,
                filter,
                category,
                phase_cursor,
                phase_limit,
                bucket_filter,
                &[],
            );
            with_filtered_statement(&connection, filter, &sql, |statement| {
                let rows = statement
                    .query_map(params_from_iter(values.iter()), |row| {
                        let row_id: i64 = row.get(0)?;
                        let thread = thread_summary_from_row(row, 1, 16)?;
                        let pos = cursor_pos_for_thread(scope, sort_order, &thread, row_id);
                        Ok((pos, thread))
                    })
                    .storage()?;
                for row in rows {
                    let (pos, thread) = row.storage()?;
                    *last_position = Some(pos);
                    threads.push(thread);
                }
                Ok(())
            })
        };

        if let Some(phases) = bucket_phases(scope, sort_order, &cursor_pos) {
            for (bucket_filter, phase_cursor) in phases {
                let remaining = limit.saturating_sub(threads.len() as u32);
                if remaining == 0 {
                    break;
                }
                run_phase(
                    bucket_filter,
                    &phase_cursor,
                    remaining,
                    &mut threads,
                    &mut last_position,
                )?;
            }
        } else {
            run_phase(
                BucketFilter::None,
                &cursor_pos,
                limit,
                &mut threads,
                &mut last_position,
            )?;
        }

        hydrate_attachments(&connection, grouping, &mut threads)?;

        let next_cursor = (threads.len() as u32 == limit)
            .then_some(last_position.as_ref())
            .flatten()
            .and_then(|pos| format_cursor(scope, sort_order, pos));
        Ok(ThreadPage {
            threads,
            next_cursor,
        })
    }

    pub fn list_pinned_threads(
        &self,
        scope: ThreadScope,
        filter: &ThreadFilter,
        category: Option<Category>,
    ) -> Result<Vec<ThreadSummary>> {
        self.list_pinned_threads_with_grouping(scope, filter, category, true)
    }

    pub fn list_pinned_threads_with_grouping(
        &self,
        scope: ThreadScope,
        filter: &ThreadFilter,
        category: Option<Category>,
        group_by_thread: bool,
    ) -> Result<Vec<ThreadSummary>> {
        if !matches!(scope, ThreadScope::Unified | ThreadScope::Mailbox(_)) {
            return Ok(Vec::new());
        }
        let grouping = QueryGrouping::from_grouped(group_by_thread);
        let (sql, values) =
            list_pinned_threads_query_with_grouping(scope, filter, category, group_by_thread);
        let connection = self.read();
        let mut threads: Vec<ThreadSummary> =
            with_filtered_statement(&connection, filter, &sql, |statement| {
                statement
                    .query_map(params_from_iter(values.iter()), |row| {
                        thread_summary_from_row(row, 0, 15)
                    })
                    .storage()?
                    .collect::<rusqlite::Result<_>>()
                    .storage()
            })?;
        hydrate_attachments(&connection, grouping, &mut threads)?;
        Ok(threads)
    }

    pub fn starred_thread_count(&self) -> Result<u32> {
        let connection = self.read();
        connection
            .prepare_cached(
                "SELECT COUNT(DISTINCT mt.thread_id)
                 FROM mailbox_thread mt
                 JOIN mailbox m ON m.id = mt.mailbox_id
                 WHERE mt.is_flagged = 1
                   AND (m.role IS NULL OR m.role NOT IN ('trash', 'junk'))",
            )
            .storage()?
            .query_row([], |row| row.get(0))
            .storage()
    }

    pub fn muted_thread_count(&self) -> Result<u32> {
        let connection = self.read();
        connection
            .prepare_cached(
                "SELECT COUNT(DISTINCT mt.thread_id)
                 FROM mailbox_thread mt
                 JOIN mailbox m ON m.id = mt.mailbox_id
                 WHERE mt.is_muted = 1
                   AND (m.role IS NULL OR m.role NOT IN ('trash', 'junk'))",
            )
            .storage()?
            .query_row([], |row| row.get(0))
            .storage()
    }

    pub fn thread_is_muted(&self, thread_id: i64) -> Result<bool> {
        let connection = self.read();
        connection
            .prepare_cached("SELECT is_muted FROM thread WHERE id = ?1")
            .storage()?
            .query_row([thread_id], |row| row.get::<_, bool>(0))
            .optional()
            .storage()
            .map(|value| value.unwrap_or(false))
    }

    pub fn set_threads_muted(
        &self,
        thread_ids: &[i64],
        muted: bool,
        muted_at: Option<i64>,
    ) -> Result<Vec<i64>> {
        self.write_tx(|tx| tx.set_threads_muted(thread_ids, muted, muted_at))
    }

    pub fn muted_inbox_uids(&self, mailbox_id: i64, uids: &[u32]) -> Result<Vec<(u32, i64, i64)>> {
        if uids.is_empty() {
            return Ok(Vec::new());
        }
        let connection = self.read();
        let mut results = Vec::new();
        for chunk in uids.chunks(THREAD_LOOKUP_CHUNK_SIZE) {
            let mut values: Vec<Box<dyn ToSql>> = Vec::with_capacity(chunk.len() + 1);
            values.push(Box::new(mailbox_id));
            let in_list = bound_list(chunk, &mut values);
            let sql = format!(
                "SELECT em.uid, em.email_id, e.thread_id
                 FROM email_mailbox em
                 JOIN email e ON e.id = em.email_id
                 JOIN thread t ON t.id = e.thread_id
                 WHERE em.mailbox_id = ?1
                   AND em.uid IN ({in_list})
                   AND t.is_muted = 1"
            );
            let mut statement = connection.prepare(&sql).storage()?;
            let rows = statement
                .query_map(params_from_iter(values.iter()), |row| {
                    Ok((
                        row.get::<_, u32>(0)?,
                        row.get::<_, i64>(1)?,
                        row.get::<_, i64>(2)?,
                    ))
                })
                .storage()?;
            for row in rows {
                results.push(row.storage()?);
            }
        }
        Ok(results)
    }

    pub fn thread_summaries_by_ids(
        &self,
        thread_ids: &[i64],
        account_id: Option<&str>,
        preferred_mailbox_id: Option<i64>,
    ) -> Result<Vec<ThreadSummary>> {
        if thread_ids.is_empty() {
            return Ok(Vec::new());
        }

        let mut seen_ids = HashSet::with_capacity(thread_ids.len());
        let unique_thread_ids: Vec<i64> = thread_ids
            .iter()
            .copied()
            .filter(|id| seen_ids.insert(*id))
            .collect();
        if unique_thread_ids.is_empty() {
            return Ok(Vec::new());
        }

        let account_id = account_id.map(str::trim).filter(|id| !id.is_empty());
        let connection = self.read();
        let mut by_thread: HashMap<i64, (u8, ThreadSummary)> =
            HashMap::with_capacity(unique_thread_ids.len());

        for chunk in unique_thread_ids.chunks(THREAD_LOOKUP_CHUNK_SIZE) {
            let mut values: Vec<Box<dyn ToSql>> = Vec::with_capacity(chunk.len() + 1);
            let placeholders = bound_list(chunk, &mut values);
            let account_sql = match account_id {
                Some(account_id) => {
                    let index = values.len() + 1;
                    values.push(Box::new(account_id.to_owned()));
                    format!("\n               AND mt.account_id = ?{index}")
                }
                None => String::new(),
            };
            let sql = format!(
                "SELECT {THREADED_SUMMARY_COLUMNS}, mt.unified, {SCOPED_EMAIL_COLUMNS}
                 FROM mailbox_thread mt
                 JOIN mailbox m ON m.id = mt.mailbox_id
                 JOIN email e ON e.id = mt.latest_email_id
                 LEFT JOIN email_mailbox em ON em.mailbox_id = mt.mailbox_id AND em.email_id = e.id
                 WHERE mt.thread_id IN ({placeholders})
                   AND (m.role IS NULL OR m.role = 'inbox')
                   AND (mt.unified = 0 OR mt.remind_at IS NULL){account_sql}"
            );
            let mut statement = connection.prepare(&sql).storage()?;
            let rows = statement
                .query_map(params_from_iter(values.iter()), |row| {
                    let unified: bool = row.get(15)?;
                    let summary = thread_summary_from_row(row, 0, 16)?;
                    Ok((unified, summary))
                })
                .storage()?;

            for row in rows {
                let (unified, summary) = row.storage()?;
                let priority = if preferred_mailbox_id == Some(summary.mailbox_id) {
                    0
                } else if unified {
                    1
                } else {
                    2
                };
                match by_thread.get_mut(&summary.thread_id) {
                    Some((existing_priority, existing_summary)) => {
                        if priority < *existing_priority
                            || (priority == *existing_priority
                                && summary.mailbox_id < existing_summary.mailbox_id)
                        {
                            *existing_priority = priority;
                            *existing_summary = summary;
                        }
                    }
                    None => {
                        by_thread.insert(summary.thread_id, (priority, summary));
                    }
                }
            }
        }

        let mut threads: Vec<ThreadSummary> = by_thread
            .into_values()
            .map(|(_, summary)| summary)
            .collect();
        threads.sort_by(|a, b| {
            b.last_received_at
                .cmp(&a.last_received_at)
                .then_with(|| b.thread_id.cmp(&a.thread_id))
        });
        hydrate_attachments(&connection, QueryGrouping::Threaded, &mut threads)?;
        Ok(threads)
    }

    /// Projects read-time virtual burst bundles over `mailbox_thread` without mutating
    /// underlying RFC threads, `mailbox_thread` rows, or IMAP UIDs.
    pub fn list_inbox_items(
        &self,
        scope: ThreadScope,
        filter: &ThreadFilter,
        category: Option<Category>,
        cursor: Option<&str>,
        limit: u32,
        config: &BurstBundleConfig,
    ) -> Result<InboxListPage> {
        self.list_inbox_items_with_grouping(scope, filter, category, cursor, limit, config, true)
    }

    #[allow(clippy::too_many_arguments)]
    pub fn list_inbox_items_with_grouping(
        &self,
        scope: ThreadScope,
        filter: &ThreadFilter,
        category: Option<Category>,
        cursor: Option<&str>,
        limit: u32,
        config: &BurstBundleConfig,
        group_by_thread: bool,
    ) -> Result<InboxListPage> {
        let (page, _) = self.list_inbox_items_inner_with_grouping(
            scope,
            filter,
            category,
            cursor,
            limit,
            config,
            group_by_thread,
        )?;
        Ok(page)
    }

    #[cfg(test)]
    fn list_inbox_items_inner(
        &self,
        scope: ThreadScope,
        filter: &ThreadFilter,
        category: Option<Category>,
        cursor: Option<&str>,
        limit: u32,
        config: &BurstBundleConfig,
    ) -> Result<(InboxListPage, bool)> {
        self.list_inbox_items_inner_with_grouping(
            scope, filter, category, cursor, limit, config, true,
        )
    }

    #[allow(clippy::too_many_arguments)]
    fn list_inbox_items_inner_with_grouping(
        &self,
        scope: ThreadScope,
        filter: &ThreadFilter,
        category: Option<Category>,
        cursor: Option<&str>,
        limit: u32,
        config: &BurstBundleConfig,
        group_by_thread: bool,
    ) -> Result<(InboxListPage, bool)> {
        if limit == 0 {
            return Ok((
                InboxListPage {
                    items: Vec::new(),
                    next_cursor: None,
                    raw_thread_count: 0,
                },
                false,
            ));
        }

        let sort_order = effective_sort_order(scope, filter);
        let grouping = QueryGrouping::from_grouped(group_by_thread);
        let query_inbox_entries = |connection: &rusqlite::Connection,
                                   cursor_pos: &CursorPos,
                                   fetch_limit: u32|
         -> Result<Vec<RawBurstEntry>> {
            let mut entries = Vec::new();
            let run_phase = |bucket_filter: BucketFilter,
                             phase_cursor: &CursorPos,
                             phase_limit: u32,
                             entries: &mut Vec<RawBurstEntry>|
             -> Result<()> {
                let (sql, values) = build_list_query(
                    grouping,
                    scope,
                    filter,
                    category,
                    phase_cursor,
                    phase_limit,
                    bucket_filter,
                    &["COALESCE(e.signals, 0)", "e.list_id"],
                );
                with_filtered_statement(connection, filter, &sql, |statement| {
                    let rows = statement
                        .query_map(params_from_iter(values.iter()), |row| {
                            let row_id: i64 = row.get(0)?;
                            let signals_bits: i64 = row.get(16)?;
                            let list_id: Option<String> = row.get(17)?;
                            let thread = thread_summary_from_row(row, 1, 18)?;
                            let cursor_pos =
                                cursor_pos_for_thread(scope, sort_order, &thread, row_id);
                            Ok(RawBurstEntry {
                                cursor_pos,
                                thread,
                                signals: SendingSignals::from_bits(signals_bits),
                                list_id,
                            })
                        })
                        .storage()?;
                    for row in rows {
                        entries.push(row.storage()?);
                    }
                    Ok(())
                })
            };

            if let Some(phases) = bucket_phases(scope, sort_order, cursor_pos) {
                for (bucket_filter, phase_cursor) in phases {
                    let remaining = fetch_limit.saturating_sub(entries.len() as u32);
                    if remaining == 0 {
                        break;
                    }
                    run_phase(bucket_filter, &phase_cursor, remaining, &mut entries)?;
                }
            } else {
                run_phase(BucketFilter::None, cursor_pos, fetch_limit, &mut entries)?;
            }
            Ok(entries)
        };

        let connection = self.read();
        let initial_cursor = parse_cursor(scope, sort_order, cursor);
        let mut entries =
            query_inbox_entries(&connection, &initial_cursor, limit.saturating_add(1))?;
        let mut has_more = entries.len() > limit as usize;
        let peeked_row = if has_more { entries.pop() } else { None };

        hydrate_attachments(
            &connection,
            QueryGrouping::from_grouped(group_by_thread),
            entries.iter_mut().map(|e| &mut e.thread),
        )?;

        let sort_disables_burst_bundling =
            scope != ThreadScope::Snoozed && sort_order != ThreadSortOrder::NewestFirst;
        if !group_by_thread || scope_disables_burst_bundling(scope) || sort_disables_burst_bundling
        {
            let raw_thread_count = entries.len() as u32;
            let next_cursor = has_more
                .then(|| {
                    entries
                        .last()
                        .and_then(|entry| format_cursor(scope, sort_order, &entry.cursor_pos))
                })
                .flatten();
            let items = entries
                .into_iter()
                .map(|entry| InboxListItem::SingleThread {
                    thread: Box::new(entry.thread),
                })
                .collect();
            return Ok((
                InboxListPage {
                    items,
                    next_cursor,
                    raw_thread_count,
                },
                false,
            ));
        }

        let window_ms = config.window_ms.max(60_000);
        let min_threads = config.min_threads.max(2) as usize;
        let unbundled_ids: HashSet<&str> = config
            .unbundled_bundle_ids
            .iter()
            .map(String::as_str)
            .collect();
        let instant_streams = InstantStreamIndex::from_config(config);
        let eligible_stream = |entry: &RawBurstEntry| -> Option<(String, String)> {
            if is_burst_bypass_thread(&entry.thread) {
                return None;
            }
            entry_stream_identity(entry).filter(|(stream_key, _)| {
                !instant_streams.is_instant(&entry.thread.account_id, stream_key)
            })
        };

        // Cross-account & cross-mailbox isolated active clusters keyed by (account_id, mailbox_id, stream_key)
        let mut active_clusters: HashMap<(String, i64, String), usize> = HashMap::new();
        let mut clusters: Vec<BurstCluster> = Vec::new();

        for (index, entry) in entries.iter().enumerate() {
            let Some((stream_key, stream_label)) = eligible_stream(entry) else {
                continue;
            };
            let thread = &entry.thread;
            let group_key = (
                thread.account_id.clone(),
                thread.mailbox_id,
                stream_key.clone(),
            );
            let ts = thread.last_received_at;

            if let Some(&cluster_idx) = active_clusters.get(&group_key) {
                let cluster = &mut clusters[cluster_idx];
                if cluster.window_end.saturating_sub(ts) <= window_ms {
                    cluster.window_start = cluster.window_start.min(ts);
                    cluster.indices.push(index);
                    continue;
                }
            }

            let new_idx = clusters.len();
            clusters.push(BurstCluster {
                stream_key,
                stream_label,
                account_id: thread.account_id.clone(),
                mailbox_id: thread.mailbox_id,
                window_end: ts,
                window_start: ts,
                indices: vec![index],
            });
            active_clusters.insert(group_key, new_idx);
        }

        // Bounded boundary lookahead: only runs when older rows remain AND at least one active
        // burst cluster at the tail of the page can still accept rows within `window_ms`.
        let mut did_lookahead = false;
        let mut open_clusters: HashMap<(String, i64, String), usize> = HashMap::new();
        if has_more && let Some(tail_ts) = entries.last().map(|entry| entry.thread.last_received_at)
        {
            for (group_key, &cluster_idx) in &active_clusters {
                let cluster = &clusters[cluster_idx];
                if cluster.window_end.saturating_sub(tail_ts) <= window_ms {
                    open_clusters.insert(group_key.clone(), cluster_idx);
                }
            }
        }

        let earliest_open_cutoff = open_clusters
            .values()
            .map(|&idx| clusters[idx].window_end.saturating_sub(window_ms))
            .min();

        if let (Some(peeked), Some(mut min_cutoff)) = (peeked_row, earliest_open_cutoff)
            && peeked.thread.last_received_at >= min_cutoff
        {
            did_lookahead = true;
            let extra_rows =
                query_inbox_entries(&connection, &peeked.cursor_pos, MAX_BURST_LOOKAHEAD_ROWS)?;
            let lookahead_has_more = extra_rows.len() as u32 == MAX_BURST_LOOKAHEAD_ROWS;
            let mut lookahead_candidates =
                Vec::with_capacity((MAX_BURST_LOOKAHEAD_ROWS as usize).min(1 + extra_rows.len()));
            lookahead_candidates.push(peeked);
            lookahead_candidates.extend(
                extra_rows
                    .into_iter()
                    .take(MAX_BURST_LOOKAHEAD_ROWS.saturating_sub(1) as usize),
            );

            let base_len = entries.len();
            let lookahead_total = lookahead_candidates.len();
            let mut consumed_len = 0usize;

            for i in 0..lookahead_total {
                let candidate = &lookahead_candidates[i];
                let ts = candidate.thread.last_received_at;
                if ts < min_cutoff {
                    break;
                }
                let matches_open = eligible_stream(candidate)
                    .and_then(|(stream_key, _)| {
                        let group_key = (
                            candidate.thread.account_id.clone(),
                            candidate.thread.mailbox_id,
                            stream_key,
                        );
                        open_clusters
                            .get(&group_key)
                            .copied()
                            .filter(|&cluster_idx| {
                                clusters[cluster_idx].window_end.saturating_sub(ts) <= window_ms
                            })
                    })
                    .is_some();

                if matches_open {
                    for (j, entry) in lookahead_candidates[consumed_len..=i].iter().enumerate() {
                        let entry_idx = base_len + consumed_len + j;
                        if let Some((stream_key, stream_label)) = eligible_stream(entry) {
                            let group_key = (
                                entry.thread.account_id.clone(),
                                entry.thread.mailbox_id,
                                stream_key.clone(),
                            );
                            let entry_ts = entry.thread.last_received_at;
                            let joined = if let Some(&cluster_idx) = active_clusters.get(&group_key)
                            {
                                let cluster = &mut clusters[cluster_idx];
                                if cluster.window_end.saturating_sub(entry_ts) <= window_ms {
                                    cluster.window_start = cluster.window_start.min(entry_ts);
                                    cluster.indices.push(entry_idx);
                                    true
                                } else {
                                    false
                                }
                            } else {
                                false
                            };
                            if !joined {
                                let new_idx = clusters.len();
                                clusters.push(BurstCluster {
                                    stream_key,
                                    stream_label,
                                    account_id: entry.thread.account_id.clone(),
                                    mailbox_id: entry.thread.mailbox_id,
                                    window_end: entry_ts,
                                    window_start: entry_ts,
                                    indices: vec![entry_idx],
                                });
                                active_clusters.insert(group_key.clone(), new_idx);
                                open_clusters.insert(group_key, new_idx);
                                min_cutoff = min_cutoff.min(entry_ts.saturating_sub(window_ms));
                            }
                        }
                    }
                    consumed_len = i + 1;
                }
            }

            entries.extend(lookahead_candidates.into_iter().take(consumed_len));
            if consumed_len > 0 {
                hydrate_attachments(
                    &connection,
                    QueryGrouping::Threaded,
                    entries[base_len..].iter_mut().map(|e| &mut e.thread),
                )?;
            }
            has_more = (consumed_len < lookahead_total) || lookahead_has_more;
        }

        let raw_thread_count = entries.len() as u32;
        let next_cursor = has_more
            .then(|| {
                entries
                    .last()
                    .and_then(|entry| format_cursor(scope, sort_order, &entry.cursor_pos))
            })
            .flatten();

        // Map anchor index -> finalized BurstBundle, and mark non-anchor members as absorbed
        let mut bundle_by_anchor: HashMap<usize, InboxListItem> = HashMap::new();
        let mut absorbed: HashSet<usize> = HashSet::new();

        for cluster in clusters {
            if cluster.indices.len() < min_threads {
                continue;
            }
            let unbundle_key =
                stream_unbundle_key(&cluster.account_id, cluster.mailbox_id, &cluster.stream_key);
            let bundle_id = format!("{unbundle_key}:{}", cluster.window_start);
            if unbundled_ids.contains(unbundle_key.as_str())
                || unbundled_ids.contains(bundle_id.as_str())
            {
                continue;
            }
            let anchor = cluster.indices[0];
            for &member_idx in &cluster.indices[1..] {
                absorbed.insert(member_idx);
            }
            bundle_by_anchor.insert(anchor, build_burst_bundle(bundle_id, cluster, &entries));
        }

        let mut items = Vec::with_capacity(entries.len().saturating_sub(absorbed.len()));
        for (index, entry) in entries.into_iter().enumerate() {
            if absorbed.contains(&index) {
                continue;
            }
            if let Some(bundle) = bundle_by_anchor.remove(&index) {
                items.push(bundle);
            } else {
                items.push(InboxListItem::SingleThread {
                    thread: Box::new(entry.thread),
                });
            }
        }

        Ok((
            InboxListPage {
                items,
                next_cursor,
                raw_thread_count,
            },
            did_lookahead,
        ))
    }

    /// Loads a single live `InboxListItem::BurstBundle` directly from SQLite for
    /// `(account_id, mailbox_id, stream_key, bundle_id)` without any page-size cap,
    /// preserving the exact burst clustering, bypass exclusions, and config rules of
    /// `list_inbox_items`.
    pub fn get_burst_bundle(
        &self,
        account_id: &str,
        mailbox_id: i64,
        stream_key: &str,
        bundle_id: &str,
        category: Option<Category>,
        config: &BurstBundleConfig,
    ) -> Result<Option<InboxListItem>> {
        let unbundle_key = stream_unbundle_key(account_id, mailbox_id, stream_key);
        if config
            .unbundled_bundle_ids
            .iter()
            .any(|id| id == bundle_id || id == &unbundle_key)
            || config.is_stream_instant(account_id, stream_key)
        {
            return Ok(None);
        }

        let expected_prefix = format!("burst:{account_id}:{mailbox_id}:{stream_key}:");
        let Some(target_window_start) = bundle_id
            .strip_prefix(&expected_prefix)
            .and_then(|ts| ts.parse::<i64>().ok())
        else {
            return Ok(None);
        };

        let window_ms = config.window_ms.max(60_000);
        let min_threads = config.min_threads.max(2) as usize;
        let min_last_received_at = target_window_start.saturating_sub(window_ms);

        let connection = self.read();
        let sql = get_burst_bundle_sql(category);
        let mut statement = connection.prepare_cached(&sql).storage()?;
        let entries: Vec<RawBurstEntry> = match category {
            Some(cat) => statement.query_map(
                params![
                    mailbox_id,
                    account_id,
                    stream_key,
                    min_last_received_at,
                    cat.code()
                ],
                map_raw_burst_entry,
            ),
            None => statement.query_map(
                params![mailbox_id, account_id, stream_key, min_last_received_at],
                map_raw_burst_entry,
            ),
        }
        .storage()?
        .collect::<rusqlite::Result<_>>()
        .storage()?;

        if let Some(bundle) = resolve_burst_bundle_from_entries(
            &connection,
            entries,
            stream_key,
            bundle_id,
            window_ms,
            min_threads,
        )? {
            return Ok(Some(bundle));
        }

        if !has_legacy_null_stream_key_rows(
            &connection,
            mailbox_id,
            account_id,
            min_last_received_at,
            category,
        )? {
            return Ok(None);
        }

        let fallback_sql = get_burst_bundle_legacy_fallback_sql(category);
        let mut fallback_stmt = connection.prepare_cached(&fallback_sql).storage()?;
        let fallback_entries: Vec<RawBurstEntry> = match category {
            Some(cat) => fallback_stmt.query_map(
                params![mailbox_id, account_id, min_last_received_at, cat.code()],
                map_raw_burst_entry,
            ),
            None => fallback_stmt.query_map(
                params![mailbox_id, account_id, min_last_received_at],
                map_raw_burst_entry,
            ),
        }
        .storage()?
        .collect::<rusqlite::Result<_>>()
        .storage()?;

        resolve_burst_bundle_from_entries(
            &connection,
            fallback_entries,
            stream_key,
            bundle_id,
            window_ms,
            min_threads,
        )
    }

    pub fn thread_category(&self, mailbox_id: i64, thread_id: i64) -> Result<Option<Category>> {
        let connection = self.read();
        let mut statement = connection
            .prepare_cached(
                "SELECT category FROM mailbox_thread WHERE mailbox_id = ?1 AND thread_id = ?2 LIMIT 1",
            )
            .storage()?;
        statement
            .query_row(params![mailbox_id, thread_id], |row| {
                Ok(Category::from_code(row.get(0)?))
            })
            .optional()
            .storage()
    }

    pub fn thread_emails(
        &self,
        thread_id: i64,
        context_mailbox_id: Option<i64>,
    ) -> Result<Vec<EmailSummary>> {
        let connection = self.read();
        let mut statement = connection
            .prepare_cached(&format!(
                "SELECT {SCOPED_EMAIL_COLUMNS} FROM email e
                 LEFT JOIN email_mailbox em ON em.mailbox_id = ?2 AND em.email_id = e.id
                 WHERE e.thread_id = ?1 AND EXISTS (
                   SELECT 1 FROM email_mailbox xm JOIN mailbox m ON m.id = xm.mailbox_id
                   WHERE xm.email_id = e.id
                     AND (xm.mailbox_id = ?2 OR m.role IS NULL OR m.role NOT IN ('trash', 'junk')))
                 ORDER BY e.received_at"
            ))
            .storage()?;
        statement
            .query_map(
                params![thread_id, context_mailbox_id.unwrap_or(NO_MAILBOX)],
                |row| email_from_row(row, 0),
            )
            .storage()?
            .collect::<rusqlite::Result<_>>()
            .storage()
    }
}

struct RawBurstEntry {
    cursor_pos: CursorPos,
    thread: ThreadSummary,
    signals: SendingSignals,
    list_id: Option<String>,
}

struct BurstCluster {
    stream_key: String,
    stream_label: String,
    account_id: String,
    mailbox_id: i64,
    window_end: i64,
    window_start: i64,
    indices: Vec<usize>,
}

fn burst_category_sql(category: Option<Category>, param_index: usize) -> String {
    match category {
        Some(_) => format!("mt.category = ?{param_index}"),
        None => "COALESCE(mt.category, 0) != 0".to_owned(),
    }
}

fn get_burst_bundle_sql(category: Option<Category>) -> String {
    let category_sql = burst_category_sql(category, 5);
    format!(
        "WITH candidate_threads AS (
           SELECT e.id AS email_id, e.thread_id AS thread_id
           FROM email e
           WHERE e.account_id = ?2
             AND e.stream_key = ?3
             AND e.received_at >= ?4
           UNION
           SELECT mt.latest_email_id AS email_id, mt.thread_id AS thread_id
           FROM reminder r
           CROSS JOIN email re ON re.id = r.email_id
           CROSS JOIN mailbox_thread mt
             ON mt.mailbox_id = ?1
            AND mt.thread_id = re.thread_id
           CROSS JOIN email e ON e.id = mt.latest_email_id
           WHERE r.surfaced_at IS NOT NULL
             AND r.remind_at >= ?4
             AND e.received_at < ?4
             AND e.account_id = ?2
             AND e.stream_key = ?3
         )
         SELECT mt.thread_id, mt.mailbox_id, mt.message_count, mt.unread_count, mt.is_flagged,
           mt.is_pinned, mt.pinned_at, mt.is_muted, mt.has_attachment, mt.last_received_at, mt.category,
           mt.remind_at, mt.reminded, mt.reminder_kind, mt.bypass_signals, COALESCE(e.signals, 0), e.list_id, {SCOPED_EMAIL_COLUMNS}
         FROM candidate_threads ct
         CROSS JOIN mailbox_thread mt
           ON mt.mailbox_id = ?1
          AND mt.thread_id = ct.thread_id
          AND mt.latest_email_id = ct.email_id
         CROSS JOIN email e ON e.id = ct.email_id
         LEFT JOIN email_mailbox em ON em.mailbox_id = mt.mailbox_id AND em.email_id = e.id
         WHERE {category_sql}
           AND COALESCE(mt.bypass_signals, 0) = 0
           AND mt.is_pinned = 0
           AND mt.last_received_at >= ?4
         ORDER BY mt.last_received_at DESC, mt.rowid DESC"
    )
}

fn get_burst_bundle_legacy_fallback_sql(category: Option<Category>) -> String {
    let category_sql = burst_category_sql(category, 4);
    format!(
        "SELECT mt.thread_id, mt.mailbox_id, mt.message_count, mt.unread_count, mt.is_flagged,
           mt.is_pinned, mt.pinned_at, mt.is_muted, mt.has_attachment, mt.last_received_at, mt.category,
           mt.remind_at, mt.reminded, mt.reminder_kind, mt.bypass_signals, COALESCE(e.signals, 0), e.list_id, {SCOPED_EMAIL_COLUMNS}
         FROM mailbox_thread mt
         JOIN email e ON e.id = mt.latest_email_id
         LEFT JOIN email_mailbox em ON em.mailbox_id = mt.mailbox_id AND em.email_id = e.id
         WHERE mt.mailbox_id = ?1
           AND e.account_id = ?2
           AND {category_sql}
           AND COALESCE(mt.bypass_signals, 0) = 0
           AND mt.is_pinned = 0
           AND mt.last_received_at >= ?3
         ORDER BY mt.last_received_at DESC, mt.rowid DESC"
    )
}

fn has_legacy_null_stream_key_rows(
    connection: &rusqlite::Connection,
    mailbox_id: i64,
    account_id: &str,
    min_last_received_at: i64,
    category: Option<Category>,
) -> Result<bool> {
    let category_sql = burst_category_sql(category, 4);
    let sql = format!(
        "SELECT EXISTS (
           SELECT 1
           FROM mailbox_thread mt
           JOIN email e ON e.id = mt.latest_email_id
           WHERE mt.mailbox_id = ?1
             AND e.account_id = ?2
             AND {category_sql}
             AND COALESCE(mt.bypass_signals, 0) = 0
             AND mt.last_received_at >= ?3
             AND e.stream_key IS NULL
         )"
    );
    let mut statement = connection.prepare_cached(&sql).storage()?;
    match category {
        Some(cat) => statement.query_row(
            params![mailbox_id, account_id, min_last_received_at, cat.code()],
            |row| row.get::<_, bool>(0),
        ),
        None => statement.query_row(
            params![mailbox_id, account_id, min_last_received_at],
            |row| row.get::<_, bool>(0),
        ),
    }
    .storage()
}

fn map_raw_burst_entry(row: &rusqlite::Row<'_>) -> rusqlite::Result<RawBurstEntry> {
    let signals_bits: i64 = row.get(15)?;
    let list_id: Option<String> = row.get(16)?;
    let thread = thread_summary_from_row(row, 0, 17)?;
    Ok(RawBurstEntry {
        cursor_pos: CursorPos::None,
        thread,
        signals: SendingSignals::from_bits(signals_bits),
        list_id,
    })
}

impl WriteTx<'_> {
    pub fn set_threads_muted(
        &mut self,
        thread_ids: &[i64],
        muted: bool,
        muted_at: Option<i64>,
    ) -> Result<Vec<i64>> {
        if thread_ids.is_empty() {
            return Ok(Vec::new());
        }
        let muted_flag: i64 = if muted { 1 } else { 0 };
        let muted_ts: Option<i64> = if muted { muted_at } else { None };
        let mut changed_mailboxes = HashSet::new();
        for chunk in thread_ids.chunks(THREAD_LOOKUP_CHUNK_SIZE) {
            let mut update_values: Vec<Box<dyn ToSql>> = Vec::with_capacity(chunk.len() + 2);
            update_values.push(Box::new(muted_flag));
            update_values.push(Box::new(muted_ts));
            let in_list = bound_list(chunk, &mut update_values);
            self.transaction
                .prepare(&format!(
                    "UPDATE thread SET is_muted = ?1, muted_at = ?2 WHERE id IN ({in_list})"
                ))
                .storage()?
                .execute(params_from_iter(update_values.iter()))
                .storage()?;

            let mut mt_values: Vec<Box<dyn ToSql>> = Vec::with_capacity(chunk.len() + 1);
            mt_values.push(Box::new(muted_flag));
            let mt_in_list = bound_list(chunk, &mut mt_values);
            self.transaction
                .prepare(&format!(
                    "UPDATE mailbox_thread SET is_muted = ?1 WHERE thread_id IN ({mt_in_list})"
                ))
                .storage()?
                .execute(params_from_iter(mt_values.iter()))
                .storage()?;

            let mut em_values: Vec<Box<dyn ToSql>> = Vec::with_capacity(chunk.len() + 1);
            em_values.push(Box::new(muted_flag));
            let em_in_list = bound_list(chunk, &mut em_values);
            self.transaction
                .prepare(&format!(
                    "UPDATE email_mailbox SET is_muted = ?1
                     WHERE email_id IN (SELECT id FROM email WHERE thread_id IN ({em_in_list}))"
                ))
                .storage()?
                .execute(params_from_iter(em_values.iter()))
                .storage()?;

            let mut lookup_values: Vec<Box<dyn ToSql>> = Vec::with_capacity(chunk.len());
            let lookup_in = bound_list(chunk, &mut lookup_values);
            let mut stmt = self
                .transaction
                .prepare(&format!(
                    "SELECT DISTINCT mailbox_id FROM mailbox_thread WHERE thread_id IN ({lookup_in})"
                ))
                .storage()?;
            let rows = stmt
                .query_map(params_from_iter(lookup_values.iter()), |row| {
                    row.get::<_, i64>(0)
                })
                .storage()?;
            for row in rows {
                changed_mailboxes.insert(row.storage()?);
            }
        }
        Ok(changed_mailboxes.into_iter().collect())
    }

    pub fn unmute_threads_for_emails(&mut self, email_ids: &[i64]) -> Result<Vec<i64>> {
        if email_ids.is_empty() {
            return Ok(Vec::new());
        }
        let mut muted_thread_ids = HashSet::new();
        for chunk in email_ids.chunks(THREAD_LOOKUP_CHUNK_SIZE) {
            let mut values: Vec<Box<dyn ToSql>> = Vec::with_capacity(chunk.len());
            let in_list = bound_list(chunk, &mut values);
            let mut stmt = self
                .transaction
                .prepare(&format!(
                    "SELECT DISTINCT e.thread_id
                     FROM email e
                     JOIN thread t ON t.id = e.thread_id
                     WHERE e.id IN ({in_list}) AND t.is_muted = 1"
                ))
                .storage()?;
            let rows = stmt
                .query_map(params_from_iter(values.iter()), |row| row.get::<_, i64>(0))
                .storage()?;
            for row in rows {
                muted_thread_ids.insert(row.storage()?);
            }
        }
        if muted_thread_ids.is_empty() {
            return Ok(Vec::new());
        }
        let ids: Vec<i64> = muted_thread_ids.into_iter().collect();
        self.set_threads_muted(&ids, false, None)
    }

    pub fn thread_account_id(&self, thread_id: i64) -> Result<Option<String>> {
        self.transaction
            .prepare_cached("SELECT account_id FROM thread WHERE id = ?1")
            .storage()?
            .query_row([thread_id], |row| row.get(0))
            .optional()
            .storage()
    }

    pub fn thread_email_ids(&self, mailbox_id: i64, thread_id: i64) -> Result<Vec<i64>> {
        let mut statement = self
            .transaction
            .prepare_cached(
                "SELECT em.email_id
                 FROM email_mailbox em
                 JOIN email e ON e.id = em.email_id
                 WHERE em.mailbox_id = ?1 AND e.thread_id = ?2",
            )
            .storage()?;
        statement
            .query_map(params![mailbox_id, thread_id], |row| row.get(0))
            .storage()?
            .collect::<rusqlite::Result<_>>()
            .storage()
    }
}

fn resolve_burst_bundle_from_entries(
    connection: &rusqlite::Connection,
    mut entries: Vec<RawBurstEntry>,
    stream_key: &str,
    bundle_id: &str,
    window_ms: i64,
    min_threads: usize,
) -> Result<Option<InboxListItem>> {
    // Filter to rows belonging to the requested stream_key before hydrating attachments.
    entries.retain(|entry| entry_stream_identity(entry).is_some_and(|(key, _)| key == stream_key));
    if entries.is_empty() {
        return Ok(None);
    }

    hydrate_attachments(
        connection,
        QueryGrouping::Threaded,
        entries.iter_mut().map(|e| &mut e.thread),
    )?;

    let mut clusters: Vec<BurstCluster> = Vec::new();
    for (index, entry) in entries.iter().enumerate() {
        if is_burst_bypass_thread(&entry.thread) {
            continue;
        }
        let Some((key, label)) = entry_stream_identity(entry) else {
            continue;
        };
        if key != stream_key {
            continue;
        }

        let thread = &entry.thread;
        let ts = thread.last_received_at;
        if let Some(cluster) = clusters.last_mut()
            && cluster.window_end.saturating_sub(ts) <= window_ms
        {
            cluster.window_start = cluster.window_start.min(ts);
            cluster.indices.push(index);
            continue;
        }

        clusters.push(BurstCluster {
            stream_key: key,
            stream_label: label,
            account_id: thread.account_id.clone(),
            mailbox_id: thread.mailbox_id,
            window_end: ts,
            window_start: ts,
            indices: vec![index],
        });
    }

    for cluster in clusters {
        if cluster.indices.len() < min_threads {
            continue;
        }
        let unbundle_key =
            stream_unbundle_key(&cluster.account_id, cluster.mailbox_id, &cluster.stream_key);
        let candidate_id = format!("{unbundle_key}:{}", cluster.window_start);
        if candidate_id == bundle_id {
            return Ok(Some(build_burst_bundle(candidate_id, cluster, &entries)));
        }
    }

    Ok(None)
}

fn hydrate_attachments<'a>(
    connection: &rusqlite::Connection,
    grouping: QueryGrouping,
    threads: impl IntoIterator<Item = &'a mut ThreadSummary>,
) -> Result<()> {
    let lookup_key = |thread: &ThreadSummary| match grouping {
        QueryGrouping::Threaded => thread.thread_id,
        QueryGrouping::Unthreaded => thread.latest.id,
    };
    let mut threads: Vec<&mut ThreadSummary> = threads.into_iter().collect();
    let attachment_keys: Vec<i64> = threads
        .iter()
        .filter(|thread| thread.has_attachment)
        .map(|thread| lookup_key(thread))
        .collect::<HashSet<_>>()
        .into_iter()
        .collect();
    if attachment_keys.is_empty() {
        return Ok(());
    }
    let mut by_key: HashMap<i64, Vec<ThreadAttachmentPreview>> = HashMap::new();
    let mut seen_by_key: HashMap<i64, HashSet<(String, String)>> = HashMap::new();
    for chunk in attachment_keys.chunks(ATTACHMENT_HYDRATION_CHUNK_SIZE) {
        let placeholders = (1..=chunk.len())
            .map(|index| format!("?{index}"))
            .collect::<Vec<_>>()
            .join(", ");
        let sql = match grouping {
            QueryGrouping::Threaded => format!(
                "SELECT e.thread_id, e.id, eb.attachments_json
                 FROM email e
                 JOIN email_body_meta eb ON eb.email_id = e.id
                 WHERE e.thread_id IN ({placeholders})
                   AND e.has_attachment = 1
                 ORDER BY e.received_at DESC, e.id DESC"
            ),
            QueryGrouping::Unthreaded => format!(
                "SELECT e.id, e.id, eb.attachments_json
                 FROM email e
                 JOIN email_body_meta eb ON eb.email_id = e.id
                 WHERE e.id IN ({placeholders})
                   AND e.has_attachment = 1"
            ),
        };
        let mut attach_stmt = connection.prepare(&sql).storage()?;
        let rows = attach_stmt
            .query_map(params_from_iter(chunk.iter()), |row| {
                Ok((
                    row.get::<_, i64>(0)?,
                    row.get::<_, i64>(1)?,
                    row.get::<_, String>(2)?,
                ))
            })
            .storage()?;
        for row in rows {
            let (group_key, email_id, json) = row.storage()?;
            let list = by_key.entry(group_key).or_default();
            if list.len() >= MAX_THREAD_ATTACHMENT_PREVIEWS {
                continue;
            }
            let seen = seen_by_key.entry(group_key).or_default();
            if let Ok(parsed) = serde_json::from_str::<Vec<StoredAttachmentMeta>>(&json) {
                for (pos, item) in parsed.into_iter().enumerate() {
                    if list.len() >= MAX_THREAD_ATTACHMENT_PREVIEWS {
                        break;
                    }
                    if is_ignored_signature_mime(&item.mime_type) {
                        continue;
                    }
                    let filename = item.filename.trim().to_owned();
                    let mime_type = item.mime_type.trim().to_owned();
                    if filename.is_empty() && mime_type.is_empty() {
                        continue;
                    }
                    let dedup_key = (
                        filename.to_ascii_lowercase(),
                        mime_type.to_ascii_lowercase(),
                    );
                    if seen.insert(dedup_key) {
                        list.push(ThreadAttachmentPreview {
                            email_id,
                            index: item.index.unwrap_or(pos as u32),
                            filename,
                            mime_type,
                            size: item.size,
                        });
                    }
                }
            }
        }
    }
    for thread in &mut threads {
        if let Some(previews) = by_key.get(&lookup_key(thread)) {
            thread.attachments = previews.clone();
        }
    }
    Ok(())
}

struct InstantStreamIndex<'a> {
    global: HashSet<&'a str>,
    by_account: HashSet<(&'a str, &'a str)>,
}

impl<'a> InstantStreamIndex<'a> {
    fn from_config(config: &'a BurstBundleConfig) -> Self {
        let mut global = HashSet::new();
        let mut by_account = HashSet::new();
        for rule in &config.instant_stream_rules {
            match rule.account_id.as_deref() {
                Some(account_id) => {
                    by_account.insert((account_id, rule.stream_key.as_str()));
                }
                None => {
                    global.insert(rule.stream_key.as_str());
                }
            }
        }
        Self { global, by_account }
    }

    fn is_instant(&self, account_id: &str, stream_key: &str) -> bool {
        self.global.contains(stream_key) || self.by_account.contains(&(account_id, stream_key))
    }
}

fn is_burst_bypass_thread(thread: &ThreadSummary) -> bool {
    let has_calendar_attachment = thread.attachments.iter().any(|att| {
        let mime = att.mime_type.to_ascii_lowercase();
        let name = att.filename.to_ascii_lowercase();
        mime == "text/calendar" || mime == "application/ics" || name.ends_with(".ics")
    });

    // Strict bypass rules: never bundle Primary, persisted bypass signals
    // (OTP/verification, security alerts, calendar invites, human correspondents,
    // flagged, or user-replied threads), reminded threads, or calendar attachments.
    thread.category == Category::Primary
        || thread.bypass_signals.any()
        || thread.is_flagged
        || thread.is_pinned
        || thread.remind_at.is_some()
        || thread.reminded
        || thread.latest.is_answered
        || has_calendar_attachment
        || is_burst_bypass_subject_or_preview(
            thread.latest.subject.as_deref(),
            thread.latest.preview.as_deref(),
        )
}

fn entry_stream_identity(entry: &RawBurstEntry) -> Option<(String, String)> {
    let thread = &entry.thread;
    let primary_from = thread.latest.from.first();
    let sender_email = thread
        .latest
        .original_sender
        .as_deref()
        .or_else(|| primary_from.map(|addr| addr.email.as_str()));
    let sender_name = primary_from.and_then(|addr| addr.name.as_deref());

    let stream_key = thread
        .latest
        .stream_key
        .as_deref()
        .map(str::trim)
        .filter(|value| !value.is_empty())
        .map(str::to_owned)
        .or_else(|| {
            StreamKey::derive(
                entry.list_id.as_deref(),
                None,
                sender_email,
                thread.latest.subject.as_deref(),
                entry.signals,
            )
            .map(StreamKey::into_string)
        })?;
    let stream_label = stream_display_label(
        &stream_key,
        entry.list_id.as_deref(),
        sender_name,
        sender_email,
    );
    Some((stream_key, stream_label))
}

fn build_burst_bundle(
    bundle_id: String,
    cluster: BurstCluster,
    entries: &[RawBurstEntry],
) -> InboxListItem {
    let member_threads: Vec<ThreadSummary> = cluster
        .indices
        .iter()
        .map(|&idx| entries[idx].thread.clone())
        .collect();
    let unread_count = member_threads.iter().filter(|t| t.unread_count > 0).count() as u32;
    let total_count = member_threads.len() as u32;
    let summary_rollup = build_burst_summary_rollup(&member_threads);
    InboxListItem::BurstBundle {
        bundle_id,
        stream_key: cluster.stream_key,
        stream_label: cluster.stream_label,
        account_id: cluster.account_id,
        mailbox_id: cluster.mailbox_id,
        window_start: cluster.window_start,
        window_end: cluster.window_end,
        unread_count,
        total_count,
        summary_rollup,
        threads: member_threads,
    }
}

#[cfg(test)]
#[path = "../../../tests/mail_store/threads.rs"]
mod tests;
