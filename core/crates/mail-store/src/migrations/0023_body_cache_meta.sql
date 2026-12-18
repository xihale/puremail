ALTER TABLE email_body ADD COLUMN last_accessed_at INTEGER NOT NULL DEFAULT 0;
ALTER TABLE email_body ADD COLUMN byte_size INTEGER NOT NULL DEFAULT 0;

UPDATE email_body
SET byte_size = length(COALESCE(html, ''))
              + length(text)
              + length(attachments_json)
              + length(COALESCE(unsubscribe_json, ''))
              + length(COALESCE(calendar, ''))
              + length(COALESCE(bcc_json, '')),
    last_accessed_at = COALESCE(
        (SELECT received_at FROM email WHERE email.id = email_body.email_id),
        0
    );

CREATE INDEX IF NOT EXISTS email_body_lru ON email_body(last_accessed_at);
