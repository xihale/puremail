-- Partial indexes for snoozed mailbox_thread queries (mailbox unread counts & Snoozed view).
CREATE INDEX IF NOT EXISTS mailbox_thread_snoozed_unread
  ON mailbox_thread(mailbox_id, unread_count, remind_at)
  WHERE remind_at IS NOT NULL;

CREATE INDEX IF NOT EXISTS mailbox_thread_snoozed_by_remind_at
  ON mailbox_thread(remind_at)
  WHERE remind_at IS NOT NULL;
