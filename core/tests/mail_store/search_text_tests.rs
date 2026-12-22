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
                     VALUES (10, 'a', 1, 'March Invoice #4821', '[{{"name":"Alice Billing","email":"alice@stripe.com"}}]', '[{{"name":"Me","email":"me@x.org"}}]', '[]', '[]', {mar01}, 'Payment processed', 1, 0, 1, 100),
                            (11, 'a', 2, 'January Invoice #1002', '[{{"name":"Alice Billing","email":"alice@stripe.com"}}]', '[{{"name":"Team","email":"team@x.org"}}]', '[]', '[]', {jan15}, 'Old statement', 0, 1, 0, 90),
                            (12, 'a', 3, 'Summer Flight Receipt', '[{{"name":"Delta Air","email":"receipts@delta.com"}}]', '[{{"name":"Me","email":"me@x.org"}}]', '[]', '[]', {jun10}, 'Boarding pass attached', 1, 1, 0, 110);
                   INSERT INTO email_mailbox (mailbox_id, email_id, uid) VALUES (1, 10, 10), (2, 11, 11), (1, 12, 12);
                   INSERT INTO email_fts (rowid, subject, participants, body)
                     VALUES (100, 'March Invoice #4821', 'Alice Billing alice@stripe.com Me me@x.org', 'Payment processed'),
                            (90, 'January Invoice #1002', 'Alice Billing alice@stripe.com Team team@x.org', 'Old statement'),
                            (110, 'Summer Flight Receipt', 'Delta Air receipts@delta.com Me me@x.org', 'Boarding pass attached');"#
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
