use std::collections::HashSet;

use mail_model::{
    BypassSignals, CLASSIFIER_VERSION, Category, ParsedHeaders, Result, SendingSignals, classify,
    detect_bypass_signals,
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

    let colleague = domain(sender).is_some_and(|theirs| {
        domain(account_email).is_some_and(|ours| theirs.eq_ignore_ascii_case(ours))
    });
    let colleague_primary = colleague
        && !signals.automated
        && classify(Some(sender), subject, SendingSignals::default()) == Category::Primary;

    let written_to: bool = connection
        .prepare_cached("SELECT sent > 0 FROM correspondent WHERE email = ?1")
        .storage()?
        .query_row([sender], |row| row.get(0))
        .optional()
        .storage()?
        .unwrap_or(false);
    let correspondent_primary = written_to && !sender.eq_ignore_ascii_case(account_email);

    bypass.human_correspondent =
        (colleague_primary && !sender.eq_ignore_ascii_case(account_email)) || correspondent_primary;

    let chosen: Option<i64> = connection
        .prepare_cached("SELECT category FROM sender_category WHERE email = ?1")
        .storage()?
        .query_row([sender], |row| row.get(0))
        .optional()
        .storage()?;
    if let Some(code) = chosen {
        return Ok((Category::from_code(code), bypass));
    }

    let category = if colleague_primary || correspondent_primary {
        Category::Primary
    } else {
        classify(Some(sender), subject, signals)
    };
    Ok((category, bypass))
}

pub(crate) fn category_of(
    transaction: &Transaction,
    account_email: &str,
    headers: &ParsedHeaders,
) -> Result<(Category, BypassSignals)> {
    let sender = headers.from.first().map(|address| address.email.as_str());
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
        Option<i64>,
        Option<i64>,
        i64,
        String,
    );
    let stored: Vec<Stored> = transaction
        .prepare(
            "SELECT e.id, e.sender, e.subject, e.signals, e.category, e.bypass_signals, a.email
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
            ))
        })
        .storage()?
        .collect::<rusqlite::Result<_>>()
        .storage()?;
    {
        let mut update = transaction
            .prepare("UPDATE email SET category = ?2, bypass_signals = ?3 WHERE id = ?1")
            .storage()?;
        for (email_id, sender, subject, signals, previous, previous_bypass, account_email) in &stored
        {
            let has_calendar = BypassSignals::from_bits(*previous_bypass).has_calendar;
            let (category, bypass) = decide(
                &transaction,
                account_email,
                sender.as_deref(),
                subject.as_deref(),
                signals.map(SendingSignals::from_bits).unwrap_or_default(),
                has_calendar,
            )?;
            let next_category = if signals.is_some() || previous.is_none() {
                Some(category.code())
            } else {
                *previous
            };
            let next_bypass = bypass.bits();
            if *previous != next_category || *previous_bypass != next_bypass {
                update
                    .execute(params![email_id, next_category, next_bypass])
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
                    "SELECT e.id, e.thread_id, e.category, e.bypass_signals FROM email e JOIN email_mailbox em ON em.email_id = e.id
                     WHERE em.mailbox_id = ?1 AND em.uid = ?2",
                )
                .storage()?;
            let mut update = transaction
                .prepare_cached(
                    "UPDATE email SET category = ?2, signals = ?3,
                       original_sender = COALESCE(?4, original_sender), bypass_signals = ?5 WHERE id = ?1",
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
                update
                    .execute(params![
                        email_id,
                        category.code(),
                        message.headers.signals.bits(),
                        message.headers.original_sender,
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
            transaction
                .execute(
                    "UPDATE email SET category = ?2 WHERE sender = ?1",
                    params![sender, category.code()],
                )
                .storage()?;
            let thread_ids: HashSet<i64> = transaction
                .prepare("SELECT DISTINCT thread_id FROM email WHERE sender = ?1")
                .storage()?
                .query_map([&sender], |row| row.get(0))
                .storage()?
                .collect::<rusqlite::Result<_>>()
                .storage()?;
            refresh_threads(transaction, &thread_ids)?;
            transaction
                .prepare(
                    "SELECT DISTINCT mt.mailbox_id FROM mailbox_thread mt
                     JOIN email e ON e.thread_id = mt.thread_id WHERE e.sender = ?1",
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
