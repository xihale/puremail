use mail_model::{
    Address, FetchedMessage, Flags, Keyword, MailboxRole, ParsedHeaders, RemoteMailbox,
    ThreadFilter, ThreadScope, ThreadSummary,
};

use crate::Store;
use crate::test_support;

fn message(uid: u32, message_id: &str, references: &[&str], received_at: i64) -> FetchedMessage {
    FetchedMessage {
        uid,
        flags: Flags {
            seen: true,
            ..Flags::default()
        },
        internal_date: Some(received_at),
        size: 100,
        headers: ParsedHeaders {
            message_id: Some(message_id.into()),
            references: references.iter().map(|value| value.to_string()).collect(),
            subject: Some(format!("Subject {uid}")),
            from: vec![Address {
                name: Some("Bob".into()),
                email: "bob@example.com".into(),
            }],
            preview: Some(format!("preview of {message_id}")),
            ..ParsedHeaders::default()
        },
    }
}

fn setup() -> (Store, std::path::PathBuf, i64) {
    let (store, directory) = test_support::store();
    store
        .insert_account(&test_support::account("alice"))
        .unwrap();
    store
        .replace_mailboxes(
            "alice",
            &[RemoteMailbox {
                remote_name: "INBOX".into(),
                name: "INBOX".into(),
                depth: 0,
                role: Some(MailboxRole::Inbox),
                selectable: true,
            }],
        )
        .unwrap();
    let inbox = store
        .mailbox_by_role("alice", MailboxRole::Inbox)
        .unwrap()
        .unwrap()
        .id;
    store
        .insert_messages(
            "alice",
            inbox,
            &[
                message(1, "old@x", &[], 1_000),
                message(2, "old-reply@x", &["old@x"], 2_000),
                message(3, "middle@x", &[], 5_000),
                message(4, "new@x", &[], 9_000),
            ],
        )
        .unwrap();
    (store, directory, inbox)
}

fn threads(store: &Store) -> Vec<ThreadSummary> {
    store
        .list_threads(
            ThreadScope::Unified,
            &ThreadFilter::default(),
            None,
            None,
            10,
        )
        .unwrap()
        .threads
}

fn subjects(store: &Store) -> Vec<String> {
    threads(store)
        .into_iter()
        .map(|thread| thread.latest.subject.unwrap_or_default())
        .collect()
}

fn thread_with(store: &Store, subject: &str) -> ThreadSummary {
    threads(store)
        .into_iter()
        .find(|thread| thread.latest.subject.as_deref() == Some(subject))
        .unwrap()
}

#[test]
fn a_pending_reminder_is_shown_without_moving_the_thread() {
    let (store, _directory, inbox) = setup();
    let old = thread_with(&store, "Subject 2");

    let changed = store.set_reminder(old.latest.id, 7_000).unwrap();

    assert_eq!(changed, vec![inbox]);
    assert_eq!(subjects(&store), ["Subject 4", "Subject 3", "Subject 2"]);
    let old = thread_with(&store, "Subject 2");
    assert_eq!(old.remind_at, Some(7_000));
    assert!(!old.reminded);
    assert_eq!(store.pending_reminders().unwrap(), vec![old.latest.id]);
}

#[test]
fn a_due_reminder_resurfaces_the_thread_with_a_badge_once_unread() {
    let (store, _directory, inbox) = setup();
    let old = thread_with(&store, "Subject 2");
    store.set_reminder(old.latest.id, 7_000).unwrap();

    assert_eq!(
        store.surface_due_reminders(6_999).unwrap(),
        (vec![], vec![])
    );
    let (surfaced, mailboxes) = store.surface_due_reminders(8_000).unwrap();

    assert_eq!(surfaced, vec![old.latest.id]);
    assert_eq!(mailboxes, vec![inbox]);
    assert_eq!(subjects(&store), ["Subject 4", "Subject 2", "Subject 3"]);
    let resurfaced = thread_with(&store, "Subject 2");
    assert_eq!(resurfaced.last_received_at, 7_000);
    assert_eq!(resurfaced.remind_at, None);
    assert!(!resurfaced.reminded);
    assert!(store.pending_reminders().unwrap().is_empty());

    store
        .set_keywords(&surfaced, &[], &[Keyword::Seen])
        .unwrap();
    assert!(thread_with(&store, "Subject 2").reminded);

    store
        .set_keywords(&surfaced, &[Keyword::Seen], &[])
        .unwrap();
    let read = thread_with(&store, "Subject 2");
    assert!(!read.reminded);
    assert_eq!(read.last_received_at, 7_000);
}

