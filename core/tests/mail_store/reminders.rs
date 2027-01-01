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

fn snoozed_threads(store: &Store) -> Vec<ThreadSummary> {
    store
        .list_threads(
            ThreadScope::Snoozed,
            &ThreadFilter::default(),
            None,
            None,
            10,
        )
        .unwrap()
        .threads
}

fn snoozed_thread_with(store: &Store, subject: &str) -> ThreadSummary {
    snoozed_threads(store)
        .into_iter()
        .find(|thread| thread.latest.subject.as_deref() == Some(subject))
        .unwrap()
}

#[test]
fn a_pending_reminder_hides_the_thread_from_inbox_and_shows_it_in_snoozed() {
    let (store, _directory, inbox) = setup();
    let old = thread_with(&store, "Subject 2");

    let changed = store.set_reminder(old.latest.id, 7_000).unwrap();

    assert_eq!(changed, vec![inbox]);
    assert_eq!(subjects(&store), ["Subject 4", "Subject 3"]);
    let inbox_subjects: Vec<String> = store
        .list_threads(
            ThreadScope::Mailbox(inbox),
            &ThreadFilter::default(),
            None,
            None,
            10,
        )
        .unwrap()
        .threads
        .into_iter()
        .map(|t| t.latest.subject.unwrap_or_default())
        .collect();
    assert_eq!(inbox_subjects, ["Subject 4", "Subject 3"]);

    let snoozed = snoozed_thread_with(&store, "Subject 2");
    assert_eq!(snoozed.remind_at, Some(7_000));
    assert!(!snoozed.reminded);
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
    assert_eq!(
        snoozed_thread_with(&store, "Subject 2").remind_at,
        Some(8_000)
    );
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

    // Pending reminder on non-latest root message: hidden from INBOX, shown in Snoozed and Archive without altering latest_email_id or last_received_at.
    store.set_reminder(root_id, 7_000).unwrap();
    assert!(
        store
            .list_threads(
                ThreadScope::Mailbox(inbox),
                &ThreadFilter::default(),
                None,
                None,
                10,
            )
            .unwrap()
            .threads
            .is_empty()
    );
    let snoozed_pending = snoozed_threads(&store);
    assert_eq!(snoozed_pending.len(), 1);
    let inbox_pending = &snoozed_pending[0];
    let archive_pending = mailbox_thread(archive);
    assert_eq!(inbox_pending.mailbox_id, inbox);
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
    assert_eq!(
        snoozed_thread_with(&store, "Subject 11").latest.id,
        newer_id
    );
    assert_eq!(
        snoozed_thread_with(&store, "Subject 11").remind_at,
        Some(9_500)
    );

    store.surface_due_reminders(10_000).unwrap();
    let after = thread_with(&store, "Subject 11");
    assert_eq!(after.latest.id, newer_id);
    assert_eq!(after.last_received_at, 9_500);
    assert_eq!(after.remind_at, None);
    assert!(!after.reminded);
    assert_eq!(after.message_count, 2);
}

#[test]
fn snoozed_scope_orders_by_soonest_wake_time_and_supports_pagination_and_filters() {
    let (store, _directory, inbox) = setup();
    let t2 = thread_with(&store, "Subject 2");
    let t3 = thread_with(&store, "Subject 3");
    let t4 = thread_with(&store, "Subject 4");

    // Snooze in non-chronological order
    store.set_reminder(t4.latest.id, 30_000).unwrap();
    store.set_reminder(t2.latest.id, 10_000).unwrap();
    store.set_reminder(t3.latest.id, 20_000).unwrap();

    // Inbox is now empty
    assert!(threads(&store).is_empty());
    assert!(
        store
            .list_inbox_items(
                ThreadScope::Mailbox(inbox),
                &ThreadFilter::default(),
                None,
                None,
                10,
                &mail_model::BurstBundleConfig::default(),
            )
            .unwrap()
            .items
            .is_empty()
    );

    // Snoozed scope returns soonest wake time first
    let ordered: Vec<(String, Option<i64>)> = snoozed_threads(&store)
        .into_iter()
        .map(|t| (t.latest.subject.unwrap_or_default(), t.remind_at))
        .collect();
    assert_eq!(
        ordered,
        vec![
            ("Subject 2".into(), Some(10_000)),
            ("Subject 3".into(), Some(20_000)),
            ("Subject 4".into(), Some(30_000)),
        ]
    );

    // Cursor pagination in ascending order
    let page1 = store
        .list_threads(
            ThreadScope::Snoozed,
            &ThreadFilter::default(),
            None,
            None,
            2,
        )
        .unwrap();
    assert_eq!(page1.threads.len(), 2);
    assert_eq!(page1.threads[0].remind_at, Some(10_000));
    assert_eq!(page1.threads[1].remind_at, Some(20_000));
    let page2 = store
        .list_threads(
            ThreadScope::Snoozed,
            &ThreadFilter::default(),
            None,
            page1.next_cursor.as_deref(),
            2,
        )
        .unwrap();
    assert_eq!(page2.threads.len(), 1);
    assert_eq!(page2.threads[0].remind_at, Some(30_000));

    // Attribute filter inside Snoozed view
    store
        .set_keywords(&[t3.latest.id], &[Keyword::Flagged], &[])
        .unwrap();
    let flagged_snoozed = store
        .list_threads(
            ThreadScope::Snoozed,
            &ThreadFilter {
                flagged: true,
                ..ThreadFilter::default()
            },
            None,
            None,
            10,
        )
        .unwrap()
        .threads;
    assert_eq!(flagged_snoozed.len(), 1);
    assert_eq!(
        flagged_snoozed[0].latest.subject.as_deref(),
        Some("Subject 3")
    );
}

