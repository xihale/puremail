use std::collections::{HashMap, HashSet};

use mail_model::{
    BypassSignals, Category, EmailSummary, Result, ThreadAttachmentPreview, ThreadFilter,
    ThreadPage, ThreadScope, ThreadSummary,
};
use rusqlite::{ToSql, Transaction, params, params_from_iter};
use serde::Deserialize;

use crate::categories::{THREAD_BYPASS_SIGNALS, THREAD_CATEGORY};
use crate::{SCOPED_EMAIL_COLUMNS, StorageResult, Store, email_from_row};

const NO_MAILBOX: i64 = -1;
const MAX_THREAD_ATTACHMENT_PREVIEWS: usize = 10;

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
const REMINDERS: &str = "reminder r JOIN email x ON x.id = r.email_id
     JOIN email_mailbox rm ON rm.email_id = r.email_id
     WHERE x.thread_id = ?1 AND rm.mailbox_id = em.mailbox_id";

pub(crate) fn refresh_threads(transaction: &Transaction, thread_ids: &HashSet<i64>) -> Result<()> {
    let mut remove_stale = transaction
        .prepare_cached(
            "DELETE FROM mailbox_thread WHERE thread_id = ?1 AND mailbox_id NOT IN (
               SELECT em.mailbox_id FROM email_mailbox em JOIN email e ON e.id = em.email_id WHERE e.thread_id = ?1)",
        )
        .storage()?;
    let mut upsert = transaction
        .prepare_cached(&format!(
            "INSERT INTO mailbox_thread (mailbox_id, thread_id, account_id, unified, latest_email_id,
               last_received_at, message_count, unread_count, is_flagged, has_attachment, category,
               remind_at, reminded, bypass_signals)
             SELECT em.mailbox_id, e.thread_id, e.account_id, COALESCE(m.role = 'inbox', 0), e.id,
               max(MAX(e.received_at), COALESCE((SELECT MAX(r.remind_at) FROM {REMINDERS} AND r.surfaced_at IS NOT NULL), 0)),
               COUNT(*), SUM(1 - em.is_seen), SUM(em.is_flagged) > 0, SUM(e.has_attachment) > 0,
               {THREAD_CATEGORY},
               (SELECT MIN(r.remind_at) FROM {REMINDERS} AND r.surfaced_at IS NULL),
               EXISTS (SELECT 1 FROM {REMINDERS} AND r.surfaced_at IS NOT NULL AND rm.is_seen = 0),
               {THREAD_BYPASS_SIGNALS}
             FROM email e
             JOIN email_mailbox em ON em.email_id = e.id
             JOIN mailbox m ON m.id = em.mailbox_id
             WHERE e.thread_id = ?1
             GROUP BY em.mailbox_id
             ON CONFLICT (mailbox_id, thread_id) DO UPDATE SET
               unified = excluded.unified,
               latest_email_id = excluded.latest_email_id,
               last_received_at = excluded.last_received_at,
               message_count = excluded.message_count,
               unread_count = excluded.unread_count,
               is_flagged = excluded.is_flagged,
               has_attachment = excluded.has_attachment,
               category = excluded.category,
               remind_at = excluded.remind_at,
               reminded = excluded.reminded,
               bypass_signals = excluded.bypass_signals"
        ))
        .storage()?;
    let mut remove_empty = transaction
        .prepare_cached("DELETE FROM thread WHERE id = ?1 AND NOT EXISTS (SELECT 1 FROM email WHERE thread_id = ?1)")
        .storage()?;
    for thread_id in thread_ids {
        remove_stale.execute([thread_id]).storage()?;
        upsert.execute([thread_id]).storage()?;
        remove_empty.execute([thread_id]).storage()?;
    }
    Ok(())
}

fn parse_cursor(cursor: Option<&str>) -> (i64, i64) {
    cursor
        .and_then(|value| value.split_once(':'))
        .and_then(|(received_at, row_id)| Some((received_at.parse().ok()?, row_id.parse().ok()?)))
        .unwrap_or((i64::MAX, i64::MAX))
}

fn addressed_to_account(column: &str) -> String {
    format!(
        "EXISTS (SELECT 1 FROM email x JOIN email_mailbox xm ON xm.email_id = x.id
           JOIN account a ON a.id = x.account_id, json_each(x.{column}) j
           WHERE x.thread_id = mt.thread_id AND xm.mailbox_id = mt.mailbox_id
             AND lower(json_extract(j.value, '$.email')) = lower(a.email))"
    )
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

fn filter_sql(filter: &ThreadFilter, values: &mut Vec<Box<dyn ToSql>>) -> String {
    let any =
        |clauses: Vec<String>| (!clauses.is_empty()).then(|| format!("({})", clauses.join(" OR ")));
    let include = any([
        filter.unread.then(|| "mt.unread_count > 0".to_owned()),
        filter.flagged.then(|| "mt.is_flagged".to_owned()),
    ]
    .into_iter()
    .flatten()
    .collect());
    let addressed = any([
        filter.to_me.then(|| addressed_to_account("to_json")),
        filter.cc_me.then(|| addressed_to_account("cc_json")),
    ]
    .into_iter()
    .flatten()
    .collect());
    let accounts = (!filter.account_ids.is_empty()).then(|| {
        format!(
            "mt.account_id IN ({})",
            bound_list(&filter.account_ids, values)
        )
    });
    let criteria: Vec<String> = [
        include,
        addressed,
        filter
            .with_attachment
            .then(|| "mt.has_attachment".to_owned()),
        filter
            .since
            .map(|since| format!("mt.last_received_at >= {}", bound_list(&[since], values))),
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
            "(mt.thread_id IN ({}) OR ({criteria}))",
            bound_list(&filter.keep_thread_ids, values)
        )
    }
}

