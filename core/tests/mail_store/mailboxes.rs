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

fn email_exists(store: &Store, email_id: i64) -> bool {
    let connection = store.read();
    connection
        .query_row(
            "SELECT EXISTS(SELECT 1 FROM email WHERE id = ?1)",
            [email_id],
            |row| row.get(0),
        )
        .unwrap()
}

fn insert_unlinked_email(store: &Store, account_id: &str, message_id: &str) -> i64 {
    store
        .write(|tx| {
            tx.execute(
                "INSERT INTO thread (account_id, root) VALUES (?1, ?2)",
                params![account_id, message_id],
            )
            .storage()?;
            let thread_id = tx.last_insert_rowid();
            tx.execute(
                "INSERT INTO email (
                   account_id, thread_id, message_id, subject,
                   from_json, to_json, cc_json, reply_to_json, received_at
                 ) VALUES (?1, ?2, ?3, 'Orphan', '[]', '[]', '[]', '[]', 1000)",
                params![account_id, thread_id, message_id],
            )
            .storage()?;
            Ok(tx.last_insert_rowid())
        })
        .unwrap()
}

fn fetched(uid: u32, message_id: &str, subject: &str) -> mail_model::FetchedMessage {
    mail_model::FetchedMessage {
        uid,
        flags: mail_model::Flags::default(),
        internal_date: Some(i64::from(uid) * 1000),
        size: 10,
        headers: mail_model::ParsedHeaders {
            message_id: Some(message_id.into()),
            subject: Some(subject.into()),
            ..mail_model::ParsedHeaders::default()
        },
    }
}

#[test]
fn replace_mailboxes_zero_delete_tracks_changed_and_skips_orphan_sweep() {
    let (store, _directory) = test_support::store();
    store
        .insert_account(&test_support::account("alice"))
        .unwrap();
    let initial = [
        remote("INBOX", Some(MailboxRole::Inbox)),
        remote("Archive", Some(MailboxRole::Archive)),
    ];
    assert!(store.replace_mailboxes("alice", &initial).unwrap());

    let inbox_id = store
        .mailbox_by_role("alice", MailboxRole::Inbox)
        .unwrap()
        .unwrap()
        .id;
    store
        .insert_messages(
            "alice",
            inbox_id,
            &[fetched(1, "<inbox-1@example.com>", "Inbox message")],
        )
        .unwrap();
    let unlinked_id = insert_unlinked_email(&store, "alice", "<unlinked@example.com>");

    // Identical list: no mailbox changes, no deletes -> changed is false and email table is untouched.
    assert!(!store.replace_mailboxes("alice", &initial).unwrap());
    assert!(email_exists(&store, unlinked_id));

    // Adding a mailbox with zero deletes -> changed is true and email table is still untouched.
    let with_sent = [
        remote("INBOX", Some(MailboxRole::Inbox)),
        remote("Archive", Some(MailboxRole::Archive)),
        remote("Sent", Some(MailboxRole::Sent)),
    ];
    assert!(store.replace_mailboxes("alice", &with_sent).unwrap());
    assert!(email_exists(&store, unlinked_id));

    // Updating metadata with zero deletes -> changed is true and email table is still untouched.
    let renamed_display = [
        remote("INBOX", Some(MailboxRole::Inbox)),
        RemoteMailbox {
            name: "All Archive".into(),
            ..remote("Archive", Some(MailboxRole::Archive))
        },
        remote("Sent", Some(MailboxRole::Sent)),
    ];
    assert!(store.replace_mailboxes("alice", &renamed_display).unwrap());
    assert!(email_exists(&store, unlinked_id));
}

