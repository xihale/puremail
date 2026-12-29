use std::collections::HashSet;

use mail_model::{
    Account, Authentication, Error, Result, Security, ServerConfig, ServerEndpoint, now_millis,
};
use rusqlite::{Connection, OptionalExtension, Row, params};

use crate::{StorageResult, Store};

const ACCOUNT_COLOR_COUNT: u32 = 12;

const ACCOUNT_COLUMNS: &str = "id, email, display_name, username, imap_host, imap_port, imap_security, \
     smtp_host, smtp_port, smtp_security, color, created_at, authentication, oauth_server, smtp_username, sync_window_days";

pub(crate) fn advance_notified(connection: &Connection, account_id: &str) -> Result<()> {
    let Some((current_until, current_email_id)) = connection
        .prepare_cached("SELECT notified_until, notified_email_id FROM account WHERE id = ?1")
        .storage()?
        .query_row([account_id], |row| {
            Ok((row.get::<_, i64>(0)?, row.get::<_, i64>(1)?))
        })
        .optional()
        .storage()?
    else {
        return Ok(());
    };

    let now = now_millis();
    let mut next_until = current_until.max(0);
    let mut next_email_id = current_email_id.max(0);

    let inbox_ids: Vec<i64> = {
        let mut statement = connection
            .prepare_cached(
                "SELECT id FROM mailbox WHERE account_id = ?1 AND (role = 'inbox' OR notify_new_mail = 1)",
            )
            .storage()?;
        statement
            .query_map([account_id], |row| row.get(0))
            .storage()?
            .collect::<rusqlite::Result<_>>()
            .storage()?
    };

    if !inbox_ids.is_empty() {
        let mut max_id_stmt = connection
            .prepare_cached("SELECT max(email_id) FROM email_mailbox WHERE mailbox_id = ?1")
            .storage()?;
        let mut max_received_stmt = connection
            .prepare_cached(
                "SELECT e.received_at
                 FROM email e
                 WHERE e.account_id = ?1
                   AND e.received_at > ?2
                   AND e.received_at <= ?3
                   AND EXISTS (
                     SELECT 1 FROM email_mailbox em
                     WHERE em.mailbox_id = ?4 AND em.email_id = e.id
                   )
                 ORDER BY e.received_at DESC
                 LIMIT 1",
            )
            .storage()?;

        for mailbox_id in inbox_ids {
            let max_id: Option<i64> = max_id_stmt
                .query_row([mailbox_id], |row| row.get(0))
                .storage()?;
            let Some(max_id) = max_id else {
                continue;
            };
            next_email_id = next_email_id.max(max_id);

            if next_until < now
                && let Some(received_at) = max_received_stmt
                    .query_row(params![account_id, next_until, now, mailbox_id], |row| {
                        row.get::<_, i64>(0)
                    })
                    .optional()
                    .storage()?
            {
                next_until = next_until.max(received_at);
            }
        }
    }

    if next_until > current_until || next_email_id > current_email_id {
        connection
            .prepare_cached(
                "UPDATE account SET notified_until = ?2, notified_email_id = ?3 WHERE id = ?1",
            )
            .storage()?
            .execute(params![account_id, next_until, next_email_id])
            .storage()?;
    }
    Ok(())
}

fn account_from_row(row: &Row) -> rusqlite::Result<Account> {
    Ok(Account {
        id: row.get(0)?,
        email: row.get(1)?,
        display_name: row.get(2)?,
        username: row.get(3)?,
        smtp_username: row.get(14)?,
        imap: ServerEndpoint {
            host: row.get(4)?,
            port: row.get(5)?,
            security: Security::parse(&row.get::<_, String>(6)?),
        },
        smtp: ServerEndpoint {
            host: row.get(7)?,
            port: row.get(8)?,
            security: Security::parse(&row.get::<_, String>(9)?),
        },
        color: row.get(10)?,
        created_at: row.get(11)?,
        authentication: Authentication::parse(&row.get::<_, String>(12)?),
        oauth_server: row
            .get::<_, Option<String>>(13)?
            .and_then(|json| serde_json::from_str(&json).ok()),
        sync_window_days: row.get(15)?,
    })
}

impl Store {
    pub fn notified_until(&self, account_id: &str) -> Result<(i64, i64)> {
        self.read()
            .query_row(
                "SELECT notified_until, notified_email_id FROM account WHERE id = ?1",
                [account_id],
                |row| Ok((row.get(0)?, row.get(1)?)),
            )
            .optional()
            .storage()?
            .ok_or(Error::NotFound)
    }

