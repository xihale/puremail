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
        has_calendar: None,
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
    assert!(second.unwrap());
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

#[derive(Clone)]
struct FakeMsg {
    uid: u32,
    message_id: &'static str,
    received_at: i64,
    flags: mail_model::Flags,
}

#[derive(Default)]
struct FakeMailbox {
    uid_validity: u32,
    uid_next: u32,
    highest_modseq: Option<u64>,
    messages: BTreeMap<u32, FakeMsg>,
    override_unseen: Option<u32>,
}

struct FakeImap {
    condstore: bool,
    fail_search_unseen: bool,
    mailboxes: BTreeMap<String, FakeMailbox>,
    fetched_summary_uids: Vec<u32>,
    search_since_calls: usize,
    search_unseen_calls: usize,
    status_calls: usize,
    select_calls: usize,
}

impl FakeImap {
    fn new() -> Self {
        Self {
            condstore: false,
            fail_search_unseen: false,
            mailboxes: BTreeMap::new(),
            fetched_summary_uids: Vec::new(),
            search_since_calls: 0,
            search_unseen_calls: 0,
            status_calls: 0,
            select_calls: 0,
        }
    }

    fn status_of(&self, name: &str) -> MailboxStatus {
        let mb = &self.mailboxes[name];
        let unseen = mb.override_unseen.unwrap_or_else(|| {
            mb.messages.values().filter(|m| !m.flags.seen).count() as u32
        });
        MailboxStatus {
            messages: mb.messages.len() as u32,
            unseen,
            uid_validity: Some(mb.uid_validity),
            uid_next: Some(mb.uid_next),
            highest_modseq: mb.highest_modseq,
        }
    }
}

fn parse_uid_set(set: &str) -> HashSet<u32> {
    if set == "1:*" {
        return HashSet::new();
    }
    let mut out = HashSet::new();
    for part in set.split(',').filter(|p| !p.is_empty()) {
        if let Some((start, end)) = part.split_once(':') {
            let s: u32 = start.parse().unwrap();
            let e: u32 = end.parse().unwrap();
            out.extend(s..=e);
        } else {
            out.insert(part.parse().unwrap());
        }
    }
    out
}

impl MailboxSyncClient for FakeImap {
    async fn status(&mut self, remote_name: &str) -> Result<(MailboxStatus, bool)> {
        self.status_calls += 1;
        Ok((self.status_of(remote_name), self.condstore))
    }

    async fn select(&mut self, remote_name: &str) -> Result<MailboxStatus> {
        self.select_calls += 1;
        Ok(self.status_of(remote_name))
    }

    async fn internal_date(&mut self, remote_name: &str, sequence: u32) -> Result<Option<i64>> {
        let mb = &self.mailboxes[remote_name];
        Ok(mb
            .messages
            .values()
            .nth(sequence.saturating_sub(1) as usize)
            .map(|m| m.received_at))
    }

    async fn search_since(&mut self, remote_name: &str, since_millis: i64) -> Result<Vec<u32>> {
        self.search_since_calls += 1;
        let mb = &self.mailboxes[remote_name];
        Ok(mb
            .messages
            .values()
            .filter(|m| m.received_at >= since_millis)
            .map(|m| m.uid)
            .collect())
    }

    async fn search_unseen(&mut self, remote_name: &str) -> Result<Vec<u32>> {
        self.search_unseen_calls += 1;
        if self.fail_search_unseen {
            return Err(Error::Server("SEARCH failed".into()));
        }
        let mb = &self.mailboxes[remote_name];
        Ok(mb
            .messages
            .values()
            .filter(|m| !m.flags.seen && !m.flags.deleted)
            .map(|m| m.uid)
            .collect())
    }

    async fn search_messages(
        &mut self,
        remote_name: &str,
        _query: &ParsedSearchQuery,
    ) -> Result<Vec<u32>> {
        let mb = &self.mailboxes[remote_name];
        Ok(mb
            .messages
            .values()
            .filter(|m| !m.flags.deleted)
            .map(|m| m.uid)
            .collect())
    }

