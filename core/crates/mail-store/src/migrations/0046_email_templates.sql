CREATE TABLE IF NOT EXISTS email_template (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    title TEXT NOT NULL,
    subject TEXT,
    body TEXT NOT NULL,
    account_id TEXT REFERENCES account(id) ON DELETE SET NULL,
    usage_count INTEGER NOT NULL DEFAULT 0,
    created_at INTEGER NOT NULL,
    updated_at INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS email_template_usage_updated
    ON email_template(usage_count DESC, updated_at DESC, id DESC);

CREATE INDEX IF NOT EXISTS email_template_account
    ON email_template(account_id);
