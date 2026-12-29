use mail_model::{
    Address, Error, FetchedMessage, Flags, InboxRuleAction, InboxRuleCondition, InboxRuleFieldMask,
    InboxRuleInput, InboxRuleMatchMode, InboxRuleMessageView, MailboxRole, ParsedHeaders,
    RemoteMailbox,
};
use rusqlite::{Connection, params};

use crate::inbox_rules::INBOX_RULE_CANDIDATES_BATCH_SQL;
use crate::test_support::{account, store};
use crate::{MIGRATIONS, Store, migrate_with};

fn remote_mailbox(name: &str, role: Option<MailboxRole>, selectable: bool) -> RemoteMailbox {
    RemoteMailbox {
        remote_name: name.into(),
        name: name.into(),
        depth: 0,
        role,
        selectable,
    }
}

fn sample_input(name: &str, account_id: Option<&str>) -> InboxRuleInput {
    InboxRuleInput {
        name: name.into(),
        account_id: account_id.map(ToOwned::to_owned),
        enabled: true,
        match_mode: InboxRuleMatchMode::All,
        stop_processing: false,
        conditions: vec![
            InboxRuleCondition::FromContains {
                value: "billing@acme.com".into(),
            },
            InboxRuleCondition::HasAttachment,
        ],
        actions: vec![InboxRuleAction::Archive, InboxRuleAction::MarkAsRead],
    }
}