#[test]
fn snoozing_unread_inbox_thread_subtracts_from_inbox_unread_badge_and_restores_on_unsnooze() {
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

    let mut m1 = message(1, "m1@x", &[], 1_000);
    m1.flags.seen = false;
    let mut m2 = message(2, "m2@x", &[], 2_000);
    m2.flags.seen = false;
    let mut m1_archive = message(10, "m1@x", &[], 1_000);
    m1_archive.flags.seen = false;

    store.insert_messages("alice", inbox, &[m1, m2]).unwrap();
    store
        .insert_messages("alice", archive, &[m1_archive])
        .unwrap();
    store.set_mailbox_counts(inbox, 2, 2).unwrap();
    store.set_mailbox_counts(archive, 1, 1).unwrap();

    assert_eq!(store.mailbox(inbox).unwrap().unread_count, 2);
    assert_eq!(store.mailbox(archive).unwrap().unread_count, 1);

    let t1 = thread_with(&store, "Subject 1");
    store.set_reminder(t1.latest.id, 9_000).unwrap();

    // Inbox unread count drops by 1; Archive unread count is unaffected
    assert_eq!(store.mailbox(inbox).unwrap().unread_count, 1);
    assert_eq!(
        store
            .list_mailboxes(Some("alice"))
            .unwrap()
            .into_iter()
            .find(|m| m.id == inbox)
            .unwrap()
            .unread_count,
        1
    );
    assert_eq!(store.mailbox(archive).unwrap().unread_count, 1);

    // Search still finds the snoozed thread
    let hits = store.search("Subject 1", 10, &[]).unwrap();
    assert_eq!(hits.len(), 1);

    // Unsnoozing restores Inbox unread count
    store.clear_thread_reminders(t1.thread_id).unwrap();
    assert_eq!(store.mailbox(inbox).unwrap().unread_count, 2);
}

#[test]
fn syncing_a_newer_reply_wakes_a_snoozed_thread_to_top_of_inbox() {
    let (store, _directory, inbox) = setup();
    let old = thread_with(&store, "Subject 2");
    // Snooze far in the future
    store.set_reminder(old.latest.id, 999_000).unwrap();
    assert_eq!(subjects(&store), ["Subject 4", "Subject 3"]);
    assert_eq!(snoozed_threads(&store).len(), 1);

    // Backfilling an older message in the same thread should NOT wake the snooze
    let older_backfill = message(5, "older@x", &["old@x"], 500);
    store
        .insert_messages("alice", inbox, &[older_backfill])
        .unwrap();
    assert_eq!(subjects(&store), ["Subject 4", "Subject 3"]);
    assert_eq!(snoozed_threads(&store).len(), 1);

    // Syncing a newer unread reply into the snoozed thread wakes it to top of Inbox
    let mut newer_reply = message(6, "reply-new@x", &["old@x"], 12_000);
    newer_reply.flags.seen = false;
    store
        .insert_messages("alice", inbox, &[newer_reply])
        .unwrap();

    assert!(snoozed_threads(&store).is_empty());
    assert!(store.pending_reminders().unwrap().is_empty());
    assert_eq!(subjects(&store), ["Subject 6", "Subject 4", "Subject 3"]);
    let woken = thread_with(&store, "Subject 6");
    assert_eq!(woken.remind_at, None);
    assert!(woken.reminded);
    assert_eq!(woken.last_received_at, 12_000);
}

#[test]
fn list_mailboxes_uses_covering_snoozed_unread_index() {
    use crate::StorageResult;
    use rusqlite::params;

    let (store, _directory) = test_support::store();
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

    let total: i64 = 1_000;
    store
        .write(|tx| {
            let mut ins_thread = tx
                .prepare("INSERT INTO thread (id, account_id, root) VALUES (?1, 'alice', ?2)")
                .storage()?;
            let mut ins_email = tx
                .prepare(
                    "INSERT INTO email (id, account_id, thread_id, message_id, subject, from_json, to_json, cc_json, reply_to_json, received_at, is_seen, category)
                     VALUES (?1, 'alice', ?1, ?2, ?3, '[{\"name\":\"Bob\",\"email\":\"bob@example.com\"}]', '[]', '[]', '[]', ?4, ?5, 0)",
                )
                .storage()?;
            let mut ins_em = tx
                .prepare(
                    "INSERT INTO email_mailbox (mailbox_id, email_id, uid, is_seen) VALUES (?1, ?2, ?2, ?3)",
                )
                .storage()?;
            let mut ins_mt = tx
                .prepare(
                    "INSERT INTO mailbox_thread (mailbox_id, thread_id, account_id, unified, latest_email_id, last_received_at, message_count, unread_count, is_flagged, has_attachment, category)
                     VALUES (?1, ?2, 'alice', 1, ?2, ?3, 1, ?4, 0, 0, 0)",
                )
                .storage()?;
            for i in 1..=total {
                let is_seen = i64::from(i % 2 == 0);
                let unread_count = 1 - is_seen;
                let received_at = i * 1_000;
                let msg_id = format!("m{i}@x");
                let subject = format!("Subject {i}");
                ins_thread.execute(params![i, msg_id]).storage()?;
                ins_email
                    .execute(params![i, msg_id, subject, received_at, is_seen])
                    .storage()?;
                ins_em.execute(params![inbox, i, is_seen]).storage()?;
                ins_mt
                    .execute(params![inbox, i, received_at, unread_count])
                    .storage()?;
            }
            Ok(())
        })
        .unwrap();
    store.set_mailbox_counts(inbox, 1_000, 500).unwrap();

    // Snooze 5 unread threads (odd IDs have is_seen = 0, unread_count = 1).
    let snoozed_ids = [101, 201, 301, 401, 501];
    for (idx, email_id) in snoozed_ids.iter().enumerate() {
        store
            .set_reminder(*email_id, 10_000_000 + idx as i64 * 1_000)
            .unwrap();
    }
    store
        .write(|tx| {
            tx.execute_batch("ANALYZE;").storage()?;
            Ok(())
        })
        .unwrap();

    let inbox_mailbox = store
        .list_mailboxes(Some("alice"))
        .unwrap()
        .into_iter()
        .find(|m| m.id == inbox)
        .unwrap();
    assert_eq!(inbox_mailbox.unread_count, 495);
    assert_eq!(store.mailbox(inbox).unwrap().unread_count, 495);

    let explain_list_mailboxes = |account_id: Option<&str>| -> Vec<String> {
        let sql = crate::mailboxes::list_mailboxes_sql();
        let connection = store.read();
        let mut stmt = connection
            .prepare(&format!("EXPLAIN QUERY PLAN {sql}"))
            .unwrap();
        stmt.query_map([account_id], |row| row.get::<_, String>(3))
            .unwrap()
            .collect::<rusqlite::Result<Vec<_>>>()
            .unwrap()
    };

    for account_id in [Some("alice"), None] {
        let plan = explain_list_mailboxes(account_id);
        assert!(
            plan.iter()
                .any(|line| line.contains("COVERING INDEX mailbox_thread_snoozed_unread")),
            "list_mailboxes({account_id:?}) should use COVERING INDEX mailbox_thread_snoozed_unread, got: {plan:?}"
        );
        assert!(
            !plan.iter().any(|line| line.contains("SCAN mt")),
            "list_mailboxes({account_id:?}) must not scan mt, got: {plan:?}"
        );
    }

    // Clearing all reminders leaves the partial index empty and restores unread count.
    for thread_id in snoozed_ids {
        store.clear_thread_reminders(thread_id).unwrap();
    }
    let inbox_after = store
        .list_mailboxes(Some("alice"))
        .unwrap()
        .into_iter()
        .find(|m| m.id == inbox)
        .unwrap();
    assert_eq!(inbox_after.unread_count, 500);
}

