use mail_model::{EmailTemplate, Error, Result};
use rusqlite::{OptionalExtension, Row, params};

use crate::{StorageResult, Store};

fn normalize_title(title: &str) -> Result<String> {
    let trimmed = title.trim();
    if trimmed.is_empty() {
        return Err(Error::InvalidInput("template title cannot be empty".into()));
    }
    Ok(trimmed.to_string())
}

fn normalize_optional(value: Option<&str>) -> Option<String> {
    value
        .map(str::trim)
        .filter(|trimmed| !trimmed.is_empty())
        .map(ToOwned::to_owned)
}

fn row_to_template(row: &Row<'_>) -> rusqlite::Result<EmailTemplate> {
    let usage_count: i64 = row.get(5)?;
    Ok(EmailTemplate {
        id: row.get(0)?,
        title: row.get(1)?,
        subject: row.get(2)?,
        body: row.get(3)?,
        account_id: row.get(4)?,
        usage_count: u64::try_from(usage_count.max(0)).unwrap_or(0),
        created_at: row.get(6)?,
        updated_at: row.get(7)?,
    })
}

impl Store {
    pub fn list_templates(&self, account_id: Option<&str>) -> Result<Vec<EmailTemplate>> {
        let connection = self.read();
        let scoped = normalize_optional(account_id);
        match scoped {
            Some(account_id) => {
                let mut statement = connection
                    .prepare_cached(
                        "SELECT id, title, subject, body, account_id, usage_count, created_at, updated_at
                         FROM email_template
                         WHERE account_id IS NULL OR account_id = ?1
                         ORDER BY usage_count DESC, updated_at DESC, id DESC",
                    )
                    .storage()?;
                statement
                    .query_map([account_id], row_to_template)
                    .storage()?
                    .collect::<rusqlite::Result<_>>()
                    .storage()
            }
            None => {
                let mut statement = connection
                    .prepare_cached(
                        "SELECT id, title, subject, body, account_id, usage_count, created_at, updated_at
                         FROM email_template
                         ORDER BY usage_count DESC, updated_at DESC, id DESC",
                    )
                    .storage()?;
                statement
                    .query_map([], row_to_template)
                    .storage()?
                    .collect::<rusqlite::Result<_>>()
                    .storage()
            }
        }
    }

    pub fn create_template(
        &self,
        title: &str,
        subject: Option<&str>,
        body: &str,
        account_id: Option<&str>,
        now_ms: i64,
    ) -> Result<EmailTemplate> {
        let title = normalize_title(title)?;
        let subject = normalize_optional(subject);
        let account_id = normalize_optional(account_id);
        self.write(|transaction| {
            transaction
                .prepare_cached(
                    "INSERT INTO email_template (title, subject, body, account_id, usage_count, created_at, updated_at)
                     VALUES (?1, ?2, ?3, ?4, 0, ?5, ?5)
                     RETURNING id, title, subject, body, account_id, usage_count, created_at, updated_at",
                )
                .storage()?
                .query_row(
                    params![title, subject, body, account_id, now_ms],
                    row_to_template,
                )
                .storage()
        })
    }

    pub fn update_template(
        &self,
        id: i64,
        title: &str,
        subject: Option<&str>,
        body: &str,
        account_id: Option<&str>,
        now_ms: i64,
    ) -> Result<EmailTemplate> {
        let title = normalize_title(title)?;
        let subject = normalize_optional(subject);
        let account_id = normalize_optional(account_id);
        self.write(|transaction| {
            transaction
                .prepare_cached(
                    "UPDATE email_template
                     SET title = ?2, subject = ?3, body = ?4, account_id = ?5, updated_at = ?6
                     WHERE id = ?1
                     RETURNING id, title, subject, body, account_id, usage_count, created_at, updated_at",
                )
                .storage()?
                .query_row(
                    params![id, title, subject, body, account_id, now_ms],
                    row_to_template,
                )
                .optional()
                .storage()?
                .ok_or(Error::NotFound)
        })
    }

    pub fn delete_template(&self, id: i64) -> Result<bool> {
        self.write(|transaction| {
            let deleted = transaction
                .execute("DELETE FROM email_template WHERE id = ?1", [id])
                .storage()?;
            Ok(deleted > 0)
        })
    }

    pub fn increment_template_usage(&self, id: i64, now_ms: i64) -> Result<EmailTemplate> {
        self.write(|transaction| {
            transaction
                .prepare_cached(
                    "UPDATE email_template
                     SET usage_count = usage_count + 1, updated_at = ?2
                     WHERE id = ?1
                     RETURNING id, title, subject, body, account_id, usage_count, created_at, updated_at",
                )
                .storage()?
                .query_row(params![id, now_ms], row_to_template)
                .optional()
                .storage()?
                .ok_or(Error::NotFound)
        })
    }
}

#[cfg(test)]
#[path = "../../../tests/mail_store/templates.rs"]
mod tests;
