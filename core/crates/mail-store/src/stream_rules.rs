use std::collections::HashSet;

use mail_model::{
    DeliveryMode, Error, Result, StreamRule, StreamScopeKind, normalize_stream_scope_value,
};
use rusqlite::{OptionalExtension, Row, params};

use crate::{StorageResult, Store};

impl Store {
    pub fn list_stream_rules(&self, account_id: Option<&str>) -> Result<Vec<StreamRule>> {
        let connection = self.read();
        let mut out = Vec::new();
        match account_id {
            Some(account_id) => {
                let mut statement = connection
                    .prepare_cached(
                        "SELECT id, account_id, scope_kind, scope_value, delivery_mode, updated_at
                         FROM stream_rule
                         WHERE account_id = ?1 OR account_id IS NULL
                         ORDER BY updated_at DESC, id DESC",
                    )
                    .storage()?;
                let rows = statement
                    .query_map([account_id], stream_rule_from_row)
                    .storage()?;
                for row in rows {
                    out.push(row.storage()?);
                }
            }
            None => {
                let mut statement = connection
                    .prepare_cached(
                        "SELECT id, account_id, scope_kind, scope_value, delivery_mode, updated_at
                         FROM stream_rule
                         ORDER BY updated_at DESC, id DESC",
                    )
                    .storage()?;
                let rows = statement.query_map([], stream_rule_from_row).storage()?;
                for row in rows {
                    out.push(row.storage()?);
                }
            }
        }
        Ok(out)
    }

    pub fn set_stream_rule(
        &self,
        account_id: Option<&str>,
        scope_kind: StreamScopeKind,
        scope_value: &str,
        delivery_mode: DeliveryMode,
        updated_at: i64,
    ) -> Result<StreamRule> {
        let normalized = normalize_stream_scope_value(scope_value);
        if normalized.is_empty() {
            return Err(Error::InvalidInput("scope_value must not be empty".into()));
        }
        let account_id = account_id.map(str::trim).filter(|value| !value.is_empty());

        self.write(|transaction| {
            let existing_id: Option<i64> = transaction
                .query_row(
                    "SELECT id FROM stream_rule
                     WHERE COALESCE(account_id, '') = COALESCE(?1, '')
                       AND scope_kind = ?2
                       AND scope_value = ?3",
                    params![account_id, scope_kind.as_str(), normalized],
                    |row| row.get(0),
                )
                .optional()
                .storage()?;

            let id = match existing_id {
                Some(id) => {
                    transaction
                        .execute(
                            "UPDATE stream_rule
                             SET delivery_mode = ?1, updated_at = ?2
                             WHERE id = ?3",
                            params![delivery_mode.as_str(), updated_at, id],
                        )
                        .storage()?;
                    id
                }
                None => {
                    transaction
                        .execute(
                            "INSERT INTO stream_rule (account_id, scope_kind, scope_value, delivery_mode, updated_at)
                             VALUES (?1, ?2, ?3, ?4, ?5)",
                            params![
                                account_id,
                                scope_kind.as_str(),
                                normalized,
                                delivery_mode.as_str(),
                                updated_at
                            ],
                        )
                        .storage()?;
                    transaction.last_insert_rowid()
                }
            };

            Ok(StreamRule {
                id,
                account_id: account_id.map(str::to_owned),
                scope_kind,
                scope_value: normalized,
                delivery_mode,
                updated_at,
            })
        })
    }

    pub fn delete_stream_rule(&self, rule_id: i64) -> Result<bool> {
        self.write(|transaction| {
            let deleted = transaction
                .execute("DELETE FROM stream_rule WHERE id = ?1", [rule_id])
                .storage()?;
            Ok(deleted > 0)
        })
    }

