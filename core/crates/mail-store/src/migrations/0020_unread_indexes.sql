-- Partial indexes for unread thread/category queries (unified inbox & per-mailbox).
CREATE INDEX IF NOT EXISTS mailbox_thread_unified_unread
  ON mailbox_thread(unified, category, last_received_at)
  WHERE unread_count > 0;

CREATE INDEX IF NOT EXISTS mailbox_thread_mailbox_unread
  ON mailbox_thread(mailbox_id, category, last_received_at)
  WHERE unread_count > 0;
