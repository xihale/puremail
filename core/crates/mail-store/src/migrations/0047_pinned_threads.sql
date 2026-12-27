ALTER TABLE email_mailbox ADD COLUMN is_pinned INTEGER NOT NULL DEFAULT 0;

ALTER TABLE mailbox_thread ADD COLUMN is_pinned INTEGER NOT NULL DEFAULT 0;
ALTER TABLE mailbox_thread ADD COLUMN pinned_at INTEGER;

CREATE INDEX IF NOT EXISTS mailbox_thread_unified_pinned_idx
  ON mailbox_thread (pinned_at DESC)
  WHERE unified = 1 AND is_pinned = 1 AND remind_at IS NULL;

CREATE INDEX IF NOT EXISTS mailbox_thread_mailbox_pinned_idx
  ON mailbox_thread (mailbox_id, pinned_at DESC)
  WHERE is_pinned = 1;
