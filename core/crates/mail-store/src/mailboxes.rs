use std::collections::{HashMap, HashSet};

use mail_model::{Error, Mailbox, MailboxRole, RemoteMailbox, Result};
use rusqlite::{Connection, OptionalExtension, Row, Transaction, params};

use crate::accounts::advance_notified;
use crate::{StorageResult, Store, WriteTx};

const MAILBOX_BASE_COLUMNS: &str = "m.id, m.account_id, m.remote_name, m.name, m.depth, m.role, m.selectable, m.total_count, \
     CASE WHEN m.role = 'inbox' THEN \
       MAX(m.unread_count - COALESCE(( \
         SELECT SUM(mt.unread_count) FROM mailbox_thread mt \
         WHERE mt.mailbox_id = m.id AND mt.remind_at IS NOT NULL \
       ), 0), 0) \
     ELSE m.unread_count END, m.remote_unfetched_unread, m.sync_in_background, m.notify_new_mail";

const MAILBOX_COLUMNS: &str = "m.id, m.account_id, m.remote_name, m.name, m.depth, m.role, m.selectable, m.total_count, \
     CASE WHEN m.role = 'inbox' THEN \
       MAX(m.unread_count - COALESCE(( \
         SELECT SUM(mt.unread_count) FROM mailbox_thread mt \
         WHERE mt.mailbox_id = m.id AND mt.remind_at IS NOT NULL \
       ), 0), 0) \
     ELSE m.unread_count END, m.remote_unfetched_unread, m.sync_in_background, m.notify_new_mail, \
     (SELECT p.id FROM mailbox p WHERE p.account_id = m.account_id AND p.depth + 1 = m.depth \
        AND length(m.remote_name) > length(p.remote_name) + 1 \
        AND substr(m.remote_name, 1, length(p.remote_name)) = p.remote_name \
        AND substr(m.remote_name, length(p.remote_name) + 1, 1) NOT GLOB '[A-Za-z0-9]' \
      ORDER BY length(p.remote_name) DESC LIMIT 1)";

const ROLE_ORDER: &str = "CASE m.role WHEN 'inbox' THEN 0 WHEN 'drafts' THEN 1 WHEN 'sent' THEN 2 \
     WHEN 'archive' THEN 3 WHEN 'junk' THEN 4 WHEN 'trash' THEN 5 ELSE 6 END";

#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct MailboxSyncState {
    pub uidvalidity: Option<u32>,
    pub uidnext: Option<u32>,
    pub highest_modseq: Option<u64>,
    pub sync_since: Option<i64>,
    pub synced_at: Option<i64>,
}

fn mailbox_from_row_without_parent(row: &Row) -> rusqlite::Result<Mailbox> {
    Ok(Mailbox {
        id: row.get(0)?,
        account_id: row.get(1)?,
        remote_name: row.get(2)?,
        name: row.get(3)?,
        depth: row.get(4)?,
        parent_id: None,
        role: row
            .get::<_, Option<String>>(5)?
            .as_deref()
            .and_then(MailboxRole::parse),
        selectable: row.get(6)?,
        total_count: row.get(7)?,
        unread_count: row.get(8)?,
        remote_unfetched_unread: row.get(9)?,
        sync_in_background: row.get(10)?,
        notify_new_mail: row.get(11)?,
    })
}

fn assign_parent_ids(mailboxes: &mut [Mailbox]) {
    let lookup: HashMap<(&str, u32, &str), i64> = mailboxes
        .iter()
        .map(|m| {
            (
                (m.account_id.as_str(), m.depth, m.remote_name.as_str()),
                m.id,
            )
        })
        .collect();
    let parents: Vec<Option<i64>> = mailboxes
        .iter()
        .map(|m| {
            let parent_depth = m.depth.checked_sub(1)?;
            let name = m.remote_name.as_str();
            for (idx, ch) in name.char_indices().rev() {
                if !ch.is_ascii_alphanumeric()
                    && idx + ch.len_utf8() < name.len()
                    && let Some(&parent_id) =
                        lookup.get(&(m.account_id.as_str(), parent_depth, &name[..idx]))
                {
                    return Some(parent_id);
                }
            }
            None
        })
        .collect();
    for (mailbox, parent_id) in mailboxes.iter_mut().zip(parents) {
        mailbox.parent_id = parent_id;
    }
}

