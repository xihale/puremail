ALTER TABLE email ADD COLUMN list_id TEXT;
ALTER TABLE email ADD COLUMN stream_key TEXT;
ALTER TABLE email ADD COLUMN has_calendar INTEGER NOT NULL DEFAULT 0;

CREATE INDEX IF NOT EXISTS email_account_stream_received
    ON email(account_id, stream_key, received_at DESC)
    WHERE stream_key IS NOT NULL;
