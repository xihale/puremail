use super::*;

#[test]
fn only_a_microsoft_mailbox_refusing_smtp_auth_sends_through_graph() {
    let blocked = Error::Server("permanent error (535): 5.7.139 Authentication unsuccessful, SmtpClientAuthentication is disabled for the Mailbox.".into());
    assert!(sends_through_graph(
        mail_model::Authentication::Microsoft,
        &blocked
    ));
    assert!(!sends_through_graph(
        mail_model::Authentication::Google,
        &blocked
    ));
    assert!(!sends_through_graph(
        mail_model::Authentication::Password,
        &blocked
    ));
    assert!(!sends_through_graph(
        mail_model::Authentication::Microsoft,
        &Error::Server("5.7.1 relay denied".into())
    ));
    assert!(!sends_through_graph(
        mail_model::Authentication::Microsoft,
        &Error::Auth
    ));
}

#[test]
fn two_copies_of_a_message_take_different_uids() {
    let mut claimed = HashSet::from([(1, 9)]);
    assert_eq!(newest_unclaimed(1, vec![4, 9], &mut claimed), Some(4));
    assert_eq!(newest_unclaimed(1, vec![4, 9], &mut claimed), None);
    assert_eq!(newest_unclaimed(2, vec![4, 9], &mut claimed), Some(9));
}

#[test]
fn a_summary_shows_the_preview_the_server_made() {
    let message = fetched_message(proto_imap::FetchedSummary {
        uid: 7,
        flags: Default::default(),
        internal_date: None,
        size: 2900,
        header: b"Subject: Hi\r\nContent-Type: text/html\r\n\r\n".to_vec(),
        text: Vec::new(),
        preview: Some("Lunch\r\n at noon?".into()),
        has_attachment: Some(false),
    });
    assert_eq!(message.headers.preview.as_deref(), Some("Lunch at noon?"));
    assert_eq!(message.headers.subject.as_deref(), Some("Hi"));
}

#[test]
fn stale_uidvalidity_sources_are_filtered_out() {
    let sources = vec![
        Source {
            email_id: 1,
            mailbox_id: 10,
            uid: Some(4),
            uidvalidity: Some(100),
        },
        Source {
            email_id: 2,
            mailbox_id: 10,
            uid: Some(5),
            uidvalidity: Some(200),
        },
    ];
    let (uids, had_stale) = valid_uids_for_generation(&sources, Some(200));
    assert_eq!(uids, vec![5]);
    assert!(had_stale);
}

#[tokio::test]
async fn smtp_send_marks_sent_before_append_so_retries_do_not_duplicate() {
    use std::sync::atomic::{AtomicUsize, Ordering};

    let store = crate::test_support::store();
    store
        .insert_account(&crate::test_support::account("alice"))
        .unwrap();
    let op = Operation::Send {
        raw: "From: alice@example.com\r\nSubject: Hi\r\n\r\nBody".into(),
        envelope_from: "alice@example.com".into(),
        recipients: vec!["bob@example.com".into()],
        state: operations::SendState::Queued,
    };
    operations::enqueue(&store, "alice", &op).unwrap();
    let pending = store.waiting_operations("alice", "send").unwrap();
    let op_id = pending[0].id;
    let payload = store.begin_operation(op_id).unwrap().unwrap();
    let mut operation: Operation = serde_json::from_str(&payload).unwrap();

    let smtp_calls = AtomicUsize::new(0);
    let append_calls = AtomicUsize::new(0);
    let first = execute_send_with(
        &store,
        op_id,
        &mut operation,
        async |_, _, _| {
            // State must already be persisted as Sending before SMTP runs.
            let stored = store.due_operations("alice", i64::MAX).unwrap();
            let persisted: Operation = serde_json::from_str(&stored[0].payload).unwrap();
            assert!(matches!(
                persisted,
                Operation::Send {
                    state: operations::SendState::Sending,
                    ..
                }
            ));
            smtp_calls.fetch_add(1, Ordering::SeqCst);
            Ok(false)
        },
        async |_| {
            // State must already be persisted as SmtpSent before APPEND runs.
            let stored = store.due_operations("alice", i64::MAX).unwrap();
            let persisted: Operation = serde_json::from_str(&stored[0].payload).unwrap();
            assert!(matches!(
                persisted,
                Operation::Send {
                    state: operations::SendState::SmtpSent,
                    ..
                }
            ));
            append_calls.fetch_add(1, Ordering::SeqCst);
            Err(Error::Network("imap disconnected during append".into()))
        },
    )
    .await;
    assert!(matches!(first, Err(Error::Network(_))));
    assert_eq!(smtp_calls.load(Ordering::SeqCst), 1);
    assert_eq!(append_calls.load(Ordering::SeqCst), 1);

    // Simulate crash recovery: reset_in_flight_operations keeps SmtpSent retryable.
    store.reset_in_flight_operations(Some("alice")).unwrap();
    let resumed_payload = store.begin_operation(op_id).unwrap().unwrap();
    let mut resumed: Operation = serde_json::from_str(&resumed_payload).unwrap();

    let second = execute_send_with(
        &store,
        op_id,
        &mut resumed,
        async |_, _, _| {
            smtp_calls.fetch_add(1, Ordering::SeqCst);
            Ok(false)
        },
        async |_| {
            append_calls.fetch_add(1, Ordering::SeqCst);
            Ok(true)
        },
    )
    .await;
    assert_eq!(second.unwrap(), true);
    assert_eq!(smtp_calls.load(Ordering::SeqCst), 1);
    assert_eq!(append_calls.load(Ordering::SeqCst), 2);
}

