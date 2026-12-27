use super::*;

#[test]
fn text_written_without_spaces_is_indexed_again_once() {
    let directory =
        std::env::temp_dir().join(format!("mail-store-search-text-{}", std::process::id()));
    std::fs::create_dir_all(&directory).unwrap();
    let path = directory.join("mail.db");
    let _ = std::fs::remove_file(&path);
    {
        let connection = Connection::open(&path).unwrap();
        migrate_with(&connection, MIGRATIONS).unwrap();
        connection
                .execute_batch(
                    r#"INSERT INTO account (id, email, display_name, username, imap_host, imap_port, imap_security, smtp_host, smtp_port, smtp_security, color, created_at)
                         VALUES ('a', 'a@x.org', 'A', 'a', 'h', 993, 'tls', 'h', 465, 'tls', 0, 0);
                       INSERT INTO mailbox (id, account_id, remote_name, name) VALUES (1, 'a', 'INBOX', 'Inbox');
                       INSERT INTO thread (id, account_id, root) VALUES (1, 'a', 'r@x');
                       INSERT INTO email (id, account_id, thread_id, subject, from_json, to_json, cc_json, reply_to_json, received_at, preview, search_key)
                         VALUES (7, 'a', 1, '会議のお知らせ', '[{"name":"山田太郎","email":"y@x.jp"}]', '[]', '[]', '[]', 1000, '明日は10時です', 70),
                                (8, 'a', 1, 'Facture', '[]', '[]', '[]', '[]', 2000, 'Bonjour', 80);
                       INSERT INTO email_mailbox (mailbox_id, email_id, uid) VALUES (1, 7, 7), (1, 8, 8);
                       INSERT INTO email_fts (rowid, subject, participants, body)
                         VALUES (70, '会議のお知らせ', '山田太郎 y@x.jp', '明日は10時です'), (80, 'Facture', '', 'Bonjour');"#,
                )
                .unwrap();
    }
    let store = Store::open(&path).unwrap();
    assert!(store.search("お知らせ", 10, &[]).unwrap().is_empty());
    while store.index_text_without_spaces().unwrap() {}
    assert!(!store.index_text_without_spaces().unwrap());
    assert_eq!(store.search("お知らせ", 10, &[]).unwrap()[0].email.id, 7);
    assert_eq!(store.search("太郎", 10, &[]).unwrap()[0].email.id, 7);
    assert_eq!(store.search("10時", 10, &[]).unwrap()[0].email.id, 7);
    assert_eq!(store.search("factu", 10, &[]).unwrap()[0].email.id, 8);
    std::fs::remove_dir_all(&directory).ok();
}

