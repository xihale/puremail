use std::sync::Arc;
use std::time::{Duration, Instant};

use mail_model::{
    AccountConfig, Address, Category, Draft, Keyword, MailboxRole, OutgoingAttachment, Security,
    ServerConfig, ServerEndpoint, ThreadFilter, ThreadScope, ThreadSummary,
};
use mail_sync::{Destination, Engine};

fn endpoint(port: u16) -> ServerEndpoint {
    ServerEndpoint {
        host: "localhost".into(),
        port,
        security: Security::Tls,
    }
}

fn bob() -> Address {
    Address {
        name: Some("Bob".into()),
        email: "bob@example.com".into(),
    }
}

fn draft(
    account_id: &str,
    subject: String,
    body_text: &str,
    in_reply_to_email_id: Option<i64>,
) -> Draft {
    Draft {
        account_id: account_id.into(),
        to: vec![bob()],
        cc: vec![],
        bcc: vec![],
        subject,
        body_text: body_text.into(),
        body_html: None,
        in_reply_to_email_id,
        draft_email_id: None,
        attachments: vec![],
        from: None,
        reply_to: None,
        calendar: None,
        follow_up_at: None,
    }
}

async fn server_subjects() -> Vec<String> {
    server_subjects_in("INBOX").await
}

async fn server_subjects_in(mailbox: &str) -> Vec<String> {
    let mut connection = proto_imap::connect(
        &endpoint(3993),
        "bob@example.com",
        &mail_model::Credential::Password("secret".into()),
    )
    .await
    .unwrap();
    connection.select(mailbox).await.unwrap();
    let uids = connection.search_since(0).await.unwrap();
    if uids.is_empty() {
        return Vec::new();
    }
    connection
        .fetch_summaries(&uids)
        .await
        .unwrap_or_default()
        .iter()
        .filter(|summary| !summary.flags.deleted)
        .filter_map(|summary| mail_mime::parse_summary(&summary.header, &summary.text).subject)
        .collect()
}

async fn ensure_mailboxes() {
    let mut connection = proto_imap::connect(
        &endpoint(3993),
        "bob@example.com",
        &mail_model::Credential::Password("secret".into()),
    )
    .await
    .unwrap();
    let mailboxes = connection.list_mailboxes().await.unwrap();
    for (name, role) in [
        ("Sent", MailboxRole::Sent),
        ("Drafts", MailboxRole::Drafts),
        ("Trash", MailboxRole::Trash),
        ("Junk", MailboxRole::Junk),
    ] {
        if !mailboxes.iter().any(|mailbox| mailbox.role == Some(role)) {
            let _ = connection.create_mailbox(name).await;
        }
    }
}

async fn wait_on_server(mailbox: &str, token: &str, present: bool) {
    let started = Instant::now();
    while server_subjects_in(mailbox)
        .await
        .iter()
        .any(|subject| subject.contains(token))
        != present
    {
        assert!(
            started.elapsed() < Duration::from_secs(20),
            "{mailbox} did not change on the server"
        );
        tokio::time::sleep(Duration::from_millis(300)).await;
    }
}

async fn eventually<T>(engine: &Engine, mut probe: impl FnMut() -> Option<T>) -> T {
    let started = Instant::now();
    let mut last_sync = Instant::now();
    loop {
        if let Some(value) = probe() {
            return value;
        }
        assert!(
            started.elapsed() < Duration::from_secs(30),
            "condition not reached in time"
        );
        if last_sync.elapsed() > Duration::from_secs(2) {
            engine.sync_now(None);
            last_sync = Instant::now();
        }
        tokio::time::sleep(Duration::from_millis(200)).await;
    }
}

fn thread_with(engine: &Engine, token: &str) -> Option<ThreadSummary> {
    engine
        .list_threads(
            ThreadScope::Unified,
            &ThreadFilter::default(),
            None,
            None,
            100,
        )
        .unwrap()
        .threads
        .into_iter()
        .find(|thread| {
            thread
                .latest
                .subject
                .as_deref()
                .is_some_and(|subject| subject.contains(token))
        })
}

#[tokio::test(flavor = "multi_thread")]
#[ignore = "requires tools/mail-server/mail-server.sh and the test-ca feature"]
async fn sends_syncs_reads_and_acts_on_a_real_server() {
    ensure_mailboxes().await;
    let directory =
        std::env::temp_dir().join(format!("openmailbox-greenmail-{}", uuid::Uuid::new_v4()));
    let engine = Engine::open(&directory, tokio::runtime::Handle::current()).unwrap();
    engine.set_event_sink(Arc::new(|_| {}));
    engine.on_foreground();
    let account = engine
        .add_account(
            AccountConfig {
                email: "bob@example.com".into(),
                display_name: "Bob".into(),
                username: "bob@example.com".into(),
                smtp_username: None,
                imap: endpoint(3993),
                smtp: endpoint(3465),
            },
            "secret".into(),
            None,
        )
        .await
        .unwrap();

    let token = uuid::Uuid::new_v4().simple().to_string();
    engine
        .send(draft(
            &account.id,
            format!("Hello {token}"),
            "Premier message",
            None,
        ))
        .unwrap();
    let thread = eventually(&engine, || thread_with(&engine, &token)).await;
    assert_eq!(thread.latest.preview.as_deref(), Some("Premier message"));
    let first = engine
        .thread_emails(thread.thread_id, Some(thread.mailbox_id))
        .unwrap()
        .remove(0);
    let body = engine.body(first.id).await.unwrap();
    assert!(body.text.contains("Premier message"));

    engine
        .send(draft(
            &account.id,
            format!("Re: Hello {token}"),
            "Réponse",
            Some(first.id),
        ))
        .unwrap();
    let thread = eventually(&engine, || {
        thread_with(&engine, &token)
            .filter(|thread| thread.message_count == 2 && thread.unread_count == 2)
    })
    .await;

    engine
        .set_thread_keywords(thread.mailbox_id, thread.thread_id, &[Keyword::Seen], &[])
        .unwrap();
    tokio::time::sleep(Duration::from_secs(1)).await;
    engine.sync_now(None);
    tokio::time::sleep(Duration::from_secs(2)).await;
    assert_eq!(
        thread_with(&engine, &token).unwrap().unread_count,
        0,
        "seen flags reached the server"
    );

    engine
        .set_thread_keywords(thread.mailbox_id, thread.thread_id, &[], &[Keyword::Seen])
        .unwrap();
    tokio::time::sleep(Duration::from_secs(1)).await;
    engine.sync_now(None);
    tokio::time::sleep(Duration::from_secs(2)).await;
    assert_eq!(
        thread_with(&engine, &token).unwrap().unread_count,
        2,
        "unseen flags reached the server"
    );

    engine
        .move_thread(
            thread.mailbox_id,
            thread.thread_id,
            Destination::PermanentDelete,
            Duration::ZERO,
        )
        .unwrap();
    assert!(thread_with(&engine, &token).is_none());
    let started = Instant::now();
    while server_subjects()
        .await
        .iter()
        .any(|subject| subject.contains(&token))
    {
        assert!(
            started.elapsed() < Duration::from_secs(15),
            "deletion did not reach the server"
        );
        tokio::time::sleep(Duration::from_millis(300)).await;
    }
}

