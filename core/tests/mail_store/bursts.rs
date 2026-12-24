use mail_model::{
    Address, Attachment, Category, FetchedMessage, Flags, MailboxRole, ParsedHeaders,
    RemoteMailbox, RenderedBody, SendingSignals,
};

use super::*;
use crate::test_support;

const AUTOMATED: SendingSignals = SendingSignals {
    bulk: false,
    automated: true,
    marketing: false,
    one_click: false,
};

const BULK: SendingSignals = SendingSignals {
    bulk: true,
    automated: false,
    marketing: false,
    one_click: false,
};

fn setup_account(store: &Store, account_id: &str) -> i64 {
    store
        .insert_account(&test_support::account(account_id))
        .unwrap();
    store
        .replace_mailboxes(
            account_id,
            &[RemoteMailbox {
                remote_name: "INBOX".into(),
                name: "INBOX".into(),
                depth: 0,
                role: Some(MailboxRole::Inbox),
                selectable: true,
            }],
        )
        .unwrap();
    store
        .mailbox_by_role(account_id, MailboxRole::Inbox)
        .unwrap()
        .unwrap()
        .id
}

fn automated_message(
    uid: u32,
    received_at: i64,
    from: &str,
    subject: &str,
    list_id: Option<&str>,
    signals: SendingSignals,
) -> FetchedMessage {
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
}

#[test]
fn detects_burst_of_three_or_more_distinct_threads_within_window() {
    let (store, _dir) = test_support::store();
    let inbox = setup_account(&store, "alice");
    let now = 1_700_000_000_000_i64;
    let minute = 60_000_i64;

    store
        .insert_messages(
            "alice",
            inbox,
            &[
                automated_message(
                    1,
                    now - 25 * minute, // outside default 20m window
                    "ci@bot.example",
                    "[ci] Build #100 failed",
                    Some("ci.bot.example"),
                    BULK,
                ),
                automated_message(
                    2,
                    now - 10 * minute,
                    "ci@bot.example",
                    "[ci] Build #101 failed",
                    Some("ci.bot.example"),
                    BULK,
                ),
                automated_message(
                    3,
                    now - 5 * minute,
                    "ci@bot.example",
                    "[ci] Build #102 failed",
                    Some("ci.bot.example"),
                    BULK,
                ),
                automated_message(
                    4,
                    now - minute,
                    "ci@bot.example",
                    "[ci] Build #103 failed",
                    Some("ci.bot.example"),
                    BULK,
                ),
            ],
        )
        .unwrap();

    // Default 20-minute window sees 3 distinct threads (uids 2, 3, 4).
    let bursts = store
        .list_active_bursts("alice", inbox, None, None, Some(now))
        .unwrap();
    assert_eq!(bursts.len(), 1);
    assert_eq!(bursts[0].stream_key, "list:ci.bot.example");
    assert_eq!(bursts[0].list_id.as_deref(), Some("ci.bot.example"));
    assert_eq!(bursts[0].thread_count, 3);
    assert_eq!(bursts[0].message_count, 3);

    // 30-minute window includes all 4 distinct threads.
    let wider = store
        .list_active_bursts("alice", inbox, Some(30), None, Some(now))
        .unwrap();
    assert_eq!(wider.len(), 1);
    assert_eq!(wider[0].thread_count, 4);

    // Threshold 4 with default 20m window does not trigger.
    let none = store
        .list_active_bursts("alice", inbox, Some(20), Some(4), Some(now))
        .unwrap();
    assert!(none.is_empty());
}

