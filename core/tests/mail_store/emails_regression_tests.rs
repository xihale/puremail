use mail_model::{
    Attachment, FetchedMessage, Flags, MailboxRole, ParsedHeaders, RemoteMailbox, RenderedBody,
    Unsubscribe,
};

use super::test_support::{account, store};

fn mailbox(name: &str, role: MailboxRole) -> RemoteMailbox {
    RemoteMailbox {
        remote_name: name.into(),
        name: name.into(),
        depth: 0,
        role: Some(role),
        selectable: true,
    }
}

#[test]
fn clear_unconfirmed_links_preserves_queued_and_failed_move_placeholders() {
    let (store, dir) = store();
    store.insert_account(&account("alice")).unwrap();
    store
        .replace_mailboxes(
            "alice",
            &[
                mailbox("INBOX", MailboxRole::Inbox),
                mailbox("Archive", MailboxRole::Archive),
            ],
        )
        .unwrap();
    let inbox = store
        .mailbox_by_role("alice", MailboxRole::Inbox)
        .unwrap()
        .unwrap()
        .id;
    let archive = store
        .mailbox_by_role("alice", MailboxRole::Archive)
        .unwrap()
        .unwrap()
        .id;
    store
        .insert_messages(
            "alice",
            inbox,
            &[
                FetchedMessage {
                    uid: 1,
                    flags: Flags::default(),
                    internal_date: Some(1000),
                    size: 10,
                    headers: ParsedHeaders {
                        message_id: Some("<m1@example.com>".into()),
                        subject: Some("Queued move".into()),
                        ..ParsedHeaders::default()
                    },
                },
                FetchedMessage {
                    uid: 2,
                    flags: Flags::default(),
                    internal_date: Some(2000),
                    size: 10,
                    headers: ParsedHeaders {
                        message_id: Some("<m2@example.com>".into()),
                        subject: Some("Failed move".into()),
                        ..ParsedHeaders::default()
                    },
                },
                FetchedMessage {
                    uid: 3,
                    flags: Flags::default(),
                    internal_date: Some(3000),
                    size: 10,
                    headers: ParsedHeaders {
                        message_id: Some("<m3@example.com>".into()),
                        subject: Some("Orphan placeholder".into()),
                        ..ParsedHeaders::default()
                    },
                },
            ],
        )
        .unwrap();
    let threads = store
        .list_threads(
            mail_model::ThreadScope::Mailbox(inbox),
            &mail_model::ThreadFilter::default(),
            None,
            None,
            10,
        )
        .unwrap()
        .threads;
    let mut email_ids: Vec<i64> = threads
        .iter()
        .flat_map(|t| store.thread_email_ids(inbox, t.thread_id).unwrap())
        .collect();
    email_ids.sort_unstable();
    let (e_queued, e_failed, e_orphan) = (email_ids[0], email_ids[1], email_ids[2]);

    store
        .move_emails(&[e_queued, e_failed, e_orphan], inbox, Some(archive))
        .unwrap();

    let queued_payload = format!(
        r#"{{"kind":"move","sources":[{{"email_id":{e_queued},"mailbox_id":{inbox},"uid":1}}],"target_mailbox_id":{archive}}}"#
    );
    store
        .enqueue_operation("alice", "move", &queued_payload, &[], 0)
        .unwrap();

    let failed_payload = format!(
        r#"{{"kind":"move","sources":[{{"email_id":{e_failed},"mailbox_id":{inbox},"uid":2}}],"target_mailbox_id":{archive}}}"#
    );
    let failed_op_id = store
        .enqueue_operation("alice", "move", &failed_payload, &[], 0)
        .unwrap();
    store
        .fail_operation(failed_op_id, "server rejected move")
        .unwrap();

    let cleared = store.clear_unconfirmed_links(archive).unwrap();
    assert!(cleared);

    // Queued and failed move placeholders survive; unreferenced placeholder is removed.
    assert_eq!(store.locations(&[e_queued]).unwrap().len(), 1);
    assert_eq!(store.locations(&[e_failed]).unwrap().len(), 1);
    assert!(store.locations(&[e_orphan]).unwrap().is_empty());

    std::fs::remove_dir_all(&dir).ok();
}

#[test]
fn scoped_search_finds_older_message_past_5000_newer_matches_in_other_mailbox() {
    let (store, dir) = store();
    store.insert_account(&account("alice")).unwrap();
    store
        .replace_mailboxes(
            "alice",
            &[
                mailbox("INBOX", MailboxRole::Inbox),
                mailbox("Archive", MailboxRole::Archive),
            ],
        )
        .unwrap();
    let inbox = store
        .mailbox_by_role("alice", MailboxRole::Inbox)
        .unwrap()
        .unwrap()
        .id;
    let archive = store
        .mailbox_by_role("alice", MailboxRole::Archive)
        .unwrap()
        .unwrap()
        .id;

    // Insert 1 older matching message in Archive.
    store
        .insert_messages(
            "alice",
            archive,
            &[FetchedMessage {
                uid: 1,
                flags: Flags::default(),
                internal_date: Some(1_000),
                size: 10,
                headers: ParsedHeaders {
                    message_id: Some("<old-archive@example.com>".into()),
                    subject: Some("quarterly invoice archive".into()),
                    ..ParsedHeaders::default()
                },
            }],
        )
        .unwrap();

    // Insert 5,100 newer matching messages in Inbox (exceeding the old 5,000 FTS candidate cap).
    let batch: Vec<FetchedMessage> = (1..=5_100u32)
        .map(|i| FetchedMessage {
            uid: i,
            flags: Flags::default(),
            internal_date: Some(10_000 + i as i64),
            size: 10,
            headers: ParsedHeaders {
                message_id: Some(format!("<inbox-{i}@example.com>")),
                subject: Some(format!("quarterly invoice #{i}")),
                ..ParsedHeaders::default()
            },
        })
        .collect();
    store.insert_messages("alice", inbox, &batch).unwrap();

    let hits = store.search("invoice", 10, &[archive]).unwrap();
    assert_eq!(hits.len(), 1);
    assert_eq!(hits[0].mailbox_id, archive);
    assert_eq!(
        hits[0].email.subject.as_deref(),
        Some("quarterly invoice archive")
    );

    std::fs::remove_dir_all(&dir).ok();
}

fn sample_body(size: usize) -> mail_model::RenderedBody {
    mail_model::RenderedBody {
        html: None,
        text: "x".repeat(size),
        attachments: vec![],
        has_remote_content: false,
        unsubscribe: None,
        calendar: None,
        sender_auth: None,
        bcc: vec![],
    }
}

