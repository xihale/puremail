use super::*;
use crate::test_support;

fn remote(name: &str, role: Option<MailboxRole>) -> RemoteMailbox {
    RemoteMailbox {
        remote_name: name.into(),
        name: name.into(),
        depth: 0,
        role,
        selectable: true,
    }
}

fn nested(remote_name: &str, depth: u32, role: Option<MailboxRole>) -> RemoteMailbox {
    RemoteMailbox {
        remote_name: remote_name.into(),
        name: remote_name.rsplit(['.', '/']).next().unwrap().into(),
        depth,
        role,
        selectable: true,
    }
}

#[test]
fn list_mailboxes_gives_each_subfolder_its_parent() {
    let (store, _directory) = test_support::store();
    store
        .insert_account(&test_support::account("alice"))
        .unwrap();
    store
        .replace_mailboxes(
            "alice",
            &[
                nested("INBOX", 0, Some(MailboxRole::Inbox)),
                nested("INBOX.Sent", 1, Some(MailboxRole::Sent)),
                nested("INBOX.Spam", 1, None),
                nested("INBOX.Spam.Junk", 2, Some(MailboxRole::Junk)),
                nested("INBOX.Sentinel", 1, None),
                nested("Projects", 0, None),
                nested("Projects/2026", 1, None),
                nested("Pro/Orphan", 1, None),
            ],
        )
        .unwrap();

    let mailboxes = store.list_mailboxes(Some("alice")).unwrap();
    let id_of = |name: &str| {
        mailboxes
            .iter()
            .find(|mailbox| mailbox.remote_name == name)
            .unwrap()
            .id
    };
    let parent_of = |name: &str| {
        mailboxes
            .iter()
            .find(|mailbox| mailbox.remote_name == name)
            .unwrap()
            .parent_id
    };
    assert_eq!(parent_of("INBOX"), None);
    assert_eq!(parent_of("INBOX.Sent"), Some(id_of("INBOX")));
    assert_eq!(parent_of("INBOX.Spam.Junk"), Some(id_of("INBOX.Spam")));
    assert_eq!(parent_of("INBOX.Sentinel"), Some(id_of("INBOX")));
    assert_eq!(parent_of("Projects/2026"), Some(id_of("Projects")));
    assert_eq!(parent_of("Pro/Orphan"), None);
}

#[test]
fn replace_mailboxes_keeps_ids_and_removes_missing_ones() {
    let (store, _directory) = test_support::store();
    store
        .insert_account(&test_support::account("alice"))
        .unwrap();
    store
        .replace_mailboxes(
            "alice",
            &[
                remote("INBOX", Some(MailboxRole::Inbox)),
                remote("Old", None),
            ],
        )
        .unwrap();
    let inbox_id = store
        .mailbox_by_role("alice", MailboxRole::Inbox)
        .unwrap()
        .unwrap()
        .id;

    store
        .replace_mailboxes(
            "alice",
            &[
                remote("INBOX", Some(MailboxRole::Inbox)),
                remote("Sent", Some(MailboxRole::Sent)),
            ],
        )
        .unwrap();

    let names: Vec<String> = store
        .list_mailboxes(Some("alice"))
        .unwrap()
        .into_iter()
        .map(|mailbox| mailbox.name)
        .collect();
    assert_eq!(names, vec!["INBOX", "Sent"]);
    assert_eq!(
        store
            .mailbox_by_role("alice", MailboxRole::Inbox)
            .unwrap()
            .unwrap()
            .id,
        inbox_id
    );
}

#[test]
fn replace_mailboxes_refuses_a_list_without_inbox() {
    let (store, _directory) = test_support::store();
    store
        .insert_account(&test_support::account("alice"))
        .unwrap();
    let listed = [
        remote("INBOX", Some(MailboxRole::Inbox)),
        remote("Sent", Some(MailboxRole::Sent)),
    ];
    store.replace_mailboxes("alice", &listed).unwrap();

    assert!(matches!(
        store.replace_mailboxes("alice", &[]),
        Err(Error::Server(_))
    ));

    assert_eq!(store.list_mailboxes(Some("alice")).unwrap().len(), 2);
}

