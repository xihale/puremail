-- Durable notification queue, per-stream burst coalescing state, and scheduled digest queue.
ALTER TABLE email ADD COLUMN list_id TEXT;

CREATE TABLE stream_notification_state (
  account_id              TEXT NOT NULL REFERENCES account(id) ON DELETE CASCADE,
  stream_key              TEXT NOT NULL,
  delivery_mode           TEXT NOT NULL DEFAULT 'BURST_COALESCED',
  window_started_at       INTEGER NOT NULL DEFAULT 0,
  last_alerted_at         INTEGER NOT NULL DEFAULT 0,
  burst_count             INTEGER NOT NULL DEFAULT 0,
  summary_notification_id INTEGER NOT NULL DEFAULT 0,
  PRIMARY KEY (account_id, stream_key)
);

CREATE TABLE digest_queue (
  account_id    TEXT NOT NULL REFERENCES account(id) ON DELETE CASCADE,
  email_id      INTEGER NOT NULL REFERENCES email(id) ON DELETE CASCADE,
  stream_key    TEXT NOT NULL,
  thread_id     INTEGER NOT NULL REFERENCES thread(id) ON DELETE CASCADE,
  mailbox_id    INTEGER NOT NULL REFERENCES mailbox(id) ON DELETE CASCADE,
  category      INTEGER NOT NULL DEFAULT 0,
  enqueued_at   INTEGER NOT NULL,
  scheduled_for INTEGER NOT NULL,
  delivered_at  INTEGER,
  PRIMARY KEY (account_id, email_id)
);

CREATE INDEX digest_queue_due ON digest_queue(delivered_at, scheduled_for);

CREATE TABLE notification_queue (
  account_id  TEXT NOT NULL REFERENCES account(id) ON DELETE CASCADE,
  email_id    INTEGER NOT NULL REFERENCES email(id) ON DELETE CASCADE,
  mailbox_id  INTEGER NOT NULL REFERENCES mailbox(id) ON DELETE CASCADE,
  category    INTEGER NOT NULL DEFAULT 0,
  enqueued_at INTEGER NOT NULL,
  PRIMARY KEY (account_id, email_id)
);

CREATE INDEX notification_queue_by_account ON notification_queue(account_id, enqueued_at, email_id);