#[test]
fn evict_bodies_breaks_lru_ties_by_received_at_and_preserves_flagged_and_unread() {
    let (store, dir) = store();
    store.insert_account(&account("alice")).unwrap();
    store
        .replace_mailboxes("alice", &[mailbox("INBOX", MailboxRole::Inbox)])
        .unwrap();
    let inbox = store
        .mailbox_by_role("alice", MailboxRole::Inbox)
        .unwrap()
        .unwrap()
        .id;

    // Insert 4 messages:
    // uid 1: seen, unflagged, received_at=1000 (older tie-break)
    // uid 2: seen, unflagged, received_at=2000 (newer tie-break)
    // uid 3: seen, flagged,   received_at=500  (protected when preserve=true)
    // uid 4: unseen, unflagged, received_at=600 (protected when preserve=true)
    store
        .insert_messages(
            "alice",
            inbox,
            &[
                FetchedMessage {
                    uid: 1,
                    flags: Flags {
                        seen: true,
                        ..Flags::default()
                    },
                    internal_date: Some(1_000),
                    size: 100,
                    headers: ParsedHeaders {
                        message_id: Some("<tie-old@example.com>".into()),
                        subject: Some("Tie old".into()),
                        ..ParsedHeaders::default()
                    },
                },
                FetchedMessage {
                    uid: 2,
                    flags: Flags {
                        seen: true,
                        ..Flags::default()
                    },
                    internal_date: Some(2_000),
                    size: 100,
                    headers: ParsedHeaders {
                        message_id: Some("<tie-new@example.com>".into()),
                        subject: Some("Tie new".into()),
                        ..ParsedHeaders::default()
                    },
                },
                FetchedMessage {
                    uid: 3,
                    flags: Flags {
                        seen: true,
                        flagged: true,
                        ..Flags::default()
                    },
                    internal_date: Some(500),
                    size: 100,
                    headers: ParsedHeaders {
                        message_id: Some("<flagged@example.com>".into()),
                        subject: Some("Flagged".into()),
                        ..ParsedHeaders::default()
                    },
                },
                FetchedMessage {
                    uid: 4,
                    flags: Flags {
                        seen: false,
                        ..Flags::default()
                    },
                    internal_date: Some(600),
                    size: 100,
                    headers: ParsedHeaders {
                        message_id: Some("<unread@example.com>".into()),
                        subject: Some("Unread".into()),
                        ..ParsedHeaders::default()
                    },
                },
            ],
        )
        .unwrap();

    let id_for = |uid: u32| -> i64 {
        let conn = store.read();
        conn.query_row(
            "SELECT email_id FROM email_mailbox WHERE mailbox_id = ?1 AND uid = ?2",
            rusqlite::params![inbox, uid],
            |row| row.get(0),
        )
        .unwrap()
    };
    let (e_old, e_new, e_flagged, e_unread) = (id_for(1), id_for(2), id_for(3), id_for(4));

    let body = sample_body(100);
    for id in [e_old, e_new, e_flagged, e_unread] {
        store.save_body(id, &body).unwrap();
    }

    // Set identical last_accessed_at on e_old and e_new to test received_at tie-breaking,
    // and even older last_accessed_at on e_flagged and e_unread to test preservation.
    store
        .write(|tx| {
            tx.execute(
                "UPDATE email_body_meta SET last_accessed_at = 5000 WHERE email_id IN (?1, ?2)",
                rusqlite::params![e_old, e_new],
            )
            .unwrap();
            tx.execute(
                "UPDATE email_body_meta SET last_accessed_at = 1000 WHERE email_id IN (?1, ?2)",
                rusqlite::params![e_flagged, e_unread],
            )
            .unwrap();
            Ok(())
        })
        .unwrap();

    let body_state = |email_id: i64| -> i64 {
        let conn = store.read();
        conn.query_row(
            "SELECT body_state FROM email WHERE id = ?1",
            [email_id],
            |row| row.get(0),
        )
        .unwrap()
    };

    // Zero-eviction case: budget larger than total bytes evicts nothing.
    let stats = store.body_cache_stats().unwrap();
    assert_eq!(stats.body_count, 4);
    assert_eq!(
        store
            .evict_bodies(Some(stats.body_bytes), None, true)
            .unwrap(),
        0
    );

    // Budget allowing 3 bodies: must preserve e_flagged & e_unread despite older last_accessed_at,
    // and break the tie between e_old and e_new by evicting e_old (older received_at).
    let per_body = stats.body_bytes / 4;
    let evicted = store.evict_bodies(Some(per_body * 3), None, true).unwrap();
    assert_eq!(evicted, 1);
    assert!(store.body(e_old).unwrap().is_none());
    assert_eq!(body_state(e_old), 0);
    assert!(store.body(e_new).unwrap().is_some());
    assert_ne!(body_state(e_new), 0);
    assert!(store.body(e_flagged).unwrap().is_some());
    assert!(store.body(e_unread).unwrap().is_some());

    // Budget = 0 with preserve_flagged_and_unread = true: evicts e_new, keeps e_flagged and e_unread.
    let evicted = store.evict_bodies(Some(0), None, true).unwrap();
    assert_eq!(evicted, 1);
    assert!(store.body(e_new).unwrap().is_none());
    assert_eq!(body_state(e_new), 0);
    assert!(store.body(e_flagged).unwrap().is_some());
    assert!(store.body(e_unread).unwrap().is_some());

    // Budget = 0 with preserve_flagged_and_unread = false: evicts e_flagged and e_unread too.
    let evicted = store.evict_bodies(Some(0), None, false).unwrap();
    assert_eq!(evicted, 2);
    assert_eq!(store.body_cache_stats().unwrap().body_count, 0);
    assert_eq!(body_state(e_flagged), 0);
    assert_eq!(body_state(e_unread), 0);

    std::fs::remove_dir_all(&dir).ok();
}

