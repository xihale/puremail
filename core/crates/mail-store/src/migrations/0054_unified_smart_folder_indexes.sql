-- Indexes for unified smart folder scopes (Starred, Sent, Drafts, All Mail).
CREATE INDEX IF NOT EXISTS mailbox_by_role
  ON mailbox (role, id);

CREATE INDEX IF NOT EXISTS mailbox_thread_flagged_by_date
  ON mailbox_thread (last_received_at DESC)
  WHERE is_flagged = 1;

CREATE INDEX IF NOT EXISTS mailbox_thread_flagged_by_thread
  ON mailbox_thread (thread_id, unified DESC, last_received_at DESC)
  WHERE is_flagged = 1;

CREATE INDEX IF NOT EXISTS mailbox_thread_by_last_received_at
  ON mailbox_thread (last_received_at DESC, mailbox_id);
