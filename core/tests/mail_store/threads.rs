use mail_model::{
    Address, FetchedMessage, Flags, Keyword, MailboxRole, ParsedHeaders, RemoteMailbox,
    RenderedBody, ThreadFilter,
};

use super::*;
use crate::test_support;

fn message(
    uid: u32,
    message_id: &str,
    references: &[&str],
    received_at: i64,
    seen: bool,
) -> FetchedMessage {
    FetchedMessage {
        uid,
        flags: Flags {
            seen,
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

fn setup() -> (Store, std::path::PathBuf, i64, i64) {
    let (store, directory) = test_support::store();
    store
        .insert_account(&test_support::account("alice"))
        .unwrap();
    let mailbox = |name: &str, role| RemoteMailbox {
        remote_name: name.into(),
        name: name.into(),
        depth: 0,
        role: Some(role),
        selectable: true,
    };
    store
        .replace_mailboxes(
            "alice",
            &[
                mailbox("INBOX", MailboxRole::Inbox),
                mailbox("Trash", MailboxRole::Trash),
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
    (store, directory, inbox, trash)
}

#[test]
fn replies_are_grouped_in_one_thread_and_pages_follow_the_cursor() {
    let (store, _directory, inbox, _) = setup();
    store
        .insert_messages(
            "alice",
            inbox,
            &[
                message(1, "root@x", &[], 1_000, true),
                message(2, "reply@x", &["root@x"], 3_000, false),
                message(3, "other@x", &[], 2_000, false),
            ],
        )
        .unwrap();

    let first_page = store
        .list_threads(
            ThreadScope::Unified,
            &ThreadFilter::default(),
            None,
            None,
            1,
        )
        .unwrap();
    assert_eq!(first_page.threads.len(), 1);
    assert_eq!(first_page.threads[0].message_count, 2);
    assert_eq!(first_page.threads[0].unread_count, 1);
    assert_eq!(
        first_page.threads[0].latest.preview.as_deref(),
        Some("preview of reply@x")
    );

    let second_page = store
        .list_threads(
            ThreadScope::Unified,
            &ThreadFilter::default(),
            None,
            first_page.next_cursor.as_deref(),
            1,
        )
        .unwrap();
    assert_eq!(
        second_page.threads[0].latest.subject.as_deref(),
        Some("Subject 3")
    );
    let third_page = store
        .list_threads(
            ThreadScope::Unified,
            &ThreadFilter::default(),
            None,
            second_page.next_cursor.as_deref(),
            1,
        )
        .unwrap();
    assert!(third_page.threads.is_empty());
}

#[test]
fn thread_emails_carry_the_reply_to_addresses() {
    let (store, _directory, inbox, _) = setup();
    let mut form = message(1, "form@x", &[], 1_000, false);
    form.headers.reply_to = vec![Address {
        name: Some("Visitor".into()),
        email: "visitor@example.org".into(),
    }];
    store
        .insert_messages(
            "alice",
            inbox,
            &[form, message(2, "plain@x", &[], 2_000, false)],
        )
        .unwrap();

    let threads = store
        .list_threads(
            ThreadScope::Mailbox(inbox),
            &ThreadFilter::default(),
            None,
            None,
            10,
        )
        .unwrap()
        .threads;
    assert!(threads[0].latest.reply_to.is_empty());
    let emails = store.thread_emails(threads[1].thread_id, None).unwrap();
    assert_eq!(
        emails[0].reply_to,
        vec![Address {
            name: Some("Visitor".into()),
            email: "visitor@example.org".into(),
        }]
    );
}

#[test]
fn keywords_and_moves_update_thread_aggregates_and_counts() {
    let (store, _directory, inbox, trash) = setup();
    store
        .insert_messages("alice", inbox, &[message(1, "a@x", &[], 1_000, false)])
        .unwrap();
    store.set_mailbox_counts(inbox, 1, 1).unwrap();
    let thread = store
        .list_threads(ThreadScope::Mailbox(inbox), &unread_only(), None, None, 10)
        .unwrap()
        .threads[0]
        .clone();

    store
        .set_keywords(&[thread.latest.id], &[Keyword::Seen], &[])
        .unwrap();
    assert!(
        store
            .list_threads(ThreadScope::Mailbox(inbox), &unread_only(), None, None, 10)
            .unwrap()
            .threads
            .is_empty()
    );
    assert_eq!(store.mailbox(inbox).unwrap().unread_count, 0);

    let sources = store
        .move_emails(&[thread.latest.id], inbox, Some(trash))
        .unwrap();
    assert_eq!(sources[0].uid, Some(1));
    assert!(
        store
            .list_threads(
                ThreadScope::Unified,
                &ThreadFilter::default(),
                None,
                None,
                10
            )
            .unwrap()
            .threads
            .is_empty()
    );
    assert_eq!(
        store
            .list_threads(
                ThreadScope::Mailbox(trash),
                &ThreadFilter::default(),
                None,
                None,
                10
            )
            .unwrap()
            .threads
            .len(),
        1
    );
    assert!(
        store
            .thread_emails(thread.thread_id, None)
            .unwrap()
            .is_empty()
    );
    assert_eq!(
        store
            .thread_emails(thread.thread_id, Some(trash))
            .unwrap()
            .len(),
        1
    );
}

#[test]
fn flags_are_tracked_independently_per_mailbox() {
    let (store, _directory, inbox, trash) = setup();
    store
        .insert_messages("alice", inbox, &[message(1, "self@x", &[], 1_000, false)])
        .unwrap();
    store
        .insert_messages("alice", trash, &[message(9, "self@x", &[], 1_000, true)])
        .unwrap();
    store.update_flags(inbox, &[(1, Flags::default())]).unwrap();
    let unread = |store: &Store, mb: i64| {
        store
            .list_threads(
                ThreadScope::Mailbox(mb),
                &ThreadFilter::default(),
                None,
                None,
                1,
            )
            .unwrap()
            .threads[0]
            .unread_count
    };
    assert_eq!(unread(&store, inbox), 1);
    assert_eq!(unread(&store, trash), 0);
    assert_eq!(store.local_unread_count(inbox).unwrap(), 1);
    assert_eq!(store.local_unread_count(trash).unwrap(), 0);
    let thread_id = store
        .list_threads(
            ThreadScope::Mailbox(inbox),
            &ThreadFilter::default(),
            None,
            None,
            1,
        )
        .unwrap()
        .threads[0]
        .thread_id;
    assert!(!store.thread_emails(thread_id, Some(inbox)).unwrap()[0].is_seen);
    assert!(store.thread_emails(thread_id, Some(trash)).unwrap()[0].is_seen);
}

#[test]
fn older_duplicate_uid_in_same_mailbox_keeps_newer_uid_and_flags() {
    let (store, _directory, inbox, _) = setup();
    let mut newer = message(200, "sender@x", &[], 2_000, true);
    newer.headers.message_id = Some("dup-id@x".into());
    store.insert_messages("alice", inbox, &[newer]).unwrap();
    assert_eq!(store.local_unread_count(inbox).unwrap(), 0);

    // Older duplicate copy arrives with unseen flag; newer UID 200 and seen=true must win
    // and rejected older UID is returned so sync can record it in ignored_uid.
    let mut older = message(100, "sender@x", &[], 1_000, false);
    older.headers.message_id = Some("dup-id@x".into());
    let rejected = store
        .insert_messages_tracking_duplicates("alice", inbox, &[older])
        .unwrap();
    assert_eq!(rejected, vec![100]);
    assert_eq!(store.local_uids(inbox).unwrap(), vec![200]);
    assert_eq!(store.local_unread_count(inbox).unwrap(), 0);

    // Persisting rejected duplicate UID prevents re-fetching it until canonical copy is removed.
    store.ignore_uids(inbox, &rejected, "duplicate").unwrap();
    assert_eq!(store.ignored_uids(inbox).unwrap(), vec![100]);

    // Updating total_count alone must preserve both reconciled unread_count and remote_unfetched_unread.
    store.set_mailbox_sync_counts(inbox, 10, 0, 3).unwrap();
    assert!(store.set_mailbox_total_count(inbox, 11).unwrap());
    let mb = store.mailbox(inbox).unwrap();
    assert_eq!(mb.total_count, 11);
    assert_eq!(mb.unread_count, 0);
    assert_eq!(mb.remote_unfetched_unread, 3);

    // Deleting canonical UID 200 clears duplicate ignores so UID 100 can be re-evaluated.
    store.remove_uids(inbox, &[200]).unwrap();
    assert!(store.ignored_uids(inbox).unwrap().is_empty());

    // Re-inserting UID 100 now succeeds and reflects its unseen flag.
    let mut restored = message(100, "sender@x", &[], 1_000, false);
    restored.headers.message_id = Some("dup-id@x".into());
    assert!(
        store
            .insert_messages_tracking_duplicates("alice", inbox, &[restored])
            .unwrap()
            .is_empty()
    );
    assert_eq!(store.local_uids(inbox).unwrap(), vec![100]);
    assert_eq!(store.local_unread_count(inbox).unwrap(), 1);

    // Newer duplicate UID with unseen flag replaces UID and updates flags.
    let mut newest = message(300, "sender@x", &[], 3_000, true);
    newest.headers.message_id = Some("dup-id@x".into());
    assert!(
        store
            .insert_messages_tracking_duplicates("alice", inbox, &[newest])
            .unwrap()
            .is_empty()
    );
    assert_eq!(store.local_uids(inbox).unwrap(), vec![300]);
    assert_eq!(store.local_unread_count(inbox).unwrap(), 0);
}

#[test]
fn removed_uids_delete_orphan_emails_and_search_finds_the_rest() {
    let (store, _directory, inbox, _) = setup();
    store
        .insert_messages(
            "alice",
            inbox,
            &[
                message(1, "a@x", &[], 1_000, false),
                message(2, "b@x", &[], 2_000, false),
            ],
        )
        .unwrap();
    store.remove_uids(inbox, &[1]).unwrap();
    assert_eq!(store.local_uids(inbox).unwrap(), vec![2]);
    assert_eq!(store.search("subj", 10, &[]).unwrap().len(), 1);
    assert_eq!(store.search("b@x", 10, &[]).unwrap().len(), 1);
}

#[test]
fn search_keeps_to_the_mailboxes_asked_and_says_where_each_hit_is() {
    let (store, _directory, inbox, trash) = setup();
    store
        .insert_messages("alice", inbox, &[message(1, "a@x", &[], 1_000, false)])
        .unwrap();
    store
        .insert_messages("alice", trash, &[message(2, "b@x", &[], 2_000, false)])
        .unwrap();

    let everywhere = store.search("subj", 10, &[]).unwrap();
    assert_eq!(everywhere.len(), 2);
    assert_eq!(everywhere[0].mailbox_id, trash);

    let in_inbox = store.search("subj", 10, &[inbox]).unwrap();
    assert_eq!(in_inbox.len(), 1);
    assert_eq!(in_inbox[0].mailbox_id, inbox);
}

#[test]
fn search_finds_words_inside_text_written_without_spaces() {
    let (store, _directory, inbox, _) = setup();
    let with = |uid: u32, subject: &str, name: &str, preview: &str| {
        let mut message = message(uid, &format!("{uid}@x"), &[], uid as i64 * 1_000, false);
        message.headers.subject = Some(subject.into());
        message.headers.from[0].name = Some(name.into());
        message.headers.preview = Some(preview.into());
        message
    };
    store
        .insert_messages(
            "alice",
            inbox,
            &[
                with(1, "会議のお知らせ", "山田太郎", "明日は10時です"),
                with(2, "你好，世界。会议通知", "王伟", "ＰＤＦ資料を送ります"),
                with(3, "다음 회의를 시작합니다", "김민수", "안녕하세요"),
                with(4, "สวัสดีชาวโลก", "Somchai", "Résumé du projet"),
            ],
        )
        .unwrap();
    let found = |query: &str| -> Vec<u32> {
        let mut uids: Vec<u32> = store
            .search(query, 10, &[])
            .unwrap()
            .iter()
            .map(|hit| hit.email.received_at as u32 / 1_000)
            .collect();
        uids.sort_unstable();
        uids
    };
    assert_eq!(found("お知らせ"), [1]);
    assert_eq!(found("会議"), [1]);
    assert_eq!(found("太郎"), [1]);
    assert_eq!(found("10時"), [1]);
    assert_eq!(found("知会"), [0u32; 0]);
    assert_eq!(found("会议通知"), [2]);
    assert_eq!(found("世界"), [2]);
    assert_eq!(found("pdf"), [2]);
    assert_eq!(found("資料"), [2]);
    assert_eq!(found("의를"), [3]);
    assert_eq!(found("회의"), [3]);
    assert_eq!(found("ชาวโลก"), [4]);
    assert_eq!(found("โลก"), [4]);
    assert_eq!(found("resu proj"), [4]);
    assert_eq!(found("bob@ex"), [1, 2, 3, 4]);

    let id = store.search("お知らせ", 1, &[]).unwrap()[0].email.id;
    store
        .save_body(
            id,
            &RenderedBody {
                html: None,
                text: "年末年始の営業日についてご案内します".into(),
                bcc: Vec::new(),
                has_remote_content: false,
                attachments: Vec::new(),
                unsubscribe: None,
                calendar: None,
                sender_auth: None,
            },
        )
        .unwrap();
    assert_eq!(found("営業日"), [1]);
    assert_eq!(found("お知らせ"), [1]);
}

fn unread_only() -> ThreadFilter {
    ThreadFilter {
        unread: true,
        ..ThreadFilter::default()
    }
}

fn address(email: &str) -> Address {
    Address {
        name: None,
        email: email.into(),
    }
}

fn subjects(store: &Store, scope: ThreadScope, filter: &ThreadFilter) -> Vec<String> {
    store
        .list_threads(scope, filter, None, None, 10)
        .unwrap()
        .threads
        .into_iter()
        .map(|thread| thread.latest.subject.unwrap())
        .collect()
}

#[test]
fn filter_combines_include_criteria_with_or() {
    let (store, _directory, inbox, _) = setup();
    let mut flagged = message(2, "b@x", &[], 2_000, true);
    flagged.flags.flagged = true;
    store
        .insert_messages(
            "alice",
            inbox,
            &[
                message(1, "a@x", &[], 3_000, false),
                flagged,
                message(3, "c@x", &[], 1_000, true),
            ],
        )
        .unwrap();
    let scope = ThreadScope::Mailbox(inbox);

    let unread_or_flagged = ThreadFilter {
        unread: true,
        flagged: true,
        ..ThreadFilter::default()
    };
    assert_eq!(
        subjects(&store, scope, &unread_or_flagged),
        ["Subject 1", "Subject 2"]
    );
    let unread = ThreadFilter {
        unread: true,
        ..ThreadFilter::default()
    };
    assert_eq!(subjects(&store, scope, &unread), ["Subject 1"]);
    assert_eq!(subjects(&store, scope, &ThreadFilter::default()).len(), 3);
}

#[test]
fn filter_ands_sections() {
    let (store, _directory, inbox, _) = setup();
    let mut with_attachment = message(1, "a@x", &[], 2_000, false);
    with_attachment.headers.has_attachment = true;
    store
        .insert_messages(
            "alice",
            inbox,
            &[with_attachment, message(2, "b@x", &[], 1_000, false)],
        )
        .unwrap();

    let filter = ThreadFilter {
        unread: true,
        with_attachment: true,
        ..ThreadFilter::default()
    };
    assert_eq!(
        subjects(&store, ThreadScope::Mailbox(inbox), &filter),
        ["Subject 1"]
    );
}

#[test]
fn to_me_and_cc_me_match_the_account_address_case_insensitively() {
    let (store, _directory, inbox, _) = setup();
    let mut to_me = message(1, "a@x", &[], 3_000, true);
    to_me.headers.to = vec![address("Alice@Example.com")];
    let mut cc_me = message(2, "b@x", &[], 2_000, true);
    cc_me.headers.to = vec![address("team@example.com")];
    cc_me.headers.cc = vec![address("alice@example.com")];
    let mut other = message(3, "c@x", &[], 1_000, true);
    other.headers.to = vec![address("team@example.com")];
    store
        .insert_messages("alice", inbox, &[to_me, cc_me, other])
        .unwrap();
    let scope = ThreadScope::Mailbox(inbox);

    let to = ThreadFilter {
        to_me: true,
        ..ThreadFilter::default()
    };
    assert_eq!(subjects(&store, scope, &to), ["Subject 1"]);
    let cc = ThreadFilter {
        cc_me: true,
        ..ThreadFilter::default()
    };
    assert_eq!(subjects(&store, scope, &cc), ["Subject 2"]);
    let either = ThreadFilter {
        to_me: true,
        cc_me: true,
        ..ThreadFilter::default()
    };
    assert_eq!(subjects(&store, scope, &either), ["Subject 1", "Subject 2"]);
}

#[test]
fn to_me_and_cc_me_threaded_query_plan_drives_subquery_from_email_by_thread() {
    let (store, _directory, inbox, _) = setup();
    seed_large_inbox(&store, inbox, 1_000, 50);

    let to_me = ThreadFilter {
        to_me: true,
        ..ThreadFilter::default()
    };
    let cc_me = ThreadFilter {
        cc_me: true,
        ..ThreadFilter::default()
    };

    let cases = [
        ("unified to_me", ThreadScope::Unified, &to_me),
        ("mailbox to_me", ThreadScope::Mailbox(inbox), &to_me),
        ("unified cc_me", ThreadScope::Unified, &cc_me),
        ("mailbox cc_me", ThreadScope::Mailbox(inbox), &cc_me),
    ];

    for (label, scope, filter) in cases {
        let plan = explain_query_plan(&store, scope, filter, None, None, 50);
        let joined = plan.join("\n");
        let email_pos = joined.find("email_by_thread").unwrap_or_else(|| {
            panic!("{label} should drive correlated subquery from email_by_thread:\n{joined}")
        });
        let mailbox_pos = joined.find("email_mailbox_by_email").unwrap_or_else(|| {
            panic!("{label} should probe email_mailbox via email_mailbox_by_email:\n{joined}")
        });
        assert!(
            email_pos < mailbox_pos,
            "{label} should probe email_by_thread before email_mailbox_by_email:\n{joined}"
        );
        assert!(
            !joined.contains("email_mailbox_by_uid"),
            "{label} must not scan email_mailbox_by_uid:\n{joined}"
        );
    }
}

#[test]
fn since_keeps_threads_received_from_then() {
    let (store, _directory, inbox, _) = setup();
    store
        .insert_messages(
            "alice",
            inbox,
            &[
                message(1, "a@x", &[], 1_000, true),
                message(2, "b@x", &[], 3_000, true),
            ],
        )
        .unwrap();

    let filter = ThreadFilter {
        since: Some(2_000),
        ..ThreadFilter::default()
    };
    assert_eq!(
        subjects(&store, ThreadScope::Mailbox(inbox), &filter),
        ["Subject 2"]
    );
}

#[test]
fn account_ids_limit_the_unified_list() {
    let (store, _directory, inbox, _) = setup();
    store.insert_account(&test_support::account("bob")).unwrap();
    store
        .replace_mailboxes(
            "bob",
            &[RemoteMailbox {
                remote_name: "INBOX".into(),
                name: "INBOX".into(),
                depth: 0,
                role: Some(MailboxRole::Inbox),
                selectable: true,
            }],
        )
        .unwrap();
    let bob_inbox = store
        .mailbox_by_role("bob", MailboxRole::Inbox)
        .unwrap()
        .unwrap()
        .id;
    store
        .insert_messages("alice", inbox, &[message(1, "a@x", &[], 2_000, true)])
        .unwrap();
    store
        .insert_messages("bob", bob_inbox, &[message(2, "b@x", &[], 1_000, true)])
        .unwrap();

    let alice_only = ThreadFilter {
        account_ids: vec!["alice".into()],
        ..ThreadFilter::default()
    };
    assert_eq!(
        subjects(&store, ThreadScope::Unified, &alice_only),
        ["Subject 1"]
    );
    assert_eq!(
        subjects(&store, ThreadScope::Unified, &ThreadFilter::default()).len(),
        2
    );
}

#[test]
fn kept_threads_bypass_criteria_but_not_category() {
    let (store, _directory, inbox, _) = setup();
    store
        .insert_messages(
            "alice",
            inbox,
            &[
                message(1, "a@x", &[], 2_000, true),
                message(2, "b@x", &[], 1_000, true),
            ],
        )
        .unwrap();
    let scope = ThreadScope::Mailbox(inbox);
    let read = store
        .list_threads(scope, &ThreadFilter::default(), None, None, 10)
        .unwrap()
        .threads[1]
        .thread_id;

    let filter = ThreadFilter {
        unread: true,
        keep_thread_ids: vec![read],
        ..ThreadFilter::default()
    };
    assert_eq!(subjects(&store, scope, &filter), ["Subject 2"]);
    assert!(
        store
            .list_threads(scope, &filter, Some(Category::Updates), None, 10)
            .unwrap()
            .threads
            .is_empty()
    );
}

#[test]
fn kept_threads_page_in_date_order() {
    let (store, _directory, inbox, _) = setup();
    store
        .insert_messages(
            "alice",
            inbox,
            &[
                message(1, "a@x", &[], 3_000, false),
                message(2, "b@x", &[], 2_000, true),
                message(3, "c@x", &[], 1_000, false),
            ],
        )
        .unwrap();
    let scope = ThreadScope::Mailbox(inbox);
    let read = store
        .list_threads(scope, &ThreadFilter::default(), None, None, 10)
        .unwrap()
        .threads[1]
        .thread_id;
    let filter = ThreadFilter {
        unread: true,
        keep_thread_ids: vec![read],
        ..ThreadFilter::default()
    };

    let mut seen = Vec::new();
    let mut cursor = None;
    loop {
        let page = store
            .list_threads(scope, &filter, None, cursor.as_deref(), 1)
            .unwrap();
        seen.extend(
            page.threads
                .into_iter()
                .map(|thread| thread.latest.subject.unwrap()),
        );
        match page.next_cursor {
            Some(next) => cursor = Some(next),
            None => break,
        }
    }
    assert_eq!(seen, ["Subject 1", "Subject 2", "Subject 3"]);
}

#[test]
fn thread_attachment_previews_include_email_id_index_and_size() {
    let (store, _directory, inbox, _) = setup();
    store
        .insert_messages("alice", inbox, &[message(1, "a@x", &[], 1_000, false)])
        .unwrap();
    let scope = ThreadScope::Mailbox(inbox);
    let email_id = store
        .list_threads(scope, &ThreadFilter::default(), None, None, 10)
        .unwrap()
        .threads[0]
        .latest
        .id;
    store
        .save_body(
            email_id,
            &RenderedBody {
                html: None,
                text: "See attached".into(),
                bcc: Vec::new(),
                has_remote_content: false,
                attachments: vec![
                    mail_model::Attachment {
                        index: 0,
                        filename: "report.pdf".into(),
                        mime_type: "application/pdf".into(),
                        size: 2048,
                    },
                    mail_model::Attachment {
                        index: 2,
                        filename: "notes.txt".into(),
                        mime_type: "text/plain".into(),
                        size: 128,
                    },
                ],
                unsubscribe: None,
                calendar: None,
                sender_auth: None,
            },
        )
        .unwrap();

    let thread = &store
        .list_threads(scope, &ThreadFilter::default(), None, None, 10)
        .unwrap()
        .threads[0];
    assert_eq!(thread.attachments.len(), 2);
    assert_eq!(thread.attachments[0].email_id, email_id);
    assert_eq!(thread.attachments[0].index, 0);
    assert_eq!(thread.attachments[0].filename, "report.pdf");
    assert_eq!(thread.attachments[0].mime_type, "application/pdf");
    assert_eq!(thread.attachments[0].size, 2048);
    assert_eq!(thread.attachments[1].email_id, email_id);
    assert_eq!(thread.attachments[1].index, 2);
    assert_eq!(thread.attachments[1].filename, "notes.txt");
    assert_eq!(thread.attachments[1].size, 128);
}

fn automated_message(
    uid: u32,
    message_id: &str,
    sender: (&str, &str),
    subject: &str,
    received_at: i64,
    list_id: Option<&str>,
    seen: bool,
) -> FetchedMessage {
    let (sender_name, sender_email) = sender;
    FetchedMessage {
        uid,
        flags: Flags {
            seen,
            ..Flags::default()
        },
        internal_date: Some(received_at),
        size: 100,
        headers: ParsedHeaders {
            message_id: Some(message_id.into()),
            subject: Some(subject.into()),
            from: vec![Address {
                name: Some(sender_name.into()),
                email: sender_email.into(),
            }],
            preview: Some(format!("Details for {subject}")),
            signals: SendingSignals {
                automated: true,
                bulk: list_id.is_some(),
                ..SendingSignals::default()
            },
            list_id: list_id.map(str::to_owned),
            ..ParsedHeaders::default()
        },
    }
}

#[test]
fn burst_of_seven_automated_threads_collapses_while_preserving_rfc_threads_and_bypass_rules() {
    let (store, _directory, inbox, _) = setup();
    let base_ts: i64 = 1_765_850_000_000;
    let mut batch = Vec::new();
    // 7 distinct automated RFC threads within 12 minutes
    for i in 0..7u32 {
        batch.push(automated_message(
            10 + i,
            &format!("ci-{i}@builds.example.org"),
            ("Build Pipeline", "notifications@builds.example.org"),
            &format!("Release check #{i} passed"),
            base_ts + (i as i64) * 2 * 60_000,
            Some("Build Pipeline <builds.lists.example.org>"),
            i == 0, // 1 read, 6 unread
        ));
    }
    // 1 human Primary thread in the middle of the burst
    batch.push(message(
        50,
        "human@example.com",
        &[],
        base_ts + 5 * 60_000,
        false,
    ));
    // 1 OTP / verification code email from the same automated sender
    batch.push(automated_message(
        51,
        "otp@builds.example.org",
        ("Build Pipeline", "notifications@builds.example.org"),
        "Your verification code is 482910",
        base_ts + 6 * 60_000,
        Some("Build Pipeline <builds.lists.example.org>"),
        false,
    ));
    // 1 starred thread from the same stream
    let mut starred = automated_message(
        52,
        "starred@builds.example.org",
        ("Build Pipeline", "notifications@builds.example.org"),
        "Release check starred",
        base_ts + 7 * 60_000,
        Some("Build Pipeline <builds.lists.example.org>"),
        false,
    );
    starred.flags.flagged = true;
    batch.push(starred);
    // 1 user-replied thread from the same stream
    let mut answered = automated_message(
        53,
        "answered@builds.example.org",
        ("Build Pipeline", "notifications@builds.example.org"),
        "Release check answered",
        base_ts + 8 * 60_000,
        Some("Build Pipeline <builds.lists.example.org>"),
        false,
    );
    answered.flags.answered = true;
    batch.push(answered);

    store.insert_messages("alice", inbox, &batch).unwrap();

    // Underlying mailbox_thread rows remain strictly 1:1 with RFC thread_id (11 distinct threads)
    let raw_page = store
        .list_threads(
            ThreadScope::Unified,
            &ThreadFilter::default(),
            None,
            None,
            50,
        )
        .unwrap();
    assert_eq!(raw_page.threads.len(), 11);

    // Virtual projection collapses the 7 eligible burst threads into 1 BurstBundle + 4 SingleThreads
    let page = store
        .list_inbox_items(
            ThreadScope::Unified,
            &ThreadFilter::default(),
            None,
            None,
            50,
            &BurstBundleConfig::default(),
        )
        .unwrap();
    assert_eq!(page.raw_thread_count, 11);
    assert_eq!(page.items.len(), 5);

    let bundles: Vec<_> = page
        .items
        .iter()
        .filter_map(|item| match item {
            InboxListItem::BurstBundle {
                bundle_id,
                stream_key,
                stream_label,
                unread_count,
                total_count,
                threads,
                ..
            } => Some((
                bundle_id,
                stream_key,
                stream_label,
                *unread_count,
                *total_count,
                threads.len(),
            )),
            _ => None,
        })
        .collect();
    assert_eq!(bundles.len(), 1);
    let (bundle_id, stream_key, stream_label, unread_count, total_count, thread_len) = bundles[0];
    assert_eq!(stream_key, "list:builds.lists.example.org");
    assert_eq!(stream_label, "Builds");
    assert_eq!(total_count, 7);
    assert_eq!(thread_len, 7);
    assert_eq!(unread_count, 6);

    // Unbundling by bundle_id expands back to all 11 individual threads
    let unbundled_page = store
        .list_inbox_items(
            ThreadScope::Unified,
            &ThreadFilter::default(),
            None,
            None,
            50,
            &BurstBundleConfig {
                unbundled_bundle_ids: vec![bundle_id.clone()],
                ..BurstBundleConfig::default()
            },
        )
        .unwrap();
    assert_eq!(unbundled_page.raw_thread_count, 11);
    assert_eq!(unbundled_page.items.len(), 11);
    assert!(
        unbundled_page
            .items
            .iter()
            .all(|item| matches!(item, InboxListItem::SingleThread { .. }))
    );

    // Setting stream cadence to Instant also bypasses bundling for that StreamKey
    let instant_page = store
        .list_inbox_items(
            ThreadScope::Unified,
            &ThreadFilter::default(),
            None,
            None,
            50,
            &BurstBundleConfig {
                instant_stream_rules: vec![mail_model::InstantStreamRule {
                    account_id: None,
                    stream_key: stream_key.clone(),
                }],
                ..BurstBundleConfig::default()
            },
        )
        .unwrap();
    assert_eq!(instant_page.items.len(), 11);
}

#[test]
fn burst_bundles_enforce_cross_account_isolation_and_window_bounds() {
    let (store, _directory, alice_inbox, _) = setup();
    store.insert_account(&test_support::account("bob")).unwrap();
    store
        .replace_mailboxes(
            "bob",
            &[RemoteMailbox {
                remote_name: "INBOX".into(),
                name: "INBOX".into(),
                depth: 0,
                role: Some(MailboxRole::Inbox),
                selectable: true,
            }],
        )
        .unwrap();
    let bob_inbox = store
        .mailbox_by_role("bob", MailboxRole::Inbox)
        .unwrap()
        .unwrap()
        .id;

    let base_ts: i64 = 1_765_860_000_000;
    // 2 messages in alice's inbox + 2 messages in bob's inbox with identical List-Id -> must NOT merge across accounts
    store
        .insert_messages(
            "alice",
            alice_inbox,
            &[
                automated_message(
                    1,
                    "a1@x",
                    ("Alerts", "alerts@ops.example"),
                    "CPU spike 1",
                    base_ts,
                    Some("<alerts.ops.example>"),
                    false,
                ),
                automated_message(
                    2,
                    "a2@x",
                    ("Alerts", "alerts@ops.example"),
                    "CPU spike 2",
                    base_ts + 60_000,
                    Some("<alerts.ops.example>"),
                    false,
                ),
                // 3rd message for alice arrives 45 minutes later -> outside 15 min window
                automated_message(
                    3,
                    "a3@x",
                    ("Alerts", "alerts@ops.example"),
                    "CPU spike 3",
                    base_ts + 45 * 60_000,
                    Some("<alerts.ops.example>"),
                    false,
                ),
            ],
        )
        .unwrap();
    store
        .insert_messages(
            "bob",
            bob_inbox,
            &[
                automated_message(
                    1,
                    "b1@x",
                    ("Alerts", "alerts@ops.example"),
                    "CPU spike 1",
                    base_ts + 30_000,
                    Some("<alerts.ops.example>"),
                    false,
                ),
                automated_message(
                    2,
                    "b2@x",
                    ("Alerts", "alerts@ops.example"),
                    "CPU spike 2",
                    base_ts + 90_000,
                    Some("<alerts.ops.example>"),
                    false,
                ),
            ],
        )
        .unwrap();

    let page = store
        .list_inbox_items(
            ThreadScope::Unified,
            &ThreadFilter::default(),
            None,
            None,
            50,
            &BurstBundleConfig {
                window_ms: 15 * 60 * 1000,
                min_threads: 3,
                ..BurstBundleConfig::default()
            },
        )
        .unwrap();
    assert_eq!(page.raw_thread_count, 5);
    assert_eq!(page.items.len(), 5);
    assert!(
        page.items
            .iter()
            .all(|item| matches!(item, InboxListItem::SingleThread { .. }))
    );
}

#[test]
fn burst_bundles_bypass_calendar_and_reminded_threads() {
    let (store, _directory, inbox, _) = setup();
    let base_ts: i64 = 1_765_870_000_000;
    store
        .insert_messages(
            "alice",
            inbox,
            &[
                automated_message(
                    1,
                    "c1@x",
                    ("Ops", "notify@ops.example"),
                    "Job 1",
                    base_ts,
                    Some("<ops.example>"),
                    false,
                ),
                automated_message(
                    2,
                    "c2@x",
                    ("Ops", "notify@ops.example"),
                    "Job 2",
                    base_ts + 60_000,
                    Some("<ops.example>"),
                    false,
                ),
                automated_message(
                    3,
                    "c3@x",
                    ("Ops", "notify@ops.example"),
                    "Job 3",
                    base_ts + 120_000,
                    Some("<ops.example>"),
                    false,
                ),
                automated_message(
                    4,
                    "c4@x",
                    ("Ops", "notify@ops.example"),
                    "Job 4",
                    base_ts + 180_000,
                    Some("<ops.example>"),
                    false,
                ),
            ],
        )
        .unwrap();

    let threads = store
        .list_threads(
            ThreadScope::Mailbox(inbox),
            &ThreadFilter::default(),
            None,
            None,
            10,
        )
        .unwrap()
        .threads;
    // Mark newest thread as having a calendar body, and second thread as reminded
    store
        .save_body(
            threads[0].latest.id,
            &RenderedBody {
                html: None,
                text: "Invite".into(),
                bcc: Vec::new(),
                has_remote_content: false,
                attachments: Vec::new(),
                unsubscribe: None,
                calendar: Some("BEGIN:VCALENDAR\nEND:VCALENDAR".into()),
                sender_auth: None,
            },
        )
        .unwrap();
    store
        .set_reminder(threads[1].latest.id, base_ts + 3_600_000)
        .unwrap();
    store.surface_due_reminders(base_ts + 3_600_000).unwrap();

    // Only 2 eligible threads remain (< min_threads = 3), so nothing collapses
    let page = store
        .list_inbox_items(
            ThreadScope::Mailbox(inbox),
            &ThreadFilter::default(),
            None,
            None,
            10,
            &BurstBundleConfig::default(),
        )
        .unwrap();
    assert_eq!(page.raw_thread_count, 4);
    assert_eq!(page.items.len(), 4);
    assert!(
        page.items
            .iter()
            .all(|item| matches!(item, InboxListItem::SingleThread { .. }))
    );
}

#[test]
fn burst_pagination_across_page_boundary_matches_single_window_query() {
    let (store, _directory, inbox, _) = setup();
    let base_ts: i64 = 1_765_880_000_000;
    let mut batch = Vec::new();

    // 48 newer Primary human threads (rows 1..=48 in DESC order)
    for i in 0..48u32 {
        batch.push(message(
            100 + i,
            &format!("head-{i}@example.com"),
            &[],
            base_ts + 2 * 3_600_000 + (i as i64) * 60_000,
            false,
        ));
    }

    // 2+1 automated burst cluster straddling the 50-thread page boundary:
    // rows 49 and 50 are inside page 1, row 51 is just past the limit=50 boundary.
    batch.push(automated_message(
        201,
        "burst-1@builds.example.org",
        ("Build Pipeline", "notifications@builds.example.org"),
        "Deploy check #1",
        base_ts + 10 * 60_000,
        Some("Build Pipeline <builds.lists.example.org>"),
        false,
    ));
    batch.push(automated_message(
        202,
        "burst-2@builds.example.org",
        ("Build Pipeline", "notifications@builds.example.org"),
        "Deploy check #2",
        base_ts + 8 * 60_000,
        Some("Build Pipeline <builds.lists.example.org>"),
        true,
    ));
    batch.push(automated_message(
        203,
        "burst-3@builds.example.org",
        ("Build Pipeline", "notifications@builds.example.org"),
        "Deploy check #3",
        base_ts + 6 * 60_000,
        Some("Build Pipeline <builds.lists.example.org>"),
        false,
    ));

    // 9 older Primary human threads well past window_ms (rows 52..=60 in DESC order)
    for i in 0..9u32 {
        batch.push(message(
            300 + i,
            &format!("tail-{i}@example.com"),
            &[],
            base_ts - 60 * 60_000 - (i as i64) * 60_000,
            false,
        ));
    }

    store.insert_messages("alice", inbox, &batch).unwrap();

    let config = BurstBundleConfig::default();
    let single_window = store
        .list_inbox_items(
            ThreadScope::Unified,
            &ThreadFilter::default(),
            None,
            None,
            100,
            &config,
        )
        .unwrap();

    let (page1, did_lookahead_1) = store
        .list_inbox_items_inner(
            ThreadScope::Unified,
            &ThreadFilter::default(),
            None,
            None,
            50,
            &config,
        )
        .unwrap();
    assert!(did_lookahead_1);
    assert_eq!(page1.raw_thread_count, 51);
    assert!(page1.next_cursor.is_some());

    let (page2, did_lookahead_2) = store
        .list_inbox_items_inner(
            ThreadScope::Unified,
            &ThreadFilter::default(),
            None,
            page1.next_cursor.as_deref(),
            50,
            &config,
        )
        .unwrap();
    assert!(!did_lookahead_2);
    assert_eq!(page2.raw_thread_count, 9);
    assert!(page2.next_cursor.is_none());

    let extract_bundles = |items: &[InboxListItem]| -> Vec<(String, String, u32, u32, Vec<i64>)> {
        items
            .iter()
            .filter_map(|item| match item {
                InboxListItem::BurstBundle {
                    bundle_id,
                    stream_key,
                    unread_count,
                    total_count,
                    threads,
                    ..
                } => Some((
                    bundle_id.clone(),
                    stream_key.clone(),
                    *unread_count,
                    *total_count,
                    threads.iter().map(|t| t.thread_id).collect(),
                )),
                InboxListItem::SingleThread { .. } => None,
            })
            .collect()
    };

    let mut paginated_items = page1.items;
    paginated_items.extend(page2.items);

    assert_eq!(paginated_items.len(), single_window.items.len());
    assert_eq!(
        extract_bundles(&paginated_items),
        extract_bundles(&single_window.items)
    );
    assert_eq!(extract_bundles(&paginated_items).len(), 1);
    assert_eq!(extract_bundles(&paginated_items)[0].3, 3);
}

#[test]
fn primary_category_pagination_skips_lookahead_and_returns_exact_limit() {
    let (store, _directory, inbox, _) = setup();
    let base_ts: i64 = 1_765_890_000_000;
    let batch: Vec<FetchedMessage> = (0..100u32)
        .map(|i| {
            message(
                1 + i,
                &format!("primary-{i}@example.com"),
                &[],
                base_ts + (i as i64) * 1_000,
                false,
            )
        })
        .collect();
    store.insert_messages("alice", inbox, &batch).unwrap();

    let config = BurstBundleConfig::default();
    let (page1, did_lookahead_1) = store
        .list_inbox_items_inner(
            ThreadScope::Unified,
            &ThreadFilter::default(),
            Some(Category::Primary),
            None,
            50,
            &config,
        )
        .unwrap();
    assert!(!did_lookahead_1);
    assert_eq!(page1.raw_thread_count, 50);
    assert_eq!(page1.items.len(), 50);
    assert!(page1.next_cursor.is_some());

    let (page2, did_lookahead_2) = store
        .list_inbox_items_inner(
            ThreadScope::Unified,
            &ThreadFilter::default(),
            Some(Category::Primary),
            page1.next_cursor.as_deref(),
            50,
            &config,
        )
        .unwrap();
    assert!(!did_lookahead_2);
    assert_eq!(page2.raw_thread_count, 50);
    assert_eq!(page2.items.len(), 50);
    // Exact limit+1 check: no older rows remain after the 100th thread
    assert!(page2.next_cursor.is_none());
}

#[test]
fn burst_bundles_bypass_multi_message_threads_with_older_answered_or_calendar_message() {
    let (store, _directory, inbox, _) = setup();
    let base_ts: i64 = 1_765_880_000_000;

    let reply_message =
        |uid: u32, message_id: &str, parent_id: &str, subject: &str, received_at: i64| {
            let mut msg = automated_message(
                uid,
                message_id,
                ("Ops", "notify@ops.example"),
                subject,
                received_at,
                Some("<ops.example>"),
                false,
            );
            msg.headers.references = vec![parent_id.to_owned()];
            msg
        };

    // 4 threads from the same automated stream within the burst window:
    // - Thread 1 (uid 1 + reply uid 11): older message uid 1 is marked answered; latest uid 11 is NOT answered.
    // - Thread 2 (uid 2 + reply uid 12): older message uid 2 has a calendar body; latest uid 12 has NO calendar body.
    // - Thread 3 (uid 3) and Thread 4 (uid 4): plain automated threads.
    store
        .insert_messages(
            "alice",
            inbox,
            &[
                automated_message(
                    1,
                    "mm-a1@x",
                    ("Ops", "notify@ops.example"),
                    "Deploy 1",
                    base_ts,
                    Some("<ops.example>"),
                    false,
                ),
                reply_message(11, "mm-a2@x", "mm-a1@x", "Re: Deploy 1", base_ts + 30_000),
                automated_message(
                    2,
                    "mm-b1@x",
                    ("Ops", "notify@ops.example"),
                    "Deploy 2",
                    base_ts + 60_000,
                    Some("<ops.example>"),
                    false,
                ),
                reply_message(12, "mm-b2@x", "mm-b1@x", "Re: Deploy 2", base_ts + 90_000),
                automated_message(
                    3,
                    "mm-c1@x",
                    ("Ops", "notify@ops.example"),
                    "Deploy 3",
                    base_ts + 120_000,
                    Some("<ops.example>"),
                    false,
                ),
                automated_message(
                    4,
                    "mm-d1@x",
                    ("Ops", "notify@ops.example"),
                    "Deploy 4",
                    base_ts + 150_000,
                    Some("<ops.example>"),
                    false,
                ),
            ],
        )
        .unwrap();

    // Mark the older message (uid 1) of Thread 1 as answered.
    store
        .update_flags(
            inbox,
            &[(
                1,
                Flags {
                    answered: true,
                    ..Flags::default()
                },
            )],
        )
        .unwrap();

    // Attach a calendar body to the older message (uid 2) of Thread 2.
    let older_calendar_email_id: i64 = store
        .read()
        .query_row(
            "SELECT id FROM email WHERE message_id = 'mm-b1@x'",
            [],
            |row| row.get(0),
        )
        .unwrap();
    store
        .save_body(
            older_calendar_email_id,
            &RenderedBody {
                html: None,
                text: "Maintenance window invite".into(),
                bcc: Vec::new(),
                has_remote_content: false,
                attachments: Vec::new(),
                unsubscribe: None,
                calendar: Some("BEGIN:VCALENDAR\nEND:VCALENDAR".into()),
                sender_auth: None,
            },
        )
        .unwrap();

    // Only 2 eligible threads remain (Deploy 3 and Deploy 4 < min_threads = 3), so nothing collapses.
    let page = store
        .list_inbox_items(
            ThreadScope::Mailbox(inbox),
            &ThreadFilter::default(),
            None,
            None,
            10,
            &BurstBundleConfig::default(),
        )
        .unwrap();
    assert_eq!(page.raw_thread_count, 4);
    assert_eq!(page.items.len(), 4);
    assert!(
        page.items
            .iter()
            .all(|item| matches!(item, InboxListItem::SingleThread { .. }))
    );

    // Verify ThreadSummary.bypass_signals reflects the older messages' signals (not just latest).
    let find_thread = |subject: &str| {
        page.items
            .iter()
            .find_map(|item| match item {
                InboxListItem::SingleThread { thread }
                    if thread.latest.subject.as_deref() == Some(subject) =>
                {
                    Some(thread.as_ref())
                }
                _ => None,
            })
            .unwrap()
    };
    let answered_thread = find_thread("Re: Deploy 1");
    assert!(!answered_thread.latest.is_answered);
    assert!(answered_thread.bypass_signals.user_replied_or_starred);

    let calendar_thread = find_thread("Re: Deploy 2");
    assert!(!calendar_thread.latest.bypass_signals.has_calendar);
    assert!(calendar_thread.bypass_signals.has_calendar);
}

#[test]
fn refresh_threads_query_plan_does_not_scan_unread_index_or_use_correlated_subqueries() {
    let (store, _directory, inbox, _) = setup();
    let sample_thread_id: i64 = store
        .write(|tx| {
            let mut ins_thread = tx
                .prepare("INSERT INTO thread (account_id, root) VALUES ('alice', ?1)")
                .storage()?;
            let mut ins_email = tx
                .prepare(
                    "INSERT INTO email (account_id, thread_id, message_id, subject, from_json, to_json, cc_json, reply_to_json, received_at, is_seen)
                     VALUES ('alice', ?1, ?2, 'Subj', '[]', '[]', '[]', '[]', ?3, 0)",
                )
                .storage()?;
            let mut ins_em = tx
                .prepare(
                    "INSERT INTO email_mailbox (mailbox_id, email_id, uid, is_seen)
                     VALUES (?1, ?2, ?3, 0)",
                )
                .storage()?;
            let mut first_thread = 0;
            for i in 1..=2_500 {
                ins_thread.execute([format!("root-{i}@x")]).storage()?;
                let tid = tx.last_insert_rowid();
                if i == 1 {
                    first_thread = tid;
                }
                ins_email
                    .execute(params![tid, format!("m-{i}@x"), i as i64 * 10])
                    .storage()?;
                let eid = tx.last_insert_rowid();
                ins_em.execute(params![inbox, eid, i as i64]).storage()?;
            }
            Ok(first_thread)
        })
        .unwrap();

    let plan_lines: Vec<String> = store
        .write(|tx| {
            let eqp_sql = format!(
                "EXPLAIN QUERY PLAN {}",
                refresh_thread_upsert_sql(&placeholders(1), 2)
            );
            let mut stmt = tx.prepare(&eqp_sql).storage()?;
            let rows = stmt
                .query_map(params![sample_thread_id, 1_700_000_000_000i64], |row| {
                    row.get::<_, String>(3)
                })
                .storage()?
                .collect::<rusqlite::Result<Vec<_>>>()
                .storage()?;
            Ok(rows)
        })
        .unwrap();

    let joined = plan_lines.join("\n");
    assert!(
        !joined.contains("email_mailbox_unseen"),
        "refresh_threads must not scan email_mailbox_unseen:\n{joined}"
    );
    assert!(
        !joined.contains("CORRELATED SCALAR SUBQUERY") && !joined.contains("SCALAR SUBQUERY"),
        "refresh_threads must not use correlated reminder subqueries:\n{joined}"
    );
    assert!(
        joined.contains("email_by_thread"),
        "refresh_threads should scope email lookup by email_by_thread:\n{joined}"
    );
}

fn seed_large_inbox(store: &Store, inbox: i64, total: i64, sparse_count: i64) {
    let sparse_every = (total / sparse_count).max(1);
    store
        .write(|tx| {
            let mut ins_thread = tx
                .prepare("INSERT INTO thread (id, account_id, root) VALUES (?1, 'alice', ?2)")
                .storage()?;
            let mut ins_email = tx
                .prepare(
                    "INSERT INTO email (id, account_id, thread_id, message_id, subject, from_json, to_json, cc_json, reply_to_json, received_at, is_seen, category)
                     VALUES (?1, 'alice', ?1, ?2, ?3, '[{\"name\":\"Bob\",\"email\":\"bob@example.com\"}]', '[]', '[]', '[]', ?4, ?5, ?6)",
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
                     VALUES (?1, ?2, 'alice', 1, ?2, ?3, 1, ?4, 0, 0, ?5)",
                )
                .storage()?;
            for i in 1..=total {
                let is_sparse = i % sparse_every == 0;
                let category = if is_sparse {
                    Category::Promotions.code()
                } else {
                    Category::Primary.code()
                };
                // 50% unread overall and 50% unread within the sparse category
                let is_seen = if is_sparse {
                    i64::from((i / sparse_every) % 2 == 0)
                } else {
                    i64::from(i % 2 == 0)
                };
                let unread_count = 1 - is_seen;
                let received_at = i * 1_000;
                let msg_id = format!("m{i}@x");
                let subject = format!("Subject {i}");
                ins_thread.execute(params![i, msg_id]).storage()?;
                ins_email
                    .execute(params![i, msg_id, subject, received_at, is_seen, category])
                    .storage()?;
                ins_em.execute(params![inbox, i, is_seen]).storage()?;
                ins_mt
                    .execute(params![inbox, i, received_at, unread_count, category])
                    .storage()?;
            }
            Ok(())
        })
        .unwrap();
    store
        .write(|tx| {
            tx.execute_batch("ANALYZE;").storage()?;
            Ok(())
        })
        .unwrap();
}

fn explain_query_plan(
    store: &Store,
    scope: ThreadScope,
    filter: &ThreadFilter,
    category: Option<Category>,
    cursor: Option<&str>,
    limit: u32,
) -> Vec<String> {
    let (sql, values) = list_threads_query(scope, filter, category, cursor, limit);
    let connection = store.read();
    let mut stmt = connection
        .prepare(&format!("EXPLAIN QUERY PLAN {sql}"))
        .unwrap();
    stmt.query_map(params_from_iter(values.iter()), |row| {
        row.get::<_, String>(3)
    })
    .unwrap()
    .collect::<rusqlite::Result<Vec<_>>>()
    .unwrap()
}

fn uses_exact_index(plan: &[String], index_name: &str) -> bool {
    let token_with_paren = format!("USING INDEX {index_name} (");
    let token_with_space = format!("USING INDEX {index_name} ");
    plan.iter().any(|detail| {
        detail.contains(&token_with_paren)
            || detail.contains(&token_with_space)
            || detail.ends_with(&format!("USING INDEX {index_name}"))
    })
}

#[test]
fn list_threads_uses_dedicated_category_and_unread_indexes() {
    let (store, _directory, inbox, _) = setup();
    seed_large_inbox(&store, inbox, 1_000, 50);

    let all = ThreadFilter::default();
    let unread = unread_only();
    let cases = [
        (
            "unified category",
            ThreadScope::Unified,
            &all,
            Some(Category::Promotions),
            "mailbox_thread_unified_by_category",
        ),
        (
            "mailbox category",
            ThreadScope::Mailbox(inbox),
            &all,
            Some(Category::Promotions),
            "mailbox_thread_by_category",
        ),
        (
            "unified unread all categories",
            ThreadScope::Unified,
            &unread,
            None,
            "mailbox_thread_unified_unread_all",
        ),
        (
            "mailbox unread all categories",
            ThreadScope::Mailbox(inbox),
            &unread,
            None,
            "mailbox_thread_mailbox_unread_all",
        ),
        (
            "unified unread + category",
            ThreadScope::Unified,
            &unread,
            Some(Category::Promotions),
            "mailbox_thread_unified_unread",
        ),
        (
            "mailbox unread + category",
            ThreadScope::Mailbox(inbox),
            &unread,
            Some(Category::Promotions),
            "mailbox_thread_mailbox_unread",
        ),
    ];

    for cursor in [None, Some("500000:500")] {
        for (label, scope, filter, category, expected_index) in cases {
            let plan = explain_query_plan(&store, scope, filter, category, cursor, 50);
            assert!(
                !uses_exact_index(&plan, "mailbox_thread_unified"),
                "{label} (cursor={cursor:?}) fell back to mailbox_thread_unified: {plan:?}"
            );
            assert!(
                !uses_exact_index(&plan, "mailbox_thread_by_date"),
                "{label} (cursor={cursor:?}) fell back to mailbox_thread_by_date: {plan:?}"
            );
            assert!(
                uses_exact_index(&plan, expected_index),
                "{label} (cursor={cursor:?}) expected {expected_index}, got: {plan:?}"
            );
        }
    }
}

fn explain_query_plan_nodes(
    store: &Store,
    scope: ThreadScope,
    filter: &ThreadFilter,
    category: Option<Category>,
    cursor: Option<&str>,
    limit: u32,
) -> Vec<(i64, String)> {
    let (sql, values) = list_threads_query(scope, filter, category, cursor, limit);
    let connection = store.read();
    let mut stmt = connection
        .prepare(&format!("EXPLAIN QUERY PLAN {sql}"))
        .unwrap();
    stmt.query_map(params_from_iter(values.iter()), |row| {
        Ok((row.get::<_, i64>(1)?, row.get::<_, String>(3)?))
    })
    .unwrap()
    .collect::<rusqlite::Result<Vec<_>>>()
    .unwrap()
}

#[test]
fn list_threads_snoozed_uses_partial_remind_at_index() {
    let (store, _directory, inbox, _) = setup();
    seed_large_inbox(&store, inbox, 1_000, 50);
    let all = ThreadFilter::default();

    // Zero snoozed threads: empty result and indexed plan without outer scan or sort.
    let empty_page = store
        .list_threads(ThreadScope::Snoozed, &all, None, None, 50)
        .unwrap();
    assert!(empty_page.threads.is_empty());
    assert!(empty_page.next_cursor.is_none());

    // Snooze 5 threads with non-monotonic remind_at timestamps to verify ordering and pagination.
    for (email_id, remind_at) in [
        (100, 50_000),
        (200, 10_000),
        (300, 40_000),
        (400, 20_000),
        (500, 30_000),
    ] {
        store.set_reminder(email_id, remind_at).unwrap();
    }
    store
        .write(|tx| {
            tx.execute_batch("ANALYZE;").storage()?;
            Ok(())
        })
        .unwrap();

    let page1 = store
        .list_threads(ThreadScope::Snoozed, &all, None, None, 2)
        .unwrap();
    let page1_reminds: Vec<Option<i64>> = page1.threads.iter().map(|t| t.remind_at).collect();
    assert_eq!(page1_reminds, vec![Some(10_000), Some(20_000)]);
    let cursor1 = page1.next_cursor.clone().expect("expected next cursor");

    let page2 = store
        .list_threads(ThreadScope::Snoozed, &all, None, Some(&cursor1), 2)
        .unwrap();
    let page2_reminds: Vec<Option<i64>> = page2.threads.iter().map(|t| t.remind_at).collect();
    assert_eq!(page2_reminds, vec![Some(30_000), Some(40_000)]);
    let cursor2 = page2.next_cursor.clone().expect("expected second cursor");

    let page3 = store
        .list_threads(ThreadScope::Snoozed, &all, None, Some(&cursor2), 2)
        .unwrap();
    let page3_reminds: Vec<Option<i64>> = page3.threads.iter().map(|t| t.remind_at).collect();
    assert_eq!(page3_reminds, vec![Some(50_000)]);
    assert!(page3.next_cursor.is_none());

    for cursor in [None, Some(cursor1.as_str())] {
        let nodes = explain_query_plan_nodes(&store, ThreadScope::Snoozed, &all, None, cursor, 50);
        let plan: Vec<String> = nodes.iter().map(|(_, detail)| detail.clone()).collect();
        let outer_lines: Vec<&str> = nodes
            .iter()
            .filter(|(parent, _)| *parent == 0)
            .map(|(_, detail)| detail.as_str())
            .collect();
        assert!(
            uses_exact_index(&plan, "mailbox_thread_snoozed_by_remind_at"),
            "snoozed (cursor={cursor:?}) expected mailbox_thread_snoozed_by_remind_at, got: {plan:?}"
        );
        assert!(
            !outer_lines
                .iter()
                .any(|line| *line == "SCAN mt" || line.starts_with("SCAN mt ")),
            "snoozed (cursor={cursor:?}) must not outer-scan mt: {plan:?}"
        );
        assert!(
            !outer_lines
                .iter()
                .any(|line| line.contains("USE TEMP B-TREE FOR ORDER BY")),
            "snoozed (cursor={cursor:?}) must not outer-sort with temp B-tree: {plan:?}"
        );
    }
}

fn explain_inbox_items_query_plan(
    store: &Store,
    scope: ThreadScope,
    filter: &ThreadFilter,
    category: Option<Category>,
    cursor: Option<&str>,
    limit: u32,
) -> Vec<String> {
    let (sql, values) = list_inbox_items_query(scope, filter, category, cursor, limit);
    let connection = store.read();
    let mut stmt = connection
        .prepare(&format!("EXPLAIN QUERY PLAN {sql}"))
        .unwrap();
    stmt.query_map(params_from_iter(values.iter()), |row| {
        row.get::<_, String>(3)
    })
    .unwrap()
    .collect::<rusqlite::Result<Vec<_>>>()
    .unwrap()
}

#[test]
fn list_inbox_items_uses_dedicated_category_and_unread_indexes_without_correlated_subqueries() {
    let (store, _directory, inbox, _) = setup();
    seed_large_inbox(&store, inbox, 1_000, 50);

    let all = ThreadFilter::default();
    let unread = unread_only();
    let indexed_cases = [
        (
            "unified category",
            ThreadScope::Unified,
            &all,
            Some(Category::Promotions),
            "mailbox_thread_unified_by_category",
        ),
        (
            "mailbox category",
            ThreadScope::Mailbox(inbox),
            &all,
            Some(Category::Promotions),
            "mailbox_thread_by_category",
        ),
        (
            "unified unread all categories",
            ThreadScope::Unified,
            &unread,
            None,
            "mailbox_thread_unified_unread_all",
        ),
        (
            "mailbox unread all categories",
            ThreadScope::Mailbox(inbox),
            &unread,
            None,
            "mailbox_thread_mailbox_unread_all",
        ),
        (
            "unified unread + category",
            ThreadScope::Unified,
            &unread,
            Some(Category::Promotions),
            "mailbox_thread_unified_unread",
        ),
        (
            "mailbox unread + category",
            ThreadScope::Mailbox(inbox),
            &unread,
            Some(Category::Promotions),
            "mailbox_thread_mailbox_unread",
        ),
    ];

    for cursor in [None, Some("500000:500")] {
        for (label, scope, filter, category, expected_index) in indexed_cases {
            let plan = explain_inbox_items_query_plan(&store, scope, filter, category, cursor, 50);
            let joined = plan.join("\n");
            assert!(
                !joined.contains("CORRELATED") && !joined.contains("SCALAR SUBQUERY"),
                "{label} (cursor={cursor:?}) must not run correlated subqueries:\n{joined}"
            );
            assert!(
                !uses_exact_index(&plan, "mailbox_thread_unified"),
                "{label} (cursor={cursor:?}) fell back to mailbox_thread_unified: {plan:?}"
            );
            assert!(
                !uses_exact_index(&plan, "mailbox_thread_by_date"),
                "{label} (cursor={cursor:?}) fell back to mailbox_thread_by_date: {plan:?}"
            );
            assert!(
                uses_exact_index(&plan, expected_index),
                "{label} (cursor={cursor:?}) expected {expected_index}, got: {plan:?}"
            );
        }

        // Also assert zero correlated subqueries for unfiltered Unified and Mailbox scans.
        for (label, scope) in [
            ("unified all", ThreadScope::Unified),
            ("mailbox all", ThreadScope::Mailbox(inbox)),
        ] {
            let plan = explain_inbox_items_query_plan(&store, scope, &all, None, cursor, 50);
            let joined = plan.join("\n");
            assert!(
                !joined.contains("CORRELATED") && !joined.contains("SCALAR SUBQUERY"),
                "{label} (cursor={cursor:?}) must not run correlated subqueries:\n{joined}"
            );
        }
    }
}

#[test]
fn list_threads_and_inbox_items_queries_share_clause_and_bindings() {
    let default_filter = ThreadFilter::default();
    let rich_filter = ThreadFilter {
        unread: true,
        flagged: true,
        pinned: false,
        to_me: true,
        cc_me: false,
        with_attachment: true,
        since: Some(1_765_000_000_000),
        account_ids: vec!["alice".into(), "bob".into()],
        keep_thread_ids: vec![7, 9],
        ..Default::default()
    };

    for scope in [
        ThreadScope::Unified,
        ThreadScope::Mailbox(42),
        ThreadScope::Snoozed,
    ] {
        for filter in [&default_filter, &rich_filter] {
            for category in [None, Some(Category::Primary), Some(Category::Promotions)] {
                for cursor in [None, Some("500000:500")] {
                    let (threads_sql, threads_values) =
                        list_threads_query(scope, filter, category, cursor, 50);
                    let (inbox_sql, inbox_values) =
                        list_inbox_items_query(scope, filter, category, cursor, 50);

                    let (threads_select, threads_tail) = threads_sql
                        .split_once("\n         FROM mailbox_thread mt")
                        .expect("threads query should contain FROM clause");
                    let (inbox_select, inbox_tail) = inbox_sql
                        .split_once("\n         FROM mailbox_thread mt")
                        .expect("inbox query should contain FROM clause");

                    assert_eq!(
                        threads_tail, inbox_tail,
                        "FROM..LIMIT SQL diverged for scope={scope:?}, category={category:?}, cursor={cursor:?}"
                    );
                    assert!(
                        threads_tail.ends_with("LIMIT ?4"),
                        "expected shared SQL tail to end with LIMIT ?4: {threads_tail}"
                    );
                    assert_eq!(
                        threads_values.len(),
                        inbox_values.len(),
                        "parameter count diverged for scope={scope:?}, category={category:?}, cursor={cursor:?}"
                    );
                    assert!(
                        !threads_select.contains("COALESCE(e.signals, 0), e.list_id,"),
                        "list_threads_query must not project inbox-only columns"
                    );
                    assert!(
                        inbox_select.contains(&format!(
                            "COALESCE(e.signals, 0), e.list_id, {SCOPED_EMAIL_COLUMNS}"
                        )),
                        "list_inbox_items_query must project inbox-only columns before SCOPED_EMAIL_COLUMNS"
                    );
                }
            }
        }
    }
}

#[test]
fn stream_unbundle_key_survives_archiving_oldest_thread_and_inserting_newer_thread() {
    let (store, _directory, inbox, archive) = setup();
    let base_ts: i64 = 1_765_880_000_000;
    let initial: Vec<FetchedMessage> = (0..4)
        .map(|i| {
            automated_message(
                100 + i,
                &format!("stable-{i}@builds.example.org"),
                ("Build Pipeline", "notifications@builds.example.org"),
                &format!("Build #{i}"),
                base_ts + i64::from(i) * 60_000,
                Some("Build Pipeline <builds.lists.example.org>"),
                false,
            )
        })
        .collect();
    store.insert_messages("alice", inbox, &initial).unwrap();

    let bundled = store
        .list_inbox_items(
            ThreadScope::Mailbox(inbox),
            &ThreadFilter::default(),
            None,
            None,
            50,
            &BurstBundleConfig::default(),
        )
        .unwrap();
    assert_eq!(bundled.items.len(), 1);
    let (account_id, mailbox_id, stream_key, oldest_email_id) = match &bundled.items[0] {
        InboxListItem::BurstBundle {
            account_id,
            mailbox_id,
            stream_key,
            threads,
            ..
        } => (
            account_id.clone(),
            *mailbox_id,
            stream_key.clone(),
            threads.last().unwrap().latest.id,
        ),
        other => panic!("expected BurstBundle, got {other:?}"),
    };

    let stable_key = stream_unbundle_key(&account_id, mailbox_id, &stream_key);
    let unbundle_config = BurstBundleConfig {
        unbundled_bundle_ids: vec![stable_key],
        ..BurstBundleConfig::default()
    };

    // Stream is expanded initially.
    let expanded = store
        .list_inbox_items(
            ThreadScope::Mailbox(inbox),
            &ThreadFilter::default(),
            None,
            None,
            50,
            &unbundle_config,
        )
        .unwrap();
    assert_eq!(expanded.items.len(), 4);
    assert!(
        expanded
            .items
            .iter()
            .all(|item| matches!(item, InboxListItem::SingleThread { .. }))
    );

    // Archive the oldest thread (mutating cluster window_start).
    store
        .move_emails(&[oldest_email_id], inbox, Some(archive))
        .unwrap();
    // Insert a newer thread in the same stream.
    store
        .insert_messages(
            "alice",
            inbox,
            &[automated_message(
                104,
                "stable-4@builds.example.org",
                ("Build Pipeline", "notifications@builds.example.org"),
                "Build #4",
                base_ts + 5 * 60_000,
                Some("Build Pipeline <builds.lists.example.org>"),
                false,
            )],
        )
        .unwrap();

    // Stream must stay unbundled despite window_start shifting and a new thread arriving.
    let still_expanded = store
        .list_inbox_items(
            ThreadScope::Mailbox(inbox),
            &ThreadFilter::default(),
            None,
            None,
            50,
            &unbundle_config,
        )
        .unwrap();
    assert_eq!(still_expanded.raw_thread_count, 4);
    assert_eq!(still_expanded.items.len(), 4);
    assert!(
        still_expanded
            .items
            .iter()
            .all(|item| matches!(item, InboxListItem::SingleThread { .. }))
    );

    // Once unbundle entry expires (omitted from config), bundling re-enables automatically.
    let rebundled = store
        .list_inbox_items(
            ThreadScope::Mailbox(inbox),
            &ThreadFilter::default(),
            None,
            None,
            50,
            &BurstBundleConfig::default(),
        )
        .unwrap();
    assert_eq!(rebundled.items.len(), 1);
    assert!(matches!(
        rebundled.items[0],
        InboxListItem::BurstBundle { total_count: 4, .. }
    ));
}

#[test]
fn list_threads_handles_category_filters_pagination_and_dynamic_params() {
    let (store, _directory, alice_inbox, _) = setup();
    store.insert_account(&test_support::account("bob")).unwrap();
    store
        .replace_mailboxes(
            "bob",
            &[RemoteMailbox {
                remote_name: "INBOX".into(),
                name: "INBOX".into(),
                depth: 0,
                role: Some(MailboxRole::Inbox),
                selectable: true,
            }],
        )
        .unwrap();
    let bob_inbox = store
        .mailbox_by_role("bob", MailboxRole::Inbox)
        .unwrap()
        .unwrap()
        .id;

    let make = |uid: u32, mid: &str, received_at: i64, seen: bool, flagged: bool| {
        let mut msg = message(uid, mid, &[], received_at, seen);
        msg.flags.flagged = flagged;
        msg
    };

    store
        .insert_messages(
            "alice",
            alice_inbox,
            &[
                make(1, "a1@x", 1_000, false, false),
                make(2, "a2@x", 2_000, true, true),
                make(3, "a3@x", 3_000, false, false),
                make(4, "a4@x", 4_000, true, false),
                make(5, "a5@x", 5_000, false, true),
            ],
        )
        .unwrap();
    store
        .insert_messages(
            "bob",
            bob_inbox,
            &[
                make(6, "b6@x", 2_500, false, false),
                make(7, "b7@x", 4_500, true, true),
            ],
        )
        .unwrap();

    // Assign explicit categories on mailbox_thread for deterministic filtering:
    // Subjects 1, 2, 6 -> Updates; Subjects 3, 4, 7 -> Promotions; Subject 5 -> Primary.
    store
        .write(|tx| {
            let updates = Category::Updates.code();
            let promotions = Category::Promotions.code();
            tx.execute(
                "UPDATE mailbox_thread SET category = ?1 WHERE latest_email_id IN (SELECT id FROM email WHERE subject IN ('Subject 1', 'Subject 2', 'Subject 6'))",
                [updates],
            )
            .storage()?;
            tx.execute(
                "UPDATE mailbox_thread SET category = ?1 WHERE latest_email_id IN (SELECT id FROM email WHERE subject IN ('Subject 3', 'Subject 4', 'Subject 7'))",
                [promotions],
            )
            .storage()?;
            Ok(())
        })
        .unwrap();

    let collect_all = |scope: ThreadScope,
                       filter: &ThreadFilter,
                       category: Option<Category>,
                       page_size: u32|
     -> Vec<String> {
        let mut out = Vec::new();
        let mut cursor = None;
        loop {
            let page = store
                .list_threads(scope, filter, category, cursor.as_deref(), page_size)
                .unwrap();
            out.extend(
                page.threads
                    .into_iter()
                    .map(|thread| thread.latest.subject.unwrap()),
            );
            match page.next_cursor {
                Some(next) => cursor = Some(next),
                None => break,
            }
        }
        out
    };

    // 1. Cursor pagination with category=None vs category=Some, all vs unread
    assert_eq!(
        collect_all(ThreadScope::Unified, &ThreadFilter::default(), None, 2),
        [
            "Subject 5",
            "Subject 7",
            "Subject 4",
            "Subject 3",
            "Subject 6",
            "Subject 2",
            "Subject 1",
        ]
    );
    assert_eq!(
        collect_all(
            ThreadScope::Unified,
            &ThreadFilter::default(),
            Some(Category::Updates),
            1
        ),
        ["Subject 6", "Subject 2", "Subject 1"]
    );
    assert_eq!(
        collect_all(ThreadScope::Unified, &unread_only(), None, 2),
        ["Subject 5", "Subject 3", "Subject 6", "Subject 1"]
    );
    assert_eq!(
        collect_all(
            ThreadScope::Unified,
            &unread_only(),
            Some(Category::Updates),
            1
        ),
        ["Subject 6", "Subject 1"]
    );
    assert_eq!(
        collect_all(
            ThreadScope::Mailbox(alice_inbox),
            &unread_only(),
            Some(Category::Promotions),
            1
        ),
        ["Subject 3"]
    );

    // 2. unread + flagged (OR predicate fallback) with category=None and category=Some
    let unread_or_flagged = ThreadFilter {
        unread: true,
        flagged: true,
        ..ThreadFilter::default()
    };
    assert_eq!(
        collect_all(ThreadScope::Unified, &unread_or_flagged, None, 3),
        [
            "Subject 5",
            "Subject 7",
            "Subject 3",
            "Subject 6",
            "Subject 2",
            "Subject 1",
        ]
    );
    assert_eq!(
        collect_all(
            ThreadScope::Unified,
            &unread_or_flagged,
            Some(Category::Promotions),
            2
        ),
        ["Subject 7", "Subject 3"]
    );

    // 3. Dynamic parameters (since + account_ids + keep_thread_ids) with category=None AND category=Some
    let all_unified = store
        .list_threads(
            ThreadScope::Unified,
            &ThreadFilter::default(),
            None,
            None,
            20,
        )
        .unwrap()
        .threads;
    let thread_id_of = |subject: &str| {
        all_unified
            .iter()
            .find(|t| t.latest.subject.as_deref() == Some(subject))
            .unwrap()
            .thread_id
    };
    let read_promo_thread = thread_id_of("Subject 4");
    let read_updates_thread = thread_id_of("Subject 2");

    let combined = ThreadFilter {
        unread: true,
        since: Some(2_500),
        account_ids: vec!["alice".into()],
        keep_thread_ids: vec![read_promo_thread, read_updates_thread],
        ..ThreadFilter::default()
    };
    // With category=None: alice unread since 2500 -> Subject 5 (5000), Subject 3 (3000),
    // plus kept threads Subject 4 (4000) and Subject 2 (2000).
    assert_eq!(
        collect_all(ThreadScope::Unified, &combined, None, 2),
        ["Subject 5", "Subject 4", "Subject 3", "Subject 2"]
    );
    // With category=Some(Promotions): Subject 3 (matches criteria & category) and Subject 4 (kept & matches category);
    // Subject 2 is kept but in Updates so excluded by category predicate.
    assert_eq!(
        collect_all(
            ThreadScope::Unified,
            &combined,
            Some(Category::Promotions),
            1
        ),
        ["Subject 4", "Subject 3"]
    );

    // Also test since + account_ids without keep_thread_ids for both category=None and Some
    let since_and_account = ThreadFilter {
        since: Some(2_000),
        account_ids: vec!["bob".into()],
        ..ThreadFilter::default()
    };
    assert_eq!(
        collect_all(ThreadScope::Unified, &since_and_account, None, 5),
        ["Subject 7", "Subject 6"]
    );
    assert_eq!(
        collect_all(
            ThreadScope::Unified,
            &since_and_account,
            Some(Category::Updates),
            5
        ),
        ["Subject 6"]
    );

    // Mirror the same checks through list_inbox_items to verify dynamic parameter
    // shifting (?5 vs ?6) and cursor pagination with category=None vs category=Some.
    let collect_inbox_subjects = |scope: ThreadScope,
                                  filter: &ThreadFilter,
                                  category: Option<Category>,
                                  page_size: u32|
     -> Vec<String> {
        let mut out = Vec::new();
        let mut cursor = None;
        let config = BurstBundleConfig::default();
        loop {
            let page = store
                .list_inbox_items(
                    scope,
                    filter,
                    category,
                    cursor.as_deref(),
                    page_size,
                    &config,
                )
                .unwrap();
            for item in page.items {
                match item {
                    InboxListItem::SingleThread { thread } => {
                        out.push(thread.latest.subject.unwrap());
                    }
                    InboxListItem::BurstBundle { threads, .. } => {
                        out.extend(threads.into_iter().map(|t| t.latest.subject.unwrap()));
                    }
                }
            }
            match page.next_cursor {
                Some(next) => cursor = Some(next),
                None => break,
            }
        }
        out
    };

    assert_eq!(
        collect_inbox_subjects(ThreadScope::Unified, &combined, None, 2),
        ["Subject 5", "Subject 4", "Subject 3", "Subject 2"]
    );
    assert_eq!(
        collect_inbox_subjects(
            ThreadScope::Unified,
            &combined,
            Some(Category::Promotions),
            1
        ),
        ["Subject 4", "Subject 3"]
    );
    assert_eq!(
        collect_inbox_subjects(ThreadScope::Unified, &since_and_account, None, 5),
        ["Subject 7", "Subject 6"]
    );
    assert_eq!(
        collect_inbox_subjects(
            ThreadScope::Unified,
            &since_and_account,
            Some(Category::Updates),
            5
        ),
        ["Subject 6"]
    );
}

#[test]
fn list_inbox_items_uses_mailbox_thread_bypass_signals_without_correlated_subqueries() {
    let (store, _directory, inbox, _) = setup();
    let (sql, values) = list_inbox_items_query(
        ThreadScope::Unified,
        &ThreadFilter::default(),
        None,
        None,
        50,
    );
    let plan: Vec<String> = {
        let connection = store.read();
        let mut stmt = connection
            .prepare(&format!("EXPLAIN QUERY PLAN {sql}"))
            .unwrap();
        stmt.query_map(params_from_iter(values.iter()), |row| {
            row.get::<_, String>(3)
        })
        .unwrap()
        .collect::<rusqlite::Result<Vec<_>>>()
        .unwrap()
    };
    let joined = plan.join("\n");
    assert!(
        !joined.contains("CORRELATED"),
        "list_inbox_items must not execute correlated subqueries:\n{joined}"
    );
    assert!(
        !joined.contains("email_body"),
        "list_inbox_items must not query email_body:\n{joined}"
    );
    assert!(
        !sql.contains("EXISTS"),
        "list_inbox_items SQL must not contain EXISTS subqueries:\n{sql}"
    );

    let base_ts: i64 = 1_765_880_000_000;
    let mut root_invite = automated_message(
        1,
        "invite-root@ops.example",
        ("Ops", "notify@ops.example"),
        "Weekly sync",
        base_ts,
        Some("<ops.example>"),
        false,
    );
    root_invite.headers.has_calendar = true;
    let mut follow_up = automated_message(
        2,
        "invite-reply@ops.example",
        ("Ops", "notify@ops.example"),
        "Agenda notes",
        base_ts + 60_000,
        Some("<ops.example>"),
        false,
    );
    follow_up.headers.references = vec!["invite-root@ops.example".into()];
    store
        .insert_messages("alice", inbox, &[root_invite, follow_up])
        .unwrap();

    let page = store
        .list_inbox_items(
            ThreadScope::Mailbox(inbox),
            &ThreadFilter::default(),
            None,
            None,
            10,
            &BurstBundleConfig::default(),
        )
        .unwrap();
    assert_eq!(page.items.len(), 1);
    let InboxListItem::SingleThread { thread } = &page.items[0] else {
        panic!("expected single thread");
    };
    assert!(
        !thread.latest.bypass_signals.has_calendar,
        "latest reply does not carry calendar bit itself"
    );
    assert!(
        thread.bypass_signals.has_calendar,
        "ThreadSummary.bypass_signals must come from mailbox_thread.bypass_signals"
    );
}

#[test]
fn list_inbox_items_bypasses_burst_bundles_for_non_latest_otp_security_and_bodystructure_calendar()
{
    let (store, _directory, inbox, _) = setup();
    let base_ts: i64 = 1_765_890_000_000;
    let mut batch = Vec::new();

    // 3 routine automated threads eligible for a burst bundle
    for i in 0..3u32 {
        batch.push(automated_message(
            10 + i,
            &format!("routine-{i}@ops.example"),
            ("Ops", "notify@ops.example"),
            &format!("Pipeline run #{i} completed"),
            base_ts + i64::from(i) * 60_000,
            Some("<ops.example>"),
            false,
        ));
    }

    // Multi-message thread 1: non-latest message has OTP, latest reply is routine
    batch.push(automated_message(
        20,
        "otp-root@ops.example",
        ("Ops", "notify@ops.example"),
        "Your verification code is 482910",
        base_ts + 10_000,
        Some("<ops.example>"),
        false,
    ));
    let mut otp_followup = automated_message(
        21,
        "otp-reply@ops.example",
        ("Ops", "notify@ops.example"),
        "Pipeline note",
        base_ts + 200_000,
        Some("<ops.example>"),
        false,
    );
    otp_followup.headers.references = vec!["otp-root@ops.example".into()];
    batch.push(otp_followup);

    // Multi-message thread 2: non-latest message has security alert, latest reply is routine
    batch.push(automated_message(
        30,
        "sec-root@ops.example",
        ("Ops", "notify@ops.example"),
        "Security alert: suspicious login detected",
        base_ts + 20_000,
        Some("<ops.example>"),
        false,
    ));
    let mut sec_followup = automated_message(
        31,
        "sec-reply@ops.example",
        ("Ops", "notify@ops.example"),
        "Follow-up log",
        base_ts + 260_000,
        Some("<ops.example>"),
        false,
    );
    sec_followup.headers.references = vec!["sec-root@ops.example".into()];
    batch.push(sec_followup);

    // Multi-message thread 3: non-latest message has unopened BODYSTRUCTURE calendar flag, latest reply is routine
    let mut cal_root = automated_message(
        40,
        "cal-root@ops.example",
        ("Ops", "notify@ops.example"),
        "Architecture sync",
        base_ts + 30_000,
        Some("<ops.example>"),
        false,
    );
    cal_root.headers.has_calendar = true;
    batch.push(cal_root);
    let mut cal_followup = automated_message(
        41,
        "cal-reply@ops.example",
        ("Ops", "notify@ops.example"),
        "Updated room info",
        base_ts + 320_000,
        Some("<ops.example>"),
        false,
    );
    cal_followup.headers.references = vec!["cal-root@ops.example".into()];
    batch.push(cal_followup);

    store.insert_messages("alice", inbox, &batch).unwrap();

    let page = store
        .list_inbox_items(
            ThreadScope::Mailbox(inbox),
            &ThreadFilter::default(),
            None,
            None,
            50,
            &BurstBundleConfig::default(),
        )
        .unwrap();

    assert_eq!(page.raw_thread_count, 6);
    // 1 BurstBundle (the 3 routine threads) + 3 SingleThreads (OTP, security alert, calendar)
    assert_eq!(page.items.len(), 4);

    let mut bundle_count = 0;
    let mut single_threads = Vec::new();
    for item in &page.items {
        match item {
            InboxListItem::BurstBundle { total_count, .. } => {
                bundle_count += 1;
                assert_eq!(*total_count, 3);
            }
            InboxListItem::SingleThread { thread } => {
                single_threads.push(thread.as_ref());
            }
        }
    }
    assert_eq!(bundle_count, 1);
    assert_eq!(single_threads.len(), 3);
    assert!(single_threads.iter().any(|t| t.bypass_signals.otp_code));
    assert!(
        single_threads
            .iter()
            .any(|t| t.bypass_signals.security_alert)
    );
    assert!(single_threads.iter().any(|t| t.bypass_signals.has_calendar));
}

#[test]
fn save_body_with_calendar_sets_email_has_calendar_and_thread_bypass_signals() {
    let (store, _directory, inbox, _) = setup();
    let base_ts: i64 = 1_765_900_000_000;
    store
        .insert_messages(
            "alice",
            inbox,
            &[automated_message(
                1,
                "cal-body@ops.example",
                ("Ops", "notify@ops.example"),
                "Quarterly planning",
                base_ts,
                Some("<ops.example>"),
                false,
            )],
        )
        .unwrap();

    let thread = store
        .list_threads(
            ThreadScope::Mailbox(inbox),
            &ThreadFilter::default(),
            None,
            None,
            10,
        )
        .unwrap()
        .threads
        .remove(0);
    assert!(!thread.bypass_signals.has_calendar);

    store
        .save_body(
            thread.latest.id,
            &RenderedBody {
                html: None,
                text: "See invite".into(),
                bcc: Vec::new(),
                has_remote_content: false,
                attachments: Vec::new(),
                unsubscribe: None,
                calendar: Some("BEGIN:VCALENDAR\nVERSION:2.0\nEND:VCALENDAR".into()),
                sender_auth: None,
            },
        )
        .unwrap();

    let (email_has_calendar, email_bypass_bits, thread_bypass_bits): (i64, i64, i64) = {
        let connection = store.read();
        connection
            .query_row(
                "SELECT e.has_calendar, e.bypass_signals, mt.bypass_signals
                 FROM email e
                 JOIN mailbox_thread mt ON mt.thread_id = e.thread_id AND mt.mailbox_id = ?2
                 WHERE e.id = ?1",
                params![thread.latest.id, inbox],
                |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?)),
            )
            .unwrap()
    };
    assert_eq!(email_has_calendar, 1);
    assert_ne!(email_bypass_bits & BypassSignals::HAS_CALENDAR_BIT, 0);
    assert_ne!(thread_bypass_bits & BypassSignals::HAS_CALENDAR_BIT, 0);

    let page = store
        .list_inbox_items(
            ThreadScope::Mailbox(inbox),
            &ThreadFilter::default(),
            None,
            None,
            10,
            &BurstBundleConfig::default(),
        )
        .unwrap();
    let InboxListItem::SingleThread { thread } = &page.items[0] else {
        panic!("expected single thread");
    };
    assert!(thread.bypass_signals.has_calendar);
}

#[test]
#[ignore = "benchmark"]
fn benchmark_list_threads_category_and_unread_queries() {
    let (store, _directory, inbox, _) = setup();
    seed_large_inbox(&store, inbox, 10_000, 200);

    let iterations = 20;
    let measure =
        |label: &str, scope: ThreadScope, filter: &ThreadFilter, category: Option<Category>| {
            // Warmup
            let first = store
                .list_threads(scope, filter, category, None, 50)
                .unwrap();
            let started = std::time::Instant::now();
            for _ in 0..iterations {
                let page = store
                    .list_threads(scope, filter, category, None, 50)
                    .unwrap();
                assert_eq!(page.threads.len(), first.threads.len());
            }
            let elapsed = started.elapsed();
            eprintln!(
                "{label}: {:.2} ms total ({:.3} ms/call, {} rows)",
                elapsed.as_secs_f64() * 1000.0,
                elapsed.as_secs_f64() * 1000.0 / iterations as f64,
                first.threads.len()
            );
        };

    let all = ThreadFilter::default();
    let unread = unread_only();

    measure(
        "unified category=Promotions",
        ThreadScope::Unified,
        &all,
        Some(Category::Promotions),
    );
    measure(
        "mailbox category=Promotions",
        ThreadScope::Mailbox(inbox),
        &all,
        Some(Category::Promotions),
    );
    measure(
        "unified unread (all categories)",
        ThreadScope::Unified,
        &unread,
        None,
    );
    measure(
        "mailbox unread (all categories)",
        ThreadScope::Mailbox(inbox),
        &unread,
        None,
    );
    measure(
        "unified unread + category=Promotions",
        ThreadScope::Unified,
        &unread,
        Some(Category::Promotions),
    );
    measure(
        "mailbox unread + category=Promotions",
        ThreadScope::Mailbox(inbox),
        &unread,
        Some(Category::Promotions),
    );
}

fn explain_unread_categories_plan(
    store: &Store,
    scope: ThreadScope,
    filter: &ThreadFilter,
) -> Vec<String> {
    let (sql, values) = unread_categories_query(scope, filter);
    let connection = store.read();
    let mut stmt = connection
        .prepare(&format!("EXPLAIN QUERY PLAN {sql}"))
        .unwrap();
    stmt.query_map(params_from_iter(values.iter()), |row| {
        row.get::<_, String>(3)
    })
    .unwrap()
    .collect::<rusqlite::Result<Vec<_>>>()
    .unwrap()
}

#[test]
fn unread_categories_uses_partial_unread_indexes_without_email_joins() {
    let (store, _directory, inbox, _) = setup();
    seed_large_inbox(&store, inbox, 1_000, 50);

    let default_filter = ThreadFilter::default();
    let cases = [
        (
            "unified default",
            ThreadScope::Unified,
            "mailbox_thread_unified_unread",
        ),
        (
            "mailbox default",
            ThreadScope::Mailbox(inbox),
            "mailbox_thread_mailbox_unread",
        ),
    ];

    for (label, scope, expected_index) in cases {
        let plan = explain_unread_categories_plan(&store, scope, &default_filter);
        let matching_probes = plan
            .iter()
            .filter(|detail| {
                detail.contains(&format!("USING INDEX {expected_index} ("))
                    || detail.contains(&format!("USING INDEX {expected_index} "))
                    || detail.ends_with(&format!("USING INDEX {expected_index}"))
            })
            .count();
        assert_eq!(
            matching_probes, 4,
            "{label} expected all 4 EXISTS probes to use {expected_index}, got: {plan:?}"
        );
        for detail in &plan {
            assert!(
                !detail.contains(" email ")
                    && !detail.contains(" email_mailbox ")
                    && !detail.contains(" email_body "),
                "{label} unexpectedly joined email tables: {plan:?}"
            );
        }
    }
}

#[test]
fn unread_categories_matches_list_threads_across_scopes_and_filters() {
    let (store, _directory, alice_inbox, alice_trash) = setup();
    store.insert_account(&test_support::account("bob")).unwrap();
    store
        .replace_mailboxes(
            "bob",
            &[RemoteMailbox {
                remote_name: "INBOX".into(),
                name: "INBOX".into(),
                depth: 0,
                role: Some(MailboxRole::Inbox),
                selectable: true,
            }],
        )
        .unwrap();
    let bob_inbox = store
        .mailbox_by_role("bob", MailboxRole::Inbox)
        .unwrap()
        .unwrap()
        .id;

    let make = |uid: u32,
                id: &str,
                received_at: i64,
                seen: bool,
                flagged: bool,
                has_attachment: bool,
                to_email: &str,
                cc_email: Option<&str>| {
        let mut msg = message(uid, id, &[], received_at, seen);
        msg.flags.flagged = flagged;
        msg.headers.has_attachment = has_attachment;
        msg.headers.to = vec![Address {
            name: None,
            email: to_email.into(),
        }];
        if let Some(cc) = cc_email {
            msg.headers.cc = vec![Address {
                name: None,
                email: cc.into(),
            }];
        }
        msg
    };

    store
        .insert_messages(
            "alice",
            alice_inbox,
            &[
                // Primary: read + flagged, addressed to alice
                make(
                    1,
                    "p1@x",
                    1_000,
                    true,
                    true,
                    false,
                    "alice@example.com",
                    None,
                ),
                // Transactions: unread + attachment, cc alice
                make(
                    2,
                    "t1@x",
                    2_000,
                    false,
                    false,
                    true,
                    "other@example.com",
                    Some("alice@example.com"),
                ),
                // Updates: read, kept via keep_thread_ids
                make(
                    3,
                    "u1@x",
                    3_000,
                    true,
                    false,
                    false,
                    "other@example.com",
                    None,
                ),
                // Promotions: unread, older timestamp
                make(
                    4,
                    "pr1@x",
                    500,
                    false,
                    false,
                    false,
                    "alice@example.com",
                    None,
                ),
            ],
        )
        .unwrap();
    store
        .insert_messages(
            "alice",
            alice_trash,
            &[make(
                5,
                "trash1@x",
                4_000,
                false,
                false,
                false,
                "alice@example.com",
                None,
            )],
        )
        .unwrap();
    store
        .insert_messages(
            "bob",
            bob_inbox,
            &[
                // Primary: unread in bob's inbox
                make(
                    6,
                    "b1@x",
                    5_000,
                    false,
                    false,
                    false,
                    "bob@example.com",
                    None,
                ),
                // Updates: unread in bob's inbox, no attachment
                make(
                    7,
                    "b2@x",
                    6_000,
                    false,
                    true,
                    false,
                    "other@example.com",
                    None,
                ),
            ],
        )
        .unwrap();

    store
        .write(|tx| {
            let assignments = [
                ("Subject 1", Category::Primary.code()),
                ("Subject 2", Category::Transactions.code()),
                ("Subject 3", Category::Updates.code()),
                ("Subject 4", Category::Promotions.code()),
                ("Subject 5", Category::Promotions.code()),
                ("Subject 6", Category::Primary.code()),
                ("Subject 7", Category::Updates.code()),
            ];
            for (subject, code) in assignments {
                tx.execute(
                    "UPDATE mailbox_thread SET category = ?1 WHERE latest_email_id IN (SELECT id FROM email WHERE subject = ?2)",
                    params![code, subject],
                )
                .storage()?;
            }
            Ok(())
        })
        .unwrap();

    let kept_updates_thread_id = store
        .list_threads(
            ThreadScope::Mailbox(alice_inbox),
            &ThreadFilter::default(),
            Some(Category::Updates),
            None,
            10,
        )
        .unwrap()
        .threads[0]
        .thread_id;

    let scopes = [
        ThreadScope::Unified,
        ThreadScope::Mailbox(alice_inbox),
        ThreadScope::Mailbox(bob_inbox),
        ThreadScope::Mailbox(alice_trash),
    ];
    let filters = [
        ThreadFilter::default(),
        ThreadFilter {
            unread: true,
            ..ThreadFilter::default()
        },
        ThreadFilter {
            flagged: true,
            ..ThreadFilter::default()
        },
        ThreadFilter {
            to_me: true,
            ..ThreadFilter::default()
        },
        ThreadFilter {
            cc_me: true,
            ..ThreadFilter::default()
        },
        ThreadFilter {
            to_me: true,
            cc_me: true,
            ..ThreadFilter::default()
        },
        ThreadFilter {
            with_attachment: true,
            ..ThreadFilter::default()
        },
        ThreadFilter {
            since: Some(2_000),
            ..ThreadFilter::default()
        },
        ThreadFilter {
            account_ids: vec!["alice".into()],
            ..ThreadFilter::default()
        },
        ThreadFilter {
            account_ids: vec!["bob".into()],
            since: Some(5_500),
            ..ThreadFilter::default()
        },
        ThreadFilter {
            keep_thread_ids: vec![kept_updates_thread_id],
            ..ThreadFilter::default()
        },
        ThreadFilter {
            flagged: true,
            to_me: true,
            with_attachment: true,
            since: Some(1_000),
            account_ids: vec!["alice".into(), "bob".into()],
            keep_thread_ids: vec![kept_updates_thread_id],
            ..ThreadFilter::default()
        },
    ];

    let all_categories = [
        Category::Primary,
        Category::Transactions,
        Category::Updates,
        Category::Promotions,
    ];

    for scope in scopes {
        for filter in &filters {
            let mut probe_filter = filter.clone();
            probe_filter.unread = true;
            let expected: Vec<Category> = all_categories
                .into_iter()
                .filter(|&category| {
                    !store
                        .list_threads(scope, &probe_filter, Some(category), None, 1)
                        .unwrap()
                        .threads
                        .is_empty()
                })
                .collect();
            let actual = store.unread_categories(scope, filter).unwrap();
            assert_eq!(
                actual, expected,
                "mismatch for scope={scope:?}, filter={filter:?}"
            );
        }
    }
}

#[test]
fn benchmark_unread_categories_vs_four_list_threads_probes() {
    let (store, _directory, inbox, _) = setup();
    seed_large_inbox(&store, inbox, 4_000, 200);

    let default_filter = ThreadFilter::default();
    let unread_filter = unread_only();
    let categories = [
        Category::Primary,
        Category::Transactions,
        Category::Updates,
        Category::Promotions,
    ];

    // Warm up prepared statements and SQLite page cache
    let expected: Vec<Category> = categories
        .into_iter()
        .filter(|&category| {
            !store
                .list_threads(
                    ThreadScope::Unified,
                    &unread_filter,
                    Some(category),
                    None,
                    1,
                )
                .unwrap()
                .threads
                .is_empty()
        })
        .collect();
    let actual = store
        .unread_categories(ThreadScope::Unified, &default_filter)
        .unwrap();
    assert_eq!(actual, expected);

    let iterations = 50;
    let baseline_start = std::time::Instant::now();
    for _ in 0..iterations {
        let mut found = Vec::new();
        for category in categories {
            if !store
                .list_threads(
                    ThreadScope::Unified,
                    &unread_filter,
                    Some(category),
                    None,
                    1,
                )
                .unwrap()
                .threads
                .is_empty()
            {
                found.push(category);
            }
        }
        assert_eq!(found, expected);
    }
    let baseline_elapsed = baseline_start.elapsed();

    let optimized_start = std::time::Instant::now();
    for _ in 0..iterations {
        let found = store
            .unread_categories(ThreadScope::Unified, &default_filter)
            .unwrap();
        assert_eq!(found, expected);
    }
    let optimized_elapsed = optimized_start.elapsed();

    eprintln!(
        "unread_categories benchmark ({iterations} iterations, 4000 threads): \
         4x list_threads(limit=1) = {:.2} ms ({:.3} ms/iter), \
         unread_categories = {:.2} ms ({:.3} ms/iter), \
         speedup = {:.2}x",
        baseline_elapsed.as_secs_f64() * 1000.0,
        baseline_elapsed.as_secs_f64() * 1000.0 / iterations as f64,
        optimized_elapsed.as_secs_f64() * 1000.0,
        optimized_elapsed.as_secs_f64() * 1000.0 / iterations as f64,
        baseline_elapsed.as_secs_f64() / optimized_elapsed.as_secs_f64().max(f64::EPSILON),
    );
    assert!(
        optimized_elapsed < baseline_elapsed,
        "expected unread_categories ({optimized_elapsed:?}) to be faster than 4x list_threads ({baseline_elapsed:?})"
    );
}

fn seed_large_multi_message_inbox(
    store: &Store,
    inbox: i64,
    total_threads: i64,
    messages_per_thread: i64,
    sparse_count: i64,
) {
    let sparse_every = (total_threads / sparse_count).max(1);
    store
        .write(|tx| {
            let mut ins_thread = tx
                .prepare("INSERT INTO thread (id, account_id, root) VALUES (?1, 'alice', ?2)")
                .storage()?;
            let mut ins_email = tx
                .prepare(
                    "INSERT INTO email (id, account_id, thread_id, message_id, subject, from_json, to_json, cc_json, reply_to_json, received_at, is_seen, category)
                     VALUES (?1, 'alice', ?2, ?3, ?4, '[{\"name\":\"Bob\",\"email\":\"bob@example.com\"}]', '[]', '[]', '[]', ?5, ?6, ?7)",
                )
                .storage()?;
            let mut ins_em = tx
                .prepare(
                    "INSERT INTO email_mailbox (mailbox_id, email_id, uid, is_seen) VALUES (?1, ?2, ?2, ?3)",
                )
                .storage()?;
            let mut ins_body = tx
                .prepare(
                    "INSERT INTO email_body (email_id, html, text)
                     VALUES (?1, NULL, 'body text')",
                )
                .storage()?;
            let mut ins_body_meta = tx
                .prepare(
                    "INSERT INTO email_body_meta (email_id, attachments_json, has_remote_content, unsubscribe_json, calendar, bcc_json, last_accessed_at, byte_size)
                     VALUES (?1, '[]', 0, NULL, NULL, '[]', ?2, 9)",
                )
                .storage()?;
            let mut ins_mt = tx
                .prepare(
                    "INSERT INTO mailbox_thread (mailbox_id, thread_id, account_id, unified, latest_email_id, last_received_at, message_count, unread_count, is_flagged, has_attachment, category, bypass_signals)
                     VALUES (?1, ?2, 'alice', 1, ?3, ?4, ?5, ?6, 0, 0, ?7, 0)",
                )
                .storage()?;

            let mut email_id = 0_i64;
            for t in 1..=total_threads {
                let is_sparse = t % sparse_every == 0;
                let category = if is_sparse {
                    Category::Promotions.code()
                } else {
                    Category::Primary.code()
                };
                let is_seen = if is_sparse {
                    i64::from((t / sparse_every) % 2 == 0)
                } else {
                    i64::from(t % 2 == 0)
                };
                let unread_count = 1 - is_seen;
                let root_msg_id = format!("t{t}-m1@x");
                ins_thread.execute(params![t, root_msg_id]).storage()?;

                let mut latest_email_id = 0_i64;
                let mut latest_received_at = 0_i64;
                for m in 1..=messages_per_thread {
                    email_id += 1;
                    let received_at = t * 10_000 + m * 100;
                    let msg_seen = if m == messages_per_thread { is_seen } else { 1 };
                    let msg_id = format!("t{t}-m{m}@x");
                    let subject = format!("Thread {t} Subject");
                    ins_email
                        .execute(params![
                            email_id,
                            t,
                            msg_id,
                            subject,
                            received_at,
                            msg_seen,
                            category
                        ])
                        .storage()?;
                    ins_em
                        .execute(params![inbox, email_id, msg_seen])
                        .storage()?;
                    ins_body.execute(params![email_id]).storage()?;
                    ins_body_meta
                        .execute(params![email_id, received_at])
                        .storage()?;
                    latest_email_id = email_id;
                    latest_received_at = received_at;
                }
                ins_mt
                    .execute(params![
                        inbox,
                        t,
                        latest_email_id,
                        latest_received_at,
                        messages_per_thread,
                        unread_count,
                        category
                    ])
                    .storage()?;
            }
            Ok(())
        })
        .unwrap();
    store
        .write(|tx| {
            tx.execute_batch("ANALYZE;").storage()?;
            Ok(())
        })
        .unwrap();
}

#[test]
#[ignore = "benchmark"]
fn benchmark_list_inbox_items_sparse_category_multi_message() {
    let (store, _directory, inbox, _) = setup();
    // 5,000 threads x 3 messages = 15,000 messages; 2% (100 threads) in Promotions.
    seed_large_multi_message_inbox(&store, inbox, 5_000, 3, 100);

    let iterations = 20;
    let config = BurstBundleConfig::default();
    let measure = |label: &str,
                   scope: ThreadScope,
                   filter: &ThreadFilter,
                   category: Option<Category>,
                   limit: u32| {
        let first = store
            .list_inbox_items(scope, filter, category, None, limit, &config)
            .unwrap();
        let started = std::time::Instant::now();
        for _ in 0..iterations {
            let page = store
                .list_inbox_items(scope, filter, category, None, limit, &config)
                .unwrap();
            assert_eq!(page.raw_thread_count, first.raw_thread_count);
        }
        let elapsed = started.elapsed();
        eprintln!(
            "{label} (limit={limit}): {:.2} ms total ({:.3} ms/call, {} raw threads)",
            elapsed.as_secs_f64() * 1000.0,
            elapsed.as_secs_f64() * 1000.0 / iterations as f64,
            first.raw_thread_count
        );
    };

    let all = ThreadFilter::default();
    let unread = unread_only();

    for limit in [50_u32, 500_u32] {
        measure(
            "unified category=Promotions",
            ThreadScope::Unified,
            &all,
            Some(Category::Promotions),
            limit,
        );
        measure(
            "mailbox category=Promotions",
            ThreadScope::Mailbox(inbox),
            &all,
            Some(Category::Promotions),
            limit,
        );
        measure(
            "unified unread + category=Promotions",
            ThreadScope::Unified,
            &unread,
            Some(Category::Promotions),
            limit,
        );
        measure(
            "mailbox unread + category=Promotions",
            ThreadScope::Mailbox(inbox),
            &unread,
            Some(Category::Promotions),
            limit,
        );
        measure("unified all", ThreadScope::Unified, &all, None, limit);
        measure("unified unread", ThreadScope::Unified, &unread, None, limit);
    }
}

#[test]
fn get_burst_bundle_reloads_beyond_100_newer_threads_and_reflects_live_updates() {
    let (store, _directory, inbox, _) = setup();
    let base_ts: i64 = 1_765_850_000_000;
    let mut batch = Vec::new();

    // Seed an older 4-thread burst bundle
    for i in 0..4u32 {
        batch.push(automated_message(
            10 + i,
            &format!("old-burst-{i}@builds.example.org"),
            ("Build Pipeline", "notifications@builds.example.org"),
            &format!("Build #{i} completed"),
            base_ts + (i as i64) * 60_000,
            Some("Build Pipeline <builds.lists.example.org>"),
            i == 0,
        ));
    }

    // Seed 120 newer unrelated threads so the burst sits well beyond the newest 100 threads
    for i in 0..120u32 {
        batch.push(message(
            100 + i,
            &format!("newer-{i}@example.com"),
            &[],
            base_ts + 60 * 60_000 + (i as i64) * 60_000,
            false,
        ));
    }

    store.insert_messages("alice", inbox, &batch).unwrap();

    let stream_key = "list:builds.lists.example.org";
    let bundle_id = format!("burst:alice:{inbox}:{stream_key}:{base_ts}");

    // Even though the bundle is past the first 100 threads, get_burst_bundle loads all 4 members
    let loaded = store
        .get_burst_bundle(
            "alice",
            inbox,
            stream_key,
            &bundle_id,
            None,
            &BurstBundleConfig::default(),
        )
        .unwrap()
        .expect("expected burst bundle beyond 100 newer threads");

    match loaded {
        InboxListItem::BurstBundle {
            bundle_id: loaded_id,
            stream_key: loaded_stream,
            total_count,
            unread_count,
            threads,
            ..
        } => {
            assert_eq!(loaded_id, bundle_id);
            assert_eq!(loaded_stream, stream_key);
            assert_eq!(total_count, 4);
            assert_eq!(unread_count, 3);
            assert_eq!(threads.len(), 4);
        }
        other => panic!("expected BurstBundle, got {other:?}"),
    }

    // A newly synced thread in the same burst window is included on reload
    store
        .insert_messages(
            "alice",
            inbox,
            &[automated_message(
                500,
                "old-burst-4@builds.example.org",
                ("Build Pipeline", "notifications@builds.example.org"),
                "Build #4 completed",
                base_ts + 4 * 60_000,
                Some("Build Pipeline <builds.lists.example.org>"),
                false,
            )],
        )
        .unwrap();

    let reloaded = store
        .get_burst_bundle(
            "alice",
            inbox,
            stream_key,
            &bundle_id,
            None,
            &BurstBundleConfig::default(),
        )
        .unwrap()
        .expect("expected reloaded burst bundle with new member");

    match reloaded {
        InboxListItem::BurstBundle {
            total_count,
            unread_count,
            threads,
            ..
        } => {
            assert_eq!(total_count, 5);
            assert_eq!(unread_count, 4);
            assert_eq!(threads.len(), 5);
        }
        other => panic!("expected BurstBundle, got {other:?}"),
    }
}

#[test]
fn get_burst_bundle_respects_bypass_unbundled_and_instant_cadence() {
    let (store, _directory, inbox, _) = setup();
    let base_ts: i64 = 1_765_850_000_000;
    let mut batch = Vec::new();
    for i in 0..3u32 {
        batch.push(automated_message(
            10 + i,
            &format!("ci-{i}@builds.example.org"),
            ("Build Pipeline", "notifications@builds.example.org"),
            &format!("Deploy #{i} finished"),
            base_ts + (i as i64) * 60_000,
            Some("Build Pipeline <builds.lists.example.org>"),
            false,
        ));
    }
    // Bypassed OTP message in the same stream/window must be excluded
    batch.push(automated_message(
        20,
        "otp@builds.example.org",
        ("Build Pipeline", "notifications@builds.example.org"),
        "Your verification code is 123456",
        base_ts + 90_000,
        Some("Build Pipeline <builds.lists.example.org>"),
        false,
    ));
    store.insert_messages("alice", inbox, &batch).unwrap();

    let stream_key = "list:builds.lists.example.org";
    let bundle_id = format!("burst:alice:{inbox}:{stream_key}:{base_ts}");

    let bundle = store
        .get_burst_bundle(
            "alice",
            inbox,
            stream_key,
            &bundle_id,
            None,
            &BurstBundleConfig::default(),
        )
        .unwrap()
        .expect("bundle should load");
    match bundle {
        InboxListItem::BurstBundle {
            total_count,
            threads,
            ..
        } => {
            assert_eq!(total_count, 3);
            assert_eq!(threads.len(), 3);
        }
        other => panic!("expected BurstBundle, got {other:?}"),
    }

    // Respects unbundled_bundle_ids
    let unbundled = store
        .get_burst_bundle(
            "alice",
            inbox,
            stream_key,
            &bundle_id,
            None,
            &BurstBundleConfig {
                unbundled_bundle_ids: vec![bundle_id.clone()],
                ..BurstBundleConfig::default()
            },
        )
        .unwrap();
    assert!(unbundled.is_none());

    // Respects canonical stream_unbundle_key in unbundled_bundle_ids
    let canonical_unbundle_key = stream_unbundle_key("alice", inbox, stream_key);
    let canonical_unbundled = store
        .get_burst_bundle(
            "alice",
            inbox,
            stream_key,
            &bundle_id,
            None,
            &BurstBundleConfig {
                unbundled_bundle_ids: vec![canonical_unbundle_key],
                ..BurstBundleConfig::default()
            },
        )
        .unwrap();
    assert!(canonical_unbundled.is_none());

    // Respects instant_stream_rules (both global and account-scoped)
    let instant = store
        .get_burst_bundle(
            "alice",
            inbox,
            stream_key,
            &bundle_id,
            None,
            &BurstBundleConfig {
                instant_stream_rules: vec![mail_model::InstantStreamRule {
                    account_id: Some("alice".into()),
                    stream_key: stream_key.to_owned(),
                }],
                ..BurstBundleConfig::default()
            },
        )
        .unwrap();
    assert!(instant.is_none());

    // Instant rule for a different account does NOT suppress alice's bundle
    let other_account_instant = store
        .get_burst_bundle(
            "alice",
            inbox,
            stream_key,
            &bundle_id,
            None,
            &BurstBundleConfig {
                instant_stream_rules: vec![mail_model::InstantStreamRule {
                    account_id: Some("bob".into()),
                    stream_key: stream_key.to_owned(),
                }],
                ..BurstBundleConfig::default()
            },
        )
        .unwrap();
    assert!(other_account_instant.is_some());

    // Wrong account or unknown bundle_id returns None
    assert!(
        store
            .get_burst_bundle(
                "other-account",
                inbox,
                stream_key,
                &bundle_id,
                None,
                &BurstBundleConfig::default(),
            )
            .unwrap()
            .is_none()
    );
    assert!(
        store
            .get_burst_bundle(
                "alice",
                inbox,
                stream_key,
                "burst:alice:1:list:builds.lists.example.org:999",
                None,
                &BurstBundleConfig::default(),
            )
            .unwrap()
            .is_none()
    );
}

#[test]
fn burst_paths_exclude_all_persisted_bypass_signal_bits() {
    let (store, _directory, inbox, _) = setup();
    let base_ts: i64 = 1_765_860_000_000;
    let mut batch = Vec::new();
    for i in 0..6u32 {
        batch.push(automated_message(
            100 + i,
            &format!("msg-{i}@builds.example.org"),
            ("Build Pipeline", "notifications@builds.example.org"),
            &format!("Routine status update #{i}"),
            base_ts + (i as i64) * 60_000,
            Some("Build Pipeline <builds.lists.example.org>"),
            false,
        ));
    }
    store.insert_messages("alice", inbox, &batch).unwrap();

    // Manually persist otp_code, security_alert, and human_correspondent bits on 3 threads
    // whose subject and preview are completely benign.
    let conn = store.read();
    let thread_ids: Vec<i64> = {
        let mut stmt = conn
            .prepare("SELECT thread_id FROM mailbox_thread WHERE mailbox_id = ?1 ORDER BY last_received_at ASC")
            .unwrap();
        stmt.query_map(params![inbox], |row| row.get(0))
            .unwrap()
            .collect::<rusqlite::Result<_>>()
            .unwrap()
    };
    assert_eq!(thread_ids.len(), 6);
    drop(conn);

    let bypass_cases = [
        (
            thread_ids[3],
            BypassSignals {
                otp_code: true,
                ..BypassSignals::default()
            }
            .bits(),
        ),
        (
            thread_ids[4],
            BypassSignals {
                security_alert: true,
                ..BypassSignals::default()
            }
            .bits(),
        ),
        (
            thread_ids[5],
            BypassSignals {
                human_correspondent: true,
                ..BypassSignals::default()
            }
            .bits(),
        ),
    ];
    store
        .write(|tx| {
            for (tid, bits) in bypass_cases {
                tx.execute(
                    "UPDATE mailbox_thread SET bypass_signals = ?1 WHERE mailbox_id = ?2 AND thread_id = ?3",
                    params![bits, inbox, tid],
                )
                .storage()?;
            }
            Ok(())
        })
        .unwrap();

    let stream_key = "list:builds.lists.example.org";
    let bundle_id = format!("burst:alice:{inbox}:{stream_key}:{base_ts}");

    // 1. list_inbox_items must bundle only the 3 clean threads and keep the 3 bypassed threads single
    let page = store
        .list_inbox_items(
            ThreadScope::Mailbox(inbox),
            &ThreadFilter::default(),
            None,
            None,
            50,
            &BurstBundleConfig::default(),
        )
        .unwrap();
    let bundled_ids: Vec<i64> = page
        .items
        .iter()
        .filter_map(|item| match item {
            InboxListItem::BurstBundle { threads, .. } => {
                Some(threads.iter().map(|t| t.thread_id).collect::<Vec<_>>())
            }
            InboxListItem::SingleThread { .. } => None,
        })
        .flatten()
        .collect();
    assert_eq!(bundled_ids.len(), 3);
    for (tid, _) in bypass_cases {
        assert!(
            !bundled_ids.contains(&tid),
            "bypassed thread {tid} must not be bundled in list_inbox_items"
        );
    }

    // 2. get_burst_bundle must also exclude the 3 bypassed threads
    let bundle = store
        .get_burst_bundle(
            "alice",
            inbox,
            stream_key,
            &bundle_id,
            None,
            &BurstBundleConfig::default(),
        )
        .unwrap()
        .expect("clean 3-thread bundle should still resolve");
    match bundle {
        InboxListItem::BurstBundle { threads, .. } => {
            assert_eq!(threads.len(), 3);
            for (tid, _) in bypass_cases {
                assert!(
                    !threads.iter().any(|t| t.thread_id == tid),
                    "bypassed thread {tid} must not appear in get_burst_bundle"
                );
            }
        }
        other => panic!("expected BurstBundle, got {other:?}"),
    }
}

#[test]
fn unified_inbox_scopes_instant_stream_rules_by_account() {
    let (store, _directory, alice_inbox, _) = setup();
    store.insert_account(&test_support::account("bob")).unwrap();
    store
        .replace_mailboxes(
            "bob",
            &[RemoteMailbox {
                remote_name: "INBOX".into(),
                name: "INBOX".into(),
                depth: 0,
                role: Some(MailboxRole::Inbox),
                selectable: true,
            }],
        )
        .unwrap();
    let bob_inbox = store.list_mailboxes(Some("bob")).unwrap()[0].id;

    let base_ts: i64 = 1_765_870_000_000;
    let stream_key = "list:builds.lists.example.org";
    let mut alice_msgs = Vec::new();
    let mut bob_msgs = Vec::new();
    for i in 0..3u32 {
        alice_msgs.push(automated_message(
            200 + i,
            &format!("alice-ci-{i}@builds.example.org"),
            ("Build Pipeline", "notifications@builds.example.org"),
            &format!("Alice Deploy #{i}"),
            base_ts + (i as i64) * 60_000,
            Some("Build Pipeline <builds.lists.example.org>"),
            false,
        ));
        bob_msgs.push(automated_message(
            300 + i,
            &format!("bob-ci-{i}@builds.example.org"),
            ("Build Pipeline", "notifications@builds.example.org"),
            &format!("Bob Deploy #{i}"),
            base_ts + (i as i64) * 60_000 + 10_000,
            Some("Build Pipeline <builds.lists.example.org>"),
            false,
        ));
    }
    store
        .insert_messages("alice", alice_inbox, &alice_msgs)
        .unwrap();
    store.insert_messages("bob", bob_inbox, &bob_msgs).unwrap();

    // Only alice has INSTANT for this stream; bob must remain bundled in Unified Inbox.
    let config = BurstBundleConfig {
        instant_stream_rules: vec![mail_model::InstantStreamRule {
            account_id: Some("alice".into()),
            stream_key: stream_key.into(),
        }],
        ..BurstBundleConfig::default()
    };

    let page = store
        .list_inbox_items(
            ThreadScope::Unified,
            &ThreadFilter::default(),
            None,
            None,
            50,
            &config,
        )
        .unwrap();

    let bundles: Vec<(&str, u32)> = page
        .items
        .iter()
        .filter_map(|item| match item {
            InboxListItem::BurstBundle {
                account_id,
                total_count,
                ..
            } => Some((account_id.as_str(), *total_count)),
            InboxListItem::SingleThread { .. } => None,
        })
        .collect();
    assert_eq!(bundles, vec![("bob", 3)]);
    let alice_singles = page
        .items
        .iter()
        .filter(|item| matches!(item, InboxListItem::SingleThread { thread } if thread.account_id == "alice"))
        .count();
    assert_eq!(alice_singles, 3);
}

#[test]
fn get_burst_bundle_excludes_non_latest_otp_security_and_human_correspondent_bypass_signals() {
    let (store, _directory, inbox, _) = setup();
    let base_ts: i64 = 1_765_895_000_000;

    // Override senders to Updates so thread categories are not Primary,
    // isolating bypass_signals.{otp_code, security_alert, human_correspondent}.
    store
        .set_sender_category("notify@ops.example", Category::Updates)
        .unwrap();
    store
        .set_sender_category("colleague@example.com", Category::Updates)
        .unwrap();

    let mut batch = Vec::new();

    // 3 routine automated threads eligible for a burst bundle
    for i in 0..3u32 {
        batch.push(automated_message(
            10 + i,
            &format!("routine-{i}@ops.example"),
            ("Ops", "notify@ops.example"),
            &format!("Pipeline run #{i} completed"),
            base_ts + i64::from(i) * 60_000,
            Some("<ops.example>"),
            false,
        ));
    }

    // Thread 1: non-latest message has otp_code, latest reply is routine
    batch.push(automated_message(
        20,
        "otp-root@ops.example",
        ("Ops", "notify@ops.example"),
        "Your verification code is 482910",
        base_ts + 10_000,
        Some("<ops.example>"),
        false,
    ));
    let mut otp_followup = automated_message(
        21,
        "otp-reply@ops.example",
        ("Ops", "notify@ops.example"),
        "Pipeline note",
        base_ts + 200_000,
        Some("<ops.example>"),
        false,
    );
    otp_followup.headers.references = vec!["otp-root@ops.example".into()];
    batch.push(otp_followup);

    // Thread 2: non-latest message has security_alert, latest reply is routine
    batch.push(automated_message(
        30,
        "sec-root@ops.example",
        ("Ops", "notify@ops.example"),
        "Security alert: suspicious login detected",
        base_ts + 20_000,
        Some("<ops.example>"),
        false,
    ));
    let mut sec_followup = automated_message(
        31,
        "sec-reply@ops.example",
        ("Ops", "notify@ops.example"),
        "Follow-up log",
        base_ts + 260_000,
        Some("<ops.example>"),
        false,
    );
    sec_followup.headers.references = vec!["sec-root@ops.example".into()];
    batch.push(sec_followup);

    // Thread 3: non-latest message has human_correspondent (same-domain colleague),
    // latest reply is a routine automated message in the same stream
    let mut human_root = message(40, "human-root@ops.example", &[], base_ts + 30_000, false);
    human_root.headers.from = vec![Address {
        name: Some("Colleague".into()),
        email: "colleague@example.com".into(),
    }];
    human_root.headers.subject = Some("Quick deploy check".into());
    batch.push(human_root);
    let mut human_followup = automated_message(
        41,
        "human-reply@ops.example",
        ("Ops", "notify@ops.example"),
        "Automated status ping",
        base_ts + 320_000,
        Some("<ops.example>"),
        false,
    );
    human_followup.headers.references = vec!["human-root@ops.example".into()];
    batch.push(human_followup);

    store.insert_messages("alice", inbox, &batch).unwrap();

    let page = store
        .list_inbox_items(
            ThreadScope::Mailbox(inbox),
            &ThreadFilter::default(),
            None,
            None,
            50,
            &BurstBundleConfig::default(),
        )
        .unwrap();

    assert_eq!(page.raw_thread_count, 6);
    assert_eq!(page.items.len(), 4);

    let mut list_bundle: Option<(String, String, Vec<i64>)> = None;
    let mut single_threads = Vec::new();
    for item in &page.items {
        match item {
            InboxListItem::BurstBundle {
                bundle_id,
                stream_key,
                threads,
                ..
            } => {
                list_bundle = Some((
                    bundle_id.clone(),
                    stream_key.clone(),
                    threads.iter().map(|t| t.thread_id).collect(),
                ));
            }
            InboxListItem::SingleThread { thread } => {
                single_threads.push(thread.as_ref());
            }
        }
    }

    let (bundle_id, stream_key, expected_thread_ids) =
        list_bundle.expect("expected BurstBundle from list_inbox_items");
    assert_eq!(expected_thread_ids.len(), 3);
    assert_eq!(single_threads.len(), 3);
    assert!(
        single_threads
            .iter()
            .all(|t| t.category != Category::Primary)
    );
    assert!(single_threads.iter().any(|t| t.bypass_signals.otp_code));
    assert!(
        single_threads
            .iter()
            .any(|t| t.bypass_signals.security_alert)
    );
    assert!(
        single_threads
            .iter()
            .any(|t| t.bypass_signals.human_correspondent)
    );

    let loaded = store
        .get_burst_bundle(
            "alice",
            inbox,
            &stream_key,
            &bundle_id,
            None,
            &BurstBundleConfig::default(),
        )
        .unwrap()
        .expect("expected BurstBundle from get_burst_bundle");

    match loaded {
        InboxListItem::BurstBundle {
            bundle_id: loaded_id,
            total_count,
            threads,
            ..
        } => {
            assert_eq!(loaded_id, bundle_id);
            assert_eq!(total_count, 3);
            let loaded_thread_ids: Vec<i64> = threads.iter().map(|t| t.thread_id).collect();
            assert_eq!(loaded_thread_ids, expected_thread_ids);
        }
        other => panic!("expected BurstBundle, got {other:?}"),
    }
}

#[test]
fn get_burst_bundle_query_plan_uses_stream_index_and_mailbox_thread_pk() {
    let (store, _directory, inbox, _) = setup();
    let base_ts: i64 = 1_765_850_000_000;
    let mut batch = Vec::new();
    for stream_idx in 0..10u32 {
        for i in 0..20u32 {
            let uid = 1 + stream_idx * 100 + i;
            batch.push(automated_message(
                uid,
                &format!("eqp-{stream_idx}-{i}@stream{stream_idx}.example.org"),
                (
                    &format!("Stream {stream_idx}"),
                    &format!("notify@stream{stream_idx}.example.org"),
                ),
                &format!("Event {i}"),
                base_ts + (i as i64) * 60_000,
                Some(&format!(
                    "Stream {stream_idx} <s{stream_idx}.lists.example.org>"
                )),
                false,
            ));
        }
    }
    store.insert_messages("alice", inbox, &batch).unwrap();

    let sql = get_burst_bundle_sql(None);
    let stream_key = "list:s0.lists.example.org";
    let min_last_received_at = base_ts - 3_600_000;

    let assert_plan = |label: &str| {
        let connection = store.read();
        let mut stmt = connection
            .prepare(&format!("EXPLAIN QUERY PLAN {sql}"))
            .unwrap();
        let plan = stmt
            .query_map(
                params![inbox, "alice", stream_key, min_last_received_at],
                |row| row.get::<_, String>(3),
            )
            .unwrap()
            .collect::<rusqlite::Result<Vec<_>>>()
            .unwrap();

        assert!(
            uses_exact_index(&plan, "email_account_stream_received"),
            "{label}: expected email_account_stream_received in plan, got: {plan:?}"
        );
        let email_pos = plan
            .iter()
            .position(|line| line.contains("email_account_stream_received"))
            .unwrap();
        let mt_pos = plan
            .iter()
            .position(|line| {
                line.contains("SEARCH mt USING")
                    && (line.contains("sqlite_autoindex_mailbox_thread_1")
                        || line.contains("PRIMARY KEY"))
            })
            .unwrap_or_else(|| {
                panic!("{label}: expected SEARCH mt USING primary key in plan, got: {plan:?}")
            });
        assert!(
            email_pos < mt_pos,
            "{label}: expected email index search to drive before mailbox_thread probe, got: {plan:?}"
        );
        assert!(
            !plan
                .iter()
                .any(|line| line.contains("mailbox_thread_by_date")),
            "{label}: unexpected mailbox_thread_by_date scan in plan: {plan:?}"
        );
    };

    // Must hold even before ANALYZE has run (enforced via CROSS JOIN)
    assert_plan("before ANALYZE");

    store
        .write(|tx| {
            tx.execute_batch("ANALYZE;").storage()?;
            Ok(())
        })
        .unwrap();
    assert_plan("after ANALYZE");
}

#[test]
fn get_burst_bundle_handles_malformed_ids_boundaries_legacy_nulls_and_chunked_attachments() {
    let (store, _directory, inbox, _) = setup();
    let base_ts: i64 = 1_765_850_000_000;
    let stream_key = "list:builds.lists.example.org";
    let config = BurstBundleConfig {
        window_ms: 15 * 60_000,
        min_threads: 3,
        ..BurstBundleConfig::default()
    };

    // Seed an initial 3-thread cluster at [base_ts, base_ts + 2m]
    // plus a newer cluster in the same stream that sits past window_ms
    let mut batch = Vec::new();
    for i in 0..3u32 {
        batch.push(automated_message(
            10 + i,
            &format!("cluster-a-{i}@builds.example.org"),
            ("Build Pipeline", "notifications@builds.example.org"),
            &format!("Build A#{i}"),
            base_ts + (i as i64) * 60_000,
            Some("Build Pipeline <builds.lists.example.org>"),
            false,
        ));
    }
    // Newer cluster starting at base_ts + 30m (depends on no upper cap to separate correctly)
    for i in 0..3u32 {
        batch.push(automated_message(
            30 + i,
            &format!("cluster-b-{i}@builds.example.org"),
            ("Build Pipeline", "notifications@builds.example.org"),
            &format!("Build B#{i}"),
            base_ts + 30 * 60_000 + (i as i64) * 60_000,
            Some("Build Pipeline <builds.lists.example.org>"),
            false,
        ));
    }
    store.insert_messages("alice", inbox, &batch).unwrap();

    // Malformed / mismatched bundle_ids return None immediately
    for bad_id in [
        "",
        "not-a-burst-id",
        &format!("burst:bob:{inbox}:{stream_key}:{base_ts}"),
        &format!("burst:alice:{}:{stream_key}:{base_ts}", inbox + 99),
        &format!("burst:alice:{inbox}:list:other.example.org:{base_ts}"),
        &format!("burst:alice:{inbox}:{stream_key}:not-a-number"),
    ] {
        assert!(
            store
                .get_burst_bundle("alice", inbox, stream_key, bad_id, None, &config)
                .unwrap()
                .is_none(),
            "expected None for invalid bundle_id {bad_id:?}"
        );
    }

    let original_bundle_id = format!("burst:alice:{inbox}:{stream_key}:{base_ts}");
    let loaded = store
        .get_burst_bundle(
            "alice",
            inbox,
            stream_key,
            &original_bundle_id,
            None,
            &config,
        )
        .unwrap()
        .expect("expected initial cluster A");
    match loaded {
        InboxListItem::BurstBundle { total_count, .. } => assert_eq!(total_count, 3),
        other => panic!("expected BurstBundle, got {other:?}"),
    }

    // Older-boundary sensitivity: inserting a thread slightly older than base_ts (within window_ms
    // of window_end = base_ts + 2m) shifts the cluster's window_start earlier.
    let shifted_start = base_ts - 60_000;
    store
        .insert_messages(
            "alice",
            inbox,
            &[automated_message(
                25,
                "cluster-a-older@builds.example.org",
                ("Build Pipeline", "notifications@builds.example.org"),
                "Build A older",
                shifted_start,
                Some("Build Pipeline <builds.lists.example.org>"),
                false,
            )],
        )
        .unwrap();

    assert!(
        store
            .get_burst_bundle(
                "alice",
                inbox,
                stream_key,
                &original_bundle_id,
                None,
                &config,
            )
            .unwrap()
            .is_none(),
        "stale bundle_id must return None once an older thread shifts window_start"
    );
    let shifted_bundle_id = format!("burst:alice:{inbox}:{stream_key}:{shifted_start}");
    let shifted = store
        .get_burst_bundle(
            "alice",
            inbox,
            stream_key,
            &shifted_bundle_id,
            None,
            &config,
        )
        .unwrap()
        .expect("expected shifted cluster A with 4 members");
    match shifted {
        InboxListItem::BurstBundle { total_count, .. } => assert_eq!(total_count, 4),
        other => panic!("expected BurstBundle, got {other:?}"),
    }

    // Legacy fallback: clearing e.stream_key to NULL simulates un-backfilled pre-migration rows.
    store
        .write(|tx| {
            tx.execute("UPDATE email SET stream_key = NULL", [])
                .storage()?;
            Ok(())
        })
        .unwrap();
    let legacy_loaded = store
        .get_burst_bundle(
            "alice",
            inbox,
            stream_key,
            &shifted_bundle_id,
            None,
            &config,
        )
        .unwrap()
        .expect("expected legacy fallback to recover bundle with NULL stream_key");
    match legacy_loaded {
        InboxListItem::BurstBundle { total_count, .. } => assert_eq!(total_count, 4),
        other => panic!("expected BurstBundle, got {other:?}"),
    }

    // Chunked attachment hydration: >500 threads with attachments in a single stream must succeed
    // without exceeding SQLite's parameter limit.
    let chunk_stream_key = "list:reports.lists.example.org";
    let chunk_base_ts = base_ts + 120 * 60_000;
    let total_chunk_threads = 520u32;
    let mut chunk_batch = Vec::with_capacity(total_chunk_threads as usize);
    for i in 0..total_chunk_threads {
        let mut msg = automated_message(
            1_000 + i,
            &format!("report-{i}@reports.example.org"),
            ("Reports", "noreply@reports.example.org"),
            &format!("Daily report #{i}"),
            chunk_base_ts + (i as i64) * 1_000,
            Some("Reports <reports.lists.example.org>"),
            false,
        );
        msg.headers.has_attachment = true;
        chunk_batch.push(msg);
    }
    store.insert_messages("alice", inbox, &chunk_batch).unwrap();
    store
        .write(|tx| {
            tx.execute(
                "INSERT INTO email_body (email_id, html, text)
                 SELECT e.id, NULL, 'body'
                 FROM email e
                 WHERE e.stream_key = ?1",
                params![chunk_stream_key],
            )
            .storage()?;
            tx.execute(
                "INSERT INTO email_body_meta (email_id, attachments_json, has_remote_content)
                 SELECT e.id,
                   '[{\"index\":0,\"filename\":\"report.pdf\",\"mime_type\":\"application/pdf\",\"size\":128}]',
                   0
                 FROM email e
                 WHERE e.stream_key = ?1",
                params![chunk_stream_key],
            )
            .storage()?;
            Ok(())
        })
        .unwrap();

    let chunk_bundle_id = format!("burst:alice:{inbox}:{chunk_stream_key}:{chunk_base_ts}");
    let chunk_bundle = store
        .get_burst_bundle(
            "alice",
            inbox,
            chunk_stream_key,
            &chunk_bundle_id,
            None,
            &BurstBundleConfig {
                window_ms: 60 * 60_000,
                min_threads: 3,
                ..BurstBundleConfig::default()
            },
        )
        .unwrap()
        .expect("expected 520-thread bundle with chunked attachment hydration");
    match chunk_bundle {
        InboxListItem::BurstBundle {
            total_count,
            threads,
            ..
        } => {
            assert_eq!(total_count, total_chunk_threads);
            assert_eq!(threads.len(), total_chunk_threads as usize);
            assert!(
                threads
                    .iter()
                    .all(|t| t.attachments.len() == 1 && t.attachments[0].filename == "report.pdf"),
                "every thread in the >500-thread stream should have its attachment hydrated"
            );
        }
        other => panic!("expected BurstBundle, got {other:?}"),
    }
}

#[test]
fn get_burst_bundle_scale_correctness_and_latency() {
    let (store, _directory, inbox, _) = setup();
    let base_ts: i64 = 1_765_850_000_000;
    let stream_count = 40u32;
    let threads_per_stream = 150u32;
    let target_stream_idx = 17u32;
    let target_stream_key = format!("list:s{target_stream_idx}.lists.example.org");
    let target_window_start = base_ts + 20 * 60_000;

    let mut batch = Vec::with_capacity((stream_count * threads_per_stream + 10) as usize);
    let mut uid = 1u32;

    // Seed 6,000 non-primary threads across 40 streams
    for s in 0..stream_count {
        let list_header = format!("Stream {s} <s{s}.lists.example.org>");
        let sender_email = format!("notify@s{s}.example.org");
        let sender_name = format!("Stream {s}");
        for i in 0..threads_per_stream {
            // Keep target stream's background threads well outside the target burst window
            let ts = if s == target_stream_idx {
                base_ts - ((i as i64) + 10) * 60 * 60_000
            } else {
                base_ts + (i as i64) * 30_000
            };
            batch.push(automated_message(
                uid,
                &format!("bg-{s}-{i}@example.org"),
                (&sender_name, &sender_email),
                &format!("Background update {s}-{i}"),
                ts,
                Some(&list_header),
                i % 3 == 0,
            ));
            uid += 1;
        }
    }

    // Seed a 5-thread target burst + 1 bypassed OTP message inside the target window
    let target_list_header =
        format!("Stream {target_stream_idx} <s{target_stream_idx}.lists.example.org>");
    let target_sender_email = format!("notify@s{target_stream_idx}.example.org");
    let target_sender_name = format!("Stream {target_stream_idx}");
    for i in 0..5u32 {
        batch.push(automated_message(
            uid,
            &format!("target-burst-{i}@example.org"),
            (&target_sender_name, &target_sender_email),
            &format!("Target deploy #{i}"),
            target_window_start + (i as i64) * 60_000,
            Some(&target_list_header),
            i == 0,
        ));
        uid += 1;
    }
    batch.push(automated_message(
        uid,
        "target-otp@example.org",
        (&target_sender_name, &target_sender_email),
        "Your verification code is 654321",
        target_window_start + 90_000,
        Some(&target_list_header),
        false,
    ));
    uid += 1;
    let mut flagged_bypass = automated_message(
        uid,
        "target-flagged@example.org",
        (&target_sender_name, &target_sender_email),
        "Target deploy flagged",
        target_window_start + 150_000,
        Some(&target_list_header),
        false,
    );
    flagged_bypass.flags.flagged = true;
    batch.push(flagged_bypass);

    store.insert_messages("alice", inbox, &batch).unwrap();

    let config = BurstBundleConfig {
        window_ms: 15 * 60_000,
        min_threads: 3,
        ..BurstBundleConfig::default()
    };
    let bundle_id = format!("burst:alice:{inbox}:{target_stream_key}:{target_window_start}");

    // Verify exact bundle membership and bypass exclusion
    let bundle = store
        .get_burst_bundle(
            "alice",
            inbox,
            &target_stream_key,
            &bundle_id,
            None,
            &config,
        )
        .unwrap()
        .expect("expected target burst bundle at scale");
    let expected_thread_ids: Vec<i64> = match &bundle {
        InboxListItem::BurstBundle {
            total_count,
            unread_count,
            threads,
            ..
        } => {
            assert_eq!(*total_count, 5);
            assert_eq!(*unread_count, 4);
            assert_eq!(threads.len(), 5);
            assert!(
                threads.iter().all(|t| !t
                    .latest
                    .subject
                    .as_deref()
                    .unwrap_or("")
                    .contains("654321")),
                "OTP bypass thread must be excluded from bundle"
            );
            threads.iter().map(|t| t.thread_id).collect()
        }
        other => panic!("expected BurstBundle, got {other:?}"),
    };

    // Verify identical membership against the legacy full-mailbox scan
    let connection = store.read();
    let legacy_sql = get_burst_bundle_legacy_fallback_sql(None);
    let min_last_received_at = target_window_start.saturating_sub(config.window_ms.max(60_000));
    let mut legacy_stmt = connection.prepare(&legacy_sql).unwrap();
    let legacy_entries: Vec<RawBurstEntry> = legacy_stmt
        .query_map(
            params![inbox, "alice", min_last_received_at],
            map_raw_burst_entry,
        )
        .unwrap()
        .collect::<rusqlite::Result<_>>()
        .unwrap();
    let legacy_bundle = resolve_burst_bundle_from_entries(
        &connection,
        legacy_entries,
        &target_stream_key,
        &bundle_id,
        config.window_ms.max(60_000),
        config.min_threads.max(2) as usize,
    )
    .unwrap()
    .expect("expected legacy scan to find identical bundle");
    match legacy_bundle {
        InboxListItem::BurstBundle { threads, .. } => {
            let legacy_ids: Vec<i64> = threads.iter().map(|t| t.thread_id).collect();
            assert_eq!(expected_thread_ids, legacy_ids);
        }
        other => panic!("expected BurstBundle, got {other:?}"),
    }

    // Measure before-and-after SQL + row-mapping latency
    let indexed_sql = get_burst_bundle_sql(None);
    let mut indexed_stmt = connection.prepare(&indexed_sql).unwrap();
    let mut legacy_times = Vec::new();
    let mut indexed_times = Vec::new();
    for _ in 0..5 {
        let start = std::time::Instant::now();
        let rows: Vec<RawBurstEntry> = legacy_stmt
            .query_map(
                params![inbox, "alice", min_last_received_at],
                map_raw_burst_entry,
            )
            .unwrap()
            .collect::<rusqlite::Result<_>>()
            .unwrap();
        std::hint::black_box(rows.len());
        legacy_times.push(start.elapsed());

        let start = std::time::Instant::now();
        let rows: Vec<RawBurstEntry> = indexed_stmt
            .query_map(
                params![inbox, "alice", &target_stream_key, min_last_received_at],
                map_raw_burst_entry,
            )
            .unwrap()
            .collect::<rusqlite::Result<_>>()
            .unwrap();
        assert_eq!(
            rows.len(),
            5,
            "indexed query should fetch only the 5 in-window non-primary, non-bypassed target stream rows"
        );
        indexed_times.push(start.elapsed());
    }
    legacy_times.sort();
    indexed_times.sort();
    let legacy_median = legacy_times[legacy_times.len() / 2];
    let indexed_median = indexed_times[indexed_times.len() / 2];
    eprintln!(
        "[BENCH get_burst_bundle 6000 threads] legacy_median={legacy_median:?} indexed_median={indexed_median:?}"
    );
    assert!(
        indexed_median < legacy_median,
        "expected indexed SQL ({indexed_median:?}) to be faster than legacy scan ({legacy_median:?})"
    );
}

#[test]
fn get_burst_bundle_scopes_to_category_matching_list_inbox_items() {
    let (store, _directory, inbox, _) = setup();
    let base_ts: i64 = 1_765_880_000_000;
    let mut batch = Vec::new();
    for i in 0..3u32 {
        batch.push(automated_message(
            10 + i,
            &format!("upd-{i}@stitch.example.org"),
            ("google-labs-stitch[bot]", "notifications@github.com"),
            &format!("Re: [repo] feat #{i}"),
            base_ts + (i as i64) * 60_000,
            Some("repo <repo.github.com>"),
            false,
        ));
    }
    // Same stream within the burst window, but categorized as Promotions instead of Updates.
    batch.push(automated_message(
        99,
        "promo-bridge@stitch.example.org",
        ("google-labs-stitch[bot]", "notifications@github.com"),
        "Weekly digest promo",
        base_ts - 60_000,
        Some("repo <repo.github.com>"),
        false,
    ));
    store.insert_messages("alice", inbox, &batch).unwrap();

    // Force the 3 threads into Updates and the older bridging thread into Promotions.
    store
        .write(|tx| {
            tx.execute(
                "UPDATE email SET category = ?1 WHERE message_id LIKE 'upd-%'",
                [Category::Updates.code()],
            )
            .storage()?;
            tx.execute(
                "UPDATE email SET category = ?1 WHERE message_id = 'promo-bridge@stitch.example.org'",
                [Category::Promotions.code()],
            )
            .storage()?;
            tx.execute(
                "UPDATE mailbox_thread SET category = ?1
                 WHERE latest_email_id IN (SELECT id FROM email WHERE message_id LIKE 'upd-%')",
                [Category::Updates.code()],
            )
            .storage()?;
            tx.execute(
                "UPDATE mailbox_thread SET category = ?1
                 WHERE latest_email_id IN (SELECT id FROM email WHERE message_id = 'promo-bridge@stitch.example.org')",
                [Category::Promotions.code()],
            )
            .storage()?;
            Ok(())
        })
        .unwrap();

    let config = BurstBundleConfig::default();
    let page = store
        .list_inbox_items(
            ThreadScope::Mailbox(inbox),
            &ThreadFilter::default(),
            Some(Category::Updates),
            None,
            50,
            &config,
        )
        .unwrap();
    let (bundle_id, stream_key) = page
        .items
        .into_iter()
        .find_map(|item| match item {
            InboxListItem::BurstBundle {
                bundle_id,
                stream_key,
                total_count,
                ..
            } => {
                assert_eq!(total_count, 3);
                Some((bundle_id, stream_key))
            }
            _ => None,
        })
        .expect("expected Updates burst bundle");

    // Without category filtering, the Promotions thread shifts window_start and breaks the lookup.
    assert!(
        store
            .get_burst_bundle("alice", inbox, &stream_key, &bundle_id, None, &config)
            .unwrap()
            .is_none()
    );

    // Passing the originating category matches list_inbox_items identically.
    let loaded = store
        .get_burst_bundle(
            "alice",
            inbox,
            &stream_key,
            &bundle_id,
            Some(Category::Updates),
            &config,
        )
        .unwrap()
        .expect("expected Updates burst bundle when category is passed");
    match loaded {
        InboxListItem::BurstBundle {
            bundle_id: loaded_id,
            total_count,
            threads,
            ..
        } => {
            assert_eq!(loaded_id, bundle_id);
            assert_eq!(total_count, 3);
            assert_eq!(threads.len(), 3);
            assert!(threads.iter().all(|t| t.category == Category::Updates));
        }
        other => panic!("expected BurstBundle, got {other:?}"),
    }
}

#[test]
fn get_burst_bundle_query_plan_bounds_stream_received_at_and_unions_reminder() {
    let (store, _directory, inbox, _) = setup();
    let base_ts: i64 = 1_765_850_000_000;
    let stream_key = "list:s0.lists.example.org";

    store
        .write(|tx| {
            let mut ins_thread = tx
                .prepare("INSERT INTO thread (id, account_id, root) VALUES (?1, 'alice', ?2)")
                .storage()?;
            let mut ins_email = tx
                .prepare(
                    "INSERT INTO email (id, account_id, thread_id, message_id, subject, from_json, to_json, cc_json, reply_to_json, received_at, is_seen, category, stream_key, list_id)
                     VALUES (?1, 'alice', ?1, ?2, 'Update', '[{\"name\":\"Stream\",\"email\":\"notify@s0.example.org\"}]', '[]', '[]', '[]', ?3, 0, ?4, ?5, '<s0.lists.example.org>')",
                )
                .storage()?;
            let mut ins_em = tx
                .prepare(
                    "INSERT INTO email_mailbox (mailbox_id, email_id, uid, is_seen) VALUES (?1, ?2, ?2, 0)",
                )
                .storage()?;
            let mut ins_mt = tx
                .prepare(
                    "INSERT INTO mailbox_thread (mailbox_id, thread_id, account_id, unified, latest_email_id, last_received_at, message_count, unread_count, is_flagged, has_attachment, category, bypass_signals)
                     VALUES (?1, ?2, 'alice', 1, ?2, ?3, 1, 1, 0, 0, ?4, 0)",
                )
                .storage()?;
            for i in 1..=500i64 {
                let ts = base_ts - i * 60_000;
                ins_thread
                    .execute(params![i, format!("eqp-bound-{i}@s0.example.org")])
                    .storage()?;
                ins_email
                    .execute(params![
                        i,
                        format!("eqp-bound-{i}@s0.example.org"),
                        ts,
                        Category::Updates.code(),
                        stream_key,
                    ])
                    .storage()?;
                ins_em.execute(params![inbox, i]).storage()?;
                ins_mt
                    .execute(params![inbox, i, ts, Category::Updates.code()])
                    .storage()?;
            }
            tx.execute(
                "INSERT INTO reminder (email_id, remind_at, surfaced_at) VALUES (500, ?1, ?1)",
                params![base_ts],
            )
            .storage()?;
            tx.execute_batch("ANALYZE;").storage()?;
            Ok(())
        })
        .unwrap();

    let min_last_received_at = base_ts - 15 * 60_000;
    let connection = store.read();

    for category in [None, Some(Category::Updates)] {
        let sql = get_burst_bundle_sql(category);
        let mut stmt = connection
            .prepare(&format!("EXPLAIN QUERY PLAN {sql}"))
            .unwrap();
        let map_plan = |row: &rusqlite::Row<'_>| row.get::<_, String>(3);
        let plan: Vec<String> = match category {
            Some(cat) => stmt.query_map(
                params![inbox, "alice", stream_key, min_last_received_at, cat.code()],
                map_plan,
            ),
            None => stmt.query_map(
                params![inbox, "alice", stream_key, min_last_received_at],
                map_plan,
            ),
        }
        .unwrap()
        .collect::<rusqlite::Result<_>>()
        .unwrap();

        assert!(
            plan.iter().any(|line| {
                line.contains("email_account_stream_received") && line.contains("received_at>?")
            }),
            "category={category:?}: expected branch 1 to bound email_account_stream_received with received_at>?, got: {plan:?}"
        );
        assert!(
            plan.iter().any(|line| {
                line.contains("reminder_pending")
                    || line.contains("SCAN r")
                    || line.contains("SEARCH r ")
            }),
            "category={category:?}: expected branch 2 to read from reminder, got: {plan:?}"
        );
        assert!(
            !plan
                .iter()
                .any(|line| line.contains("mailbox_thread_by_date")),
            "category={category:?}: unexpected mailbox_thread_by_date scan in plan: {plan:?}"
        );
    }
}

#[test]
fn get_burst_bundle_preserves_surfaced_seen_reminder_threads_predating_window() {
    let (store, _directory, inbox, _) = setup();
    let base_ts: i64 = 1_765_880_000_000;
    let list_header = "Alerts <alerts.lists.example.org>";
    let stream_key = "list:alerts.lists.example.org";
    let sender = ("Alerts", "notify@alerts.example.org");

    let mut multi_reply = automated_message(
        21,
        "rem-multi-new@alerts.example.org",
        sender,
        "Re: Multi-message reminded alert",
        base_ts - 48 * 3_600_000,
        Some(list_header),
        false,
    );
    multi_reply.headers.references = vec!["rem-multi-old@alerts.example.org".to_owned()];

    store
        .insert_messages(
            "alice",
            inbox,
            &[
                // 3 normal in-window automated threads
                automated_message(
                    1,
                    "burst-1@alerts.example.org",
                    sender,
                    "Alert #1",
                    base_ts,
                    Some(list_header),
                    false,
                ),
                automated_message(
                    2,
                    "burst-2@alerts.example.org",
                    sender,
                    "Alert #2",
                    base_ts + 2 * 60_000,
                    Some(list_header),
                    false,
                ),
                automated_message(
                    3,
                    "burst-3@alerts.example.org",
                    sender,
                    "Alert #3",
                    base_ts + 4 * 60_000,
                    Some(list_header),
                    false,
                ),
                // Single-message thread whose e.received_at predates min_last_received_at
                automated_message(
                    10,
                    "rem-single@alerts.example.org",
                    sender,
                    "Single reminded alert",
                    base_ts - 48 * 3_600_000,
                    Some(list_header),
                    false,
                ),
                // Multi-message thread where both messages predate min_last_received_at and
                // the reminder sits on the earlier message rather than mt.latest_email_id
                automated_message(
                    20,
                    "rem-multi-old@alerts.example.org",
                    sender,
                    "Multi-message reminded alert",
                    base_ts - 72 * 3_600_000,
                    Some(list_header),
                    false,
                ),
                multi_reply,
            ],
        )
        .unwrap();

    let (single_email_id, single_thread_id): (i64, i64) = store
        .read()
        .query_row(
            "SELECT id, thread_id FROM email WHERE message_id = 'rem-single@alerts.example.org'",
            [],
            |row| Ok((row.get(0)?, row.get(1)?)),
        )
        .unwrap();
    let (multi_old_email_id, multi_thread_id): (i64, i64) = store
        .read()
        .query_row(
            "SELECT id, thread_id FROM email WHERE message_id = 'rem-multi-old@alerts.example.org'",
            [],
            |row| Ok((row.get(0)?, row.get(1)?)),
        )
        .unwrap();

    // Surface reminders inside the burst window, then mark all reminded messages seen so
    // mt.reminded = 0 and mt.remind_at IS NULL while mt.last_received_at stays boosted.
    let single_remind_at = base_ts + 3 * 60_000;
    let multi_remind_at = base_ts + 60_000;
    store
        .set_reminder(single_email_id, single_remind_at)
        .unwrap();
    store
        .set_reminder(multi_old_email_id, multi_remind_at)
        .unwrap();
    store.surface_due_reminders(base_ts + 4 * 60_000).unwrap();
    store
        .update_flags(
            inbox,
            &[
                (
                    10,
                    Flags {
                        seen: true,
                        ..Flags::default()
                    },
                ),
                (
                    20,
                    Flags {
                        seen: true,
                        ..Flags::default()
                    },
                ),
                (
                    21,
                    Flags {
                        seen: true,
                        ..Flags::default()
                    },
                ),
            ],
        )
        .unwrap();

    assert_eq!(
        store.thread_reminder(inbox, single_thread_id).unwrap(),
        (None, false)
    );
    assert_eq!(
        store.thread_reminder(inbox, multi_thread_id).unwrap(),
        (None, false)
    );

    let config = BurstBundleConfig {
        window_ms: 15 * 60_000,
        min_threads: 3,
        ..BurstBundleConfig::default()
    };

    // Baseline membership from list_inbox_items
    let page = store
        .list_inbox_items(
            ThreadScope::Mailbox(inbox),
            &ThreadFilter::default(),
            None,
            None,
            50,
            &config,
        )
        .unwrap();
    let (bundle_id, expected_ids, expected_category) = page
        .items
        .into_iter()
        .find_map(|item| match item {
            InboxListItem::BurstBundle {
                bundle_id,
                total_count,
                threads,
                ..
            } => {
                assert_eq!(total_count, 5);
                let ids: Vec<i64> = threads.iter().map(|t| t.thread_id).collect();
                let cat = threads[0].category;
                Some((bundle_id, ids, cat))
            }
            _ => None,
        })
        .expect("expected 5-thread burst bundle including both surfaced-seen reminder threads");
    assert!(expected_ids.contains(&single_thread_id));
    assert!(expected_ids.contains(&multi_thread_id));

    // Store::get_burst_bundle must return the exact same membership (both uncategorized and scoped)
    for category in [None, Some(expected_category)] {
        let loaded = store
            .get_burst_bundle("alice", inbox, stream_key, &bundle_id, category, &config)
            .unwrap()
            .expect("expected get_burst_bundle to include surfaced-seen reminder threads");
        match loaded {
            InboxListItem::BurstBundle {
                bundle_id: loaded_id,
                total_count,
                threads,
                ..
            } => {
                assert_eq!(loaded_id, bundle_id);
                assert_eq!(total_count, 5);
                let actual_ids: Vec<i64> = threads.iter().map(|t| t.thread_id).collect();
                assert_eq!(actual_ids, expected_ids);
            }
            other => panic!("expected BurstBundle, got {other:?}"),
        }
    }

    // Also verify identical membership against the legacy fallback scan
    let connection = store.read();
    let min_last_received_at = base_ts.saturating_sub(config.window_ms);
    let legacy_sql = get_burst_bundle_legacy_fallback_sql(None);
    let mut legacy_stmt = connection.prepare(&legacy_sql).unwrap();
    let legacy_entries: Vec<RawBurstEntry> = legacy_stmt
        .query_map(
            params![inbox, "alice", min_last_received_at],
            map_raw_burst_entry,
        )
        .unwrap()
        .collect::<rusqlite::Result<_>>()
        .unwrap();
    let legacy_bundle = resolve_burst_bundle_from_entries(
        &connection,
        legacy_entries,
        stream_key,
        &bundle_id,
        config.window_ms,
        config.min_threads as usize,
    )
    .unwrap()
    .expect("expected legacy scan to find identical bundle");
    match legacy_bundle {
        InboxListItem::BurstBundle { threads, .. } => {
            let legacy_ids: Vec<i64> = threads.iter().map(|t| t.thread_id).collect();
            assert_eq!(legacy_ids, expected_ids);
        }
        other => panic!("expected BurstBundle, got {other:?}"),
    }
}

#[test]
fn get_burst_bundle_bounded_stream_benchmark_5000_messages_21_active() {
    let (store, _directory, inbox, _) = setup();
    let base_ts: i64 = 1_765_900_000_000;
    let stream_key = "list:highvol.lists.example.org";
    let total_messages = 5_000i64;
    let active_messages = 21i64;
    let historical_messages = total_messages - active_messages;

    store
        .write(|tx| {
            let mut ins_thread = tx
                .prepare("INSERT INTO thread (id, account_id, root) VALUES (?1, 'alice', ?2)")
                .storage()?;
            let mut ins_email = tx
                .prepare(
                    "INSERT INTO email (id, account_id, thread_id, message_id, subject, from_json, to_json, cc_json, reply_to_json, received_at, is_seen, category, stream_key, list_id)
                     VALUES (?1, 'alice', ?1, ?2, ?3, '[{\"name\":\"HighVol\",\"email\":\"notify@highvol.example.org\"}]', '[]', '[]', '[]', ?4, 0, ?5, ?6, '<highvol.lists.example.org>')",
                )
                .storage()?;
            let mut ins_em = tx
                .prepare(
                    "INSERT INTO email_mailbox (mailbox_id, email_id, uid, is_seen) VALUES (?1, ?2, ?2, 0)",
                )
                .storage()?;
            let mut ins_mt = tx
                .prepare(
                    "INSERT INTO mailbox_thread (mailbox_id, thread_id, account_id, unified, latest_email_id, last_received_at, message_count, unread_count, is_flagged, has_attachment, category, bypass_signals)
                     VALUES (?1, ?2, 'alice', 1, ?2, ?3, 1, 1, 0, 0, ?4, 0)",
                )
                .storage()?;

            for i in 1..=historical_messages {
                let ts = base_ts - (i + 10) * 60 * 60_000;
                let msg_id = format!("hist-{i}@highvol.example.org");
                ins_thread.execute(params![i, &msg_id]).storage()?;
                ins_email
                    .execute(params![
                        i,
                        &msg_id,
                        format!("Historical event #{i}"),
                        ts,
                        Category::Updates.code(),
                        stream_key,
                    ])
                    .storage()?;
                ins_em.execute(params![inbox, i]).storage()?;
                ins_mt
                    .execute(params![inbox, i, ts, Category::Updates.code()])
                    .storage()?;
            }
            for j in 0..active_messages {
                let id = historical_messages + 1 + j;
                let ts = base_ts + j * 30_000;
                let msg_id = format!("active-{j}@highvol.example.org");
                ins_thread.execute(params![id, &msg_id]).storage()?;
                ins_email
                    .execute(params![
                        id,
                        &msg_id,
                        format!("Active event #{j}"),
                        ts,
                        Category::Updates.code(),
                        stream_key,
                    ])
                    .storage()?;
                ins_em.execute(params![inbox, id]).storage()?;
                ins_mt
                    .execute(params![inbox, id, ts, Category::Updates.code()])
                    .storage()?;
            }
            tx.execute_batch("ANALYZE;").storage()?;
            Ok(())
        })
        .unwrap();

    let config = BurstBundleConfig {
        window_ms: 15 * 60_000,
        min_threads: 3,
        ..BurstBundleConfig::default()
    };
    let bundle_id = format!("burst:alice:{inbox}:{stream_key}:{base_ts}");
    let bundle = store
        .get_burst_bundle("alice", inbox, stream_key, &bundle_id, None, &config)
        .unwrap()
        .expect("expected 21-thread burst bundle");
    match bundle {
        InboxListItem::BurstBundle {
            total_count,
            threads,
            ..
        } => {
            assert_eq!(total_count, active_messages as u32);
            assert_eq!(threads.len(), active_messages as usize);
        }
        other => panic!("expected BurstBundle, got {other:?}"),
    }

    let min_last_received_at = base_ts.saturating_sub(config.window_ms);
    let unbounded_sql = format!(
        "SELECT mt.thread_id, mt.mailbox_id, mt.message_count, mt.unread_count, mt.is_flagged,
           mt.is_pinned, mt.pinned_at, mt.is_muted, mt.has_attachment, mt.last_received_at, mt.category,
           mt.remind_at, mt.reminded, mt.reminder_kind, mt.bypass_signals, COALESCE(e.signals, 0), e.list_id, {SCOPED_EMAIL_COLUMNS}
         FROM email e
         CROSS JOIN mailbox_thread mt
           ON mt.mailbox_id = ?1
          AND mt.thread_id = e.thread_id
          AND mt.latest_email_id = e.id
         LEFT JOIN email_mailbox em ON em.mailbox_id = mt.mailbox_id AND em.email_id = e.id
         WHERE e.account_id = ?2
           AND e.stream_key = ?3
           AND COALESCE(mt.category, 0) != 0
           AND COALESCE(mt.bypass_signals, 0) = 0
           AND mt.last_received_at >= ?4
         ORDER BY mt.last_received_at DESC, mt.rowid DESC"
    );
    let bounded_sql = get_burst_bundle_sql(None);

    let connection = store.read();
    let mut unbounded_stmt = connection.prepare(&unbounded_sql).unwrap();
    let mut bounded_stmt = connection.prepare(&bounded_sql).unwrap();

    let mut unbounded_times = Vec::with_capacity(20);
    let mut bounded_times = Vec::with_capacity(20);
    for _ in 0..20 {
        let start = std::time::Instant::now();
        let unbounded_rows: Vec<RawBurstEntry> = unbounded_stmt
            .query_map(
                params![inbox, "alice", stream_key, min_last_received_at],
                map_raw_burst_entry,
            )
            .unwrap()
            .collect::<rusqlite::Result<_>>()
            .unwrap();
        unbounded_times.push(start.elapsed());

        let start = std::time::Instant::now();
        let bounded_rows: Vec<RawBurstEntry> = bounded_stmt
            .query_map(
                params![inbox, "alice", stream_key, min_last_received_at],
                map_raw_burst_entry,
            )
            .unwrap()
            .collect::<rusqlite::Result<_>>()
            .unwrap();
        bounded_times.push(start.elapsed());

        assert_eq!(unbounded_rows.len(), active_messages as usize);
        assert_eq!(bounded_rows.len(), active_messages as usize);
        let unbounded_ids: Vec<i64> = unbounded_rows.iter().map(|r| r.thread.thread_id).collect();
        let bounded_ids: Vec<i64> = bounded_rows.iter().map(|r| r.thread.thread_id).collect();
        assert_eq!(bounded_ids, unbounded_ids);
    }

    unbounded_times.sort();
    bounded_times.sort();
    let unbounded_median = unbounded_times[unbounded_times.len() / 2];
    let bounded_median = bounded_times[bounded_times.len() / 2];
    let speedup = unbounded_median.as_secs_f64() / bounded_median.as_secs_f64().max(1e-9);
    eprintln!(
        "[BENCH get_burst_bundle 5000-msg stream, 21 active] unbounded_median={unbounded_median:?} bounded_median={bounded_median:?} speedup={speedup:.1}x"
    );
    assert!(
        bounded_median < unbounded_median,
        "expected bounded SQL ({bounded_median:?}) to be faster than unbounded SQL ({unbounded_median:?})"
    );
}

#[test]
fn thread_summaries_by_ids_hydrates_attachments_unread_counts_and_respects_mailbox_preference() {
    let (store, _directory) = test_support::store();
    store
        .insert_account(&test_support::account("alice"))
        .unwrap();
    store.insert_account(&test_support::account("bob")).unwrap();
    let mb = |name: &str, role| RemoteMailbox {
        remote_name: name.into(),
        name: name.into(),
        depth: 0,
        role,
        selectable: true,
    };
    store
        .replace_mailboxes(
            "alice",
            &[
                mb("INBOX", Some(MailboxRole::Inbox)),
                mb("Projects", None),
                mb("Receipts", None),
                mb("Archive", Some(MailboxRole::Archive)),
                mb("Trash", Some(MailboxRole::Trash)),
                mb("Junk", Some(MailboxRole::Junk)),
                mb("Sent", Some(MailboxRole::Sent)),
                mb("Drafts", Some(MailboxRole::Drafts)),
            ],
        )
        .unwrap();
    store
        .replace_mailboxes("bob", &[mb("INBOX", Some(MailboxRole::Inbox))])
        .unwrap();

    let alice_mailboxes = store.list_mailboxes(Some("alice")).unwrap();
    let id_of = |name: &str| {
        alice_mailboxes
            .iter()
            .find(|m| m.remote_name == name)
            .unwrap()
            .id
    };
    let inbox = id_of("INBOX");
    let projects = id_of("Projects");
    let receipts = id_of("Receipts");
    let archive = id_of("Archive");
    let trash = id_of("Trash");
    let junk = id_of("Junk");
    let sent = id_of("Sent");
    let drafts = id_of("Drafts");
    let bob_inbox = store
        .mailbox_by_role("bob", MailboxRole::Inbox)
        .unwrap()
        .unwrap()
        .id;

    // Thread 1: exists in both INBOX (with attachment + 1 unread) and Projects (custom folder)
    let mut msg_inbox = message(1, "shared@x", &[], 2_000, true);
    msg_inbox.headers.has_attachment = true;
    let msg_inbox_reply = message(2, "shared-reply@x", &["shared@x"], 3_000, false);
    store
        .insert_messages("alice", inbox, &[msg_inbox, msg_inbox_reply])
        .unwrap();
    let shared_inbox_email = store
        .list_threads(
            ThreadScope::Mailbox(inbox),
            &ThreadFilter::default(),
            None,
            None,
            10,
        )
        .unwrap()
        .threads[0]
        .thread_id;
    let shared_emails = store
        .thread_emails(shared_inbox_email, Some(inbox))
        .unwrap();
    let root_email_id = shared_emails
        .iter()
        .find(|e| e.subject.as_deref() == Some("Subject 1"))
        .unwrap()
        .id;
    store
        .save_body(
            root_email_id,
            &RenderedBody {
                html: None,
                text: "see attached".into(),
                attachments: vec![mail_model::Attachment {
                    index: 0,
                    filename: "spec.pdf".into(),
                    mime_type: "application/pdf".into(),
                    size: 2048,
                }],
                has_remote_content: false,
                bcc: Vec::new(),
                calendar: None,
                sender_auth: None,
                unsubscribe: None,
            },
        )
        .unwrap();
    // Copy same thread message into Projects custom folder so thread lives in both INBOX and Projects
    let mut msg_projects = message(10, "shared@x", &[], 2_000, false);
    msg_projects.headers.has_attachment = true;
    store
        .insert_messages("alice", projects, &[msg_projects])
        .unwrap();

    // Thread 2: lives only in Receipts custom folder
    store
        .insert_messages(
            "alice",
            receipts,
            &[message(20, "receipt@x", &[], 4_000, false)],
        )
        .unwrap();
    let receipt_thread_id = store
        .list_threads(
            ThreadScope::Mailbox(receipts),
            &ThreadFilter::default(),
            None,
            None,
            10,
        )
        .unwrap()
        .threads[0]
        .thread_id;

    // Threads in excluded roles: Archive, Trash, Junk, Sent, Drafts
    let mut excluded_thread_ids = Vec::new();
    for (idx, mb_id) in [archive, trash, junk, sent, drafts].into_iter().enumerate() {
        let uid = 100 + idx as u32;
        store
            .insert_messages(
                "alice",
                mb_id,
                &[message(
                    uid,
                    &format!("excluded-{idx}@x"),
                    &[],
                    5_000 + idx as i64,
                    false,
                )],
            )
            .unwrap();
        let tid = store
            .list_threads(
                ThreadScope::Mailbox(mb_id),
                &ThreadFilter::default(),
                None,
                None,
                10,
            )
            .unwrap()
            .threads[0]
            .thread_id;
        excluded_thread_ids.push(tid);
    }

    // Snoozed inbox thread should be excluded (matches list_threads Unified / Inbox visibility)
    store
        .insert_messages(
            "alice",
            inbox,
            &[message(30, "snoozed@x", &[], 6_000, false)],
        )
        .unwrap();
    let snoozed_thread = store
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
        .find(|t| t.latest.subject.as_deref() == Some("Subject 30"))
        .unwrap();
    store
        .set_reminder(snoozed_thread.latest.id, 9_999_999_999)
        .unwrap();

    // Bob's inbox thread
    store
        .insert_messages("bob", bob_inbox, &[message(40, "bob@x", &[], 7_000, false)])
        .unwrap();
    let bob_thread_id = store
        .list_threads(
            ThreadScope::Mailbox(bob_inbox),
            &ThreadFilter::default(),
            None,
            None,
            10,
        )
        .unwrap()
        .threads[0]
        .thread_id;

    // Empty input returns empty immediately
    assert!(
        store
            .thread_summaries_by_ids(&[], Some("alice"), Some(inbox))
            .unwrap()
            .is_empty()
    );

    // Query all IDs for alice with no preferred mailbox -> INBOX preferred over Projects;
    // excluded folders, snoozed inbox, and Bob's thread are omitted.
    let mut query_ids = vec![
        shared_inbox_email,
        shared_inbox_email, // duplicate ID should deduplicate cleanly
        receipt_thread_id,
        snoozed_thread.thread_id,
        bob_thread_id,
        999_999, // deleted / non-existent thread ID
    ];
    query_ids.extend_from_slice(&excluded_thread_ids);

    let results = store
        .thread_summaries_by_ids(&query_ids, Some("alice"), None)
        .unwrap();
    assert_eq!(results.len(), 2);
    // Sorted by last_received_at descending: receipt (4_000) then shared (3_000)
    assert_eq!(results[0].thread_id, receipt_thread_id);
    assert_eq!(results[0].mailbox_id, receipts);
    assert_eq!(results[0].unread_count, 1);

    assert_eq!(results[1].thread_id, shared_inbox_email);
    assert_eq!(
        results[1].mailbox_id, inbox,
        "should prefer unified INBOX over custom folder"
    );
    assert_eq!(results[1].unread_count, 1);
    assert_eq!(results[1].message_count, 2);
    assert!(results[1].has_attachment);
    assert_eq!(results[1].attachments.len(), 1);
    assert_eq!(results[1].attachments[0].filename, "spec.pdf");

    // Passing preferred_mailbox_id = Some(projects) prefers Projects over INBOX
    let preferred_projects = store
        .thread_summaries_by_ids(&[shared_inbox_email], Some("alice"), Some(projects))
        .unwrap();
    assert_eq!(preferred_projects.len(), 1);
    assert_eq!(preferred_projects[0].mailbox_id, projects);

    // Passing preferred_mailbox_id = Some(archive) still excludes Archive threads
    let archived_only = store
        .thread_summaries_by_ids(&excluded_thread_ids, Some("alice"), Some(archive))
        .unwrap();
    assert!(archived_only.is_empty());

    // Passing account_id = None returns matching threads across accounts
    let cross_account = store
        .thread_summaries_by_ids(&[shared_inbox_email, bob_thread_id], None, None)
        .unwrap();
    assert_eq!(cross_account.len(), 2);
    assert_eq!(cross_account[0].thread_id, bob_thread_id);
    assert_eq!(cross_account[1].thread_id, shared_inbox_email);
}

#[test]
fn thread_summaries_by_ids_chunks_large_inputs_and_uses_thread_index() {
    let (store, _directory, inbox, _) = setup();
    let total = 620usize;
    let messages: Vec<FetchedMessage> = (1..=total)
        .map(|i| {
            message(
                i as u32,
                &format!("bulk-{i}@x"),
                &[],
                10_000 + i as i64,
                false,
            )
        })
        .collect();
    store.insert_messages("alice", inbox, &messages).unwrap();

    let all_ids: Vec<i64> = {
        let conn = store.read();
        let mut stmt = conn
            .prepare("SELECT thread_id FROM mailbox_thread WHERE mailbox_id = ?1")
            .unwrap();
        stmt.query_map([inbox], |row| row.get(0))
            .unwrap()
            .collect::<rusqlite::Result<Vec<_>>>()
            .unwrap()
    };
    assert_eq!(all_ids.len(), total);

    // Verify EXPLAIN QUERY PLAN uses mailbox_thread_by_thread index
    let plan: Vec<String> = {
        let conn = store.read();
        let mut stmt = conn
            .prepare(
                "EXPLAIN QUERY PLAN
                 SELECT mt.thread_id
                 FROM mailbox_thread mt
                 JOIN mailbox m ON m.id = mt.mailbox_id
                 JOIN email e ON e.id = mt.latest_email_id
                 LEFT JOIN email_mailbox em ON em.mailbox_id = mt.mailbox_id AND em.email_id = e.id
                 WHERE mt.thread_id IN (?1, ?2)
                   AND (m.role IS NULL OR m.role = 'inbox')
                   AND (mt.unified = 0 OR mt.remind_at IS NULL)
                   AND mt.account_id = ?3",
            )
            .unwrap();
        stmt.query_map(params![all_ids[0], all_ids[1], "alice"], |row| {
            row.get::<_, String>(3)
        })
        .unwrap()
        .collect::<rusqlite::Result<Vec<_>>>()
        .unwrap()
    };
    assert!(
        plan.iter()
            .any(|line| line.contains("mailbox_thread_by_thread")),
        "expected query plan to use mailbox_thread_by_thread index, got: {plan:?}"
    );

    let results = store
        .thread_summaries_by_ids(&all_ids, Some("alice"), Some(inbox))
        .unwrap();
    assert_eq!(results.len(), total);
    assert!(
        results
            .windows(2)
            .all(|pair| pair[0].last_received_at >= pair[1].last_received_at)
    );
}

#[test]
fn benchmark_digest_hydration_waterfall_vs_batch_thread_lookup() {
    let (store, _directory) = test_support::store();
    store
        .insert_account(&test_support::account("alice"))
        .unwrap();
    let custom_folder_count = 20usize;
    let mut remote_mailboxes = vec![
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
    ];
    for idx in 0..custom_folder_count {
        remote_mailboxes.push(RemoteMailbox {
            remote_name: format!("Folder-{idx:02}"),
            name: format!("Folder-{idx:02}"),
            depth: 0,
            role: None,
            selectable: true,
        });
    }
    store.replace_mailboxes("alice", &remote_mailboxes).unwrap();

    let mailboxes = store.list_mailboxes(Some("alice")).unwrap();
    let inbox = mailboxes
        .iter()
        .find(|m| m.role == Some(MailboxRole::Inbox))
        .unwrap()
        .id;
    let archive = mailboxes
        .iter()
        .find(|m| m.role == Some(MailboxRole::Archive))
        .unwrap()
        .id;
    let custom_ids: Vec<i64> = mailboxes
        .iter()
        .filter(|m| m.role.is_none())
        .map(|m| m.id)
        .collect();
    assert_eq!(custom_ids.len(), custom_folder_count);

    // Seed 120 threads in INBOX and 120 threads in each of the 20 custom folders
    let inbox_msgs: Vec<FetchedMessage> = (0..120)
        .map(|i| {
            message(
                1 + i as u32,
                &format!("inbox-{i}@x"),
                &[],
                1_700_000_000_000 + i as i64 * 1_000,
                false,
            )
        })
        .collect();
    store.insert_messages("alice", inbox, &inbox_msgs).unwrap();

    for (folder_idx, &folder_id) in custom_ids.iter().enumerate() {
        let msgs: Vec<FetchedMessage> = (0..120)
            .map(|i| {
                message(
                    1 + i as u32,
                    &format!("f{folder_idx}-{i}@x"),
                    &[],
                    1_700_000_000_000 + (folder_idx * 200 + i) as i64 * 1_000,
                    false,
                )
            })
            .collect();
        store.insert_messages("alice", folder_id, &msgs).unwrap();
    }

    // Seed 1 archived member thread so the legacy waterfall cannot short-circuit early
    store
        .insert_messages(
            "alice",
            archive,
            &[message(
                1,
                "archived-digest@x",
                &[],
                1_700_000_999_000,
                false,
            )],
        )
        .unwrap();

    let inbox_threads = store
        .list_threads(
            ThreadScope::Mailbox(inbox),
            &ThreadFilter::default(),
            None,
            None,
            5,
        )
        .unwrap()
        .threads;
    let archived_thread_id = store
        .list_threads(
            ThreadScope::Mailbox(archive),
            &ThreadFilter::default(),
            None,
            None,
            5,
        )
        .unwrap()
        .threads[0]
        .thread_id;
    let last_folder_thread_id = store
        .list_threads(
            ThreadScope::Mailbox(*custom_ids.last().unwrap()),
            &ThreadFilter::default(),
            None,
            None,
            5,
        )
        .unwrap()
        .threads[0]
        .thread_id;

    let member_ids = vec![
        inbox_threads[0].thread_id,
        inbox_threads[1].thread_id,
        last_folder_thread_id,
        archived_thread_id,
    ];
    let member_set: HashSet<i64> = member_ids.iter().copied().collect();

    let mut waterfall_queries = 0usize;
    let mut batch_queries = 0usize;
    let mut waterfall_times = Vec::with_capacity(10);
    let mut batch_times = Vec::with_capacity(10);

    for _ in 0..10 {
        // Legacy 2 + N list_threads waterfall
        let start = std::time::Instant::now();
        let mut by_id = HashMap::new();
        let limit = 100u32.max((member_ids.len() * 4) as u32);
        let mut queries = 0usize;
        for scope in [ThreadScope::Mailbox(inbox), ThreadScope::Unified] {
            queries += 1;
            let page = store
                .list_threads(scope, &ThreadFilter::default(), None, None, limit)
                .unwrap();
            for thread in page.threads {
                if member_set.contains(&thread.thread_id) {
                    by_id.entry(thread.thread_id).or_insert(thread);
                }
            }
        }
        if by_id.len() < member_set.len() {
            for &folder_id in &custom_ids {
                if by_id.len() >= member_set.len() {
                    break;
                }
                queries += 1;
                let page = store
                    .list_threads(
                        ThreadScope::Mailbox(folder_id),
                        &ThreadFilter::default(),
                        None,
                        None,
                        limit,
                    )
                    .unwrap();
                for thread in page.threads {
                    if member_set.contains(&thread.thread_id) {
                        by_id.entry(thread.thread_id).or_insert(thread);
                    }
                }
            }
        }
        waterfall_times.push(start.elapsed());
        waterfall_queries = queries;

        // New single batch lookup
        let start = std::time::Instant::now();
        batch_queries = 1;
        let batch_result = store
            .thread_summaries_by_ids(&member_ids, Some("alice"), Some(inbox))
            .unwrap();
        batch_times.push(start.elapsed());

        assert_eq!(by_id.len(), 3);
        assert_eq!(batch_result.len(), 3);
        let batch_ids: HashSet<i64> = batch_result.iter().map(|t| t.thread_id).collect();
        let waterfall_ids: HashSet<i64> = by_id.keys().copied().collect();
        assert_eq!(batch_ids, waterfall_ids);
    }

    waterfall_times.sort();
    batch_times.sort();
    let waterfall_median = waterfall_times[waterfall_times.len() / 2];
    let batch_median = batch_times[batch_times.len() / 2];
    let speedup = waterfall_median.as_secs_f64() / batch_median.as_secs_f64().max(1e-9);
    eprintln!(
        "[BENCH digest hydration 20 custom folders] waterfall_queries={waterfall_queries} batch_queries={batch_queries} waterfall_median={waterfall_median:?} batch_median={batch_median:?} speedup={speedup:.1}x"
    );
    assert_eq!(waterfall_queries, 2 + custom_folder_count);
    assert_eq!(batch_queries, 1);
    assert!(
        batch_median < waterfall_median,
        "expected batch lookup ({batch_median:?}) to be faster than waterfall ({waterfall_median:?})"
    );
}

#[test]
fn thread_category_returns_category_for_mailbox_thread_and_none_when_missing() {
    let (store, _directory, inbox, archive) = setup();
    let base_ts: i64 = 1_765_900_000_000;

    let cases = [
        (101i64, "primary@example.org", Category::Primary),
        (102i64, "orders@shop.example", Category::Transactions),
        (103i64, "alerts@service.example", Category::Updates),
        (104i64, "deals@promo.example", Category::Promotions),
    ];

    store
        .write(|tx| {
            let mut ins_thread = tx
                .prepare("INSERT INTO thread (id, account_id, root) VALUES (?1, 'alice', ?2)")
                .storage()?;
            let mut ins_email = tx
                .prepare(
                    "INSERT INTO email (id, account_id, thread_id, message_id, subject, from_json, to_json, cc_json, reply_to_json, received_at, is_seen, category, sender)
                     VALUES (?1, 'alice', ?1, ?2, ?3, ?4, '[]', '[]', '[]', ?5, 0, ?6, ?7)",
                )
                .storage()?;
            let mut ins_em = tx
                .prepare(
                    "INSERT INTO email_mailbox (mailbox_id, email_id, uid, is_seen) VALUES (?1, ?2, ?2, 0)",
                )
                .storage()?;
            let mut ins_mt = tx
                .prepare(
                    "INSERT INTO mailbox_thread (mailbox_id, thread_id, account_id, unified, latest_email_id, last_received_at, message_count, unread_count, is_flagged, has_attachment, category, bypass_signals)
                     VALUES (?1, ?2, 'alice', 1, ?2, ?3, 1, 1, 0, 0, ?4, 0)",
                )
                .storage()?;

            for (idx, (id, sender, category)) in cases.iter().enumerate() {
                let ts = base_ts + idx as i64 * 1_000;
                let msg_id = format!("cat-{id}@example.org");
                let from_json = format!(r#"[{{"name":"Sender","email":"{sender}"}}]"#);
                ins_thread.execute(params![id, &msg_id]).storage()?;
                ins_email
                    .execute(params![
                        id,
                        &msg_id,
                        format!("Subject {id}"),
                        from_json,
                        ts,
                        category.code(),
                        sender,
                    ])
                    .storage()?;
                ins_em.execute(params![inbox, id]).storage()?;
                ins_mt
                    .execute(params![inbox, id, ts, category.code()])
                    .storage()?;
            }
            Ok(())
        })
        .unwrap();

    for (id, _, expected) in cases {
        assert_eq!(store.thread_category(inbox, id).unwrap(), Some(expected));
        assert_eq!(store.thread_category(archive, id).unwrap(), None);
    }
    assert_eq!(store.thread_category(inbox, 999_999).unwrap(), None);

    // Recategorizing the sender updates mailbox_thread.category and is reflected immediately.
    store
        .set_sender_category("primary@example.org", Category::Updates)
        .unwrap();
    assert_eq!(
        store.thread_category(inbox, 101).unwrap(),
        Some(Category::Updates)
    );
}

#[test]
fn thread_category_point_lookup_vs_list_threads_limit_50_benchmark() {
    let (store, _directory, inbox, _) = setup();
    let base_ts: i64 = 1_765_900_000_000;
    let total_threads = 500i64;
    let target_thread_id = 1i64;

    store
        .write(|tx| {
            let mut ins_thread = tx
                .prepare("INSERT INTO thread (id, account_id, root) VALUES (?1, 'alice', ?2)")
                .storage()?;
            let mut ins_email = tx
                .prepare(
                    "INSERT INTO email (id, account_id, thread_id, message_id, subject, from_json, to_json, cc_json, reply_to_json, received_at, is_seen, is_flagged, category)
                     VALUES (?1, 'alice', ?1, ?2, ?3, '[{\"name\":\"Shop\",\"email\":\"orders@shop.example\"}]', '[]', '[]', '[]', ?4, 0, 1, ?5)",
                )
                .storage()?;
            let mut ins_em = tx
                .prepare(
                    "INSERT INTO email_mailbox (mailbox_id, email_id, uid, is_seen) VALUES (?1, ?2, ?2, 0)",
                )
                .storage()?;
            let mut ins_mt = tx
                .prepare(
                    "INSERT INTO mailbox_thread (mailbox_id, thread_id, account_id, unified, latest_email_id, last_received_at, message_count, unread_count, is_flagged, has_attachment, category, bypass_signals)
                     VALUES (?1, ?2, 'alice', 1, ?2, ?3, 1, 1, 1, 0, ?4, 0)",
                )
                .storage()?;

            for i in 1..=total_threads {
                let ts = base_ts + i * 1_000;
                let msg_id = format!("bench-{i}@shop.example");
                let cat = if i == target_thread_id {
                    Category::Transactions
                } else {
                    Category::Updates
                };
                ins_thread.execute(params![i, &msg_id]).storage()?;
                ins_email
                    .execute(params![i, &msg_id, format!("Order #{i}"), ts, cat.code()])
                    .storage()?;
                ins_em.execute(params![inbox, i]).storage()?;
                ins_mt
                    .execute(params![inbox, i, ts, cat.code()])
                    .storage()?;
            }
            tx.execute_batch("ANALYZE;").storage()?;
            Ok(())
        })
        .unwrap();

    // Verify primary-key point lookup query plan.
    let plan_details: Vec<String> = {
        let connection = store.read();
        let mut stmt = connection
            .prepare(
                "EXPLAIN QUERY PLAN SELECT category FROM mailbox_thread WHERE mailbox_id = ?1 AND thread_id = ?2 LIMIT 1",
            )
            .unwrap();
        stmt.query_map(params![inbox, target_thread_id], |row| {
            row.get::<_, String>(3)
        })
        .unwrap()
        .collect::<rusqlite::Result<_>>()
        .unwrap()
    };
    assert!(
        plan_details.iter().any(|detail| {
            detail.contains("SEARCH mailbox_thread")
                && detail.contains("mailbox_id=? AND thread_id=?")
        }),
        "expected point lookup on (mailbox_id, thread_id) in query plan, got: {plan_details:?}"
    );

    let legacy_filter = ThreadFilter {
        unread: true,
        flagged: true,
        keep_thread_ids: vec![target_thread_id],
        ..ThreadFilter::default()
    };

    let mut legacy_times = Vec::with_capacity(50);
    let mut point_times = Vec::with_capacity(50);
    let mut legacy_rows_hydrated = 0usize;

    for _ in 0..50 {
        let start = std::time::Instant::now();
        let page = store
            .list_threads(ThreadScope::Mailbox(inbox), &legacy_filter, None, None, 50)
            .unwrap();
        legacy_times.push(start.elapsed());
        legacy_rows_hydrated = page.threads.len();
        let legacy_cat = page
            .threads
            .iter()
            .find(|t| t.thread_id == target_thread_id)
            .map(|t| t.category);

        let start = std::time::Instant::now();
        let point_cat = store.thread_category(inbox, target_thread_id).unwrap();
        point_times.push(start.elapsed());

        assert_eq!(legacy_rows_hydrated, 50);
        // Legacy list_threads with limit=50 even misses the oldest thread when 50 newer unread+flagged threads exist,
        // whereas the direct point lookup always finds the exact row.
        assert_eq!(point_cat, Some(Category::Transactions));
        if let Some(cat) = legacy_cat {
            assert_eq!(cat, Category::Transactions);
        }
    }

    legacy_times.sort();
    point_times.sort();
    let legacy_median = legacy_times[legacy_times.len() / 2];
    let point_median = point_times[point_times.len() / 2];
    let speedup = legacy_median.as_secs_f64() / point_median.as_secs_f64().max(1e-9);
    eprintln!(
        "[BENCH thread_category {total_threads} threads] list_threads_rows={legacy_rows_hydrated} list_threads_median={legacy_median:?} point_lookup_rows=1 point_lookup_median={point_median:?} speedup={speedup:.1}x"
    );
    assert!(
        point_median < legacy_median,
        "expected thread_category ({point_median:?}) to be faster than list_threads limit=50 ({legacy_median:?})"
    );
}

#[test]
fn canonical_stream_key_matches_across_email_inbox_items_and_new_message() {
    let (store, _directory, inbox, _) = setup();
    let now = mail_model::now_millis();
    let minute = 60_000_i64;

    let make_message = |uid: u32,
                        received_at: i64,
                        from: &str,
                        subject: &str,
                        list_id: Option<&str>,
                        signals: SendingSignals| {
        FetchedMessage {
            uid,
            flags: Flags::default(),
            internal_date: Some(received_at),
            size: 120,
            headers: ParsedHeaders {
                message_id: Some(format!("msg-{uid}@example.test")),
                subject: Some(subject.into()),
                from: vec![Address {
                    name: None,
                    email: from.into(),
                }],
                signals,
                list_id: list_id.map(str::to_owned),
                ..ParsedHeaders::default()
            },
        }
    };

    let bulk = SendingSignals {
        bulk: true,
        automated: false,
        marketing: false,
        one_click: false,
    };
    let automated = SendingSignals {
        bulk: false,
        automated: true,
        marketing: false,
        one_click: false,
    };

    // 1. Mailing list stream (`list:<id>`)
    // 2. Automated sender without structural subject token (`sender:<addr>`)
    // 3. Automated sender with structural subject token (`sender:<addr>#<token>`)
    let messages = vec![
        make_message(
            101,
            now - 3 * minute,
            "bot@lists.example.org",
            "Release notes alpha",
            Some("Platform <ci-builds.lists.example.org>"),
            bulk,
        ),
        make_message(
            102,
            now - 2 * minute,
            "bot@lists.example.org",
            "Release notes beta",
            Some("Platform <ci-builds.lists.example.org>"),
            bulk,
        ),
        make_message(
            103,
            now - minute,
            "bot@lists.example.org",
            "Release notes gamma",
            Some("Platform <ci-builds.lists.example.org>"),
            bulk,
        ),
        make_message(
            201,
            now - 3 * minute,
            "noreply+11@alerts.example.org",
            "Weekly status summary",
            None,
            automated,
        ),
        make_message(
            202,
            now - 2 * minute,
            "noreply+22@alerts.example.org",
            "Monthly status summary",
            None,
            automated,
        ),
        make_message(
            203,
            now - minute,
            "noreply+33@alerts.example.org",
            "Quarterly status summary",
            None,
            automated,
        ),
        make_message(
            301,
            now - 3 * minute,
            "ci-bot@ops.example.org",
            "[staging] Deployment #101 succeeded",
            None,
            automated,
        ),
        make_message(
            302,
            now - 2 * minute,
            "ci-bot@ops.example.org",
            "[staging] Deployment #102 succeeded",
            None,
            automated,
        ),
        make_message(
            303,
            now - minute,
            "ci-bot@ops.example.org",
            "[staging] Deployment #103 succeeded",
            None,
            automated,
        ),
    ];

    store.insert_messages("alice", inbox, &messages).unwrap();

    let expected_keys: std::collections::HashSet<&str> = [
        "list:ci-builds.lists.example.org",
        "sender:noreply@alerts.example.org",
        "sender:ci-bot@ops.example.org#staging",
    ]
    .into_iter()
    .collect();

    // Verify take_new_mail -> NewMessage & email.stream_key
    let new_messages = store.take_new_mail("alice").unwrap();
    assert_eq!(new_messages.len(), 9);
    let new_message_keys: std::collections::HashSet<&str> = new_messages
        .iter()
        .map(|m| {
            assert_eq!(m.stream_key, m.email.stream_key);
            m.stream_key.as_deref().expect("canonical stream_key")
        })
        .collect();
    assert_eq!(new_message_keys, expected_keys);

    // Verify list_inbox_items burst bundles
    let page = store
        .list_inbox_items(
            mail_model::ThreadScope::Mailbox(inbox),
            &mail_model::ThreadFilter::default(),
            None,
            None,
            50,
            &mail_model::BurstBundleConfig::default(),
        )
        .unwrap();
    let inbox_bundle_keys: std::collections::HashSet<&str> = page
        .items
        .iter()
        .filter_map(|item| match item {
            mail_model::InboxListItem::BurstBundle { stream_key, .. } => Some(stream_key.as_str()),
            mail_model::InboxListItem::SingleThread { .. } => None,
        })
        .collect();
    assert_eq!(inbox_bundle_keys, expected_keys);
}

#[test]
fn pinned_threads_ordered_most_recently_pinned_and_excluded_from_chronological_and_bursts() {
    let (store, _directory, inbox, _) = setup();
    let base_ts: i64 = 1_766_000_000_000;

    // Insert 4 automated messages in the same burst window (3+ would normally form a burst bundle).
    let mut batch = Vec::new();
    for i in 0..4u32 {
        batch.push(automated_message(
            100 + i,
            &format!("pin-burst-{i}@ops.example"),
            ("Ops", "notify@ops.example"),
            &format!("Deploy #{i}"),
            base_ts + i64::from(i) * 60_000,
            Some("<ops.example>"),
            false,
        ));
    }
    store.insert_messages("alice", inbox, &batch).unwrap();

    let all_before = store
        .list_threads(
            ThreadScope::Mailbox(inbox),
            &ThreadFilter::default(),
            None,
            None,
            10,
        )
        .unwrap();
    assert_eq!(all_before.threads.len(), 4);

    // Pin the oldest thread first, then a newer thread after a brief pause so pinned_at differs.
    let oldest = &all_before.threads[3];
    let second = &all_before.threads[2];
    store
        .set_keywords(&[oldest.latest.id], &[mail_model::Keyword::Pinned], &[])
        .unwrap();
    std::thread::sleep(std::time::Duration::from_millis(5));
    store
        .set_keywords(&[second.latest.id], &[mail_model::Keyword::Pinned], &[])
        .unwrap();

    // Pinned list returns most recently pinned first, with pinned_at populated.
    let pinned = store
        .list_pinned_threads(ThreadScope::Unified, &ThreadFilter::default(), None)
        .unwrap();
    assert_eq!(pinned.len(), 2);
    assert_eq!(pinned[0].thread_id, second.thread_id);
    assert_eq!(pinned[1].thread_id, oldest.thread_id);
    assert!(pinned[0].is_pinned);
    assert!(pinned[1].is_pinned);
    assert!(pinned[0].pinned_at.unwrap() >= pinned[1].pinned_at.unwrap());
    let preserved_pinned_at = pinned[1].pinned_at;

    // Chronological inbox items exclude pinned threads (only 2 remain, so no burst bundle forms).
    let chrono_page = store
        .list_inbox_items(
            ThreadScope::Unified,
            &ThreadFilter::default(),
            None,
            None,
            10,
            &BurstBundleConfig::default(),
        )
        .unwrap();
    assert_eq!(chrono_page.raw_thread_count, 2);
    for item in &chrono_page.items {
        match item {
            InboxListItem::SingleThread { thread } => {
                assert!(!thread.is_pinned);
            }
            InboxListItem::BurstBundle { threads, .. } => {
                assert!(threads.iter().all(|t| !t.is_pinned));
            }
        }
    }

    // ThreadFilter { pinned: true } isolates pinned threads.
    let pinned_filter = ThreadFilter {
        pinned: true,
        ..ThreadFilter::default()
    };
    let filtered = store
        .list_threads(ThreadScope::Unified, &pinned_filter, None, None, 10)
        .unwrap();
    assert_eq!(filtered.threads.len(), 2);
    assert!(filtered.threads.iter().all(|t| t.is_pinned));

    // Refreshing a pinned thread (e.g. toggling Seen) preserves its original pinned_at.
    std::thread::sleep(std::time::Duration::from_millis(5));
    store
        .set_keywords(&[oldest.latest.id], &[mail_model::Keyword::Seen], &[])
        .unwrap();
    let pinned_after_refresh = store
        .list_pinned_threads(ThreadScope::Mailbox(inbox), &ThreadFilter::default(), None)
        .unwrap();
    let oldest_after = pinned_after_refresh
        .iter()
        .find(|t| t.thread_id == oldest.thread_id)
        .unwrap();
    assert!(oldest_after.is_pinned);
    assert_eq!(oldest_after.pinned_at, preserved_pinned_at);

    // Flag sync on a server without custom keyword support (sync_pinned = false) preserves local pin.
    store
        .update_flags_with_pinned(
            inbox,
            &[(
                100,
                mail_model::Flags {
                    seen: true,
                    flagged: false,
                    answered: false,
                    draft: false,
                    deleted: false,
                    pinned: false,
                },
            )],
            false,
        )
        .unwrap();
    let pinned_after_local_fallback = store
        .list_pinned_threads(ThreadScope::Mailbox(inbox), &ThreadFilter::default(), None)
        .unwrap();
    assert_eq!(pinned_after_local_fallback.len(), 2);

    // Flag sync on a server with custom keyword support (sync_pinned = true) reconciles unpin.
    store
        .update_flags_with_pinned(
            inbox,
            &[(
                100,
                mail_model::Flags {
                    seen: true,
                    flagged: false,
                    answered: false,
                    draft: false,
                    deleted: false,
                    pinned: false,
                },
            )],
            true,
        )
        .unwrap();
    let pinned_after_remote_unpin = store
        .list_pinned_threads(ThreadScope::Mailbox(inbox), &ThreadFilter::default(), None)
        .unwrap();
    assert_eq!(pinned_after_remote_unpin.len(), 1);
    assert_eq!(pinned_after_remote_unpin[0].thread_id, second.thread_id);
}

#[test]
fn list_inbox_items_defers_lookahead_attachment_hydration_past_min_cutoff() {
    let (store, _dir, inbox, _trash) = setup();
    let base_ts: i64 = 1_766_000_000_000;
    let stream_list = Some("Alerts <alerts.lists.example.org>");

    // Two threads on page 1 (limit = 2) plus one retained lookahead thread within the 60s window,
    // and one discarded lookahead thread far older than min_cutoff.
    let mut m1 = automated_message(
        1,
        "lookahead-1@ops.example",
        ("Alerts", "alerts@ops.example"),
        "Alert #1",
        base_ts,
        stream_list,
        false,
    );
    m1.headers.has_attachment = true;

    let mut m2 = automated_message(
        2,
        "lookahead-2@ops.example",
        ("Alerts", "alerts@ops.example"),
        "Alert #2",
        base_ts - 10_000,
        stream_list,
        false,
    );
    m2.headers.has_attachment = true;

    let mut m3_retained = automated_message(
        3,
        "lookahead-3@ops.example",
        ("Alerts", "alerts@ops.example"),
        "Alert #3 retained",
        base_ts - 20_000,
        stream_list,
        false,
    );
    m3_retained.headers.has_attachment = true;

    let mut m4_discarded = automated_message(
        4,
        "lookahead-4@ops.example",
        ("Alerts", "alerts@ops.example"),
        "Alert #4 discarded",
        base_ts - 600_000,
        stream_list,
        false,
    );
    m4_discarded.headers.has_attachment = true;

    store
        .insert_messages("alice", inbox, &[m1, m2, m3_retained, m4_discarded])
        .unwrap();

    let email_id_for_uid = |uid: u32| -> i64 {
        let conn = store.read();
        conn.query_row(
            "SELECT email_id FROM email_mailbox WHERE mailbox_id = ?1 AND uid = ?2",
            params![inbox, uid],
            |row| row.get(0),
        )
        .unwrap()
    };
    let e1 = email_id_for_uid(1);
    let e2 = email_id_for_uid(2);
    let e3 = email_id_for_uid(3);
    let e4 = email_id_for_uid(4);

    let body_with_pdf = |name: &str| mail_model::RenderedBody {
        html: None,
        text: format!("body {name}"),
        bcc: vec![],
        attachments: vec![mail_model::Attachment {
            index: 0,
            filename: name.into(),
            mime_type: "application/pdf".into(),
            size: 512,
        }],
        has_remote_content: false,
        unsubscribe: None,
        calendar: None,
        sender_auth: None,
    };
    store.save_body(e1, &body_with_pdf("first.pdf")).unwrap();
    store.save_body(e2, &body_with_pdf("second.pdf")).unwrap();
    store.save_body(e3, &body_with_pdf("retained.pdf")).unwrap();
    store
        .save_body(e4, &body_with_pdf("discarded.pdf"))
        .unwrap();

    // Corrupt attachments_json on the discarded lookahead thread with non-UTF-8 bytes.
    // If hydrate_thread_attachments were called before min_cutoff filtering, reading it
    // as String would fail with a storage error.
    store
        .write(|tx| {
            tx.execute(
                "UPDATE email_body_meta SET attachments_json = X'FFFE' WHERE email_id = ?1",
                [e4],
            )
            .storage()?;
            Ok(())
        })
        .unwrap();

    let config = mail_model::BurstBundleConfig {
        window_ms: 60_000,
        min_threads: 2,
        ..mail_model::BurstBundleConfig::default()
    };

    // Page 1 with limit = 2 triggers lookahead, retains m3 (within window), and discards m4
    // (past min_cutoff) without hydrating m4.
    let page = store
        .list_inbox_items(
            mail_model::ThreadScope::Mailbox(inbox),
            &mail_model::ThreadFilter::default(),
            None,
            None,
            2,
            &config,
        )
        .expect("discarded lookahead thread must not be hydrated");
    assert_eq!(page.raw_thread_count, 3);
    assert!(page.next_cursor.is_some());

    let bundle_id = match page.items.as_slice() {
        [
            mail_model::InboxListItem::BurstBundle {
                bundle_id,
                total_count,
                ..
            },
        ] => {
            assert_eq!(*total_count, 3);
            bundle_id.clone()
        }
        other => panic!("expected a single 3-thread burst bundle, got {other:?}"),
    };

    // Unbundling the burst bundle exposes all 3 retained threads (including retained lookahead m3)
    // and confirms every retained thread received its exact attachment preview.
    let unbundled_config = mail_model::BurstBundleConfig {
        unbundled_bundle_ids: vec![bundle_id],
        ..config
    };
    let unbundled_page = store
        .list_inbox_items(
            mail_model::ThreadScope::Mailbox(inbox),
            &mail_model::ThreadFilter::default(),
            None,
            None,
            2,
            &unbundled_config,
        )
        .expect("unbundled list_inbox_items must still skip discarded lookahead thread");
    assert_eq!(unbundled_page.items.len(), 3);
    let filenames: Vec<String> = unbundled_page
        .items
        .iter()
        .map(|item| match item {
            mail_model::InboxListItem::SingleThread { thread } => {
                assert_eq!(thread.attachments.len(), 1);
                thread.attachments[0].filename.clone()
            }
            other => panic!("expected SingleThread when unbundled, got {other:?}"),
        })
        .collect();
    assert_eq!(filenames, vec!["first.pdf", "second.pdf", "retained.pdf"]);
}

#[test]
fn refresh_threads_chunks_over_500_threads_preserving_per_thread_aggregates_and_pruning_stale_rows()
{
    let (store, dir, inbox, archive) = setup();
    let total_threads = THREAD_LOOKUP_CHUNK_SIZE + 50;

    let (thread_ids, expected_latest, stale_thread_id, empty_thread_id) = store
        .write(|tx| {
            // Empty set should be a clean no-op.
            refresh_threads(tx, &HashSet::new())?;

            let mut ins_thread = tx
                .prepare("INSERT INTO thread (account_id, root) VALUES ('alice', ?1)")
                .storage()?;
            let mut ins_email = tx
                .prepare(
                    "INSERT INTO email (account_id, thread_id, message_id, subject, from_json, to_json, cc_json, reply_to_json, received_at, is_seen, is_flagged)
                     VALUES ('alice', ?1, ?2, ?3, '[]', '[]', '[]', '[]', ?4, ?5, ?6)",
                )
                .storage()?;
            let mut ins_em = tx
                .prepare(
                    "INSERT INTO email_mailbox (mailbox_id, email_id, uid, is_seen, is_flagged)
                     VALUES (?1, ?2, ?3, ?4, ?5)",
                )
                .storage()?;

            let mut all_threads = HashSet::new();
            let mut expected_latest: HashMap<i64, (i64, i64, i64, bool)> = HashMap::new();
            let mut uid_counter = 1_i64;
            let mut stale_thread_id = 0_i64;

            for i in 0..total_threads {
                ins_thread.execute([format!("<chunk-root-{i}@x>")]).storage()?;
                let tid = tx.last_insert_rowid();
                all_threads.insert(tid);

                // First message in thread
                let ts1 = 1_700_000_000_000 + (i as i64) * 100;
                let seen1 = i % 2 == 0;
                let flagged1 = i % 3 == 0;
                ins_email
                    .execute(params![
                        tid,
                        format!("<chunk-m1-{i}@x>"),
                        format!("Thread {i} msg 1"),
                        ts1,
                        seen1,
                        flagged1
                    ])
                    .storage()?;
                let eid1 = tx.last_insert_rowid();
                ins_em
                    .execute(params![inbox, eid1, uid_counter, seen1, flagged1])
                    .storage()?;
                uid_counter += 1;

                // Every 5th thread gets a second newer message so PARTITION BY (mailbox_id, thread_id)
                // and GROUP BY (mailbox_id, thread_id) are exercised across >500 threads in one mailbox.
                if i % 5 == 0 {
                    let ts2 = ts1 + 50;
                    let seen2 = false;
                    let flagged2 = i % 10 == 0;
                    ins_email
                        .execute(params![
                            tid,
                            format!("<chunk-m2-{i}@x>"),
                            format!("Thread {i} msg 2"),
                            ts2,
                            seen2,
                            flagged2
                        ])
                        .storage()?;
                    let eid2 = tx.last_insert_rowid();
                    ins_em
                        .execute(params![inbox, eid2, uid_counter, seen2, flagged2])
                        .storage()?;
                    uid_counter += 1;
                    let unread = i64::from(!seen1) + 1;
                    expected_latest.insert(tid, (eid2, 2, unread, flagged1 || flagged2));
                } else {
                    let unread = i64::from(!seen1);
                    expected_latest.insert(tid, (eid1, 1, unread, flagged1));
                }

                // Seed a stale mailbox_thread row in archive for thread 0 (no email_mailbox link in archive).
                if i == 0 {
                    stale_thread_id = tid;
                    tx.execute(
                        "INSERT INTO mailbox_thread (mailbox_id, thread_id, account_id, unified, latest_email_id,
                           last_received_at, message_count, unread_count, is_flagged, has_attachment, category,
                           remind_at, reminded, bypass_signals)
                         VALUES (?1, ?2, 'alice', 0, ?3, ?4, 1, 0, 0, 0, 0, NULL, 0, 0)",
                        params![archive, tid, eid1, ts1],
                    )
                    .storage()?;
                }
            }

            // Add an empty thread with no emails to verify chunked empty-thread deletion.
            ins_thread.execute(["<chunk-empty@x>"]).storage()?;
            let empty_tid = tx.last_insert_rowid();
            all_threads.insert(empty_tid);

            refresh_threads(tx, &all_threads)?;
            Ok((all_threads, expected_latest, stale_thread_id, empty_tid))
        })
        .unwrap();

    assert_eq!(thread_ids.len(), total_threads + 1);

    store
        .write(|tx| {
            let mut stmt = tx
                .prepare(
                    "SELECT thread_id, latest_email_id, message_count, unread_count, is_flagged
                     FROM mailbox_thread
                     WHERE mailbox_id = ?1",
                )
                .storage()?;
            let actual: HashMap<i64, (i64, i64, i64, bool)> = stmt
                .query_map([inbox], |row| {
                    Ok((
                        row.get::<_, i64>(0)?,
                        (
                            row.get::<_, i64>(1)?,
                            row.get::<_, i64>(2)?,
                            row.get::<_, i64>(3)?,
                            row.get::<_, bool>(4)?,
                        ),
                    ))
                })
                .storage()?
                .collect::<rusqlite::Result<_>>()
                .storage()?;
            assert_eq!(actual.len(), total_threads);
            assert_eq!(actual, expected_latest);

            // Stale archive mailbox_thread row must have been pruned.
            let stale_count: i64 = tx
                .query_row(
                    "SELECT COUNT(*) FROM mailbox_thread WHERE mailbox_id = ?1 AND thread_id = ?2",
                    params![archive, stale_thread_id],
                    |row| row.get(0),
                )
                .storage()?;
            assert_eq!(stale_count, 0);

            // Empty thread row must have been pruned.
            let empty_count: i64 = tx
                .query_row(
                    "SELECT COUNT(*) FROM thread WHERE id = ?1",
                    [empty_thread_id],
                    |row| row.get(0),
                )
                .storage()?;
            assert_eq!(empty_count, 0);

            Ok(())
        })
        .unwrap();

    let _ = std::fs::remove_dir_all(dir);
}

#[test]
fn list_pinned_threads_uses_unified_pinned_partial_index_with_and_without_category() {
    let (store, dir, inbox, _) = setup();
    let db_path = dir.join("mail.db");

    // Seed unpinned Primary and Promotions threads plus pinned threads in both categories.
    store
        .write(|tx| {
            let mut ins_thread = tx
                .prepare("INSERT INTO thread (account_id, root) VALUES ('alice', ?1)")
                .storage()?;
            let mut ins_email = tx
                .prepare(
                    "INSERT INTO email (account_id, thread_id, message_id, subject, from_json, to_json, cc_json, reply_to_json, received_at, is_seen, is_flagged, category)
                     VALUES ('alice', ?1, ?2, ?3, '[]', '[]', '[]', '[]', ?4, 1, 0, ?5)",
                )
                .storage()?;
            let mut ins_em = tx
                .prepare(
                    "INSERT INTO email_mailbox (mailbox_id, email_id, uid, is_seen, is_flagged, is_pinned)
                     VALUES (?1, ?2, ?3, 1, 0, ?4)",
                )
                .storage()?;
            let mut ins_mt = tx
                .prepare(
                    "INSERT INTO mailbox_thread (mailbox_id, thread_id, account_id, unified, latest_email_id,
                       last_received_at, message_count, unread_count, is_flagged, is_pinned, pinned_at,
                       has_attachment, category, remind_at, reminded, bypass_signals)
                     VALUES (?1, ?2, 'alice', 1, ?3, ?4, 1, 0, 0, ?5, ?6, 0, ?7, NULL, 0, 0)",
                )
                .storage()?;

            let mut uid = 1_i64;
            for i in 0..400_i64 {
                let category = if i < 300 {
                    Category::Primary.code()
                } else {
                    Category::Promotions.code()
                };
                ins_thread
                    .execute([format!("<unpinned-root-{i}@x>")])
                    .storage()?;
                let tid = tx.last_insert_rowid();
                let ts = 1_700_000_000_000 + i * 1_000;
                ins_email
                    .execute(params![
                        tid,
                        format!("<unpinned-msg-{i}@x>"),
                        format!("Unpinned {i}"),
                        ts,
                        category
                    ])
                    .storage()?;
                let eid = tx.last_insert_rowid();
                ins_em.execute(params![inbox, eid, uid, 0]).storage()?;
                ins_mt
                    .execute(params![inbox, tid, eid, ts, 0, Option::<i64>::None, category])
                    .storage()?;
                uid += 1;
            }

            // Seed 3 pinned threads: 2 Primary and 1 Promotions.
            for (idx, (category, pinned_at)) in [
                (Category::Primary.code(), 1_700_001_000_000_i64),
                (Category::Promotions.code(), 1_700_002_000_000_i64),
                (Category::Primary.code(), 1_700_003_000_000_i64),
            ]
            .into_iter()
            .enumerate()
            {
                ins_thread
                    .execute([format!("<pinned-root-{idx}@x>")])
                    .storage()?;
                let tid = tx.last_insert_rowid();
                ins_email
                    .execute(params![
                        tid,
                        format!("<pinned-msg-{idx}@x>"),
                        format!("Pinned {idx}"),
                        pinned_at,
                        category
                    ])
                    .storage()?;
                let eid = tx.last_insert_rowid();
                ins_em.execute(params![inbox, eid, uid, 1]).storage()?;
                ins_mt
                    .execute(params![
                        inbox,
                        tid,
                        eid,
                        pinned_at,
                        1,
                        Some(pinned_at),
                        category
                    ])
                    .storage()?;
                uid += 1;
            }
            Ok(())
        })
        .unwrap();

    let assert_uses_unified_pinned_index = |store: &Store, phase: &str| {
        let conn = store.read();
        let (scope_filter, _) = scope_predicate(ThreadScope::Unified);
        for category in [None, Some(Category::Primary)] {
            let mut values: Vec<Box<dyn ToSql>> = Vec::new();
            let category_sql = match category {
                Some(cat) => {
                    let index = values.len() + 1;
                    values.push(Box::new(cat.code()));
                    format!("\n           AND mt.category = ?{index}")
                }
                None => String::new(),
            };
            let filter_sql = build_filter_sql(
                QueryGrouping::Threaded,
                &ThreadFilter::default(),
                &mut values,
            );
            let explain_sql = format!(
                "EXPLAIN QUERY PLAN
                 SELECT mt.thread_id, mt.mailbox_id, mt.message_count, mt.unread_count, mt.is_flagged,
                   mt.is_pinned, mt.pinned_at, mt.has_attachment, mt.last_received_at, mt.category,
                   mt.remind_at, mt.reminded, mt.reminder_kind, mt.bypass_signals, {SCOPED_EMAIL_COLUMNS}
                 FROM mailbox_thread mt
                 JOIN email e ON e.id = mt.latest_email_id
                 LEFT JOIN email_mailbox em ON em.mailbox_id = mt.mailbox_id AND em.email_id = e.id
                 WHERE {scope_filter}
                   AND mt.unified = 1
                   AND mt.is_pinned = 1
                   AND {filter_sql}{category_sql}
                 ORDER BY mt.pinned_at DESC, mt.rowid DESC"
            );
            let details: Vec<String> = conn
                .prepare(&explain_sql)
                .unwrap()
                .query_map(params_from_iter(values.iter()), |row| {
                    row.get::<_, String>(3)
                })
                .unwrap()
                .map(|r| r.unwrap())
                .collect();
            assert!(
                details
                    .iter()
                    .any(|line| line.contains("mailbox_thread_unified_pinned_idx")),
                "expected mailbox_thread_unified_pinned_idx ({phase}, category={category:?}), got: {details:?}"
            );
        }
    };

    // Before ANALYZE.
    assert_uses_unified_pinned_index(&store, "before ANALYZE");

    // Verify functional results before ANALYZE.
    let all_pinned = store
        .list_pinned_threads(ThreadScope::Unified, &ThreadFilter::default(), None)
        .unwrap();
    assert_eq!(all_pinned.len(), 3);
    assert_eq!(
        all_pinned
            .iter()
            .map(|t| t.pinned_at.unwrap())
            .collect::<Vec<_>>(),
        vec![1_700_003_000_000, 1_700_002_000_000, 1_700_001_000_000]
    );
    let primary_pinned = store
        .list_pinned_threads(
            ThreadScope::Unified,
            &ThreadFilter::default(),
            Some(Category::Primary),
        )
        .unwrap();
    assert_eq!(primary_pinned.len(), 2);
    assert_eq!(
        primary_pinned
            .iter()
            .map(|t| t.pinned_at.unwrap())
            .collect::<Vec<_>>(),
        vec![1_700_003_000_000, 1_700_001_000_000]
    );
    assert!(
        store
            .list_pinned_threads(ThreadScope::Snoozed, &ThreadFilter::default(), None)
            .unwrap()
            .is_empty()
    );

    // Run ANALYZE and reopen the store so reader connections load the fresh sqlite_stat1 stats.
    store
        .write(|tx| {
            tx.execute_batch("ANALYZE").storage()?;
            Ok(())
        })
        .unwrap();
    drop(store);

    let reopened = Store::open(&db_path).unwrap();
    assert_uses_unified_pinned_index(&reopened, "after ANALYZE");

    let primary_pinned_after = reopened
        .list_pinned_threads(
            ThreadScope::Unified,
            &ThreadFilter::default(),
            Some(Category::Primary),
        )
        .unwrap();
    assert_eq!(primary_pinned_after.len(), 2);
    assert_eq!(
        primary_pinned_after
            .iter()
            .map(|t| t.pinned_at.unwrap())
            .collect::<Vec<_>>(),
        vec![1_700_003_000_000, 1_700_001_000_000]
    );

    drop(reopened);
    let _ = std::fs::remove_dir_all(dir);
}

#[test]
fn unified_smart_folder_scopes_merge_deduplicate_exclude_trash_junk_and_paginate() {
    let (store, _directory) = test_support::store();
    store
        .insert_account(&test_support::account("alice"))
        .unwrap();
    store.insert_account(&test_support::account("bob")).unwrap();

    let mb = |name: &str, role: Option<MailboxRole>| RemoteMailbox {
        remote_name: name.into(),
        name: name.into(),
        depth: 0,
        role,
        selectable: true,
    };

    for account in ["alice", "bob"] {
        store
            .replace_mailboxes(
                account,
                &[
                    mb("INBOX", Some(MailboxRole::Inbox)),
                    mb("Sent", Some(MailboxRole::Sent)),
                    mb("Drafts", Some(MailboxRole::Drafts)),
                    mb("Archive", Some(MailboxRole::Archive)),
                    mb("Trash", Some(MailboxRole::Trash)),
                    mb("Junk", Some(MailboxRole::Junk)),
                    mb("Projects", None),
                ],
            )
            .unwrap();
    }

    let role_id = |account: &str, role: MailboxRole| {
        store.mailbox_by_role(account, role).unwrap().unwrap().id
    };
    let custom_id = |account: &str, name: &str| {
        store
            .list_mailboxes(Some(account))
            .unwrap()
            .into_iter()
            .find(|m| m.name == name)
            .unwrap()
            .id
    };

    let alice_inbox = role_id("alice", MailboxRole::Inbox);
    let alice_sent = role_id("alice", MailboxRole::Sent);
    let alice_drafts = role_id("alice", MailboxRole::Drafts);
    let alice_archive = role_id("alice", MailboxRole::Archive);
    let alice_trash = role_id("alice", MailboxRole::Trash);
    let bob_sent = role_id("bob", MailboxRole::Sent);
    let bob_drafts = role_id("bob", MailboxRole::Drafts);
    let bob_junk = role_id("bob", MailboxRole::Junk);
    let bob_projects = custom_id("bob", "Projects");

    let starred_msg = |uid: u32, mid: &str, refs: &[&str], ts: i64| {
        let mut msg = message(uid, mid, refs, ts, true);
        msg.flags.flagged = true;
        msg
    };

    // Alice Inbox: starred + pinned thread (also duplicated in Archive via same thread).
    store
        .insert_messages(
            "alice",
            alice_inbox,
            &[starred_msg(1, "shared-root@x", &[], 5_000)],
        )
        .unwrap();
    let shared_thread_id = store
        .list_threads(
            ThreadScope::Mailbox(alice_inbox),
            &ThreadFilter::default(),
            None,
            None,
            10,
        )
        .unwrap()
        .threads[0]
        .thread_id;
    store
        .write(|tx| {
            tx.execute(
                "UPDATE mailbox_thread SET is_pinned = 1, pinned_at = ?1 WHERE thread_id = ?2 AND mailbox_id = ?3",
                params![1_700_000_000_000_i64, shared_thread_id, alice_inbox],
            )
            .storage()?;
            Ok(())
        })
        .unwrap();

    // Same thread also appears in Alice Archive (must deduplicate in UnifiedStarred & UnifiedAllMail).
    store
        .insert_messages(
            "alice",
            alice_archive,
            &[starred_msg(2, "shared-reply@x", &["shared-root@x"], 4_500)],
        )
        .unwrap();

    // Bob Projects: starred message in a custom folder.
    store
        .insert_messages(
            "bob",
            bob_projects,
            &[starred_msg(3, "bob-proj@x", &[], 6_000)],
        )
        .unwrap();

    // Starred messages in Trash and Junk must be excluded from UnifiedStarred and UnifiedAllMail.
    store
        .insert_messages(
            "alice",
            alice_trash,
            &[starred_msg(4, "alice-trash@x", &[], 9_000)],
        )
        .unwrap();
    store
        .insert_messages("bob", bob_junk, &[starred_msg(5, "bob-junk@x", &[], 8_500)])
        .unwrap();

    // Sent across both accounts.
    store
        .insert_messages(
            "alice",
            alice_sent,
            &[message(6, "alice-sent@x", &[], 3_000, true)],
        )
        .unwrap();
    store
        .insert_messages(
            "bob",
            bob_sent,
            &[message(7, "bob-sent@x", &[], 7_000, true)],
        )
        .unwrap();

    // Drafts across both accounts.
    store
        .insert_messages(
            "alice",
            alice_drafts,
            &[message(8, "alice-draft@x", &[], 2_000, true)],
        )
        .unwrap();
    store
        .insert_messages(
            "bob",
            bob_drafts,
            &[message(9, "bob-draft@x", &[], 4_000, true)],
        )
        .unwrap();

    // UnifiedStarred: bob-proj (6000), shared-root (5000, pinned+starred & deduplicated); excludes Trash/Junk.
    assert_eq!(store.starred_thread_count().unwrap(), 2);
    assert_eq!(
        subjects(
            &store,
            ThreadScope::UnifiedStarred,
            &ThreadFilter::default()
        ),
        ["Subject 3", "Subject 1"]
    );

    // Cursor pagination on UnifiedStarred (page size 1).
    let mut paged_starred = Vec::new();
    let mut cursor = None;
    loop {
        let page = store
            .list_threads(
                ThreadScope::UnifiedStarred,
                &ThreadFilter::default(),
                None,
                cursor.as_deref(),
                1,
            )
            .unwrap();
        paged_starred.extend(page.threads.into_iter().map(|t| t.latest.subject.unwrap()));
        match page.next_cursor {
            Some(next) => cursor = Some(next),
            None => break,
        }
    }
    assert_eq!(paged_starred, ["Subject 3", "Subject 1"]);

    // UnifiedSent: bob-sent (7000), alice-sent (3000).
    assert_eq!(
        subjects(&store, ThreadScope::UnifiedSent, &ThreadFilter::default()),
        ["Subject 7", "Subject 6"]
    );

    // UnifiedDrafts: bob-draft (4000), alice-draft (2000).
    assert_eq!(
        subjects(&store, ThreadScope::UnifiedDrafts, &ThreadFilter::default()),
        ["Subject 9", "Subject 8"]
    );

    // UnifiedAllMail: merges all non-Trash/non-Junk mailboxes, deduplicates shared thread, sorted DESC.
    assert_eq!(
        subjects(
            &store,
            ThreadScope::UnifiedAllMail,
            &ThreadFilter::default()
        ),
        [
            "Subject 7",
            "Subject 3",
            "Subject 1",
            "Subject 9",
            "Subject 6",
            "Subject 8",
        ]
    );

    // Account filter works on unified smart scopes.
    let bob_only = ThreadFilter {
        account_ids: vec!["bob".into()],
        ..ThreadFilter::default()
    };
    assert_eq!(
        subjects(&store, ThreadScope::UnifiedStarred, &bob_only),
        ["Subject 3"]
    );
    assert_eq!(
        subjects(&store, ThreadScope::UnifiedSent, &bob_only),
        ["Subject 7"]
    );
    assert_eq!(
        subjects(&store, ThreadScope::UnifiedDrafts, &bob_only),
        ["Subject 9"]
    );
    assert_eq!(
        subjects(&store, ThreadScope::UnifiedAllMail, &bob_only),
        ["Subject 7", "Subject 3", "Subject 9"]
    );

    // Pinned section is empty for all four smart scopes.
    for scope in [
        ThreadScope::UnifiedStarred,
        ThreadScope::UnifiedSent,
        ThreadScope::UnifiedDrafts,
        ThreadScope::UnifiedAllMail,
    ] {
        assert!(
            store
                .list_pinned_threads(scope, &ThreadFilter::default(), None)
                .unwrap()
                .is_empty(),
            "expected no pinned section for {scope:?}"
        );
    }

    // Burst bundling is disabled in list_inbox_items for UnifiedAllMail & UnifiedStarred.
    let burst_msgs = vec![
        automated_message(
            101,
            "ci-1@x",
            ("CI Bot", "ci@example.org"),
            "Build 1",
            10_000,
            Some("ci.example.org"),
            false,
        ),
        automated_message(
            102,
            "ci-2@x",
            ("CI Bot", "ci@example.org"),
            "Build 2",
            11_000,
            Some("ci.example.org"),
            false,
        ),
        automated_message(
            103,
            "ci-3@x",
            ("CI Bot", "ci@example.org"),
            "Build 3",
            12_000,
            Some("ci.example.org"),
            false,
        ),
    ];
    store
        .insert_messages("alice", alice_inbox, &burst_msgs)
        .unwrap();
    let all_mail_items = store
        .list_inbox_items(
            ThreadScope::UnifiedAllMail,
            &ThreadFilter::default(),
            None,
            None,
            20,
            &mail_model::BurstBundleConfig::default(),
        )
        .unwrap();
    assert!(
        all_mail_items
            .items
            .iter()
            .all(|item| matches!(item, mail_model::InboxListItem::SingleThread { .. })),
        "expected no burst bundles in UnifiedAllMail"
    );
}

#[test]
fn unified_starred_query_uses_flagged_partial_index() {
    let (store, _directory, inbox, _trash) = setup();
    let mut batch = Vec::new();
    for i in 1..=30u32 {
        let mut msg = message(i, &format!("m-{i}@x"), &[], (i as i64) * 1_000, true);
        msg.flags.flagged = i % 10 == 0;
        batch.push(msg);
    }
    store.insert_messages("alice", inbox, &batch).unwrap();

    let conn = store.read();
    let plan: Vec<String> = conn
        .prepare(
            "EXPLAIN QUERY PLAN \
             SELECT mt.thread_id, mt.mailbox_id \
             FROM mailbox_thread mt \
             JOIN mailbox m ON m.id = mt.mailbox_id \
             WHERE mt.is_flagged = 1 AND (m.role IS NULL OR m.role NOT IN ('trash', 'junk')) \
             ORDER BY mt.last_received_at DESC, mt.rowid DESC",
        )
        .unwrap()
        .query_map([], |row| row.get::<_, String>(3))
        .unwrap()
        .map(|row| row.unwrap())
        .collect();
    let joined = plan.join("\n");
    assert!(
        joined.contains("mailbox_thread_flagged_by_date")
            || joined.contains("mailbox_thread_flagged_by_thread"),
        "expected flagged partial index in query plan, got:\n{joined}"
    );
}

#[test]
fn muted_threads_persist_hide_from_inbox_and_surface_in_muted_scope() {
    let (store, _directory, inbox, _trash) = setup();
    let msg1 = message(1, "m-1@x", &[], 1_000, false);
    let msg2 = message(2, "m-2@x", &[], 2_000, false);
    store
        .insert_messages("alice", inbox, &[msg1, msg2])
        .unwrap();

    let inbox_before = store
        .list_threads(
            ThreadScope::Unified,
            &ThreadFilter::default(),
            None,
            None,
            20,
        )
        .unwrap();
    assert_eq!(inbox_before.threads.len(), 2);
    let target_thread_id = inbox_before
        .threads
        .iter()
        .find(|t| t.latest.subject.as_deref() == Some("Subject 1"))
        .unwrap()
        .thread_id;

    assert!(!store.thread_is_muted(target_thread_id).unwrap());
    assert_eq!(store.muted_thread_count().unwrap(), 0);

    // Mute thread 1 locally (even without moving out of Inbox, e.g. IMAP without Archive)
    store
        .set_threads_muted(&[target_thread_id], true, Some(5_000))
        .unwrap();
    assert!(store.thread_is_muted(target_thread_id).unwrap());
    assert_eq!(store.muted_thread_count().unwrap(), 1);

    // Hidden from Unified Inbox and Inbox mailbox scope
    let unified_after = store
        .list_threads(
            ThreadScope::Unified,
            &ThreadFilter::default(),
            None,
            None,
            20,
        )
        .unwrap();
    assert_eq!(unified_after.threads.len(), 1);
    assert!(
        unified_after
            .threads
            .iter()
            .all(|t| t.thread_id != target_thread_id)
    );

    let inbox_after = store
        .list_threads(
            ThreadScope::Mailbox(inbox),
            &ThreadFilter::default(),
            None,
            None,
            20,
        )
        .unwrap();
    assert_eq!(inbox_after.threads.len(), 1);
    assert!(
        inbox_after
            .threads
            .iter()
            .all(|t| t.thread_id != target_thread_id)
    );

    // Surfaced in ThreadScope::Muted with is_muted = true
    let muted_page = store
        .list_threads(ThreadScope::Muted, &ThreadFilter::default(), None, None, 20)
        .unwrap();
    assert_eq!(muted_page.threads.len(), 1);
    assert_eq!(muted_page.threads[0].thread_id, target_thread_id);
    assert!(muted_page.threads[0].is_muted);

    // Unmute restores visibility in Inbox and clears Muted scope
    store
        .set_threads_muted(&[target_thread_id], false, None)
        .unwrap();
    assert!(!store.thread_is_muted(target_thread_id).unwrap());
    assert_eq!(store.muted_thread_count().unwrap(), 0);
    let unified_restored = store
        .list_threads(
            ThreadScope::Unified,
            &ThreadFilter::default(),
            None,
            None,
            20,
        )
        .unwrap();
    assert_eq!(unified_restored.threads.len(), 2);
}

#[test]
fn unthreaded_mode_expands_threads_chronologically_and_disables_bursts() {
    let (store, _directory, inbox, _trash) = setup();

    let mut root = message(1, "root@x", &[], 1_000, true);
    root.flags.seen = true;
    root.flags.flagged = false;
    let mut reply_1 = message(2, "reply1@x", &["root@x"], 3_000, false);
    reply_1.flags.seen = false;
    reply_1.flags.flagged = true;
    let mut reply_2 = message(3, "reply2@x", &["root@x", "reply1@x"], 5_000, true);
    reply_2.flags.seen = true;

    let other = message(4, "other@x", &[], 4_000, false);

    // Three automated messages that would form a burst bundle in grouped mode
    let burst_msgs = vec![
        automated_message(
            10,
            "ci-1@x",
            ("CI Bot", "ci@example.org"),
            "Build 1",
            10_000,
            Some("ci.example.org"),
            false,
        ),
        automated_message(
            11,
            "ci-2@x",
            ("CI Bot", "ci@example.org"),
            "Build 2",
            11_000,
            Some("ci.example.org"),
            false,
        ),
        automated_message(
            12,
            "ci-3@x",
            ("CI Bot", "ci@example.org"),
            "Build 3",
            12_000,
            Some("ci.example.org"),
            false,
        ),
    ];

    let mut all = vec![root, reply_1, reply_2, other];
    all.extend(burst_msgs);
    store.insert_messages("alice", inbox, &all).unwrap();

    let config = mail_model::BurstBundleConfig::default();

    // Grouped mode collapses root + reply_1 + reply_2 into 1 thread and bundles the 3 CI alerts.
    let grouped = store
        .list_inbox_items_with_grouping(
            ThreadScope::Unified,
            &ThreadFilter::default(),
            None,
            None,
            20,
            &config,
            true,
        )
        .unwrap();
    assert!(
        grouped
            .items
            .iter()
            .any(|item| matches!(item, mail_model::InboxListItem::BurstBundle { .. })),
        "expected a burst bundle in grouped mode"
    );
    let grouped_threads = store
        .list_threads_with_grouping(
            ThreadScope::Mailbox(inbox),
            &ThreadFilter::default(),
            None,
            None,
            20,
            true,
        )
        .unwrap();
    assert_eq!(grouped_threads.threads.len(), 5);

    // Unthreaded mode expands every message as a SingleThread with message_count = 1 and no bursts.
    let unthreaded = store
        .list_inbox_items_with_grouping(
            ThreadScope::Unified,
            &ThreadFilter::default(),
            None,
            None,
            20,
            &config,
            false,
        )
        .unwrap();
    assert_eq!(unthreaded.items.len(), 7);
    assert!(
        unthreaded
            .items
            .iter()
            .all(|item| matches!(item, mail_model::InboxListItem::SingleThread { .. })),
        "expected burst bundling disabled in unthreaded mode"
    );

    let timestamps: Vec<i64> = unthreaded
        .items
        .iter()
        .map(|item| match item {
            mail_model::InboxListItem::SingleThread { thread } => {
                assert_eq!(thread.message_count, 1);
                thread.last_received_at
            }
            mail_model::InboxListItem::BurstBundle { .. } => unreachable!(),
        })
        .collect();
    assert_eq!(
        timestamps,
        vec![12_000, 11_000, 10_000, 5_000, 4_000, 3_000, 1_000]
    );

    // Verify per-message unread/flagged flags on sibling messages in the same thread.
    let reply1_row = unthreaded
        .items
        .iter()
        .find_map(|item| match item {
            mail_model::InboxListItem::SingleThread { thread }
                if thread.last_received_at == 3_000 =>
            {
                Some(thread)
            }
            _ => None,
        })
        .unwrap();
    assert_eq!(reply1_row.unread_count, 1);
    assert!(reply1_row.is_flagged);

    let reply2_row = unthreaded
        .items
        .iter()
        .find_map(|item| match item {
            mail_model::InboxListItem::SingleThread { thread }
                if thread.last_received_at == 5_000 =>
            {
                Some(thread)
            }
            _ => None,
        })
        .unwrap();
    assert_eq!(reply2_row.unread_count, 0);
    assert!(!reply2_row.is_flagged);
    assert_eq!(reply1_row.thread_id, reply2_row.thread_id);
    assert_ne!(reply1_row.latest.id, reply2_row.latest.id);

    // Cursor pagination in unthreaded mode walks all 7 messages without duplicates.
    let page1 = store
        .list_threads_with_grouping(
            ThreadScope::Mailbox(inbox),
            &ThreadFilter::default(),
            None,
            None,
            3,
            false,
        )
        .unwrap();
    assert_eq!(page1.threads.len(), 3);
    let page2 = store
        .list_threads_with_grouping(
            ThreadScope::Mailbox(inbox),
            &ThreadFilter::default(),
            None,
            page1.next_cursor.as_deref(),
            3,
            false,
        )
        .unwrap();
    assert_eq!(page2.threads.len(), 3);
    let page3 = store
        .list_threads_with_grouping(
            ThreadScope::Mailbox(inbox),
            &ThreadFilter::default(),
            None,
            page2.next_cursor.as_deref(),
            3,
            false,
        )
        .unwrap();
    assert_eq!(page3.threads.len(), 1);
    assert!(page3.next_cursor.is_none());

    let paged_ids: Vec<i64> = page1
        .threads
        .iter()
        .chain(page2.threads.iter())
        .chain(page3.threads.iter())
        .map(|t| t.latest.id)
        .collect();
    let unique_ids: std::collections::HashSet<i64> = paged_ids.iter().copied().collect();
    assert_eq!(paged_ids.len(), 7);
    assert_eq!(unique_ids.len(), 7);
}

#[test]
fn unthreaded_pinned_and_filtered_queries_operate_per_message() {
    let (store, _directory, inbox, _trash) = setup();

    let root = message(1, "root@x", &[], 1_000, true);
    let reply = message(2, "reply@x", &["root@x"], 2_000, false);
    store
        .insert_messages("alice", inbox, &[root, reply])
        .unwrap();

    let all_unthreaded = store
        .list_threads_with_grouping(
            ThreadScope::Mailbox(inbox),
            &ThreadFilter::default(),
            None,
            None,
            10,
            false,
        )
        .unwrap();
    assert_eq!(all_unthreaded.threads.len(), 2);
    let reply_id = all_unthreaded.threads[0].latest.id;
    let root_id = all_unthreaded.threads[1].latest.id;

    // Pin only the reply message.
    store
        .set_keywords(&[reply_id], &[mail_model::Keyword::Pinned], &[])
        .unwrap();

    let pinned = store
        .list_pinned_threads_with_grouping(
            ThreadScope::Unified,
            &ThreadFilter::default(),
            None,
            false,
        )
        .unwrap();
    assert_eq!(pinned.len(), 1);
    assert_eq!(pinned[0].latest.id, reply_id);
    assert_eq!(pinned[0].message_count, 1);

    // Non-pinned list excludes the pinned reply but still includes the unpinned root sibling!
    let unpinned = store
        .list_inbox_items_with_grouping(
            ThreadScope::Unified,
            &ThreadFilter::default(),
            None,
            None,
            10,
            &mail_model::BurstBundleConfig::default(),
            false,
        )
        .unwrap();
    assert_eq!(unpinned.items.len(), 1);
    match &unpinned.items[0] {
        mail_model::InboxListItem::SingleThread { thread } => {
            assert_eq!(thread.latest.id, root_id);
        }
        mail_model::InboxListItem::BurstBundle { .. } => panic!("unexpected burst bundle"),
    }

    // Re-enabling grouped mode still returns the single grouped mailbox_thread row intact.
    let grouped_pinned = store
        .list_pinned_threads_with_grouping(
            ThreadScope::Unified,
            &ThreadFilter::default(),
            None,
            true,
        )
        .unwrap();
    assert_eq!(grouped_pinned.len(), 1);
    assert_eq!(grouped_pinned[0].message_count, 2);
}

#[test]
fn unified_sent_and_drafts_use_partial_role_indexes_without_temp_btree() {
    let (store, _directory) = test_support::store();
    for account_id in ["alice", "bob"] {
        store
            .insert_account(&test_support::account(account_id))
            .unwrap();
        let mb = |name: &str, role: Option<MailboxRole>| RemoteMailbox {
            remote_name: name.into(),
            name: name.into(),
            depth: 0,
            role,
            selectable: true,
        };
        store
            .replace_mailboxes(
                account_id,
                &[
                    mb("INBOX", Some(MailboxRole::Inbox)),
                    mb("Sent", Some(MailboxRole::Sent)),
                    mb("Drafts", Some(MailboxRole::Drafts)),
                    mb("Trash", Some(MailboxRole::Trash)),
                ],
            )
            .unwrap();
    }

    let alice_inbox = store
        .mailbox_by_role("alice", MailboxRole::Inbox)
        .unwrap()
        .unwrap()
        .id;
    let alice_sent = store
        .mailbox_by_role("alice", MailboxRole::Sent)
        .unwrap()
        .unwrap()
        .id;
    let alice_drafts = store
        .mailbox_by_role("alice", MailboxRole::Drafts)
        .unwrap()
        .unwrap()
        .id;
    let bob_sent = store
        .mailbox_by_role("bob", MailboxRole::Sent)
        .unwrap()
        .unwrap()
        .id;
    let bob_drafts = store
        .mailbox_by_role("bob", MailboxRole::Drafts)
        .unwrap()
        .unwrap()
        .id;

    let inbox_msgs: Vec<_> = (1..=120u32)
        .map(|i| message(i, &format!("inbox-{i}@x"), &[], i64::from(i) * 1_000, true))
        .collect();
    store
        .insert_messages("alice", alice_inbox, &inbox_msgs)
        .unwrap();

    let alice_sent_msgs: Vec<_> = (1..=40u32)
        .map(|i| {
            message(
                i,
                &format!("alice-sent-{i}@x"),
                &[],
                i64::from(i) * 2_000,
                true,
            )
        })
        .collect();
    let bob_sent_msgs: Vec<_> = (1..=40u32)
        .map(|i| {
            message(
                i,
                &format!("bob-sent-{i}@x"),
                &[],
                i64::from(i) * 2_000 + 500,
                true,
            )
        })
        .collect();
    store
        .insert_messages("alice", alice_sent, &alice_sent_msgs)
        .unwrap();
    store
        .insert_messages("bob", bob_sent, &bob_sent_msgs)
        .unwrap();

    let alice_draft_msgs: Vec<_> = (1..=20u32)
        .map(|i| {
            message(
                i,
                &format!("alice-draft-{i}@x"),
                &[],
                i64::from(i) * 3_000,
                true,
            )
        })
        .collect();
    let bob_draft_msgs: Vec<_> = (1..=20u32)
        .map(|i| {
            message(
                i,
                &format!("bob-draft-{i}@x"),
                &[],
                i64::from(i) * 3_000 + 500,
                true,
            )
        })
        .collect();
    store
        .insert_messages("alice", alice_drafts, &alice_draft_msgs)
        .unwrap();
    store
        .insert_messages("bob", bob_drafts, &bob_draft_msgs)
        .unwrap();

    let uses_index = |plan: &[String], index_name: &str| {
        let regular = format!("USING INDEX {index_name}");
        let covering = format!("USING COVERING INDEX {index_name}");
        plan.iter()
            .any(|detail| detail.contains(&regular) || detail.contains(&covering))
    };

    let all = ThreadFilter::default();
    let cases = [
        (
            "UnifiedSent",
            ThreadScope::UnifiedSent,
            "mailbox_thread_sent_by_date",
            "mailbox_thread_sent_by_thread",
        ),
        (
            "UnifiedDrafts",
            ThreadScope::UnifiedDrafts,
            "mailbox_thread_drafts_by_date",
            "mailbox_thread_drafts_by_thread",
        ),
    ];

    for cursor in [None, Some("50000:500")] {
        for (label, scope, expected_date_idx, expected_thread_idx) in cases {
            let plan = explain_query_plan(&store, scope, &all, None, cursor, 25);
            assert!(
                uses_index(&plan, expected_date_idx),
                "{label} (cursor={cursor:?}) expected {expected_date_idx}, got: {plan:?}"
            );
            assert!(
                uses_index(&plan, expected_thread_idx),
                "{label} (cursor={cursor:?}) expected {expected_thread_idx}, got: {plan:?}"
            );
            assert!(
                !plan.iter().any(|line| line.contains("USE TEMP B-TREE")),
                "{label} (cursor={cursor:?}) must not use temp B-tree: {plan:?}"
            );
            assert!(
                !plan.iter().any(|line| line.contains("mailbox_by_role")),
                "{label} (cursor={cursor:?}) must not join mailbox_by_role: {plan:?}"
            );
        }
    }
}

#[test]
fn unified_sent_and_drafts_pagination_dedup_burst_exclusion_and_role_trigger() {
    let (store, _directory) = test_support::store();
    for account_id in ["alice", "bob"] {
        store
            .insert_account(&test_support::account(account_id))
            .unwrap();
    }

    let mb = |name: &str, role: Option<MailboxRole>| RemoteMailbox {
        remote_name: name.into(),
        name: name.into(),
        depth: 0,
        role,
        selectable: true,
    };

    // Alice has two Sent mailboxes and two Drafts mailboxes to verify multi-mailbox deduplication,
    // plus a custom folder whose role will change dynamically via replace_mailboxes.
    store
        .replace_mailboxes(
            "alice",
            &[
                mb("INBOX", Some(MailboxRole::Inbox)),
                mb("Sent", Some(MailboxRole::Sent)),
                mb("Sent Items", Some(MailboxRole::Sent)),
                mb("Drafts", Some(MailboxRole::Drafts)),
                mb("Saved Drafts", Some(MailboxRole::Drafts)),
                mb("Custom", None),
            ],
        )
        .unwrap();
    store
        .replace_mailboxes(
            "bob",
            &[
                mb("INBOX", Some(MailboxRole::Inbox)),
                mb("Sent", Some(MailboxRole::Sent)),
                mb("Drafts", Some(MailboxRole::Drafts)),
            ],
        )
        .unwrap();

    let all_mailboxes = store.list_mailboxes(None).unwrap();
    let find_mb = |account_id: &str, remote_name: &str| {
        all_mailboxes
            .iter()
            .find(|m| m.account_id == account_id && m.remote_name == remote_name)
            .unwrap()
            .id
    };
    let alice_sent_1 = find_mb("alice", "Sent");
    let alice_sent_2 = find_mb("alice", "Sent Items");
    let alice_drafts_1 = find_mb("alice", "Drafts");
    let alice_drafts_2 = find_mb("alice", "Saved Drafts");
    let alice_custom = find_mb("alice", "Custom");
    let bob_sent = find_mb("bob", "Sent");
    let bob_drafts = find_mb("bob", "Drafts");

    // Insert threads including ties on last_received_at and multi-mailbox duplicates.
    store
        .insert_messages(
            "alice",
            alice_sent_1,
            &[
                message(1, "shared-sent@x", &[], 2_000, true),
                message(2, "alice-sent-tie@x", &[], 4_000, true),
            ],
        )
        .unwrap();
    // Same thread in second Sent mailbox with newer reply -> deduplicated to single thread at 5_000.
    store
        .insert_messages(
            "alice",
            alice_sent_2,
            &[message(
                3,
                "shared-sent-reply@x",
                &["shared-sent@x"],
                5_000,
                true,
            )],
        )
        .unwrap();
    store
        .insert_messages(
            "bob",
            bob_sent,
            &[
                message(4, "bob-sent-tie@x", &[], 4_000, true),
                message(5, "bob-sent-old@x", &[], 1_000, true),
            ],
        )
        .unwrap();

    store
        .insert_messages(
            "alice",
            alice_drafts_1,
            &[message(10, "shared-draft@x", &[], 2_000, true)],
        )
        .unwrap();
    store
        .insert_messages(
            "alice",
            alice_drafts_2,
            &[message(
                11,
                "shared-draft-v2@x",
                &["shared-draft@x"],
                6_000,
                true,
            )],
        )
        .unwrap();
    store
        .insert_messages(
            "bob",
            bob_drafts,
            &[
                message(12, "bob-draft-mid@x", &[], 4_000, true),
                message(13, "bob-draft-old@x", &[], 1_500, true),
            ],
        )
        .unwrap();

    // 1. Multi-mailbox deduplication + cursor pagination (page size 1) on UnifiedSent.
    let mut paged_sent = Vec::new();
    let mut cursor = None;
    loop {
        let page = store
            .list_threads(
                ThreadScope::UnifiedSent,
                &ThreadFilter::default(),
                None,
                cursor.as_deref(),
                1,
            )
            .unwrap();
        paged_sent.extend(
            page.threads
                .into_iter()
                .map(|t| (t.account_id, t.latest.subject.unwrap())),
        );
        match page.next_cursor {
            Some(next) => cursor = Some(next),
            None => break,
        }
    }
    assert_eq!(paged_sent.len(), 4);
    assert_eq!(paged_sent[0], ("alice".into(), "Subject 3".into()));
    assert_eq!(paged_sent[3], ("bob".into(), "Subject 5".into()));
    let tie_subjects: std::collections::HashSet<_> =
        paged_sent[1..3].iter().map(|(_, s)| s.as_str()).collect();
    assert_eq!(
        tie_subjects,
        std::collections::HashSet::from(["Subject 2", "Subject 4"])
    );

    // 2. Multi-mailbox deduplication + cursor pagination (page size 1) on UnifiedDrafts.
    let mut paged_drafts = Vec::new();
    let mut cursor = None;
    loop {
        let page = store
            .list_threads(
                ThreadScope::UnifiedDrafts,
                &ThreadFilter::default(),
                None,
                cursor.as_deref(),
                1,
            )
            .unwrap();
        paged_drafts.extend(page.threads.into_iter().map(|t| t.latest.subject.unwrap()));
        match page.next_cursor {
            Some(next) => cursor = Some(next),
            None => break,
        }
    }
    assert_eq!(paged_drafts, ["Subject 11", "Subject 12", "Subject 13"]);

    // 3. Account filtering.
    let alice_only = ThreadFilter {
        account_ids: vec!["alice".into()],
        ..ThreadFilter::default()
    };
    let alice_sent_page = store
        .list_threads(ThreadScope::UnifiedSent, &alice_only, None, None, 20)
        .unwrap();
    assert_eq!(
        alice_sent_page
            .threads
            .iter()
            .map(|t| t.latest.subject.as_deref().unwrap())
            .collect::<Vec<_>>(),
        ["Subject 3", "Subject 2"]
    );
    let alice_drafts_page = store
        .list_threads(ThreadScope::UnifiedDrafts, &alice_only, None, None, 20)
        .unwrap();
    assert_eq!(
        alice_drafts_page
            .threads
            .iter()
            .map(|t| t.latest.subject.as_deref().unwrap())
            .collect::<Vec<_>>(),
        ["Subject 11"]
    );

    // 4. Burst-bundle exclusion in list_inbox_items for UnifiedSent and UnifiedDrafts.
    let burst_sent = vec![
        automated_message(
            201,
            "sent-burst-1@x",
            ("CI Bot", "ci@example.org"),
            "Sent Build 1",
            20_000,
            Some("ci.example.org"),
            true,
        ),
        automated_message(
            202,
            "sent-burst-2@x",
            ("CI Bot", "ci@example.org"),
            "Sent Build 2",
            21_000,
            Some("ci.example.org"),
            true,
        ),
        automated_message(
            203,
            "sent-burst-3@x",
            ("CI Bot", "ci@example.org"),
            "Sent Build 3",
            22_000,
            Some("ci.example.org"),
            true,
        ),
    ];
    store
        .insert_messages("alice", alice_sent_1, &burst_sent)
        .unwrap();
    let burst_drafts = vec![
        automated_message(
            301,
            "draft-burst-1@x",
            ("CI Bot", "ci@example.org"),
            "Draft Build 1",
            30_000,
            Some("ci.example.org"),
            true,
        ),
        automated_message(
            302,
            "draft-burst-2@x",
            ("CI Bot", "ci@example.org"),
            "Draft Build 2",
            31_000,
            Some("ci.example.org"),
            true,
        ),
        automated_message(
            303,
            "draft-burst-3@x",
            ("CI Bot", "ci@example.org"),
            "Draft Build 3",
            32_000,
            Some("ci.example.org"),
            true,
        ),
    ];
    store
        .insert_messages("alice", alice_drafts_1, &burst_drafts)
        .unwrap();

    for scope in [ThreadScope::UnifiedSent, ThreadScope::UnifiedDrafts] {
        let items = store
            .list_inbox_items(
                scope,
                &ThreadFilter::default(),
                None,
                None,
                30,
                &mail_model::BurstBundleConfig::default(),
            )
            .unwrap();
        assert!(
            items
                .items
                .iter()
                .all(|item| matches!(item, mail_model::InboxListItem::SingleThread { .. })),
            "expected no burst bundles in {scope:?}"
        );
    }

    // 5. mailbox.role update trigger syncs mailbox_thread.mailbox_role.
    store
        .insert_messages(
            "alice",
            alice_custom,
            &[message(400, "custom-role-sync@x", &[], 50_000, true)],
        )
        .unwrap();
    let has_subject = |scope: ThreadScope, target: &str| {
        store
            .list_threads(scope, &ThreadFilter::default(), None, None, 50)
            .unwrap()
            .threads
            .iter()
            .any(|t| t.latest.subject.as_deref() == Some(target))
    };
    assert!(!has_subject(ThreadScope::UnifiedSent, "Subject 400"));
    assert!(!has_subject(ThreadScope::UnifiedDrafts, "Subject 400"));

    // Promote Custom -> Sent via replace_mailboxes.
    store
        .replace_mailboxes(
            "alice",
            &[
                mb("INBOX", Some(MailboxRole::Inbox)),
                mb("Sent", Some(MailboxRole::Sent)),
                mb("Sent Items", Some(MailboxRole::Sent)),
                mb("Drafts", Some(MailboxRole::Drafts)),
                mb("Saved Drafts", Some(MailboxRole::Drafts)),
                mb("Custom", Some(MailboxRole::Sent)),
            ],
        )
        .unwrap();
    assert!(has_subject(ThreadScope::UnifiedSent, "Subject 400"));
    assert!(!has_subject(ThreadScope::UnifiedDrafts, "Subject 400"));

    // Reclassify Custom -> Drafts via replace_mailboxes.
    store
        .replace_mailboxes(
            "alice",
            &[
                mb("INBOX", Some(MailboxRole::Inbox)),
                mb("Sent", Some(MailboxRole::Sent)),
                mb("Sent Items", Some(MailboxRole::Sent)),
                mb("Drafts", Some(MailboxRole::Drafts)),
                mb("Saved Drafts", Some(MailboxRole::Drafts)),
                mb("Custom", Some(MailboxRole::Drafts)),
            ],
        )
        .unwrap();
    assert!(!has_subject(ThreadScope::UnifiedSent, "Subject 400"));
    assert!(has_subject(ThreadScope::UnifiedDrafts, "Subject 400"));

    // Clear Custom role back to None.
    store
        .replace_mailboxes(
            "alice",
            &[
                mb("INBOX", Some(MailboxRole::Inbox)),
                mb("Sent", Some(MailboxRole::Sent)),
                mb("Sent Items", Some(MailboxRole::Sent)),
                mb("Drafts", Some(MailboxRole::Drafts)),
                mb("Saved Drafts", Some(MailboxRole::Drafts)),
                mb("Custom", None),
            ],
        )
        .unwrap();
    assert!(!has_subject(ThreadScope::UnifiedSent, "Subject 400"));
    assert!(!has_subject(ThreadScope::UnifiedDrafts, "Subject 400"));
}

#[test]
fn unthreaded_email_mailbox_denormalized_columns_stay_consistent_across_mutations() {
    let (store, _directory, inbox, _trash) = setup();
    store
        .insert_mailbox(
            "alice",
            &RemoteMailbox {
                remote_name: "Archive".into(),
                name: "Archive".into(),
                depth: 0,
                role: Some(MailboxRole::Archive),
                selectable: true,
            },
        )
        .unwrap();
    let archive = store
        .mailbox_by_role("alice", MailboxRole::Archive)
        .unwrap()
        .unwrap()
        .id;

    let read_cols = |mailbox_id: i64, email_id: i64| -> (i64, i64, i64, i64, Option<i64>) {
        let conn = store.read();
        conn.query_row(
            "SELECT effective_ts, unified, is_muted, is_snoozed, pinned_at
             FROM email_mailbox
             WHERE mailbox_id = ?1 AND email_id = ?2",
            rusqlite::params![mailbox_id, email_id],
            |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?, r.get(4)?)),
        )
        .unwrap()
    };

    // 1. Ingest into INBOX (one pinned, one normal) and Archive.
    let mut m1 = message(1, "m1@x", &[], 1_000, false);
    m1.flags.pinned = true;
    let m2 = message(2, "m2@x", &[], 2_000, false);
    let m3 = message(3, "m3@x", &[], 3_000, false);
    store.insert_messages("alice", inbox, &[m1, m2]).unwrap();
    store.insert_messages("alice", archive, &[m3]).unwrap();

    let e1 = store
        .email_id_by_message_id("alice", inbox, "m1@x")
        .unwrap()
        .unwrap();
    let e2 = store
        .email_id_by_message_id("alice", inbox, "m2@x")
        .unwrap()
        .unwrap();
    let e3 = store
        .email_id_by_message_id("alice", archive, "m3@x")
        .unwrap()
        .unwrap();

    let (eff1, uni1, muted1, snoozed1, pin1) = read_cols(inbox, e1);
    assert_eq!((eff1, uni1, muted1, snoozed1), (1_000, 1, 0, 0));
    assert!(pin1.is_some());
    assert_eq!(read_cols(inbox, e2), (2_000, 1, 0, 0, None));
    assert_eq!(read_cols(archive, e3), (3_000, 0, 0, 0, None));

    // 2. Flag updates: unpin e1 via update_flags_with_pinned(sync_pinned=true) and pin e2 via set_keywords.
    store
        .update_flags_with_pinned(inbox, &[(1, Flags::default())], true)
        .unwrap();
    assert_eq!(read_cols(inbox, e1).4, None);

    store
        .set_keywords(&[e2], &[mail_model::Keyword::Pinned], &[])
        .unwrap();
    let pin2 = read_cols(inbox, e2).4;
    assert!(pin2.is_some());

    // Re-updating flags with sync_pinned=false preserves pinned_at.
    let seen_only = Flags {
        seen: true,
        ..Flags::default()
    };
    store
        .update_flags_with_pinned(inbox, &[(2, seen_only)], false)
        .unwrap();
    assert_eq!(read_cols(inbox, e2).4, pin2);

    // Unpinning via set_keywords clears pinned_at.
    store
        .set_keywords(&[e2], &[], &[mail_model::Keyword::Pinned])
        .unwrap();
    assert_eq!(read_cols(inbox, e2).4, None);

    // 3. Muting and unmuting a thread updates email_mailbox.is_muted, and new replies inherit is_muted = 1.
    let t2 = store.email_thread_id(e2).unwrap().unwrap();
    store
        .write_tx(|tx| tx.set_threads_muted(&[t2], true, Some(5_000)))
        .unwrap();
    assert_eq!(read_cols(inbox, e2).2, 1);

    let reply_to_muted = message(4, "m2-reply@x", &["m2@x"], 4_000, false);
    store
        .insert_messages("alice", inbox, &[reply_to_muted])
        .unwrap();
    let e4 = store
        .email_id_by_message_id("alice", inbox, "m2-reply@x")
        .unwrap()
        .unwrap();
    assert_eq!(read_cols(inbox, e4).2, 1);

    store
        .write_tx(|tx| tx.unmute_threads_for_emails(&[e2]))
        .unwrap();
    assert_eq!(read_cols(inbox, e2).2, 0);
    assert_eq!(read_cols(inbox, e4).2, 0);

    // 4. Snoozing and reminder surfacing update is_snoozed and effective_ts.
    store.set_reminder(e1, 10_000).unwrap();
    assert_eq!(read_cols(inbox, e1), (1_000, 1, 0, 1, None));

    store.surface_due_reminders(10_500).unwrap();
    assert_eq!(read_cols(inbox, e1), (10_000, 1, 0, 0, None));

    let t1 = store.email_thread_id(e1).unwrap().unwrap();
    store.clear_thread_reminders(t1).unwrap();
    assert_eq!(read_cols(inbox, e1), (1_000, 1, 0, 0, None));

    // 5. Moving emails updates unified while preserving effective_ts, is_muted, is_snoozed, pinned_at.
    store
        .set_keywords(&[e1], &[mail_model::Keyword::Pinned], &[])
        .unwrap();
    let e1_pin = read_cols(inbox, e1).4;
    store.move_emails(&[e1], inbox, Some(archive)).unwrap();
    assert_eq!(read_cols(archive, e1), (1_000, 0, 0, 0, e1_pin));

    store.move_emails(&[e1], archive, Some(inbox)).unwrap();
    assert_eq!(read_cols(inbox, e1), (1_000, 1, 0, 0, e1_pin));

    // 6. Mailbox role changes keep email_mailbox.unified synchronized.
    store
        .insert_mailbox(
            "alice",
            &RemoteMailbox {
                remote_name: "Archive".into(),
                name: "Archive".into(),
                depth: 0,
                role: Some(MailboxRole::Inbox),
                selectable: true,
            },
        )
        .unwrap();
    assert_eq!(read_cols(archive, e3).1, 1);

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
    assert_eq!(read_cols(archive, e3).1, 0);
}