#[test]
fn evict_bodies_batches_more_than_500_evictions() {
    let (store, dir) = store();
    store.insert_account(&account("alice")).unwrap();
    store
        .replace_mailboxes("alice", &[mailbox("INBOX", MailboxRole::Inbox)])
        .unwrap();
    let inbox = store
        .mailbox_by_role("alice", MailboxRole::Inbox)
        .unwrap()
        .unwrap()
        .id;

    let total: u32 = 620;
    let now = mail_model::now_millis();
    let old_ts = now - 10_000_000;
    let fresh_ts = now - 1_000;

    let batch: Vec<FetchedMessage> = (1..=total)
        .map(|i| FetchedMessage {
            uid: i,
            flags: Flags {
                seen: true,
                ..Flags::default()
            },
            internal_date: Some(if i <= 550 {
                old_ts + i as i64
            } else {
                fresh_ts + i as i64
            }),
            size: 100,
            headers: ParsedHeaders {
                message_id: Some(format!("<bulk-{i}@example.com>")),
                subject: Some(format!("Bulk {i}")),
                ..ParsedHeaders::default()
            },
        })
        .collect();
    store.insert_messages("alice", inbox, &batch).unwrap();

    let email_ids: Vec<i64> = {
        let conn = store.read();
        let mut stmt = conn
            .prepare("SELECT email_id FROM email_mailbox WHERE mailbox_id = ?1 ORDER BY uid ASC")
            .unwrap();
        stmt.query_map([inbox], |row| row.get(0))
            .unwrap()
            .map(|r| r.unwrap())
            .collect()
    };
    assert_eq!(email_ids.len(), total as usize);

    let body = sample_body(128);
    for &id in &email_ids {
        store.save_body(id, &body).unwrap();
    }

    // Age-based eviction across > 500 rows (550 old, 70 fresh).
    store
        .write(|tx| {
            for (idx, &id) in email_ids.iter().enumerate() {
                let ts = if idx < 550 {
                    old_ts + idx as i64
                } else {
                    fresh_ts + idx as i64
                };
                tx.execute(
                    "UPDATE email_body_meta SET last_accessed_at = ?1 WHERE email_id = ?2",
                    rusqlite::params![ts, id],
                )
                .unwrap();
            }
            Ok(())
        })
        .unwrap();

    let age_evicted = store.evict_bodies(None, Some(5_000_000), true).unwrap();
    assert_eq!(age_evicted, 550);
    assert_eq!(store.body_cache_stats().unwrap().body_count, 70);

    let reset_count: i64 = store
        .read()
        .query_row(
            "SELECT COUNT(*) FROM email WHERE body_state = 0",
            [],
            |row| row.get(0),
        )
        .unwrap();
    assert_eq!(reset_count, 550);

    // Re-populate all 620 bodies and test size-based eviction across > 500 rows (evict 560, keep 60).
    for &id in &email_ids[..550] {
        store.save_body(id, &body).unwrap();
    }
    store
        .write(|tx| {
            for (idx, &id) in email_ids.iter().enumerate() {
                tx.execute(
                    "UPDATE email_body_meta SET last_accessed_at = ?1 WHERE email_id = ?2",
                    rusqlite::params![10_000 + idx as i64, id],
                )
                .unwrap();
            }
            Ok(())
        })
        .unwrap();

    let stats = store.body_cache_stats().unwrap();
    assert_eq!(stats.body_count, 620);
    let per_body = stats.body_bytes / 620;
    let size_evicted = store.evict_bodies(Some(per_body * 60), None, true).unwrap();
    assert_eq!(size_evicted, 560);
    assert_eq!(store.body_cache_stats().unwrap().body_count, 60);

    let reset_count: i64 = store
        .read()
        .query_row(
            "SELECT COUNT(*) FROM email WHERE body_state = 0",
            [],
            |row| row.get(0),
        )
        .unwrap();
    assert_eq!(reset_count, 560);

    // Oldest 560 were evicted, newest 60 remain.
    assert!(store.body(email_ids[559]).unwrap().is_none());
    assert!(store.body(email_ids[560]).unwrap().is_some());

    std::fs::remove_dir_all(&dir).ok();
}

#[test]
fn unverified_attachment_uids_uses_partial_index_and_preserves_order() {
    let (store, dir) = store();
    store.insert_account(&account("alice")).unwrap();
    store
        .replace_mailboxes(
            "alice",
            &[
                mailbox("INBOX", MailboxRole::Inbox),
                mailbox("Archive", MailboxRole::Archive),
            ],
        )
        .unwrap();
    let inbox = store
        .mailbox_by_role("alice", MailboxRole::Inbox)
        .unwrap()
        .unwrap()
        .id;
    let archive = store
        .mailbox_by_role("alice", MailboxRole::Archive)
        .unwrap()
        .unwrap()
        .id;

    let batch: Vec<FetchedMessage> = (1..=500u32)
        .map(|uid| FetchedMessage {
            uid,
            flags: Flags::default(),
            internal_date: Some(1_000 + i64::from(uid)),
            size: 100,
            headers: ParsedHeaders {
                message_id: Some(format!("<attach-{uid}@example.com>")),
                subject: Some(format!("Attach {uid}")),
                ..ParsedHeaders::default()
            },
        })
        .collect();
    store.insert_messages("alice", inbox, &batch).unwrap();
    store
        .insert_messages(
            "alice",
            archive,
            &[FetchedMessage {
                uid: 999,
                flags: Flags::default(),
                internal_date: Some(2_000),
                size: 100,
                headers: ParsedHeaders {
                    message_id: Some("<attach-archive@example.com>".into()),
                    subject: Some("Archive attach".into()),
                    ..ParsedHeaders::default()
                },
            }],
        )
        .unwrap();

    // Mark all rows verified except UIDs 15, 220, 480 in inbox and UID 999 in archive,
    // then run ANALYZE so SQLite has realistic statistics.
    store
        .write(|tx| {
            tx.execute_batch("UPDATE email SET attachment_verified = 1")
                .unwrap();
            tx.execute(
                "UPDATE email SET attachment_verified = 0
                 WHERE id IN (
                   SELECT email_id FROM email_mailbox
                   WHERE mailbox_id = ?1 AND uid IN (15, 220, 480)
                 )",
                [inbox],
            )
            .unwrap();
            tx.execute(
                "UPDATE email SET attachment_verified = 0
                 WHERE id IN (
                   SELECT email_id FROM email_mailbox WHERE mailbox_id = ?1
                 )",
                [archive],
            )
            .unwrap();
            tx.execute_batch("ANALYZE").unwrap();
            Ok(())
        })
        .unwrap();

    let explain = || -> Vec<String> {
        let conn = store.read();
        let mut stmt = conn
            .prepare(&format!(
                "EXPLAIN QUERY PLAN {}",
                crate::emails::UNVERIFIED_ATTACHMENT_UIDS_SQL
            ))
            .unwrap();
        stmt.query_map([inbox], |row| row.get::<_, String>(3))
            .unwrap()
            .collect::<rusqlite::Result<_>>()
            .unwrap()
    };

    let plan = explain();
    assert!(
        plan.iter()
            .any(|detail| detail.contains("email_unverified_attachment")),
        "expected email_unverified_attachment partial index scan, got: {plan:?}"
    );
    assert!(
        !plan
            .iter()
            .any(|detail| detail.contains("email_mailbox_by_uid")),
        "unexpected email_mailbox_by_uid scan: {plan:?}"
    );

    assert_eq!(
        store.unverified_attachment_uids(inbox).unwrap(),
        vec![480, 220, 15]
    );

    // Clearing via set_attachment_flags removes rows from the partial index; steady state stays indexed.
    store
        .set_attachment_flags(inbox, &[(480, true), (220, false), (15, false)])
        .unwrap();
    store
        .write(|tx| {
            tx.execute_batch("ANALYZE").unwrap();
            Ok(())
        })
        .unwrap();

    let steady_plan = explain();
    assert!(
        steady_plan
            .iter()
            .any(|detail| detail.contains("email_unverified_attachment")),
        "expected email_unverified_attachment partial index scan in steady state, got: {steady_plan:?}"
    );
    assert!(
        !steady_plan
            .iter()
            .any(|detail| detail.contains("email_mailbox_by_uid")),
        "unexpected email_mailbox_by_uid scan in steady state: {steady_plan:?}"
    );
    assert!(store.unverified_attachment_uids(inbox).unwrap().is_empty());
    // Archive's unverified row is still intact.
    assert_eq!(
        store.unverified_attachment_uids(archive).unwrap(),
        vec![999]
    );

    std::fs::remove_dir_all(&dir).ok();
}