#[test]
fn replace_mailboxes_deleting_mailbox_removes_only_orphaned_emails_and_keeps_shared_ones() {
    let (store, _directory) = test_support::store();
    store
        .insert_account(&test_support::account("alice"))
        .unwrap();
    store
        .replace_mailboxes(
            "alice",
            &[
                remote("INBOX", Some(MailboxRole::Inbox)),
                remote("Archive", Some(MailboxRole::Archive)),
                remote("Empty", None),
            ],
        )
        .unwrap();

    let inbox_id = store
        .mailbox_by_role("alice", MailboxRole::Inbox)
        .unwrap()
        .unwrap()
        .id;
    let archive_id = store
        .mailbox_by_role("alice", MailboxRole::Archive)
        .unwrap()
        .unwrap()
        .id;

    store
        .insert_messages(
            "alice",
            inbox_id,
            &[
                fetched(1, "<inbox-only@example.com>", "Inbox only"),
                fetched(2, "<shared@example.com>", "Shared message"),
            ],
        )
        .unwrap();
    store
        .insert_messages(
            "alice",
            archive_id,
            &[
                fetched(10, "<archive-only@example.com>", "Archive only"),
                fetched(11, "<shared@example.com>", "Shared message"),
            ],
        )
        .unwrap();
    let unrelated_unlinked_id = insert_unlinked_email(&store, "alice", "<unrelated@example.com>");

    let id_for = |message_id: &str| -> i64 {
        let connection = store.read();
        connection
            .query_row(
                "SELECT id FROM email WHERE account_id = 'alice' AND message_id = ?1",
                [message_id],
                |row| row.get(0),
            )
            .unwrap()
    };
    let inbox_only_id = id_for("<inbox-only@example.com>");
    let archive_only_id = id_for("<archive-only@example.com>");
    let shared_id = id_for("<shared@example.com>");

    // Remove Archive and Empty while keeping INBOX.
    assert!(
        store
            .replace_mailboxes("alice", &[remote("INBOX", Some(MailboxRole::Inbox))])
            .unwrap()
    );

    assert_eq!(store.list_mailboxes(Some("alice")).unwrap().len(), 1);
    assert!(!email_exists(&store, archive_only_id));
    assert!(email_exists(&store, inbox_only_id));
    assert!(email_exists(&store, shared_id));
    // Scoped cleanup only evaluates candidate emails from deleted mailboxes.
    assert!(email_exists(&store, unrelated_unlinked_id));
}

#[test]
fn replace_mailboxes_preserves_stale_mailbox_with_unsynced_local_draft() {
    let (store, _directory) = test_support::store();
    store
        .insert_account(&test_support::account("alice"))
        .unwrap();
    store
        .replace_mailboxes(
            "alice",
            &[
                remote("INBOX", Some(MailboxRole::Inbox)),
                remote("Drafts", Some(MailboxRole::Drafts)),
            ],
        )
        .unwrap();
    let drafts_id = store
        .mailbox_by_role("alice", MailboxRole::Drafts)
        .unwrap()
        .unwrap()
        .id;
    let draft_email_id = insert_unlinked_email(&store, "alice", "<local-draft@example.com>");
    store
        .write(|tx| {
            tx.execute(
                "INSERT INTO email_mailbox (mailbox_id, email_id, uid, is_draft)
                 VALUES (?1, ?2, NULL, 1)",
                params![drafts_id, draft_email_id],
            )
            .storage()?;
            Ok(())
        })
        .unwrap();

    // Omitting Drafts must not delete it while it holds an unsynced local draft (uid IS NULL).
    assert!(
        !store
            .replace_mailboxes("alice", &[remote("INBOX", Some(MailboxRole::Inbox))])
            .unwrap()
    );
    assert!(store.mailbox(drafts_id).is_ok());
    assert!(email_exists(&store, draft_email_id));
}

