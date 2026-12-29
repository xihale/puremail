use std::cell::{Cell, OnceCell};
use std::collections::HashSet;

use mail_model::{
    Address, Error, InboxRule, InboxRuleAction, InboxRuleCondition, InboxRuleFieldMask,
    InboxRuleInput, InboxRuleMatchMode, InboxRuleMessageView, ParsedHeaders, Result,
};
use rusqlite::{OptionalExtension, Row, params};

use crate::{StorageResult, Store};

pub const INBOX_RULE_BATCH_SIZE: usize = 500;

pub(crate) const INBOX_RULE_CANDIDATES_BATCH_SQL: &str = "SELECT
        e.id,
        CASE WHEN ?4 != 0 THEN e.subject ELSE NULL END,
        CASE WHEN ?5 != 0 THEN e.from_json ELSE NULL END,
        CASE WHEN ?5 != 0 THEN e.original_sender ELSE NULL END,
        CASE WHEN ?6 != 0 THEN e.to_json ELSE NULL END,
        CASE WHEN ?6 != 0 THEN e.cc_json ELSE NULL END,
        CASE WHEN ?7 != 0 THEN e.has_attachment ELSE 0 END
     FROM email_mailbox em
     JOIN email e ON e.id = em.email_id
     WHERE em.mailbox_id = ?1 AND em.email_id > ?2
     ORDER BY em.email_id ASC
     LIMIT ?3";

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct InboxMailboxTarget {
    pub mailbox_id: i64,
    pub account_id: String,
}

#[derive(Debug, Clone)]
pub struct InboxRuleCandidate {
    pub email_id: i64,
    pub account_id: String,
    pub mailbox_id: i64,
    pub headers: ParsedHeaders,
}

#[derive(Debug)]
pub struct InboxRuleBatchCandidate {
    pub email_id: i64,
    pub subject: Option<String>,
    pub original_sender: Option<String>,
    pub has_attachment: bool,
    from_json: Option<String>,
    to_json: Option<String>,
    cc_json: Option<String>,
    from_parsed: OnceCell<Vec<Address>>,
    to_parsed: OnceCell<Vec<Address>>,
    cc_parsed: OnceCell<Vec<Address>>,
    json_parses: Cell<usize>,
}

impl InboxRuleBatchCandidate {
    pub fn json_parse_count(&self) -> usize {
        self.json_parses.get()
    }

    fn into_candidate(self, account_id: String, mailbox_id: i64) -> InboxRuleCandidate {
        let from = self.sender_addresses().to_vec();
        let to = self.to_addresses().to_vec();
        let cc = self.cc_addresses().to_vec();
        InboxRuleCandidate {
            email_id: self.email_id,
            account_id,
            mailbox_id,
            headers: ParsedHeaders {
                subject: self.subject,
                from,
                to,
                cc,
                original_sender: self.original_sender,
                has_attachment: self.has_attachment,
                ..ParsedHeaders::default()
            },
        }
    }
}

fn parse_optional_addresses(json: Option<&str>, counter: &Cell<usize>) -> Vec<Address> {
    let Some(raw) = json else {
        return Vec::new();
    };
    counter.set(counter.get() + 1);
    serde_json::from_str(raw).unwrap_or_default()
}

impl InboxRuleMessageView for InboxRuleBatchCandidate {
    fn subject(&self) -> Option<&str> {
        self.subject.as_deref()
    }

    fn original_sender(&self) -> Option<&str> {
        self.original_sender.as_deref()
    }

    fn sender_addresses(&self) -> &[Address] {
        self.from_parsed
            .get_or_init(|| parse_optional_addresses(self.from_json.as_deref(), &self.json_parses))
    }

    fn to_addresses(&self) -> &[Address] {
        self.to_parsed
            .get_or_init(|| parse_optional_addresses(self.to_json.as_deref(), &self.json_parses))
    }

    fn cc_addresses(&self) -> &[Address] {
        self.cc_parsed
            .get_or_init(|| parse_optional_addresses(self.cc_json.as_deref(), &self.json_parses))
    }

    fn has_attachment(&self) -> bool {
        self.has_attachment
    }
}

fn normalize_optional(value: Option<&str>) -> Option<String> {
    value
        .map(str::trim)
        .filter(|trimmed| !trimmed.is_empty())
        .map(ToOwned::to_owned)
}