#[test]
fn migration_0051_creates_inbox_rule_table_and_indexes() {
    let directory = std::env::temp_dir().join(format!("mail-store-mig51-{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&directory);
    std::fs::create_dir_all(&directory).unwrap();
    let path = directory.join("mail.db");

    {
        let connection = Connection::open(&path).unwrap();
        migrate_with(&connection, &MIGRATIONS[..50]).unwrap();
    }

    let store = Store::open(&path).unwrap();
    {
        let conn = store.read();
        let user_version: i64 = conn
            .query_row("PRAGMA user_version", [], |row| row.get(0))
            .unwrap();
        assert!(user_version >= 51);

        let table_exists: bool = conn
            .query_row(
                "SELECT EXISTS(SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'inbox_rule')",
                [],
                |row| row.get(0),
            )
            .unwrap();
        assert!(table_exists);

        for expected_index in ["inbox_rule_priority_idx", "inbox_rule_account_idx"] {
            let exists: bool = conn
                .query_row(
                    "SELECT EXISTS(SELECT 1 FROM sqlite_master WHERE type = 'index' AND name = ?1)",
                    [expected_index],
                    |row| row.get(0),
                )
                .unwrap();
            assert!(exists, "missing expected index {expected_index}");
        }
    }

    drop(store);
    std::fs::remove_dir_all(&directory).ok();
}

#[test]
fn inbox_rule_crud_priority_reorder_toggle_and_scoping() {
    let (store, directory) = store();
    store.insert_account(&account("acc-1")).unwrap();
    store.insert_account(&account("acc-2")).unwrap();

    // Validation errors
    let mut bad = sample_input("Bad", None);
    bad.conditions.clear();
    assert!(matches!(
        store.create_inbox_rule(&bad, 1_000),
        Err(Error::InvalidInput(_))
    ));

    let r1 = store
        .create_inbox_rule(&sample_input("Receipts", None), 1_000)
        .unwrap();
    let r2 = store
        .create_inbox_rule(&sample_input("Work alerts", Some("acc-1")), 2_000)
        .unwrap();
    let r3 = store
        .create_inbox_rule(&sample_input("Personal digest", Some("acc-2")), 3_000)
        .unwrap();

    assert_eq!((r1.priority, r2.priority, r3.priority), (0, 1, 2));

    // Account scoping returns global + matching account only.
    let acc1_rules = store.list_inbox_rules(Some("acc-1")).unwrap();
    assert_eq!(
        acc1_rules.iter().map(|r| r.id).collect::<Vec<_>>(),
        vec![r1.id, r2.id]
    );

    // Reorder puts r3 first, then r1, then r2.
    let reordered = store
        .reorder_inbox_rules(&[r3.id, r1.id, r2.id], 4_000)
        .unwrap();
    assert_eq!(
        reordered.iter().map(|r| r.id).collect::<Vec<_>>(),
        vec![r3.id, r1.id, r2.id]
    );
    assert_eq!(
        reordered.iter().map(|r| r.priority).collect::<Vec<_>>(),
        vec![0, 1, 2]
    );

    // Toggle off excludes from list_enabled_inbox_rules but keeps in list_inbox_rules.
    let toggled = store.set_inbox_rule_enabled(r1.id, false, 5_000).unwrap();
    assert!(!toggled.enabled);
    let enabled = store.list_enabled_inbox_rules(None).unwrap();
    assert_eq!(
        enabled.iter().map(|r| r.id).collect::<Vec<_>>(),
        vec![r3.id, r2.id]
    );

    // Update rule fields.
    let mut updated_input = sample_input("Receipts updated", Some("acc-1"));
    updated_input.match_mode = InboxRuleMatchMode::Any;
    updated_input.stop_processing = true;
    updated_input.actions = vec![InboxRuleAction::Star];
    let updated = store
        .update_inbox_rule(r1.id, &updated_input, 6_000)
        .unwrap();
    assert_eq!(updated.name, "Receipts updated");
    assert_eq!(updated.match_mode, InboxRuleMatchMode::Any);
    assert!(updated.stop_processing);
    assert_eq!(updated.actions, vec![InboxRuleAction::Star]);

    // Delete rule.
    assert!(store.delete_inbox_rule(r2.id).unwrap());
    assert!(!store.delete_inbox_rule(r2.id).unwrap());
    assert!(store.get_inbox_rule(r2.id).unwrap().is_none());

    drop(store);
    std::fs::remove_dir_all(&directory).ok();
}

#[test]
fn inbox_rule_move_target_validation_enforces_account_scope() {
    let (store, directory) = store();
    store.insert_account(&account("acc-1")).unwrap();
    store.insert_account(&account("acc-2")).unwrap();

    store
        .replace_mailboxes(
            "acc-1",
            &[
                remote_mailbox("INBOX", Some(MailboxRole::Inbox), true),
                remote_mailbox("Receipts", None, true),
                remote_mailbox("FolderGroup", None, false),
            ],
        )
        .unwrap();
    store
        .replace_mailboxes(
            "acc-2",
            &[
                remote_mailbox("INBOX", Some(MailboxRole::Inbox), true),
                remote_mailbox("Work", None, true),
            ],
        )
        .unwrap();

    let acc1_mailboxes = store.list_mailboxes(Some("acc-1")).unwrap();
    let acc1_inbox = acc1_mailboxes
        .iter()
        .find(|m| m.role == Some(MailboxRole::Inbox))
        .unwrap()
        .id;
    let acc1_receipts = acc1_mailboxes
        .iter()
        .find(|m| m.remote_name == "Receipts")
        .unwrap()
        .id;
    let acc1_unselectable = acc1_mailboxes
        .iter()
        .find(|m| m.remote_name == "FolderGroup")
        .unwrap()
        .id;

    let acc2_work = store
        .list_mailboxes(Some("acc-2"))
        .unwrap()
        .into_iter()
        .find(|m| m.remote_name == "Work")
        .unwrap()
        .id;

    // Foreign-account folder is rejected on create.
    let mut foreign = sample_input("Foreign move", Some("acc-1"));
    foreign.actions = vec![InboxRuleAction::MoveToFolder {
        mailbox_id: acc2_work,
    }];
    assert!(matches!(
        store.create_inbox_rule(&foreign, 1_000),
        Err(Error::InvalidInput(_))
    ));

    // All-accounts move rule is rejected when multiple accounts exist.
    let mut all_accounts_move = sample_input("All accounts move", None);
    all_accounts_move.actions = vec![InboxRuleAction::MoveToFolder {
        mailbox_id: acc1_receipts,
    }];
    assert!(matches!(
        store.create_inbox_rule(&all_accounts_move, 1_000),
        Err(Error::InvalidInput(_))
    ));

    // Inbox, non-selectable, and missing targets are rejected.
    for invalid_id in [acc1_inbox, acc1_unselectable, 999_999] {
        let mut invalid = sample_input("Invalid target", Some("acc-1"));
        invalid.actions = vec![InboxRuleAction::MoveToFolder {
            mailbox_id: invalid_id,
        }];
        assert!(matches!(
            store.create_inbox_rule(&invalid, 1_000),
            Err(Error::InvalidInput(_))
        ));
    }

    // Valid same-account target succeeds.
    let mut valid = sample_input("Receipts", Some("acc-1"));
    valid.actions = vec![InboxRuleAction::MoveToFolder {
        mailbox_id: acc1_receipts,
    }];
    let created = store.create_inbox_rule(&valid, 2_000).unwrap();

    // Update rejecting foreign-account folder and all-accounts move.
    let mut update_foreign = sample_input("Receipts", Some("acc-2"));
    update_foreign.actions = vec![InboxRuleAction::MoveToFolder {
        mailbox_id: acc1_receipts,
    }];
    assert!(matches!(
        store.update_inbox_rule(created.id, &update_foreign, 3_000),
        Err(Error::InvalidInput(_))
    ));

    let mut update_all_accounts = sample_input("Receipts", None);
    update_all_accounts.actions = vec![InboxRuleAction::MoveToFolder {
        mailbox_id: acc1_receipts,
    }];
    assert!(matches!(
        store.update_inbox_rule(created.id, &update_all_accounts, 3_000),
        Err(Error::InvalidInput(_))
    ));

    // Update to valid acc-2 folder succeeds.
    let mut update_valid = sample_input("Work", Some("acc-2"));
    update_valid.actions = vec![InboxRuleAction::MoveToFolder {
        mailbox_id: acc2_work,
    }];
    let updated = store
        .update_inbox_rule(created.id, &update_valid, 4_000)
        .unwrap();
    assert_eq!(updated.account_id.as_deref(), Some("acc-2"));
    assert_eq!(
        updated.actions,
        vec![InboxRuleAction::MoveToFolder {
            mailbox_id: acc2_work,
        }]
    );

    drop(store);
    std::fs::remove_dir_all(&directory).ok();
}

#[test]
fn inbox_rule_move_target_allows_single_account_unscoped_rule() {
    let (store, directory) = store();
    store.insert_account(&account("acc-1")).unwrap();
    store
        .replace_mailboxes(
            "acc-1",
            &[
                remote_mailbox("INBOX", Some(MailboxRole::Inbox), true),
                remote_mailbox("Receipts", None, true),
            ],
        )
        .unwrap();
    let receipts_id = store
        .list_mailboxes(Some("acc-1"))
        .unwrap()
        .into_iter()
        .find(|m| m.remote_name == "Receipts")
        .unwrap()
        .id;

    let mut single_account_move = sample_input("Single account receipts", None);
    single_account_move.actions = vec![InboxRuleAction::MoveToFolder {
        mailbox_id: receipts_id,
    }];
    let created = store
        .create_inbox_rule(&single_account_move, 1_000)
        .unwrap();
    assert_eq!(
        created.actions,
        vec![InboxRuleAction::MoveToFolder {
            mailbox_id: receipts_id,
        }]
    );

    drop(store);
    std::fs::remove_dir_all(&directory).ok();
}

fn sample_message(
    uid: u32,
    from_email: &str,
    to_email: &str,
    cc_email: &str,
    subject: &str,
    has_attachment: bool,
) -> FetchedMessage {
    FetchedMessage {
        uid,
        flags: Flags::default(),
        internal_date: Some(1_700_000_000_000 + i64::from(uid) * 1000),
        size: 512,
        headers: ParsedHeaders {
            message_id: Some(format!("<store-rule-msg-{uid}@example.com>")),
            subject: Some(subject.into()),
            from: vec![Address {
                name: Some("Sender".into()),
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
            has_attachment,
            ..ParsedHeaders::default()
        },
    }
}

#[test]
fn inbox_rule_candidates_batch_uses_email_mailbox_primary_key_without_temp_btree() {
    let (store, directory) = store();
    store.insert_account(&account("acc-1")).unwrap();
    store
        .replace_mailboxes(
            "acc-1",
            &[remote_mailbox("INBOX", Some(MailboxRole::Inbox), true)],
        )
        .unwrap();
    let inbox_id = store
        .inbox_mailboxes_for_rules(Some("acc-1"))
        .unwrap()
        .into_iter()
        .next()
        .unwrap()
        .mailbox_id;

    let messages: Vec<FetchedMessage> = (1..=10)
        .map(|uid| {
            sample_message(
                uid,
                "billing@acme.com",
                "user@example.com",
                "cc@example.com",
                "Invoice",
                uid % 2 == 0,
            )
        })
        .collect();
    store
        .insert_messages_tracking_duplicates("acc-1", inbox_id, &messages)
        .unwrap();

    let explain_sql = format!("EXPLAIN QUERY PLAN {INBOX_RULE_CANDIDATES_BATCH_SQL}");
    let details: Vec<String> = {
        let conn = store.read();
        let mut stmt = conn.prepare(&explain_sql).unwrap();
        stmt.query_map(
            params![inbox_id, 0_i64, 500_i64, 1_i64, 1_i64, 1_i64, 1_i64],
            |row| row.get::<_, String>(3),
        )
        .unwrap()
        .collect::<rusqlite::Result<_>>()
        .unwrap()
    };

    assert!(
        details
            .iter()
            .any(|detail| detail
                .contains("SEARCH em USING PRIMARY KEY (mailbox_id=? AND email_id>?)")),
        "expected email_mailbox primary key search, got: {details:?}"
    );
    assert!(
        details
            .iter()
            .all(|detail| !detail.to_ascii_uppercase().contains("TEMP B-TREE")),
        "expected zero temp B-tree sorts, got: {details:?}"
    );

    drop(store);
    std::fs::remove_dir_all(&directory).ok();
}

#[test]
fn inbox_rule_candidates_batch_keyset_pagination_and_selective_lazy_json() {
    let (store, directory) = store();
    store.insert_account(&account("acc-1")).unwrap();
    store.insert_account(&account("acc-2")).unwrap();

    store
        .replace_mailboxes(
            "acc-1",
            &[
                remote_mailbox("INBOX", Some(MailboxRole::Inbox), true),
                remote_mailbox("Archive", Some(MailboxRole::Archive), true),
            ],
        )
        .unwrap();
    store
        .replace_mailboxes(
            "acc-2",
            &[remote_mailbox("INBOX", Some(MailboxRole::Inbox), true)],
        )
        .unwrap();

    let all_inboxes = store.inbox_mailboxes_for_rules(None).unwrap();
    assert_eq!(all_inboxes.len(), 2);
    let acc1_inboxes = store.inbox_mailboxes_for_rules(Some("acc-1")).unwrap();
    assert_eq!(acc1_inboxes.len(), 1);
    let acc1_inbox_id = acc1_inboxes[0].mailbox_id;
    let acc1_archive_id = store
        .list_mailboxes(Some("acc-1"))
        .unwrap()
        .into_iter()
        .find(|m| m.role == Some(MailboxRole::Archive))
        .unwrap()
        .id;

    let inbox_msgs: Vec<FetchedMessage> = (1..=7)
        .map(|uid| {
            sample_message(
                uid,
                &format!("sender{uid}@acme.com"),
                &format!("to{uid}@team.io"),
                &format!("cc{uid}@team.io"),
                &format!("Subject #{uid}"),
                uid % 2 == 0,
            )
        })
        .collect();
    store
        .insert_messages_tracking_duplicates("acc-1", acc1_inbox_id, &inbox_msgs)
        .unwrap();
    store
        .insert_messages_tracking_duplicates(
            "acc-1",
            acc1_archive_id,
            &[sample_message(
                99,
                "archived@acme.com",
                "to@team.io",
                "cc@team.io",
                "Archived",
                true,
            )],
        )
        .unwrap();

    // Keyset pagination with batch size 3 across 7 inbox rows yields 3 + 3 + 1 strictly increasing IDs.
    let mut cursor = 0_i64;
    let mut seen_ids = Vec::new();
    let mut batch_sizes = Vec::new();
    let subject_only_mask = InboxRuleFieldMask {
        need_subject: true,
        ..InboxRuleFieldMask::default()
    };
    loop {
        let batch = store
            .inbox_rule_candidates_batch(acc1_inbox_id, cursor, 3, subject_only_mask)
            .unwrap();
        batch_sizes.push(batch.len());
        if let Some(last) = batch.last() {
            cursor = last.email_id;
        }
        for row in &batch {
            assert!(row.subject().is_some());
            assert!(!row.has_attachment());
            assert!(row.sender_addresses().is_empty());
            assert!(row.to_addresses().is_empty());
            assert!(row.cc_addresses().is_empty());
            assert_eq!(
                row.json_parse_count(),
                0,
                "subject-only mask must not invoke serde_json::from_str"
            );
            seen_ids.push(row.email_id);
        }
        if batch.len() < 3 {
            break;
        }
    }
    assert_eq!(batch_sizes, vec![3, 3, 1]);
    assert_eq!(seen_ids.len(), 7);
    assert!(seen_ids.windows(2).all(|w| w[0] < w[1]));

    // Sender-only mask lazily parses from_json once and never parses to_json or cc_json.
    let sender_mask = InboxRuleFieldMask {
        need_from: true,
        ..InboxRuleFieldMask::default()
    };
    let sender_batch = store
        .inbox_rule_candidates_batch(acc1_inbox_id, 0, 1, sender_mask)
        .unwrap();
    assert_eq!(sender_batch.len(), 1);
    let row = &sender_batch[0];
    assert_eq!(row.json_parse_count(), 0);
    assert_eq!(row.sender_addresses().len(), 1);
    assert_eq!(row.json_parse_count(), 1);
    // Repeated access hits OnceCell cache without re-parsing.
    assert_eq!(row.sender_addresses().len(), 1);
    assert_eq!(row.json_parse_count(), 1);
    assert!(row.to_addresses().is_empty());
    assert!(row.cc_addresses().is_empty());
    assert_eq!(row.json_parse_count(), 1);

    // Full mask parses each JSON column lazily on demand.
    let full_batch = store
        .inbox_rule_candidates_batch(acc1_inbox_id, 0, 1, InboxRuleFieldMask::ALL)
        .unwrap();
    let full_row = &full_batch[0];
    assert_eq!(full_row.json_parse_count(), 0);
    assert_eq!(full_row.to_addresses().len(), 1);
    assert_eq!(full_row.json_parse_count(), 1);
    assert_eq!(full_row.cc_addresses().len(), 1);
    assert_eq!(full_row.json_parse_count(), 2);

    drop(store);
    std::fs::remove_dir_all(&directory).ok();
}

#[test]
#[ignore = "manual performance benchmark on 20,000 emails"]
fn benchmark_inbox_rules_20k_baseline_vs_patched() {
    use std::time::Instant;

    use crate::INBOX_RULE_BATCH_SIZE;

    let (store, directory) = store();
    for acc in ["acc-1", "acc-2"] {
        store.insert_account(&account(acc)).unwrap();
        store
            .replace_mailboxes(
                acc,
                &[
                    remote_mailbox("INBOX", Some(MailboxRole::Inbox), true),
                    remote_mailbox("Archive", Some(MailboxRole::Archive), true),
                ],
            )
            .unwrap();
        let mboxes = store.list_mailboxes(Some(acc)).unwrap();
        let inbox_id = mboxes
            .iter()
            .find(|m| m.role == Some(MailboxRole::Inbox))
            .unwrap()
            .id;
        let archive_id = mboxes
            .iter()
            .find(|m| m.role == Some(MailboxRole::Archive))
            .unwrap()
            .id;

        // 8,000 inbox + 2,000 archive per account = 20,000 emails total (16,000 inbox).
        for chunk_start in (0..8_000_u32).step_by(1_000) {
            let batch: Vec<FetchedMessage> = (chunk_start + 1..=chunk_start + 1_000)
                .map(|uid| {
                    sample_message(
                        uid,
                        if uid % 50 == 0 {
                            "billing@acme.com"
                        } else {
                            "notifications@service.example"
                        },
                        if uid % 40 == 0 {
                            "ops@team.io"
                        } else {
                            "member@example.com"
                        },
                        if uid % 60 == 0 {
                            "audit-ops@team.io"
                        } else {
                            "cc-list@example.com"
                        },
                        if uid % 50 == 0 {
                            "Monthly Invoice Statement"
                        } else {
                            "Regular status update"
                        },
                        uid % 20 == 0,
                    )
                })
                .collect();
            store
                .insert_messages_tracking_duplicates(acc, inbox_id, &batch)
                .unwrap();
        }
        for chunk_start in (8_000..10_000_u32).step_by(1_000) {
            let batch: Vec<FetchedMessage> = (chunk_start + 1..=chunk_start + 1_000)
                .map(|uid| {
                    sample_message(
                        uid,
                        "archive@service.example",
                        "member@example.com",
                        "cc@example.com",
                        "Archived thread",
                        false,
                    )
                })
                .collect();
            store
                .insert_messages_tracking_duplicates(acc, archive_id, &batch)
                .unwrap();
        }
    }

    let baseline_sql = "SELECT e.id, e.account_id, em.mailbox_id, e.subject,
                               e.from_json, e.to_json, e.cc_json, e.original_sender, e.has_attachment
                        FROM email e
                        JOIN email_mailbox em ON em.email_id = e.id
                        JOIN mailbox m ON m.id = em.mailbox_id
                        WHERE m.role = 'inbox'
                        ORDER BY e.received_at DESC, e.id DESC";

    // Print query plans.
    {
        let conn = store.read();
        let mut baseline_plan_stmt = conn
            .prepare(&format!("EXPLAIN QUERY PLAN {baseline_sql}"))
            .unwrap();
        let baseline_plan: Vec<String> = baseline_plan_stmt
            .query_map([], |row| row.get::<_, String>(3))
            .unwrap()
            .collect::<rusqlite::Result<_>>()
            .unwrap();
        let inbox_id = store.inbox_mailboxes_for_rules(None).unwrap()[0].mailbox_id;
        let mut patched_plan_stmt = conn
            .prepare(&format!(
                "EXPLAIN QUERY PLAN {INBOX_RULE_CANDIDATES_BATCH_SQL}"
            ))
            .unwrap();
        let patched_plan: Vec<String> = patched_plan_stmt
            .query_map(
                params![inbox_id, 0_i64, 500_i64, 1_i64, 1_i64, 1_i64, 1_i64],
                |row| row.get::<_, String>(3),
            )
            .unwrap()
            .collect::<rusqlite::Result<_>>()
            .unwrap();
        println!("Baseline EXPLAIN QUERY PLAN: {baseline_plan:?}");
        println!("Patched  EXPLAIN QUERY PLAN: {patched_plan:?}");
    }

    let scenarios = [
        (
            "subject-only",
            store
                .create_inbox_rule(
                    &InboxRuleInput {
                        name: "Subject".into(),
                        account_id: None,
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
                .unwrap(),
        ),
        (
            "sender-only",
            store
                .create_inbox_rule(
                    &InboxRuleInput {
                        name: "Sender".into(),
                        account_id: None,
                        enabled: true,
                        match_mode: InboxRuleMatchMode::All,
                        stop_processing: false,
                        conditions: vec![InboxRuleCondition::FromContains {
                            value: "billing@acme.com".into(),
                        }],
                        actions: vec![InboxRuleAction::MarkAsRead],
                    },
                    2_000,
                )
                .unwrap(),
        ),
        (
            "recipient",
            store
                .create_inbox_rule(
                    &InboxRuleInput {
                        name: "Recipient".into(),
                        account_id: None,
                        enabled: true,
                        match_mode: InboxRuleMatchMode::All,
                        stop_processing: false,
                        conditions: vec![InboxRuleCondition::ToOrCcContains {
                            value: "ops@team.io".into(),
                        }],
                        actions: vec![InboxRuleAction::MarkAsRead],
                    },
                    3_000,
                )
                .unwrap(),
        ),
    ];

    let median = |vals: &mut [f64]| -> f64 {
        vals.sort_by(f64::total_cmp);
        vals[vals.len() / 2]
    };

    for (label, rule) in &scenarios {
        let mut baseline_query_ms = Vec::new();
        let mut baseline_total_ms = Vec::new();
        let mut baseline_parses = 0_usize;
        let mut baseline_peak = 0_usize;
        let mut baseline_matches = 0_usize;

        for _ in 0..5 {
            let t0 = Instant::now();
            let mut parses = 0_usize;
            let candidates: Vec<(i64, ParsedHeaders)> = {
                let conn = store.read();
                let mut stmt = conn.prepare_cached(baseline_sql).unwrap();
                stmt.query_map([], |row| {
                    let from_json: String = row.get(4)?;
                    let to_json: String = row.get(5)?;
                    let cc_json: String = row.get(6)?;
                    parses += 3;
                    Ok((
                        row.get::<_, i64>(0)?,
                        ParsedHeaders {
                            subject: row.get(3)?,
                            from: serde_json::from_str(&from_json).unwrap_or_default(),
                            to: serde_json::from_str(&to_json).unwrap_or_default(),
                            cc: serde_json::from_str(&cc_json).unwrap_or_default(),
                            original_sender: row.get(7)?,
                            has_attachment: row.get::<_, i64>(8)? != 0,
                            ..ParsedHeaders::default()
                        },
                    ))
                })
                .unwrap()
                .collect::<rusqlite::Result<_>>()
                .unwrap()
            };
            let t_query = t0.elapsed().as_secs_f64() * 1000.0;
            baseline_peak = candidates.len();
            baseline_parses = parses;
            baseline_matches = candidates
                .iter()
                .filter(|(_, headers)| rule.matches(headers))
                .count();
            let t_total = t0.elapsed().as_secs_f64() * 1000.0;
            baseline_query_ms.push(t_query);
            baseline_total_ms.push(t_total);
        }

        let mut patched_query_ms = Vec::new();
        let mut patched_total_ms = Vec::new();
        let mut patched_parses = 0_usize;
        let mut patched_peak = 0_usize;
        let mut patched_matches = 0_usize;

        let mask = InboxRuleFieldMask::from_rules(std::iter::once(rule));
        for _ in 0..5 {
            let t0 = Instant::now();
            let mut query_ns = 0_u128;
            let mut parses = 0_usize;
            let mut peak = 0_usize;
            let mut matches = 0_usize;
            let inboxes = store.inbox_mailboxes_for_rules(None).unwrap();
            for inbox in inboxes {
                let mut cursor = 0_i64;
                loop {
                    let tq = Instant::now();
                    let batch = store
                        .inbox_rule_candidates_batch(
                            inbox.mailbox_id,
                            cursor,
                            INBOX_RULE_BATCH_SIZE,
                            mask,
                        )
                        .unwrap();
                    query_ns += tq.elapsed().as_nanos();
                    let count = batch.len();
                    peak = peak.max(count);
                    if let Some(last) = batch.last() {
                        cursor = last.email_id;
                    }
                    for row in &batch {
                        if rule.matches_view(row) {
                            matches += 1;
                        }
                        parses += row.json_parse_count();
                    }
                    if count < INBOX_RULE_BATCH_SIZE {
                        break;
                    }
                }
            }
            let t_total = t0.elapsed().as_secs_f64() * 1000.0;
            patched_query_ms.push(query_ns as f64 / 1_000_000.0);
            patched_total_ms.push(t_total);
            patched_parses = parses;
            patched_peak = peak;
            patched_matches = matches;
        }

        assert_eq!(baseline_matches, patched_matches);
        println!(
            "[{label}] matches={patched_matches} | baseline: query={:.2}ms total={:.2}ms peak={baseline_peak} json_parses={baseline_parses} | patched: query={:.2}ms total={:.2}ms peak={patched_peak} json_parses={patched_parses}",
            median(&mut baseline_query_ms),
            median(&mut baseline_total_ms),
            median(&mut patched_query_ms),
            median(&mut patched_total_ms),
        );
    }

    drop(store);
    std::fs::remove_dir_all(&directory).ok();
}