#[test]
#[ignore = "benchmark"]
fn benchmark_replace_mailboxes_zero_delete_scales_independently_of_email_count() {
    for email_count in [50_000i64, 100_000i64] {
        let (store, _directory) = test_support::store();
        store
            .insert_account(&test_support::account("alice"))
            .unwrap();
        let listed = [
            remote("INBOX", Some(MailboxRole::Inbox)),
            remote("Sent", Some(MailboxRole::Sent)),
            remote("Drafts", Some(MailboxRole::Drafts)),
            remote("Archive", Some(MailboxRole::Archive)),
            remote("Trash", Some(MailboxRole::Trash)),
        ];
        store.replace_mailboxes("alice", &listed).unwrap();
        let inbox_id = store
            .mailbox_by_role("alice", MailboxRole::Inbox)
            .unwrap()
            .unwrap()
            .id;
        store
            .write(|tx| {
                tx.execute(
                    "WITH RECURSIVE seq(n) AS (
                       SELECT 1 UNION ALL SELECT n + 1 FROM seq WHERE n < ?1
                     )
                     INSERT INTO thread (id, account_id, root)
                     SELECT n, 'alice', printf('<m-%d@example.com>', n) FROM seq",
                    [email_count],
                )
                .storage()?;
                tx.execute(
                    "WITH RECURSIVE seq(n) AS (
                       SELECT 1 UNION ALL SELECT n + 1 FROM seq WHERE n < ?1
                     )
                     INSERT INTO email (
                       id, account_id, thread_id, message_id, subject,
                       from_json, to_json, cc_json, reply_to_json, received_at
                     )
                     SELECT n, 'alice', n, printf('<m-%d@example.com>', n), 'Subject',
                            '[]', '[]', '[]', '[]', n * 1000
                     FROM seq",
                    [email_count],
                )
                .storage()?;
                tx.execute(
                    "WITH RECURSIVE seq(n) AS (
                       SELECT 1 UNION ALL SELECT n + 1 FROM seq WHERE n < ?1
                     )
                     INSERT INTO email_mailbox (mailbox_id, email_id, uid)
                     SELECT ?2, n, n FROM seq",
                    params![email_count, inbox_id],
                )
                .storage()?;
                Ok(())
            })
            .unwrap();

        // Warmup
        assert!(!store.replace_mailboxes("alice", &listed).unwrap());

        let iterations = 25;
        let mut samples = Vec::with_capacity(iterations);
        for _ in 0..iterations {
            let start = std::time::Instant::now();
            assert!(!store.replace_mailboxes("alice", &listed).unwrap());
            samples.push(start.elapsed());
        }
        samples.sort_unstable();
        let median = samples[iterations / 2];
        let p95 = samples[(iterations * 95) / 100];
        eprintln!(
            "[BENCH replace_mailboxes zero-delete] emails={email_count} median={:.3}ms p95={:.3}ms",
            median.as_secs_f64() * 1000.0,
            p95.as_secs_f64() * 1000.0,
        );
        assert!(
            median.as_millis() < 5,
            "zero-delete replace_mailboxes took {median:?} at {email_count} emails"
        );
    }
}