fn setup_inbox_and_sent() -> (Store, std::path::PathBuf, i64, i64) {
    let (store, directory) = test_support::store();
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
                    remote_name: "Sent".into(),
                    name: "Sent".into(),
                    depth: 0,
                    role: Some(MailboxRole::Sent),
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
    let sent = store
        .mailbox_by_role("alice", MailboxRole::Sent)
        .unwrap()
        .unwrap()
        .id;
    (store, directory, inbox, sent)
}

fn sent_message(
    uid: u32,
    message_id: &str,
    references: &[&str],
    received_at: i64,
) -> FetchedMessage {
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
            subject: Some(format!("Sent {uid}")),
            from: vec![Address {
                name: Some("Alice".into()),
                email: "alice@example.com".into(),
            }],
            to: vec![Address {
                name: Some("Bob".into()),
                email: "bob@example.com".into(),
            }],
            preview: Some(format!("sent preview {message_id}")),
            ..ParsedHeaders::default()
        },
    }
}

#[test]
fn pending_follow_up_binds_by_message_id_and_surfaces_sent_thread_to_inbox() {
    use mail_model::ReminderKind;

    let (store, _dir, inbox, sent) = setup_inbox_and_sent();
    store
        .insert_messages("alice", inbox, &[message(1, "other@x", &[], 5_000)])
        .unwrap();

    // Register pending follow-up before the sent message syncs into Sent.
    store
        .register_pending_follow_up("alice", "<sent-1@example.com>", 20_000)
        .unwrap();
    assert!(store.pending_reminders().unwrap().is_empty());

    // Sent copy syncs back into Sent mailbox -> binds follow_up reminder and does not self-cancel.
    store
        .insert_messages(
            "alice",
            sent,
            &[sent_message(10, "sent-1@example.com", &[], 6_000)],
        )
        .unwrap();

    assert_eq!(store.pending_reminders().unwrap().len(), 1);
    // Not yet due -> Inbox still has only the unrelated thread.
    assert_eq!(subjects(&store), ["Subject 1"]);
    let snoozed = snoozed_threads(&store);
    assert_eq!(snoozed.len(), 1);
    assert_eq!(snoozed[0].remind_at, Some(20_000));
    assert_eq!(snoozed[0].reminder_kind, Some(ReminderKind::FollowUp));

    // Once remind_at passes, surface_due_reminders surfaces the sent thread to the top of Inbox.
    let (surfaced, changed_mailboxes) = store.surface_due_reminders(25_000).unwrap();
    assert_eq!(surfaced.len(), 1);
    assert!(changed_mailboxes.contains(&inbox));
    assert!(store.pending_reminders().unwrap().is_empty());

    assert_eq!(subjects(&store), ["Sent 10", "Subject 1"]);
    let inbox_follow_up = thread_with(&store, "Sent 10");
    assert_eq!(inbox_follow_up.mailbox_id, inbox);
    assert_eq!(inbox_follow_up.remind_at, None);
    assert!(inbox_follow_up.reminded);
    assert_eq!(inbox_follow_up.reminder_kind, Some(ReminderKind::FollowUp));
    assert_eq!(inbox_follow_up.last_received_at, 20_000);
    assert_eq!(
        store
            .thread_reminder_with_kind(inbox, inbox_follow_up.thread_id)
            .unwrap(),
        (None, true, Some(ReminderKind::FollowUp))
    );

    // Clearing the reminder removes the surfaced follow-up from Inbox cleanly.
    store
        .clear_thread_reminders(inbox_follow_up.thread_id)
        .unwrap();
    assert_eq!(subjects(&store), ["Subject 1"]);
}