#[test]
fn structured_search_operators_filter_local_emails_accurately() {
    let directory = std::env::temp_dir().join(format!(
        "mail-store-search-operators-{}",
        std::process::id()
    ));
    std::fs::create_dir_all(&directory).unwrap();
    let path = directory.join("mail.db");
    let _ = std::fs::remove_file(&path);
    let jan15 = mail_model::SearchDate::parse("2026-01-15")
        .unwrap()
        .to_utc_millis();
    let mar01 = mail_model::SearchDate::parse("2026-03-01")
        .unwrap()
        .to_utc_millis();
    let jun10 = mail_model::SearchDate::parse("2026-06-10")
        .unwrap()
        .to_utc_millis();
    let mar01_key = (mar01 << 20) | 10;
    let jan15_key = (jan15 << 20) | 11;
    let jun10_key = (jun10 << 20) | 12;
    {
        let connection = Connection::open(&path).unwrap();
        migrate_with(&connection, MIGRATIONS).unwrap();
        connection
            .execute_batch(&format!(
                r#"INSERT INTO account (id, email, display_name, username, imap_host, imap_port, imap_security, smtp_host, smtp_port, smtp_security, color, created_at)
                     VALUES ('a', 'me@x.org', 'Me', 'me', 'h', 993, 'tls', 'h', 465, 'tls', 0, 0);
                   INSERT INTO mailbox (id, account_id, remote_name, name, role)
                     VALUES (1, 'a', 'INBOX', 'Inbox', 'inbox'),
                            (2, 'a', 'Archive', 'Archive', 'archive');
                   INSERT INTO thread (id, account_id, root) VALUES (1, 'a', 't1'), (2, 'a', 't2'), (3, 'a', 't3');
                   INSERT INTO email (id, account_id, thread_id, subject, from_json, to_json, cc_json, reply_to_json, received_at, preview, has_attachment, is_seen, is_flagged, search_key)
                     VALUES (10, 'a', 1, 'March Invoice #4821', '[{{"name":"Alice Billing","email":"alice@stripe.com"}}]', '[{{"name":"Me","email":"me@x.org"}}]', '[]', '[]', {mar01}, 'Payment processed', 1, 0, 1, {mar01_key}),
                            (11, 'a', 2, 'January Invoice #1002', '[{{"name":"Alice Billing","email":"alice@stripe.com"}}]', '[{{"name":"Team","email":"team@x.org"}}]', '[]', '[]', {jan15}, 'Old statement', 0, 1, 0, {jan15_key}),
                            (12, 'a', 3, 'Summer Flight Receipt', '[{{"name":"Delta Air","email":"receipts@delta.com"}}]', '[{{"name":"Me","email":"me@x.org"}}]', '[]', '[]', {jun10}, 'Boarding pass attached', 1, 1, 0, {jun10_key});
                   INSERT INTO email_mailbox (mailbox_id, email_id, uid) VALUES (1, 10, 10), (2, 11, 11), (1, 12, 12);
                   INSERT INTO email_fts (rowid, subject, participants, body)
                     VALUES ({mar01_key}, 'March Invoice #4821', 'Alice Billing alice@stripe.com Me me@x.org', 'Payment processed'),
                            ({jan15_key}, 'January Invoice #1002', 'Alice Billing alice@stripe.com Team team@x.org', 'Old statement'),
                            ({jun10_key}, 'Summer Flight Receipt', 'Delta Air receipts@delta.com Me me@x.org', 'Boarding pass attached');"#
            ))
            .unwrap();
    }
    let store = Store::open(&path).unwrap();

    // Combined from: + has:attachment + free text
    let hits = store
        .search("invoice from:alice has:attachment", 20, &[])
        .unwrap();
    assert_eq!(hits.len(), 1);
    assert_eq!(hits[0].email.id, 10);

    // Operator-only queries (no free text)
    let unread = store.search("is:unread", 20, &[]).unwrap();
    assert_eq!(unread.len(), 1);
    assert_eq!(unread[0].email.id, 10);

    let starred = store.search("is:starred", 20, &[]).unwrap();
    assert_eq!(starred.len(), 1);
    assert_eq!(starred[0].email.id, 10);

    let to_team = store.search("to:team@x.org", 20, &[]).unwrap();
    assert_eq!(to_team.len(), 1);
    assert_eq!(to_team[0].email.id, 11);

    // Date range filters
    let after_feb = store.search("after:2026-02-01", 20, &[]).unwrap();
    assert_eq!(
        after_feb.iter().map(|h| h.email.id).collect::<Vec<_>>(),
        vec![12, 10]
    );

    let between = store
        .search("after:2026-02-01 before:2026-05-01", 20, &[])
        .unwrap();
    assert_eq!(between.len(), 1);
    assert_eq!(between[0].email.id, 10);

    // Mailbox scope combined with operator-only query
    let archive_only = store.search("from:alice", 20, &[2]).unwrap();
    assert_eq!(archive_only.len(), 1);
    assert_eq!(archive_only[0].email.id, 11);
    assert_eq!(archive_only[0].mailbox_id, 2);

    std::fs::remove_dir_all(&directory).ok();
}

