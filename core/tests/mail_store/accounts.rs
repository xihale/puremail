use mail_model::{Authentication, Security, ServerConfig, ServerEndpoint};

use super::ACCOUNT_COLOR_COUNT;

use crate::test_support::{account, store};

#[test]
fn an_address_is_known_whatever_its_case() {
    let (store, directory) = store();
    store.insert_account(&account("alice")).unwrap();
    assert!(store.has_account_for("ALICE@example.com").unwrap());
    assert!(!store.has_account_for("bob@example.com").unwrap());
    std::fs::remove_dir_all(directory).ok();
}

#[test]
fn an_account_keeps_its_oauth_server() {
    let (store, directory) = store();
    let mut server = account("s");
    server.authentication = Authentication::Server;
    server.oauth_server = Some(mail_model::OAuthServer {
        issuer: "https://mail.example.org".into(),
        authorization_endpoint: "https://mail.example.org/login".into(),
        token_endpoint: "https://mail.example.org/auth/token".into(),
        client_id: "swc1.abc".into(),
    });
    store.insert_account(&server).unwrap();
    store.insert_account(&account("p")).unwrap();
    let stored = store.account("s").unwrap();
    assert_eq!(stored.authentication, Authentication::Server);
    assert_eq!(stored.oauth_server, server.oauth_server);
    assert_eq!(store.account("p").unwrap().oauth_server, None);
    std::fs::remove_dir_all(directory).ok();
}

#[test]
fn an_account_keeps_its_outgoing_username() {
    let (store, directory) = store();
    let mut separate = account("s");
    separate.smtp_username = Some("s-smtp".into());
    store.insert_account(&separate).unwrap();
    store.insert_account(&account("p")).unwrap();
    assert_eq!(
        store.account("s").unwrap().smtp_username.as_deref(),
        Some("s-smtp")
    );
    assert_eq!(store.account("p").unwrap().smtp_username, None);
    std::fs::remove_dir_all(directory).ok();
}

#[test]
fn an_account_keeps_how_it_signs_in() {
    let (store, directory) = store();
    let mut microsoft = account("m");
    microsoft.authentication = Authentication::Microsoft;
    store.insert_account(&microsoft).unwrap();
    store.insert_account(&account("p")).unwrap();
    assert_eq!(
        store.account("m").unwrap().authentication,
        Authentication::Microsoft
    );
    assert_eq!(
        store.account("p").unwrap().authentication,
        Authentication::Password
    );
    std::fs::remove_dir_all(directory).ok();
}

#[test]
fn a_new_account_gets_a_color_no_other_account_has() {
    let (store, directory) = store();
    for index in 0..ACCOUNT_COLOR_COUNT {
        let color = store.next_account_color().unwrap();
        assert!(color < ACCOUNT_COLOR_COUNT);
        let mut next = account(&format!("a{index}"));
        next.color = color;
        store.insert_account(&next).unwrap();
    }
    let mut colors: Vec<u32> = store
        .list_accounts()
        .unwrap()
        .iter()
        .map(|account| account.color)
        .collect();
    colors.sort();
    assert_eq!(colors, (0..ACCOUNT_COLOR_COUNT).collect::<Vec<_>>());
    std::fs::remove_dir_all(directory).ok();
}

#[test]
fn a_removed_account_gives_its_color_back() {
    let (store, directory) = store();
    for index in 0..ACCOUNT_COLOR_COUNT {
        let mut next = account(&format!("a{index}"));
        next.color = index;
        store.insert_account(&next).unwrap();
    }
    store.delete_account("a5").unwrap();
    assert_eq!(store.next_account_color().unwrap(), 5);
    std::fs::remove_dir_all(directory).ok();
}

#[test]
fn an_account_keeps_the_color_chosen_for_it() {
    let (store, directory) = store();
    store.insert_account(&account("a")).unwrap();
    store.set_account_color("a", 7).unwrap();
    assert_eq!(store.account("a").unwrap().color, 7);
    store
        .set_account_color("a", ACCOUNT_COLOR_COUNT + 2)
        .unwrap();
    assert_eq!(store.account("a").unwrap().color, 2);
    std::fs::remove_dir_all(directory).ok();
}

