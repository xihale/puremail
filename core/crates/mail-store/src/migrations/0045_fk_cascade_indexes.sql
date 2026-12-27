-- Leading foreign-key child indexes to eliminate full table/index scans during
-- ON DELETE CASCADE on email, thread, and mailbox deletions, and to accelerate
-- notification_queue acknowledgments by email_id.

CREATE INDEX IF NOT EXISTS ignored_uid_canonical_email
  ON ignored_uid(canonical_email_id)
  WHERE canonical_email_id IS NOT NULL;

CREATE INDEX IF NOT EXISTS digest_queue_email
  ON digest_queue(email_id);

CREATE INDEX IF NOT EXISTS digest_queue_thread
  ON digest_queue(thread_id);

CREATE INDEX IF NOT EXISTS digest_queue_mailbox
  ON digest_queue(mailbox_id);

CREATE INDEX IF NOT EXISTS notification_queue_email
  ON notification_queue(email_id);

CREATE INDEX IF NOT EXISTS notification_queue_mailbox
  ON notification_queue(mailbox_id);
