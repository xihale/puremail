ALTER TABLE reminder ADD COLUMN kind TEXT NOT NULL DEFAULT 'snooze';
ALTER TABLE reminder ADD COLUMN cancel_on_reply INTEGER NOT NULL DEFAULT 0;

ALTER TABLE mailbox_thread ADD COLUMN reminder_kind TEXT;

CREATE TABLE pending_follow_up (
  account_id TEXT NOT NULL REFERENCES account(id) ON DELETE CASCADE,
  message_id TEXT NOT NULL,
  remind_at  INTEGER NOT NULL,
  created_at INTEGER NOT NULL,
  PRIMARY KEY (account_id, message_id)
);
