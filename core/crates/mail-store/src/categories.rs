use std::collections::HashSet;

use mail_model::{
    BypassSignals, CLASSIFIER_VERSION, Category, ParsedHeaders, Result, SendingSignals, StreamKey,
    classify, detect_bypass_signals,
};
use rusqlite::{Connection, OptionalExtension, Transaction, params};

use crate::threads::refresh_threads;
use crate::{StorageResult, Store};

pub(crate) const THREAD_CATEGORY: &str = "CASE
       WHEN SUM(COALESCE(e.category, 0) = 0) > 0 THEN 0
       WHEN SUM(e.category = 1) > 0 THEN 1
       WHEN SUM(e.category = 2) > 0 THEN 2
       ELSE 3 END";

pub(crate) const THREAD_BYPASS_SIGNALS: &str = "(
       (CASE WHEN SUM((e.bypass_signals & 1) != 0) > 0 THEN 1 ELSE 0 END)
     | (CASE WHEN SUM((e.bypass_signals & 2) != 0) > 0 THEN 2 ELSE 0 END)
     | (CASE WHEN SUM((e.bypass_signals & 4) != 0) > 0 THEN 4 ELSE 0 END)
     | (CASE WHEN SUM((e.bypass_signals & 8) != 0) > 0 THEN 8 ELSE 0 END)
     | (CASE WHEN SUM(em.is_flagged) > 0 OR SUM(em.is_answered) > 0 THEN 16 ELSE 0 END))";

const SET_SENDER_CATEGORY_UPDATE_SQL: &str = "UPDATE email SET category = ?2
 WHERE lower(COALESCE(NULLIF(trim(original_sender), ''), sender)) = ?1
 RETURNING thread_id";

const MAILBOX_IDS_FOR_THREAD_SQL: &str =
    "SELECT mailbox_id FROM mailbox_thread WHERE thread_id = ?1";

const UIDS_WITH_UNKNOWN_SIGNALS_SQL: &str =
    "SELECT em.uid FROM email e CROSS JOIN email_mailbox em ON em.email_id = e.id
     WHERE e.signals IS NULL AND em.mailbox_id = ?1 AND em.uid IS NOT NULL
     ORDER BY em.uid DESC LIMIT ?2";

fn domain(address: &str) -> Option<&str> {
    address.rsplit_once('@').map(|(_, domain)| domain)
}

fn decide(
    connection: &Connection,
    account_email: &str,
    sender: Option<&str>,
    subject: Option<&str>,
    signals: SendingSignals,
    has_calendar: bool,
) -> Result<(Category, BypassSignals)> {
    let mut bypass = detect_bypass_signals(subject);
    bypass.has_calendar = has_calendar;

    let Some(sender) = sender else {
        return Ok((classify(None, subject, signals), bypass));
    };
    let normalized_sender = sender.trim().to_lowercase();

    let colleague = domain(&normalized_sender).is_some_and(|theirs| {
        domain(account_email).is_some_and(|ours| theirs.eq_ignore_ascii_case(ours))
    });
    let colleague_primary = colleague
        && !signals.automated
        && classify(Some(&normalized_sender), subject, SendingSignals::default())
            == Category::Primary;
    let written_to: bool = connection
        .prepare_cached("SELECT sent > 0 FROM correspondent WHERE email = ?1")
        .storage()?
        .query_row([&normalized_sender], |row| row.get(0))
        .optional()
        .storage()?
        .unwrap_or(false);
    let correspondent_primary =
        written_to && !normalized_sender.eq_ignore_ascii_case(account_email);

    bypass.human_correspondent = (colleague_primary
        && !normalized_sender.eq_ignore_ascii_case(account_email))
        || correspondent_primary;

    let chosen: Option<i64> = connection
        .prepare_cached("SELECT category FROM sender_category WHERE email = ?1")
        .storage()?
        .query_row([&normalized_sender], |row| row.get(0))
        .optional()
        .storage()?;
    if let Some(code) = chosen {
        return Ok((Category::from_code(code), bypass));
    }

    let category = if colleague_primary || correspondent_primary {
        Category::Primary
    } else {
        classify(Some(&normalized_sender), subject, signals)
    };
    Ok((category, bypass))
}

pub(crate) fn category_of(
    transaction: &Transaction,
    account_email: &str,
    headers: &ParsedHeaders,
) -> Result<(Category, BypassSignals)> {
    let sender = headers.effective_sender();
    decide(
        transaction,
        account_email,
        sender,
        headers.subject.as_deref(),
        headers.signals,
        headers.has_calendar,
    )
}