#[tokio::test(flavor = "multi_thread")]
#[ignore = "requires tools/mail-server/mail-server.sh and the test-ca feature"]
async fn deleting_an_unopened_thread_removes_it_from_the_server() {
    let directory =
        std::env::temp_dir().join(format!("openmailbox-greenmail-{}", uuid::Uuid::new_v4()));
    let engine = Engine::open(&directory, tokio::runtime::Handle::current()).unwrap();
    engine.set_event_sink(Arc::new(|_| {}));
    engine.on_foreground();
    let account = engine
        .add_account(
            AccountConfig {
                email: "bob@example.com".into(),
                display_name: "Bob".into(),
                username: "bob@example.com".into(),
                smtp_username: None,
                imap: endpoint(3993),
                smtp: endpoint(3465),
            },
            "secret".into(),
            None,
        )
        .await
        .unwrap();
    let token = uuid::Uuid::new_v4().simple().to_string();
    engine
        .send(draft(&account.id, format!("Delete {token}"), "Body", None))
        .unwrap();
    let thread = eventually(&engine, || thread_with(&engine, &token)).await;
    tokio::time::sleep(Duration::from_secs(4)).await;

    engine
        .move_thread(
            thread.mailbox_id,
            thread.thread_id,
            Destination::PermanentDelete,
            Duration::ZERO,
        )
        .unwrap();
    let started = Instant::now();
    while server_subjects()
        .await
        .iter()
        .any(|subject| subject.contains(&token))
    {
        assert!(
            started.elapsed() < Duration::from_secs(15),
            "deletion did not reach the server"
        );
        tokio::time::sleep(Duration::from_millis(300)).await;
    }
}

#[tokio::test(flavor = "multi_thread")]
#[ignore = "requires tools/mail-server/mail-server.sh and the test-ca feature"]
async fn moves_a_thread_out_of_the_trash_and_back_to_the_inbox() {
    ensure_mailboxes().await;
    let directory =
        std::env::temp_dir().join(format!("openmailbox-greenmail-{}", uuid::Uuid::new_v4()));
    let engine = Engine::open(&directory, tokio::runtime::Handle::current()).unwrap();
    engine.set_event_sink(Arc::new(|_| {}));
    engine.on_foreground();
    let account = engine
        .add_account(
            AccountConfig {
                email: "bob@example.com".into(),
                display_name: "Bob".into(),
                username: "bob@example.com".into(),
                smtp_username: None,
                imap: endpoint(3993),
                smtp: endpoint(3465),
            },
            "secret".into(),
            None,
        )
        .await
        .unwrap();
    let token = uuid::Uuid::new_v4().simple().to_string();
    engine
        .send(draft(&account.id, format!("Restore {token}"), "Body", None))
        .unwrap();
    let thread = eventually(&engine, || thread_with(&engine, &token)).await;
    tokio::time::sleep(Duration::from_secs(4)).await;

    let relocation = engine
        .move_thread(
            thread.mailbox_id,
            thread.thread_id,
            Destination::Trash,
            Duration::ZERO,
        )
        .unwrap();
    let trash = relocation
        .target_mailbox_id
        .expect("bob has a Trash folder");
    wait_on_server("Trash", &token, true).await;
    engine.open_mailbox(trash).unwrap();
    tokio::time::sleep(Duration::from_secs(4)).await;

    engine
        .move_thread(trash, thread.thread_id, Destination::Inbox, Duration::ZERO)
        .unwrap();
    wait_on_server("INBOX", &token, true).await;
    wait_on_server("Trash", &token, false).await;

    let junk = engine
        .move_thread(
            thread.mailbox_id,
            thread.thread_id,
            Destination::Junk,
            Duration::ZERO,
        )
        .unwrap()
        .target_mailbox_id
        .expect("bob has a Junk folder");
    wait_on_server("Junk", &token, true).await;
    engine.open_mailbox(junk).unwrap();
    tokio::time::sleep(Duration::from_secs(4)).await;
    engine
        .move_thread(junk, thread.thread_id, Destination::Inbox, Duration::ZERO)
        .unwrap();
    wait_on_server("INBOX", &token, true).await;
    wait_on_server("Junk", &token, false).await;
}

#[tokio::test(flavor = "multi_thread")]
#[ignore = "requires tools/mail-server/mail-server.sh and the test-ca feature"]
async fn a_thread_waiting_to_be_trashed_stays_out_of_the_inbox_when_it_syncs() {
    ensure_mailboxes().await;
    let directory =
        std::env::temp_dir().join(format!("openmailbox-greenmail-{}", uuid::Uuid::new_v4()));
    let engine = Engine::open(&directory, tokio::runtime::Handle::current()).unwrap();
    engine.set_event_sink(Arc::new(|_| {}));
    engine.on_foreground();
    let account = engine
        .add_account(
            AccountConfig {
                email: "bob@example.com".into(),
                display_name: "Bob".into(),
                username: "bob@example.com".into(),
                smtp_username: None,
                imap: endpoint(3993),
                smtp: endpoint(3465),
            },
            "secret".into(),
            None,
        )
        .await
        .unwrap();
    let token = uuid::Uuid::new_v4().simple().to_string();
    engine
        .send(draft(&account.id, format!("Hold {token}"), "Body", None))
        .unwrap();
    let thread = eventually(&engine, || thread_with(&engine, &token)).await;
    tokio::time::sleep(Duration::from_secs(4)).await;

    engine
        .move_thread(
            thread.mailbox_id,
            thread.thread_id,
            Destination::Trash,
            Duration::from_secs(60),
        )
        .unwrap();
    assert!(thread_with(&engine, &token).is_none());
    engine.sync_now(None);
    tokio::time::sleep(Duration::from_secs(5)).await;

    assert!(
        thread_with(&engine, &token).is_none(),
        "the held thread came back into the inbox"
    );
}

