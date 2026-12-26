use mail_model::{FetchedMessage, Flags, MailboxRole, ParsedHeaders, RemoteMailbox};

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
                "UPDATE email_body SET last_accessed_at = 5000 WHERE email_id IN (?1, ?2)",
                rusqlite::params![e_old, e_new],
            )
            .unwrap();
            tx.execute(
                "UPDATE email_body SET last_accessed_at = 1000 WHERE email_id IN (?1, ?2)",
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
                    "UPDATE email_body SET last_accessed_at = ?1 WHERE email_id = ?2",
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
                    "UPDATE email_body SET last_accessed_at = ?1 WHERE email_id = ?2",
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