fn mailbox_from_row(row: &Row) -> rusqlite::Result<Mailbox> {
    Ok(Mailbox {
        id: row.get(0)?,
        account_id: row.get(1)?,
        remote_name: row.get(2)?,
        name: row.get(3)?,
        depth: row.get(4)?,
        parent_id: row.get(12)?,
        role: row
            .get::<_, Option<String>>(5)?
            .as_deref()
            .and_then(MailboxRole::parse),
        selectable: row.get(6)?,
        total_count: row.get(7)?,
        unread_count: row.get(8)?,
        remote_unfetched_unread: row.get(9)?,
        sync_in_background: row.get(10)?,
        notify_new_mail: row.get(11)?,
    })
}

pub(crate) fn list_mailboxes_sql() -> String {
    format!(
        "SELECT {MAILBOX_BASE_COLUMNS} FROM mailbox m JOIN account a ON a.id = m.account_id
         WHERE ?1 IS NULL OR m.account_id = ?1
         ORDER BY a.created_at, {ROLE_ORDER}, m.remote_name"
    )
}

impl Store {
    pub fn replace_mailboxes(
        &self,
        account_id: &str,
        remote_mailboxes: &[RemoteMailbox],
    ) -> Result<bool> {
        if !remote_mailboxes
            .iter()
            .any(|mailbox| mailbox.role == Some(MailboxRole::Inbox))
        {
            return Err(Error::Server("the server listed no INBOX".into()));
        }
        self.write(|transaction| {
            transaction
                .execute(
                    "CREATE TEMP TABLE IF NOT EXISTS seen_mailbox (remote_name TEXT PRIMARY KEY)",
                    [],
                )
                .storage()?;
            transaction
                .execute("DELETE FROM temp.seen_mailbox", [])
                .storage()?;
            let mut upsert = transaction
                .prepare_cached(
                    "INSERT INTO mailbox (account_id, remote_name, name, depth, role, selectable, sync_in_background, notify_new_mail)
                     VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)
                     ON CONFLICT (account_id, remote_name) DO UPDATE SET
                       name = excluded.name, depth = excluded.depth,
                       role = excluded.role, selectable = excluded.selectable,
                       sync_in_background = CASE WHEN excluded.role = 'inbox' THEN 1 ELSE mailbox.sync_in_background END,
                       notify_new_mail = CASE WHEN excluded.role = 'inbox' THEN 1 ELSE mailbox.notify_new_mail END
                     WHERE mailbox.name IS NOT excluded.name
                        OR mailbox.depth IS NOT excluded.depth
                        OR mailbox.role IS NOT excluded.role
                        OR mailbox.selectable IS NOT excluded.selectable
                        OR (excluded.role = 'inbox' AND (mailbox.sync_in_background = 0 OR mailbox.notify_new_mail = 0))",
                )
                .storage()?;
            let mut remember = transaction
                .prepare_cached("INSERT OR IGNORE INTO temp.seen_mailbox (remote_name) VALUES (?1)")
                .storage()?;
            let mut changed = 0usize;
            for mailbox in remote_mailboxes {
                let is_inbox = mailbox.role == Some(MailboxRole::Inbox);
                changed += upsert
                    .execute(params![
                        account_id,
                        mailbox.remote_name,
                        mailbox.name,
                        mailbox.depth,
                        mailbox.role.map(MailboxRole::as_str),
                        mailbox.selectable,
                        is_inbox,
                        is_inbox,
                    ])
                    .storage()?;
                remember.execute([&mailbox.remote_name]).storage()?;
            }
            if changed > 0 {
                transaction
                    .prepare_cached(
                        "UPDATE email_mailbox
                         SET unified = COALESCE((SELECT m.role = 'inbox' FROM mailbox m WHERE m.id = email_mailbox.mailbox_id), 0)
                         WHERE mailbox_id IN (SELECT id FROM mailbox WHERE account_id = ?1)
                           AND unified != COALESCE((SELECT m.role = 'inbox' FROM mailbox m WHERE m.id = email_mailbox.mailbox_id), 0)",
                    )
                    .storage()?
                    .execute([account_id])
                    .storage()?;
            }
            let stale_mailbox_ids: Vec<i64> = {
                let mut select_stale = transaction
                    .prepare_cached(
                        "SELECT id FROM mailbox
                         WHERE account_id = ?1
                           AND remote_name NOT IN (SELECT remote_name FROM temp.seen_mailbox)
                           AND NOT EXISTS (
                             SELECT 1 FROM email_mailbox
                             WHERE mailbox_id = mailbox.id AND uid IS NULL
                           )",
                    )
                    .storage()?;
                select_stale
                    .query_map([account_id], |row| row.get(0))
                    .storage()?
                    .collect::<rusqlite::Result<_>>()
                    .storage()?
            };
            if stale_mailbox_ids.is_empty() {
                return Ok(changed > 0);
            }
            let ids_json = serde_json::to_string(&stale_mailbox_ids)
                .map_err(|error| Error::Storage(error.to_string()))?;
            let candidate_email_ids: Vec<i64> = {
                let mut select_candidates = transaction
                    .prepare_cached(
                        "SELECT DISTINCT em.email_id
                         FROM email_mailbox em
                         JOIN json_each(?1) ids ON em.mailbox_id = ids.value",
                    )
                    .storage()?;
                select_candidates
                    .query_map([&ids_json], |row| row.get(0))
                    .storage()?
                    .collect::<rusqlite::Result<_>>()
                    .storage()?
            };
            let mut delete_mailbox = transaction
                .prepare_cached("DELETE FROM mailbox WHERE id = ?1")
                .storage()?;
            for mailbox_id in stale_mailbox_ids {
                changed += delete_mailbox.execute([mailbox_id]).storage()?;
            }
            if !candidate_email_ids.is_empty() {
                let mut delete_orphan = transaction
                    .prepare_cached(
                        "DELETE FROM email
                         WHERE id = ?1
                           AND NOT EXISTS (SELECT 1 FROM email_mailbox WHERE email_id = ?1)",
                    )
                    .storage()?;
                for email_id in candidate_email_ids {
                    delete_orphan.execute([email_id]).storage()?;
                }
            }
            Ok(changed > 0)
        })
    }

    pub fn list_mailboxes(&self, account_id: Option<&str>) -> Result<Vec<Mailbox>> {
        let connection = self.read();
        let sql = list_mailboxes_sql();
        let mut statement = connection.prepare_cached(&sql).storage()?;
        let mut mailboxes: Vec<Mailbox> = statement
            .query_map([account_id], mailbox_from_row_without_parent)
            .storage()?
            .collect::<rusqlite::Result<_>>()
            .storage()?;
        assign_parent_ids(&mut mailboxes);
        Ok(mailboxes)
    }

    pub fn mailbox(&self, mailbox_id: i64) -> Result<Mailbox> {
        let connection = self.read();
        mailbox_conn(&connection, mailbox_id)
    }

    pub fn background_sync_mailbox_ids(&self, account_id: &str) -> Result<Vec<i64>> {
        let connection = self.read();
        let mut statement = connection
            .prepare_cached(&format!(
                "SELECT m.id FROM mailbox m
                 WHERE m.account_id = ?1
                   AND m.selectable = 1
                   AND (m.role = 'inbox' OR m.sync_in_background = 1)
                 ORDER BY {ROLE_ORDER}, m.remote_name"
            ))
            .storage()?;
        statement
            .query_map([account_id], |row| row.get(0))
            .storage()?
            .collect::<rusqlite::Result<_>>()
            .storage()
    }

    /// Updates per-mailbox background sync and new-mail alert preferences.
    /// Returns `(updated_mailbox, sync_newly_enabled)`.
    ///
    /// Invariants:
    /// - Inbox always keeps background sync and alerts enabled.
    /// - Disabling background sync automatically disables alerts.
    /// - Enabling alerts on a folder advances the account notification watermark first
    ///   so existing historical unread mail does not trigger a flood of alerts.
    pub fn set_mailbox_sync_preferences(
        &self,
        mailbox_id: i64,
        sync_in_background: bool,
        notify_new_mail: bool,
    ) -> Result<(Mailbox, bool)> {
        self.write(|transaction| {
            let existing = mailbox_conn(transaction, mailbox_id)?;
            let (effective_sync, effective_notify) = if existing.role == Some(MailboxRole::Inbox) {
                (true, true)
            } else if !sync_in_background {
                (false, false)
            } else {
                (true, notify_new_mail)
            };

            let sync_newly_enabled = effective_sync && !existing.sync_in_background;
            let notify_newly_enabled = effective_notify && !existing.notify_new_mail;

            transaction
                .execute(
                    "UPDATE mailbox
                     SET sync_in_background = ?2, notify_new_mail = ?3
                     WHERE id = ?1",
                    params![mailbox_id, effective_sync, effective_notify],
                )
                .storage()?;

            if notify_newly_enabled {
                advance_notified(transaction, &existing.account_id)?;
            }

            let updated = mailbox_conn(transaction, mailbox_id)?;
            Ok((updated, sync_newly_enabled))
        })
    }

    pub fn mailbox_remote_names(&self, mailbox_ids: &[i64]) -> Result<HashMap<i64, String>> {
        if mailbox_ids.is_empty() {
            return Ok(HashMap::new());
        }
        let ids_json = serde_json::to_string(mailbox_ids)
            .map_err(|error| Error::Storage(error.to_string()))?;
        let connection = self.read();
        let mut statement = connection
            .prepare_cached(
                "SELECT DISTINCT m.id, m.remote_name
                 FROM mailbox m
                 JOIN json_each(?1) ids ON m.id = ids.value",
            )
            .storage()?;
        let rows = statement
            .query_map([ids_json], |row| {
                Ok((row.get::<_, i64>(0)?, row.get::<_, String>(1)?))
            })
            .storage()?;
        let mut result = HashMap::with_capacity(mailbox_ids.len());
        for row in rows {
            let (id, remote_name) = row.storage()?;
            result.insert(id, remote_name);
        }
        Ok(result)
    }

    pub fn mailbox_by_role(&self, account_id: &str, role: MailboxRole) -> Result<Option<Mailbox>> {
        let connection = self.read();
        mailbox_by_role_conn(&connection, account_id, role)
    }

    pub fn ensure_archive_mailbox(&self, account_id: &str) -> Result<Mailbox> {
        self.write(|transaction| ensure_archive_mailbox_tx(transaction, account_id))
    }

    pub fn insert_mailbox(
        &self,
        account_id: &str,
        remote_mailbox: &RemoteMailbox,
    ) -> Result<Mailbox> {
        self.write(|transaction| {
            transaction
                .execute(
                    "INSERT INTO mailbox (account_id, remote_name, name, depth, role, selectable)
                     VALUES (?1, ?2, ?3, ?4, ?5, ?6)
                     ON CONFLICT (account_id, remote_name) DO UPDATE SET
                       name = excluded.name,
                       depth = excluded.depth,
                       role = excluded.role,
                       selectable = excluded.selectable",
                    params![
                        account_id,
                        remote_mailbox.remote_name,
                        remote_mailbox.name,
                        remote_mailbox.depth,
                        remote_mailbox.role.map(MailboxRole::as_str),
                        remote_mailbox.selectable,
                    ],
                )
                .storage()?;
            let mailbox = transaction
                .query_row(
                    &format!(
                        "SELECT {MAILBOX_COLUMNS} FROM mailbox m
                         WHERE m.account_id = ?1 AND m.remote_name = ?2"
                    ),
                    params![account_id, remote_mailbox.remote_name],
                    mailbox_from_row,
                )
                .storage()?;
            let unified = i64::from(mailbox.role == Some(MailboxRole::Inbox));
            transaction
                .prepare_cached(
                    "UPDATE email_mailbox SET unified = ?2 WHERE mailbox_id = ?1 AND unified != ?2",
                )
                .storage()?
                .execute(params![mailbox.id, unified])
                .storage()?;
            Ok(mailbox)
        })
    }

    pub fn rename_mailbox(
        &self,
        mailbox_id: i64,
        new_remote_name: &str,
        new_name: &str,
        new_depth: u32,
        delimiter: &str,
    ) -> Result<Mailbox> {
        self.write(|transaction| {
            let existing = mailbox_conn(transaction, mailbox_id)?;
            if existing.role.is_some() {
                return Err(Error::InvalidInput(
                    "system folders cannot be renamed".into(),
                ));
            }
            if existing.remote_name == new_remote_name && existing.name == new_name {
                return Ok(existing);
            }
            transaction
                .execute(
                    "UPDATE mailbox SET remote_name = ?2, name = ?3, depth = ?4 WHERE id = ?1",
                    params![mailbox_id, new_remote_name, new_name, new_depth],
                )
                .storage()?;
            if !delimiter.is_empty() && existing.remote_name != new_remote_name {
                let old_prefix = format!("{}{}", existing.remote_name, delimiter);
                let new_prefix = format!("{}{}", new_remote_name, delimiter);
                let mut stmt = transaction
                    .prepare_cached(
                        "SELECT id, remote_name, depth FROM mailbox
                         WHERE account_id = ?1 AND id != ?2",
                    )
                    .storage()?;
                let children: Vec<(i64, String, u32)> = stmt
                    .query_map(params![existing.account_id, mailbox_id], |row| {
                        Ok((row.get(0)?, row.get(1)?, row.get(2)?))
                    })
                    .storage()?
                    .collect::<rusqlite::Result<_>>()
                    .storage()?;
                drop(stmt);
                let depth_delta = i64::from(new_depth) - i64::from(existing.depth);
                for (child_id, child_remote, child_depth) in children {
                    if let Some(suffix) = child_remote.strip_prefix(&old_prefix) {
                        let updated_remote = format!("{new_prefix}{suffix}");
                        let updated_depth = (i64::from(child_depth) + depth_delta).max(0) as u32;
                        transaction
                            .execute(
                                "UPDATE mailbox SET remote_name = ?2, depth = ?3 WHERE id = ?1",
                                params![child_id, updated_remote, updated_depth],
                            )
                            .storage()?;
                    }
                }
            }
            mailbox_conn(transaction, mailbox_id)
        })
    }

    pub fn delete_mailbox(&self, mailbox_id: i64) -> Result<Vec<i64>> {
        self.write(|transaction| {
            let existing = mailbox_conn(transaction, mailbox_id)?;
            if existing.role.is_some() {
                return Err(Error::InvalidInput(
                    "system folders cannot be deleted".into(),
                ));
            }
            transaction
                .execute("DELETE FROM mailbox WHERE id = ?1", [mailbox_id])
                .storage()?;
            transaction
                .execute(
                    "DELETE FROM email WHERE account_id = ?1
                       AND id NOT IN (SELECT email_id FROM email_mailbox)",
                    [&existing.account_id],
                )
                .storage()?;
            Ok(vec![mailbox_id])
        })
    }

    pub fn mailbox_sync_state(&self, mailbox_id: i64) -> Result<MailboxSyncState> {
        let connection = self.read();
        mailbox_sync_state_conn(&connection, mailbox_id)
    }

    pub fn synced_mailbox_ids(&self, account_id: &str) -> Result<HashSet<i64>> {
        let connection = self.read();
        let mut statement = connection
            .prepare_cached(
                "SELECT id FROM mailbox WHERE account_id = ?1 AND synced_at IS NOT NULL",
            )
            .storage()?;
        statement
            .query_map([account_id], |row| row.get(0))
            .storage()?
            .collect::<rusqlite::Result<_>>()
            .storage()
    }

    pub fn save_mailbox_sync_state(&self, mailbox_id: i64, state: &MailboxSyncState) -> Result<()> {
        self.write(|transaction| {
            transaction
                .execute(
                    "UPDATE mailbox SET uidvalidity = ?2, uidnext = ?3, highest_modseq = ?4,
                       sync_since = ?5, synced_at = ?6 WHERE id = ?1",
                    params![
                        mailbox_id,
                        state.uidvalidity,
                        state.uidnext,
                        state.highest_modseq.map(|value| value as i64),
                        state.sync_since,
                        state.synced_at,
                    ],
                )
                .storage()?;
            Ok(())
        })
    }

    pub fn set_mailbox_counts(
        &self,
        mailbox_id: i64,
        total_count: u32,
        unread_count: u32,
    ) -> Result<bool> {
        self.write(|transaction| {
            let changed = transaction
                .execute(
                    "UPDATE mailbox SET total_count = ?2, unread_count = ?3
                     WHERE id = ?1 AND (total_count != ?2 OR unread_count != ?3)",
                    params![mailbox_id, total_count, unread_count],
                )
                .storage()?;
            Ok(changed > 0)
        })
    }

    pub fn set_mailbox_total_count(&self, mailbox_id: i64, total_count: u32) -> Result<bool> {
        self.write(|transaction| {
            let changed = transaction
                .execute(
                    "UPDATE mailbox SET total_count = ?2
                     WHERE id = ?1 AND total_count != ?2",
                    params![mailbox_id, total_count],
                )
                .storage()?;
            Ok(changed > 0)
        })
    }

    pub fn set_mailbox_sync_counts(
        &self,
        mailbox_id: i64,
        total_count: u32,
        unread_count: u32,
        remote_unfetched_unread: u32,
    ) -> Result<bool> {
        self.write(|transaction| {
            let changed = transaction
                .execute(
                    "UPDATE mailbox
                     SET total_count = ?2, unread_count = ?3, remote_unfetched_unread = ?4
                     WHERE id = ?1 AND (
                         total_count != ?2 OR unread_count != ?3 OR remote_unfetched_unread != ?4
                     )",
                    params![
                        mailbox_id,
                        total_count,
                        unread_count,
                        remote_unfetched_unread
                    ],
                )
                .storage()?;
            Ok(changed > 0)
        })
    }
}