#[tokio::test(flavor = "multi_thread")]
#[ignore = "requires tools/mail-server/mail-server.sh and the test-ca feature"]
async fn sends_an_attachment_that_arrives_intact() {
    ensure_mailboxes().await;
    let directory =
        std::env::temp_dir().join(format!("openmailbox-greenmail-{}", uuid::Uuid::new_v4()));
    let engine = Engine::open(&directory, tokio::runtime::Handle::current()).unwrap();
    engine.set_event_sink(Arc::new(|_| {}));
    engine.on_foreground();
    let account = engine
        .add_account(
            AccountConfig {
                email: "bob@example.com".into(),
                display_name: "Bob".into(),
                username: "bob@example.com".into(),
                smtp_username: None,
                imap: endpoint(3993),
                smtp: endpoint(3465),
            },
            "secret".into(),
            None,
        )
        .await
        .unwrap();
    let file = directory.join("relevé.pdf");
    let content: Vec<u8> = (0..300_000u32).map(|index| (index % 251) as u8).collect();
    std::fs::write(&file, &content).unwrap();
    let token = uuid::Uuid::new_v4().simple().to_string();
    let mut message = draft(
        &account.id,
        format!("Attachment {token}"),
        "Ci-joint.",
        None,
    );
    message.attachments = vec![OutgoingAttachment {
        path: file.to_string_lossy().into_owned(),
        filename: "relevé.pdf".into(),
        mime_type: "application/pdf".into(),
        content_id: None,
        is_inline: false,
    }];
    engine.send(message).unwrap();

    let thread = eventually(&engine, || thread_with(&engine, &token)).await;
    assert!(thread.has_attachment);
    let body = engine.body(thread.latest.id).await.unwrap();
    assert_eq!(body.attachments.len(), 1);
    assert_eq!(body.attachments[0].filename, "relevé.pdf");
    assert_eq!(body.attachments[0].size, content.len() as u64);
    let saved = engine
        .save_attachment(
            thread.latest.id,
            body.attachments[0].index,
            directory.join("saved"),
        )
        .await
        .unwrap();
    assert_eq!(std::fs::read(saved).unwrap(), content);
}

#[tokio::test(flavor = "multi_thread")]
#[ignore = "requires tools/mail-server/mail-server.sh and the test-ca feature"]
async fn saves_the_raw_source_of_a_message() {
    ensure_mailboxes().await;
    let directory =
        std::env::temp_dir().join(format!("openmailbox-greenmail-{}", uuid::Uuid::new_v4()));
    let engine = Engine::open(&directory, tokio::runtime::Handle::current()).unwrap();
    engine.set_event_sink(Arc::new(|_| {}));
    engine.on_foreground();
    let account = engine
        .add_account(
            AccountConfig {
                email: "bob@example.com".into(),
                display_name: "Bob".into(),
                username: "bob@example.com".into(),
                smtp_username: None,
                imap: endpoint(3993),
                smtp: endpoint(3465),
            },
            "secret".into(),
            None,
        )
        .await
        .unwrap();
    let token = uuid::Uuid::new_v4().simple().to_string();
    engine
        .send(draft(
            &account.id,
            format!("Source {token}"),
            "Bonjour.",
            None,
        ))
        .unwrap();

    let thread = eventually(&engine, || thread_with(&engine, &token)).await;
    let saved = engine
        .save_source(thread.latest.id, directory.join("saved"))
        .await
        .unwrap();
    assert!(saved.ends_with(&format!("/Source {token}.txt")));
    let source = std::fs::read_to_string(saved).unwrap();
    assert!(source.contains(&format!("Subject: Source {token}\r\n")));
    assert!(source.contains("Bonjour."));
}

#[tokio::test(flavor = "multi_thread")]
#[ignore = "requires tools/mail-server/mail-server.sh and the test-ca feature"]
async fn unsubscribes_from_a_list_by_mail() {
    ensure_mailboxes().await;
    let token = uuid::Uuid::new_v4().simple().to_string();
    let newsletter = format!(
        "From: news@lists.example\r\nTo: bob@example.com\r\nSubject: Newsletter {token}\r\n\
         Message-ID: <{token}@lists.example>\r\n\
         List-Unsubscribe: <mailto:bob@example.com?subject=Leave%20{token}>\r\n\
         Content-Type: text/plain\r\n\r\nNews of the week.\r\n"
    );
    let mut connection = proto_imap::connect(
        &endpoint(3993),
        "bob@example.com",
        &mail_model::Credential::Password("secret".into()),
    )
    .await
    .unwrap();
    connection
        .append("INBOX", newsletter.as_bytes())
        .await
        .unwrap();

    let directory =
        std::env::temp_dir().join(format!("openmailbox-greenmail-{}", uuid::Uuid::new_v4()));
    let engine = Engine::open(&directory, tokio::runtime::Handle::current()).unwrap();
    engine.set_event_sink(Arc::new(|_| {}));
    engine.on_foreground();
    engine
        .add_account(
            AccountConfig {
                email: "bob@example.com".into(),
                display_name: "Bob".into(),
                username: "bob@example.com".into(),
                smtp_username: None,
                imap: endpoint(3993),
                smtp: endpoint(3465),
            },
            "secret".into(),
            None,
        )
        .await
        .unwrap();
    let thread = eventually(&engine, || {
        thread_with(&engine, &format!("Newsletter {token}"))
    })
    .await;
    let body = engine.body(thread.latest.id).await.unwrap();
    assert!(body.unsubscribe.is_some());

    assert_eq!(
        engine.unsubscribe(thread.latest.id).unwrap(),
        mail_model::UnsubscribeOutcome::Done
    );
    wait_on_server("INBOX", &format!("Leave {token}"), true).await;
}