#[test]
fn excludes_primary_otp_security_calendar_answered_and_flagged_threads() {
    let (store, _dir) = test_support::store();
    let inbox = setup_account(&store, "alice");
    let now = 1_700_000_000_000_i64;
    let minute = 60_000_i64;

    // 1. Primary (sender override to Primary)
    store
        .set_sender_category("primary-bot@example.org", Category::Primary)
        .unwrap();
    let primary_msg = automated_message(
        1,
        now - minute,
        "primary-bot@example.org",
        "Status update 1",
        Some("mixed.example.org"),
        BULK,
    );

    // 2. OTP code subject
    let otp_msg = automated_message(
        2,
        now - 2 * minute,
        "noreply@example.org",
        "482910 is your verification code",
        Some("mixed.example.org"),
        BULK,
    );

    // 3. TIME_SENSITIVE security alert
    let security_msg = automated_message(
        3,
        now - 3 * minute,
        "noreply@example.org",
        "Security alert: new login detected",
        Some("mixed.example.org"),
        BULK,
    );

    // 4. Calendar invite via header flag
    let mut cal_header_msg = automated_message(
        4,
        now - 4 * minute,
        "noreply@example.org",
        "Event invite 1",
        Some("mixed.example.org"),
        BULK,
    );
    cal_header_msg.headers.has_calendar = true;

    // 5. Calendar invite via cached email_body text/calendar attachment
    let cal_body_msg = automated_message(
        5,
        now - 5 * minute,
        "noreply@example.org",
        "Event invite 2",
        Some("mixed.example.org"),
        BULK,
    );

    // 6. Answered thread
    let mut answered_msg = automated_message(
        6,
        now - 6 * minute,
        "noreply@example.org",
        "Automated ticket #100",
        Some("mixed.example.org"),
        BULK,
    );
    answered_msg.flags.answered = true;

    // 7. Flagged thread
    let mut flagged_msg = automated_message(
        7,
        now - 7 * minute,
        "noreply@example.org",
        "Automated ticket #101",
        Some("mixed.example.org"),
        BULK,
    );
    flagged_msg.flags.flagged = true;

    // 8 & 9. Two normal automated messages (below threshold of 3 when bypasses are excluded)
    let normal_1 = automated_message(
        8,
        now - 8 * minute,
        "noreply@example.org",
        "Automated ticket #102",
        Some("mixed.example.org"),
        BULK,
    );
    let normal_2 = automated_message(
        9,
        now - 9 * minute,
        "noreply@example.org",
        "Automated ticket #103",
        Some("mixed.example.org"),
        BULK,
    );

    store
        .insert_messages(
            "alice",
            inbox,
            &[
                primary_msg,
                otp_msg,
                security_msg,
                cal_header_msg,
                cal_body_msg,
                answered_msg,
                flagged_msg,
                normal_1,
                normal_2,
            ],
        )
        .unwrap();

    // Mark uid 5 as having a text/calendar attachment in email_body.
    let uid5_email_id: i64 = store
        .read()
        .query_row(
            "SELECT email_id FROM email_mailbox WHERE mailbox_id = ?1 AND uid = 5",
            [inbox],
            |row| row.get(0),
        )
        .unwrap();
    store
        .save_body(
            uid5_email_id,
            &RenderedBody {
                html: None,
                text: "Invite".into(),
                bcc: vec![],
                has_remote_content: false,
                attachments: vec![Attachment {
                    index: 0,
                    filename: "invite.ics".into(),
                    mime_type: "text/calendar".into(),
                    size: 100,
                }],
                unsubscribe: None,
                calendar: None,
            },
        )
        .unwrap();

    // Only 2 eligible threads exist -> no burst!
    let bursts = store
        .list_active_bursts("alice", inbox, Some(20), Some(3), Some(now))
        .unwrap();
    assert!(bursts.is_empty(), "expected no bursts, got {bursts:?}");

    // Adding a 3rd eligible thread triggers the burst containing ONLY the 3 eligible threads.
    let normal_3 = automated_message(
        10,
        now - 10 * minute,
        "noreply@example.org",
        "Automated ticket #104",
        Some("mixed.example.org"),
        BULK,
    );
    store.insert_messages("alice", inbox, &[normal_3]).unwrap();

    let bursts = store
        .list_active_bursts("alice", inbox, Some(20), Some(3), Some(now))
        .unwrap();
    assert_eq!(bursts.len(), 1);
    assert_eq!(bursts[0].thread_count, 3);
}