    pub fn list_blocked_senders(&self, account_id: Option<&str>) -> Result<Vec<StreamRule>> {
        let connection = self.read();
        let mut out = Vec::new();
        match account_id {
            Some(account_id) => {
                let mut statement = connection
                    .prepare_cached(
                        "SELECT id, account_id, scope_kind, scope_value, delivery_mode, updated_at
                         FROM stream_rule
                         WHERE scope_kind = 'sender'
                           AND delivery_mode = 'Block'
                           AND (account_id = ?1 OR account_id IS NULL)
                         ORDER BY updated_at DESC, id DESC",
                    )
                    .storage()?;
                let rows = statement
                    .query_map([account_id], stream_rule_from_row)
                    .storage()?;
                for row in rows {
                    out.push(row.storage()?);
                }
            }
            None => {
                let mut statement = connection
                    .prepare_cached(
                        "SELECT id, account_id, scope_kind, scope_value, delivery_mode, updated_at
                         FROM stream_rule
                         WHERE scope_kind = 'sender'
                           AND delivery_mode = 'Block'
                         ORDER BY updated_at DESC, id DESC",
                    )
                    .storage()?;
                let rows = statement.query_map([], stream_rule_from_row).storage()?;
                for row in rows {
                    out.push(row.storage()?);
                }
            }
        }
        Ok(out)
    }

    pub fn block_sender(
        &self,
        account_id: Option<&str>,
        sender_email: &str,
        updated_at: i64,
    ) -> Result<StreamRule> {
        let normalized = normalize_stream_scope_value(sender_email);
        if normalized.is_empty() {
            return Err(Error::InvalidInput("sender_email must not be empty".into()));
        }
        if self.is_own_account_email(&normalized)? {
            return Err(Error::InvalidInput(
                "cannot block your own account email address".into(),
            ));
        }
        self.set_stream_rule(
            account_id,
            StreamScopeKind::Sender,
            &normalized,
            DeliveryMode::Block,
            updated_at,
        )
    }

    pub fn unblock_sender(&self, account_id: Option<&str>, sender_email: &str) -> Result<bool> {
        let normalized = normalize_stream_scope_value(sender_email);
        if normalized.is_empty() {
            return Ok(false);
        }
        let account_id = account_id.map(str::trim).filter(|value| !value.is_empty());
        self.write(|transaction| {
            let deleted = match account_id {
                Some(account_id) => transaction
                    .execute(
                        "DELETE FROM stream_rule
                         WHERE (account_id = ?1 OR account_id IS NULL)
                           AND scope_kind = 'sender'
                           AND scope_value = ?2
                           AND delivery_mode = 'Block'",
                        params![account_id, normalized],
                    )
                    .storage()?,
                None => transaction
                    .execute(
                        "DELETE FROM stream_rule
                         WHERE scope_kind = 'sender'
                           AND scope_value = ?1
                           AND delivery_mode = 'Block'",
                        params![normalized],
                    )
                    .storage()?,
            };
            Ok(deleted > 0)
        })
    }

    pub fn is_own_account_email(&self, email: &str) -> Result<bool> {
        let normalized = normalize_stream_scope_value(email);
        if normalized.is_empty() {
            return Ok(false);
        }
        let connection = self.read();
        let exists: bool = connection
            .prepare_cached("SELECT EXISTS(SELECT 1 FROM account WHERE LOWER(TRIM(email)) = ?1)")
            .storage()?
            .query_row([normalized], |row| row.get(0))
            .storage()?;
        Ok(exists)
    }

    /// Returns the set of normalized blocked sender addresses applicable to `account_id`,
    /// excluding any of the user's own configured account email addresses.
    pub fn blocked_sender_set(&self, account_id: &str) -> Result<HashSet<String>> {
        let connection = self.read();
        let mut statement = connection
            .prepare_cached(
                "SELECT sr.scope_value
                 FROM stream_rule sr
                 WHERE sr.scope_kind = 'sender'
                   AND sr.delivery_mode = 'Block'
                   AND (sr.account_id = ?1 OR sr.account_id IS NULL)
                   AND NOT EXISTS (
                       SELECT 1 FROM account own
                       WHERE LOWER(TRIM(own.email)) = sr.scope_value
                   )",
            )
            .storage()?;
        let rows = statement
            .query_map([account_id], |row| row.get::<_, String>(0))
            .storage()?;
        let mut out = HashSet::new();
        for row in rows {
            out.insert(normalize_stream_scope_value(&row.storage()?));
        }
        Ok(out)
    }
}

