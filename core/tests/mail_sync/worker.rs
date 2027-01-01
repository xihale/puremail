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
        body_parts: None,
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
        subject: Some("Hi".into()),
        state: operations::SendState::Queued,
        scheduled_at: None,
        message_id: None,
        follow_up_at: None,
    };
    operations::enqueue(&store, "alice", &op).unwrap();
    let pending = store.waiting_operations("alice", "send").unwrap();
    let op_id = pending[0].id;
    let payload = store.begin_operation(op_id).unwrap().unwrap();
    let mut operation: Operation = serde_json::from_str(&payload).unwrap();
    let raw_bytes = operations::load_raw(&store, op_id, "").unwrap();

    let smtp_calls = AtomicUsize::new(0);
    let append_calls = AtomicUsize::new(0);
    let first = execute_send_with(
        &store,
        op_id,
        &mut operation,
        &raw_bytes,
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
        &raw_bytes,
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
        subject: Some("Hi".into()),
        state: operations::SendState::Sending,
        scheduled_at: None,
        message_id: None,
        follow_up_at: None,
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
    assert_eq!(
        reconciled_sync_counts(true, 7929, 2, 2012, 0, Some(0)),
        (0, 0)
    );
    // INBOX genuine unread fetched locally: badge=2, banner=0.
    assert_eq!(reconciled_sync_counts(true, 50, 2, 50, 2, Some(0)), (2, 0));
    // INBOX large backlog: 50 fetched, 70 still unfetched on server.
    assert_eq!(
        reconciled_sync_counts(true, 500, 120, 100, 50, Some(70)),
        (120, 70)
    );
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
    custom_headers: HashMap<u32, Vec<u8>>,
    modseqs: BTreeMap<u32, u64>,
    override_unseen: Option<u32>,
}

struct FakeImap {
    condstore: bool,
    fail_search_unseen: bool,
    mailboxes: BTreeMap<String, FakeMailbox>,
    fetched_summary_uids: Vec<u32>,
    fetch_flags_calls: Vec<(String, Option<u64>)>,
    yield_urgent_calls: usize,
    flag_yield_trace: Vec<&'static str>,
    older_uid_checked_at: HashMap<i64, i64>,
    searched_mailboxes: Vec<String>,
    search_since_calls: usize,
    search_all_calls: usize,
    last_search_since: Option<i64>,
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
            fetch_flags_calls: Vec::new(),
            yield_urgent_calls: 0,
            flag_yield_trace: Vec::new(),
            older_uid_checked_at: HashMap::new(),
            searched_mailboxes: Vec::new(),
            search_since_calls: 0,
            search_all_calls: 0,
            last_search_since: None,
            search_unseen_calls: 0,
            status_calls: 0,
            select_calls: 0,
        }
    }

    fn status_of(&self, name: &str) -> MailboxStatus {
        let mb = &self.mailboxes[name];
        let unseen = mb
            .override_unseen
            .unwrap_or_else(|| mb.messages.values().filter(|m| !m.flags.seen).count() as u32);
        MailboxStatus {
            messages: mb.messages.len() as u32,
            unseen,
            uid_validity: Some(mb.uid_validity),
            uid_next: Some(mb.uid_next),
            highest_modseq: mb.highest_modseq,
            supports_pinned_keyword: true,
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
    fn known_condstore(&self) -> Option<bool> {
        Some(self.condstore)
    }

    async fn status(&mut self, remote_name: &str) -> Result<(MailboxStatus, bool)> {
        self.status_calls += 1;
        Ok((self.status_of(remote_name), self.condstore))
    }

    async fn select(&mut self, remote_name: &str) -> Result<(MailboxStatus, bool)> {
        self.select_calls += 1;
        Ok((self.status_of(remote_name), self.condstore))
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
        self.last_search_since = Some(since_millis);
        let mb = &self.mailboxes[remote_name];
        Ok(mb
            .messages
            .values()
            .filter(|m| m.received_at >= since_millis)
            .map(|m| m.uid)
            .collect())
    }

    async fn search_all(&mut self, remote_name: &str) -> Result<Vec<u32>> {
        self.search_all_calls += 1;
        let mb = &self.mailboxes[remote_name];
        Ok(mb.messages.values().map(|m| m.uid).collect())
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
        self.searched_mailboxes.push(remote_name.to_owned());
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
                header: mb.custom_headers.get(&m.uid).cloned().unwrap_or_else(|| {
                    format!(
                        "Message-ID: <{}>\r\nSubject: Test {}\r\n\r\n",
                        m.message_id, m.uid
                    )
                    .into_bytes()
                }),
                text: Vec::new(),
                preview: Some("preview".into()),
                has_attachment: Some(false),
                has_calendar: None,
                body_parts: None,
            })
            .collect())
    }

    async fn fetch_flags(
        &mut self,
        remote_name: &str,
        set: &str,
        changed_since: Option<u64>,
    ) -> Result<Vec<FlagUpdate>> {
        self.fetch_flags_calls.push((set.to_owned(), changed_since));
        self.flag_yield_trace.push("fetch_flags");
        let mb = &self.mailboxes[remote_name];
        let wanted = parse_uid_set(set);
        Ok(mb
            .messages
            .values()
            .filter(|m| set == "1:*" || wanted.contains(&m.uid))
            .filter(|m| match changed_since {
                Some(since) if !mb.modseqs.is_empty() => {
                    mb.modseqs.get(&m.uid).is_some_and(|&ms| ms > since)
                }
                _ => true,
            })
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

    async fn yield_urgent(&mut self) {
        self.yield_urgent_calls += 1;
        self.flag_yield_trace.push("yield_urgent");
    }

    fn older_uid_checked_at(&self, mailbox_id: i64) -> Option<i64> {
        self.older_uid_checked_at.get(&mailbox_id).copied()
    }

    fn record_older_uid_checked(&mut self, mailbox_id: i64, at: i64) {
        self.older_uid_checked_at.insert(mailbox_id, at);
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
    let inbox = store
        .mailbox_by_role("alice", MailboxRole::Inbox)
        .unwrap()
        .unwrap();
    let sent = store
        .mailbox_by_role("alice", MailboxRole::Sent)
        .unwrap()
        .unwrap();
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
    assert!(
        sync_mailbox_with(&mut imap, &store, &events, "alice", &inbox, true, None)
            .await
            .unwrap()
    );
    let state1 = store.mailbox(inbox.id).unwrap();
    assert_eq!(state1.unread_count, 0);
    assert_eq!(state1.remote_unfetched_unread, 0);
    assert_eq!(store.local_uids(inbox.id).unwrap(), vec![200]);
    assert_eq!(store.ignored_uids(inbox.id).unwrap(), vec![100]);

    // Cycle 2 (forced refresh): MUST NOT re-fetch ignored older UID 100.
    imap.fetched_summary_uids.clear();
    assert!(
        sync_mailbox_with(&mut imap, &store, &events, "alice", &inbox, true, None)
            .await
            .unwrap()
    );
    assert!(imap.fetched_summary_uids.is_empty());
    assert_eq!(store.mailbox(inbox.id).unwrap().unread_count, 0);

    // Cycle 3: delete canonical UID 200 -> ignored_uid clears -> UID 100 is restored as unseen.
    let mb = imap.mailboxes.get_mut("INBOX").unwrap();
    mb.messages.remove(&200);
    assert!(
        sync_mailbox_with(&mut imap, &store, &events, "alice", &inbox, true, None)
            .await
            .unwrap()
    );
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

    assert!(
        sync_mailbox_with(&mut imap, &store, &events, "alice", &inbox, true, None)
            .await
            .unwrap()
    );
    let after = store.mailbox(inbox.id).unwrap();
    assert_eq!(after.unread_count, 0);
    assert_eq!(after.remote_unfetched_unread, 0);
    assert!(store.local_uids(inbox.id).unwrap().is_empty());
    assert_eq!(store.ignored_uids(inbox.id).unwrap(), vec![1]);

    // Subsequent forced refresh MUST NOT re-fetch the ignored deleted UID.
    imap.fetched_summary_uids.clear();
    assert!(
        sync_mailbox_with(&mut imap, &store, &events, "alice", &inbox, true, None)
            .await
            .unwrap()
    );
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
    assert!(
        sync_mailbox_with(&mut imap, &store, &events, "alice", &sent, true, None)
            .await
            .unwrap()
    );
    assert!(
        sync_mailbox_with(&mut imap, &store, &events, "alice", &inbox, true, None)
            .await
            .unwrap()
    );
    assert!(
        sync_mailbox_with(&mut imap, &store, &events, "alice", &sent, true, None)
            .await
            .unwrap()
    );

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
    assert!(
        sync_mailbox_with(&mut imap, &store, &events, "alice", &sent, true, None)
            .await
            .unwrap()
    );
    assert_eq!(store.local_uid_count(sent.id).unwrap(), 4);

    // Shrink window back to 30 days and purge oldest UID 1 without bumping modseq or uidnext.
    let mut st = store.mailbox_sync_state(sent.id).unwrap();
    st.sync_since = Some(now - 30 * ONE_DAY_MS);
    store.save_mailbox_sync_state(sent.id, &st).unwrap();
    imap.mailboxes.get_mut("Sent").unwrap().messages.remove(&1);

    // Even with force=false and unchanged modseq, local_count (4) > status.messages (3) self-heals!
    assert!(
        sync_mailbox_with(&mut imap, &store, &events, "alice", &sent, false, None)
            .await
            .unwrap()
    );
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
        body_parts: None,
    });
    store.insert_messages("alice", inbox.id, &[seed]).unwrap();

    // Cycle 1: SEARCH UNSEEN fails -> banner surfaces 1 unfetched unread explicitly.
    assert!(
        sync_mailbox_with(&mut imap, &store, &events, "alice", &inbox, true, None)
            .await
            .unwrap()
    );
    let failed = store.mailbox(inbox.id).unwrap();
    assert_eq!(failed.unread_count, 1);
    assert_eq!(failed.remote_unfetched_unread, 1);

    // Cycle 2: server recovers -> fetches UID 1 -> banner drops to 0.
    imap.fail_search_unseen = false;
    assert!(
        sync_mailbox_with(&mut imap, &store, &events, "alice", &inbox, true, None)
            .await
            .unwrap()
    );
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
    assert!(
        sync_mailbox_with(&mut imap, &store, &events, "alice", &inbox, true, None)
            .await
            .unwrap()
    );
    store.ignore_uids(inbox.id, &[1, 99], "duplicate").unwrap();

    // UIDVALIDITY bumps -> clears ignored_uid and local state, then re-syncs cleanly.
    imap.mailboxes.get_mut("INBOX").unwrap().uid_validity = 20;
    assert!(
        sync_mailbox_with(&mut imap, &store, &events, "alice", &inbox, true, None)
            .await
            .unwrap()
    );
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
    assert!(
        sync_mailbox_with(&mut imap, &store, &events, "alice", &inbox, true, None)
            .await
            .unwrap()
    );
    assert_eq!(store.mailbox(inbox.id).unwrap().unread_count, 0);

    // Simulate DrainOperations/LoadOlder clearing synced_at and having a pending op:
    // sync MUST NOT clobber unread_count back to raw server status.unseen (1).
    let mut st = store.mailbox_sync_state(inbox.id).unwrap();
    st.synced_at = None;
    store.save_mailbox_sync_state(inbox.id, &st).unwrap();
    store
        .enqueue_operation("alice", "set_keywords", "{}", &[], 0)
        .unwrap();

    assert!(
        sync_mailbox_with(&mut imap, &store, &events, "alice", &inbox, true, None)
            .await
            .unwrap()
    );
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

    assert!(
        sync_mailbox_with(&mut imap, &store, &events, "alice", &inbox, true, None)
            .await
            .unwrap()
    );
    assert_eq!(store.ignored_uids(inbox.id).unwrap(), vec![100]);
    assert_eq!(store.mailbox(inbox.id).unwrap().unread_count, 0);

    // Deleting unrelated UID 300 MUST NOT clear or re-fetch duplicate UID 100.
    imap.fetched_summary_uids.clear();
    imap.mailboxes
        .get_mut("INBOX")
        .unwrap()
        .messages
        .remove(&300);
    assert!(
        sync_mailbox_with(&mut imap, &store, &events, "alice", &inbox, true, None)
            .await
            .unwrap()
    );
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
    assert_eq!(imap.status_calls, 0);
    assert_eq!(imap.select_calls, 1);
    assert_eq!(imap.search_since_calls, 1);
    assert_eq!(imap.search_unseen_calls, 1);

    finish_mailbox_sync_with(&mut imap, &store, &events, "alice", &inbox, pending)
        .await
        .unwrap();
    // Pass 2 must NOT re-run status/select/search_since/search_unseen.
    assert_eq!(imap.status_calls, 0);
    assert_eq!(imap.select_calls, 1);
    assert_eq!(imap.search_since_calls, 1);
    assert_eq!(imap.search_unseen_calls, 1);
    assert_eq!(store.local_uid_count(inbox.id).unwrap(), 65);
}

#[test]
fn two_thread_runtime_timer_lag_stays_bounded_under_concurrent_sync_mime_and_attachments() {
    use std::sync::atomic::{AtomicBool, Ordering};

    // Build a realistic large multipart HTML + inline image email that exercises
    // ammonia HTML sanitization + base64 MIME decoding in mail_mime::render.
    let width = 512u32;
    let height = 512u32;
    let pixels: Vec<u8> = (0..(width * height) as usize)
        .map(|i| ((i * 31) % 256) as u8)
        .collect();
    let tiff_bytes = {
        let mut out = Vec::with_capacity(8 + pixels.len());
        out.extend_from_slice(b"II*\0\x08\0\0\0");
        out.extend_from_slice(&pixels);
        out
    };
    let tiff_b64 = {
        const TABLE: &[u8; 64] =
            b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
        let bytes = tiff_bytes;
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
        .map(|i| {
            format!(
                "<p>Paragraph {i}: <a href=\"https://example.com/{i}\">link</a> <b>bold</b></p>"
            )
        })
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
                        fetch_summary_batches_with(
                            &mut imap, &store, &events, "alice", &inbox, &uids,
                        )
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
        std::slice::from_ref(&inbox),
        &parsed,
        3,
        || false,
    )
    .await
    .unwrap();

    assert_eq!(inserted, 3);
    assert_eq!(imap.fetched_summary_uids, vec![9, 8, 7]);
    assert_eq!(store.local_uid_count(inbox.id).unwrap(), 4);
    let hits = store.search("Test", 20, &[inbox.id]).unwrap();
    assert_eq!(hits.len(), 4);
}

#[derive(Debug, Default)]
struct MockImapStats {
    commands: Vec<String>,
    bytes_sent: usize,
    bodystructure_fetches: usize,
    section_fetches: usize,
    section_bytes: usize,
    raw_fetches: usize,
    raw_bytes: usize,
}

#[derive(Clone)]
struct MockImapMessage {
    raw: Vec<u8>,
    bodystructure_reply: String,
    sections: std::collections::HashMap<String, Vec<u8>>,
}

struct MockImapAttachmentClient {
    messages: Arc<std::collections::HashMap<u32, MockImapMessage>>,
    stats: Arc<tokio::sync::Mutex<MockImapStats>>,
    session: Option<proto_imap::StreamImapSession<tokio::io::DuplexStream>>,
    servers: Vec<tokio::task::JoinHandle<()>>,
    bodystructure_cache: VecDeque<((String, u32), Vec<BodyPart>)>,
}

impl MockImapAttachmentClient {
    async fn ensure_session(
        &mut self,
    ) -> &mut proto_imap::StreamImapSession<tokio::io::DuplexStream> {
        let needs_new = self
            .session
            .as_ref()
            .is_none_or(proto_imap::StreamImapSession::is_poisoned);
        if needs_new {
            self.session = None;
            let (session, handle) =
                spawn_mock_imap_connection(self.messages.clone(), self.stats.clone()).await;
            self.session = Some(session);
            self.servers.push(handle);
        }
        self.session.as_mut().unwrap()
    }

    async fn finish(mut self) -> MockImapStats {
        self.session = None;
        for handle in self.servers {
            handle.await.unwrap();
        }
        let mut guard = self.stats.lock().await;
        std::mem::take(&mut *guard)
    }
}

impl AttachmentFetchClient for MockImapAttachmentClient {
    async fn fetch_body_structure(
        &mut self,
        remote_name: &str,
        uid: u32,
    ) -> Result<Option<Vec<BodyPart>>> {
        if let Some(position) = self
            .bodystructure_cache
            .iter()
            .position(|((mailbox, cached_uid), _)| mailbox == remote_name && *cached_uid == uid)
            && let Some((key, parts)) = self.bodystructure_cache.remove(position)
        {
            let cloned = parts.clone();
            self.bodystructure_cache.push_back((key, parts));
            return Ok(Some(cloned));
        }
        let fetched = self
            .ensure_session()
            .await
            .fetch_body_structure(uid)
            .await?;
        if let Some(parts) = fetched {
            self.bodystructure_cache
                .push_back(((remote_name.to_owned(), uid), parts.clone()));
            return Ok(Some(parts));
        }
        Ok(None)
    }

    async fn fetch_section(
        &mut self,
        _remote_name: &str,
        uid: u32,
        section: &str,
    ) -> Result<Vec<u8>> {
        self.ensure_session()
            .await
            .fetch_section(uid, section)
            .await
    }

    async fn fetch_sections(
        &mut self,
        _remote_name: &str,
        uid: u32,
        sections: &[&str],
    ) -> Result<HashMap<String, Result<Vec<u8>>>> {
        self.ensure_session()
            .await
            .fetch_sections(uid, sections)
            .await
    }

    async fn fetch_raw(&mut self, _remote_name: &str, uid: u32) -> Result<Vec<u8>> {
        self.ensure_session().await.fetch_raw(uid).await
    }
}

impl BodyFetchClient for MockImapAttachmentClient {
    async fn fetch_body_structure_with_timeout(
        &mut self,
        remote_name: &str,
        uid: u32,
        timeout: Duration,
    ) -> Result<Option<Vec<BodyPart>>> {
        if let Some(position) = self
            .bodystructure_cache
            .iter()
            .position(|((mailbox, cached_uid), _)| mailbox == remote_name && *cached_uid == uid)
            && let Some((key, parts)) = self.bodystructure_cache.remove(position)
        {
            let cloned = parts.clone();
            self.bodystructure_cache.push_back((key, parts));
            return Ok(Some(cloned));
        }
        let fetched = self
            .ensure_session()
            .await
            .fetch_body_structure_with_timeout(uid, timeout)
            .await?;
        if let Some(parts) = fetched {
            self.bodystructure_cache
                .push_back(((remote_name.to_owned(), uid), parts.clone()));
            return Ok(Some(parts));
        }
        Ok(None)
    }

    async fn fetch_sections_with_timeout(
        &mut self,
        _remote_name: &str,
        uid: u32,
        sections: &[&str],
        timeout: Duration,
    ) -> Result<HashMap<String, Result<Vec<u8>>>> {
        self.ensure_session()
            .await
            .fetch_sections_with_timeout(uid, sections, timeout)
            .await
    }

    async fn fetch_raw_with_timeout(
        &mut self,
        _remote_name: &str,
        uid: u32,
        timeout: Duration,
    ) -> Result<Vec<u8>> {
        self.ensure_session()
            .await
            .fetch_raw_with_timeout(uid, timeout)
            .await
    }
}

async fn spawn_mock_imap_connection(
    messages: Arc<std::collections::HashMap<u32, MockImapMessage>>,
    stats: Arc<tokio::sync::Mutex<MockImapStats>>,
) -> (
    proto_imap::StreamImapSession<tokio::io::DuplexStream>,
    tokio::task::JoinHandle<()>,
) {
    use tokio::io::{AsyncBufReadExt, AsyncWriteExt, BufReader};

    let (client_stream, server_stream) = tokio::io::duplex(512 * 1024);
    let handle = tokio::spawn(async move {
        let (read_half, mut write_half) = tokio::io::split(server_stream);
        let mut reader = BufReader::new(read_half);

        async fn send(
            write_half: &mut tokio::io::WriteHalf<tokio::io::DuplexStream>,
            stats: &Arc<tokio::sync::Mutex<MockImapStats>>,
            bytes: &[u8],
        ) {
            if write_half.write_all(bytes).await.is_ok() {
                stats.lock().await.bytes_sent += bytes.len();
            }
        }

        let _ = write_half.write_all(b"* OK mock ready\r\n").await;
        let mut line = String::new();
        while reader.read_line(&mut line).await.unwrap_or(0) > 0 {
            let trimmed = line.trim().to_owned();
            let mut tokens = trimmed.split_whitespace();
            let tag = tokens.next().unwrap_or("A0").to_owned();
            let cmd = tokens.next().unwrap_or("").to_ascii_uppercase();
            stats.lock().await.commands.push(trimmed.clone());

            if cmd == "LOGIN" {
                let _ = write_half
                    .write_all(format!("{tag} OK LOGIN completed\r\n").as_bytes())
                    .await;
            } else if cmd == "UID" {
                let sub = tokens.next().unwrap_or("").to_ascii_uppercase();
                if sub == "FETCH" {
                    let uid: u32 = tokens.next().unwrap_or("0").parse().unwrap_or(0);
                    let rest = trimmed.to_ascii_uppercase();
                    if let Some(msg) = messages.get(&uid) {
                        if rest.contains("BODYSTRUCTURE") {
                            stats.lock().await.bodystructure_fetches += 1;
                            let resp = if msg.bodystructure_reply.is_empty() {
                                format!("* 1 FETCH (UID {uid})\r\n{tag} OK FETCH completed\r\n")
                            } else {
                                format!(
                                    "* 1 FETCH (UID {uid} BODYSTRUCTURE {})\r\n{tag} OK FETCH completed\r\n",
                                    msg.bodystructure_reply
                                )
                            };
                            send(&mut write_half, &stats, resp.as_bytes()).await;
                        } else if rest.contains("BODY.PEEK[]") {
                            {
                                let mut guard = stats.lock().await;
                                guard.raw_fetches += 1;
                                guard.raw_bytes += msg.raw.len();
                            }
                            let head =
                                format!("* 1 FETCH (UID {uid} BODY[]<0> {{{}}}\r\n", msg.raw.len());
                            let tail = format!(")\r\n{tag} OK FETCH completed\r\n");
                            send(&mut write_half, &stats, head.as_bytes()).await;
                            send(&mut write_half, &stats, &msg.raw).await;
                            send(&mut write_half, &stats, tail.as_bytes()).await;
                        } else if rest.contains("BODY.PEEK[") {
                            let mut requested_sections = Vec::new();
                            let mut search_offset = 0;
                            while let Some(pos) = rest[search_offset..].find("BODY.PEEK[") {
                                let abs_start = search_offset + pos + "BODY.PEEK[".len();
                                let after = &trimmed[abs_start..];
                                if let Some(end) = after.find(']') {
                                    requested_sections.push(&after[..end]);
                                    search_offset = abs_start + end + 1;
                                } else {
                                    break;
                                }
                            }
                            stats.lock().await.section_fetches += 1;
                            let found: Vec<(&str, &Vec<u8>)> = requested_sections
                                .into_iter()
                                .filter_map(|section| {
                                    msg.sections.get(section).map(|data| (section, data))
                                })
                                .collect();
                            if !found.is_empty() {
                                let head = format!("* 1 FETCH (UID {uid}");
                                send(&mut write_half, &stats, head.as_bytes()).await;
                                for (section, data) in found {
                                    stats.lock().await.section_bytes += data.len();
                                    let part_head =
                                        format!(" BODY[{section}]<0> {{{}}}\r\n", data.len());
                                    send(&mut write_half, &stats, part_head.as_bytes()).await;
                                    send(&mut write_half, &stats, data).await;
                                }
                                let tail = format!(")\r\n{tag} OK FETCH completed\r\n");
                                send(&mut write_half, &stats, tail.as_bytes()).await;
                            } else {
                                let resp = format!("{tag} NO section not found\r\n");
                                send(&mut write_half, &stats, resp.as_bytes()).await;
                            }
                        } else {
                            let resp = format!("{tag} BAD unsupported fetch\r\n");
                            send(&mut write_half, &stats, resp.as_bytes()).await;
                        }
                    } else {
                        let resp = format!("{tag} NO uid not found\r\n");
                        send(&mut write_half, &stats, resp.as_bytes()).await;
                    }
                } else {
                    let resp = format!("{tag} OK done\r\n");
                    send(&mut write_half, &stats, resp.as_bytes()).await;
                }
            } else {
                let resp = format!("{tag} OK done\r\n");
                send(&mut write_half, &stats, resp.as_bytes()).await;
            }
            line.clear();
        }
    });

    let session = proto_imap::StreamImapSession::login(client_stream, "alice", "secret")
        .await
        .unwrap();
    (session, handle)
}

async fn spawn_mock_imap_server(
    messages: std::collections::HashMap<u32, MockImapMessage>,
) -> MockImapAttachmentClient {
    let mut client = MockImapAttachmentClient {
        messages: Arc::new(messages),
        stats: Arc::new(tokio::sync::Mutex::new(MockImapStats::default())),
        session: None,
        servers: Vec::new(),
        bodystructure_cache: VecDeque::new(),
    };
    client.ensure_session().await;
    client
}

fn seed_email_for_attachment_test(
    store: &Store,
    inbox: &Mailbox,
    uid: u32,
    raw: &[u8],
    cache_body: bool,
) -> i64 {
    let header_end = raw
        .windows(4)
        .position(|w| w == b"\r\n\r\n")
        .map_or(raw.len(), |pos| pos + 4);
    let seed = fetched_message(FetchedSummary {
        uid,
        flags: mail_model::Flags::default(),
        internal_date: Some(now_millis()),
        size: raw.len() as u32,
        header: raw[..header_end].to_vec(),
        text: Vec::new(),
        preview: None,
        has_attachment: Some(true),
        has_calendar: None,
        body_parts: None,
    });
    store.insert_messages("alice", inbox.id, &[seed]).unwrap();
    let email_id = store
        .take_new_mail("alice")
        .unwrap()
        .into_iter()
        .last()
        .unwrap()
        .email
        .id;
    if cache_body {
        let body = mail_mime::render(raw).unwrap();
        store.save_body(email_id, &body).unwrap();
    }
    email_id
}

fn temp_attachment_dir(label: &str) -> PathBuf {
    let dir = std::env::temp_dir().join(format!(
        "puremail-att-{label}-{}-{}",
        std::process::id(),
        uuid::Uuid::new_v4()
    ));
    std::fs::create_dir_all(&dir).unwrap();
    dir
}