impl WriteTx<'_> {
    pub fn mailbox(&self, mailbox_id: i64) -> Result<Mailbox> {
        mailbox_conn(self.transaction, mailbox_id)
    }

    pub fn mailbox_by_role(&self, account_id: &str, role: MailboxRole) -> Result<Option<Mailbox>> {
        mailbox_by_role_conn(self.transaction, account_id, role)
    }

    pub fn ensure_archive_mailbox(&mut self, account_id: &str) -> Result<Mailbox> {
        ensure_archive_mailbox_tx(self.transaction, account_id)
    }

    pub fn mailbox_sync_state(&self, mailbox_id: i64) -> Result<MailboxSyncState> {
        mailbox_sync_state_conn(self.transaction, mailbox_id)
    }
}

fn mailbox_conn(connection: &Connection, mailbox_id: i64) -> Result<Mailbox> {
    connection
        .query_row(
            &format!("SELECT {MAILBOX_COLUMNS} FROM mailbox m WHERE m.id = ?1"),
            [mailbox_id],
            mailbox_from_row,
        )
        .optional()
        .storage()?
        .ok_or(Error::NotFound)
}

fn mailbox_by_role_conn(
    connection: &Connection,
    account_id: &str,
    role: MailboxRole,
) -> Result<Option<Mailbox>> {
    connection
        .query_row(
            &format!("SELECT {MAILBOX_COLUMNS} FROM mailbox m WHERE m.account_id = ?1 AND m.role = ?2 LIMIT 1"),
            params![account_id, role.as_str()],
            mailbox_from_row,
        )
        .optional()
        .storage()
}