#[test]
fn non_self_reply_cancels_pending_follow_up_without_surfacing() {
    let (store, _dir, inbox, sent) = setup_inbox_and_sent();
    store
        .register_pending_follow_up("alice", "sent-2@example.com", 50_000)
        .unwrap();
    store
        .insert_messages(
            "alice",
            sent,
            &[sent_message(11, "sent-2@example.com", &[], 10_000)],
        )
        .unwrap();
    assert_eq!(store.pending_reminders().unwrap().len(), 1);

    // Recipient (Bob) replies before remind_at -> pending follow-up is deleted, not surfaced.
    let mut bob_reply = message(20, "bob-reply@example.com", &["sent-2@example.com"], 15_000);
    bob_reply.flags.seen = false;
    store.insert_messages("alice", inbox, &[bob_reply]).unwrap();

    assert!(store.pending_reminders().unwrap().is_empty());
    let inbox_thread = thread_with(&store, "Subject 20");
    assert_eq!(inbox_thread.remind_at, None);
    assert!(!inbox_thread.reminded);
    assert_eq!(inbox_thread.reminder_kind, None);

    // Even after remind_at passes, nothing surfaces.
    assert_eq!(
        store.surface_due_reminders(60_000).unwrap(),
        (vec![], vec![])
    );
}

#[test]
fn self_reply_and_sent_copy_do_not_cancel_pending_follow_up() {
    use mail_model::ReminderKind;

    let (store, _dir, _inbox, sent) = setup_inbox_and_sent();
    store
        .register_pending_follow_up("alice", "sent-3@example.com", 50_000)
        .unwrap();
    store
        .insert_messages(
            "alice",
            sent,
            &[sent_message(12, "sent-3@example.com", &[], 10_000)],
        )
        .unwrap();
    assert_eq!(store.pending_reminders().unwrap().len(), 1);

    // User sends a second self-reply in the same thread -> follow-up must stay active.
    store
        .insert_messages(
            "alice",
            sent,
            &[sent_message(
                13,
                "sent-3-followup@example.com",
                &["sent-3@example.com"],
                12_000,
            )],
        )
        .unwrap();

    assert_eq!(store.pending_reminders().unwrap().len(), 1);
    let snoozed = snoozed_threads(&store);
    assert_eq!(snoozed.len(), 1);
    assert_eq!(snoozed[0].remind_at, Some(50_000));
    assert_eq!(snoozed[0].reminder_kind, Some(ReminderKind::FollowUp));
}

#[test]
fn rescheduling_follow_up_with_kind_preserves_kind_and_cancel_on_reply() {
    use mail_model::ReminderKind;

    let (store, _dir, inbox, sent) = setup_inbox_and_sent();
    store
        .register_pending_follow_up("alice", "sent-4@example.com", 50_000)
        .unwrap();
    store
        .insert_messages(
            "alice",
            sent,
            &[sent_message(14, "sent-4@example.com", &[], 10_000)],
        )
        .unwrap();

    let snoozed = snoozed_threads(&store);
    assert_eq!(snoozed.len(), 1);
    let email_id = snoozed[0].latest.id;
    let thread_id = snoozed[0].thread_id;

    // Reschedule via explicit kind-aware API -> preserves FollowUp and cancel_on_reply = true.
    store
        .set_reminder_with_kind(email_id, 90_000, ReminderKind::FollowUp)
        .unwrap();

    let rescheduled = snoozed_threads(&store);
    assert_eq!(rescheduled.len(), 1);
    assert_eq!(rescheduled[0].remind_at, Some(90_000));
    assert_eq!(rescheduled[0].reminder_kind, Some(ReminderKind::FollowUp));
    assert_eq!(
        store.thread_reminder_with_kind(sent, thread_id).unwrap(),
        (Some(90_000), false, Some(ReminderKind::FollowUp))
    );

    // A newer non-self reply still cancels the rescheduled follow-up.
    let mut bob_reply = message(
        21,
        "bob-reply-4@example.com",
        &["sent-4@example.com"],
        20_000,
    );
    bob_reply.flags.seen = false;
    store.insert_messages("alice", inbox, &[bob_reply]).unwrap();

    assert!(store.pending_reminders().unwrap().is_empty());
    assert_eq!(
        store.thread_reminder_with_kind(sent, thread_id).unwrap(),
        (None, false, None)
    );
}

#[test]
fn next_reminder_at_returns_earliest_across_reminder_and_pending_follow_up() {
    let (store, _dir, inbox, sent) = setup_inbox_and_sent();
    assert_eq!(store.next_reminder_at().unwrap(), None);

    store
        .insert_messages(
            "alice",
            inbox,
            &[message(1, "snooze-1@example.com", &[], 5_000)],
        )
        .unwrap();
    let snooze_thread = thread_with(&store, "Subject 1");
    let email_id = snooze_thread.latest.id;
    let snooze_thread_id = snooze_thread.thread_id;
    store.set_reminder(email_id, 40_000).unwrap();
    assert_eq!(store.next_reminder_at().unwrap(), Some(40_000));

    // Pending follow-up earlier than snooze wins.
    store
        .register_pending_follow_up("alice", "sent-early@example.com", 25_000)
        .unwrap();
    assert_eq!(store.next_reminder_at().unwrap(), Some(25_000));

    // Binding the pending follow-up keeps 25_000 as earliest.
    store
        .insert_messages(
            "alice",
            sent,
            &[sent_message(10, "sent-early@example.com", &[], 6_000)],
        )
        .unwrap();
    assert_eq!(store.next_reminder_at().unwrap(), Some(25_000));

    // Surfacing the 25_000 follow-up advances next_reminder_at to 40_000 even before ack.
    let (due, snoozes, _) = store.surface_due_reminders_with_details(30_000).unwrap();
    assert_eq!(due.len(), 1);
    assert!(snoozes.is_empty());
    assert_eq!(store.next_reminder_at().unwrap(), Some(40_000));

    // Clearing the remaining snooze yields None.
    store.clear_thread_reminders(snooze_thread_id).unwrap();
    assert_eq!(store.next_reminder_at().unwrap(), None);
}