#[test]
fn search_query_plans_evaluate_hit_mailbox_once_and_use_partial_and_date_indexes() {
    let (store, dir) = crate::test_support::store();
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

    let base_ts = mail_model::SearchDate::parse("2026-01-01")
        .unwrap()
        .to_utc_millis();
    let batch: Vec<mail_model::FetchedMessage> = (1..=200u32)
        .map(|i| mail_model::FetchedMessage {
            uid: i,
            flags: mail_model::Flags {
                seen: i % 10 != 0,
                flagged: i % 20 == 0,
                ..Default::default()
            },
            internal_date: Some(base_ts + i64::from(i) * 86_400_000),
            size: 100,
            headers: mail_model::ParsedHeaders {
                message_id: Some(format!("<msg-{i}@x.org>")),
                subject: Some(format!("recrutement lancement #{i}")),
                has_attachment: i % 15 == 0,
                ..Default::default()
            },
        })
        .collect();
    store.insert_messages("alice", inbox, &batch).unwrap();

    let conn = store.read();
    let explain = |query: &str, mailbox_ids: &[i64]| -> Vec<String> {
        let (sql, values) = emails::build_search_query(query, 50, mailbox_ids, false).unwrap();
        let mut stmt = conn.prepare(&format!("EXPLAIN QUERY PLAN {sql}")).unwrap();
        stmt.query_map(rusqlite::params_from_iter(values), |row| {
            row.get::<_, String>(3)
        })
        .unwrap()
        .map(|r| r.unwrap())
        .collect()
    };

    let count_hit_mailbox_subqueries = |plan: &[String]| -> usize {
        plan.iter()
            .filter(|line| line.contains("CORRELATED SCALAR SUBQUERY"))
            .count()
    };

    for (label, query, scope) in [
        ("fts unscoped", "recru lanc", &[][..]),
        ("fts scoped", "recru lanc", &[inbox][..]),
        ("is:starred", "is:starred", &[][..]),
        ("has:attachment", "has:attachment", &[][..]),
        ("is:unread", "is:unread", &[][..]),
        ("date range", "after:2026-02-01 before:2026-05-01", &[][..]),
    ] {
        let plan = explain(query, scope);
        let joined = plan.join("\n");
        let correlated_count = count_hit_mailbox_subqueries(&plan);
        assert_eq!(
            correlated_count, 1,
            "{label}: expected 1 CORRELATED SCALAR SUBQUERY for hit_mailbox_id, got {correlated_count}:\n{joined}"
        );
        assert!(
            plan.iter().any(|line| line.contains("MATERIALIZE matched")),
            "{label}: expected MATERIALIZE matched CTE, got:\n{joined}"
        );
    }

    let starred_plan = explain("is:starred", &[]);
    assert!(
        starred_plan
            .iter()
            .any(|line| line.contains("email_flagged_by_search_key")),
        "is:starred should use email_flagged_by_search_key, got:\n{}",
        starred_plan.join("\n")
    );

    let attachment_plan = explain("has:attachment", &[]);
    assert!(
        attachment_plan
            .iter()
            .any(|line| line.contains("email_attachment_by_search_key")),
        "has:attachment should use email_attachment_by_search_key, got:\n{}",
        attachment_plan.join("\n")
    );

    let unread_plan = explain("is:unread", &[]);
    assert!(
        unread_plan
            .iter()
            .any(|line| line.contains("email_unread_by_search_key")),
        "is:unread should use email_unread_by_search_key, got:\n{}",
        unread_plan.join("\n")
    );

    let date_plan = explain("after:2026-02-01 before:2026-05-01", &[]);
    assert!(
        date_plan.iter().any(|line| line
            .contains("SEARCH e USING INDEX email_by_search_key (search_key>? AND search_key<?)")),
        "date range should seek email_by_search_key, got:\n{}",
        date_plan.join("\n")
    );

    drop(conn);
    drop(store);
    std::fs::remove_dir_all(&dir).ok();
}