#[test]
fn an_account_takes_new_server_settings() {
    let (store, directory) = store();
    store.insert_account(&account("a")).unwrap();
    let servers = ServerConfig {
        imap: ServerEndpoint {
            host: "mail.example.org".into(),
            port: 143,
            security: Security::StartTls,
        },
        smtp: ServerEndpoint {
            host: "smtp.example.org".into(),
            port: 587,
            security: Security::StartTls,
        },
        username: "a@example.org".into(),
        smtp_username: Some("a-smtp".into()),
    };
    store.update_servers("a", &servers).unwrap();
    let stored = store.account("a").unwrap();
    assert_eq!(stored.imap, servers.imap);
    assert_eq!(stored.smtp, servers.smtp);
    assert_eq!(stored.username, "a@example.org");
    assert_eq!(stored.smtp_username.as_deref(), Some("a-smtp"));
    assert_eq!(stored.email, "a@example.com");
    std::fs::remove_dir_all(directory).ok();
}

fn legacy_advance_notified(
    connection: &rusqlite::Connection,
    account_id: &str,
    now: i64,
) -> (i64, i64) {
    connection
        .execute(
            "UPDATE account SET
               notified_until = max(notified_until, coalesce((
                 SELECT max(e.received_at) FROM email e
                 JOIN email_mailbox em ON em.email_id = e.id
                 JOIN mailbox m ON m.id = em.mailbox_id
                 WHERE m.account_id = ?1 AND m.role = 'inbox' AND e.received_at <= ?2), 0)),
               notified_email_id = max(notified_email_id, coalesce((
                 SELECT max(e.id) FROM email e
                 JOIN email_mailbox em ON em.email_id = e.id
                 JOIN mailbox m ON m.id = em.mailbox_id
                 WHERE m.account_id = ?1 AND m.role = 'inbox'), 0))
             WHERE id = ?1",
            rusqlite::params![account_id, now],
        )
        .unwrap();
    connection
        .query_row(
            "SELECT notified_until, notified_email_id FROM account WHERE id = ?1",
            [account_id],
            |row| Ok((row.get(0)?, row.get(1)?)),
        )
        .unwrap()
}

fn seed_mailbox(
    store: &crate::Store,
    account_id: &str,
    remote_name: &str,
    role: Option<&str>,
) -> i64 {
    store
        .write(|tx| {
            tx.execute(
                "INSERT INTO mailbox (account_id, remote_name, name, role) VALUES (?1, ?2, ?2, ?3)",
                rusqlite::params![account_id, remote_name, role],
            )
            .unwrap();
            Ok(tx.last_insert_rowid())
        })
        .unwrap()
}

fn seed_email(
    store: &crate::Store,
    account_id: &str,
    mailbox_id: i64,
    uid: u32,
    received_at: i64,
) -> i64 {
    store
        .write(|tx| {
            tx.execute(
                "INSERT INTO thread (account_id, root) VALUES (?1, ?2)",
                rusqlite::params![account_id, format!("t-{mailbox_id}-{uid}")],
            )
            .unwrap();
            let thread_id = tx.last_insert_rowid();
            tx.execute(
                "INSERT INTO email
                   (account_id, thread_id, subject, from_json, to_json, cc_json, reply_to_json, received_at)
                 VALUES (?1, ?2, 's', '[]', '[]', '[]', '[]', ?3)",
                rusqlite::params![account_id, thread_id, received_at],
            )
            .unwrap();
            let email_id = tx.last_insert_rowid();
            tx.execute(
                "INSERT INTO email_mailbox (mailbox_id, email_id, uid) VALUES (?1, ?2, ?3)",
                rusqlite::params![mailbox_id, email_id, uid],
            )
            .unwrap();
            Ok(email_id)
        })
        .unwrap()
}