#[test]
fn sync_window_and_mailbox_preferences_defaults_and_invariants() {
    let (store, _directory) = test_support::store();
    store
        .insert_account(&test_support::account("alice"))
        .unwrap();
    assert_eq!(store.account("alice").unwrap().sync_window_days, 30);

    store
        .replace_mailboxes(
            "alice",
            &[
                remote("INBOX", Some(MailboxRole::Inbox)),
                remote("Clients", None),
                remote("Receipts", None),
            ],
        )
        .unwrap();

    let mailboxes = store.list_mailboxes(Some("alice")).unwrap();
    let inbox = mailboxes
        .iter()
        .find(|m| m.role == Some(MailboxRole::Inbox))
        .unwrap();
    let clients = mailboxes.iter().find(|m| m.name == "Clients").unwrap();
    assert!(inbox.sync_in_background);
    assert!(inbox.notify_new_mail);
    assert!(!clients.sync_in_background);
    assert!(!clients.notify_new_mail);
    assert_eq!(
        store.background_sync_mailbox_ids("alice").unwrap(),
        vec![inbox.id]
    );

    // Inbox cannot be disabled.
    let (inbox_updated, newly_enabled) = store
        .set_mailbox_sync_preferences(inbox.id, false, false)
        .unwrap();
    assert!(inbox_updated.sync_in_background);
    assert!(inbox_updated.notify_new_mail);
    assert!(!newly_enabled);

    // Enabling sync_in_background + alerts on Clients works and adds it to background_sync_mailbox_ids.
    let (clients_updated, newly_enabled) = store
        .set_mailbox_sync_preferences(clients.id, true, true)
        .unwrap();
    assert!(clients_updated.sync_in_background);
    assert!(clients_updated.notify_new_mail);
    assert!(newly_enabled);
    assert_eq!(
        store.background_sync_mailbox_ids("alice").unwrap(),
        vec![inbox.id, clients.id]
    );

    // Disabling sync_in_background automatically disables notify_new_mail even if true is passed.
    let (clients_disabled, newly_enabled) = store
        .set_mailbox_sync_preferences(clients.id, false, true)
        .unwrap();
    assert!(!clients_disabled.sync_in_background);
    assert!(!clients_disabled.notify_new_mail);
    assert!(!newly_enabled);

    // Seed an email and sync state to test widening vs shortening sync_window_days.
    store
        .insert_messages("alice", inbox.id, &[fetched(1, "<m1@example.com>", "M1")])
        .unwrap();
    store
        .save_mailbox_sync_state(
            inbox.id,
            &MailboxSyncState {
                uidvalidity: Some(1),
                uidnext: Some(2),
                highest_modseq: Some(10),
                sync_since: Some(1_000_000),
                synced_at: Some(2_000_000),
            },
        )
        .unwrap();

    // Widening 30 -> 180 returns true and clears sync_since and synced_at.
    assert!(store.set_account_sync_window_days("alice", 180).unwrap());
    assert_eq!(store.account_sync_window_days("alice").unwrap(), 180);
    let state = store.mailbox_sync_state(inbox.id).unwrap();
    assert!(state.sync_since.is_none());
    assert!(state.synced_at.is_none());

    // Widening 180 -> 0 (All mail) returns true.
    assert!(store.set_account_sync_window_days("alice", 0).unwrap());
    assert_eq!(store.account_sync_window_days("alice").unwrap(), 0);

    // Shortening 0 -> 7 returns false and preserves already-cached local emails.
    assert!(!store.set_account_sync_window_days("alice", 7).unwrap());
    assert_eq!(store.account_sync_window_days("alice").unwrap(), 7);
    assert_eq!(store.local_uids(inbox.id).unwrap(), vec![1]);
}

#[test]
fn custom_folder_notify_new_mail_advances_watermark_and_notifies_only_future_mail() {
    let (store, _directory) = test_support::store();
    store
        .insert_account(&test_support::account("alice"))
        .unwrap();
    store
        .replace_mailboxes(
            "alice",
            &[
                remote("INBOX", Some(MailboxRole::Inbox)),
                remote("Clients", None),
            ],
        )
        .unwrap();

    let clients = store
        .list_mailboxes(Some("alice"))
        .unwrap()
        .into_iter()
        .find(|m| m.name == "Clients")
        .unwrap();

    // Historical unread message arrives while alerts are off.
    let mut old_msg = fetched(1, "<old-client@example.com>", "Historical unread");
    old_msg.internal_date = Some(mail_model::now_millis() - 5_000);
    store
        .insert_messages("alice", clients.id, &[old_msg])
        .unwrap();
    assert!(store.take_new_mail("alice").unwrap().is_empty());

    // Enabling alerts advances the watermark so the historical unread email does not alert.
    store
        .set_mailbox_sync_preferences(clients.id, true, true)
        .unwrap();
    assert!(store.take_new_mail("alice").unwrap().is_empty());

    // A new unread message arriving afterward triggers a notification.
    let mut fresh_msg = fetched(2, "<fresh-client@example.com>", "Fresh client mail");
    fresh_msg.internal_date = Some(mail_model::now_millis());
    store
        .insert_messages("alice", clients.id, &[fresh_msg])
        .unwrap();

    let new_mail = store.take_new_mail("alice").unwrap();
    assert_eq!(new_mail.len(), 1);
    assert_eq!(
        new_mail[0].email.subject.as_deref(),
        Some("Fresh client mail")
    );
    assert_eq!(new_mail[0].mailbox_id, clients.id);
    assert_eq!(
        store
            .unread_inbox_email_ids(&[new_mail[0].email.id])
            .unwrap(),
        vec![new_mail[0].email.id]
    );
}
