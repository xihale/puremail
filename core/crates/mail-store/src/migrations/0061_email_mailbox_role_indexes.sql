-- Denormalize mailbox.role onto email_mailbox with partial indexes for unthreaded UnifiedSent and UnifiedDrafts.
ALTER TABLE email_mailbox ADD COLUMN mailbox_role TEXT;

UPDATE email_mailbox
SET mailbox_role = (
  SELECT m.role
  FROM mailbox m
  WHERE m.id = email_mailbox.mailbox_id
);

CREATE TRIGGER IF NOT EXISTS mailbox_after_update_role_email_mailbox
AFTER UPDATE OF role ON mailbox
WHEN old.role IS NOT new.role
BEGIN
  UPDATE email_mailbox
  SET mailbox_role = new.role
  WHERE mailbox_id = new.id;
END;

CREATE INDEX IF NOT EXISTS email_mailbox_sent_by_date_idx
  ON email_mailbox (effective_ts DESC, email_id DESC)
  WHERE mailbox_role = 'sent';

CREATE INDEX IF NOT EXISTS email_mailbox_sent_by_email_idx
  ON email_mailbox (email_id, mailbox_id DESC)
  WHERE mailbox_role = 'sent';

CREATE INDEX IF NOT EXISTS email_mailbox_drafts_by_date_idx
  ON email_mailbox (effective_ts DESC, email_id DESC)
  WHERE mailbox_role = 'drafts';

CREATE INDEX IF NOT EXISTS email_mailbox_drafts_by_email_idx
  ON email_mailbox (email_id, mailbox_id DESC)
  WHERE mailbox_role = 'drafts';