#[test]
fn surface_due_reminders_with_details_returns_structured_fields_and_tracks_notification_ack() {
    use mail_model::ReminderKind;

    let (store, _dir, inbox, sent) = setup_inbox_and_sent();
    let mut snooze_msg = message(1, "snooze-detail@example.com", &[], 5_000);
    snooze_msg.headers.subject = Some("Quarterly Review".into());
    snooze_msg.headers.preview = Some("Please check Q4 numbers".into());
    store
        .insert_messages("alice", inbox, &[snooze_msg])
        .unwrap();
    let snooze_thread = thread_with(&store, "Quarterly Review");
    store.set_reminder(snooze_thread.latest.id, 15_000).unwrap();

    // Already-seen sent follow-up message.
    let mut follow_up_msg = sent_message(2, "sent-detail@example.com", &[], 6_000);
    follow_up_msg.flags.seen = true;
    follow_up_msg.headers.subject = Some("Contract Proposal".into());
    follow_up_msg.headers.preview = Some("Following up on our call".into());
    store
        .register_pending_follow_up("alice", "sent-detail@example.com", 20_000)
        .unwrap();
    store
        .insert_messages("alice", sent, &[follow_up_msg])
        .unwrap();

    // First surfacing at t=25_000 returns both reminders ordered by remind_at.
    let (due, snooze_ids, changed) = store.surface_due_reminders_with_details(25_000).unwrap();
    assert_eq!(due.len(), 2);
    assert_eq!(snooze_ids, vec![snooze_thread.latest.id]);
    assert!(changed.contains(&inbox));

    let first = &due[0];
    assert_eq!(first.email_id, snooze_thread.latest.id);
    assert_eq!(first.thread_id, snooze_thread.thread_id);
    assert_eq!(first.account_id, "alice");
    assert_eq!(first.mailbox_id, inbox);
    assert_eq!(first.kind, ReminderKind::Snooze);
    assert_eq!(first.sender.as_deref(), Some("Bob"));
    assert_eq!(first.subject.as_deref(), Some("Quarterly Review"));
    assert_eq!(first.snippet.as_deref(), Some("Please check Q4 numbers"));
    assert_eq!(first.remind_at, 15_000);

    let second = &due[1];
    assert_eq!(second.account_id, "alice");
    assert_eq!(second.mailbox_id, inbox);
    assert_eq!(second.kind, ReminderKind::FollowUp);
    assert_eq!(second.sender.as_deref(), Some("Alice"));
    assert_eq!(second.subject.as_deref(), Some("Contract Proposal"));
    assert_eq!(second.snippet.as_deref(), Some("Following up on our call"));
    assert_eq!(second.remind_at, 20_000);

    // Without acknowledgment (e.g. POST_NOTIFICATIONS denied), re-calling does NOT re-surface
    // snoozes or emit mailbox changes, yet still returns both unnotified due reminders.
    let (retry_due, retry_snoozes, retry_changed) =
        store.surface_due_reminders_with_details(26_000).unwrap();
    assert_eq!(retry_due.len(), 2);
    assert!(retry_snoozes.is_empty());
    assert!(retry_changed.is_empty());

    // Acknowledging the first reminder leaves only the second unnotified.
    store
        .acknowledge_reminder_notifications(&[first.email_id], 27_000)
        .unwrap();
    let (remaining, _, _) = store.surface_due_reminders_with_details(28_000).unwrap();
    assert_eq!(remaining.len(), 1);
    assert_eq!(remaining[0].email_id, second.email_id);

    // Acknowledging the second leaves no pending reminder notifications (no duplicates).
    store
        .acknowledge_reminder_notifications(&[second.email_id], 29_000)
        .unwrap();
    let (empty, _, _) = store.surface_due_reminders_with_details(30_000).unwrap();
    assert!(empty.is_empty());
}

#[test]
fn pending_follow_up_binds_and_cancels_on_same_batch_non_self_reply() {
    use mail_model::ReminderKind;

    let (store, _dir, inbox, _sent) = setup_inbox_and_sent();
    store
        .register_pending_follow_up("alice", " <batch-cancel@example.com> ", 50_000)
        .unwrap();
    store
        .register_pending_follow_up("alice", "<batch-keep@example.com>", 60_000)
        .unwrap();

    // Same batch contains:
    // 1. Sent message matching pending follow-up + newer non-self reply -> binds then cancels.
    // 2. Sent message matching pending follow-up + newer self-reply -> binds and stays active.
    let mut bob_reply = message(
        2,
        "bob-same-batch@example.com",
        &["<batch-cancel@example.com>"],
        15_000,
    );
    bob_reply.flags.seen = false;
    let batch = [
        sent_message(1, "<batch-cancel@example.com>", &[], 10_000),
        bob_reply,
        sent_message(3, "batch-keep@example.com", &[], 11_000),
        sent_message(
            4,
            "alice-same-batch@example.com",
            &["batch-keep@example.com"],
            16_000,
        ),
    ];
    let rejected = store
        .insert_messages_tracking_duplicates("alice", inbox, &batch)
        .unwrap();
    assert!(rejected.is_empty());

    // First follow-up was canceled by Bob's reply in the same batch; second remains pending.
    assert_eq!(store.pending_reminders().unwrap().len(), 1);
    let snoozed = snoozed_threads(&store);
    assert_eq!(snoozed.len(), 1);
    assert_eq!(snoozed[0].remind_at, Some(60_000));
    assert_eq!(snoozed[0].reminder_kind, Some(ReminderKind::FollowUp));
    assert_eq!(snoozed[0].latest.subject.as_deref(), Some("Sent 4"));

    // Surfacing at 55_000 surfaces nothing (the 50_000 follow-up was canceled).
    assert_eq!(
        store.surface_due_reminders(55_000).unwrap(),
        (vec![], vec![])
    );
}

