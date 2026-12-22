-- Category-free partial indexes for unread thread queries (unified inbox & per-mailbox).
CREATE INDEX IF NOT EXISTS mailbox_thread_unified_unread_all
  ON mailbox_thread(unified, last_received_at)
  WHERE unread_count > 0;

CREATE INDEX IF NOT EXISTS mailbox_thread_mailbox_unread_all
  ON mailbox_thread(mailbox_id, last_received_at)
  WHERE unread_count > 0;
