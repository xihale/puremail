use std::collections::{HashMap, HashSet};

use mail_model::{Keyword, Result};
use mail_store::{MessageLocation, OperationRewrite, Store, WriteTx};
use serde::{Deserialize, Serialize};

const BASE_BACKOFF_MS: i64 = 1_000;
const MAX_BACKOFF_MS: i64 = 15 * 60 * 1_000;
pub const MAX_ATTEMPTS: u32 = 12;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub struct Source {
    pub email_id: i64,
    pub mailbox_id: i64,
    pub uid: Option<u32>,
    #[serde(default)]
    pub uidvalidity: Option<u32>,
}

impl From<MessageLocation> for Source {
    fn from(location: MessageLocation) -> Source {
        Source {
            email_id: location.email_id,
            mailbox_id: location.mailbox_id,
            uid: location.uid,
            uidvalidity: None,
        }
    }
}

#[derive(Debug, Clone, Copy, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum SendState {
    #[default]
    Queued,
    Sending,
    SmtpSent,
}

impl SendState {
    pub fn as_str(&self) -> &'static str {
        match self {
            SendState::Queued => "queued",
            SendState::Sending => "sending",
            SendState::SmtpSent => "smtp_sent",
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "kind", rename_all = "snake_case")]
pub enum Operation {
    SetKeywords {
        email_ids: Vec<i64>,
        add: Vec<Keyword>,
        remove: Vec<Keyword>,
    },
    Move {
        sources: Vec<Source>,
        target_mailbox_id: i64,
    },
    Delete {
        sources: Vec<Source>,
    },
    EmptyMailbox {
        mailbox_id: i64,
    },
    Send {
        #[serde(default, skip_serializing_if = "String::is_empty")]
        raw: String,
        envelope_from: String,
        recipients: Vec<String>,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        subject: Option<String>,
        #[serde(default)]
        state: SendState,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        scheduled_at: Option<i64>,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        message_id: Option<String>,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        follow_up_at: Option<i64>,
    },
    AppendSent {
        #[serde(default, skip_serializing_if = "String::is_empty")]
        raw: String,
    },
    AppendDraft {
        #[serde(default, skip_serializing_if = "String::is_empty")]
        raw: String,
        #[serde(default)]
        message_id: Option<String>,
        #[serde(default)]
        replaces_email_id: Option<i64>,
    },
}

impl Operation {
    pub fn kind(&self) -> &'static str {
        match self {
            Operation::SetKeywords { .. } => "set_keywords",
            Operation::Move { .. } => "move",
            Operation::Delete { .. } => "delete",
            Operation::EmptyMailbox { .. } => "empty_mailbox",
            Operation::Send { .. } => "send",
            Operation::AppendSent { .. } => "append_sent",
            Operation::AppendDraft { .. } => "append_draft",
        }
    }
}

pub fn backoff_ms(attempts: u32) -> i64 {
    BASE_BACKOFF_MS
        .saturating_mul(1_i64 << attempts.min(20))
        .min(MAX_BACKOFF_MS)
}

#[cfg(test)]
pub fn enqueue_keywords(
    store: &Store,
    account_id: &str,
    email_ids: Vec<i64>,
    add: Vec<Keyword>,
    remove: Vec<Keyword>,
) -> Result<()> {
    store.write_tx(|tx| enqueue_keywords_tx(tx, account_id, email_ids, add, remove))
}

pub fn enqueue_keywords_tx(
    tx: &mut WriteTx<'_>,
    account_id: &str,
    email_ids: Vec<i64>,
    add: Vec<Keyword>,
    remove: Vec<Keyword>,
) -> Result<()> {
    let mut rewrites = Vec::new();
    let (mut add, mut remove) = (add, remove);
    for waiting in tx.waiting_operations(account_id, "set_keywords")? {
        let Ok(Operation::SetKeywords {
            email_ids: previous_ids,
            add: previous_add,
            remove: previous_remove,
        }) = serde_json::from_str(&waiting.payload)
        else {
            continue;
        };
        if previous_ids != email_ids {
            continue;
        }
        let inherited_add: Vec<Keyword> = previous_add
            .into_iter()
            .filter(|keyword| !remove.contains(keyword) && !add.contains(keyword))
            .collect();
        let inherited_remove: Vec<Keyword> = previous_remove
            .into_iter()
            .filter(|keyword| !add.contains(keyword) && !remove.contains(keyword))
            .collect();
        add.extend(inherited_add);
        remove.extend(inherited_remove);
        rewrites.push(OperationRewrite::Remove { id: waiting.id });
    }
    let operation = Operation::SetKeywords {
        email_ids,
        add,
        remove,
    };
    tx.enqueue_operation(
        account_id,
        operation.kind(),
        &serialize(&operation),
        &rewrites,
        0,
    )?;
    Ok(())
}