#[test]
#[ignore = "benchmark"]
fn benchmark_sync_partial_index_queries() {
    use std::time::Instant;

    let (store, dir) = store();
    store.insert_account(&account("alice")).unwrap();
    store
        .replace_mailboxes("alice", &[mailbox("INBOX", MailboxRole::Inbox)])
        .unwrap();
    let inbox = store
        .mailbox_by_role("alice", MailboxRole::Inbox)
        .unwrap()
        .unwrap()
        .id;

    let total: i64 = 20_000;
    store
        .write(|tx| {
            use crate::StorageResult;
            let mut insert_thread = tx
                .prepare("INSERT INTO thread (id, account_id, root) VALUES (?1, 'alice', ?2)")
                .storage()?;
            let mut insert_email = tx
                .prepare(
                    "INSERT INTO email (id, account_id, thread_id, message_id, subject, from_json,
                       to_json, cc_json, reply_to_json, received_at, signals, attachment_verified)
                     VALUES (?1, 'alice', ?1, ?2, ?3, '[]', '[]', '[]', '[]', ?4, 0, 1)",
                )
                .storage()?;
            let mut insert_em = tx
                .prepare(
                    "INSERT INTO email_mailbox (mailbox_id, email_id, uid) VALUES (?1, ?2, ?3)",
                )
                .storage()?;
            for i in 1..=total {
                insert_thread
                    .execute(rusqlite::params![i, format!("r{i}@x")])
                    .storage()?;
                insert_email
                    .execute(rusqlite::params![
                        i,
                        format!("m{i}@x"),
                        format!("Subj {i}"),
                        1_000 + i
                    ])
                    .storage()?;
                insert_em
                    .execute(rusqlite::params![inbox, i, i])
                    .storage()?;
            }
            tx.execute_batch("ANALYZE").storage()?;
            Ok(())
        })
        .unwrap();

    let old_unknown_sql = "SELECT em.uid FROM email e JOIN email_mailbox em ON em.email_id = e.id
         WHERE e.signals IS NULL AND em.mailbox_id = ?1 AND em.uid IS NOT NULL
         ORDER BY em.uid DESC LIMIT ?2";
    let new_unknown_sql =
        "SELECT em.uid FROM email e CROSS JOIN email_mailbox em ON em.email_id = e.id
         WHERE e.signals IS NULL AND em.mailbox_id = ?1 AND em.uid IS NOT NULL
         ORDER BY em.uid DESC LIMIT ?2";
    let old_attach_sql = "SELECT em.uid FROM email_mailbox em JOIN email e ON e.id = em.email_id
         WHERE em.mailbox_id = ?1 AND e.attachment_verified = 0
         ORDER BY em.uid DESC";
    let new_attach_sql = crate::emails::UNVERIFIED_ATTACHMENT_UIDS_SQL;

    let median_ms = |mut samples: Vec<f64>| -> f64 {
        samples.sort_by(|a, b| a.total_cmp(b));
        samples[samples.len() / 2]
    };

    let bench_unknown = |sql: &str, runs: usize| -> (f64, usize) {
        let conn = store.read();
        let mut stmt = conn.prepare(sql).unwrap();
        let mut times = Vec::with_capacity(runs);
        let mut count = 0;
        for _ in 0..runs {
            let start = Instant::now();
            let rows: Vec<u32> = stmt
                .query_map(rusqlite::params![inbox, 100_i64], |r| r.get(0))
                .unwrap()
                .map(|r| r.unwrap())
                .collect();
            times.push(start.elapsed().as_secs_f64() * 1000.0);
            count = rows.len();
        }
        (median_ms(times), count)
    };

    let bench_attach = |sql: &str, runs: usize| -> (f64, usize) {
        let conn = store.read();
        let mut stmt = conn.prepare(sql).unwrap();
        let mut times = Vec::with_capacity(runs);
        let mut count = 0;
        for _ in 0..runs {
            let start = Instant::now();
            let rows: Vec<u32> = stmt
                .query_map([inbox], |r| r.get(0))
                .unwrap()
                .map(|r| r.unwrap())
                .collect();
            times.push(start.elapsed().as_secs_f64() * 1000.0);
            count = rows.len();
        }
        (median_ms(times), count)
    };

    // Steady-state: 0 pending rows out of 20,000.
    let (old_u_0, _) = bench_unknown(old_unknown_sql, 20);
    let (new_u_0, _) = bench_unknown(new_unknown_sql, 20);
    let (old_a_0, _) = bench_attach(old_attach_sql, 20);
    let (new_a_0, _) = bench_attach(new_attach_sql, 20);
    println!(
        "Steady-state (0/20000 pending): unknown_signals old={old_u_0:.4}ms new={new_u_0:.4}ms ({:.1}x) | unverified_attach old={old_a_0:.4}ms new={new_a_0:.4}ms ({:.1}x)",
        old_u_0 / new_u_0.max(1e-9),
        old_a_0 / new_a_0.max(1e-9),
    );
    assert!(
        new_u_0 < 0.05,
        "steady-state unknown_signals too slow: {new_u_0}ms"
    );
    assert!(
        new_a_0 < 0.05,
        "steady-state unverified_attach too slow: {new_a_0}ms"
    );

    // Backfill: 5,000 pending rows out of 20,000.
    store
        .write(|tx| {
            use crate::StorageResult;
            tx.execute_batch(
                "UPDATE email SET signals = NULL, attachment_verified = 0 WHERE id <= 5000; ANALYZE;",
            )
            .storage()?;
            Ok(())
        })
        .unwrap();
    let (old_u_5k, cu) = bench_unknown(old_unknown_sql, 20);
    let (new_u_5k, cu2) = bench_unknown(new_unknown_sql, 20);
    let (old_a_5k, ca) = bench_attach(old_attach_sql, 20);
    let (new_a_5k, ca2) = bench_attach(new_attach_sql, 20);
    assert_eq!(cu, 100);
    assert_eq!(cu2, 100);
    assert_eq!(ca, 5000);
    assert_eq!(ca2, 5000);
    println!(
        "Backfill (5000/20000 pending): unknown_signals old={old_u_5k:.4}ms new={new_u_5k:.4}ms | unverified_attach old={old_a_5k:.4}ms new={new_a_5k:.4}ms"
    );

    std::fs::remove_dir_all(&dir).ok();
}

