use mail_model::{Result, now_millis};
use rusqlite::{Connection, OptionalExtension, Row, Transaction, params, params_from_iter};

use crate::{StorageResult, Store, WriteTx, placeholders};

const OUTBOX_RETRY_CHUNK_SIZE: usize = 500;

const OUTBOX_OPERATION_COLUMNS: &str =
    "id, account_id, payload, attempts, in_flight, failed, edit_paused, last_error, created_at";

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PendingOperation {
    pub id: i64,
    pub account_id: String,
    pub kind: String,
    pub payload: String,
    pub attempts: u32,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct OutboxOperation {
    pub id: i64,
    pub account_id: String,
    pub payload: String,
    pub attempts: u32,
    pub in_flight: bool,
    pub failed: bool,
    pub edit_paused: bool,
    pub last_error: Option<String>,
    pub created_at: i64,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ReleaseOutboxEditOutcome {
    pub account_id: String,
    pub overdue_scheduled: bool,
    pub should_drain: bool,
}

pub const OVERDUE_SCHEDULED_EDIT_ERROR: &str = "scheduled send time passed while editing";

pub enum OperationRewrite {
    Replace { id: i64, payload: String },
    Remove { id: i64 },
}

impl Store {
    pub fn enqueue_operation(
        &self,
        account_id: &str,
        kind: &str,
        payload: &str,
        rewrites: &[OperationRewrite],
        not_before: i64,
    ) -> Result<i64> {
        self.write(|transaction| {
            enqueue_operation_tx(transaction, account_id, kind, payload, rewrites, not_before)
        })
    }

    pub fn enqueue_operation_with_blob(
        &self,
        account_id: &str,
        kind: &str,
        payload: &str,
        raw: &[u8],
        rewrites: &[OperationRewrite],
        not_before: i64,
    ) -> Result<i64> {
        self.write(|transaction| {
            let id =
                enqueue_operation_tx(transaction, account_id, kind, payload, rewrites, not_before)?;
            transaction
                .execute(
                    "INSERT INTO pending_op_blob (op_id, raw) VALUES (?1, ?2)",
                    params![id, raw],
                )
                .storage()?;
            Ok(id)
        })
    }

    pub fn operation_blob(&self, op_id: i64) -> Result<Option<Vec<u8>>> {
        let connection = self.read();
        connection
            .query_row(
                "SELECT raw FROM pending_op_blob WHERE op_id = ?1",
                [op_id],
                |row| row.get(0),
            )
            .optional()
            .storage()
    }

    pub fn waiting_operations(
        &self,
        account_id: &str,
        kind: &str,
    ) -> Result<Vec<PendingOperation>> {
        self.query_operations(
            "SELECT id, account_id, kind, payload, attempts FROM pending_op
             WHERE account_id = ?1 AND kind = ?2 AND in_flight = 0 AND failed = 0 AND edit_paused = 0 ORDER BY id",
            params![account_id, kind],
        )
    }

    pub fn due_operations(&self, account_id: &str, now: i64) -> Result<Vec<PendingOperation>> {
        self.query_operations(
            "SELECT id, account_id, kind, payload, attempts FROM pending_op
             WHERE account_id = ?1 AND failed = 0 AND edit_paused = 0 AND next_retry_at <= ?2 ORDER BY id",
            params![account_id, now],
        )
    }

    fn query_operations(
        &self,
        sql: &str,
        parameters: impl rusqlite::Params,
    ) -> Result<Vec<PendingOperation>> {
        let connection = self.read();
        let mut statement = connection.prepare_cached(sql).storage()?;
        statement
            .query_map(parameters, |row| {
                Ok(PendingOperation {
                    id: row.get(0)?,
                    account_id: row.get(1)?,
                    kind: row.get(2)?,
                    payload: row.get(3)?,
                    attempts: row.get(4)?,
                })
            })
            .storage()?
            .collect::<rusqlite::Result<_>>()
            .storage()
    }

    pub fn next_operation_retry_at(&self, account_id: &str) -> Result<Option<i64>> {
        let connection = self.read();
        connection
            .query_row(
                "SELECT MIN(next_retry_at) FROM pending_op WHERE account_id = ?1 AND failed = 0 AND edit_paused = 0",
                [account_id],
                |row| row.get(0),
            )
            .optional()
            .storage()
            .map(Option::flatten)
    }

    pub fn has_pending_operations(&self, account_id: &str) -> Result<bool> {
        Ok(self.next_operation_retry_at(account_id)?.is_some())
    }

    pub fn begin_operation(&self, id: i64) -> Result<Option<String>> {
        self.write(|transaction| {
            transaction
                .query_row(
                    "UPDATE pending_op SET in_flight = 1 WHERE id = ?1 AND failed = 0 AND edit_paused = 0 RETURNING payload",
                    [id],
                    |row| row.get(0),
                )
                .optional()
                .storage()
        })
    }

    pub fn complete_operation(&self, id: i64) -> Result<()> {
        self.write(|transaction| {
            transaction
                .execute("DELETE FROM pending_op WHERE id = ?1", [id])
                .storage()?;
            Ok(())
        })
    }

    pub fn postpone_operation(
        &self,
        id: i64,
        attempts: u32,
        next_retry_at: i64,
        error: &str,
    ) -> Result<()> {
        self.write(|transaction| {
            transaction
                .execute(
                    "UPDATE pending_op SET in_flight = 0, attempts = ?2, next_retry_at = ?3, last_error = ?4 WHERE id = ?1",
                    params![id, attempts, next_retry_at, error],
                )
                .storage()?;
            Ok(())
        })
    }

    pub fn fail_operation(&self, id: i64, error: &str) -> Result<()> {
        self.write(|transaction| {
            transaction
                .execute("UPDATE pending_op SET in_flight = 0, failed = 1, last_error = ?2 WHERE id = ?1", params![id, error])
                .storage()?;
            Ok(())
        })
    }

    pub fn rewrite_operations(&self, rewrites: &[OperationRewrite]) -> Result<()> {
        if rewrites.is_empty() {
            return Ok(());
        }
        self.write(|transaction| rewrite_operations_tx(transaction, rewrites))
    }

    pub fn update_send_state(&self, id: i64, state: &str) -> Result<()> {
        self.write(|transaction| {
            transaction
                .execute(
                    "UPDATE pending_op
                     SET payload = json_set(payload, '$.state', ?2)
                     WHERE id = ?1 AND kind = 'send' AND json_valid(payload)",
                    params![id, state],
                )
                .storage()?;
            Ok(())
        })
    }

    pub fn reset_operation_retries(&self, account_id: &str) -> Result<()> {
        let now = now_millis();
        self.write(|transaction| {
            transaction
                .execute(
                    "UPDATE pending_op
                     SET next_retry_at = CASE
                         WHEN kind = 'send'
                          AND json_valid(payload)
                          AND json_extract(payload, '$.scheduled_at') IS NOT NULL
                          AND CAST(json_extract(payload, '$.scheduled_at') AS INTEGER) > ?2
                         THEN CAST(json_extract(payload, '$.scheduled_at') AS INTEGER)
                         ELSE 0
                     END
                     WHERE account_id = ?1 AND failed = 0 AND edit_paused = 0",
                    params![account_id, now],
                )
                .storage()?;
            Ok(())
        })
    }

    pub fn reschedule_outbox_operation(
        &self,
        id: i64,
        scheduled_at: i64,
    ) -> Result<Option<String>> {
        self.write(|transaction| {
            transaction
                .query_row(
                    "UPDATE pending_op
                     SET next_retry_at = ?2,
                         payload = json_set(payload, '$.scheduled_at', ?2)
                     WHERE id = ?1 AND kind = 'send' AND in_flight = 0 AND failed = 0 AND edit_paused = 0 AND json_valid(payload)
                     RETURNING account_id",
                    params![id, scheduled_at],
                    |row| row.get(0),
                )
                .optional()
                .storage()
        })
    }

    pub fn next_scheduled_send_at(&self) -> Result<Option<i64>> {
        let connection = self.read();
        connection
            .query_row(
                "SELECT MIN(next_retry_at)
                 FROM pending_op
                 WHERE kind = 'send'
                   AND failed = 0
                   AND in_flight = 0
                   AND edit_paused = 0
                   AND json_valid(payload)
                   AND json_extract(payload, '$.scheduled_at') IS NOT NULL",
                [],
                |row| row.get(0),
            )
            .optional()
            .storage()
            .map(Option::flatten)
    }

    pub fn list_outbox_operations(&self, account_id: Option<&str>) -> Result<Vec<OutboxOperation>> {
        let connection = self.read();
        let mut statement = connection
            .prepare_cached(&format!(
                "SELECT {OUTBOX_OPERATION_COLUMNS}
                 FROM pending_op
                 WHERE kind = 'send' AND (?1 IS NULL OR account_id = ?1)
                 ORDER BY failed DESC, created_at DESC, id DESC"
            ))
            .storage()?;
        statement
            .query_map([account_id], outbox_operation_from_row)
            .storage()?
            .collect::<rusqlite::Result<_>>()
            .storage()
    }

    pub fn outbox_operation(&self, id: i64) -> Result<Option<OutboxOperation>> {
        let connection = self.read();
        connection
            .query_row(
                &format!(
                    "SELECT {OUTBOX_OPERATION_COLUMNS}
                     FROM pending_op
                     WHERE id = ?1 AND kind = 'send'"
                ),
                [id],
                outbox_operation_from_row,
            )
            .optional()
            .storage()
    }

    pub fn failed_send_count(&self, account_id: Option<&str>) -> Result<u32> {
        let connection = self.read();
        let count: i64 = connection
            .query_row(
                "SELECT COUNT(*) FROM pending_op
                 WHERE kind = 'send' AND failed = 1 AND (?1 IS NULL OR account_id = ?1)",
                [account_id],
                |row| row.get(0),
            )
            .storage()?;
        Ok(count.max(0) as u32)
    }

    pub fn retry_outbox_operation(
        &self,
        id: i64,
        new_payload: Option<&str>,
    ) -> Result<Option<String>> {
        self.write(|transaction| {
            let result = match new_payload {
                Some(payload) => transaction
                    .query_row(
                        "UPDATE pending_op
                         SET failed = 0, attempts = 0, next_retry_at = 0, last_error = NULL, payload = ?2
                         WHERE id = ?1 AND kind = 'send' AND in_flight = 0 AND edit_paused = 0
                         RETURNING account_id",
                        params![id, payload],
                        |row| row.get(0),
                    )
                    .optional()
                    .storage()?,
                None => transaction
                    .query_row(
                        "UPDATE pending_op
                         SET failed = 0,
                             attempts = 0,
                             next_retry_at = 0,
                             last_error = NULL,
                             payload = CASE
                               WHEN json_valid(payload) AND json_extract(payload, '$.state') = 'sending'
                               THEN json_set(payload, '$.state', 'queued')
                               ELSE payload
                             END
                         WHERE id = ?1 AND kind = 'send' AND in_flight = 0 AND edit_paused = 0
                         RETURNING account_id",
                        [id],
                        |row| row.get(0),
                    )
                    .optional()
                    .storage()?,
            };
            Ok(result)
        })
    }

    pub fn retry_outbox_operations(&self, ids: &[i64]) -> Result<Vec<String>> {
        if ids.is_empty() {
            return Ok(Vec::new());
        }
        self.write(|transaction| {
            let mut affected_accounts = Vec::new();
            for chunk in ids.chunks(OUTBOX_RETRY_CHUNK_SIZE) {
                let id_list = placeholders(chunk.len());
                let sql = format!(
                    "UPDATE pending_op
                     SET failed = 0,
                         attempts = 0,
                         next_retry_at = 0,
                         last_error = NULL,
                         payload = CASE
                           WHEN json_valid(payload) AND json_extract(payload, '$.state') = 'sending'
                           THEN json_set(payload, '$.state', 'queued')
                           ELSE payload
                         END
                     WHERE id IN ({id_list}) AND kind = 'send' AND in_flight = 0 AND edit_paused = 0
                     RETURNING account_id"
                );
                let mut stmt = transaction.prepare(&sql).storage()?;
                let rows = stmt
                    .query_map(params_from_iter(chunk), |row| row.get::<_, String>(0))
                    .storage()?;
                for row in rows {
                    affected_accounts.push(row.storage()?);
                }
            }
            Ok(affected_accounts)
        })
    }

    pub fn delete_outbox_operation(&self, id: i64) -> Result<Option<OutboxOperation>> {
        self.write(|transaction| delete_outbox_operation_tx(transaction, id))
    }

    pub fn take_outbox_operation_with_blob(
        &self,
        id: i64,
    ) -> Result<Option<(OutboxOperation, Option<Vec<u8>>)>> {
        self.write(|transaction| {
            let raw: Option<Vec<u8>> = transaction
                .query_row(
                    "SELECT raw FROM pending_op_blob WHERE op_id = ?1",
                    [id],
                    |row| row.get(0),
                )
                .optional()
                .storage()?;
            let deleted = delete_outbox_operation_tx(transaction, id)?;
            Ok(deleted.map(|op| (op, raw)))
        })
    }

    pub fn pause_outbox_operation_with_blob(
        &self,
        id: i64,
    ) -> Result<Option<(OutboxOperation, Option<Vec<u8>>)>> {
        self.write(|transaction| {
            let paused = transaction
                .query_row(
                    &format!(
                        "UPDATE pending_op
                         SET edit_paused = 1
                         WHERE id = ?1 AND kind = 'send' AND in_flight = 0 AND edit_paused = 0
                         RETURNING {OUTBOX_OPERATION_COLUMNS}"
                    ),
                    [id],
                    outbox_operation_from_row,
                )
                .optional()
                .storage()?;
            let Some(op) = paused else {
                return Ok(None);
            };
            let raw: Option<Vec<u8>> = transaction
                .query_row(
                    "SELECT raw FROM pending_op_blob WHERE op_id = ?1",
                    [id],
                    |row| row.get(0),
                )
                .optional()
                .storage()?;
            Ok(Some((op, raw)))
        })
    }

    pub fn release_outbox_edit_operation(
        &self,
        id: i64,
        now: i64,
    ) -> Result<Option<ReleaseOutboxEditOutcome>> {
        self.write(|transaction| {
            let row: Option<(String, bool, Option<i64>)> = transaction
                .query_row(
                    "SELECT account_id,
                            failed,
                            CASE
                              WHEN json_valid(payload) AND json_extract(payload, '$.scheduled_at') IS NOT NULL
                              THEN CAST(json_extract(payload, '$.scheduled_at') AS INTEGER)
                              ELSE NULL
                            END
                     FROM pending_op
                     WHERE id = ?1 AND kind = 'send' AND edit_paused = 1",
                    [id],
                    |row| Ok((row.get(0)?, row.get::<_, i64>(1)? != 0, row.get(2)?)),
                )
                .optional()
                .storage()?;
            let Some((account_id, failed, scheduled_at)) = row else {
                return Ok(None);
            };
            let overdue_scheduled = !failed && scheduled_at.is_some_and(|ts| ts <= now);
            if overdue_scheduled {
                transaction
                    .execute(
                        "UPDATE pending_op
                         SET edit_paused = 0, failed = 1, last_error = ?2
                         WHERE id = ?1",
                        params![id, OVERDUE_SCHEDULED_EDIT_ERROR],
                    )
                    .storage()?;
            } else {
                transaction
                    .execute(
                        "UPDATE pending_op SET edit_paused = 0 WHERE id = ?1",
                        [id],
                    )
                    .storage()?;
            }
            let should_drain =
                !failed && !overdue_scheduled && scheduled_at.is_none_or(|ts| ts <= now);
            Ok(Some(ReleaseOutboxEditOutcome {
                account_id,
                overdue_scheduled,
                should_drain,
            }))
        })
    }

    pub fn recover_stale_edit_paused_operations(&self, now: i64) -> Result<Vec<OutboxOperation>> {
        self.write(|transaction| {
            let mut statement = transaction
                .prepare(&format!(
                    "UPDATE pending_op
                     SET edit_paused = 0, failed = 1, last_error = ?1
                     WHERE edit_paused = 1
                       AND kind = 'send'
                       AND failed = 0
                       AND json_valid(payload)
                       AND json_extract(payload, '$.scheduled_at') IS NOT NULL
                       AND CAST(json_extract(payload, '$.scheduled_at') AS INTEGER) <= ?2
                     RETURNING {OUTBOX_OPERATION_COLUMNS}"
                ))
                .storage()?;
            let overdue_sends: Vec<OutboxOperation> = statement
                .query_map(
                    params![OVERDUE_SCHEDULED_EDIT_ERROR, now],
                    outbox_operation_from_row,
                )
                .storage()?
                .collect::<rusqlite::Result<_>>()
                .storage()?;
            drop(statement);
            transaction
                .execute(
                    "UPDATE pending_op SET edit_paused = 0 WHERE edit_paused = 1",
                    [],
                )
                .storage()?;
            Ok(overdue_sends)
        })
    }

    pub fn reset_in_flight_operations(
        &self,
        account_id: Option<&str>,
    ) -> Result<Vec<OutboxOperation>> {
        self.write(|transaction| {
            let mut statement = transaction
                .prepare(&format!(
                    "UPDATE pending_op
                     SET in_flight = 0, failed = 1, last_error = 'send interrupted while in progress'
                     WHERE in_flight = 1
                       AND kind = 'send'
                       AND json_extract(payload, '$.state') = 'sending'
                       AND (?1 IS NULL OR account_id = ?1)
                     RETURNING {OUTBOX_OPERATION_COLUMNS}"
                ))
                .storage()?;
            let failed_sends: Vec<OutboxOperation> = statement
                .query_map([account_id], outbox_operation_from_row)
                .storage()?
                .collect::<rusqlite::Result<_>>()
                .storage()?;
            drop(statement);
            transaction
                .execute(
                    "UPDATE pending_op SET in_flight = 0 WHERE in_flight = 1 AND (?1 IS NULL OR account_id = ?1)",
                    [account_id],
                )
                .storage()?;
            Ok(failed_sends)
        })
    }
}

impl WriteTx<'_> {
    pub fn waiting_operations(
        &self,
        account_id: &str,
        kind: &str,
    ) -> Result<Vec<PendingOperation>> {
        query_operations_conn(
            self.transaction,
            "SELECT id, account_id, kind, payload, attempts FROM pending_op
             WHERE account_id = ?1 AND kind = ?2 AND in_flight = 0 AND failed = 0 AND edit_paused = 0 ORDER BY id",
            params![account_id, kind],
        )
    }

    pub fn enqueue_operation(
        &mut self,
        account_id: &str,
        kind: &str,
        payload: &str,
        rewrites: &[OperationRewrite],
        not_before: i64,
    ) -> Result<i64> {
        enqueue_operation_tx(
            self.transaction,
            account_id,
            kind,
            payload,
            rewrites,
            not_before,
        )
    }

    pub fn rewrite_operations(&mut self, rewrites: &[OperationRewrite]) -> Result<()> {
        rewrite_operations_tx(self.transaction, rewrites)
    }
}

fn query_operations_conn(
    connection: &Connection,
    sql: &str,
    parameters: impl rusqlite::Params,
) -> Result<Vec<PendingOperation>> {
    let mut statement = connection.prepare_cached(sql).storage()?;
    statement
        .query_map(parameters, |row| {
            Ok(PendingOperation {
                id: row.get(0)?,
                account_id: row.get(1)?,
                kind: row.get(2)?,
                payload: row.get(3)?,
                attempts: row.get(4)?,
            })
        })
        .storage()?
        .collect::<rusqlite::Result<_>>()
        .storage()
}

fn rewrite_operations_tx(transaction: &Transaction, rewrites: &[OperationRewrite]) -> Result<()> {
    for rewrite in rewrites {
        match rewrite {
            OperationRewrite::Replace { id, payload } => transaction.execute(
                "UPDATE pending_op SET payload = ?2 WHERE id = ?1 AND in_flight = 0",
                params![id, payload],
            ),
            OperationRewrite::Remove { id } => transaction.execute(
                "DELETE FROM pending_op WHERE id = ?1 AND in_flight = 0",
                [id],
            ),
        }
        .storage()?;
    }
    Ok(())
}

fn outbox_operation_from_row(row: &Row) -> rusqlite::Result<OutboxOperation> {
    Ok(OutboxOperation {
        id: row.get(0)?,
        account_id: row.get(1)?,
        payload: row.get(2)?,
        attempts: row.get(3)?,
        in_flight: row.get::<_, i64>(4)? != 0,
        failed: row.get::<_, i64>(5)? != 0,
        edit_paused: row.get::<_, i64>(6)? != 0,
        last_error: row.get(7)?,
        created_at: row.get(8)?,
    })
}

fn delete_outbox_operation_tx(
    transaction: &Transaction,
    id: i64,
) -> Result<Option<OutboxOperation>> {
    transaction
        .query_row(
            &format!(
                "DELETE FROM pending_op
                 WHERE id = ?1 AND kind = 'send' AND in_flight = 0 AND edit_paused = 0
                 RETURNING {OUTBOX_OPERATION_COLUMNS}"
            ),
            [id],
            outbox_operation_from_row,
        )
        .optional()
        .storage()
}

fn enqueue_operation_tx(
    transaction: &Transaction,
    account_id: &str,
    kind: &str,
    payload: &str,
    rewrites: &[OperationRewrite],
    not_before: i64,
) -> Result<i64> {
    rewrite_operations_tx(transaction, rewrites)?;
    transaction
        .query_row(
            "INSERT INTO pending_op (account_id, kind, payload, created_at, next_retry_at) VALUES (?1, ?2, ?3, ?4, ?5) RETURNING id",
            params![account_id, kind, payload, now_millis(), not_before],
            |row| row.get(0),
        )
        .storage()
}

#[cfg(test)]
#[path = "../../../tests/mail_store/operations.rs"]
mod tests;
