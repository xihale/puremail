use mail_model::Error;
use rusqlite::Connection;

use crate::test_support::{account, store};
use crate::{MIGRATIONS, Store, migrate_with};

#[test]
fn migration_0046_creates_email_template_table_and_indexes() {
    let directory = std::env::temp_dir().join(format!("mail-store-mig46-{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&directory);
    std::fs::create_dir_all(&directory).unwrap();
    let path = directory.join("mail.db");

    {
        let connection = Connection::open(&path).unwrap();
        migrate_with(&connection, &MIGRATIONS[..45]).unwrap();
    }

    let store = Store::open(&path).unwrap();
    {
        let conn = store.read();
        let user_version: i64 = conn
            .query_row("PRAGMA user_version", [], |row| row.get(0))
            .unwrap();
        assert!(user_version >= 46);

        let table_exists: bool = conn
            .query_row(
                "SELECT EXISTS(SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'email_template')",
                [],
                |row| row.get(0),
            )
            .unwrap();
        assert!(table_exists);

        for expected_index in ["email_template_usage_updated", "email_template_account"] {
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
fn template_crud_scoping_and_usage_ordering() {
    let (store, directory) = store();
    store.insert_account(&account("acc-1")).unwrap();
    store.insert_account(&account("acc-2")).unwrap();

    // Blank title is rejected.
    let err = store
        .create_template("   ", Some("Subject"), "Body", None, 1_000)
        .unwrap_err();
    assert!(matches!(err, Error::InvalidInput(_)));

    let global = store
        .create_template(
            "Meeting Follow-Up",
            Some("Notes from {{meeting_name}}"),
            "Hi {{first_name}}, thanks for meeting.",
            None,
            1_000,
        )
        .unwrap();
    let work = store
        .create_template(
            "Invoice Received",
            Some("Re: Invoice {{invoice_id}}"),
            "Forwarded to accounting.",
            Some("acc-1"),
            2_000,
        )
        .unwrap();
    let personal = store
        .create_template("Personal Note", None, "See you soon!", Some("acc-2"), 3_000)
        .unwrap();

    // Unscoped list returns all templates sorted by usage_count DESC, updated_at DESC.
    let all = store.list_templates(None).unwrap();
    assert_eq!(
        all.iter().map(|t| t.id).collect::<Vec<_>>(),
        vec![personal.id, work.id, global.id]
    );

    // Account-scoped list returns global + matching account only.
    let acc1_templates = store.list_templates(Some("acc-1")).unwrap();
    assert_eq!(
        acc1_templates.iter().map(|t| t.id).collect::<Vec<_>>(),
        vec![work.id, global.id]
    );

    // Incrementing usage moves global to the top.
    let bumped = store.increment_template_usage(global.id, 4_000).unwrap();
    assert_eq!(bumped.usage_count, 1);
    assert_eq!(bumped.updated_at, 4_000);

    let acc1_after_bump = store.list_templates(Some("acc-1")).unwrap();
    assert_eq!(
        acc1_after_bump.iter().map(|t| t.id).collect::<Vec<_>>(),
        vec![global.id, work.id]
    );

    // Updating template modifies fields and preserves usage_count.
    let updated = store
        .update_template(
            global.id,
            "Updated Follow-Up",
            Some("Updated subject"),
            "Updated body",
            Some("acc-1"),
            5_000,
        )
        .unwrap();
    assert_eq!(updated.title, "Updated Follow-Up");
    assert_eq!(updated.subject.as_deref(), Some("Updated subject"));
    assert_eq!(updated.body, "Updated body");
    assert_eq!(updated.account_id.as_deref(), Some("acc-1"));
    assert_eq!(updated.usage_count, 1);
    assert_eq!(updated.updated_at, 5_000);

    // Deleting account sets account_id to NULL rather than deleting the template.
    store.delete_account("acc-1").unwrap();
    let after_account_delete = store.list_templates(None).unwrap();
    let surviving = after_account_delete
        .iter()
        .find(|t| t.id == updated.id)
        .unwrap();
    assert_eq!(surviving.account_id, None);

    // Deleting template removes it cleanly.
    assert!(store.delete_template(personal.id).unwrap());
    assert!(!store.delete_template(personal.id).unwrap());
    assert!(matches!(
        store.increment_template_usage(personal.id, 6_000),
        Err(Error::NotFound)
    ));

    drop(store);
    std::fs::remove_dir_all(&directory).ok();
}