#[test]
fn email_message_ids_batches_non_null_lookups_in_single_query() {
    let (store, dir) = store();
    store.insert_account(&account("alice")).unwrap();
    store
        .replace_mailboxes("alice", &[mailbox("INBOX", MailboxRole::Inbox)])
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
            &[
                FetchedMessage {
                    uid: 1,
                    flags: Flags::default(),
                    internal_date: Some(1000),
                    size: 10,
                    headers: ParsedHeaders {
                        message_id: Some("m1@example.com".into()),
                        subject: Some("One".into()),
                        ..ParsedHeaders::default()
                    },
                },
                FetchedMessage {
                    uid: 2,
                    flags: Flags::default(),
                    internal_date: Some(2000),
                    size: 10,
                    headers: ParsedHeaders {
                        message_id: None,
                        subject: Some("No message id".into()),
                        ..ParsedHeaders::default()
                    },
                },
                FetchedMessage {
                    uid: 3,
                    flags: Flags::default(),
                    internal_date: Some(3000),
                    size: 10,
                    headers: ParsedHeaders {
                        message_id: Some("m3@example.com".into()),
                        subject: Some("Three".into()),
                        ..ParsedHeaders::default()
                    },
                },
            ],
        )
        .unwrap();

    let locs = store.locations(&[1, 2, 3]).unwrap();
    let id_for_uid = |uid: u32| locs.iter().find(|l| l.uid == Some(uid)).unwrap().email_id;
    let id1 = id_for_uid(1);
    let id2 = id_for_uid(2);
    let id3 = id_for_uid(3);

    // Empty input skips SQLite completely.
    let before_empty = store.read_query_count();
    assert!(store.email_message_ids(&[]).unwrap().is_empty());
    assert_eq!(store.read_query_count() - before_empty, 0);

    // Batched lookup handles duplicates, NULL message_id, and missing email IDs in 1 read query.
    let before = store.read_query_count();
    let map = store
        .email_message_ids(&[id1, id1, id2, id3, 999_999])
        .unwrap();
    assert_eq!(store.read_query_count() - before, 1);
    assert_eq!(map.len(), 2);
    assert_eq!(map.get(&id1).map(String::as_str), Some("m1@example.com"));
    assert_eq!(map.get(&id2), None);
    assert_eq!(map.get(&id3).map(String::as_str), Some("m3@example.com"));
    assert_eq!(map.get(&999_999), None);

    std::fs::remove_dir_all(&dir).ok();
}

#[test]
fn body_attachment_and_unsubscribe_handle_missing_null_malformed_and_matching_records() {
    let (store, dir) = store();
    store.insert_account(&account("alice")).unwrap();
    store
        .replace_mailboxes("alice", &[mailbox("INBOX", MailboxRole::Inbox)])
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
                uid: 1,
                flags: Flags::default(),
                internal_date: Some(1000),
                size: 100,
                headers: ParsedHeaders {
                    message_id: Some("meta@example.com".into()),
                    subject: Some("Meta".into()),
                    ..ParsedHeaders::default()
                },
            }],
        )
        .unwrap();
    let email_id = store.locations(&[1]).unwrap()[0].email_id;

    // Missing email_body row returns Ok(None) without error.
    assert!(store.body_attachment(email_id, 0).unwrap().is_none());
    assert_eq!(store.body_unsubscribe(email_id).unwrap(), None);
    assert!(store.body_attachment(999_999, 0).unwrap().is_none());
    assert_eq!(store.body_unsubscribe(999_999).unwrap(), None);

    let att_fields = |att: &Attachment| {
        (
            att.index,
            att.filename.clone(),
            att.mime_type.clone(),
            att.size,
        )
    };
    let att1 = Attachment {
        index: 1,
        filename: "report.pdf".into(),
        mime_type: "application/pdf".into(),
        size: 12_345,
    };
    let att3 = Attachment {
        index: 3,
        filename: "data.csv".into(),
        mime_type: "text/csv".into(),
        size: 678,
    };
    let unsub = Unsubscribe {
        https_url: Some("https://lists.example.com/unsub?id=42".into()),
        mailto: Some("mailto:leave@lists.example.com".into()),
        one_click: true,
    };
    store
        .save_body(
            email_id,
            &RenderedBody {
                html: Some("<p>Hello</p>".into()),
                text: "Hello".into(),
                bcc: vec![],
                attachments: vec![att1.clone(), att3.clone()],
                has_remote_content: false,
                unsubscribe: Some(unsub.clone()),
                calendar: None,
                sender_auth: None,
            },
        )
        .unwrap();

    // Matching records and missing attachment index.
    let body_reads_before = store.body_read_count();
    assert_eq!(
        store
            .body_attachment(email_id, 1)
            .unwrap()
            .as_ref()
            .map(att_fields),
        Some(att_fields(&att1))
    );
    assert_eq!(
        store
            .body_attachment(email_id, 3)
            .unwrap()
            .as_ref()
            .map(att_fields),
        Some(att_fields(&att3))
    );
    assert!(store.body_attachment(email_id, 2).unwrap().is_none());
    assert_eq!(
        store.body_unsubscribe(email_id).unwrap(),
        Some(unsub.clone())
    );
    assert_eq!(store.body_read_count(), body_reads_before);

    // Narrow readers must not read html or text columns (non-UTF-8 blobs break Store::body
    // while body_attachment and body_unsubscribe continue to succeed).
    store
        .write(|tx| {
            use crate::StorageResult;
            tx.execute(
                "UPDATE email_body SET html = X'FFFE', text = X'FFFE' WHERE email_id = ?1",
                [email_id],
            )
            .storage()?;
            Ok(())
        })
        .unwrap();
    assert!(store.body(email_id).is_err());
    assert_eq!(
        store
            .body_attachment(email_id, 3)
            .unwrap()
            .as_ref()
            .map(att_fields),
        Some(att_fields(&att3))
    );
    assert_eq!(store.body_unsubscribe(email_id).unwrap(), Some(unsub));

    // SQL NULL unsubscribe_json returns Ok(None).
    store
        .write(|tx| {
            use crate::StorageResult;
            tx.execute(
                "UPDATE email_body_meta SET unsubscribe_json = NULL WHERE email_id = ?1",
                [email_id],
            )
            .storage()?;
            Ok(())
        })
        .unwrap();
    assert_eq!(store.body_unsubscribe(email_id).unwrap(), None);

    // JSON "null" and malformed JSON return Ok(None) instead of storage errors.
    for bad_json in ["null", "{not valid json", ""] {
        store
            .write(|tx| {
                use crate::StorageResult;
                tx.execute(
                    "UPDATE email_body_meta SET attachments_json = ?1, unsubscribe_json = ?1 WHERE email_id = ?2",
                    rusqlite::params![bad_json, email_id],
                )
                .storage()?;
                Ok(())
            })
            .unwrap();
        assert!(
            store.body_attachment(email_id, 1).unwrap().is_none(),
            "expected None for attachments_json={bad_json:?}"
        );
        assert_eq!(
            store.body_unsubscribe(email_id).unwrap(),
            None,
            "expected None for unsubscribe_json={bad_json:?}"
        );
    }

    std::fs::remove_dir_all(&dir).ok();
}

