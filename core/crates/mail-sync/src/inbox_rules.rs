use std::collections::{BTreeSet, HashMap, HashSet};

use mail_model::{
    FetchedMessage, InboxRule, InboxRuleAction, InboxRuleRunResult, InboxRuleUndoEntry, Keyword,
    MailboxRole, ParsedHeaders, Result, now_millis,
};
use mail_store::{InboxRuleCandidate, Store, WriteTx};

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

fn evaluate_rules_for_message(
    rules: &[InboxRule],
    account_id: &str,
    headers: &ParsedHeaders,
    account_mailboxes: &HashSet<i64>,
) -> MessageRulePlan {
    let mut plan = MessageRulePlan::default();
    for rule in rules {
        if let Some(rule_account_id) = rule.account_id.as_deref()
            && rule_account_id != account_id
        {
            continue;
        }
        if !rule.matches(headers) {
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

pub(crate) fn execute_rules_on_candidates(
    store: &Store,
    rules: &[InboxRule],
    candidates: &[InboxRuleCandidate],
) -> Result<(InboxRuleRunResult, Vec<i64>, HashSet<String>)> {
    if rules.is_empty() || candidates.is_empty() {
        return Ok((InboxRuleRunResult::default(), Vec::new(), HashSet::new()));
    }

    // Group candidates by (account_id, inbox_mailbox_id).
    let mut by_account_inbox: HashMap<(String, i64), Vec<&InboxRuleCandidate>> = HashMap::new();
    for candidate in candidates {
        by_account_inbox
            .entry((candidate.account_id.clone(), candidate.mailbox_id))
            .or_default()
            .push(candidate);
    }

    let mut result = InboxRuleRunResult::default();
    let mut changed_mailboxes: BTreeSet<i64> = BTreeSet::new();
    let mut affected_accounts: HashSet<String> = HashSet::new();

    for ((account_id, inbox_mailbox_id), group) in by_account_inbox {
        let account_mailboxes: HashSet<i64> = store
            .list_mailboxes(Some(&account_id))?
            .into_iter()
            .map(|mailbox| mailbox.id)
            .collect();

        let mut read_ids = Vec::new();
        let mut star_ids = Vec::new();
        let mut moves_by_target: HashMap<RelocationTarget, Vec<i64>> = HashMap::new();
        let mut matched_email_ids: Vec<i64> = Vec::new();

        for candidate in group {
            let plan = evaluate_rules_for_message(
                rules,
                &account_id,
                &candidate.headers,
                &account_mailboxes,
            );
            if plan.skipped_missing_folder {
                result.skipped_missing_folder = true;
            }
            if !plan.matched {
                continue;
            }
            matched_email_ids.push(candidate.email_id);
            if plan.mark_as_read {
                read_ids.push(candidate.email_id);
            }
            if plan.star {
                star_ids.push(candidate.email_id);
            }
            if let Some(target) = plan.relocation {
                moves_by_target
                    .entry(target)
                    .or_default()
                    .push(candidate.email_id);
            }
        }

        if matched_email_ids.is_empty() {
            continue;
        }
        result.matched_count = result
            .matched_count
            .saturating_add(u32::try_from(matched_email_ids.len()).unwrap_or(u32::MAX));

        if read_ids.is_empty() && star_ids.is_empty() && moves_by_target.is_empty() {
            continue;
        }

        let (tx_mailboxes, tx_undo, tx_updated_count, tx_moved_count, tx_skipped_missing) =
            store.write_tx(|tx| {
                let mut touched_mailboxes: BTreeSet<i64> = BTreeSet::new();
                let mut marked_read_set: HashSet<i64> = HashSet::new();
                let mut starred_set: HashSet<i64> = HashSet::new();
                let mut moved_to_map: HashMap<i64, i64> = HashMap::new();
                let mut skipped_missing = false;

                apply_and_enqueue_keywords_tx(
                    tx,
                    &account_id,
                    &read_ids,
                    &[Keyword::Seen],
                    &[],
                    &mut touched_mailboxes,
                    &mut marked_read_set,
                )?;

                apply_and_enqueue_keywords_tx(
                    tx,
                    &account_id,
                    &star_ids,
                    &[Keyword::Flagged],
                    &[],
                    &mut touched_mailboxes,
                    &mut starred_set,
                )?;

                let now = now_millis();
                for (target, email_ids) in moves_by_target {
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
                for email_id in &matched_email_ids {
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
    }

    Ok((
        result,
        changed_mailboxes.into_iter().collect(),
        affected_accounts,
    ))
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
        let candidates = store.inbox_messages_for_rules(Some("acc1")).unwrap();
        let (res, _, _) =
            execute_rules_on_candidates(&store, &[missing_folder_rule], &candidates).unwrap();
        assert_eq!(res.matched_count, 1);
        assert_eq!(res.moved_count, 0);
        assert_eq!(res.updated_count, 1);
        assert!(res.skipped_missing_folder);

        // Run trash rule on existing Inbox and then Undo it.
        let candidates = store.inbox_messages_for_rules(Some("acc1")).unwrap();
        let (res2, _, _) = execute_rules_on_candidates(&store, &[trash_rule], &candidates).unwrap();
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
        let candidates = store.inbox_messages_for_rules(Some("acc1")).unwrap();
        let (res1, changed1, affected1) =
            execute_rules_on_candidates(&store, std::slice::from_ref(&mark_read_rule), &candidates)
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
            execute_rules_on_candidates(&store, &[mark_read_rule], &candidates).unwrap();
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
}