fn stream_rule_from_row(row: &Row<'_>) -> rusqlite::Result<StreamRule> {
    let scope_kind_raw: String = row.get(2)?;
    let delivery_mode_raw: String = row.get(4)?;
    let scope_kind = StreamScopeKind::parse(&scope_kind_raw).ok_or_else(|| {
        rusqlite::Error::FromSqlConversionFailure(
            2,
            rusqlite::types::Type::Text,
            Box::new(std::io::Error::new(
                std::io::ErrorKind::InvalidData,
                format!("unknown stream scope_kind: {scope_kind_raw}"),
            )),
        )
    })?;
    let delivery_mode = DeliveryMode::parse(&delivery_mode_raw).ok_or_else(|| {
        rusqlite::Error::FromSqlConversionFailure(
            4,
            rusqlite::types::Type::Text,
            Box::new(std::io::Error::new(
                std::io::ErrorKind::InvalidData,
                format!("unknown stream delivery_mode: {delivery_mode_raw}"),
            )),
        )
    })?;
    Ok(StreamRule {
        id: row.get(0)?,
        account_id: row.get(1)?,
        scope_kind,
        scope_value: row.get(3)?,
        delivery_mode,
        updated_at: row.get(5)?,
    })
}

#[cfg(test)]
mod tests {
    use std::path::PathBuf;
    use std::sync::atomic::{AtomicU64, Ordering};

    use mail_model::{
        Account, Authentication, Category, DeliveryMode, Security, ServerEndpoint, StreamScopeKind,
        resolve_delivery_mode,
    };

    use crate::Store;

    static TEST_COUNTER: AtomicU64 = AtomicU64::new(1);

    struct TempDb(PathBuf);

    impl Drop for TempDb {
        fn drop(&mut self) {
            let _ = std::fs::remove_file(&self.0);
            let _ = std::fs::remove_file(self.0.with_extension("db-wal"));
            let _ = std::fs::remove_file(self.0.with_extension("db-shm"));
        }
    }

    fn temp_store() -> (TempDb, Store) {
        let seq = TEST_COUNTER.fetch_add(1, Ordering::Relaxed);
        let path = std::env::temp_dir().join(format!(
            "puremail_stream_rules_test_{}_{}.db",
            std::process::id(),
            seq
        ));
        let store = Store::open(&path).expect("open store");
        (TempDb(path), store)
    }

    fn seed_account(store: &Store, id: &str, email: &str) -> String {
        let endpoint = ServerEndpoint {
            host: "imap.example.org".into(),
            port: 993,
            security: Security::Tls,
        };
        let account = Account {
            id: id.into(),
            email: email.into(),
            display_name: "Test User".into(),
            username: email.into(),
            smtp_username: None,
            imap: endpoint.clone(),
            smtp: endpoint,
            color: 0xFF2D7FF9,
            created_at: 1,
            authentication: Authentication::Password,
            oauth_server: None,
        };
        store.insert_account(&account).expect("insert account");
        account.id
    }

