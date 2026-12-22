use super::*;

#[test]
fn a_version_one_database_keeps_its_search_index_after_migrating() {
    let directory =
        std::env::temp_dir().join(format!("mail-store-migration-{}", std::process::id()));
    std::fs::create_dir_all(&directory).unwrap();
    let path = directory.join("mail.db");
    let _ = std::fs::remove_file(&path);
    {
        let connection = Connection::open(&path).unwrap();
        connection.execute_batch(MIGRATIONS[0]).unwrap();
        connection.pragma_update(None, "user_version", 1).unwrap();
        connection
                .execute_batch(
                    r#"INSERT INTO account VALUES ('a', 'a@x.org', 'A', 'a', 'h', 993, 'tls', 'h', 465, 'tls', 0, 0);
                       INSERT INTO mailbox (id, account_id, remote_name, name, role) VALUES (1, 'a', 'INBOX', 'INBOX', 'inbox');
                       INSERT INTO thread (id, account_id, root) VALUES (1, 'a', 'r@x');
                       INSERT INTO email (id, account_id, thread_id, subject, from_json, to_json, cc_json, reply_to_json, received_at)
                         VALUES (7, 'a', 1, 'Facture de novembre', '[{"name":"Inès","email":"ines@x.org"}]', '[]', '[]', '[]', 1000);
                       INSERT INTO email_mailbox VALUES (1, 7, 3);
                       INSERT INTO email_fts (rowid, subject, participants, body) VALUES (7, 'Facture de novembre', 'Inès ines@x.org', NULL);"#,
                )
                .unwrap();
    }
    let store = Store::open(&path).unwrap();
    assert_eq!(
        store.account("a").unwrap().authentication,
        mail_model::Authentication::Password
    );
    assert_eq!(store.search("facture", 10, &[]).unwrap()[0].email.id, 7);
    assert_eq!(store.search("ines", 10, &[]).unwrap().len(), 1);
    store.remove_uids(1, &[3]).unwrap();
    assert!(store.search("facture", 10, &[]).unwrap().is_empty());
    std::fs::remove_dir_all(&directory).ok();
}

#[test]
fn migration_0021_cleans_up_false_positive_has_attachment_flags() {
    let directory =
        std::env::temp_dir().join(format!("mail-store-mig21-{}", std::process::id()));
    std::fs::create_dir_all(&directory).unwrap();
    let path = directory.join("mail.db");
    let _ = std::fs::remove_file(&path);
    {
        let connection = Connection::open(&path).unwrap();
        migrate_with(&connection, &MIGRATIONS[..20]).unwrap();
        connection
            .execute_batch(
                r#"INSERT INTO account (id, email, display_name, username, imap_host, imap_port, imap_security, smtp_host, smtp_port, smtp_security, color, created_at)
                     VALUES ('a', 'a@x.org', 'A', 'a', 'h', 993, 'tls', 'h', 465, 'tls', 0, 0);
                   INSERT INTO mailbox (id, account_id, remote_name, name, role) VALUES (1, 'a', 'INBOX', 'INBOX', 'inbox');
                   INSERT INTO thread (id, account_id, root) VALUES (1, 'a', 't1'), (2, 'a', 't2'), (3, 'a', 't3');
                   INSERT INTO email (id, account_id, thread_id, subject, from_json, to_json, cc_json, reply_to_json, received_at, has_attachment, body_state)
                     VALUES
                       (10, 'a', 1, 'False positive with empty body', '[]', '[]', '[]', '[]', 1000, 1, 2),
                       (11, 'a', 2, 'Real pdf with body', '[]', '[]', '[]', '[]', 2000, 1, 2),
                       (12, 'a', 3, 'Unopened false positive', '[]', '[]', '[]', '[]', 3000, 1, 0);
                   INSERT INTO email_body (email_id, html, text, attachments_json, has_remote_content)
                     VALUES
                       (10, '<p>hi</p>', 'hi', '[]', 0),
                       (11, '<p>pdf</p>', 'pdf', '[{"index":0,"filename":"a.pdf","mime_type":"application/pdf","size":123}]', 0);
                   INSERT INTO email_mailbox (mailbox_id, email_id, uid) VALUES (1, 10, 100), (1, 11, 101), (1, 12, 102);
                   INSERT INTO mailbox_thread (mailbox_id, thread_id, account_id, unified, latest_email_id, last_received_at, message_count, unread_count, is_flagged, has_attachment, category)
                     VALUES
                       (1, 1, 'a', 1, 10, 1000, 1, 0, 0, 1, 0),
                       (1, 2, 'a', 1, 11, 2000, 1, 0, 0, 1, 0),
                       (1, 3, 'a', 1, 12, 3000, 1, 0, 0, 1, 0);"#,
            )
            .unwrap();
    }
    let store = Store::open(&path).unwrap();
    let e10 = store.thread_emails(1, Some(1)).unwrap();
    let e11 = store.thread_emails(2, Some(1)).unwrap();
    let e12 = store.thread_emails(3, Some(1)).unwrap();
    assert!(!e10[0].has_attachment);
    assert!(e11[0].has_attachment);
    assert!(!e12[0].has_attachment);
    assert_eq!(store.unverified_attachment_uids(1).unwrap(), vec![102]);
    assert!(store.set_attachment_flags(1, &[(102, true)]).unwrap());
    assert!(store.unverified_attachment_uids(1).unwrap().is_empty());
    assert!(store.thread_emails(3, Some(1)).unwrap()[0].has_attachment);
    std::fs::remove_dir_all(&directory).ok();
}