    async fn fetch_summaries(
        &mut self,
        remote_name: &str,
        uids: &[u32],
    ) -> Result<Vec<FetchedSummary>> {
        self.fetched_summary_uids.extend_from_slice(uids);
        let mb = &self.mailboxes[remote_name];
        Ok(uids
            .iter()
            .filter_map(|uid| mb.messages.get(uid))
            .map(|m| FetchedSummary {
                uid: m.uid,
                flags: m.flags,
                internal_date: Some(m.received_at),
                size: 128,
                header: format!("Message-ID: <{}>\r\nSubject: Test {}\r\n\r\n", m.message_id, m.uid)
                    .into_bytes(),
                text: Vec::new(),
                preview: Some("preview".into()),
                has_attachment: Some(false),
                has_calendar: None,
            })
            .collect())
    }

    async fn fetch_flags(
        &mut self,
        remote_name: &str,
        set: &str,
        _changed_since: Option<u64>,
    ) -> Result<Vec<FlagUpdate>> {
        let mb = &self.mailboxes[remote_name];
        let wanted = parse_uid_set(set);
        Ok(mb
            .messages
            .values()
            .filter(|m| set == "1:*" || wanted.contains(&m.uid))
            .map(|m| FlagUpdate {
                uid: m.uid,
                flags: m.flags,
            })
            .collect())
    }

    async fn fetch_has_attachments(
        &mut self,
        _remote_name: &str,
        uids: &[u32],
    ) -> Result<Vec<(u32, bool)>> {
        Ok(uids.iter().map(|uid| (*uid, false)).collect())
    }
}

fn setup_fake_sync() -> (Arc<Store>, Events, Mailbox, Mailbox) {
    let store = crate::test_support::store();
    store
        .insert_account(&crate::test_support::account("alice"))
        .unwrap();
    store
        .replace_mailboxes(
            "alice",
            &[
                mail_model::RemoteMailbox {
                    remote_name: "INBOX".into(),
                    name: "INBOX".into(),
                    depth: 0,
                    role: Some(MailboxRole::Inbox),
                    selectable: true,
                },
                mail_model::RemoteMailbox {
                    remote_name: "Sent".into(),
                    name: "Sent".into(),
                    depth: 0,
                    role: Some(MailboxRole::Sent),
                    selectable: true,
                },
            ],
        )
        .unwrap();
    let inbox = store.mailbox_by_role("alice", MailboxRole::Inbox).unwrap().unwrap();
    let sent = store.mailbox_by_role("alice", MailboxRole::Sent).unwrap().unwrap();
    (store, Events::default(), inbox, sent)
}

#[tokio::test]
async fn e2e_duplicate_message_id_in_inbox_is_ignored_and_restored_when_canonical_deleted() {
    let (store, events, inbox, _) = setup_fake_sync();
    let now = now_millis();
    let mut imap = FakeImap::new();
    let mut mb = FakeMailbox {
        uid_validity: 1,
        uid_next: 201,
        ..Default::default()
    };
    // Older duplicate UID 100 (unseen, before window) + newer UID 200 (seen, in window).
    mb.messages.insert(
        100,
        FakeMsg {
            uid: 100,
            message_id: "dup@x",
            received_at: now - 60 * ONE_DAY_MS,
            flags: mail_model::Flags::default(),
        },
    );
    mb.messages.insert(
        200,
        FakeMsg {
            uid: 200,
            message_id: "dup@x",
            received_at: now - ONE_DAY_MS,
            flags: mail_model::Flags {
                seen: true,
                ..Default::default()
            },
        },
    );
    imap.mailboxes.insert("INBOX".into(), mb);

    // Cycle 1: reconciles unread_count=0, remote_unfetched_unread=0, ignores older UID 100.
    assert!(sync_mailbox_with(&mut imap, &store, &events, "alice", &inbox, true, None).await.unwrap());
    let state1 = store.mailbox(inbox.id).unwrap();
    assert_eq!(state1.unread_count, 0);
    assert_eq!(state1.remote_unfetched_unread, 0);
    assert_eq!(store.local_uids(inbox.id).unwrap(), vec![200]);
    assert_eq!(store.ignored_uids(inbox.id).unwrap(), vec![100]);

    // Cycle 2 (forced refresh): MUST NOT re-fetch ignored older UID 100.
    imap.fetched_summary_uids.clear();
    assert!(sync_mailbox_with(&mut imap, &store, &events, "alice", &inbox, true, None).await.unwrap());
    assert!(imap.fetched_summary_uids.is_empty());
    assert_eq!(store.mailbox(inbox.id).unwrap().unread_count, 0);

    // Cycle 3: delete canonical UID 200 -> ignored_uid clears -> UID 100 is restored as unseen.
    let mb = imap.mailboxes.get_mut("INBOX").unwrap();
    mb.messages.remove(&200);
    assert!(sync_mailbox_with(&mut imap, &store, &events, "alice", &inbox, true, None).await.unwrap());
    let state3 = store.mailbox(inbox.id).unwrap();
    assert_eq!(store.local_uids(inbox.id).unwrap(), vec![100]);
    assert_eq!(state3.unread_count, 1);
    assert_eq!(state3.remote_unfetched_unread, 0);
    assert!(store.ignored_uids(inbox.id).unwrap().is_empty());
}

