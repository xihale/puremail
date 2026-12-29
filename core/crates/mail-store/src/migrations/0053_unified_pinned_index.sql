DROP INDEX IF EXISTS mailbox_thread_unified_pinned_idx;

CREATE INDEX IF NOT EXISTS mailbox_thread_unified_pinned_idx
  ON mailbox_thread (unified, is_pinned, pinned_at DESC)
  WHERE unified = 1 AND is_pinned = 1 AND remind_at IS NULL;
