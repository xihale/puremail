-- Targeted partial and covering indexes for sync, notification, and correspondent queries.

-- Makes unverified_attachment_uids() O(1) in steady state instead of scanning the entire mailbox.
CREATE INDEX IF NOT EXISTS email_unverified_attachment
  ON email(id)
  WHERE attachment_verified = 0;

-- Makes uids_with_unknown_signals() O(1) in steady state instead of scanning the entire inbox.
CREATE INDEX IF NOT EXISTS email_unknown_signals
  ON email(id)
  WHERE signals IS NULL;

-- Accelerates new_mail / has_new_mail queries filtered by account and unseen status.
CREATE INDEX IF NOT EXISTS email_unseen_by_account
  ON email(account_id, id)
  WHERE is_seen = 0;

-- Covering index in exact rank order for suggest_addresses(), avoiding full-table sorts.
CREATE INDEX IF NOT EXISTS correspondent_by_rank
  ON correspondent((sent * 3 + received) DESC, last_seen_at DESC, email, name);