#[test]
fn isolates_bursts_across_accounts_and_mailboxes() {
    let (store, _dir) = test_support::store();
    let alice_inbox = setup_account(&store, "alice");
    let bob_inbox = setup_account(&store, "bob");
    let now = 1_700_000_000_000_i64;
    let minute = 60_000_i64;

    // 2 threads in alice's inbox + 2 threads in bob's inbox for the SAME stream_key -> neither triggers a 3-thread burst!
    store
        .insert_messages(
            "alice",
            alice_inbox,
            &[
                automated_message(
                    1,
                    now - minute,
                    "noreply@ci.example",
                    "[ops] Job #1",
                    None,
                    AUTOMATED,
                ),
                automated_message(
                    2,
                    now - 2 * minute,
                    "noreply@ci.example",
                    "[ops] Job #2",
                    None,
                    AUTOMATED,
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
                    now - minute,
                    "noreply@ci.example",
                    "[ops] Job #3",
                    None,
                    AUTOMATED,
                ),
                automated_message(
                    2,
                    now - 2 * minute,
                    "noreply@ci.example",
                    "[ops] Job #4",
                    None,
                    AUTOMATED,
                ),
            ],
        )
        .unwrap();

    assert!(
        store
            .list_active_bursts("alice", alice_inbox, Some(20), Some(3), Some(now))
            .unwrap()
            .is_empty()
    );
    assert!(
        store
            .list_active_bursts("bob", bob_inbox, Some(20), Some(3), Some(now))
            .unwrap()
            .is_empty()
    );
}