pub(crate) fn classify_again(connection: &Connection) -> Result<()> {
    let classified_with: Option<i64> = connection
        .query_row(
            "SELECT value FROM store_setting WHERE key = 'classifier'",
            [],
            |row| row.get(0),
        )
        .optional()
        .storage()?;
    if classified_with == Some(CLASSIFIER_VERSION) {
        return Ok(());
    }
    let transaction = connection.unchecked_transaction().storage()?;
    type Stored = (
        i64,
        Option<String>,
        Option<String>,
        Option<String>,
        Option<i64>,
        Option<i64>,
        Option<String>,
        Option<String>,
        i64,
        i64,
        String,
    );
    let stored: Vec<Stored> = transaction
        .prepare(
            "SELECT e.id, e.sender, e.original_sender, e.subject, e.signals, e.category,
                    e.list_id, e.stream_key, e.bypass_signals, e.has_calendar, a.email
                 FROM email e JOIN account a ON a.id = e.account_id",
        )
        .storage()?
        .query_map([], |row| {
            Ok((
                row.get(0)?,
                row.get(1)?,
                row.get(2)?,
                row.get(3)?,
                row.get(4)?,
                row.get(5)?,
                row.get(6)?,
                row.get(7)?,
                row.get(8)?,
                row.get(9)?,
                row.get(10)?,
            ))
        })
        .storage()?
        .collect::<rusqlite::Result<_>>()
        .storage()?;
    {
        let mut update = transaction
            .prepare("UPDATE email SET category = ?2, stream_key = ?3, bypass_signals = ?4 WHERE id = ?1")
            .storage()?;
        for (
            email_id,
            sender,
            original_sender,
            subject,
            signals,
            previous_category,
            list_id,
            previous_stream_key,
            previous_bypass,
            has_calendar_col,
            account_email,
        ) in &stored
        {
            let effective_sender = original_sender
                .as_deref()
                .map(str::trim)
                .filter(|value| !value.is_empty())
                .or(sender.as_deref());
            let decoded_signals = signals.map(SendingSignals::from_bits).unwrap_or_default();
            let has_calendar =
                *has_calendar_col != 0 || BypassSignals::from_bits(*previous_bypass).has_calendar;
            let (category, bypass) = decide(
                &transaction,
                account_email,
                effective_sender,
                subject.as_deref(),
                decoded_signals,
                has_calendar,
            )?;
            let stream_key = StreamKey::derive(
                list_id.as_deref(),
                None,
                effective_sender,
                subject.as_deref(),
                decoded_signals,
            )
            .map(StreamKey::into_string);
            let next_category = if signals.is_some() || previous_category.is_none() {
                Some(category.code())
            } else {
                *previous_category
            };
            let next_bypass = bypass.bits();
            if *previous_category != next_category
                || *previous_stream_key != stream_key
                || *previous_bypass != next_bypass
            {
                update
                    .execute(params![email_id, next_category, stream_key, next_bypass])
                    .storage()?;
            }
        }
    }
    transaction
        .execute_batch(&format!(
            "UPDATE mailbox_thread SET
               category = (
                 SELECT {THREAD_CATEGORY} FROM email e CROSS JOIN email_mailbox em ON em.email_id = e.id
                 WHERE e.thread_id = mailbox_thread.thread_id AND em.mailbox_id = mailbox_thread.mailbox_id),
               bypass_signals = COALESCE((
                 SELECT {THREAD_BYPASS_SIGNALS} FROM email e CROSS JOIN email_mailbox em ON em.email_id = e.id
                 WHERE e.thread_id = mailbox_thread.thread_id AND em.mailbox_id = mailbox_thread.mailbox_id), 0);
             INSERT INTO store_setting (key, value) VALUES ('classifier', {CLASSIFIER_VERSION})
               ON CONFLICT (key) DO UPDATE SET value = excluded.value;"
        ))
        .storage()?;
    transaction.commit().storage()
}

impl Store {
    pub fn uids_with_unknown_signals(&self, mailbox_id: i64, limit: usize) -> Result<Vec<u32>> {
        let connection = self.read();
        let mut statement = connection
            .prepare_cached(UIDS_WITH_UNKNOWN_SIGNALS_SQL)
            .storage()?;
        statement
            .query_map(params![mailbox_id, limit as i64], |row| row.get(0))
            .storage()?
            .collect::<rusqlite::Result<_>>()
            .storage()
    }