#[tokio::test]
async fn e2e_deleted_unseen_message_produces_zero_banner_and_zero_unread() {
    let (store, events, inbox, _) = setup_fake_sync();
    let now = now_millis();
    let mut imap = FakeImap::new();
    let mut mb = FakeMailbox {
        uid_validity: 1,
        uid_next: 2,
        ..Default::default()
    };
    mb.messages.insert(
        1,
        FakeMsg {
            uid: 1,
            message_id: "del@x",
            received_at: now - ONE_DAY_MS,
            flags: mail_model::Flags {
                seen: false,
                deleted: true,
                ..Default::default()
            },
        },
    );
    imap.mailboxes.insert("INBOX".into(), mb);

    assert!(sync_mailbox_with(&mut imap, &store, &events, "alice", &inbox, true, None).await.unwrap());
    let after = store.mailbox(inbox.id).unwrap();
    assert_eq!(after.unread_count, 0);
    assert_eq!(after.remote_unfetched_unread, 0);
    assert!(store.local_uids(inbox.id).unwrap().is_empty());
    assert_eq!(store.ignored_uids(inbox.id).unwrap(), vec![1]);

    // Subsequent forced refresh MUST NOT re-fetch the ignored deleted UID.
    imap.fetched_summary_uids.clear();
    assert!(sync_mailbox_with(&mut imap, &store, &events, "alice", &inbox, true, None).await.unwrap());
    assert!(imap.fetched_summary_uids.is_empty());
}

#[tokio::test]
async fn e2e_cross_folder_same_message_id_keeps_independent_flags() {
    let (store, events, inbox, sent) = setup_fake_sync();
    let now = now_millis();
    let mut imap = FakeImap::new();
    let mut inbox_mb = FakeMailbox {
        uid_validity: 1,
        uid_next: 2,
        ..Default::default()
    };
    inbox_mb.messages.insert(
        1,
        FakeMsg {
            uid: 1,
            message_id: "shared@x",
            received_at: now - ONE_DAY_MS,
            flags: mail_model::Flags::default(), // unseen in INBOX
        },
    );
    let mut sent_mb = FakeMailbox {
        uid_validity: 1,
        uid_next: 10,
        ..Default::default()
    };
    sent_mb.messages.insert(
        9,
        FakeMsg {
            uid: 9,
            message_id: "shared@x",
            received_at: now - ONE_DAY_MS,
            flags: mail_model::Flags {
                seen: true,
                ..Default::default()
            }, // seen in Sent
        },
    );
    imap.mailboxes.insert("INBOX".into(), inbox_mb);
    imap.mailboxes.insert("Sent".into(), sent_mb);

    // Sync Sent first, then INBOX, then Sent again: each keeps its exact own flag.
    assert!(sync_mailbox_with(&mut imap, &store, &events, "alice", &sent, true, None).await.unwrap());
    assert!(sync_mailbox_with(&mut imap, &store, &events, "alice", &inbox, true, None).await.unwrap());
    assert!(sync_mailbox_with(&mut imap, &store, &events, "alice", &sent, true, None).await.unwrap());

    assert_eq!(store.local_unread_count(inbox.id).unwrap(), 1);
    assert_eq!(store.mailbox(inbox.id).unwrap().unread_count, 1);
    assert_eq!(store.mailbox(inbox.id).unwrap().remote_unfetched_unread, 0);
    assert_eq!(store.local_unread_count(sent.id).unwrap(), 0);
    assert_eq!(store.mailbox(sent.id).unwrap().unread_count, 0);
}