#[tokio::test]
async fn save_attachment_fetches_individual_mime_sections_and_matches_mail_mime_byte_for_byte() {
    let (store, _events, inbox, _) = setup_fake_sync();

    let cid_png_b64 = b"iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+X2ioAAAAASUVORK5CYII=";
    let sig_b64 = b"LS0tLS1CRUdJTiBQR1AgU0lHTkFUVVJFLS0tLS0K";
    let pdf_b64 =
        b"JVBERi0xLjQKJcOkw7zDtsOf\r\nMSAwIG9iago8PD4+CmVuZG9iagp0cmFpbGVyCjw8Pj4KJSVFT0YK";
    let csv_qp = b"item,note\r\n1,caf=C3=A9=\r\n=20=3D=20ok\r\n";
    let txt_8bit = "Plain 8-bit attachment with résumé\r\nSecond line\r\n".as_bytes();
    let nested_eml = b"From: bob@example.com\r\nTo: alice@example.com\r\nSubject: Fwd: Quarterly\r\nMIME-Version: 1.0\r\nContent-Type: text/plain; charset=UTF-8\r\n\r\nAttached email body.\r\n";

    let mut raw = Vec::new();
    raw.extend_from_slice(
        b"From: sender@example.com\r\nTo: alice@example.com\r\nSubject: Complex multipart\r\nMIME-Version: 1.0\r\n\
Content-Type: multipart/mixed; boundary=\"mix\"\r\n\r\n\
--mix\r\nContent-Type: multipart/alternative; boundary=\"alt\"\r\n\r\n\
--alt\r\nContent-Type: text/plain; charset=UTF-8\r\n\r\nHello plain\r\n\
--alt\r\nContent-Type: multipart/related; boundary=\"rel\"\r\n\r\n\
--rel\r\nContent-Type: text/html; charset=UTF-8\r\n\r\n<p>Hello <img src=\"cid:logo@example.com\"></p>\r\n\
--rel\r\nContent-Type: image/png; name=\"logo.png\"\r\nContent-Disposition: inline; filename=\"logo.png\"\r\nContent-ID: <logo@example.com>\r\nContent-Transfer-Encoding: base64\r\n\r\n",
    );
    raw.extend_from_slice(cid_png_b64);
    raw.extend_from_slice(b"\r\n--rel--\r\n--alt--\r\n");
    raw.extend_from_slice(
        b"--mix\r\nContent-Type: application/pgp-signature; name=\"signature.asc\"\r\nContent-Disposition: attachment; filename=\"signature.asc\"\r\nContent-Transfer-Encoding: base64\r\n\r\n",
    );
    raw.extend_from_slice(sig_b64);
    raw.extend_from_slice(
        b"\r\n--mix\r\nContent-Type: application/pdf; name=\"report.pdf\"\r\nContent-Disposition: attachment; filename=\"report.pdf\"\r\nContent-Transfer-Encoding: base64\r\n\r\n",
    );
    raw.extend_from_slice(pdf_b64);
    raw.extend_from_slice(
        b"\r\n--mix\r\nContent-Type: text/csv; name=\"data.csv\"\r\nContent-Disposition: attachment; filename=\"data.csv\"\r\nContent-Transfer-Encoding: quoted-printable\r\n\r\n",
    );
    raw.extend_from_slice(csv_qp);
    raw.extend_from_slice(
        b"\r\n--mix\r\nContent-Type: text/plain; name=\"notes.txt\"\r\nContent-Disposition: attachment; filename=\"notes.txt\"\r\nContent-Transfer-Encoding: 8bit\r\n\r\n",
    );
    raw.extend_from_slice(txt_8bit);
    raw.extend_from_slice(
        b"\r\n--mix\r\nContent-Type: message/rfc822\r\nContent-Disposition: attachment\r\n\r\n",
    );
    raw.extend_from_slice(nested_eml);
    raw.extend_from_slice(b"\r\n--mix--\r\n");

    let bodystructure = format!(
        concat!(
            "(",
            "(",
            "(\"TEXT\" \"PLAIN\" (\"CHARSET\" \"UTF-8\") NIL NIL \"7BIT\" 11 1 NIL NIL NIL NIL)",
            "(",
            "(\"TEXT\" \"HTML\" (\"CHARSET\" \"UTF-8\") NIL NIL \"7BIT\" 47 1 NIL NIL NIL NIL)",
            "(\"IMAGE\" \"PNG\" (\"NAME\" \"logo.png\") \"<logo@example.com>\" NIL \"BASE64\" {} NIL (\"INLINE\" (\"FILENAME\" \"logo.png\")) NIL NIL)",
            " \"RELATED\" (\"BOUNDARY\" \"rel\") NIL NIL NIL",
            ")",
            " \"ALTERNATIVE\" (\"BOUNDARY\" \"alt\") NIL NIL NIL",
            ")",
            "(\"APPLICATION\" \"PGP-SIGNATURE\" (\"NAME\" \"signature.asc\") NIL NIL \"BASE64\" {} NIL (\"ATTACHMENT\" (\"FILENAME\" \"signature.asc\")) NIL NIL)",
            "(\"APPLICATION\" \"PDF\" (\"NAME\" \"report.pdf\") NIL NIL \"BASE64\" {} NIL (\"ATTACHMENT\" (\"FILENAME\" \"report.pdf\")) NIL NIL)",
            "(\"TEXT\" \"CSV\" (\"NAME\" \"data.csv\") NIL NIL \"QUOTED-PRINTABLE\" {} 3 NIL (\"ATTACHMENT\" (\"FILENAME\" \"data.csv\")) NIL NIL)",
            "(\"TEXT\" \"PLAIN\" (\"NAME\" \"notes.txt\") NIL NIL \"8BIT\" {} 2 NIL (\"ATTACHMENT\" (\"FILENAME\" \"notes.txt\")) NIL NIL)",
            "(\"MESSAGE\" \"RFC822\" NIL NIL NIL \"7BIT\" {} (\"Mon, 1 Jan 2026 00:00:00 +0000\" \"Fwd: Quarterly\" NIL NIL NIL NIL NIL NIL NIL NIL) (\"TEXT\" \"PLAIN\" (\"CHARSET\" \"UTF-8\") NIL NIL \"7BIT\" 20 1 NIL NIL NIL NIL) 6 NIL (\"ATTACHMENT\" NIL) NIL NIL)",
            " \"MIXED\" (\"BOUNDARY\" \"mix\") NIL NIL NIL",
            ")"
        ),
        cid_png_b64.len(),
        sig_b64.len(),
        pdf_b64.len(),
        csv_qp.len(),
        txt_8bit.len(),
        nested_eml.len(),
    );

    let mut sections = std::collections::HashMap::new();
    sections.insert("1.2.2".into(), cid_png_b64.to_vec());
    sections.insert("2".into(), sig_b64.to_vec());
    sections.insert("3".into(), pdf_b64.to_vec());
    sections.insert("4".into(), csv_qp.to_vec());
    sections.insert("5".into(), txt_8bit.to_vec());
    sections.insert("6".into(), nested_eml.to_vec());

    let uid = 101;
    let email_id = seed_email_for_attachment_test(&store, &inbox, uid, &raw, true);
    let body = store.body(email_id).unwrap().unwrap();
    let user_indices: Vec<u32> = body.attachments.iter().map(|a| a.index).collect();
    assert_eq!(user_indices, vec![2, 3, 4, 5]);

    let mut messages = std::collections::HashMap::new();
    messages.insert(
        uid,
        MockImapMessage {
            raw: raw.clone(),
            bodystructure_reply: bodystructure,
            sections,
        },
    );
    let mut client = spawn_mock_imap_server(messages).await;
    let dir = temp_attachment_dir("parity");

    for &idx in &user_indices {
        let saved_path = save_attachment_with(&mut client, &store, email_id, idx, &dir)
            .await
            .unwrap();
        let (expected_name, expected_bytes) = mail_mime::attachment(&raw, idx).unwrap();
        assert_eq!(
            std::path::Path::new(&saved_path)
                .file_name()
                .unwrap()
                .to_string_lossy(),
            crate::safe_file_name(&expected_name)
        );
        assert_eq!(std::fs::read(&saved_path).unwrap(), expected_bytes);
    }

    // Repeat open must hit the disk cache with zero additional IMAP commands.
    let cached_path = save_attachment_with(&mut client, &store, email_id, 2, &dir)
        .await
        .unwrap();
    assert!(std::path::Path::new(&cached_path).exists());

    let stats = client.finish().await;
    assert_eq!(
        stats.raw_fetches, 0,
        "regression: save_attachment must NOT issue BODY.PEEK[] for standard multipart attachments; commands={:?}",
        stats.commands
    );
    assert_eq!(stats.bodystructure_fetches, 1);
    assert_eq!(stats.section_fetches, 4);
    for expected_section in [
        "BODY.PEEK[3]",
        "BODY.PEEK[4]",
        "BODY.PEEK[5]",
        "BODY.PEEK[6]",
    ] {
        assert!(
            stats.commands.iter().any(|c| c.contains(expected_section)),
            "expected {expected_section} in {:?}",
            stats.commands
        );
    }
    let _ = std::fs::remove_dir_all(&dir);
}

#[tokio::test]
async fn save_attachment_falls_back_to_fetch_raw_for_tnef_and_malformed_bodystructure() {
    let (store, _events, inbox, _) = setup_fake_sync();

    // Fixture 1: TNEF (winmail.dat) part inside multipart/mixed
    let tnef_raw = b"From: outlook@example.com\r\nTo: alice@example.com\r\nSubject: TNEF\r\nMIME-Version: 1.0\r\n\
Content-Type: multipart/mixed; boundary=\"t\"\r\n\r\n\
--t\r\nContent-Type: text/plain\r\n\r\nHi\r\n\
--t\r\nContent-Type: application/ms-tnef; name=\"winmail.dat\"\r\nContent-Disposition: attachment; filename=\"winmail.dat\"\r\nContent-Transfer-Encoding: base64\r\n\r\nSGVsbG8gVE5FRg==\r\n\
--t--\r\n";
    let tnef_bs = concat!(
        "(",
        "(\"TEXT\" \"PLAIN\" NIL NIL NIL \"7BIT\" 2 1 NIL NIL NIL NIL)",
        "(\"APPLICATION\" \"MS-TNEF\" (\"NAME\" \"winmail.dat\") NIL NIL \"BASE64\" 16 NIL (\"ATTACHMENT\" (\"FILENAME\" \"winmail.dat\")) NIL NIL)",
        " \"MIXED\" (\"BOUNDARY\" \"t\") NIL NIL NIL",
        ")"
    );

    // Fixture 2: Standard email whose server returns malformed BODYSTRUCTURE
    let malformed_raw = b"From: a@example.com\r\nTo: alice@example.com\r\nSubject: Malformed BS\r\nMIME-Version: 1.0\r\n\
Content-Type: multipart/mixed; boundary=\"m\"\r\n\r\n\
--m\r\nContent-Type: text/plain\r\n\r\nBody\r\n\
--m\r\nContent-Type: application/pdf; name=\"doc.pdf\"\r\nContent-Disposition: attachment; filename=\"doc.pdf\"\r\nContent-Transfer-Encoding: base64\r\n\r\nJVBERi0xLjQK\r\n\
--m--\r\n";

    let tnef_email_id = seed_email_for_attachment_test(&store, &inbox, 201, tnef_raw, true);
    let malformed_email_id =
        seed_email_for_attachment_test(&store, &inbox, 202, malformed_raw, true);

    let mut messages = std::collections::HashMap::new();
    messages.insert(
        201,
        MockImapMessage {
            raw: tnef_raw.to_vec(),
            bodystructure_reply: tnef_bs.to_owned(),
            sections: std::collections::HashMap::new(),
        },
    );
    messages.insert(
        202,
        MockImapMessage {
            raw: malformed_raw.to_vec(),
            bodystructure_reply: "(((BROKEN".to_owned(),
            sections: std::collections::HashMap::new(),
        },
    );

    let mut client = spawn_mock_imap_server(messages).await;
    let dir = temp_attachment_dir("fallback");

    let tnef_path = save_attachment_with(&mut client, &store, tnef_email_id, 0, &dir)
        .await
        .unwrap();
    assert_eq!(std::fs::read(&tnef_path).unwrap(), b"Hello TNEF");

    let malformed_path = save_attachment_with(&mut client, &store, malformed_email_id, 0, &dir)
        .await
        .unwrap();
    assert_eq!(std::fs::read(&malformed_path).unwrap(), b"%PDF-1.4\n");

    let stats = client.finish().await;
    assert_eq!(stats.raw_fetches, 2);
    assert_eq!(stats.section_fetches, 0);
    let _ = std::fs::remove_dir_all(&dir);
}

#[tokio::test]
async fn save_attachment_with_reads_only_attachment_metadata_without_loading_body() {
    let (store, _events, inbox, _) = setup_fake_sync();

    let pdf_b64 = b"JVBERi0xLjQgc21hbGw=";
    let raw = format!(
        "From: sender@example.com\r\nTo: alice@example.com\r\nSubject: Big Body\r\nMIME-Version: 1.0\r\n\
Content-Type: multipart/mixed; boundary=\"mix\"\r\n\r\n\
--mix\r\nContent-Type: text/plain; charset=utf-8\r\n\r\nHello\r\n\
--mix\r\nContent-Type: application/pdf; name=\"report.pdf\"\r\nContent-Disposition: attachment; filename=\"report.pdf\"\r\nContent-Transfer-Encoding: base64\r\n\r\n{}\r\n\
--mix--\r\n",
        std::str::from_utf8(pdf_b64).unwrap()
    );
    let bodystructure = format!(
        concat!(
            "(",
            "(\"TEXT\" \"PLAIN\" (\"CHARSET\" \"UTF-8\") NIL NIL \"7BIT\" 5 1 NIL NIL NIL NIL)",
            "(\"APPLICATION\" \"PDF\" (\"NAME\" \"report.pdf\") NIL NIL \"BASE64\" {} NIL (\"ATTACHMENT\" (\"FILENAME\" \"report.pdf\")) NIL NIL)",
            " \"MIXED\" (\"BOUNDARY\" \"mix\") NIL NIL NIL",
            ")"
        ),
        pdf_b64.len()
    );

    let uid = 250;
    let email_id = seed_email_for_attachment_test(&store, &inbox, uid, raw.as_bytes(), false);
    store
        .save_body(
            email_id,
            &RenderedBody {
                html: Some(format!("<p>{}</p>", "X".repeat(2 * 1024 * 1024))),
                text: "Y".repeat(256 * 1024),
                bcc: vec![],
                attachments: vec![mail_model::Attachment {
                    index: 0,
                    filename: "report.pdf".into(),
                    mime_type: "application/pdf".into(),
                    size: b"%PDF-1.4 small".len() as u64,
                }],
                has_remote_content: false,
                unsubscribe: None,
                calendar: None,
                sender_auth: None,
            },
        )
        .unwrap();

    let mut sections = std::collections::HashMap::new();
    sections.insert("2".into(), pdf_b64.to_vec());
    let mut messages = std::collections::HashMap::new();
    messages.insert(
        uid,
        MockImapMessage {
            raw: raw.into_bytes(),
            bodystructure_reply: bodystructure,
            sections,
        },
    );
    let mut client = spawn_mock_imap_server(messages).await;
    let dir = temp_attachment_dir("narrow-meta");

    let before_body_reads = store.body_read_count();
    let saved_path = save_attachment_with(&mut client, &store, email_id, 0, &dir)
        .await
        .unwrap();
    assert_eq!(
        store.body_read_count(),
        before_body_reads,
        "save_attachment_with must not call Store::body"
    );
    assert_eq!(std::fs::read(&saved_path).unwrap(), b"%PDF-1.4 small");

    let stats = client.finish().await;
    assert_eq!(stats.raw_fetches, 0);
    assert_eq!(stats.section_fetches, 1);
    let _ = std::fs::remove_dir_all(&dir);
}

#[tokio::test]
async fn benchmark_15mb_four_attachments_section_fetch_vs_fetch_raw() {
    use std::time::Instant;

    let (store, _events, inbox, _) = setup_fake_sync();

    // Build a ~15 MiB email containing 4 distinct base64-encoded attachments (~3.75 MiB encoded each).
    const RAW_ATTACHMENT_BYTES: usize = 2_812_500; // ~2.68 MiB binary -> ~3.75 MiB base64 each -> ~15 MiB total
    let encode_base64 = |data: &[u8]| -> Vec<u8> {
        const TABLE: &[u8; 64] =
            b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
        let mut out = Vec::with_capacity(data.len().div_ceil(3) * 4);
        for chunk in data.chunks(3) {
            let b0 = chunk[0] as u32;
            let b1 = chunk.get(1).copied().unwrap_or(0) as u32;
            let b2 = chunk.get(2).copied().unwrap_or(0) as u32;
            let n = (b0 << 16) | (b1 << 8) | b2;
            out.push(TABLE[((n >> 18) & 0x3f) as usize]);
            out.push(TABLE[((n >> 12) & 0x3f) as usize]);
            out.push(if chunk.len() > 1 {
                TABLE[((n >> 6) & 0x3f) as usize]
            } else {
                b'='
            });
            out.push(if chunk.len() > 2 {
                TABLE[(n & 0x3f) as usize]
            } else {
                b'='
            });
        }
        out
    };

    let mut raw = Vec::with_capacity(16 * 1024 * 1024);
    raw.extend_from_slice(
        b"From: sender@example.com\r\nTo: alice@example.com\r\nSubject: 15MiB multi-attachment\r\nMIME-Version: 1.0\r\n\
Content-Type: multipart/mixed; boundary=\"bench\"\r\n\r\n\
--bench\r\nContent-Type: text/plain; charset=UTF-8\r\n\r\nPlease review the 4 attached files.\r\n",
    );

    let mut sections = std::collections::HashMap::new();
    let mut bs_parts = vec![
        "(\"TEXT\" \"PLAIN\" (\"CHARSET\" \"UTF-8\") NIL NIL \"7BIT\" 35 1 NIL NIL NIL NIL)"
            .to_owned(),
    ];
    let mut expected_payloads = Vec::with_capacity(4);
    for i in 0..4usize {
        let payload: Vec<u8> = (0..RAW_ATTACHMENT_BYTES)
            .map(|j| ((j.wrapping_mul(31) + i * 17) & 0xff) as u8)
            .collect();
        let encoded = encode_base64(&payload);
        let filename = format!("attachment-{}.pdf", i + 1);
        raw.extend_from_slice(
            format!(
                "--bench\r\nContent-Type: application/pdf; name=\"{filename}\"\r\n\
Content-Disposition: attachment; filename=\"{filename}\"\r\n\
Content-Transfer-Encoding: base64\r\n\r\n"
            )
            .as_bytes(),
        );
        raw.extend_from_slice(&encoded);
        raw.extend_from_slice(b"\r\n");
        bs_parts.push(format!(
            "(\"APPLICATION\" \"PDF\" (\"NAME\" \"{filename}\") NIL NIL \"BASE64\" {} NIL (\"ATTACHMENT\" (\"FILENAME\" \"{filename}\")) NIL NIL)",
            encoded.len()
        ));
        sections.insert((i + 2).to_string(), encoded);
        expected_payloads.push(payload);
    }
    raw.extend_from_slice(b"--bench--\r\n");
    let total_message_bytes = raw.len();
    assert!(
        total_message_bytes >= 15_000_000,
        "expected ~15 MiB message, got {total_message_bytes} bytes"
    );

    let bodystructure = format!(
        "({} \"MIXED\" (\"BOUNDARY\" \"bench\") NIL NIL NIL)",
        bs_parts.join("")
    );

    let uid = 301;
    let email_id = seed_email_for_attachment_test(&store, &inbox, uid, &raw, true);

    // 1. Baseline: 4x fetch_raw + full-message mail_mime::attachment
    let mut baseline_messages = std::collections::HashMap::new();
    baseline_messages.insert(
        uid,
        MockImapMessage {
            raw: raw.clone(),
            bodystructure_reply: bodystructure.clone(),
            sections: sections.clone(),
        },
    );
    let mut baseline_client = spawn_mock_imap_server(baseline_messages).await;
    let baseline_dir = temp_attachment_dir("bench-baseline");
    let baseline_start = Instant::now();
    for idx in 0..4u32 {
        let fetched_raw = baseline_client.fetch_raw("INBOX", uid).await.unwrap();
        let (filename, bytes) = mail_mime::attachment(&fetched_raw, idx).unwrap();
        let path = crate::write_contained_file(
            &baseline_dir,
            &format!("{email_id}-{idx}"),
            &filename,
            &bytes,
        )
        .unwrap();
        assert_eq!(std::fs::read(&path).unwrap().len(), RAW_ATTACHMENT_BYTES);
    }
    let baseline_elapsed = baseline_start.elapsed();
    let baseline_stats = baseline_client.finish().await;

    // 2. Optimized: 4x save_attachment_with (BODYSTRUCTURE + BODY.PEEK[<section>])
    let mut opt_messages = std::collections::HashMap::new();
    opt_messages.insert(
        uid,
        MockImapMessage {
            raw,
            bodystructure_reply: bodystructure,
            sections,
        },
    );
    let mut opt_client = spawn_mock_imap_server(opt_messages).await;
    let opt_dir = temp_attachment_dir("bench-optimized");
    let opt_start = Instant::now();
    for idx in 0..4u32 {
        let path = save_attachment_with(&mut opt_client, &store, email_id, idx, &opt_dir)
            .await
            .unwrap();
        assert_eq!(
            std::fs::read(&path).unwrap(),
            expected_payloads[idx as usize]
        );
    }
    let opt_elapsed = opt_start.elapsed();
    let opt_stats = opt_client.finish().await;

    eprintln!(
        "\n[benchmark 15 MiB / 4 attachments]\n\
         message size M  : {} bytes ({:.2} MiB)\n\
         baseline (4x raw): {} bytes ({:.2} MiB), raw_fetches={}, elapsed={:?}\n\
         optimized (sect) : {} bytes ({:.2} MiB), bs_fetches={}, section_fetches={}, raw_fetches={}, elapsed={:?}\n\
         transfer ratio   : {:.2}x reduction",
        total_message_bytes,
        total_message_bytes as f64 / (1024.0 * 1024.0),
        baseline_stats.bytes_sent,
        baseline_stats.bytes_sent as f64 / (1024.0 * 1024.0),
        baseline_stats.raw_fetches,
        baseline_elapsed,
        opt_stats.bytes_sent,
        opt_stats.bytes_sent as f64 / (1024.0 * 1024.0),
        opt_stats.bodystructure_fetches,
        opt_stats.section_fetches,
        opt_stats.raw_fetches,
        opt_elapsed,
        baseline_stats.bytes_sent as f64 / opt_stats.bytes_sent as f64,
    );

    assert_eq!(baseline_stats.raw_fetches, 4);
    assert!(baseline_stats.bytes_sent >= 4 * total_message_bytes);
    assert_eq!(opt_stats.raw_fetches, 0);
    assert_eq!(opt_stats.bodystructure_fetches, 1);
    assert_eq!(opt_stats.section_fetches, 4);
    assert!(
        opt_stats.bytes_sent <= total_message_bytes + 64 * 1024,
        "expected ~1*M bytes transferred, got {} vs M={}",
        opt_stats.bytes_sent,
        total_message_bytes
    );

    let _ = std::fs::remove_dir_all(&baseline_dir);
    let _ = std::fs::remove_dir_all(&opt_dir);
}

#[tokio::test]
async fn save_attachments_batches_five_attachments_and_short_circuits_disk_cache() {
    use std::time::Instant;

    let (store, _events, inbox, _) = setup_fake_sync();

    let mut raw = Vec::new();
    raw.extend_from_slice(
        b"From: sender@example.com\r\nTo: alice@example.com\r\nSubject: Five attachments\r\nMIME-Version: 1.0\r\n\
Content-Type: multipart/mixed; boundary=\"five\"\r\n\r\n\
--five\r\nContent-Type: text/plain; charset=UTF-8\r\n\r\nFive files attached.\r\n",
    );
    let mut sections = std::collections::HashMap::new();
    let mut bs_parts = vec![
        "(\"TEXT\" \"PLAIN\" (\"CHARSET\" \"UTF-8\") NIL NIL \"7BIT\" 20 1 NIL NIL NIL NIL)"
            .to_owned(),
    ];
    let payloads = [
        ("one.txt", b"first file payload\r\n".as_slice()),
        ("two.txt", b"second file payload\r\n".as_slice()),
        ("three.txt", b"third file payload\r\n".as_slice()),
        ("four.txt", b"fourth file payload\r\n".as_slice()),
        ("five.txt", b"fifth file payload\r\n".as_slice()),
    ];
    for (idx, (filename, data)) in payloads.iter().enumerate() {
        raw.extend_from_slice(
            format!(
                "--five\r\nContent-Type: text/plain; name=\"{filename}\"\r\n\
Content-Disposition: attachment; filename=\"{filename}\"\r\n\
Content-Transfer-Encoding: 8bit\r\n\r\n"
            )
            .as_bytes(),
        );
        raw.extend_from_slice(data);
        raw.extend_from_slice(b"\r\n");
        bs_parts.push(format!(
            "(\"TEXT\" \"PLAIN\" (\"NAME\" \"{filename}\") NIL NIL \"8BIT\" {} 1 NIL (\"ATTACHMENT\" (\"FILENAME\" \"{filename}\")) NIL NIL)",
            data.len()
        ));
        sections.insert((idx + 2).to_string(), data.to_vec());
    }
    raw.extend_from_slice(b"--five--\r\n");

    let bodystructure = format!(
        "({} \"MIXED\" (\"BOUNDARY\" \"five\") NIL NIL NIL)",
        bs_parts.join("")
    );
    let uid = 401;
    let email_id = seed_email_for_attachment_test(&store, &inbox, uid, &raw, true);

    // Compare sequential save_attachment_with vs batched save_attachments_with on 5 attachments.
    let mut seq_messages = std::collections::HashMap::new();
    seq_messages.insert(
        uid,
        MockImapMessage {
            raw: raw.clone(),
            bodystructure_reply: bodystructure.clone(),
            sections: sections.clone(),
        },
    );
    let mut seq_client = spawn_mock_imap_server(seq_messages).await;
    let seq_dir = temp_attachment_dir("five-seq");
    let seq_start = Instant::now();
    for idx in 0..5u32 {
        save_attachment_with(&mut seq_client, &store, email_id, idx, &seq_dir)
            .await
            .unwrap();
    }
    let seq_elapsed = seq_start.elapsed();
    let seq_stats = seq_client.finish().await;

    // Clear persisted BODYSTRUCTURE so the batched comparison starts cold like seq_client.
    store.delete_bodystructure(email_id).unwrap();

    let mut batch_messages = std::collections::HashMap::new();
    batch_messages.insert(
        uid,
        MockImapMessage {
            raw: raw.clone(),
            bodystructure_reply: bodystructure,
            sections,
        },
    );
    let mut batch_client = spawn_mock_imap_server(batch_messages).await;
    let batch_dir = temp_attachment_dir("five-batch");
    let batch_start = Instant::now();
    let batch_results = save_attachments_with(
        &mut batch_client,
        &store,
        email_id,
        &[4, 1, 0, 3, 2],
        &batch_dir,
    )
    .await
    .unwrap();
    let batch_elapsed = batch_start.elapsed();
    assert_eq!(batch_results.len(), 5);
    for (&idx, outcome) in [4u32, 1, 0, 3, 2].iter().zip(&batch_results) {
        let path = outcome.as_ref().unwrap();
        let (expected_name, expected_bytes) = mail_mime::attachment(&raw, idx).unwrap();
        assert_eq!(
            std::path::Path::new(path)
                .file_name()
                .unwrap()
                .to_string_lossy(),
            crate::safe_file_name(&expected_name)
        );
        assert_eq!(std::fs::read(path).unwrap(), expected_bytes);
    }

    // Re-running on the same directory must short-circuit disk cache with zero IMAP commands.
    let cached_results = save_attachments_with(
        &mut batch_client,
        &store,
        email_id,
        &[0, 1, 2, 3, 4, 2],
        &batch_dir,
    )
    .await
    .unwrap();
    assert_eq!(cached_results.len(), 6);
    assert_eq!(
        cached_results[2].as_ref().unwrap(),
        cached_results[5].as_ref().unwrap()
    );

    let batch_stats = batch_client.finish().await;
    eprintln!(
        "\n[5-attachment comparison]\n\
         sequential: bs_fetches={}, section_fetches={}, raw_fetches={}, elapsed={:?}\n\
         batched   : bs_fetches={}, section_fetches={}, raw_fetches={}, elapsed={:?}",
        seq_stats.bodystructure_fetches,
        seq_stats.section_fetches,
        seq_stats.raw_fetches,
        seq_elapsed,
        batch_stats.bodystructure_fetches,
        batch_stats.section_fetches,
        batch_stats.raw_fetches,
        batch_elapsed,
    );
    assert_eq!(batch_stats.bodystructure_fetches, 1);
    assert_eq!(batch_stats.section_fetches, 1);
    assert_eq!(batch_stats.raw_fetches, 0);

    let _ = std::fs::remove_dir_all(&seq_dir);
    let _ = std::fs::remove_dir_all(&batch_dir);
}

#[tokio::test]
async fn save_attachments_falls_back_to_single_fetch_raw_with_order_duplicates_and_not_found() {
    let (store, _events, inbox, _) = setup_fake_sync();
    let raw = b"From: a@example.com\r\nTo: alice@example.com\r\nSubject: Malformed BS Batch\r\nMIME-Version: 1.0\r\n\
Content-Type: multipart/mixed; boundary=\"m\"\r\n\r\n\
--m\r\nContent-Type: text/plain\r\n\r\nBody\r\n\
--m\r\nContent-Type: application/pdf; name=\"doc1.pdf\"\r\nContent-Disposition: attachment; filename=\"doc1.pdf\"\r\nContent-Transfer-Encoding: base64\r\n\r\nJVBERi0xLjQK\r\n\
--m\r\nContent-Type: text/plain; name=\"doc2.txt\"\r\nContent-Disposition: attachment; filename=\"doc2.txt\"\r\n\r\nsecond\r\n\
--m--\r\n";

    let uid = 402;
    let email_id = seed_email_for_attachment_test(&store, &inbox, uid, raw, true);
    let mut messages = std::collections::HashMap::new();
    messages.insert(
        uid,
        MockImapMessage {
            raw: raw.to_vec(),
            bodystructure_reply: "(((BROKEN".to_owned(),
            sections: std::collections::HashMap::new(),
        },
    );
    let mut client = spawn_mock_imap_server(messages).await;
    let dir = temp_attachment_dir("batch-raw-fallback");

    // Pre-cache index 0 so mixed cached + uncached + duplicate + missing index are all exercised.
    let pre_cached =
        crate::write_contained_file(&dir, &format!("{email_id}-0"), "doc1.pdf", b"%PDF-1.4\n")
            .unwrap();

    let results = save_attachments_with(&mut client, &store, email_id, &[1, 99, 0, 1], &dir)
        .await
        .unwrap();
    assert_eq!(results.len(), 4);
    assert_eq!(
        std::fs::read(results[0].as_ref().unwrap()).unwrap(),
        b"second"
    );
    assert!(matches!(results[1], Err(Error::NotFound)));
    assert_eq!(results[2].as_ref().unwrap(), &pre_cached);
    assert_eq!(results[0].as_ref().unwrap(), results[3].as_ref().unwrap());

    let stats = client.finish().await;
    assert_eq!(stats.bodystructure_fetches, 1);
    assert_eq!(stats.section_fetches, 0);
    assert_eq!(stats.raw_fetches, 1);
    let _ = std::fs::remove_dir_all(&dir);
}

#[tokio::test]
async fn save_attachments_isolates_max_size_and_propagates_auth_and_network_errors() {
    struct StubAttachmentClient {
        bs_result: Option<Result<Option<Vec<BodyPart>>>>,
        section_results: HashMap<String, Result<Vec<u8>>>,
        raw_result: Option<Result<Vec<u8>>>,
        bs_calls: usize,
        raw_calls: usize,
    }

    impl AttachmentFetchClient for StubAttachmentClient {
        async fn fetch_body_structure(
            &mut self,
            _remote_name: &str,
            _uid: u32,
        ) -> Result<Option<Vec<BodyPart>>> {
            self.bs_calls += 1;
            self.bs_result.clone().unwrap_or(Ok(None))
        }

        async fn fetch_section(
            &mut self,
            _remote_name: &str,
            _uid: u32,
            section: &str,
        ) -> Result<Vec<u8>> {
            self.section_results
                .get(section)
                .cloned()
                .unwrap_or(Err(Error::NotFound))
        }

        async fn fetch_sections(
            &mut self,
            _remote_name: &str,
            _uid: u32,
            sections: &[&str],
        ) -> Result<HashMap<String, Result<Vec<u8>>>> {
            let mut out = HashMap::with_capacity(sections.len());
            for &section in sections {
                if let Some(res) = self.section_results.get(section) {
                    out.insert(section.to_owned(), res.clone());
                }
            }
            Ok(out)
        }

        async fn fetch_raw(&mut self, _remote_name: &str, _uid: u32) -> Result<Vec<u8>> {
            self.raw_calls += 1;
            self.raw_result.clone().unwrap_or(Err(Error::NotFound))
        }
    }

    let (store, _events, inbox, _) = setup_fake_sync();
    let raw = b"From: a@example.com\r\nTo: alice@example.com\r\nSubject: Errors\r\nMIME-Version: 1.0\r\n\
Content-Type: multipart/mixed; boundary=\"e\"\r\n\r\n\
--e\r\nContent-Type: text/plain\r\n\r\nBody\r\n\
--e\r\nContent-Type: text/plain; name=\"ok.txt\"\r\nContent-Disposition: attachment; filename=\"ok.txt\"\r\n\r\nok-data\r\n\
--e\r\nContent-Type: application/pdf; name=\"huge.pdf\"\r\nContent-Disposition: attachment; filename=\"huge.pdf\"\r\n\r\nhuge-data\r\n\
--e--\r\n";
    let email_id = seed_email_for_attachment_test(&store, &inbox, 403, raw, true);
    let dir = temp_attachment_dir("batch-errors");

    let parts = vec![
        BodyPart {
            section: "2".into(),
            mime_type: "text/plain".into(),
            charset: None,
            filename: Some("ok.txt".into()),
            transfer_encoding: "8bit".into(),
            disposition: Some("attachment".into()),
            content_id: None,
            octets: 7,
            is_attachment: true,
        },
        BodyPart {
            section: "3".into(),
            mime_type: "application/pdf".into(),
            charset: None,
            filename: Some("huge.pdf".into()),
            transfer_encoding: "8bit".into(),
            disposition: Some("attachment".into()),
            content_id: None,
            octets: 9,
            is_attachment: true,
        },
    ];

    // 1. Per-file "maximum size" error stays isolated to index 1 while index 0 succeeds.
    let mut max_size_client = StubAttachmentClient {
        bs_result: Some(Ok(Some(parts.clone()))),
        section_results: HashMap::from([
            ("2".into(), Ok(b"ok-data".to_vec())),
            (
                "3".into(),
                Err(Error::Server("attachment exceeds maximum size".into())),
            ),
        ]),
        raw_result: None,
        bs_calls: 0,
        raw_calls: 0,
    };
    let outcomes = save_attachments_with(&mut max_size_client, &store, email_id, &[0, 1], &dir)
        .await
        .unwrap();
    assert_eq!(outcomes.len(), 2);
    assert_eq!(
        std::fs::read(outcomes[0].as_ref().unwrap()).unwrap(),
        b"ok-data"
    );
    assert!(matches!(&outcomes[1], Err(Error::Server(msg)) if msg.contains("maximum size")));
    assert_eq!(max_size_client.bs_calls, 1);
    assert_eq!(max_size_client.raw_calls, 0);

    // 2. Auth error propagates out of save_attachments_with.
    store.delete_bodystructure(email_id).unwrap();
    let dir_auth = temp_attachment_dir("batch-auth");
    let mut auth_client = StubAttachmentClient {
        bs_result: Some(Err(Error::Auth)),
        section_results: HashMap::new(),
        raw_result: None,
        bs_calls: 0,
        raw_calls: 0,
    };
    assert!(matches!(
        save_attachments_with(&mut auth_client, &store, email_id, &[0, 1], &dir_auth).await,
        Err(Error::Auth)
    ));

    // 3. Network error during section fetch propagates out of save_attachments_with.
    let dir_net = temp_attachment_dir("batch-net");
    let mut net_client = StubAttachmentClient {
        bs_result: Some(Ok(Some(parts))),
        section_results: HashMap::from([
            ("2".into(), Ok(b"ok-data".to_vec())),
            ("3".into(), Err(Error::Network("connection reset".into()))),
        ]),
        raw_result: None,
        bs_calls: 0,
        raw_calls: 0,
    };
    assert!(matches!(
        save_attachments_with(&mut net_client, &store, email_id, &[0, 1], &dir_net).await,
        Err(Error::Network(_))
    ));

    let _ = std::fs::remove_dir_all(&dir);
    let _ = std::fs::remove_dir_all(&dir_auth);
    let _ = std::fs::remove_dir_all(&dir_net);
}