#[tokio::test(flavor = "multi_thread")]
#[ignore = "requires tools/mail-server/mail-server.sh and the test-ca feature"]
async fn background_idle_announces_new_mail() {
    ensure_mailboxes().await;
    let directory =
        std::env::temp_dir().join(format!("openmailbox-greenmail-{}", uuid::Uuid::new_v4()));
    let engine = Engine::open(&directory, tokio::runtime::Handle::current()).unwrap();
    let (sender, mut receiver) = tokio::sync::mpsc::unbounded_channel();
    engine.set_event_sink(Arc::new(move |event| {
        let _ = sender.send(event);
    }));
    engine.on_foreground();
    let account = engine
        .add_account(
            AccountConfig {
                email: "bob@example.com".into(),
                display_name: "Bob".into(),
                username: "bob@example.com".into(),
                smtp_username: None,
                imap: endpoint(3993),
                smtp: endpoint(3465),
            },
            "secret".into(),
            None,
        )
        .await
        .unwrap();
    tokio::time::sleep(Duration::from_secs(3)).await;
    engine.set_background_watch(true);
    engine.on_background();
    engine
        .check_new_mail(Duration::from_secs(20))
        .await
        .unwrap();
    tokio::time::sleep(Duration::from_secs(2)).await;

    let token = uuid::Uuid::new_v4().simple().to_string();
    let raw = format!(
        "From: alice@example.com\r\nTo: bob@example.com\r\nSubject: Pushed {token}\r\n\
         Message-ID: <{token}@example.com>\r\nContent-Type: text/plain\r\n\r\nHello Bob.\r\n"
    );
    proto_smtp::send(
        &endpoint(3465),
        "alice@example.com",
        &mail_model::Credential::Password("secret".into()),
        "alice@example.com",
        &["bob@example.com".into()],
        raw.as_bytes(),
    )
    .await
    .unwrap();

    tokio::time::timeout(Duration::from_secs(20), async {
        while let Some(event) = receiver.recv().await {
            if event
                == (mail_model::CoreEvent::NewMail {
                    account_id: account.id.clone(),
                })
            {
                return;
            }
        }
    })
    .await
    .expect("no NewMail announced");

    let pushed = |found: Vec<mail_model::NewMessage>| {
        found
            .into_iter()
            .filter(|message| {
                message
                    .email
                    .subject
                    .as_deref()
                    .is_some_and(|subject| subject.contains(&token))
            })
            .count()
    };
    assert_eq!(
        pushed(
            engine
                .check_new_mail(Duration::from_secs(20))
                .await
                .unwrap()
        ),
        1
    );
    assert_eq!(
        pushed(
            engine
                .check_new_mail(Duration::from_secs(20))
                .await
                .unwrap()
        ),
        0
    );
}

#[tokio::test(flavor = "multi_thread")]
#[ignore = "requires tools/mail-server/mail-server.sh and the test-ca feature"]
async fn a_refreshed_idle_watch_still_announces_new_mail() {
    ensure_mailboxes().await;
    let directory =
        std::env::temp_dir().join(format!("openmailbox-greenmail-{}", uuid::Uuid::new_v4()));
    let engine = Engine::open(&directory, tokio::runtime::Handle::current()).unwrap();
    let (sender, mut receiver) = tokio::sync::mpsc::unbounded_channel();
    engine.set_event_sink(Arc::new(move |event| {
        let _ = sender.send(event);
    }));
    engine.on_foreground();
    let account = engine
        .add_account(
            AccountConfig {
                email: "bob@example.com".into(),
                display_name: "Bob".into(),
                username: "bob@example.com".into(),
                smtp_username: None,
                imap: endpoint(3993),
                smtp: endpoint(3465),
            },
            "secret".into(),
            None,
        )
        .await
        .unwrap();
    tokio::time::sleep(Duration::from_secs(3)).await;
    engine.set_background_watch(true);
    engine.on_background();
    engine
        .check_new_mail(Duration::from_secs(20))
        .await
        .unwrap();
    tokio::time::sleep(Duration::from_secs(2)).await;
    engine
        .check_new_mail(Duration::from_secs(20))
        .await
        .unwrap();
    tokio::time::sleep(Duration::from_secs(1)).await;

    let token = uuid::Uuid::new_v4().simple().to_string();
    let raw = format!(
        "From: alice@example.com\r\nTo: bob@example.com\r\nSubject: Refreshed {token}\r\n\
         Message-ID: <{token}@example.com>\r\nContent-Type: text/plain\r\n\r\nHello Bob.\r\n"
    );
    proto_smtp::send(
        &endpoint(3465),
        "alice@example.com",
        &mail_model::Credential::Password("secret".into()),
        "alice@example.com",
        &["bob@example.com".into()],
        raw.as_bytes(),
    )
    .await
    .unwrap();

    tokio::time::timeout(Duration::from_secs(20), async {
        while let Some(event) = receiver.recv().await {
            if event
                == (mail_model::CoreEvent::NewMail {
                    account_id: account.id.clone(),
                })
            {
                return;
            }
        }
    })
    .await
    .expect("no NewMail announced");

    let pushed = |found: Vec<mail_model::NewMessage>| {
        found
            .into_iter()
            .filter(|message| {
                message
                    .email
                    .subject
                    .as_deref()
                    .is_some_and(|subject| subject.contains(&token))
            })
            .count()
    };
    assert_eq!(
        pushed(
            engine
                .check_new_mail(Duration::from_secs(20))
                .await
                .unwrap()
        ),
        1
    );
    assert_eq!(
        pushed(
            engine
                .check_new_mail(Duration::from_secs(20))
                .await
                .unwrap()
        ),
        0
    );
}

#[tokio::test(flavor = "multi_thread")]
#[ignore = "requires tools/mail-server/mail-server.sh and the test-ca feature"]
async fn background_idle_announces_mail_once_the_sync_connection_went_stale() {
    ensure_mailboxes().await;
    let directory =
        std::env::temp_dir().join(format!("openmailbox-greenmail-{}", uuid::Uuid::new_v4()));
    let engine = Engine::open(&directory, tokio::runtime::Handle::current()).unwrap();
    let (sender, mut receiver) = tokio::sync::mpsc::unbounded_channel();
    engine.set_event_sink(Arc::new(move |event| {
        let _ = sender.send(event);
    }));
    engine.on_foreground();
    let account = engine
        .add_account(
            AccountConfig {
                email: "bob@example.com".into(),
                display_name: "Bob".into(),
                username: "bob@example.com".into(),
                smtp_username: None,
                imap: endpoint(3993),
                smtp: endpoint(3465),
            },
            "secret".into(),
            None,
        )
        .await
        .unwrap();
    tokio::time::sleep(Duration::from_secs(3)).await;
    engine.set_background_watch(true);
    engine.on_background();
    engine
        .check_new_mail(Duration::from_secs(20))
        .await
        .unwrap();
    tokio::time::sleep(Duration::from_secs(60)).await;
    while receiver.try_recv().is_ok() {}

    let token = uuid::Uuid::new_v4().simple().to_string();
    let raw = format!(
        "From: alice@example.com\r\nTo: bob@example.com\r\nSubject: Stale {token}\r\n\
         Message-ID: <{token}@example.com>\r\nContent-Type: text/plain\r\n\r\nHello Bob.\r\n"
    );
    proto_smtp::send(
        &endpoint(3465),
        "alice@example.com",
        &mail_model::Credential::Password("secret".into()),
        "alice@example.com",
        &["bob@example.com".into()],
        raw.as_bytes(),
    )
    .await
    .unwrap();

    tokio::time::timeout(Duration::from_secs(30), async {
        while let Some(event) = receiver.recv().await {
            if event
                == (mail_model::CoreEvent::NewMail {
                    account_id: account.id.clone(),
                })
            {
                return;
            }
        }
    })
    .await
    .expect("no NewMail once the sync connection went stale");
}