#[tokio::test]
async fn e2e_pre_window_zombie_deletion_self_heals_even_when_condstore_unchanged() {
    let (store, events, _, sent) = setup_fake_sync();
    let now = now_millis();
    let mut imap = FakeImap::new();
    imap.condstore = true;
    let mut mb = FakeMailbox {
        uid_validity: 1,
        uid_next: 5,
        highest_modseq: Some(42),
        ..Default::default()
    };
    // Initial sync has 4 messages (2 old, 2 recent).
    for (uid, age_days) in [(1, 60), (2, 50), (3, 2), (4, 1)] {
        mb.messages.insert(
            uid,
            FakeMsg {
                uid,
                message_id: match uid {
                    1 => "m1@x",
                    2 => "m2@x",
                    3 => "m3@x",
                    _ => "m4@x",
                },
                received_at: now - age_days * ONE_DAY_MS,
                flags: mail_model::Flags::default(),
            },
        );
    }
    imap.mailboxes.insert("Sent".into(), mb);
    // Expand sync window to 90 days for initial fetch.
    let mut st = store.mailbox_sync_state(sent.id).unwrap();
    st.sync_since = Some(now - 90 * ONE_DAY_MS);
    store.save_mailbox_sync_state(sent.id, &st).unwrap();
    assert!(sync_mailbox_with(&mut imap, &store, &events, "alice", &sent, true, None).await.unwrap());
    assert_eq!(store.local_uid_count(sent.id).unwrap(), 4);

    // Shrink window back to 30 days and purge oldest UID 1 without bumping modseq or uidnext.
    let mut st = store.mailbox_sync_state(sent.id).unwrap();
    st.sync_since = Some(now - 30 * ONE_DAY_MS);
    store.save_mailbox_sync_state(sent.id, &st).unwrap();
    imap.mailboxes.get_mut("Sent").unwrap().messages.remove(&1);

    // Even with force=false and unchanged modseq, local_count (4) > status.messages (3) self-heals!
    assert!(sync_mailbox_with(&mut imap, &store, &events, "alice", &sent, false, None).await.unwrap());
    assert_eq!(store.local_uid_count(sent.id).unwrap(), 3);
    assert_eq!(store.local_uids(sent.id).unwrap(), vec![2, 3, 4]);
    let after = store.mailbox(sent.id).unwrap();
    assert_eq!(after.total_count, 3);
    assert_eq!(after.unread_count, 3);
}

#[tokio::test]
async fn e2e_search_unseen_failure_surfaces_gap_then_clears_on_recovery() {
    let (store, events, inbox, _) = setup_fake_sync();
    let now = now_millis();
    let mut imap = FakeImap::new();
    imap.fail_search_unseen = true;
    let mut mb = FakeMailbox {
        uid_validity: 1,
        uid_next: 3,
        ..Default::default()
    };
    mb.messages.insert(
        1,
        FakeMsg {
            uid: 1,
            message_id: "old-unseen@x",
            received_at: now - 60 * ONE_DAY_MS,
            flags: mail_model::Flags::default(),
        },
    );
    mb.messages.insert(
        2,
        FakeMsg {
            uid: 2,
            message_id: "recent-seen@x",
            received_at: now - ONE_DAY_MS,
            flags: mail_model::Flags {
                seen: true,
                ..Default::default()
            },
        },
    );
    imap.mailboxes.insert("INBOX".into(), mb);
    // Seed a local seen email inside the 30-day window so initial page expansion does not pull UID 1.
    let mut st = store.mailbox_sync_state(inbox.id).unwrap();
    st.sync_since = Some(now - 30 * ONE_DAY_MS);
    store.save_mailbox_sync_state(inbox.id, &st).unwrap();
    let seed = fetched_message(FetchedSummary {
        uid: 2,
        flags: mail_model::Flags {
            seen: true,
            ..Default::default()
        },
        internal_date: Some(now - ONE_DAY_MS),
        size: 128,
        header: b"Message-ID: <recent-seen@x>\r\nSubject: Recent\r\n\r\n".to_vec(),
        text: Vec::new(),
        preview: Some("recent".into()),
        has_attachment: Some(false),
        has_calendar: None,
    });
    store.insert_messages("alice", inbox.id, &[seed]).unwrap();

    // Cycle 1: SEARCH UNSEEN fails -> banner surfaces 1 unfetched unread explicitly.
    assert!(sync_mailbox_with(&mut imap, &store, &events, "alice", &inbox, true, None).await.unwrap());
    let failed = store.mailbox(inbox.id).unwrap();
    assert_eq!(failed.unread_count, 1);
    assert_eq!(failed.remote_unfetched_unread, 1);

    // Cycle 2: server recovers -> fetches UID 1 -> banner drops to 0.
    imap.fail_search_unseen = false;
    assert!(sync_mailbox_with(&mut imap, &store, &events, "alice", &inbox, true, None).await.unwrap());
    let recovered = store.mailbox(inbox.id).unwrap();
    assert_eq!(recovered.unread_count, 1);
    assert_eq!(recovered.remote_unfetched_unread, 0);
    assert_eq!(store.local_unread_count(inbox.id).unwrap(), 1);
}

