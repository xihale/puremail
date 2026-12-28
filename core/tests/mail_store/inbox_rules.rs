use mail_model::{Error, InboxRuleAction, InboxRuleCondition, InboxRuleInput, InboxRuleMatchMode};
use rusqlite::Connection;

use crate::test_support::{account, store};
use crate::{MIGRATIONS, Store, migrate_with};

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
