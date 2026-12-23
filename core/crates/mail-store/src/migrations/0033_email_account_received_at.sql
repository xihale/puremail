-- Covering index on email(account_id, received_at) for indexed watermark lookups in advance_notified.
CREATE INDEX IF NOT EXISTS email_by_account_received_at
  ON email(account_id, received_at);