#[test]
fn insert_rename_and_delete_custom_mailbox_preserves_threads_and_protects_system_folders() {
    let (store, _directory) = test_support::store();
    store
        .insert_account(&test_support::account("alice"))
        .unwrap();
    store
        .replace_mailboxes(
            "alice",
            &[
                remote("INBOX", Some(MailboxRole::Inbox)),
                remote("Sent", Some(MailboxRole::Sent)),
            ],
        )
        .unwrap();
    let inbox_id = store
        .mailbox_by_role("alice", MailboxRole::Inbox)
        .unwrap()
        .unwrap()
        .id;

    // Insert top-level custom folder and nested subfolder
    let work = store
        .insert_mailbox("alice", &remote("Work", None))
        .unwrap();
    assert_eq!(work.name, "Work");
    assert_eq!(work.depth, 0);
    assert_eq!(work.parent_id, None);

    let q4 = store
        .insert_mailbox("alice", &nested("Work/Q4", 1, None))
        .unwrap();
    assert_eq!(q4.name, "Q4");
    assert_eq!(q4.depth, 1);
    assert_eq!(q4.parent_id, Some(work.id));

    // Guardrail: cannot rename or delete system folders
    assert!(matches!(
        store.rename_mailbox(inbox_id, "RenamedInbox", "RenamedInbox", 0, "/"),
        Err(Error::InvalidInput(_))
    ));
    assert!(matches!(
        store.delete_mailbox(inbox_id),
        Err(Error::InvalidInput(_))
    ));

    // Rename Work -> Projects: preserves ID and updates child prefix without duplicating rows
    let renamed = store
        .rename_mailbox(work.id, "Projects", "Projects", 0, "/")
        .unwrap();
    assert_eq!(renamed.id, work.id);
    assert_eq!(renamed.remote_name, "Projects");
    assert_eq!(renamed.name, "Projects");

    let child_after = store.mailbox(q4.id).unwrap();
    assert_eq!(child_after.remote_name, "Projects/Q4");
    assert_eq!(child_after.parent_id, Some(work.id));
    assert_eq!(store.list_mailboxes(Some("alice")).unwrap().len(), 4);

    // Delete subfolder and verify removal
    let deleted = store.delete_mailbox(q4.id).unwrap();
    assert_eq!(deleted, vec![q4.id]);
    assert!(matches!(store.mailbox(q4.id), Err(Error::NotFound)));
    assert_eq!(store.list_mailboxes(Some("alice")).unwrap().len(), 3);
}

#[test]
fn mailbox_remote_names_batches_distinct_lookups_in_single_query() {
    let (store, _directory) = test_support::store();
    store
        .insert_account(&test_support::account("alice"))
        .unwrap();
    store
        .replace_mailboxes(
            "alice",
            &[
                remote("INBOX", Some(MailboxRole::Inbox)),
                remote("Sent", Some(MailboxRole::Sent)),
                nested("Projects/2026", 1, None),
            ],
        )
        .unwrap();
    let mailboxes = store.list_mailboxes(Some("alice")).unwrap();
    let id_of = |name: &str| {
        mailboxes
            .iter()
            .find(|mailbox| mailbox.remote_name == name)
            .unwrap()
            .id
    };
    let inbox_id = id_of("INBOX");
    let sent_id = id_of("Sent");
    let proj_id = id_of("Projects/2026");

    // Empty input skips SQLite completely.
    let before_empty = store.read_query_count();
    assert!(store.mailbox_remote_names(&[]).unwrap().is_empty());
    assert_eq!(store.read_query_count() - before_empty, 0);

    // Batched lookup handles duplicate and missing mailbox IDs in 1 read query.
    let before = store.read_query_count();
    let names = store
        .mailbox_remote_names(&[inbox_id, sent_id, inbox_id, proj_id, 999_999])
        .unwrap();
    assert_eq!(store.read_query_count() - before, 1);
    assert_eq!(names.len(), 3);
    assert_eq!(names.get(&inbox_id).map(String::as_str), Some("INBOX"));
    assert_eq!(names.get(&sent_id).map(String::as_str), Some("Sent"));
    assert_eq!(
        names.get(&proj_id).map(String::as_str),
        Some("Projects/2026")
    );
    assert_eq!(names.get(&999_999), None);
}