fn row_to_inbox_rule(row: &Row<'_>) -> rusqlite::Result<InboxRule> {
    let match_mode_raw: String = row.get(5)?;
    let match_mode = InboxRuleMatchMode::parse(&match_mode_raw).unwrap_or(InboxRuleMatchMode::All);
    let conditions_json: String = row.get(7)?;
    let actions_json: String = row.get(8)?;
    let conditions: Vec<InboxRuleCondition> =
        serde_json::from_str(&conditions_json).unwrap_or_default();
    let actions: Vec<InboxRuleAction> = serde_json::from_str(&actions_json).unwrap_or_default();
    Ok(InboxRule {
        id: row.get(0)?,
        name: row.get(1)?,
        account_id: row.get(2)?,
        priority: row.get(3)?,
        enabled: row.get::<_, i64>(4)? != 0,
        match_mode,
        stop_processing: row.get::<_, i64>(6)? != 0,
        conditions,
        actions,
        created_at: row.get(9)?,
        updated_at: row.get(10)?,
    })
}

fn row_to_batch_candidate(row: &Row<'_>) -> rusqlite::Result<InboxRuleBatchCandidate> {
    Ok(InboxRuleBatchCandidate {
        email_id: row.get(0)?,
        subject: row.get(1)?,
        from_json: row.get(2)?,
        original_sender: row.get(3)?,
        to_json: row.get(4)?,
        cc_json: row.get(5)?,
        has_attachment: row.get::<_, i64>(6)? != 0,
        from_parsed: OnceCell::new(),
        to_parsed: OnceCell::new(),
        cc_parsed: OnceCell::new(),
        json_parses: Cell::new(0),
    })
}

fn validate_move_targets_tx(
    transaction: &rusqlite::Transaction<'_>,
    account_id: Option<&str>,
    actions: &[InboxRuleAction],
) -> Result<()> {
    let mut account_count: Option<i64> = None;
    for action in actions {
        let InboxRuleAction::MoveToFolder { mailbox_id } = *action else {
            continue;
        };
        if account_id.is_none() {
            let count = match account_count {
                Some(count) => count,
                None => {
                    let count: i64 = transaction
                        .query_row("SELECT COUNT(*) FROM account", [], |row| row.get(0))
                        .storage()?;
                    account_count = Some(count);
                    count
                }
            };
            if count > 1 {
                return Err(Error::InvalidInput(
                    "move to folder rules require a specific account when multiple accounts exist"
                        .into(),
                ));
            }
        }
        let target: Option<(String, Option<String>, i64)> = transaction
            .prepare_cached("SELECT account_id, role, selectable FROM mailbox WHERE id = ?1")
            .storage()?
            .query_row([mailbox_id], |row| {
                Ok((row.get(0)?, row.get(1)?, row.get(2)?))
            })
            .optional()
            .storage()?;
        let (target_account_id, target_role, selectable) = target.ok_or_else(|| {
            Error::InvalidInput(format!("move target folder {mailbox_id} does not exist"))
        })?;
        if selectable == 0 {
            return Err(Error::InvalidInput(format!(
                "move target folder {mailbox_id} is not selectable"
            )));
        }
        if target_role.as_deref() == Some("inbox") {
            return Err(Error::InvalidInput(
                "move target folder cannot be inbox".into(),
            ));
        }
        if let Some(rule_account_id) = account_id
            && target_account_id != rule_account_id
        {
            return Err(Error::InvalidInput(format!(
                "move target folder {mailbox_id} does not belong to account {rule_account_id}"
            )));
        }
    }
    Ok(())
}

impl Store {
    pub fn list_inbox_rules(&self, account_id: Option<&str>) -> Result<Vec<InboxRule>> {
        let connection = self.read();
        let scoped = normalize_optional(account_id);
        match scoped {
            Some(account_id) => {
                let mut statement = connection
                    .prepare_cached(
                        "SELECT id, name, account_id, priority, enabled, match_mode, stop_processing,
                                conditions_json, actions_json, created_at, updated_at
                         FROM inbox_rule
                         WHERE account_id IS NULL OR account_id = ?1
                         ORDER BY priority ASC, id ASC",
                    )
                    .storage()?;
                statement
                    .query_map([account_id], row_to_inbox_rule)
                    .storage()?
                    .collect::<rusqlite::Result<_>>()
                    .storage()
            }
            None => {
                let mut statement = connection
                    .prepare_cached(
                        "SELECT id, name, account_id, priority, enabled, match_mode, stop_processing,
                                conditions_json, actions_json, created_at, updated_at
                         FROM inbox_rule
                         ORDER BY priority ASC, id ASC",
                    )
                    .storage()?;
                statement
                    .query_map([], row_to_inbox_rule)
                    .storage()?
                    .collect::<rusqlite::Result<_>>()
                    .storage()
            }
        }
    }

    pub fn list_enabled_inbox_rules(&self, account_id: Option<&str>) -> Result<Vec<InboxRule>> {
        Ok(self
            .list_inbox_rules(account_id)?
            .into_iter()
            .filter(|rule| rule.enabled)
            .collect())
    }