fn ensure_archive_mailbox_tx(transaction: &Transaction, account_id: &str) -> Result<Mailbox> {
    if let Some(existing) = transaction
        .query_row(
            &format!(
                "SELECT {MAILBOX_COLUMNS} FROM mailbox m
                 WHERE m.account_id = ?1
                   AND (m.role = 'archive' OR lower(m.remote_name) = 'archive' OR lower(m.name) = 'archive')
                 ORDER BY CASE WHEN m.role = 'archive' THEN 0 ELSE 1 END, m.depth, m.id
                 LIMIT 1"
            ),
            [account_id],
            mailbox_from_row,
        )
        .optional()
        .storage()?
    {
        if existing.role.is_none() {
            transaction
                .execute(
                    "UPDATE mailbox SET role = 'archive' WHERE id = ?1",
                    [existing.id],
                )
                .storage()?;
            return Ok(Mailbox {
                role: Some(MailboxRole::Archive),
                ..existing
            });
        }
        return Ok(existing);
    }
    transaction
        .execute(
            "INSERT INTO mailbox (account_id, remote_name, name, depth, role, selectable)
             VALUES (?1, 'Archive', 'Archive', 0, 'archive', 1)",
            [account_id],
        )
        .storage()?;
    let id = transaction.last_insert_rowid();
    transaction
        .query_row(
            &format!("SELECT {MAILBOX_COLUMNS} FROM mailbox m WHERE m.id = ?1"),
            [id],
            mailbox_from_row,
        )
        .storage()
}

fn mailbox_sync_state_conn(connection: &Connection, mailbox_id: i64) -> Result<MailboxSyncState> {
    connection
        .query_row(
            "SELECT uidvalidity, uidnext, highest_modseq, sync_since, synced_at FROM mailbox WHERE id = ?1",
            [mailbox_id],
            |row| {
                Ok(MailboxSyncState {
                    uidvalidity: row.get(0)?,
                    uidnext: row.get(1)?,
                    highest_modseq: row.get::<_, Option<i64>>(2)?.map(|value| value as u64),
                    sync_since: row.get(3)?,
                    synced_at: row.get(4)?,
                })
            },
        )
        .optional()
        .storage()?
        .ok_or(Error::NotFound)
}

#[cfg(test)]
#[path = "../../../tests/mail_store/mailboxes.rs"]
mod tests;