#[tokio::test]
async fn e2e_uidvalidity_reset_clears_ignored_uids_and_rebuilds() {
    let (store, events, inbox, _) = setup_fake_sync();
    let now = now_millis();
    let mut imap = FakeImap::new();
    let mut mb = FakeMailbox {
        uid_validity: 10,
        uid_next: 2,
        ..Default::default()
    };
    mb.messages.insert(
        1,
        FakeMsg {
            uid: 1,
            message_id: "m1@x",
            received_at: now - ONE_DAY_MS,
            flags: mail_model::Flags::default(),
        },
    );
    imap.mailboxes.insert("INBOX".into(), mb);
    assert!(sync_mailbox_with(&mut imap, &store, &events, "alice", &inbox, true, None).await.unwrap());
    store.ignore_uids(inbox.id, &[1, 99], "duplicate").unwrap();

    // UIDVALIDITY bumps -> clears ignored_uid and local state, then re-syncs cleanly.
    imap.mailboxes.get_mut("INBOX").unwrap().uid_validity = 20;
    assert!(sync_mailbox_with(&mut imap, &store, &events, "alice", &inbox, true, None).await.unwrap());
    assert!(store.ignored_uids(inbox.id).unwrap().is_empty());
    assert_eq!(store.local_uids(inbox.id).unwrap(), vec![1]);
    assert_eq!(store.mailbox(inbox.id).unwrap().unread_count, 1);
}

#[tokio::test]
async fn e2e_inbox_with_local_mail_defers_raw_unseen_when_synced_at_is_cleared() {
    let (store, events, inbox, _) = setup_fake_sync();
    let now = now_millis();
    let mut imap = FakeImap::new();
    let mut mb = FakeMailbox {
        uid_validity: 1,
        uid_next: 201,
        ..Default::default()
    };
    mb.messages.insert(
        100,
        FakeMsg {
            uid: 100,
            message_id: "dup@x",
            received_at: now - 60 * ONE_DAY_MS,
            flags: mail_model::Flags::default(),
        },
    );
    mb.messages.insert(
        200,
        FakeMsg {
            uid: 200,
            message_id: "dup@x",
            received_at: now - ONE_DAY_MS,
            flags: mail_model::Flags {
                seen: true,
                ..Default::default()
            },
        },
    );
    imap.mailboxes.insert("INBOX".into(), mb);

    // Initial sync resolves duplicate unseen UID 100 -> unread_count = 0.
    assert!(sync_mailbox_with(&mut imap, &store, &events, "alice", &inbox, true, None).await.unwrap());
    assert_eq!(store.mailbox(inbox.id).unwrap().unread_count, 0);

    // Simulate DrainOperations/LoadOlder clearing synced_at and having a pending op:
    // sync MUST NOT clobber unread_count back to raw server status.unseen (1).
    let mut st = store.mailbox_sync_state(inbox.id).unwrap();
    st.synced_at = None;
    store.save_mailbox_sync_state(inbox.id, &st).unwrap();
    store
        .enqueue_operation("alice", "set_keywords", "{}", &[], 0)
        .unwrap();

    assert!(sync_mailbox_with(&mut imap, &store, &events, "alice", &inbox, true, None).await.unwrap());
    assert_eq!(store.mailbox(inbox.id).unwrap().unread_count, 0);
}