impl Store {
    pub fn list_threads(
        &self,
        scope: ThreadScope,
        filter: &ThreadFilter,
        category: Option<Category>,
        cursor: Option<&str>,
        limit: u32,
    ) -> Result<ThreadPage> {
        let (cursor_received_at, cursor_row_id) = parse_cursor(cursor);
        let (scope_filter, scope_value) = match scope {
            ThreadScope::Unified => ("mt.unified = 1", 0),
            ThreadScope::Mailbox(mailbox_id) => ("mt.mailbox_id = ?1", mailbox_id),
        };
        let mut values: Vec<Box<dyn ToSql>> = vec![
            Box::new(scope_value),
            Box::new(cursor_received_at),
            Box::new(cursor_row_id),
            Box::new(limit),
            Box::new(category.map(Category::code)),
        ];
        let filter_sql = filter_sql(filter, &mut values);
        let sql = format!(
            "SELECT mt.rowid, mt.thread_id, mt.mailbox_id, mt.message_count, mt.unread_count, mt.is_flagged,
               mt.has_attachment, mt.last_received_at, mt.category, mt.remind_at, mt.reminded, mt.bypass_signals, {SCOPED_EMAIL_COLUMNS}
             FROM mailbox_thread mt
             JOIN email e ON e.id = mt.latest_email_id
             LEFT JOIN email_mailbox em ON em.mailbox_id = mt.mailbox_id AND em.email_id = e.id
             WHERE {scope_filter}
               AND {filter_sql}
               AND (?5 IS NULL OR mt.category = ?5)
               AND (mt.last_received_at < ?2 OR (mt.last_received_at = ?2 AND mt.rowid < ?3))
             ORDER BY mt.last_received_at DESC, mt.rowid DESC
             LIMIT ?4"
        );
        let connection = self.read();
        let mut last_position = None;
        let query_threads = |statement: &mut rusqlite::Statement<'_>,
                             last_position: &mut Option<(i64, i64)>|
         -> Result<Vec<ThreadSummary>> {
            statement
                .query_map(params_from_iter(values.iter()), |row| {
                    let row_id: i64 = row.get(0)?;
                    let last_received_at: i64 = row.get(7)?;
                    *last_position = Some((last_received_at, row_id));
                    let latest = email_from_row(row, 12)?;
                    Ok(ThreadSummary {
                        thread_id: row.get(1)?,
                        mailbox_id: row.get(2)?,
                        account_id: latest.account_id.clone(),
                        message_count: row.get(3)?,
                        unread_count: row.get(4)?,
                        is_flagged: row.get(5)?,
                        has_attachment: row.get(6)?,
                        attachments: Vec::new(),
                        last_received_at,
                        category: Category::from_code(row.get(8)?),
                        remind_at: row.get(9)?,
                        reminded: row.get(10)?,
                        bypass_signals: BypassSignals::from_bits(row.get(11)?),
                        latest,
                    })
                })
                .storage()?
                .collect::<rusqlite::Result<_>>()
                .storage()
        };
        let mut threads: Vec<ThreadSummary> =
            if !filter.account_ids.is_empty() || !filter.keep_thread_ids.is_empty() {
                let mut statement = connection.prepare(&sql).storage()?;
                query_threads(&mut statement, &mut last_position)?
            } else {
                let mut statement = connection.prepare_cached(&sql).storage()?;
                query_threads(&mut statement, &mut last_position)?
            };

        let attachment_thread_ids: Vec<i64> = threads
            .iter()
            .filter(|thread| thread.has_attachment)
            .map(|thread| thread.thread_id)
            .collect::<HashSet<_>>()
            .into_iter()
            .collect();
        if !attachment_thread_ids.is_empty() {
            let placeholders = (1..=attachment_thread_ids.len())
                .map(|index| format!("?{index}"))
                .collect::<Vec<_>>()
                .join(", ");
            let mut attach_stmt = connection
                .prepare(&format!(
                    "SELECT e.thread_id, e.id, eb.attachments_json
                     FROM email e
                     JOIN email_body eb ON eb.email_id = e.id
                     WHERE e.thread_id IN ({placeholders})
                       AND e.has_attachment = 1
                     ORDER BY e.received_at DESC, e.id DESC"
                ))
                .storage()?;
            let mut by_thread: HashMap<i64, Vec<ThreadAttachmentPreview>> = HashMap::new();
            let mut seen_by_thread: HashMap<i64, HashSet<(String, String)>> = HashMap::new();
            let rows = attach_stmt
                .query_map(params_from_iter(attachment_thread_ids.iter()), |row| {
                    Ok((
                        row.get::<_, i64>(0)?,
                        row.get::<_, i64>(1)?,
                        row.get::<_, String>(2)?,
                    ))
                })
                .storage()?;
            for row in rows {
                let (thread_id, email_id, json) = row.storage()?;
                let list = by_thread.entry(thread_id).or_default();
                if list.len() >= MAX_THREAD_ATTACHMENT_PREVIEWS {
                    continue;
                }
                let seen = seen_by_thread.entry(thread_id).or_default();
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
            for thread in &mut threads {
                if let Some(previews) = by_thread.get(&thread.thread_id) {
                    thread.attachments = previews.clone();
                }
            }
        }

        let next_cursor = (threads.len() as u32 == limit)
            .then_some(last_position)
            .flatten()
            .map(|(received_at, row_id)| format!("{received_at}:{row_id}"));
        Ok(ThreadPage {
            threads,
            next_cursor,
        })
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

#[cfg(test)]
#[path = "../../../tests/mail_store/threads.rs"]
mod tests;