#[test]
fn migration_0022_creates_perf_indexes_and_has_local_uids_works() {
    let (store, _dir) = crate::test_support::store();
    store
        .insert_account(&crate::test_support::account("alice"))
        .unwrap();
    store
        .replace_mailboxes(
            "alice",
            &[mail_model::RemoteMailbox {
                remote_name: "INBOX".into(),
                name: "INBOX".into(),
                depth: 0,
                role: Some(mail_model::MailboxRole::Inbox),
                selectable: true,
            }],
        )
        .unwrap();
    let inbox = store
        .mailbox_by_role("alice", mail_model::MailboxRole::Inbox)
        .unwrap()
        .unwrap()
        .id;
    assert!(!store.has_local_uids(inbox).unwrap());
    store
        .insert_messages(
            "alice",
            inbox,
            &[mail_model::FetchedMessage {
                uid: 42,
                flags: mail_model::Flags::default(),
                internal_date: Some(1_000),
                size: 10,
                headers: mail_model::ParsedHeaders {
                    message_id: Some("42@x.org".into()),
                    ..mail_model::ParsedHeaders::default()
                },
            }],
        )
        .unwrap();
    assert!(store.has_local_uids(inbox).unwrap());

    let conn = store.read();
    for expected_index in [
        "email_unverified_attachment",
        "email_unknown_signals",
        "email_unseen_by_account",
        "correspondent_by_rank",
    ] {
        let exists: bool = conn
            .query_row(
                "SELECT EXISTS(SELECT 1 FROM sqlite_master WHERE type = 'index' AND name = ?1)",
                [expected_index],
                |row| row.get(0),
            )
            .unwrap();
        assert!(exists, "missing expected index {expected_index}");
    }
}

#[test]
fn migration_0024_adds_remote_unfetched_unread_and_ignored_uid_without_losing_data() {
    let directory =
        std::env::temp_dir().join(format!("mail-store-mig24-{}", std::process::id()));
    std::fs::create_dir_all(&directory).unwrap();
    let path = directory.join("mail.db");
    let _ = std::fs::remove_file(&path);
    {
        let connection = Connection::open(&path).unwrap();
        migrate_with(&connection, &MIGRATIONS[..23]).unwrap();
        connection
            .execute_batch(
                r#"INSERT INTO account (id, email, display_name, username, imap_host, imap_port, imap_security, smtp_host, smtp_port, smtp_security, color, created_at)
                     VALUES ('a', 'a@x.org', 'A', 'a', 'h', 993, 'tls', 'h', 465, 'tls', 0, 0);
                   INSERT INTO mailbox (id, account_id, remote_name, name, role, total_count, unread_count)
                     VALUES (1, 'a', 'INBOX', 'INBOX', 'inbox', 42, 2);"#,
            )
            .unwrap();
    }
    let store = Store::open(&path).unwrap();
    let mb = store.mailbox(1).unwrap();
    assert_eq!(mb.total_count, 42);
    assert_eq!(mb.unread_count, 2);
    assert_eq!(mb.remote_unfetched_unread, 0);
    store.ignore_uids(1, &[10, 11], "duplicate").unwrap();
    assert_eq!(store.ignored_uids(1).unwrap(), vec![10, 11]);
    store.prune_ignored_uids(1, &[10]).unwrap();
    assert_eq!(store.ignored_uids(1).unwrap(), vec![11]);
    store.clear_ignored_uids(1).unwrap();
    assert!(store.ignored_uids(1).unwrap().is_empty());
    std::fs::remove_dir_all(&directory).ok();
}