#[tokio::test(flavor = "multi_thread")]
#[ignore = "requires tools/mail-server/mail-server.sh and the test-ca feature"]
async fn connecting_the_watch_in_the_foreground_adds_no_sync() {
    ensure_mailboxes().await;
    let directory =
        std::env::temp_dir().join(format!("openmailbox-greenmail-{}", uuid::Uuid::new_v4()));
    let engine = Engine::open(&directory, tokio::runtime::Handle::current()).unwrap();
    let forced_syncs = Arc::new(std::sync::atomic::AtomicUsize::new(0));
    let counter = forced_syncs.clone();
    engine.set_event_sink(Arc::new(move |event| {
        if event == mail_model::CoreEvent::AccountsChanged {
            counter.fetch_add(1, std::sync::atomic::Ordering::SeqCst);
        }
    }));
    engine.on_foreground();
    engine
        .add_account(
            AccountConfig {
                email: "bob@example.com".into(),
                display_name: "Bob".into(),
                username: "bob@example.com".into(),
                smtp_username: None,
                imap: endpoint(3993),
                smtp: endpoint(3465),
            },
            "secret".into(),
            None,
        )
        .await
        .unwrap();
    tokio::time::sleep(Duration::from_secs(4)).await;
    engine.on_background();
    forced_syncs.store(0, std::sync::atomic::Ordering::SeqCst);
    engine.on_foreground();
    tokio::time::sleep(Duration::from_secs(6)).await;

    assert_eq!(forced_syncs.load(std::sync::atomic::Ordering::SeqCst), 0);
}

#[tokio::test(flavor = "multi_thread")]
#[ignore = "requires tools/mail-server/mail-server.sh and the test-ca feature"]
async fn mail_that_arrived_before_the_watch_connected_is_announced() {
    ensure_mailboxes().await;
    let directory =
        std::env::temp_dir().join(format!("openmailbox-greenmail-{}", uuid::Uuid::new_v4()));
    let engine = Engine::open(&directory, tokio::runtime::Handle::current()).unwrap();
    let (sender, mut receiver) = tokio::sync::mpsc::unbounded_channel();
    engine.set_event_sink(Arc::new(move |event| {
        let _ = sender.send(event);
    }));
    engine.on_foreground();
    let account = engine
        .add_account(
            AccountConfig {
                email: "bob@example.com".into(),
                display_name: "Bob".into(),
                username: "bob@example.com".into(),
                smtp_username: None,
                imap: endpoint(3993),
                smtp: endpoint(3465),
            },
            "secret".into(),
            None,
        )
        .await
        .unwrap();
    tokio::time::sleep(Duration::from_secs(3)).await;
    engine.on_background();

    let token = uuid::Uuid::new_v4().simple().to_string();
    let raw = format!(
        "From: alice@example.com\r\nTo: bob@example.com\r\nSubject: Waiting {token}\r\n\
         Message-ID: <{token}@example.com>\r\nContent-Type: text/plain\r\n\r\nHello Bob.\r\n"
    );
    proto_smtp::send(
        &endpoint(3465),
        "alice@example.com",
        &mail_model::Credential::Password("secret".into()),
        "alice@example.com",
        &["bob@example.com".into()],
        raw.as_bytes(),
    )
    .await
    .unwrap();
    wait_on_server("INBOX", &token, true).await;
    while receiver.try_recv().is_ok() {}

    engine.set_background_watch(true);

    tokio::time::timeout(Duration::from_secs(20), async {
        while let Some(event) = receiver.recv().await {
            if event
                == (mail_model::CoreEvent::NewMail {
                    account_id: account.id.clone(),
                })
            {
                return;
            }
        }
    })
    .await
    .expect("mail waiting on the server was not announced");
}

#[tokio::test(flavor = "multi_thread")]
#[ignore = "requires tools/mail-server/mail-server.sh and the test-ca feature"]
async fn background_check_reports_new_mail() {
    ensure_mailboxes().await;
    let directory =
        std::env::temp_dir().join(format!("openmailbox-greenmail-{}", uuid::Uuid::new_v4()));
    let engine = Engine::open(&directory, tokio::runtime::Handle::current()).unwrap();
    engine.set_event_sink(Arc::new(|_| {}));
    engine.on_foreground();
    let added_at = mail_model::now_millis();
    engine
        .add_account(
            AccountConfig {
                email: "bob@example.com".into(),
                display_name: "Bob".into(),
                username: "bob@example.com".into(),
                smtp_username: None,
                imap: endpoint(3993),
                smtp: endpoint(3465),
            },
            "secret".into(),
            None,
        )
        .await
        .unwrap();
    tokio::time::sleep(Duration::from_secs(3)).await;
    engine.on_background();
    let earlier = engine
        .check_new_mail(Duration::from_secs(20))
        .await
        .unwrap();
    assert!(
        earlier
            .iter()
            .all(|message| message.email.received_at >= added_at - 1_000),
        "mail from before the account was added was notified"
    );

    let token = uuid::Uuid::new_v4().simple().to_string();
    let raw = format!(
        "From: alice@example.com\r\nTo: bob@example.com\r\nSubject: Background {token}\r\n\
         Message-ID: <{token}@example.com>\r\nContent-Type: text/plain\r\n\r\nHello Bob.\r\n"
    );
    proto_smtp::send(
        &endpoint(3465),
        "alice@example.com",
        &mail_model::Credential::Password("secret".into()),
        "alice@example.com",
        &["bob@example.com".into()],
        raw.as_bytes(),
    )
    .await
    .unwrap();
    wait_on_server("INBOX", &token, true).await;

    let with_token = |found: Vec<mail_model::NewMessage>| -> Vec<mail_model::NewMessage> {
        found
            .into_iter()
            .filter(|message| {
                message
                    .email
                    .subject
                    .as_deref()
                    .is_some_and(|subject| subject.contains(&token))
            })
            .collect()
    };
    let found = with_token(
        engine
            .check_new_mail(Duration::from_secs(20))
            .await
            .unwrap(),
    );
    assert_eq!(found.len(), 1);
    assert!(!found[0].email.is_seen);
    assert!(
        with_token(
            engine
                .check_new_mail(Duration::from_secs(20))
                .await
                .unwrap()
        )
        .is_empty()
    );

    let mut connection = proto_imap::connect(
        &endpoint(3993),
        "bob@example.com",
        &mail_model::Credential::Password("secret".into()),
    )
    .await
    .unwrap();
    connection.select("INBOX").await.unwrap();
    let message_id = format!("{token}@example.com");
    let uids = connection
        .search_message_ids(&[message_id.as_str()])
        .await
        .unwrap();
    let flags = connection
        .fetch_flags(&uids[0].to_string(), None)
        .await
        .unwrap();
    assert!(!flags[0].flags.seen);
}