#[test]
fn crash_while_smtp_sending_does_not_requeue_duplicate_send() {
    let store = crate::test_support::store();
    store
        .insert_account(&crate::test_support::account("alice"))
        .unwrap();
    let op = Operation::Send {
        raw: "Subject: Hi\r\n\r\nBody".into(),
        envelope_from: "alice@example.com".into(),
        recipients: vec!["bob@example.com".into()],
        state: operations::SendState::Sending,
    };
    operations::enqueue(&store, "alice", &op).unwrap();
    let op_id = store.waiting_operations("alice", "send").unwrap()[0].id;
    store.begin_operation(op_id).unwrap();

    store.reset_in_flight_operations(Some("alice")).unwrap();

    assert!(store.due_operations("alice", i64::MAX).unwrap().is_empty());
}

#[test]
fn reconciled_inbox_unread_handles_duplicates_truncation_and_search_errors() {
    // Duplicate/deleted/cross-folder unseen UIDs resolved: match local_unseen (0).
    assert_eq!(reconciled_inbox_unread(2, 0, Some(0)), 0);
    // Genuine unread emails fetched locally.
    assert_eq!(reconciled_inbox_unread(2, 2, Some(0)), 2);
    // Large backlog: truncated extra unseen UIDs stay counted.
    assert_eq!(reconciled_inbox_unread(120, 50, Some(70)), 120);
    // Capped at server_unseen when local stale count exceeds server.
    assert_eq!(reconciled_inbox_unread(1, 3, Some(0)), 1);
    // Server reports 0 unseen.
    assert_eq!(reconciled_inbox_unread(0, 2, Some(0)), 0);
    // SEARCH UNSEEN failed: keep server-reported count.
    assert_eq!(reconciled_inbox_unread(2, 0, None), 2);
}

#[test]
fn reconciled_sync_counts_separates_unread_from_unfetched_across_mailboxes() {
    // INBOX duplicate / deleted / cross-folder unseen UIDs resolved: zero banner, zero badge.
    assert_eq!(reconciled_sync_counts(true, 7929, 2, 2012, 0, Some(0)), (0, 0));
    // INBOX genuine unread fetched locally: badge=2, banner=0.
    assert_eq!(reconciled_sync_counts(true, 50, 2, 50, 2, Some(0)), (2, 0));
    // INBOX large backlog: 50 fetched, 70 still unfetched on server.
    assert_eq!(reconciled_sync_counts(true, 500, 120, 100, 50, Some(70)), (120, 70));
    // INBOX SEARCH UNSEEN error: surface remaining gap explicitly.
    assert_eq!(reconciled_sync_counts(true, 50, 2, 50, 0, None), (2, 2));
    // Non-INBOX (e.g. Gmail Spam) after zombie cleanup: exact match, banner always 0.
    assert_eq!(reconciled_sync_counts(false, 99, 97, 99, 97, None), (97, 0));
    // Non-INBOX partial window: keep server unseen, never trigger inbox banner.
    assert_eq!(reconciled_sync_counts(false, 200, 15, 50, 2, None), (15, 0));
    // Non-INBOX server says 0 unseen.
    assert_eq!(reconciled_sync_counts(false, 10, 0, 10, 3, None), (0, 0));
}
