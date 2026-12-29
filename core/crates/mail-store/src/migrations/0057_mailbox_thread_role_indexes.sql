-- Denormalize mailbox.role onto mailbox_thread with partial indexes for UnifiedSent and UnifiedDrafts.
ALTER TABLE mailbox_thread ADD COLUMN mailbox_role TEXT;

UPDATE mailbox_thread
SET mailbox_role = (
  SELECT m.role
  FROM mailbox m
  WHERE m.id = mailbox_thread.mailbox_id
);

CREATE TRIGGER IF NOT EXISTS mailbox_after_update_role
AFTER UPDATE OF role ON mailbox
WHEN old.role IS NOT new.role
BEGIN
  UPDATE mailbox_thread
  SET mailbox_role = new.role
  WHERE mailbox_id = new.id;
END;

-- Keep last_received_at ascending so reverse scans match ORDER BY last_received_at DESC, rowid DESC.
CREATE INDEX IF NOT EXISTS mailbox_thread_sent_by_date
  ON mailbox_thread (last_received_at)
  WHERE mailbox_role = 'sent';

CREATE INDEX IF NOT EXISTS mailbox_thread_sent_by_thread
  ON mailbox_thread (thread_id, last_received_at)
  WHERE mailbox_role = 'sent';

CREATE INDEX IF NOT EXISTS mailbox_thread_drafts_by_date
  ON mailbox_thread (last_received_at)
  WHERE mailbox_role = 'drafts';

CREATE INDEX IF NOT EXISTS mailbox_thread_drafts_by_thread
  ON mailbox_thread (thread_id, last_received_at)
  WHERE mailbox_role = 'drafts';