#[tokio::test]
async fn e2e_deleting_unrelated_email_does_not_refetch_other_duplicate_uids() {
    let (store, events, inbox, _) = setup_fake_sync();
    let now = now_millis();
    let mut imap = FakeImap::new();
    let mut mb = FakeMailbox {
        uid_validity: 1,
        uid_next: 301,
        ..Default::default()
    };
    mb.messages.insert(
        100,
        FakeMsg {
            uid: 100,
            message_id: "dup@x",
            received_at: now - 60 * ONE_DAY_MS,
            flags: mail_model::Flags::default(),
        },
    );
    mb.messages.insert(
        200,
        FakeMsg {
            uid: 200,
            message_id: "dup@x",
            received_at: now - ONE_DAY_MS,
            flags: mail_model::Flags {
                seen: true,
                ..Default::default()
            },
        },
    );
    mb.messages.insert(
        300,
        FakeMsg {
            uid: 300,
            message_id: "other@x",
            received_at: now - ONE_DAY_MS,
            flags: mail_model::Flags {
                seen: true,
                ..Default::default()
            },
        },
    );
    imap.mailboxes.insert("INBOX".into(), mb);

    assert!(sync_mailbox_with(&mut imap, &store, &events, "alice", &inbox, true, None).await.unwrap());
    assert_eq!(store.ignored_uids(inbox.id).unwrap(), vec![100]);
    assert_eq!(store.mailbox(inbox.id).unwrap().unread_count, 0);

    // Deleting unrelated UID 300 MUST NOT clear or re-fetch duplicate UID 100.
    imap.fetched_summary_uids.clear();
    imap.mailboxes.get_mut("INBOX").unwrap().messages.remove(&300);
    assert!(sync_mailbox_with(&mut imap, &store, &events, "alice", &inbox, true, None).await.unwrap());
    assert_eq!(store.ignored_uids(inbox.id).unwrap(), vec![100]);
    assert!(imap.fetched_summary_uids.is_empty());
    assert_eq!(store.mailbox(inbox.id).unwrap().unread_count, 0);
}

#[tokio::test]
async fn e2e_paged_sync_reuses_scan_without_rescanning_mailbox() {
    let (store, events, inbox, _) = setup_fake_sync();
    let now = now_millis();
    let mut imap = FakeImap::new();
    let mut mb = FakeMailbox {
        uid_validity: 1,
        uid_next: 70,
        ..Default::default()
    };
    for uid in 1..=65u32 {
        let mid: &'static str = Box::leak(format!("m{uid}@x").into_boxed_str());
        mb.messages.insert(
            uid,
            FakeMsg {
                uid,
                message_id: mid,
                received_at: now - ONE_DAY_MS + uid as i64 * 1000,
                flags: mail_model::Flags {
                    seen: uid != 1,
                    ..Default::default()
                },
            },
        );
    }
    imap.mailboxes.insert("INBOX".into(), mb);

    let pending = sync_mailbox_step_with(
        &mut imap,
        &store,
        &events,
        "alice",
        &inbox,
        true,
        Some(FETCH_BATCH_SIZE),
    )
    .await
    .unwrap()
    .expect("65 messages should leave a pending second pass");
    assert_eq!(pending.remaining_uids.len(), 15);
    assert_eq!(imap.status_calls, 1);
    assert_eq!(imap.select_calls, 1);
    assert_eq!(imap.search_since_calls, 1);
    assert_eq!(imap.search_unseen_calls, 1);

    finish_mailbox_sync_with(&mut imap, &store, &events, "alice", &inbox, pending)
        .await
        .unwrap();
    // Pass 2 must NOT re-run status/select/search_since/search_unseen.
    assert_eq!(imap.status_calls, 1);
    assert_eq!(imap.select_calls, 1);
    assert_eq!(imap.search_since_calls, 1);
    assert_eq!(imap.search_unseen_calls, 1);
    assert_eq!(store.local_uid_count(inbox.id).unwrap(), 65);
}