#[test]
fn advance_notified_handles_empty_negative_non_inbox_future_multi_inbox_and_steady_state() {
    let (store, directory) = store();
    store.insert_account(&account("a")).unwrap();
    let now = mail_model::now_millis();

    // Non-existent account is a no-op.
    store.advance_notified_until("missing").unwrap();

    // Empty inbox with negative stored watermarks floors both to 0.
    let inbox1 = seed_mailbox(&store, "a", "INBOX", Some("inbox"));
    let sent = seed_mailbox(&store, "a", "Sent", Some("sent"));
    store
        .write(|tx| {
            tx.execute(
                "UPDATE account SET notified_until = -10, notified_email_id = -5 WHERE id = 'a'",
                [],
            )
            .unwrap();
            Ok(())
        })
        .unwrap();
    store.advance_notified_until("a").unwrap();
    assert_eq!(store.notified_until("a").unwrap(), (0, 0));

    // Non-inbox mail must not advance either watermark.
    seed_email(&store, "a", sent, 1, now - 10_000);
    store.advance_notified_until("a").unwrap();
    assert_eq!(store.notified_until("a").unwrap(), (0, 0));

    // Normal inbox mail advances both watermarks.
    let e1 = seed_email(&store, "a", inbox1, 1, now - 5_000);
    let e2 = seed_email(&store, "a", inbox1, 2, now - 2_000);
    store.advance_notified_until("a").unwrap();
    assert_eq!(store.notified_until("a").unwrap(), (now - 2_000, e2));
    assert!(e2 > e1);

    // Future-dated inbox mail advances notified_email_id without pushing notified_until into the future.
    let future_id = seed_email(&store, "a", inbox1, 3, now + 3_600_000);
    store.advance_notified_until("a").unwrap();
    assert_eq!(store.notified_until("a").unwrap(), (now - 2_000, future_id));

    // Multiple inbox mailboxes take the maximum across all inboxes.
    let inbox2 = seed_mailbox(&store, "a", "INBOX.Alt", Some("inbox"));
    let alt_id = seed_email(&store, "a", inbox2, 1, now - 1_000);
    store.advance_notified_until("a").unwrap();
    assert_eq!(store.notified_until("a").unwrap(), (now - 1_000, alt_id));

    // Repeated steady-state call leaves watermarks unchanged and skips redundant UPDATE.
    let updated_rows = store
        .write(|tx| {
            let before = tx.total_changes();
            super::advance_notified(tx, "a")?;
            Ok(tx.total_changes() - before)
        })
        .unwrap();
    assert_eq!(updated_rows, 0);
    assert_eq!(store.notified_until("a").unwrap(), (now - 1_000, alt_id));

    // Exact parity against legacy query when resetting watermarks to 0.
    let expected = store
        .write(|tx| {
            tx.execute(
                "UPDATE account SET notified_until = 0, notified_email_id = 0 WHERE id = 'a'",
                [],
            )
            .unwrap();
            Ok(legacy_advance_notified(tx, "a", mail_model::now_millis()))
        })
        .unwrap();
    store
        .write(|tx| {
            tx.execute(
                "UPDATE account SET notified_until = 0, notified_email_id = 0 WHERE id = 'a'",
                [],
            )
            .unwrap();
            super::advance_notified(tx, "a")
        })
        .unwrap();
    assert_eq!(store.notified_until("a").unwrap(), expected);

    std::fs::remove_dir_all(directory).ok();
}

#[test]
fn advance_notified_queries_use_indexed_query_plans() {
    let (store, directory) = store();
    store.insert_account(&account("a")).unwrap();
    let inbox = seed_mailbox(&store, "a", "INBOX", Some("inbox"));
    let now = mail_model::now_millis();
    for i in 1..=50u32 {
        seed_email(&store, "a", inbox, i, now - 100_000 + i as i64 * 1000);
    }

    let conn = store.read();
    let explain = |sql: &str| -> Vec<String> {
        let mut stmt = conn.prepare(&format!("EXPLAIN QUERY PLAN {sql}")).unwrap();
        stmt.query_map([], |row| row.get::<_, String>(3))
            .unwrap()
            .map(|r| r.unwrap())
            .collect()
    };

    let id_plan = explain("SELECT max(email_id) FROM email_mailbox WHERE mailbox_id = 1");
    let id_plan_text = id_plan.join("\n");
    assert!(
        id_plan
            .iter()
            .any(|line| line.contains("PRIMARY KEY (mailbox_id=?)")),
        "expected PRIMARY KEY (mailbox_id=?) lookup, got:\n{id_plan_text}"
    );

    let ts_plan = explain(
        "SELECT e.received_at
         FROM email e
         WHERE e.account_id = 'a'
           AND e.received_at > 0
           AND e.received_at <= 9999999999999
           AND EXISTS (
             SELECT 1 FROM email_mailbox em
             WHERE em.mailbox_id = 1 AND em.email_id = e.id
           )
         ORDER BY e.received_at DESC
         LIMIT 1",
    );
    let ts_plan_text = ts_plan.join("\n");
    assert!(
        ts_plan
            .iter()
            .any(|line| line.contains("COVERING INDEX email_by_account_received_at")),
        "expected COVERING INDEX email_by_account_received_at, got:\n{ts_plan_text}"
    );
    assert!(
        ts_plan.iter().any(|line| {
            line.contains("SEARCH em")
                && (line.contains("PRIMARY KEY")
                    || line.contains("COVERING INDEX email_mailbox_by_email"))
        }),
        "expected indexed SEARCH on em in EXISTS, got:\n{ts_plan_text}"
    );
    assert!(
        !ts_plan.iter().any(|line| line.contains("SCAN")),
        "expected no table/index SCAN in timestamp lookup, got:\n{ts_plan_text}"
    );

    drop(conn);
    std::fs::remove_dir_all(directory).ok();
}