    pub fn set_notified_until(&self, account_id: &str, at: i64) -> Result<()> {
        self.write(|transaction| {
            transaction
                .execute(
                    "UPDATE account SET notified_until = max(notified_until, ?2),
                       notified_email_id = max(notified_email_id, coalesce((SELECT max(id) FROM email WHERE account_id = ?1), 0))
                     WHERE id = ?1",
                    params![account_id, at],
                )
                .storage()?;
            Ok(())
        })
    }

    pub fn advance_notified_until(&self, account_id: &str) -> Result<()> {
        self.write(|transaction| advance_notified(transaction, account_id))
    }

    pub fn insert_account(&self, account: &Account) -> Result<()> {
        self.write(|transaction| {
            transaction
                .execute(
                    &format!("INSERT INTO account ({ACCOUNT_COLUMNS}) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, ?15, ?16)"),
                    params![
                        account.id,
                        account.email,
                        account.display_name,
                        account.username,
                        account.imap.host,
                        account.imap.port,
                        account.imap.security.as_str(),
                        account.smtp.host,
                        account.smtp.port,
                        account.smtp.security.as_str(),
                        account.color,
                        account.created_at,
                        account.authentication.as_str(),
                        account
                            .oauth_server
                            .as_ref()
                            .and_then(|server| serde_json::to_string(server).ok()),
                        account.smtp_username,
                        account.sync_window_days,
                    ],
                )
                .storage()?;
            Ok(())
        })
    }

    pub fn list_accounts(&self) -> Result<Vec<Account>> {
        let connection = self.read();
        let mut statement = connection
            .prepare_cached(&format!(
                "SELECT {ACCOUNT_COLUMNS} FROM account ORDER BY created_at"
            ))
            .storage()?;
        statement
            .query_map([], account_from_row)
            .storage()?
            .collect::<rusqlite::Result<_>>()
            .storage()
    }

    pub fn account(&self, account_id: &str) -> Result<Account> {
        let connection = self.read();
        connection
            .query_row(
                &format!("SELECT {ACCOUNT_COLUMNS} FROM account WHERE id = ?1"),
                [account_id],
                account_from_row,
            )
            .optional()
            .storage()?
            .ok_or(Error::NotFound)
    }

    pub fn has_account_for(&self, email: &str) -> Result<bool> {
        self.read()
            .query_row(
                "SELECT EXISTS(SELECT 1 FROM account WHERE lower(email) = lower(trim(?1)))",
                [email],
                |row| row.get(0),
            )
            .storage()
    }