#[test]
fn two_thread_runtime_timer_lag_stays_bounded_under_concurrent_sync_mime_and_attachments() {
    use std::sync::atomic::{AtomicBool, Ordering};

    // Build a realistic large multipart HTML + inline TIFF image email that exercises
    // ammonia HTML sanitization + tiff->png transcoding + base64 embedding in mail_mime::render.
    let mut tiff_buf = std::io::Cursor::new(Vec::new());
    let width = 512u32;
    let height = 512u32;
    let pixels: Vec<u8> = (0..(width * height) as usize)
        .map(|i| ((i * 31) % 256) as u8)
        .collect();
    tiff::encoder::TiffEncoder::new(&mut tiff_buf)
        .unwrap()
        .write_image::<tiff::encoder::colortype::Gray8>(width, height, &pixels)
        .unwrap();
    let tiff_b64 = {
        const TABLE: &[u8; 64] =
            b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
        let bytes = tiff_buf.into_inner();
        let mut out = String::with_capacity(bytes.len().div_ceil(3) * 4);
        for chunk in bytes.chunks(3) {
            let b0 = chunk[0] as u32;
            let b1 = chunk.get(1).copied().unwrap_or(0) as u32;
            let b2 = chunk.get(2).copied().unwrap_or(0) as u32;
            let n = (b0 << 16) | (b1 << 8) | b2;
            out.push(TABLE[((n >> 18) & 63) as usize] as char);
            out.push(TABLE[((n >> 12) & 63) as usize] as char);
            out.push(if chunk.len() > 1 {
                TABLE[((n >> 6) & 63) as usize] as char
            } else {
                '='
            });
            out.push(if chunk.len() > 2 {
                TABLE[(n & 63) as usize] as char
            } else {
                '='
            });
        }
        out
    };
    let large_html_paragraphs: String = (0..120)
        .map(|i| format!("<p>Paragraph {i}: <a href=\"https://example.com/{i}\">link</a> <b>bold</b></p>"))
        .collect();
    let heavy_raw_email: Arc<Vec<u8>> = Arc::new(
        format!(
            "From: sender@example.com\r\nTo: alice@example.com\r\nSubject: Heavy MIME\r\nMIME-Version: 1.0\r\nContent-Type: multipart/related; boundary=\"b\"\r\n\r\n--b\r\nContent-Type: text/html; charset=utf-8\r\n\r\n<html><body><img src=\"cid:img1\"/>{large_html_paragraphs}</body></html>\r\n--b\r\nContent-Type: image/tiff; name=\"scan.tif\"\r\nContent-ID: <img1>\r\nContent-Transfer-Encoding: base64\r\n\r\n{tiff_b64}\r\n--b--\r\n"
        )
        .into_bytes(),
    );
    let attachment_payload: Arc<Vec<u8>> = Arc::new(vec![0xAB; 512 * 1024]);

    let runtime = tokio::runtime::Builder::new_multi_thread()
        .worker_threads(2)
        .max_blocking_threads(16)
        .enable_all()
        .build()
        .unwrap();

    let run_workload = |offload: bool| -> (Duration, Duration) {
        let dir = std::env::temp_dir().join(format!(
            "mail-sync-lag-{}-{}",
            if offload { "offloaded" } else { "baseline" },
            uuid::Uuid::new_v4()
        ));
        std::fs::create_dir_all(&dir).unwrap();
        let heavy_raw = heavy_raw_email.clone();
        let payload = attachment_payload.clone();

        let (p95, max_lag) = runtime.block_on(async {
            let stop = Arc::new(AtomicBool::new(false));
            let stop_probe = stop.clone();
            let probe = tokio::spawn(async move {
                let tick = Duration::from_millis(5);
                let mut interval = tokio::time::interval(tick);
                interval.tick().await;
                let mut lags = Vec::new();
                while !stop_probe.load(Ordering::Relaxed) {
                    let before = Instant::now();
                    interval.tick().await;
                    let elapsed = before.elapsed();
                    lags.push(elapsed.saturating_sub(tick));
                }
                lags
            });

            let mut tasks = Vec::new();
            // 2 parallel sync summary batch inserts (100 messages each)
            for account_idx in 0..2u32 {
                let (store, events, inbox, _) = setup_fake_sync();
                let mut imap = FakeImap::new();
                let mut mb = FakeMailbox {
                    uid_validity: 1,
                    uid_next: 200,
                    ..Default::default()
                };
                let now = now_millis();
                for uid in 1..=100u32 {
                    let mid: &'static str =
                        Box::leak(format!("lag-{account_idx}-{uid}@x").into_boxed_str());
                    mb.messages.insert(
                        uid,
                        FakeMsg {
                            uid,
                            message_id: mid,
                            received_at: now - ONE_DAY_MS + uid as i64 * 1000,
                            flags: mail_model::Flags::default(),
                        },
                    );
                }
                imap.mailboxes.insert("INBOX".into(), mb);
                let uids: Vec<u32> = (1..=100).collect();

                tasks.push(tokio::spawn(async move {
                    if offload {
                        fetch_summary_batches_with(&mut imap, &store, &events, "alice", &inbox, &uids)
                            .await
                            .unwrap();
                    } else {
                        for batch in uids.chunks(FETCH_BATCH_SIZE) {
                            let summaries = imap.fetch_summaries("INBOX", batch).await.unwrap();
                            let messages: Vec<FetchedMessage> =
                                summaries.into_iter().map(fetched_message).collect();
                            store
                                .insert_messages_tracking_duplicates("alice", inbox.id, &messages)
                                .unwrap();
                        }
                    }
                }));
            }

            // 4 heavy MIME renders
            for _ in 0..4 {
                let raw = heavy_raw.clone();
                tasks.push(tokio::spawn(async move {
                    if offload {
                        run_blocking(move || mail_mime::render(&raw)).await.unwrap();
                    } else {
                        let _ = mail_mime::render(&raw).unwrap();
                    }
                }));
            }

            // 4 attachment file writes
            for i in 0..4u32 {
                let dir = dir.clone();
                let bytes = payload.clone();
                tasks.push(tokio::spawn(async move {
                    if offload {
                        run_blocking(move || {
                            crate::write_contained_file(
                                &dir,
                                &format!("att-{i}"),
                                "report.bin",
                                &bytes,
                            )
                        })
                        .await
                        .unwrap();
                    } else {
                        let _ = crate::write_contained_file(
                            &dir,
                            &format!("att-{i}"),
                            "report.bin",
                            &bytes,
                        )
                        .unwrap();
                    }
                }));
            }

            for t in tasks {
                t.await.unwrap();
            }
            // Let probe collect a couple more ticks cleanly.
            tokio::time::sleep(Duration::from_millis(15)).await;
            stop.store(true, Ordering::Relaxed);
            let mut lags = probe.await.unwrap();
            lags.sort();
            let p95 = lags
                .get(((lags.len() as f64 * 0.95).ceil() as usize).saturating_sub(1))
                .copied()
                .unwrap_or_default();
            let max_lag = lags.last().copied().unwrap_or_default();
            (p95, max_lag)
        });

        let _ = std::fs::remove_dir_all(&dir);
        (p95, max_lag)
    };

    let (baseline_p95, baseline_max) = run_workload(false);
    let (offloaded_p95, offloaded_max) = run_workload(true);
    eprintln!(
        "[bench] 2-thread Tokio timer-tick lag: baseline=(p95={baseline_p95:?}, max={baseline_max:?}), offloaded=(p95={offloaded_p95:?}, max={offloaded_max:?})"
    );
    assert!(
        offloaded_max < baseline_max,
        "expected offloaded max timer lag ({offloaded_max:?}) to be lower than baseline ({baseline_max:?})"
    );
}