pub fn enqueue_relocation(
    store: &Store,
    account_id: &str,
    sources: Vec<MessageLocation>,
    target_mailbox_id: Option<i64>,
    not_before: i64,
) -> Result<()> {
    store.write_tx(|tx| {
        enqueue_relocation_tx(tx, account_id, sources, target_mailbox_id, not_before)
    })
}

pub fn enqueue_relocation_tx(
    tx: &mut WriteTx<'_>,
    account_id: &str,
    sources: Vec<MessageLocation>,
    target_mailbox_id: Option<i64>,
    not_before: i64,
) -> Result<()> {
    let mut validities: HashMap<i64, Option<u32>> = HashMap::new();
    let mut sources: Vec<Source> = sources
        .into_iter()
        .map(|location| {
            let mut source = Source::from(location);
            if source.uid.is_some() {
                source.uidvalidity = *validities.entry(source.mailbox_id).or_insert_with(|| {
                    tx.mailbox_sync_state(source.mailbox_id)
                        .ok()
                        .and_then(|state| state.uidvalidity)
                });
            }
            source
        })
        .collect();
    let unresolved: HashMap<i64, i64> = sources
        .iter()
        .filter(|source| source.uid.is_none())
        .map(|source| (source.email_id, source.mailbox_id))
        .collect();
    let mut rewrites = Vec::new();
    if !unresolved.is_empty() {
        for waiting in tx.waiting_operations(account_id, "move")? {
            let Ok(Operation::Move {
                sources: waiting_sources,
                target_mailbox_id: waiting_target,
            }) = serde_json::from_str(&waiting.payload)
            else {
                continue;
            };
            let (taken, kept): (Vec<Source>, Vec<Source>) = waiting_sources
                .into_iter()
                .partition(|source| unresolved.get(&source.email_id) == Some(&waiting_target));
            if taken.is_empty() {
                continue;
            }
            let taken_ids: HashSet<i64> = taken.iter().map(|stolen| stolen.email_id).collect();
            sources.retain(|source| !taken_ids.contains(&source.email_id));
            sources.extend(
                taken
                    .into_iter()
                    .filter(|stolen| Some(stolen.mailbox_id) != target_mailbox_id),
            );
            rewrites.push(if kept.is_empty() {
                OperationRewrite::Remove { id: waiting.id }
            } else {
                OperationRewrite::Replace {
                    id: waiting.id,
                    payload: serialize(&Operation::Move {
                        sources: kept,
                        target_mailbox_id: waiting_target,
                    }),
                }
            });
        }
    }
    if sources.is_empty() {
        if !rewrites.is_empty() {
            tx.rewrite_operations(&rewrites)?;
        }
        return Ok(());
    }
    let operation = match target_mailbox_id {
        Some(target_mailbox_id) => Operation::Move {
            sources,
            target_mailbox_id,
        },
        None => Operation::Delete { sources },
    };
    tx.enqueue_operation(
        account_id,
        operation.kind(),
        &serialize(&operation),
        &rewrites,
        not_before,
    )?;
    Ok(())
}

pub fn held_uids(
    store: &Store,
    account_id: &str,
    mailbox_id: i64,
    uidvalidity: Option<u32>,
) -> Result<HashSet<u32>> {
    let mut held = HashSet::new();
    for kind in ["move", "delete"] {
        for waiting in store.waiting_operations(account_id, kind)? {
            if let Ok(Operation::Move { sources, .. } | Operation::Delete { sources }) =
                serde_json::from_str(&waiting.payload)
            {
                held.extend(
                    sources
                        .iter()
                        .filter(|source| {
                            source.mailbox_id == mailbox_id && source.uidvalidity == uidvalidity
                        })
                        .filter_map(|source| source.uid),
                );
            }
        }
    }
    Ok(held)
}