    #[test]
    fn stream_rule_crud_and_upsert_normalization() {
        let (_dir, store) = temp_store();
        let acc1 = seed_account(&store, "acc-1", "alice@example.org");
        let acc2 = seed_account(&store, "acc-2", "bob@example.org");

        let created = store
            .set_stream_rule(
                Some(&acc1),
                StreamScopeKind::Sender,
                "  Alerts@CI.Example.Org  ",
                DeliveryMode::ScheduledDigest,
                100,
            )
            .expect("create rule");
        assert_eq!(created.scope_value, "alerts@ci.example.org");
        assert_eq!(created.delivery_mode, DeliveryMode::ScheduledDigest);

        // Upserting the same normalized key updates in place without duplicating.
        let updated = store
            .set_stream_rule(
                Some(&acc1),
                StreamScopeKind::Sender,
                "alerts@ci.example.org",
                DeliveryMode::SilentInInbox,
                200,
            )
            .expect("update rule");
        assert_eq!(updated.id, created.id);
        assert_eq!(updated.delivery_mode, DeliveryMode::SilentInInbox);
        assert_eq!(updated.updated_at, 200);

        // Global rule (account_id = None) is visible to both accounts.
        let global = store
            .set_stream_rule(
                None,
                StreamScopeKind::Category,
                "Updates",
                DeliveryMode::ScheduledDigest,
                150,
            )
            .expect("create global rule");

        let acc1_rules = store.list_stream_rules(Some(&acc1)).expect("list acc1");
        assert_eq!(acc1_rules.len(), 2);
        let acc2_rules = store.list_stream_rules(Some(&acc2)).expect("list acc2");
        assert_eq!(acc2_rules.len(), 1);
        assert_eq!(acc2_rules[0].id, global.id);

        let all_rules = store.list_stream_rules(None).expect("list all");
        assert_eq!(all_rules.len(), 2);

        assert!(store.delete_stream_rule(created.id).expect("delete rule"));
        assert!(
            !store
                .delete_stream_rule(created.id)
                .expect("delete missing")
        );
        assert_eq!(
            store
                .list_stream_rules(Some(&acc1))
                .expect("after delete")
                .len(),
            1
        );
    }

    #[test]
    fn precedence_and_cross_account_isolation() {
        let (_dir, store) = temp_store();
        let acc1 = seed_account(&store, "acc-1", "alice@example.org");
        let acc2 = seed_account(&store, "acc-2", "bob@example.org");

        // Default is BurstCoalesced when no rules exist.
        assert_eq!(
            resolve_delivery_mode(
                &acc1,
                Some("stream:alerts@ci.example.org"),
                Some("alerts@ci.example.org"),
                Category::Updates,
                &[],
            ),
            DeliveryMode::BurstCoalesced
        );

        store
            .set_stream_rule(
                None,
                StreamScopeKind::Category,
                "updates",
                DeliveryMode::SilentInInbox,
                10,
            )
            .unwrap();
        let rules = store.list_stream_rules(None).unwrap();
        assert_eq!(
            resolve_delivery_mode(
                &acc1,
                Some("stream:alerts@ci.example.org"),
                Some("alerts@ci.example.org"),
                Category::Updates,
                &rules,
            ),
            DeliveryMode::SilentInInbox
        );

        // Domain beats category.
        store
            .set_stream_rule(
                Some(&acc1),
                StreamScopeKind::Domain,
                "ci.example.org",
                DeliveryMode::ScheduledDigest,
                20,
            )
            .unwrap();
        let rules = store.list_stream_rules(None).unwrap();
        assert_eq!(
            resolve_delivery_mode(
                &acc1,
                Some("stream:alerts@ci.example.org"),
                Some("alerts@ci.example.org"),
                Category::Updates,
                &rules,
            ),
            DeliveryMode::ScheduledDigest
        );
        // Cross-account isolation: acc2 does NOT inherit acc1's domain rule.
        assert_eq!(
            resolve_delivery_mode(
                &acc2,
                Some("stream:alerts@ci.example.org"),
                Some("alerts@ci.example.org"),
                Category::Updates,
                &rules,
            ),
            DeliveryMode::SilentInInbox
        );

        // Sender beats domain.
        store
            .set_stream_rule(
                Some(&acc1),
                StreamScopeKind::Sender,
                "alerts@ci.example.org",
                DeliveryMode::Instant,
                30,
            )
            .unwrap();
        let rules = store.list_stream_rules(None).unwrap();
        assert_eq!(
            resolve_delivery_mode(
                &acc1,
                Some("stream:alerts@ci.example.org"),
                Some("alerts@ci.example.org"),
                Category::Updates,
                &rules,
            ),
            DeliveryMode::Instant
        );

        // Stream beats sender.
        store
            .set_stream_rule(
                Some(&acc1),
                StreamScopeKind::Stream,
                "stream:alerts@ci.example.org",
                DeliveryMode::SilentInInbox,
                40,
            )
            .unwrap();
        let rules = store.list_stream_rules(None).unwrap();
        assert_eq!(
            resolve_delivery_mode(
                &acc1,
                Some("stream:alerts@ci.example.org"),
                Some("alerts@ci.example.org"),
                Category::Updates,
                &rules,
            ),
            DeliveryMode::SilentInInbox
        );
    }