#[test]
#[ignore = "benchmark"]
fn benchmark_body_metadata_queries_on_large_html_body() {
    use std::time::Instant;

    let (store, dir) = store();
    store.insert_account(&account("alice")).unwrap();
    store
        .replace_mailboxes("alice", &[mailbox("INBOX", MailboxRole::Inbox)])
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
                uid: 1,
                flags: Flags::default(),
                internal_date: Some(1000),
                size: 4 * 1024 * 1024,
                headers: ParsedHeaders {
                    message_id: Some("big@example.com".into()),
                    subject: Some("Large Newsletter".into()),
                    ..ParsedHeaders::default()
                },
            }],
        )
        .unwrap();
    let email_id = store.locations(&[1]).unwrap()[0].email_id;

    let large_html = format!("<html><body>{}</body></html>", "A".repeat(4 * 1024 * 1024));
    let large_text = "B".repeat(512 * 1024);
    store
        .save_body(
            email_id,
            &RenderedBody {
                html: Some(large_html),
                text: large_text,
                bcc: vec![],
                attachments: vec![
                    Attachment {
                        index: 0,
                        filename: "brochure.pdf".into(),
                        mime_type: "application/pdf".into(),
                        size: 250_000,
                    },
                    Attachment {
                        index: 1,
                        filename: "invoice.pdf".into(),
                        mime_type: "application/pdf".into(),
                        size: 42_000,
                    },
                ],
                has_remote_content: true,
                unsubscribe: Some(Unsubscribe {
                    https_url: Some("https://lists.example.com/unsub/123".into()),
                    mailto: Some("mailto:unsub@lists.example.com".into()),
                    one_click: true,
                }),
                calendar: None,
                sender_auth: None,
            },
        )
        .unwrap();

    let median_us = |mut samples: Vec<f64>| -> f64 {
        samples.sort_by(|a, b| a.total_cmp(b));
        samples[samples.len() / 2]
    };
    let runs = 30;

    // Warm up caches.
    assert!(store.body(email_id).unwrap().is_some());
    assert!(store.body_attachment(email_id, 1).unwrap().is_some());
    assert!(store.body_unsubscribe(email_id).unwrap().is_some());

    let mut full_times = Vec::with_capacity(runs);
    let mut att_times = Vec::with_capacity(runs);
    let mut unsub_times = Vec::with_capacity(runs);

    for _ in 0..runs {
        let start = Instant::now();
        let body = store.body(email_id).unwrap().unwrap();
        assert_eq!(body.attachments.len(), 2);
        full_times.push(start.elapsed().as_secs_f64() * 1_000_000.0);

        let start = Instant::now();
        let att = store.body_attachment(email_id, 1).unwrap().unwrap();
        assert_eq!(att.filename, "invoice.pdf");
        att_times.push(start.elapsed().as_secs_f64() * 1_000_000.0);

        let start = Instant::now();
        let unsub = store.body_unsubscribe(email_id).unwrap().unwrap();
        assert!(unsub.one_click);
        unsub_times.push(start.elapsed().as_secs_f64() * 1_000_000.0);
    }

    let full_us = median_us(full_times);
    let att_us = median_us(att_times);
    let unsub_us = median_us(unsub_times);
    println!(
        "[BENCH email_body 4 MiB html ({runs} runs)] Store::body={full_us:.1}us | body_attachment={att_us:.1}us ({:.1}x) | body_unsubscribe={unsub_us:.1}us ({:.1}x)",
        full_us / att_us.max(1e-9),
        full_us / unsub_us.max(1e-9),
    );
    assert!(
        att_us < full_us,
        "expected body_attachment ({att_us:.1}us) to be faster than Store::body ({full_us:.1}us)"
    );
    assert!(
        unsub_us < full_us,
        "expected body_unsubscribe ({unsub_us:.1}us) to be faster than Store::body ({full_us:.1}us)"
    );

    std::fs::remove_dir_all(&dir).ok();
}