#[tokio::test]
async fn save_attachments_chunks_by_byte_budget_and_handles_partial_batch_fallback() {
    struct ChunkingStubClient {
        parts: Vec<BodyPart>,
        batch_calls: Vec<Vec<String>>,
        single_calls: Vec<String>,
        raw_calls: usize,
        raw: Vec<u8>,
        section_data: HashMap<String, Vec<u8>>,
        omit_from_batch: HashSet<String>,
        fail_batch_with: Option<Error>,
    }

    impl AttachmentFetchClient for ChunkingStubClient {
        async fn fetch_body_structure(
            &mut self,
            _remote_name: &str,
            _uid: u32,
        ) -> Result<Option<Vec<BodyPart>>> {
            Ok(Some(self.parts.clone()))
        }

        async fn fetch_section(
            &mut self,
            _remote_name: &str,
            _uid: u32,
            section: &str,
        ) -> Result<Vec<u8>> {
            self.single_calls.push(section.to_owned());
            self.section_data
                .get(section)
                .cloned()
                .ok_or(Error::NotFound)
        }

        async fn fetch_sections(
            &mut self,
            _remote_name: &str,
            _uid: u32,
            sections: &[&str],
        ) -> Result<HashMap<String, Result<Vec<u8>>>> {
            self.batch_calls
                .push(sections.iter().map(|s| (*s).to_owned()).collect());
            if let Some(error) = self.fail_batch_with.clone() {
                return Err(error);
            }
            let mut out = HashMap::new();
            for &section in sections {
                if self.omit_from_batch.contains(section) {
                    continue;
                }
                if let Some(bytes) = self.section_data.get(section) {
                    out.insert(section.to_owned(), Ok(bytes.clone()));
                }
            }
            Ok(out)
        }

        async fn fetch_raw(&mut self, _remote_name: &str, _uid: u32) -> Result<Vec<u8>> {
            self.raw_calls += 1;
            Ok(self.raw.clone())
        }
    }

    let (store, _events, inbox, _) = setup_fake_sync();
    let raw = b"From: a@example.com\r\nTo: alice@example.com\r\nSubject: Chunking\r\nMIME-Version: 1.0\r\n\
Content-Type: multipart/mixed; boundary=\"c\"\r\n\r\n\
--c\r\nContent-Type: text/plain\r\n\r\nBody\r\n\
--c\r\nContent-Type: application/octet-stream; name=\"a.bin\"\r\nContent-Disposition: attachment; filename=\"a.bin\"\r\n\r\naaa\r\n\
--c\r\nContent-Type: application/octet-stream; name=\"b.bin\"\r\nContent-Disposition: attachment; filename=\"b.bin\"\r\n\r\nbbb\r\n\
--c\r\nContent-Type: application/octet-stream; name=\"c.bin\"\r\nContent-Disposition: attachment; filename=\"c.bin\"\r\n\r\nccc\r\n\
--c\r\nContent-Type: application/octet-stream; name=\"d.bin\"\r\nContent-Disposition: attachment; filename=\"d.bin\"\r\n\r\nddd\r\n\
--c--\r\n";
    let email_id = seed_email_for_attachment_test(&store, &inbox, 404, raw, false);

    // Declared octets: 5 MiB + 4 MiB exceeds 8 MiB budget -> [2], [3, 4] (4 + 3 <= 8 MiB),
    // and 10 MiB (> 8 MiB) gets its own batch -> [5].
    let mib = 1024 * 1024;
    let parts = vec![
        BodyPart {
            section: "2".into(),
            mime_type: "application/octet-stream".into(),
            charset: None,
            filename: Some("a.bin".into()),
            transfer_encoding: "8bit".into(),
            disposition: Some("attachment".into()),
            content_id: None,
            octets: 5 * mib,
            is_attachment: true,
        },
        BodyPart {
            section: "3".into(),
            mime_type: "application/octet-stream".into(),
            charset: None,
            filename: Some("b.bin".into()),
            transfer_encoding: "8bit".into(),
            disposition: Some("attachment".into()),
            content_id: None,
            octets: 4 * mib,
            is_attachment: true,
        },
        BodyPart {
            section: "4".into(),
            mime_type: "application/octet-stream".into(),
            charset: None,
            filename: Some("c.bin".into()),
            transfer_encoding: "8bit".into(),
            disposition: Some("attachment".into()),
            content_id: None,
            octets: 3 * mib,
            is_attachment: true,
        },
        BodyPart {
            section: "5".into(),
            mime_type: "application/octet-stream".into(),
            charset: None,
            filename: Some("d.bin".into()),
            transfer_encoding: "8bit".into(),
            disposition: Some("attachment".into()),
            content_id: None,
            octets: 10 * mib,
            is_attachment: true,
        },
    ];
    let section_data = HashMap::from([
        ("2".into(), b"aaa".to_vec()),
        ("3".into(), b"bbb".to_vec()),
        ("4".into(), b"ccc".to_vec()),
        ("5".into(), b"ddd".to_vec()),
    ]);

    // 1. Byte-budget chunking + partial omission ("4" omitted from multi-section response ->
    //    retried via single fetch_section with zero fetch_raw calls).
    let dir_chunk = temp_attachment_dir("batch-chunking");
    let mut client = ChunkingStubClient {
        parts: parts.clone(),
        batch_calls: Vec::new(),
        single_calls: Vec::new(),
        raw_calls: 0,
        raw: raw.to_vec(),
        section_data: section_data.clone(),
        omit_from_batch: HashSet::from(["4".to_owned()]),
        fail_batch_with: None,
    };
    let outcomes = save_attachments_with(&mut client, &store, email_id, &[0, 1, 2, 3], &dir_chunk)
        .await
        .unwrap();
    assert_eq!(
        client.batch_calls,
        vec![
            vec!["2".to_owned()],
            vec!["3".to_owned(), "4".to_owned()],
            vec!["5".to_owned()],
        ]
    );
    assert_eq!(client.single_calls, vec!["4".to_owned()]);
    assert_eq!(client.raw_calls, 0);
    assert_eq!(
        std::fs::read(outcomes[0].as_ref().unwrap()).unwrap(),
        b"aaa"
    );
    assert_eq!(
        std::fs::read(outcomes[1].as_ref().unwrap()).unwrap(),
        b"bbb"
    );
    assert_eq!(
        std::fs::read(outcomes[2].as_ref().unwrap()).unwrap(),
        b"ccc"
    );
    assert_eq!(
        std::fs::read(outcomes[3].as_ref().unwrap()).unwrap(),
        b"ddd"
    );

    // 2. Parse error during multi-section fetch falls back to single-section fetch_section
    //    instead of failing the entire batch.
    let dir_parse = temp_attachment_dir("batch-parse-fallback");
    let mut parse_client = ChunkingStubClient {
        parts: parts.clone(),
        batch_calls: Vec::new(),
        single_calls: Vec::new(),
        raw_calls: 0,
        raw: raw.to_vec(),
        section_data: section_data.clone(),
        omit_from_batch: HashSet::new(),
        fail_batch_with: Some(Error::Network("error during parsing response".into())),
    };
    let parse_outcomes =
        save_attachments_with(&mut parse_client, &store, email_id, &[1, 2], &dir_parse)
            .await
            .unwrap();
    assert_eq!(
        parse_client.batch_calls,
        vec![vec!["3".to_owned(), "4".to_owned()]]
    );
    assert_eq!(
        parse_client.single_calls,
        vec!["3".to_owned(), "4".to_owned()]
    );
    assert_eq!(parse_client.raw_calls, 0);
    assert_eq!(
        std::fs::read(parse_outcomes[0].as_ref().unwrap()).unwrap(),
        b"bbb"
    );
    assert_eq!(
        std::fs::read(parse_outcomes[1].as_ref().unwrap()).unwrap(),
        b"ccc"
    );

    // 3. When check_cache=false (used by Engine::save_attachments after its own cache scan),
    //    save_attachments_with_cache_mode skips find_cached_contained_file and fetches directly.
    let mut skip_cache_client = ChunkingStubClient {
        parts,
        batch_calls: Vec::new(),
        single_calls: Vec::new(),
        raw_calls: 0,
        raw: raw.to_vec(),
        section_data,
        omit_from_batch: HashSet::new(),
        fail_batch_with: None,
    };
    let refetched = save_attachments_with_cache_mode(
        &mut skip_cache_client,
        &store,
        email_id,
        &[0],
        &dir_chunk,
        false,
    )
    .await
    .unwrap();
    assert_eq!(skip_cache_client.batch_calls, vec![vec!["2".to_owned()]]);
    assert_eq!(
        std::fs::read(refetched[0].as_ref().unwrap()).unwrap(),
        b"aaa"
    );

    let _ = std::fs::remove_dir_all(&dir_chunk);
    let _ = std::fs::remove_dir_all(&dir_parse);
}

#[test]
fn defer_selected_target_moves_selected_mailbox_off_first_when_multiple_targeted() {
    let make = |id, remote_name: &str| Mailbox {
        id,
        account_id: "alice".into(),
        remote_name: remote_name.into(),
        name: remote_name.into(),
        depth: 0,
        parent_id: None,
        role: None,
        selectable: true,
        unread_count: 0,
        remote_unfetched_unread: 0,
        total_count: 0,
        sync_in_background: false,
        notify_new_mail: false,
    };
    let mut targets = vec![make(1, "INBOX"), make(2, "Sent"), make(3, "Drafts")];
    defer_selected_target(&mut targets, "INBOX");
    let names: Vec<_> = targets.iter().map(|m| m.remote_name.as_str()).collect();
    assert_eq!(names, vec!["Sent", "Drafts", "INBOX"]);

    defer_selected_target(&mut targets, "Drafts");
    let names: Vec<_> = targets.iter().map(|m| m.remote_name.as_str()).collect();
    assert_eq!(names, vec!["Sent", "INBOX", "Drafts"]);

    // Single-mailbox sync stays untouched.
    let mut single = vec![make(1, "INBOX")];
    defer_selected_target(&mut single, "INBOX");
    assert_eq!(single[0].remote_name, "INBOX");
}

#[tokio::test]
async fn initial_forced_and_expired_sync_without_condstore_skip_status_before_select() {
    let (store, events, inbox, _) = setup_fake_sync();
    let now = now_millis();
    let mut imap = FakeImap::new();
    let mut mb = FakeMailbox {
        uid_validity: 7,
        uid_next: 3,
        ..Default::default()
    };
    mb.messages.insert(
        1,
        FakeMsg {
            uid: 1,
            message_id: "u1@x",
            received_at: now - ONE_DAY_MS,
            flags: mail_model::Flags::default(),
        },
    );
    mb.messages.insert(
        2,
        FakeMsg {
            uid: 2,
            message_id: "u2@x",
            received_at: now - ONE_DAY_MS,
            flags: mail_model::Flags {
                seen: true,
                ..Default::default()
            },
        },
    );
    imap.mailboxes.insert("INBOX".into(), mb);

    // 1. Initial sync (synced_at == None): skips STATUS, goes straight to SELECT.
    assert!(
        sync_mailbox_with(&mut imap, &store, &events, "alice", &inbox, false, None)
            .await
            .unwrap()
    );
    assert_eq!(imap.status_calls, 0);
    assert_eq!(imap.select_calls, 1);
    let state = store.mailbox_sync_state(inbox.id).unwrap();
    assert_eq!(state.uidvalidity, Some(7));
    assert_eq!(state.uidnext, Some(3));
    assert!(state.synced_at.is_some());
    assert_eq!(store.mailbox(inbox.id).unwrap().unread_count, 1);
    assert_eq!(store.mailbox(inbox.id).unwrap().total_count, 2);

    // 2. Forced sync without CONDSTORE: skips STATUS, goes straight to SELECT.
    assert!(
        sync_mailbox_with(&mut imap, &store, &events, "alice", &inbox, true, None)
            .await
            .unwrap()
    );
    assert_eq!(imap.status_calls, 0);
    assert_eq!(imap.select_calls, 2);
    assert_eq!(store.mailbox(inbox.id).unwrap().unread_count, 1);

    // 3. Non-forced sync within FLAG_RESYNC_INTERVAL_MS: runs STATUS and short-circuits without SELECT.
    assert!(
        sync_mailbox_with(&mut imap, &store, &events, "alice", &inbox, false, None)
            .await
            .unwrap()
    );
    assert_eq!(imap.status_calls, 1);
    assert_eq!(imap.select_calls, 2);

    // 4. Non-forced sync after FLAG_RESYNC_INTERVAL_MS without CONDSTORE: skips STATUS.
    let mut stale = store.mailbox_sync_state(inbox.id).unwrap();
    stale.synced_at = Some(now_millis() - FLAG_RESYNC_INTERVAL_MS - 1_000);
    store.save_mailbox_sync_state(inbox.id, &stale).unwrap();
    assert!(
        sync_mailbox_with(&mut imap, &store, &events, "alice", &inbox, false, None)
            .await
            .unwrap()
    );
    assert_eq!(imap.status_calls, 1);
    assert_eq!(imap.select_calls, 3);

    // 5. Forced sync WITH CONDSTORE still runs STATUS and short-circuits when HIGHESTMODSEQ matches.
    imap.condstore = true;
    imap.mailboxes.get_mut("INBOX").unwrap().highest_modseq = Some(99);
    let mut with_modseq = store.mailbox_sync_state(inbox.id).unwrap();
    with_modseq.highest_modseq = Some(99);
    store
        .save_mailbox_sync_state(inbox.id, &with_modseq)
        .unwrap();
    assert!(
        sync_mailbox_with(&mut imap, &store, &events, "alice", &inbox, true, None)
            .await
            .unwrap()
    );
    assert_eq!(imap.status_calls, 2);
    assert_eq!(imap.select_calls, 3);
}

#[tokio::test]
async fn non_inbox_skipped_status_runs_search_unseen_only_when_local_total_less_than_server_total()
{
    // Case A: local_total >= server_total -> skips both STATUS and search_unseen.
    let (store, events, _, sent) = setup_fake_sync();
    let now = now_millis();
    let mut imap = FakeImap::new();
    let mut mb = FakeMailbox {
        uid_validity: 1,
        uid_next: 3,
        ..Default::default()
    };
    mb.messages.insert(
        1,
        FakeMsg {
            uid: 1,
            message_id: "s1@x",
            received_at: now - ONE_DAY_MS,
            flags: mail_model::Flags::default(),
        },
    );
    mb.messages.insert(
        2,
        FakeMsg {
            uid: 2,
            message_id: "s2@x",
            received_at: now - ONE_DAY_MS,
            flags: mail_model::Flags {
                seen: true,
                ..Default::default()
            },
        },
    );
    imap.mailboxes.insert("Sent".into(), mb);

    assert!(
        sync_mailbox_with(&mut imap, &store, &events, "alice", &sent, true, None)
            .await
            .unwrap()
    );
    assert_eq!(imap.status_calls, 0);
    assert_eq!(imap.select_calls, 1);
    assert_eq!(imap.search_unseen_calls, 0);
    assert_eq!(store.mailbox(sent.id).unwrap().total_count, 2);
    assert_eq!(store.mailbox(sent.id).unwrap().unread_count, 1);

    // Case B: local_total < server_total -> skips STATUS, runs search_unseen once to reconcile.
    let (store, events, _, sent) = setup_fake_sync();
    let mut imap = FakeImap::new();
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
    imap.mailboxes.insert("Sent".into(), mb);
    let mut st = store.mailbox_sync_state(sent.id).unwrap();
    st.sync_since = Some(now - 30 * ONE_DAY_MS);
    store.save_mailbox_sync_state(sent.id, &st).unwrap();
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
        body_parts: None,
    });
    store.insert_messages("alice", sent.id, &[seed]).unwrap();

    assert!(
        sync_mailbox_with(&mut imap, &store, &events, "alice", &sent, true, None)
            .await
            .unwrap()
    );
    assert_eq!(imap.status_calls, 0);
    assert_eq!(imap.select_calls, 1);
    assert_eq!(imap.search_unseen_calls, 1);
    assert_eq!(store.local_uid_count(sent.id).unwrap(), 1);
    assert_eq!(store.mailbox(sent.id).unwrap().total_count, 2);
    assert_eq!(store.mailbox(sent.id).unwrap().unread_count, 1);
}

#[tokio::test]
async fn locate_on_server_groups_by_mailbox_batches_searches_and_preserves_duplicate_claiming() {
    struct FakeLocateClient {
        calls: Vec<(String, Vec<String>)>,
        headers_by_mailbox: HashMap<String, Vec<(u32, Vec<u8>)>>,
    }

    impl MessageLocateClient for FakeLocateClient {
        async fn locate_in_mailbox(
            &mut self,
            remote_name: &str,
            message_ids: &[&str],
        ) -> Result<HashMap<String, Vec<u32>>> {
            self.calls.push((
                remote_name.to_owned(),
                message_ids.iter().map(|id| (*id).to_owned()).collect(),
            ));
            let wanted: HashSet<String> = message_ids
                .iter()
                .map(|id| id.to_ascii_lowercase())
                .collect();
            let headers = self
                .headers_by_mailbox
                .get(remote_name)
                .cloned()
                .unwrap_or_default();
            let mapped = map_headers_to_uids(headers)
                .into_iter()
                .filter(|(id, _)| wanted.contains(id))
                .collect();
            Ok(mapped)
        }
    }

    let (store, _, inbox, sent) = setup_fake_sync();
    let now = now_millis();
    let insert = |mailbox_id: i64, uid: u32, mid: &str| {
        let msg = fetched_message(FetchedSummary {
            uid,
            flags: mail_model::Flags::default(),
            internal_date: Some(now),
            size: 64,
            header: format!("Message-ID: <{mid}>\r\nSubject: Test\r\n\r\n").into_bytes(),
            text: Vec::new(),
            preview: None,
            has_attachment: Some(false),
            has_calendar: None,
            body_parts: None,
        });
        store.insert_messages("alice", mailbox_id, &[msg]).unwrap();
    };
    insert(inbox.id, 1001, "dup@example.com");
    insert(inbox.id, 1002, "other@example.com");
    insert(sent.id, 2001, "sent@example.com");

    let inbox_locs = store.locations(&[1, 2, 3]).unwrap();
    let email_ids: Vec<i64> = inbox_locs.iter().map(|l| l.email_id).collect();
    let message_ids = store.email_message_ids(&email_ids).unwrap();
    let id_for = |mid: &str| {
        email_ids
            .iter()
            .copied()
            .find(|id| message_ids.get(id).map(String::as_str) == Some(mid))
            .unwrap()
    };
    let dup_email_id = id_for("dup@example.com");
    let other_email_id = id_for("other@example.com");
    let sent_email_id = id_for("sent@example.com");

    let mut client = FakeLocateClient {
        calls: Vec::new(),
        headers_by_mailbox: HashMap::from([
            (
                "INBOX".into(),
                vec![
                    (4, b"Message-ID: <dup@example.com>\r\n\r\n".to_vec()),
                    (9, b"Message-ID: <dup@example.com>\r\n\r\n".to_vec()),
                    (12, b"Message-ID: <dup@example.com>\r\n\r\n".to_vec()),
                    (20, b"Message-ID: <other@example.com>\r\n\r\n".to_vec()),
                ],
            ),
            (
                "Sent".into(),
                vec![(77, b"Message-ID: <sent@example.com>\r\n\r\n".to_vec())],
            ),
        ]),
    };

    // 1 already-claimed UID (12) + 5 missing-UID sources across 2 mailboxes (3 dup copies + 1 other + 1 sent).
    let sources = vec![
        Source {
            email_id: dup_email_id,
            mailbox_id: inbox.id,
            uid: Some(12),
            uidvalidity: Some(1),
        },
        Source {
            email_id: dup_email_id,
            mailbox_id: inbox.id,
            uid: None,
            uidvalidity: None,
        },
        Source {
            email_id: sent_email_id,
            mailbox_id: sent.id,
            uid: None,
            uidvalidity: None,
        },
        Source {
            email_id: dup_email_id,
            mailbox_id: inbox.id,
            uid: None,
            uidvalidity: None,
        },
        Source {
            email_id: dup_email_id,
            mailbox_id: inbox.id,
            uid: None,
            uidvalidity: None,
        },
        Source {
            email_id: other_email_id,
            mailbox_id: inbox.id,
            uid: None,
            uidvalidity: None,
        },
    ];

    let before_reads = store.read_query_count();
    let (located, remote_names) = locate_on_server_with(&mut client, &store, &sources)
        .await
        .unwrap();
    let reads = store.read_query_count() - before_reads;

    // Exactly 2 batched SQLite read queries (email_message_ids + mailbox_remote_names) instead of N + M.
    assert_eq!(reads, 2);
    assert_eq!(
        remote_names,
        HashMap::from([(inbox.id, "INBOX".to_owned()), (sent.id, "Sent".to_owned())])
    );

    // Grouped by mailbox: exactly 1 batched call per mailbox (2 total instead of 5).
    assert_eq!(client.calls.len(), 2, "{:?}", client.calls);
    assert_eq!(client.calls[0].0, "INBOX");
    assert_eq!(
        client.calls[0].1,
        vec!["dup@example.com".to_owned(), "other@example.com".to_owned()]
    );
    assert_eq!(client.calls[1].0, "Sent");
    assert_eq!(client.calls[1].1, vec!["sent@example.com".to_owned()]);

    // Pre-claimed UID 12 kept; dup copies claim 9 then 4; 3rd uncached dup has no UID left; other gets 20; sent gets 77.
    let resolved: Vec<(i64, i64, Option<u32>)> = located
        .iter()
        .map(|s| (s.mailbox_id, s.email_id, s.uid))
        .collect();
    assert_eq!(
        resolved,
        vec![
            (inbox.id, dup_email_id, Some(12)),
            (inbox.id, dup_email_id, Some(9)),
            (inbox.id, dup_email_id, Some(4)),
            (inbox.id, other_email_id, Some(20)),
            (sent.id, sent_email_id, Some(77)),
        ]
    );
}

#[tokio::test]
async fn locate_on_server_handles_edge_cases_and_throttles_via_bg_blocking() {
    struct NoopLocateClient {
        calls: usize,
        semaphore: Option<Arc<Semaphore>>,
    }

    impl MessageLocateClient for NoopLocateClient {
        async fn locate_in_mailbox(
            &mut self,
            _remote_name: &str,
            _message_ids: &[&str],
        ) -> Result<HashMap<String, Vec<u32>>> {
            self.calls += 1;
            Ok(HashMap::new())
        }

        fn blocking_semaphore(&self) -> Option<Arc<Semaphore>> {
            self.semaphore.clone()
        }
    }

    let (store, _, inbox, sent) = setup_fake_sync();
    let now = now_millis();
    let msg_with_mid = fetched_message(FetchedSummary {
        uid: 1001,
        flags: mail_model::Flags::default(),
        internal_date: Some(now),
        size: 64,
        header: b"Message-ID: <valid@example.com>\r\nSubject: Valid\r\n\r\n".to_vec(),
        text: Vec::new(),
        preview: None,
        has_attachment: Some(false),
        has_calendar: None,
        body_parts: None,
    });
    let msg_without_mid = fetched_message(FetchedSummary {
        uid: 1002,
        flags: mail_model::Flags::default(),
        internal_date: Some(now),
        size: 64,
        header: b"Subject: Missing Mid\r\n\r\n".to_vec(),
        text: Vec::new(),
        preview: None,
        has_attachment: Some(false),
        has_calendar: None,
        body_parts: None,
    });
    store
        .insert_messages("alice", inbox.id, &[msg_with_mid, msg_without_mid])
        .unwrap();
    let locs = store.locations(&[1, 2]).unwrap();
    let valid_email_id = locs.iter().find(|l| l.uid == Some(1001)).unwrap().email_id;
    let null_mid_email_id = locs.iter().find(|l| l.uid == Some(1002)).unwrap().email_id;

    let mut client = NoopLocateClient {
        calls: 0,
        semaphore: None,
    };

    // 1. Empty sources: 0 SQLite queries, 0 IMAP calls.
    let before = store.read_query_count();
    let (located, remote_names) = locate_on_server_with(&mut client, &store, &[])
        .await
        .unwrap();
    assert_eq!(store.read_query_count() - before, 0);
    assert!(located.is_empty());
    assert!(remote_names.is_empty());
    assert_eq!(client.calls, 0);

    // 2. All sources already have UIDs: skips email_message_ids (only 1 read query for mailboxes).
    let resolved_sources = vec![
        Source {
            email_id: valid_email_id,
            mailbox_id: inbox.id,
            uid: Some(1001),
            uidvalidity: Some(1),
        },
        Source {
            email_id: null_mid_email_id,
            mailbox_id: sent.id,
            uid: Some(2001),
            uidvalidity: Some(1),
        },
    ];
    let before = store.read_query_count();
    let (located, remote_names) = locate_on_server_with(&mut client, &store, &resolved_sources)
        .await
        .unwrap();
    assert_eq!(store.read_query_count() - before, 1);
    assert_eq!(located, resolved_sources);
    assert_eq!(
        remote_names,
        HashMap::from([(inbox.id, "INBOX".to_owned()), (sent.id, "Sent".to_owned())])
    );
    assert_eq!(client.calls, 0);

    // 3. Missing mailbox ID returns Error::NotFound for both resolved and unresolved sources.
    let missing_mailbox_resolved = vec![Source {
        email_id: valid_email_id,
        mailbox_id: 999_999,
        uid: Some(1001),
        uidvalidity: Some(1),
    }];
    assert!(matches!(
        locate_on_server_with(&mut client, &store, &missing_mailbox_resolved).await,
        Err(Error::NotFound)
    ));
    let missing_mailbox_unresolved = vec![Source {
        email_id: valid_email_id,
        mailbox_id: 999_999,
        uid: None,
        uidvalidity: None,
    }];
    assert!(matches!(
        locate_on_server_with(&mut client, &store, &missing_mailbox_unresolved).await,
        Err(Error::NotFound)
    ));

    // 4. Sources with NULL or missing message_id are omitted without error.
    let null_or_missing_mid_sources = vec![
        Source {
            email_id: null_mid_email_id,
            mailbox_id: 999_999,
            uid: None,
            uidvalidity: None,
        },
        Source {
            email_id: 888_888,
            mailbox_id: inbox.id,
            uid: None,
            uidvalidity: None,
        },
    ];
    let (located, _) = locate_on_server_with(&mut client, &store, &null_or_missing_mid_sources)
        .await
        .unwrap();
    assert!(located.is_empty());
    assert_eq!(client.calls, 0);

    // 5. Respects blocking_semaphore throttling (waits for permit when saturated).
    let sem = Arc::new(Semaphore::new(1));
    let held_permit = sem.clone().acquire_owned().await.unwrap();
    let store_for_task = Arc::clone(&store);
    let sources_for_task = resolved_sources.clone();
    let mut throttled_client = NoopLocateClient {
        calls: 0,
        semaphore: Some(Arc::clone(&sem)),
    };
    let handle = tokio::spawn(async move {
        locate_on_server_with(&mut throttled_client, &store_for_task, &sources_for_task).await
    });
    tokio::time::sleep(std::time::Duration::from_millis(20)).await;
    assert!(
        !handle.is_finished(),
        "locate_on_server_with must wait for bg_blocking semaphore"
    );
    drop(held_permit);
    let (located, remote_names) = handle.await.unwrap().unwrap();
    assert_eq!(located.len(), 2);
    assert_eq!(remote_names.len(), 2);
}