#[tokio::test(flavor = "multi_thread")]
#[ignore = "requires tools/mail-server/mail-server.sh and the test-ca feature"]
async fn classifies_mail_from_the_headers_the_server_sends() {
    let token = uuid::Uuid::new_v4().simple().to_string();
    let cases = [
        (
            "Boutique <contact@shop.example>",
            "Nouvelle collection",
            "X-Mailin-Campaign: 42\r\n",
            Category::Promotions,
        ),
        (
            "Code <gitlab@code.example>",
            "Pipeline passed",
            "X-Auto-Response-Suppress: All\r\n",
            Category::Updates,
        ),
        (
            "Weekly <editor@weekly.example>",
            "Issue 12",
            "List-Unsubscribe: <https://weekly.example/u>\r\nList-Unsubscribe-Post: List-Unsubscribe=One-Click\r\n",
            Category::Updates,
        ),
        (
            "Cloud <billing@cloud.example>",
            "Invoice 2026-118",
            "",
            Category::Transactions,
        ),
        (
            "Accounts <noreply@accounts.example>",
            "Your login code",
            "Auto-Submitted: auto-generated\r\n",
            Category::Primary,
        ),
    ];
    let mut connection = proto_imap::connect(
        &endpoint(3993),
        "bob@example.com",
        &mail_model::Credential::Password("secret".into()),
    )
    .await
    .unwrap();
    for (index, (from, subject, headers, _)) in cases.iter().enumerate() {
        let raw = format!(
            "From: {from}\r\nTo: bob@example.com\r\nSubject: {subject} {token}\r\nMessage-ID: <{index}.{token}@test.example>\r\n\
             {headers}MIME-Version: 1.0\r\nContent-Type: text/plain; charset=utf-8\r\n\r\nBonjour\r\n"
        );
        connection.append("INBOX", raw.as_bytes()).await.unwrap();
    }

    let directory =
        std::env::temp_dir().join(format!("openmailbox-greenmail-{}", uuid::Uuid::new_v4()));
    let engine = Engine::open(&directory, tokio::runtime::Handle::current()).unwrap();
    engine.set_event_sink(Arc::new(|_| {}));
    engine.on_foreground();
    engine
        .add_account(
            AccountConfig {
                email: "bob@example.com".into(),
                display_name: "Bob".into(),
                username: "bob@example.com".into(),
                smtp_username: None,
                imap: endpoint(3993),
                smtp: endpoint(3465),
            },
            "secret".into(),
            None,
        )
        .await
        .unwrap();
    for (_, subject, _, category) in &cases {
        let thread = eventually(&engine, || {
            thread_with(&engine, &format!("{subject} {token}"))
        })
        .await;
        assert_eq!(thread.category, *category, "{subject}");
    }

    connection.select("INBOX").await.unwrap();
    let uids = connection.search_since(0).await.unwrap();
    let appended: Vec<u32> = connection
        .fetch_summaries(&uids)
        .await
        .unwrap()
        .iter()
        .filter(|summary| {
            mail_mime::parse_summary(&summary.header, &summary.text)
                .subject
                .is_some_and(|subject| subject.contains(&token))
        })
        .map(|summary| summary.uid)
        .collect();
    connection.delete_messages(&appended).await.unwrap();
}

#[tokio::test(flavor = "multi_thread")]
#[ignore = "requires tools/mail-server/mail-server.sh and the test-ca feature"]
async fn sends_with_its_own_outgoing_credentials() {
    ensure_mailboxes().await;
    let directory =
        std::env::temp_dir().join(format!("openmailbox-greenmail-{}", uuid::Uuid::new_v4()));
    let engine = Engine::open(&directory, tokio::runtime::Handle::current()).unwrap();
    engine.set_event_sink(Arc::new(|_| {}));
    engine.on_foreground();
    let config = |smtp_username: &str| AccountConfig {
        email: "alice@example.com".into(),
        display_name: "Alice".into(),
        username: "alice@example.com".into(),
        smtp_username: Some(smtp_username.into()),
        imap: endpoint(3993),
        smtp: endpoint(3465),
    };

    for (smtp_username, smtp_secret) in [
        ("bob@example.com", "wrong"),
        ("nobody@example.com", "secret"),
    ] {
        assert!(matches!(
            engine
                .add_account(
                    config(smtp_username),
                    "secret".into(),
                    Some(smtp_secret.into())
                )
                .await,
            Err(mail_model::Error::Auth)
        ));
    }

    let account = engine
        .add_account(
            config("bob@example.com"),
            "secret".into(),
            Some("secret".into()),
        )
        .await
        .unwrap();
    assert_eq!(account.smtp_username.as_deref(), Some("bob@example.com"));
    let token = uuid::Uuid::new_v4().simple().to_string();
    engine
        .send(draft(
            &account.id,
            format!("Relayed {token}"),
            "Via bob",
            None,
        ))
        .unwrap();
    wait_on_server("INBOX", &token, true).await;

    let servers = || ServerConfig {
        imap: endpoint(3993),
        smtp: endpoint(3465),
        username: "alice@example.com".into(),
        smtp_username: Some("bob@example.com".into()),
    };
    assert!(matches!(
        engine
            .update_servers(&account.id, servers(), None, Some("wrong".into()))
            .await,
        Err(mail_model::Error::Auth)
    ));
    engine.unlock_smtp(&account.id, "wrong".into());
    let held = uuid::Uuid::new_v4().simple().to_string();
    engine
        .send(draft(
            &account.id,
            format!("Held {held}"),
            "Waits for bob",
            None,
        ))
        .unwrap();
    tokio::time::sleep(Duration::from_secs(3)).await;
    assert!(
        !server_subjects()
            .await
            .iter()
            .any(|subject| subject.contains(&held))
    );
    engine
        .update_servers(&account.id, servers(), None, Some("secret".into()))
        .await
        .unwrap();
    wait_on_server("INBOX", &held, true).await;
}