#[test]
fn migration_0035_rebuilds_fts5_with_prefixes_and_resets_cjk_reindex() {
    let directory = std::env::temp_dir().join(format!("mail-store-mig35-{}", std::process::id()));
    std::fs::create_dir_all(&directory).unwrap();
    let path = directory.join("mail.db");
    let _ = std::fs::remove_file(&path);
    let ts = mail_model::SearchDate::parse("2026-03-10")
        .unwrap()
        .to_utc_millis();
    let key_cjk = (ts << 20) | 7;
    let key_latin = ((ts + 1_000) << 20) | 8;
    {
        let connection = Connection::open(&path).unwrap();
        migrate_with(&connection, &MIGRATIONS[..34]).unwrap();
        connection
            .execute_batch(&format!(
                r#"INSERT INTO account (id, email, display_name, username, imap_host, imap_port, imap_security, smtp_host, smtp_port, smtp_security, color, created_at)
                     VALUES ('a', 'a@x.org', 'A', 'a', 'h', 993, 'tls', 'h', 465, 'tls', 0, 0);
                   INSERT INTO mailbox (id, account_id, remote_name, name, role) VALUES (1, 'a', 'INBOX', 'Inbox', 'inbox');
                   INSERT INTO thread (id, account_id, root) VALUES (1, 'a', 'r@x');
                   INSERT INTO email (id, account_id, thread_id, subject, from_json, to_json, cc_json, reply_to_json, received_at, preview, search_key)
                     VALUES (7, 'a', 1, '会議のお知らせ', '[{{"name":"山田太郎","email":"y@x.jp"}}]', '[]', '[]', '[]', {ts}, '明日は10時です', {key_cjk}),
                            (8, 'a', 1, 'Facture', '[]', '[]', '[]', '[]', {}, 'Bonjour', {key_latin});
                   INSERT INTO email_mailbox (mailbox_id, email_id, uid) VALUES (1, 7, 7), (1, 8, 8);
                   INSERT INTO store_setting (key, value) VALUES ('search_text', {})
                     ON CONFLICT (key) DO UPDATE SET value = excluded.value;"#,
                ts + 1_000,
                i64::MAX
            ))
            .unwrap();
        migrate_with(&connection, &MIGRATIONS[..35]).unwrap();
        let fts_sql: String = connection
            .query_row(
                "SELECT sql FROM sqlite_master WHERE type = 'table' AND name = 'email_fts'",
                [],
                |row| row.get(0),
            )
            .unwrap();
        assert!(
            fts_sql.contains("prefix = '2 3 4 5'"),
            "expected prefix option on email_fts after migration 35, got: {fts_sql}"
        );
        for index_name in [
            "email_flagged_by_search_key",
            "email_attachment_by_search_key",
            "email_unread_by_search_key",
        ] {
            let exists: bool = connection
                .query_row(
                    "SELECT EXISTS(SELECT 1 FROM sqlite_master WHERE type = 'index' AND name = ?1)",
                    [index_name],
                    |row| row.get(0),
                )
                .unwrap();
            assert!(exists, "missing expected index {index_name}");
        }
        let remaining_setting: i64 = connection
            .query_row(
                "SELECT COUNT(*) FROM store_setting WHERE key = 'search_text'",
                [],
                |row| row.get(0),
            )
            .unwrap();
        assert_eq!(remaining_setting, 0);
    }

    let store = Store::open(&path).unwrap();

    // Backfilled Latin row is immediately searchable by prefix.
    assert_eq!(store.search("factu", 10, &[]).unwrap()[0].email.id, 8);

    // store_setting 'search_text' was cleared so CJK text is re-indexed cleanly.
    while store.index_text_without_spaces().unwrap() {}
    assert_eq!(store.search("お知らせ", 10, &[]).unwrap()[0].email.id, 7);

    // email_after_delete trigger removes deleted emails from email_fts.
    store.remove_uids(1, &[8]).unwrap();
    assert!(store.search("factu", 10, &[]).unwrap().is_empty());

    drop(store);
    std::fs::remove_dir_all(&directory).ok();
}

