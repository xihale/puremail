-- Persistent per-thread mute state, denormalized mailbox_thread flag, and account aliases.
ALTER TABLE thread ADD COLUMN is_muted INTEGER NOT NULL DEFAULT 0;
ALTER TABLE thread ADD COLUMN muted_at INTEGER;

ALTER TABLE mailbox_thread ADD COLUMN is_muted INTEGER NOT NULL DEFAULT 0;

ALTER TABLE account ADD COLUMN aliases_json TEXT NOT NULL DEFAULT '[]';

CREATE INDEX IF NOT EXISTS mailbox_thread_muted_by_date
  ON mailbox_thread (last_received_at DESC)
  WHERE is_muted = 1;

CREATE INDEX IF NOT EXISTS mailbox_thread_muted_by_thread
  ON mailbox_thread (thread_id, unified DESC, last_received_at DESC)
  WHERE is_muted = 1;