    #[test]
    fn block_sender_persists_normalizes_and_rejects_own_accounts() {
        let (_dir, store) = temp_store();
        let acc1 = seed_account(&store, "acc-1", "Alice@Example.Org");
        let acc2 = seed_account(&store, "acc-2", "bob@example.org");

        // Blocking own account address (any casing/whitespace) is rejected.
        assert!(
            store
                .block_sender(Some(&acc1), "  alice@example.org ", 100)
                .is_err()
        );
        assert!(
            store
                .block_sender(Some(&acc1), "BOB@EXAMPLE.ORG", 100)
                .is_err()
        );

        let blocked = store
            .block_sender(Some(&acc1), "  Deals@Promo-Alerts.COM ", 100)
            .expect("block sender");
        assert_eq!(blocked.scope_kind, StreamScopeKind::Sender);
        assert_eq!(blocked.scope_value, "deals@promo-alerts.com");
        assert_eq!(blocked.delivery_mode, DeliveryMode::Block);

        // Non-block stream rules do not appear in list_blocked_senders.
        store
            .set_stream_rule(
                Some(&acc1),
                StreamScopeKind::Sender,
                "news@example.com",
                DeliveryMode::ScheduledDigest,
                110,
            )
            .unwrap();

        let acc1_blocked = store.list_blocked_senders(Some(&acc1)).unwrap();
        assert_eq!(acc1_blocked.len(), 1);
        assert_eq!(acc1_blocked[0].scope_value, "deals@promo-alerts.com");

        // Cross-account isolation.
        assert!(store.list_blocked_senders(Some(&acc2)).unwrap().is_empty());
        assert!(
            store
                .blocked_sender_set(&acc1)
                .unwrap()
                .contains("deals@promo-alerts.com")
        );
        assert!(store.blocked_sender_set(&acc2).unwrap().is_empty());

        // Unblock removes the rule immediately.
        assert!(
            store
                .unblock_sender(Some(&acc1), "DEALS@PROMO-ALERTS.COM")
                .unwrap()
        );
        assert!(
            !store
                .unblock_sender(Some(&acc1), "deals@promo-alerts.com")
                .unwrap()
        );
        assert!(store.list_blocked_senders(Some(&acc1)).unwrap().is_empty());
    }

    #[test]
    fn block_sender_overrides_preserved_stream_rule_and_unblock_restores_it() {
        let (_dir, store) = temp_store();
        let acc1 = seed_account(&store, "acc-1", "alice@example.org");
        let stream_key = "list:updates.example.org";
        let sender = "bot@updates.example.org";

        store
            .set_stream_rule(
                Some(&acc1),
                StreamScopeKind::Stream,
                stream_key,
                DeliveryMode::Instant,
                10,
            )
            .unwrap();
        store.block_sender(Some(&acc1), sender, 20).unwrap();

        let rules = store.list_stream_rules(None).unwrap();
        assert_eq!(
            resolve_delivery_mode(
                &acc1,
                Some(stream_key),
                Some(sender),
                Category::Updates,
                &rules,
            ),
            DeliveryMode::Block
        );

        // Unblocking removes only the sender block rule; the STREAM rule remains and resumes.
        assert!(store.unblock_sender(Some(&acc1), sender).unwrap());
        let rules_after_unblock = store.list_stream_rules(None).unwrap();
        assert_eq!(
            resolve_delivery_mode(
                &acc1,
                Some(stream_key),
                Some(sender),
                Category::Updates,
                &rules_after_unblock,
            ),
            DeliveryMode::Instant
        );
    }
}