#[tokio::test(flavor = "multi_thread")]
#[ignore = "requires tools/mail-server/mail-server.sh and the test-ca feature"]
async fn updates_the_servers_of_an_account_only_once_they_sign_in() {
    ensure_mailboxes().await;
    let directory =
        std::env::temp_dir().join(format!("openmailbox-greenmail-{}", uuid::Uuid::new_v4()));
    std::fs::create_dir_all(&directory).unwrap();
    let account = mail_model::Account {
        id: uuid::Uuid::new_v4().to_string(),
        email: "alice@example.com".into(),
        display_name: "Alice".into(),
        username: "nobody@example.com".into(),
        smtp_username: None,
        imap: endpoint(3993),
        smtp: endpoint(3465),
        color: 0,
        created_at: 0,
        authentication: mail_model::Authentication::Password,
        oauth_server: None,
        sync_window_days: mail_model::DEFAULT_SYNC_WINDOW_DAYS,
    };
    mail_store::Store::open(&directory.join("mail.db"))
        .unwrap()
        .insert_account(&account)
        .unwrap();
    let engine = Engine::open(&directory, tokio::runtime::Handle::current()).unwrap();
    engine.set_event_sink(Arc::new(|_| {}));
    engine.on_foreground();
    engine.unlock_account(&account.id, "secret".into());
    let servers = |imap_port: u16, smtp_username: Option<&str>| ServerConfig {
        imap: endpoint(imap_port),
        smtp: endpoint(3465),
        username: "alice@example.com".into(),
        smtp_username: smtp_username.map(Into::into),
    };
    let stored = |engine: &Engine| {
        engine
            .list_accounts()
            .unwrap()
            .into_iter()
            .find(|candidate| candidate.id == account.id)
            .unwrap()
    };

    assert!(
        engine
            .update_servers(&account.id, servers(1, None), None, None)
            .await
            .is_err()
    );
    assert!(matches!(
        engine
            .update_servers(&account.id, servers(3993, None), Some("wrong".into()), None)
            .await,
        Err(mail_model::Error::Auth)
    ));
    assert!(matches!(
        engine
            .update_servers(
                &account.id,
                servers(3993, Some("bob@example.com")),
                None,
                Some("wrong".into())
            )
            .await,
        Err(mail_model::Error::Auth)
    ));
    assert_eq!(stored(&engine).username, "nobody@example.com");
    assert_eq!(stored(&engine).smtp_username, None);

    engine
        .update_servers(
            &account.id,
            servers(3993, Some("bob@example.com")),
            None,
            Some("secret".into()),
        )
        .await
        .unwrap();
    assert_eq!(stored(&engine).username, "alice@example.com");
    assert_eq!(
        stored(&engine).smtp_username.as_deref(),
        Some("bob@example.com")
    );

    let token = uuid::Uuid::new_v4().simple().to_string();
    engine
        .send(draft(
            &account.id,
            format!("Moved {token}"),
            "Sent after new server settings",
            None,
        ))
        .unwrap();
    wait_on_server("INBOX", &token, true).await;

    engine
        .update_servers(&account.id, servers(3993, None), None, Some("wrong".into()))
        .await
        .unwrap();
    assert_eq!(stored(&engine).smtp_username, None);
    let shared = uuid::Uuid::new_v4().simple().to_string();
    engine
        .send(draft(
            &account.id,
            format!("Shared {shared}"),
            "Sent with the incoming sign-in",
            None,
        ))
        .unwrap();
    wait_on_server("INBOX", &shared, true).await;
    std::fs::remove_dir_all(directory).ok();
}

async fn server_drafts_with(token: &str) -> Vec<(String, bool)> {
    let mut connection = proto_imap::connect(
        &endpoint(3993),
        "bob@example.com",
        &mail_model::Credential::Password("secret".into()),
    )
    .await
    .unwrap();
    connection.select("Drafts").await.unwrap();
    let uids = connection.search_since(0).await.unwrap();
    if uids.is_empty() {
        return Vec::new();
    }
    connection
        .fetch_summaries(&uids)
        .await
        .unwrap_or_default()
        .iter()
        .filter(|summary| !summary.flags.deleted)
        .filter_map(|summary| {
            let subject = mail_mime::parse_summary(&summary.header, &summary.text).subject?;
            subject
                .contains(token)
                .then_some((subject, summary.flags.draft))
        })
        .collect()
}

#[tokio::test(flavor = "multi_thread")]
#[ignore = "requires tools/mail-server/mail-server.sh and the test-ca feature"]
async fn saves_a_draft_and_replaces_it_when_saved_again() {
    ensure_mailboxes().await;
    let directory =
        std::env::temp_dir().join(format!("openmailbox-greenmail-{}", uuid::Uuid::new_v4()));
    let engine = Engine::open(&directory, tokio::runtime::Handle::current()).unwrap();
    engine.set_event_sink(Arc::new(|_| {}));
    engine.on_foreground();
    let account = engine
        .add_account(
            AccountConfig {
                email: "bob@example.com".into(),
                display_name: "Bob".into(),
                username: "bob@example.com".into(),
                smtp_username: None,
                imap: endpoint(3993),
                smtp: endpoint(3465),
            },
            "secret".into(),
            None,
        )
        .await
        .unwrap();
    let drafts = eventually(&engine, || {
        engine
            .list_mailboxes(Some(&account.id))
            .unwrap()
            .into_iter()
            .find(|mailbox| mailbox.role == Some(MailboxRole::Drafts))
    })
    .await;
    let token = uuid::Uuid::new_v4().simple().to_string();
    let mut first = draft(&account.id, format!("Draft {token}"), "First", None);
    first.to.clear();
    engine.save_draft(first).unwrap();
    wait_on_server("Drafts", &token, true).await;
    assert_eq!(
        server_drafts_with(&token).await,
        [(format!("Draft {token}"), true)]
    );

    engine.open_mailbox(drafts.id).unwrap();
    let saved = eventually(&engine, || {
        engine
            .list_threads(
                ThreadScope::Mailbox(drafts.id),
                &ThreadFilter::default(),
                None,
                None,
                100,
            )
            .unwrap()
            .threads
            .into_iter()
            .find(|thread| {
                thread
                    .latest
                    .subject
                    .as_deref()
                    .is_some_and(|subject| subject.contains(&token))
            })
    })
    .await;
    let mut second = draft(&account.id, format!("Draft {token} again"), "Second", None);
    second.draft_email_id = Some(saved.latest.id);
    engine.save_draft(second).unwrap();
    let started = Instant::now();
    while server_drafts_with(&token).await != [(format!("Draft {token} again"), true)] {
        assert!(
            started.elapsed() < Duration::from_secs(20),
            "the draft was not replaced on the server"
        );
        tokio::time::sleep(Duration::from_millis(300)).await;
    }
    let mut connection = proto_imap::connect(
        &endpoint(3993),
        "bob@example.com",
        &mail_model::Credential::Password("secret".into()),
    )
    .await
    .unwrap();
    connection.select("Drafts").await.unwrap();
    let uids = connection.search_since(0).await.unwrap();
    connection.delete_messages(&uids).await.unwrap();
}

struct Severable {
    port: u16,
    sever: tokio::sync::watch::Sender<u64>,
    refusing: Arc<std::sync::atomic::AtomicBool>,
}