#[test]
fn migration_0025_copies_existing_flags_into_email_mailbox_and_isolates_updates() {
    let directory =
        std::env::temp_dir().join(format!("mail-store-mig25-{}", std::process::id()));
    std::fs::create_dir_all(&directory).unwrap();
    let path = directory.join("mail.db");
    let _ = std::fs::remove_file(&path);
    {
        let connection = Connection::open(&path).unwrap();
        migrate_with(&connection, &MIGRATIONS[..24]).unwrap();
        connection
            .execute_batch(
                r#"INSERT INTO account (id, email, display_name, username, imap_host, imap_port, imap_security, smtp_host, smtp_port, smtp_security, color, created_at)
                     VALUES ('a', 'a@x.org', 'A', 'a', 'h', 993, 'tls', 'h', 465, 'tls', 0, 0);
                   INSERT INTO mailbox (id, account_id, remote_name, name, role) VALUES (1, 'a', 'INBOX', 'INBOX', 'inbox'), (2, 'a', 'Sent', 'Sent', 'sent');
                   INSERT INTO thread (id, account_id, root) VALUES (1, 'a', 't1');
                   INSERT INTO email (id, account_id, thread_id, message_id, subject, from_json, to_json, cc_json, reply_to_json, received_at, is_seen, is_flagged)
                     VALUES (10, 'a', 1, 'm1@x', 'Hi', '[]', '[]', '[]', '[]', 1000, 1, 1);
                   INSERT INTO email_mailbox (mailbox_id, email_id, uid) VALUES (1, 10, 5), (2, 10, 8);"#,
            )
            .unwrap();
    }
    let store = Store::open(&path).unwrap();
    assert_eq!(store.local_unread_count(1).unwrap(), 0);
    assert_eq!(store.local_unread_count(2).unwrap(), 0);
    // Marking INBOX copy unread must not affect Sent copy.
    store
        .update_flags(1, &[(5, mail_model::Flags::default())])
        .unwrap();
    assert_eq!(store.local_unread_count(1).unwrap(), 1);
    assert_eq!(store.local_unread_count(2).unwrap(), 0);
    std::fs::remove_dir_all(&directory).ok();
}

#[test]
fn migration_0026_scopes_duplicate_ignores_to_canonical_email_id() {
    let directory =
        std::env::temp_dir().join(format!("mail-store-mig26-{}", std::process::id()));
    std::fs::create_dir_all(&directory).unwrap();
    let path = directory.join("mail.db");
    let _ = std::fs::remove_file(&path);
    {
        let connection = Connection::open(&path).unwrap();
        migrate_with(&connection, &MIGRATIONS[..25]).unwrap();
        connection
            .execute_batch(
                r#"INSERT INTO account (id, email, display_name, username, imap_host, imap_port, imap_security, smtp_host, smtp_port, smtp_security, color, created_at)
                     VALUES ('a', 'a@x.org', 'A', 'a', 'h', 993, 'tls', 'h', 465, 'tls', 0, 0);
                   INSERT INTO mailbox (id, account_id, remote_name, name, role) VALUES (1, 'a', 'INBOX', 'INBOX', 'inbox');
                   INSERT INTO ignored_uid (mailbox_id, uid, reason) VALUES (1, 99, 'duplicate');"#,
            )
            .unwrap();
    }
    let store = Store::open(&path).unwrap();
    assert_eq!(store.ignored_uids(1).unwrap(), vec![99]);

    let make = |uid: u32, mid: &str, seen: bool| mail_model::FetchedMessage {
        uid,
        flags: mail_model::Flags {
            seen,
            ..Default::default()
        },
        internal_date: Some(1_000 + uid as i64),
        size: 100,
        headers: mail_model::ParsedHeaders {
            message_id: Some(mid.into()),
            subject: Some(mid.into()),
            ..Default::default()
        },
    };
    // Insert canonical UID 200 and older duplicate UID 100 for msg A, plus unrelated UID 300.
    store
        .insert_messages_tracking_duplicates("a", 1, &[make(200, "a@x", true), make(300, "b@x", true)])
        .unwrap();
    assert_eq!(
        store
            .insert_messages_tracking_duplicates("a", 1, &[make(100, "a@x", false)])
            .unwrap(),
        vec![100]
    );
    // Higher UID 400 displacing older UID 300 records UID 300 atomically with msg B's email_id.
    assert!(
        store
            .insert_messages_tracking_duplicates("a", 1, &[make(400, "b@x", true)])
            .unwrap()
            .is_empty()
    );
    assert_eq!(store.ignored_uids(1).unwrap(), vec![99, 100, 300]);

    // Deleting unrelated canonical UID 400 clears legacy NULL (99) and its own dup (300),
    // but keeps msg A's duplicate ignore (100) intact!
    store.remove_uids(1, &[400]).unwrap();
    assert_eq!(store.ignored_uids(1).unwrap(), vec![100]);

    // Deleting msg A's canonical UID 200 clears UID 100.
    store.remove_uids(1, &[200]).unwrap();
    assert!(store.ignored_uids(1).unwrap().is_empty());
    std::fs::remove_dir_all(&directory).ok();
}

