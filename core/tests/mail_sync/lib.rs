use mail_model::{
    Address, FetchedMessage, Flags, MAX_ATTACHMENTS_BYTES, MailboxRole, NewMessage,
    OutgoingAttachment, ParsedHeaders, RemoteMailbox, RenderedBody, ThreadScope, Unsubscribe,
    UnsubscribeOutcome, now_millis,
};

use super::*;
use crate::test_support::account;

struct Fixture {
    engine: Arc<Engine>,
    _runtime: tokio::runtime::Runtime,
}

impl Fixture {
    fn new(roles: &[(&str, MailboxRole)]) -> Fixture {
        let runtime = tokio::runtime::Runtime::new().unwrap();
        let directory =
            std::env::temp_dir().join(format!("mail-sync-engine-{}", uuid::Uuid::new_v4()));
        let engine = Engine::open(&directory, runtime.handle().clone()).unwrap();
        engine.store.insert_account(&account("alice")).unwrap();
        let mailboxes: Vec<RemoteMailbox> = roles
            .iter()
            .map(|(name, role)| RemoteMailbox {
                remote_name: (*name).into(),
                name: (*name).into(),
                depth: 0,
                role: Some(*role),
                selectable: true,
            })
            .collect();
        engine.store.replace_mailboxes("alice", &mailboxes).unwrap();
        Fixture {
            engine,
            _runtime: runtime,
        }
    }

    fn id(&self, role: MailboxRole) -> i64 {
        self.engine
            .store
            .mailbox_by_role("alice", role)
            .unwrap()
            .unwrap()
            .id
    }

    fn deliver(&self, mailbox_id: i64, uid: u32) -> (i64, Vec<i64>) {
        let headers = ParsedHeaders {
            message_id: Some(format!("{uid}@example.org")),
            from: vec![Address {
                name: None,
                email: "bob@example.org".into(),
            }],
            ..ParsedHeaders::default()
        };
        self.engine
            .store
            .insert_messages(
                "alice",
                mailbox_id,
                &[FetchedMessage {
                    uid,
                    flags: Flags::default(),
                    internal_date: Some(1),
                    size: 1,
                    headers,
                }],
            )
            .unwrap();
        let thread_id = self.threads(mailbox_id)[0];
        (
            thread_id,
            self.engine
                .store
                .thread_email_ids(mailbox_id, thread_id)
                .unwrap(),
        )
    }

    fn deliver_at(&self, uid: u32, received_at: i64, seen: bool) {
        deliver_to(&self.engine.store, "alice", uid, received_at, seen);
    }

    fn check(&self) -> Vec<NewMessage> {
        self._runtime
            .block_on(self.engine.check_new_mail(Duration::from_secs(5)))
            .unwrap()
    }

    fn threads(&self, mailbox_id: i64) -> Vec<i64> {
        self.engine
            .store
            .list_threads(
                ThreadScope::Mailbox(mailbox_id),
                &ThreadFilter::default(),
                None,
                None,
                50,
            )
            .unwrap()
            .threads
            .into_iter()
            .map(|thread| thread.thread_id)
            .collect()
    }
}