impl Severable {
    async fn start(target: u16) -> Severable {
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let port = listener.local_addr().unwrap().port();
        let (sever, _) = tokio::sync::watch::channel(0u64);
        let watcher = sever.clone();
        let refusing = Arc::new(std::sync::atomic::AtomicBool::new(false));
        let refused = refusing.clone();
        tokio::spawn(async move {
            while let Ok((mut inbound, _)) = listener.accept().await {
                if refused.load(std::sync::atomic::Ordering::SeqCst) {
                    continue;
                }
                let mut severed = watcher.subscribe();
                tokio::spawn(async move {
                    let mut outbound = tokio::net::TcpStream::connect(("127.0.0.1", target))
                        .await
                        .unwrap();
                    tokio::select! {
                        _ = tokio::io::copy_bidirectional(&mut inbound, &mut outbound) => {}
                        _ = severed.changed() => {}
                    }
                });
            }
        });
        Severable {
            port,
            sever,
            refusing,
        }
    }

    fn refuse(&self, refusing: bool) {
        self.refusing
            .store(refusing, std::sync::atomic::Ordering::SeqCst);
        if refusing {
            self.cut();
        }
    }

    fn cut(&self) {
        self.sever.send_modify(|generation| *generation += 1);
    }
}

async fn flagged_on_server(token: &str) -> bool {
    let mut connection = proto_imap::connect(
        &endpoint(3993),
        "bob@example.com",
        &mail_model::Credential::Password("secret".into()),
    )
    .await
    .unwrap();
    connection.select("INBOX").await.unwrap();
    let uids = connection.search_since(0).await.unwrap();
    connection
        .fetch_summaries(&uids)
        .await
        .unwrap()
        .iter()
        .filter(|summary| {
            mail_mime::parse_summary(&summary.header, &summary.text)
                .subject
                .is_some_and(|subject| subject.contains(token))
        })
        .any(|summary| summary.flags.flagged)
}

#[tokio::test(flavor = "multi_thread")]
#[ignore = "requires tools/mail-server/mail-server.sh and the test-ca feature"]
async fn a_dropped_connection_does_not_fail_the_next_change() {
    ensure_mailboxes().await;
    let proxy = Severable::start(3993).await;
    let directory =
        std::env::temp_dir().join(format!("openmailbox-greenmail-{}", uuid::Uuid::new_v4()));
    let engine = Engine::open(&directory, tokio::runtime::Handle::current()).unwrap();
    let failures = Arc::new(std::sync::Mutex::new(Vec::new()));
    let recorded = failures.clone();
    engine.set_event_sink(Arc::new(move |event| {
        if let mail_model::CoreEvent::SyncState {
            status: mail_model::SyncStatus::Failed { message, .. },
            ..
        } = event
        {
            recorded.lock().unwrap().push(message);
        }
    }));
    engine.on_foreground();
    let account = engine
        .add_account(
            AccountConfig {
                email: "bob@example.com".into(),
                display_name: "Bob".into(),
                username: "bob@example.com".into(),
                smtp_username: None,
                imap: ServerEndpoint {
                    host: "localhost".into(),
                    port: proxy.port,
                    security: Security::Tls,
                },
                smtp: endpoint(3465),
            },
            "secret".into(),
            None,
        )
        .await
        .unwrap();
    let token = uuid::Uuid::new_v4().simple().to_string();
    engine
        .send(draft(
            &account.id,
            format!("Dropped {token}"),
            "Corps",
            None,
        ))
        .unwrap();
    let thread = eventually(&engine, || thread_with(&engine, &token)).await;
    tokio::time::sleep(Duration::from_secs(2)).await;
    failures.lock().unwrap().clear();

    proxy.cut();
    engine
        .set_thread_keywords(
            thread.mailbox_id,
            thread.thread_id,
            &[Keyword::Flagged],
            &[],
        )
        .unwrap();

    let started = Instant::now();
    while !flagged_on_server(&token).await {
        assert!(
            started.elapsed() < Duration::from_secs(5),
            "the flag waited for a retry instead of reaching the server at once"
        );
        tokio::time::sleep(Duration::from_millis(200)).await;
    }
    assert!(
        failures.lock().unwrap().is_empty(),
        "a dropped connection showed as a failure: {:?}",
        failures.lock().unwrap()
    );
}

#[tokio::test(flavor = "multi_thread")]
#[ignore = "requires tools/mail-server/mail-server.sh and the test-ca feature"]
async fn a_change_that_goes_through_later_clears_the_failure() {
    ensure_mailboxes().await;
    let proxy = Severable::start(3993).await;
    let directory =
        std::env::temp_dir().join(format!("openmailbox-greenmail-{}", uuid::Uuid::new_v4()));
    let engine = Engine::open(&directory, tokio::runtime::Handle::current()).unwrap();
    let statuses = Arc::new(std::sync::Mutex::new(Vec::new()));
    let recorded = statuses.clone();
    engine.set_event_sink(Arc::new(move |event| {
        if let mail_model::CoreEvent::SyncState { status, .. } = event {
            recorded.lock().unwrap().push(status);
        }
    }));
    engine.on_foreground();
    let account = engine
        .add_account(
            AccountConfig {
                email: "bob@example.com".into(),
                display_name: "Bob".into(),
                username: "bob@example.com".into(),
                smtp_username: None,
                imap: ServerEndpoint {
                    host: "localhost".into(),
                    port: proxy.port,
                    security: Security::Tls,
                },
                smtp: endpoint(3465),
            },
            "secret".into(),
            None,
        )
        .await
        .unwrap();
    let token = uuid::Uuid::new_v4().simple().to_string();
    engine
        .send(draft(&account.id, format!("Later {token}"), "Corps", None))
        .unwrap();
    let thread = eventually(&engine, || thread_with(&engine, &token)).await;
    tokio::time::sleep(Duration::from_secs(2)).await;

    proxy.refuse(true);
    engine
        .set_thread_keywords(
            thread.mailbox_id,
            thread.thread_id,
            &[Keyword::Flagged],
            &[],
        )
        .unwrap();
    let started = Instant::now();
    while !statuses
        .lock()
        .unwrap()
        .iter()
        .any(|status| matches!(status, mail_model::SyncStatus::Failed { .. }))
    {
        assert!(
            started.elapsed() < Duration::from_secs(15),
            "the unreachable server never showed as a failure"
        );
        tokio::time::sleep(Duration::from_millis(200)).await;
    }
    proxy.refuse(false);

    let started = Instant::now();
    while !flagged_on_server(&token).await {
        assert!(
            started.elapsed() < Duration::from_secs(20),
            "the flag never reached the server"
        );
        tokio::time::sleep(Duration::from_millis(300)).await;
    }
    tokio::time::sleep(Duration::from_millis(500)).await;
    assert!(
        matches!(
            statuses.lock().unwrap().last(),
            Some(mail_model::SyncStatus::Idle { .. })
        ),
        "the failure stayed after the change went through: {:?}",
        statuses.lock().unwrap().last()
    );
}