#[tokio::test]
async fn benchmark_locate_on_server_100_unresolved_across_5_mailboxes() {
    struct BenchLocateClient {
        uids_by_mailbox: HashMap<String, HashMap<String, Vec<u32>>>,
    }

    impl MessageLocateClient for BenchLocateClient {
        async fn locate_in_mailbox(
            &mut self,
            remote_name: &str,
            message_ids: &[&str],
        ) -> Result<HashMap<String, Vec<u32>>> {
            let Some(mailbox_map) = self.uids_by_mailbox.get(remote_name) else {
                return Ok(HashMap::new());
            };
            let mut out = HashMap::with_capacity(message_ids.len());
            for mid in message_ids {
                let key = mid.to_ascii_lowercase();
                if let Some(uids) = mailbox_map.get(&key) {
                    out.insert(key, uids.clone());
                }
            }
            Ok(out)
        }
    }

    let (store, _, _, _) = setup_fake_sync();
    let mailbox_names = ["INBOX", "Sent", "Archive", "Projects", "Receipts"];
    let remote_mailboxes: Vec<mail_model::RemoteMailbox> = mailbox_names
        .iter()
        .enumerate()
        .map(|(i, name)| mail_model::RemoteMailbox {
            remote_name: (*name).into(),
            name: (*name).into(),
            depth: 0,
            role: match i {
                0 => Some(MailboxRole::Inbox),
                1 => Some(MailboxRole::Sent),
                2 => Some(MailboxRole::Archive),
                _ => None,
            },
            selectable: true,
        })
        .collect();
    store.replace_mailboxes("alice", &remote_mailboxes).unwrap();
    let mailboxes = store.list_mailboxes(Some("alice")).unwrap();
    assert_eq!(mailboxes.len(), 5);

    let now = now_millis();
    let mut sources = Vec::with_capacity(100);
    let mut uids_by_mailbox: HashMap<String, HashMap<String, Vec<u32>>> = HashMap::new();
    let mut next_uid = 1u32;
    for mb in &mailboxes {
        let mut batch = Vec::with_capacity(20);
        for i in 0..20 {
            let uid = next_uid;
            next_uid += 1;
            let mid = format!("bench-{}-{i}@example.com", mb.id);
            batch.push(fetched_message(FetchedSummary {
                uid,
                flags: mail_model::Flags::default(),
                internal_date: Some(now + i64::from(uid)),
                size: 64,
                header: format!("Message-ID: <{mid}>\r\nSubject: Bench {uid}\r\n\r\n").into_bytes(),
                text: Vec::new(),
                preview: None,
                has_attachment: Some(false),
                has_calendar: None,
                body_parts: None,
            }));
            uids_by_mailbox
                .entry(mb.remote_name.clone())
                .or_default()
                .insert(mid.to_ascii_lowercase(), vec![uid]);
        }
        store.insert_messages("alice", mb.id, &batch).unwrap();
    }
    let all_ids: Vec<i64> = (1..=100).collect();
    for loc in store.locations(&all_ids).unwrap() {
        sources.push(Source {
            email_id: loc.email_id,
            mailbox_id: loc.mailbox_id,
            uid: None,
            uidvalidity: None,
        });
    }
    assert_eq!(sources.len(), 100);

    // Measure legacy N + 2M sequential run_blocking lookups (100 single-id email_message_ids + 5 mailbox + 5 mailbox in Move/Delete).
    let legacy_reads_before = store.read_query_count();
    let legacy_start = std::time::Instant::now();
    let mut legacy_mailboxes: BTreeMap<i64, Vec<String>> = BTreeMap::new();
    for source in &sources {
        let store_clone = Arc::clone(&store);
        let email_id = source.email_id;
        let mid = run_blocking(move || store_clone.email_message_ids(&[email_id]))
            .await
            .unwrap()
            .remove(&email_id)
            .unwrap();
        legacy_mailboxes
            .entry(source.mailbox_id)
            .or_default()
            .push(mid);
    }
    for &mailbox_id in legacy_mailboxes.keys() {
        let store_clone = Arc::clone(&store);
        let _ = run_blocking(move || Ok(store_clone.mailbox(mailbox_id)?.remote_name))
            .await
            .unwrap();
    }
    for &mailbox_id in legacy_mailboxes.keys() {
        let store_clone = Arc::clone(&store);
        let _ = run_blocking(move || Ok(store_clone.mailbox(mailbox_id)?.remote_name))
            .await
            .unwrap();
    }
    let legacy_elapsed = legacy_start.elapsed();
    let legacy_reads = store.read_query_count() - legacy_reads_before;

    // Measure batched locate_on_server_with (includes remote_names reused by Move/Delete).
    let mut client = BenchLocateClient { uids_by_mailbox };
    let batched_reads_before = store.read_query_count();
    let batched_start = std::time::Instant::now();
    let (located, remote_names) = locate_on_server_with(&mut client, &store, &sources)
        .await
        .unwrap();
    for (mailbox_id, _mailbox_sources) in group_sources_by_mailbox(&located) {
        let _remote_name = remote_names.get(&mailbox_id).unwrap();
    }
    let batched_elapsed = batched_start.elapsed();
    let batched_reads = store.read_query_count() - batched_reads_before;

    eprintln!(
        "[BENCH locate_on_server 100 emails / 5 mailboxes] legacy={legacy_elapsed:?} ({legacy_reads} queries) vs batched={batched_elapsed:?} ({batched_reads} queries)"
    );

    assert_eq!(located.len(), 100);
    assert_eq!(remote_names.len(), 5);
    assert_eq!(legacy_reads, 110);
    assert_eq!(batched_reads, 2);
}

fn seed_cached_mailbox_with_older_uids(
    store: &Arc<Store>,
    mailbox: &Mailbox,
    older_count: u32,
    recent_count: u32,
    extra_unfetched_older: u32,
    now: i64,
    highest_modseq: Option<u64>,
) -> FakeMailbox {
    let mut mb = FakeMailbox {
        uid_validity: 1,
        uid_next: 2001 + recent_count,
        highest_modseq,
        ..Default::default()
    };
    let mut local_messages = Vec::with_capacity((older_count + recent_count) as usize);
    for uid in 1..=older_count {
        let received_at = now - 60 * ONE_DAY_MS;
        mb.messages.insert(
            uid,
            FakeMsg {
                uid,
                message_id: "old@x",
                received_at,
                flags: mail_model::Flags::default(),
            },
        );
        mb.modseqs.insert(uid, 50);
        local_messages.push(fetched_message(FetchedSummary {
            uid,
            flags: mail_model::Flags::default(),
            internal_date: Some(received_at),
            size: 64,
            header: format!("Message-ID: <old-{uid}@x>\r\nSubject: Old {uid}\r\n\r\n").into_bytes(),
            text: Vec::new(),
            preview: None,
            has_attachment: Some(false),
            has_calendar: None,
            body_parts: None,
        }));
    }
    // Optional unfetched older messages on the server (so server_total > local_uids.len()).
    for offset in 0..extra_unfetched_older {
        let uid = older_count + 1 + offset;
        let received_at = now - 60 * ONE_DAY_MS;
        mb.messages.insert(
            uid,
            FakeMsg {
                uid,
                message_id: "unfetched@x",
                received_at,
                flags: mail_model::Flags {
                    seen: true,
                    ..Default::default()
                },
            },
        );
        mb.modseqs.insert(uid, 50);
    }
    for offset in 0..recent_count {
        let uid = 2001 + offset;
        let received_at = now - ONE_DAY_MS;
        mb.messages.insert(
            uid,
            FakeMsg {
                uid,
                message_id: "recent@x",
                received_at,
                flags: mail_model::Flags::default(),
            },
        );
        mb.modseqs.insert(uid, 50);
        local_messages.push(fetched_message(FetchedSummary {
            uid,
            flags: mail_model::Flags::default(),
            internal_date: Some(received_at),
            size: 64,
            header: format!("Message-ID: <recent-{uid}@x>\r\nSubject: Recent {uid}\r\n\r\n")
                .into_bytes(),
            text: Vec::new(),
            preview: None,
            has_attachment: Some(false),
            has_calendar: None,
            body_parts: None,
        }));
    }
    store
        .insert_messages("alice", mailbox.id, &local_messages)
        .unwrap();
    let total = mb.messages.len() as u32;
    store
        .set_mailbox_counts(mailbox.id, total, older_count + recent_count)
        .unwrap();
    store
        .save_mailbox_sync_state(
            mailbox.id,
            &MailboxSyncState {
                uidvalidity: Some(1),
                uidnext: Some(mb.uid_next),
                highest_modseq,
                sync_since: Some(now - 30 * ONE_DAY_MS),
                synced_at: Some(now - 60_000),
            },
        )
        .unwrap();
    mb
}

#[tokio::test]
async fn condstore_incremental_sync_uses_single_changedsince_delta_for_1500_older_uids_and_applies_flags_and_deleted()
 {
    let (store, events, _, sent) = setup_fake_sync();
    let now = now_millis();
    let mut imap = FakeImap::new();
    imap.condstore = true;
    let mut mb = seed_cached_mailbox_with_older_uids(&store, &sent, 1500, 5, 0, now, Some(100));

    // Modify one older UID's flags, mark another older UID \Deleted, and mark one recent UID seen.
    // All other 1,498 older UIDs remain at modseq 50 and will be omitted by CHANGEDSINCE 100.
    mb.messages.get_mut(&10).unwrap().flags.seen = true;
    mb.messages.get_mut(&10).unwrap().flags.flagged = true;
    mb.modseqs.insert(10, 101);
    mb.messages.get_mut(&750).unwrap().flags.deleted = true;
    mb.modseqs.insert(750, 101);
    mb.messages.get_mut(&2001).unwrap().flags.seen = true;
    mb.modseqs.insert(2001, 101);
    mb.highest_modseq = Some(101);
    imap.mailboxes.insert("Sent".into(), mb);

    assert!(
        sync_mailbox_with(&mut imap, &store, &events, "alice", &sent, false, None)
            .await
            .unwrap()
    );

    // Zero per-chunk fetch_flags(..., None) calls; only the single 1:* CHANGEDSINCE 100 delta.
    assert_eq!(imap.fetch_flags_calls, vec![("1:*".into(), Some(100))]);

    let local_uids: HashSet<u32> = store.local_uids(sent.id).unwrap().into_iter().collect();
    // UID 750 (\Deleted) was removed; all 1,499 remaining older UIDs + 5 recent UIDs remain intact.
    assert!(!local_uids.contains(&750));
    assert!(local_uids.contains(&1));
    assert!(local_uids.contains(&10));
    assert!(local_uids.contains(&1500));
    assert_eq!(local_uids.len(), 1504);

    // Verify flag changes on older UID 10 and recent UID 2001 were applied.
    let threads = store
        .list_threads(
            mail_model::ThreadScope::Mailbox(sent.id),
            &mail_model::ThreadFilter::default(),
            None,
            None,
            2000,
        )
        .unwrap()
        .threads;
    let email_10 = threads
        .iter()
        .find(|t| t.latest.subject.as_deref() == Some("Old 10"))
        .unwrap();
    assert!(email_10.latest.is_seen);
    assert!(email_10.latest.is_flagged);
    let email_2001 = threads
        .iter()
        .find(|t| t.latest.subject.as_deref() == Some("Recent 2001"))
        .unwrap();
    assert!(email_2001.latest.is_seen);
    // Unchanged older UID 1 remains unseen and unflagged.
    let email_1 = threads
        .iter()
        .find(|t| t.latest.subject.as_deref() == Some("Old 1"))
        .unwrap();
    assert!(!email_1.latest.is_seen);
    assert!(!email_1.latest.is_flagged);
}

#[tokio::test]
async fn condstore_incremental_sync_round_trips_stay_constant_regardless_of_older_uid_count() {
    let run_with_older_count = |older_count: u32| async move {
        let (store, events, _, sent) = setup_fake_sync();
        let now = now_millis();
        let mut imap = FakeImap::new();
        imap.condstore = true;
        let mut mb =
            seed_cached_mailbox_with_older_uids(&store, &sent, older_count, 5, 0, now, Some(100));
        mb.messages.get_mut(&2001).unwrap().flags.seen = true;
        mb.modseqs.insert(2001, 101);
        mb.highest_modseq = Some(101);
        imap.mailboxes.insert("Sent".into(), mb);

        assert!(
            sync_mailbox_with(&mut imap, &store, &events, "alice", &sent, false, None)
                .await
                .unwrap()
        );
        (
            imap.status_calls,
            imap.select_calls,
            imap.search_since_calls,
            imap.fetch_flags_calls.len(),
            imap.fetch_flags_calls
                .iter()
                .filter(|(_, cs)| cs.is_none())
                .count(),
        )
    };

    let small = run_with_older_count(100).await;
    let large = run_with_older_count(1500).await;
    assert_eq!(small, (1, 1, 1, 1, 0));
    assert_eq!(large, (1, 1, 1, 1, 0));
}

#[tokio::test]
async fn condstore_older_uid_reconciliation_triggers_on_force_count_drop_and_periodic_interval() {
    let now = now_millis();

    // Case A: force == true with 1,500 older UIDs triggers 3-chunk reconciliation, removes vanished
    // UID 42, and yields to urgent commands after every 500-UID chunk.
    {
        let (store, events, _, sent) = setup_fake_sync();
        let mut imap = FakeImap::new();
        imap.condstore = true;
        let mut mb = seed_cached_mailbox_with_older_uids(&store, &sent, 1500, 5, 0, now, Some(100));
        // Vanish older UID 42 while adding a new recent UID 2006 so total stays 1505.
        mb.messages.remove(&42);
        mb.messages.insert(
            2006,
            FakeMsg {
                uid: 2006,
                message_id: "new-2006@x",
                received_at: now - ONE_DAY_MS,
                flags: mail_model::Flags::default(),
            },
        );
        mb.uid_next = 2007;
        mb.highest_modseq = Some(101);
        imap.mailboxes.insert("Sent".into(), mb);

        assert!(
            sync_mailbox_with(&mut imap, &store, &events, "alice", &sent, true, None)
                .await
                .unwrap()
        );
        let local_uids: HashSet<u32> = store.local_uids(sent.id).unwrap().into_iter().collect();
        assert!(!local_uids.contains(&42));
        assert!(local_uids.contains(&2006));
        let unconditioned: Vec<_> = imap
            .fetch_flags_calls
            .iter()
            .filter(|(_, cs)| cs.is_none())
            .collect();
        assert_eq!(unconditioned.len(), 3);
        // First 6 trace entries are the 3 older-UID chunks, each followed by yield_urgent.
        assert_eq!(
            &imap.flag_yield_trace[..6],
            &[
                "fetch_flags",
                "yield_urgent",
                "fetch_flags",
                "yield_urgent",
                "fetch_flags",
                "yield_urgent",
            ]
        );
    }

    // Case B: drop in server_total relative to previous_total (even while local_uids.len() <= server_total)
    // triggers reconciliation and removes vanished older UID 42.
    {
        let (store, events, _, sent) = setup_fake_sync();
        let mut imap = FakeImap::new();
        imap.condstore = true;
        // 100 local older + 50 unfetched older + 5 recent => previous_total = 155, local_count = 105.
        let mut mb = seed_cached_mailbox_with_older_uids(&store, &sent, 100, 5, 50, now, Some(100));
        // Vanish older UID 42 -> server_total drops to 154 (still > local_count 105).
        mb.messages.remove(&42);
        mb.highest_modseq = Some(101);
        imap.mailboxes.insert("Sent".into(), mb);

        assert!(
            sync_mailbox_with(&mut imap, &store, &events, "alice", &sent, false, None)
                .await
                .unwrap()
        );
        let local_uids: HashSet<u32> = store.local_uids(sent.id).unwrap().into_iter().collect();
        assert!(!local_uids.contains(&42));
        assert_eq!(
            imap.fetch_flags_calls
                .iter()
                .filter(|(_, cs)| cs.is_none())
                .count(),
            1
        );
    }

    // Case C: elapsed periodic interval triggers chunked reconciliation, removes vanished older UID 42,
    // and records the check so the next incremental sync skips unconditioned scans.
    {
        let (store, events, _, sent) = setup_fake_sync();
        let mut imap = FakeImap::new();
        imap.condstore = true;
        let mut mb = seed_cached_mailbox_with_older_uids(&store, &sent, 1500, 5, 0, now, Some(100));
        // Vanish older UID 42 while adding new UID 2006 so counts stay equal.
        mb.messages.remove(&42);
        mb.messages.insert(
            2006,
            FakeMsg {
                uid: 2006,
                message_id: "new-2006@x",
                received_at: now - ONE_DAY_MS,
                flags: mail_model::Flags::default(),
            },
        );
        mb.uid_next = 2007;
        mb.highest_modseq = Some(101);
        imap.mailboxes.insert("Sent".into(), mb);
        imap.older_uid_checked_at
            .insert(sent.id, now - OLDER_UID_RECONCILE_INTERVAL_MS - 1_000);

        assert!(
            sync_mailbox_with(&mut imap, &store, &events, "alice", &sent, false, None)
                .await
                .unwrap()
        );
        let local_uids: HashSet<u32> = store.local_uids(sent.id).unwrap().into_iter().collect();
        assert!(!local_uids.contains(&42));
        assert_eq!(
            imap.fetch_flags_calls
                .iter()
                .filter(|(_, cs)| cs.is_none())
                .count(),
            3
        );

        // Next incremental sync before interval elapses issues zero unconditioned fetch_flags calls.
        imap.fetch_flags_calls.clear();
        let mb = imap.mailboxes.get_mut("Sent").unwrap();
        mb.messages.get_mut(&2001).unwrap().flags.seen = true;
        mb.modseqs.insert(2001, 102);
        mb.highest_modseq = Some(102);
        assert!(
            sync_mailbox_with(&mut imap, &store, &events, "alice", &sent, false, None)
                .await
                .unwrap()
        );
        assert_eq!(imap.fetch_flags_calls, vec![("1:*".into(), Some(101))]);
    }
}

#[tokio::test]
async fn non_condstore_unifies_older_and_known_uids_and_yields_urgent_after_each_chunk() {
    let (store, events, _, sent) = setup_fake_sync();
    let now = now_millis();
    let mut imap = FakeImap::new();
    imap.condstore = false;
    // 700 older + 300 recent = 1,000 cached UIDs:
    // Separate scans would require ceil(700/500) + ceil(300/500) = 3 fetch_flags calls;
    // the unified pass packs them into exactly ceil(1000/500) = 2 chunks.
    let mut mb = seed_cached_mailbox_with_older_uids(&store, &sent, 700, 300, 0, now, None);

    // Expunge older UID 15, mark older UID 30 and known UID 2020 \Deleted,
    // and update flags on older UID 50 and known UID 2010.
    mb.messages.remove(&15);
    mb.messages.get_mut(&30).unwrap().flags.deleted = true;
    mb.messages.get_mut(&50).unwrap().flags.flagged = true;
    mb.messages.get_mut(&2010).unwrap().flags.seen = true;
    mb.messages.get_mut(&2020).unwrap().flags.deleted = true;
    imap.mailboxes.insert("Sent".into(), mb);

    assert!(
        sync_mailbox_with(&mut imap, &store, &events, "alice", &sent, true, None)
            .await
            .unwrap()
    );

    assert_eq!(imap.fetch_flags_calls.len(), 2);
    assert!(imap.fetch_flags_calls.iter().all(|(_, cs)| cs.is_none()));
    assert_eq!(
        imap.flag_yield_trace,
        vec!["fetch_flags", "yield_urgent", "fetch_flags", "yield_urgent",]
    );

    let local_uids: HashSet<u32> = store.local_uids(sent.id).unwrap().into_iter().collect();
    assert!(!local_uids.contains(&15));
    assert!(!local_uids.contains(&30));
    assert!(!local_uids.contains(&2020));
    assert_eq!(local_uids.len(), 997);

    let threads = store
        .list_threads(
            mail_model::ThreadScope::Mailbox(sent.id),
            &mail_model::ThreadFilter::default(),
            None,
            None,
            1500,
        )
        .unwrap()
        .threads;
    let email_50 = threads
        .iter()
        .find(|t| t.latest.subject.as_deref() == Some("Old 50"))
        .unwrap();
    assert!(email_50.latest.is_flagged);
    let email_2010 = threads
        .iter()
        .find(|t| t.latest.subject.as_deref() == Some("Recent 2010"))
        .unwrap();
    assert!(email_2010.latest.is_seen);
}

#[test]
fn select_remote_search_mailboxes_filters_non_selectable_and_synced_empty_but_keeps_never_synced() {
    let store = crate::test_support::store();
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
                    remote_name: "Sent".into(),
                    name: "Sent".into(),
                    depth: 0,
                    role: Some(MailboxRole::Sent),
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
                RemoteMailbox {
                    remote_name: "Junk".into(),
                    name: "Junk".into(),
                    depth: 0,
                    role: Some(MailboxRole::Junk),
                    selectable: true,
                },
                RemoteMailbox {
                    remote_name: "Container".into(),
                    name: "Container".into(),
                    depth: 0,
                    role: None,
                    selectable: false,
                },
                RemoteMailbox {
                    remote_name: "SyncedEmpty".into(),
                    name: "SyncedEmpty".into(),
                    depth: 0,
                    role: None,
                    selectable: true,
                },
                RemoteMailbox {
                    remote_name: "NeverSyncedZero".into(),
                    name: "NeverSyncedZero".into(),
                    depth: 0,
                    role: None,
                    selectable: true,
                },
                RemoteMailbox {
                    remote_name: "SyncedPopulated".into(),
                    name: "SyncedPopulated".into(),
                    depth: 0,
                    role: None,
                    selectable: true,
                },
            ],
        )
        .unwrap();

    let by_name = |name: &str| {
        store
            .list_mailboxes(Some("alice"))
            .unwrap()
            .into_iter()
            .find(|m| m.remote_name == name)
            .unwrap()
    };

    let synced_empty = by_name("SyncedEmpty");
    let synced_populated = by_name("SyncedPopulated");
    let container = by_name("Container");
    let never_synced = by_name("NeverSyncedZero");
    let inbox = by_name("INBOX");

    let synced_state = MailboxSyncState {
        synced_at: Some(now_millis()),
        ..Default::default()
    };
    store
        .save_mailbox_sync_state(synced_empty.id, &synced_state)
        .unwrap();
    store.set_mailbox_total_count(synced_empty.id, 0).unwrap();

    store
        .save_mailbox_sync_state(synced_populated.id, &synced_state)
        .unwrap();
    store
        .set_mailbox_total_count(synced_populated.id, 12)
        .unwrap();

    store
        .save_mailbox_sync_state(inbox.id, &synced_state)
        .unwrap();
    store.set_mailbox_total_count(inbox.id, 5).unwrap();

    let mailboxes = store.list_mailboxes(Some("alice")).unwrap();
    let synced_ids = store.synced_mailbox_ids("alice").unwrap();
    assert!(synced_ids.contains(&synced_empty.id));
    assert!(synced_ids.contains(&synced_populated.id));
    assert!(!synced_ids.contains(&never_synced.id));

    // Unscoped: excludes Container (non-selectable), SyncedEmpty (synced with total_count == 0),
    // Trash, Junk; keeps NeverSyncedZero (total_count == 0, synced_at == None) and preserves priority order.
    let selected = select_remote_search_mailboxes(&mailboxes, &[], &synced_ids);
    let selected_names: Vec<&str> = selected.iter().map(|m| m.remote_name.as_str()).collect();
    assert_eq!(
        selected_names,
        vec![
            "INBOX",
            "Sent",
            "Archive",
            "Drafts",
            "NeverSyncedZero",
            "SyncedPopulated",
        ]
    );

    // Scoped: also excludes non-selectable and synced-empty folders while keeping never-synced.
    let scoped = select_remote_search_mailboxes(
        &mailboxes,
        &[container.id, synced_empty.id, never_synced.id],
        &synced_ids,
    );
    let scoped_names: Vec<&str> = scoped.iter().map(|m| m.remote_name.as_str()).collect();
    assert_eq!(scoped_names, vec!["NeverSyncedZero"]);

    // Single-folder All mailbox behavior preserved.
    let all_mail = Mailbox {
        id: 999,
        account_id: "alice".into(),
        remote_name: "[Gmail]/All Mail".into(),
        name: "All Mail".into(),
        depth: 1,
        parent_id: None,
        role: Some(MailboxRole::All),
        selectable: true,
        total_count: 100,
        unread_count: 2,
        remote_unfetched_unread: 0,
        sync_in_background: false,
        notify_new_mail: false,
    };
    let mut with_all = mailboxes.clone();
    with_all.push(all_mail.clone());
    let selected_all = select_remote_search_mailboxes(&with_all, &[], &synced_ids);
    assert_eq!(selected_all.len(), 1);
    assert_eq!(selected_all[0].remote_name, "[Gmail]/All Mail");

    // Synced empty All mailbox returns empty without falling through to multi-folder scan.
    let mut empty_all = all_mail;
    empty_all.total_count = 0;
    let mut with_empty_all = mailboxes;
    with_empty_all.push(empty_all.clone());
    let mut synced_with_all = synced_ids;
    synced_with_all.insert(empty_all.id);
    let selected_empty_all = select_remote_search_mailboxes(&with_empty_all, &[], &synced_with_all);
    assert!(selected_empty_all.is_empty());
}

#[tokio::test]
async fn remote_search_stops_after_filling_global_summary_budget() {
    let store = crate::test_support::store();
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
                    remote_name: "Sent".into(),
                    name: "Sent".into(),
                    depth: 0,
                    role: Some(MailboxRole::Sent),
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
                    remote_name: "Custom".into(),
                    name: "Custom".into(),
                    depth: 0,
                    role: None,
                    selectable: true,
                },
            ],
        )
        .unwrap();
    let events = Events::default();
    let synced_ids = store.synced_mailbox_ids("alice").unwrap();
    let mailboxes = store.list_mailboxes(Some("alice")).unwrap();
    let targets = select_remote_search_mailboxes(&mailboxes, &[], &synced_ids);
    assert_eq!(targets.len(), 4);

    let now = now_millis();
    let mut imap = FakeImap::new();
    for (folder_idx, mailbox) in targets.iter().enumerate() {
        let mut mb = FakeMailbox {
            uid_validity: 1,
            uid_next: 100,
            ..Default::default()
        };
        for uid in 1..=30u32 {
            let mid: &'static str =
                Box::leak(format!("budget-f{folder_idx}-{uid}@example.com").into_boxed_str());
            mb.messages.insert(
                uid,
                FakeMsg {
                    uid,
                    message_id: mid,
                    received_at: now - 60 * ONE_DAY_MS + uid as i64 * 1000,
                    flags: mail_model::Flags::default(),
                },
            );
        }
        imap.mailboxes.insert(mailbox.remote_name.clone(), mb);
    }

    let parsed = ParsedSearchQuery::parse("Test");
    let inserted = search_remote_mailboxes_with(
        &mut imap,
        &store,
        &events,
        "alice",
        &targets,
        &parsed,
        50,
        || false,
    )
    .await
    .unwrap();

    // Global budget of 50: 30 from INBOX + 20 from Sent = 50; Archive and Custom are never searched.
    assert_eq!(inserted, 50);
    assert_eq!(imap.fetched_summary_uids.len(), 50);
    assert_eq!(imap.searched_mailboxes, vec!["INBOX", "Sent"]);
}

#[tokio::test]
async fn remote_search_cancellation_stops_before_next_mailbox_and_before_next_batch() {
    struct CancellingImap {
        inner: FakeImap,
        drop_after_yields: usize,
        yields_seen: usize,
        reply_rx: Option<oneshot::Receiver<Result<u32>>>,
    }

    impl MailboxSyncClient for CancellingImap {
        fn known_condstore(&self) -> Option<bool> {
            self.inner.known_condstore()
        }
        async fn status(&mut self, remote_name: &str) -> Result<(MailboxStatus, bool)> {
            self.inner.status(remote_name).await
        }
        async fn select(&mut self, remote_name: &str) -> Result<(MailboxStatus, bool)> {
            self.inner.select(remote_name).await
        }
        async fn internal_date(&mut self, remote_name: &str, sequence: u32) -> Result<Option<i64>> {
            self.inner.internal_date(remote_name, sequence).await
        }
        async fn search_since(&mut self, remote_name: &str, since_millis: i64) -> Result<Vec<u32>> {
            self.inner.search_since(remote_name, since_millis).await
        }
        async fn search_unseen(&mut self, remote_name: &str) -> Result<Vec<u32>> {
            self.inner.search_unseen(remote_name).await
        }
        async fn search_messages(
            &mut self,
            remote_name: &str,
            query: &ParsedSearchQuery,
        ) -> Result<Vec<u32>> {
            self.inner.search_messages(remote_name, query).await
        }
        async fn fetch_summaries(
            &mut self,
            remote_name: &str,
            uids: &[u32],
        ) -> Result<Vec<FetchedSummary>> {
            self.inner.fetch_summaries(remote_name, uids).await
        }
        async fn fetch_flags(
            &mut self,
            remote_name: &str,
            set: &str,
            changed_since: Option<u64>,
        ) -> Result<Vec<FlagUpdate>> {
            self.inner
                .fetch_flags(remote_name, set, changed_since)
                .await
        }
        async fn fetch_has_attachments(
            &mut self,
            remote_name: &str,
            uids: &[u32],
        ) -> Result<Vec<(u32, bool)>> {
            self.inner.fetch_has_attachments(remote_name, uids).await
        }
        async fn yield_urgent_non_search(&mut self) {
            self.yields_seen += 1;
            if self.yields_seen >= self.drop_after_yields {
                self.reply_rx.take();
            }
        }
    }

    // Part 1: Cancellation between mailboxes stops before searching Sent.
    let (store, events, inbox, sent) = setup_fake_sync();
    let now = now_millis();
    let mut inner = FakeImap::new();
    for (name, prefix) in [("INBOX", "i"), ("Sent", "s")] {
        let mut mb = FakeMailbox {
            uid_validity: 1,
            uid_next: 20,
            ..Default::default()
        };
        for uid in 1..=5u32 {
            let mid: &'static str =
                Box::leak(format!("cancel-{prefix}-{uid}@example.com").into_boxed_str());
            mb.messages.insert(
                uid,
                FakeMsg {
                    uid,
                    message_id: mid,
                    received_at: now - 60 * ONE_DAY_MS + uid as i64 * 1000,
                    flags: mail_model::Flags::default(),
                },
            );
        }
        inner.mailboxes.insert(name.into(), mb);
    }
    let (reply_tx, reply_rx) = oneshot::channel::<Result<u32>>();
    let mut client = CancellingImap {
        inner,
        drop_after_yields: 1,
        yields_seen: 0,
        reply_rx: Some(reply_rx),
    };
    let parsed = ParsedSearchQuery::parse("Test");
    let inserted = search_remote_mailboxes_with(
        &mut client,
        &store,
        &events,
        "alice",
        &[inbox.clone(), sent],
        &parsed,
        50,
        || reply_tx.is_closed(),
    )
    .await
    .unwrap();
    assert_eq!(inserted, 5);
    assert_eq!(client.inner.searched_mailboxes, vec!["INBOX"]);
    assert_eq!(client.inner.fetched_summary_uids.len(), 5);

    // Part 2: Cancellation between summary batches stops before batch 2.
    let (store2, events2, inbox2, _) = setup_fake_sync();
    let mut inner2 = FakeImap::new();
    let mut mb2 = FakeMailbox {
        uid_validity: 1,
        uid_next: 200,
        ..Default::default()
    };
    for uid in 1..=120u32 {
        let mid: &'static str =
            Box::leak(format!("cancel-batch-{uid}@example.com").into_boxed_str());
        mb2.messages.insert(
            uid,
            FakeMsg {
                uid,
                message_id: mid,
                received_at: now - 60 * ONE_DAY_MS + uid as i64 * 1000,
                flags: mail_model::Flags::default(),
            },
        );
    }
    inner2.mailboxes.insert("INBOX".into(), mb2);
    let (reply_tx2, reply_rx2) = oneshot::channel::<Result<u32>>();
    let mut client2 = CancellingImap {
        inner: inner2,
        drop_after_yields: 1,
        yields_seen: 0,
        reply_rx: Some(reply_rx2),
    };
    let inserted2 = search_remote_mailboxes_with(
        &mut client2,
        &store2,
        &events2,
        "alice",
        std::slice::from_ref(&inbox2),
        &parsed,
        120,
        || reply_tx2.is_closed(),
    )
    .await
    .unwrap();
    assert_eq!(inserted2, FETCH_BATCH_SIZE as u32);
    assert_eq!(client2.inner.fetched_summary_uids.len(), FETCH_BATCH_SIZE);
}

