use std::collections::{BTreeSet, HashMap, HashSet};

use mail_model::{
    CompiledInboxRule, FetchedMessage, InboxRule, InboxRuleAction, InboxRuleFieldMask,
    InboxRuleMessageView, InboxRuleRunResult, InboxRuleUndoEntry, Keyword, MailboxRole,
    NormalizedInboxRuleHeaders, Result, now_millis,
};
use mail_store::{
    INBOX_RULE_BATCH_SIZE, InboxRuleBatchCandidate, InboxRuleCandidate, Store, WriteTx,
};

use crate::operations;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
enum RelocationTarget {
    Folder(i64),
    Archive,
    Trash,
}

#[derive(Debug, Default)]
struct MessageRulePlan {
    matched: bool,
    mark_as_read: bool,
    star: bool,
    relocation: Option<RelocationTarget>,
    skipped_missing_folder: bool,
}

fn evaluate_rules_for_message<M>(
    rules: &[&CompiledInboxRule<'_>],
    account_id: &str,
    headers: &NormalizedInboxRuleHeaders<'_, M>,
    account_mailboxes: &HashSet<i64>,
) -> MessageRulePlan
where
    M: InboxRuleMessageView + ?Sized,
{
    let mut plan = MessageRulePlan::default();
    for compiled in rules {
        let rule = compiled.rule();
        if let Some(rule_account_id) = rule.account_id.as_deref()
            && rule_account_id != account_id
        {
            continue;
        }
        if !compiled.matches(headers) {
            continue;
        }
        plan.matched = true;
        for action in &rule.actions {
            match *action {
                InboxRuleAction::MarkAsRead => plan.mark_as_read = true,
                InboxRuleAction::Star => plan.star = true,
                InboxRuleAction::MoveToFolder { mailbox_id } => {
                    if !account_mailboxes.contains(&mailbox_id) {
                        eprintln!(
                            "mail-sync: skipping inbox rule {} ('{}') move action for account {}: target folder {} no longer exists",
                            rule.id, rule.name, account_id, mailbox_id
                        );
                        plan.skipped_missing_folder = true;
                    } else if plan.relocation.is_none() {
                        plan.relocation = Some(RelocationTarget::Folder(mailbox_id));
                    }
                }
                InboxRuleAction::Archive => {
                    if plan.relocation.is_none() {
                        plan.relocation = Some(RelocationTarget::Archive);
                    }
                }
                InboxRuleAction::DeleteToTrash => {
                    if plan.relocation.is_none() {
                        plan.relocation = Some(RelocationTarget::Trash);
                    }
                }
            }
        }
        if rule.stop_processing {
            break;
        }
    }
    plan
}

fn resolve_relocation_mailbox_tx(
    tx: &mut WriteTx<'_>,
    account_id: &str,
    inbox_mailbox_id: i64,
    target: RelocationTarget,
) -> Result<Option<i64>> {
    let resolved = match target {
        RelocationTarget::Folder(mailbox_id) => match tx.mailbox(mailbox_id) {
            Ok(mailbox) if mailbox.account_id == account_id => Some(mailbox.id),
            _ => None,
        },
        RelocationTarget::Archive => {
            let mailbox = match tx
                .mailbox_by_role(account_id, MailboxRole::Archive)?
                .or(tx.mailbox_by_role(account_id, MailboxRole::All)?)
            {
                Some(mailbox) => mailbox,
                None => tx.ensure_archive_mailbox(account_id)?,
            };
            Some(mailbox.id)
        }
        RelocationTarget::Trash => tx
            .mailbox_by_role(account_id, MailboxRole::Trash)?
            .map(|mailbox| mailbox.id),
    };
    Ok(resolved.filter(|&target_id| target_id != inbox_mailbox_id))
}

fn apply_and_enqueue_keywords_tx(
    tx: &mut WriteTx<'_>,
    account_id: &str,
    email_ids: &[i64],
    add: &[Keyword],
    remove: &[Keyword],
    touched_mailboxes: &mut BTreeSet<i64>,
    changed_ids: &mut HashSet<i64>,
) -> Result<()> {
    if email_ids.is_empty() {
        return Ok(());
    }
    let (mboxes, changed) = tx.set_keywords_returning_changed(email_ids, add, remove)?;
    touched_mailboxes.extend(mboxes);
    if !changed.is_empty() {
        changed_ids.extend(changed.iter().copied());
        operations::enqueue_keywords_tx(tx, account_id, changed, add.to_vec(), remove.to_vec())?;
    }
    Ok(())
}

pub(crate) fn apply_inbox_rules_to_new_messages(
    store: &Store,
    account_id: &str,
    inbox_mailbox_id: i64,
    messages: &[FetchedMessage],
    rejected_duplicates: &[u32],
    blocked_uids: &HashSet<u32>,
) -> Result<Vec<i64>> {
    if messages.is_empty() {
        return Ok(Vec::new());
    }
    let rules = store.list_enabled_inbox_rules(Some(account_id))?;
    if rules.is_empty() {
        return Ok(Vec::new());
    }
    let rejected: HashSet<u32> = rejected_duplicates.iter().copied().collect();
    let eligible: Vec<&FetchedMessage> = messages
        .iter()
        .filter(|message| !rejected.contains(&message.uid) && !blocked_uids.contains(&message.uid))
        .collect();
    if eligible.is_empty() {
        return Ok(Vec::new());
    }
    let uids: Vec<u32> = eligible.iter().map(|message| message.uid).collect();
    let email_ids_by_uid = store.email_id_map_for_uids(inbox_mailbox_id, &uids)?;
    if email_ids_by_uid.is_empty() {
        return Ok(Vec::new());
    }
    let candidates: Vec<InboxRuleCandidate> = eligible
        .into_iter()
        .filter_map(|message| {
            email_ids_by_uid
                .get(&message.uid)
                .map(|&email_id| InboxRuleCandidate {
                    email_id,
                    account_id: account_id.to_owned(),
                    mailbox_id: inbox_mailbox_id,
                    headers: message.headers.clone(),
                })
        })
        .collect();
    if candidates.is_empty() {
        return Ok(Vec::new());
    }
    let (_, changed_mailboxes, _) = execute_rules_on_candidates(store, &rules, &candidates)?;
    Ok(changed_mailboxes)
}

#[derive(Debug, Default)]
struct InboxActionBuckets {
    matched_email_ids: Vec<i64>,
    read_ids: Vec<i64>,
    star_ids: Vec<i64>,
    moves_by_target: HashMap<RelocationTarget, Vec<i64>>,
    skipped_missing_folder: bool,
}

impl InboxActionBuckets {
    fn record(&mut self, email_id: i64, plan: MessageRulePlan) {
        if plan.skipped_missing_folder {
            self.skipped_missing_folder = true;
        }
        if !plan.matched {
            return;
        }
        self.matched_email_ids.push(email_id);
        if plan.mark_as_read {
            self.read_ids.push(email_id);
        }
        if plan.star {
            self.star_ids.push(email_id);
        }
        if let Some(target) = plan.relocation {
            self.moves_by_target
                .entry(target)
                .or_default()
                .push(email_id);
        }
    }
}

trait BatchRunObserver {
    fn on_skipped_inbox(&mut self) {}
    fn on_scanned_inbox(&mut self) {}
    fn on_batch_fetched(&mut self, _batch_len: usize) {}
    fn on_candidate_evaluated(&mut self, _candidate: &InboxRuleBatchCandidate) {}
}

struct NoopBatchRunObserver;

impl BatchRunObserver for NoopBatchRunObserver {}

#[cfg(test)]
#[derive(Debug, Default, Clone, Copy, PartialEq, Eq)]
pub(crate) struct InboxRuleBatchRunStats {
    pub scanned_inboxes: usize,
    pub skipped_inboxes: usize,
    pub batches_fetched: usize,
    pub peak_batch_size: usize,
    pub rows_scanned: usize,
    pub json_parse_count: usize,
}

#[cfg(test)]
impl BatchRunObserver for InboxRuleBatchRunStats {
    fn on_skipped_inbox(&mut self) {
        self.skipped_inboxes += 1;
    }

    fn on_scanned_inbox(&mut self) {
        self.scanned_inboxes += 1;
    }

    fn on_batch_fetched(&mut self, batch_len: usize) {
        self.batches_fetched += 1;
        self.peak_batch_size = self.peak_batch_size.max(batch_len);
        self.rows_scanned += batch_len;
    }

    fn on_candidate_evaluated(&mut self, candidate: &InboxRuleBatchCandidate) {
        self.json_parse_count += candidate.json_parse_count();
    }
}

fn commit_inbox_rule_actions(
    store: &Store,
    account_id: String,
    inbox_mailbox_id: i64,
    buckets: InboxActionBuckets,
    result: &mut InboxRuleRunResult,
    changed_mailboxes: &mut BTreeSet<i64>,
    affected_accounts: &mut HashSet<String>,
) -> Result<()> {
    if buckets.skipped_missing_folder {
        result.skipped_missing_folder = true;
    }
    if buckets.matched_email_ids.is_empty() {
        return Ok(());
    }
    result.matched_count = result
        .matched_count
        .saturating_add(u32::try_from(buckets.matched_email_ids.len()).unwrap_or(u32::MAX));

    if buckets.read_ids.is_empty()
        && buckets.star_ids.is_empty()
        && buckets.moves_by_target.is_empty()
    {
        return Ok(());
    }

    let (tx_mailboxes, tx_undo, tx_updated_count, tx_moved_count, tx_skipped_missing) = store
        .write_tx(|tx| {
            let mut touched_mailboxes: BTreeSet<i64> = BTreeSet::new();
            let mut marked_read_set: HashSet<i64> = HashSet::new();
            let mut starred_set: HashSet<i64> = HashSet::new();
            let mut moved_to_map: HashMap<i64, i64> = HashMap::new();
            let mut skipped_missing = false;

            apply_and_enqueue_keywords_tx(
                tx,
                &account_id,
                &buckets.read_ids,
                &[Keyword::Seen],
                &[],
                &mut touched_mailboxes,
                &mut marked_read_set,
            )?;

            apply_and_enqueue_keywords_tx(
                tx,
                &account_id,
                &buckets.star_ids,
                &[Keyword::Flagged],
                &[],
                &mut touched_mailboxes,
                &mut starred_set,
            )?;

            let now = now_millis();
            for (target, email_ids) in buckets.moves_by_target {
                let Some(target_mailbox_id) =
                    resolve_relocation_mailbox_tx(tx, &account_id, inbox_mailbox_id, target)?
                else {
                    if matches!(target, RelocationTarget::Folder(_)) {
                        skipped_missing = true;
                    }
                    continue;
                };
                let sources =
                    tx.move_emails(&email_ids, inbox_mailbox_id, Some(target_mailbox_id))?;
                if !sources.is_empty() {
                    for source in &sources {
                        moved_to_map.insert(source.email_id, target_mailbox_id);
                    }
                    operations::enqueue_relocation_tx(
                        tx,
                        &account_id,
                        sources,
                        Some(target_mailbox_id),
                        now,
                    )?;
                    touched_mailboxes.insert(inbox_mailbox_id);
                    touched_mailboxes.insert(target_mailbox_id);
                }
            }

            let mut undo_entries = Vec::new();
            let mut updated_ids: HashSet<i64> = HashSet::new();
            for email_id in &buckets.matched_email_ids {
                let marked_read = marked_read_set.contains(email_id);
                let starred = starred_set.contains(email_id);
                let moved_to_mailbox_id = moved_to_map.get(email_id).copied();
                if marked_read || starred || moved_to_mailbox_id.is_some() {
                    updated_ids.insert(*email_id);
                    undo_entries.push(InboxRuleUndoEntry {
                        account_id: account_id.clone(),
                        email_id: *email_id,
                        original_mailbox_id: inbox_mailbox_id,
                        moved_to_mailbox_id,
                        marked_read,
                        starred,
                    });
                }
            }

            Ok((
                touched_mailboxes,
                undo_entries,
                u32::try_from(updated_ids.len()).unwrap_or(u32::MAX),
                u32::try_from(moved_to_map.len()).unwrap_or(u32::MAX),
                skipped_missing,
            ))
        })?;

    if tx_skipped_missing {
        result.skipped_missing_folder = true;
    }
    if tx_updated_count > 0 {
        affected_accounts.insert(account_id);
    }
    result.updated_count = result.updated_count.saturating_add(tx_updated_count);
    result.moved_count = result.moved_count.saturating_add(tx_moved_count);
    result.undo_entries.extend(tx_undo);
    changed_mailboxes.extend(tx_mailboxes);
    Ok(())
}

pub(crate) fn execute_rules_on_existing_inboxes(
    store: &Store,
    rules: &[InboxRule],
    account_id: Option<&str>,
) -> Result<(InboxRuleRunResult, Vec<i64>, HashSet<String>)> {
    let mut observer = NoopBatchRunObserver;
    execute_rules_on_existing_inboxes_inner(
        store,
        rules,
        account_id,
        INBOX_RULE_BATCH_SIZE,
        &mut observer,
    )
}

#[cfg(test)]
pub(crate) fn execute_rules_on_existing_inboxes_with_batch_size(
    store: &Store,
    rules: &[InboxRule],
    account_id: Option<&str>,
    batch_size: usize,
) -> Result<(
    InboxRuleRunResult,
    Vec<i64>,
    HashSet<String>,
    InboxRuleBatchRunStats,
)> {
    let mut stats = InboxRuleBatchRunStats::default();
    let (result, changed_mailboxes, affected_accounts) =
        execute_rules_on_existing_inboxes_inner(store, rules, account_id, batch_size, &mut stats)?;
    Ok((result, changed_mailboxes, affected_accounts, stats))
}

#[derive(Default)]
struct InboxRuleExecutionAccumulator {
    result: InboxRuleRunResult,
    changed_mailboxes: BTreeSet<i64>,
    affected_accounts: HashSet<String>,
}

impl InboxRuleExecutionAccumulator {
    fn finish(self) -> (InboxRuleRunResult, Vec<i64>, HashSet<String>) {
        (
            self.result,
            self.changed_mailboxes.into_iter().collect(),
            self.affected_accounts,
        )
    }
}

fn evaluate_and_record_candidate<M>(
    applicable_rules: &[&CompiledInboxRule<'_>],
    account_id: &str,
    email_id: i64,
    message: &M,
    account_mailboxes: &HashSet<i64>,
    buckets: &mut InboxActionBuckets,
) where
    M: InboxRuleMessageView + ?Sized,
{
    let normalized = NormalizedInboxRuleHeaders::new(message);
    let plan =
        evaluate_rules_for_message(applicable_rules, account_id, &normalized, account_mailboxes);
    buckets.record(email_id, plan);
}

fn execute_account_inbox_rules<O, F>(
    store: &Store,
    compiled_rules: &[CompiledInboxRule<'_>],
    account_id: String,
    inbox_mailbox_id: i64,
    observer: &mut O,
    acc: &mut InboxRuleExecutionAccumulator,
    populate_buckets: F,
) -> Result<()>
where
    O: BatchRunObserver,
    F: FnOnce(
        &[&CompiledInboxRule<'_>],
        &str,
        &HashSet<i64>,
        &mut O,
        &mut InboxActionBuckets,
    ) -> Result<()>,
{
    let applicable_rules: Vec<&CompiledInboxRule<'_>> = compiled_rules
        .iter()
        .filter(|compiled| {
            compiled
                .rule()
                .account_id
                .as_deref()
                .is_none_or(|scoped| scoped == account_id)
        })
        .collect();
    if applicable_rules.is_empty() {
        observer.on_skipped_inbox();
        return Ok(());
    }
    observer.on_scanned_inbox();

    let account_mailboxes: HashSet<i64> = store
        .list_mailboxes(Some(&account_id))?
        .into_iter()
        .map(|mailbox| mailbox.id)
        .collect();

    let mut buckets = InboxActionBuckets::default();
    populate_buckets(
        &applicable_rules,
        &account_id,
        &account_mailboxes,
        observer,
        &mut buckets,
    )?;

    commit_inbox_rule_actions(
        store,
        account_id,
        inbox_mailbox_id,
        buckets,
        &mut acc.result,
        &mut acc.changed_mailboxes,
        &mut acc.affected_accounts,
    )
}

fn execute_rules_on_existing_inboxes_inner(
    store: &Store,
    rules: &[InboxRule],
    account_id: Option<&str>,
    batch_size: usize,
    observer: &mut impl BatchRunObserver,
) -> Result<(InboxRuleRunResult, Vec<i64>, HashSet<String>)> {
    if rules.is_empty() {
        return Ok((InboxRuleRunResult::default(), Vec::new(), HashSet::new()));
    }

    let batch_size = batch_size.max(1);
    let compiled_rules: Vec<CompiledInboxRule<'_>> = rules.iter().map(InboxRule::compile).collect();
    let inboxes = store.inbox_mailboxes_for_rules(account_id)?;
    let mut acc = InboxRuleExecutionAccumulator::default();

    for inbox in inboxes {
        let inbox_mailbox_id = inbox.mailbox_id;
        execute_account_inbox_rules(
            store,
            &compiled_rules,
            inbox.account_id,
            inbox_mailbox_id,
            observer,
            &mut acc,
            |applicable_rules, account_id, account_mailboxes, observer, buckets| {
                let field_mask = InboxRuleFieldMask::from_rules(
                    applicable_rules.iter().map(|compiled| compiled.rule()),
                );
                let mut cursor = 0_i64;
                loop {
                    let batch = store.inbox_rule_candidates_batch(
                        inbox_mailbox_id,
                        cursor,
                        batch_size,
                        field_mask,
                    )?;
                    let count = batch.len();
                    observer.on_batch_fetched(count);
                    if let Some(last) = batch.last() {
                        cursor = last.email_id;
                    }
                    for candidate in &batch {
                        evaluate_and_record_candidate(
                            applicable_rules,
                            account_id,
                            candidate.email_id,
                            candidate,
                            account_mailboxes,
                            buckets,
                        );
                        observer.on_candidate_evaluated(candidate);
                    }
                    if count < batch_size {
                        break;
                    }
                }
                Ok(())
            },
        )?;
    }

    Ok(acc.finish())
}

pub(crate) fn execute_rules_on_candidates(
    store: &Store,
    rules: &[InboxRule],
    candidates: &[InboxRuleCandidate],
) -> Result<(InboxRuleRunResult, Vec<i64>, HashSet<String>)> {
    if rules.is_empty() || candidates.is_empty() {
        return Ok((InboxRuleRunResult::default(), Vec::new(), HashSet::new()));
    }

    let compiled_rules: Vec<CompiledInboxRule<'_>> = rules.iter().map(InboxRule::compile).collect();

    // Group candidates by (account_id, inbox_mailbox_id).
    let mut by_account_inbox: HashMap<(String, i64), Vec<&InboxRuleCandidate>> = HashMap::new();
    for candidate in candidates {
        by_account_inbox
            .entry((candidate.account_id.clone(), candidate.mailbox_id))
            .or_default()
            .push(candidate);
    }

    let mut observer = NoopBatchRunObserver;
    let mut acc = InboxRuleExecutionAccumulator::default();

    for ((account_id, inbox_mailbox_id), group) in by_account_inbox {
        execute_account_inbox_rules(
            store,
            &compiled_rules,
            account_id,
            inbox_mailbox_id,
            &mut observer,
            &mut acc,
            |applicable_rules, account_id, account_mailboxes, _observer, buckets| {
                for candidate in group {
                    evaluate_and_record_candidate(
                        applicable_rules,
                        account_id,
                        candidate.email_id,
                        &candidate.headers,
                        account_mailboxes,
                        buckets,
                    );
                }
                Ok(())
            },
        )?;
    }

    Ok(acc.finish())
}

pub(crate) fn undo_inbox_rule_entries(
    store: &Store,
    entries: &[InboxRuleUndoEntry],
) -> Result<(u32, Vec<i64>, HashSet<String>)> {
    if entries.is_empty() {
        return Ok((0, Vec::new(), HashSet::new()));
    }

    let mut by_account: HashMap<String, Vec<&InboxRuleUndoEntry>> = HashMap::new();
    for entry in entries {
        by_account
            .entry(entry.account_id.clone())
            .or_default()
            .push(entry);
    }

    let mut reverted_count: u32 = 0;
    let mut changed_mailboxes: BTreeSet<i64> = BTreeSet::new();
    let mut affected_accounts: HashSet<String> = HashSet::new();

    for (account_id, account_entries) in by_account {
        let mut moves: HashMap<(i64, i64), Vec<i64>> = HashMap::new();
        let mut unread_ids = Vec::new();
        let mut unstar_ids = Vec::new();

        for entry in account_entries {
            if let Some(moved_to) = entry.moved_to_mailbox_id {
                moves
                    .entry((moved_to, entry.original_mailbox_id))
                    .or_default()
                    .push(entry.email_id);
            }
            if entry.marked_read {
                unread_ids.push(entry.email_id);
            }
            if entry.starred {
                unstar_ids.push(entry.email_id);
            }
        }

        let (tx_mailboxes, tx_reverted) = store.write_tx(|tx| {
            let mut touched: BTreeSet<i64> = BTreeSet::new();
            let mut reverted_ids: HashSet<i64> = HashSet::new();
            let now = now_millis();

            // Move messages back to their original Inbox first.
            for ((from_mailbox_id, to_mailbox_id), email_ids) in moves {
                let sources = tx.move_emails(&email_ids, from_mailbox_id, Some(to_mailbox_id))?;
                if !sources.is_empty() {
                    for source in &sources {
                        reverted_ids.insert(source.email_id);
                    }
                    operations::enqueue_relocation_tx(
                        tx,
                        &account_id,
                        sources,
                        Some(to_mailbox_id),
                        now,
                    )?;
                    touched.insert(from_mailbox_id);
                    touched.insert(to_mailbox_id);
                }
            }

            apply_and_enqueue_keywords_tx(
                tx,
                &account_id,
                &unread_ids,
                &[],
                &[Keyword::Seen],
                &mut touched,
                &mut reverted_ids,
            )?;

            apply_and_enqueue_keywords_tx(
                tx,
                &account_id,
                &unstar_ids,
                &[],
                &[Keyword::Flagged],
                &mut touched,
                &mut reverted_ids,
            )?;

            Ok((
                touched,
                u32::try_from(reverted_ids.len()).unwrap_or(u32::MAX),
            ))
        })?;

        if tx_reverted > 0 {
            affected_accounts.insert(account_id);
        }
        reverted_count = reverted_count.saturating_add(tx_reverted);
        changed_mailboxes.extend(tx_mailboxes);
    }

    Ok((
        reverted_count,
        changed_mailboxes.into_iter().collect(),
        affected_accounts,
    ))
}

#[cfg(test)]
mod tests {
    use std::collections::HashSet;

    use mail_model::{
        Account, Address, Authentication, FetchedMessage, Flags, InboxRuleAction,
        InboxRuleCondition, InboxRuleInput, InboxRuleMatchMode, MailboxRole, ParsedHeaders,
        RemoteMailbox, Security, ServerEndpoint,
    };
    use mail_store::Store;

    use super::*;

    fn collect_inbox_candidates_for_test(
        store: &Store,
        account_id: Option<&str>,
    ) -> Vec<InboxRuleCandidate> {
        let inboxes = store.inbox_mailboxes_for_rules(account_id).unwrap();
        let mut all = Vec::new();
        for inbox in inboxes {
            let mut cursor = 0_i64;
            loop {
                let batch = store
                    .inbox_rule_candidates_batch(
                        inbox.mailbox_id,
                        cursor,
                        INBOX_RULE_BATCH_SIZE,
                        InboxRuleFieldMask::ALL,
                    )
                    .unwrap();
                let count = batch.len();
                if let Some(last) = batch.last() {
                    cursor = last.email_id;
                }
                for row in batch {
                    let from = row.sender_addresses().to_vec();
                    let to = row.to_addresses().to_vec();
                    let cc = row.cc_addresses().to_vec();
                    all.push(InboxRuleCandidate {
                        email_id: row.email_id,
                        account_id: inbox.account_id.clone(),
                        mailbox_id: inbox.mailbox_id,
                        headers: ParsedHeaders {
                            subject: row.subject,
                            from,
                            to,
                            cc,
                            original_sender: row.original_sender,
                            has_attachment: row.has_attachment,
                            ..ParsedHeaders::default()
                        },
                    });
                }
                if count < INBOX_RULE_BATCH_SIZE {
                    break;
                }
            }
        }
        all
    }

    fn test_store() -> (Store, std::path::PathBuf) {
        use std::sync::atomic::{AtomicU64, Ordering};
        static COUNTER: AtomicU64 = AtomicU64::new(0);
        let seq = COUNTER.fetch_add(1, Ordering::Relaxed);
        let dir = std::env::temp_dir().join(format!(
            "mail-sync-inbox-rules-{}-{}-{}",
            std::process::id(),
            now_millis(),
            seq
        ));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        let store = Store::open(&dir.join("mail.db")).unwrap();
        (store, dir)
    }

    fn test_account(id: &str) -> Account {
        let endpoint = ServerEndpoint {
            host: "imap.example.com".into(),
            port: 993,
            security: Security::Tls,
        };
        Account {
            id: id.into(),
            email: format!("{id}@example.com"),
            display_name: id.into(),
            username: id.into(),
            smtp_username: None,
            imap: endpoint.clone(),
            smtp: endpoint,
            color: 0,
            created_at: 0,
            authentication: Authentication::Password,
            oauth_server: None,
            sync_window_days: mail_model::DEFAULT_SYNC_WINDOW_DAYS,
        }
    }

    fn remote_mailbox(name: &str, role: Option<MailboxRole>) -> RemoteMailbox {
        RemoteMailbox {
            name: name.into(),
            remote_name: name.into(),
            role,
            depth: 0,
            selectable: true,
        }
    }

    fn fetched(uid: u32, from: &str, subject: &str, has_attachment: bool) -> FetchedMessage {
        FetchedMessage {
            uid,
            flags: Flags::default(),
            internal_date: Some(1_700_000_000_000 + i64::from(uid) * 1000),
            size: 1024,
            headers: ParsedHeaders {
                message_id: Some(format!("<msg-{uid}@example.com>")),
                subject: Some(subject.into()),
                from: vec![Address {
                    name: None,
                    email: from.into(),
                }],
                to: vec![Address {
                    name: None,
                    email: "ops@team.io".into(),
                }],
                has_attachment,
                ..ParsedHeaders::default()
            },
        }
    }

    fn setup_account_with_mailboxes(store: &Store) -> (i64, i64, i64, i64) {
        store.insert_account(&test_account("acc1")).unwrap();
        store
            .replace_mailboxes(
                "acc1",
                &[
                    remote_mailbox("INBOX", Some(MailboxRole::Inbox)),
                    remote_mailbox("Receipts", None),
                    remote_mailbox("Archive", Some(MailboxRole::Archive)),
                    remote_mailbox("Trash", Some(MailboxRole::Trash)),
                ],
            )
            .unwrap();
        let mailboxes = store.list_mailboxes(Some("acc1")).unwrap();
        let inbox = mailboxes
            .iter()
            .find(|m| m.role == Some(MailboxRole::Inbox))
            .unwrap()
            .id;
        let receipts = mailboxes
            .iter()
            .find(|m| m.remote_name == "Receipts")
            .unwrap()
            .id;
        let archive = mailboxes
            .iter()
            .find(|m| m.role == Some(MailboxRole::Archive))
            .unwrap()
            .id;
        let trash = mailboxes
            .iter()
            .find(|m| m.role == Some(MailboxRole::Trash))
            .unwrap()
            .id;
        (inbox, receipts, archive, trash)
    }

    #[test]
    fn post_sync_rules_apply_actions_enqueue_imap_ops_and_respect_stop_and_blocked() {
        let (store, dir) = test_store();
        let (inbox, receipts, archive, _trash) = setup_account_with_mailboxes(&store);

        // Rule 1: billing@acme.com + attachment -> Move to Receipts + Mark as read + Stop processing.
        store
            .create_inbox_rule(
                &InboxRuleInput {
                    name: "Receipts with PDFs".into(),
                    account_id: Some("acc1".into()),
                    enabled: true,
                    match_mode: InboxRuleMatchMode::All,
                    stop_processing: true,
                    conditions: vec![
                        InboxRuleCondition::FromEquals {
                            value: "billing@acme.com".into(),
                        },
                        InboxRuleCondition::HasAttachment,
                    ],
                    actions: vec![
                        InboxRuleAction::MoveToFolder {
                            mailbox_id: receipts,
                        },
                        InboxRuleAction::MarkAsRead,
                    ],
                },
                1_000,
            )
            .unwrap();

        // Rule 2: lower priority rule that would star and archive any acme.com email.
        store
            .create_inbox_rule(
                &InboxRuleInput {
                    name: "Catch-all Acme".into(),
                    account_id: None,
                    enabled: true,
                    match_mode: InboxRuleMatchMode::Any,
                    stop_processing: false,
                    conditions: vec![InboxRuleCondition::FromContains {
                        value: "acme.com".into(),
                    }],
                    actions: vec![InboxRuleAction::Star, InboxRuleAction::Archive],
                },
                2_000,
            )
            .unwrap();

        let messages = vec![
            fetched(10, "billing@acme.com", "Invoice #1", true),
            fetched(11, "news@acme.com", "Weekly update", false),
            fetched(12, "blocked@acme.com", "Spammy", false),
            fetched(13, "billing@acme.com", "Duplicate receipt", true),
        ];
        store
            .insert_messages_tracking_duplicates("acc1", inbox, &messages)
            .unwrap();

        // Simulate uid 12 already routed to Junk by auto_route_blocked_senders, and uid 13 rejected as duplicate.
        let blocked_uids: HashSet<u32> = [12].into_iter().collect();
        let rejected_duplicates = vec![13];

        let changed = apply_inbox_rules_to_new_messages(
            &store,
            "acc1",
            inbox,
            &messages,
            &rejected_duplicates,
            &blocked_uids,
        )
        .unwrap();

        assert!(changed.contains(&receipts));
        assert!(changed.contains(&archive));

        // UID 10 should be in Receipts, seen=true, flagged=false (Rule 2 stopped).
        let receipts_emails = store.email_ids_for_uids(receipts, &[10]).unwrap();
        assert_eq!(receipts_emails.len(), 0); // moved locally has uid = NULL until IMAP confirms
        let receipts_page = store
            .list_threads(
                mail_model::ThreadScope::Mailbox(receipts),
                &mail_model::ThreadFilter::default(),
                None,
                None,
                20,
            )
            .unwrap();
        assert_eq!(receipts_page.threads.len(), 1);
        assert_eq!(receipts_page.threads[0].unread_count, 0);
        assert!(!receipts_page.threads[0].is_flagged);

        // UID 11 should be in Archive and flagged=true.
        let archive_page = store
            .list_threads(
                mail_model::ThreadScope::Mailbox(archive),
                &mail_model::ThreadFilter::default(),
                None,
                None,
                20,
            )
            .unwrap();
        assert_eq!(archive_page.threads.len(), 1);
        assert!(archive_page.threads[0].is_flagged);

        // UID 12 (blocked) and UID 13 (duplicate) stayed untouched in Inbox by rule engine.
        let inbox_page = store
            .list_threads(
                mail_model::ThreadScope::Mailbox(inbox),
                &mail_model::ThreadFilter::default(),
                None,
                None,
                20,
            )
            .unwrap();
        assert_eq!(inbox_page.threads.len(), 2);

        // Verify IMAP operations were enqueued (set_keywords + move).
        let pending_keywords = store
            .write_tx(|tx| tx.waiting_operations("acc1", "set_keywords"))
            .unwrap();
        let pending_moves = store
            .write_tx(|tx| tx.waiting_operations("acc1", "move"))
            .unwrap();
        assert_eq!(pending_keywords.len(), 2); // Seen for uid 10, Flagged for uid 11
        assert_eq!(pending_moves.len(), 2); // Move to Receipts + Move to Archive

        drop(store);
        std::fs::remove_dir_all(&dir).ok();
    }

    #[test]
    fn missing_target_folder_is_skipped_safely_and_run_existing_supports_undo() {
        let (store, dir) = test_store();
        let (inbox, receipts, _archive, trash) = setup_account_with_mailboxes(&store);

        let missing_folder_rule = store
            .create_inbox_rule(
                &InboxRuleInput {
                    name: "Broken folder rule".into(),
                    account_id: Some("acc1".into()),
                    enabled: true,
                    match_mode: InboxRuleMatchMode::All,
                    stop_processing: false,
                    conditions: vec![InboxRuleCondition::SubjectContains {
                        value: "Alert".into(),
                    }],
                    actions: vec![
                        InboxRuleAction::MoveToFolder {
                            mailbox_id: receipts,
                        },
                        InboxRuleAction::MarkAsRead,
                    ],
                },
                1_000,
            )
            .unwrap();

        // Simulate the target folder being deleted on the server after the rule was saved.
        store
            .replace_mailboxes(
                "acc1",
                &[
                    remote_mailbox("INBOX", Some(MailboxRole::Inbox)),
                    remote_mailbox("Archive", Some(MailboxRole::Archive)),
                    remote_mailbox("Trash", Some(MailboxRole::Trash)),
                ],
            )
            .unwrap();

        let trash_rule = store
            .create_inbox_rule(
                &InboxRuleInput {
                    name: "Delete promos".into(),
                    account_id: Some("acc1".into()),
                    enabled: true,
                    match_mode: InboxRuleMatchMode::All,
                    stop_processing: false,
                    conditions: vec![InboxRuleCondition::SubjectContains {
                        value: "Promo".into(),
                    }],
                    actions: vec![InboxRuleAction::DeleteToTrash, InboxRuleAction::Star],
                },
                2_000,
            )
            .unwrap();

        let messages = vec![
            fetched(20, "ops@team.io", "Urgent Alert", false),
            fetched(21, "deals@shop.com", "Big Promo", false),
        ];
        store
            .insert_messages_tracking_duplicates("acc1", inbox, &messages)
            .unwrap();

        // Run broken folder rule on existing Inbox: skips move safely, marks read, sets skipped_missing_folder.
        let (res, _, _) =
            execute_rules_on_existing_inboxes(&store, &[missing_folder_rule], Some("acc1"))
                .unwrap();
        assert_eq!(res.matched_count, 1);
        assert_eq!(res.moved_count, 0);
        assert_eq!(res.updated_count, 1);
        assert!(res.skipped_missing_folder);

        // Run trash rule on existing Inbox and then Undo it.
        let (res2, _, _) =
            execute_rules_on_existing_inboxes(&store, &[trash_rule], Some("acc1")).unwrap();
        assert_eq!(res2.matched_count, 1);
        assert_eq!(res2.moved_count, 1);
        assert_eq!(res2.undo_entries.len(), 1);
        assert_eq!(res2.undo_entries[0].moved_to_mailbox_id, Some(trash));
        assert!(res2.undo_entries[0].starred);

        let trash_page = store
            .list_threads(
                mail_model::ThreadScope::Mailbox(trash),
                &mail_model::ThreadFilter::default(),
                None,
                None,
                20,
            )
            .unwrap();
        assert_eq!(trash_page.threads.len(), 1);

        // Undo moves message back to Inbox and unstars it.
        let (reverted, _, _) = undo_inbox_rule_entries(&store, &res2.undo_entries).unwrap();
        assert_eq!(reverted, 1);

        let trash_after = store
            .list_threads(
                mail_model::ThreadScope::Mailbox(trash),
                &mail_model::ThreadFilter::default(),
                None,
                None,
                20,
            )
            .unwrap();
        assert_eq!(trash_after.threads.len(), 0);

        let inbox_after = store
            .list_threads(
                mail_model::ThreadScope::Mailbox(inbox),
                &mail_model::ThreadFilter::default(),
                None,
                None,
                20,
            )
            .unwrap();
        assert_eq!(inbox_after.threads.len(), 2);
        assert!(inbox_after.threads.iter().all(|t| !t.is_flagged));

        drop(store);
        std::fs::remove_dir_all(&dir).ok();
    }

    #[test]
    fn mark_as_read_rule_is_idempotent_and_supports_undo() {
        let (store, dir) = test_store();
        let (inbox, _receipts, _archive, _trash) = setup_account_with_mailboxes(&store);

        let mark_read_rule = store
            .create_inbox_rule(
                &InboxRuleInput {
                    name: "Mark newsletters read".into(),
                    account_id: Some("acc1".into()),
                    enabled: true,
                    match_mode: InboxRuleMatchMode::All,
                    stop_processing: false,
                    conditions: vec![InboxRuleCondition::SubjectContains {
                        value: "Digest".into(),
                    }],
                    actions: vec![InboxRuleAction::MarkAsRead],
                },
                1_000,
            )
            .unwrap();

        let messages = vec![fetched(30, "news@example.com", "Daily Digest", false)];
        store
            .insert_messages_tracking_duplicates("acc1", inbox, &messages)
            .unwrap();

        // First application marks the message read and enqueues a set_keywords op.
        let (res1, changed1, affected1) = execute_rules_on_existing_inboxes(
            &store,
            std::slice::from_ref(&mark_read_rule),
            Some("acc1"),
        )
        .unwrap();
        assert_eq!(res1.matched_count, 1);
        assert_eq!(res1.updated_count, 1);
        assert_eq!(res1.moved_count, 0);
        assert_eq!(res1.undo_entries.len(), 1);
        assert!(res1.undo_entries[0].marked_read);
        assert!(!res1.undo_entries[0].starred);
        assert_eq!(res1.undo_entries[0].moved_to_mailbox_id, None);
        assert!(changed1.contains(&inbox));
        assert!(affected1.contains("acc1"));

        let inbox_after_apply = store
            .list_threads(
                mail_model::ThreadScope::Mailbox(inbox),
                &mail_model::ThreadFilter::default(),
                None,
                None,
                20,
            )
            .unwrap();
        assert_eq!(inbox_after_apply.threads.len(), 1);
        assert_eq!(inbox_after_apply.threads[0].unread_count, 0);

        let email_id = res1.undo_entries[0].email_id;
        let pending_after_apply = store
            .write_tx(|tx| tx.waiting_operations("acc1", "set_keywords"))
            .unwrap();
        assert_eq!(pending_after_apply.len(), 1);
        let apply_op: operations::Operation =
            serde_json::from_str(&pending_after_apply[0].payload).unwrap();
        assert_eq!(
            apply_op,
            operations::Operation::SetKeywords {
                email_ids: vec![email_id],
                add: vec![Keyword::Seen],
                remove: vec![],
            }
        );

        // Re-applying the same rule when Seen is already set is a no-op (no undo entry, no new op).
        let (res2, _changed2, affected2) =
            execute_rules_on_existing_inboxes(&store, &[mark_read_rule], Some("acc1")).unwrap();
        assert_eq!(res2.matched_count, 1);
        assert_eq!(res2.updated_count, 0);
        assert!(res2.undo_entries.is_empty());
        assert!(affected2.is_empty());

        let pending_after_reapply = store
            .write_tx(|tx| tx.waiting_operations("acc1", "set_keywords"))
            .unwrap();
        assert_eq!(pending_after_reapply.len(), 1);
        let reapply_op: operations::Operation =
            serde_json::from_str(&pending_after_reapply[0].payload).unwrap();
        assert_eq!(reapply_op, apply_op);

        // Undoing MarkAsRead marks the message unread again and updates the enqueued keyword op.
        let (reverted, undo_changed, undo_affected) =
            undo_inbox_rule_entries(&store, &res1.undo_entries).unwrap();
        assert_eq!(reverted, 1);
        assert!(undo_changed.contains(&inbox));
        assert!(undo_affected.contains("acc1"));

        let inbox_after_undo = store
            .list_threads(
                mail_model::ThreadScope::Mailbox(inbox),
                &mail_model::ThreadFilter::default(),
                None,
                None,
                20,
            )
            .unwrap();
        assert_eq!(inbox_after_undo.threads.len(), 1);
        assert_eq!(inbox_after_undo.threads[0].unread_count, 1);

        let pending_after_undo = store
            .write_tx(|tx| tx.waiting_operations("acc1", "set_keywords"))
            .unwrap();
        assert_eq!(pending_after_undo.len(), 1);
        let undo_op: operations::Operation =
            serde_json::from_str(&pending_after_undo[0].payload).unwrap();
        assert_eq!(
            undo_op,
            operations::Operation::SetKeywords {
                email_ids: vec![email_id],
                add: vec![],
                remove: vec![Keyword::Seen],
            }
        );

        // Repeating undo when Seen is already removed is also a no-op.
        let (reverted_again, _undo_changed_again, undo_affected_again) =
            undo_inbox_rule_entries(&store, &res1.undo_entries).unwrap();
        assert_eq!(reverted_again, 0);
        assert!(undo_affected_again.is_empty());

        let pending_after_reundo = store
            .write_tx(|tx| tx.waiting_operations("acc1", "set_keywords"))
            .unwrap();
        assert_eq!(pending_after_reundo.len(), 1);
        let reundo_op: operations::Operation =
            serde_json::from_str(&pending_after_reundo[0].payload).unwrap();
        assert_eq!(reundo_op, undo_op);

        drop(store);
        std::fs::remove_dir_all(&dir).ok();
    }

    fn setup_named_account(store: &Store, account_id: &str) -> (i64, i64, i64, i64) {
        store.insert_account(&test_account(account_id)).unwrap();
        store
            .replace_mailboxes(
                account_id,
                &[
                    remote_mailbox("INBOX", Some(MailboxRole::Inbox)),
                    remote_mailbox("Receipts", None),
                    remote_mailbox("Archive", Some(MailboxRole::Archive)),
                    remote_mailbox("Trash", Some(MailboxRole::Trash)),
                ],
            )
            .unwrap();
        let mailboxes = store.list_mailboxes(Some(account_id)).unwrap();
        let inbox = mailboxes
            .iter()
            .find(|m| m.role == Some(MailboxRole::Inbox))
            .unwrap()
            .id;
        let receipts = mailboxes
            .iter()
            .find(|m| m.remote_name == "Receipts")
            .unwrap()
            .id;
        let archive = mailboxes
            .iter()
            .find(|m| m.role == Some(MailboxRole::Archive))
            .unwrap()
            .id;
        let trash = mailboxes
            .iter()
            .find(|m| m.role == Some(MailboxRole::Trash))
            .unwrap()
            .id;
        (inbox, receipts, archive, trash)
    }

    #[allow(clippy::too_many_arguments)]
    fn fetched_rich(
        uid: u32,
        from_name: Option<&str>,
        from_email: &str,
        original_sender: Option<&str>,
        to_email: &str,
        cc_email: &str,
        subject: &str,
        has_attachment: bool,
    ) -> FetchedMessage {
        FetchedMessage {
            uid,
            flags: Flags::default(),
            internal_date: Some(1_700_000_000_000 + i64::from(uid) * 1000),
            size: 1024,
            headers: ParsedHeaders {
                message_id: Some(format!("<rich-msg-{uid}@example.com>")),
                subject: Some(subject.into()),
                from: vec![Address {
                    name: from_name.map(ToOwned::to_owned),
                    email: from_email.into(),
                }],
                to: vec![Address {
                    name: None,
                    email: to_email.into(),
                }],
                cc: vec![Address {
                    name: None,
                    email: cc_email.into(),
                }],
                original_sender: original_sender.map(ToOwned::to_owned),
                has_attachment,
                ..ParsedHeaders::default()
            },
        }
    }

    #[test]
    fn existing_inbox_scan_skips_json_parsing_for_subject_and_attachment_rules_and_cuts_sender_parses()
     {
        let (store, dir) = test_store();
        let (inbox, _receipts, _archive, _trash) = setup_account_with_mailboxes(&store);

        let messages: Vec<FetchedMessage> = (1..=12)
            .map(|uid| {
                fetched_rich(
                    uid,
                    Some("Billing Team"),
                    if uid % 2 == 0 {
                        "billing@acme.com"
                    } else {
                        "news@other.org"
                    },
                    if uid == 2 {
                        Some("billing@acme.com")
                    } else {
                        None
                    },
                    if uid % 3 == 0 {
                        "ops@team.io"
                    } else {
                        "user@example.com"
                    },
                    "cc-audit@team.io",
                    if uid % 4 == 0 {
                        "Monthly Invoice"
                    } else {
                        "Weekly Update"
                    },
                    uid % 5 == 0,
                )
            })
            .collect();
        store
            .insert_messages_tracking_duplicates("acc1", inbox, &messages)
            .unwrap();

        // 1. Subject-only rule must perform ZERO JSON parses.
        let subject_rule = store
            .create_inbox_rule(
                &InboxRuleInput {
                    name: "Subject only".into(),
                    account_id: Some("acc1".into()),
                    enabled: true,
                    match_mode: InboxRuleMatchMode::All,
                    stop_processing: false,
                    conditions: vec![InboxRuleCondition::SubjectContains {
                        value: "invoice".into(),
                    }],
                    actions: vec![InboxRuleAction::MarkAsRead],
                },
                1_000,
            )
            .unwrap();
        let (res_subject, _, _, stats_subject) = execute_rules_on_existing_inboxes_with_batch_size(
            &store,
            &[subject_rule],
            Some("acc1"),
            5,
        )
        .unwrap();
        assert_eq!(res_subject.matched_count, 3);
        assert_eq!(stats_subject.rows_scanned, 12);
        assert_eq!(stats_subject.peak_batch_size, 5);
        assert_eq!(
            stats_subject.json_parse_count, 0,
            "subject-only rules must not parse any JSON address columns"
        );

        // 2. Attachment-only rule must perform ZERO JSON parses.
        let attachment_rule = store
            .create_inbox_rule(
                &InboxRuleInput {
                    name: "Attachment only".into(),
                    account_id: Some("acc1".into()),
                    enabled: true,
                    match_mode: InboxRuleMatchMode::All,
                    stop_processing: false,
                    conditions: vec![InboxRuleCondition::HasAttachment],
                    actions: vec![InboxRuleAction::Star],
                },
                2_000,
            )
            .unwrap();
        let (res_attach, _, _, stats_attach) = execute_rules_on_existing_inboxes_with_batch_size(
            &store,
            &[attachment_rule],
            Some("acc1"),
            5,
        )
        .unwrap();
        assert_eq!(res_attach.matched_count, 2);
        assert_eq!(
            stats_attach.json_parse_count, 0,
            "attachment-only rules must not parse any JSON address columns"
        );

        // 3. Sender-only rule parses at most 1 JSON column per row (<= 1/3 of eager 3*N = 36),
        //    and skips from_json entirely when original_sender already matches (uid 2).
        let sender_rule = store
            .create_inbox_rule(
                &InboxRuleInput {
                    name: "Sender only".into(),
                    account_id: Some("acc1".into()),
                    enabled: true,
                    match_mode: InboxRuleMatchMode::All,
                    stop_processing: false,
                    conditions: vec![InboxRuleCondition::FromEquals {
                        value: "billing@acme.com".into(),
                    }],
                    actions: vec![InboxRuleAction::Star],
                },
                3_000,
            )
            .unwrap();
        let (res_sender, _, _, stats_sender) = execute_rules_on_existing_inboxes_with_batch_size(
            &store,
            &[sender_rule],
            Some("acc1"),
            5,
        )
        .unwrap();
        assert_eq!(res_sender.matched_count, 6);
        assert_eq!(stats_sender.json_parse_count, 11);
        assert!(stats_sender.json_parse_count <= stats_sender.rows_scanned);

        // 4. MatchMode::All short-circuiting skips from_json when SubjectContains fails.
        let combo_rule = store
            .create_inbox_rule(
                &InboxRuleInput {
                    name: "Invoice from acme".into(),
                    account_id: Some("acc1".into()),
                    enabled: true,
                    match_mode: InboxRuleMatchMode::All,
                    stop_processing: false,
                    conditions: vec![
                        InboxRuleCondition::SubjectContains {
                            value: "invoice".into(),
                        },
                        InboxRuleCondition::FromContains {
                            value: "acme".into(),
                        },
                    ],
                    actions: vec![InboxRuleAction::MarkAsRead],
                },
                4_000,
            )
            .unwrap();
        let (res_combo, _, _, stats_combo) = execute_rules_on_existing_inboxes_with_batch_size(
            &store,
            &[combo_rule],
            Some("acc1"),
            5,
        )
        .unwrap();
        assert_eq!(res_combo.matched_count, 3);
        assert_eq!(
            stats_combo.json_parse_count, 3,
            "MatchMode::All should only parse from_json for the 3 rows whose subject matched"
        );

        // 5. ToOrCcContains skips cc_json whenever to_json already matches.
        let recipient_rule = store
            .create_inbox_rule(
                &InboxRuleInput {
                    name: "Ops recipient".into(),
                    account_id: Some("acc1".into()),
                    enabled: true,
                    match_mode: InboxRuleMatchMode::All,
                    stop_processing: false,
                    conditions: vec![InboxRuleCondition::ToOrCcContains {
                        value: "ops@team.io".into(),
                    }],
                    actions: vec![InboxRuleAction::MarkAsRead],
                },
                5_000,
            )
            .unwrap();
        let (res_recip, _, _, stats_recip) = execute_rules_on_existing_inboxes_with_batch_size(
            &store,
            &[recipient_rule],
            Some("acc1"),
            5,
        )
        .unwrap();
        assert_eq!(res_recip.matched_count, 4);
        // 12 to_json parses + 8 cc_json parses (the 4 rows matching `to` skip `cc_json`).
        assert_eq!(stats_recip.json_parse_count, 20);

        drop(store);
        std::fs::remove_dir_all(&dir).ok();
    }

    #[test]
    fn existing_inbox_scan_handles_multi_batch_multi_account_stop_relocation_unicode_and_undo() {
        let (store, dir) = test_store();
        let (inbox1, receipts1, archive1, _trash1) = setup_named_account(&store, "acc1");
        let (inbox2, _receipts2, _archive2, _trash2) = setup_named_account(&store, "acc2");

        // Create a temporary folder on acc1 to test missing target folder handling.
        store
            .replace_mailboxes(
                "acc1",
                &[
                    remote_mailbox("INBOX", Some(MailboxRole::Inbox)),
                    remote_mailbox("Receipts", None),
                    remote_mailbox("TempFolder", None),
                    remote_mailbox("Archive", Some(MailboxRole::Archive)),
                    remote_mailbox("Trash", Some(MailboxRole::Trash)),
                ],
            )
            .unwrap();
        let temp_folder_id = store
            .list_mailboxes(Some("acc1"))
            .unwrap()
            .into_iter()
            .find(|m| m.remote_name == "TempFolder")
            .unwrap()
            .id;

        // Rule 1 (priority 0, acc1): Unicode subject "straße" -> Move to Receipts + MarkAsRead + stop_processing.
        let r1 = store
            .create_inbox_rule(
                &InboxRuleInput {
                    name: "Unicode stop".into(),
                    account_id: Some("acc1".into()),
                    enabled: true,
                    match_mode: InboxRuleMatchMode::All,
                    stop_processing: true,
                    conditions: vec![InboxRuleCondition::SubjectContains {
                        value: "straße".into(),
                    }],
                    actions: vec![
                        InboxRuleAction::MoveToFolder {
                            mailbox_id: receipts1,
                        },
                        InboxRuleAction::MarkAsRead,
                    ],
                },
                1_000,
            )
            .unwrap();

        // Rule 2 (priority 1, acc1): Missing folder + Star (does not stop).
        let r2 = store
            .create_inbox_rule(
                &InboxRuleInput {
                    name: "Missing folder rule".into(),
                    account_id: Some("acc1".into()),
                    enabled: true,
                    match_mode: InboxRuleMatchMode::All,
                    stop_processing: false,
                    conditions: vec![InboxRuleCondition::SubjectContains {
                        value: "ÄPFEL".into(),
                    }],
                    actions: vec![
                        InboxRuleAction::MoveToFolder {
                            mailbox_id: temp_folder_id,
                        },
                        InboxRuleAction::Star,
                    ],
                },
                2_000,
            )
            .unwrap();

        // Rule 3 (priority 2, acc1): Catch-all Archive + Star (tests stop_processing from r1
        // and fallback relocation after r2's missing folder).
        let r3 = store
            .create_inbox_rule(
                &InboxRuleInput {
                    name: "Archive fallback".into(),
                    account_id: Some("acc1".into()),
                    enabled: true,
                    match_mode: InboxRuleMatchMode::Any,
                    stop_processing: false,
                    conditions: vec![
                        InboxRuleCondition::SubjectContains {
                            value: "straße".into(),
                        },
                        InboxRuleCondition::SubjectContains {
                            value: "äpfel".into(),
                        },
                    ],
                    actions: vec![InboxRuleAction::Archive, InboxRuleAction::Star],
                },
                3_000,
            )
            .unwrap();

        // Delete TempFolder after saving r2.
        store
            .replace_mailboxes(
                "acc1",
                &[
                    remote_mailbox("INBOX", Some(MailboxRole::Inbox)),
                    remote_mailbox("Receipts", None),
                    remote_mailbox("Archive", Some(MailboxRole::Archive)),
                    remote_mailbox("Trash", Some(MailboxRole::Trash)),
                ],
            )
            .unwrap();

        // Populate 25 messages in acc1 (spanning 4 batches of size 7) and 10 messages in acc2.
        let acc1_messages: Vec<FetchedMessage> = (1..=25)
            .map(|uid| {
                let subject = if uid % 5 == 0 {
                    // Matches r1 across batch boundaries (uids 5, 10, 15, 20, 25).
                    format!("Rechnung STRASSE / Straße #{uid}")
                } else if uid % 7 == 0 {
                    // Matches r2 + r3 (uids 7, 14, 21) via Unicode case folding.
                    format!("Frische äpfel #{uid}")
                } else {
                    format!("General note #{uid}")
                };
                fetched(uid, "sender@example.com", &subject, false)
            })
            .collect();
        let acc2_messages: Vec<FetchedMessage> = (101..=110)
            .map(|uid| fetched(uid, "sender@example.com", "Straße in acc2", false))
            .collect();
        store
            .insert_messages_tracking_duplicates("acc1", inbox1, &acc1_messages)
            .unwrap();
        store
            .insert_messages_tracking_duplicates("acc2", inbox2, &acc2_messages)
            .unwrap();

        let write_tx_before = store.write_transaction_count();
        let (res, changed, affected, stats) =
            execute_rules_on_existing_inboxes_with_batch_size(&store, &[r1, r2, r3], None, 7)
                .unwrap();
        let write_tx_delta = store.write_transaction_count() - write_tx_before;

        // acc2 had no applicable rules, so it was skipped completely.
        assert_eq!(stats.scanned_inboxes, 1);
        assert_eq!(stats.skipped_inboxes, 1);
        assert_eq!(stats.batches_fetched, 4);
        assert_eq!(stats.peak_batch_size, 7);
        assert_eq!(stats.rows_scanned, 25);
        assert_eq!(stats.json_parse_count, 0);
        // Single write_tx for acc1's inbox across all 4 batches.
        assert_eq!(write_tx_delta, 1);

        // 5 messages matched r1 (stopped before r3 -> Receipts, read, NOT starred),
        // 3 messages matched r2 + r3 (skipped missing folder + Archive + starred).
        assert_eq!(res.matched_count, 8);
        assert_eq!(res.updated_count, 8);
        assert_eq!(res.moved_count, 8);
        assert!(res.skipped_missing_folder);
        assert_eq!(res.undo_entries.len(), 8);
        assert!(changed.contains(&inbox1));
        assert!(changed.contains(&receipts1));
        assert!(changed.contains(&archive1));
        assert!(affected.contains("acc1"));
        assert!(!affected.contains("acc2"));

        let receipts_page = store
            .list_threads(
                mail_model::ThreadScope::Mailbox(receipts1),
                &mail_model::ThreadFilter::default(),
                None,
                None,
                50,
            )
            .unwrap();
        assert_eq!(receipts_page.threads.len(), 5);
        assert!(
            receipts_page
                .threads
                .iter()
                .all(|t| t.unread_count == 0 && !t.is_flagged),
            "r1 stop_processing must prevent r3 from starring Receipts messages"
        );

        let archive_page = store
            .list_threads(
                mail_model::ThreadScope::Mailbox(archive1),
                &mail_model::ThreadFilter::default(),
                None,
                None,
                50,
            )
            .unwrap();
        assert_eq!(archive_page.threads.len(), 3);
        assert!(archive_page.threads.iter().all(|t| t.is_flagged));

        // acc2 inbox must be completely untouched.
        let acc2_inbox_page = store
            .list_threads(
                mail_model::ThreadScope::Mailbox(inbox2),
                &mail_model::ThreadFilter::default(),
                None,
                None,
                50,
            )
            .unwrap();
        assert_eq!(acc2_inbox_page.threads.len(), 10);

        // Undo restores all 8 moved/mutated messages back to acc1 inbox.
        let (reverted, _, _) = undo_inbox_rule_entries(&store, &res.undo_entries).unwrap();
        assert_eq!(reverted, 8);
        let acc1_inbox_after = store
            .list_threads(
                mail_model::ThreadScope::Mailbox(inbox1),
                &mail_model::ThreadFilter::default(),
                None,
                None,
                50,
            )
            .unwrap();
        assert_eq!(acc1_inbox_after.threads.len(), 25);
        assert!(
            acc1_inbox_after
                .threads
                .iter()
                .all(|t| t.unread_count == 1 && !t.is_flagged)
        );

        drop(store);
        std::fs::remove_dir_all(&dir).ok();
    }

    #[test]
    fn existing_inbox_scan_matches_candidate_execution_over_default_batch_boundary() {
        let (store_batched, dir_batched) = test_store();
        let (store_eager, dir_eager) = test_store();

        let (inbox_b, receipts_b, _archive_b, _trash_b) =
            setup_account_with_mailboxes(&store_batched);
        let (inbox_e, receipts_e, _archive_e, _trash_e) =
            setup_account_with_mailboxes(&store_eager);

        let make_rules = |store: &Store, receipts_id: i64| {
            let r1 = store
                .create_inbox_rule(
                    &InboxRuleInput {
                        name: "Billing receipts".into(),
                        account_id: Some("acc1".into()),
                        enabled: true,
                        match_mode: InboxRuleMatchMode::All,
                        stop_processing: true,
                        conditions: vec![
                            InboxRuleCondition::FromContains {
                                value: "billing@acme.com".into(),
                            },
                            InboxRuleCondition::HasAttachment,
                        ],
                        actions: vec![
                            InboxRuleAction::MoveToFolder {
                                mailbox_id: receipts_id,
                            },
                            InboxRuleAction::MarkAsRead,
                        ],
                    },
                    1_000,
                )
                .unwrap();
            let r2 = store
                .create_inbox_rule(
                    &InboxRuleInput {
                        name: "Ops newsletters".into(),
                        account_id: None,
                        enabled: true,
                        match_mode: InboxRuleMatchMode::Any,
                        stop_processing: false,
                        conditions: vec![
                            InboxRuleCondition::ToOrCcContains {
                                value: "cc-ops@team.io".into(),
                            },
                            InboxRuleCondition::SubjectContains {
                                value: "Digest".into(),
                            },
                        ],
                        actions: vec![InboxRuleAction::Star, InboxRuleAction::Archive],
                    },
                    2_000,
                )
                .unwrap();
            vec![r1, r2]
        };

        let rules_b = make_rules(&store_batched, receipts_b);
        let rules_e = make_rules(&store_eager, receipts_e);

        let messages: Vec<FetchedMessage> = (1..=550)
            .map(|uid| {
                fetched_rich(
                    uid,
                    None,
                    if uid % 10 == 0 {
                        "billing@acme.com"
                    } else {
                        "updates@example.com"
                    },
                    None,
                    "me@example.com",
                    if uid % 15 == 0 {
                        "cc-ops@team.io"
                    } else {
                        "other@example.com"
                    },
                    if uid % 25 == 0 {
                        "Weekly Digest"
                    } else {
                        "Regular Mail"
                    },
                    uid % 20 == 0,
                )
            })
            .collect();

        store_batched
            .insert_messages_tracking_duplicates("acc1", inbox_b, &messages)
            .unwrap();
        store_eager
            .insert_messages_tracking_duplicates("acc1", inbox_e, &messages)
            .unwrap();

        let (res_b, changed_b, affected_b, stats_b) =
            execute_rules_on_existing_inboxes_with_batch_size(
                &store_batched,
                &rules_b,
                None,
                INBOX_RULE_BATCH_SIZE,
            )
            .unwrap();
        let candidates_e = collect_inbox_candidates_for_test(&store_eager, None);
        let (res_e, changed_e, affected_e) =
            execute_rules_on_candidates(&store_eager, &rules_e, &candidates_e).unwrap();

        assert_eq!(stats_b.batches_fetched, 2);
        assert_eq!(stats_b.peak_batch_size, INBOX_RULE_BATCH_SIZE);
        assert_eq!(stats_b.rows_scanned, 550);

        assert_eq!(res_b.matched_count, res_e.matched_count);
        assert_eq!(res_b.updated_count, res_e.updated_count);
        assert_eq!(res_b.moved_count, res_e.moved_count);
        assert_eq!(res_b.skipped_missing_folder, res_e.skipped_missing_folder);
        assert_eq!(changed_b.len(), changed_e.len());
        assert_eq!(affected_b, affected_e);
        assert_eq!(res_b.undo_entries.len(), res_e.undo_entries.len());

        let mut undo_b: Vec<_> = res_b
            .undo_entries
            .iter()
            .map(|e| {
                (
                    e.email_id,
                    e.marked_read,
                    e.starred,
                    e.moved_to_mailbox_id.is_some(),
                )
            })
            .collect();
        let mut undo_e: Vec<_> = res_e
            .undo_entries
            .iter()
            .map(|e| {
                (
                    e.email_id,
                    e.marked_read,
                    e.starred,
                    e.moved_to_mailbox_id.is_some(),
                )
            })
            .collect();
        undo_b.sort_unstable();
        undo_e.sort_unstable();
        assert_eq!(undo_b, undo_e);

        drop(store_batched);
        drop(store_eager);
        std::fs::remove_dir_all(&dir_batched).ok();
        std::fs::remove_dir_all(&dir_eager).ok();
    }
}