#[test]
fn migration_0027_and_classifier_bump_backfill_bypass_signals() {
    let directory =
        std::env::temp_dir().join(format!("mail-store-mig27-{}", std::process::id()));
    std::fs::create_dir_all(&directory).unwrap();
    let path = directory.join("mail.db");
    let _ = std::fs::remove_file(&path);
    {
        let connection = Connection::open(&path).unwrap();
        migrate_with(&connection, &MIGRATIONS[..26]).unwrap();
        connection
            .execute_batch(
                r#"INSERT INTO account (id, email, display_name, username, imap_host, imap_port, imap_security, smtp_host, smtp_port, smtp_security, color, created_at)
                     VALUES ('a', 'alice@example.com', 'Alice', 'alice', 'h', 993, 'tls', 'h', 465, 'tls', 0, 0);
                   INSERT INTO mailbox (id, account_id, remote_name, name, role)
                     VALUES (1, 'a', 'INBOX', 'INBOX', 'inbox');
                   INSERT INTO thread (id, account_id, root)
                     VALUES (1, 'a', 't1'), (2, 'a', 't2'), (3, 'a', 't3'), (4, 'a', 't4');
                   INSERT INTO sender_category (email, category)
                     VALUES ('no-reply@service.example', 2);
                   INSERT INTO correspondent (email, name, received, sent, last_seen_at)
                     VALUES ('partner@other.example', 'Partner', 1, 2, 1000);
                   INSERT INTO email (id, account_id, thread_id, subject, from_json, to_json, cc_json, reply_to_json, received_at, category, sender, signals, is_flagged)
                     VALUES
                       (10, 'a', 1, 'Team meeting invite', '[{"name":null,"email":"events@service.example"}]', '[]', '[]', '[]', 1000, 2, 'events@service.example', 1, 0),
                       (11, 'a', 2, '482910 is your verification code', '[{"name":null,"email":"no-reply@service.example"}]', '[]', '[]', '[]', 2000, 2, 'no-reply@service.example', 1, 0),
                       (12, 'a', 3, 'Security alert: unusual sign in', '[{"name":null,"email":"no-reply@service.example"}]', '[]', '[]', '[]', 3000, 2, 'no-reply@service.example', 1, 1),
                       (13, 'a', 4, 'Quick check-in', '[{"name":null,"email":"partner@other.example"}]', '[]', '[]', '[]', 4000, 0, 'partner@other.example', NULL, 0);
                   INSERT INTO email_body (email_id, html, text, attachments_json, has_remote_content, calendar)
                     VALUES (10, NULL, 'invite', '[]', 0, 'BEGIN:VCALENDAR');
                   INSERT INTO email_mailbox (mailbox_id, email_id, uid, is_seen, is_flagged, is_answered, is_draft)
                     VALUES
                       (1, 10, 100, 0, 0, 0, 0),
                       (1, 11, 101, 0, 0, 0, 0),
                       (1, 12, 102, 0, 1, 0, 0),
                       (1, 13, 103, 0, 0, 0, 0);
                   INSERT INTO mailbox_thread (mailbox_id, thread_id, account_id, unified, latest_email_id, last_received_at, message_count, unread_count, is_flagged, has_attachment, category)
                     VALUES
                       (1, 1, 'a', 1, 10, 1000, 1, 1, 0, 0, 2),
                       (1, 2, 'a', 1, 11, 2000, 1, 1, 0, 0, 2),
                       (1, 3, 'a', 1, 12, 3000, 1, 1, 1, 0, 2),
                       (1, 4, 'a', 1, 13, 4000, 1, 1, 0, 0, 0);
                   INSERT INTO store_setting (key, value) VALUES ('classifier', 5);"#,
            )
            .unwrap();
    }
    let store = Store::open(&path).unwrap();
    let threads = store
        .list_threads(
            mail_model::ThreadScope::Unified,
            &mail_model::ThreadFilter::default(),
            None,
            None,
            20,
        )
        .unwrap()
        .threads;
    let by_id = |thread_id: i64| {
        threads
            .iter()
            .find(|thread| thread.thread_id == thread_id)
            .unwrap()
    };

    let t1 = by_id(1);
    assert!(t1.latest.bypass_signals.has_calendar);
    assert!(t1.bypass_signals.has_calendar);

    let t2 = by_id(2);
    assert_eq!(t2.category, mail_model::Category::Updates);
    assert!(t2.latest.bypass_signals.otp_code);
    assert!(t2.bypass_signals.otp_code);

    let t3 = by_id(3);
    assert_eq!(t3.category, mail_model::Category::Updates);
    assert!(t3.latest.bypass_signals.security_alert);
    assert!(t3.bypass_signals.security_alert);
    assert!(t3.bypass_signals.user_replied_or_starred);

    let t4 = by_id(4);
    assert!(t4.latest.bypass_signals.human_correspondent);
    assert!(t4.bypass_signals.human_correspondent);

    std::fs::remove_dir_all(&directory).ok();
}
