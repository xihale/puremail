use std::collections::HashSet;

use mail_model::{
    CLASSIFIER_VERSION, Category, ParsedHeaders, Result, SendingSignals, StreamKey, classify,
};
use rusqlite::{Connection, OptionalExtension, Transaction, params};

use crate::threads::refresh_threads;
use crate::{StorageResult, Store};

pub(crate) const THREAD_CATEGORY: &str = "CASE
       WHEN SUM(COALESCE(e.category, 0) = 0) > 0 THEN 0
       WHEN SUM(e.category = 1) > 0 THEN 1
       WHEN SUM(e.category = 2) > 0 THEN 2
       ELSE 3 END";

fn domain(address: &str) -> Option<&str> {
    address.rsplit_once('@').map(|(_, domain)| domain)
}

fn decide(
    connection: &Connection,
    account_email: &str,
    sender: Option<&str>,
    subject: Option<&str>,
    signals: SendingSignals,
) -> Result<Category> {
    let Some(sender) = sender else {
        return Ok(classify(None, subject, signals));
    };
    let normalized_sender = sender.trim().to_lowercase();
    let chosen: Option<i64> = connection
        .prepare_cached("SELECT category FROM sender_category WHERE email = ?1")
        .storage()?
        .query_row([&normalized_sender], |row| row.get(0))
        .optional()
        .storage()?;
    if let Some(code) = chosen {
        return Ok(Category::from_code(code));
    }
    let colleague = domain(&normalized_sender).is_some_and(|theirs| {
        domain(account_email).is_some_and(|ours| theirs.eq_ignore_ascii_case(ours))
    });
    if colleague
        && !signals.automated
        && classify(Some(&normalized_sender), subject, SendingSignals::default())
            == Category::Primary
    {
        return Ok(Category::Primary);
    }
    let written_to: bool = connection
        .prepare_cached("SELECT sent > 0 FROM correspondent WHERE email = ?1")
        .storage()?
        .query_row([&normalized_sender], |row| row.get(0))
        .optional()
        .storage()?
        .unwrap_or(false);
    Ok(
        if written_to && !normalized_sender.eq_ignore_ascii_case(account_email) {
            Category::Primary
        } else {
            classify(Some(&normalized_sender), subject, signals)
        },
    )
}

pub(crate) fn category_of(
    transaction: &Transaction,
    account_email: &str,
    headers: &ParsedHeaders,
) -> Result<Category> {
    let sender = headers.effective_sender();
    decide(
        transaction,
        account_email,
        sender,
        headers.subject.as_deref(),
        headers.signals,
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
        String,
    );
    let stored: Vec<Stored> = transaction
        .prepare(
            "SELECT e.id, e.sender, e.original_sender, e.subject, e.signals, e.category,
                    e.list_id, e.stream_key, a.email
                 FROM email e JOIN account a ON a.id = e.account_id
                 WHERE e.signals IS NOT NULL OR e.category IS NULL OR e.stream_key IS NULL",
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
            ))
        })
        .storage()?
        .collect::<rusqlite::Result<_>>()
        .storage()?;
    {
        let mut update = transaction
            .prepare("UPDATE email SET category = ?2, stream_key = ?3 WHERE id = ?1")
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
            account_email,
        ) in &stored
        {
            let effective_sender = original_sender
                .as_deref()
                .map(str::trim)
                .filter(|value| !value.is_empty())
                .or(sender.as_deref());
            let decoded_signals = signals.map(SendingSignals::from_bits).unwrap_or_default();
            let category = decide(
                &transaction,
                account_email,
                effective_sender,
                subject.as_deref(),
                decoded_signals,
            )?;
            let stream_key = StreamKey::derive(
                list_id.as_deref(),
                None,
                effective_sender,
                subject.as_deref(),
                decoded_signals,
            )
            .map(StreamKey::into_string);
            if *previous_category != Some(category.code()) || *previous_stream_key != stream_key {
                update
                    .execute(params![email_id, category.code(), stream_key])
                    .storage()?;
            }
        }
    }
    transaction
        .execute_batch(&format!(
            "UPDATE mailbox_thread SET category = (
               SELECT {THREAD_CATEGORY} FROM email e CROSS JOIN email_mailbox em ON em.email_id = e.id
               WHERE e.thread_id = mailbox_thread.thread_id AND em.mailbox_id = mailbox_thread.mailbox_id);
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
            .prepare_cached(
                "SELECT em.uid FROM email e JOIN email_mailbox em ON em.email_id = e.id
                 WHERE e.signals IS NULL AND em.mailbox_id = ?1 AND em.uid IS NOT NULL
                 ORDER BY em.uid DESC LIMIT ?2",
            )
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
                    "SELECT e.id, e.thread_id, e.category FROM email e JOIN email_mailbox em ON em.email_id = e.id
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
                       has_calendar = MAX(has_calendar, ?8)
                     WHERE id = ?1",
                )
                .storage()?;
            let mut touched = HashSet::new();
            let mut senders_found = false;
            for message in fetched {
                let Some((email_id, thread_id, previous)) = find
                    .query_row(params![mailbox_id, message.uid], |row| {
                        Ok((row.get::<_, i64>(0)?, row.get::<_, i64>(1)?, row.get::<_, Option<i64>>(2)?))
                    })
                    .optional()
                    .storage()?
                else {
                    continue;
                };
                let category = category_of(transaction, &account_email, &message.headers)?;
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
                    ])
                    .storage()?;
                senders_found |= message.headers.original_sender.is_some();
                if previous != Some(category.code()) {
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
            transaction
                .execute(
                    "UPDATE email SET category = ?2
                     WHERE lower(COALESCE(NULLIF(trim(original_sender), ''), sender)) = ?1",
                    params![sender, category.code()],
                )
                .storage()?;
            let thread_ids: HashSet<i64> = transaction
                .prepare(
                    "SELECT DISTINCT thread_id FROM email
                     WHERE lower(COALESCE(NULLIF(trim(original_sender), ''), sender)) = ?1",
                )
                .storage()?
                .query_map([&sender], |row| row.get(0))
                .storage()?
                .collect::<rusqlite::Result<_>>()
                .storage()?;
            refresh_threads(transaction, &thread_ids)?;
            transaction
                .prepare(
                    "SELECT DISTINCT mt.mailbox_id FROM mailbox_thread mt
                     JOIN email e ON e.thread_id = mt.thread_id
                     WHERE lower(COALESCE(NULLIF(trim(e.original_sender), ''), e.sender)) = ?1",
                )
                .storage()?
                .query_map([&sender], |row| row.get(0))
                .storage()?
                .collect::<rusqlite::Result<_>>()
                .storage()
        })
    }
}

#[cfg(test)]
#[path = "../../../tests/mail_store/categories.rs"]
mod tests;