#[tokio::test]
async fn remote_search_yields_to_fetch_body_and_drain_operations_between_folders_without_reentering_search()
 {
    let store = crate::test_support::store();
    let account = crate::test_support::account("alice");
    store.insert_account(&account).unwrap();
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
    let events = Events::default();
    let mailboxes = store.list_mailboxes(Some("alice")).unwrap();
    let inbox = mailboxes
        .iter()
        .find(|m| m.remote_name == "INBOX")
        .unwrap()
        .clone();
    let sent = mailboxes
        .iter()
        .find(|m| m.remote_name == "Sent")
        .unwrap()
        .clone();
    let archive = mailboxes
        .iter()
        .find(|m| m.remote_name == "Archive")
        .unwrap()
        .clone();

    // Seed one local email with a cached body so FetchBody completes immediately via SQLite.
    let now = now_millis();
    let cached_msg = fetched_message(FetchedSummary {
        uid: 999,
        flags: mail_model::Flags::default(),
        internal_date: Some(now - ONE_DAY_MS),
        size: 128,
        header: b"Message-ID: <cached-body@example.com>\r\nSubject: Cached\r\n\r\n".to_vec(),
        text: Vec::new(),
        preview: Some("cached".into()),
        has_attachment: Some(false),
        has_calendar: None,
        body_parts: None,
    });
    store
        .insert_messages("alice", inbox.id, &[cached_msg])
        .unwrap();
    let thread_page = store
        .list_threads(
            mail_model::ThreadScope::Mailbox(inbox.id),
            &mail_model::ThreadFilter::default(),
            None,
            None,
            10,
        )
        .unwrap();
    let cached_email_id = store
        .thread_emails(thread_page.threads[0].thread_id, Some(inbox.id))
        .unwrap()[0]
        .id;
    store
        .save_body(
            cached_email_id,
            &RenderedBody {
                html: Some("<p>hello</p>".into()),
                text: "hello".into(),
                bcc: Vec::new(),
                has_remote_content: false,
                attachments: Vec::new(),
                unsubscribe: None,
                calendar: None,
                sender_auth: None,
            },
        )
        .unwrap();

    // Enqueue a due operation that completes without network I/O when DrainOperations runs.
    let op = Operation::Delete {
        sources: Vec::new(),
    };
    operations::enqueue(&store, "alice", &op).unwrap();
    assert_eq!(store.due_operations("alice", i64::MAX).unwrap().len(), 1);

    let (cmd_tx, cmd_rx) = mpsc::unbounded_channel();
    let worker = Worker::new(
        account,
        Arc::new(RwLock::new(Some("secret".into()))),
        Arc::new(RwLock::new(None)),
        TokenCache::default(),
        Arc::clone(&store),
        events.clone(),
        cmd_rx,
        Arc::new(Semaphore::new(crate::BACKGROUND_BLOCKING_PERMITS)),
    );

    let mut inner = FakeImap::new();
    for (name, prefix) in [("INBOX", "i"), ("Sent", "s"), ("Archive", "a")] {
        let mut mb = FakeMailbox {
            uid_validity: 1,
            uid_next: 10,
            ..Default::default()
        };
        let mid: &'static str = Box::leak(format!("yield-{prefix}-1@example.com").into_boxed_str());
        mb.messages.insert(
            1,
            FakeMsg {
                uid: 1,
                message_id: mid,
                received_at: now - 60 * ONE_DAY_MS,
                flags: mail_model::Flags::default(),
            },
        );
        inner.mailboxes.insert(name.into(), mb);
    }

    struct YieldingWorkerImap {
        inner: FakeImap,
        worker: Worker,
        cmd_tx: mpsc::UnboundedSender<Command>,
        cached_email_id: i64,
        body_rx: Option<oneshot::Receiver<Result<RenderedBody>>>,
        nested_search_rx: Option<oneshot::Receiver<Result<u32>>>,
        body_ready_before_sent: bool,
        ops_drained_before_sent: bool,
        nested_search_deferred_before_sent: bool,
    }

    impl MailboxSyncClient for YieldingWorkerImap {
        fn known_condstore(&self) -> Option<bool> {
            self.inner.known_condstore()
        }
        async fn status(&mut self, remote_name: &str) -> Result<(MailboxStatus, bool)> {
            self.inner.status(remote_name).await
        }
        async fn select(&mut self, remote_name: &str) -> Result<(MailboxStatus, bool)> {
            self.inner.select(remote_name).await
        }
        async fn internal_date(&mut self, remote_name: &str, sequence: u32) -> Result<Option<i64>> {
            self.inner.internal_date(remote_name, sequence).await
        }
        async fn search_since(&mut self, remote_name: &str, since_millis: i64) -> Result<Vec<u32>> {
            self.inner.search_since(remote_name, since_millis).await
        }
        async fn search_unseen(&mut self, remote_name: &str) -> Result<Vec<u32>> {
            self.inner.search_unseen(remote_name).await
        }
        async fn search_messages(
            &mut self,
            remote_name: &str,
            query: &ParsedSearchQuery,
        ) -> Result<Vec<u32>> {
            if remote_name == "INBOX" {
                let (body_tx, body_rx) = oneshot::channel();
                self.body_rx = Some(body_rx);
                self.cmd_tx
                    .send(Command::FetchBody {
                        email_id: self.cached_email_id,
                        reply: body_tx,
                    })
                    .unwrap();
                self.cmd_tx.send(Command::DrainOperations).unwrap();
                let (search_tx, search_rx) = oneshot::channel();
                self.nested_search_rx = Some(search_rx);
                self.cmd_tx
                    .send(Command::SearchRemote {
                        query: "nested".into(),
                        mailbox_ids: Vec::new(),
                        max_total: 10,
                        reply: search_tx,
                    })
                    .unwrap();
            } else if remote_name == "Sent" {
                if let Some(rx) = self.body_rx.as_mut()
                    && let Ok(Ok(rendered)) = rx.try_recv()
                {
                    self.body_ready_before_sent = rendered.text == "hello";
                }
                self.ops_drained_before_sent = self
                    .worker
                    .store
                    .due_operations("alice", i64::MAX)
                    .unwrap()
                    .is_empty();
                self.nested_search_deferred_before_sent = self
                    .worker
                    .deferred
                    .iter()
                    .any(|cmd| matches!(cmd, Command::SearchRemote { .. }));
            }
            self.inner.search_messages(remote_name, query).await
        }
        async fn fetch_summaries(
            &mut self,
            remote_name: &str,
            uids: &[u32],
        ) -> Result<Vec<FetchedSummary>> {
            self.inner.fetch_summaries(remote_name, uids).await
        }
        async fn fetch_flags(
            &mut self,
            remote_name: &str,
            set: &str,
            changed_since: Option<u64>,
        ) -> Result<Vec<FlagUpdate>> {
            self.inner
                .fetch_flags(remote_name, set, changed_since)
                .await
        }
        async fn fetch_has_attachments(
            &mut self,
            remote_name: &str,
            uids: &[u32],
        ) -> Result<Vec<(u32, bool)>> {
            self.inner.fetch_has_attachments(remote_name, uids).await
        }
        async fn yield_urgent_non_search(&mut self) {
            self.worker.serve_urgent_non_search().await;
        }
    }

    let mut client = YieldingWorkerImap {
        inner,
        worker,
        cmd_tx,
        cached_email_id,
        body_rx: None,
        nested_search_rx: None,
        body_ready_before_sent: false,
        ops_drained_before_sent: false,
        nested_search_deferred_before_sent: false,
    };

    let parsed = ParsedSearchQuery::parse("Test");
    let inserted = search_remote_mailboxes_with(
        &mut client,
        &store,
        &events,
        "alice",
        &[inbox, sent, archive],
        &parsed,
        50,
        || false,
    )
    .await
    .unwrap();

    assert_eq!(inserted, 3);
    assert!(
        client.body_ready_before_sent,
        "expected FetchBody to complete between INBOX and Sent"
    );
    assert!(
        client.ops_drained_before_sent,
        "expected DrainOperations to execute between INBOX and Sent"
    );
    assert!(
        client.nested_search_deferred_before_sent,
        "expected queued SearchRemote to be deferred instead of re-entering recursively"
    );
}

#[tokio::test]
async fn bench_remote_search_30_mailboxes_filtering_and_global_budget() {
    let store = crate::test_support::store();
    store
        .insert_account(&crate::test_support::account("alice"))
        .unwrap();

    // 30 mailboxes (no All mailbox):
    // - 15 searchable folders with 20 matching messages each (300 matches total)
    // - 8 non-selectable container folders
    // - 7 synced empty folders (total_count == 0, synced_at.is_some())
    let mut remote_mailboxes = Vec::with_capacity(30);
    remote_mailboxes.push(RemoteMailbox {
        remote_name: "INBOX".into(),
        name: "INBOX".into(),
        depth: 0,
        role: Some(MailboxRole::Inbox),
        selectable: true,
    });
    remote_mailboxes.push(RemoteMailbox {
        remote_name: "Sent".into(),
        name: "Sent".into(),
        depth: 0,
        role: Some(MailboxRole::Sent),
        selectable: true,
    });
    remote_mailboxes.push(RemoteMailbox {
        remote_name: "Archive".into(),
        name: "Archive".into(),
        depth: 0,
        role: Some(MailboxRole::Archive),
        selectable: true,
    });
    for i in 0..12 {
        remote_mailboxes.push(RemoteMailbox {
            remote_name: format!("Projects/P{i:02}"),
            name: format!("P{i:02}"),
            depth: 1,
            role: None,
            selectable: true,
        });
    }
    for i in 0..8 {
        remote_mailboxes.push(RemoteMailbox {
            remote_name: format!("Container{i:02}"),
            name: format!("Container{i:02}"),
            depth: 0,
            role: None,
            selectable: false,
        });
    }
    for i in 0..7 {
        remote_mailboxes.push(RemoteMailbox {
            remote_name: format!("EmptySynced{i:02}"),
            name: format!("EmptySynced{i:02}"),
            depth: 0,
            role: None,
            selectable: true,
        });
    }
    assert_eq!(remote_mailboxes.len(), 30);
    store.replace_mailboxes("alice", &remote_mailboxes).unwrap();

    let synced_state = MailboxSyncState {
        synced_at: Some(now_millis()),
        ..Default::default()
    };
    let all_mailboxes = store.list_mailboxes(Some("alice")).unwrap();
    let now = now_millis();
    let mut populated_names = HashSet::new();
    let mut non_selectable_or_empty_names = HashSet::new();

    for mb in &all_mailboxes {
        if mb.remote_name.starts_with("EmptySynced") {
            store.save_mailbox_sync_state(mb.id, &synced_state).unwrap();
            store.set_mailbox_total_count(mb.id, 0).unwrap();
            non_selectable_or_empty_names.insert(mb.remote_name.clone());
        } else if !mb.selectable {
            non_selectable_or_empty_names.insert(mb.remote_name.clone());
        } else {
            store.save_mailbox_sync_state(mb.id, &synced_state).unwrap();
            store.set_mailbox_total_count(mb.id, 20).unwrap();
            populated_names.insert(mb.remote_name.clone());
        }
    }

    let build_imap = || {
        let mut imap = FakeImap::new();
        for (folder_idx, mb) in all_mailboxes.iter().enumerate() {
            let mut fake = FakeMailbox {
                uid_validity: 1,
                uid_next: 50,
                ..Default::default()
            };
            if populated_names.contains(&mb.remote_name) {
                for uid in 1..=20u32 {
                    let mid: &'static str = Box::leak(
                        format!("bench-f{folder_idx}-{uid}@example.com").into_boxed_str(),
                    );
                    fake.messages.insert(
                        uid,
                        FakeMsg {
                            uid,
                            message_id: mid,
                            received_at: now - 60 * ONE_DAY_MS + uid as i64 * 1000,
                            flags: mail_model::Flags::default(),
                        },
                    );
                }
            }
            imap.mailboxes.insert(mb.remote_name.clone(), fake);
        }
        imap
    };

    let parsed = ParsedSearchQuery::parse("Test");
    let events = Events::default();

    // Baseline simulation: unfiltered 30 mailboxes, per-mailbox cap of 50 (no global cap).
    let mut baseline_imap = build_imap();
    let mut baseline_search_calls = 0usize;
    let mut baseline_fetched = 0usize;
    for mb in &all_mailboxes {
        let uids = baseline_imap
            .search_messages(&mb.remote_name, &parsed)
            .await
            .unwrap();
        baseline_search_calls += 1;
        let to_fetch: Vec<u32> = uids.into_iter().take(50).collect();
        if !to_fetch.is_empty() {
            let _ = baseline_imap
                .fetch_summaries(&mb.remote_name, &to_fetch)
                .await
                .unwrap();
            baseline_fetched += to_fetch.len();
        }
    }

    // Optimized path: select_remote_search_mailboxes + global budget of 50.
    let synced_ids = store.synced_mailbox_ids("alice").unwrap();
    let refreshed_mailboxes = store.list_mailboxes(Some("alice")).unwrap();
    let targets = select_remote_search_mailboxes(&refreshed_mailboxes, &[], &synced_ids);
    assert_eq!(targets.len(), 15);

    let mut optimized_imap = build_imap();
    let inserted = search_remote_mailboxes_with(
        &mut optimized_imap,
        &store,
        &events,
        "alice",
        &targets,
        &parsed,
        50,
        || false,
    )
    .await
    .unwrap();

    let optimized_search_calls = optimized_imap.searched_mailboxes.len();
    let optimized_fetched = optimized_imap.fetched_summary_uids.len();

    eprintln!(
        "[bench] 30-mailbox remote search (50% empty/non-selectable): baseline=(search_calls={baseline_search_calls}, fetched_summaries={baseline_fetched}), optimized=(search_calls={optimized_search_calls}, fetched_summaries={optimized_fetched})"
    );

    // Zero SELECT / UID SEARCH calls on non-selectable or synced-empty folders.
    assert!(
        optimized_imap
            .searched_mailboxes
            .iter()
            .all(|name| !non_selectable_or_empty_names.contains(name)),
        "unexpected search on non-selectable or synced-empty folder: {:?}",
        optimized_imap.searched_mailboxes
    );
    // Bounded global summary fetches and strictly fewer IMAP search calls.
    assert_eq!(inserted, 50);
    assert_eq!(optimized_fetched, 50);
    assert!(optimized_fetched < baseline_fetched);
    assert!(optimized_search_calls < baseline_search_calls);
    assert_eq!(optimized_search_calls, 3);
}

#[test]
fn drain_operations_offloads_outbox_failures_and_counts_under_write_lock_contention() {
    use std::sync::mpsc as std_mpsc;
    use std::time::Instant;

    let runtime = tokio::runtime::Builder::new_multi_thread()
        .worker_threads(2)
        .max_blocking_threads(16)
        .enable_all()
        .build()
        .unwrap();

    let store = crate::test_support::store();
    let account = crate::test_support::account("alice");
    store.insert_account(&account).unwrap();

    // 1. Unreadable send operation (triggers immediate fail_operation + emit_outbox_failed_raw).
    let unreadable_id = store
        .enqueue_operation("alice", "send", "{not valid json", &[], 0)
        .unwrap();

    // 2. Legacy send operation (subject: None, raw in operation_blob) with invalid envelope_from
    //    so proto_smtp::send returns terminal Error::InvalidInput without network I/O.
    let legacy_payload = serde_json::to_string(&Operation::Send {
        raw: String::new(),
        envelope_from: "not-an-address".into(),
        recipients: vec!["dave@example.com".into()],
        subject: None,
        state: operations::SendState::Queued,
        scheduled_at: None,
        message_id: None,
        follow_up_at: None,
    })
    .unwrap();
    let legacy_send_id = store
        .enqueue_operation_with_blob(
            "alice",
            "send",
            &legacy_payload,
            b"From: alice@example.com\r\nTo: dave@example.com\r\nSubject: Legacy Failed Send\r\n\r\nbody\r\n",
            &[],
            0,
        )
        .unwrap();

    let events = Events::default();
    let (event_tx, event_rx) = std_mpsc::channel();
    events.set_sink(Arc::new(move |event| {
        let _ = event_tx.send(event);
    }));

    let make_worker = || {
        let (_tx, rx) = mpsc::unbounded_channel();
        Worker::new(
            account.clone(),
            Arc::new(RwLock::new(Some("secret".into()))),
            Arc::new(RwLock::new(None)),
            TokenCache::default(),
            store.clone(),
            events.clone(),
            rx,
            Arc::new(Semaphore::new(crate::BACKGROUND_BLOCKING_PERMITS)),
        )
    };

    // Hold SQLite's writer lock on a dedicated OS thread while two concurrent drain_operations
    // tasks run on a 2-thread Tokio runtime.
    let (lock_acquired_tx, lock_acquired_rx) = std_mpsc::channel();
    let (release_lock_tx, release_lock_rx) = std_mpsc::channel();
    let lock_store = store.clone();
    let locker = std::thread::spawn(move || {
        lock_store
            .write_tx(|_tx| {
                let _ = lock_acquired_tx.send(());
                let _ = release_lock_rx.recv();
                Ok(())
            })
            .unwrap();
    });
    lock_acquired_rx.recv().unwrap();

    let mut worker1 = make_worker();
    let mut worker2 = make_worker();
    runtime.block_on(async {
        let task1 = tokio::spawn(async move { worker1.drain_operations().await });
        let task2 = tokio::spawn(async move { worker2.drain_operations().await });

        tokio::task::yield_now().await;

        let probe_start = Instant::now();
        for _ in 0..5 {
            tokio::time::sleep(Duration::from_millis(10)).await;
        }
        let probe_elapsed = probe_start.elapsed();

        let _ = release_lock_tx.send(());
        task1.await.unwrap().unwrap();
        task2.await.unwrap().unwrap();

        assert!(
            probe_elapsed < Duration::from_millis(150),
            "2-thread Tokio runtime stalled during drain_operations under write lock ({probe_elapsed:?})"
        );
    });
    locker.join().unwrap();

    let mut emitted = Vec::new();
    let deadline = Instant::now() + Duration::from_secs(2);
    while Instant::now() < deadline {
        let remaining = deadline.saturating_duration_since(Instant::now());
        match event_rx.recv_timeout(remaining.min(Duration::from_millis(200))) {
            Ok(event) => {
                emitted.push(event);
                if emitted.iter().any(|e| {
                    matches!(
                        e,
                        CoreEvent::OutboxChanged {
                            failed_op_id: Some(id),
                            ..
                        } if *id == legacy_send_id
                    )
                }) {
                    break;
                }
            }
            Err(_) => break,
        }
    }
    let unreadable_event = emitted.iter().find(|event| {
        matches!(
            event,
            CoreEvent::OutboxChanged {
                failed_op_id: Some(id),
                ..
            } if *id == unreadable_id
        )
    });
    assert_eq!(
        unreadable_event,
        Some(&CoreEvent::OutboxChanged {
            account_id: Some("alice".into()),
            failed_count: 1,
            failed_op_id: Some(unreadable_id),
            failed_subject: None,
            failed_recipient: None,
            error_message: Some("unreadable operation".into()),
        }),
        "missing or mismatched unreadable send failure event in {emitted:?}"
    );

    // Terminal send failure must emit OpFailed before OutboxChanged with resolved legacy subject.
    let op_failed_pos = emitted
        .iter()
        .position(|event| matches!(event, CoreEvent::OpFailed { account_id, .. } if account_id == "alice"))
        .expect("expected CoreEvent::OpFailed for terminal send failure");
    let legacy_failed_pos = emitted
        .iter()
        .position(|event| {
            matches!(
                event,
                CoreEvent::OutboxChanged {
                    failed_op_id: Some(id),
                    ..
                } if *id == legacy_send_id
            )
        })
        .expect("expected CoreEvent::OutboxChanged for legacy send failure");
    assert!(
        op_failed_pos < legacy_failed_pos,
        "CoreEvent::OpFailed must precede CoreEvent::OutboxChanged: {emitted:?}"
    );
    match &emitted[legacy_failed_pos] {
        CoreEvent::OutboxChanged {
            account_id,
            failed_count,
            failed_op_id,
            failed_subject,
            failed_recipient,
            error_message,
        } => {
            assert_eq!(account_id.as_deref(), Some("alice"));
            assert_eq!(*failed_count, 2);
            assert_eq!(*failed_op_id, Some(legacy_send_id));
            assert_eq!(failed_subject.as_deref(), Some("Legacy Failed Send"));
            assert_eq!(failed_recipient.as_deref(), Some("dave@example.com"));
            assert!(error_message.as_deref().is_some_and(|m| !m.is_empty()));
        }
        other => panic!("unexpected event: {other:?}"),
    }
}

#[test]
fn emit_pending_saved_drafts_offloads_to_bg_blocking_and_preserves_order() {
    use std::sync::atomic::{AtomicBool, Ordering};
    use std::time::Instant;

    let runtime = tokio::runtime::Builder::new_multi_thread()
        .worker_threads(2)
        .max_blocking_threads(16)
        .enable_all()
        .build()
        .unwrap();

    let store = crate::test_support::store();
    let account = crate::test_support::account("alice");
    store.insert_account(&account).unwrap();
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
                    remote_name: "Drafts".into(),
                    name: "Drafts".into(),
                    depth: 0,
                    role: Some(MailboxRole::Drafts),
                    selectable: true,
                },
            ],
        )
        .unwrap();
    let drafts = store
        .mailbox_by_role("alice", MailboxRole::Drafts)
        .unwrap()
        .unwrap();

    let now = now_millis();
    for (uid, mid) in [(10, "draft-1@example.com"), (11, "draft-2@example.com")] {
        let msg = fetched_message(FetchedSummary {
            uid,
            flags: mail_model::Flags::default(),
            internal_date: Some(now),
            size: 64,
            header: format!("Message-ID: <{mid}>\r\nSubject: Draft {uid}\r\n\r\n").into_bytes(),
            text: Vec::new(),
            preview: None,
            has_attachment: Some(false),
            has_calendar: None,
            body_parts: None,
        });
        store.insert_messages("alice", drafts.id, &[msg]).unwrap();
    }
    let draft_1_id = store
        .email_id_by_message_id("alice", drafts.id, "draft-1@example.com")
        .unwrap()
        .unwrap();
    let draft_2_id = store
        .email_id_by_message_id("alice", drafts.id, "draft-2@example.com")
        .unwrap()
        .unwrap();

    let events = Events::default();
    let (event_tx, event_rx) = std::sync::mpsc::channel();
    events.set_sink(Arc::new(move |event| {
        let _ = event_tx.send(event);
    }));

    let bg_blocking = Arc::new(Semaphore::new(crate::BACKGROUND_BLOCKING_PERMITS));
    let (_tx, rx) = mpsc::unbounded_channel();
    let mut worker = Worker::new(
        account,
        Arc::new(RwLock::new(Some("secret".into()))),
        Arc::new(RwLock::new(None)),
        TokenCache::default(),
        store.clone(),
        events,
        rx,
        bg_blocking.clone(),
    );
    worker.pending_draft_message_ids = vec![
        "draft-1@example.com".into(),
        "unresolved@example.com".into(),
        "draft-2@example.com".into(),
    ];

    let finished = Arc::new(AtomicBool::new(false));
    let remaining = runtime.block_on(async {
        // Saturate all background blocking permits before invoking emit_pending_saved_drafts.
        let permits = bg_blocking
            .clone()
            .acquire_many_owned(crate::BACKGROUND_BLOCKING_PERMITS as u32)
            .await
            .unwrap();

        let finished_flag = finished.clone();
        let handle = tokio::spawn(async move {
            worker.emit_pending_saved_drafts().await;
            finished_flag.store(true, Ordering::SeqCst);
            worker.pending_draft_message_ids
        });

        let probe_start = Instant::now();
        for _ in 0..3 {
            tokio::time::sleep(Duration::from_millis(10)).await;
        }
        let probe_elapsed = probe_start.elapsed();
        assert!(
            probe_elapsed < Duration::from_millis(100),
            "Tokio worker thread stalled while emit_pending_saved_drafts waited for bg_blocking ({probe_elapsed:?})"
        );
        assert!(
            !finished.load(Ordering::SeqCst),
            "emit_pending_saved_drafts completed without waiting for bg_blocking permits (ran inline)"
        );

        drop(permits);
        handle.await.unwrap()
    });

    let mut emitted = Vec::new();
    let deadline = Instant::now() + Duration::from_secs(2);
    while emitted.len() < 2 && Instant::now() < deadline {
        let remaining = deadline.saturating_duration_since(Instant::now());
        match event_rx.recv_timeout(remaining.min(Duration::from_millis(200))) {
            Ok(event) => emitted.push(event),
            Err(_) => break,
        }
    }
    assert_eq!(remaining, vec!["unresolved@example.com".to_owned()]);
    assert_eq!(
        emitted,
        vec![
            CoreEvent::DraftSaved {
                account_id: "alice".into(),
                email_id: draft_1_id,
            },
            CoreEvent::DraftSaved {
                account_id: "alice".into(),
                email_id: draft_2_id,
            },
        ]
    );
}

#[tokio::test]
async fn sync_auto_routes_blocked_senders_to_junk_and_suppresses_notifications() {
    let store = Arc::new(crate::test_support::store());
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
                    remote_name: "Junk".into(),
                    name: "Junk".into(),
                    depth: 0,
                    role: Some(MailboxRole::Junk),
                    selectable: true,
                },
            ],
        )
        .unwrap();
    let mailboxes = store.list_mailboxes(Some("alice")).unwrap();
    let inbox = mailboxes
        .iter()
        .find(|m| m.role == Some(MailboxRole::Inbox))
        .unwrap()
        .clone();
    let junk = mailboxes
        .iter()
        .find(|m| m.role == Some(MailboxRole::Junk))
        .unwrap()
        .clone();

    // Advance notification watermark so newly synced messages are eligible for new-mail alerts.
    store.take_new_mail("alice").unwrap();

    // Block a sender (mixed case) — future mail should route to Junk automatically.
    store
        .block_sender(Some("alice"), "Deals@Promo-Alerts.COM", now_millis())
        .unwrap();

    let mut fake_inbox = FakeMailbox {
        uid_validity: 42,
        uid_next: 3,
        ..Default::default()
    };
    let now = now_millis();
    fake_inbox.messages.insert(
        1,
        FakeMsg {
            uid: 1,
            message_id: "spam-1@promo-alerts.com",
            received_at: now,
            flags: Default::default(),
        },
    );
    fake_inbox.custom_headers.insert(
        1,
        b"From: Promo Alerts <DEALS@PROMO-ALERTS.COM>\r\nSubject: Claim prize\r\nMessage-ID: <spam-1@promo-alerts.com>\r\n\r\n"
            .to_vec(),
    );
    fake_inbox.messages.insert(
        2,
        FakeMsg {
            uid: 2,
            message_id: "legit-2@example.com",
            received_at: now,
            flags: Default::default(),
        },
    );
    fake_inbox.custom_headers.insert(
        2,
        b"From: Bob <bob@example.com>\r\nSubject: Lunch tomorrow\r\nMessage-ID: <legit-2@example.com>\r\n\r\n"
            .to_vec(),
    );

    let mut imap = FakeImap::new();
    imap.mailboxes.insert("INBOX".into(), fake_inbox);

    let events = Events::default();
    fetch_summary_batches_with(&mut imap, &store, &events, "alice", &inbox, &[1, 2])
        .await
        .unwrap();

    // Legit message stays in Inbox; blocked sender message moved to Junk.
    let inbox_threads = store
        .list_threads(
            mail_model::ThreadScope::Mailbox(inbox.id),
            &mail_model::ThreadFilter::default(),
            None,
            None,
            50,
        )
        .unwrap()
        .threads;
    assert_eq!(inbox_threads.len(), 1);
    assert_eq!(
        inbox_threads[0].latest.subject.as_deref(),
        Some("Lunch tomorrow")
    );

    let junk_threads = store
        .list_threads(
            mail_model::ThreadScope::Mailbox(junk.id),
            &mail_model::ThreadFilter::default(),
            None,
            None,
            50,
        )
        .unwrap()
        .threads;
    assert_eq!(junk_threads.len(), 1);
    assert_eq!(
        junk_threads[0].latest.subject.as_deref(),
        Some("Claim prize")
    );

    // Pending relocation operation is queued for IMAP server move to Junk.
    assert!(store.has_pending_operations("alice").unwrap());

    // Notifications only include the non-blocked sender.
    let new_messages = store.take_new_mail("alice").unwrap();
    assert_eq!(new_messages.len(), 1);
    assert_eq!(
        new_messages[0].email.subject.as_deref(),
        Some("Lunch tomorrow")
    );
}

#[tokio::test]
async fn repeated_move_and_delete_reuse_selected_uidvalidity_without_extra_selects() {
    struct FakeMutationConnection {
        mailboxes: HashMap<String, Option<u32>>,
        selected: Option<(String, Option<u32>)>,
        select_calls: usize,
        moved: Vec<(Vec<u32>, String)>,
        deleted: Vec<Vec<u32>>,
    }

    impl FakeMutationConnection {
        fn ensure_selected(&mut self, remote_name: &str) {
            if self.selected.as_ref().map(|(name, _)| name.as_str()) != Some(remote_name) {
                self.select_calls += 1;
                let uid_validity = self.mailboxes.get(remote_name).copied().flatten();
                self.selected = Some((remote_name.to_owned(), uid_validity));
            }
        }
    }

    impl SelectedMailboxMutationClient for FakeMutationConnection {
        fn selected_uid_validity(&self) -> Option<u32> {
            self.selected.as_ref().and_then(|(_, validity)| *validity)
        }

        async fn move_messages(&mut self, uids: &[u32], target: &str) -> Result<()> {
            self.moved.push((uids.to_vec(), target.to_owned()));
            Ok(())
        }

        async fn create_mailbox(&mut self, _remote_name: &str) -> Result<()> {
            Ok(())
        }

        async fn delete_messages(&mut self, uids: &[u32]) -> Result<()> {
            self.deleted.push(uids.to_vec());
            Ok(())
        }
    }

    let mut conn = FakeMutationConnection {
        mailboxes: HashMap::from([("INBOX".into(), Some(200))]),
        selected: None,
        select_calls: 0,
        moved: Vec::new(),
        deleted: Vec::new(),
    };

    // First queued Move selects INBOX once and filters stale UIDs using cached UIDVALIDITY.
    conn.ensure_selected("INBOX");
    let (created, validity, had_stale) = move_selected_mailbox_sources(
        &mut conn,
        &[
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
        ],
        "Archive",
        false,
    )
    .await
    .unwrap();
    assert!(!created);
    assert_eq!(validity, Some(200));
    assert!(had_stale);

    // Second queued Move and subsequent Delete on the same mailbox reuse selection with zero extra SELECTs.
    conn.ensure_selected("INBOX");
    let (_, validity, had_stale) = move_selected_mailbox_sources(
        &mut conn,
        &[Source {
            email_id: 3,
            mailbox_id: 10,
            uid: Some(6),
            uidvalidity: Some(200),
        }],
        "Archive",
        false,
    )
    .await
    .unwrap();
    assert_eq!(validity, Some(200));
    assert!(!had_stale);

    conn.ensure_selected("INBOX");
    let (validity, had_stale) = delete_selected_mailbox_sources(
        &mut conn,
        &[Source {
            email_id: 4,
            mailbox_id: 10,
            uid: Some(7),
            uidvalidity: Some(200),
        }],
    )
    .await
    .unwrap();
    assert_eq!(validity, Some(200));
    assert!(!had_stale);

    assert_eq!(
        conn.select_calls, 1,
        "repeated move/delete operations on an already-selected mailbox must issue only one SELECT"
    );
    assert_eq!(
        conn.moved,
        vec![
            (vec![5], "Archive".to_owned()),
            (vec![6], "Archive".to_owned()),
        ]
    );
    assert_eq!(conn.deleted, vec![vec![7]]);
}