#[test]
#[ignore = "benchmark"]
fn benchmark_email_body_overflow_hydration_and_wal() {
    use std::time::Instant;

    let run_bench = |name: &str, apply_v46: bool| -> (f64, u64) {
        let dir = std::env::temp_dir().join(format!(
            "mail-store-bench-152k-{name}-{}",
            std::process::id()
        ));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        let db_path = dir.join("mail.db");
        let wal_path = dir.join("mail.db-wal");

        let conn = rusqlite::Connection::open(&db_path).unwrap();
        conn.execute_batch(
            "PRAGMA journal_mode = WAL;
             PRAGMA synchronous = NORMAL;
             PRAGMA foreign_keys = ON;
             PRAGMA temp_store = MEMORY;
             PRAGMA mmap_size = 0;",
        )
        .unwrap();
        let migrations = if apply_v46 {
            crate::MIGRATIONS
        } else {
            &crate::MIGRATIONS[..45]
        };
        crate::migrate_with(&conn, migrations).unwrap();

        let thread_count: i64 = 30;
        let html_payload = format!("<html><body>{}</body></html>", "H".repeat(140 * 1024));
        let text_payload = "T".repeat(12 * 1024);
        let byte_size = (html_payload.len() + text_payload.len() + 128) as i64;

        conn.execute_batch(
            "INSERT INTO account (id, email, display_name, username, imap_host, imap_port, imap_security, smtp_host, smtp_port, smtp_security, color, created_at)
             VALUES ('alice', 'alice@example.com', 'Alice', 'alice', 'imap.example.com', 993, 'tls', 'smtp.example.com', 465, 'tls', 0, 0);
             INSERT INTO mailbox (id, account_id, remote_name, name, role) VALUES (1, 'alice', 'INBOX', 'INBOX', 'inbox');",
        )
        .unwrap();

        let mut thread_ids = Vec::with_capacity(thread_count as usize);
        let mut email_ids = Vec::with_capacity(thread_count as usize);
        {
            let tx = conn.unchecked_transaction().unwrap();
            for i in 1..=thread_count {
                let ts = 1_700_000_000_000 + i * 1_000;
                tx.execute(
                    "INSERT INTO thread (id, account_id, root) VALUES (?1, 'alice', ?2)",
                    rusqlite::params![i, format!("root-{i}@example.com")],
                )
                .unwrap();
                tx.execute(
                    "INSERT INTO email (id, account_id, thread_id, message_id, subject, from_json, to_json, cc_json, reply_to_json, received_at, is_seen, is_flagged, has_attachment, body_state)
                     VALUES (?1, 'alice', ?1, ?2, ?3, '[]', '[]', '[]', '[]', ?4, 1, 0, 1, 2)",
                    rusqlite::params![i, format!("<bench-{i}@example.com>"), format!("Report #{i}"), ts],
                )
                .unwrap();
                let att_json = format!(
                    r#"[{{"index":0,"filename":"report-{i}.pdf","mime_type":"application/pdf","size":64000}}]"#
                );
                if apply_v46 {
                    tx.execute(
                        "INSERT INTO email_body (email_id, html, text) VALUES (?1, ?2, ?3)",
                        rusqlite::params![i, &html_payload, &text_payload],
                    )
                    .unwrap();
                    tx.execute(
                        "INSERT INTO email_body_meta (email_id, attachments_json, has_remote_content, unsubscribe_json, calendar, bcc_json, last_accessed_at, byte_size)
                         VALUES (?1, ?2, 0, NULL, NULL, '[]', 1000, ?3)",
                        rusqlite::params![i, &att_json, byte_size],
                    )
                    .unwrap();
                } else {
                    tx.execute(
                        "INSERT INTO email_body (email_id, html, text, attachments_json, has_remote_content, unsubscribe_json, calendar, bcc_json, last_accessed_at, byte_size)
                         VALUES (?1, ?2, ?3, ?4, 0, NULL, NULL, '[]', 1000, ?5)",
                        rusqlite::params![i, &html_payload, &text_payload, &att_json, byte_size],
                    )
                    .unwrap();
                }
                thread_ids.push(i);
                email_ids.push(i);
            }
            tx.commit().unwrap();
        }
        conn.execute_batch("PRAGMA wal_checkpoint(TRUNCATE);")
            .unwrap();

        let placeholders = (1..=thread_ids.len())
            .map(|idx| format!("?{idx}"))
            .collect::<Vec<_>>()
            .join(", ");
        let meta_table = if apply_v46 {
            "email_body_meta"
        } else {
            "email_body"
        };
        let hydrate_sql = format!(
            "SELECT e.thread_id, e.id, eb.attachments_json
             FROM email e
             JOIN {meta_table} eb ON eb.email_id = e.id
             WHERE e.thread_id IN ({placeholders})
               AND e.has_attachment = 1
             ORDER BY e.received_at DESC, e.id DESC"
        );

        let runs = 25;
        let mut hydration_ms = Vec::with_capacity(runs);
        for _ in 0..runs {
            // Re-open read connection with mmap_size = 0 so SQLite pager cache starts cold each run.
            let reader = rusqlite::Connection::open(&db_path).unwrap();
            reader
                .execute_batch("PRAGMA query_only = ON; PRAGMA mmap_size = 0;")
                .unwrap();
            let start = Instant::now();
            let mut stmt = reader.prepare(&hydrate_sql).unwrap();
            let count = stmt
                .query_map(rusqlite::params_from_iter(thread_ids.iter()), |row| {
                    Ok((
                        row.get::<_, i64>(0)?,
                        row.get::<_, i64>(1)?,
                        row.get::<_, String>(2)?,
                    ))
                })
                .unwrap()
                .count();
            let elapsed_ms = start.elapsed().as_secs_f64() * 1_000.0;
            assert_eq!(count, thread_count as usize);
            hydration_ms.push(elapsed_ms);
        }
        hydration_ms.sort_by(|a, b| a.total_cmp(b));
        let median_ms = hydration_ms[hydration_ms.len() / 2];

        // Measure WAL growth for 20 LRU touch updates in a single transaction.
        conn.execute_batch("PRAGMA wal_checkpoint(TRUNCATE);")
            .unwrap();
        let wal_before = std::fs::metadata(&wal_path).map(|m| m.len()).unwrap_or(0);
        {
            let tx = conn.unchecked_transaction().unwrap();
            let touch_sql = format!(
                "UPDATE {meta_table}
                 SET last_accessed_at = ?2
                 WHERE email_id = ?1 AND last_accessed_at < ?3"
            );
            let mut stmt = tx.prepare(&touch_sql).unwrap();
            for &email_id in email_ids.iter().take(20) {
                stmt.execute(rusqlite::params![
                    email_id,
                    10_000_000_000_i64,
                    9_996_400_000_i64
                ])
                .unwrap();
            }
            drop(stmt);
            tx.commit().unwrap();
        }
        let wal_after = std::fs::metadata(&wal_path).map(|m| m.len()).unwrap_or(0);
        let wal_growth = wal_after.saturating_sub(wal_before);

        drop(conn);
        std::fs::remove_dir_all(&dir).ok();
        (median_ms, wal_growth)
    };

    let (before_ms, before_wal) = run_bench("v45_before", false);
    let (after_ms, after_wal) = run_bench("v46_after", true);
    let speedup = before_ms / after_ms.max(1e-9);
    let before_wal_kib = before_wal as f64 / 1024.0;
    let after_wal_kib = after_wal as f64 / 1024.0;

    println!(
        "[BENCH 152 KiB x 30 threads] hydration: before={before_ms:.3} ms -> after={after_ms:.3} ms ({speedup:.2}x faster) | touch_20 WAL: before={before_wal_kib:.2} KiB -> after={after_wal_kib:.2} KiB"
    );
    assert!(
        speedup >= 4.0,
        "expected >= 4x attachment hydration speedup, got {speedup:.2}x ({before_ms:.3} ms -> {after_ms:.3} ms)"
    );
    assert!(
        after_wal < 16 * 1024,
        "expected 20-email touch WAL growth < 16 KiB, got {after_wal_kib:.2} KiB"
    );
}

