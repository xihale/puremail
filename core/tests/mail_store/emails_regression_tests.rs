use mail_model::{FetchedMessage, Flags, MailboxRole, ParsedHeaders, RemoteMailbox};

use super::test_support::{account, store};

fn mailbox(name: &str, role: MailboxRole) -> RemoteMailbox {
    RemoteMailbox {
        remote_name: name.into(),
        name: name.into(),
        depth: 0,
        role: Some(role),
        selectable: true,
    }
}

#[test]
fn clear_unconfirmed_links_preserves_queued_and_failed_move_placeholders() {
    let (store, dir) = store();
    store.insert_account(&account("alice")).unwrap();
    store
        .replace_mailboxes(
            "alice",
            &[
                mailbox("INBOX", MailboxRole::Inbox),
                mailbox("Archive", MailboxRole::Archive),
            ],
        )
        .unwrap();
    let inbox = store
        .mailbox_by_role("alice", MailboxRole::Inbox)
        .unwrap()
        .unwrap()
        .id;
    let archive = store
        .mailbox_by_role("alice", MailboxRole::Archive)
        .unwrap()
        .unwrap()
        .id;
    store
        .insert_messages(
            "alice",
            inbox,
            &[
                FetchedMessage {
                    uid: 1,
                    flags: Flags::default(),
                    internal_date: Some(1000),
                    size: 10,
                    headers: ParsedHeaders {
                        message_id: Some("<m1@example.com>".into()),
                        subject: Some("Queued move".into()),
                        ..ParsedHeaders::default()
                    },
                },
                FetchedMessage {
                    uid: 2,
                    flags: Flags::default(),
                    internal_date: Some(2000),
                    size: 10,
                    headers: ParsedHeaders {
                        message_id: Some("<m2@example.com>".into()),
                        subject: Some("Failed move".into()),
                        ..ParsedHeaders::default()
                    },
                },
                FetchedMessage {
                    uid: 3,
                    flags: Flags::default(),
                    internal_date: Some(3000),
                    size: 10,
                    headers: ParsedHeaders {
                        message_id: Some("<m3@example.com>".into()),
                        subject: Some("Orphan placeholder".into()),
                        ..ParsedHeaders::default()
                    },
                },
            ],
        )
        .unwrap();
    let threads = store
        .list_threads(
            mail_model::ThreadScope::Mailbox(inbox),
            &mail_model::ThreadFilter::default(),
            None,
            None,
            10,
        )
        .unwrap()
        .threads;
    let mut email_ids: Vec<i64> = threads
        .iter()
        .flat_map(|t| store.thread_email_ids(inbox, t.thread_id).unwrap())
        .collect();
    email_ids.sort_unstable();
    let (e_queued, e_failed, e_orphan) = (email_ids[0], email_ids[1], email_ids[2]);

    store.move_emails(&[e_queued, e_failed, e_orphan], inbox, Some(archive)).unwrap();

    let queued_payload = format!(
        r#"{{"kind":"move","sources":[{{"email_id":{e_queued},"mailbox_id":{inbox},"uid":1}}],"target_mailbox_id":{archive}}}"#
    );
    store
        .enqueue_operation("alice", "move", &queued_payload, &[], 0)
        .unwrap();

    let failed_payload = format!(
        r#"{{"kind":"move","sources":[{{"email_id":{e_failed},"mailbox_id":{inbox},"uid":2}}],"target_mailbox_id":{archive}}}"#
    );
    let failed_op_id = store
        .enqueue_operation("alice", "move", &failed_payload, &[], 0)
        .unwrap();
    store.fail_operation(failed_op_id, "server rejected move").unwrap();

    let cleared = store.clear_unconfirmed_links(archive).unwrap();
    assert!(cleared);

    // Queued and failed move placeholders survive; unreferenced placeholder is removed.
    assert_eq!(store.locations(&[e_queued]).unwrap().len(), 1);
    assert_eq!(store.locations(&[e_failed]).unwrap().len(), 1);
    assert!(store.locations(&[e_orphan]).unwrap().is_empty());

    std::fs::remove_dir_all(&dir).ok();
}

#[test]
fn scoped_search_finds_older_message_past_5000_newer_matches_in_other_mailbox() {
    let (store, dir) = store();
    store.insert_account(&account("alice")).unwrap();
    store
        .replace_mailboxes(
            "alice",
            &[
                mailbox("INBOX", MailboxRole::Inbox),
                mailbox("Archive", MailboxRole::Archive),
            ],
        )
        .unwrap();
    let inbox = store
        .mailbox_by_role("alice", MailboxRole::Inbox)
        .unwrap()
        .unwrap()
        .id;
    let archive = store
        .mailbox_by_role("alice", MailboxRole::Archive)
        .unwrap()
        .unwrap()
        .id;

    // Insert 1 older matching message in Archive.
    store
        .insert_messages(
            "alice",
            archive,
            &[FetchedMessage {
                uid: 1,
                flags: Flags::default(),
                internal_date: Some(1_000),
                size: 10,
                headers: ParsedHeaders {
                    message_id: Some("<old-archive@example.com>".into()),
                    subject: Some("quarterly invoice archive".into()),
                    ..ParsedHeaders::default()
                },
            }],
        )
        .unwrap();

    // Insert 5,100 newer matching messages in Inbox (exceeding the old 5,000 FTS candidate cap).
    let batch: Vec<FetchedMessage> = (1..=5_100u32)
        .map(|i| FetchedMessage {
            uid: i,
            flags: Flags::default(),
            internal_date: Some(10_000 + i as i64),
            size: 10,
            headers: ParsedHeaders {
                message_id: Some(format!("<inbox-{i}@example.com>")),
                subject: Some(format!("quarterly invoice #{i}")),
                ..ParsedHeaders::default()
            },
        })
        .collect();
    store.insert_messages("alice", inbox, &batch).unwrap();

    let hits = store.search("invoice", 10, &[archive]).unwrap();
    assert_eq!(hits.len(), 1);
    assert_eq!(hits[0].mailbox_id, archive);
    assert_eq!(hits[0].email.subject.as_deref(), Some("quarterly invoice archive"));

    std::fs::remove_dir_all(&dir).ok();
}