#[test]
fn waking_older_pending_snooze_ignores_trash_junk_drafts_and_wakes_on_inbox_reply() {
    let (store, _dir) = test_support::store();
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
                    remote_name: "Trash".into(),
                    name: "Trash".into(),
                    depth: 0,
                    role: Some(MailboxRole::Trash),
                    selectable: true,
                },
                RemoteMailbox {
                    remote_name: "Junk".into(),
                    name: "Junk".into(),
                    depth: 0,
                    role: Some(MailboxRole::Junk),
                    selectable: true,
                },
                RemoteMailbox {
                    remote_name: "Drafts".into(),
                    name: "Drafts".into(),
                    depth: 0,
                    role: Some(MailboxRole::Drafts),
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
    let trash = store
        .mailbox_by_role("alice", MailboxRole::Trash)
        .unwrap()
        .unwrap()
        .id;
    let junk = store
        .mailbox_by_role("alice", MailboxRole::Junk)
        .unwrap()
        .unwrap()
        .id;
    let drafts = store
        .mailbox_by_role("alice", MailboxRole::Drafts)
        .unwrap()
        .unwrap()
        .id;

    store
        .insert_messages("alice", inbox, &[message(1, "snooze-root@x", &[], 10_000)])
        .unwrap();
    let root = thread_with(&store, "Subject 1");
    store.set_reminder(root.latest.id, 90_000).unwrap();
    assert_eq!(store.pending_reminders().unwrap(), vec![root.latest.id]);

    // Replies arriving in Trash, Junk, or Drafts must not wake the pending snooze.
    store
        .insert_messages(
            "alice",
            trash,
            &[message(2, "trash-reply@x", &["snooze-root@x"], 20_000)],
        )
        .unwrap();
    store
        .insert_messages(
            "alice",
            junk,
            &[message(3, "junk-reply@x", &["snooze-root@x"], 21_000)],
        )
        .unwrap();
    store
        .insert_messages(
            "alice",
            drafts,
            &[message(4, "draft-reply@x", &["snooze-root@x"], 22_000)],
        )
        .unwrap();
    assert_eq!(store.pending_reminders().unwrap(), vec![root.latest.id]);
    assert!(threads(&store).is_empty());

    // A newer reply in INBOX wakes the snoozed thread immediately.
    let mut inbox_reply = message(5, "inbox-reply@x", &["snooze-root@x"], 25_000);
    inbox_reply.flags.seen = false;
    store
        .insert_messages("alice", inbox, &[inbox_reply])
        .unwrap();

    assert!(store.pending_reminders().unwrap().is_empty());
    let woke = thread_with(&store, "Subject 5");
    assert_eq!(woke.thread_id, root.thread_id);
    assert_eq!(woke.remind_at, None);
    assert!(woke.reminded);
    assert_eq!(woke.last_received_at, 25_000);
}

#[test]
fn refresh_threads_projects_surfaced_follow_ups_for_update_and_insert_fallback_paths() {
    use mail_model::ReminderKind;

    let (store, _dir, inbox, sent) = setup_inbox_and_sent();

    // Thread A has an existing INBOX mailbox_thread row (tests UPDATE path).
    store
        .insert_messages("alice", inbox, &[message(1, "thread-a@x", &[], 5_000)])
        .unwrap();
    store
        .register_pending_follow_up("alice", "thread-a-sent@x", 20_000)
        .unwrap();
    store
        .insert_messages(
            "alice",
            sent,
            &[sent_message(2, "thread-a-sent@x", &["thread-a@x"], 6_000)],
        )
        .unwrap();

    // Thread B exists only in Sent (tests missing-row INSERT fallback path).
    store
        .register_pending_follow_up("alice", "thread-b-sent@x", 25_000)
        .unwrap();
    store
        .insert_messages(
            "alice",
            sent,
            &[sent_message(3, "thread-b-sent@x", &[], 7_000)],
        )
        .unwrap();

    // Surface both follow-ups in one call -> refresh_threads handles both threads in one chunk.
    let (surfaced, mailboxes) = store.surface_due_reminders(30_000).unwrap();
    assert_eq!(surfaced.len(), 2);
    assert!(mailboxes.contains(&inbox));

    let inbox_threads = threads(&store);
    assert_eq!(inbox_threads.len(), 2);
    assert_eq!(subjects(&store), ["Sent 3", "Subject 1"]);

    let thread_a = thread_with(&store, "Subject 1");
    assert_eq!(thread_a.mailbox_id, inbox);
    assert_eq!(thread_a.last_received_at, 20_000);
    assert!(thread_a.reminded);
    assert_eq!(thread_a.reminder_kind, Some(ReminderKind::FollowUp));
    assert_eq!(
        store
            .thread_reminder_with_kind(inbox, thread_a.thread_id)
            .unwrap(),
        (None, true, Some(ReminderKind::FollowUp))
    );

    let thread_b = thread_with(&store, "Sent 3");
    assert_eq!(thread_b.mailbox_id, inbox);
    assert_eq!(thread_b.last_received_at, 25_000);
    assert!(thread_b.reminded);
    assert_eq!(thread_b.reminder_kind, Some(ReminderKind::FollowUp));
    assert_eq!(
        store
            .thread_reminder_with_kind(inbox, thread_b.thread_id)
            .unwrap(),
        (None, true, Some(ReminderKind::FollowUp))
    );
}