#[test]
fn canonical_stream_key_matches_across_email_bursts_inbox_items_and_new_message() {
    let (store, _dir) = test_support::store();
    let inbox = setup_account(&store, "alice");
    let now = mail_model::now_millis();
    let minute = 60_000_i64;

    // 1. Mailing list stream (`list:<id>`)
    // 2. Automated sender without structural subject token (`sender:<addr>`)
    // 3. Automated sender with structural subject token (`sender:<addr>#<token>`)
    let messages = vec![
        automated_message(
            101,
            now - 3 * minute,
            "bot@lists.example.org",
            "Release notes alpha",
            Some("Platform <ci-builds.lists.example.org>"),
            BULK,
        ),
        automated_message(
            102,
            now - 2 * minute,
            "bot@lists.example.org",
            "Release notes beta",
            Some("Platform <ci-builds.lists.example.org>"),
            BULK,
        ),
        automated_message(
            103,
            now - minute,
            "bot@lists.example.org",
            "Release notes gamma",
            Some("Platform <ci-builds.lists.example.org>"),
            BULK,
        ),
        automated_message(
            201,
            now - 3 * minute,
            "noreply+11@alerts.example.org",
            "Weekly status summary",
            None,
            AUTOMATED,
        ),
        automated_message(
            202,
            now - 2 * minute,
            "noreply+22@alerts.example.org",
            "Monthly status summary",
            None,
            AUTOMATED,
        ),
        automated_message(
            203,
            now - minute,
            "noreply+33@alerts.example.org",
            "Quarterly status summary",
            None,
            AUTOMATED,
        ),
        automated_message(
            301,
            now - 3 * minute,
            "ci-bot@ops.example.org",
            "[staging] Deployment #101 succeeded",
            None,
            AUTOMATED,
        ),
        automated_message(
            302,
            now - 2 * minute,
            "ci-bot@ops.example.org",
            "[staging] Deployment #102 succeeded",
            None,
            AUTOMATED,
        ),
        automated_message(
            303,
            now - minute,
            "ci-bot@ops.example.org",
            "[staging] Deployment #103 succeeded",
            None,
            AUTOMATED,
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

    // Verify list_active_bursts
    let active_bursts = store
        .list_active_bursts("alice", inbox, Some(20), Some(3), Some(now))
        .unwrap();
    let active_burst_keys: std::collections::HashSet<&str> = active_bursts
        .iter()
        .map(|b| b.stream_key.as_str())
        .collect();
    assert_eq!(active_burst_keys, expected_keys);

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
fn list_active_bursts_excludes_persisted_bypass_signals_and_preview_alerts() {
    let (store, _dir) = test_support::store();
    let inbox = setup_account(&store, "alice");
    let now = 1_765_900_000_000i64;
    let minute = 60_000i64;

    let mut messages = Vec::new();
    for i in 0..4u32 {
        let mut msg = automated_message(
            500 + i,
            now - (4 - i as i64) * minute,
            "ci@builds.example.org",
            &format!("Pipeline run #{i} finished"),
            Some("Builds <ci.lists.example.org>"),
            AUTOMATED,
        );
        if i == 3 {
            // Benign subject, but preview contains an OTP verification code
            msg.headers.preview = Some("Your verification code is 482910".into());
        }
        messages.push(msg);
    }
    // Add 3 more messages in another stream where we will set persisted bypass_signals bits
    for i in 0..3u32 {
        messages.push(automated_message(
            600 + i,
            now - (3 - i as i64) * minute,
            "updates@service.example.org",
            &format!("Routine digest item #{i}"),
            Some("Service <service.lists.example.org>"),
            AUTOMATED,
        ));
    }
    store.insert_messages("alice", inbox, &messages).unwrap();

    // Set persisted bypass_signals (otp_code, security_alert, human_correspondent) on the 3 threads
    // of service.lists.example.org so none of them are eligible for burst detection.
    store
        .write(|tx| {
            let service_threads: Vec<i64> = {
                let mut stmt = tx
                    .prepare(
                        "SELECT DISTINCT e.thread_id
                         FROM email e
                         WHERE e.account_id = 'alice' AND e.stream_key = 'list:service.lists.example.org'
                         ORDER BY e.thread_id ASC",
                    )
                    .storage()?;
                stmt.query_map([], |row| row.get(0))
                    .storage()?
                    .collect::<rusqlite::Result<_>>()
                    .storage()?
            };
            assert_eq!(service_threads.len(), 3);
            let bits = [
                mail_model::BypassSignals {
                    otp_code: true,
                    ..mail_model::BypassSignals::default()
                }
                .bits(),
                mail_model::BypassSignals {
                    security_alert: true,
                    ..mail_model::BypassSignals::default()
                }
                .bits(),
                mail_model::BypassSignals {
                    human_correspondent: true,
                    ..mail_model::BypassSignals::default()
                }
                .bits(),
            ];
            for (tid, b) in service_threads.into_iter().zip(bits) {
                tx.execute(
                    "UPDATE mailbox_thread SET bypass_signals = ?1 WHERE mailbox_id = ?2 AND thread_id = ?3",
                    rusqlite::params![b, inbox, tid],
                )
                .storage()?;
            }
            Ok(())
        })
        .unwrap();

    let bursts = store
        .list_active_bursts("alice", inbox, Some(20), Some(3), Some(now))
        .unwrap();
    // ci.lists.example.org has 4 threads, 1 excluded via preview OTP -> 3 threads remain
    // service.lists.example.org has all 3 threads excluded via persisted mt.bypass_signals -> 0 remain
    assert_eq!(bursts.len(), 1);
    assert_eq!(bursts[0].stream_key, "list:ci.lists.example.org");
    assert_eq!(bursts[0].thread_count, 3);
}

#[test]
fn excludes_candidate_threads_when_older_message_in_thread_is_bypassed() {
    let (store, _dir) = test_support::store();
    let inbox = setup_account(&store, "alice");
    let now = 1_700_000_000_000_i64;
    let minute = 60_000_i64;
    let hour = 60 * minute;

    store
        .set_sender_category("primary-older@example.org", Category::Primary)
        .unwrap();

    // Older messages (outside the 20m burst window) that establish bypass conditions on their threads.
    let older_primary = automated_message(
        1,
        now - 2 * hour,
        "primary-older@example.org",
        "Thread A initial",
        Some("multi.example.org"),
        BULK,
    );

    let mut older_answered = automated_message(
        2,
        now - 2 * hour,
        "noreply@example.org",
        "Thread B initial",
        Some("multi.example.org"),
        BULK,
    );
    older_answered.flags.answered = true;

    let mut older_flagged = automated_message(
        3,
        now - 2 * hour,
        "noreply@example.org",
        "Thread C initial",
        Some("multi.example.org"),
        BULK,
    );
    older_flagged.flags.flagged = true;

    let older_cal_attachment = automated_message(
        4,
        now - 2 * hour,
        "noreply@example.org",
        "Thread D initial",
        Some("multi.example.org"),
        BULK,
    );

    let older_otp = automated_message(
        5,
        now - 2 * hour,
        "noreply@example.org",
        "Your verification code is 739104",
        Some("multi.example.org"),
        BULK,
    );

    let older_cal_body = automated_message(
        6,
        now - 2 * hour,
        "noreply@example.org",
        "Thread F initial",
        Some("multi.example.org"),
        BULK,
    );

    store
        .insert_messages(
            "alice",
            inbox,
            &[
                older_primary,
                older_answered,
                older_flagged,
                older_cal_attachment,
                older_otp,
                older_cal_body,
            ],
        )
        .unwrap();

    // Attach a cached text/calendar attachment (without body.calendar) to uid 4.
    let uid4_email_id: i64 = store
        .read()
        .query_row(
            "SELECT email_id FROM email_mailbox WHERE mailbox_id = ?1 AND uid = 4",
            [inbox],
            |row| row.get(0),
        )
        .unwrap();
    store
        .save_body(
            uid4_email_id,
            &RenderedBody {
                html: None,
                text: "See attached invite".into(),
                bcc: vec![],
                has_remote_content: false,
                attachments: vec![Attachment {
                    index: 0,
                    filename: "event.ics".into(),
                    mime_type: "TEXT/CALENDAR; charset=utf-8".into(),
                    size: 128,
                }],
                unsubscribe: None,
                calendar: None,
            },
        )
        .unwrap();

    // Attach a cached body.calendar to uid 6.
    let uid6_email_id: i64 = store
        .read()
        .query_row(
            "SELECT email_id FROM email_mailbox WHERE mailbox_id = ?1 AND uid = 6",
            [inbox],
            |row| row.get(0),
        )
        .unwrap();
    store
        .save_body(
            uid6_email_id,
            &RenderedBody {
                html: None,
                text: "Calendar event".into(),
                bcc: vec![],
                has_remote_content: false,
                attachments: vec![],
                unsubscribe: None,
                calendar: Some("BEGIN:VCALENDAR\r\nEND:VCALENDAR".into()),
            },
        )
        .unwrap();

    // Follow-up messages inside the 20m burst window that look like normal automated messages,
    // each replying to one of the 6 older bypassed threads.
    let reply_to = |uid: u32, mins_ago: i64, parent_uid: u32, subject: &str| {
        let mut msg = automated_message(
            uid,
            now - mins_ago * minute,
            "noreply@example.org",
            subject,
            Some("multi.example.org"),
            BULK,
        );
        msg.headers.references = vec![format!("msg-{parent_uid}@example.test")];
        msg
    };

    let followups = vec![
        reply_to(11, 1, 1, "Follow-up A"),
        reply_to(12, 2, 2, "Follow-up B"),
        reply_to(13, 3, 3, "Follow-up C"),
        reply_to(14, 4, 4, "Follow-up D"),
        reply_to(15, 5, 5, "Follow-up E"),
        reply_to(16, 6, 6, "Follow-up F"),
        // Plus 2 clean eligible threads (still below threshold of 3).
        automated_message(
            21,
            now - 7 * minute,
            "noreply@example.org",
            "Clean update #1",
            Some("multi.example.org"),
            BULK,
        ),
        automated_message(
            22,
            now - 8 * minute,
            "noreply@example.org",
            "Clean update #2",
            Some("multi.example.org"),
            BULK,
        ),
    ];
    store.insert_messages("alice", inbox, &followups).unwrap();

    // All 6 multi-message threads must be excluded, leaving only 2 clean threads -> no burst.
    let bursts = store
        .list_active_bursts("alice", inbox, Some(20), Some(3), Some(now))
        .unwrap();
    assert!(bursts.is_empty(), "expected no bursts, got {bursts:?}");

    // Adding a 3rd clean thread triggers a burst with exactly the 3 clean threads.
    let clean_3 = automated_message(
        23,
        now - 9 * minute,
        "noreply@example.org",
        "Clean update #3",
        Some("multi.example.org"),
        BULK,
    );
    store.insert_messages("alice", inbox, &[clean_3]).unwrap();

    let bursts = store
        .list_active_bursts("alice", inbox, Some(20), Some(3), Some(now))
        .unwrap();
    assert_eq!(bursts.len(), 1);
    assert_eq!(bursts[0].stream_key, "list:multi.example.org");
    assert_eq!(bursts[0].thread_count, 3);
    assert_eq!(bursts[0].message_count, 3);
}

fn seed_large_mailbox_with_burst_candidates(
    store: &Store,
    account_id: &str,
    mailbox_id: i64,
    historical_rows: usize,
    candidate_rows: usize,
    now: i64,
) {
    let day = 86_400_000_i64;
    let minute = 60_000_i64;

    store
        .write(|tx| {
            let mut insert_thread = tx
                .prepare_cached("INSERT INTO thread (account_id, root) VALUES (?1, ?2)")
                .unwrap();
            let mut insert_email = tx
                .prepare_cached(
                    "INSERT INTO email (
                        account_id, thread_id, message_id, subject,
                        from_json, to_json, cc_json, reply_to_json,
                        received_at, category, stream_key, list_id,
                        has_calendar, bypass_signals, signals
                     ) VALUES (
                        ?1, ?2, ?3, ?4,
                        '[{\"name\":null,\"email\":\"hist@example.org\"}]', '[]', '[]', '[]',
                        ?5, 1, 'list:hist.example.org', 'hist.example.org',
                        0, 0, 1
                     )",
                )
                .unwrap();
            let mut insert_em = tx
                .prepare_cached(
                    "INSERT INTO email_mailbox (mailbox_id, email_id, uid, is_seen, is_flagged, is_answered, is_draft)
                     VALUES (?1, ?2, ?3, 1, 0, 0, 0)",
                )
                .unwrap();
            let mut insert_mt = tx
                .prepare_cached(
                    "INSERT INTO mailbox_thread (
                        mailbox_id, thread_id, account_id, unified, latest_email_id,
                        last_received_at, message_count, unread_count, is_flagged,
                        has_attachment, category, bypass_signals
                     ) VALUES (?1, ?2, ?3, 1, ?4, ?5, 1, 0, 0, 0, 1, 0)",
                )
                .unwrap();

            for i in 0..historical_rows {
                let uid = (i + 1) as i64;
                let received_at = now - day - (i as i64) * 1000;
                let root = format!("hist-{uid}@example.test");
                insert_thread.execute(params![account_id, &root]).unwrap();
                let thread_id = tx.last_insert_rowid();
                let subject = format!("Historical digest #{uid}");
                insert_email
                    .execute(params![account_id, thread_id, &root, &subject, received_at])
                    .unwrap();
                let email_id = tx.last_insert_rowid();
                insert_em
                    .execute(params![mailbox_id, email_id, uid])
                    .unwrap();
                insert_mt
                    .execute(params![
                        mailbox_id,
                        thread_id,
                        account_id,
                        email_id,
                        received_at
                    ])
                    .unwrap();
            }
            Ok(())
        })
        .unwrap();

    let base_uid = (historical_rows + 1) as u32;
    let candidates: Vec<FetchedMessage> = (0..candidate_rows)
        .map(|i| {
            let stream_idx = i % 4;
            let list_id = format!("burst-{stream_idx}.example.org");
            automated_message(
                base_uid + i as u32,
                now - ((i as i64) % 15 + 1) * minute,
                "ci@bot.example",
                &format!("[ci] Build #{i} completed"),
                Some(&list_id),
                BULK,
            )
        })
        .collect();
    store
        .insert_messages(account_id, mailbox_id, &candidates)
        .unwrap();
}

#[test]
fn list_active_bursts_stays_fast_on_large_mailbox() {
    let (store, _dir) = test_support::store();
    let inbox = setup_account(&store, "alice");
    let now = 1_700_000_000_000_i64;

    seed_large_mailbox_with_burst_candidates(&store, "alice", inbox, 20_000, 40, now);

    // Warm statement cache, then time 5 runs and report median.
    let warmup = store
        .list_active_bursts("alice", inbox, Some(20), Some(3), Some(now))
        .unwrap();
    assert_eq!(warmup.len(), 4);
    for burst in &warmup {
        assert_eq!(burst.thread_count, 10);
        assert_eq!(burst.message_count, 10);
    }

    let mut durations = Vec::with_capacity(5);
    for _ in 0..5 {
        let started = std::time::Instant::now();
        let bursts = store
            .list_active_bursts("alice", inbox, Some(20), Some(3), Some(now))
            .unwrap();
        durations.push(started.elapsed());
        assert_eq!(bursts.len(), 4);
    }
    durations.sort();
    let median = durations[durations.len() / 2];
    eprintln!(
        "list_active_bursts(20_040 rows, 40 candidates) median: {:?}",
        median
    );
    assert!(
        median.as_millis() < 200,
        "expected median < 200ms on 20,040-row mailbox, got {median:?} (samples: {durations:?})"
    );
}

#[test]
fn burst_queries_avoid_correlated_subqueries_and_mailbox_scans() {
    let (store, _dir) = test_support::store();
    let inbox = setup_account(&store, "alice");
    let now = 1_700_000_000_000_i64;
    let window_start = now - 20 * 60_000;

    let connection = store.read();

    let explain = |sql: &str, params: &[&dyn rusqlite::ToSql]| -> Vec<String> {
        let mut stmt = connection
            .prepare(&format!("EXPLAIN QUERY PLAN {sql}"))
            .unwrap();
        stmt.query_map(params, |row| row.get::<_, String>(3))
            .unwrap()
            .collect::<rusqlite::Result<Vec<_>>>()
            .unwrap()
    };

    let candidate_plan = explain(
        BURST_CANDIDATES_SQL,
        &[&"alice", &inbox, &window_start, &now],
    );
    let batch_sql = burst_thread_check_sql(3);
    let batch_plan = explain(&batch_sql, &[&inbox, &1_i64, &2_i64, &3_i64]);

    for (name, plan) in [
        ("BURST_CANDIDATES_SQL", &candidate_plan),
        ("burst_thread_check_sql", &batch_plan),
    ] {
        eprintln!("{name} EXPLAIN QUERY PLAN:");
        for detail in plan {
            eprintln!("  {detail}");
            assert!(
                !detail.contains("CORRELATED SCALAR SUBQUERY"),
                "{name} must not use a correlated scalar subquery: {plan:?}"
            );
            assert!(
                !(detail.contains("SEARCH")
                    && (detail.contains("email_mailbox") || detail.contains(" em "))
                    && detail.contains("(mailbox_id=?)")),
                "{name} must not scan email_mailbox by mailbox_id alone: {plan:?}"
            );
        }
    }
}
