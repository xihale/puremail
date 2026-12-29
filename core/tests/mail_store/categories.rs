use mail_model::{
    Address, FetchedMessage, Flags, MailboxRole, RemoteMailbox, SendingSignals, ThreadFilter,
    ThreadScope,
};

use super::*;
use crate::test_support;

const LIST: SendingSignals = SendingSignals {
    bulk: true,
    automated: false,
    marketing: false,
    one_click: false,
};

fn message(
    uid: u32,
    from: &str,
    subject: &str,
    signals: SendingSignals,
    references: &[&str],
) -> FetchedMessage {
    FetchedMessage {
        uid,
        flags: Flags::default(),
        internal_date: Some(1_000 + i64::from(uid)),
        size: 100,
        headers: ParsedHeaders {
            message_id: Some(format!("m{uid}@x")),
            references: references.iter().map(|value| value.to_string()).collect(),
            subject: Some(subject.into()),
            from: vec![Address {
                name: None,
                email: from.into(),
            }],
            signals,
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
    (store, directory, inbox)
}

fn subjects(store: &Store, category: Option<Category>) -> Vec<String> {
    let mut subjects: Vec<String> = store
        .list_threads(
            ThreadScope::Unified,
            &ThreadFilter::default(),
            category,
            None,
            50,
        )
        .unwrap()
        .threads
        .into_iter()
        .map(|thread| thread.latest.subject.unwrap())
        .collect();
    subjects.sort();
    subjects
}

#[test]
fn messages_are_classified_when_stored_and_listed_by_category() {
    let (store, _directory, inbox) = setup();
    store
        .insert_messages(
            "alice",
            inbox,
            &[
                message(
                    1,
                    "bob@example.com",
                    "Lunch tomorrow?",
                    SendingSignals::default(),
                    &[],
                ),
                message(
                    2,
                    "no-reply@shop.example",
                    "Your order has shipped",
                    SendingSignals::default(),
                    &[],
                ),
                message(3, "editor@weekly.example", "This week in Rust", LIST, &[]),
                message(4, "deals@brand.example", "Black Friday: -40%", LIST, &[]),
            ],
        )
        .unwrap();
    assert_eq!(
        subjects(&store, Some(Category::Primary)),
        ["Lunch tomorrow?"]
    );
    assert_eq!(
        subjects(&store, Some(Category::Transactions)),
        ["Your order has shipped"]
    );
    assert_eq!(
        subjects(&store, Some(Category::Updates)),
        ["This week in Rust"]
    );
    assert_eq!(
        subjects(&store, Some(Category::Promotions)),
        ["Black Friday: -40%"]
    );
    assert_eq!(subjects(&store, None).len(), 4);
}

#[test]
fn a_personal_reply_lifts_its_thread_to_primary() {
    let (store, _directory, inbox) = setup();
    store
        .insert_messages(
            "alice",
            inbox,
            &[
                message(1, "editor@weekly.example", "This week in Rust", LIST, &[]),
                message(
                    2,
                    "bob@example.com",
                    "Re: This week in Rust",
                    SendingSignals::default(),
                    &["m1@x"],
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
            50,
        )
        .unwrap()
        .threads;
    assert_eq!(threads.len(), 1);
    assert_eq!(threads[0].category, Category::Primary);
    assert_eq!(
        threads[0].latest.subject.as_deref(),
        Some("Re: This week in Rust")
    );
}

#[test]
fn programs_sending_in_the_users_name_are_not_primary() {
    let (store, _directory, inbox) = setup();
    let automated = SendingSignals {
        automated: true,
        ..SendingSignals::default()
    };
    let alice = Address {
        name: None,
        email: "alice@example.com".into(),
    };
    store.record_sent(&[alice], 500).unwrap();
    store
        .insert_messages(
            "alice",
            inbox,
            &[
                message(
                    1,
                    "alice@example.com",
                    "Note to self",
                    SendingSignals::default(),
                    &[],
                ),
                message(
                    2,
                    "Alice@example.com",
                    "Your tokens will expire",
                    automated,
                    &[],
                ),
            ],
        )
        .unwrap();
    assert_eq!(subjects(&store, Some(Category::Primary)), ["Note to self"]);
    assert_eq!(
        subjects(&store, Some(Category::Updates)),
        ["Your tokens will expire"]
    );
}

#[test]
fn people_the_user_writes_to_stay_primary() {
    let (store, _directory, inbox) = setup();
    let editor = Address {
        name: None,
        email: "editor@weekly.example".into(),
    };
    store.record_sent(&[editor], 500).unwrap();
    store
        .insert_messages(
            "alice",
            inbox,
            &[message(1, "Editor@Weekly.example", "This week", LIST, &[])],
        )
        .unwrap();
    assert_eq!(subjects(&store, Some(Category::Primary)), ["This week"]);
}

#[test]
fn moving_a_sender_moves_its_past_and_future_mail() {
    let (store, _directory, inbox) = setup();
    store
        .insert_messages(
            "alice",
            inbox,
            &[message(1, "editor@weekly.example", "Issue 1", LIST, &[])],
        )
        .unwrap();
    let changed = store
        .set_sender_category("Editor@weekly.example", Category::Primary)
        .unwrap();
    assert_eq!(changed, [inbox]);
    store
        .insert_messages(
            "alice",
            inbox,
            &[message(2, "editor@weekly.example", "Issue 2", LIST, &[])],
        )
        .unwrap();
    assert_eq!(
        subjects(&store, Some(Category::Primary)),
        ["Issue 1", "Issue 2"]
    );
    assert!(subjects(&store, Some(Category::Updates)).is_empty());
}

#[test]
fn new_mail_of_every_category_is_reported_with_its_category() {
    let (store, _directory, inbox) = setup();
    store
        .insert_messages(
            "alice",
            inbox,
            &[
                message(
                    1,
                    "bob@example.com",
                    "Lunch tomorrow?",
                    SendingSignals::default(),
                    &[],
                ),
                message(2, "deals@brand.example", "Black Friday: -40%", LIST, &[]),
            ],
        )
        .unwrap();
    let notified: Vec<_> = store
        .take_new_mail("alice")
        .unwrap()
        .into_iter()
        .map(|message| (message.email.subject.unwrap(), message.category))
        .collect();
    assert_eq!(
        notified,
        [
            ("Lunch tomorrow?".to_string(), Category::Primary),
            ("Black Friday: -40%".to_string(), Category::Promotions),
        ]
    );
}

#[test]
fn older_inbox_mail_is_classified_again_from_its_headers() {
    let (store, _directory, inbox) = setup();
    store
        .insert_messages(
            "alice",
            inbox,
            &[
                message(
                    1,
                    "editor@weekly.example",
                    "This week",
                    SendingSignals::default(),
                    &[],
                ),
                message(
                    2,
                    "bob@example.com",
                    "Lunch",
                    SendingSignals::default(),
                    &[],
                ),
            ],
        )
        .unwrap();
    assert!(
        store
            .uids_with_unknown_signals(inbox, 50)
            .unwrap()
            .is_empty()
    );
    store
        .write(|transaction| {
            transaction
                .execute_batch("UPDATE email SET signals = NULL")
                .storage()
        })
        .unwrap();
    assert_eq!(store.uids_with_unknown_signals(inbox, 50).unwrap(), [2, 1]);
    let refetched = [message(1, "editor@weekly.example", "This week", LIST, &[])];
    assert!(
        store
            .reclassify("alice", inbox, &[2, 1], &refetched)
            .unwrap()
    );
    assert_eq!(subjects(&store, Some(Category::Updates)), ["This week"]);
    assert_eq!(subjects(&store, Some(Category::Primary)), ["Lunch"]);
    assert!(
        store
            .uids_with_unknown_signals(inbox, 50)
            .unwrap()
            .is_empty()
    );
}

#[test]
fn stored_alias_mail_gets_its_original_sender_from_headers_fetched_again() {
    let (store, directory, inbox) = setup();
    store
        .insert_messages(
            "alice",
            inbox,
            &[
                message(
                    1,
                    "reply+qwerty@simplelogin.co",
                    "Receipt",
                    SendingSignals::default(),
                    &[],
                ),
                message(
                    2,
                    "shop+hello=store.example@johndoe.addy.io",
                    "Order",
                    SendingSignals::default(),
                    &[],
                ),
                message(
                    3,
                    "bob@example.com",
                    "Lunch",
                    SendingSignals::default(),
                    &[],
                ),
            ],
        )
        .unwrap();
    drop(store);
    let path = directory.join("mail.db");
    Connection::open(&path)
        .unwrap()
        .execute_batch(crate::MIGRATIONS[13])
        .unwrap();
    let store = Store::open(&path).unwrap();
    assert_eq!(store.uids_with_unknown_signals(inbox, 50).unwrap(), [2, 1]);
    let mut refetched = message(
        1,
        "reply+qwerty@simplelogin.co",
        "Receipt",
        SendingSignals::default(),
        &[],
    );
    refetched.headers.original_sender = Some("noreply@github.com".into());
    assert!(
        store
            .reclassify("alice", inbox, &[2, 1], &[refetched])
            .unwrap()
    );
    let senders: Vec<Option<String>> = Connection::open(&path)
        .unwrap()
        .prepare("SELECT original_sender FROM email ORDER BY id")
        .unwrap()
        .query_map([], |row| row.get(0))
        .unwrap()
        .collect::<rusqlite::Result<_>>()
        .unwrap();
    assert_eq!(senders, [Some("noreply@github.com".into()), None, None]);
    assert!(
        store
            .uids_with_unknown_signals(inbox, 50)
            .unwrap()
            .is_empty()
    );
}

#[test]
fn new_rules_classify_stored_mail_again_without_its_headers() {
    let (store, directory, inbox) = setup();
    store
        .insert_messages(
            "alice",
            inbox,
            &[message(1, "editor@weekly.example", "This week", LIST, &[])],
        )
        .unwrap();
    drop(store);
    let path = directory.join("mail.db");
    Connection::open(&path)
        .unwrap()
        .execute_batch(
            "UPDATE email SET category = 3;
                 UPDATE mailbox_thread SET category = 3;
                 UPDATE store_setting SET value = value - 1 WHERE key = 'classifier'",
        )
        .unwrap();
    let store = Store::open(&path).unwrap();
    assert_eq!(subjects(&store, Some(Category::Updates)), ["This week"]);
    assert!(subjects(&store, Some(Category::Promotions)).is_empty());
    assert!(
        store
            .uids_with_unknown_signals(inbox, 50)
            .unwrap()
            .is_empty()
    );
}

#[test]
fn colleagues_newsletters_are_primary_but_not_their_programs() {
    let (store, _directory, inbox) = setup();
    store
        .insert_messages(
            "alice",
            inbox,
            &[
                message(
                    1,
                    "contact@example.com",
                    "Découvrez notre nouvelle offre",
                    LIST,
                    &[],
                ),
                message(2, "noreply@example.com", "Your build failed", LIST, &[]),
            ],
        )
        .unwrap();
    assert_eq!(
        subjects(&store, Some(Category::Primary)),
        ["Découvrez notre nouvelle offre"]
    );
    assert_eq!(
        subjects(&store, Some(Category::Updates)),
        ["Your build failed"]
    );
}

#[test]
fn mail_stored_before_categories_is_classified_from_its_sender() {
    let directory = std::env::temp_dir().join(format!(
        "mail-store-categories-{}-{}",
        std::process::id(),
        mail_model::now_millis()
    ));
    std::fs::create_dir_all(&directory).unwrap();
    let path = directory.join("mail.db");
    let connection = Connection::open(&path).unwrap();
    crate::migrate_with(&connection, &crate::MIGRATIONS[..5]).unwrap();
    connection
            .execute_batch(
                r#"INSERT INTO account (id, email, display_name, username, imap_host, imap_port,
                     imap_security, smtp_host, smtp_port, smtp_security, color, created_at)
                   VALUES ('alice', 'alice@example.com', 'Alice', 'alice', 'h', 993, 'tls', 'h', 465, 'tls', 0, 0);
                 INSERT INTO mailbox (id, account_id, remote_name, name, role) VALUES (1, 'alice', 'INBOX', 'INBOX', 'inbox');
                 INSERT INTO thread (id, account_id, root) VALUES (1, 'alice', 'm1@x');
                 INSERT INTO email (id, account_id, thread_id, message_id, subject, from_json, to_json, cc_json,
                     reply_to_json, received_at)
                   VALUES (1, 'alice', 1, 'm1@x', 'Weekly digest',
                     '[{"name":null,"email":"NoReply@service.example"}]', '[]', '[]', '[]', 1000);
                 INSERT INTO email_mailbox (mailbox_id, email_id, uid) VALUES (1, 1, 1);
                 INSERT INTO mailbox_thread (mailbox_id, thread_id, account_id, unified, latest_email_id,
                     last_received_at, message_count, unread_count, is_flagged, has_attachment)
                   VALUES (1, 1, 'alice', 1, 1, 1000, 1, 1, 0, 0);"#,
            )
            .unwrap();
    drop(connection);
    let store = Store::open(&path).unwrap();
    assert_eq!(subjects(&store, Some(Category::Updates)), ["Weekly digest"]);
    assert!(subjects(&store, Some(Category::Primary)).is_empty());
}

#[test]
fn relayed_alias_resolves_original_sender_for_category_rules_and_stream_key() {
    let (store, _directory, inbox) = setup();
    let mut relayed = message(
        1,
        "reply+alias123@simplelogin.co",
        "[alerts] Build #99 failed",
        SendingSignals {
            automated: true,
            ..SendingSignals::default()
        },
        &[],
    );
    relayed.headers.original_sender = Some("NoReply@CI.Example".into());

    store.insert_messages("alice", inbox, &[relayed]).unwrap();

    // Classified via original_sender (Updates) and stream_key derived from original_sender.
    let threads = store
        .list_threads(
            ThreadScope::Mailbox(inbox),
            &ThreadFilter::default(),
            Some(Category::Updates),
            None,
            50,
        )
        .unwrap()
        .threads;
    assert_eq!(threads.len(), 1);
    assert_eq!(
        threads[0].latest.stream_key.as_deref(),
        Some("sender:noreply@ci.example#alerts")
    );

    // set_sender_category keyed on original_sender moves both existing and future relayed mail.
    let changed = store
        .set_sender_category("noreply@ci.example", Category::Primary)
        .unwrap();
    assert_eq!(changed, [inbox]);
    assert_eq!(
        subjects(&store, Some(Category::Primary)),
        ["[alerts] Build #99 failed"]
    );

    let mut second = message(
        2,
        "reply+other456@simplelogin.co",
        "[alerts] Build #100 failed",
        SendingSignals {
            automated: true,
            ..SendingSignals::default()
        },
        &[],
    );
    second.headers.original_sender = Some("noreply@ci.example".into());
    store.insert_messages("alice", inbox, &[second]).unwrap();
    assert_eq!(
        subjects(&store, Some(Category::Primary)),
        ["[alerts] Build #100 failed", "[alerts] Build #99 failed"]
    );
}

#[test]
fn sender_category_overrides_preserve_bypass_signals_on_existing_and_new_messages() {
    let (store, _directory, inbox) = setup();
    store
        .record_sent(
            &[Address {
                name: Some("Sam".into()),
                email: "sam@partner.example".into(),
            }],
            500,
        )
        .unwrap();

    let mut calendar_msg = message(
        3,
        "events@service.example",
        "Quarterly roadmap review",
        LIST,
        &[],
    );
    calendar_msg.headers.has_calendar = true;

    store
        .insert_messages(
            "alice",
            inbox,
            &[
                message(
                    1,
                    "no-reply@service.example",
                    "482910 is your verification code",
                    LIST,
                    &[],
                ),
                message(
                    2,
                    "no-reply@service.example",
                    "Security alert: new login detected",
                    LIST,
                    &[],
                ),
                calendar_msg,
                message(4, "sam@partner.example", "Following up", LIST, &[]),
                message(
                    5,
                    "colleague@example.com",
                    "Quick question",
                    SendingSignals::default(),
                    &[],
                ),
            ],
        )
        .unwrap();

    // Override all senders to Updates or Promotions.
    store
        .set_sender_category("no-reply@service.example", Category::Updates)
        .unwrap();
    store
        .set_sender_category("events@service.example", Category::Promotions)
        .unwrap();
    store
        .set_sender_category("sam@partner.example", Category::Updates)
        .unwrap();
    store
        .set_sender_category("colleague@example.com", Category::Promotions)
        .unwrap();

    // Newly synced messages from overridden senders still compute bypass_signals.
    let mut new_calendar = message(
        7,
        "events@service.example",
        "New invite after override",
        LIST,
        &[],
    );
    new_calendar.headers.has_calendar = true;
    store
        .insert_messages(
            "alice",
            inbox,
            &[
                message(
                    6,
                    "no-reply@service.example",
                    "Your login code is 991234",
                    LIST,
                    &[],
                ),
                new_calendar,
                message(8, "sam@partner.example", "Second note", LIST, &[]),
            ],
        )
        .unwrap();

    let threads = store
        .list_threads(
            ThreadScope::Unified,
            &ThreadFilter::default(),
            None,
            None,
            50,
        )
        .unwrap()
        .threads;
    let by_subject = |subject: &str| {
        threads
            .iter()
            .find(|thread| thread.latest.subject.as_deref() == Some(subject))
            .unwrap_or_else(|| panic!("missing thread for {subject}"))
    };

    let otp_existing = by_subject("482910 is your verification code");
    assert_eq!(otp_existing.category, Category::Updates);
    assert!(otp_existing.bypass_signals.otp_code);
    assert!(otp_existing.latest.bypass_signals.otp_code);

    let alert_existing = by_subject("Security alert: new login detected");
    assert_eq!(alert_existing.category, Category::Updates);
    assert!(alert_existing.bypass_signals.security_alert);

    let cal_existing = by_subject("Quarterly roadmap review");
    assert_eq!(cal_existing.category, Category::Promotions);
    assert!(cal_existing.bypass_signals.has_calendar);

    let correspondent_existing = by_subject("Following up");
    assert_eq!(correspondent_existing.category, Category::Updates);
    assert!(correspondent_existing.bypass_signals.human_correspondent);

    let colleague_existing = by_subject("Quick question");
    assert_eq!(colleague_existing.category, Category::Promotions);
    assert!(colleague_existing.bypass_signals.human_correspondent);

    let otp_new = by_subject("Your login code is 991234");
    assert_eq!(otp_new.category, Category::Updates);
    assert!(otp_new.bypass_signals.otp_code);

    let cal_new = by_subject("New invite after override");
    assert_eq!(cal_new.category, Category::Promotions);
    assert!(cal_new.bypass_signals.has_calendar);

    let correspondent_new = by_subject("Second note");
    assert_eq!(correspondent_new.category, Category::Updates);
    assert!(correspondent_new.bypass_signals.human_correspondent);
}

#[test]
fn starring_answering_and_saving_calendar_body_update_thread_bypass_signals() {
    let (store, _directory, inbox) = setup();
    store
        .insert_messages(
            "alice",
            inbox,
            &[message(
                1,
                "news@service.example",
                "Weekly release notes",
                LIST,
                &[],
            )],
        )
        .unwrap();

    let thread = &store
        .list_threads(
            ThreadScope::Unified,
            &ThreadFilter::default(),
            None,
            None,
            10,
        )
        .unwrap()
        .threads[0];
    let email_id = thread.latest.id;
    assert!(!thread.bypass_signals.any());

    // Starring sets user_replied_or_starred on mailbox_thread.
    store
        .update_flags(
            inbox,
            &[(
                1,
                Flags {
                    flagged: true,
                    ..Flags::default()
                },
            )],
        )
        .unwrap();
    let starred = &store
        .list_threads(
            ThreadScope::Unified,
            &ThreadFilter::default(),
            None,
            None,
            10,
        )
        .unwrap()
        .threads[0];
    assert!(starred.bypass_signals.user_replied_or_starred);

    // Unstarring clears it when not answered.
    store.update_flags(inbox, &[(1, Flags::default())]).unwrap();
    let unstarred = &store
        .list_threads(
            ThreadScope::Unified,
            &ThreadFilter::default(),
            None,
            None,
            10,
        )
        .unwrap()
        .threads[0];
    assert!(!unstarred.bypass_signals.user_replied_or_starred);

    // Answering sets user_replied_or_starred on mailbox_thread.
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
    let answered = &store
        .list_threads(
            ThreadScope::Unified,
            &ThreadFilter::default(),
            None,
            None,
            10,
        )
        .unwrap()
        .threads[0];
    assert!(answered.bypass_signals.user_replied_or_starred);

    // save_body with calendar sets bit 2 (has_calendar) on email and mailbox_thread.
    store
        .save_body(
            email_id,
            &mail_model::RenderedBody {
                html: None,
                text: "See invite".into(),
                bcc: Vec::new(),
                has_remote_content: false,
                attachments: Vec::new(),
                unsubscribe: None,
                calendar: Some("BEGIN:VCALENDAR\r\nEND:VCALENDAR".into()),
                sender_auth: None,
            },
        )
        .unwrap();
    let with_cal = &store
        .list_threads(
            ThreadScope::Unified,
            &ThreadFilter::default(),
            None,
            None,
            10,
        )
        .unwrap()
        .threads[0];
    assert!(with_cal.latest.bypass_signals.has_calendar);
    assert!(with_cal.bypass_signals.has_calendar);
    assert!(with_cal.bypass_signals.user_replied_or_starred);
}

#[test]
fn take_new_mail_exposes_persisted_bypass_signals() {
    let (store, _directory, inbox) = setup();
    store
        .set_sender_category("no-reply@service.example", Category::Updates)
        .unwrap();
    let mut msg = message(
        1,
        "no-reply@service.example",
        "Your OTP code is 654321",
        LIST,
        &[],
    );
    msg.internal_date = Some(mail_model::now_millis());
    store.insert_messages("alice", inbox, &[msg]).unwrap();

    let new_messages = store.take_new_mail("alice").unwrap();
    assert_eq!(new_messages.len(), 1);
    assert_eq!(new_messages[0].category, Category::Updates);
    assert!(new_messages[0].bypass_signals.otp_code);
    assert!(new_messages[0].email.bypass_signals.otp_code);
}

#[test]
fn set_sender_category_uses_effective_sender_and_thread_indexes() {
    let (store, _directory, inbox) = setup();
    store
        .insert_messages(
            "alice",
            inbox,
            &[message(1, "editor@weekly.example", "Issue 1", LIST, &[])],
        )
        .unwrap();

    let (update_plan, mailbox_plan): (Vec<String>, Vec<String>) = store
        .write(|transaction| {
            let mut update_stmt = transaction
                .prepare(&format!(
                    "EXPLAIN QUERY PLAN {SET_SENDER_CATEGORY_UPDATE_SQL}"
                ))
                .storage()?;
            let update_plan: Vec<String> = update_stmt
                .query_map(
                    params!["editor@weekly.example", Category::Primary.code()],
                    |row| row.get::<_, String>(3),
                )
                .storage()?
                .collect::<rusqlite::Result<_>>()
                .storage()?;
            let mut mailbox_stmt = transaction
                .prepare(&format!("EXPLAIN QUERY PLAN {MAILBOX_IDS_FOR_THREAD_SQL}"))
                .storage()?;
            let mailbox_plan: Vec<String> = mailbox_stmt
                .query_map(params![1_i64], |row| row.get::<_, String>(3))
                .storage()?
                .collect::<rusqlite::Result<_>>()
                .storage()?;
            Ok((update_plan, mailbox_plan))
        })
        .unwrap();

    assert!(
        update_plan
            .iter()
            .any(|detail| detail.contains("SEARCH email USING INDEX email_by_effective_sender")),
        "expected email_by_effective_sender index search, got: {update_plan:?}"
    );
    assert!(
        !update_plan
            .iter()
            .any(|detail| detail.contains("SCAN email")),
        "unexpected full table scan on email: {update_plan:?}"
    );
    assert!(
        mailbox_plan.iter().any(|detail| {
            detail.contains("SEARCH mailbox_thread USING INDEX mailbox_thread_by_thread")
        }),
        "expected mailbox_thread_by_thread index search, got: {mailbox_plan:?}"
    );
    assert!(
        !mailbox_plan
            .iter()
            .any(|detail| detail.contains("SCAN mailbox_thread")),
        "unexpected full table scan on mailbox_thread: {mailbox_plan:?}"
    );
}

#[test]
fn set_sender_category_handles_original_sender_fallback_and_deduplicates_mailboxes() {
    let (store, _directory, _inbox) = setup();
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

    // 1. Message with non-empty original_sender (with surrounding whitespace & mixed case).
    let mut relayed = message(1, "alias+1@relay.example", "Relayed alert", LIST, &[]);
    relayed.headers.original_sender = Some("  Target@Sender.Example  ".into());

    // 2. Message with whitespace-only original_sender -> falls back to sender.
    let mut blank_original = message(
        2,
        "target@sender.example",
        "Blank original fallback",
        LIST,
        &[],
    );
    blank_original.headers.original_sender = Some("   ".into());

    // 3. Message with None original_sender in Archive -> falls back to sender.
    let direct_archive = message(3, "Target@Sender.Example", "Direct archive mail", LIST, &[]);

    // 4. Message whose relay sender matches nothing when targeting the real sender.
    let unrelated = message(4, "other@other.example", "Unrelated", LIST, &[]);

    store
        .insert_messages("alice", inbox, &[relayed, blank_original, unrelated])
        .unwrap();
    store
        .insert_messages("alice", archive, &[direct_archive])
        .unwrap();

    let mut changed = store
        .set_sender_category("  TARGET@sender.example ", Category::Promotions)
        .unwrap();
    changed.sort_unstable();
    let mut expected_mailboxes = vec![inbox, archive];
    expected_mailboxes.sort_unstable();
    assert_eq!(changed, expected_mailboxes);

    assert_eq!(
        subjects(&store, Some(Category::Promotions)),
        ["Blank original fallback", "Relayed alert"]
    );
    let archive_promo: Vec<String> = store
        .list_threads(
            ThreadScope::Mailbox(archive),
            &ThreadFilter::default(),
            Some(Category::Promotions),
            None,
            50,
        )
        .unwrap()
        .threads
        .into_iter()
        .map(|t| t.latest.subject.unwrap())
        .collect();
    assert_eq!(archive_promo, ["Direct archive mail"]);

    // Unrelated message remains in Updates.
    assert_eq!(subjects(&store, Some(Category::Updates)), ["Unrelated"]);

    // Moving the relay alias address does not match the row whose original_sender is set.
    let alias_changed = store
        .set_sender_category("alias+1@relay.example", Category::Primary)
        .unwrap();
    assert!(alias_changed.is_empty());
}

#[test]
fn set_sender_category_with_no_matching_emails_persists_rule_and_returns_empty() {
    let (store, _directory, inbox) = setup();
    let changed = store
        .set_sender_category("future@newsletter.example", Category::Primary)
        .unwrap();
    assert!(changed.is_empty());

    store
        .insert_messages(
            "alice",
            inbox,
            &[message(
                1,
                "future@newsletter.example",
                "First issue",
                LIST,
                &[],
            )],
        )
        .unwrap();
    assert_eq!(subjects(&store, Some(Category::Primary)), ["First issue"]);
    assert!(subjects(&store, Some(Category::Updates)).is_empty());
}

#[test]
fn set_sender_category_stays_fast_on_large_mailbox() {
    let (store, _directory, inbox) = setup();
    let total_threads: i64 = 5_000;
    let total_emails: i64 = 20_000;
    store
        .write(|transaction| {
            let mut insert_thread = transaction
                .prepare("INSERT INTO thread (id, account_id, root) VALUES (?1, 'alice', ?2)")
                .storage()?;
            let mut insert_email = transaction
                .prepare(
                    "INSERT INTO email (id, account_id, thread_id, message_id, subject, from_json,
                       to_json, cc_json, reply_to_json, received_at, category, sender, original_sender)
                     VALUES (?1, 'alice', ?2, ?3, ?4, ?5, '[]', '[]', '[]', ?6, 2, ?7, ?8)",
                )
                .storage()?;
            let mut insert_em = transaction
                .prepare(
                    "INSERT INTO email_mailbox (mailbox_id, email_id, uid) VALUES (?1, ?2, ?3)",
                )
                .storage()?;
            let mut insert_mt = transaction
                .prepare(
                    "INSERT INTO mailbox_thread (mailbox_id, thread_id, account_id, unified,
                       latest_email_id, last_received_at, message_count, unread_count, is_flagged,
                       has_attachment, category)
                     VALUES (?1, ?2, 'alice', 1, ?3, ?4, 4, 0, 0, 0, 2)",
                )
                .storage()?;

            for t in 1..=total_threads {
                insert_thread
                    .execute(params![t, format!("root-{t}@x")])
                    .storage()?;
            }
            for i in 1..=total_emails {
                let thread_id = ((i - 1) % total_threads) + 1;
                let (sender, original_sender) = if i <= 4 {
                    (
                        "target@newsletter.example".to_string(),
                        if i == 1 {
                            Some("Target@Newsletter.Example".to_string())
                        } else {
                            None
                        },
                    )
                } else {
                    (format!("sender{}@bulk.example", i % 500), None)
                };
                let from_json = format!(r#"[{{"name":null,"email":"{sender}"}}]"#);
                insert_email
                    .execute(params![
                        i,
                        thread_id,
                        format!("m{i}@x"),
                        format!("Subject {i}"),
                        from_json,
                        1_000 + i,
                        sender,
                        original_sender,
                    ])
                    .storage()?;
                insert_em.execute(params![inbox, i, i]).storage()?;
            }
            for t in 1..=total_threads {
                let latest_email_id = total_emails - total_threads + t;
                insert_mt
                    .execute(params![inbox, t, latest_email_id, 1_000 + latest_email_id])
                    .storage()?;
            }
            Ok(())
        })
        .unwrap();

    let start = std::time::Instant::now();
    let changed = store
        .set_sender_category("target@newsletter.example", Category::Primary)
        .unwrap();
    let elapsed = start.elapsed();

    assert_eq!(changed, [inbox]);
    assert!(
        elapsed.as_millis() < 250,
        "indexed set_sender_category on 20k emails took too long: {elapsed:?}"
    );
}

#[test]
fn uids_with_unknown_signals_uses_partial_index_and_preserves_order() {
    let (store, _directory, _inbox) = setup();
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

    let batch: Vec<FetchedMessage> = (1..=500u32)
        .map(|uid| {
            message(
                uid,
                "bob@example.com",
                &format!("Msg {uid}"),
                SendingSignals::default(),
                &[],
            )
        })
        .collect();
    store.insert_messages("alice", inbox, &batch).unwrap();
    store
        .insert_messages(
            "alice",
            archive,
            &[message(
                999,
                "bob@example.com",
                "Archive msg",
                SendingSignals::default(),
                &[],
            )],
        )
        .unwrap();

    // Mark UIDs 10, 250, 400 in inbox, plus a NULL-uid placeholder in inbox and the archive row,
    // as having unknown signals, then run ANALYZE so SQLite has realistic statistics.
    store
        .write(|transaction| {
            transaction
                .execute(
                    "UPDATE email SET signals = NULL
                     WHERE id IN (
                       SELECT email_id FROM email_mailbox
                       WHERE mailbox_id = ?1 AND uid IN (10, 250, 400)
                     )",
                    [inbox],
                )
                .storage()?;
            transaction
                .execute(
                    "UPDATE email SET signals = NULL
                     WHERE id IN (
                       SELECT email_id FROM email_mailbox WHERE mailbox_id = ?1
                     )",
                    [archive],
                )
                .storage()?;
            // Insert an unconfirmed (uid IS NULL) placeholder link in inbox for a signals-NULL email.
            let archive_email_id: i64 = transaction
                .query_row(
                    "SELECT email_id FROM email_mailbox WHERE mailbox_id = ?1 AND uid = 999",
                    [archive],
                    |row| row.get(0),
                )
                .storage()?;
            transaction
                .execute(
                    "INSERT INTO email_mailbox (mailbox_id, email_id, uid) VALUES (?1, ?2, NULL)",
                    params![inbox, archive_email_id],
                )
                .storage()?;
            transaction.execute_batch("ANALYZE").storage()
        })
        .unwrap();

    let explain = || -> Vec<String> {
        let conn = store.read();
        let mut stmt = conn
            .prepare(&format!(
                "EXPLAIN QUERY PLAN {UIDS_WITH_UNKNOWN_SIGNALS_SQL}"
            ))
            .unwrap();
        stmt.query_map(params![inbox, 50_i64], |row| row.get::<_, String>(3))
            .unwrap()
            .collect::<rusqlite::Result<_>>()
            .unwrap()
    };

    let plan = explain();
    assert!(
        plan.iter()
            .any(|detail| detail.contains("email_unknown_signals")),
        "expected email_unknown_signals partial index scan, got: {plan:?}"
    );
    assert!(
        !plan
            .iter()
            .any(|detail| detail.contains("email_mailbox_by_uid")),
        "unexpected email_mailbox_by_uid scan: {plan:?}"
    );

    // Descending UID order, LIMIT respected, NULL-uid placeholder and other mailbox excluded.
    assert_eq!(
        store.uids_with_unknown_signals(inbox, 50).unwrap(),
        vec![400, 250, 10]
    );
    assert_eq!(
        store.uids_with_unknown_signals(inbox, 2).unwrap(),
        vec![400, 250]
    );

    // Steady state (0 pending rows): query plan still uses partial index and returns empty.
    store
        .write(|transaction| {
            transaction
                .execute_batch("UPDATE email SET signals = 0 WHERE signals IS NULL; ANALYZE;")
                .storage()
        })
        .unwrap();
    let steady_plan = explain();
    assert!(
        steady_plan
            .iter()
            .any(|detail| detail.contains("email_unknown_signals")),
        "expected email_unknown_signals partial index scan in steady state, got: {steady_plan:?}"
    );
    assert!(
        !steady_plan
            .iter()
            .any(|detail| detail.contains("email_mailbox_by_uid")),
        "unexpected email_mailbox_by_uid scan in steady state: {steady_plan:?}"
    );
    assert!(
        store
            .uids_with_unknown_signals(inbox, 50)
            .unwrap()
            .is_empty()
    );
}