#[test]
fn surfacing_twice_changes_nothing() {
    let (store, _directory, _) = setup();
    let old = thread_with(&store, "Subject 2");
    store.set_reminder(old.latest.id, 7_000).unwrap();
    store.surface_due_reminders(8_000).unwrap();

    assert_eq!(
        store.surface_due_reminders(20_000).unwrap(),
        (vec![], vec![])
    );
    assert_eq!(thread_with(&store, "Subject 2").last_received_at, 7_000);
}

#[test]
fn the_latest_message_stays_the_thread_preview_after_a_reminder() {
    let (store, _directory, _) = setup();
    let old = thread_with(&store, "Subject 2");
    let root = store.thread_emails(old.thread_id, None).unwrap()[0].id;

    store.set_reminder(root, 7_000).unwrap();
    store.surface_due_reminders(8_000).unwrap();

    let resurfaced = thread_with(&store, "Subject 2");
    assert_eq!(
        resurfaced.latest.preview.as_deref(),
        Some("preview of old-reply@x")
    );
    assert_eq!(resurfaced.message_count, 2);
    assert_eq!(resurfaced.last_received_at, 7_000);
}

#[test]
fn setting_a_reminder_replaces_the_previous_one_of_the_thread() {
    let (store, _directory, _) = setup();
    let old = thread_with(&store, "Subject 2");
    let root = store.thread_emails(old.thread_id, None).unwrap()[0].id;
    store.set_reminder(root, 7_000).unwrap();

    store.set_reminder(old.latest.id, 8_000).unwrap();

    assert_eq!(store.pending_reminders().unwrap(), vec![old.latest.id]);
    assert_eq!(thread_with(&store, "Subject 2").remind_at, Some(8_000));
}

#[test]
fn clearing_a_thread_returns_the_reminded_messages() {
    let (store, _directory, inbox) = setup();
    let old = thread_with(&store, "Subject 2");
    store.set_reminder(old.latest.id, 7_000).unwrap();
    store.surface_due_reminders(8_000).unwrap();

    let (cleared, mailboxes) = store.clear_thread_reminders(old.thread_id).unwrap();

    assert_eq!(cleared, vec![old.latest.id]);
    assert_eq!(mailboxes, vec![inbox]);
    assert_eq!(subjects(&store), ["Subject 4", "Subject 3", "Subject 2"]);
    assert_eq!(thread_with(&store, "Subject 2").remind_at, None);
}

#[test]
fn deleting_the_message_drops_its_reminder() {
    let (store, _directory, inbox) = setup();
    let middle = thread_with(&store, "Subject 3");
    store.set_reminder(middle.latest.id, 7_000).unwrap();

    store.remove_uids(inbox, &[3]).unwrap();

    assert!(store.pending_reminders().unwrap().is_empty());
    assert_eq!(
        store.surface_due_reminders(8_000).unwrap(),
        (vec![], vec![])
    );
}

#[test]
fn the_reader_gets_the_reminder_of_its_thread() {
    let (store, _directory, inbox) = setup();
    let old = thread_with(&store, "Subject 2");
    assert_eq!(
        store.thread_reminder(inbox, old.thread_id).unwrap(),
        (None, false)
    );

    store.set_reminder(old.latest.id, 7_000).unwrap();
    assert_eq!(
        store.thread_reminder(inbox, old.thread_id).unwrap(),
        (Some(7_000), false)
    );

    store.surface_due_reminders(8_000).unwrap();
    store
        .set_keywords(&[old.latest.id], &[], &[Keyword::Seen])
        .unwrap();
    assert_eq!(
        store.thread_reminder(inbox, old.thread_id).unwrap(),
        (None, true)
    );
    assert_eq!(store.thread_reminder(inbox, 999).unwrap(), (None, false));
}