#[tokio::test]
async fn remote_search_deduplicates_local_uids_caps_batch_and_upserts_into_sqlite() {
    let (store, events, inbox, _) = setup_fake_sync();
    let now = now_millis();

    let mut imap = FakeImap::new();
    let mut mb = FakeMailbox {
        uid_validity: 1,
        uid_next: 20,
        ..Default::default()
    };
    // UIDs 1..=10 exist on server; pre-sync UID 10 locally so remote search skips it
    // and fetches the next newest 3 (UIDs 9, 8, 7) when max_per_mailbox = 3.
    for uid in 1..=10u32 {
        let mid: &'static str = Box::leak(format!("remote-{uid}@example.com").into_boxed_str());
        mb.messages.insert(
            uid,
            FakeMsg {
                uid,
                message_id: mid,
                received_at: now - 90 * ONE_DAY_MS + uid as i64 * 1000,
                flags: mail_model::Flags::default(),
            },
        );
    }
    imap.mailboxes.insert("INBOX".into(), mb);

    // Pre-insert UID 10 locally
    fetch_summary_batches_with(&mut imap, &store, &events, "alice", &inbox, &[10])
        .await
        .unwrap();
    imap.fetched_summary_uids.clear();

    let parsed = ParsedSearchQuery::parse("Test");
    let inserted = search_remote_mailboxes_with(
        &mut imap,
        &store,
        &events,
        "alice",
        &[inbox.clone()],
        &parsed,
        3,
    )
    .await
    .unwrap();

    assert_eq!(inserted, 3);
    assert_eq!(imap.fetched_summary_uids, vec![9, 8, 7]);
    assert_eq!(store.local_uid_count(inbox.id).unwrap(), 4);
    let hits = store.search("Test", 20, &[inbox.id]).unwrap();
    assert_eq!(hits.len(), 4);
}