#[tokio::test]
async fn sync_respects_account_sync_window_days_and_all_mail_uses_search_all() {
    let store = crate::test_support::store();
    let events = Events::default();
    store
        .insert_account(&crate::test_support::account("alice"))
        .unwrap();
    store
        .replace_mailboxes(
            "alice",
            &[
                RemoteMailbox {
                    remote_name: "INBOX".into(),
                    name: "Inbox".into(),
                    depth: 0,
                    role: Some(MailboxRole::Inbox),
                    selectable: true,
                },
                RemoteMailbox {
                    remote_name: "Clients".into(),
                    name: "Clients".into(),
                    depth: 0,
                    role: None,
                    selectable: true,
                },
            ],
        )
        .unwrap();

    let clients = store
        .list_mailboxes(Some("alice"))
        .unwrap()
        .into_iter()
        .find(|m| m.name == "Clients")
        .unwrap();

    let now = now_millis();
    let mut mb = FakeMailbox {
        uid_validity: 42,
        uid_next: 4,
        highest_modseq: Some(10),
        ..FakeMailbox::default()
    };
    // UID 1: 60 days old, UID 2: 15 days old, UID 3: 2 days old.
    for (uid, message_id, days_ago) in [
        (1u32, "<msg-1@example.com>", 60i64),
        (2u32, "<msg-2@example.com>", 15i64),
        (3u32, "<msg-3@example.com>", 2i64),
    ] {
        mb.messages.insert(
            uid,
            FakeMsg {
                uid,
                message_id,
                received_at: now - days_ago * ONE_DAY_MS,
                flags: mail_model::Flags::default(),
            },
        );
    }

    // Seed UID 3 locally so initial-sync page lookback doesn't expand the 7-day window.
    store
        .insert_messages(
            "alice",
            clients.id,
            &[FetchedMessage {
                uid: 3,
                flags: mail_model::Flags::default(),
                internal_date: Some(now - 2 * ONE_DAY_MS),
                size: 100,
                headers: mail_mime::parse_summary(
                    b"Message-ID: <msg-3@example.com>\r\nFrom: sender@example.com\r\nSubject: Msg 3\r\n\r\n",
                    &[],
                ),
            }],
        )
        .unwrap();

    // 7-day window should use search_since ~7 days ago and not fetch 15-day or 60-day old messages.
    store.set_account_sync_window_days("alice", 7).unwrap();
    let mut imap = FakeImap::new();
    imap.mailboxes.insert("Clients".into(), mb);

    sync_mailbox_with(&mut imap, &store, &events, "alice", &clients, true, None)
        .await
        .unwrap();
    assert_eq!(imap.search_since_calls, 1);
    assert_eq!(imap.search_all_calls, 0);
    let since = imap.last_search_since.expect("search_since timestamp");
    assert!(
        (now - 7 * ONE_DAY_MS - since).abs() < 60_000,
        "expected ~7-day window, got delta {}ms",
        now - since
    );
    assert_eq!(store.local_uids(clients.id).unwrap(), vec![3]);

    // Switching to All mail (0) should call search_all and fetch all historical UIDs.
    assert!(store.set_account_sync_window_days("alice", 0).unwrap());
    sync_mailbox_with(&mut imap, &store, &events, "alice", &clients, true, None)
        .await
        .unwrap();
    assert_eq!(imap.search_all_calls, 1);
    let mut uids = store.local_uids(clients.id).unwrap();
    uids.sort_unstable();
    assert_eq!(uids, vec![1, 2, 3]);
    assert!(
        store
            .mailbox_sync_state(clients.id)
            .unwrap()
            .sync_since
            .is_none()
    );
}

#[tokio::test]
async fn inbox_all_mail_sync_skips_search_unseen_when_status_is_run() {
    let (store, events, inbox, _) = setup_fake_sync();
    store.set_account_sync_window_days("alice", 0).unwrap();

    let now = now_millis();
    store
        .save_mailbox_sync_state(
            inbox.id,
            &MailboxSyncState {
                uidvalidity: Some(42),
                uidnext: Some(2),
                highest_modseq: Some(10),
                sync_since: None,
                synced_at: Some(now - 60_000),
            },
        )
        .unwrap();

    let mut mb = FakeMailbox {
        uid_validity: 42,
        uid_next: 3,
        highest_modseq: Some(11),
        ..FakeMailbox::default()
    };
    mb.messages.insert(
        1,
        FakeMsg {
            uid: 1,
            message_id: "<old-unseen@example.com>",
            received_at: now - 60 * ONE_DAY_MS,
            flags: mail_model::Flags::default(),
        },
    );
    mb.messages.insert(
        2,
        FakeMsg {
            uid: 2,
            message_id: "<recent-seen@example.com>",
            received_at: now - 2 * ONE_DAY_MS,
            flags: mail_model::Flags {
                seen: true,
                ..Default::default()
            },
        },
    );

    let mut imap = FakeImap::new();
    imap.condstore = true;
    imap.mailboxes.insert("INBOX".into(), mb);

    sync_mailbox_with(&mut imap, &store, &events, "alice", &inbox, true, None)
        .await
        .unwrap();

    assert_eq!(imap.status_calls, 1);
    assert_eq!(imap.search_all_calls, 1);
    assert_eq!(imap.search_since_calls, 0);
    assert_eq!(imap.search_unseen_calls, 0);
    assert_eq!(store.local_uid_count(inbox.id).unwrap(), 2);
    let updated = store.mailbox(inbox.id).unwrap();
    assert_eq!(updated.unread_count, 1);
    assert_eq!(updated.remote_unfetched_unread, 0);
}

#[tokio::test]
async fn inbox_all_mail_sync_skips_search_unseen_when_status_is_skipped_and_updates_unread_after_flag_changes()
 {
    let (store, events, inbox, _) = setup_fake_sync();
    store.set_account_sync_window_days("alice", 0).unwrap();

    let now = now_millis();
    let mut mb = FakeMailbox {
        uid_validity: 42,
        uid_next: 3,
        ..FakeMailbox::default()
    };
    mb.messages.insert(
        1,
        FakeMsg {
            uid: 1,
            message_id: "<old-unseen@example.com>",
            received_at: now - 60 * ONE_DAY_MS,
            flags: mail_model::Flags::default(),
        },
    );
    mb.messages.insert(
        2,
        FakeMsg {
            uid: 2,
            message_id: "<recent-seen@example.com>",
            received_at: now - 2 * ONE_DAY_MS,
            flags: mail_model::Flags {
                seen: true,
                ..Default::default()
            },
        },
    );

    let mut imap = FakeImap::new();
    imap.condstore = false;
    imap.mailboxes.insert("INBOX".into(), mb);

    // Initial sync (skip_status = true): fetches all UIDs without search_unseen.
    sync_mailbox_with(&mut imap, &store, &events, "alice", &inbox, true, None)
        .await
        .unwrap();
    assert_eq!(imap.status_calls, 0);
    assert_eq!(imap.search_all_calls, 1);
    assert_eq!(imap.search_unseen_calls, 0);
    let updated = store.mailbox(inbox.id).unwrap();
    assert_eq!(updated.unread_count, 1);
    assert_eq!(updated.remote_unfetched_unread, 0);

    // Server marks UID 1 as \Seen during a skip_status sync (force + condstore=false).
    imap.mailboxes
        .get_mut("INBOX")
        .unwrap()
        .messages
        .get_mut(&1)
        .unwrap()
        .flags
        .seen = true;
    sync_mailbox_with(&mut imap, &store, &events, "alice", &inbox, true, None)
        .await
        .unwrap();
    assert_eq!(imap.status_calls, 0);
    assert_eq!(imap.search_all_calls, 2);
    assert_eq!(imap.search_unseen_calls, 0);
    let updated = store.mailbox(inbox.id).unwrap();
    assert_eq!(updated.unread_count, 0);
    assert_eq!(updated.remote_unfetched_unread, 0);

    // Server marks both UID 1 and UID 2 as unseen during a skip_status sync.
    for msg in imap
        .mailboxes
        .get_mut("INBOX")
        .unwrap()
        .messages
        .values_mut()
    {
        msg.flags.seen = false;
    }
    sync_mailbox_with(&mut imap, &store, &events, "alice", &inbox, true, None)
        .await
        .unwrap();
    assert_eq!(imap.status_calls, 0);
    assert_eq!(imap.search_all_calls, 3);
    assert_eq!(imap.search_unseen_calls, 0);
    let updated = store.mailbox(inbox.id).unwrap();
    assert_eq!(updated.unread_count, 2);
    assert_eq!(updated.remote_unfetched_unread, 0);
}

#[tokio::test]
async fn inbox_windowed_sync_still_calls_search_unseen() {
    let (store, events, inbox, _) = setup_fake_sync();
    store.set_account_sync_window_days("alice", 7).unwrap();

    let now = now_millis();
    let mut mb = FakeMailbox {
        uid_validity: 42,
        uid_next: 3,
        ..FakeMailbox::default()
    };
    mb.messages.insert(
        1,
        FakeMsg {
            uid: 1,
            message_id: "<old-unseen@example.com>",
            received_at: now - 60 * ONE_DAY_MS,
            flags: mail_model::Flags::default(),
        },
    );
    mb.messages.insert(
        2,
        FakeMsg {
            uid: 2,
            message_id: "<recent-seen@example.com>",
            received_at: now - 2 * ONE_DAY_MS,
            flags: mail_model::Flags {
                seen: true,
                ..Default::default()
            },
        },
    );

    // Seed UID 2 locally so initial-sync page lookback doesn't expand the 7-day window.
    store
        .insert_messages(
            "alice",
            inbox.id,
            &[FetchedMessage {
                uid: 2,
                flags: mail_model::Flags {
                    seen: true,
                    ..Default::default()
                },
                internal_date: Some(now - 2 * ONE_DAY_MS),
                size: 100,
                headers: mail_mime::parse_summary(
                    b"Message-ID: <recent-seen@example.com>\r\nFrom: sender@example.com\r\nSubject: Recent\r\n\r\n",
                    &[],
                ),
            }],
        )
        .unwrap();

    let mut imap = FakeImap::new();
    imap.mailboxes.insert("INBOX".into(), mb);

    sync_mailbox_with(&mut imap, &store, &events, "alice", &inbox, true, None)
        .await
        .unwrap();

    assert_eq!(imap.search_since_calls, 1);
    assert_eq!(imap.search_all_calls, 0);
    assert_eq!(imap.search_unseen_calls, 1);
    let mut uids = store.local_uids(inbox.id).unwrap();
    uids.sort_unstable();
    assert_eq!(uids, vec![1, 2]);
    let updated = store.mailbox(inbox.id).unwrap();
    assert_eq!(updated.unread_count, 1);
    assert_eq!(updated.remote_unfetched_unread, 0);
}

#[test]
fn ingest_fetched_summaries_ignores_deleted_uids_and_tracks_duplicates() {
    let store = crate::test_support::store();
    store
        .insert_account(&crate::test_support::account("alice"))
        .unwrap();
    store
        .replace_mailboxes(
            "alice",
            &[RemoteMailbox {
                remote_name: "INBOX".into(),
                name: "Inbox".into(),
                depth: 0,
                role: Some(MailboxRole::Inbox),
                selectable: true,
            }],
        )
        .unwrap();
    let inbox = store.list_mailboxes(Some("alice")).unwrap().remove(0);

    let summary = |uid: u32, message_id: &str, deleted: bool| FetchedSummary {
        uid,
        flags: mail_model::Flags {
            deleted,
            ..Default::default()
        },
        internal_date: Some(1_700_000_000_000),
        size: 128,
        header: format!(
            "Message-ID: {message_id}\r\nFrom: sender@example.com\r\nSubject: Msg {uid}\r\n\r\n"
        )
        .into_bytes(),
        text: Vec::new(),
        preview: None,
        has_attachment: Some(false),
        has_calendar: None,
        body_parts: None,
    };

    let (messages, rejected) = ingest_fetched_summaries(
        &store,
        "alice",
        inbox.id,
        vec![
            summary(12, "<keep@example.com>", false),
            summary(11, "<deleted@example.com>", true),
            summary(10, "<keep@example.com>", false),
        ],
    )
    .unwrap();

    assert_eq!(
        messages.iter().map(|m| m.uid).collect::<Vec<_>>(),
        vec![12, 10]
    );
    assert_eq!(rejected, vec![10]);
    let mut ignored = store.ignored_uids(inbox.id).unwrap();
    ignored.sort_unstable();
    assert_eq!(ignored, vec![10, 11]);
    assert_eq!(store.local_uids(inbox.id).unwrap(), vec![12]);
}

#[tokio::test]
async fn custom_folder_guards_reject_foreign_and_system_mailboxes() {
    let store = crate::test_support::store();
    let alice = crate::test_support::account("alice");
    let bob = crate::test_support::account("bob");
    store.insert_account(&alice).unwrap();
    store.insert_account(&bob).unwrap();
    store
        .replace_mailboxes(
            "alice",
            &[
                RemoteMailbox {
                    remote_name: "INBOX".into(),
                    name: "Inbox".into(),
                    depth: 0,
                    role: Some(MailboxRole::Inbox),
                    selectable: true,
                },
                RemoteMailbox {
                    remote_name: "Projects".into(),
                    name: "Projects".into(),
                    depth: 0,
                    role: None,
                    selectable: true,
                },
            ],
        )
        .unwrap();
    store
        .replace_mailboxes(
            "bob",
            &[
                RemoteMailbox {
                    remote_name: "INBOX".into(),
                    name: "Inbox".into(),
                    depth: 0,
                    role: Some(MailboxRole::Inbox),
                    selectable: true,
                },
                RemoteMailbox {
                    remote_name: "Custom".into(),
                    name: "Custom".into(),
                    depth: 0,
                    role: None,
                    selectable: true,
                },
            ],
        )
        .unwrap();

    let alice_mailboxes = store.list_mailboxes(Some("alice")).unwrap();
    let alice_inbox = alice_mailboxes
        .iter()
        .find(|m| m.role == Some(MailboxRole::Inbox))
        .unwrap()
        .clone();
    let alice_custom = alice_mailboxes
        .iter()
        .find(|m| m.role.is_none())
        .unwrap()
        .clone();
    let bob_custom = store
        .list_mailboxes(Some("bob"))
        .unwrap()
        .into_iter()
        .find(|m| m.role.is_none())
        .unwrap();

    let (_cmd_tx, cmd_rx) = mpsc::unbounded_channel();
    let mut worker = Worker::new(
        alice,
        Arc::new(RwLock::new(Some("secret".into()))),
        Arc::new(RwLock::new(None)),
        TokenCache::default(),
        Arc::clone(&store),
        Events::default(),
        cmd_rx,
        Arc::new(Semaphore::new(crate::BACKGROUND_BLOCKING_PERMITS)),
    );

    // Leaf-name validation runs before mailbox lookup/guards in rename_mailbox.
    let err = worker
        .rename_mailbox(alice_inbox.id, "   ")
        .await
        .unwrap_err();
    assert!(
        matches!(err, Error::InvalidInput(ref msg) if msg != "system folders cannot be renamed")
    );

    // Both rename and delete reject folders owned by another account.
    assert!(matches!(
        worker.rename_mailbox(bob_custom.id, "Renamed").await,
        Err(Error::InvalidInput(msg)) if msg == "folder belongs to a different account"
    ));
    assert!(matches!(
        worker.delete_mailbox(bob_custom.id).await,
        Err(Error::InvalidInput(msg)) if msg == "folder belongs to a different account"
    ));

    // Rename and delete preserve their distinct system-folder error messages.
    assert!(matches!(
        worker.rename_mailbox(alice_inbox.id, "Renamed").await,
        Err(Error::InvalidInput(msg)) if msg == "system folders cannot be renamed"
    ));
    assert!(matches!(
        worker.delete_mailbox(alice_inbox.id).await,
        Err(Error::InvalidInput(msg)) if msg == "system folders cannot be deleted"
    ));

    // Custom mailbox owned by the worker's account passes load_custom_mailbox.
    let loaded = worker
        .load_custom_mailbox(alice_custom.id, "system folders cannot be deleted")
        .await
        .unwrap();
    assert_eq!(loaded.id, alice_custom.id);
}

fn seed_uncached_email_with_size(
    store: &Store,
    inbox: &Mailbox,
    uid: u32,
    headers: &[u8],
    size: u32,
) -> i64 {
    let parsed = mail_mime::parse_summary(headers, b"");
    store
        .insert_messages(
            "alice",
            inbox.id,
            &[FetchedMessage {
                uid,
                flags: mail_model::Flags::default(),
                internal_date: Some(1_700_000_000_000 + i64::from(uid)),
                size,
                headers: parsed,
            }],
        )
        .unwrap();
    let threads = store
        .list_threads(
            mail_model::ThreadScope::Mailbox(inbox.id),
            &mail_model::ThreadFilter::default(),
            None,
            None,
            100,
        )
        .unwrap()
        .threads;
    for thread in threads {
        for email_id in store.thread_email_ids(inbox.id, thread.thread_id).unwrap() {
            if let Ok((_, found_uid)) = store.fetch_location(email_id)
                && found_uid == uid
            {
                return email_id;
            }
        }
    }
    panic!("seeded email uid={uid} not found");
}

#[tokio::test]
async fn selective_body_fetch_transfers_under_25kib_for_15mb_attachment_and_skips_body_peek_all() {
    let (store, events, inbox, _) = setup_fake_sync();

    let header = b"From: sender@example.com\r\n\
To: alice@example.com\r\n\
Subject: Quarterly report with 15MB PDF\r\n\
Message-ID: <15mb@example.com>\r\n\
MIME-Version: 1.0\r\n\
Content-Type: multipart/mixed; boundary=\"mix\"\r\n\r\n";
    let plain_body = "Summary: ".to_owned() + &"a".repeat(4 * 1024);
    let html_body = format!("<p>Summary HTML: {}</p>", "b".repeat(5 * 1024));
    // 15 MB binary -> ~20.54 MiB base64 octets
    let attachment_octets: u32 = 21_537_792;
    let total_message_size: u32 =
        header.len() as u32 + plain_body.len() as u32 + html_body.len() as u32 + attachment_octets;

    let email_id = seed_uncached_email_with_size(&store, &inbox, 501, header, total_message_size);

    let bs = format!(
        "((\
        (\"TEXT\" \"PLAIN\" (\"CHARSET\" \"UTF-8\") NIL NIL \"7BIT\" {} 1 NIL NIL NIL NIL)\
        (\"TEXT\" \"HTML\" (\"CHARSET\" \"UTF-8\") NIL NIL \"7BIT\" {} 1 NIL NIL NIL NIL) \
        \"ALTERNATIVE\" (\"BOUNDARY\" \"alt\") NIL NIL NIL)\
        (\"APPLICATION\" \"PDF\" (\"NAME\" \"report-15mb.pdf\") NIL NIL \"BASE64\" {} NIL (\"ATTACHMENT\" (\"FILENAME\" \"report-15mb.pdf\")) NIL NIL) \
        \"MIXED\" (\"BOUNDARY\" \"mix\") NIL NIL NIL)",
        plain_body.len(),
        html_body.len(),
        attachment_octets,
    );

    let mut messages = std::collections::HashMap::new();
    messages.insert(
        501,
        MockImapMessage {
            raw: Vec::new(), // Must never be requested!
            bodystructure_reply: bs,
            sections: std::collections::HashMap::from([
                ("HEADER".to_owned(), header.to_vec()),
                ("1.1".to_owned(), plain_body.as_bytes().to_vec()),
                ("1.2".to_owned(), html_body.as_bytes().to_vec()),
            ]),
        },
    );

    let mut client = spawn_mock_imap_server(messages).await;
    let rendered = fetch_body_with(
        &mut client,
        &store,
        &events,
        email_id,
        SELECTIVE_BODY_FETCH_THRESHOLD_BYTES,
    )
    .await
    .unwrap();
    let stats = client.finish().await;

    assert_eq!(rendered.text, plain_body);
    assert!(rendered.html.as_deref().unwrap().contains("Summary HTML:"));
    assert_eq!(rendered.attachments.len(), 1);
    assert_eq!(rendered.attachments[0].index, 0);
    assert_eq!(rendered.attachments[0].filename, "report-15mb.pdf");
    assert_eq!(rendered.attachments[0].mime_type, "application/pdf");
    assert_eq!(
        rendered.attachments[0].size,
        mail_mime::estimate_decoded_size(attachment_octets, "base64")
    );

    assert_eq!(stats.raw_fetches, 0, "must not fall back to BODY.PEEK[]");
    assert!(
        !stats.commands.iter().any(|cmd| cmd.contains("BODY.PEEK[]")),
        "must not issue BODY.PEEK[], got {:?}",
        stats.commands
    );
    assert_eq!(stats.bodystructure_fetches, 1);
    assert_eq!(stats.section_fetches, 1);
    assert!(
        stats.bytes_sent < 25 * 1024,
        "expected < 25 KiB wire bytes, transferred {} bytes",
        stats.bytes_sent
    );
}

#[tokio::test]
async fn selective_body_fetch_opens_message_exceeding_32mib_raw_limit() {
    let (store, events, inbox, _) = setup_fake_sync();

    let header = b"From: sender@example.com\r\n\
To: alice@example.com\r\n\
Subject: 24MB attachment (~32.85 MiB raw)\r\n\
Message-ID: <24mb@example.com>\r\n\
MIME-Version: 1.0\r\n\
Content-Type: multipart/mixed; boundary=\"mix\"\r\n\r\n";
    let plain_body = "Please review the attached archive.";
    let html_body = "<p>Please review the <b>attached archive</b>.</p>";
    // 24 MB binary -> ~32.85 MiB base64 (> 32 MiB MAX_RAW_MESSAGE_BYTES)
    let attachment_octets: u32 = 34_450_000;
    let total_message_size: u32 =
        header.len() as u32 + plain_body.len() as u32 + html_body.len() as u32 + attachment_octets;

    let email_id = seed_uncached_email_with_size(&store, &inbox, 502, header, total_message_size);

    let bs = format!(
        "((\
        (\"TEXT\" \"PLAIN\" (\"CHARSET\" \"UTF-8\") NIL NIL \"7BIT\" {} 1 NIL NIL NIL NIL)\
        (\"TEXT\" \"HTML\" (\"CHARSET\" \"UTF-8\") NIL NIL \"7BIT\" {} 1 NIL NIL NIL NIL) \
        \"ALTERNATIVE\" (\"BOUNDARY\" \"alt\") NIL NIL NIL)\
        (\"APPLICATION\" \"ZIP\" (\"NAME\" \"archive-24mb.zip\") NIL NIL \"BASE64\" {} NIL (\"ATTACHMENT\" (\"FILENAME\" \"archive-24mb.zip\")) NIL NIL) \
        \"MIXED\" (\"BOUNDARY\" \"mix\") NIL NIL NIL)",
        plain_body.len(),
        html_body.len(),
        attachment_octets,
    );

    let mut messages = std::collections::HashMap::new();
    messages.insert(
        502,
        MockImapMessage {
            raw: Vec::new(),
            bodystructure_reply: bs,
            sections: std::collections::HashMap::from([
                ("HEADER".to_owned(), header.to_vec()),
                ("1.1".to_owned(), plain_body.as_bytes().to_vec()),
                ("1.2".to_owned(), html_body.as_bytes().to_vec()),
            ]),
        },
    );

    let mut client = spawn_mock_imap_server(messages).await;
    let rendered = fetch_body_with(
        &mut client,
        &store,
        &events,
        email_id,
        SELECTIVE_BODY_FETCH_THRESHOLD_BYTES,
    )
    .await
    .unwrap();
    let stats = client.finish().await;

    assert_eq!(rendered.text, plain_body);
    assert!(
        rendered
            .html
            .as_deref()
            .unwrap()
            .contains("attached archive")
    );
    assert_eq!(rendered.attachments.len(), 1);
    assert_eq!(rendered.attachments[0].filename, "archive-24mb.zip");
    assert_eq!(rendered.attachments[0].mime_type, "application/zip");
    assert_eq!(stats.raw_fetches, 0);
}

#[tokio::test]
async fn save_attachment_after_selective_body_open_reuses_bodystructure_without_raw_fallback() {
    fn encode_base64(input: &[u8]) -> String {
        const TABLE: &[u8; 64] =
            b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
        let mut out = String::with_capacity(input.len().div_ceil(3) * 4);
        for chunk in input.chunks(3) {
            let b0 = chunk[0];
            let b1 = *chunk.get(1).unwrap_or(&0);
            let b2 = *chunk.get(2).unwrap_or(&0);
            out.push(TABLE[(b0 >> 2) as usize] as char);
            out.push(TABLE[(((b0 & 0x03) << 4) | (b1 >> 4)) as usize] as char);
            out.push(if chunk.len() > 1 {
                TABLE[(((b1 & 0x0f) << 2) | (b2 >> 6)) as usize] as char
            } else {
                '='
            });
            out.push(if chunk.len() > 2 {
                TABLE[(b2 & 0x3f) as usize] as char
            } else {
                '='
            });
        }
        out
    }

    let (store, events, inbox, _) = setup_fake_sync();

    let header = b"From: sender@example.com\r\n\
To: alice@example.com\r\n\
Subject: Attachment after selective open\r\n\
Message-ID: <after-selective@example.com>\r\n\
MIME-Version: 1.0\r\n\
Content-Type: multipart/mixed; boundary=\"mix\"\r\n\r\n";
    let plain_body = "See attached PDF.";
    // Base64 with 76-char CRLF wrapping so estimate_decoded_size != exact decoded len.
    let pdf_bytes: Vec<u8> = (0..150_000u32).map(|i| (i % 251) as u8).collect();
    let raw_b64 = encode_base64(&pdf_bytes);
    let wrapped_b64: String = raw_b64
        .as_bytes()
        .chunks(76)
        .map(|chunk| std::str::from_utf8(chunk).unwrap())
        .collect::<Vec<_>>()
        .join("\r\n");
    let wrapped_octets = wrapped_b64.len() as u32;
    assert_ne!(
        mail_mime::estimate_decoded_size(wrapped_octets, "base64"),
        pdf_bytes.len() as u64,
        "test requires CRLF-wrapped base64 estimate to differ from exact decoded length"
    );

    let total_size = header.len() as u32 + plain_body.len() as u32 + wrapped_octets;
    let email_id = seed_uncached_email_with_size(&store, &inbox, 503, header, total_size);

    let bs = format!(
        "((\"TEXT\" \"PLAIN\" (\"CHARSET\" \"UTF-8\") NIL NIL \"7BIT\" {} 1 NIL NIL NIL NIL)\
        (\"APPLICATION\" \"PDF\" (\"NAME\" \"invoice.pdf\") NIL NIL \"BASE64\" {} NIL (\"ATTACHMENT\" (\"FILENAME\" \"invoice.pdf\")) NIL NIL) \
        \"MIXED\" (\"BOUNDARY\" \"mix\") NIL NIL NIL)",
        plain_body.len(),
        wrapped_octets,
    );

    let mut messages = std::collections::HashMap::new();
    messages.insert(
        503,
        MockImapMessage {
            raw: Vec::new(),
            bodystructure_reply: bs,
            sections: std::collections::HashMap::from([
                ("HEADER".to_owned(), header.to_vec()),
                ("1".to_owned(), plain_body.as_bytes().to_vec()),
                ("2".to_owned(), wrapped_b64.as_bytes().to_vec()),
            ]),
        },
    );

    let mut client = spawn_mock_imap_server(messages).await;
    let rendered = fetch_body_with(
        &mut client,
        &store,
        &events,
        email_id,
        SELECTIVE_BODY_FETCH_THRESHOLD_BYTES,
    )
    .await
    .unwrap();
    assert_eq!(rendered.attachments.len(), 1);

    let dir = temp_attachment_dir("after-selective-open");
    let saved_path = save_attachment_with(&mut client, &store, email_id, 0, &dir)
        .await
        .unwrap();
    let stats = client.finish().await;

    assert_eq!(std::fs::read(&saved_path).unwrap(), pdf_bytes);
    assert_eq!(
        stats.raw_fetches, 0,
        "save_attachment_with must not fall back to fetch_raw on estimated base64 size"
    );
    assert_eq!(
        stats.bodystructure_fetches, 1,
        "BODYSTRUCTURE cached during body open must be reused by save_attachment_with"
    );

    let _ = std::fs::remove_dir_all(&dir);
}