    pub fn get_inbox_rule(&self, id: i64) -> Result<Option<InboxRule>> {
        let connection = self.read();
        connection
            .prepare_cached(
                "SELECT id, name, account_id, priority, enabled, match_mode, stop_processing,
                        conditions_json, actions_json, created_at, updated_at
                 FROM inbox_rule
                 WHERE id = ?1",
            )
            .storage()?
            .query_row([id], row_to_inbox_rule)
            .optional()
            .storage()
    }

    pub fn create_inbox_rule(&self, input: &InboxRuleInput, now_ms: i64) -> Result<InboxRule> {
        let normalized = input.validate_and_normalize()?;
        let conditions_json = serde_json::to_string(&normalized.conditions)
            .map_err(|err| Error::Storage(err.to_string()))?;
        let actions_json = serde_json::to_string(&normalized.actions)
            .map_err(|err| Error::Storage(err.to_string()))?;
        self.write(|transaction| {
            validate_move_targets_tx(
                transaction,
                normalized.account_id.as_deref(),
                &normalized.actions,
            )?;
            let next_priority: i32 = transaction
                .query_row(
                    "SELECT COALESCE(MAX(priority), -1) + 1 FROM inbox_rule",
                    [],
                    |row| row.get(0),
                )
                .storage()?;
            transaction
                .prepare_cached(
                    "INSERT INTO inbox_rule (
                        name, account_id, priority, enabled, match_mode, stop_processing,
                        conditions_json, actions_json, created_at, updated_at
                     ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?9)
                     RETURNING id, name, account_id, priority, enabled, match_mode, stop_processing,
                               conditions_json, actions_json, created_at, updated_at",
                )
                .storage()?
                .query_row(
                    params![
                        normalized.name,
                        normalized.account_id,
                        next_priority,
                        i64::from(normalized.enabled),
                        normalized.match_mode.as_str(),
                        i64::from(normalized.stop_processing),
                        conditions_json,
                        actions_json,
                        now_ms,
                    ],
                    row_to_inbox_rule,
                )
                .storage()
        })
    }

    pub fn update_inbox_rule(
        &self,
        id: i64,
        input: &InboxRuleInput,
        now_ms: i64,
    ) -> Result<InboxRule> {
        let normalized = input.validate_and_normalize()?;
        let conditions_json = serde_json::to_string(&normalized.conditions)
            .map_err(|err| Error::Storage(err.to_string()))?;
        let actions_json = serde_json::to_string(&normalized.actions)
            .map_err(|err| Error::Storage(err.to_string()))?;
        self.write(|transaction| {
            validate_move_targets_tx(
                transaction,
                normalized.account_id.as_deref(),
                &normalized.actions,
            )?;
            transaction
                .prepare_cached(
                    "UPDATE inbox_rule
                     SET name = ?2, account_id = ?3, enabled = ?4, match_mode = ?5,
                         stop_processing = ?6, conditions_json = ?7, actions_json = ?8,
                         updated_at = ?9
                     WHERE id = ?1
                     RETURNING id, name, account_id, priority, enabled, match_mode, stop_processing,
                               conditions_json, actions_json, created_at, updated_at",
                )
                .storage()?
                .query_row(
                    params![
                        id,
                        normalized.name,
                        normalized.account_id,
                        i64::from(normalized.enabled),
                        normalized.match_mode.as_str(),
                        i64::from(normalized.stop_processing),
                        conditions_json,
                        actions_json,
                        now_ms,
                    ],
                    row_to_inbox_rule,
                )
                .optional()
                .storage()?
                .ok_or(Error::NotFound)
        })
    }

    pub fn set_inbox_rule_enabled(&self, id: i64, enabled: bool, now_ms: i64) -> Result<InboxRule> {
        self.write(|transaction| {
            transaction
                .prepare_cached(
                    "UPDATE inbox_rule
                     SET enabled = ?2, updated_at = ?3
                     WHERE id = ?1
                     RETURNING id, name, account_id, priority, enabled, match_mode, stop_processing,
                               conditions_json, actions_json, created_at, updated_at",
                )
                .storage()?
                .query_row(params![id, i64::from(enabled), now_ms], row_to_inbox_rule)
                .optional()
                .storage()?
                .ok_or(Error::NotFound)
        })
    }

    pub fn reorder_inbox_rules(&self, ordered_ids: &[i64], now_ms: i64) -> Result<Vec<InboxRule>> {
        self.write(|transaction| {
            let existing_ids: Vec<i64> = transaction
                .prepare_cached("SELECT id FROM inbox_rule ORDER BY priority ASC, id ASC")
                .storage()?
                .query_map([], |row| row.get(0))
                .storage()?
                .collect::<rusqlite::Result<_>>()
                .storage()?;
            let existing_set: HashSet<i64> = existing_ids.iter().copied().collect();
            let mut seen = HashSet::with_capacity(existing_ids.len());
            let mut final_order = Vec::with_capacity(existing_ids.len());
            for &id in ordered_ids {
                if existing_set.contains(&id) && seen.insert(id) {
                    final_order.push(id);
                }
            }
            for id in existing_ids {
                if seen.insert(id) {
                    final_order.push(id);
                }
            }
            let mut update = transaction
                .prepare_cached(
                    "UPDATE inbox_rule SET priority = ?2, updated_at = ?3 WHERE id = ?1",
                )
                .storage()?;
            for (index, id) in final_order.into_iter().enumerate() {
                let priority = i32::try_from(index).unwrap_or(i32::MAX);
                update.execute(params![id, priority, now_ms]).storage()?;
            }
            let mut select = transaction
                .prepare_cached(
                    "SELECT id, name, account_id, priority, enabled, match_mode, stop_processing,
                            conditions_json, actions_json, created_at, updated_at
                     FROM inbox_rule
                     ORDER BY priority ASC, id ASC",
                )
                .storage()?;
            select
                .query_map([], row_to_inbox_rule)
                .storage()?
                .collect::<rusqlite::Result<_>>()
                .storage()
        })
    }

    pub fn delete_inbox_rule(&self, id: i64) -> Result<bool> {
        self.write(|transaction| {
            let deleted = transaction
                .execute("DELETE FROM inbox_rule WHERE id = ?1", [id])
                .storage()?;
            Ok(deleted > 0)
        })
    }

    pub fn inbox_mailboxes_for_rules(
        &self,
        account_id: Option<&str>,
    ) -> Result<Vec<InboxMailboxTarget>> {
        let connection = self.read();
        let scoped = normalize_optional(account_id);
        match scoped {
            Some(account_id) => {
                let mut statement = connection
                    .prepare_cached(
                        "SELECT id, account_id
                         FROM mailbox
                         WHERE role = 'inbox' AND account_id = ?1
                         ORDER BY id ASC",
                    )
                    .storage()?;
                statement
                    .query_map([account_id], |row| {
                        Ok(InboxMailboxTarget {
                            mailbox_id: row.get(0)?,
                            account_id: row.get(1)?,
                        })
                    })
                    .storage()?
                    .collect::<rusqlite::Result<_>>()
                    .storage()
            }
            None => {
                let mut statement = connection
                    .prepare_cached(
                        "SELECT id, account_id
                         FROM mailbox
                         WHERE role = 'inbox'
                         ORDER BY id ASC",
                    )
                    .storage()?;
                statement
                    .query_map([], |row| {
                        Ok(InboxMailboxTarget {
                            mailbox_id: row.get(0)?,
                            account_id: row.get(1)?,
                        })
                    })
                    .storage()?
                    .collect::<rusqlite::Result<_>>()
                    .storage()
            }
        }
    }

    pub fn inbox_rule_candidates_batch(
        &self,
        mailbox_id: i64,
        after_email_id: i64,
        limit: usize,
        field_mask: InboxRuleFieldMask,
    ) -> Result<Vec<InboxRuleBatchCandidate>> {
        if limit == 0 {
            return Ok(Vec::new());
        }
        let limit_i64 = i64::try_from(limit).unwrap_or(i64::MAX);
        let connection = self.read();
        let mut statement = connection
            .prepare_cached(INBOX_RULE_CANDIDATES_BATCH_SQL)
            .storage()?;
        statement
            .query_map(
                params![
                    mailbox_id,
                    after_email_id,
                    limit_i64,
                    i64::from(field_mask.need_subject),
                    i64::from(field_mask.need_from),
                    i64::from(field_mask.need_to_or_cc),
                    i64::from(field_mask.need_has_attachment),
                ],
                row_to_batch_candidate,
            )
            .storage()?
            .collect::<rusqlite::Result<_>>()
            .storage()
    }

    pub fn inbox_messages_for_rules(
        &self,
        account_id: Option<&str>,
    ) -> Result<Vec<InboxRuleCandidate>> {
        let inboxes = self.inbox_mailboxes_for_rules(account_id)?;
        let mut all = Vec::new();
        for inbox in inboxes {
            let mut cursor = 0_i64;
            loop {
                let batch = self.inbox_rule_candidates_batch(
                    inbox.mailbox_id,
                    cursor,
                    INBOX_RULE_BATCH_SIZE,
                    InboxRuleFieldMask::ALL,
                )?;
                let count = batch.len();
                if let Some(last) = batch.last() {
                    cursor = last.email_id;
                }
                for row in batch {
                    all.push(row.into_candidate(inbox.account_id.clone(), inbox.mailbox_id));
                }
                if count < INBOX_RULE_BATCH_SIZE {
                    break;
                }
            }
        }
        Ok(all)
    }
}

#[cfg(test)]
#[path = "../../../tests/mail_store/inbox_rules.rs"]
mod tests;