#[test]
fn multi_mailbox_threads_compute_per_mailbox_reminder_and_latest_aggregates() {
    let (store, _directory) = test_support::store();
    store
        .insert_account(&test_support::account("alice"))
        .unwrap();
    store
        .replace_mailboxes(
            "alice",
            &[
                RemoteMailbox {
                    remote_name: "INBOX".into(),
                    name: "INBOX".into(),
                    depth: 0,
                    role: Some(MailboxRole::Inbox),
                    selectable: true,
                },
                RemoteMailbox {
                    remote_name: "Archive".into(),
                    name: "Archive".into(),
                    depth: 0,
                    role: Some(MailboxRole::Archive),
                    selectable: true,
                },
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

    // Older message is in both INBOX (unread) and Archive (read); newer reply is only in INBOX.
    let mut root_inbox = message(1, "root@x", &[], 1_000);
    root_inbox.flags.seen = false;
    let reply_inbox = message(2, "reply@x", &["root@x"], 3_000);
    let root_archive = message(10, "root@x", &[], 1_000);

    store
        .insert_messages("alice", inbox, &[root_inbox, reply_inbox])
        .unwrap();
    store
        .insert_messages("alice", archive, &[root_archive])
        .unwrap();

    let mailbox_thread = |mb: i64| {
        store
            .list_threads(
                ThreadScope::Mailbox(mb),
                &ThreadFilter::default(),
                None,
                None,
                10,
            )
            .unwrap()
            .threads
            .into_iter()
            .next()
            .unwrap()
    };

    let inbox_before = mailbox_thread(inbox);
    let archive_before = mailbox_thread(archive);
    assert_eq!(inbox_before.thread_id, archive_before.thread_id);
    assert_eq!(inbox_before.latest.subject.as_deref(), Some("Subject 2"));
    assert_eq!(archive_before.latest.subject.as_deref(), Some("Subject 1"));
    let root_id = archive_before.latest.id;
    let reply_id = inbox_before.latest.id;
    assert_ne!(root_id, reply_id);

    // Pending reminder on non-latest root message: shown in both mailboxes without altering latest_email_id or last_received_at.
    store.set_reminder(root_id, 7_000).unwrap();
    let inbox_pending = mailbox_thread(inbox);
    let archive_pending = mailbox_thread(archive);
    assert_eq!(inbox_pending.latest.id, reply_id);
    assert_eq!(inbox_pending.last_received_at, 3_000);
    assert_eq!(inbox_pending.remind_at, Some(7_000));
    assert!(!inbox_pending.reminded);
    assert_eq!(inbox_pending.message_count, 2);
    assert_eq!(inbox_pending.unread_count, 1);

    assert_eq!(archive_pending.latest.id, root_id);
    assert_eq!(archive_pending.last_received_at, 1_000);
    assert_eq!(archive_pending.remind_at, Some(7_000));
    assert!(!archive_pending.reminded);
    assert_eq!(archive_pending.message_count, 1);
    assert_eq!(archive_pending.unread_count, 0);

    // Surfaced reminder: INBOX has root unread -> reminded = true; Archive has root read -> reminded = false.
    store.surface_due_reminders(8_000).unwrap();
    let inbox_surfaced = mailbox_thread(inbox);
    let archive_surfaced = mailbox_thread(archive);
    assert_eq!(inbox_surfaced.latest.id, reply_id);
    assert_eq!(inbox_surfaced.last_received_at, 7_000);
    assert_eq!(inbox_surfaced.remind_at, None);
    assert!(inbox_surfaced.reminded);

    assert_eq!(archive_surfaced.latest.id, root_id);
    assert_eq!(archive_surfaced.last_received_at, 7_000);
    assert_eq!(archive_surfaced.remind_at, None);
    assert!(!archive_surfaced.reminded);

    // Marking root read in INBOX clears reminded while preserving last_received_at and latest_email_id.
    store
        .update_flags(
            inbox,
            &[(
                1,
                Flags {
                    seen: true,
                    ..Flags::default()
                },
            )],
        )
        .unwrap();
    let inbox_read = mailbox_thread(inbox);
    assert_eq!(inbox_read.latest.id, reply_id);
    assert_eq!(inbox_read.last_received_at, 7_000);
    assert_eq!(inbox_read.remind_at, None);
    assert!(!inbox_read.reminded);
    assert_eq!(inbox_read.unread_count, 0);
}

#[test]
fn non_latest_reminder_and_equal_timestamps_keep_deterministic_latest_email_id() {
    let (store, _directory, inbox) = setup();
    // Insert two messages in a new thread with identical received_at timestamps.
    store
        .insert_messages(
            "alice",
            inbox,
            &[
                message(10, "tie-1@x", &[], 6_000),
                message(11, "tie-2@x", &["tie-1@x"], 6_000),
            ],
        )
        .unwrap();
    let tie_thread = thread_with(&store, "Subject 11");
    let emails = store.thread_emails(tie_thread.thread_id, None).unwrap();
    assert_eq!(emails.len(), 2);
    let older_id = emails[0].id;
    let newer_id = emails[1].id;
    assert!(newer_id > older_id);
    assert_eq!(tie_thread.latest.id, newer_id);

    // Set and surface a reminder on the lower-id message; latest_email_id must remain newer_id.
    store.set_reminder(older_id, 9_500).unwrap();
    assert_eq!(thread_with(&store, "Subject 11").latest.id, newer_id);
    assert_eq!(thread_with(&store, "Subject 11").remind_at, Some(9_500));

    store.surface_due_reminders(10_000).unwrap();
    let after = thread_with(&store, "Subject 11");
    assert_eq!(after.latest.id, newer_id);
    assert_eq!(after.last_received_at, 9_500);
    assert_eq!(after.remind_at, None);
    assert!(!after.reminded);
    assert_eq!(after.message_count, 2);
}
