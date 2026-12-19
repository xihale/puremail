ALTER TABLE email_mailbox ADD COLUMN is_seen INTEGER NOT NULL DEFAULT 0;
ALTER TABLE email_mailbox ADD COLUMN is_flagged INTEGER NOT NULL DEFAULT 0;
ALTER TABLE email_mailbox ADD COLUMN is_answered INTEGER NOT NULL DEFAULT 0;
ALTER TABLE email_mailbox ADD COLUMN is_draft INTEGER NOT NULL DEFAULT 0;

UPDATE email_mailbox
SET
  is_seen = COALESCE((SELECT e.is_seen FROM email e WHERE e.id = email_mailbox.email_id), 0),
  is_flagged = COALESCE((SELECT e.is_flagged FROM email e WHERE e.id = email_mailbox.email_id), 0),
  is_answered = COALESCE((SELECT e.is_answered FROM email e WHERE e.id = email_mailbox.email_id), 0),
  is_draft = COALESCE((SELECT e.is_draft FROM email e WHERE e.id = email_mailbox.email_id), 0);

CREATE INDEX email_mailbox_unseen ON email_mailbox(mailbox_id, email_id) WHERE is_seen = 0;