#[test]
fn migration_0040_removes_fts5_prefix_indexes_and_resets_cjk_reindex() {
    let directory = std::env::temp_dir().join(format!("mail-store-mig40-{}", std::process::id()));
    std::fs::create_dir_all(&directory).unwrap();
    let path = directory.join("mail.db");
    let _ = std::fs::remove_file(&path);
    let ts = mail_model::SearchDate::parse("2026-03-10")
        .unwrap()
        .to_utc_millis();
    let key_cjk = (ts << 20) | 7;
    let key_latin = ((ts + 1_000) << 20) | 8;
    {
        let connection = Connection::open(&path).unwrap();
        migrate_with(&connection, &MIGRATIONS[..39]).unwrap();
        let pre_fts_sql: String = connection
            .query_row(
                "SELECT sql FROM sqlite_master WHERE type = 'table' AND name = 'email_fts'",
                [],
                |row| row.get(0),
            )
            .unwrap();
        assert!(
            pre_fts_sql.contains("prefix = '2 3 4 5'"),
            "expected prefix option before migration 40, got: {pre_fts_sql}"
        );
        connection
            .execute_batch(&format!(
                r#"INSERT INTO account (id, email, display_name, username, imap_host, imap_port, imap_security, smtp_host, smtp_port, smtp_security, color, created_at)
                     VALUES ('a', 'a@x.org', 'A', 'a', 'h', 993, 'tls', 'h', 465, 'tls', 0, 0);
                   INSERT INTO mailbox (id, account_id, remote_name, name, role) VALUES (1, 'a', 'INBOX', 'Inbox', 'inbox');
                   INSERT INTO thread (id, account_id, root) VALUES (1, 'a', 'r@x');
                   INSERT INTO email (id, account_id, thread_id, subject, from_json, to_json, cc_json, reply_to_json, received_at, preview, search_key)
                     VALUES (7, 'a', 1, '会議のお知らせ', '[{{"name":"山田太郎","email":"y@x.jp"}}]', '[]', '[]', '[]', {ts}, '明日は10時です', {key_cjk}),
                            (8, 'a', 1, 'Facture', '[]', '[]', '[]', '[]', {}, 'Bonjour', {key_latin});
                   INSERT INTO email_body (email_id, html, text, attachments_json, has_remote_content)
                     VALUES (8, '<p>Detailed quarterly statement</p>', 'Detailed quarterly statement', '[]', 0);
                   INSERT INTO email_mailbox (mailbox_id, email_id, uid) VALUES (1, 7, 7), (1, 8, 8);
                   INSERT INTO store_setting (key, value) VALUES ('search_text', {})
                     ON CONFLICT (key) DO UPDATE SET value = excluded.value;"#,
                ts + 1_000,
                i64::MAX
            ))
            .unwrap();
    }

    let store = Store::open(&path).unwrap();
    {
        let conn = store.read();
        let fts_sql: String = conn
            .query_row(
                "SELECT sql FROM sqlite_master WHERE type = 'table' AND name = 'email_fts'",
                [],
                |row| row.get(0),
            )
            .unwrap();
        assert!(
            !fts_sql.contains("prefix"),
            "expected email_fts to omit prefix option after migration 40, got: {fts_sql}"
        );
        assert!(
            fts_sql.contains("content = ''")
                && fts_sql.contains("contentless_delete = 1")
                && fts_sql.contains("unicode61 remove_diacritics 2"),
            "unexpected email_fts definition after migration 40: {fts_sql}"
        );
        for index_name in [
            "email_flagged_by_search_key",
            "email_attachment_by_search_key",
            "email_unread_by_search_key",
        ] {
            let exists: bool = conn
                .query_row(
                    "SELECT EXISTS(SELECT 1 FROM sqlite_master WHERE type = 'index' AND name = ?1)",
                    [index_name],
                    |row| row.get(0),
                )
                .unwrap();
            assert!(exists, "missing expected index {index_name}");
        }
    }

    // Backfilled Latin row (subject and email_body.text) is immediately searchable by prefix.
    assert_eq!(store.search("factu", 10, &[]).unwrap()[0].email.id, 8);
    assert_eq!(store.search("quart", 10, &[]).unwrap()[0].email.id, 8);

    // store_setting 'search_text' was cleared so CJK text is re-indexed cleanly.
    while store.index_text_without_spaces().unwrap() {}
    assert_eq!(store.search("お知らせ", 10, &[]).unwrap()[0].email.id, 7);
    assert_eq!(store.search("太郎", 10, &[]).unwrap()[0].email.id, 7);

    // email_after_delete trigger removes deleted emails from email_fts.
    store.remove_uids(1, &[8]).unwrap();
    assert!(store.search("factu", 10, &[]).unwrap().is_empty());

    drop(store);
    std::fs::remove_dir_all(&directory).ok();
}

#[test]
fn date_range_search_handles_pre_1970_negative_timestamps() {
    let (store, dir) = crate::test_support::store();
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

    let ts_1969 = -14_169_600_000i64; // 1969-07-20T00:00:00Z
    let ts_1971 = mail_model::SearchDate::parse("1971-03-15")
        .unwrap()
        .to_utc_millis();

    store
        .insert_messages(
            "alice",
            inbox,
            &[
                mail_model::FetchedMessage {
                    uid: 1,
                    flags: mail_model::Flags::default(),
                    internal_date: Some(ts_1969),
                    size: 10,
                    headers: mail_model::ParsedHeaders {
                        message_id: Some("<apollo@x.org>".into()),
                        subject: Some("Apollo 11".into()),
                        ..Default::default()
                    },
                },
                mail_model::FetchedMessage {
                    uid: 2,
                    flags: mail_model::Flags::default(),
                    internal_date: Some(ts_1971),
                    size: 10,
                    headers: mail_model::ParsedHeaders {
                        message_id: Some("<1971@x.org>".into()),
                        subject: Some("Post epoch".into()),
                        ..Default::default()
                    },
                },
            ],
        )
        .unwrap();

    let before_1970 = store.search("before:1970-01-01", 10, &[]).unwrap();
    assert_eq!(before_1970.len(), 1);
    assert_eq!(before_1970[0].email.subject.as_deref(), Some("Apollo 11"));

    let after_1970 = store.search("after:1970-01-01", 10, &[]).unwrap();
    assert_eq!(after_1970.len(), 1);
    assert_eq!(after_1970[0].email.subject.as_deref(), Some("Post epoch"));

    // Far-future date (> 2248) must not overflow `millis << 20` and falls back to `received_at`.
    let before_2500 = store.search("before:2500-01-01", 10, &[]).unwrap();
    assert_eq!(before_2500.len(), 2);
    let after_2500 = store.search("after:2500-01-01", 10, &[]).unwrap();
    assert!(after_2500.is_empty());

    drop(store);
    std::fs::remove_dir_all(&dir).ok();
}