pub fn invalidate_mailbox_uids(
    store: &Store,
    account_id: &str,
    mailbox_id: i64,
    new_uidvalidity: Option<u32>,
) -> Result<()> {
    let is_stale = |source: &Source| {
        source.mailbox_id == mailbox_id
            && source.uid.is_some()
            && (new_uidvalidity.is_none() || source.uidvalidity != new_uidvalidity)
    };
    let mut rewrites = Vec::new();
    for kind in ["move", "delete"] {
        for waiting in store.waiting_operations(account_id, kind)? {
            let Ok(operation) = serde_json::from_str::<Operation>(&waiting.payload) else {
                continue;
            };
            match operation {
                Operation::Move {
                    sources,
                    target_mailbox_id,
                } => {
                    let original_len = sources.len();
                    let kept: Vec<Source> = sources
                        .into_iter()
                        .filter(|source| !is_stale(source))
                        .collect();
                    if kept.len() == original_len {
                        continue;
                    }
                    rewrites.push(if kept.is_empty() {
                        OperationRewrite::Remove { id: waiting.id }
                    } else {
                        OperationRewrite::Replace {
                            id: waiting.id,
                            payload: serialize(&Operation::Move {
                                sources: kept,
                                target_mailbox_id,
                            }),
                        }
                    });
                }
                Operation::Delete { sources } => {
                    let original_len = sources.len();
                    let kept: Vec<Source> = sources
                        .into_iter()
                        .filter(|source| !is_stale(source))
                        .collect();
                    if kept.len() == original_len {
                        continue;
                    }
                    rewrites.push(if kept.is_empty() {
                        OperationRewrite::Remove { id: waiting.id }
                    } else {
                        OperationRewrite::Replace {
                            id: waiting.id,
                            payload: serialize(&Operation::Delete { sources: kept }),
                        }
                    });
                }
                _ => {}
            }
        }
    }
    store.rewrite_operations(&rewrites)
}

pub fn update_send_state(store: &Store, id: i64, state: SendState) -> Result<()> {
    store.update_send_state(id, state.as_str())
}

pub fn load_raw(store: &Store, op_id: i64, inline_raw: &str) -> Result<Vec<u8>> {
    if !inline_raw.is_empty() {
        return Ok(inline_raw.as_bytes().to_vec());
    }
    store
        .operation_blob(op_id)?
        .ok_or_else(|| mail_model::Error::InvalidInput("missing operation raw payload".into()))
}

#[cfg(test)]
#[allow(clippy::too_many_arguments)]
pub fn enqueue_send(
    store: &Store,
    account_id: &str,
    raw: &[u8],
    envelope_from: String,
    recipients: Vec<String>,
    subject: String,
    state: SendState,
    scheduled_at: Option<i64>,
) -> Result<i64> {
    enqueue_send_replacing(
        store,
        account_id,
        raw,
        envelope_from,
        recipients,
        subject,
        state,
        scheduled_at,
        None,
        None,
        None,
    )
}

#[allow(clippy::too_many_arguments)]
pub fn enqueue_send_replacing(
    store: &Store,
    account_id: &str,
    raw: &[u8],
    envelope_from: String,
    recipients: Vec<String>,
    subject: String,
    state: SendState,
    scheduled_at: Option<i64>,
    message_id: Option<String>,
    follow_up_at: Option<i64>,
    replace_outbox_op_id: Option<i64>,
) -> Result<i64> {
    let operation = Operation::Send {
        raw: String::new(),
        envelope_from,
        recipients,
        subject: Some(subject),
        state,
        scheduled_at,
        message_id,
        follow_up_at,
    };
    let mut rewrites = Vec::new();
    if let Some(op_id) = replace_outbox_op_id {
        rewrites.push(OperationRewrite::Remove { id: op_id });
    }
    store.enqueue_operation_with_blob(
        account_id,
        operation.kind(),
        &serialize(&operation),
        raw,
        &rewrites,
        scheduled_at.unwrap_or(0),
    )
}