    pub fn reclassify(
        &self,
        account_id: &str,
        mailbox_id: i64,
        asked: &[u32],
        fetched: &[mail_model::FetchedMessage],
    ) -> Result<bool> {
        self.write(|transaction| {
            let account_email: String = transaction
                .query_row("SELECT email FROM account WHERE id = ?1", [account_id], |row| row.get(0))
                .storage()?;
            let mut find = transaction
                .prepare_cached(
                    "SELECT e.id, e.thread_id, e.category, e.bypass_signals FROM email e JOIN email_mailbox em ON em.email_id = e.id
                     WHERE em.mailbox_id = ?1 AND em.uid = ?2",
                )
                .storage()?;
            let mut update = transaction
                .prepare_cached(
                    "UPDATE email SET category = ?2, signals = ?3,
                       original_sender = COALESCE(?4, original_sender),
                       sender = COALESCE(?5, sender),
                       list_id = COALESCE(?6, list_id),
                       stream_key = ?7,
                       has_calendar = MAX(has_calendar, ?8),
                       bypass_signals = ?9
                     WHERE id = ?1",
                )
                .storage()?;
            let mut touched = HashSet::new();
            let mut senders_found = false;
            for message in fetched {
                let Some((email_id, thread_id, previous, previous_bypass)) = find
                    .query_row(params![mailbox_id, message.uid], |row| {
                        Ok((
                            row.get::<_, i64>(0)?,
                            row.get::<_, i64>(1)?,
                            row.get::<_, Option<i64>>(2)?,
                            row.get::<_, i64>(3)?,
                        ))
                    })
                    .optional()
                    .storage()?
                else {
                    continue;
                };
                let (category, mut bypass) =
                    category_of(transaction, &account_email, &message.headers)?;
                bypass.has_calendar |= BypassSignals::from_bits(previous_bypass).has_calendar;
                let bypass_bits = bypass.bits();
                let effective_sender = message
                    .headers
                    .effective_sender()
                    .map(str::to_lowercase);
                let list_id = message.headers.normalized_list_id();
                let stream_key =
                    StreamKey::derive_from_headers(&message.headers).map(StreamKey::into_string);
                update
                    .execute(params![
                        email_id,
                        category.code(),
                        message.headers.signals.bits(),
                        message.headers.original_sender,
                        effective_sender,
                        list_id,
                        stream_key,
                        message.headers.has_calendar,
                        bypass_bits,
                    ])
                    .storage()?;
                senders_found |= message.headers.original_sender.is_some();
                if previous != Some(category.code()) || previous_bypass != bypass_bits {
                    touched.insert(thread_id);
                }
            }
            let mut forget = transaction
                .prepare_cached(
                    "UPDATE email SET signals = COALESCE(signals, 0) WHERE id IN (
                       SELECT email_id FROM email_mailbox WHERE mailbox_id = ?1 AND uid = ?2)",
                )
                .storage()?;
            for uid in asked {
                forget.execute(params![mailbox_id, uid]).storage()?;
            }
            refresh_threads(transaction, &touched)?;
            Ok(senders_found || !touched.is_empty())
        })
    }

    pub fn set_sender_category(&self, sender: &str, category: Category) -> Result<Vec<i64>> {
        let sender = sender.trim().to_lowercase();
        self.write(|transaction| {
            transaction
                .execute(
                    "INSERT INTO sender_category (email, category) VALUES (?1, ?2)
                     ON CONFLICT (email) DO UPDATE SET category = excluded.category",
                    params![sender, category.code()],
                )
                .storage()?;
            let thread_ids: HashSet<i64> = transaction
                .prepare_cached(SET_SENDER_CATEGORY_UPDATE_SQL)
                .storage()?
                .query_map(params![sender, category.code()], |row| row.get(0))
                .storage()?
                .collect::<rusqlite::Result<_>>()
                .storage()?;
            if thread_ids.is_empty() {
                return Ok(Vec::new());
            }
            refresh_threads(transaction, &thread_ids)?;
            let mut mailbox_lookup = transaction
                .prepare_cached(MAILBOX_IDS_FOR_THREAD_SQL)
                .storage()?;
            let mut mailbox_ids = HashSet::new();
            for thread_id in &thread_ids {
                let rows = mailbox_lookup
                    .query_map([thread_id], |row| row.get::<_, i64>(0))
                    .storage()?;
                for mailbox_id in rows {
                    mailbox_ids.insert(mailbox_id.storage()?);
                }
            }
            Ok(mailbox_ids.into_iter().collect())
        })
    }
}

#[cfg(test)]
#[path = "../../../tests/mail_store/categories.rs"]
mod tests;