#[test]
fn advance_notified_stays_fast_on_large_inbox() {
    let (store, directory) = store();
    store.insert_account(&account("a")).unwrap();
    let inbox = seed_mailbox(&store, "a", "INBOX", Some("inbox"));
    let now = mail_model::now_millis();
    const COUNT: i64 = 20_000;

    store
        .write(|tx| {
            let mut thread_stmt = tx
                .prepare("INSERT INTO thread (account_id, root) VALUES ('a', ?1)")
                .unwrap();
            let mut email_stmt = tx
                .prepare(
                    "INSERT INTO email
                       (account_id, thread_id, subject, from_json, to_json, cc_json, reply_to_json, received_at)
                     VALUES ('a', ?1, 's', '[]', '[]', '[]', '[]', ?2)",
                )
                .unwrap();
            let mut em_stmt = tx
                .prepare("INSERT INTO email_mailbox (mailbox_id, email_id, uid) VALUES (?1, ?2, ?3)")
                .unwrap();
            for i in 1..=COUNT {
                thread_stmt.execute([format!("t-{i}")]).unwrap();
                let thread_id = tx.last_insert_rowid();
                email_stmt
                    .execute(rusqlite::params![thread_id, now - (COUNT - i) * 1000 - 5000])
                    .unwrap();
                let email_id = tx.last_insert_rowid();
                em_stmt
                    .execute(rusqlite::params![inbox, email_id, i])
                    .unwrap();
            }
            Ok(())
        })
        .unwrap();

    // Measure legacy full-inbox scan.
    let legacy_start = std::time::Instant::now();
    let expected = store
        .write(|tx| Ok(legacy_advance_notified(tx, "a", mail_model::now_millis())))
        .unwrap();
    let legacy_elapsed = legacy_start.elapsed();

    // Reset watermarks and measure indexed cold update.
    store
        .write(|tx| {
            tx.execute(
                "UPDATE account SET notified_until = 0, notified_email_id = 0 WHERE id = 'a'",
                [],
            )
            .unwrap();
            Ok(())
        })
        .unwrap();
    let indexed_cold_start = std::time::Instant::now();
    store.advance_notified_until("a").unwrap();
    let indexed_cold_elapsed = indexed_cold_start.elapsed();
    assert_eq!(store.notified_until("a").unwrap(), expected);

    // Measure indexed steady-state call.
    let indexed_steady_start = std::time::Instant::now();
    store.advance_notified_until("a").unwrap();
    let indexed_steady_elapsed = indexed_steady_start.elapsed();

    eprintln!(
        "20k inbox advance_notified latency: legacy={:?}, indexed_cold={:?}, indexed_steady={:?}",
        legacy_elapsed, indexed_cold_elapsed, indexed_steady_elapsed
    );

    assert!(
        indexed_cold_elapsed < legacy_elapsed,
        "expected indexed advance_notified ({indexed_cold_elapsed:?}) to beat legacy scan ({legacy_elapsed:?})"
    );
    assert!(
        indexed_steady_elapsed < std::time::Duration::from_millis(50),
        "expected steady-state advance_notified under 50ms, took {indexed_steady_elapsed:?}"
    );

    std::fs::remove_dir_all(directory).ok();
}