#[test]
fn unthreaded_all_eight_scopes_functional_parity_and_pagination() {
    let (store, _dir) = crate::test_support::store();
    store
        .insert_account(&crate::test_support::account("alice"))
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
                RemoteMailbox {
                    remote_name: "Sent".into(),
                    name: "Sent".into(),
                    depth: 0,
                    role: Some(MailboxRole::Sent),
                    selectable: true,
                },
                RemoteMailbox {
                    remote_name: "Drafts".into(),
                    name: "Drafts".into(),
                    depth: 0,
                    role: Some(MailboxRole::Drafts),
                    selectable: true,
                },
                RemoteMailbox {
                    remote_name: "Trash".into(),
                    name: "Trash".into(),
                    depth: 0,
                    role: Some(MailboxRole::Trash),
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
    let sent = store
        .mailbox_by_role("alice", MailboxRole::Sent)
        .unwrap()
        .unwrap()
        .id;
    let drafts = store
        .mailbox_by_role("alice", MailboxRole::Drafts)
        .unwrap()
        .unwrap()
        .id;
    let trash = store
        .mailbox_by_role("alice", MailboxRole::Trash)
        .unwrap()
        .unwrap()
        .id;

    let mut m_inbox_1 = message(1, "i1@x", &[], 1_000, false);
    m_inbox_1.flags.flagged = true;
    let mut m_inbox_2 = message(2, "i2@x", &["i1@x"], 2_000, false);
    m_inbox_2.flags.flagged = true;
    let m_snoozed = message(3, "snoozed@x", &[], 3_000, false);
    let m_muted = message(4, "muted@x", &[], 4_000, false);
    let m_surfaced = message(5, "surfaced@x", &[], 1_500, false);
    let m_tie_a = message(6, "tie-a@x", &[], 2_500, false);
    let m_tie_b = message(7, "tie-b@x", &[], 2_500, false);

    store
        .insert_messages(
            "alice",
            inbox,
            &[
                m_inbox_1.clone(),
                m_inbox_2,
                m_snoozed,
                m_muted,
                m_surfaced,
                m_tie_a,
                m_tie_b,
            ],
        )
        .unwrap();
    // Duplicate m_inbox_1 into Archive (should deduplicate preferring inbox!)
    let mut m_dup_archive = m_inbox_1;
    m_dup_archive.uid = 10;
    let m_archive_only = message(11, "arch@x", &[], 3_500, false);
    store
        .insert_messages("alice", archive, &[m_dup_archive, m_archive_only])
        .unwrap();
    store
        .insert_messages("alice", sent, &[message(20, "sent@x", &[], 5_000, false)])
        .unwrap();
    store
        .insert_messages(
            "alice",
            drafts,
            &[message(30, "draft@x", &[], 6_000, false)],
        )
        .unwrap();
    let mut m_trash = message(40, "trash@x", &[], 7_000, false);
    m_trash.flags.flagged = true;
    store.insert_messages("alice", trash, &[m_trash]).unwrap();

    let e_i1 = store
        .email_id_by_message_id("alice", inbox, "i1@x")
        .unwrap()
        .unwrap();
    let e_i2 = store
        .email_id_by_message_id("alice", inbox, "i2@x")
        .unwrap()
        .unwrap();
    let e_snoozed = store
        .email_id_by_message_id("alice", inbox, "snoozed@x")
        .unwrap()
        .unwrap();
    let e_muted = store
        .email_id_by_message_id("alice", inbox, "muted@x")
        .unwrap()
        .unwrap();
    let e_surfaced = store
        .email_id_by_message_id("alice", inbox, "surfaced@x")
        .unwrap()
        .unwrap();
    let e_tie_a = store
        .email_id_by_message_id("alice", inbox, "tie-a@x")
        .unwrap()
        .unwrap();
    let e_tie_b = store
        .email_id_by_message_id("alice", inbox, "tie-b@x")
        .unwrap()
        .unwrap();
    let e_arch = store
        .email_id_by_message_id("alice", archive, "arch@x")
        .unwrap()
        .unwrap();
    let e_sent = store
        .email_id_by_message_id("alice", sent, "sent@x")
        .unwrap()
        .unwrap();
    let e_draft = store
        .email_id_by_message_id("alice", drafts, "draft@x")
        .unwrap()
        .unwrap();

    // Snooze e_snoozed (active) and surface e_surfaced at 9_000.
    store.set_reminder(e_snoozed, 20_000).unwrap();
    store.set_reminder(e_surfaced, 9_000).unwrap();
    store.surface_due_reminders(9_500).unwrap();

    // Mute e_muted.
    let t_muted = store.email_thread_id(e_muted).unwrap().unwrap();
    store
        .write_tx(|tx| tx.set_threads_muted(&[t_muted], true, Some(8_000)))
        .unwrap();

    // Helper to collect all pages with small page size = 2.
    let collect_all = |scope: ThreadScope| -> Vec<(i64, i64, i64)> {
        let mut cursor: Option<String> = None;
        let mut rows = Vec::new();
        loop {
            let page = store
                .list_threads_with_grouping(
                    scope,
                    &ThreadFilter::default(),
                    None,
                    cursor.as_deref(),
                    2,
                    false,
                )
                .unwrap();
            for t in &page.threads {
                rows.push((t.latest.id, t.mailbox_id, t.last_received_at));
            }
            if page.next_cursor.is_none() {
                break;
            }
            cursor = page.next_cursor;
        }
        rows
    };

    // 1. Unified Inbox: excludes snoozed and muted, orders surfaced (9000) first, tie-breaks 2500 by email_id DESC.
    let expected_inbox = vec![
        (e_surfaced, inbox, 9_000),
        (e_tie_b, inbox, 2_500),
        (e_tie_a, inbox, 2_500),
        (e_i2, inbox, 2_000),
        (e_i1, inbox, 1_000),
    ];
    assert_eq!(collect_all(ThreadScope::Unified), expected_inbox);

    // 2. Single Mailbox (INBOX): identical to Unified here.
    assert_eq!(collect_all(ThreadScope::Mailbox(inbox)), expected_inbox);

    // 3. Single Mailbox (Archive): contains archive copy of e_i1 and e_arch.
    assert_eq!(
        collect_all(ThreadScope::Mailbox(archive)),
        vec![(e_arch, archive, 3_500), (e_i1, archive, 1_000)]
    );

    // 4. UnifiedStarred: excludes trash, deduplicates e_i1 preferring inbox.
    assert_eq!(
        collect_all(ThreadScope::UnifiedStarred),
        vec![(e_i2, inbox, 2_000), (e_i1, inbox, 1_000)]
    );

    // 5. UnifiedSent
    assert_eq!(
        collect_all(ThreadScope::UnifiedSent),
        vec![(e_sent, sent, 5_000)]
    );

    // 6. UnifiedDrafts
    assert_eq!(
        collect_all(ThreadScope::UnifiedDrafts),
        vec![(e_draft, drafts, 6_000)]
    );

    // 7. UnifiedAllMail: excludes trash, deduplicates e_i1 preferring inbox, orders by effective_ts DESC.
    assert_eq!(
        collect_all(ThreadScope::UnifiedAllMail),
        vec![
            (e_surfaced, inbox, 9_000),
            (e_draft, drafts, 6_000),
            (e_sent, sent, 5_000),
            (e_muted, inbox, 4_000),
            (e_arch, archive, 3_500),
            (e_snoozed, inbox, 3_000),
            (e_tie_b, inbox, 2_500),
            (e_tie_a, inbox, 2_500),
            (e_i2, inbox, 2_000),
            (e_i1, inbox, 1_000),
        ]
    );

    // 8. Snoozed: only active snoozed email.
    assert_eq!(
        collect_all(ThreadScope::Snoozed),
        vec![(e_snoozed, inbox, 3_000)]
    );

    // 9. Muted: only muted email.
    assert_eq!(
        collect_all(ThreadScope::Muted),
        vec![(e_muted, inbox, 4_000)]
    );
}

#[test]
fn unthreaded_query_plans_use_email_mailbox_indexes_without_temp_btree_or_mailbox_thread() {
    let (store, _dir) = crate::test_support::store();
    store
        .insert_account(&crate::test_support::account("alice"))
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
                RemoteMailbox {
                    remote_name: "Trash".into(),
                    name: "Trash".into(),
                    depth: 0,
                    role: Some(MailboxRole::Trash),
                    selectable: true,
                },
                RemoteMailbox {
                    remote_name: "Sent".into(),
                    name: "Sent".into(),
                    depth: 0,
                    role: Some(MailboxRole::Sent),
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
    let archive = store
        .mailbox_by_role("alice", MailboxRole::Archive)
        .unwrap()
        .unwrap()
        .id;
    let sent = store
        .mailbox_by_role("alice", MailboxRole::Sent)
        .unwrap()
        .unwrap()
        .id;
    let drafts = store
        .mailbox_by_role("alice", MailboxRole::Drafts)
        .unwrap()
        .unwrap()
        .id;

    let mut inbox_msgs = Vec::new();
    for i in 1..=200_u32 {
        let mut msg = message(i, &format!("m{i}@x"), &[], i64::from(i) * 1_000, false);
        if i % 10 == 0 {
            msg.flags.flagged = true;
        }
        inbox_msgs.push(msg);
    }
    store.insert_messages("alice", inbox, &inbox_msgs).unwrap();
    let arch_msgs: Vec<_> = (201..=250_u32)
        .map(|i| message(i, &format!("a{i}@x"), &[], i64::from(i) * 1_000, false))
        .collect();
    store.insert_messages("alice", archive, &arch_msgs).unwrap();
    let sent_msgs: Vec<_> = (251..=270_u32)
        .map(|i| message(i, &format!("s{i}@x"), &[], i64::from(i) * 1_000, true))
        .collect();
    store.insert_messages("alice", sent, &sent_msgs).unwrap();
    let draft_msgs: Vec<_> = (271..=290_u32)
        .map(|i| message(i, &format!("d{i}@x"), &[], i64::from(i) * 1_000, true))
        .collect();
    store.insert_messages("alice", drafts, &draft_msgs).unwrap();

    // Mute a few threads so Muted scope has rows.
    let muted_e = store
        .email_id_by_message_id("alice", inbox, "m5@x")
        .unwrap()
        .unwrap();
    let muted_t = store.email_thread_id(muted_e).unwrap().unwrap();
    store
        .write_tx(|tx| tx.set_threads_muted(&[muted_t], true, Some(500_000)))
        .unwrap();

    // Run ANALYZE so SQLite has realistic statistics.
    store
        .write_tx(|tx| {
            tx.transaction.execute_batch("ANALYZE;").storage()?;
            Ok(())
        })
        .unwrap();

    let explain = |sql: &str, values: &[Box<dyn ToSql>]| -> String {
        let conn = store.read();
        let mut stmt = conn.prepare(&format!("EXPLAIN QUERY PLAN {sql}")).unwrap();
        let rows: Vec<String> = stmt
            .query_map(params_from_iter(values.iter()), |row| {
                row.get::<_, String>(3)
            })
            .unwrap()
            .map(|r| r.unwrap())
            .collect();
        rows.join("\n")
    };

    let list_cases = [
        (
            "Unified Inbox (page 1)",
            ThreadScope::Unified,
            None,
            &["email_mailbox_unified_inbox_idx"][..],
            false,
        ),
        (
            "Unified Inbox (page 2)",
            ThreadScope::Unified,
            Some("150000:150"),
            &["email_mailbox_unified_inbox_idx"][..],
            false,
        ),
        (
            "Single INBOX (page 1)",
            ThreadScope::Mailbox(inbox),
            None,
            &["email_mailbox_by_date_idx"][..],
            false,
        ),
        (
            "Single INBOX (page 2)",
            ThreadScope::Mailbox(inbox),
            Some("150000:150"),
            &["email_mailbox_by_date_idx"][..],
            false,
        ),
        (
            "UnifiedSent (page 1)",
            ThreadScope::UnifiedSent,
            None,
            &[
                "email_mailbox_sent_by_date_idx",
                "email_mailbox_sent_by_email_idx",
            ][..],
            true,
        ),
        (
            "UnifiedSent (page 2)",
            ThreadScope::UnifiedSent,
            Some("260000:260"),
            &[
                "email_mailbox_sent_by_date_idx",
                "email_mailbox_sent_by_email_idx",
            ][..],
            true,
        ),
        (
            "UnifiedDrafts (page 1)",
            ThreadScope::UnifiedDrafts,
            None,
            &[
                "email_mailbox_drafts_by_date_idx",
                "email_mailbox_drafts_by_email_idx",
            ][..],
            true,
        ),
        (
            "UnifiedDrafts (page 2)",
            ThreadScope::UnifiedDrafts,
            Some("280000:280"),
            &[
                "email_mailbox_drafts_by_date_idx",
                "email_mailbox_drafts_by_email_idx",
            ][..],
            true,
        ),
        (
            "UnifiedAllMail",
            ThreadScope::UnifiedAllMail,
            None,
            &["email_mailbox_by_effective_ts_idx"][..],
            false,
        ),
        (
            "UnifiedStarred",
            ThreadScope::UnifiedStarred,
            None,
            &["email_mailbox_flagged_by_date_idx"][..],
            false,
        ),
        (
            "Muted",
            ThreadScope::Muted,
            None,
            &["email_mailbox_muted_by_date_idx"][..],
            false,
        ),
    ];

    for (label, scope, cursor, expected_idxs, forbid_mailbox_join) in list_cases {
        let (sql, values) = list_threads_query_with_grouping(
            scope,
            &ThreadFilter::default(),
            None,
            cursor,
            50,
            false,
        );
        assert!(
            !sql.contains("mailbox_thread"),
            "{label} SQL unexpectedly references mailbox_thread:\n{sql}"
        );
        if forbid_mailbox_join {
            assert!(
                !sql.contains("CROSS JOIN mailbox m"),
                "{label} SQL unexpectedly joins mailbox:\n{sql}"
            );
        }
        let plan = explain(&sql, &values);
        assert!(
            !plan.contains("USE TEMP B-TREE FOR ORDER BY"),
            "{label} unexpectedly used temp B-tree for ORDER BY:\n{plan}"
        );
        assert!(
            !plan.contains("mailbox_thread"),
            "{label} plan unexpectedly touched mailbox_thread:\n{plan}"
        );
        for expected_idx in expected_idxs {
            assert!(
                plan.contains(expected_idx),
                "{label} plan did not use expected index {expected_idx}:\n{plan}"
            );
        }
    }

    let pinned_cases = [
        (
            "Pinned Unified Inbox",
            ThreadScope::Unified,
            "email_mailbox_unified_pinned_idx",
        ),
        (
            "Pinned Single INBOX",
            ThreadScope::Mailbox(inbox),
            "email_mailbox_mailbox_pinned_idx",
        ),
    ];

    for (label, scope, expected_idx) in pinned_cases {
        let (sql, values) =
            list_pinned_threads_query_with_grouping(scope, &ThreadFilter::default(), None, false);
        assert!(
            !sql.contains("mailbox_thread"),
            "{label} SQL unexpectedly references mailbox_thread:\n{sql}"
        );
        let plan = explain(&sql, &values);
        assert!(
            !plan.contains("USE TEMP B-TREE FOR ORDER BY"),
            "{label} unexpectedly used temp B-tree for ORDER BY:\n{plan}"
        );
        assert!(
            !plan.contains("mailbox_thread"),
            "{label} plan unexpectedly touched mailbox_thread:\n{plan}"
        );
        assert!(
            plan.contains(expected_idx),
            "{label} plan did not use expected index {expected_idx}:\n{plan}"
        );
    }
}

#[test]
fn unthreaded_sent_and_drafts_dedup_pagination_moves_and_role_trigger() {
    let (store, _dir) = crate::test_support::store();
    store
        .insert_account(&crate::test_support::account("alice"))
        .unwrap();
    let mb = |name: &str, role: Option<MailboxRole>| RemoteMailbox {
        remote_name: name.into(),
        name: name.into(),
        depth: 0,
        role,
        selectable: true,
    };
    store
        .replace_mailboxes(
            "alice",
            &[
                mb("INBOX", Some(MailboxRole::Inbox)),
                mb("Sent", Some(MailboxRole::Sent)),
                mb("Sent Items", Some(MailboxRole::Sent)),
                mb("Drafts", Some(MailboxRole::Drafts)),
                mb("Saved Drafts", Some(MailboxRole::Drafts)),
                mb("Custom", None),
            ],
        )
        .unwrap();
    let mailboxes = store.list_mailboxes(Some("alice")).unwrap();
    let id_of = |name: &str| mailboxes.iter().find(|m| m.remote_name == name).unwrap().id;
    let inbox = id_of("INBOX");
    let sent_1 = id_of("Sent");
    let sent_2 = id_of("Sent Items");
    let drafts_1 = id_of("Drafts");
    let drafts_2 = id_of("Saved Drafts");
    let custom = id_of("Custom");
    assert!(sent_2 > sent_1);
    assert!(drafts_2 > drafts_1);

    // Same email linked to two Sent mailboxes should deduplicate to the highest mailbox_id (sent_2).
    store
        .insert_messages(
            "alice",
            sent_1,
            &[
                message(1, "dup-sent@x", &[], 3_000, true),
                message(2, "only-sent1@x", &[], 1_000, true),
            ],
        )
        .unwrap();
    store
        .insert_messages(
            "alice",
            sent_2,
            &[
                message(3, "dup-sent@x", &[], 3_000, true),
                message(4, "only-sent2@x", &[], 2_000, true),
            ],
        )
        .unwrap();

    // Same email linked to two Drafts mailboxes should deduplicate to the highest mailbox_id (drafts_2).
    store
        .insert_messages(
            "alice",
            drafts_1,
            &[
                message(10, "dup-draft@x", &[], 3_500, true),
                message(11, "only-draft1@x", &[], 1_500, true),
            ],
        )
        .unwrap();
    store
        .insert_messages(
            "alice",
            drafts_2,
            &[
                message(12, "dup-draft@x", &[], 3_500, true),
                message(13, "only-draft2@x", &[], 2_500, true),
            ],
        )
        .unwrap();

    let collect_unthreaded = |scope: ThreadScope| -> Vec<(i64, i64, i64)> {
        let mut all = Vec::new();
        let mut cursor: Option<String> = None;
        loop {
            let page = store
                .list_threads_with_grouping(
                    scope,
                    &ThreadFilter::default(),
                    None,
                    cursor.as_deref(),
                    1,
                    false,
                )
                .unwrap();
            for item in page.threads {
                all.push((item.latest.id, item.mailbox_id, item.last_received_at));
            }
            match page.next_cursor {
                Some(next) => cursor = Some(next),
                None => break,
            }
        }
        all
    };

    let e_dup_sent = store
        .email_id_by_message_id("alice", sent_1, "dup-sent@x")
        .unwrap()
        .unwrap();
    let e_sent1 = store
        .email_id_by_message_id("alice", sent_1, "only-sent1@x")
        .unwrap()
        .unwrap();
    let e_sent2 = store
        .email_id_by_message_id("alice", sent_2, "only-sent2@x")
        .unwrap()
        .unwrap();
    assert_eq!(
        collect_unthreaded(ThreadScope::UnifiedSent),
        vec![
            (e_dup_sent, sent_2, 3_000),
            (e_sent2, sent_2, 2_000),
            (e_sent1, sent_1, 1_000),
        ]
    );

    let e_dup_draft = store
        .email_id_by_message_id("alice", drafts_1, "dup-draft@x")
        .unwrap()
        .unwrap();
    let e_draft1 = store
        .email_id_by_message_id("alice", drafts_1, "only-draft1@x")
        .unwrap()
        .unwrap();
    let e_draft2 = store
        .email_id_by_message_id("alice", drafts_2, "only-draft2@x")
        .unwrap()
        .unwrap();
    assert_eq!(
        collect_unthreaded(ThreadScope::UnifiedDrafts),
        vec![
            (e_dup_draft, drafts_2, 3_500),
            (e_draft2, drafts_2, 2_500),
            (e_draft1, drafts_1, 1_500),
        ]
    );

    // Local move updates email_mailbox.mailbox_role for target mailbox.
    store
        .insert_messages(
            "alice",
            inbox,
            &[message(20, "movable@x", &[], 4_000, true)],
        )
        .unwrap();
    let e_movable = store
        .email_id_by_message_id("alice", inbox, "movable@x")
        .unwrap()
        .unwrap();
    let role_of = |mailbox_id: i64, email_id: i64| -> Option<String> {
        store
            .read()
            .query_row(
                "SELECT mailbox_role FROM email_mailbox WHERE mailbox_id = ?1 AND email_id = ?2",
                rusqlite::params![mailbox_id, email_id],
                |row| row.get(0),
            )
            .unwrap()
    };
    assert_eq!(role_of(inbox, e_movable).as_deref(), Some("inbox"));

    store
        .move_emails(&[e_movable], inbox, Some(sent_1))
        .unwrap();
    assert_eq!(role_of(sent_1, e_movable).as_deref(), Some("sent"));
    assert_eq!(
        collect_unthreaded(ThreadScope::UnifiedSent)[0],
        (e_movable, sent_1, 4_000)
    );

    store
        .move_emails(&[e_movable], sent_1, Some(drafts_1))
        .unwrap();
    assert_eq!(role_of(drafts_1, e_movable).as_deref(), Some("drafts"));
    assert_eq!(
        collect_unthreaded(ThreadScope::UnifiedDrafts)[0],
        (e_movable, drafts_1, 4_000)
    );
    assert!(
        !collect_unthreaded(ThreadScope::UnifiedSent)
            .iter()
            .any(|&(id, _, _)| id == e_movable)
    );

    store
        .move_emails(&[e_movable], drafts_1, Some(custom))
        .unwrap();
    assert_eq!(role_of(custom, e_movable), None);
    assert!(
        !collect_unthreaded(ThreadScope::UnifiedDrafts)
            .iter()
            .any(|&(id, _, _)| id == e_movable)
    );

    // Role reassignment via replace_mailboxes fires mailbox_after_update_role_email_mailbox trigger.
    let update_custom_role = |role: Option<MailboxRole>| {
        store
            .replace_mailboxes(
                "alice",
                &[
                    mb("INBOX", Some(MailboxRole::Inbox)),
                    mb("Sent", Some(MailboxRole::Sent)),
                    mb("Sent Items", Some(MailboxRole::Sent)),
                    mb("Drafts", Some(MailboxRole::Drafts)),
                    mb("Saved Drafts", Some(MailboxRole::Drafts)),
                    mb("Custom", role),
                ],
            )
            .unwrap();
    };

    update_custom_role(Some(MailboxRole::Sent));
    assert_eq!(role_of(custom, e_movable).as_deref(), Some("sent"));
    assert_eq!(
        collect_unthreaded(ThreadScope::UnifiedSent)[0],
        (e_movable, custom, 4_000)
    );

    update_custom_role(Some(MailboxRole::Drafts));
    assert_eq!(role_of(custom, e_movable).as_deref(), Some("drafts"));
    assert!(
        !collect_unthreaded(ThreadScope::UnifiedSent)
            .iter()
            .any(|&(id, _, _)| id == e_movable)
    );
    assert_eq!(
        collect_unthreaded(ThreadScope::UnifiedDrafts)[0],
        (e_movable, custom, 4_000)
    );

    update_custom_role(None);
    assert_eq!(role_of(custom, e_movable), None);
    assert!(
        !collect_unthreaded(ThreadScope::UnifiedDrafts)
            .iter()
            .any(|&(id, _, _)| id == e_movable)
    );
}

#[test]
#[ignore = "benchmark"]
fn benchmark_unthreaded_list_and_pinned_20k_emails() {
    let (store, _dir) = crate::test_support::store();
    for acc in ["alice", "bob"] {
        store
            .insert_account(&crate::test_support::account(acc))
            .unwrap();
        store
            .replace_mailboxes(
                acc,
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
                    RemoteMailbox {
                        remote_name: "Sent".into(),
                        name: "Sent".into(),
                        depth: 0,
                        role: Some(MailboxRole::Sent),
                        selectable: true,
                    },
                    RemoteMailbox {
                        remote_name: "Trash".into(),
                        name: "Trash".into(),
                        depth: 0,
                        role: Some(MailboxRole::Trash),
                        selectable: true,
                    },
                ],
            )
            .unwrap();
    }

    let alice_inbox = store
        .mailbox_by_role("alice", MailboxRole::Inbox)
        .unwrap()
        .unwrap()
        .id;
    let alice_archive = store
        .mailbox_by_role("alice", MailboxRole::Archive)
        .unwrap()
        .unwrap()
        .id;
    let bob_inbox = store
        .mailbox_by_role("bob", MailboxRole::Inbox)
        .unwrap()
        .unwrap()
        .id;
    let bob_archive = store
        .mailbox_by_role("bob", MailboxRole::Archive)
        .unwrap()
        .unwrap()
        .id;

    // Seed 20,000 emails across 10,000 threads (2 messages per thread), 2 accounts, 8 mailboxes.
    store
        .write_tx(|tx| {
            let mut insert_thread = tx
                .transaction
                .prepare("INSERT INTO thread (id, account_id, root, is_muted) VALUES (?1, ?2, ?3, ?4)")
                .storage()?;
            let mut insert_email = tx
                .transaction
                .prepare(
                    "INSERT INTO email (id, account_id, thread_id, subject, from_json, to_json, cc_json, reply_to_json, received_at, is_seen, is_flagged)
                     VALUES (?1, ?2, ?3, ?4, '[]', '[]', '[]', '[]', ?5, ?6, ?7)",
                )
                .storage()?;
            let mut insert_em = tx
                .transaction
                .prepare(
                    "INSERT INTO email_mailbox (mailbox_id, email_id, uid, is_seen, is_flagged, is_answered, is_draft, is_pinned, effective_ts, unified, is_muted, is_snoozed, pinned_at)
                     VALUES (?1, ?2, ?3, ?4, ?5, 0, 0, 0, ?6, ?7, ?8, 0, NULL)",
                )
                .storage()?;

            for t in 1..=10_000_i64 {
                let is_alice = t <= 5_000;
                let acc = if is_alice { "alice" } else { "bob" };
                let is_muted = i64::from(t % 100 == 0);
                insert_thread
                    .execute(rusqlite::params![t, acc, format!("t{t}@x"), is_muted])
                    .storage()?;
                let in_inbox = t % 4 != 0;
                let mailbox_id = match (is_alice, in_inbox) {
                    (true, true) => alice_inbox,
                    (true, false) => alice_archive,
                    (false, true) => bob_inbox,
                    (false, false) => bob_archive,
                };
                let unified = i64::from(in_inbox);
                for offset in 0..2_i64 {
                    let email_id = (t - 1) * 2 + offset + 1;
                    let ts = 1_700_000_000_000_i64 + email_id * 1_000;
                    let is_seen = i64::from(email_id % 3 != 0);
                    let is_flagged = i64::from(email_id % 50 == 0);
                    insert_email
                        .execute(rusqlite::params![
                            email_id,
                            acc,
                            t,
                            format!("Subject {email_id}"),
                            ts,
                            is_seen,
                            is_flagged,
                        ])
                        .storage()?;
                    insert_em
                        .execute(rusqlite::params![
                            mailbox_id,
                            email_id,
                            email_id,
                            is_seen,
                            is_flagged,
                            ts,
                            unified,
                            is_muted,
                        ])
                        .storage()?;
                }
            }
            tx.transaction.execute_batch("ANALYZE;").storage()?;
            Ok(())
        })
        .unwrap();

    fn median_ms(mut f: impl FnMut()) -> f64 {
        for _ in 0..5 {
            f();
        }
        let mut samples = Vec::with_capacity(21);
        for _ in 0..21 {
            let start = std::time::Instant::now();
            f();
            samples.push(start.elapsed().as_secs_f64() * 1000.0);
        }
        samples.sort_by(|a, b| a.total_cmp(b));
        samples[samples.len() / 2]
    }

    let unified_ms = median_ms(|| {
        let page = store
            .list_threads_with_grouping(
                ThreadScope::Unified,
                &ThreadFilter::default(),
                None,
                None,
                50,
                false,
            )
            .unwrap();
        assert_eq!(page.threads.len(), 50);
    });
    let single_inbox_ms = median_ms(|| {
        let page = store
            .list_threads_with_grouping(
                ThreadScope::Mailbox(alice_inbox),
                &ThreadFilter::default(),
                None,
                None,
                50,
                false,
            )
            .unwrap();
        assert_eq!(page.threads.len(), 50);
    });
    let all_mail_ms = median_ms(|| {
        let page = store
            .list_threads_with_grouping(
                ThreadScope::UnifiedAllMail,
                &ThreadFilter::default(),
                None,
                None,
                50,
                false,
            )
            .unwrap();
        assert_eq!(page.threads.len(), 50);
    });
    let starred_ms = median_ms(|| {
        let page = store
            .list_threads_with_grouping(
                ThreadScope::UnifiedStarred,
                &ThreadFilter::default(),
                None,
                None,
                50,
                false,
            )
            .unwrap();
        assert_eq!(page.threads.len(), 50);
    });
    let muted_ms = median_ms(|| {
        let page = store
            .list_threads_with_grouping(
                ThreadScope::Muted,
                &ThreadFilter::default(),
                None,
                None,
                50,
                false,
            )
            .unwrap();
        assert_eq!(page.threads.len(), 50);
    });
    let pinned_zero_ms = median_ms(|| {
        let pinned = store
            .list_pinned_threads_with_grouping(
                ThreadScope::Unified,
                &ThreadFilter::default(),
                None,
                false,
            )
            .unwrap();
        assert!(pinned.is_empty());
    });

    println!(
        "20k-email unthreaded medians (ms): Unified={unified_ms:.3}, SingleInbox={single_inbox_ms:.3}, UnifiedAllMail={all_mail_ms:.3}, UnifiedStarred={starred_ms:.3}, Muted={muted_ms:.3}, PinnedZero={pinned_zero_ms:.3}"
    );
    assert!(
        unified_ms < 1.0,
        "expected unthreaded Unified Inbox median < 1.0 ms, got {unified_ms:.3} ms"
    );
    assert!(
        pinned_zero_ms < 0.2,
        "expected unthreaded pinned inbox (0 pinned) median < 0.2 ms, got {pinned_zero_ms:.3} ms"
    );
}

#[test]
#[ignore = "benchmark"]
fn benchmark_unthreaded_sent_and_drafts_50k_emails() {
    let (store, _dir) = crate::test_support::store();
    for acc in ["alice", "bob"] {
        store
            .insert_account(&crate::test_support::account(acc))
            .unwrap();
        store
            .replace_mailboxes(
                acc,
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
                    RemoteMailbox {
                        remote_name: "Sent".into(),
                        name: "Sent".into(),
                        depth: 0,
                        role: Some(MailboxRole::Sent),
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
    }

    let mb_id =
        |acc: &str, role: MailboxRole| store.mailbox_by_role(acc, role).unwrap().unwrap().id;
    let alice_inbox = mb_id("alice", MailboxRole::Inbox);
    let alice_archive = mb_id("alice", MailboxRole::Archive);
    let alice_sent = mb_id("alice", MailboxRole::Sent);
    let alice_drafts = mb_id("alice", MailboxRole::Drafts);
    let bob_inbox = mb_id("bob", MailboxRole::Inbox);
    let bob_archive = mb_id("bob", MailboxRole::Archive);
    let bob_sent = mb_id("bob", MailboxRole::Sent);
    let bob_drafts = mb_id("bob", MailboxRole::Drafts);

    // Seed 50,000 messages: 49,960 in INBOX/Archive, 20 in Sent, 20 in Drafts.
    store
        .write_tx(|tx| {
            let mut insert_thread = tx
                .transaction
                .prepare("INSERT INTO thread (id, account_id, root, is_muted) VALUES (?1, ?2, ?3, 0)")
                .storage()?;
            let mut insert_email = tx
                .transaction
                .prepare(
                    "INSERT INTO email (id, account_id, thread_id, subject, from_json, to_json, cc_json, reply_to_json, received_at, is_seen, is_flagged)
                     VALUES (?1, ?2, ?3, ?4, '[]', '[]', '[]', '[]', ?5, 1, 0)",
                )
                .storage()?;
            let mut insert_em = tx
                .transaction
                .prepare(
                    "INSERT INTO email_mailbox (mailbox_id, email_id, uid, is_seen, is_flagged, is_answered, is_draft, is_pinned, effective_ts, unified, is_muted, is_snoozed, pinned_at, mailbox_role)
                     VALUES (?1, ?2, ?3, 1, 0, 0, 0, 0, ?4, ?5, 0, 0, NULL, ?6)",
                )
                .storage()?;

            for id in 1..=50_000_i64 {
                let is_alice = id % 2 == 0;
                let acc = if is_alice { "alice" } else { "bob" };
                let ts = 1_700_000_000_000_i64 + id * 1_000;
                let (mailbox_id, unified, role) = if id <= 20 {
                    (if is_alice { alice_sent } else { bob_sent }, 0_i64, "sent")
                } else if id <= 40 {
                    (
                        if is_alice { alice_drafts } else { bob_drafts },
                        0_i64,
                        "drafts",
                    )
                } else if id % 4 != 0 {
                    (if is_alice { alice_inbox } else { bob_inbox }, 1_i64, "inbox")
                } else {
                    (
                        if is_alice { alice_archive } else { bob_archive },
                        0_i64,
                        "archive",
                    )
                };
                insert_thread
                    .execute(rusqlite::params![id, acc, format!("t{id}@x")])
                    .storage()?;
                insert_email
                    .execute(rusqlite::params![id, acc, id, format!("Subject {id}"), ts])
                    .storage()?;
                insert_em
                    .execute(rusqlite::params![mailbox_id, id, id, ts, unified, role])
                    .storage()?;
            }
            tx.transaction.execute_batch("ANALYZE;").storage()?;
            Ok(())
        })
        .unwrap();

    fn bench_ms(mut f: impl FnMut()) -> (f64, f64) {
        for _ in 0..10 {
            f();
        }
        let mut samples = Vec::with_capacity(51);
        for _ in 0..51 {
            let start = std::time::Instant::now();
            f();
            samples.push(start.elapsed().as_secs_f64() * 1000.0);
        }
        samples.sort_by(|a, b| a.total_cmp(b));
        (
            samples[samples.len() / 2],
            samples[(samples.len() * 95) / 100],
        )
    }

    let (sent_p50, sent_p95) = bench_ms(|| {
        let page = store
            .list_threads_with_grouping(
                ThreadScope::UnifiedSent,
                &ThreadFilter::default(),
                None,
                None,
                50,
                false,
            )
            .unwrap();
        assert_eq!(page.threads.len(), 20);
    });
    let (drafts_p50, drafts_p95) = bench_ms(|| {
        let page = store
            .list_threads_with_grouping(
                ThreadScope::UnifiedDrafts,
                &ThreadFilter::default(),
                None,
                None,
                50,
                false,
            )
            .unwrap();
        assert_eq!(page.threads.len(), 20);
    });

    println!(
        "50k-email unthreaded (20 sent, 20 drafts): UnifiedSent p50={sent_p50:.3}ms p95={sent_p95:.3}ms | UnifiedDrafts p50={drafts_p50:.3}ms p95={drafts_p95:.3}ms"
    );
    assert!(
        sent_p50 < 1.0,
        "expected unthreaded UnifiedSent p50 < 1.0 ms, got {sent_p50:.3} ms"
    );
    assert!(
        drafts_p50 < 1.0,
        "expected unthreaded UnifiedDrafts p50 < 1.0 ms, got {drafts_p50:.3} ms"
    );
}

#[test]
fn sort_orders_paginate_without_duplicates_or_gaps_in_threaded_and_unthreaded_modes() {
    let (store, _directory, inbox, _) = setup();

    let make_msg = |uid: u32,
                    msg_id: &str,
                    received_at: i64,
                    seen: bool,
                    flagged: bool,
                    name: Option<&str>,
                    email: &str| {
        let mut msg = message(uid, msg_id, &[], received_at, seen);
        msg.flags.flagged = flagged;
        msg.headers.from = vec![Address {
            name: name.map(str::to_owned),
            email: email.to_owned(),
        }];
        msg.headers.subject = Some(format!("S{uid}"));
        msg
    };

    // Include duplicate timestamps, duplicate senders, colon in sender name, and email-only fallback.
    let messages = vec![
        make_msg(1, "m1@x", 1_000, true, false, Some("Zoe"), "zoe@x.test"),
        make_msg(
            2,
            "m2@x",
            2_000,
            false,
            false,
            Some("Alice"),
            "alice@x.test",
        ),
        make_msg(3, "m3@x", 3_000, true, true, Some("bob"), "bob@x.test"),
        make_msg(
            4,
            "m4@x",
            3_000,
            false,
            true,
            Some("Alice"),
            "alice2@x.test",
        ),
        make_msg(5, "m5@x", 4_000, true, false, None, "charlie@x.test"),
        make_msg(
            6,
            "m6@x",
            5_000,
            false,
            false,
            Some("Team: Ops"),
            "ops@x.test",
        ),
        make_msg(7, "m7@x", 6_000, true, true, None, ""),
    ];
    store.insert_messages("alice", inbox, &messages).unwrap();

    let all_orders = [
        ThreadSortOrder::NewestFirst,
        ThreadSortOrder::OldestFirst,
        ThreadSortOrder::UnreadFirst,
        ThreadSortOrder::StarredFirst,
        ThreadSortOrder::SenderAsc,
    ];

    for group_by_thread in [true, false] {
        for sort_order in all_orders {
            let filter = ThreadFilter {
                sort_order,
                ..Default::default()
            };
            let full = store
                .list_threads_with_grouping(
                    ThreadScope::Unified,
                    &filter,
                    None,
                    None,
                    50,
                    group_by_thread,
                )
                .unwrap();
            let expected_subjects: Vec<String> = full
                .threads
                .iter()
                .map(|t| t.latest.subject.clone().unwrap())
                .collect();
            assert_eq!(expected_subjects.len(), 7);

            match sort_order {
                ThreadSortOrder::NewestFirst => {
                    assert_eq!(expected_subjects[0], "S7");
                    assert_eq!(expected_subjects[6], "S1");
                }
                ThreadSortOrder::OldestFirst => {
                    assert_eq!(expected_subjects[0], "S1");
                    assert_eq!(expected_subjects[6], "S7");
                }
                ThreadSortOrder::UnreadFirst => {
                    // Unread: S6 (5000), S4 (3000), S2 (2000); then Read: S7 (6000), S5 (4000), S3 (3000), S1 (1000)
                    assert_eq!(
                        expected_subjects,
                        vec!["S6", "S4", "S2", "S7", "S5", "S3", "S1"]
                    );
                }
                ThreadSortOrder::StarredFirst => {
                    // Flagged: S7 (6000), S4/S3 (3000, higher rowid first); then unflagged: S6, S5, S2, S1
                    assert_eq!(expected_subjects[0], "S7");
                    assert_eq!(expected_subjects[1], "S4");
                    assert_eq!(expected_subjects[2], "S3");
                    assert_eq!(expected_subjects[3..], ["S6", "S5", "S2", "S1"]);
                }
                ThreadSortOrder::SenderAsc => {
                    // "" (S7), "alice" (S4 ts=3000, S2 ts=2000), "bob" (S3), "charlie@x.test" (S5), "team: ops" (S6), "zoe" (S1)
                    assert_eq!(
                        expected_subjects,
                        vec!["S7", "S4", "S2", "S3", "S5", "S6", "S1"]
                    );
                }
            }

            // Paginate 2 items at a time and verify zero duplicates and zero gaps.
            let mut paged_subjects = Vec::new();
            let mut cursor: Option<String> = None;
            let mut guard = 0;
            loop {
                guard += 1;
                assert!(guard <= 10, "pagination loop did not terminate");
                let page = store
                    .list_threads_with_grouping(
                        ThreadScope::Unified,
                        &filter,
                        None,
                        cursor.as_deref(),
                        2,
                        group_by_thread,
                    )
                    .unwrap();
                paged_subjects.extend(
                    page.threads
                        .iter()
                        .map(|t| t.latest.subject.clone().unwrap()),
                );
                match page.next_cursor {
                    Some(next) => cursor = Some(next),
                    None => break,
                }
            }
            assert_eq!(
                paged_subjects, expected_subjects,
                "paginated result mismatch for sort={sort_order:?}, group_by_thread={group_by_thread}"
            );
        }
    }
}

#[test]
fn snoozed_scope_stays_locked_to_ascending_remind_at_regardless_of_sort_order() {
    let (store, _directory, inbox, _) = setup();
    store
        .insert_messages(
            "alice",
            inbox,
            &[
                message(1, "s1@x", &[], 5_000, true),
                message(2, "s2@x", &[], 1_000, false),
                message(3, "s3@x", &[], 3_000, true),
            ],
        )
        .unwrap();
    let threads = store
        .list_threads(
            ThreadScope::Unified,
            &ThreadFilter::default(),
            None,
            None,
            10,
        )
        .unwrap()
        .threads;
    let by_subject: HashMap<String, i64> = threads
        .into_iter()
        .map(|t| (t.latest.subject.unwrap(), t.latest.id))
        .collect();
    store.set_reminder(by_subject["Subject 1"], 30_000).unwrap();
    store.set_reminder(by_subject["Subject 2"], 10_000).unwrap();
    store.set_reminder(by_subject["Subject 3"], 20_000).unwrap();

    for group_by_thread in [true, false] {
        for sort_order in [
            ThreadSortOrder::OldestFirst,
            ThreadSortOrder::UnreadFirst,
            ThreadSortOrder::StarredFirst,
            ThreadSortOrder::SenderAsc,
        ] {
            let filter = ThreadFilter {
                sort_order,
                ..Default::default()
            };
            let page = store
                .list_threads_with_grouping(
                    ThreadScope::Snoozed,
                    &filter,
                    None,
                    None,
                    10,
                    group_by_thread,
                )
                .unwrap();
            let remind_ats: Vec<Option<i64>> = page.threads.iter().map(|t| t.remind_at).collect();
            assert_eq!(
                remind_ats,
                vec![Some(10_000), Some(20_000), Some(30_000)],
                "Snoozed must ignore sort_order={sort_order:?} (group_by_thread={group_by_thread})"
            );
        }
    }
}

#[test]
fn list_inbox_items_bypasses_burst_bundling_when_sort_order_is_not_newest_first() {
    let (store, _directory, inbox, _) = setup();
    let base_ts = 1_700_000_000_000i64;
    let mut burst_msgs = Vec::new();
    for i in 0..4u32 {
        let mut msg = message(
            i + 1,
            &format!("b{i}@x"),
            &[],
            base_ts + i as i64 * 1_000,
            false,
        );
        msg.headers.from = vec![Address {
            name: Some("GitHub".into()),
            email: "notifications@github.com".into(),
        }];
        msg.headers.list_id = Some("<repo.github.com>".into());
        msg.headers.signals = SendingSignals {
            automated: true,
            bulk: true,
            ..SendingSignals::default()
        };
        burst_msgs.push(msg);
    }
    store.insert_messages("alice", inbox, &burst_msgs).unwrap();
    let config = BurstBundleConfig {
        window_ms: 600_000,
        min_threads: 2,
        ..Default::default()
    };

    let newest_page = store
        .list_inbox_items(
            ThreadScope::Unified,
            &ThreadFilter::default(),
            None,
            None,
            20,
            &config,
        )
        .unwrap();
    assert!(
        newest_page
            .items
            .iter()
            .any(|item| matches!(item, InboxListItem::BurstBundle { .. })),
        "NewestFirst should keep burst bundling active"
    );

    for sort_order in [
        ThreadSortOrder::OldestFirst,
        ThreadSortOrder::UnreadFirst,
        ThreadSortOrder::StarredFirst,
        ThreadSortOrder::SenderAsc,
    ] {
        let filter = ThreadFilter {
            sort_order,
            ..Default::default()
        };
        let page = store
            .list_inbox_items(ThreadScope::Unified, &filter, None, None, 20, &config)
            .unwrap();
        assert_eq!(page.items.len(), 4);
        assert!(
            page.items
                .iter()
                .all(|item| matches!(item, InboxListItem::SingleThread { .. })),
            "sort_order={sort_order:?} should bypass burst bundling"
        );
    }
}

#[test]
fn sort_orders_two_phase_buckets_and_sender_indexes_avoid_temp_btree_and_preserve_boundaries() {
    let (store, _directory, inbox, archive) = setup();
    let make_msg = |uid: u32,
                    mid: &str,
                    ts: i64,
                    seen: bool,
                    flagged: bool,
                    name: Option<&str>,
                    email: &str| {
        let mut msg = message(uid, mid, &[], ts, seen);
        msg.flags.flagged = flagged;
        msg.headers.subject = Some(format!("M{uid}"));
        msg.headers.from = if email.is_empty() && name.is_none() {
            Vec::new()
        } else {
            vec![Address {
                name: name.map(str::to_owned),
                email: email.to_owned(),
            }]
        };
        msg
    };

    // 4 unread (M9, M7, M5, M2), 5 read (M8, M6, M4, M3, M1)
    // 4 flagged (M8, M7, M4, M2), 5 unflagged (M9, M6, M5, M3, M1)
    let messages = vec![
        make_msg(1, "m1@x", 1_000, true, false, Some("Zoe"), "zoe@x.test"),
        make_msg(
            2,
            "m2@x",
            2_000,
            false,
            true,
            Some("  Alice  "),
            "alice@x.test",
        ),
        make_msg(3, "m3@x", 3_000, true, false, Some("bob"), "bob@x.test"),
        make_msg(4, "m4@x", 3_000, true, true, Some("ALICE"), "alice2@x.test"),
        make_msg(5, "m5@x", 4_000, false, false, None, "charlie@x.test"),
        make_msg(
            6,
            "m6@x",
            5_000,
            true,
            false,
            Some("Team: Ops"),
            "ops@x.test",
        ),
        make_msg(7, "m7@x", 6_000, false, true, Some("   "), "dave@x.test"),
        make_msg(8, "m8@x", 7_000, true, true, None, ""),
        make_msg(9, "m9@x", 8_000, false, false, Some("Beta"), "beta@x.test"),
    ];
    store.insert_messages("alice", inbox, &messages).unwrap();

    // Verify move_emails preserves sender_sort_key on email_mailbox and mailbox_thread.
    let mut moved_msg = make_msg(
        10,
        "m10@x",
        9_000,
        true,
        false,
        Some("  Aaron  "),
        "aaron@x.test",
    );
    moved_msg.headers.subject = Some("MovedAaron".into());
    store
        .insert_messages("alice", archive, &[moved_msg])
        .unwrap();
    let archive_threads = store
        .list_threads(
            ThreadScope::Mailbox(archive),
            &ThreadFilter::default(),
            None,
            None,
            10,
        )
        .unwrap()
        .threads;
    assert_eq!(archive_threads.len(), 1);
    store
        .move_emails(&[archive_threads[0].latest.id], archive, Some(inbox))
        .unwrap();

    // Now inbox has 10 messages: 4 unread, 6 read; 4 flagged, 6 unflagged.
    let config = BurstBundleConfig::default();
    let scopes = [ThreadScope::Unified, ThreadScope::Mailbox(inbox)];
    let orders = [
        ThreadSortOrder::UnreadFirst,
        ThreadSortOrder::StarredFirst,
        ThreadSortOrder::SenderAsc,
    ];

    for scope in scopes {
        for group_by_thread in [true, false] {
            for sort_order in orders {
                let filter = ThreadFilter {
                    sort_order,
                    ..Default::default()
                };
                let full_threads = store
                    .list_threads_with_grouping(scope, &filter, None, None, 50, group_by_thread)
                    .unwrap();
                let expected: Vec<String> = full_threads
                    .threads
                    .iter()
                    .map(|t| t.latest.subject.clone().unwrap())
                    .collect();
                assert_eq!(expected.len(), 10);

                match sort_order {
                    ThreadSortOrder::UnreadFirst => {
                        assert_eq!(
                            expected,
                            vec![
                                "M9",
                                "M7",
                                "M5",
                                "M2",
                                "MovedAaron",
                                "M8",
                                "M6",
                                "M4",
                                "M3",
                                "M1"
                            ]
                        );
                    }
                    ThreadSortOrder::StarredFirst => {
                        assert_eq!(
                            expected,
                            vec![
                                "M8",
                                "M7",
                                "M4",
                                "M2",
                                "MovedAaron",
                                "M9",
                                "M6",
                                "M5",
                                "M3",
                                "M1"
                            ]
                        );
                    }
                    ThreadSortOrder::SenderAsc => {
                        assert_eq!(
                            expected,
                            vec![
                                "M8",
                                "MovedAaron",
                                "M4",
                                "M2",
                                "M9",
                                "M3",
                                "M5",
                                "M7",
                                "M6",
                                "M1"
                            ]
                        );
                    }
                    _ => unreachable!(),
                }

                // Test page sizes covering:
                // - page 1 inside bucket 1 (limit=2)
                // - page 1 ending on exact bucket 1 boundary (limit=4)
                // - page 1 spanning bucket 1 -> bucket 0 boundary (limit=6)
                for page_size in [2u32, 3, 4, 6] {
                    let mut paged_threads = Vec::new();
                    let mut cursor: Option<String> = None;
                    let mut steps = 0;
                    loop {
                        steps += 1;
                        assert!(steps <= 10, "list_threads pagination did not terminate");
                        let page = store
                            .list_threads_with_grouping(
                                scope,
                                &filter,
                                None,
                                cursor.as_deref(),
                                page_size,
                                group_by_thread,
                            )
                            .unwrap();
                        if let Some(ref next) = page.next_cursor {
                            let prefix = match sort_order {
                                ThreadSortOrder::UnreadFirst => "u:",
                                ThreadSortOrder::StarredFirst => "s:",
                                ThreadSortOrder::SenderAsc => "a:",
                                _ => unreachable!(),
                            };
                            assert!(
                                next.starts_with(prefix),
                                "unexpected cursor format {next} for {sort_order:?}"
                            );
                        }
                        paged_threads.extend(
                            page.threads
                                .iter()
                                .map(|t| t.latest.subject.clone().unwrap()),
                        );
                        match page.next_cursor {
                            Some(next) => cursor = Some(next),
                            None => break,
                        }
                    }
                    assert_eq!(
                        paged_threads, expected,
                        "list_threads pagination mismatch: scope={scope:?}, grouped={group_by_thread}, sort={sort_order:?}, page_size={page_size}"
                    );

                    // Also verify list_inbox_items_with_grouping across identical page sizes.
                    let mut paged_items = Vec::new();
                    let mut item_cursor: Option<String> = None;
                    let mut item_steps = 0;
                    loop {
                        item_steps += 1;
                        assert!(
                            item_steps <= 10,
                            "list_inbox_items pagination did not terminate"
                        );
                        let page = store
                            .list_inbox_items_with_grouping(
                                scope,
                                &filter,
                                None,
                                item_cursor.as_deref(),
                                page_size,
                                &config,
                                group_by_thread,
                            )
                            .unwrap();
                        for item in page.items {
                            match item {
                                InboxListItem::SingleThread { thread } => {
                                    paged_items.push(thread.latest.subject.clone().unwrap());
                                }
                                InboxListItem::BurstBundle { .. } => {
                                    panic!("burst bundling must be disabled for {sort_order:?}");
                                }
                            }
                        }
                        match page.next_cursor {
                            Some(next) => item_cursor = Some(next),
                            None => break,
                        }
                    }
                    assert_eq!(
                        paged_items, expected,
                        "list_inbox_items pagination mismatch: scope={scope:?}, grouped={group_by_thread}, sort={sort_order:?}, page_size={page_size}"
                    );
                }
            }
        }
    }

    // Verify EXPLAIN QUERY PLAN has zero USE TEMP B-TREE FOR ORDER BY for all three sort modes
    // across threaded/unthreaded, Unified/Mailbox, and first-page/cursor-page queries.
    let conn = store.read();
    for scope in scopes {
        for group_by_thread in [true, false] {
            for sort_order in orders {
                let filter = ThreadFilter {
                    sort_order,
                    ..Default::default()
                };
                let cursors: Vec<Option<&str>> = match sort_order {
                    ThreadSortOrder::UnreadFirst => {
                        vec![None, Some("u:1:5000:5"), Some("u:0:5000:5")]
                    }
                    ThreadSortOrder::StarredFirst => {
                        vec![None, Some("s:1:5000:5"), Some("s:0:5000:5")]
                    }
                    ThreadSortOrder::SenderAsc => vec![None, Some("a:3000:4:alice")],
                    _ => unreachable!(),
                };
                for cursor in cursors {
                    let phase_queries = list_threads_phase_queries_with_grouping(
                        scope,
                        &filter,
                        None,
                        cursor,
                        50,
                        group_by_thread,
                    );
                    assert!(!phase_queries.is_empty());
                    for (phase_idx, (sql, values)) in phase_queries.into_iter().enumerate() {
                        let mut stmt = conn.prepare(&format!("EXPLAIN QUERY PLAN {sql}")).unwrap();
                        let plan: Vec<String> = stmt
                            .query_map(params_from_iter(values.iter()), |row| {
                                row.get::<_, String>(3)
                            })
                            .unwrap()
                            .map(|r| r.unwrap())
                            .collect();
                        let joined = plan.join(" | ");
                        assert!(
                            !joined.contains("USE TEMP B-TREE FOR ORDER BY"),
                            "unexpected temp B-tree for scope={scope:?}, grouped={group_by_thread}, sort={sort_order:?}, cursor={cursor:?}, phase={phase_idx}: {joined}"
                        );
                    }
                }
            }
        }
    }
}

#[test]
#[ignore = "benchmark"]
fn benchmark_sort_orders_50k_unified_and_mailbox() {
    let (store, _dir) = crate::test_support::store();
    for acc in ["alice", "bob"] {
        store
            .insert_account(&crate::test_support::account(acc))
            .unwrap();
        store
            .replace_mailboxes(
                acc,
                &[RemoteMailbox {
                    remote_name: "INBOX".into(),
                    name: "INBOX".into(),
                    depth: 0,
                    role: Some(MailboxRole::Inbox),
                    selectable: true,
                }],
            )
            .unwrap();
    }
    let alice_inbox = store
        .mailbox_by_role("alice", MailboxRole::Inbox)
        .unwrap()
        .unwrap()
        .id;
    let bob_inbox = store
        .mailbox_by_role("bob", MailboxRole::Inbox)
        .unwrap()
        .unwrap()
        .id;

    // Seed 50,000 emails (25,000 per account) in a single transaction for fast setup.
    let total = 50_000i64;
    store
        .write_tx(|tx| {
            let mut ins_thread = tx
                .transaction
                .prepare("INSERT INTO thread (id, account_id, root) VALUES (?1, ?2, ?3)")
                .storage()?;
            let mut ins_email = tx
                .transaction
                .prepare(
                    "INSERT INTO email (id, account_id, thread_id, message_id, subject, from_json, to_json, cc_json, reply_to_json, received_at, is_seen, is_flagged)
                     VALUES (?1, ?2, ?1, ?3, ?4, ?5, '[]', '[]', '[]', ?6, ?7, ?8)",
                )
                .storage()?;
            let mut ins_em = tx
                .transaction
                .prepare(
                    "INSERT INTO email_mailbox (mailbox_id, email_id, uid, is_seen, is_flagged, is_answered, is_draft, is_pinned, effective_ts, unified, is_muted, is_snoozed, pinned_at, sender_sort_key)
                     VALUES (?1, ?2, ?3, ?4, ?5, 0, 0, 0, ?6, 1, 0, 0, NULL, ?7)",
                )
                .storage()?;
            let mut ins_mt = tx
                .transaction
                .prepare(
                    "INSERT INTO mailbox_thread (mailbox_id, thread_id, account_id, unified, mailbox_role, latest_email_id, last_received_at, message_count, unread_count, is_flagged, is_pinned, is_muted, has_attachment, category, sender_sort_key)
                     VALUES (?1, ?2, ?3, 1, 'inbox', ?2, ?4, 1, ?5, ?6, 0, 0, 0, 0, ?7)",
                )
                .storage()?;

            for i in 1..=total {
                let (acc, mb) = if i % 2 == 0 {
                    ("alice", alice_inbox)
                } else {
                    ("bob", bob_inbox)
                };
                let sender_idx = (i * 37) % 500;
                let sender_name = format!("Sender {:03}", sender_idx);
                let sender_key = format!("sender {:03}", sender_idx);
                let from_json =
                    format!(r#"[{{"name":"{sender_name}","email":"s{sender_idx}@example.com"}}]"#);
                let ts = 1_700_000_000_000i64 + i * 1_000;
                let is_seen = i64::from(i % 20 != 0); // 5% unread (2,500)
                let is_flagged = i64::from(i % 50 == 0); // 2% starred (1,000)
                let unread_count = 1 - is_seen;
                let root = format!("root-{i}@bench");
                let subject = format!("Bench subject {i}");

                ins_thread.execute(params![i, acc, root]).storage()?;
                ins_email
                    .execute(params![i, acc, root, subject, from_json, ts, is_seen, is_flagged])
                    .storage()?;
                ins_em
                    .execute(params![mb, i, i, is_seen, is_flagged, ts, sender_key])
                    .storage()?;
                ins_mt
                    .execute(params![mb, i, acc, ts, unread_count, is_flagged, sender_key])
                    .storage()?;
            }
            tx.transaction.execute_batch("ANALYZE;").storage()?;
            Ok(())
        })
        .unwrap();

    // Verify EXPLAIN QUERY PLAN on 50k analyzed DB has zero temp B-tree for all sort orders.
    {
        let conn = store.read();
        for scope in [ThreadScope::Unified, ThreadScope::Mailbox(alice_inbox)] {
            for group_by_thread in [true, false] {
                for sort_order in [
                    ThreadSortOrder::UnreadFirst,
                    ThreadSortOrder::StarredFirst,
                    ThreadSortOrder::SenderAsc,
                ] {
                    let filter = ThreadFilter {
                        sort_order,
                        ..Default::default()
                    };
                    let phase_queries = list_threads_phase_queries_with_grouping(
                        scope,
                        &filter,
                        None,
                        None,
                        50,
                        group_by_thread,
                    );
                    for (phase_idx, (sql, values)) in phase_queries.into_iter().enumerate() {
                        let mut stmt = conn.prepare(&format!("EXPLAIN QUERY PLAN {sql}")).unwrap();
                        let plan: Vec<String> = stmt
                            .query_map(params_from_iter(values.iter()), |row| {
                                row.get::<_, String>(3)
                            })
                            .unwrap()
                            .map(|r| r.unwrap())
                            .collect();
                        let joined = plan.join(" | ");
                        println!(
                            "EQP scope={scope:?} grouped={group_by_thread} sort={sort_order:?} phase={phase_idx}: {joined}"
                        );
                        assert!(
                            !joined.contains("USE TEMP B-TREE FOR ORDER BY"),
                            "50k analyzed DB produced temp B-tree: {joined}"
                        );
                    }
                }
            }
        }
    }

    let orders = [
        ThreadSortOrder::NewestFirst,
        ThreadSortOrder::UnreadFirst,
        ThreadSortOrder::StarredFirst,
        ThreadSortOrder::SenderAsc,
    ];
    for group_by_thread in [true, false] {
        for sort_order in orders {
            let filter = ThreadFilter {
                sort_order,
                ..Default::default()
            };
            // Warmup
            for _ in 0..3 {
                let page = store
                    .list_threads_with_grouping(
                        ThreadScope::Unified,
                        &filter,
                        None,
                        None,
                        50,
                        group_by_thread,
                    )
                    .unwrap();
                assert_eq!(page.threads.len(), 50);
            }
            let mut samples_us = Vec::with_capacity(25);
            for _ in 0..25 {
                let start = std::time::Instant::now();
                let page = store
                    .list_threads_with_grouping(
                        ThreadScope::Unified,
                        &filter,
                        None,
                        None,
                        50,
                        group_by_thread,
                    )
                    .unwrap();
                assert_eq!(page.threads.len(), 50);
                samples_us.push(start.elapsed().as_micros());
            }
            samples_us.sort_unstable();
            let p50_ms = samples_us[samples_us.len() / 2] as f64 / 1000.0;
            let p95_ms = samples_us[(samples_us.len() * 95) / 100] as f64 / 1000.0;
            println!(
                "BENCH 50k Unified grouped={group_by_thread:<5} sort={sort_order:?}: p50={p50_ms:.3} ms, p95={p95_ms:.3} ms"
            );
        }
    }
}