    pub fn next_account_color(&self) -> Result<u32> {
        let connection = self.read();
        connection
            .query_row(
                "WITH RECURSIVE palette(color) AS (
                   SELECT 0 UNION ALL SELECT color + 1 FROM palette WHERE color + 1 < ?1
                 )
                 SELECT palette.color FROM palette
                 LEFT JOIN account ON account.color % ?1 = palette.color
                 GROUP BY palette.color
                 ORDER BY COUNT(account.id), random()
                 LIMIT 1",
                [ACCOUNT_COLOR_COUNT],
                |row| row.get(0),
            )
            .storage()
    }

    pub fn set_account_color(&self, account_id: &str, color: u32) -> Result<()> {
        self.write(|transaction| {
            transaction
                .execute(
                    "UPDATE account SET color = ?2 WHERE id = ?1",
                    params![account_id, color % ACCOUNT_COLOR_COUNT],
                )
                .storage()?;
            Ok(())
        })
    }

    pub fn account_sync_window_days(&self, account_id: &str) -> Result<u32> {
        self.read()
            .query_row(
                "SELECT sync_window_days FROM account WHERE id = ?1",
                [account_id],
                |row| row.get(0),
            )
            .optional()
            .storage()?
            .ok_or(Error::NotFound)
    }

    /// Updates the account's sync window (in days; `0` means all mail).
    /// Returns `true` if the window was widened (requiring a sync to fetch older messages).
    pub fn set_account_sync_window_days(
        &self,
        account_id: &str,
        sync_window_days: u32,
    ) -> Result<bool> {
        self.write(|transaction| {
            let previous: u32 = transaction
                .query_row(
                    "SELECT sync_window_days FROM account WHERE id = ?1",
                    [account_id],
                    |row| row.get(0),
                )
                .optional()
                .storage()?
                .ok_or(Error::NotFound)?;

            if previous == sync_window_days {
                return Ok(false);
            }

            transaction
                .execute(
                    "UPDATE account SET sync_window_days = ?2 WHERE id = ?1",
                    params![account_id, sync_window_days],
                )
                .storage()?;

            let widened =
                (sync_window_days == 0 && previous != 0) || (previous != 0 && sync_window_days > previous);

            if widened {
                transaction
                    .execute(
                        "UPDATE mailbox SET sync_since = NULL, synced_at = NULL WHERE account_id = ?1",
                        [account_id],
                    )
                    .storage()?;
            } else {
                // Shortening applies to future syncs without deleting already-cached local emails.
                transaction
                    .execute(
                        "UPDATE mailbox SET sync_since = NULL WHERE account_id = ?1",
                        [account_id],
                    )
                    .storage()?;
            }

            Ok(widened)
        })
    }

    pub fn rename_account(&self, account_id: &str, display_name: &str) -> Result<()> {
        self.write(|transaction| {
            transaction
                .execute(
                    "UPDATE account SET display_name = ?2 WHERE id = ?1",
                    params![account_id, display_name],
                )
                .storage()?;
            Ok(())
        })
    }

    pub fn update_servers(&self, account_id: &str, servers: &ServerConfig) -> Result<()> {
        self.write(|transaction| {
            transaction
                .execute(
                    "UPDATE account SET username = ?2, smtp_username = ?3,
                       imap_host = ?4, imap_port = ?5, imap_security = ?6,
                       smtp_host = ?7, smtp_port = ?8, smtp_security = ?9
                     WHERE id = ?1",
                    params![
                        account_id,
                        servers.username,
                        servers.smtp_username,
                        servers.imap.host,
                        servers.imap.port,
                        servers.imap.security.as_str(),
                        servers.smtp.host,
                        servers.smtp.port,
                        servers.smtp.security.as_str(),
                    ],
                )
                .storage()?;
            Ok(())
        })
    }

    pub fn delete_account(&self, account_id: &str) -> Result<()> {
        self.write(|transaction| {
            transaction
                .execute("DELETE FROM account WHERE id = ?1", [account_id])
                .storage()?;
            Ok(())
        })
    }

    pub fn set_account_aliases(&self, account_id: &str, aliases: &[String]) -> Result<()> {
        let mut normalized: Vec<String> = Vec::new();
        let mut seen = HashSet::new();
        for alias in aliases {
            let trimmed = alias.trim().to_ascii_lowercase();
            if !trimmed.is_empty() && seen.insert(trimmed.clone()) {
                normalized.push(trimmed);
            }
        }
        self.write(|transaction| {
            transaction
                .execute(
                    "DELETE FROM account_alias WHERE account_id = ?1",
                    [account_id],
                )
                .storage()?;
            let mut insert = transaction
                .prepare_cached(
                    "INSERT OR IGNORE INTO account_alias (account_id, email) VALUES (?1, ?2)",
                )
                .storage()?;
            for alias in &normalized {
                insert.execute(params![account_id, alias]).storage()?;
            }
            Ok(())
        })
    }

    pub fn account_direct_addresses(&self, account_id: &str) -> Result<HashSet<String>> {
        let connection = self.read();
        let mut addresses = HashSet::new();
        if let Some(primary) = connection
            .prepare_cached("SELECT email FROM account WHERE id = ?1")
            .storage()?
            .query_row([account_id], |row| row.get::<_, String>(0))
            .optional()
            .storage()?
        {
            let trimmed = primary.trim().to_ascii_lowercase();
            if !trimmed.is_empty() {
                addresses.insert(trimmed);
            }
        }
        let mut stmt = connection
            .prepare_cached("SELECT email FROM account_alias WHERE account_id = ?1")
            .storage()?;
        let rows = stmt
            .query_map([account_id], |row| row.get::<_, String>(0))
            .storage()?;
        for row in rows {
            let trimmed = row.storage()?.trim().to_ascii_lowercase();
            if !trimmed.is_empty() {
                addresses.insert(trimmed);
            }
        }
        Ok(addresses)
    }
}

#[cfg(test)]
#[path = "../../../tests/mail_store/accounts.rs"]
mod tests;
