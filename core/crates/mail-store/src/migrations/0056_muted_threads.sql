ALTER TABLE thread ADD COLUMN is_muted INTEGER NOT NULL DEFAULT 0;
ALTER TABLE thread ADD COLUMN muted_at INTEGER;

ALTER TABLE mailbox_thread ADD COLUMN is_muted INTEGER NOT NULL DEFAULT 0;
ALTER TABLE mailbox_thread ADD COLUMN muted_at INTEGER;

CREATE TABLE IF NOT EXISTS account_alias (
  account_id TEXT NOT NULL REFERENCES account(id) ON DELETE CASCADE,
  email      TEXT NOT NULL,
  PRIMARY KEY (account_id, email)
) WITHOUT ROWID;

CREATE INDEX IF NOT EXISTS mailbox_thread_muted_by_date
  ON mailbox_thread (last_received_at DESC)
  WHERE is_muted = 1;

CREATE INDEX IF NOT EXISTS mailbox_thread_muted_by_thread
  ON mailbox_thread (thread_id, unified DESC, last_received_at DESC)
  WHERE is_muted = 1;

CREATE INDEX IF NOT EXISTS mailbox_thread_inbox_muted_unread
  ON mailbox_thread (mailbox_id, unread_count)
  WHERE is_muted = 1 AND remind_at IS NULL;