#[tokio::test]
async fn selective_body_fetch_falls_back_cleanly_for_small_tnef_encrypted_and_no_bodystructure() {
    let (store, events, inbox, _) = setup_fake_sync();

    // 1. Small email below threshold -> 1 RTT BODY.PEEK[], 0 BODYSTRUCTURE fetches.
    let small_raw = b"From: a@example.com\r\nTo: alice@example.com\r\nSubject: Small\r\nMessage-ID: <small@example.com>\r\nContent-Type: text/plain; charset=utf-8\r\n\r\nHi small!";
    let small_id =
        seed_uncached_email_with_size(&store, &inbox, 601, small_raw, small_raw.len() as u32);

    // 2. Large TNEF email -> BODYSTRUCTURE detects winmail.dat -> falls back to BODY.PEEK[].
    let tnef_raw = b"From: a@example.com\r\nTo: alice@example.com\r\nSubject: TNEF\r\nMessage-ID: <tnef@example.com>\r\nContent-Type: text/plain; charset=utf-8\r\n\r\nTNEF fallback body";
    let tnef_id = seed_uncached_email_with_size(&store, &inbox, 602, tnef_raw, 256 * 1024);

    // 3. Large encrypted email (application/pkcs7-mime) -> falls back to BODY.PEEK[].
    let enc_raw = b"From: a@example.com\r\nTo: alice@example.com\r\nSubject: Encrypted\r\nMessage-ID: <enc@example.com>\r\nContent-Type: text/plain; charset=utf-8\r\n\r\nEncrypted fallback body";
    let enc_id = seed_uncached_email_with_size(&store, &inbox, 603, enc_raw, 256 * 1024);

    // 4. Server returning no BODYSTRUCTURE (e.g. HOSTS_WITHOUT_BODYSTRUCTURE / Ok(None)) -> falls back to BODY.PEEK[].
    let no_bs_raw = b"From: a@example.com\r\nTo: alice@example.com\r\nSubject: NoBS\r\nMessage-ID: <nobs@example.com>\r\nContent-Type: text/plain; charset=utf-8\r\n\r\nNo BS fallback body";
    let no_bs_id = seed_uncached_email_with_size(&store, &inbox, 604, no_bs_raw, 256 * 1024);

    let mut messages = std::collections::HashMap::new();
    messages.insert(
        601,
        MockImapMessage {
            raw: small_raw.to_vec(),
            bodystructure_reply:
                "(\"TEXT\" \"PLAIN\" (\"CHARSET\" \"UTF-8\") NIL NIL \"7BIT\" 9 1 NIL NIL NIL NIL)"
                    .into(),
            sections: std::collections::HashMap::new(),
        },
    );
    messages.insert(
        602,
        MockImapMessage {
            raw: tnef_raw.to_vec(),
            bodystructure_reply: "((\"TEXT\" \"PLAIN\" (\"CHARSET\" \"UTF-8\") NIL NIL \"7BIT\" 10 1 NIL NIL NIL NIL)(\"APPLICATION\" \"MS-TNEF\" (\"NAME\" \"winmail.dat\") NIL NIL \"BASE64\" 200000 NIL (\"ATTACHMENT\" (\"FILENAME\" \"winmail.dat\")) NIL NIL) \"MIXED\" (\"BOUNDARY\" \"m\") NIL NIL NIL)".into(),
            sections: std::collections::HashMap::new(),
        },
    );
    messages.insert(
        603,
        MockImapMessage {
            raw: enc_raw.to_vec(),
            bodystructure_reply: "(\"APPLICATION\" \"PKCS7-MIME\" (\"NAME\" \"smime.p7m\") NIL NIL \"BASE64\" 200000 NIL (\"ATTACHMENT\" (\"FILENAME\" \"smime.p7m\")) NIL NIL)".into(),
            sections: std::collections::HashMap::new(),
        },
    );
    messages.insert(
        604,
        MockImapMessage {
            raw: no_bs_raw.to_vec(),
            bodystructure_reply: String::new(), // Simulates unavailable BODYSTRUCTURE (Ok(None))
            sections: std::collections::HashMap::new(),
        },
    );

    let mut client = spawn_mock_imap_server(messages).await;

    let small_body = fetch_body_with(
        &mut client,
        &store,
        &events,
        small_id,
        SELECTIVE_BODY_FETCH_THRESHOLD_BYTES,
    )
    .await
    .unwrap();
    assert_eq!(small_body.text, "Hi small!");

    let tnef_body = fetch_body_with(
        &mut client,
        &store,
        &events,
        tnef_id,
        SELECTIVE_BODY_FETCH_THRESHOLD_BYTES,
    )
    .await
    .unwrap();
    assert_eq!(tnef_body.text, "TNEF fallback body");

    let enc_body = fetch_body_with(
        &mut client,
        &store,
        &events,
        enc_id,
        SELECTIVE_BODY_FETCH_THRESHOLD_BYTES,
    )
    .await
    .unwrap();
    assert_eq!(enc_body.text, "Encrypted fallback body");

    let no_bs_body = fetch_body_with(
        &mut client,
        &store,
        &events,
        no_bs_id,
        SELECTIVE_BODY_FETCH_THRESHOLD_BYTES,
    )
    .await
    .unwrap();
    assert_eq!(no_bs_body.text, "No BS fallback body");

    let stats = client.finish().await;
    // Small email skipped BODYSTRUCTURE completely; TNEF + encrypted + no_bs each tried BODYSTRUCTURE once (total 3).
    assert_eq!(stats.bodystructure_fetches, 3);
    // All 4 used BODY.PEEK[] (small directly, other 3 via fallback).
    assert_eq!(stats.raw_fetches, 4);
    assert_eq!(stats.section_fetches, 0);
}

#[test]
fn auto_route_muted_threads_archives_or_unmutes_on_direct_address_and_handles_no_archive() {
    use mail_model::{
        Address, FetchedMessage, Flags, MailboxRole, ParsedHeaders, RemoteMailbox, ThreadFilter,
        ThreadScope,
    };

    let store = crate::test_support::store();
    let mut acc1 = crate::test_support::account("alice");
    acc1.id = "acc-1".into();
    acc1.email = "alice@example.com".into();
    store.insert_account(&acc1).unwrap();
    store
        .set_account_aliases("acc-1", &["alice+work@example.com".to_string()])
        .unwrap();

    store
        .replace_mailboxes(
            "acc-1",
            &[
                RemoteMailbox {
                    name: "INBOX".into(),
                    remote_name: "INBOX".into(),
                    role: Some(MailboxRole::Inbox),
                    depth: 0,
                    selectable: true,
                },
                RemoteMailbox {
                    name: "Archive".into(),
                    remote_name: "Archive".into(),
                    role: Some(MailboxRole::Archive),
                    depth: 0,
                    selectable: true,
                },
            ],
        )
        .unwrap();
    let mailboxes = store.list_mailboxes(Some("acc-1")).unwrap();
    let inbox_id = mailboxes
        .iter()
        .find(|m| m.role == Some(MailboxRole::Inbox))
        .unwrap()
        .id;
    let archive_id = mailboxes
        .iter()
        .find(|m| m.role == Some(MailboxRole::Archive))
        .unwrap()
        .id;

    let make_msg =
        |uid: u32, message_id: &str, references: Vec<String>, to: Vec<&str>, cc: Vec<&str>| {
            FetchedMessage {
                uid,
                flags: Flags::default(),
                internal_date: Some(1_700_000_000_000 + i64::from(uid) * 1_000),
                size: 128,
                headers: ParsedHeaders {
                    message_id: Some(message_id.to_string()),
                    in_reply_to: references.last().cloned(),
                    references,
                    subject: Some(format!("Discussion {uid}")),
                    from: vec![Address {
                        name: Some("Bob".into()),
                        email: "bob@example.com".into(),
                    }],
                    to: to
                        .into_iter()
                        .map(|email| Address {
                            name: None,
                            email: email.into(),
                        })
                        .collect(),
                    cc: cc
                        .into_iter()
                        .map(|email| Address {
                            name: None,
                            email: email.into(),
                        })
                        .collect(),
                    ..ParsedHeaders::default()
                },
            }
        };

    // Seed 3 threads and mute all 3
    let roots = vec![
        make_msg(1, "root-1@x", vec![], vec!["team@example.com"], vec![]),
        make_msg(2, "root-2@x", vec![], vec!["team@example.com"], vec![]),
        make_msg(3, "root-3@x", vec![], vec!["team@example.com"], vec![]),
    ];
    store.insert_messages("acc-1", inbox_id, &roots).unwrap();
    let seeded_threads = store
        .list_threads(
            ThreadScope::Mailbox(inbox_id),
            &ThreadFilter::default(),
            None,
            None,
            20,
        )
        .unwrap();
    let t1 = seeded_threads
        .threads
        .iter()
        .find(|t| t.latest.subject.as_deref() == Some("Discussion 1"))
        .unwrap()
        .thread_id;
    let t2 = seeded_threads
        .threads
        .iter()
        .find(|t| t.latest.subject.as_deref() == Some("Discussion 2"))
        .unwrap()
        .thread_id;
    let t3 = seeded_threads
        .threads
        .iter()
        .find(|t| t.latest.subject.as_deref() == Some("Discussion 3"))
        .unwrap()
        .thread_id;
    store
        .set_threads_muted(&[t1, t2, t3], true, Some(10_000))
        .unwrap();

    // New replies arrive in Inbox:
    // uid 11 -> reply on t1 addressed only to mailing list (should auto-archive, stay muted)
    // uid 12 -> reply on t2 addressed directly to primary email in To (should unmute, stay in Inbox)
    // uid 13 -> reply on t3 addressed directly to configured alias in Cc (should unmute, stay in Inbox)
    let replies = vec![
        make_msg(
            11,
            "reply-1@x",
            vec!["root-1@x".to_string()],
            vec!["team@example.com"],
            vec![],
        ),
        make_msg(
            12,
            "reply-2@x",
            vec!["root-2@x".to_string()],
            vec!["Alice@Example.com"],
            vec![],
        ),
        make_msg(
            13,
            "reply-3@x",
            vec!["root-3@x".to_string()],
            vec!["team@example.com"],
            vec!["ALICE+WORK@example.com"],
        ),
    ];
    store.insert_messages("acc-1", inbox_id, &replies).unwrap();

    let (routed_archive_id, archived_uids) =
        auto_route_muted_threads(&store, "acc-1", inbox_id, &replies, &[], &HashSet::new())
            .unwrap();
    assert_eq!(routed_archive_id, Some(archive_id));
    assert_eq!(archived_uids, HashSet::from([11]));
    assert!(store.thread_is_muted(t1).unwrap());
    assert!(!store.thread_is_muted(t2).unwrap());
    assert!(!store.thread_is_muted(t3).unwrap());

    // Account without Archive or All Mail folder: stays locally muted, never deleted
    let mut acc2 = crate::test_support::account("carol");
    acc2.id = "acc-2".into();
    acc2.email = "carol@example.com".into();
    store.insert_account(&acc2).unwrap();
    store
        .replace_mailboxes(
            "acc-2",
            &[RemoteMailbox {
                name: "INBOX".into(),
                remote_name: "INBOX".into(),
                role: Some(MailboxRole::Inbox),
                depth: 0,
                selectable: true,
            }],
        )
        .unwrap();
    let inbox2 = store.list_mailboxes(Some("acc-2")).unwrap()[0].id;
    let root4 = make_msg(1, "root-4@x", vec![], vec!["team@example.com"], vec![]);
    store.insert_messages("acc-2", inbox2, &[root4]).unwrap();
    let t4 = store
        .list_threads(
            ThreadScope::Mailbox(inbox2),
            &ThreadFilter::default(),
            None,
            None,
            20,
        )
        .unwrap()
        .threads[0]
        .thread_id;
    store.set_threads_muted(&[t4], true, Some(20_000)).unwrap();

    let reply4 = make_msg(
        2,
        "reply-4@x",
        vec!["root-4@x".to_string()],
        vec!["team@example.com"],
        vec![],
    );
    store
        .insert_messages("acc-2", inbox2, std::slice::from_ref(&reply4))
        .unwrap();
    let (no_archive_target, no_archive_uids) =
        auto_route_muted_threads(&store, "acc-2", inbox2, &[reply4], &[], &HashSet::new()).unwrap();
    assert_eq!(no_archive_target, None);
    assert!(no_archive_uids.is_empty());
    assert!(store.thread_is_muted(t4).unwrap());
    // Still hidden from default Inbox view, visible in Muted scope
    let inbox2_threads = store
        .list_threads(
            ThreadScope::Mailbox(inbox2),
            &ThreadFilter::default(),
            None,
            None,
            20,
        )
        .unwrap();
    assert!(inbox2_threads.threads.is_empty());
}

#[test]
fn ingest_fetched_summaries_persists_bodystructure_only_for_eligible_messages() {
    let (store, _events, inbox, _) = setup_fake_sync();
    let parts = vec![
        BodyPart {
            section: "1".into(),
            transfer_encoding: "7bit".into(),
            mime_type: "text/plain".into(),
            charset: Some("utf-8".into()),
            disposition: None,
            filename: None,
            content_id: None,
            octets: 20,
            is_attachment: false,
        },
        BodyPart {
            section: "2".into(),
            transfer_encoding: "base64".into(),
            mime_type: "application/pdf".into(),
            charset: None,
            disposition: Some("attachment".into()),
            filename: Some("doc.pdf".into()),
            content_id: None,
            octets: 200_000,
            is_attachment: true,
        },
    ];
    let text_only_part = vec![BodyPart {
        section: "1".into(),
        transfer_encoding: "7bit".into(),
        mime_type: "text/plain".into(),
        charset: Some("utf-8".into()),
        disposition: None,
        filename: None,
        content_id: None,
        octets: 20,
        is_attachment: false,
    }];

    let summaries = vec![
        // Small text email (<= 128 KB, no attachments) -> must NOT persist.
        FetchedSummary {
            uid: 701,
            flags: mail_model::Flags::default(),
            internal_date: Some(1_700_000_001_000),
            size: 16 * 1024,
            header: b"Message-ID: <small@example.com>\r\nSubject: Small\r\n\r\n".to_vec(),
            text: Vec::new(),
            preview: None,
            has_attachment: Some(false),
            has_calendar: Some(false),
            body_parts: Some(text_only_part.clone()),
        },
        // Large email (> 128 KB) -> MUST persist.
        FetchedSummary {
            uid: 702,
            flags: mail_model::Flags::default(),
            internal_date: Some(1_700_000_002_000),
            size: (SELECTIVE_BODY_FETCH_THRESHOLD_BYTES as u32) + 1024,
            header: b"Message-ID: <large@example.com>\r\nSubject: Large\r\n\r\n".to_vec(),
            text: Vec::new(),
            preview: None,
            has_attachment: Some(false),
            has_calendar: Some(false),
            body_parts: Some(text_only_part.clone()),
        },
        // Unknown size (0) -> MUST persist.
        FetchedSummary {
            uid: 703,
            flags: mail_model::Flags::default(),
            internal_date: Some(1_700_000_003_000),
            size: 0,
            header: b"Message-ID: <zero@example.com>\r\nSubject: Zero\r\n\r\n".to_vec(),
            text: Vec::new(),
            preview: None,
            has_attachment: Some(false),
            has_calendar: Some(false),
            body_parts: Some(text_only_part.clone()),
        },
        // Small email WITH attachment -> MUST persist.
        FetchedSummary {
            uid: 704,
            flags: mail_model::Flags::default(),
            internal_date: Some(1_700_000_004_000),
            size: 32 * 1024,
            header: b"Message-ID: <att@example.com>\r\nSubject: Att\r\n\r\n".to_vec(),
            text: Vec::new(),
            preview: None,
            has_attachment: Some(true),
            has_calendar: Some(false),
            body_parts: Some(parts.clone()),
        },
    ];

    ingest_fetched_summaries(&store, "alice", inbox.id, summaries).unwrap();
    let uid_map = store
        .email_id_map_for_uids(inbox.id, &[701, 702, 703, 704])
        .unwrap();

    assert_eq!(store.bodystructure(uid_map[&701]).unwrap(), None);
    assert_eq!(
        store.bodystructure(uid_map[&702]).unwrap(),
        Some(text_only_part.clone())
    );
    assert_eq!(
        store.bodystructure(uid_map[&703]).unwrap(),
        Some(text_only_part)
    );
    assert_eq!(store.bodystructure(uid_map[&704]).unwrap(), Some(parts));
}

#[tokio::test]
async fn persisted_bodystructure_skips_imap_round_trip_on_worker_direct_and_restart_opens() {
    struct StatelessDirectClient {
        messages: Arc<std::collections::HashMap<u32, MockImapMessage>>,
        stats: Arc<tokio::sync::Mutex<MockImapStats>>,
        session: Option<proto_imap::StreamImapSession<tokio::io::DuplexStream>>,
        servers: Vec<tokio::task::JoinHandle<()>>,
    }

    impl StatelessDirectClient {
        async fn ensure_session(
            &mut self,
        ) -> &mut proto_imap::StreamImapSession<tokio::io::DuplexStream> {
            if self.session.is_none() {
                let (session, handle) =
                    spawn_mock_imap_connection(self.messages.clone(), self.stats.clone()).await;
                self.session = Some(session);
                self.servers.push(handle);
            }
            self.session.as_mut().unwrap()
        }

        async fn finish(mut self) -> MockImapStats {
            self.session = None;
            for handle in self.servers {
                handle.await.unwrap();
            }
            let mut guard = self.stats.lock().await;
            std::mem::take(&mut *guard)
        }
    }

    impl BodyFetchClient for StatelessDirectClient {
        async fn fetch_body_structure_with_timeout(
            &mut self,
            _remote_name: &str,
            uid: u32,
            timeout: Duration,
        ) -> Result<Option<Vec<BodyPart>>> {
            self.ensure_session()
                .await
                .fetch_body_structure_with_timeout(uid, timeout)
                .await
        }

        async fn fetch_sections_with_timeout(
            &mut self,
            _remote_name: &str,
            uid: u32,
            sections: &[&str],
            timeout: Duration,
        ) -> Result<HashMap<String, Result<Vec<u8>>>> {
            self.ensure_session()
                .await
                .fetch_sections_with_timeout(uid, sections, timeout)
                .await
        }

        async fn fetch_raw_with_timeout(
            &mut self,
            _remote_name: &str,
            uid: u32,
            timeout: Duration,
        ) -> Result<Vec<u8>> {
            self.ensure_session()
                .await
                .fetch_raw_with_timeout(uid, timeout)
                .await
        }
    }

    let (store, events, inbox, _) = setup_fake_sync();
    let header_worker = b"From: a@example.com\r\nTo: alice@example.com\r\nSubject: Worker Large\r\nMessage-ID: <worker-large@example.com>\r\nMIME-Version: 1.0\r\nContent-Type: multipart/mixed; boundary=\"mix\"\r\n\r\n";
    let header_direct = b"From: a@example.com\r\nTo: alice@example.com\r\nSubject: Direct Large\r\nMessage-ID: <direct-large@example.com>\r\nMIME-Version: 1.0\r\nContent-Type: multipart/mixed; boundary=\"mix\"\r\n\r\n";
    let plain_body = "Hello persisted bodystructure!";
    let pdf_bytes = vec![b'P'; 160 * 1024];

    let synced_parts = vec![
        BodyPart {
            section: "1".into(),
            transfer_encoding: "7bit".into(),
            mime_type: "text/plain".into(),
            charset: Some("utf-8".into()),
            disposition: None,
            filename: None,
            content_id: None,
            octets: plain_body.len() as u32,
            is_attachment: false,
        },
        BodyPart {
            section: "2".into(),
            transfer_encoding: "8bit".into(),
            mime_type: "application/pdf".into(),
            charset: None,
            disposition: Some("attachment".into()),
            filename: Some("report.pdf".into()),
            content_id: None,
            octets: pdf_bytes.len() as u32,
            is_attachment: true,
        },
    ];

    let total_size = (header_worker.len() + plain_body.len() + pdf_bytes.len()) as u32;
    ingest_fetched_summaries(
        &store,
        "alice",
        inbox.id,
        vec![
            FetchedSummary {
                uid: 801,
                flags: mail_model::Flags::default(),
                internal_date: Some(1_700_000_010_000),
                size: total_size,
                header: header_worker.to_vec(),
                text: Vec::new(),
                preview: None,
                has_attachment: Some(true),
                has_calendar: Some(false),
                body_parts: Some(synced_parts.clone()),
            },
            FetchedSummary {
                uid: 802,
                flags: mail_model::Flags::default(),
                internal_date: Some(1_700_000_020_000),
                size: total_size,
                header: header_direct.to_vec(),
                text: Vec::new(),
                preview: None,
                has_attachment: Some(true),
                has_calendar: Some(false),
                body_parts: Some(synced_parts),
            },
        ],
    )
    .unwrap();
    let uid_map = store.email_id_map_for_uids(inbox.id, &[801, 802]).unwrap();
    let worker_email_id = uid_map[&801];
    let direct_email_id = uid_map[&802];

    let mut messages = std::collections::HashMap::new();
    messages.insert(
        801,
        MockImapMessage {
            raw: Vec::new(),
            bodystructure_reply: String::new(),
            sections: std::collections::HashMap::from([
                ("HEADER".to_owned(), header_worker.to_vec()),
                ("1".to_owned(), plain_body.as_bytes().to_vec()),
                ("2".to_owned(), pdf_bytes.clone()),
            ]),
        },
    );
    messages.insert(
        802,
        MockImapMessage {
            raw: Vec::new(),
            bodystructure_reply: String::new(),
            sections: std::collections::HashMap::from([
                ("HEADER".to_owned(), header_direct.to_vec()),
                ("1".to_owned(), plain_body.as_bytes().to_vec()),
                ("2".to_owned(), pdf_bytes.clone()),
            ]),
        },
    );

    // 1. Worker path (fresh client, empty in-memory cache) -> 0 BODYSTRUCTURE, 1 section fetch.
    let mut worker_client = spawn_mock_imap_server(messages.clone()).await;
    let rendered = fetch_body_with(
        &mut worker_client,
        &store,
        &events,
        worker_email_id,
        SELECTIVE_BODY_FETCH_THRESHOLD_BYTES,
    )
    .await
    .unwrap();
    assert_eq!(rendered.text, plain_body);
    assert_eq!(rendered.attachments.len(), 1);
    let worker_stats = worker_client.finish().await;
    assert_eq!(worker_stats.bodystructure_fetches, 0);
    assert_eq!(worker_stats.section_fetches, 1);
    assert_eq!(worker_stats.raw_fetches, 0);

    // 2. Direct path (stateless DirectBodyFetchClient equivalent, no in-memory cache) -> 0 BODYSTRUCTURE, 1 section fetch.
    let mut direct_client = StatelessDirectClient {
        messages: Arc::new(messages.clone()),
        stats: Arc::new(tokio::sync::Mutex::new(MockImapStats::default())),
        session: None,
        servers: Vec::new(),
    };
    let direct_rendered = fetch_body_with(
        &mut direct_client,
        &store,
        &events,
        direct_email_id,
        SELECTIVE_BODY_FETCH_THRESHOLD_BYTES,
    )
    .await
    .unwrap();
    assert_eq!(direct_rendered.text, plain_body);
    let direct_stats = direct_client.finish().await;
    assert_eq!(direct_stats.bodystructure_fetches, 0);
    assert_eq!(direct_stats.section_fetches, 1);
    assert_eq!(direct_stats.raw_fetches, 0);

    // 3. Re-created client (simulating app restart / attachment download after busy-worker open)
    //    downloads attachment with 0 BODYSTRUCTURE fetches.
    let mut restarted_client = spawn_mock_imap_server(messages).await;
    let dir = temp_attachment_dir("persisted-after-direct-open");
    let saved_path = save_attachment_with(&mut restarted_client, &store, direct_email_id, 0, &dir)
        .await
        .unwrap();
    let restart_stats = restarted_client.finish().await;
    assert_eq!(std::fs::read(&saved_path).unwrap(), pdf_bytes);
    assert_eq!(restart_stats.bodystructure_fetches, 0);
    assert_eq!(restart_stats.section_fetches, 1);
    assert_eq!(restart_stats.raw_fetches, 0);
    let _ = std::fs::remove_dir_all(&dir);
}

#[tokio::test]
async fn premigration_miss_persists_bodystructure_and_stale_persisted_clears_on_fallback() {
    let (store, events, inbox, _) = setup_fake_sync();
    let header = b"From: a@example.com\r\nTo: alice@example.com\r\nSubject: Premig\r\nMessage-ID: <premig@example.com>\r\nMIME-Version: 1.0\r\nContent-Type: multipart/mixed; boundary=\"mix\"\r\n\r\n";
    let plain_body = "Pre-migration body";
    let pdf_bytes = vec![b'Q'; 160 * 1024];
    let total_size = (header.len() + plain_body.len() + pdf_bytes.len()) as u32;

    // 1. Pre-migration email: no email_bodystructure row initially.
    let premig_id = seed_uncached_email_with_size(&store, &inbox, 901, header, total_size);
    assert_eq!(store.bodystructure(premig_id).unwrap(), None);

    let bs = format!(
        "((\"TEXT\" \"PLAIN\" (\"CHARSET\" \"UTF-8\") NIL NIL \"7BIT\" {} 1 NIL NIL NIL NIL)\
        (\"APPLICATION\" \"PDF\" (\"NAME\" \"old.pdf\") NIL NIL \"8BIT\" {} NIL (\"ATTACHMENT\" (\"FILENAME\" \"old.pdf\")) NIL NIL) \
        \"MIXED\" (\"BOUNDARY\" \"mix\") NIL NIL NIL)",
        plain_body.len(),
        pdf_bytes.len(),
    );

    let mut messages = std::collections::HashMap::new();
    messages.insert(
        901,
        MockImapMessage {
            raw: Vec::new(),
            bodystructure_reply: bs,
            sections: std::collections::HashMap::from([
                ("HEADER".to_owned(), header.to_vec()),
                ("1".to_owned(), plain_body.as_bytes().to_vec()),
                ("2".to_owned(), pdf_bytes.clone()),
            ]),
        },
    );

    // First open fetches BODYSTRUCTURE once and persists it to SQLite.
    let mut first_client = spawn_mock_imap_server(messages.clone()).await;
    let body = fetch_body_with(
        &mut first_client,
        &store,
        &events,
        premig_id,
        SELECTIVE_BODY_FETCH_THRESHOLD_BYTES,
    )
    .await
    .unwrap();
    assert_eq!(body.text, plain_body);
    let first_stats = first_client.finish().await;
    assert_eq!(first_stats.bodystructure_fetches, 1);
    assert_eq!(first_stats.section_fetches, 1);
    assert!(store.bodystructure(premig_id).unwrap().is_some());

    // Fresh client (simulating restart) downloads attachment with 0 BODYSTRUCTURE fetches.
    let mut second_client = spawn_mock_imap_server(messages).await;
    let dir = temp_attachment_dir("premig-attachment-reuse");
    let saved_path = save_attachment_with(&mut second_client, &store, premig_id, 0, &dir)
        .await
        .unwrap();
    let second_stats = second_client.finish().await;
    assert_eq!(std::fs::read(&saved_path).unwrap(), pdf_bytes);
    assert_eq!(second_stats.bodystructure_fetches, 0);
    assert_eq!(second_stats.section_fetches, 1);
    let _ = std::fs::remove_dir_all(&dir);

    // 2. Stale persisted BODYSTRUCTURE that fails to match server sections falls back to raw
    //    and clears the stale row from SQLite.
    let stale_raw = b"From: a@example.com\r\nTo: alice@example.com\r\nSubject: Stale\r\nMessage-ID: <stale@example.com>\r\nContent-Type: text/plain; charset=utf-8\r\n\r\nRaw fallback text";
    let stale_id = seed_uncached_email_with_size(&store, &inbox, 902, stale_raw, 256 * 1024);
    store
        .save_bodystructure(
            stale_id,
            &[BodyPart {
                section: "9.9".into(), // Does not exist on server
                transfer_encoding: "7bit".into(),
                mime_type: "text/plain".into(),
                charset: Some("utf-8".into()),
                disposition: None,
                filename: None,
                content_id: None,
                octets: 20,
                is_attachment: false,
            }],
        )
        .unwrap();
    assert!(store.bodystructure(stale_id).unwrap().is_some());

    let mut stale_messages = std::collections::HashMap::new();
    stale_messages.insert(
        902,
        MockImapMessage {
            raw: stale_raw.to_vec(),
            bodystructure_reply: String::new(),
            sections: std::collections::HashMap::from([(
                "HEADER".to_owned(),
                b"From: a@example.com\r\nSubject: Stale\r\n\r\n".to_vec(),
            )]),
        },
    );
    let mut stale_client = spawn_mock_imap_server(stale_messages).await;
    let stale_body = fetch_body_with(
        &mut stale_client,
        &store,
        &events,
        stale_id,
        SELECTIVE_BODY_FETCH_THRESHOLD_BYTES,
    )
    .await
    .unwrap();
    assert_eq!(stale_body.text, "Raw fallback text");
    let stale_stats = stale_client.finish().await;
    assert_eq!(stale_stats.bodystructure_fetches, 0);
    assert_eq!(stale_stats.section_fetches, 1);
    assert_eq!(stale_stats.raw_fetches, 1);
    assert_eq!(
        store.bodystructure(stale_id).unwrap(),
        None,
        "stale persisted BODYSTRUCTURE must be cleared after triggering raw fallback"
    );

    // 3. UIDVALIDITY reset clears email_bodystructure rows for that mailbox.
    reset_mailbox_uidvalidity(&store, "alice", inbox.id, Some(999)).unwrap();
    assert_eq!(store.bodystructure(premig_id).unwrap(), None);
}

fn sample_body_part(section: &str) -> BodyPart {
    BodyPart {
        section: section.into(),
        transfer_encoding: "7bit".into(),
        mime_type: "text/plain".into(),
        charset: Some("utf-8".into()),
        disposition: None,
        filename: None,
        content_id: None,
        octets: 12,
        is_attachment: false,
    }
}

#[tokio::test]
async fn bodystructure_cache_promotes_hits_and_evicts_least_recently_used() {
    let mut cache = VecDeque::new();
    for uid in 1..=(MAX_CACHED_BODYSTRUCTURES as u32) {
        insert_cached_bodystructure(
            &mut cache,
            "INBOX",
            uid,
            vec![sample_body_part(&uid.to_string())],
        );
    }
    assert_eq!(cache.len(), MAX_CACHED_BODYSTRUCTURES);
    assert_eq!(cache.front().map(|(key, _)| key.1), Some(1));

    // Accessing UID 1 promotes it to the back so UID 2 becomes the oldest entry.
    let hit = get_cached_bodystructure(&mut cache, "INBOX", 1).unwrap();
    assert_eq!(hit[0].section, "1");
    assert_eq!(cache.front().map(|(key, _)| key.1), Some(2));
    assert_eq!(cache.back().map(|(key, _)| key.1), Some(1));

    // Inserting one more entry evicts UID 2 while retaining promoted UID 1.
    let next_uid = MAX_CACHED_BODYSTRUCTURES as u32 + 1;
    insert_cached_bodystructure(
        &mut cache,
        "INBOX",
        next_uid,
        vec![sample_body_part(&next_uid.to_string())],
    );
    assert_eq!(cache.len(), MAX_CACHED_BODYSTRUCTURES);
    assert!(get_cached_bodystructure(&mut cache, "INBOX", 2).is_none());
    assert!(get_cached_bodystructure(&mut cache, "INBOX", 1).is_some());

    // Worker::fetch_cached_body_structure serves hits and promotes LRU for both timeout modes.
    let (store, events, _, _) = setup_fake_sync();
    let (_cmd_tx, cmd_rx) = mpsc::unbounded_channel();
    let mut worker = Worker::new(
        crate::test_support::account("alice"),
        Arc::new(RwLock::new(Some("secret".into()))),
        Arc::new(RwLock::new(None)),
        TokenCache::default(),
        Arc::clone(&store),
        events,
        cmd_rx,
        Arc::new(Semaphore::new(crate::BACKGROUND_BLOCKING_PERMITS)),
    );
    insert_cached_bodystructure(
        &mut worker.bodystructure_cache,
        "INBOX",
        10,
        vec![sample_body_part("10")],
    );
    insert_cached_bodystructure(
        &mut worker.bodystructure_cache,
        "INBOX",
        20,
        vec![sample_body_part("20")],
    );

    let from_body_client = worker
        .fetch_cached_body_structure("INBOX", 10, Some(Duration::from_secs(5)))
        .await
        .unwrap()
        .unwrap();
    assert_eq!(from_body_client[0].section, "10");
    assert_eq!(
        worker.bodystructure_cache.back().map(|(key, _)| key.1),
        Some(10)
    );

    let from_attachment_client = worker
        .fetch_cached_body_structure("INBOX", 20, None)
        .await
        .unwrap()
        .unwrap();
    assert_eq!(from_attachment_client[0].section, "20");
    assert_eq!(
        worker.bodystructure_cache.back().map(|(key, _)| key.1),
        Some(20)
    );
}