#[test]
fn batch_insert_50_messages_bounds_reminder_sql_statements() {
    use std::sync::{Arc, Mutex};

    use rusqlite::trace::{TraceEvent, TraceEventCodes};

    let (store, _dir, inbox, sent) = setup_inbox_and_sent();

    let capture_reminder_sql = |store: &Store, messages: &[FetchedMessage]| -> Vec<String> {
        let captured = Arc::new(Mutex::new(Vec::<String>::new()));
        let captured_clone = Arc::clone(&captured);
        {
            let mut conn = store.writer.lock().unwrap();
            conn.trace_v2(
                TraceEventCodes::SQLITE_TRACE_STMT,
                Some(move |event: TraceEvent<'_>| {
                    if let TraceEvent::Stmt(stmt, _) = event {
                        let sql = stmt.sql().trim().to_owned();
                        let lower = sql.to_ascii_lowercase();
                        if lower.contains("pending_follow_up")
                            || lower.contains("from reminder")
                            || lower.contains("into reminder")
                            || lower.contains("update reminder")
                            || lower.contains("select received_at from email where id = ?1")
                        {
                            captured_clone.lock().unwrap().push(sql);
                        }
                    }
                }),
            )
            .unwrap();
        }
        store
            .insert_messages_tracking_duplicates("alice", inbox, messages)
            .unwrap();
        {
            let mut conn = store.writer.lock().unwrap();
            conn.trace_v2(TraceEventCodes::empty(), None::<fn(TraceEvent<'_>)>)
                .unwrap();
        }
        Arc::try_unwrap(captured).unwrap().into_inner().unwrap()
    };

    let make_batch = |offset: u32| -> Vec<FetchedMessage> {
        (0..50)
            .map(|i| {
                let uid = offset + i + 1;
                message(
                    uid,
                    &format!("batch-{uid}@example.com"),
                    &[],
                    10_000 + i64::from(uid) * 1_000,
                )
            })
            .collect()
    };

    // Case 1: Empty reminder tables -> exactly 3 reminder statements:
    // 1) preload pending_follow_up, 2) preload active reminder threads, 3) refresh_threads EXISTS guard.
    let empty_sql = capture_reminder_sql(&store, &make_batch(0));
    assert_eq!(
        empty_sql.len(),
        3,
        "expected exactly 3 reminder SQL statements on empty tables, got {}: {empty_sql:#?}",
        empty_sql.len()
    );

    // Case 2: Unrelated active pending snooze + unrelated pending follow-up -> still 3 statements.
    let existing_thread = thread_with(&store, "Subject 50");
    store
        .set_reminder(existing_thread.latest.id, 999_999)
        .unwrap();
    store
        .register_pending_follow_up("alice", "unrelated-pending@example.com", 999_999)
        .unwrap();

    let unrelated_pending_sql = capture_reminder_sql(&store, &make_batch(100));
    assert_eq!(
        unrelated_pending_sql.len(),
        3,
        "expected exactly 3 reminder SQL statements with unrelated pending reminders, got {}: {unrelated_pending_sql:#?}",
        unrelated_pending_sql.len()
    );

    // Case 3: Unrelated surfaced follow-up reminder -> 4 statements (3 preloads/guards + 1 chunk query).
    store
        .register_pending_follow_up("alice", "unrelated-surfaced@example.com", 5_000)
        .unwrap();
    store
        .insert_messages(
            "alice",
            sent,
            &[sent_message(
                500,
                "unrelated-surfaced@example.com",
                &[],
                1_000,
            )],
        )
        .unwrap();
    store.surface_due_reminders(6_000).unwrap();

    let unrelated_surfaced_sql = capture_reminder_sql(&store, &make_batch(200));
    assert_eq!(
        unrelated_surfaced_sql.len(),
        4,
        "expected exactly 4 reminder SQL statements with unrelated surfaced follow-up, got {}: {unrelated_surfaced_sql:#?}",
        unrelated_surfaced_sql.len()
    );
}

#[test]
fn surface_due_reminders_skips_writer_when_none_due_and_uses_covering_index() {
    let (store, _dir, inbox) = setup();

    // Verify EXPLAIN QUERY PLAN for the read-first guard uses COVERING INDEX reminder_pending.
    {
        let connection = store.read();
        let mut stmt = connection
            .prepare(&format!(
                "EXPLAIN QUERY PLAN {}",
                crate::reminders::HAS_DUE_REMINDER_SQL
            ))
            .unwrap();
        let plan: Vec<String> = stmt
            .query_map([10_000_i64], |row| row.get::<_, String>(3))
            .unwrap()
            .collect::<rusqlite::Result<Vec<_>>>()
            .unwrap();
        assert!(
            plan.iter()
                .any(|line| line.contains("COVERING INDEX reminder_pending")),
            "expected COVERING INDEX reminder_pending in query plan, got: {plan:?}"
        );
        assert!(
            !plan.iter().any(|line| line.contains("SCAN reminder")),
            "read-first guard must not full-scan reminder, got: {plan:?}"
        );
    }

    // With no reminders at all, neither surface_due_reminders nor surface_due_reminders_with_details
    // should open a write transaction.
    let writes_before = store.write_transaction_count();
    let (surfaced, mailboxes) = store.surface_due_reminders(10_000).unwrap();
    assert!(surfaced.is_empty());
    assert!(mailboxes.is_empty());
    assert_eq!(
        store.write_transaction_count(),
        writes_before,
        "surface_due_reminders with no reminders must not acquire a write transaction"
    );

    let (details, snoozes, mailboxes) = store.surface_due_reminders_with_details(10_000).unwrap();
    assert!(details.is_empty());
    assert!(snoozes.is_empty());
    assert!(mailboxes.is_empty());
    assert_eq!(
        store.write_transaction_count(),
        writes_before,
        "surface_due_reminders_with_details with no reminders must not acquire a write transaction"
    );

    // Schedule a future reminder (not yet due at t=10_000).
    let target = thread_with(&store, "Subject 3");
    store.set_reminder(target.latest.id, 20_000).unwrap();

    let writes_after_set = store.write_transaction_count();
    let (surfaced, mailboxes) = store.surface_due_reminders(10_000).unwrap();
    assert!(surfaced.is_empty());
    assert!(mailboxes.is_empty());
    assert_eq!(
        store.write_transaction_count(),
        writes_after_set,
        "surface_due_reminders with only future reminders must not acquire a write transaction"
    );

    let (details, snoozes, mailboxes) = store.surface_due_reminders_with_details(10_000).unwrap();
    assert!(details.is_empty());
    assert!(snoozes.is_empty());
    assert!(mailboxes.is_empty());
    assert_eq!(
        store.write_transaction_count(),
        writes_after_set,
        "surface_due_reminders_with_details with only future reminders must not acquire a write transaction"
    );

    // Once due at t=20_000, a single write transaction surfaces the reminder.
    let (due, snooze_ids, changed) = store.surface_due_reminders_with_details(20_000).unwrap();
    assert_eq!(due.len(), 1);
    assert_eq!(due[0].email_id, target.latest.id);
    assert_eq!(snooze_ids, vec![target.latest.id]);
    assert!(changed.contains(&inbox));
    assert_eq!(
        store.write_transaction_count(),
        writes_after_set + 1,
        "due reminder should enter exactly one write transaction"
    );

    // While the surfaced reminder is still unnotified, surface_due_reminders_with_details
    // returns it via the read-only fast path without incrementing write_transaction_count.
    let writes_after_surface = store.write_transaction_count();
    let (retry_due, retry_snoozes, retry_changed) =
        store.surface_due_reminders_with_details(21_000).unwrap();
    assert_eq!(retry_due.len(), 1);
    assert_eq!(retry_due[0].email_id, target.latest.id);
    assert!(retry_snoozes.is_empty());
    assert!(retry_changed.is_empty());
    assert_eq!(
        store.write_transaction_count(),
        writes_after_surface,
        "unnotified retry must stay on the read-only fast path"
    );

    // surface_due_reminders also stays on the read-only fast path.
    let (surfaced, mailboxes) = store.surface_due_reminders(21_000).unwrap();
    assert!(surfaced.is_empty());
    assert!(mailboxes.is_empty());
    assert_eq!(store.write_transaction_count(), writes_after_surface);

    // After acknowledgment, surface_due_reminders_with_details returns empty without a write tx.
    store
        .acknowledge_reminder_notifications(&[target.latest.id], 22_000)
        .unwrap();
    let writes_after_ack = store.write_transaction_count();
    let (empty, snoozes, changed) = store.surface_due_reminders_with_details(23_000).unwrap();
    assert!(empty.is_empty());
    assert!(snoozes.is_empty());
    assert!(changed.is_empty());
    assert_eq!(store.write_transaction_count(), writes_after_ack);
}

#[test]
fn surface_due_reminders_does_not_block_behind_writer_lock_when_none_due() {
    use std::sync::{Arc, Barrier};
    use std::time::{Duration, Instant};

    let (store, _dir, _inbox) = setup();
    let target = thread_with(&store, "Subject 3");
    store.set_reminder(target.latest.id, 50_000).unwrap();
    let store = Arc::new(store);

    let hold_duration = Duration::from_millis(150);
    let barrier = Arc::new(Barrier::new(2));
    let store_for_holder = Arc::clone(&store);
    let barrier_for_holder = Arc::clone(&barrier);
    let holder = std::thread::spawn(move || {
        store_for_holder.with_writer_lock(|| {
            barrier_for_holder.wait();
            std::thread::sleep(hold_duration);
        });
    });

    barrier.wait();
    let writes_before = store.write_transaction_count();
    let started = Instant::now();
    let (surfaced, mailboxes) = store.surface_due_reminders(10_000).unwrap();
    let plain_elapsed = started.elapsed();

    let details_started = Instant::now();
    let (details, snoozes, detail_mailboxes) =
        store.surface_due_reminders_with_details(10_000).unwrap();
    let details_elapsed = details_started.elapsed();
    holder.join().unwrap();

    assert!(surfaced.is_empty());
    assert!(mailboxes.is_empty());
    assert!(details.is_empty());
    assert!(snoozes.is_empty());
    assert!(detail_mailboxes.is_empty());
    assert_eq!(store.write_transaction_count(), writes_before);

    eprintln!(
        "[bench] surface_due_reminders under 150ms Store::writer hold: plain={plain_elapsed:?}, with_details={details_elapsed:?}"
    );
    assert!(
        plain_elapsed < Duration::from_millis(50),
        "surface_due_reminders blocked behind writer lock: {plain_elapsed:?}"
    );
    assert!(
        details_elapsed < Duration::from_millis(50),
        "surface_due_reminders_with_details blocked behind writer lock: {details_elapsed:?}"
    );
}

#[test]
fn pending_reminder_count_counts_only_unsurfaced_reminders_and_matches_pending_reminders() {
    let (store, _directory, _) = setup();

    assert_eq!(store.pending_reminder_count().unwrap(), 0);
    assert_eq!(
        store.pending_reminder_count().unwrap() as usize,
        store.pending_reminders().unwrap().len()
    );

    let first = thread_with(&store, "Subject 2");
    let second = thread_with(&store, "Subject 3");
    let third = thread_with(&store, "Subject 4");

    store.set_reminder(first.latest.id, 7_000).unwrap();
    store.set_reminder(second.latest.id, 12_000).unwrap();
    store.set_reminder(third.latest.id, 20_000).unwrap();

    assert_eq!(store.pending_reminder_count().unwrap(), 3);
    assert_eq!(
        store.pending_reminder_count().unwrap() as usize,
        store.pending_reminders().unwrap().len()
    );

    // Surface the first reminder (at 7_000); only the remaining two stay unsurfaced.
    let (surfaced, _) = store.surface_due_reminders(8_000).unwrap();
    assert_eq!(surfaced, vec![first.latest.id]);
    assert_eq!(store.pending_reminder_count().unwrap(), 2);
    assert_eq!(
        store.pending_reminder_count().unwrap() as usize,
        store.pending_reminders().unwrap().len()
    );

    // Clearing the second reminder drops the count to 1.
    store.clear_thread_reminders(second.thread_id).unwrap();
    assert_eq!(store.pending_reminder_count().unwrap(), 1);
    assert_eq!(
        store.pending_reminder_count().unwrap() as usize,
        store.pending_reminders().unwrap().len()
    );

    // Surfacing the final reminder drops the count back to 0.
    let (surfaced, _) = store.surface_due_reminders(25_000).unwrap();
    assert_eq!(surfaced, vec![third.latest.id]);
    assert_eq!(store.pending_reminder_count().unwrap(), 0);
    assert!(store.pending_reminders().unwrap().is_empty());
}