#[test]
fn email_body_and_meta_stay_consistent_across_lifecycle_and_cascade() {
    let (store, dir) = store();
    store.insert_account(&account("alice")).unwrap();
    store
        .replace_mailboxes("alice", &[mailbox("INBOX", MailboxRole::Inbox)])
        .unwrap();
    let inbox = store
        .mailbox_by_role("alice", MailboxRole::Inbox)
        .unwrap()
        .unwrap()
        .id;

    let batch: Vec<FetchedMessage> = (1..=3u32)
        .map(|i| FetchedMessage {
            uid: i,
            flags: Flags {
                seen: true,
                ..Flags::default()
            },
            internal_date: Some(1_000 * i64::from(i)),
            size: 512,
            headers: ParsedHeaders {
                message_id: Some(format!("<dual-{i}@example.com>")),
                subject: Some(format!("Dual {i}")),
                ..ParsedHeaders::default()
            },
        })
        .collect();
    store.insert_messages("alice", inbox, &batch).unwrap();
    let ids: Vec<i64> = {
        let conn = store.read();
        let mut stmt = conn
            .prepare("SELECT email_id FROM email_mailbox WHERE mailbox_id = ?1 ORDER BY uid ASC")
            .unwrap();
        stmt.query_map([inbox], |row| row.get(0))
            .unwrap()
            .map(|r| r.unwrap())
            .collect()
    };
    let (e1, e2, e3) = (ids[0], ids[1], ids[2]);

    let make_body = |tag: &str| RenderedBody {
        html: Some(format!("<p>{tag}</p>")),
        text: format!("text-{tag}"),
        bcc: vec![mail_model::Address {
            name: Some("Bcc".into()),
            email: format!("{tag}@bcc.example.com"),
        }],
        attachments: vec![Attachment {
            index: 0,
            filename: format!("{tag}.pdf"),
            mime_type: "application/pdf".into(),
            size: 1234,
        }],
        has_remote_content: true,
        unsubscribe: Some(Unsubscribe {
            https_url: Some(format!("https://example.com/unsub/{tag}")),
            mailto: None,
            one_click: true,
        }),
        calendar: Some(format!("BEGIN:VCALENDAR:{tag}")),
        sender_auth: None,
    };

    for (id, tag) in [(e1, "one"), (e2, "two"), (e3, "six")] {
        store.save_body(id, &make_body(tag)).unwrap();
    }

    // Overwriting an existing body keeps both tables updated and in sync.
    store.save_body(e1, &make_body("new")).unwrap();
    let b1 = store.body(e1).unwrap().unwrap();
    assert_eq!(b1.html.as_deref(), Some("<p>new</p>"));
    assert_eq!(b1.text, "text-new");
    assert_eq!(
        store.body_attachment(e1, 0).unwrap().unwrap().filename,
        "new.pdf"
    );
    assert_eq!(
        store
            .body_unsubscribe(e1)
            .unwrap()
            .unwrap()
            .https_url
            .as_deref(),
        Some("https://example.com/unsub/new")
    );

    let table_counts = || -> (i64, i64) {
        let conn = store.read();
        (
            conn.query_row("SELECT COUNT(*) FROM email_body", [], |r| r.get(0))
                .unwrap(),
            conn.query_row("SELECT COUNT(*) FROM email_body_meta", [], |r| r.get(0))
                .unwrap(),
        )
    };
    assert_eq!(table_counts(), (3, 3));

    // touch_body_access_batch updates email_body_meta with 1-hour cooldown.
    store.set_body_last_accessed_at(e1, 10_000).unwrap();
    store.set_body_last_accessed_at(e2, 20_000).unwrap();
    store.set_body_last_accessed_at(e3, 30_000).unwrap();
    let fresh_now = 10_000_000;
    store.touch_body_access_batch(&[(e1, fresh_now)]).unwrap();
    assert_eq!(store.body_last_accessed_at(e1).unwrap(), Some(fresh_now));
    // Within 1-hour cooldown: should not advance.
    store
        .touch_body_access_batch(&[(e1, fresh_now + 60_000)])
        .unwrap();
    assert_eq!(store.body_last_accessed_at(e1).unwrap(), Some(fresh_now));

    // evict_bodies deletes from both email_body and email_body_meta.
    let stats_before = store.body_cache_stats().unwrap();
    assert_eq!(stats_before.body_count, 3);
    let per_body = stats_before.body_bytes / 3;
    let evicted = store.evict_bodies(Some(per_body * 2), None, false).unwrap();
    assert_eq!(evicted, 1);
    assert_eq!(table_counts(), (2, 2));
    assert!(store.body(e2).unwrap().is_none());
    assert!(store.body_attachment(e2, 0).unwrap().is_none());
    assert!(store.body_unsubscribe(e2).unwrap().is_none());
    assert!(store.body_last_accessed_at(e2).unwrap().is_none());

    // Cascade delete on email removes both email_body and email_body_meta.
    store
        .write(|tx| {
            use crate::StorageResult;
            tx.execute("DELETE FROM email WHERE id = ?1", [e3])
                .storage()?;
            Ok(())
        })
        .unwrap();
    assert_eq!(table_counts(), (1, 1));
    assert!(store.body(e3).unwrap().is_none());
    assert!(store.body_last_accessed_at(e3).unwrap().is_none());

    // clear_all_bodies empties both tables.
    let cleared = store.clear_all_bodies().unwrap();
    assert_eq!(cleared, 1);
    assert_eq!(table_counts(), (0, 0));
    assert_eq!(store.body_cache_stats().unwrap().body_count, 0);

    std::fs::remove_dir_all(&dir).ok();
}

#[test]
fn fetch_location_with_size_returns_persisted_email_size() {
    let (store, dir) = store();
    store.insert_account(&account("alice")).unwrap();
    store
        .replace_mailboxes("alice", &[mailbox("INBOX", MailboxRole::Inbox)])
        .unwrap();
    let inbox = store
        .mailbox_by_role("alice", MailboxRole::Inbox)
        .unwrap()
        .unwrap()
        .id;
    let expected_size: u32 = 21_500_000;
    store
        .insert_messages(
            "alice",
            inbox,
            &[FetchedMessage {
                uid: 77,
                flags: Flags::default(),
                internal_date: Some(1_700_000_000_000),
                size: expected_size,
                headers: ParsedHeaders {
                    message_id: Some("<large@example.com>".into()),
                    subject: Some("Large attachment".into()),
                    ..ParsedHeaders::default()
                },
            }],
        )
        .unwrap();
    let threads = store
        .list_threads(
            mail_model::ThreadScope::Mailbox(inbox),
            &mail_model::ThreadFilter::default(),
            None,
            None,
            10,
        )
        .unwrap()
        .threads;
    let email_id = store.thread_email_ids(inbox, threads[0].thread_id).unwrap()[0];

    let (remote_name, uid, size) = store.fetch_location_with_size(email_id).unwrap();
    assert_eq!(remote_name, "INBOX");
    assert_eq!(uid, 77);
    assert_eq!(size, u64::from(expected_size));
    assert_eq!(
        store.fetch_location(email_id).unwrap(),
        ("INBOX".to_owned(), 77)
    );

    std::fs::remove_dir_all(&dir).ok();
}