#[tokio::test]
async fn lookup_body_or_remote_returns_remote_on_miss_and_cached_on_hit() {
    let (store, _, inbox, _) = setup_fake_sync();
    let header = b"From: a@example.com\r\nTo: alice@example.com\r\nSubject: Lookup\r\nMessage-ID: <lookup@example.com>\r\n\r\n";
    let email_id = seed_uncached_email_with_size(&store, &inbox, 55, header, 4096);
    let persisted = vec![sample_body_part("1")];
    store.save_bodystructure(email_id, &persisted).unwrap();

    match lookup_body_or_remote(&store, email_id).await.unwrap() {
        BodyLookup::Remote(remote_name, uid, size, parts) => {
            assert_eq!(remote_name, inbox.remote_name);
            assert_eq!(uid, 55);
            assert_eq!(size, 4096);
            assert_eq!(parts, Some(persisted));
        }
        BodyLookup::Cached(_) => panic!("expected remote lookup before body is cached"),
    }

    let cached = mail_mime::render(
        b"From: a@example.com\r\nSubject: Lookup\r\nContent-Type: text/plain; charset=utf-8\r\n\r\nCached body text",
    )
    .unwrap();
    store.save_body(email_id, &cached).unwrap();

    match lookup_body_or_remote(&store, email_id).await.unwrap() {
        BodyLookup::Cached(body) => assert_eq!(body.text, "Cached body text"),
        BodyLookup::Remote(..) => panic!("expected cached lookup after saving body"),
    }
}

#[tokio::test]
async fn fetch_and_save_body_with_timeout_maps_timeout_and_saves_success() {
    let (store, events, inbox, _) = setup_fake_sync();
    let raw = b"From: a@example.com\r\nTo: alice@example.com\r\nSubject: Timeout\r\nMessage-ID: <timeout@example.com>\r\nContent-Type: text/plain; charset=utf-8\r\n\r\nSaved after fetch";
    let email_id = seed_uncached_email_with_size(&store, &inbox, 77, raw, raw.len() as u32);

    let err = fetch_and_save_body_within(
        &store,
        &events,
        email_id,
        Duration::from_millis(20),
        async |_deadline| {
            std::future::pending::<Result<(FetchedBodyPayload, BodyStructureUpdate)>>().await
        },
    )
    .await
    .unwrap_err();
    assert!(matches!(err, Error::Network(ref msg) if msg == "body fetch timed out"));
    assert!(store.body(email_id).unwrap().is_none());

    let saved_parts = vec![sample_body_part("1")];
    let rendered = fetch_and_save_body_with_timeout(&store, &events, email_id, async |_deadline| {
        Ok((
            FetchedBodyPayload::Raw(raw.to_vec()),
            BodyStructureUpdate::Save(saved_parts.clone()),
        ))
    })
    .await
    .unwrap();
    assert_eq!(rendered.text, "Saved after fetch");
    assert_eq!(
        store.body(email_id).unwrap().unwrap().text,
        "Saved after fetch"
    );
    assert_eq!(store.bodystructure(email_id).unwrap(), Some(saved_parts));
}

#[tokio::test]
async fn reset_stale_mailbox_uidvalidity_purges_target_cache_and_resets_store() {
    let (store, events, inbox, archive) = setup_fake_sync();
    let header = b"From: a@example.com\r\nTo: alice@example.com\r\nSubject: Stale\r\nMessage-ID: <stale-reset@example.com>\r\n\r\n";
    let inbox_email = seed_uncached_email_with_size(&store, &inbox, 11, header, 1024);
    store
        .save_bodystructure(inbox_email, &[sample_body_part("1")])
        .unwrap();
    store
        .save_mailbox_sync_state(
            inbox.id,
            &MailboxSyncState {
                uidvalidity: Some(100),
                uidnext: Some(20),
                highest_modseq: Some(5),
                sync_since: None,
                synced_at: Some(1),
            },
        )
        .unwrap();

    let (_cmd_tx, cmd_rx) = mpsc::unbounded_channel();
    let mut worker = Worker::new(
        crate::test_support::account("alice"),
        Arc::new(RwLock::new(Some("secret".into()))),
        Arc::new(RwLock::new(None)),
        TokenCache::default(),
        Arc::clone(&store),
        events,
        cmd_rx,
        Arc::new(Semaphore::new(crate::BACKGROUND_BLOCKING_PERMITS)),
    );
    insert_cached_bodystructure(
        &mut worker.bodystructure_cache,
        &inbox.remote_name,
        11,
        vec![sample_body_part("1")],
    );
    insert_cached_bodystructure(
        &mut worker.bodystructure_cache,
        &archive.remote_name,
        22,
        vec![sample_body_part("1")],
    );

    worker
        .reset_stale_mailbox_uidvalidity(&inbox.remote_name, inbox.id, Some(200))
        .await
        .unwrap();

    assert_eq!(worker.bodystructure_cache.len(), 1);
    assert_eq!(
        worker
            .bodystructure_cache
            .front()
            .map(|(key, _)| key.clone()),
        Some((archive.remote_name.clone(), 22))
    );
    assert_eq!(store.bodystructure(inbox_email).unwrap(), None);
    assert!(store.local_uids(inbox.id).unwrap().is_empty());
}

#[tokio::test]
async fn save_attachment_decodes_uncached_rfc2047_and_rfc2231_filenames_without_raw_fallback() {
    let (store, _events, inbox, _) = setup_fake_sync();
    let att0_bytes = b"RFC2047 PDF payload".to_vec();
    let att1_bytes = b"RFC2231 PDF payload".to_vec();
    let att0_b64 = "UkZDMjA0NyBQREYgcGF5bG9hZA==";
    let att1_b64 = "UkZDMjIzMSBQREYgcGF5bG9hZA==";
    let body_padding = "X".repeat(128 * 1024);

    let rfc2047_name = "=?UTF-8?B?5oql5ZGKMjAyNi5wZGY=?="; // "报告2026.pdf"
    let rfc2231_name = "UTF-8''%E6%B5%8B%E8%AF%95%20file.pdf"; // "测试 file.pdf"
    let raw = format!(
        "From: sender@example.com\r\n\
         To: alice@example.com\r\n\
         Subject: Encoded attachments\r\n\
         MIME-Version: 1.0\r\n\
         Content-Type: multipart/mixed; boundary=\"enc\"\r\n\r\n\
         --enc\r\n\
         Content-Type: text/plain; charset=utf-8\r\n\r\n\
         {body_padding}\r\n\
         --enc\r\n\
         Content-Type: application/pdf; name=\"{rfc2047_name}\"\r\n\
         Content-Disposition: attachment; filename=\"{rfc2047_name}\"\r\n\
         Content-Transfer-Encoding: base64\r\n\r\n\
         {att0_b64}\r\n\
         --enc\r\n\
         Content-Type: application/pdf\r\n\
         Content-Disposition: attachment; filename*={rfc2231_name}\r\n\
         Content-Transfer-Encoding: base64\r\n\r\n\
         {att1_b64}\r\n\
         --enc--\r\n"
    )
    .into_bytes();

    let email_id = seed_email_for_attachment_test(&store, &inbox, 950, &raw, false);
    let persisted_parts = vec![
        BodyPart {
            section: "1".into(),
            transfer_encoding: "7bit".into(),
            mime_type: "text/plain".into(),
            charset: Some("utf-8".into()),
            disposition: None,
            filename: None,
            content_id: None,
            octets: body_padding.len() as u32,
            is_attachment: false,
        },
        BodyPart {
            section: "2".into(),
            transfer_encoding: "base64".into(),
            mime_type: "application/pdf".into(),
            charset: None,
            disposition: Some("attachment".into()),
            filename: Some(rfc2047_name.into()),
            content_id: None,
            octets: att0_b64.len() as u32,
            is_attachment: true,
        },
        BodyPart {
            section: "3".into(),
            transfer_encoding: "base64".into(),
            mime_type: "application/pdf".into(),
            charset: None,
            disposition: Some("attachment".into()),
            filename: Some(rfc2231_name.into()),
            content_id: None,
            octets: att1_b64.len() as u32,
            is_attachment: true,
        },
    ];
    store
        .save_bodystructure(email_id, &persisted_parts)
        .unwrap();

    let messages = std::collections::HashMap::from([(
        950,
        MockImapMessage {
            raw: raw.clone(),
            bodystructure_reply: String::new(),
            sections: std::collections::HashMap::from([
                ("2".to_owned(), att0_b64.as_bytes().to_vec()),
                ("3".to_owned(), att1_b64.as_bytes().to_vec()),
            ]),
        },
    )]);

    // 1. Single uncached downloads via save_attachment_with
    let mut single_client = spawn_mock_imap_server(messages.clone()).await;
    let single_dir = temp_attachment_dir("encoded-single");
    let path0 = save_attachment_with(&mut single_client, &store, email_id, 0, &single_dir)
        .await
        .unwrap();
    let path1 = save_attachment_with(&mut single_client, &store, email_id, 1, &single_dir)
        .await
        .unwrap();
    let single_stats = single_client.finish().await;

    assert_eq!(
        std::path::Path::new(&path0)
            .file_name()
            .unwrap()
            .to_string_lossy(),
        crate::safe_file_name("报告2026.pdf")
    );
    assert_eq!(std::fs::read(&path0).unwrap(), att0_bytes);
    assert_eq!(
        std::path::Path::new(&path1)
            .file_name()
            .unwrap()
            .to_string_lossy(),
        crate::safe_file_name("测试 file.pdf")
    );
    assert_eq!(std::fs::read(&path1).unwrap(), att1_bytes);
    assert_eq!(
        single_stats.raw_fetches, 0,
        "single encoded downloads must not fall back to raw; raw_bytes={} section_bytes={}",
        single_stats.raw_bytes, single_stats.section_bytes
    );
    assert_eq!(single_stats.raw_bytes, 0);
    assert_eq!(single_stats.section_fetches, 2);
    assert_eq!(single_stats.section_bytes, att0_b64.len() + att1_b64.len());
    assert!(
        store.bodystructure(email_id).unwrap().is_some(),
        "valid email_bodystructure row must be retained after single encoded downloads"
    );
    let _ = std::fs::remove_dir_all(&single_dir);

    // 2. Bulk uncached export via save_attachments_with_cache_mode
    let mut bulk_client = spawn_mock_imap_server(messages).await;
    let bulk_dir = temp_attachment_dir("encoded-bulk");
    let bulk_results = save_attachments_with_cache_mode(
        &mut bulk_client,
        &store,
        email_id,
        &[0, 1],
        &bulk_dir,
        false,
    )
    .await
    .unwrap();
    let bulk_stats = bulk_client.finish().await;

    assert_eq!(bulk_results.len(), 2);
    let bulk_path0 = bulk_results[0].as_ref().unwrap();
    let bulk_path1 = bulk_results[1].as_ref().unwrap();
    assert_eq!(
        std::path::Path::new(bulk_path0)
            .file_name()
            .unwrap()
            .to_string_lossy(),
        crate::safe_file_name("报告2026.pdf")
    );
    assert_eq!(std::fs::read(bulk_path0).unwrap(), att0_bytes);
    assert_eq!(
        std::path::Path::new(bulk_path1)
            .file_name()
            .unwrap()
            .to_string_lossy(),
        crate::safe_file_name("测试 file.pdf")
    );
    assert_eq!(std::fs::read(bulk_path1).unwrap(), att1_bytes);
    assert_eq!(
        bulk_stats.raw_fetches, 0,
        "bulk encoded export must not fall back to raw; raw_bytes={} section_bytes={}",
        bulk_stats.raw_bytes, bulk_stats.section_bytes
    );
    assert_eq!(bulk_stats.raw_bytes, 0);
    assert_eq!(bulk_stats.section_fetches, 1);
    assert_eq!(bulk_stats.section_bytes, att0_b64.len() + att1_b64.len());
    assert!(
        store.bodystructure(email_id).unwrap().is_some(),
        "valid email_bodystructure row must be retained after bulk encoded export"
    );
    let _ = std::fs::remove_dir_all(&bulk_dir);
}

#[tokio::test]
async fn save_attachment_preserves_bodystructure_on_intentional_raw_fallbacks() {
    let (store, _events, inbox, _) = setup_fake_sync();

    // 1. Undecodable encoded headers (malformed RFC 2047 + unsupported RFC 2231 charset)
    let att_b64 = "UERGLURBVEE="; // "PDF-DATA"
    let undecodable_raw = format!(
        "From: a@example.com\r\nTo: alice@example.com\r\nSubject: Undecodable\r\nMIME-Version: 1.0\r\n\
         Content-Type: multipart/mixed; boundary=\"u\"\r\n\r\n\
         --u\r\nContent-Type: text/plain\r\n\r\nHi\r\n\
         --u\r\nContent-Type: application/pdf\r\nContent-Disposition: attachment; filename=\"=?UTF-8?X?YWJj?=\"\r\nContent-Transfer-Encoding: base64\r\n\r\n{att_b64}\r\n\
         --u\r\nContent-Type: application/pdf\r\nContent-Disposition: attachment; filename*=UNKNOWN-CS''%E6%B5%8B.pdf\r\nContent-Transfer-Encoding: base64\r\n\r\n{att_b64}\r\n\
         --u--\r\n"
    )
    .into_bytes();
    let undecodable_id =
        seed_email_for_attachment_test(&store, &inbox, 951, &undecodable_raw, false);
    store
        .save_bodystructure(
            undecodable_id,
            &[
                BodyPart {
                    section: "2".into(),
                    transfer_encoding: "base64".into(),
                    mime_type: "application/pdf".into(),
                    charset: None,
                    disposition: Some("attachment".into()),
                    filename: Some("=?UTF-8?X?YWJj?=".into()),
                    content_id: None,
                    octets: att_b64.len() as u32,
                    is_attachment: true,
                },
                BodyPart {
                    section: "3".into(),
                    transfer_encoding: "base64".into(),
                    mime_type: "application/pdf".into(),
                    charset: None,
                    disposition: Some("attachment".into()),
                    filename: Some("UNKNOWN-CS''%E6%B5%8B.pdf".into()),
                    content_id: None,
                    octets: att_b64.len() as u32,
                    is_attachment: true,
                },
            ],
        )
        .unwrap();

    // 2. Unnamed message/rfc822 attachment
    let rfc822_raw = b"From: a@example.com\r\nTo: alice@example.com\r\nSubject: Forwarded\r\nMIME-Version: 1.0\r\n\
         Content-Type: multipart/mixed; boundary=\"r\"\r\n\r\n\
         --r\r\nContent-Type: text/plain\r\n\r\nSee attached\r\n\
         --r\r\nContent-Type: message/rfc822\r\nContent-Disposition: attachment\r\n\r\n\
         From: inner@example.com\r\nSubject: Inner Msg\r\n\r\nInner body\r\n\
         --r--\r\n"
        .to_vec();
    let rfc822_id = seed_email_for_attachment_test(&store, &inbox, 952, &rfc822_raw, false);
    store
        .save_bodystructure(
            rfc822_id,
            &[BodyPart {
                section: "2".into(),
                transfer_encoding: "7bit".into(),
                mime_type: "message/rfc822".into(),
                charset: None,
                disposition: Some("attachment".into()),
                filename: None,
                content_id: None,
                octets: 60,
                is_attachment: true,
            }],
        )
        .unwrap();

    // 3. RFC 2047 and RFC 2231 encoded winmail.dat (TNEF) filenames with octet-stream MIME type
    let tnef_b64 = "VE5FRi1QQVlMT0FE"; // "TNEF-PAYLOAD"
    let tnef_2047_raw = format!(
        "From: a@example.com\r\nTo: alice@example.com\r\nSubject: Encoded TNEF 2047\r\nMIME-Version: 1.0\r\n\
         Content-Type: multipart/mixed; boundary=\"t1\"\r\n\r\n\
         --t1\r\nContent-Type: text/plain\r\n\r\nHi\r\n\
         --t1\r\nContent-Type: application/octet-stream\r\nContent-Disposition: attachment; filename=\"=?UTF-8?B?d2lubWFpbC5kYXQ=?=\"\r\nContent-Transfer-Encoding: base64\r\n\r\n{tnef_b64}\r\n\
         --t1--\r\n"
    )
    .into_bytes();
    let tnef_2047_id = seed_email_for_attachment_test(&store, &inbox, 953, &tnef_2047_raw, false);
    store
        .save_bodystructure(
            tnef_2047_id,
            &[BodyPart {
                section: "2".into(),
                transfer_encoding: "base64".into(),
                mime_type: "application/octet-stream".into(),
                charset: None,
                disposition: Some("attachment".into()),
                filename: Some("=?UTF-8?B?d2lubWFpbC5kYXQ=?=".into()),
                content_id: None,
                octets: tnef_b64.len() as u32,
                is_attachment: true,
            }],
        )
        .unwrap();

    let tnef_2231_raw = format!(
        "From: a@example.com\r\nTo: alice@example.com\r\nSubject: Encoded TNEF 2231\r\nMIME-Version: 1.0\r\n\
         Content-Type: multipart/mixed; boundary=\"t2\"\r\n\r\n\
         --t2\r\nContent-Type: text/plain\r\n\r\nHi\r\n\
         --t2\r\nContent-Type: application/octet-stream\r\nContent-Disposition: attachment; filename*=UTF-8''winmail.dat\r\nContent-Transfer-Encoding: base64\r\n\r\n{tnef_b64}\r\n\
         --t2--\r\n"
    )
    .into_bytes();
    let tnef_2231_id = seed_email_for_attachment_test(&store, &inbox, 954, &tnef_2231_raw, false);
    store
        .save_bodystructure(
            tnef_2231_id,
            &[BodyPart {
                section: "2".into(),
                transfer_encoding: "base64".into(),
                mime_type: "application/octet-stream".into(),
                charset: None,
                disposition: Some("attachment".into()),
                filename: Some("UTF-8''winmail.dat".into()),
                content_id: None,
                octets: tnef_b64.len() as u32,
                is_attachment: true,
            }],
        )
        .unwrap();

    // 4. Non-encoded empty filename header uses default naming rules without raw fallback
    let ics_bytes = b"BEGIN:VCALENDAR\r\nEND:VCALENDAR\r\n";
    let empty_name_raw = format!(
        "From: a@example.com\r\nTo: alice@example.com\r\nSubject: Empty Names\r\nMIME-Version: 1.0\r\n\
         Content-Type: multipart/mixed; boundary=\"e\"\r\n\r\n\
         --e\r\nContent-Type: text/calendar\r\nContent-Disposition: attachment; filename=\"\"\r\n\r\n{}\r\n\
         --e\r\nContent-Type: application/pdf\r\nContent-Disposition: attachment; filename=\"\"\r\nContent-Transfer-Encoding: base64\r\n\r\n{att_b64}\r\n\
         --e--\r\n",
        String::from_utf8_lossy(ics_bytes)
    )
    .into_bytes();
    let empty_name_id = seed_email_for_attachment_test(&store, &inbox, 955, &empty_name_raw, false);
    store
        .save_bodystructure(
            empty_name_id,
            &[
                BodyPart {
                    section: "1".into(),
                    transfer_encoding: "7bit".into(),
                    mime_type: "text/calendar".into(),
                    charset: None,
                    disposition: Some("attachment".into()),
                    filename: Some(String::new()),
                    content_id: None,
                    octets: ics_bytes.len() as u32,
                    is_attachment: true,
                },
                BodyPart {
                    section: "2".into(),
                    transfer_encoding: "base64".into(),
                    mime_type: "application/pdf".into(),
                    charset: None,
                    disposition: Some("attachment".into()),
                    filename: Some(String::new()),
                    content_id: None,
                    octets: att_b64.len() as u32,
                    is_attachment: true,
                },
            ],
        )
        .unwrap();

    let messages = std::collections::HashMap::from([
        (
            951,
            MockImapMessage {
                raw: undecodable_raw,
                bodystructure_reply: String::new(),
                sections: std::collections::HashMap::new(),
            },
        ),
        (
            952,
            MockImapMessage {
                raw: rfc822_raw,
                bodystructure_reply: String::new(),
                sections: std::collections::HashMap::new(),
            },
        ),
        (
            953,
            MockImapMessage {
                raw: tnef_2047_raw,
                bodystructure_reply: String::new(),
                sections: std::collections::HashMap::new(),
            },
        ),
        (
            954,
            MockImapMessage {
                raw: tnef_2231_raw,
                bodystructure_reply: String::new(),
                sections: std::collections::HashMap::new(),
            },
        ),
        (
            955,
            MockImapMessage {
                raw: empty_name_raw,
                bodystructure_reply: String::new(),
                sections: std::collections::HashMap::from([
                    ("1".to_owned(), ics_bytes.to_vec()),
                    ("2".to_owned(), att_b64.as_bytes().to_vec()),
                ]),
            },
        ),
    ]);

    let mut client = spawn_mock_imap_server(messages).await;
    let dir = temp_attachment_dir("intentional-fallbacks");

    // Undecodable headers: single + bulk both fall back to raw and preserve bodystructure
    let p_undec_single = save_attachment_with(&mut client, &store, undecodable_id, 0, &dir)
        .await
        .unwrap();
    assert_eq!(std::fs::read(&p_undec_single).unwrap(), b"PDF-DATA");
    assert!(store.bodystructure(undecodable_id).unwrap().is_some());

    let p_undec_bulk =
        save_attachments_with_cache_mode(&mut client, &store, undecodable_id, &[0, 1], &dir, false)
            .await
            .unwrap();
    assert!(p_undec_bulk.iter().all(Result::is_ok));
    assert!(store.bodystructure(undecodable_id).unwrap().is_some());

    // Unnamed message/rfc822: single + bulk both fall back to raw and preserve bodystructure
    let p_rfc822 = save_attachment_with(&mut client, &store, rfc822_id, 0, &dir)
        .await
        .unwrap();
    assert!(std::path::Path::new(&p_rfc822).exists());
    assert!(store.bodystructure(rfc822_id).unwrap().is_some());

    let p_rfc822_bulk =
        save_attachments_with_cache_mode(&mut client, &store, rfc822_id, &[0], &dir, false)
            .await
            .unwrap();
    assert!(p_rfc822_bulk[0].is_ok());
    assert!(store.bodystructure(rfc822_id).unwrap().is_some());

    // Encoded TNEF filenames: both RFC 2047 and RFC 2231 trigger raw fallback and preserve bodystructure
    let p_tnef_2047 = save_attachment_with(&mut client, &store, tnef_2047_id, 0, &dir)
        .await
        .unwrap();
    assert_eq!(std::fs::read(&p_tnef_2047).unwrap(), b"TNEF-PAYLOAD");
    assert!(store.bodystructure(tnef_2047_id).unwrap().is_some());

    let p_tnef_2231_bulk =
        save_attachments_with_cache_mode(&mut client, &store, tnef_2231_id, &[0], &dir, false)
            .await
            .unwrap();
    assert_eq!(
        std::fs::read(p_tnef_2231_bulk[0].as_ref().unwrap()).unwrap(),
        b"TNEF-PAYLOAD"
    );
    assert!(store.bodystructure(tnef_2231_id).unwrap().is_some());

    // Non-encoded empty filename headers use default names via selective section fetch (0 raw fetches)
    let p_ics = save_attachment_with(&mut client, &store, empty_name_id, 0, &dir)
        .await
        .unwrap();
    assert_eq!(
        std::path::Path::new(&p_ics)
            .file_name()
            .unwrap()
            .to_string_lossy(),
        "invite.ics"
    );
    let p_att2 = save_attachment_with(&mut client, &store, empty_name_id, 1, &dir)
        .await
        .unwrap();
    assert_eq!(
        std::path::Path::new(&p_att2)
            .file_name()
            .unwrap()
            .to_string_lossy(),
        "attachment-2"
    );
    assert!(store.bodystructure(empty_name_id).unwrap().is_some());

    let stats = client.finish().await;
    assert_eq!(stats.raw_fetches, 6);
    assert_eq!(stats.section_fetches, 2);
    let _ = std::fs::remove_dir_all(&dir);
}

#[tokio::test]
async fn save_attachment_evicts_stale_persisted_bodystructure_on_decoded_filename_or_index_mismatch()
 {
    let (store, _events, inbox, _) = setup_fake_sync();
    let att_b64 = "QUNUVUFMLURBVEE="; // "ACTUAL-DATA"
    let raw = format!(
        "From: a@example.com\r\nTo: alice@example.com\r\nSubject: Stale BS\r\nMIME-Version: 1.0\r\n\
         Content-Type: multipart/mixed; boundary=\"s\"\r\n\r\n\
         --s\r\nContent-Type: text/plain\r\n\r\nBody\r\n\
         --s\r\nContent-Type: application/pdf\r\nContent-Disposition: attachment; filename=\"actual.pdf\"\r\nContent-Transfer-Encoding: base64\r\n\r\n{att_b64}\r\n\
         --s--\r\n"
    )
    .into_bytes();

    // 1. Cached attachment filename ("actual.pdf") mismatches decoded persisted BODYSTRUCTURE filename ("stale.pdf")
    let stale_name_id = seed_email_for_attachment_test(&store, &inbox, 956, &raw, true);
    store
        .save_bodystructure(
            stale_name_id,
            &[BodyPart {
                section: "2".into(),
                transfer_encoding: "base64".into(),
                mime_type: "application/pdf".into(),
                charset: None,
                disposition: Some("attachment".into()),
                filename: Some("=?UTF-8?B?c3RhbGUucGRm?=".into()), // "stale.pdf"
                content_id: None,
                octets: att_b64.len() as u32,
                is_attachment: true,
            }],
        )
        .unwrap();

    // 2. Missing attachment index in stale persisted BODYSTRUCTURE during bulk export
    let stale_index_id = seed_email_for_attachment_test(&store, &inbox, 957, &raw, false);
    store
        .save_bodystructure(
            stale_index_id,
            &[BodyPart {
                section: "1".into(),
                transfer_encoding: "7bit".into(),
                mime_type: "text/plain".into(),
                charset: Some("utf-8".into()),
                disposition: None,
                filename: None,
                content_id: None,
                octets: 4,
                is_attachment: false,
            }],
        )
        .unwrap();

    let messages = std::collections::HashMap::from([
        (
            956,
            MockImapMessage {
                raw: raw.clone(),
                bodystructure_reply: String::new(),
                sections: std::collections::HashMap::new(),
            },
        ),
        (
            957,
            MockImapMessage {
                raw,
                bodystructure_reply: String::new(),
                sections: std::collections::HashMap::new(),
            },
        ),
    ]);

    let mut client = spawn_mock_imap_server(messages).await;
    let dir = temp_attachment_dir("stale-eviction");

    let saved_single = save_attachment_with(&mut client, &store, stale_name_id, 0, &dir)
        .await
        .unwrap();
    assert_eq!(std::fs::read(&saved_single).unwrap(), b"ACTUAL-DATA");
    assert_eq!(
        store.bodystructure(stale_name_id).unwrap(),
        None,
        "stale persisted BODYSTRUCTURE with decoded filename mismatch must be evicted"
    );

    let saved_bulk =
        save_attachments_with_cache_mode(&mut client, &store, stale_index_id, &[0], &dir, false)
            .await
            .unwrap();
    assert_eq!(
        std::fs::read(saved_bulk[0].as_ref().unwrap()).unwrap(),
        b"ACTUAL-DATA"
    );
    assert_eq!(
        store.bodystructure(stale_index_id).unwrap(),
        None,
        "stale persisted BODYSTRUCTURE with missing attachment index must be evicted"
    );

    let stats = client.finish().await;
    assert_eq!(stats.raw_fetches, 2);
    assert_eq!(stats.section_fetches, 0);
    let _ = std::fs::remove_dir_all(&dir);
}

#[tokio::test]
async fn worker_save_source_skips_fetch_raw_when_cached_and_falls_through_when_invalid() {
    let (store, events, inbox, _) = setup_fake_sync();
    let header = b"From: a@example.com\r\nTo: alice@example.com\r\nSubject: Cached Source\r\nMessage-ID: <cached-source@example.com>\r\n\r\n";
    let email_id = seed_uncached_email_with_size(&store, &inbox, 17, header, 1024);

    // Worker has no secret so any call to self.fetch_raw(email_id) fails with Error::Auth.
    let (_cmd_tx, cmd_rx) = mpsc::unbounded_channel();
    let mut worker = Worker::new(
        crate::test_support::account("alice"),
        Arc::new(RwLock::new(None)),
        Arc::new(RwLock::new(None)),
        TokenCache::default(),
        Arc::clone(&store),
        events,
        cmd_rx,
        Arc::new(Semaphore::new(crate::BACKGROUND_BLOCKING_PERMITS)),
    );

    let base_dir = std::env::temp_dir().join(format!(
        "mail-sync-worker-save-source-{}",
        uuid::Uuid::new_v4()
    ));

    // 1. Valid cached source file returns immediately without calling fetch_raw.
    let hit_dir = base_dir.join("hit");
    let hit_subdir = hit_dir.join(format!("{email_id}-source"));
    std::fs::create_dir_all(&hit_subdir).unwrap();
    let cached_file = hit_subdir.join("Cached Source.txt");
    let raw_bytes = b"From: a@example.com\r\nSubject: Cached Source\r\n\r\nBody\r\n";
    std::fs::write(&cached_file, raw_bytes).unwrap();
    let expected_path = std::fs::canonicalize(&cached_file)
        .unwrap()
        .to_string_lossy()
        .into_owned();

    let actual_path = worker.save_source(email_id, hit_dir).await.unwrap();
    assert_eq!(actual_path, expected_path);
    assert_eq!(std::fs::read(&actual_path).unwrap(), raw_bytes);

    // 2. Zero-byte cached file falls through to fetch_raw (Error::Auth).
    let empty_dir = base_dir.join("empty");
    let empty_subdir = empty_dir.join(format!("{email_id}-source"));
    std::fs::create_dir_all(&empty_subdir).unwrap();
    std::fs::write(empty_subdir.join("empty.txt"), b"").unwrap();
    let empty_err = worker.save_source(email_id, empty_dir).await.unwrap_err();
    assert!(
        matches!(empty_err, Error::Auth),
        "expected empty cache file to fall through to fetch_raw, got {empty_err:?}"
    );

    // 3. Symlinked cached file falls through to fetch_raw (Error::Auth).
    #[cfg(unix)]
    {
        let outside = base_dir.join("outside.txt");
        std::fs::write(&outside, b"From: outside@example.com\r\n\r\nOutside\r\n").unwrap();
        let symlink_dir = base_dir.join("symlink");
        let symlink_subdir = symlink_dir.join(format!("{email_id}-source"));
        std::fs::create_dir_all(&symlink_subdir).unwrap();
        std::os::unix::fs::symlink(&outside, symlink_subdir.join("link.txt")).unwrap();
        let symlink_err = worker.save_source(email_id, symlink_dir).await.unwrap_err();
        assert!(
            matches!(symlink_err, Error::Auth),
            "expected symlinked cache file to fall through to fetch_raw, got {symlink_err:?}"
        );
    }

    std::fs::remove_dir_all(&base_dir).ok();
}