pub fn enqueue_draft_replacing(
    store: &Store,
    account_id: &str,
    raw: String,
    message_id: String,
    replaces_email_id: Option<i64>,
    replace_outbox_op_id: Option<i64>,
) -> Result<()> {
    let mut rewrites = Vec::new();
    for waiting in store.waiting_operations(account_id, "append_draft")? {
        let Ok(Operation::AppendDraft {
            replaces_email_id: waiting_replaces,
            ..
        }) = serde_json::from_str(&waiting.payload)
        else {
            continue;
        };
        if waiting_replaces == replaces_email_id {
            rewrites.push(OperationRewrite::Remove { id: waiting.id });
        }
    }
    if let Some(op_id) = replace_outbox_op_id {
        rewrites.push(OperationRewrite::Remove { id: op_id });
    }
    let operation = Operation::AppendDraft {
        raw: String::new(),
        message_id: Some(message_id),
        replaces_email_id,
    };
    store.enqueue_operation_with_blob(
        account_id,
        operation.kind(),
        &serialize(&operation),
        raw.as_bytes(),
        &rewrites,
        0,
    )?;
    Ok(())
}

pub fn cancel_waiting_drafts(
    store: &Store,
    account_id: &str,
    replaces_email_id: Option<i64>,
) -> Result<()> {
    let mut rewrites = Vec::new();
    for waiting in store.waiting_operations(account_id, "append_draft")? {
        let Ok(Operation::AppendDraft {
            replaces_email_id: waiting_replaces,
            ..
        }) = serde_json::from_str(&waiting.payload)
        else {
            continue;
        };
        if waiting_replaces == replaces_email_id {
            rewrites.push(OperationRewrite::Remove { id: waiting.id });
        }
    }
    store.rewrite_operations(&rewrites)
}

pub fn enqueue_empty_mailbox_tx(
    tx: &mut WriteTx<'_>,
    account_id: &str,
    mailbox_id: i64,
) -> Result<()> {
    let mut rewrites = Vec::new();
    for waiting in tx.waiting_operations(account_id, "empty_mailbox")? {
        let Ok(Operation::EmptyMailbox {
            mailbox_id: waiting_mailbox_id,
        }) = serde_json::from_str(&waiting.payload)
        else {
            continue;
        };
        if waiting_mailbox_id == mailbox_id {
            rewrites.push(OperationRewrite::Remove { id: waiting.id });
        }
    }
    let operation = Operation::EmptyMailbox { mailbox_id };
    tx.enqueue_operation(
        account_id,
        operation.kind(),
        &serialize(&operation),
        &rewrites,
        0,
    )?;
    Ok(())
}

#[cfg(test)]
pub fn enqueue(store: &Store, account_id: &str, operation: &Operation) -> Result<()> {
    match operation {
        Operation::Send {
            raw,
            envelope_from,
            recipients,
            subject,
            state,
            scheduled_at,
            message_id,
            follow_up_at,
        } if !raw.is_empty() => {
            let resolved_subject = subject.clone().unwrap_or_else(|| {
                mail_mime::parse_summary(raw.as_bytes(), &[])
                    .subject
                    .unwrap_or_default()
            });
            enqueue_send_replacing(
                store,
                account_id,
                raw.as_bytes(),
                envelope_from.clone(),
                recipients.clone(),
                resolved_subject,
                *state,
                *scheduled_at,
                message_id.clone(),
                *follow_up_at,
                None,
            )?;
        }
        Operation::AppendSent { raw } if !raw.is_empty() => {
            let metadata = Operation::AppendSent { raw: String::new() };
            store.enqueue_operation_with_blob(
                account_id,
                metadata.kind(),
                &serialize(&metadata),
                raw.as_bytes(),
                &[],
                0,
            )?;
        }
        Operation::AppendDraft {
            raw,
            message_id,
            replaces_email_id,
        } if !raw.is_empty() => {
            let metadata = Operation::AppendDraft {
                raw: String::new(),
                message_id: message_id.clone(),
                replaces_email_id: *replaces_email_id,
            };
            store.enqueue_operation_with_blob(
                account_id,
                metadata.kind(),
                &serialize(&metadata),
                raw.as_bytes(),
                &[],
                0,
            )?;
        }
        _ => {
            store.enqueue_operation(account_id, operation.kind(), &serialize(operation), &[], 0)?;
        }
    }
    Ok(())
}

fn serialize(operation: &Operation) -> String {
    serde_json::to_string(operation).expect("operations serialize to JSON")
}

#[cfg(test)]
#[path = "../../../tests/mail_sync/operations.rs"]
mod tests;
