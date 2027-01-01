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
    let directory = std::env::temp_dir().join(format!("mail-store-mig21-{}", std::process::id()));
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
    assert_eq!(store.local_uid_count(inbox).unwrap(), 0);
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
    assert_eq!(store.local_uid_count(inbox).unwrap(), 1);

    let conn = store.read();
    for expected_index in [
        "email_unverified_attachment",
        "email_unknown_signals",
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
    let directory = std::env::temp_dir().join(format!("mail-store-mig24-{}", std::process::id()));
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
    let directory = std::env::temp_dir().join(format!("mail-store-mig25-{}", std::process::id()));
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
    let directory = std::env::temp_dir().join(format!("mail-store-mig26-{}", std::process::id()));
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
        .insert_messages_tracking_duplicates(
            "a",
            1,
            &[make(200, "a@x", true), make(300, "b@x", true)],
        )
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
fn migration_0027_adds_stream_key_and_list_id_and_backfills_existing_emails() {
    let directory = std::env::temp_dir().join(format!("mail-store-mig27-{}", std::process::id()));
    std::fs::create_dir_all(&directory).unwrap();
    let path = directory.join("mail.db");
    let _ = std::fs::remove_file(&path);
    {
        let connection = Connection::open(&path).unwrap();
        migrate_with(&connection, &MIGRATIONS[..26]).unwrap();
        connection
            .execute_batch(
                r#"INSERT INTO account (id, email, display_name, username, imap_host, imap_port, imap_security, smtp_host, smtp_port, smtp_security, color, created_at)
                     VALUES ('a', 'a@x.org', 'A', 'a', 'h', 993, 'tls', 'h', 465, 'tls', 0, 0);
                   INSERT INTO mailbox (id, account_id, remote_name, name, role) VALUES (1, 'a', 'INBOX', 'INBOX', 'inbox');
                   INSERT INTO thread (id, account_id, root) VALUES (1, 'a', 't1'), (2, 'a', 't2');
                   INSERT INTO email (id, account_id, thread_id, message_id, subject, from_json, to_json, cc_json, reply_to_json, received_at, sender, signals, original_sender)
                     VALUES
                       (10, 'a', 1, 'm1@x', '[ci] Build #42 failed', '[{"name":null,"email":"alias@relay.example"}]', '[]', '[]', '[]', 1000, 'alias@relay.example', 2, 'noreply@runner.example'),
                       (11, 'a', 2, 'm2@x', 'Lunch?', '[{"name":null,"email":"friend@example.com"}]', '[]', '[]', '[]', 2000, 'friend@example.com', 0, NULL);
                   INSERT INTO email_mailbox (mailbox_id, email_id, uid) VALUES (1, 10, 1), (1, 11, 2);
                   INSERT INTO mailbox_thread (mailbox_id, thread_id, account_id, unified, latest_email_id, last_received_at, message_count, unread_count, is_flagged, has_attachment, category)
                     VALUES
                       (1, 1, 'a', 1, 10, 1000, 1, 1, 0, 0, 0),
                       (1, 2, 'a', 1, 11, 2000, 1, 1, 0, 0, 0);
                   INSERT INTO store_setting (key, value) VALUES ('classifier', 5)
                     ON CONFLICT (key) DO UPDATE SET value = 5;"#,
            )
            .unwrap();
    }
    let store = Store::open(&path).unwrap();
    let e10 = store.thread_emails(1, Some(1)).unwrap();
    let e11 = store.thread_emails(2, Some(1)).unwrap();
    assert_eq!(
        e10[0].stream_key.as_deref(),
        Some("sender:noreply@runner.example#ci")
    );
    assert_eq!(e10[0].list_id, None);
    assert_eq!(e11[0].stream_key, None);

    let index_exists: bool = store
        .read()
        .query_row(
            "SELECT EXISTS(SELECT 1 FROM sqlite_master WHERE type = 'index' AND name = 'email_account_stream_received')",
            [],
            |row| row.get(0),
        )
        .unwrap();
    assert!(index_exists);
    std::fs::remove_dir_all(&directory).ok();
}

#[test]
fn migration_0031_body_cache_covering_index_uses_covering_plan() {
    let directory = std::env::temp_dir().join(format!("mail-store-mig31-{}", std::process::id()));
    std::fs::create_dir_all(&directory).unwrap();
    let path = directory.join("mail.db");
    let _ = std::fs::remove_file(&path);
    {
        let connection = Connection::open(&path).unwrap();
        migrate_with(&connection, &MIGRATIONS[..30]).unwrap();
        connection
            .execute_batch(
                r#"INSERT INTO account (id, email, display_name, username, imap_host, imap_port, imap_security, smtp_host, smtp_port, smtp_security, color, created_at)
                     VALUES ('a', 'a@x.org', 'A', 'a', 'h', 993, 'tls', 'h', 465, 'tls', 0, 0);
                   INSERT INTO mailbox (id, account_id, remote_name, name, role) VALUES (1, 'a', 'INBOX', 'INBOX', 'inbox');
                   INSERT INTO thread (id, account_id, root) VALUES (1, 'a', 't1');
                   INSERT INTO email (id, account_id, thread_id, message_id, subject, from_json, to_json, cc_json, reply_to_json, received_at, is_seen, is_flagged, body_state)
                     VALUES (10, 'a', 1, 'm1@x', 'Hi', '[]', '[]', '[]', '[]', 1000, 1, 0, 2);
                   INSERT INTO email_body (email_id, html, text, attachments_json, has_remote_content, last_accessed_at, byte_size)
                     VALUES (10, '<p>hi</p>', 'hi', '[]', 0, 1000, 12);"#,
            )
            .unwrap();
    }

    // Applying migration 0031 creates email_body_lru on (last_accessed_at, byte_size).
    {
        let connection = Connection::open(&path).unwrap();
        migrate_with(&connection, &MIGRATIONS[..31]).unwrap();
        let mut stmt = connection
            .prepare("SELECT name FROM pragma_index_info('email_body_lru') ORDER BY seqno ASC")
            .unwrap();
        let columns: Vec<String> = stmt
            .query_map([], |row| row.get(0))
            .unwrap()
            .map(|r| r.unwrap())
            .collect();
        assert_eq!(columns, vec!["last_accessed_at", "byte_size"]);
    }
    // Opening applies remaining migrations including 0049, creating email_body_meta_lru.
    let store = Store::open(&path).unwrap();
    {
        let conn = store.read();
        let mut stmt = conn
            .prepare("SELECT name FROM pragma_index_info('email_body_meta_lru') ORDER BY seqno ASC")
            .unwrap();
        let columns: Vec<String> = stmt
            .query_map([], |row| row.get(0))
            .unwrap()
            .map(|r| r.unwrap())
            .collect();
        assert_eq!(columns, vec!["last_accessed_at", "byte_size"]);
    }
    drop(store);
    std::fs::remove_dir_all(&directory).ok();

    // On a fresh database populated after migration without running ANALYZE (no sqlite_stat1),
    // verify all body_cache_stats and evict_bodies queries use COVERING INDEX email_body_meta_lru
    // and never table-scan email_body_meta or email.
    let (store, fresh_dir) = crate::test_support::store();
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
    let batch: Vec<mail_model::FetchedMessage> = (1..=100u32)
        .map(|i| mail_model::FetchedMessage {
            uid: i,
            flags: mail_model::Flags {
                seen: true,
                ..Default::default()
            },
            internal_date: Some(2_000 + i as i64),
            size: 100,
            headers: mail_model::ParsedHeaders {
                message_id: Some(format!("<post-{i}@x.org>")),
                subject: Some(format!("Post {i}")),
                ..Default::default()
            },
        })
        .collect();
    store.insert_messages("alice", inbox, &batch).unwrap();

    let conn = store.read();
    let explain = |sql: &str| -> Vec<String> {
        let mut stmt = conn.prepare(&format!("EXPLAIN QUERY PLAN {sql}")).unwrap();
        stmt.query_map([], |row| row.get::<_, String>(3))
            .unwrap()
            .map(|r| r.unwrap())
            .collect()
    };

    let queries = [
        (
            "body_cache_stats",
            "SELECT COUNT(*), COALESCE(SUM(byte_size), 0) FROM email_body_meta",
        ),
        (
            "evict_total_bytes",
            "SELECT COALESCE(SUM(byte_size), 0) FROM email_body_meta",
        ),
        (
            "evict_age_preserve",
            "SELECT b.email_id
             FROM email_body_meta b
             CROSS JOIN email e ON e.id = b.email_id
             WHERE b.last_accessed_at < 5000
               AND e.received_at < 5000
               AND e.is_flagged = 0
               AND e.is_seen = 1",
        ),
        (
            "evict_age_all",
            "SELECT b.email_id
             FROM email_body_meta b
             CROSS JOIN email e ON e.id = b.email_id
             WHERE b.last_accessed_at < 5000
               AND e.received_at < 5000",
        ),
        (
            "evict_size_preserve",
            "SELECT b.email_id, b.byte_size
             FROM email_body_meta b
             CROSS JOIN email e ON e.id = b.email_id
             WHERE e.is_flagged = 0 AND e.is_seen = 1
             ORDER BY b.last_accessed_at ASC, e.received_at ASC",
        ),
        (
            "evict_size_all",
            "SELECT b.email_id, b.byte_size
             FROM email_body_meta b
             CROSS JOIN email e ON e.id = b.email_id
             ORDER BY b.last_accessed_at ASC, e.received_at ASC",
        ),
    ];

    for (name, sql) in queries {
        let plan = explain(sql);
        let joined = plan.join("\n");
        assert!(
            plan.iter()
                .any(|line| line.contains("COVERING INDEX email_body_meta_lru")),
            "{name} should use COVERING INDEX email_body_meta_lru, got:\n{joined}"
        );
        assert!(
            !plan.iter().any(|line| {
                (line.contains("SCAN email_body_meta") || line.contains("SCAN b"))
                    && !line.contains("COVERING INDEX email_body_meta_lru")
            }),
            "{name} should not table-scan email_body_meta, got:\n{joined}"
        );
        assert!(
            !plan
                .iter()
                .any(|line| line == "SCAN e" || line.starts_with("SCAN e ")),
            "{name} should not table-scan email, got:\n{joined}"
        );
    }

    drop(conn);
    drop(store);
    std::fs::remove_dir_all(&fresh_dir).ok();
}

#[test]
fn migration_0036_splits_pending_op_raw_into_blob_and_cascades_on_delete() {
    let directory = std::env::temp_dir().join(format!("mail-store-mig36-{}", std::process::id()));
    std::fs::create_dir_all(&directory).unwrap();
    let path = directory.join("mail.db");
    let _ = std::fs::remove_file(&path);

    let send_raw = "From: a@x.org\r\nTo: b@x.org\r\nSubject: Big Send\r\n\r\nPayload-Send";
    let sent_raw = "From: a@x.org\r\nTo: b@x.org\r\nSubject: Big Sent\r\n\r\nPayload-Sent";
    let draft_raw = "From: a@x.org\r\nSubject: Big Draft\r\n\r\nPayload-Draft";
    {
        let connection = Connection::open(&path).unwrap();
        migrate_with(&connection, &MIGRATIONS[..35]).unwrap();
        connection
            .execute_batch(
                "INSERT INTO account (id, email, display_name, username, imap_host, imap_port, imap_security, smtp_host, smtp_port, smtp_security, color, created_at)
                 VALUES ('a', 'a@x.org', 'A', 'a', 'h', 993, 'tls', 'h', 465, 'tls', 0, 0);",
            )
            .unwrap();
        let send_payload = serde_json::json!({
            "kind": "send",
            "raw": send_raw,
            "envelope_from": "a@x.org",
            "recipients": ["b@x.org"],
            "state": "sending"
        })
        .to_string();
        let sent_payload = serde_json::json!({
            "kind": "append_sent",
            "raw": sent_raw
        })
        .to_string();
        let draft_payload = serde_json::json!({
            "kind": "append_draft",
            "raw": draft_raw,
            "message_id": "draft@x.org",
            "replaces_email_id": 42
        })
        .to_string();
        let move_payload = serde_json::json!({
            "kind": "move",
            "sources": [],
            "target_mailbox_id": 1
        })
        .to_string();
        connection
            .execute(
                "INSERT INTO pending_op (id, account_id, kind, payload, in_flight, created_at) VALUES (1, 'a', 'send', ?1, 1, 100)",
                [send_payload],
            )
            .unwrap();
        connection
            .execute(
                "INSERT INTO pending_op (id, account_id, kind, payload, created_at) VALUES (2, 'a', 'append_sent', ?1, 101)",
                [sent_payload],
            )
            .unwrap();
        connection
            .execute(
                "INSERT INTO pending_op (id, account_id, kind, payload, created_at) VALUES (3, 'a', 'append_draft', ?1, 102)",
                [draft_payload],
            )
            .unwrap();
        connection
            .execute(
                "INSERT INTO pending_op (id, account_id, kind, payload, created_at) VALUES (4, 'a', 'move', ?1, 103)",
                [move_payload],
            )
            .unwrap();
    }

    let store = Store::open(&path).unwrap();

    // Verify raw bytes moved into pending_op_blob and stripped from pending_op.payload.
    assert_eq!(
        store.operation_blob(1).unwrap().as_deref(),
        Some(send_raw.as_bytes())
    );
    assert_eq!(
        store.operation_blob(2).unwrap().as_deref(),
        Some(sent_raw.as_bytes())
    );
    assert_eq!(
        store.operation_blob(3).unwrap().as_deref(),
        Some(draft_raw.as_bytes())
    );
    assert_eq!(store.operation_blob(4).unwrap(), None);

    let outbox = store.list_outbox_operations(Some("a")).unwrap();
    assert_eq!(outbox.len(), 1);
    assert!(!outbox[0].payload.contains("Payload-Send"));
    assert!(!outbox[0].payload.contains("\"raw\""));

    // Verify reset_in_flight_operations and retry_outbox_operation keep pending_op_blob intact.
    let interrupted = store.reset_in_flight_operations(Some("a")).unwrap();
    assert_eq!(interrupted.len(), 1);
    assert!(interrupted[0].failed);
    assert_eq!(
        store.operation_blob(1).unwrap().as_deref(),
        Some(send_raw.as_bytes())
    );

    store.retry_outbox_operation(1, None).unwrap();
    let retried = store.outbox_operation(1).unwrap().unwrap();
    assert!(!retried.failed);
    let parsed: serde_json::Value = serde_json::from_str(&retried.payload).unwrap();
    assert_eq!(parsed["state"], "queued");
    assert_eq!(
        store.operation_blob(1).unwrap().as_deref(),
        Some(send_raw.as_bytes())
    );

    // Verify ON DELETE CASCADE for complete_operation, rewrite_operations, delete_outbox_operation.
    store.complete_operation(2).unwrap();
    assert_eq!(store.operation_blob(2).unwrap(), None);

    store
        .rewrite_operations(&[OperationRewrite::Remove { id: 3 }])
        .unwrap();
    assert_eq!(store.operation_blob(3).unwrap(), None);

    let (taken, blob) = store.take_outbox_operation_with_blob(1).unwrap().unwrap();
    assert_eq!(taken.id, 1);
    assert_eq!(blob.as_deref(), Some(send_raw.as_bytes()));
    assert_eq!(store.operation_blob(1).unwrap(), None);

    // Verify ON DELETE CASCADE when deleting an account.
    let op_id = store
        .enqueue_operation_with_blob(
            "a",
            "send",
            r#"{"kind":"send","state":"queued"}"#,
            b"raw-x",
            &[],
            0,
        )
        .unwrap();
    assert_eq!(
        store.operation_blob(op_id).unwrap().as_deref(),
        Some(b"raw-x".as_slice())
    );
    store.delete_account("a").unwrap();
    assert_eq!(store.operation_blob(op_id).unwrap(), None);

    drop(store);
    std::fs::remove_dir_all(&directory).ok();
}

#[test]
fn migration_0038_migrates_legacy_stream_notification_state_and_drops_delivery_mode() {
    let directory = std::env::temp_dir().join(format!("mail-store-mig38-{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&directory);
    std::fs::create_dir_all(&directory).unwrap();
    let path = directory.join("mail.db");

    {
        let connection = Connection::open(&path).unwrap();
        migrate_with(&connection, &MIGRATIONS[..36]).unwrap();
        connection
            .execute_batch(
                r#"INSERT INTO account (id, email, display_name, username, imap_host, imap_port, imap_security, smtp_host, smtp_port, smtp_security, color, created_at)
                     VALUES ('acc-1', 'a@x.org', 'A', 'a', 'h', 993, 'tls', 'h', 465, 'tls', 0, 0);
                   INSERT INTO stream_notification_state
                     (account_id, stream_key, delivery_mode, window_started_at, last_alerted_at, burst_count, summary_notification_id)
                   VALUES
                     ('acc-1', 'list:eng.example.org', 'SCHEDULED_DIGEST', 1000, 1500, 4, 200100),
                     ('acc-1', 'sender:alerts@ci.example.org|updates|auto', 'SILENT', 2000, 2500, 2, 200101),
                     ('acc-1', 'sender:ops@ci.example.org|updates|auto|stem:deploy', 'INSTANT', 3000, 3500, 1, 200102),
                     ('acc-1', 'sender:noisy@ci.example.org|updates|auto', 'BURST_COALESCED', 4000, 4500, 3, 200103);
                   INSERT INTO stream_rule (account_id, scope_kind, scope_value, delivery_mode, updated_at)
                   VALUES
                     ('acc-1', 'stream', 'stream:legacy@example.org', 'ScheduledDigest', 5000);"#,
            )
            .unwrap();
    }

    let store = Store::open(&path).unwrap();

    // 1. Verify stream_notification_state no longer has delivery_mode column and retains burst window fields.
    let conn = store.read();
    let columns: Vec<String> = conn
        .prepare("PRAGMA table_info('stream_notification_state')")
        .unwrap()
        .query_map([], |row| row.get::<_, String>(1))
        .unwrap()
        .collect::<rusqlite::Result<_>>()
        .unwrap();
    assert_eq!(
        columns,
        vec![
            "account_id",
            "stream_key",
            "window_started_at",
            "last_alerted_at",
            "burst_count",
            "summary_notification_id",
            "recent_subjects_json",
            "burst_email_ids_json",
        ]
    );
    drop(conn);

    let burst_state = store
        .stream_notification_states(&[mail_model::StreamStateKey {
            account_id: "acc-1".into(),
            stream_key: "list:eng.example.org".into(),
        }])
        .unwrap()
        .into_iter()
        .next()
        .expect("runtime burst state should be preserved");
    assert_eq!(burst_state.window_started_at, 1000);
    assert_eq!(burst_state.last_alerted_at, 1500);
    assert_eq!(burst_state.burst_count, 4);
    assert_eq!(burst_state.summary_notification_id, 200100);
    assert!(burst_state.recent_subjects.is_empty());
    assert!(burst_state.burst_email_ids.is_empty());

    // 2. Verify non-default overrides migrated into stream_rule with canonical keys,
    //    default BURST_COALESCED was skipped, and legacy stream: rule was canonicalized.
    let rules = store.list_stream_rules(Some("acc-1")).unwrap();
    let by_key: std::collections::HashMap<String, mail_model::DeliveryMode> = rules
        .into_iter()
        .map(|r| (r.scope_value, r.delivery_mode))
        .collect();
    assert_eq!(
        by_key.get("list:eng.example.org"),
        Some(&mail_model::DeliveryMode::ScheduledDigest)
    );
    assert_eq!(
        by_key.get("sender:alerts@ci.example.org"),
        Some(&mail_model::DeliveryMode::SilentInInbox)
    );
    assert_eq!(
        by_key.get("sender:ops@ci.example.org#deploy"),
        Some(&mail_model::DeliveryMode::Instant)
    );
    assert_eq!(
        by_key.get("sender:legacy@example.org"),
        Some(&mail_model::DeliveryMode::ScheduledDigest)
    );
    assert!(!by_key.contains_key("sender:noisy@ci.example.org"));
    assert!(!by_key.contains_key("stream:legacy@example.org"));

    drop(store);
    std::fs::remove_dir_all(&directory).ok();
}

#[test]
fn migration_0039_adds_snoozed_thread_partial_indexes() {
    let directory = std::env::temp_dir().join(format!("mail-store-mig39-{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&directory);
    std::fs::create_dir_all(&directory).unwrap();
    let path = directory.join("mail.db");

    {
        let connection = Connection::open(&path).unwrap();
        migrate_with(&connection, &MIGRATIONS[..38]).unwrap();
    }

    let store = Store::open(&path).unwrap();
    let conn = store.read();
    let user_version: i64 = conn
        .query_row("PRAGMA user_version", [], |row| row.get(0))
        .unwrap();
    assert!(user_version >= 39);
    for expected_index in [
        "mailbox_thread_snoozed_unread",
        "mailbox_thread_snoozed_by_remind_at",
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
    drop(conn);
    drop(store);
    std::fs::remove_dir_all(&directory).ok();
}

#[test]
fn migration_0042_drops_redundant_email_indexes() {
    let directory = std::env::temp_dir().join(format!("mail-store-mig42-{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&directory);
    std::fs::create_dir_all(&directory).unwrap();
    let path = directory.join("mail.db");

    {
        let connection = Connection::open(&path).unwrap();
        migrate_with(&connection, &MIGRATIONS[..41]).unwrap();
        for redundant_index in [
            "email_signals_unknown",
            "email_by_sender",
            "email_unseen_by_account",
        ] {
            let exists: bool = connection
                .query_row(
                    "SELECT EXISTS(SELECT 1 FROM sqlite_master WHERE type = 'index' AND name = ?1)",
                    [redundant_index],
                    |row| row.get(0),
                )
                .unwrap();
            assert!(
                exists,
                "expected {redundant_index} to exist before migration 0042"
            );
        }
    }

    let store = Store::open(&path).unwrap();
    let conn = store.read();
    let user_version: i64 = conn
        .query_row("PRAGMA user_version", [], |row| row.get(0))
        .unwrap();
    assert!(user_version >= 42);

    for dropped_index in [
        "email_signals_unknown",
        "email_by_sender",
        "email_unseen_by_account",
    ] {
        let exists: bool = conn
            .query_row(
                "SELECT EXISTS(SELECT 1 FROM sqlite_master WHERE type = 'index' AND name = ?1)",
                [dropped_index],
                |row| row.get(0),
            )
            .unwrap();
        assert!(
            !exists,
            "expected redundant index {dropped_index} to be dropped"
        );
    }

    for retained_index in ["email_unknown_signals", "email_by_effective_sender"] {
        let exists: bool = conn
            .query_row(
                "SELECT EXISTS(SELECT 1 FROM sqlite_master WHERE type = 'index' AND name = ?1)",
                [retained_index],
                |row| row.get(0),
            )
            .unwrap();
        assert!(
            exists,
            "expected active index {retained_index} to remain present"
        );
    }

    drop(conn);
    drop(store);
    std::fs::remove_dir_all(&directory).ok();
}

#[test]
fn migration_0043_adds_edit_paused_and_supports_pause_release_and_recovery() {
    let directory = std::env::temp_dir().join(format!("mail-store-mig43-{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&directory);
    std::fs::create_dir_all(&directory).unwrap();
    let path = directory.join("mail.db");

    {
        let connection = Connection::open(&path).unwrap();
        migrate_with(&connection, &MIGRATIONS[..42]).unwrap();
        connection
            .execute(
                "INSERT INTO account (id, email, display_name, username, imap_host, imap_port, imap_security, smtp_host, smtp_port, smtp_security, color, created_at)
                 VALUES ('a', 'a@x.org', 'A', 'a', 'h', 993, 'tls', 'h', 465, 'tls', 0, 0)",
                [],
            )
            .unwrap();
    }

    let store = Store::open(&path).unwrap();
    let future_ts = 20_000_i64;
    let op_id = store
        .enqueue_operation_with_blob(
            "a",
            "send",
            &format!(r#"{{"kind":"send","state":"queued","scheduled_at":{future_ts}}}"#),
            b"raw-scheduled",
            &[],
            future_ts,
        )
        .unwrap();

    // Pause keeps pending_op and pending_op_blob intact while hiding from due_operations & begin_operation.
    let (paused, blob) = store
        .pause_outbox_operation_with_blob(op_id)
        .unwrap()
        .expect("should pause");
    assert!(paused.edit_paused);
    assert_eq!(blob.as_deref(), Some(b"raw-scheduled".as_slice()));
    assert_eq!(
        store.operation_blob(op_id).unwrap().as_deref(),
        Some(b"raw-scheduled".as_slice())
    );
    assert!(
        store
            .due_operations("a", future_ts + 1_000)
            .unwrap()
            .is_empty()
    );
    assert!(store.begin_operation(op_id).unwrap().is_none());
    assert_eq!(store.next_scheduled_send_at().unwrap(), None);

    // Releasing before scheduled_at restores the scheduled item intact.
    let release_early = store
        .release_outbox_edit_operation(op_id, future_ts - 1_000)
        .unwrap()
        .expect("should release");
    assert!(!release_early.overdue_scheduled);
    assert!(!release_early.should_drain);
    let resumed = store.outbox_operation(op_id).unwrap().unwrap();
    assert!(!resumed.edit_paused);
    assert!(!resumed.failed);
    assert_eq!(store.next_scheduled_send_at().unwrap(), Some(future_ts));

    // Re-pausing and releasing AFTER scheduled_at marks it failed instead of auto-sending.
    store
        .pause_outbox_operation_with_blob(op_id)
        .unwrap()
        .unwrap();
    let release_late = store
        .release_outbox_edit_operation(op_id, future_ts + 500)
        .unwrap()
        .expect("should release overdue");
    assert!(release_late.overdue_scheduled);
    assert!(!release_late.should_drain);
    let overdue = store.outbox_operation(op_id).unwrap().unwrap();
    assert!(!overdue.edit_paused);
    assert!(overdue.failed);
    assert_eq!(
        overdue.last_error.as_deref(),
        Some("scheduled send time passed while editing")
    );
    assert!(
        store
            .due_operations("a", future_ts + 5_000)
            .unwrap()
            .is_empty()
    );

    // Startup recovery unpauses stale rows and marks overdue scheduled ones as failed.
    let future_op = store
        .enqueue_operation_with_blob(
            "a",
            "send",
            r#"{"kind":"send","state":"queued","scheduled_at":50000}"#,
            b"raw-future",
            &[],
            50_000,
        )
        .unwrap();
    let overdue_op = store
        .enqueue_operation_with_blob(
            "a",
            "send",
            r#"{"kind":"send","state":"queued","scheduled_at":10000}"#,
            b"raw-overdue",
            &[],
            10_000,
        )
        .unwrap();
    store
        .pause_outbox_operation_with_blob(future_op)
        .unwrap()
        .unwrap();
    store
        .pause_outbox_operation_with_blob(overdue_op)
        .unwrap()
        .unwrap();

    let recovered_overdue = store.recover_stale_edit_paused_operations(25_000).unwrap();
    assert_eq!(recovered_overdue.len(), 1);
    assert_eq!(recovered_overdue[0].id, overdue_op);
    assert!(recovered_overdue[0].failed);
    assert!(!recovered_overdue[0].edit_paused);

    let recovered_future = store.outbox_operation(future_op).unwrap().unwrap();
    assert!(!recovered_future.edit_paused);
    assert!(!recovered_future.failed);

    drop(store);
    std::fs::remove_dir_all(&directory).ok();
}

#[test]
fn migration_0045_adds_fk_cascade_indexes_and_eliminates_cascade_scans() {
    let directory = std::env::temp_dir().join(format!("mail-store-mig45-{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&directory);
    std::fs::create_dir_all(&directory).unwrap();
    let path = directory.join("mail.db");

    {
        let connection = Connection::open(&path).unwrap();
        migrate_with(&connection, &MIGRATIONS[..44]).unwrap();
    }

    let store = Store::open(&path).unwrap();
    {
        let conn = store.read();
        let user_version: i64 = conn
            .query_row("PRAGMA user_version", [], |row| row.get(0))
            .unwrap();
        assert!(user_version >= 45);

        for expected_index in [
            "ignored_uid_canonical_email",
            "digest_queue_email",
            "digest_queue_thread",
            "digest_queue_mailbox",
            "notification_queue_email",
            "notification_queue_mailbox",
            // Preserved existing indexes.
            "ignored_uid_canonical",
            "digest_queue_due",
            "notification_queue_by_account",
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
    drop(store);
    std::fs::remove_dir_all(&directory).ok();

    // Verify EXPLAIN QUERY PLAN on a fresh database with PRAGMA foreign_keys = ON.
    let (store, fresh_dir) = crate::test_support::store();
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
    let batch: Vec<mail_model::FetchedMessage> = (1..=10u32)
        .map(|i| mail_model::FetchedMessage {
            uid: i,
            flags: mail_model::Flags::default(),
            internal_date: Some(1_000 + i64::from(i)),
            size: 100,
            headers: mail_model::ParsedHeaders {
                message_id: Some(format!("<fk-{i}@x.org>")),
                subject: Some(format!("FK test {i}")),
                ..Default::default()
            },
        })
        .collect();
    store.insert_messages("alice", inbox, &batch).unwrap();
    let taken = store.take_new_mail("alice").unwrap();
    let digest_items: Vec<mail_model::DigestEnqueueItem> = taken
        .iter()
        .map(|msg| mail_model::DigestEnqueueItem {
            account_id: "alice".into(),
            email_id: msg.email.id,
            stream_key: "sender:alerts@x.org".into(),
            thread_id: msg.email.thread_id,
            mailbox_id: inbox,
            category: mail_model::Category::Updates,
            scheduled_for: 5_000,
        })
        .collect();
    store
        .persist_notification_routing_batch(&[], &digest_items)
        .unwrap();

    let explain = |conn: &Connection, sql: &str, params: &[i64]| -> Vec<String> {
        let mut stmt = conn.prepare(&format!("EXPLAIN QUERY PLAN {sql}")).unwrap();
        stmt.query_map(rusqlite::params_from_iter(params), |row| {
            row.get::<_, String>(3)
        })
        .unwrap()
        .map(|r| r.unwrap())
        .collect()
    };

    {
        let writer = store.writer.lock().unwrap();
        let fk_enabled: i64 = writer
            .query_row("PRAGMA foreign_keys", [], |row| row.get(0))
            .unwrap();
        assert_eq!(fk_enabled, 1, "PRAGMA foreign_keys must be ON");

        let checked_tables = ["ignored_uid", "digest_queue", "notification_queue"];

        let cases: &[(&str, &str, &[i64], &[&str])] = &[
            (
                "DELETE FROM email",
                "DELETE FROM email WHERE id = ?1",
                &[1],
                &[
                    "ignored_uid_canonical_email",
                    "digest_queue_email",
                    "notification_queue_email",
                ],
            ),
            (
                "DELETE FROM thread",
                "DELETE FROM thread WHERE id = ?1",
                &[1],
                &["digest_queue_thread"],
            ),
            (
                "DELETE FROM mailbox",
                "DELETE FROM mailbox WHERE id = ?1",
                &[1],
                &["digest_queue_mailbox", "notification_queue_mailbox"],
            ),
            (
                "acknowledge_notifications",
                "DELETE FROM notification_queue WHERE email_id IN (?1, ?2)",
                &[1, 2],
                &["notification_queue_email"],
            ),
            (
                "prune_delivered_digest_queue",
                "DELETE FROM digest_queue WHERE delivered_at IS NOT NULL AND delivered_at < ?1",
                &[1_000],
                &["digest_queue_due"],
            ),
        ];

        for &(name, sql, params, expected_indexes) in cases {
            let plan = explain(&writer, sql, params);
            let joined = plan.join("\n");
            for table in checked_tables {
                assert!(
                    !plan
                        .iter()
                        .any(|line| line.contains(&format!("SCAN {table}"))),
                    "{name} must not SCAN {table}, got:\n{joined}"
                );
            }
            for index_name in expected_indexes {
                assert!(
                    plan.iter()
                        .any(|line| line.contains("SEARCH") && line.contains(index_name)),
                    "{name} should SEARCH using {index_name}, got:\n{joined}"
                );
            }
        }
    }

    drop(store);
    std::fs::remove_dir_all(&fresh_dir).ok();
}

#[test]
fn migration_0049_splits_email_body_meta_and_preserves_all_fields() {
    let directory = std::env::temp_dir().join(format!("mail-store-mig49-{}", std::process::id()));
    std::fs::create_dir_all(&directory).unwrap();
    let path = directory.join("mail.db");
    let _ = std::fs::remove_file(&path);
    {
        let connection = Connection::open(&path).unwrap();
        connection
            .execute_batch("PRAGMA foreign_keys = ON;")
            .unwrap();
        migrate_with(&connection, &MIGRATIONS[..45]).unwrap();
        connection
            .execute_batch(
                r#"INSERT INTO account (id, email, display_name, username, imap_host, imap_port, imap_security, smtp_host, smtp_port, smtp_security, color, created_at)
                     VALUES ('a', 'a@x.org', 'A', 'a', 'h', 993, 'tls', 'h', 465, 'tls', 0, 0);
                   INSERT INTO mailbox (id, account_id, remote_name, name, role) VALUES (1, 'a', 'INBOX', 'INBOX', 'inbox');
                   INSERT INTO thread (id, account_id, root) VALUES (1, 'a', 't1');
                   INSERT INTO email (id, account_id, thread_id, message_id, subject, from_json, to_json, cc_json, reply_to_json, received_at, is_seen, is_flagged, has_attachment, body_state)
                     VALUES (10, 'a', 1, 'm1@x', 'Hi', '[]', '[]', '[]', '[]', 1000, 1, 0, 1, 2),
                            (11, 'a', 1, 'm2@x', 'Plain', '[]', '[]', '[]', '[]', 2000, 1, 0, 0, 2);
                   INSERT INTO email_body (email_id, html, text, attachments_json, has_remote_content, unsubscribe_json, calendar, bcc_json, last_accessed_at, byte_size)
                     VALUES (
                       10,
                       '<p>Hello</p>',
                       'Hello',
                       '[{"index":0,"filename":"invoice.pdf","mime_type":"application/pdf","size":2048}]',
                       1,
                       '{"https_url":"https://x.org/unsub","mailto":"mailto:unsub@x.org","one_click":true}',
                       'BEGIN:VCALENDAR\nEND:VCALENDAR',
                       '[{"name":"Secret","email":"bcc@x.org"}]',
                       55555,
                       1234
                     ),
                     (11, NULL, 'Plain only', '[]', 0, NULL, NULL, NULL, 66666, 10);"#,
            )
            .unwrap();
    }

    let store = Store::open(&path).unwrap();
    {
        let conn = store.read();
        let table_columns = |table: &str| -> Vec<String> {
            let mut stmt = conn
                .prepare(&format!(
                    "SELECT name FROM pragma_table_info('{table}') ORDER BY cid ASC"
                ))
                .unwrap();
            stmt.query_map([], |row| row.get(0))
                .unwrap()
                .map(|r| r.unwrap())
                .collect()
        };
        assert_eq!(
            table_columns("email_body"),
            vec!["email_id", "html", "text"]
        );
        assert_eq!(
            table_columns("email_body_meta"),
            vec![
                "email_id",
                "attachments_json",
                "has_remote_content",
                "unsubscribe_json",
                "calendar",
                "bcc_json",
                "last_accessed_at",
                "byte_size",
            ]
        );

        let mut idx_stmt = conn
            .prepare("SELECT name FROM pragma_index_info('email_body_meta_lru') ORDER BY seqno ASC")
            .unwrap();
        let idx_cols: Vec<String> = idx_stmt
            .query_map([], |row| row.get(0))
            .unwrap()
            .map(|r| r.unwrap())
            .collect();
        assert_eq!(idx_cols, vec!["last_accessed_at", "byte_size"]);

        let fk_violations: i64 = conn
            .query_row("SELECT COUNT(*) FROM pragma_foreign_key_check", [], |row| {
                row.get(0)
            })
            .unwrap();
        assert_eq!(fk_violations, 0);
    }

    let body10 = store.body(10).unwrap().expect("migrated body 10");
    assert_eq!(body10.html.as_deref(), Some("<p>Hello</p>"));
    assert_eq!(body10.text, "Hello");
    assert!(body10.has_remote_content);
    assert_eq!(body10.attachments.len(), 1);
    assert_eq!(body10.attachments[0].filename, "invoice.pdf");
    assert_eq!(body10.attachments[0].size, 2048);
    assert_eq!(
        body10.unsubscribe,
        Some(mail_model::Unsubscribe {
            https_url: Some("https://x.org/unsub".into()),
            mailto: Some("mailto:unsub@x.org".into()),
            one_click: true,
        })
    );
    assert_eq!(
        body10.calendar.as_deref(),
        Some("BEGIN:VCALENDAR\\nEND:VCALENDAR")
    );
    assert_eq!(body10.bcc.len(), 1);
    assert_eq!(body10.bcc[0].email, "bcc@x.org");

    assert_eq!(
        store.body_attachment(10, 0).unwrap().unwrap().filename,
        "invoice.pdf"
    );
    assert_eq!(store.body_unsubscribe(10).unwrap(), body10.unsubscribe);
    assert_eq!(store.body_last_accessed_at(10).unwrap(), Some(55555));
    assert_eq!(store.body_last_accessed_at(11).unwrap(), Some(66666));

    let stats = store.body_cache_stats().unwrap();
    assert_eq!(stats.body_count, 2);
    assert_eq!(stats.body_bytes, 1244);

    let body11 = store.body(11).unwrap().expect("migrated body 11");
    assert_eq!(body11.html, None);
    assert_eq!(body11.text, "Plain only");
    assert!(body11.bcc.is_empty());
    assert!(body11.attachments.is_empty());

    // Deleting an email cascades to both email_body and email_body_meta.
    store
        .write(|tx| {
            tx.execute("DELETE FROM email WHERE id = 10", [])
                .storage()?;
            Ok(())
        })
        .unwrap();
    assert!(store.body(10).unwrap().is_none());
    assert!(store.body_attachment(10, 0).unwrap().is_none());
    assert!(store.body_last_accessed_at(10).unwrap().is_none());
    let (body_rows, meta_rows): (i64, i64) = {
        let conn = store.read();
        (
            conn.query_row(
                "SELECT COUNT(*) FROM email_body WHERE email_id = 10",
                [],
                |r| r.get(0),
            )
            .unwrap(),
            conn.query_row(
                "SELECT COUNT(*) FROM email_body_meta WHERE email_id = 10",
                [],
                |r| r.get(0),
            )
            .unwrap(),
        )
    };
    assert_eq!(body_rows, 0);
    assert_eq!(meta_rows, 0);

    drop(store);
    std::fs::remove_dir_all(&directory).ok();
}

#[test]
fn migration_0053_rebuilds_unified_pinned_index_with_leading_equality_columns() {
    let directory = std::env::temp_dir().join(format!("mail-store-mig53-{}", std::process::id()));
    std::fs::create_dir_all(&directory).unwrap();
    let path = directory.join("mail.db");
    let _ = std::fs::remove_file(&path);
    {
        let connection = Connection::open(&path).unwrap();
        migrate_with(&connection, &MIGRATIONS[..52]).unwrap();

        let pre_version: i64 = connection
            .query_row("PRAGMA user_version", [], |row| row.get(0))
            .unwrap();
        assert_eq!(pre_version, 52);

        let mut pre_stmt = connection
            .prepare(
                "SELECT name FROM pragma_index_info('mailbox_thread_unified_pinned_idx') ORDER BY seqno ASC",
            )
            .unwrap();
        let pre_cols: Vec<String> = pre_stmt
            .query_map([], |row| row.get(0))
            .unwrap()
            .map(|r| r.unwrap())
            .collect();
        assert_eq!(pre_cols, vec!["pinned_at"]);

        connection
            .execute_batch(
                r#"INSERT INTO account (id, email, display_name, username, imap_host, imap_port, imap_security, smtp_host, smtp_port, smtp_security, color, created_at)
                     VALUES ('a', 'a@x.org', 'A', 'a', 'h', 993, 'tls', 'h', 465, 'tls', 0, 0);
                   INSERT INTO mailbox (id, account_id, remote_name, name, role)
                     VALUES (1, 'a', 'INBOX', 'INBOX', 'inbox');
                   INSERT INTO thread (id, account_id, root) VALUES (1, 'a', 't1');
                   INSERT INTO email (id, account_id, thread_id, message_id, subject, from_json, to_json, cc_json, reply_to_json, received_at, category)
                     VALUES (10, 'a', 1, 'm1@x', 'Pinned thread', '[]', '[]', '[]', '[]', 1000, 0);
                   INSERT INTO email_mailbox (mailbox_id, email_id, uid, is_pinned)
                     VALUES (1, 10, 100, 1);
                   INSERT INTO mailbox_thread (mailbox_id, thread_id, account_id, unified, latest_email_id, last_received_at, message_count, unread_count, is_flagged, is_pinned, pinned_at, has_attachment, category)
                     VALUES (1, 1, 'a', 1, 10, 1000, 1, 0, 0, 1, 5000, 0, 0);"#,
            )
            .unwrap();
    }

    let store = Store::open(&path).unwrap();
    {
        let conn = store.read();
        let version: i64 = conn
            .query_row("PRAGMA user_version", [], |row| row.get(0))
            .unwrap();
        assert!(version >= 53, "expected user_version >= 53, got {version}");

        let mut idx_stmt = conn
            .prepare(
                "SELECT name FROM pragma_index_info('mailbox_thread_unified_pinned_idx') ORDER BY seqno ASC",
            )
            .unwrap();
        let idx_cols: Vec<String> = idx_stmt
            .query_map([], |row| row.get(0))
            .unwrap()
            .map(|r| r.unwrap())
            .collect();
        assert_eq!(idx_cols, vec!["unified", "is_pinned", "pinned_at"]);

        let idx_sql: String = conn
            .query_row(
                "SELECT sql FROM sqlite_master WHERE type = 'index' AND name = 'mailbox_thread_unified_pinned_idx'",
                [],
                |row| row.get(0),
            )
            .unwrap();
        assert!(
            idx_sql.contains("pinned_at DESC"),
            "expected descending pinned_at in index SQL, got: {idx_sql}"
        );
        assert!(
            idx_sql.contains("WHERE unified = 1 AND is_pinned = 1 AND remind_at IS NULL"),
            "expected exact partial predicate in index SQL, got: {idx_sql}"
        );
    }

    let pinned = store
        .list_pinned_threads(
            mail_model::ThreadScope::Unified,
            &mail_model::ThreadFilter::default(),
            Some(mail_model::Category::Primary),
        )
        .unwrap();
    assert_eq!(pinned.len(), 1);
    assert_eq!(pinned[0].thread_id, 1);
    assert_eq!(pinned[0].pinned_at, Some(5000));

    drop(store);
    std::fs::remove_dir_all(&directory).ok();
}

#[test]
fn migration_0055_preserves_existing_rows_and_backfills_sender_auth_on_save_body() {
    let directory = std::env::temp_dir().join(format!("mail-store-mig55-{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&directory);
    std::fs::create_dir_all(&directory).unwrap();
    let path = directory.join("mail.db");

    {
        let connection = Connection::open(&path).unwrap();
        migrate_with(&connection, &MIGRATIONS[..54]).unwrap();
        connection
            .execute_batch(
                r#"INSERT INTO account (id, email, display_name, username, imap_host, imap_port, imap_security, smtp_host, smtp_port, smtp_security, color, created_at)
                     VALUES ('a', 'a@x.org', 'A', 'a', 'h', 993, 'tls', 'h', 465, 'tls', 0, 0);
                   INSERT INTO mailbox (id, account_id, remote_name, name, role) VALUES (1, 'a', 'INBOX', 'INBOX', 'inbox');
                   INSERT INTO thread (id, account_id, root) VALUES (1, 'a', 't1');
                   INSERT INTO email (id, account_id, thread_id, subject, from_json, to_json, cc_json, reply_to_json, received_at)
                     VALUES (100, 'a', 1, 'Legacy email', '[{"name":"Sender","email":"sender@acme.com"}]', '[]', '[]', '[]', 2000);
                   INSERT INTO email_mailbox (mailbox_id, email_id, uid) VALUES (1, 100, 10);
                   INSERT INTO mailbox_thread (mailbox_id, thread_id, account_id, unified, latest_email_id, last_received_at, message_count, unread_count, is_flagged, has_attachment, category)
                     VALUES (1, 1, 'a', 1, 100, 2000, 1, 1, 0, 0, 0);"#,
            )
            .unwrap();
    }

    let store = Store::open(&path).unwrap();
    let emails = store.thread_emails(1, Some(1)).unwrap();
    assert_eq!(emails.len(), 1);
    assert_eq!(emails[0].id, 100);
    assert_eq!(emails[0].subject.as_deref(), Some("Legacy email"));
    assert_eq!(emails[0].sender_auth, None);

    let backfilled = mail_model::SenderAuth {
        spf: mail_model::AuthStatus::Pass,
        dkim: mail_model::AuthStatus::Pass,
        dmarc: mail_model::AuthStatus::Pass,
        mailed_by: Some("acme.com".into()),
        signed_by: Some("acme.com".into()),
        tls: true,
        verdict: mail_model::AuthVerdict::Verified,
    };
    let changed = store
        .save_body(
            100,
            &mail_model::RenderedBody {
                html: None,
                text: "Hello".into(),
                bcc: Vec::new(),
                has_remote_content: false,
                attachments: Vec::new(),
                unsubscribe: None,
                calendar: None,
                sender_auth: Some(backfilled.clone()),
            },
        )
        .unwrap();
    assert_eq!(changed, vec![1]);

    let updated = store.thread_emails(1, Some(1)).unwrap();
    assert_eq!(updated[0].sender_auth, Some(backfilled.clone()));
    assert_eq!(
        store.body(100).unwrap().unwrap().sender_auth,
        Some(backfilled)
    );

    drop(store);
    std::fs::remove_dir_all(&directory).ok();
}

#[test]
fn migration_0057_backfills_mailbox_role_and_syncs_role_updates() {
    let directory = std::env::temp_dir().join(format!("mail-store-mig57-{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&directory);
    std::fs::create_dir_all(&directory).unwrap();
    let path = directory.join("mail.db");

    {
        let connection = Connection::open(&path).unwrap();
        migrate_with(&connection, &MIGRATIONS[..56]).unwrap();
        connection
            .execute_batch(
                r#"INSERT INTO account (id, email, display_name, username, imap_host, imap_port, imap_security, smtp_host, smtp_port, smtp_security, color, created_at)
                     VALUES ('a', 'a@x.org', 'A', 'a', 'h', 993, 'tls', 'h', 465, 'tls', 0, 0);
                   INSERT INTO mailbox (id, account_id, remote_name, name, role) VALUES
                     (1, 'a', 'INBOX', 'INBOX', 'inbox'),
                     (2, 'a', 'Sent', 'Sent', 'sent'),
                     (3, 'a', 'Drafts', 'Drafts', 'drafts'),
                     (4, 'a', 'Custom', 'Custom', NULL);
                   INSERT INTO thread (id, account_id, root) VALUES
                     (1, 'a', 't1'),
                     (2, 'a', 't2'),
                     (3, 'a', 't3'),
                     (4, 'a', 't4');
                   INSERT INTO email (id, account_id, thread_id, subject, from_json, to_json, cc_json, reply_to_json, received_at)
                     VALUES
                       (10, 'a', 1, 'Inbox msg', '[]', '[]', '[]', '[]', 1000),
                       (20, 'a', 2, 'Sent msg', '[]', '[]', '[]', '[]', 2000),
                       (30, 'a', 3, 'Draft msg', '[]', '[]', '[]', '[]', 3000),
                       (40, 'a', 4, 'Custom msg', '[]', '[]', '[]', '[]', 4000);
                   INSERT INTO email_mailbox (mailbox_id, email_id, uid) VALUES
                     (1, 10, 1),
                     (2, 20, 2),
                     (3, 30, 3),
                     (4, 40, 4);
                   INSERT INTO mailbox_thread (mailbox_id, thread_id, account_id, unified, latest_email_id, last_received_at, message_count, unread_count, is_flagged, has_attachment, category)
                     VALUES
                       (1, 1, 'a', 1, 10, 1000, 1, 0, 0, 0, 0),
                       (2, 2, 'a', 0, 20, 2000, 1, 0, 0, 0, 0),
                       (3, 3, 'a', 0, 30, 3000, 1, 0, 0, 0, 0),
                       (4, 4, 'a', 0, 40, 4000, 1, 0, 0, 0, 0);"#,
            )
            .unwrap();
    }

    let store = Store::open(&path).unwrap();
    {
        let conn = store.read();
        let roles: Vec<(i64, Option<String>)> = conn
            .prepare("SELECT mailbox_id, mailbox_role FROM mailbox_thread ORDER BY mailbox_id")
            .unwrap()
            .query_map([], |row| Ok((row.get(0)?, row.get(1)?)))
            .unwrap()
            .collect::<rusqlite::Result<_>>()
            .unwrap();
        assert_eq!(
            roles,
            vec![
                (1, Some("inbox".to_owned())),
                (2, Some("sent".to_owned())),
                (3, Some("drafts".to_owned())),
                (4, None),
            ]
        );
    }

    let sent = store
        .list_threads(
            mail_model::ThreadScope::UnifiedSent,
            &mail_model::ThreadFilter::default(),
            None,
            None,
            10,
        )
        .unwrap();
    assert_eq!(sent.threads.len(), 1);
    assert_eq!(sent.threads[0].latest.subject.as_deref(), Some("Sent msg"));

    let drafts = store
        .list_threads(
            mail_model::ThreadScope::UnifiedDrafts,
            &mail_model::ThreadFilter::default(),
            None,
            None,
            10,
        )
        .unwrap();
    assert_eq!(drafts.threads.len(), 1);
    assert_eq!(
        drafts.threads[0].latest.subject.as_deref(),
        Some("Draft msg")
    );

    // Updating Custom mailbox role to 'sent' via trigger makes it appear in UnifiedSent.
    store
        .write_tx(|tx| {
            tx.transaction
                .execute("UPDATE mailbox SET role = 'sent' WHERE id = 4", [])
                .storage()?;
            Ok(())
        })
        .unwrap();
    let sent_after = store
        .list_threads(
            mail_model::ThreadScope::UnifiedSent,
            &mail_model::ThreadFilter::default(),
            None,
            None,
            10,
        )
        .unwrap();
    assert_eq!(
        sent_after
            .threads
            .iter()
            .map(|t| t.latest.subject.as_deref().unwrap())
            .collect::<Vec<_>>(),
        ["Custom msg", "Sent msg"]
    );

    drop(store);
    std::fs::remove_dir_all(&directory).ok();
}

#[test]
fn migration_0058_creates_email_bodystructure_with_cascade_and_lookup() {
    let directory = std::env::temp_dir().join(format!(
        "mail-store-mig58-{}-{}",
        std::process::id(),
        std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .unwrap()
            .as_nanos()
    ));
    std::fs::create_dir_all(&directory).unwrap();
    let path = directory.join("mail.db");

    {
        let connection = Connection::open(&path).unwrap();
        migrate_with(&connection, &MIGRATIONS[..57]).unwrap();
        connection
            .execute_batch(
                r#"INSERT INTO account (id, email, display_name, username, imap_host, imap_port, imap_security, smtp_host, smtp_port, smtp_security, color, created_at)
                     VALUES ('a', 'a@x.org', 'A', 'a', 'h', 993, 'tls', 'h', 465, 'tls', 0, 0);
                   INSERT INTO mailbox (id, account_id, remote_name, name, role)
                     VALUES (1, 'a', 'INBOX', 'INBOX', 'inbox'), (2, 'a', 'Archive', 'Archive', 'archive');
                   INSERT INTO thread (id, account_id, root) VALUES (1, 'a', 't1'), (2, 'a', 't2');
                   INSERT INTO email (id, account_id, thread_id, subject, from_json, to_json, cc_json, reply_to_json, received_at, size)
                     VALUES
                       (100, 'a', 1, 'Large email', '[]', '[]', '[]', '[]', 2000, 262144),
                       (101, 'a', 2, 'Shared email', '[]', '[]', '[]', '[]', 3000, 196608);
                   INSERT INTO email_mailbox (mailbox_id, email_id, uid)
                     VALUES (1, 100, 10), (1, 101, 11), (2, 101, 21);"#,
            )
            .unwrap();
    }

    let store = Store::open(&path).unwrap();
    {
        let conn = store.read();
        let version: i64 = conn
            .query_row("PRAGMA user_version", [], |row| row.get(0))
            .unwrap();
        assert!(version >= 58, "expected user_version >= 58, got {version}");
    }

    // Pre-migration emails have no persisted bodystructure row.
    let (remote, uid, size, parts) = store
        .fetch_location_with_size_and_bodystructure(100)
        .unwrap();
    assert_eq!(remote, "INBOX");
    assert_eq!(uid, 10);
    assert_eq!(size, 262_144);
    assert_eq!(parts, None);

    let sample_parts = vec![
        mail_model::BodyPart {
            section: "1".into(),
            transfer_encoding: "7bit".into(),
            mime_type: "text/plain".into(),
            charset: Some("utf-8".into()),
            disposition: None,
            filename: None,
            content_id: None,
            octets: 24,
            is_attachment: false,
        },
        mail_model::BodyPart {
            section: "2".into(),
            transfer_encoding: "base64".into(),
            mime_type: "application/pdf".into(),
            charset: None,
            disposition: Some("attachment".into()),
            filename: Some("invoice.pdf".into()),
            content_id: None,
            octets: 200_000,
            is_attachment: true,
        },
    ];

    // Batch persist by UID and read back alongside location and size.
    store
        .save_bodystructures_for_uids(1, &[(10, sample_parts.clone()), (11, sample_parts.clone())])
        .unwrap();
    let (_, _, _, loaded) = store
        .fetch_location_with_size_and_bodystructure(100)
        .unwrap();
    assert_eq!(loaded.as_ref(), Some(&sample_parts));
    assert_eq!(
        store.bodystructure(101).unwrap(),
        Some(sample_parts.clone())
    );

    // Deleting a single bodystructure clears only that email.
    store.delete_bodystructure(100).unwrap();
    assert_eq!(store.bodystructure(100).unwrap(), None);
    assert_eq!(
        store.bodystructure(101).unwrap(),
        Some(sample_parts.clone())
    );

    // Re-save for 100 and verify ON DELETE CASCADE cleans up email_bodystructure when email is removed.
    store.save_bodystructure(100, &sample_parts).unwrap();
    assert_eq!(
        store.bodystructure(100).unwrap(),
        Some(sample_parts.clone())
    );
    store.remove_uids(1, &[10]).unwrap();
    assert_eq!(store.bodystructure(100).unwrap(), None);

    // clear_mailbox_bodystructures clears rows even for emails still linked to another mailbox.
    store.clear_mailbox_bodystructures(1).unwrap();
    assert_eq!(store.bodystructure(101).unwrap(), None);

    drop(store);
    std::fs::remove_dir_all(&directory).ok();
}

#[test]
fn migration_0059_backfills_email_mailbox_denormalized_columns_and_creates_indexes() {
    let directory = std::env::temp_dir().join(format!("mail-store-mig59-{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&directory);
    std::fs::create_dir_all(&directory).unwrap();
    let path = directory.join("mail.db");

    {
        let connection = Connection::open(&path).unwrap();
        migrate_with(&connection, &MIGRATIONS[..56]).unwrap();
        connection
            .execute_batch(
                r#"INSERT INTO account (id, email, display_name, username, imap_host, imap_port, imap_security, smtp_host, smtp_port, smtp_security, color, created_at)
                     VALUES ('a', 'a@x.org', 'A', 'a', 'h', 993, 'tls', 'h', 465, 'tls', 0, 0);
                   INSERT INTO mailbox (id, account_id, remote_name, name, role) VALUES
                     (1, 'a', 'INBOX', 'INBOX', 'inbox'),
                     (2, 'a', 'Archive', 'Archive', 'archive');
                   INSERT INTO thread (id, account_id, root, is_muted) VALUES
                     (1, 'a', 't1', 0),
                     (2, 'a', 't2', 1),
                     (3, 'a', 't3', 0),
                     (4, 'a', 't4', 0),
                     (5, 'a', 't5', 0);
                   INSERT INTO email (id, account_id, thread_id, subject, from_json, to_json, cc_json, reply_to_json, received_at) VALUES
                     (10, 'a', 1, 'Pinned with mt.pinned_at', '[]', '[]', '[]', '[]', 1000),
                     (11, 'a', 2, 'Muted', '[]', '[]', '[]', '[]', 2000),
                     (12, 'a', 3, 'Snoozed', '[]', '[]', '[]', '[]', 3000),
                     (13, 'a', 4, 'Surfaced reminder', '[]', '[]', '[]', '[]', 4000),
                     (14, 'a', 5, 'Pinned fallback received_at', '[]', '[]', '[]', '[]', 5000);
                   INSERT INTO reminder (email_id, remind_at, surfaced_at, kind, cancel_on_reply) VALUES
                     (12, 9000, NULL, 'snooze', 0),
                     (13, 8500, 8600, 'snooze', 0);
                   INSERT INTO email_mailbox (mailbox_id, email_id, uid, is_pinned) VALUES
                     (1, 10, 1, 1),
                     (1, 11, 2, 0),
                     (2, 11, 3, 0),
                     (1, 12, 4, 0),
                     (1, 13, 5, 0),
                     (1, 14, 6, 1);
                   INSERT INTO mailbox_thread (mailbox_id, thread_id, account_id, unified, latest_email_id, last_received_at, message_count, unread_count, is_flagged, is_pinned, pinned_at, is_muted, has_attachment, category) VALUES
                     (1, 1, 'a', 1, 10, 1000, 1, 0, 0, 1, 7777, 0, 0, 0),
                     (1, 2, 'a', 1, 11, 2000, 1, 0, 0, 0, NULL, 1, 0, 0),
                     (2, 2, 'a', 0, 11, 2000, 1, 0, 0, 0, NULL, 1, 0, 0),
                     (1, 3, 'a', 1, 12, 3000, 1, 0, 0, 0, NULL, 0, 0, 0),
                     (1, 4, 'a', 1, 13, 8500, 1, 0, 0, 0, NULL, 0, 0, 0),
                     (1, 5, 'a', 1, 14, 5000, 1, 0, 0, 1, NULL, 0, 0, 0);"#,
            )
            .unwrap();
    }

    let store = Store::open(&path).unwrap();
    let conn = store.read();

    let row = |mailbox_id: i64, email_id: i64| -> (i64, i64, i64, i64, Option<i64>) {
        conn.query_row(
            "SELECT effective_ts, unified, is_muted, is_snoozed, pinned_at
             FROM email_mailbox
             WHERE mailbox_id = ?1 AND email_id = ?2",
            rusqlite::params![mailbox_id, email_id],
            |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?, r.get(4)?)),
        )
        .unwrap()
    };

    assert_eq!(row(1, 10), (1000, 1, 0, 0, Some(7777)));
    assert_eq!(row(1, 11), (2000, 1, 1, 0, None));
    assert_eq!(row(2, 11), (2000, 0, 1, 0, None));
    assert_eq!(row(1, 12), (3000, 1, 0, 1, None));
    assert_eq!(row(1, 13), (8500, 1, 0, 0, None));
    assert_eq!(row(1, 14), (5000, 1, 0, 0, Some(5000)));

    for expected_index in [
        "email_mailbox_unified_inbox_idx",
        "email_mailbox_by_date_idx",
        "email_mailbox_by_effective_ts_idx",
        "email_mailbox_flagged_by_date_idx",
        "email_mailbox_muted_by_date_idx",
        "email_mailbox_unified_pinned_idx",
        "email_mailbox_mailbox_pinned_idx",
        "email_mailbox_dedup_idx",
    ] {
        let exists: bool = conn
            .query_row(
                "SELECT EXISTS(SELECT 1 FROM sqlite_master WHERE type = 'index' AND name = ?1)",
                [expected_index],
                |r| r.get(0),
            )
            .unwrap();
        assert!(exists, "missing expected index {expected_index}");
    }

    drop(conn);
    drop(store);
    std::fs::remove_dir_all(&directory).ok();
}

#[test]
fn migration_0061_backfills_email_mailbox_role_and_syncs_role_updates() {
    let directory = std::env::temp_dir().join(format!("mail-store-mig61-{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&directory);
    std::fs::create_dir_all(&directory).unwrap();
    let path = directory.join("mail.db");

    {
        let connection = Connection::open(&path).unwrap();
        migrate_with(&connection, &MIGRATIONS[..59]).unwrap();
        connection
            .execute_batch(
                r#"INSERT INTO account (id, email, display_name, username, imap_host, imap_port, imap_security, smtp_host, smtp_port, smtp_security, color, created_at)
                     VALUES ('a', 'a@x.org', 'A', 'a', 'h', 993, 'tls', 'h', 465, 'tls', 0, 0);
                   INSERT INTO mailbox (id, account_id, remote_name, name, role) VALUES
                     (1, 'a', 'INBOX', 'INBOX', 'inbox'),
                     (2, 'a', 'Sent', 'Sent', 'sent'),
                     (3, 'a', 'Drafts', 'Drafts', 'drafts'),
                     (4, 'a', 'Custom', 'Custom', NULL);
                   INSERT INTO thread (id, account_id, root) VALUES
                     (1, 'a', 't1'),
                     (2, 'a', 't2'),
                     (3, 'a', 't3'),
                     (4, 'a', 't4');
                   INSERT INTO email (id, account_id, thread_id, subject, from_json, to_json, cc_json, reply_to_json, received_at)
                     VALUES
                       (10, 'a', 1, 'Inbox msg', '[]', '[]', '[]', '[]', 1000),
                       (20, 'a', 2, 'Sent msg', '[]', '[]', '[]', '[]', 2000),
                       (30, 'a', 3, 'Draft msg', '[]', '[]', '[]', '[]', 3000),
                       (40, 'a', 4, 'Custom msg', '[]', '[]', '[]', '[]', 4000);
                   INSERT INTO email_mailbox (mailbox_id, email_id, uid, effective_ts, unified) VALUES
                     (1, 10, 1, 1000, 1),
                     (2, 20, 2, 2000, 0),
                     (3, 30, 3, 3000, 0),
                     (4, 40, 4, 4000, 0);"#,
            )
            .unwrap();
    }

    let store = Store::open(&path).unwrap();
    {
        let conn = store.read();
        let roles: Vec<(i64, Option<String>)> = conn
            .prepare("SELECT mailbox_id, mailbox_role FROM email_mailbox ORDER BY mailbox_id")
            .unwrap()
            .query_map([], |row| Ok((row.get(0)?, row.get(1)?)))
            .unwrap()
            .collect::<rusqlite::Result<_>>()
            .unwrap();
        assert_eq!(
            roles,
            vec![
                (1, Some("inbox".to_owned())),
                (2, Some("sent".to_owned())),
                (3, Some("drafts".to_owned())),
                (4, None),
            ]
        );

        for expected_index in [
            "email_mailbox_sent_by_date_idx",
            "email_mailbox_sent_by_email_idx",
            "email_mailbox_drafts_by_date_idx",
            "email_mailbox_drafts_by_email_idx",
        ] {
            let exists: bool = conn
                .query_row(
                    "SELECT EXISTS(SELECT 1 FROM sqlite_master WHERE type = 'index' AND name = ?1)",
                    [expected_index],
                    |r| r.get(0),
                )
                .unwrap();
            assert!(exists, "missing expected index {expected_index}");
        }

        let trigger_exists: bool = conn
            .query_row(
                "SELECT EXISTS(SELECT 1 FROM sqlite_master WHERE type = 'trigger' AND name = 'mailbox_after_update_role_email_mailbox')",
                [],
                |r| r.get(0),
            )
            .unwrap();
        assert!(trigger_exists, "missing expected role update trigger");
    }

    let sent = store
        .list_threads_with_grouping(
            mail_model::ThreadScope::UnifiedSent,
            &mail_model::ThreadFilter::default(),
            None,
            None,
            10,
            false,
        )
        .unwrap();
    assert_eq!(sent.threads.len(), 1);
    assert_eq!(sent.threads[0].latest.subject.as_deref(), Some("Sent msg"));

    let drafts = store
        .list_threads_with_grouping(
            mail_model::ThreadScope::UnifiedDrafts,
            &mail_model::ThreadFilter::default(),
            None,
            None,
            10,
            false,
        )
        .unwrap();
    assert_eq!(drafts.threads.len(), 1);
    assert_eq!(
        drafts.threads[0].latest.subject.as_deref(),
        Some("Draft msg")
    );

    // Updating Custom mailbox role to 'sent' via trigger makes it appear in unthreaded UnifiedSent.
    store
        .write_tx(|tx| {
            tx.transaction
                .execute("UPDATE mailbox SET role = 'sent' WHERE id = 4", [])
                .storage()?;
            Ok(())
        })
        .unwrap();
    let sent_after = store
        .list_threads_with_grouping(
            mail_model::ThreadScope::UnifiedSent,
            &mail_model::ThreadFilter::default(),
            None,
            None,
            10,
            false,
        )
        .unwrap();
    assert_eq!(
        sent_after
            .threads
            .iter()
            .map(|t| t.latest.subject.as_deref().unwrap())
            .collect::<Vec<_>>(),
        ["Custom msg", "Sent msg"]
    );

    // Reclassifying Custom mailbox role to 'drafts' moves it to unthreaded UnifiedDrafts.
    store
        .write_tx(|tx| {
            tx.transaction
                .execute("UPDATE mailbox SET role = 'drafts' WHERE id = 4", [])
                .storage()?;
            Ok(())
        })
        .unwrap();
    let drafts_after = store
        .list_threads_with_grouping(
            mail_model::ThreadScope::UnifiedDrafts,
            &mail_model::ThreadFilter::default(),
            None,
            None,
            10,
            false,
        )
        .unwrap();
    assert_eq!(
        drafts_after
            .threads
            .iter()
            .map(|t| t.latest.subject.as_deref().unwrap())
            .collect::<Vec<_>>(),
        ["Custom msg", "Draft msg"]
    );

    // Clearing Custom mailbox role removes it from both Sent and Drafts.
    store
        .write_tx(|tx| {
            tx.transaction
                .execute("UPDATE mailbox SET role = NULL WHERE id = 4", [])
                .storage()?;
            Ok(())
        })
        .unwrap();
    let drafts_final = store
        .list_threads_with_grouping(
            mail_model::ThreadScope::UnifiedDrafts,
            &mail_model::ThreadFilter::default(),
            None,
            None,
            10,
            false,
        )
        .unwrap();
    assert_eq!(
        drafts_final
            .threads
            .iter()
            .map(|t| t.latest.subject.as_deref().unwrap())
            .collect::<Vec<_>>(),
        ["Draft msg"]
    );

    drop(store);
    std::fs::remove_dir_all(&directory).ok();
}

#[test]
fn migration_0060_backfills_sender_sort_key_and_creates_sort_order_indexes() {
    let directory = std::env::temp_dir().join(format!(
        "mail-store-mig61-{}-{}",
        std::process::id(),
        std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .unwrap()
            .as_nanos()
    ));
    let _ = std::fs::remove_dir_all(&directory);
    std::fs::create_dir_all(&directory).unwrap();
    let path = directory.join("mail.db");

    {
        let connection = Connection::open(&path).unwrap();
        migrate_with(&connection, &MIGRATIONS[..59]).unwrap();
        connection
            .execute_batch(
                r#"INSERT INTO account (id, email, display_name, username, imap_host, imap_port, imap_security, smtp_host, smtp_port, smtp_security, color, created_at)
                     VALUES ('a', 'a@x.org', 'A', 'a', 'h', 993, 'tls', 'h', 465, 'tls', 0, 0);
                   INSERT INTO mailbox (id, account_id, remote_name, name, role) VALUES
                     (1, 'a', 'INBOX', 'INBOX', 'inbox');
                   INSERT INTO thread (id, account_id, root) VALUES
                     (1, 'a', 't1'),
                     (2, 'a', 't2'),
                     (3, 'a', 't3'),
                     (4, 'a', 't4');
                   INSERT INTO email (id, account_id, thread_id, subject, from_json, to_json, cc_json, reply_to_json, received_at) VALUES
                     (10, 'a', 1, 'Trimmed name', '[{"name":"  Alice Smith  ","email":"alice@x.org"}]', '[]', '[]', '[]', 1000),
                     (11, 'a', 1, 'Latest reply', '[{"name":"Team: Ops","email":"ops@x.org"}]', '[]', '[]', '[]', 2000),
                     (12, 'a', 2, 'Blank name email fallback', '[{"name":"   ","email":"  BOB@Example.COM  "}]', '[]', '[]', '[]', 3000),
                     (13, 'a', 3, 'No name email fallback', '[{"email":"Charlie@x.org"}]', '[]', '[]', '[]', 4000),
                     (14, 'a', 4, 'Empty sender', '[]', '[]', '[]', '[]', 5000);
                   INSERT INTO email_mailbox (mailbox_id, email_id, uid, effective_ts, unified, is_muted, is_snoozed) VALUES
                     (1, 10, 1, 1000, 1, 0, 0),
                     (1, 11, 2, 2000, 1, 0, 0),
                     (1, 12, 3, 3000, 1, 0, 0),
                     (1, 13, 4, 4000, 1, 0, 0),
                     (1, 14, 5, 5000, 1, 0, 0);
                   INSERT INTO mailbox_thread (mailbox_id, thread_id, account_id, unified, mailbox_role, latest_email_id, last_received_at, message_count, unread_count, is_flagged, is_pinned, is_muted, has_attachment, category) VALUES
                     (1, 1, 'a', 1, 'inbox', 11, 2000, 2, 0, 0, 0, 0, 0, 0),
                     (1, 2, 'a', 1, 'inbox', 12, 3000, 1, 0, 0, 0, 0, 0, 0),
                     (1, 3, 'a', 1, 'inbox', 13, 4000, 1, 0, 0, 0, 0, 0, 0),
                     (1, 4, 'a', 1, 'inbox', 14, 5000, 1, 0, 0, 0, 0, 0, 0);"#,
            )
            .unwrap();
    }

    let store = Store::open(&path).unwrap();
    let conn = store.read();
    let version: i64 = conn
        .query_row("PRAGMA user_version", [], |row| row.get(0))
        .unwrap();
    assert!(version >= 60, "expected user_version >= 60, got {version}");

    let em_key = |email_id: i64| -> String {
        conn.query_row(
            "SELECT sender_sort_key FROM email_mailbox WHERE mailbox_id = 1 AND email_id = ?1",
            [email_id],
            |r| r.get(0),
        )
        .unwrap()
    };
    assert_eq!(em_key(10), "alice smith");
    assert_eq!(em_key(11), "team: ops");
    assert_eq!(em_key(12), "bob@example.com");
    assert_eq!(em_key(13), "charlie@x.org");
    assert_eq!(em_key(14), "");

    let mt_key = |thread_id: i64| -> String {
        conn.query_row(
            "SELECT sender_sort_key FROM mailbox_thread WHERE mailbox_id = 1 AND thread_id = ?1",
            [thread_id],
            |r| r.get(0),
        )
        .unwrap()
    };
    assert_eq!(mt_key(1), "team: ops");
    assert_eq!(mt_key(2), "bob@example.com");
    assert_eq!(mt_key(3), "charlie@x.org");
    assert_eq!(mt_key(4), "");

    for expected_index in [
        "mailbox_thread_unified_flagged",
        "mailbox_thread_mailbox_flagged",
        "mailbox_thread_unified_sender",
        "mailbox_thread_mailbox_sender",
        "email_mailbox_unified_unread_idx",
        "email_mailbox_mailbox_unread_idx",
        "email_mailbox_unified_flagged_idx",
        "email_mailbox_mailbox_flagged_idx",
        "email_mailbox_unified_sender_idx",
        "email_mailbox_mailbox_sender_idx",
    ] {
        let exists: bool = conn
            .query_row(
                "SELECT EXISTS(SELECT 1 FROM sqlite_master WHERE type = 'index' AND name = ?1)",
                [expected_index],
                |r| r.get(0),
            )
            .unwrap();
        assert!(exists, "missing expected index {expected_index}");
    }

    drop(conn);
    drop(store);
    std::fs::remove_dir_all(&directory).ok();
}