impl Fixture {
    fn with_accounts(ids: &[&str]) -> Fixture {
        let runtime = tokio::runtime::Runtime::new().unwrap();
        let directory =
            std::env::temp_dir().join(format!("mail-sync-engine-{}", uuid::Uuid::new_v4()));
        std::fs::create_dir_all(&directory).unwrap();
        {
            let store = Store::open(&directory.join("mail.db")).unwrap();
            for id in ids {
                store.insert_account(&account(id)).unwrap();
                store
                    .replace_mailboxes(
                        id,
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
        }
        let engine = Engine::open(&directory, runtime.handle().clone()).unwrap();
        Fixture {
            engine,
            _runtime: runtime,
        }
    }

    fn capture_events(&self) -> Arc<Mutex<Vec<CoreEvent>>> {
        let events = Arc::new(Mutex::new(Vec::new()));
        let sink = events.clone();
        self.engine
            .set_event_sink(Arc::new(move |event| sink.lock().unwrap().push(event)));
        events
    }

    fn idle(&self, account_id: &str) -> Option<tokio::task::AbortHandle> {
        self.engine
            .accounts()
            .get(account_id)
            .and_then(|handle| handle.idle.as_ref().map(|idle| idle.abort_handle()))
    }

    fn announce_new_mail(&self, account_id: &str) {
        announce_new_mail(
            &self.engine.store,
            &self.engine.events,
            &self.engine.foreground,
            &self.engine.background_watch,
            account_id,
        );
    }

    fn idle_running(&self, account_id: &str) -> bool {
        self.idle(account_id)
            .is_some_and(|idle| !idle.is_finished())
    }
}

fn wait_for(condition: impl Fn() -> bool) {
    let deadline = std::time::Instant::now() + Duration::from_secs(5);
    while !condition() {
        assert!(
            std::time::Instant::now() < deadline,
            "condition not met in time"
        );
        std::thread::sleep(Duration::from_millis(20));
    }
}

fn deliver_to(store: &Store, account_id: &str, uid: u32, received_at: i64, seen: bool) {
    let inbox = store
        .mailbox_by_role(account_id, MailboxRole::Inbox)
        .unwrap()
        .unwrap()
        .id;
    store
        .insert_messages(
            account_id,
            inbox,
            &[FetchedMessage {
                uid,
                flags: Flags {
                    seen,
                    ..Flags::default()
                },
                internal_date: Some(received_at),
                size: 1,
                headers: ParsedHeaders {
                    message_id: Some(format!("{account_id}-{uid}@example.org")),
                    subject: Some(format!("Message {uid}")),
                    from: vec![Address {
                        name: None,
                        email: "bob@example.org".into(),
                    }],
                    ..ParsedHeaders::default()
                },
            }],
        )
        .unwrap();
}

const STANDARD: &[(&str, MailboxRole)] = &[
    ("INBOX", MailboxRole::Inbox),
    ("Archive", MailboxRole::Archive),
    ("Junk", MailboxRole::Junk),
    ("Trash", MailboxRole::Trash),
];

#[test]
fn a_worker_busy_since_before_the_app_was_suspended_is_replaced() {
    let fixture = Fixture::new(STANDARD);
    fixture.engine.start_worker(account("alice"), None, None);
    let heartbeat = |engine: &Engine| engine.accounts()["alice"].heartbeat.clone();
    let stuck = heartbeat(&fixture.engine);
    stuck.store(1_000, Ordering::SeqCst);

    fixture.engine.restart_stalled_workers(500);
    assert!(Arc::ptr_eq(&stuck, &heartbeat(&fixture.engine)));

    fixture.engine.restart_stalled_workers(2_000);
    assert!(!Arc::ptr_eq(&stuck, &heartbeat(&fixture.engine)));
}

#[test]
fn resolves_inbox_and_junk_by_role() {
    let fixture = Fixture::new(STANDARD);
    let (inbox, junk) = (
        fixture.id(MailboxRole::Inbox),
        fixture.id(MailboxRole::Junk),
    );
    let (thread_id, _) = fixture.deliver(inbox, 7);

    let to_junk = fixture
        .engine
        .move_thread(inbox, thread_id, Destination::Junk, Duration::ZERO)
        .unwrap();
    assert_eq!(to_junk.target_mailbox_id, Some(junk));

    let back = fixture
        .engine
        .move_thread(junk, thread_id, Destination::Inbox, Duration::ZERO)
        .unwrap();
    assert_eq!(back.target_mailbox_id, Some(inbox));
    assert_eq!(fixture.threads(inbox), vec![thread_id]);
}

#[test]
fn moving_to_junk_without_a_junk_folder_is_refused() {
    let fixture = Fixture::new(&[("INBOX", MailboxRole::Inbox), ("Trash", MailboxRole::Trash)]);
    let inbox = fixture.id(MailboxRole::Inbox);
    let (thread_id, _) = fixture.deliver(inbox, 7);

    let result = fixture
        .engine
        .move_thread(inbox, thread_id, Destination::Junk, Duration::ZERO);
    assert!(matches!(result, Err(Error::InvalidInput(_))));
}

#[test]
fn moving_to_mailbox_in_another_account_is_refused() {
    let fixture = Fixture::with_accounts(&["alice", "bob"]);
    fixture
        .engine
        .store
        .replace_mailboxes(
            "bob",
            &[
                RemoteMailbox {
                    remote_name: "INBOX".into(),
                    name: "INBOX".into(),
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
    let alice_inbox = fixture
        .engine
        .store
        .mailbox_by_role("alice", MailboxRole::Inbox)
        .unwrap()
        .unwrap()
        .id;
    let bob_projects = fixture
        .engine
        .store
        .list_mailboxes(Some("bob"))
        .unwrap()
        .into_iter()
        .find(|mailbox| mailbox.name == "Projects")
        .unwrap()
        .id;
    let (thread_id, email_ids) = fixture.deliver(alice_inbox, 11);

    let thread_result = fixture.engine.move_thread(
        alice_inbox,
        thread_id,
        Destination::Mailbox(bob_projects),
        Duration::ZERO,
    );
    assert!(matches!(thread_result, Err(Error::InvalidInput(_))));

    let emails_result = fixture.engine.move_emails(
        &email_ids,
        alice_inbox,
        Destination::Mailbox(bob_projects),
        Duration::ZERO,
    );
    assert!(matches!(emails_result, Err(Error::InvalidInput(_))));

    assert_eq!(fixture.threads(alice_inbox), vec![thread_id]);
    assert!(fixture.threads(bob_projects).is_empty());
    let future = now_millis() + 10_000;
    assert!(
        fixture
            .engine
            .store
            .due_operations("alice", future)
            .unwrap()
            .is_empty()
    );
    assert!(
        fixture
            .engine
            .store
            .due_operations("bob", future)
            .unwrap()
            .is_empty()
    );
}

#[test]
fn role_destinations_resolve_per_account_across_multiple_accounts() {
    let fixture = Fixture::with_accounts(&["alice", "bob"]);
    let standard = |archive_name: &str| {
        vec![
            RemoteMailbox {
                remote_name: "INBOX".into(),
                name: "INBOX".into(),
                depth: 0,
                role: Some(MailboxRole::Inbox),
                selectable: true,
            },
            RemoteMailbox {
                remote_name: archive_name.into(),
                name: archive_name.into(),
                depth: 0,
                role: Some(MailboxRole::Archive),
                selectable: true,
            },
        ]
    };
    fixture
        .engine
        .store
        .replace_mailboxes("alice", &standard("Archive"))
        .unwrap();
    fixture
        .engine
        .store
        .replace_mailboxes("bob", &standard("Archive"))
        .unwrap();

    let alice_inbox = fixture
        .engine
        .store
        .mailbox_by_role("alice", MailboxRole::Inbox)
        .unwrap()
        .unwrap()
        .id;
    let alice_archive = fixture
        .engine
        .store
        .mailbox_by_role("alice", MailboxRole::Archive)
        .unwrap()
        .unwrap()
        .id;
    let bob_inbox = fixture
        .engine
        .store
        .mailbox_by_role("bob", MailboxRole::Inbox)
        .unwrap()
        .unwrap()
        .id;
    let bob_archive = fixture
        .engine
        .store
        .mailbox_by_role("bob", MailboxRole::Archive)
        .unwrap()
        .unwrap()
        .id;

    let (alice_thread, _) = fixture.deliver(alice_inbox, 21);
    deliver_to(&fixture.engine.store, "bob", 22, 1, false);
    let bob_thread = fixture.threads(bob_inbox)[0];

    let alice_relocation = fixture
        .engine
        .move_thread(
            alice_inbox,
            alice_thread,
            Destination::Archive,
            Duration::ZERO,
        )
        .unwrap();
    let bob_relocation = fixture
        .engine
        .move_thread(bob_inbox, bob_thread, Destination::Archive, Duration::ZERO)
        .unwrap();

    assert_eq!(alice_relocation.target_mailbox_id, Some(alice_archive));
    assert_eq!(bob_relocation.target_mailbox_id, Some(bob_archive));
    assert_eq!(fixture.threads(alice_archive), vec![alice_thread]);
    assert_eq!(fixture.threads(bob_archive), vec![bob_thread]);
}

#[test]
fn held_move_waits_until_the_hold_ends() {
    let fixture = Fixture::new(STANDARD);
    let inbox = fixture.id(MailboxRole::Inbox);
    let (thread_id, _) = fixture.deliver(inbox, 7);
    let now = now_millis();

    fixture
        .engine
        .move_thread(inbox, thread_id, Destination::Trash, Duration::from_secs(5))
        .unwrap();

    let store = &fixture.engine.store;
    assert!(store.due_operations("alice", now).unwrap().is_empty());
    assert_eq!(store.due_operations("alice", now + 5_100).unwrap().len(), 1);
}

#[test]
fn moving_back_before_the_hold_ends_cancels_the_move() {
    let fixture = Fixture::new(STANDARD);
    let (inbox, trash) = (
        fixture.id(MailboxRole::Inbox),
        fixture.id(MailboxRole::Trash),
    );
    let (thread_id, _) = fixture.deliver(inbox, 7);

    let relocation = fixture
        .engine
        .move_thread(inbox, thread_id, Destination::Trash, Duration::from_secs(5))
        .unwrap();
    fixture
        .engine
        .move_emails(
            &relocation.email_ids,
            trash,
            Destination::Mailbox(inbox),
            Duration::ZERO,
        )
        .unwrap();

    let pending_sources: usize = fixture
        .engine
        .store
        .waiting_operations("alice", "move")
        .unwrap()
        .into_iter()
        .map(
            |operation| match serde_json::from_str(&operation.payload).unwrap() {
                Operation::Move { sources, .. } => sources.len(),
                _ => 0,
            },
        )
        .sum();
    assert_eq!(pending_sources, 0);
    assert_eq!(fixture.threads(inbox), vec![thread_id]);
    assert!(fixture.threads(trash).is_empty());
}

#[test]
fn move_returns_the_moved_emails_and_target() {
    let fixture = Fixture::new(STANDARD);
    let (inbox, trash) = (
        fixture.id(MailboxRole::Inbox),
        fixture.id(MailboxRole::Trash),
    );
    let (thread_id, email_ids) = fixture.deliver(inbox, 7);

    let relocation = fixture
        .engine
        .move_thread(inbox, thread_id, Destination::Trash, Duration::ZERO)
        .unwrap();
    assert_eq!(relocation.email_ids, email_ids);
    assert_eq!(relocation.target_mailbox_id, Some(trash));

    let rejected = fixture
        .engine
        .move_thread(trash, thread_id, Destination::Trash, Duration::ZERO);
    assert!(matches!(rejected, Err(mail_model::Error::InvalidInput(_))));

    let deletion = fixture
        .engine
        .move_thread(
            trash,
            thread_id,
            Destination::PermanentDelete,
            Duration::ZERO,
        )
        .unwrap();
    assert_eq!(deletion.email_ids, email_ids);
    assert_eq!(deletion.target_mailbox_id, None);
}

#[test]
fn trash_destination_rejects_expunge_when_account_has_no_trash_mailbox() {
    let fixture = Fixture::new(&[("INBOX", MailboxRole::Inbox), ("Sent", MailboxRole::Sent)]);
    let inbox = fixture.id(MailboxRole::Inbox);
    let (thread_id, email_ids) = fixture.deliver(inbox, 77);

    let rejected = fixture
        .engine
        .move_thread(inbox, thread_id, Destination::Trash, Duration::ZERO);
    assert!(matches!(rejected, Err(mail_model::Error::InvalidInput(_))));
    assert_eq!(fixture.threads(inbox).len(), 1);
    assert!(
        fixture
            .engine
            .store
            .waiting_operations("alice", "delete")
            .unwrap()
            .is_empty()
    );

    let deleted = fixture
        .engine
        .move_thread(
            inbox,
            thread_id,
            Destination::PermanentDelete,
            Duration::ZERO,
        )
        .unwrap();
    assert_eq!(deleted.email_ids, email_ids);
    assert_eq!(deleted.target_mailbox_id, None);
    assert!(fixture.threads(inbox).is_empty());
    assert_eq!(
        fixture
            .engine
            .store
            .waiting_operations("alice", "delete")
            .unwrap()
            .len(),
        1
    );
}

#[test]
fn archive_provisions_local_archive_mailbox_when_missing() {
    let fixture = Fixture::new(&[
        ("INBOX", MailboxRole::Inbox),
        ("Sent", MailboxRole::Sent),
        ("Trash", MailboxRole::Trash),
    ]);
    let inbox = fixture.id(MailboxRole::Inbox);
    let (thread_id, email_ids) = fixture.deliver(inbox, 42);

    assert!(
        fixture
            .engine
            .store
            .mailbox_by_role("alice", MailboxRole::Archive)
            .unwrap()
            .is_none()
    );

    let relocation = fixture
        .engine
        .move_thread(inbox, thread_id, Destination::Archive, Duration::ZERO)
        .unwrap();
    let archive_id = relocation
        .target_mailbox_id
        .expect("archive mailbox should be provisioned");
    assert_eq!(relocation.email_ids, email_ids);

    let archive = fixture.engine.store.mailbox(archive_id).unwrap();
    assert_eq!(archive.name, "Archive");
    assert_eq!(archive.remote_name, "Archive");
    assert_eq!(archive.role, Some(MailboxRole::Archive));
    assert!(fixture.threads(inbox).is_empty());
    assert_eq!(fixture.threads(archive_id), vec![thread_id]);

    // Archiving a second email reuses the same provisioned Archive mailbox.
    let (thread_id_2, _) = fixture.deliver(inbox, 43);
    let relocation_2 = fixture
        .engine
        .move_thread(inbox, thread_id_2, Destination::Archive, Duration::ZERO)
        .unwrap();
    assert_eq!(relocation_2.target_mailbox_id, Some(archive_id));
}

fn draft_with(attachments: Vec<OutgoingAttachment>) -> Draft {
    Draft {
        account_id: "alice".into(),
        to: vec![Address {
            name: None,
            email: "bob@example.org".into(),
        }],
        cc: vec![],
        bcc: vec![],
        subject: "Documents".into(),
        body_text: "Voici.".into(),
        body_html: None,
        in_reply_to_email_id: None,
        draft_email_id: None,
        attachments,
        from: None,
        reply_to: None,
        calendar: None,
        follow_up_at: None,
    }
}

fn file_of_size(size: u64) -> String {
    let path = std::env::temp_dir().join(format!("attachment-{}", uuid::Uuid::new_v4()));
    std::fs::File::create(&path).unwrap().set_len(size).unwrap();
    path.to_string_lossy().into_owned()
}

#[test]
fn send_rejects_attachments_over_25_megabytes() {
    let fixture = Fixture::new(STANDARD);
    let attachment = |size| OutgoingAttachment {
        path: file_of_size(size),
        filename: "scan.pdf".into(),
        mime_type: "application/pdf".into(),
        content_id: None,
        is_inline: false,
    };
    let result = fixture.engine.send(draft_with(vec![
        attachment(MAX_ATTACHMENTS_BYTES - 10),
        attachment(11),
    ]));
    assert!(matches!(result, Err(Error::InvalidInput(_))));
    assert!(
        fixture
            .engine
            .store
            .waiting_operations("alice", "send")
            .unwrap()
            .is_empty()
    );
}

#[test]
fn send_reports_a_missing_attachment_file() {
    let fixture = Fixture::new(STANDARD);
    let result = fixture.engine.send(draft_with(vec![OutgoingAttachment {
        path: "/nonexistent/contrat.pdf".into(),
        filename: "contrat.pdf".into(),
        mime_type: "application/pdf".into(),
        content_id: None,
        is_inline: false,
    }]));
    assert!(matches!(result, Err(Error::InvalidInput(message)) if message.contains("contrat.pdf")));
}

#[test]
fn send_queues_a_message_carrying_its_attachments() {
    let fixture = Fixture::new(STANDARD);
    fixture
        .engine
        .send(draft_with(vec![OutgoingAttachment {
            path: file_of_size(2_048),
            filename: "plan.pdf".into(),
            mime_type: "application/pdf".into(),
            content_id: None,
            is_inline: false,
        }]))
        .unwrap();
    let queued = fixture
        .engine
        .store
        .waiting_operations("alice", "send")
        .unwrap();
    let Operation::Send { raw, .. } = serde_json::from_str(&queued[0].payload).unwrap() else {
        panic!("not a send");
    };
    assert!(raw.is_empty(), "send metadata must not embed raw RFC822");
    let raw_bytes = fixture
        .engine
        .store
        .operation_blob(queued[0].id)
        .unwrap()
        .unwrap();
    let rendered = mail_mime::render(&raw_bytes).unwrap();
    assert_eq!(rendered.attachments[0].filename, "plan.pdf");
    assert_eq!(rendered.attachments[0].size, 2_048);
}

#[test]
fn send_from_an_identity_uses_it_as_sender_and_envelope() {
    let fixture = Fixture::new(STANDARD);
    let mut draft = draft_with(vec![]);
    draft.from = Some(Address {
        name: Some("Support".into()),
        email: "info@shop.example".into(),
    });
    fixture.engine.send(draft).unwrap();
    let queued = fixture
        .engine
        .store
        .waiting_operations("alice", "send")
        .unwrap();
    let Operation::Send {
        raw, envelope_from, ..
    } = serde_json::from_str(&queued[0].payload).unwrap()
    else {
        panic!("not a send");
    };
    assert!(raw.is_empty(), "send metadata must not embed raw RFC822");
    let raw = String::from_utf8(
        fixture
            .engine
            .store
            .operation_blob(queued[0].id)
            .unwrap()
            .unwrap(),
    )
    .unwrap();
    assert_eq!(envelope_from, "info@shop.example");
    assert!(raw.contains("From: Support <info@shop.example>"));
    assert!(
        raw.lines()
            .any(|line| line.starts_with("Message-ID:") && line.ends_with("@shop.example>"))
    );
}

const WITH_DRAFTS: &[(&str, MailboxRole)] = &[
    ("INBOX", MailboxRole::Inbox),
    ("Drafts", MailboxRole::Drafts),
    ("Trash", MailboxRole::Trash),
];

fn queued_raw(fixture: &Fixture, kind: &str) -> String {
    let queued = fixture
        .engine
        .store
        .waiting_operations("alice", kind)
        .unwrap();
    let last = queued.last().unwrap();
    match serde_json::from_str(&last.payload).unwrap() {
        Operation::AppendDraft { raw, .. } | Operation::Send { raw, .. } => {
            if !raw.is_empty() {
                raw
            } else {
                String::from_utf8(
                    fixture
                        .engine
                        .store
                        .operation_blob(last.id)
                        .unwrap()
                        .unwrap(),
                )
                .unwrap()
            }
        }
        _ => panic!("no message in {kind}"),
    }
}

#[test]
fn a_draft_without_recipients_is_queued_for_the_drafts_mailbox_with_its_bcc() {
    let fixture = Fixture::new(WITH_DRAFTS);
    let mut draft = draft_with(vec![]);
    draft.to.clear();
    draft.bcc = vec![Address {
        name: None,
        email: "carol@example.org".into(),
    }];
    fixture.engine.save_draft(draft).unwrap();
    let rendered = mail_mime::render(queued_raw(&fixture, "append_draft").as_bytes()).unwrap();
    assert_eq!(rendered.bcc[0].email, "carol@example.org");
    assert!(rendered.text.contains("Voici."));
}

#[test]
fn saving_a_draft_needs_a_drafts_mailbox() {
    let fixture = Fixture::new(STANDARD);
    assert!(matches!(
        fixture.engine.save_draft(draft_with(vec![])),
        Err(Error::InvalidInput(_))
    ));
}

#[test]
fn saving_or_sending_a_resumed_draft_removes_the_previous_copy() {
    for send in [false, true] {
        let fixture = Fixture::new(WITH_DRAFTS);
        let drafts = fixture.id(MailboxRole::Drafts);
        let (_, email_ids) = fixture.deliver(drafts, 4);
        let mut draft = draft_with(vec![]);
        draft.draft_email_id = Some(email_ids[0]);
        if send {
            fixture.engine.send(draft).unwrap();
        } else {
            fixture.engine.save_draft(draft).unwrap();
        }
        assert!(fixture.threads(drafts).is_empty());
        let deletions = fixture
            .engine
            .store
            .waiting_operations("alice", "delete")
            .unwrap();
        let Operation::Delete { sources } = serde_json::from_str(&deletions[0].payload).unwrap()
        else {
            panic!("not a deletion");
        };
        assert_eq!(sources[0].uid, Some(4));
    }
}

#[test]
fn a_resumed_reply_is_sent_in_its_conversation() {
    let fixture = Fixture::new(WITH_DRAFTS);
    let drafts = fixture.id(MailboxRole::Drafts);
    fixture
        .engine
        .store
        .insert_messages(
            "alice",
            drafts,
            &[FetchedMessage {
                uid: 4,
                flags: Flags::default(),
                internal_date: Some(1),
                size: 1,
                headers: ParsedHeaders {
                    message_id: Some("draft@example.org".into()),
                    in_reply_to: Some("question@example.org".into()),
                    references: vec!["root@example.org".into(), "question@example.org".into()],
                    ..ParsedHeaders::default()
                },
            }],
        )
        .unwrap();
    let thread_id = fixture.threads(drafts)[0];
    let mut draft = draft_with(vec![]);
    draft.draft_email_id = Some(
        fixture
            .engine
            .store
            .thread_email_ids(drafts, thread_id)
            .unwrap()[0],
    );
    fixture.engine.send(draft).unwrap();
    let raw = queued_raw(&fixture, "send");
    assert!(raw.contains("In-Reply-To: <question@example.org>"));
    assert!(raw.contains("References: <root@example.org> <question@example.org>"));
}

#[test]
fn repeated_save_draft_coalesces_waiting_append_draft_operations() {
    let fixture = Fixture::new(WITH_DRAFTS);
    let mut first = draft_with(vec![]);
    first.body_text = "First autosave".into();
    fixture.engine.save_draft(first).unwrap();

    let mut second = draft_with(vec![]);
    second.body_text = "Second autosave".into();
    fixture.engine.save_draft(second).unwrap();

    let queued = fixture
        .engine
        .store
        .waiting_operations("alice", "append_draft")
        .unwrap();
    assert_eq!(queued.len(), 1);
    let rendered = mail_mime::render(queued_raw(&fixture, "append_draft").as_bytes()).unwrap();
    assert!(rendered.text.contains("Second autosave"));
    assert!(!rendered.text.contains("First autosave"));
}

#[test]
fn sending_a_draft_cancels_stale_waiting_append_draft() {
    let fixture = Fixture::new(WITH_DRAFTS);
    let mut draft = draft_with(vec![]);
    draft.body_text = "Queued autosave".into();
    fixture.engine.save_draft(draft.clone()).unwrap();
    assert_eq!(
        fixture
            .engine
            .store
            .waiting_operations("alice", "append_draft")
            .unwrap()
            .len(),
        1
    );

    draft.body_text = "Final send".into();
    fixture.engine.send(draft).unwrap();
    assert!(
        fixture
            .engine
            .store
            .waiting_operations("alice", "append_draft")
            .unwrap()
            .is_empty()
    );
    assert_eq!(
        fixture
            .engine
            .store
            .waiting_operations("alice", "send")
            .unwrap()
            .len(),
        1
    );
}

fn newsletter(fixture: &Fixture, unsubscribe: Unsubscribe) -> i64 {
    let (_, email_ids) = fixture.deliver(fixture.id(MailboxRole::Inbox), 9);
    fixture
        .engine
        .store
        .save_body(
            email_ids[0],
            &RenderedBody {
                html: None,
                text: "News".into(),
                bcc: Vec::new(),
                has_remote_content: false,
                attachments: vec![],
                unsubscribe: Some(unsubscribe),
                calendar: None,
                sender_auth: None,
            },
        )
        .unwrap();
    email_ids[0]
}

#[test]
fn one_click_unsubscribe_posts_the_form() {
    use std::io::{Read, Write};
    let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
    let port = listener.local_addr().unwrap().port();
    let server = std::thread::spawn(move || {
        let (mut stream, _) = listener.accept().unwrap();
        let mut request = Vec::new();
        let mut chunk = [0; 1024];
        loop {
            let read = stream.read(&mut chunk).unwrap();
            request.extend_from_slice(&chunk[..read]);
            let text = String::from_utf8_lossy(&request).into_owned();
            let Some((head, body)) = text.split_once("\r\n\r\n") else {
                continue;
            };
            let length = head
                .lines()
                .find_map(|line| {
                    line.to_ascii_lowercase()
                        .strip_prefix("content-length:")
                        .map(|value| value.trim().parse::<usize>().unwrap())
                })
                .unwrap_or(0);
            if body.len() >= length || read == 0 {
                break;
            }
        }
        stream
            .write_all(b"HTTP/1.1 200 OK\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
            .unwrap();
        String::from_utf8_lossy(&request).into_owned()
    });
    let fixture = Fixture::new(STANDARD);
    let email_id = newsletter(
        &fixture,
        Unsubscribe {
            https_url: Some(format!("http://127.0.0.1:{port}/u?id=1")),
            mailto: None,
            one_click: true,
        },
    );

    let outcome = fixture.engine.unsubscribe(email_id).unwrap();

    let request = server.join().unwrap();
    assert_eq!(outcome, UnsubscribeOutcome::Done);
    assert!(request.starts_with("POST /u?id=1 "));
    assert!(request.ends_with("List-Unsubscribe=One-Click"));
}

#[test]
fn mailto_unsubscribe_queues_a_message() {
    let fixture = Fixture::new(STANDARD);
    let email_id = newsletter(
        &fixture,
        Unsubscribe {
            https_url: None,
            mailto: Some("mailto:leave@x.example?subject=stop%20now".into()),
            one_click: false,
        },
    );

    let outcome = fixture.engine.unsubscribe(email_id).unwrap();

    assert_eq!(outcome, UnsubscribeOutcome::Done);
    let queued = fixture
        .engine
        .store
        .waiting_operations("alice", "send")
        .unwrap();
    let Operation::Send {
        raw, recipients, ..
    } = serde_json::from_str(&queued[0].payload).unwrap()
    else {
        panic!("not a send");
    };
    assert!(raw.is_empty(), "send metadata must not embed raw RFC822");
    let raw = String::from_utf8(
        fixture
            .engine
            .store
            .operation_blob(queued[0].id)
            .unwrap()
            .unwrap(),
    )
    .unwrap();
    assert_eq!(recipients, vec!["leave@x.example"]);
    assert!(raw.contains("Subject: stop now"));
    assert!(
        fixture
            .engine
            .suggest_addresses("leave", 5)
            .unwrap()
            .is_empty()
    );
}

#[test]
fn a_one_click_unsubscribe_that_fails_opens_the_list_page() {
    let fixture = Fixture::new(STANDARD);
    let email_id = newsletter(
        &fixture,
        Unsubscribe {
            https_url: Some("http://127.0.0.1:9/unsubscribe".into()),
            mailto: None,
            one_click: true,
        },
    );

    assert_eq!(
        fixture.engine.unsubscribe(email_id).unwrap(),
        UnsubscribeOutcome::OpenInBrowser {
            url: "http://127.0.0.1:9/unsubscribe".into()
        }
    );
}

#[test]
fn web_only_unsubscribe_asks_the_app_to_open_it() {
    let fixture = Fixture::new(STANDARD);
    let email_id = newsletter(
        &fixture,
        Unsubscribe {
            https_url: Some("https://x.example/u".into()),
            mailto: None,
            one_click: false,
        },
    );

    assert_eq!(
        fixture.engine.unsubscribe(email_id).unwrap(),
        UnsubscribeOutcome::OpenInBrowser {
            url: "https://x.example/u".into()
        }
    );
}

#[test]
fn unsubscribe_reads_only_unsubscribe_metadata_without_loading_body() {
    let fixture = Fixture::new(STANDARD);
    let (_, email_ids) = fixture.deliver(fixture.id(MailboxRole::Inbox), 19);
    let email_id = email_ids[0];

    // Missing email_body row returns InvalidInput without calling Store::body.
    let before_missing = fixture.engine.store.body_read_count();
    assert!(matches!(
        fixture.engine.unsubscribe(email_id),
        Err(Error::InvalidInput(_))
    ));
    assert_eq!(
        fixture.engine.store.body_read_count(),
        before_missing,
        "unsubscribe must not call Store::body when body row is missing"
    );

    // Populated large body with unsubscribe metadata returns expected outcome without Store::body.
    fixture
        .engine
        .store
        .save_body(
            email_id,
            &RenderedBody {
                html: Some(format!("<p>{}</p>", "Z".repeat(2 * 1024 * 1024))),
                text: "W".repeat(256 * 1024),
                bcc: Vec::new(),
                has_remote_content: false,
                attachments: vec![],
                unsubscribe: Some(Unsubscribe {
                    https_url: Some("https://x.example/narrow-unsub".into()),
                    mailto: None,
                    one_click: false,
                }),
                calendar: None,
                sender_auth: None,
            },
        )
        .unwrap();

    let before_present = fixture.engine.store.body_read_count();
    assert_eq!(
        fixture.engine.unsubscribe(email_id).unwrap(),
        UnsubscribeOutcome::OpenInBrowser {
            url: "https://x.example/narrow-unsub".into()
        }
    );
    assert_eq!(
        fixture.engine.store.body_read_count(),
        before_present,
        "unsubscribe must not call Store::body"
    );
}

#[test]
fn sending_makes_recipients_suggestions() {
    let fixture = Fixture::new(STANDARD);
    fixture.engine.send(draft_with(vec![])).unwrap();
    assert_eq!(
        fixture.engine.suggest_addresses("bob", 8).unwrap()[0].email,
        "bob@example.org"
    );
}

fn subjects(found: &[NewMessage]) -> Vec<String> {
    found
        .iter()
        .map(|message| message.email.subject.clone().unwrap_or_default())
        .collect()
}

#[test]
fn returns_each_new_unread_message_once() {
    let fixture = Fixture::new(STANDARD);
    fixture.deliver_at(1, 100, false);
    fixture.deliver_at(2, 200, true);
    fixture.deliver_at(3, 300, false);

    assert_eq!(subjects(&fixture.check()), vec!["Message 1", "Message 3"]);
    assert!(fixture.check().is_empty());

    fixture.deliver_at(4, 400, false);
    assert_eq!(subjects(&fixture.check()), vec!["Message 4"]);
}

#[test]
fn notifies_mail_received_in_the_same_second_as_the_last_check() {
    let fixture = Fixture::new(STANDARD);
    fixture.deliver_at(1, 100_000, false);
    assert_eq!(subjects(&fixture.check()), vec!["Message 1"]);

    fixture.deliver_at(2, 100_000, false);
    assert_eq!(subjects(&fixture.check()), vec!["Message 2"]);
    assert!(fixture.check().is_empty());
}

#[test]
fn older_mail_synced_late_is_not_notified() {
    let fixture = Fixture::new(STANDARD);
    fixture.deliver_at(1, 100_000, false);
    fixture.check();
    fixture.deliver_at(2, 50_000, false);
    assert!(fixture.check().is_empty());
}

#[test]
fn going_to_background_skips_mail_already_in_the_app() {
    let fixture = Fixture::new(STANDARD);
    fixture.deliver_at(1, 100, false);
    fixture.engine.on_background();
    assert!(fixture.check().is_empty());
}

#[test]
fn a_future_dated_mail_does_not_hide_later_mail() {
    let fixture = Fixture::new(STANDARD);
    fixture.deliver_at(1, now_millis() + 3 * 3_600_000, false);
    fixture.check();
    fixture.deliver_at(2, now_millis(), false);
    assert_eq!(subjects(&fixture.check()), vec!["Message 2"]);
}

#[test]
fn only_unread_mail_still_in_an_inbox_counts_as_unread_in_the_inbox() {
    let fixture = Fixture::new(STANDARD);
    fixture.deliver_at(1, now_millis(), false);
    fixture.deliver_at(2, now_millis(), true);
    fixture.deliver_at(3, now_millis(), false);
    let ids: Vec<i64> = fixture
        .engine
        .store
        .take_new_mail("alice")
        .unwrap()
        .into_iter()
        .map(|message| message.email.id)
        .collect();
    let inbox = fixture.id(MailboxRole::Inbox);
    fixture.engine.store.remove_uids(inbox, &[3]).unwrap();
    let mut asked = ids.clone();
    asked.push(ids[0] + 1);
    assert_eq!(
        fixture.engine.store.unread_inbox_email_ids(&asked).unwrap(),
        vec![ids[0]]
    );
}

#[test]
fn a_mail_is_taken_once() {
    let fixture = Fixture::new(STANDARD);
    fixture.deliver_at(1, now_millis(), false);
    assert_eq!(
        fixture.engine.store.take_new_mail("alice").unwrap().len(),
        1
    );
    assert!(
        fixture
            .engine
            .store
            .take_new_mail("alice")
            .unwrap()
            .is_empty()
    );
    assert!(fixture.check().is_empty());
}

#[test]
fn has_new_mail_consumes_nothing() {
    let fixture = Fixture::new(STANDARD);
    fixture.deliver_at(1, now_millis(), false);
    assert!(fixture.engine.store.has_new_mail("alice").unwrap());
    assert_eq!(fixture.check().len(), 1);
    assert!(!fixture.engine.store.has_new_mail("alice").unwrap());
}

#[test]
fn new_mail_is_announced_in_the_background_without_being_taken() {
    let fixture = Fixture::with_accounts(&["alice"]);
    let events = fixture.capture_events();
    fixture.engine.set_background_watch(true);
    fixture.engine.on_background();
    fixture.deliver_at(1, now_millis(), false);
    fixture.announce_new_mail("alice");
    wait_for(|| {
        events.lock().unwrap().contains(&CoreEvent::NewMail {
            account_id: "alice".into(),
        })
    });
    assert_eq!(fixture.check().len(), 1);
}

#[test]
fn nothing_is_announced_in_the_foreground_or_without_background_watch() {
    let fixture = Fixture::with_accounts(&["alice"]);
    let events = fixture.capture_events();
    fixture.deliver_at(1, now_millis(), false);
    fixture.engine.on_foreground();
    fixture.engine.set_background_watch(true);
    fixture.announce_new_mail("alice");
    fixture.engine.set_background_watch(false);
    fixture.engine.on_background();
    fixture.deliver_at(2, now_millis(), false);
    fixture.announce_new_mail("alice");
    std::thread::sleep(Duration::from_millis(200));
    assert!(
        !events
            .lock()
            .unwrap()
            .iter()
            .any(|event| matches!(event, CoreEvent::NewMail { .. }))
    );
}

#[test]
fn background_watch_keeps_idle_running_after_on_background() {
    let fixture = Fixture::with_accounts(&["alice"]);
    fixture.engine.set_background_watch(true);
    fixture.engine.on_background();
    assert!(fixture.idle_running("alice"));
    fixture.engine.set_background_watch(false);
    wait_for(|| !fixture.idle_running("alice"));
}

#[test]
fn a_locked_account_does_not_stop_the_others_from_being_watched() {
    let fixture = Fixture::with_accounts(&["alice", "carol"]);
    fixture.engine.unlock_account("alice", "secret".into());
    fixture.engine.set_background_watch(true);
    fixture.engine.on_background();
    assert!(fixture.idle_running("alice"));
}

#[test]
fn a_background_check_keeps_a_running_idle_watch() {
    let fixture = Fixture::with_accounts(&["alice"]);
    fixture.engine.set_background_watch(true);
    fixture.engine.on_background();
    let watch_before_check = fixture.idle("alice").unwrap();
    fixture.check();
    std::thread::sleep(Duration::from_millis(200));
    assert!(!watch_before_check.is_finished());
}

#[test]
fn a_background_check_restarts_a_finished_idle_watch() {
    let fixture = Fixture::with_accounts(&["alice"]);
    fixture.engine.set_background_watch(true);
    fixture.engine.on_background();
    let finished_watch = fixture.idle("alice").unwrap();
    finished_watch.abort();
    wait_for(|| finished_watch.is_finished());
    fixture.check();
    assert!(fixture.idle_running("alice"));
}

#[test]
fn a_background_check_replaces_a_stalled_worker() {
    let fixture = Fixture::with_accounts(&["alice"]);
    fixture.engine.set_background_watch(true);
    fixture.engine.on_background();
    fixture
        .engine
        .accounts()
        .get("alice")
        .unwrap()
        .worker
        .abort();
    wait_for(|| {
        fixture
            .engine
            .accounts()
            .get("alice")
            .unwrap()
            .worker
            .is_finished()
    });
    fixture.check();
    assert!(
        !fixture
            .engine
            .accounts()
            .get("alice")
            .unwrap()
            .worker
            .is_finished()
    );
}

#[test]
fn a_restarted_worker_gets_a_fresh_idle_watch() {
    let fixture = Fixture::with_accounts(&["alice"]);
    fixture.engine.set_background_watch(true);
    let before = fixture.idle("alice").unwrap();
    fixture
        .engine
        .accounts()
        .get("alice")
        .unwrap()
        .worker
        .abort();
    wait_for(|| {
        fixture
            .engine
            .accounts()
            .get("alice")
            .unwrap()
            .worker
            .is_finished()
    });
    fixture.engine.restart_stalled_workers(0);
    wait_for(|| before.is_finished());
    assert!(fixture.idle_running("alice"));
}

#[test]
fn mail_present_when_an_account_is_added_is_not_notified() {
    let fixture = Fixture::new(STANDARD);
    fixture.deliver_at(1, now_millis() - 60_000, false);
    fixture
        .engine
        .store
        .set_notified_until("alice", now_millis())
        .unwrap();
    assert!(fixture.check().is_empty());
}

#[test]
fn an_unreachable_account_does_not_hide_the_others() {
    let directory = std::env::temp_dir().join(format!("mail-sync-check-{}", uuid::Uuid::new_v4()));
    std::fs::create_dir_all(&directory).unwrap();
    {
        let store = Store::open(&directory.join("mail.db")).unwrap();
        let mut unreachable = account("carol");
        unreachable.imap = mail_model::ServerEndpoint {
            host: "127.0.0.1".into(),
            port: 9,
            security: mail_model::Security::Tls,
        };
        store.insert_account(&unreachable).unwrap();
        store.insert_account(&account("alice")).unwrap();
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
        deliver_to(&store, "alice", 1, 100, false);
    }
    let runtime = tokio::runtime::Runtime::new().unwrap();
    let engine = Engine::open(&directory, runtime.handle().clone()).unwrap();
    engine.unlock_account("carol", "secret".into());

    let started = std::time::Instant::now();
    let found = runtime
        .block_on(engine.check_new_mail(Duration::from_secs(5)))
        .unwrap();

    assert_eq!(subjects(&found), vec!["Message 1"]);
    assert!(started.elapsed() < Duration::from_secs(5));
}

#[test]
fn a_mail_server_refusing_a_fresh_token_names_itself_and_the_address() {
    assert!(matches!(
        refused_sign_in(Error::Auth, "outlook.office365.com", "alice@gmail.com"),
        Error::Server(message)
            if message == "outlook.office365.com refused the sign-in of alice@gmail.com"
    ));
    assert!(matches!(
        refused_sign_in(Error::Network("down".into()), "smtp.office365.com", "a@b.c"),
        Error::Network(message) if message == "down"
    ));
}

#[test]
fn an_address_already_added_is_refused_before_connecting() {
    let directory =
        std::env::temp_dir().join(format!("mail-sync-duplicate-{}", uuid::Uuid::new_v4()));
    std::fs::create_dir_all(&directory).unwrap();
    Store::open(&directory.join("mail.db"))
        .unwrap()
        .insert_account(&account("carol"))
        .unwrap();
    let runtime = tokio::runtime::Runtime::new().unwrap();
    let engine = Engine::open(&directory, runtime.handle().clone()).unwrap();
    let unreachable = mail_model::ServerEndpoint {
        host: "unreachable.invalid".into(),
        port: 993,
        security: mail_model::Security::Tls,
    };
    let config = AccountConfig {
        email: " Carol@Example.com ".into(),
        display_name: "Carol".into(),
        username: "carol".into(),
        smtp_username: None,
        imap: unreachable.clone(),
        smtp: unreachable,
    };
    assert!(matches!(
        runtime.block_on(engine.add_account(config, "secret".into(), None)),
        Err(Error::AccountExists)
    ));
    assert_eq!(engine.list_accounts().unwrap().len(), 1);
}

#[test]
fn an_account_signs_in_again_where_it_first_signed_in() {
    let directory = std::env::temp_dir().join(format!("mail-sync-again-{}", uuid::Uuid::new_v4()));
    std::fs::create_dir_all(&directory).unwrap();
    {
        let store = Store::open(&directory.join("mail.db")).unwrap();
        let mut server = account("server");
        server.authentication = Authentication::Server;
        server.oauth_server = Some(mail_model::OAuthServer {
            issuer: "https://mail.example.org".into(),
            authorization_endpoint: "https://mail.example.org/login".into(),
            token_endpoint: "https://mail.example.org/auth/token".into(),
            client_id: "swc1.abc".into(),
        });
        store.insert_account(&server).unwrap();
        let mut microsoft = account("microsoft");
        microsoft.authentication = Authentication::Microsoft;
        store.insert_account(&microsoft).unwrap();
        store.insert_account(&account("password")).unwrap();
    }
    let runtime = tokio::runtime::Runtime::new().unwrap();
    let engine = Engine::open(&directory, runtime.handle().clone()).unwrap();
    let query = |url: &str| -> std::collections::HashMap<String, String> {
        url::Url::parse(url)
            .unwrap()
            .query_pairs()
            .into_owned()
            .collect()
    };

    let server = engine.begin_account_sign_in("server").unwrap();
    assert!(server.url.starts_with("https://mail.example.org/login?"));
    assert_eq!(query(&server.url)["client_id"], "swc1.abc");
    assert_eq!(query(&server.url)["login_hint"], "server@example.com");
    assert_eq!(server.redirect_uri, "top.xihale.puremail:/oauth");

    let microsoft = engine.begin_account_sign_in("microsoft").unwrap();
    assert!(
        microsoft
            .url
            .starts_with("https://login.microsoftonline.com/")
    );
    assert_eq!(query(&microsoft.url)["login_hint"], "microsoft@example.com");

    assert!(matches!(
        engine.begin_account_sign_in("password"),
        Err(Error::InvalidInput(_))
    ));
}

#[test]
fn an_oauth_sign_in_only_accepts_the_answer_to_its_own_request() {
    let directory = std::env::temp_dir().join(format!("mail-sync-oauth-{}", uuid::Uuid::new_v4()));
    let runtime = tokio::runtime::Runtime::new().unwrap();
    let engine = Engine::open(&directory, runtime.handle().clone()).unwrap();
    assert!(matches!(
        runtime.block_on(engine.add_oauth_account("puremail://oauth?code=x&state=y", "")),
        Err(Error::InvalidInput(_))
    ));
    engine
        .begin_sign_in(Authentication::Microsoft, None)
        .unwrap();
    assert!(matches!(
        runtime.block_on(engine.add_oauth_account("puremail://oauth?code=x&state=forged", "")),
        Err(Error::InvalidInput(_))
    ));
    assert!(engine.list_accounts().unwrap().is_empty());
}

const TINY_JXL: [u8; 42] = [
    0xff, 0x0a, 0x30, 0x54, 0x10, 0x09, 0x08, 0x06, 0x01, 0x00, 0x78, 0x00, 0x4b, 0x38, 0x41, 0x3c,
    0xb6, 0x3a, 0x51, 0xfe, 0x00, 0x47, 0x1e, 0xa0, 0x85, 0xb8, 0x27, 0x1a, 0x48, 0x45, 0x84, 0x1b,
    0x71, 0x4f, 0xa8, 0x3e, 0x8e, 0x30, 0x03, 0x92, 0x84, 0x01,
];

#[test]
fn leaves_jpeg_xl_attachments_unconverted_for_system_preview() {
    let directory = std::env::temp_dir().join(format!("mail-sync-jxl-{}", uuid::Uuid::new_v4()));
    std::fs::create_dir_all(&directory).unwrap();
    let saved = directory.join("photo.jxl");
    std::fs::write(&saved, TINY_JXL).unwrap();

    assert!(readable_image(&saved).unwrap().is_none());
    assert_eq!(std::fs::read(&saved).unwrap(), TINY_JXL);
}

#[test]
fn leaves_tiff_scans_unconverted_for_system_preview() {
    let directory = std::env::temp_dir().join(format!("mail-sync-tiff-{}", uuid::Uuid::new_v4()));
    std::fs::create_dir_all(&directory).unwrap();
    let saved = directory.join("scan.tif");
    std::fs::write(&saved, b"II*\0\x08\0\0\0").unwrap();

    assert!(readable_image(&saved).unwrap().is_none());
}

#[test]
fn leaves_other_saved_attachments_as_they_are() {
    let saved = std::env::temp_dir().join(format!("mail-sync-pdf-{}.pdf", uuid::Uuid::new_v4()));
    std::fs::write(&saved, b"%PDF-1.7").unwrap();
    assert_eq!(readable_image(&saved).unwrap(), None);
}

#[test]
fn saves_an_attachment_of_a_saved_message() {
    let directory = std::env::temp_dir().join(format!("mail-sync-eml-{}", uuid::Uuid::new_v4()));
    std::fs::create_dir_all(&directory).unwrap();
    let saved = directory.join("Original quote.eml");
    std::fs::write(
        &saved,
        "From: a@example.com\r\nSubject: Quote\r\nMIME-Version: 1.0\r\nContent-Type: multipart/mixed; boundary=\"i\"\r\n\r\n--i\r\nContent-Type: text/plain\r\n\r\nHi\r\n--i\r\nContent-Type: application/pdf; name=\"quote.pdf\"\r\nContent-Disposition: attachment; filename=\"quote.pdf\"\r\n\r\n%PDF-1.7\r\n--i--\r\n",
    )
    .unwrap();

    let path = save_attachment_from_file(&saved, 0, &directory).unwrap();

    assert!(path.ends_with("/quote.pdf"));
    assert_eq!(std::fs::read(&path).unwrap(), b"%PDF-1.7");
    assert!(matches!(
        save_attachment_from_file(&saved, 5, &directory),
        Err(Error::NotFound)
    ));
}

#[test]
fn saves_multiple_attachments_from_eml_file_preserving_order_and_isolating_missing() {
    let directory =
        std::env::temp_dir().join(format!("mail-sync-batch-eml-{}", uuid::Uuid::new_v4()));
    std::fs::create_dir_all(&directory).unwrap();
    let saved = directory.join("Bundle.eml");
    std::fs::write(
        &saved,
        concat!(
            "From: a@example.com\r\n",
            "Subject: Bundle\r\n",
            "MIME-Version: 1.0\r\n",
            "Content-Type: multipart/mixed; boundary=\"b\"\r\n\r\n",
            "--b\r\nContent-Type: text/plain\r\n\r\nBody\r\n",
            "--b\r\nContent-Type: application/pdf; name=\"first.pdf\"\r\n",
            "Content-Disposition: attachment; filename=\"first.pdf\"\r\n\r\n",
            "%PDF-FIRST\r\n",
            "--b\r\nContent-Type: text/plain; name=\"second.txt\"\r\n",
            "Content-Disposition: attachment; filename=\"second.txt\"\r\n\r\n",
            "SECOND-BODY\r\n",
            "--b\r\nContent-Type: application/octet-stream; name=\"third.bin\"\r\n",
            "Content-Disposition: attachment; filename=\"third.bin\"\r\n\r\n",
            "THIRD-DATA\r\n",
            "--b--\r\n",
        ),
    )
    .unwrap();

    // Empty request short-circuits cleanly.
    assert!(
        save_attachments_from_file(&saved, &[], &directory)
            .unwrap()
            .is_empty()
    );

    // Out-of-order, missing, and duplicate indices preserve exact requested order.
    let outcomes = save_attachments_from_file(&saved, &[2, 99, 0, 2, 1], &directory).unwrap();
    assert_eq!(outcomes.len(), 5);

    let p2 = outcomes[0].as_ref().unwrap();
    assert!(p2.ends_with("/third.bin"));
    assert_eq!(std::fs::read(p2).unwrap(), b"THIRD-DATA");

    assert!(matches!(outcomes[1], Err(Error::NotFound)));

    let p0 = outcomes[2].as_ref().unwrap();
    assert!(p0.ends_with("/first.pdf"));
    assert_eq!(std::fs::read(p0).unwrap(), b"%PDF-FIRST");

    let p2_dup = outcomes[3].as_ref().unwrap();
    assert_eq!(p2_dup, p2);

    let p1 = outcomes[4].as_ref().unwrap();
    assert!(p1.ends_with("/second.txt"));
    assert_eq!(std::fs::read(p1).unwrap(), b"SECOND-BODY");

    // Top-level source file read failure propagates as Error::Storage.
    let missing_file = directory.join("does-not-exist.eml");
    assert!(matches!(
        save_attachments_from_file(&missing_file, &[0], &directory),
        Err(Error::Storage(_))
    ));

    std::fs::remove_dir_all(&directory).ok();
}

#[test]
fn saves_multiple_attachments_from_tnef_file_in_single_pass() {
    fn tnef_attr(level: u8, id: u32, data: &[u8]) -> Vec<u8> {
        let mut bytes = vec![level];
        bytes.extend(id.to_le_bytes());
        bytes.extend((data.len() as u32).to_le_bytes());
        bytes.extend(data);
        let checksum = data
            .iter()
            .fold(0u16, |sum, &byte| sum.wrapping_add(byte.into()));
        bytes.extend(checksum.to_le_bytes());
        bytes
    }

    const REND_DATA: [u8; 14] = [1, 0, 0xff, 0xff, 0xff, 0xff, 0, 0, 0, 0, 0, 0, 0, 0];
    let mut raw = 0x223e_9f78u32.to_le_bytes().to_vec();
    raw.extend(0x0101u16.to_le_bytes());
    raw.extend(tnef_attr(1, 0x0008_9006, &[0, 0, 1, 0]));
    raw.extend(tnef_attr(1, 0x0001_8004, b"TNEF Batch\0"));
    raw.extend(tnef_attr(2, 0x0006_9002, &REND_DATA));
    raw.extend(tnef_attr(2, 0x0001_8010, b"report.pdf\0"));
    raw.extend(tnef_attr(2, 0x0006_800f, b"%PDF-TNEF"));
    raw.extend(tnef_attr(2, 0x0006_9002, &REND_DATA));
    raw.extend(tnef_attr(2, 0x0001_8010, b"notes.txt\0"));
    raw.extend(tnef_attr(2, 0x0006_800f, b"hello tnef"));

    let directory =
        std::env::temp_dir().join(format!("mail-sync-batch-tnef-{}", uuid::Uuid::new_v4()));
    std::fs::create_dir_all(&directory).unwrap();
    let saved = directory.join("winmail.msg");
    std::fs::write(&saved, &raw).unwrap();

    let outcomes = save_attachments_from_file(&saved, &[1, 0, 4], &directory).unwrap();
    assert_eq!(outcomes.len(), 3);

    let p1 = outcomes[0].as_ref().unwrap();
    assert!(p1.ends_with("/notes.txt"));
    assert_eq!(std::fs::read(p1).unwrap(), b"hello tnef");

    let p0 = outcomes[1].as_ref().unwrap();
    assert!(p0.ends_with("/report.pdf"));
    assert_eq!(std::fs::read(p0).unwrap(), b"%PDF-TNEF");

    assert!(matches!(outcomes[2], Err(Error::NotFound)));

    std::fs::remove_dir_all(&directory).ok();
}

#[cfg(unix)]
#[test]
fn save_attachments_from_file_isolates_symlink_error_while_extracting_valid_items() {
    let directory =
        std::env::temp_dir().join(format!("mail-sync-batch-sym-{}", uuid::Uuid::new_v4()));
    std::fs::create_dir_all(&directory).unwrap();
    let saved = directory.join("SymlinkCheck.eml");
    std::fs::write(
        &saved,
        concat!(
            "From: a@example.com\r\n",
            "Subject: Symlink\r\n",
            "MIME-Version: 1.0\r\n",
            "Content-Type: multipart/mixed; boundary=\"s\"\r\n\r\n",
            "--s\r\nContent-Type: text/plain\r\n\r\nHi\r\n",
            "--s\r\nContent-Type: text/plain; name=\"blocked.txt\"\r\n",
            "Content-Disposition: attachment; filename=\"blocked.txt\"\r\n\r\n",
            "BLOCKED\r\n",
            "--s\r\nContent-Type: text/plain; name=\"ok.txt\"\r\n",
            "Content-Disposition: attachment; filename=\"ok.txt\"\r\n\r\n",
            "ALLOWED\r\n",
            "--s--\r\n",
        ),
    )
    .unwrap();

    let out_dir = directory.join("out");
    let blocked_subdir = out_dir.join("SymlinkCheck-0");
    std::fs::create_dir_all(&blocked_subdir).unwrap();
    let outside = directory.join("outside.txt");
    std::fs::write(&outside, b"original").unwrap();
    std::os::unix::fs::symlink(&outside, blocked_subdir.join("blocked.txt")).unwrap();

    let outcomes = save_attachments_from_file(&saved, &[0, 1], &out_dir).unwrap();
    assert_eq!(outcomes.len(), 2);
    assert!(matches!(outcomes[0], Err(Error::InvalidInput(_))));
    assert_eq!(std::fs::read(&outside).unwrap(), b"original");

    let ok_path = outcomes[1].as_ref().unwrap();
    assert!(ok_path.ends_with("/ok.txt"));
    assert_eq!(std::fs::read(ok_path).unwrap(), b"ALLOWED");

    std::fs::remove_dir_all(&directory).ok();
}

#[test]
fn benchmark_save_attachments_from_file_vs_sequential() {
    use std::time::Instant;

    let directory =
        std::env::temp_dir().join(format!("mail-sync-batch-bench-{}", uuid::Uuid::new_v4()));
    let seq_dir = directory.join("seq");
    let batch_dir = directory.join("batch");
    std::fs::create_dir_all(&seq_dir).unwrap();
    std::fs::create_dir_all(&batch_dir).unwrap();

    const COUNT: u32 = 12;
    // 64 KiB of valid base64 chunks ("QUFB" = "AAA", etc.) => 256 KiB encoded (~192 KiB decoded) per attachment.
    const CHUNK_REPEATS: usize = 64 * 1024;
    let alphabet = [
        "QUFB", "QkJC", "Q0ND", "RERE", "RUVF", "RkZG", "R0dH", "SEhI", "SUlJ", "SkpK", "S0tL",
        "TExM",
    ];
    let mut eml = String::from(
        "From: bench@example.com\r\nSubject: Bulk\r\nMIME-Version: 1.0\r\nContent-Type: multipart/mixed; boundary=\"bench\"\r\n\r\n--bench\r\nContent-Type: text/plain\r\n\r\nBody\r\n",
    );
    for idx in 0..COUNT {
        let encoded = alphabet[(idx as usize) % alphabet.len()].repeat(CHUNK_REPEATS);
        eml.push_str(&format!(
            "--bench\r\nContent-Type: application/octet-stream; name=\"file-{idx}.bin\"\r\nContent-Disposition: attachment; filename=\"file-{idx}.bin\"\r\nContent-Transfer-Encoding: base64\r\n\r\n{encoded}\r\n"
        ));
    }
    eml.push_str("--bench--\r\n");

    let saved = directory.join("large-multi.eml");
    std::fs::write(&saved, eml.as_bytes()).unwrap();
    let file_size = eml.len();
    let indices: Vec<u32> = (0..COUNT).collect();

    let seq_start = Instant::now();
    let mut seq_paths = Vec::with_capacity(COUNT as usize);
    for &idx in &indices {
        seq_paths.push(save_attachment_from_file(&saved, idx, &seq_dir).unwrap());
    }
    let seq_elapsed = seq_start.elapsed();

    let batch_start = Instant::now();
    let batch_outcomes = save_attachments_from_file(&saved, &indices, &batch_dir).unwrap();
    let batch_elapsed = batch_start.elapsed();

    assert_eq!(batch_outcomes.len(), COUNT as usize);
    for (seq_path, batch_outcome) in seq_paths.iter().zip(batch_outcomes.iter()) {
        let batch_path = batch_outcome.as_ref().unwrap();
        assert_eq!(
            std::fs::read(seq_path).unwrap(),
            std::fs::read(batch_path).unwrap()
        );
    }

    eprintln!(
        "save_attachments_from_file benchmark ({COUNT} attachments, fixture={} KiB): sequential={:?} (reads={COUNT}, bytes_read={} KiB) vs batch={:?} (reads=1, bytes_read={} KiB)",
        file_size / 1024,
        seq_elapsed,
        (file_size * COUNT as usize) / 1024,
        batch_elapsed,
        file_size / 1024,
    );
    assert!(
        batch_elapsed < seq_elapsed,
        "expected batch extraction ({batch_elapsed:?}) to be faster than sequential ({seq_elapsed:?})"
    );

    std::fs::remove_dir_all(&directory).ok();
}

#[test]
fn cached_body_reads_do_not_wait_on_store_writer_lock() {
    use std::sync::Barrier;
    use std::time::Instant;

    let fixture = Fixture::new(&[("INBOX", MailboxRole::Inbox)]);
    let inbox = fixture.id(MailboxRole::Inbox);
    let (_, ids) = fixture.deliver(inbox, 1);
    let email_id = ids[0];
    let body = RenderedBody {
        html: Some("<p>Hello cached body</p>".into()),
        text: "Hello cached body".into(),
        bcc: vec![],
        has_remote_content: false,
        attachments: vec![],
        unsubscribe: None,
        calendar: None,
        sender_auth: None,
    };
    fixture.engine.store.save_body(email_id, &body).unwrap();
    // Make last_accessed_at stale (> 1h) so a body touch is eligible.
    let stale_ts = now_millis() - 2 * 60 * 60 * 1000;
    fixture
        .engine
        .store
        .set_body_last_accessed_at(email_id, stale_ts)
        .unwrap();

    // Baseline measurement: direct synchronous touch_body_access_batch blocks behind Store::writer.
    let baseline_hold = Duration::from_millis(120);
    let baseline_barrier = Arc::new(Barrier::new(2));
    let baseline_store = fixture.engine.store.clone();
    let b_bar = baseline_barrier.clone();
    let baseline_holder = std::thread::spawn(move || {
        baseline_store.with_writer_lock(|| {
            b_bar.wait();
            std::thread::sleep(baseline_hold);
        });
    });
    baseline_barrier.wait();
    let baseline_start = Instant::now();
    fixture
        .engine
        .store
        .touch_body_access_batch(&[(email_id, now_millis())])
        .unwrap();
    let baseline_elapsed = baseline_start.elapsed();
    baseline_holder.join().unwrap();
    assert!(
        baseline_elapsed >= Duration::from_millis(90),
        "expected baseline synchronous touch_body_access_batch to wait for writer lock, took {baseline_elapsed:?}"
    );

    // Reset to stale again for the offloaded Engine::body measurement.
    fixture
        .engine
        .store
        .set_body_last_accessed_at(email_id, stale_ts)
        .unwrap();

    // After fix: cached Engine::body reads on a blocking WAL reader and defers touch_body_access.
    let hold_duration = Duration::from_millis(200);
    let barrier = Arc::new(Barrier::new(2));
    let store_for_holder = fixture.engine.store.clone();
    let bar = barrier.clone();
    let holder = std::thread::spawn(move || {
        store_for_holder.with_writer_lock(|| {
            bar.wait();
            std::thread::sleep(hold_duration);
        });
    });

    barrier.wait();
    let mut latencies = Vec::with_capacity(20);
    fixture._runtime.block_on(async {
        for _ in 0..20 {
            let started = Instant::now();
            let loaded = fixture.engine.body(email_id).await.unwrap();
            latencies.push(started.elapsed());
            assert_eq!(loaded.text, "Hello cached body");
        }
    });
    holder.join().unwrap();

    latencies.sort();
    let p95 = latencies[((latencies.len() as f64 * 0.95).ceil() as usize).saturating_sub(1)];
    eprintln!(
        "[bench] cached Engine::body under Store::writer hold: baseline_sync_touch={baseline_elapsed:?}, offloaded_p95={p95:?}"
    );
    assert!(
        p95 < Duration::from_millis(10),
        "cached Engine::body p95 latency ({p95:?}) exceeded 10 ms while Store::writer was held"
    );
}

#[test]
fn deferred_body_touch_persists_within_flush_window_and_respects_cooldown() {
    let fixture = Fixture::new(&[("INBOX", MailboxRole::Inbox)]);
    let inbox = fixture.id(MailboxRole::Inbox);
    let (_, ids) = fixture.deliver(inbox, 1);
    let email_id = ids[0];
    let body = RenderedBody {
        html: None,
        text: "body".into(),
        bcc: vec![],
        has_remote_content: false,
        attachments: vec![],
        unsubscribe: None,
        calendar: None,
        sender_auth: None,
    };
    fixture.engine.store.save_body(email_id, &body).unwrap();

    // Set last_accessed_at to 2 hours ago (past the 1-hour cooldown).
    let stale_ts = now_millis() - 2 * 60 * 60 * 1000;
    fixture
        .engine
        .store
        .set_body_last_accessed_at(email_id, stale_ts)
        .unwrap();

    let before_open = now_millis();
    fixture._runtime.block_on(async {
        let loaded = fixture.engine.body(email_id).await.unwrap();
        assert_eq!(loaded.text, "body");
    });

    // Wait up to flush window + margin for background batch flusher to persist.
    let deadline = std::time::Instant::now() + BODY_TOUCH_FLUSH_INTERVAL + Duration::from_secs(2);
    let mut updated_ts = stale_ts;
    while std::time::Instant::now() < deadline {
        updated_ts = fixture
            .engine
            .store
            .body_last_accessed_at(email_id)
            .unwrap()
            .unwrap();
        if updated_ts >= before_open {
            break;
        }
        std::thread::sleep(Duration::from_millis(25));
    }
    assert!(
        updated_ts >= before_open,
        "deferred body touch did not persist within flush window: got {updated_ts}, expected >= {before_open}"
    );

    // Reading again immediately (within 1-hour cooldown) must NOT overwrite last_accessed_at.
    std::thread::sleep(Duration::from_millis(10));
    fixture._runtime.block_on(async {
        let _ = fixture.engine.body(email_id).await.unwrap();
    });
    std::thread::sleep(BODY_TOUCH_FLUSH_INTERVAL + Duration::from_millis(200));
    let after_cooldown_read = fixture
        .engine
        .store
        .body_last_accessed_at(email_id)
        .unwrap()
        .unwrap();
    assert_eq!(
        after_cooldown_read, updated_ts,
        "1-hour cooldown should prevent rewriting last_accessed_at on repeated reads"
    );
}

#[test]
fn deferred_body_touch_flushes_on_engine_drop() {
    let runtime = tokio::runtime::Runtime::new().unwrap();
    let directory =
        std::env::temp_dir().join(format!("mail-sync-drop-touch-{}", uuid::Uuid::new_v4()));
    let email_id;
    let before_open;
    {
        let engine = Engine::open(&directory, runtime.handle().clone()).unwrap();
        engine.store.insert_account(&account("alice")).unwrap();
        engine
            .store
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
        let inbox = engine
            .store
            .mailbox_by_role("alice", MailboxRole::Inbox)
            .unwrap()
            .unwrap()
            .id;
        engine
            .store
            .insert_messages(
                "alice",
                inbox,
                &[FetchedMessage {
                    uid: 1,
                    flags: Flags::default(),
                    internal_date: Some(1),
                    size: 1,
                    headers: ParsedHeaders::default(),
                }],
            )
            .unwrap();
        let thread_id = engine
            .store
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
        email_id = engine.store.thread_email_ids(inbox, thread_id).unwrap()[0];
        engine
            .store
            .save_body(
                email_id,
                &RenderedBody {
                    html: None,
                    text: "drop-flush".into(),
                    bcc: vec![],
                    has_remote_content: false,
                    attachments: vec![],
                    unsubscribe: None,
                    calendar: None,
                    sender_auth: None,
                },
            )
            .unwrap();
        let stale_ts = now_millis() - 2 * 60 * 60 * 1000;
        engine
            .store
            .set_body_last_accessed_at(email_id, stale_ts)
            .unwrap();

        before_open = now_millis();
        runtime.block_on(async {
            let _ = engine.body(email_id).await.unwrap();
        });
        // Drop engine immediately before BODY_TOUCH_FLUSH_INTERVAL elapses.
        drop(engine);
    }

    let reopened = Store::open(&directory.join("mail.db")).unwrap();
    let persisted_ts = reopened.body_last_accessed_at(email_id).unwrap().unwrap();
    assert!(
        persisted_ts >= before_open,
        "Engine::drop must flush pending body access touches: got {persisted_ts}, expected >= {before_open}"
    );
    let _ = std::fs::remove_dir_all(&directory);
}

#[test]
fn background_blocking_semaphore_bounds_concurrency_without_starving_interactive_work() {
    use std::sync::atomic::{AtomicUsize, Ordering};
    use std::time::Instant;

    let runtime = tokio::runtime::Builder::new_multi_thread()
        .worker_threads(2)
        .max_blocking_threads(16)
        .enable_all()
        .build()
        .unwrap();

    runtime.block_on(async {
        let sem = Arc::new(Semaphore::new(BACKGROUND_BLOCKING_PERMITS));
        let active = Arc::new(AtomicUsize::new(0));
        let peak = Arc::new(AtomicUsize::new(0));

        let mut bg_handles = Vec::new();
        for _ in 0..(BACKGROUND_BLOCKING_PERMITS * 3) {
            let sem = sem.clone();
            let active = active.clone();
            let peak = peak.clone();
            bg_handles.push(tokio::spawn(async move {
                run_bg_blocking(&sem, move || {
                    let cur = active.fetch_add(1, Ordering::SeqCst) + 1;
                    peak.fetch_max(cur, Ordering::SeqCst);
                    std::thread::sleep(Duration::from_millis(40));
                    active.fetch_sub(1, Ordering::SeqCst);
                    Ok(())
                })
                .await
                .unwrap();
            }));
        }

        // Wait briefly so background tasks saturate all BACKGROUND_BLOCKING_PERMITS.
        tokio::time::sleep(Duration::from_millis(10)).await;

        // Interactive run_blocking work must not wait for background permits.
        let started = Instant::now();
        run_blocking(|| Ok(42)).await.unwrap();
        let interactive_elapsed = started.elapsed();

        for h in bg_handles {
            h.await.unwrap();
        }

        assert!(
            peak.load(Ordering::SeqCst) <= BACKGROUND_BLOCKING_PERMITS,
            "background concurrency {} exceeded limit {}",
            peak.load(Ordering::SeqCst),
            BACKGROUND_BLOCKING_PERMITS
        );
        assert!(
            interactive_elapsed < Duration::from_millis(25),
            "interactive run_blocking was starved by background tasks ({interactive_elapsed:?})"
        );
    });
}

#[test]
fn no_blocking_calls_directly_in_async_methods() {
    fn audit_file(path: &str, source: &str) -> Vec<String> {
        let mut violations = Vec::new();
        let mut in_async_fn = false;
        let mut async_fn_depth: i32 = 0;
        let mut pending_async_fn = false;
        let mut in_blocking_closure = false;
        let mut blocking_depth: i32 = 0;
        let mut pending_blocking_closure = false;
        let mut brace_depth: i32 = 0;

        let forbidden = [
            "mail_mime::render(",
            "mail_mime::attachment(",
            "mail_mime::parse_summary(",
            "find_cached_contained_file(",
            "write_contained_file(",
            "reset_mailbox_uidvalidity(",
            "operations::held_uids(",
            "operations::update_payload(",
            "legacy_subject_from_raw(",
            "emit_outbox_failed_op(",
            "map_headers_to_uids(",
        ];

        for (idx, raw_line) in source.lines().enumerate() {
            let line_no = idx + 1;
            let trimmed = raw_line.trim();
            // Stop before inline test modules.
            if trimmed == "#[cfg(test)]" {
                break;
            }
            if trimmed.starts_with("//") {
                continue;
            }

            if !in_async_fn && (trimmed.contains("async fn ") || trimmed.starts_with("async fn ")) {
                pending_async_fn = true;
            }
            if in_async_fn
                && !in_blocking_closure
                && (trimmed.contains("spawn_blocking(")
                    || trimmed.contains("run_blocking(")
                    || trimmed.contains("run_bg_blocking(")
                    || trimmed.contains("run_bg_blocking_opt("))
            {
                pending_blocking_closure = true;
            }

            // Check violations only when inside an async fn and NOT inside a blocking closure.
            if in_async_fn && !in_blocking_closure && !pending_blocking_closure {
                for pattern in forbidden {
                    if trimmed.contains(pattern) {
                        violations
                            .push(format!("{path}:{line_no}: `{trimmed}` matches `{pattern}`"));
                    }
                }
                // Check direct store method calls (excluding `.clone()` and passing `&self.store`).
                let has_store_call = (trimmed.contains("self.store.")
                    || trimmed.contains("store."))
                    && !trimmed.contains(".store.clone()")
                    && !trimmed.contains("store.clone()");
                if has_store_call {
                    violations.push(format!("{path}:{line_no}: direct store call `{trimmed}`"));
                }
            }

            for ch in trimmed.chars() {
                match ch {
                    '{' => {
                        brace_depth += 1;
                        if pending_async_fn {
                            in_async_fn = true;
                            async_fn_depth = brace_depth;
                            pending_async_fn = false;
                        }
                        if pending_blocking_closure {
                            in_blocking_closure = true;
                            blocking_depth = brace_depth;
                            pending_blocking_closure = false;
                        }
                    }
                    '}' => {
                        if in_blocking_closure && brace_depth == blocking_depth {
                            in_blocking_closure = false;
                        }
                        if in_async_fn && brace_depth == async_fn_depth {
                            in_async_fn = false;
                        }
                        brace_depth -= 1;
                    }
                    _ => {}
                }
            }
            // Handle single-line blocking calls like `run_blocking(move || store.body(id)).await`
            if pending_blocking_closure && trimmed.contains(".await") {
                pending_blocking_closure = false;
            }
        }
        violations
    }

    let mut all_violations = Vec::new();
    all_violations.extend(audit_file(
        "core/crates/mail-sync/src/lib.rs",
        include_str!("../../crates/mail-sync/src/lib.rs"),
    ));
    all_violations.extend(audit_file(
        "core/crates/mail-sync/src/worker.rs",
        include_str!("../../crates/mail-sync/src/worker.rs"),
    ));
    assert!(
        all_violations.is_empty(),
        "Found blocking calls directly inside async functions:\n{}",
        all_violations.join("\n")
    );
}

fn deliver_many(store: &Store, account_id: &str, mailbox_id: i64, count: u32) -> Vec<ThreadKey> {
    let messages: Vec<FetchedMessage> = (1..=count)
        .map(|uid| FetchedMessage {
            uid,
            flags: Flags::default(),
            internal_date: Some(uid as i64 * 1_000),
            size: 128,
            headers: ParsedHeaders {
                message_id: Some(format!("{account_id}-{mailbox_id}-{uid}@example.org")),
                subject: Some(format!("Subject {uid}")),
                from: vec![Address {
                    name: None,
                    email: "bob@example.org".into(),
                }],
                ..ParsedHeaders::default()
            },
        })
        .collect();
    store
        .insert_messages(account_id, mailbox_id, &messages)
        .unwrap();
    store
        .list_threads(
            ThreadScope::Mailbox(mailbox_id),
            &ThreadFilter::default(),
            None,
            None,
            count + 10,
        )
        .unwrap()
        .threads
        .into_iter()
        .map(|thread| ThreadKey {
            mailbox_id,
            thread_id: thread.thread_id,
        })
        .collect()
}

#[test]
fn batch_set_threads_keywords_commits_one_transaction_and_one_event_across_accounts() {
    let fixture = Fixture::with_accounts(&["alice", "bob"]);
    let alice_inbox = fixture
        .engine
        .store
        .mailbox_by_role("alice", MailboxRole::Inbox)
        .unwrap()
        .unwrap()
        .id;
    let bob_inbox = fixture
        .engine
        .store
        .mailbox_by_role("bob", MailboxRole::Inbox)
        .unwrap()
        .unwrap()
        .id;
    let mut refs = deliver_many(&fixture.engine.store, "alice", alice_inbox, 5);
    refs.extend(deliver_many(&fixture.engine.store, "bob", bob_inbox, 5));

    let events = fixture.capture_events();
    let tx_before = fixture.engine.store.write_transaction_count();
    let emit_before = fixture.engine.events.mailboxes_changed_emit_count();

    fixture
        .engine
        .set_threads_keywords(&refs, &[Keyword::Seen, Keyword::Flagged], &[])
        .unwrap();

    assert_eq!(
        fixture.engine.store.write_transaction_count() - tx_before,
        1
    );
    assert_eq!(
        fixture.engine.events.mailboxes_changed_emit_count() - emit_before,
        1
    );
    wait_for(|| !events.lock().unwrap().is_empty());
    let captured = events.lock().unwrap().clone();
    assert_eq!(captured.len(), 1);
    match &captured[0] {
        CoreEvent::MailboxesChanged { mailbox_ids } => {
            let mut expected = vec![alice_inbox, bob_inbox];
            expected.sort_unstable();
            assert_eq!(mailbox_ids, &expected);
        }
        other => panic!("unexpected event: {other:?}"),
    }

    assert_eq!(
        fixture
            .engine
            .store
            .mailbox(alice_inbox)
            .unwrap()
            .unread_count,
        0
    );
    assert_eq!(
        fixture
            .engine
            .store
            .mailbox(bob_inbox)
            .unwrap()
            .unread_count,
        0
    );
    assert_eq!(
        fixture
            .engine
            .store
            .waiting_operations("alice", "set_keywords")
            .unwrap()
            .len(),
        1
    );
    assert_eq!(
        fixture
            .engine
            .store
            .waiting_operations("bob", "set_keywords")
            .unwrap()
            .len(),
        1
    );
}

#[test]
fn batch_set_keywords_commits_one_transaction_and_one_event_across_accounts() {
    let fixture = Fixture::with_accounts(&["alice", "bob"]);
    let alice_inbox = fixture
        .engine
        .store
        .mailbox_by_role("alice", MailboxRole::Inbox)
        .unwrap()
        .unwrap()
        .id;
    let bob_inbox = fixture
        .engine
        .store
        .mailbox_by_role("bob", MailboxRole::Inbox)
        .unwrap()
        .unwrap()
        .id;
    let alice_refs = deliver_many(&fixture.engine.store, "alice", alice_inbox, 5);
    let bob_refs = deliver_many(&fixture.engine.store, "bob", bob_inbox, 5);

    let alice_ids: Vec<i64> = alice_refs
        .iter()
        .flat_map(|key| {
            fixture
                .engine
                .store
                .thread_email_ids(key.mailbox_id, key.thread_id)
                .unwrap()
        })
        .collect();
    let bob_ids: Vec<i64> = bob_refs
        .iter()
        .flat_map(|key| {
            fixture
                .engine
                .store
                .thread_email_ids(key.mailbox_id, key.thread_id)
                .unwrap()
        })
        .collect();

    // Include duplicate IDs across both accounts to verify order-preserving deduplication.
    let mut input_ids = Vec::new();
    input_ids.extend_from_slice(&alice_ids);
    input_ids.extend_from_slice(&bob_ids);
    input_ids.push(alice_ids[0]);
    input_ids.push(bob_ids[0]);

    let events = fixture.capture_events();
    let tx_before = fixture.engine.store.write_transaction_count();
    let emit_before = fixture.engine.events.mailboxes_changed_emit_count();

    fixture
        .engine
        .set_keywords(&input_ids, &[Keyword::Seen, Keyword::Flagged], &[])
        .unwrap();

    assert_eq!(
        fixture.engine.store.write_transaction_count() - tx_before,
        1
    );
    assert_eq!(
        fixture.engine.events.mailboxes_changed_emit_count() - emit_before,
        1
    );
    wait_for(|| !events.lock().unwrap().is_empty());
    let captured = events.lock().unwrap().clone();
    assert_eq!(captured.len(), 1);
    match &captured[0] {
        CoreEvent::MailboxesChanged { mailbox_ids } => {
            let mut expected = vec![alice_inbox, bob_inbox];
            expected.sort_unstable();
            assert_eq!(mailbox_ids, &expected);
        }
        other => panic!("unexpected event: {other:?}"),
    }

    assert_eq!(
        fixture
            .engine
            .store
            .mailbox(alice_inbox)
            .unwrap()
            .unread_count,
        0
    );
    assert_eq!(
        fixture
            .engine
            .store
            .mailbox(bob_inbox)
            .unwrap()
            .unread_count,
        0
    );

    let alice_ops = fixture
        .engine
        .store
        .waiting_operations("alice", "set_keywords")
        .unwrap();
    let bob_ops = fixture
        .engine
        .store
        .waiting_operations("bob", "set_keywords")
        .unwrap();
    assert_eq!(alice_ops.len(), 1);
    assert_eq!(bob_ops.len(), 1);

    let alice_op: operations::Operation = serde_json::from_str(&alice_ops[0].payload).unwrap();
    assert_eq!(
        alice_op,
        operations::Operation::SetKeywords {
            email_ids: alice_ids.clone(),
            add: vec![Keyword::Seen, Keyword::Flagged],
            remove: vec![],
        }
    );
    let bob_op: operations::Operation = serde_json::from_str(&bob_ops[0].payload).unwrap();
    assert_eq!(
        bob_op,
        operations::Operation::SetKeywords {
            email_ids: bob_ids.clone(),
            add: vec![Keyword::Seen, Keyword::Flagged],
            remove: vec![],
        }
    );

    // Calling again with no effective local flag changes must not enqueue new operations or emit events.
    let emit_after_first = fixture.engine.events.mailboxes_changed_emit_count();
    fixture
        .engine
        .set_keywords(&input_ids, &[Keyword::Seen, Keyword::Flagged], &[])
        .unwrap();
    assert_eq!(
        fixture.engine.events.mailboxes_changed_emit_count(),
        emit_after_first
    );
    assert_eq!(
        fixture
            .engine
            .store
            .waiting_operations("alice", "set_keywords")
            .unwrap()
            .len(),
        1
    );
    assert_eq!(
        fixture
            .engine
            .store
            .waiting_operations("bob", "set_keywords")
            .unwrap()
            .len(),
        1
    );
}

#[test]
fn set_keywords_handles_empty_noop_and_missing_email_ids() {
    let fixture = Fixture::new(STANDARD);
    let inbox = fixture.id(MailboxRole::Inbox);
    let (thread_id, valid_ids) = fixture.deliver(inbox, 1);
    let valid_id = valid_ids[0];
    let missing_id = valid_id + 99_999;

    // Empty email_ids is a complete no-op.
    let tx_before = fixture.engine.store.write_transaction_count();
    let emit_before = fixture.engine.events.mailboxes_changed_emit_count();
    fixture
        .engine
        .set_keywords(&[], &[Keyword::Seen], &[])
        .unwrap();
    assert_eq!(fixture.engine.store.write_transaction_count(), tx_before);
    assert_eq!(
        fixture.engine.events.mailboxes_changed_emit_count(),
        emit_before
    );

    // Empty add & remove with valid IDs does not open a write transaction or emit events.
    fixture.engine.set_keywords(&[valid_id], &[], &[]).unwrap();
    assert_eq!(fixture.engine.store.write_transaction_count(), tx_before);
    assert_eq!(
        fixture.engine.events.mailboxes_changed_emit_count(),
        emit_before
    );

    // Missing ID mixed with valid IDs returns NotFound without mutating valid emails.
    let err = fixture
        .engine
        .set_keywords(&[valid_id, missing_id], &[Keyword::Seen], &[])
        .unwrap_err();
    assert!(
        matches!(err, Error::NotFound),
        "expected NotFound, got {err:?}"
    );
    assert_eq!(fixture.engine.store.write_transaction_count(), tx_before);
    assert_eq!(
        fixture.engine.events.mailboxes_changed_emit_count(),
        emit_before
    );
    assert!(
        !fixture
            .engine
            .store
            .thread_emails(thread_id, Some(inbox))
            .unwrap()[0]
            .is_seen
    );
    assert!(
        fixture
            .engine
            .store
            .waiting_operations("alice", "set_keywords")
            .unwrap()
            .is_empty()
    );

    // Missing ID with empty add & remove still returns NotFound.
    let err = fixture
        .engine
        .set_keywords(&[missing_id], &[], &[])
        .unwrap_err();
    assert!(
        matches!(err, Error::NotFound),
        "expected NotFound, got {err:?}"
    );
}

#[test]
fn batch_move_threads_and_bulk_undo_across_multiple_accounts_use_one_transaction_and_cancel_pending_moves()
 {
    let runtime = tokio::runtime::Runtime::new().unwrap();
    let directory =
        std::env::temp_dir().join(format!("mail-sync-batch-undo-{}", uuid::Uuid::new_v4()));
    let engine = Engine::open(&directory, runtime.handle().clone()).unwrap();
    engine.store.insert_account(&account("alice")).unwrap();
    engine.store.insert_account(&account("bob")).unwrap();
    let remote = |name: &str, role| RemoteMailbox {
        remote_name: name.into(),
        name: name.into(),
        depth: 0,
        role: Some(role),
        selectable: true,
    };
    engine
        .store
        .replace_mailboxes(
            "alice",
            &[
                remote("INBOX", MailboxRole::Inbox),
                remote("Archive", MailboxRole::Archive),
                remote("Trash", MailboxRole::Trash),
            ],
        )
        .unwrap();
    // Bob intentionally has NO Archive mailbox to verify ensure_archive_mailbox runs in the same tx.
    engine
        .store
        .replace_mailboxes(
            "bob",
            &[
                remote("INBOX", MailboxRole::Inbox),
                remote("Trash", MailboxRole::Trash),
            ],
        )
        .unwrap();

    let alice_inbox = engine
        .store
        .mailbox_by_role("alice", MailboxRole::Inbox)
        .unwrap()
        .unwrap()
        .id;
    let bob_inbox = engine
        .store
        .mailbox_by_role("bob", MailboxRole::Inbox)
        .unwrap()
        .unwrap()
        .id;

    let mut refs = deliver_many(&engine.store, "alice", alice_inbox, 4);
    refs.extend(deliver_many(&engine.store, "bob", bob_inbox, 3));

    let tx_before_move = engine.store.write_transaction_count();
    let emit_before_move = engine.events.mailboxes_changed_emit_count();
    let relocations = engine
        .move_threads(&refs, Destination::Archive, Duration::from_secs(5))
        .unwrap();
    assert_eq!(engine.store.write_transaction_count() - tx_before_move, 1);
    assert_eq!(
        engine.events.mailboxes_changed_emit_count() - emit_before_move,
        1
    );
    assert_eq!(relocations.len(), refs.len());
    assert!(
        engine
            .store
            .mailbox_by_role("bob", MailboxRole::Archive)
            .unwrap()
            .is_some()
    );
    assert_eq!(engine.store.mailbox(alice_inbox).unwrap().total_count, 0);
    assert_eq!(engine.store.mailbox(bob_inbox).unwrap().total_count, 0);
    assert_eq!(
        engine
            .store
            .waiting_operations("alice", "move")
            .unwrap()
            .len(),
        1
    );
    assert_eq!(
        engine
            .store
            .waiting_operations("bob", "move")
            .unwrap()
            .len(),
        1
    );

    let undo_moves: Vec<EmailMove> = refs
        .iter()
        .zip(&relocations)
        .rev()
        .map(|(thread, relocation)| EmailMove {
            email_ids: relocation.email_ids.clone(),
            from_mailbox_id: relocation.target_mailbox_id.unwrap(),
            destination: Destination::Mailbox(thread.mailbox_id),
        })
        .collect();

    let tx_before_undo = engine.store.write_transaction_count();
    let emit_before_undo = engine.events.mailboxes_changed_emit_count();
    engine
        .move_emails_batch(&undo_moves, Duration::ZERO)
        .unwrap();
    assert_eq!(engine.store.write_transaction_count() - tx_before_undo, 1);
    assert_eq!(
        engine.events.mailboxes_changed_emit_count() - emit_before_undo,
        1
    );

    assert_eq!(engine.store.mailbox(alice_inbox).unwrap().total_count, 4);
    assert_eq!(engine.store.mailbox(bob_inbox).unwrap().total_count, 3);
    assert!(
        engine
            .store
            .waiting_operations("alice", "move")
            .unwrap()
            .is_empty()
    );
    assert!(
        engine
            .store
            .waiting_operations("bob", "move")
            .unwrap()
            .is_empty()
    );
}

#[test]
fn batch_move_threads_skips_noop_and_deletes_from_trash_in_one_transaction() {
    let fixture = Fixture::new(STANDARD);
    let inbox = fixture.id(MailboxRole::Inbox);
    let trash = fixture.id(MailboxRole::Trash);
    let inbox_refs = deliver_many(&fixture.engine.store, "alice", inbox, 2);
    let trash_refs = deliver_many(&fixture.engine.store, "alice", trash, 2);

    // No-op move: inbox -> Inbox.
    let emit_before_noop = fixture.engine.events.mailboxes_changed_emit_count();
    let noop = fixture
        .engine
        .move_threads(&inbox_refs, Destination::Inbox, Duration::ZERO)
        .unwrap();
    assert_eq!(noop.len(), 2);
    assert_eq!(
        fixture.engine.events.mailboxes_changed_emit_count() - emit_before_noop,
        0
    );
    assert!(
        fixture
            .engine
            .store
            .waiting_operations("alice", "move")
            .unwrap()
            .is_empty()
    );

    // Permanent delete from Trash requires explicit Destination::PermanentDelete.
    let rejected = fixture
        .engine
        .move_threads(&trash_refs, Destination::Trash, Duration::ZERO);
    assert!(matches!(rejected, Err(mail_model::Error::InvalidInput(_))));
    assert_eq!(fixture.threads(trash).len(), 2);

    let tx_before = fixture.engine.store.write_transaction_count();
    let emit_before = fixture.engine.events.mailboxes_changed_emit_count();
    let deleted = fixture
        .engine
        .move_threads(&trash_refs, Destination::PermanentDelete, Duration::ZERO)
        .unwrap();
    assert_eq!(
        fixture.engine.store.write_transaction_count() - tx_before,
        1
    );
    assert_eq!(
        fixture.engine.events.mailboxes_changed_emit_count() - emit_before,
        1
    );
    assert!(deleted.iter().all(|rel| rel.target_mailbox_id.is_none()));
    assert_eq!(fixture.engine.store.mailbox(trash).unwrap().total_count, 0);
    assert_eq!(
        fixture
            .engine
            .store
            .waiting_operations("alice", "delete")
            .unwrap()
            .len(),
        1
    );
}

#[test]
fn batch_operations_handle_more_than_500_emails_with_chunking() {
    let fixture = Fixture::new(STANDARD);
    let inbox = fixture.id(MailboxRole::Inbox);
    let refs = deliver_many(&fixture.engine.store, "alice", inbox, 600);
    assert_eq!(refs.len(), 600);

    let tx_kw = fixture.engine.store.write_transaction_count();
    fixture
        .engine
        .set_threads_keywords(&refs, &[Keyword::Seen], &[])
        .unwrap();
    assert_eq!(fixture.engine.store.write_transaction_count() - tx_kw, 1);
    assert_eq!(fixture.engine.store.mailbox(inbox).unwrap().unread_count, 0);

    let tx_move = fixture.engine.store.write_transaction_count();
    let relocations = fixture
        .engine
        .move_threads(&refs, Destination::Archive, Duration::from_secs(5))
        .unwrap();
    assert_eq!(fixture.engine.store.write_transaction_count() - tx_move, 1);
    assert_eq!(fixture.engine.store.mailbox(inbox).unwrap().total_count, 0);

    let undo_moves: Vec<EmailMove> = refs
        .iter()
        .zip(&relocations)
        .map(|(thread, rel)| EmailMove {
            email_ids: rel.email_ids.clone(),
            from_mailbox_id: rel.target_mailbox_id.unwrap(),
            destination: Destination::Mailbox(thread.mailbox_id),
        })
        .collect();
    let tx_undo = fixture.engine.store.write_transaction_count();
    fixture
        .engine
        .move_emails_batch(&undo_moves, Duration::ZERO)
        .unwrap();
    assert_eq!(fixture.engine.store.write_transaction_count() - tx_undo, 1);
    assert_eq!(
        fixture.engine.store.mailbox(inbox).unwrap().total_count,
        600
    );
    assert!(
        fixture
            .engine
            .store
            .waiting_operations("alice", "move")
            .unwrap()
            .is_empty()
    );
}

#[test]
fn benchmark_sequential_vs_batch_mutations_50_and_500_threads() {
    for &count in &[50u32, 500u32] {
        // --- Sequential keywords ---
        let seq_kw_fixture = Fixture::new(STANDARD);
        let seq_kw_inbox = seq_kw_fixture.id(MailboxRole::Inbox);
        let seq_kw_refs = deliver_many(&seq_kw_fixture.engine.store, "alice", seq_kw_inbox, count);
        let tx_before = seq_kw_fixture.engine.store.write_transaction_count();
        let emit_before = seq_kw_fixture.engine.events.mailboxes_changed_emit_count();
        let start = std::time::Instant::now();
        for thread in &seq_kw_refs {
            seq_kw_fixture
                .engine
                .set_thread_keywords(thread.mailbox_id, thread.thread_id, &[Keyword::Seen], &[])
                .unwrap();
        }
        let seq_kw_ms = start.elapsed().as_secs_f64() * 1_000.0;
        let seq_kw_tx = seq_kw_fixture.engine.store.write_transaction_count() - tx_before;
        let seq_kw_events =
            seq_kw_fixture.engine.events.mailboxes_changed_emit_count() - emit_before;

        // --- Batch keywords ---
        let batch_kw_fixture = Fixture::new(STANDARD);
        let batch_kw_inbox = batch_kw_fixture.id(MailboxRole::Inbox);
        let batch_kw_refs = deliver_many(
            &batch_kw_fixture.engine.store,
            "alice",
            batch_kw_inbox,
            count,
        );
        let tx_before = batch_kw_fixture.engine.store.write_transaction_count();
        let emit_before = batch_kw_fixture
            .engine
            .events
            .mailboxes_changed_emit_count();
        let start = std::time::Instant::now();
        batch_kw_fixture
            .engine
            .set_threads_keywords(&batch_kw_refs, &[Keyword::Seen], &[])
            .unwrap();
        let batch_kw_ms = start.elapsed().as_secs_f64() * 1_000.0;
        let batch_kw_tx = batch_kw_fixture.engine.store.write_transaction_count() - tx_before;
        let batch_kw_events = batch_kw_fixture
            .engine
            .events
            .mailboxes_changed_emit_count()
            - emit_before;

        // --- Sequential move + undo ---
        let seq_mv_fixture = Fixture::new(STANDARD);
        let seq_mv_inbox = seq_mv_fixture.id(MailboxRole::Inbox);
        let seq_mv_refs = deliver_many(&seq_mv_fixture.engine.store, "alice", seq_mv_inbox, count);
        let tx_before = seq_mv_fixture.engine.store.write_transaction_count();
        let emit_before = seq_mv_fixture.engine.events.mailboxes_changed_emit_count();
        let start = std::time::Instant::now();
        let mut seq_rels = Vec::with_capacity(seq_mv_refs.len());
        for thread in &seq_mv_refs {
            let rel = seq_mv_fixture
                .engine
                .move_thread(
                    thread.mailbox_id,
                    thread.thread_id,
                    Destination::Archive,
                    Duration::from_secs(5),
                )
                .unwrap();
            seq_rels.push((thread.mailbox_id, rel));
        }
        let seq_mv_ms = start.elapsed().as_secs_f64() * 1_000.0;
        let seq_mv_tx = seq_mv_fixture.engine.store.write_transaction_count() - tx_before;
        let seq_mv_events =
            seq_mv_fixture.engine.events.mailboxes_changed_emit_count() - emit_before;

        // --- Batch move + undo ---
        let batch_mv_fixture = Fixture::new(STANDARD);
        let batch_mv_inbox = batch_mv_fixture.id(MailboxRole::Inbox);
        let batch_mv_refs = deliver_many(
            &batch_mv_fixture.engine.store,
            "alice",
            batch_mv_inbox,
            count,
        );
        let tx_before = batch_mv_fixture.engine.store.write_transaction_count();
        let emit_before = batch_mv_fixture
            .engine
            .events
            .mailboxes_changed_emit_count();
        let start = std::time::Instant::now();
        let batch_rels = batch_mv_fixture
            .engine
            .move_threads(&batch_mv_refs, Destination::Archive, Duration::from_secs(5))
            .unwrap();
        let batch_mv_ms = start.elapsed().as_secs_f64() * 1_000.0;
        let batch_mv_tx = batch_mv_fixture.engine.store.write_transaction_count() - tx_before;
        let batch_mv_events = batch_mv_fixture
            .engine
            .events
            .mailboxes_changed_emit_count()
            - emit_before;

        let undo_moves: Vec<EmailMove> = batch_mv_refs
            .iter()
            .zip(&batch_rels)
            .rev()
            .map(|(thread, rel)| EmailMove {
                email_ids: rel.email_ids.clone(),
                from_mailbox_id: rel.target_mailbox_id.unwrap(),
                destination: Destination::Mailbox(thread.mailbox_id),
            })
            .collect();
        let tx_before_undo = batch_mv_fixture.engine.store.write_transaction_count();
        let emit_before_undo = batch_mv_fixture
            .engine
            .events
            .mailboxes_changed_emit_count();
        let start_undo = std::time::Instant::now();
        batch_mv_fixture
            .engine
            .move_emails_batch(&undo_moves, Duration::ZERO)
            .unwrap();
        let batch_undo_ms = start_undo.elapsed().as_secs_f64() * 1_000.0;
        let batch_undo_tx =
            batch_mv_fixture.engine.store.write_transaction_count() - tx_before_undo;
        let batch_undo_events = batch_mv_fixture
            .engine
            .events
            .mailboxes_changed_emit_count()
            - emit_before_undo;

        println!(
            "[BENCH {count} threads] keywords: seq={seq_kw_ms:.2}ms ({seq_kw_tx} tx, {seq_kw_events} events) vs batch={batch_kw_ms:.2}ms ({batch_kw_tx} tx, {batch_kw_events} events)"
        );
        println!(
            "[BENCH {count} threads] move:     seq={seq_mv_ms:.2}ms ({seq_mv_tx} tx, {seq_mv_events} events) vs batch={batch_mv_ms:.2}ms ({batch_mv_tx} tx, {batch_mv_events} events)"
        );
        println!(
            "[BENCH {count} threads] undo:     batch={batch_undo_ms:.2}ms ({batch_undo_tx} tx, {batch_undo_events} events)"
        );

        assert_eq!(seq_kw_tx, u64::from(count));
        assert_eq!(seq_kw_events, u64::from(count));
        assert_eq!(batch_kw_tx, 1);
        assert_eq!(batch_kw_events, 1);

        assert_eq!(seq_mv_tx, u64::from(count));
        assert_eq!(seq_mv_events, u64::from(count));
        assert_eq!(batch_mv_tx, 1);
        assert_eq!(batch_mv_events, 1);

        assert_eq!(batch_undo_tx, 1);
        assert_eq!(batch_undo_events, 1);
    }
}

#[test]
fn outbox_lists_queued_sending_and_failed_messages() {
    let fixture = Fixture::new(&[("INBOX", MailboxRole::Inbox)]);
    let events: Arc<Mutex<Vec<CoreEvent>>> = Arc::default();
    let sink_events = events.clone();
    fixture.engine.set_event_sink(Arc::new(move |event| {
        sink_events.lock().unwrap().push(event);
    }));

    fixture
        .engine
        .send(Draft {
            account_id: "alice".into(),
            to: vec![Address {
                name: Some("Alex".into()),
                email: "alex@acme.io".into(),
            }],
            cc: Vec::new(),
            bcc: Vec::new(),
            subject: "Q4 Launch Schedule".into(),
            body_text: "Hello Alex".into(),
            body_html: None,
            in_reply_to_email_id: None,
            draft_email_id: None,
            attachments: Vec::new(),
            from: None,
            reply_to: None,
            calendar: None,
            follow_up_at: None,
        })
        .unwrap();

    let outbox = fixture.engine.list_outbox(None).unwrap();
    assert_eq!(outbox.len(), 1);
    assert_eq!(outbox[0].subject, "Q4 Launch Schedule");
    assert_eq!(outbox[0].recipients, vec!["alex@acme.io"]);
    assert_eq!(outbox[0].status, OutboxStatus::Queued);
    assert!(!outbox[0].in_flight);
    assert_eq!(outbox[0].last_error, None);

    // Simulate permanent failure
    fixture
        .engine
        .store
        .fail_operation(outbox[0].id, "550 Recipient address rejected")
        .unwrap();
    let failed_outbox = fixture.engine.list_outbox(Some("alice")).unwrap();
    assert_eq!(failed_outbox.len(), 1);
    assert_eq!(failed_outbox[0].status, OutboxStatus::Failed);
    assert_eq!(
        failed_outbox[0].last_error.as_deref(),
        Some("550 Recipient address rejected")
    );
    assert_eq!(fixture.engine.store.failed_send_count(None).unwrap(), 1);
}

#[test]
fn outbox_retry_resets_failed_attempts_and_error() {
    let fixture = Fixture::new(&[("INBOX", MailboxRole::Inbox)]);
    fixture
        .engine
        .send(Draft {
            account_id: "alice".into(),
            to: vec![Address {
                name: None,
                email: "bob@example.org".into(),
            }],
            cc: Vec::new(),
            bcc: Vec::new(),
            subject: "Retry me".into(),
            body_text: "Body".into(),
            body_html: None,
            in_reply_to_email_id: None,
            draft_email_id: None,
            attachments: Vec::new(),
            from: None,
            reply_to: None,
            calendar: None,
            follow_up_at: None,
        })
        .unwrap();
    let op_id = fixture.engine.list_outbox(None).unwrap()[0].id;
    fixture
        .engine
        .store
        .postpone_operation(op_id, 5, now_millis() + 60_000, "temp")
        .unwrap();
    fixture
        .engine
        .store
        .fail_operation(op_id, "550 rejected")
        .unwrap();

    fixture.engine.retry_outbox_message(op_id).unwrap();

    let outbox = fixture.engine.list_outbox(None).unwrap();
    assert_eq!(outbox.len(), 1);
    assert_eq!(outbox[0].status, OutboxStatus::Queued);
    assert_eq!(outbox[0].attempts, 0);
    assert_eq!(outbox[0].last_error, None);
    assert_eq!(fixture.engine.store.failed_send_count(None).unwrap(), 0);
}

#[test]
fn outbox_retry_batch_multi_account_emits_single_event_and_preserves_scheduled() {
    let fixture = Fixture::with_accounts(&["alice", "bob"]);
    let make_draft = |account_id: &str, subject: &str| Draft {
        account_id: account_id.into(),
        to: vec![Address {
            name: None,
            email: "carol@example.org".into(),
        }],
        cc: Vec::new(),
        bcc: Vec::new(),
        subject: subject.into(),
        body_text: "Body".into(),
        body_html: None,
        in_reply_to_email_id: None,
        draft_email_id: None,
        attachments: Vec::new(),
        from: None,
        reply_to: None,
        calendar: None,
        follow_up_at: None,
    };

    let mut failed_ids = Vec::new();
    for (account_id, subject) in [
        ("alice", "Alice failed 1"),
        ("alice", "Alice failed 2"),
        ("bob", "Bob failed 1"),
    ] {
        fixture
            .engine
            .send(make_draft(account_id, subject))
            .unwrap();
    }
    for item in fixture.engine.list_outbox(None).unwrap() {
        fixture
            .engine
            .store
            .postpone_operation(item.id, 3, now_millis() + 60_000, "temp")
            .unwrap();
        fixture
            .engine
            .store
            .fail_operation(item.id, "550 rejected")
            .unwrap();
        failed_ids.push(item.id);
    }

    let future_ts = now_millis() + 3_600_000;
    let scheduled_id = fixture
        .engine
        .schedule_send(make_draft("alice", "Alice scheduled"), future_ts)
        .unwrap();

    let events = fixture.capture_events();
    let emit_before = fixture.engine.events.outbox_changed_emit_count();

    // Empty batch is a no-op with zero events.
    fixture.engine.retry_outbox_messages(&[]).unwrap();
    assert_eq!(
        fixture.engine.events.outbox_changed_emit_count() - emit_before,
        0
    );

    fixture.engine.retry_outbox_messages(&failed_ids).unwrap();
    assert_eq!(
        fixture.engine.events.outbox_changed_emit_count() - emit_before,
        1
    );

    wait_for(|| !events.lock().unwrap().is_empty());
    let outbox_events: Vec<CoreEvent> = events
        .lock()
        .unwrap()
        .iter()
        .filter(|event| matches!(event, CoreEvent::OutboxChanged { .. }))
        .cloned()
        .collect();
    assert_eq!(outbox_events.len(), 1);
    assert!(matches!(
        &outbox_events[0],
        CoreEvent::OutboxChanged {
            account_id: None,
            failed_count: 0,
            ..
        }
    ));

    let outbox = fixture.engine.list_outbox(None).unwrap();
    assert_eq!(outbox.len(), 4);
    for op_id in &failed_ids {
        let entry = outbox.iter().find(|item| item.id == *op_id).unwrap();
        assert_eq!(entry.status, OutboxStatus::Queued);
        assert_eq!(entry.attempts, 0);
        assert_eq!(entry.last_error, None);
    }
    let scheduled = outbox.iter().find(|item| item.id == scheduled_id).unwrap();
    assert_eq!(scheduled.status, OutboxStatus::Scheduled);
    assert_eq!(scheduled.scheduled_at, Some(future_ts));
    assert_eq!(fixture.engine.store.failed_send_count(None).unwrap(), 0);
}

#[test]
fn outbox_retry_batch_skips_ineligible_rows_and_errors_only_when_none_transition() {
    let fixture = Fixture::new(&[("INBOX", MailboxRole::Inbox)]);
    let make_draft = |subject: &str| Draft {
        account_id: "alice".into(),
        to: vec![Address {
            name: None,
            email: "bob@example.org".into(),
        }],
        cc: Vec::new(),
        bcc: Vec::new(),
        subject: subject.into(),
        body_text: "Body".into(),
        body_html: None,
        in_reply_to_email_id: None,
        draft_email_id: None,
        attachments: Vec::new(),
        from: None,
        reply_to: None,
        calendar: None,
        follow_up_at: None,
    };

    fixture.engine.send(make_draft("Eligible")).unwrap();
    fixture.engine.send(make_draft("In flight")).unwrap();
    fixture.engine.send(make_draft("Paused")).unwrap();
    let initial_outbox = fixture.engine.list_outbox(None).unwrap();
    let eligible_id = initial_outbox
        .iter()
        .find(|item| item.subject == "Eligible")
        .unwrap()
        .id;
    let in_flight_id = initial_outbox
        .iter()
        .find(|item| item.subject == "In flight")
        .unwrap()
        .id;
    let paused_id = initial_outbox
        .iter()
        .find(|item| item.subject == "Paused")
        .unwrap()
        .id;

    fixture
        .engine
        .store
        .fail_operation(eligible_id, "550 rejected")
        .unwrap();

    fixture.engine.store.begin_operation(in_flight_id).unwrap();

    let attach_dir = std::env::temp_dir().join(format!("outbox-batch-{}", uuid::Uuid::new_v4()));
    std::fs::create_dir_all(&attach_dir).unwrap();
    let _ = fixture
        .engine
        .edit_outbox_message(paused_id, &attach_dir)
        .unwrap();

    let events = fixture.capture_events();
    let emit_before = fixture.engine.events.outbox_changed_emit_count();

    // Mixed batch: transitions the eligible row and ignores in_flight, edit_paused, and missing IDs.
    fixture
        .engine
        .retry_outbox_messages(&[999_999, in_flight_id, paused_id, eligible_id])
        .unwrap();
    assert_eq!(
        fixture.engine.events.outbox_changed_emit_count() - emit_before,
        1
    );

    wait_for(|| !events.lock().unwrap().is_empty());
    let outbox_events: Vec<CoreEvent> = events
        .lock()
        .unwrap()
        .iter()
        .filter(|event| matches!(event, CoreEvent::OutboxChanged { .. }))
        .cloned()
        .collect();
    assert_eq!(outbox_events.len(), 1);
    assert!(matches!(
        &outbox_events[0],
        CoreEvent::OutboxChanged {
            account_id: Some(account_id),
            failed_count: 0,
            ..
        } if account_id == "alice"
    ));

    let outbox = fixture.engine.list_outbox(None).unwrap();
    let eligible = outbox.iter().find(|item| item.id == eligible_id).unwrap();
    assert_eq!(eligible.status, OutboxStatus::Queued);
    assert_eq!(eligible.last_error, None);

    // Zero-transition batches return an error and emit no additional events.
    let emit_after = fixture.engine.events.outbox_changed_emit_count();
    assert!(matches!(
        fixture.engine.retry_outbox_messages(&[in_flight_id]),
        Err(Error::InvalidInput(ref msg)) if msg == "send is currently in progress"
    ));
    assert!(matches!(
        fixture.engine.retry_outbox_messages(&[paused_id]),
        Err(Error::InvalidInput(ref msg)) if msg == "message is currently being edited"
    ));
    assert!(matches!(
        fixture.engine.retry_outbox_messages(&[999_999]),
        Err(Error::NotFound)
    ));
    assert_eq!(
        fixture.engine.events.outbox_changed_emit_count(),
        emit_after
    );

    std::fs::remove_dir_all(&attach_dir).ok();
}

#[test]
fn outbox_retry_batch_reduces_events_and_latency_for_twenty_failed_entries() {
    const COUNT: usize = 20;
    let seed_failed = |fixture: &Fixture| -> Vec<i64> {
        for idx in 0..COUNT {
            fixture
                .engine
                .send(Draft {
                    account_id: "alice".into(),
                    to: vec![Address {
                        name: None,
                        email: "bob@example.org".into(),
                    }],
                    cc: Vec::new(),
                    bcc: Vec::new(),
                    subject: format!("Failed message #{idx}"),
                    body_text: "Body text for outbox retry benchmark".into(),
                    body_html: None,
                    in_reply_to_email_id: None,
                    draft_email_id: None,
                    attachments: Vec::new(),
                    from: None,
                    reply_to: None,
                    calendar: None,
                    follow_up_at: None,
                })
                .unwrap();
        }
        let ids: Vec<i64> = fixture
            .engine
            .list_outbox(None)
            .unwrap()
            .into_iter()
            .map(|item| item.id)
            .collect();
        for &op_id in &ids {
            fixture
                .engine
                .store
                .fail_operation(op_id, "550 temporary failure")
                .unwrap();
        }
        ids
    };

    let seq_fixture = Fixture::new(&[("INBOX", MailboxRole::Inbox)]);
    let seq_ids = seed_failed(&seq_fixture);
    let seq_emit_before = seq_fixture.engine.events.outbox_changed_emit_count();
    let seq_start = std::time::Instant::now();
    for &op_id in &seq_ids {
        seq_fixture.engine.retry_outbox_message(op_id).unwrap();
        let _ = seq_fixture.engine.list_outbox(None).unwrap();
    }
    let seq_elapsed = seq_start.elapsed();
    let seq_outbox_events = seq_fixture.engine.events.outbox_changed_emit_count() - seq_emit_before;

    let batch_fixture = Fixture::new(&[("INBOX", MailboxRole::Inbox)]);
    let batch_ids = seed_failed(&batch_fixture);
    let batch_emit_before = batch_fixture.engine.events.outbox_changed_emit_count();
    let batch_start = std::time::Instant::now();
    batch_fixture
        .engine
        .retry_outbox_messages(&batch_ids)
        .unwrap();
    let _ = batch_fixture.engine.list_outbox(None).unwrap();
    let batch_elapsed = batch_start.elapsed();
    let batch_outbox_events =
        batch_fixture.engine.events.outbox_changed_emit_count() - batch_emit_before;

    eprintln!(
        "outbox retry N={COUNT}: sequential={seq_elapsed:?} (events={seq_outbox_events}, list_outbox={COUNT}), batch={batch_elapsed:?} (events={batch_outbox_events}, list_outbox=1)"
    );
    assert_eq!(seq_outbox_events, COUNT as u64);
    assert_eq!(batch_outbox_events, 1);
    assert_eq!(
        batch_fixture.engine.store.failed_send_count(None).unwrap(),
        0
    );
}

#[test]
fn outbox_blocks_cancel_and_edit_while_in_flight() {
    let fixture = Fixture::new(&[("INBOX", MailboxRole::Inbox)]);
    fixture
        .engine
        .send(Draft {
            account_id: "alice".into(),
            to: vec![Address {
                name: None,
                email: "bob@example.org".into(),
            }],
            cc: Vec::new(),
            bcc: Vec::new(),
            subject: "In flight".into(),
            body_text: "Body".into(),
            body_html: None,
            in_reply_to_email_id: None,
            draft_email_id: None,
            attachments: Vec::new(),
            from: None,
            reply_to: None,
            calendar: None,
            follow_up_at: None,
        })
        .unwrap();
    let op_id = fixture.engine.list_outbox(None).unwrap()[0].id;
    fixture.engine.store.begin_operation(op_id).unwrap();

    let outbox = fixture.engine.list_outbox(None).unwrap();
    assert_eq!(outbox[0].status, OutboxStatus::Sending);
    assert!(outbox[0].in_flight);

    assert!(matches!(
        fixture.engine.cancel_outbox_message(op_id),
        Err(Error::InvalidInput(_))
    ));
    let attach_dir = std::env::temp_dir().join(format!("outbox-edit-{}", uuid::Uuid::new_v4()));
    std::fs::create_dir_all(&attach_dir).unwrap();
    assert!(matches!(
        fixture.engine.edit_outbox_message(op_id, &attach_dir),
        Err(Error::InvalidInput(_))
    ));
    std::fs::remove_dir_all(&attach_dir).ok();
}

#[test]
fn outbox_edit_reconstructs_draft_with_attachments_and_removes_stale_row() {
    let fixture = Fixture::new(&[("INBOX", MailboxRole::Inbox)]);
    let src_dir = std::env::temp_dir().join(format!("outbox-src-{}", uuid::Uuid::new_v4()));
    let dst_dir = std::env::temp_dir().join(format!("outbox-dst-{}", uuid::Uuid::new_v4()));
    std::fs::create_dir_all(&src_dir).unwrap();
    std::fs::create_dir_all(&dst_dir).unwrap();
    let src_file = src_dir.join("notes.txt");
    std::fs::write(&src_file, b"attachment content").unwrap();

    fixture
        .engine
        .send(Draft {
            account_id: "alice".into(),
            to: vec![Address {
                name: Some("Alex".into()),
                email: "alex@acme.io".into(),
            }],
            cc: vec![Address {
                name: None,
                email: "cc@acme.io".into(),
            }],
            bcc: vec![Address {
                name: None,
                email: "secret@acme.io".into(),
            }],
            subject: "Budget review".into(),
            body_text: "Please see attached.".into(),
            body_html: None,
            in_reply_to_email_id: None,
            draft_email_id: None,
            attachments: vec![OutgoingAttachment {
                path: src_file.to_string_lossy().into_owned(),
                filename: "notes.txt".into(),
                mime_type: "text/plain".into(),
                content_id: None,
                is_inline: false,
            }],
            from: None,
            reply_to: None,
            calendar: None,
            follow_up_at: None,
        })
        .unwrap();

    let op_id = fixture.engine.list_outbox(None).unwrap()[0].id;
    fixture
        .engine
        .store
        .fail_operation(op_id, "550 Rejected")
        .unwrap();

    let draft = fixture.engine.edit_outbox_message(op_id, &dst_dir).unwrap();

    assert_eq!(draft.account_id, "alice");
    assert_eq!(draft.subject, "Budget review");
    assert_eq!(draft.to.len(), 1);
    assert_eq!(draft.to[0].email, "alex@acme.io");
    assert_eq!(draft.cc.len(), 1);
    assert_eq!(draft.cc[0].email, "cc@acme.io");
    assert_eq!(draft.bcc.len(), 1);
    assert_eq!(draft.bcc[0].email, "secret@acme.io");
    assert!(draft.body_text.contains("Please see attached."));
    assert_eq!(draft.attachments.len(), 1);
    assert_eq!(draft.attachments[0].filename, "notes.txt");
    assert_eq!(
        std::fs::read(&draft.attachments[0].path).unwrap(),
        b"attachment content"
    );
    // Non-destructive pause keeps the pending_op row until Compose commits or releases.
    let paused_op = fixture
        .engine
        .store
        .outbox_operation(op_id)
        .unwrap()
        .expect("pending_op should remain intact while paused");
    assert!(paused_op.edit_paused);
    assert_eq!(fixture.engine.list_outbox(None).unwrap().len(), 1);

    // Committing a send atomically removes the paused row and enqueues the replacement.
    fixture
        .engine
        .commit_outbox_edit_send(op_id, draft)
        .unwrap();
    let outbox_after_commit = fixture.engine.list_outbox(None).unwrap();
    assert_eq!(outbox_after_commit.len(), 1);
    assert_eq!(outbox_after_commit[0].status, OutboxStatus::Queued);
    assert_eq!(outbox_after_commit[0].last_error, None);
    let committed_row = fixture
        .engine
        .store
        .outbox_operation(outbox_after_commit[0].id)
        .unwrap()
        .unwrap();
    assert!(!committed_row.edit_paused);
    assert!(!committed_row.failed);

    std::fs::remove_dir_all(&src_dir).ok();
    std::fs::remove_dir_all(&dst_dir).ok();
}

#[test]
fn outbox_cancel_removes_row() {
    let fixture = Fixture::new(&[("INBOX", MailboxRole::Inbox)]);
    fixture
        .engine
        .send(Draft {
            account_id: "alice".into(),
            to: vec![Address {
                name: None,
                email: "bob@example.org".into(),
            }],
            cc: Vec::new(),
            bcc: Vec::new(),
            subject: "Cancel me".into(),
            body_text: "Body".into(),
            body_html: None,
            in_reply_to_email_id: None,
            draft_email_id: None,
            attachments: Vec::new(),
            from: None,
            reply_to: None,
            calendar: None,
            follow_up_at: None,
        })
        .unwrap();
    let op_id = fixture.engine.list_outbox(None).unwrap()[0].id;

    fixture.engine.cancel_outbox_message(op_id).unwrap();
    assert!(fixture.engine.list_outbox(None).unwrap().is_empty());
}

#[test]
fn startup_reset_marks_interrupted_send_failed_and_emits_outbox_changed() {
    let runtime = tokio::runtime::Runtime::new().unwrap();
    let directory =
        std::env::temp_dir().join(format!("mail-sync-restart-{}", uuid::Uuid::new_v4()));
    std::fs::create_dir_all(&directory).unwrap();
    {
        let store = Store::open(&directory.join("mail.db")).unwrap();
        store.insert_account(&account("alice")).unwrap();
        let op = Operation::Send {
            raw: "From: alice@example.com\r\nTo: bob@example.org\r\nSubject: Interrupted\r\n\r\nHi\r\n"
                .into(),
            envelope_from: "alice@example.com".into(),
            recipients: vec!["bob@example.org".into()],
            subject: None,
            state: operations::SendState::Sending,
            scheduled_at: None,
            message_id: None,
            follow_up_at: None,
        };
        let payload = serde_json::to_string(&op).unwrap();
        let op_id = store
            .enqueue_operation("alice", "send", &payload, &[], 0)
            .unwrap();
        store.begin_operation(op_id).unwrap();
    }

    let engine = Engine::open(&directory, runtime.handle().clone()).unwrap();
    let (tx, rx) = std::sync::mpsc::channel();
    engine.set_event_sink(Arc::new(move |event| {
        let _ = tx.send(event);
    }));

    let outbox = engine.list_outbox(None).unwrap();
    assert_eq!(outbox.len(), 1);
    assert_eq!(outbox[0].status, OutboxStatus::Failed);
    assert_eq!(outbox[0].subject, "Interrupted");
    assert_eq!(
        outbox[0].last_error.as_deref(),
        Some("send interrupted while in progress")
    );

    let event = rx.recv_timeout(Duration::from_secs(2)).unwrap();
    match event {
        CoreEvent::OutboxChanged {
            account_id,
            failed_count,
            failed_op_id,
            failed_subject,
            failed_recipient,
            error_message,
        } => {
            assert_eq!(account_id.as_deref(), Some("alice"));
            assert_eq!(failed_count, 1);
            assert!(failed_op_id.is_some());
            assert_eq!(failed_subject.as_deref(), Some("Interrupted"));
            assert_eq!(failed_recipient.as_deref(), Some("bob@example.org"));
            assert_eq!(
                error_message.as_deref(),
                Some("send interrupted while in progress")
            );
        }
        other => panic!("expected OutboxChanged, got {other:?}"),
    }

    std::fs::remove_dir_all(&directory).ok();
}

#[test]
fn deleting_from_junk_permanently_deletes_instead_of_moving_to_trash() {
    let fixture = Fixture::new(&[
        ("INBOX", MailboxRole::Inbox),
        ("Junk", MailboxRole::Junk),
        ("Trash", MailboxRole::Trash),
    ]);
    let junk = fixture.id(MailboxRole::Junk);
    let trash = fixture.id(MailboxRole::Trash);
    let (single_thread, _) = fixture.deliver(junk, 10);
    let (batch_thread, _) = fixture.deliver(junk, 11);

    let rejected_single =
        fixture
            .engine
            .move_thread(junk, single_thread, Destination::Trash, Duration::ZERO);
    assert!(matches!(
        rejected_single,
        Err(mail_model::Error::InvalidInput(_))
    ));

    let single = fixture
        .engine
        .move_thread(
            junk,
            single_thread,
            Destination::PermanentDelete,
            Duration::ZERO,
        )
        .unwrap();
    assert_eq!(single.target_mailbox_id, None);
    assert!(fixture.threads(trash).is_empty());

    let batch = fixture
        .engine
        .move_threads(
            &[mail_model::ThreadKey {
                mailbox_id: junk,
                thread_id: batch_thread,
            }],
            Destination::PermanentDelete,
            Duration::ZERO,
        )
        .unwrap();
    assert_eq!(batch.len(), 1);
    assert_eq!(batch[0].target_mailbox_id, None);
    assert!(fixture.threads(junk).is_empty());
    assert!(fixture.threads(trash).is_empty());

    let delete_ops = fixture
        .engine
        .store
        .waiting_operations("alice", "delete")
        .unwrap();
    assert_eq!(delete_ops.len(), 2);
    assert!(
        fixture
            .engine
            .store
            .waiting_operations("alice", "move")
            .unwrap()
            .is_empty()
    );
}

#[test]
fn empty_mailbox_clears_trash_and_junk_and_enqueues_operation() {
    let fixture = Fixture::new(&[
        ("INBOX", MailboxRole::Inbox),
        ("Junk", MailboxRole::Junk),
        ("Trash", MailboxRole::Trash),
    ]);
    let inbox = fixture.id(MailboxRole::Inbox);
    let junk = fixture.id(MailboxRole::Junk);
    let trash = fixture.id(MailboxRole::Trash);

    fixture.deliver(inbox, 1);
    fixture.deliver(trash, 2);
    fixture.deliver(trash, 3);
    fixture.deliver(junk, 4);
    fixture
        .engine
        .store
        .ignore_uids(trash, &[99], "corrupt")
        .unwrap();
    fixture
        .engine
        .store
        .set_mailbox_counts(trash, 10, 2)
        .unwrap();

    fixture.engine.empty_mailbox(trash).unwrap();
    assert!(fixture.threads(trash).is_empty());
    assert!(fixture.engine.store.ignored_uids(trash).unwrap().is_empty());
    let trash_mb = fixture.engine.store.mailbox(trash).unwrap();
    assert_eq!(trash_mb.total_count, 0);
    assert_eq!(trash_mb.unread_count, 0);
    assert_eq!(fixture.threads(inbox).len(), 1);

    // Calling empty_mailbox again deduplicates the waiting EmptyMailbox operation.
    fixture.engine.empty_mailbox(trash).unwrap();
    fixture.engine.empty_mailbox(junk).unwrap();
    assert!(fixture.threads(junk).is_empty());

    let ops = fixture
        .engine
        .store
        .waiting_operations("alice", "empty_mailbox")
        .unwrap();
    assert_eq!(ops.len(), 2);
    let payloads: Vec<Operation> = ops
        .iter()
        .map(|op| serde_json::from_str(&op.payload).unwrap())
        .collect();
    assert!(payloads.contains(&Operation::EmptyMailbox { mailbox_id: trash }));
    assert!(payloads.contains(&Operation::EmptyMailbox { mailbox_id: junk }));
}

#[test]
fn empty_mailbox_rejects_non_trash_and_non_junk_mailboxes() {
    let fixture = Fixture::new(&[
        ("INBOX", MailboxRole::Inbox),
        ("Sent", MailboxRole::Sent),
        ("Archive", MailboxRole::Archive),
        ("Drafts", MailboxRole::Drafts),
    ]);
    let inbox = fixture.id(MailboxRole::Inbox);
    let sent = fixture.id(MailboxRole::Sent);
    let archive = fixture.id(MailboxRole::Archive);
    let drafts = fixture.id(MailboxRole::Drafts);

    fixture.deliver(inbox, 100);
    for id in [inbox, sent, archive, drafts] {
        let err = fixture.engine.empty_mailbox(id).unwrap_err();
        assert!(
            matches!(err, Error::InvalidInput(_)),
            "expected InvalidInput for mailbox {id}, got {err:?}"
        );
    }
    assert_eq!(fixture.threads(inbox).len(), 1);
    assert!(
        fixture
            .engine
            .store
            .waiting_operations("alice", "empty_mailbox")
            .unwrap()
            .is_empty()
    );
}

#[test]
fn pre_migration_inline_raw_rows_list_retry_edit_and_send_without_data_loss() {
    let runtime = tokio::runtime::Runtime::new().unwrap();
    let directory = std::env::temp_dir().join(format!("mail-sync-legacy-{}", uuid::Uuid::new_v4()));
    let dst_dir = directory.join("edit-attachments");
    std::fs::create_dir_all(&dst_dir).unwrap();

    let built = mail_mime::build_message(mail_mime::OutgoingMessage {
        message_id: "legacy-1@example.com",
        from: &Address {
            name: Some("Alice".into()),
            email: "alice@example.com".into(),
        },
        reply_to: None,
        to: &[Address {
            name: Some("Bob".into()),
            email: "bob@example.org".into(),
        }],
        cc: &[],
        bcc: &[],
        subject: "Legacy Inline Send",
        body_text: "Body preserved across migration.",
        body_html: None,
        in_reply_to: None,
        references: &[],
        attachments: vec![mail_mime::AttachmentContent {
            filename: "report.bin".into(),
            mime_type: "application/octet-stream".into(),
            bytes: vec![0xAB; 4096],
            content_id: None,
            is_inline: false,
        }],
        calendar: None,
        draft: false,
    })
    .unwrap();
    let raw_str = String::from_utf8(built.raw).unwrap();

    // Seed a legacy inline-raw row directly in pending_op (without pending_op_blob and without subject).
    {
        let store = Store::open(&directory.join("mail.db")).unwrap();
        store.insert_account(&account("alice")).unwrap();
        let legacy_json = serde_json::json!({
            "kind": "send",
            "raw": raw_str,
            "envelope_from": "alice@example.com",
            "recipients": ["bob@example.org"],
            "state": "sending"
        })
        .to_string();
        let op_id = store
            .enqueue_operation("alice", "send", &legacy_json, &[], 0)
            .unwrap();
        store.begin_operation(op_id).unwrap();
        assert_eq!(store.operation_blob(op_id).unwrap(), None);
    }

    let engine = Engine::open(&directory, runtime.handle().clone()).unwrap();
    let outbox = engine.list_outbox(None).unwrap();
    assert_eq!(outbox.len(), 1);
    assert_eq!(outbox[0].subject, "Legacy Inline Send");
    assert_eq!(outbox[0].status, OutboxStatus::Failed);
    let op_id = outbox[0].id;

    // Retry resets state to Queued without losing inline raw payload.
    engine.retry_outbox_message(op_id).unwrap();
    let retried = engine.list_outbox(None).unwrap();
    assert_eq!(retried[0].status, OutboxStatus::Queued);
    assert_eq!(retried[0].subject, "Legacy Inline Send");

    // Edit reconstructs the full draft including attachment bytes from legacy inline payload.
    let draft = engine.edit_outbox_message(op_id, &dst_dir).unwrap();
    assert_eq!(draft.subject, "Legacy Inline Send");
    assert!(draft.body_text.contains("Body preserved across migration."));
    assert_eq!(draft.attachments.len(), 1);
    assert_eq!(draft.attachments[0].filename, "report.bin");
    assert_eq!(
        std::fs::read(&draft.attachments[0].path).unwrap(),
        vec![0xAB; 4096]
    );
    // Non-destructive edit pauses the legacy inline row instead of deleting it upfront.
    let paused = engine.store.outbox_operation(op_id).unwrap().unwrap();
    assert!(paused.edit_paused);
    assert_eq!(engine.list_outbox(None).unwrap().len(), 1);

    // Committing a replacement send removes the legacy paused row atomically.
    engine.commit_outbox_edit_send(op_id, draft).unwrap();
    let outbox_after_commit = engine.list_outbox(None).unwrap();
    assert_eq!(outbox_after_commit.len(), 1);
    assert_eq!(outbox_after_commit[0].status, OutboxStatus::Queued);
    let committed_row = engine
        .store
        .outbox_operation(outbox_after_commit[0].id)
        .unwrap()
        .unwrap();
    assert!(!committed_row.edit_paused);
    assert!(
        engine
            .store
            .operation_blob(committed_row.id)
            .unwrap()
            .is_some()
    );

    std::fs::remove_dir_all(&directory).ok();
}

#[test]
fn metadata_ops_and_send_transitions_never_embed_or_rewrite_large_blobs() {
    let fixture = Fixture::new(WITH_DRAFTS);
    let big_file = file_of_size(256 * 1024);

    // Enqueue two drafts replacing the same draft_email_id; deduplication reads only compact metadata.
    let mut draft1 = draft_with(vec![OutgoingAttachment {
        path: big_file.clone(),
        filename: "big.bin".into(),
        mime_type: "application/octet-stream".into(),
        content_id: None,
        is_inline: false,
    }]);
    draft1.subject = "Draft v1".into();
    draft1.draft_email_id = Some(99);
    fixture.engine.save_draft(draft1.clone()).unwrap();
    let first_id = fixture
        .engine
        .store
        .waiting_operations("alice", "append_draft")
        .unwrap()[0]
        .id;
    let first_blob = String::from_utf8(
        fixture
            .engine
            .store
            .operation_blob(first_id)
            .unwrap()
            .unwrap(),
    )
    .unwrap();
    assert!(first_blob.contains("Subject: Draft v1"));

    let mut draft2 = draft1;
    draft2.subject = "Draft v2".into();
    fixture.engine.save_draft(draft2).unwrap();
    let drafts = fixture
        .engine
        .store
        .waiting_operations("alice", "append_draft")
        .unwrap();
    assert_eq!(drafts.len(), 1);
    let replaced_blob = String::from_utf8(
        fixture
            .engine
            .store
            .operation_blob(drafts[0].id)
            .unwrap()
            .unwrap(),
    )
    .unwrap();
    assert!(replaced_blob.contains("Subject: Draft v2"));
    assert!(!replaced_blob.contains("Subject: Draft v1"));
    assert!(
        drafts[0].payload.len() < 512,
        "draft metadata payload must be compact, got {} bytes",
        drafts[0].payload.len()
    );

    // Cancel waiting drafts cascades blob deletion without reading blob.
    operations::cancel_waiting_drafts(&fixture.engine.store, "alice", Some(99)).unwrap();
    assert_eq!(
        fixture.engine.store.operation_blob(drafts[0].id).unwrap(),
        None
    );

    // Queue a send with large attachment and verify compact metadata & state transitions.
    fixture
        .engine
        .send(draft_with(vec![OutgoingAttachment {
            path: big_file,
            filename: "big.bin".into(),
            mime_type: "application/octet-stream".into(),
            content_id: None,
            is_inline: false,
        }]))
        .unwrap();
    let outbox_rows = fixture.engine.store.list_outbox_operations(None).unwrap();
    assert_eq!(outbox_rows.len(), 1);
    let op_id = outbox_rows[0].id;
    assert!(
        outbox_rows[0].payload.len() < 512,
        "send metadata payload must be compact, got {} bytes",
        outbox_rows[0].payload.len()
    );
    assert!(!outbox_rows[0].payload.contains("\"raw\""));
    let blob_before = fixture.engine.store.operation_blob(op_id).unwrap().unwrap();
    assert!(blob_before.len() > 256 * 1024);

    // State transitions update only compact metadata row and leave blob identical.
    operations::update_send_state(&fixture.engine.store, op_id, operations::SendState::Sending)
        .unwrap();
    operations::update_send_state(
        &fixture.engine.store,
        op_id,
        operations::SendState::SmtpSent,
    )
    .unwrap();
    let after_row = fixture
        .engine
        .store
        .outbox_operation(op_id)
        .unwrap()
        .unwrap();
    assert!(after_row.payload.len() < 512);
    assert_eq!(
        fixture
            .engine
            .store
            .operation_blob(op_id)
            .unwrap()
            .unwrap()
            .len(),
        blob_before.len()
    );
}

#[test]
fn benchmark_pending_op_blob_outbox_list_send_transitions_and_edit() {
    let fixture = Fixture::new(STANDARD);
    let dst_dir = std::env::temp_dir().join(format!("outbox-bench-{}", uuid::Uuid::new_v4()));
    std::fs::create_dir_all(&dst_dir).unwrap();

    // Create 5 attachments of 1 MB each (~6.7 MB base64 RFC822 message).
    let attachments: Vec<OutgoingAttachment> = (0..5)
        .map(|i| OutgoingAttachment {
            path: file_of_size(1024 * 1024),
            filename: format!("part-{i}.bin"),
            mime_type: "application/octet-stream".into(),
            content_id: None,
            is_inline: false,
        })
        .collect();
    fixture.engine.send(draft_with(attachments)).unwrap();

    let outbox_rows = fixture.engine.store.list_outbox_operations(None).unwrap();
    let op_id = outbox_rows[0].id;
    let compact_payload_bytes = outbox_rows[0].payload.len();
    let raw_blob = fixture.engine.store.operation_blob(op_id).unwrap().unwrap();
    let raw_blob_bytes = raw_blob.len();

    // 1. Outbox listing benchmark (20 iterations)
    let list_start = std::time::Instant::now();
    for _ in 0..20 {
        let items = fixture.engine.list_outbox(None).unwrap();
        assert_eq!(items.len(), 1);
        assert_eq!(items[0].subject, "Documents");
    }
    let list_elapsed = list_start.elapsed();

    // 2. Send state transition bytes written comparison (2 transitions per send)
    let transition_start = std::time::Instant::now();
    operations::update_send_state(&fixture.engine.store, op_id, operations::SendState::Sending)
        .unwrap();
    operations::update_send_state(
        &fixture.engine.store,
        op_id,
        operations::SendState::SmtpSent,
    )
    .unwrap();
    let transition_elapsed = transition_start.elapsed();
    let bytes_written_split = compact_payload_bytes * 2;
    let bytes_written_legacy = raw_blob_bytes * 2;
    assert!(
        bytes_written_split * 1000 < bytes_written_legacy,
        "split state transitions must write <0.1% of legacy bytes ({bytes_written_split} vs {bytes_written_legacy})"
    );

    // 3. Single-pass outbox edit vs legacy K+2 parse baseline
    let legacy_edit_start = std::time::Instant::now();
    let legacy_saved = mail_mime::read_message(&raw_blob).unwrap();
    for att in &legacy_saved.body.attachments {
        let _ = mail_mime::attachment(&raw_blob, att.index).unwrap();
    }
    let legacy_edit_elapsed = legacy_edit_start.elapsed();

    let single_pass_start = std::time::Instant::now();
    let parsed = mail_mime::read_message_with_attachments(&raw_blob).unwrap();
    let single_pass_elapsed = single_pass_start.elapsed();
    assert_eq!(parsed.attachments.len(), 5);

    let edit_start = std::time::Instant::now();
    let draft = fixture.engine.edit_outbox_message(op_id, &dst_dir).unwrap();
    let edit_elapsed = edit_start.elapsed();
    assert_eq!(draft.attachments.len(), 5);

    eprintln!(
        "BENCHMARK (5 x 1MB attachments, raw={} bytes, metadata={} bytes):\n  \
         list_outbox x20: {:?}\n  \
         send transitions (2x): {:?} ({} bytes vs {} legacy bytes)\n  \
         MIME parse single-pass: {:?} vs legacy K+1 pass: {:?}\n  \
         full edit_outbox_message: {:?}",
        raw_blob_bytes,
        compact_payload_bytes,
        list_elapsed,
        transition_elapsed,
        bytes_written_split,
        bytes_written_legacy,
        single_pass_elapsed,
        legacy_edit_elapsed,
        edit_elapsed,
    );
    assert!(
        single_pass_elapsed < legacy_edit_elapsed,
        "single-pass parse ({single_pass_elapsed:?}) should be faster than legacy K+1 pass ({legacy_edit_elapsed:?})"
    );

    std::fs::remove_dir_all(&dst_dir).ok();
}

#[test]
fn scheduled_send_persists_not_before_and_survives_retry_resets() {
    let fixture = Fixture::new(WITH_DRAFTS);
    let now = mail_model::now_millis();
    let future_ts = now + 3_600_000;
    let later_ts = now + 7_200_000;

    // Past timestamps are rejected.
    let mut past_draft = draft_with(vec![]);
    past_draft.subject = "Past".into();
    assert!(matches!(
        fixture.engine.schedule_send(past_draft, now - 1_000),
        Err(Error::InvalidInput(_))
    ));

    let mut draft1 = draft_with(vec![]);
    draft1.subject = "Morning update".into();
    let op_id = fixture.engine.schedule_send(draft1, future_ts).unwrap();

    let mut draft2 = draft_with(vec![]);
    draft2.subject = "Afternoon update".into();
    let _op_id2 = fixture.engine.schedule_send(draft2, later_ts).unwrap();

    // Hidden from due_operations before scheduled_at, visible once now >= scheduled_at.
    assert!(
        fixture
            .engine
            .store
            .due_operations("alice", future_ts - 1)
            .unwrap()
            .is_empty()
    );
    let due_at_target = fixture
        .engine
        .store
        .due_operations("alice", future_ts)
        .unwrap();
    assert_eq!(due_at_target.len(), 1);
    assert_eq!(due_at_target[0].id, op_id);

    // Earliest scheduled timestamp matches future_ts.
    assert_eq!(
        fixture.engine.next_scheduled_send_at().unwrap(),
        Some(future_ts)
    );

    // Outbox reports Scheduled status with scheduled_at populated.
    let outbox = fixture.engine.list_outbox(Some("alice")).unwrap();
    assert_eq!(outbox.len(), 2);
    let first = outbox.iter().find(|m| m.id == op_id).unwrap();
    assert_eq!(first.status, OutboxStatus::Scheduled);
    assert_eq!(first.scheduled_at, Some(future_ts));

    // Resetting operation retries (e.g. reconnect / unlock) must NOT flush future scheduled sends.
    fixture
        .engine
        .store
        .reset_operation_retries("alice")
        .unwrap();
    assert!(
        fixture
            .engine
            .store
            .due_operations("alice", now + 1_000)
            .unwrap()
            .is_empty()
    );
    assert_eq!(
        fixture.engine.next_scheduled_send_at().unwrap(),
        Some(future_ts)
    );
}

#[test]
fn scheduled_send_reschedule_and_cancel_to_draft_respect_in_flight() {
    let fixture = Fixture::new(WITH_DRAFTS);
    let now = mail_model::now_millis();
    let initial_ts = now + 3_600_000;
    let rescheduled_ts = now + 10_800_000;

    let mut draft = draft_with(vec![]);
    draft.subject = "Reschedulable".into();
    let op_id = fixture.engine.schedule_send(draft, initial_ts).unwrap();

    // Reject rescheduling to the past.
    assert!(matches!(
        fixture.engine.reschedule_outbox_message(op_id, now - 1_000),
        Err(Error::InvalidInput(_))
    ));

    // Reschedule to a later future timestamp.
    fixture
        .engine
        .reschedule_outbox_message(op_id, rescheduled_ts)
        .unwrap();
    let outbox = fixture.engine.list_outbox(Some("alice")).unwrap();
    assert_eq!(outbox.len(), 1);
    assert_eq!(outbox[0].status, OutboxStatus::Scheduled);
    assert_eq!(outbox[0].scheduled_at, Some(rescheduled_ts));
    assert_eq!(
        fixture.engine.next_scheduled_send_at().unwrap(),
        Some(rescheduled_ts)
    );
    assert!(
        fixture
            .engine
            .store
            .due_operations("alice", initial_ts)
            .unwrap()
            .is_empty()
    );

    // Mark in_flight and verify reschedule & cancel_scheduled_send both fail safely.
    fixture.engine.store.begin_operation(op_id).unwrap();
    let dst_dir =
        std::env::temp_dir().join(format!("puremail-sched-cancel-{}", uuid::Uuid::new_v4()));
    std::fs::create_dir_all(&dst_dir).unwrap();
    assert!(matches!(
        fixture
            .engine
            .reschedule_outbox_message(op_id, rescheduled_ts + 60_000),
        Err(Error::InvalidInput(_))
    ));
    assert!(matches!(
        fixture.engine.cancel_scheduled_send(op_id, &dst_dir),
        Err(Error::InvalidInput(_))
    ));

    // Schedule a second message and cancel it back to Drafts while not in_flight.
    let mut draft2 = draft_with(vec![]);
    draft2.subject = "Cancel back to drafts".into();
    let op_id2 = fixture.engine.schedule_send(draft2, initial_ts).unwrap();
    fixture
        .engine
        .cancel_scheduled_send(op_id2, &dst_dir)
        .unwrap();

    // Removed from outbox, restored as an append_draft operation.
    assert!(
        fixture
            .engine
            .list_outbox(Some("alice"))
            .unwrap()
            .iter()
            .all(|m| m.id != op_id2)
    );
    let waiting_drafts = fixture
        .engine
        .store
        .waiting_operations("alice", "append_draft")
        .unwrap();
    assert_eq!(waiting_drafts.len(), 1);

    std::fs::remove_dir_all(&dst_dir).ok();
}

#[test]
fn update_servers_reset_in_flight_offloads_blocking_work_and_preserves_events() {
    use std::sync::mpsc;
    use std::time::Instant;

    let runtime = tokio::runtime::Builder::new_multi_thread()
        .worker_threads(2)
        .max_blocking_threads(16)
        .enable_all()
        .build()
        .unwrap();

    let directory =
        std::env::temp_dir().join(format!("mail-sync-update-servers-{}", uuid::Uuid::new_v4()));
    let engine = Engine::open(&directory, runtime.handle().clone()).unwrap();
    let store = engine.store.clone();
    let account = crate::test_support::account("alice");
    store.insert_account(&account).unwrap();

    let (event_tx, event_rx) = mpsc::channel();
    engine.set_event_sink(Arc::new(move |event| {
        let _ = event_tx.send(event);
    }));

    // Seed two in-flight send operations: one with an explicit subject and one legacy send
    // whose subject must be parsed from operation_blob via legacy_subject_from_raw.
    let explicit_op_id = operations::enqueue_send(
        &store,
        "alice",
        b"From: alice@example.com\r\nTo: bob@example.com\r\nSubject: Explicit Subject\r\n\r\nhi\r\n",
        "alice@example.com".into(),
        vec!["bob@example.com".into()],
        "Explicit Subject".into(),
        operations::SendState::Sending,
        None,
    )
    .unwrap();
    let legacy_payload = serde_json::to_string(&Operation::Send {
        raw: String::new(),
        envelope_from: "alice@example.com".into(),
        recipients: vec!["carol@example.com".into()],
        subject: None,
        state: operations::SendState::Sending,
        scheduled_at: None,
        message_id: None,
        follow_up_at: None,
    })
    .unwrap();
    let legacy_op_id = store
        .enqueue_operation_with_blob(
            "alice",
            "send",
            &legacy_payload,
            b"From: alice@example.com\r\nTo: carol@example.com\r\nSubject: Legacy Blob Subject\r\n\r\nhi\r\n",
            &[],
            0,
        )
        .unwrap();
    assert!(store.begin_operation(explicit_op_id).unwrap().is_some());
    assert!(store.begin_operation(legacy_op_id).unwrap().is_some());

    // Hold SQLite's writer lock on an external OS thread so any inline blocking call on the
    // 2 Tokio worker threads would stall the concurrent timer probe.
    let (lock_acquired_tx, lock_acquired_rx) = mpsc::channel();
    let (release_lock_tx, release_lock_rx) = mpsc::channel();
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

    runtime.block_on(async {
        let e1 = engine.clone();
        let e2 = engine.clone();
        let task1 = tokio::spawn(async move { e1.reset_in_flight_and_emit_failed("alice").await });
        let task2 = tokio::spawn(async move { e2.reset_in_flight_and_emit_failed("alice").await });

        // Give both spawned tasks a chance to enter reset_in_flight_and_emit_failed.
        tokio::task::yield_now().await;

        let probe_start = Instant::now();
        for _ in 0..5 {
            tokio::time::sleep(Duration::from_millis(10)).await;
        }
        let probe_elapsed = probe_start.elapsed();

        let _ = release_lock_tx.send(());
        task1.await.unwrap();
        task2.await.unwrap();

        assert!(
            probe_elapsed < Duration::from_millis(150),
            "2-thread Tokio runtime stalled under SQLite write lock ({probe_elapsed:?})"
        );
    });
    locker.join().unwrap();

    let mut events = Vec::new();
    let deadline = Instant::now() + Duration::from_secs(2);
    while events.len() < 2 && Instant::now() < deadline {
        let remaining = deadline.saturating_duration_since(Instant::now());
        match event_rx.recv_timeout(remaining.min(Duration::from_millis(200))) {
            Ok(event @ CoreEvent::OutboxChanged { .. }) => events.push(event),
            Ok(_) => {}
            Err(_) => break,
        }
    }
    assert_eq!(
        events.len(),
        2,
        "expected 2 OutboxChanged events: {events:?}"
    );
    assert_eq!(
        events[0],
        CoreEvent::OutboxChanged {
            account_id: Some("alice".into()),
            failed_count: 2,
            failed_op_id: Some(explicit_op_id),
            failed_subject: Some("Explicit Subject".into()),
            failed_recipient: Some("bob@example.com".into()),
            error_message: Some("send interrupted while in progress".into()),
        }
    );
    assert_eq!(
        events[1],
        CoreEvent::OutboxChanged {
            account_id: Some("alice".into()),
            failed_count: 2,
            failed_op_id: Some(legacy_op_id),
            failed_subject: Some("Legacy Blob Subject".into()),
            failed_recipient: Some("carol@example.com".into()),
            error_message: Some("send interrupted while in progress".into()),
        }
    );
}

#[test]
fn outbox_edit_pause_release_commit_and_startup_recovery() {
    let fixture = Fixture::new(WITH_DRAFTS);
    let now = mail_model::now_millis();
    let future_ts = now + 3_600_000;
    let dst_dir = std::env::temp_dir().join(format!(
        "puremail-outbox-edit-session-{}",
        uuid::Uuid::new_v4()
    ));
    std::fs::create_dir_all(&dst_dir).unwrap();

    // 1. Schedule a message, open it for edit, verify it stays in SQLite and is skipped by due/begin.
    let mut draft = draft_with(vec![]);
    draft.subject = "Scheduled review".into();
    let op_id = fixture.engine.schedule_send(draft, future_ts).unwrap();

    let reconstructed = fixture.engine.edit_outbox_message(op_id, &dst_dir).unwrap();
    assert_eq!(reconstructed.subject, "Scheduled review");
    assert!(
        fixture
            .engine
            .store
            .outbox_operation(op_id)
            .unwrap()
            .unwrap()
            .edit_paused
    );
    assert!(
        fixture
            .engine
            .store
            .operation_blob(op_id)
            .unwrap()
            .is_some()
    );
    assert!(
        fixture
            .engine
            .store
            .due_operations("alice", future_ts + 60_000)
            .unwrap()
            .is_empty()
    );
    assert!(
        fixture
            .engine
            .store
            .begin_operation(op_id)
            .unwrap()
            .is_none()
    );
    assert_eq!(fixture.engine.next_scheduled_send_at().unwrap(), None);

    // 2. Release unmodified before scheduled_at -> resumes with original schedule intact.
    fixture.engine.release_outbox_edit(op_id).unwrap();
    let outbox = fixture.engine.list_outbox(Some("alice")).unwrap();
    assert_eq!(outbox.len(), 1);
    assert_eq!(outbox[0].id, op_id);
    assert_eq!(outbox[0].status, OutboxStatus::Scheduled);
    assert_eq!(outbox[0].scheduled_at, Some(future_ts));
    assert_eq!(
        fixture.engine.next_scheduled_send_at().unwrap(),
        Some(future_ts)
    );

    // 3. Re-edit and commit as draft -> atomically removes paused send op and enqueues append_draft.
    let reconstructed = fixture.engine.edit_outbox_message(op_id, &dst_dir).unwrap();
    fixture
        .engine
        .commit_outbox_edit_save_draft(op_id, reconstructed)
        .unwrap();
    assert!(
        fixture
            .engine
            .store
            .outbox_operation(op_id)
            .unwrap()
            .is_none()
    );
    assert!(
        fixture
            .engine
            .list_outbox(Some("alice"))
            .unwrap()
            .is_empty()
    );
    let waiting_drafts = fixture
        .engine
        .store
        .waiting_operations("alice", "append_draft")
        .unwrap();
    assert_eq!(waiting_drafts.len(), 1);

    // 4. Re-edit and commit as rescheduled send -> atomically swaps paused op for new scheduled op.
    let mut draft2 = draft_with(vec![]);
    draft2.subject = "Rescheduled via edit".into();
    let op_id2 = fixture.engine.schedule_send(draft2, future_ts).unwrap();
    let reconstructed2 = fixture
        .engine
        .edit_outbox_message(op_id2, &dst_dir)
        .unwrap();
    let new_ts = future_ts + 3_600_000;
    let op_id3 = fixture
        .engine
        .commit_outbox_edit_schedule_send(op_id2, reconstructed2, new_ts)
        .unwrap();
    let outbox = fixture.engine.list_outbox(Some("alice")).unwrap();
    assert_eq!(outbox.len(), 1);
    assert_eq!(outbox[0].id, op_id3);
    assert_eq!(outbox[0].scheduled_at, Some(new_ts));
    assert!(
        !fixture
            .engine
            .store
            .outbox_operation(op_id3)
            .unwrap()
            .unwrap()
            .edit_paused
    );

    // 5. Startup recovery after process death mid-edit restores paused items (and fails overdue ones).
    let dir = std::env::temp_dir().join(format!("puremail-edit-recover-{}", uuid::Uuid::new_v4()));
    let _ = std::fs::remove_dir_all(&dir);
    std::fs::create_dir_all(&dir).unwrap();
    let runtime = tokio::runtime::Runtime::new().unwrap();
    let (future_paused_id, overdue_paused_id) = {
        let store = Store::open(&dir.join("mail.db")).unwrap();
        store.insert_account(&account("alice")).unwrap();
        let future_id = operations::enqueue_send(
            &store,
            "alice",
            b"From: alice@example.org\r\nTo: bob@example.org\r\nSubject: Future\r\n\r\nHi",
            "alice@example.org".into(),
            vec!["bob@example.org".into()],
            "Future".into(),
            operations::SendState::Queued,
            Some(now + 7_200_000),
        )
        .unwrap();
        let overdue_id = operations::enqueue_send(
            &store,
            "alice",
            b"From: alice@example.org\r\nTo: bob@example.org\r\nSubject: Overdue\r\n\r\nHi",
            "alice@example.org".into(),
            vec!["bob@example.org".into()],
            "Overdue".into(),
            operations::SendState::Queued,
            Some(now - 5_000),
        )
        .unwrap();
        store
            .pause_outbox_operation_with_blob(future_id)
            .unwrap()
            .unwrap();
        store
            .pause_outbox_operation_with_blob(overdue_id)
            .unwrap()
            .unwrap();
        (future_id, overdue_id)
    };

    let recovered_engine = Engine::open(&dir, runtime.handle().clone()).unwrap();
    let recovered_outbox = recovered_engine.list_outbox(Some("alice")).unwrap();
    assert_eq!(recovered_outbox.len(), 2);
    let future_msg = recovered_outbox
        .iter()
        .find(|m| m.id == future_paused_id)
        .unwrap();
    assert_eq!(future_msg.status, OutboxStatus::Scheduled);
    let overdue_msg = recovered_outbox
        .iter()
        .find(|m| m.id == overdue_paused_id)
        .unwrap();
    assert_eq!(overdue_msg.status, OutboxStatus::Failed);
    assert_eq!(
        overdue_msg.last_error.as_deref(),
        Some("scheduled send time passed while editing")
    );

    drop(recovered_engine);
    std::fs::remove_dir_all(&dst_dir).ok();
    std::fs::remove_dir_all(&dir).ok();
}

#[test]
fn outbox_mutation_methods_reject_missing_in_flight_and_edit_paused() {
    let fixture = Fixture::new(WITH_DRAFTS);
    let now = mail_model::now_millis();
    let future_ts = now + 3_600_000;
    let later_ts = future_ts + 3_600_000;
    let dst_dir =
        std::env::temp_dir().join(format!("puremail-outbox-guards-{}", uuid::Uuid::new_v4()));
    std::fs::create_dir_all(&dst_dir).unwrap();

    // 1. Missing outbox operation returns Error::NotFound for all five mutation methods.
    let missing_id = 999_999;
    assert!(matches!(
        fixture
            .engine
            .reschedule_outbox_message(missing_id, later_ts),
        Err(Error::NotFound)
    ));
    assert!(matches!(
        fixture.engine.cancel_scheduled_send(missing_id, &dst_dir),
        Err(Error::NotFound)
    ));
    assert!(matches!(
        fixture.engine.retry_outbox_message(missing_id),
        Err(Error::NotFound)
    ));
    assert!(matches!(
        fixture.engine.cancel_outbox_message(missing_id),
        Err(Error::NotFound)
    ));
    assert!(matches!(
        fixture.engine.edit_outbox_message(missing_id, &dst_dir),
        Err(Error::NotFound)
    ));

    // 2. In-flight operation is rejected by all five mutation methods.
    let mut in_flight_draft = draft_with(vec![]);
    in_flight_draft.subject = "In flight guard".into();
    let in_flight_id = fixture
        .engine
        .schedule_send(in_flight_draft, future_ts)
        .unwrap();
    fixture.engine.store.begin_operation(in_flight_id).unwrap();

    assert!(matches!(
        fixture
            .engine
            .reschedule_outbox_message(in_flight_id, later_ts),
        Err(Error::InvalidInput(ref msg)) if msg == "send is currently in progress"
    ));
    assert!(matches!(
        fixture.engine.cancel_scheduled_send(in_flight_id, &dst_dir),
        Err(Error::InvalidInput(ref msg)) if msg == "send is currently in progress"
    ));
    assert!(matches!(
        fixture.engine.retry_outbox_message(in_flight_id),
        Err(Error::InvalidInput(ref msg)) if msg == "send is currently in progress"
    ));
    assert!(matches!(
        fixture.engine.cancel_outbox_message(in_flight_id),
        Err(Error::InvalidInput(ref msg)) if msg == "send is currently in progress"
    ));
    assert!(matches!(
        fixture.engine.edit_outbox_message(in_flight_id, &dst_dir),
        Err(Error::InvalidInput(ref msg)) if msg == "send is currently in progress"
    ));

    // 3. Edit-paused operation is rejected by all five mutation methods.
    let mut paused_draft = draft_with(vec![]);
    paused_draft.subject = "Edit paused guard".into();
    let paused_id = fixture
        .engine
        .schedule_send(paused_draft, future_ts)
        .unwrap();
    let _ = fixture
        .engine
        .edit_outbox_message(paused_id, &dst_dir)
        .unwrap();

    assert!(matches!(
        fixture
            .engine
            .reschedule_outbox_message(paused_id, later_ts),
        Err(Error::InvalidInput(ref msg)) if msg == "message is currently being edited"
    ));
    assert!(matches!(
        fixture.engine.cancel_scheduled_send(paused_id, &dst_dir),
        Err(Error::InvalidInput(ref msg)) if msg == "message is currently being edited"
    ));
    assert!(matches!(
        fixture.engine.retry_outbox_message(paused_id),
        Err(Error::InvalidInput(ref msg)) if msg == "message is currently being edited"
    ));
    assert!(matches!(
        fixture.engine.cancel_outbox_message(paused_id),
        Err(Error::InvalidInput(ref msg)) if msg == "message is currently being edited"
    ));
    assert!(matches!(
        fixture.engine.edit_outbox_message(paused_id, &dst_dir),
        Err(Error::InvalidInput(ref msg)) if msg == "message is currently being edited"
    ));

    std::fs::remove_dir_all(&dst_dir).ok();
}

#[test]
fn queue_send_persists_follow_up_and_message_id_and_validates_schedule_order() {
    let fixture = Fixture::new(&[("INBOX", MailboxRole::Inbox), ("Sent", MailboxRole::Sent)]);
    let now = now_millis();
    let scheduled_at = now + 3_600_000;

    // Follow-up earlier than or equal to scheduled_at must be rejected.
    let mut invalid_draft = draft_with(vec![]);
    invalid_draft.follow_up_at = Some(scheduled_at);
    assert!(matches!(
        fixture.engine.schedule_send(invalid_draft, scheduled_at),
        Err(Error::InvalidInput(ref msg)) if msg.contains("after scheduled send time")
    ));

    let mut earlier_draft = draft_with(vec![]);
    earlier_draft.follow_up_at = Some(scheduled_at - 1_000);
    assert!(matches!(
        fixture.engine.schedule_send(earlier_draft, scheduled_at),
        Err(Error::InvalidInput(ref msg)) if msg.contains("after scheduled send time")
    ));

    // Follow-up later than scheduled_at succeeds and persists message_id + follow_up_at in Operation::Send.
    let follow_up_at = scheduled_at + 86_400_000;
    let mut valid_draft = draft_with(vec![]);
    valid_draft.subject = "Scheduled with follow-up".into();
    valid_draft.follow_up_at = Some(follow_up_at);
    let op_id = fixture
        .engine
        .schedule_send(valid_draft, scheduled_at)
        .unwrap();

    let op_row = fixture
        .engine
        .store
        .outbox_operation(op_id)
        .unwrap()
        .expect("outbox op should exist");
    let parsed: Operation = serde_json::from_str(&op_row.payload).unwrap();
    match parsed {
        Operation::Send {
            message_id,
            follow_up_at: stored_follow_up,
            scheduled_at: stored_scheduled,
            ..
        } => {
            assert!(message_id.as_deref().is_some_and(|id| !id.is_empty()));
            assert_eq!(stored_follow_up, Some(follow_up_at));
            assert_eq!(stored_scheduled, Some(scheduled_at));
        }
        other => panic!("expected Operation::Send, got {other:?}"),
    }

    // Rescheduling past follow_up_at must be rejected.
    assert!(matches!(
        fixture
            .engine
            .reschedule_outbox_message(op_id, follow_up_at),
        Err(Error::InvalidInput(ref msg)) if msg.contains("after scheduled send time")
    ));

    // Reconstructing the draft from outbox preserves follow_up_at.
    let dst_dir = std::env::temp_dir().join(format!("followup-edit-{}", uuid::Uuid::new_v4()));
    std::fs::create_dir_all(&dst_dir).unwrap();
    let reconstructed = fixture.engine.edit_outbox_message(op_id, &dst_dir).unwrap();
    assert_eq!(reconstructed.follow_up_at, Some(follow_up_at));
    std::fs::remove_dir_all(&dst_dir).ok();
}

#[test]
fn verify_imap_and_smtp_concurrent_overlap_and_latency_reduction() {
    let runtime = tokio::runtime::Runtime::new().unwrap();
    runtime.block_on(async {
        let stage_delay = Duration::from_millis(150);

        // Baseline sequential duration for two balanced 150ms stages.
        let sequential_start = std::time::Instant::now();
        tokio::time::sleep(stage_delay).await;
        tokio::time::sleep(stage_delay).await;
        let sequential_elapsed = sequential_start.elapsed();

        // Concurrent verification via shared helper.
        let logged_out = Arc::new(AtomicBool::new(false));
        let logged_out_flag = logged_out.clone();
        let concurrent_start = std::time::Instant::now();
        let result = verify_imap_and_smtp(
            async {
                tokio::time::sleep(stage_delay).await;
                Ok::<_, Error>("imap-conn")
            },
            async {
                tokio::time::sleep(stage_delay).await;
                Ok(())
            },
            move |conn| {
                assert_eq!(conn, "imap-conn");
                logged_out_flag.store(true, Ordering::SeqCst);
            },
        )
        .await;
        let concurrent_elapsed = concurrent_start.elapsed();

        println!(
            "verify_imap_and_smtp latency: sequential={}ms, concurrent={}ms",
            sequential_elapsed.as_millis(),
            concurrent_elapsed.as_millis()
        );

        assert!(result.is_ok(), "expected Ok(()), got {result:?}");
        assert!(logged_out.load(Ordering::SeqCst));
        assert!(
            sequential_elapsed >= Duration::from_millis(300),
            "sequential baseline unexpectedly fast: {sequential_elapsed:?}"
        );
        assert!(
            concurrent_elapsed < Duration::from_millis(250),
            "concurrent verification took too long: {concurrent_elapsed:?}"
        );
    });
}

#[test]
fn verify_imap_and_smtp_fast_imap_failure_cancels_hanging_smtp() {
    struct DropGuard(Arc<AtomicBool>);
    impl Drop for DropGuard {
        fn drop(&mut self) {
            self.0.store(true, Ordering::SeqCst);
        }
    }

    let runtime = tokio::runtime::Runtime::new().unwrap();
    runtime.block_on(async {
        let smtp_dropped = Arc::new(AtomicBool::new(false));
        let smtp_dropped_guard = smtp_dropped.clone();
        let logout_called = Arc::new(AtomicBool::new(false));
        let logout_called_flag = logout_called.clone();

        let start = std::time::Instant::now();
        let result = verify_imap_and_smtp(
            async {
                tokio::time::sleep(Duration::from_millis(15)).await;
                Err::<(), Error>(Error::Auth)
            },
            async move {
                let _guard = DropGuard(smtp_dropped_guard);
                std::future::pending::<Result<()>>().await
            },
            move |()| {
                logout_called_flag.store(true, Ordering::SeqCst);
            },
        )
        .await;
        let elapsed = start.elapsed();

        assert!(matches!(result, Err(Error::Auth)), "got {result:?}");
        assert!(
            elapsed < Duration::from_millis(100),
            "fast IMAP failure should not wait on hanging SMTP: {elapsed:?}"
        );
        assert!(
            smtp_dropped.load(Ordering::SeqCst),
            "hanging SMTP future should be dropped when IMAP fails"
        );
        assert!(!logout_called.load(Ordering::SeqCst));
    });
}

#[test]
fn verify_imap_and_smtp_fast_smtp_failure_waits_for_imap_precedence() {
    let runtime = tokio::runtime::Runtime::new().unwrap();
    runtime.block_on(async {
        // Case 1: SMTP fails fast, IMAP fails later -> IMAP error wins.
        let logout_called = Arc::new(AtomicBool::new(false));
        let logout_called_flag = logout_called.clone();
        let result = verify_imap_and_smtp(
            async {
                tokio::time::sleep(Duration::from_millis(60)).await;
                Err::<(), Error>(Error::Auth)
            },
            async {
                tokio::time::sleep(Duration::from_millis(15)).await;
                Err(Error::Network("smtp down".into()))
            },
            move |()| {
                logout_called_flag.store(true, Ordering::SeqCst);
            },
        )
        .await;
        assert!(matches!(result, Err(Error::Auth)), "got {result:?}");
        assert!(!logout_called.load(Ordering::SeqCst));

        // Case 2: SMTP fails fast, IMAP succeeds later -> logout is spawned and SMTP error is returned.
        let logout_called = Arc::new(AtomicBool::new(false));
        let logout_called_flag = logout_called.clone();
        let result = verify_imap_and_smtp(
            async {
                tokio::time::sleep(Duration::from_millis(60)).await;
                Ok::<_, Error>("imap-conn")
            },
            async {
                tokio::time::sleep(Duration::from_millis(15)).await;
                Err(Error::Network("smtp down".into()))
            },
            move |_| {
                logout_called_flag.store(true, Ordering::SeqCst);
            },
        )
        .await;
        assert!(
            matches!(result, Err(Error::Network(ref msg)) if msg == "smtp down"),
            "got {result:?}"
        );
        assert!(logout_called.load(Ordering::SeqCst));

        // Case 3: IMAP succeeds fast, SMTP fails later -> logout is triggered before SMTP completes.
        let logout_at = Arc::new(Mutex::new(None));
        let logout_at_slot = logout_at.clone();
        let start = std::time::Instant::now();
        let result = verify_imap_and_smtp(
            async {
                tokio::time::sleep(Duration::from_millis(15)).await;
                Ok::<_, Error>("imap-conn")
            },
            async {
                tokio::time::sleep(Duration::from_millis(80)).await;
                Err(Error::Network("smtp rejected".into()))
            },
            move |_| {
                *logout_at_slot.lock().unwrap() = Some(start.elapsed());
            },
        )
        .await;
        let total_elapsed = start.elapsed();
        assert!(
            matches!(result, Err(Error::Network(ref msg)) if msg == "smtp rejected"),
            "got {result:?}"
        );
        let logout_elapsed = logout_at.lock().unwrap().expect("logout should run");
        assert!(
            logout_elapsed < total_elapsed,
            "expected logout ({logout_elapsed:?}) to trigger before SMTP finished ({total_elapsed:?})"
        );
    });
}

#[test]
fn verify_oauth_imap_and_smtp_preserves_refused_sign_in_and_ignores_smtp_server_error() {
    let runtime = tokio::runtime::Runtime::new().unwrap();
    runtime.block_on(async {
        // IMAP Auth error maps via refused_sign_in.
        let imap_auth_err = verify_oauth_imap_and_smtp(
            async { Err::<(), Error>(Error::Auth) },
            async { Ok(()) },
            "imap.example.com",
            "smtp.example.com",
            "alice@example.com",
            |()| {},
        )
        .await;
        assert!(
            matches!(
                imap_auth_err,
                Err(Error::Server(ref msg))
                    if msg == "imap.example.com refused the sign-in of alice@example.com"
            ),
            "got {imap_auth_err:?}"
        );

        // SMTP Error::Server(_) is ignored when IMAP succeeds.
        let logout_called = Arc::new(AtomicBool::new(false));
        let logout_called_flag = logout_called.clone();
        let smtp_server_ignored = verify_oauth_imap_and_smtp(
            async { Ok::<_, Error>("imap-conn") },
            async { Err(Error::Server("550 relay denied".into())) },
            "imap.example.com",
            "smtp.example.com",
            "alice@example.com",
            move |_| {
                logout_called_flag.store(true, Ordering::SeqCst);
            },
        )
        .await;
        assert!(smtp_server_ignored.is_ok(), "got {smtp_server_ignored:?}");
        assert!(logout_called.load(Ordering::SeqCst));

        // Non-Server SMTP errors (e.g. Error::Auth) map via refused_sign_in.
        let smtp_auth_err = verify_oauth_imap_and_smtp(
            async { Ok::<_, Error>("imap-conn") },
            async { Err(Error::Auth) },
            "imap.example.com",
            "smtp.example.com",
            "alice@example.com",
            |_| {},
        )
        .await;
        assert!(
            matches!(
                smtp_auth_err,
                Err(Error::Server(ref msg))
                    if msg == "smtp.example.com refused the sign-in of alice@example.com"
            ),
            "got {smtp_auth_err:?}"
        );

        // Fast SMTP Auth failure + slower IMAP Auth failure -> IMAP refused_sign_in wins.
        let both_fail = verify_oauth_imap_and_smtp(
            async {
                tokio::time::sleep(Duration::from_millis(50)).await;
                Err::<(), Error>(Error::Auth)
            },
            async {
                tokio::time::sleep(Duration::from_millis(10)).await;
                Err(Error::Auth)
            },
            "imap.example.com",
            "smtp.example.com",
            "alice@example.com",
            |()| {},
        )
        .await;
        assert!(
            matches!(
                both_fail,
                Err(Error::Server(ref msg))
                    if msg == "imap.example.com refused the sign-in of alice@example.com"
            ),
            "got {both_fail:?}"
        );
    });
}

#[test]
fn verify_imap_and_smtp_background_logout_does_not_block_caller() {
    let runtime = tokio::runtime::Runtime::new().unwrap();
    runtime.block_on(async {
        let logout_finished = Arc::new(Notify::new());
        let logout_finished_bg = logout_finished.clone();

        let start = std::time::Instant::now();
        let result = verify_imap_and_smtp(
            async {
                tokio::time::sleep(Duration::from_millis(20)).await;
                Ok::<_, Error>("imap-conn")
            },
            async {
                tokio::time::sleep(Duration::from_millis(20)).await;
                Ok(())
            },
            move |_conn| {
                tokio::spawn(async move {
                    tokio::time::sleep(Duration::from_millis(250)).await;
                    logout_finished_bg.notify_one();
                });
            },
        )
        .await;
        let caller_elapsed = start.elapsed();

        assert!(result.is_ok(), "got {result:?}");
        assert!(
            caller_elapsed < Duration::from_millis(120),
            "caller should not wait on 250ms background logout: {caller_elapsed:?}"
        );

        // Confirm the spawned logout task still completes in the background.
        tokio::time::timeout(Duration::from_secs(1), logout_finished.notified())
            .await
            .expect("background logout task should complete");
    });
}

#[test]
fn verify_test_connection_runs_imap_and_smtp_concurrently() {
    let fixture = Fixture::new(&[("INBOX", MailboxRole::Inbox)]);
    fixture._runtime.block_on(async {
        async fn spawn_delayed_close_listener(delay: Duration) -> u16 {
            let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
            let port = listener.local_addr().unwrap().port();
            tokio::spawn(async move {
                if let Ok((stream, _)) = listener.accept().await {
                    tokio::time::sleep(delay).await;
                    drop(stream);
                }
            });
            port
        }

        let stage_delay = Duration::from_millis(150);

        // Password mode: IMAP connect and SMTP verify run concurrently.
        let imap_port = spawn_delayed_close_listener(stage_delay).await;
        let smtp_port = spawn_delayed_close_listener(stage_delay).await;
        let servers = ServerConfig {
            imap: mail_model::ServerEndpoint {
                host: "127.0.0.1".into(),
                port: imap_port,
                security: mail_model::Security::Tls,
            },
            smtp: mail_model::ServerEndpoint {
                host: "127.0.0.1".into(),
                port: smtp_port,
                security: mail_model::Security::Tls,
            },
            username: "alice@example.com".into(),
            smtp_username: None,
        };
        let start = std::time::Instant::now();
        let password_result = fixture
            .engine
            .test_connection("alice@example.com", &servers, Some("s3cr3t"), None)
            .await;
        let password_elapsed = start.elapsed();

        println!(
            "test_connection password mode (2 x 150ms mock stalls): {}ms",
            password_elapsed.as_millis()
        );
        assert_eq!(
            password_result.imap.status,
            mail_model::ConnectionStageStatus::Failed
        );
        assert_eq!(
            password_result.smtp.status,
            mail_model::ConnectionStageStatus::Failed
        );
        assert!(
            !password_result
                .imap
                .detail
                .as_deref()
                .unwrap_or_default()
                .contains("s3cr3t")
        );
        assert!(
            !password_result
                .smtp
                .detail
                .as_deref()
                .unwrap_or_default()
                .contains("s3cr3t")
        );
        assert!(
            password_elapsed < Duration::from_millis(260),
            "password test_connection should run stages concurrently: {password_elapsed:?}"
        );

        // OAuth/probe mode: IMAP oauth_configuration and SMTP probe run concurrently.
        let imap_port = spawn_delayed_close_listener(stage_delay).await;
        let smtp_port = spawn_delayed_close_listener(stage_delay).await;
        let oauth_servers = ServerConfig {
            imap: mail_model::ServerEndpoint {
                host: "127.0.0.1".into(),
                port: imap_port,
                security: mail_model::Security::Tls,
            },
            smtp: mail_model::ServerEndpoint {
                host: "127.0.0.1".into(),
                port: smtp_port,
                security: mail_model::Security::Tls,
            },
            username: "alice@example.com".into(),
            smtp_username: None,
        };
        let start = std::time::Instant::now();
        let oauth_result = fixture
            .engine
            .test_connection("alice@example.com", &oauth_servers, None, None)
            .await;
        let oauth_elapsed = start.elapsed();

        println!(
            "test_connection oauth/probe mode (2 x 150ms mock stalls): {}ms",
            oauth_elapsed.as_millis()
        );
        assert_eq!(
            oauth_result.imap.status,
            mail_model::ConnectionStageStatus::Failed
        );
        assert_eq!(
            oauth_result.smtp.status,
            mail_model::ConnectionStageStatus::Failed
        );
        assert!(
            oauth_elapsed < Duration::from_millis(260),
            "oauth test_connection should run stages concurrently: {oauth_elapsed:?}"
        );
    });
}

#[test]
fn save_source_returns_cached_file_without_invoking_worker() {
    let fixture = Fixture::new(&[("INBOX", MailboxRole::Inbox)]);
    let inbox = fixture.id(MailboxRole::Inbox);
    let (_, ids) = fixture.deliver(inbox, 1);
    let email_id = ids[0];

    let export_dir = std::env::temp_dir().join(format!(
        "mail-sync-save-source-hit-{}",
        uuid::Uuid::new_v4()
    ));
    let source_subdir = export_dir.join(format!("{email_id}-source"));
    std::fs::create_dir_all(&source_subdir).unwrap();
    let cached_file = source_subdir.join("Welcome.txt");
    let raw_source = b"From: bob@example.org\r\nSubject: Welcome\r\n\r\nHello cached source\r\n";
    std::fs::write(&cached_file, raw_source).unwrap();
    let expected_path = std::fs::canonicalize(&cached_file)
        .unwrap()
        .to_string_lossy()
        .into_owned();

    // Fixture::new inserts the account after Engine::open, so no worker exists for "alice".
    // A cache hit must return immediately without touching the account worker or IMAP.
    let started = std::time::Instant::now();
    let actual_path = fixture
        ._runtime
        .block_on(fixture.engine.save_source(email_id, export_dir.clone()))
        .unwrap();
    let elapsed = started.elapsed();

    assert_eq!(actual_path, expected_path);
    assert_eq!(std::fs::read(&actual_path).unwrap(), raw_source);
    assert!(
        elapsed < Duration::from_millis(100),
        "cached Engine::save_source took unexpectedly long: {elapsed:?}"
    );

    std::fs::remove_dir_all(&export_dir).ok();
}

#[test]
fn save_source_ignores_empty_and_symlinked_cache_files_and_falls_through_to_fetch() {
    let directory = std::env::temp_dir().join(format!(
        "mail-sync-save-source-miss-{}",
        uuid::Uuid::new_v4()
    ));
    std::fs::create_dir_all(&directory).unwrap();
    let email_id = {
        let store = Store::open(&directory.join("mail.db")).unwrap();
        store.insert_account(&account("alice")).unwrap();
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
                &[FetchedMessage {
                    uid: 42,
                    flags: Flags::default(),
                    internal_date: Some(1),
                    size: 128,
                    headers: ParsedHeaders {
                        message_id: Some("42@example.org".into()),
                        from: vec![Address {
                            name: None,
                            email: "bob@example.org".into(),
                        }],
                        ..ParsedHeaders::default()
                    },
                }],
            )
            .unwrap();
        let thread_id = store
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
        store.thread_email_ids(inbox, thread_id).unwrap()[0]
    };

    let runtime = tokio::runtime::Runtime::new().unwrap();
    let engine = Engine::open(&directory, runtime.handle().clone()).unwrap();

    // 1. Zero-byte cached file must be ignored and fall through to the worker fetch path
    //    (which fails with Error::Auth because the account is locked).
    let empty_dir = directory.join("empty-cache");
    let empty_subdir = empty_dir.join(format!("{email_id}-source"));
    std::fs::create_dir_all(&empty_subdir).unwrap();
    std::fs::write(empty_subdir.join("empty.txt"), b"").unwrap();
    let empty_err = runtime
        .block_on(engine.save_source(email_id, empty_dir))
        .unwrap_err();
    assert!(
        matches!(empty_err, Error::Auth),
        "expected empty cache file to fall through to worker fetch (Error::Auth), got {empty_err:?}"
    );

    // 2. Symlinked cached file must be ignored and fall through to the worker fetch path.
    #[cfg(unix)]
    {
        let outside_file = directory.join("outside-source.txt");
        std::fs::write(
            &outside_file,
            b"From: outside@example.org\r\n\r\nSecret\r\n",
        )
        .unwrap();
        let symlink_dir = directory.join("symlink-cache");
        let symlink_subdir = symlink_dir.join(format!("{email_id}-source"));
        std::fs::create_dir_all(&symlink_subdir).unwrap();
        std::os::unix::fs::symlink(&outside_file, symlink_subdir.join("link.txt")).unwrap();
        let symlink_err = runtime
            .block_on(engine.save_source(email_id, symlink_dir))
            .unwrap_err();
        assert!(
            matches!(symlink_err, Error::Auth),
            "expected symlinked cache file to fall through to worker fetch (Error::Auth), got {symlink_err:?}"
        );
    }

    std::fs::remove_dir_all(&directory).ok();
}
