CREATE TABLE email_body_meta (
  email_id           INTEGER PRIMARY KEY REFERENCES email(id) ON DELETE CASCADE,
  attachments_json   TEXT NOT NULL,
  has_remote_content INTEGER NOT NULL,
  unsubscribe_json   TEXT,
  calendar           TEXT,
  bcc_json           TEXT,
  last_accessed_at   INTEGER NOT NULL DEFAULT 0,
  byte_size          INTEGER NOT NULL DEFAULT 0
);

INSERT INTO email_body_meta (
  email_id,
  attachments_json,
  has_remote_content,
  unsubscribe_json,
  calendar,
  bcc_json,
  last_accessed_at,
  byte_size
)
SELECT
  email_id,
  attachments_json,
  has_remote_content,
  unsubscribe_json,
  calendar,
  bcc_json,
  last_accessed_at,
  byte_size
FROM email_body;

CREATE INDEX email_body_meta_lru ON email_body_meta(last_accessed_at, byte_size);

CREATE TABLE email_body_new (
  email_id INTEGER PRIMARY KEY REFERENCES email(id) ON DELETE CASCADE,
  html     TEXT,
  text     TEXT NOT NULL
);

INSERT INTO email_body_new (email_id, html, text)
SELECT email_id, html, text
FROM email_body;

DROP TABLE email_body;
ALTER TABLE email_body_new RENAME TO email_body;
