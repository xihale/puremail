ALTER TABLE mailbox ADD COLUMN remote_unfetched_unread INTEGER NOT NULL DEFAULT 0;

CREATE TABLE ignored_uid (
  mailbox_id INTEGER NOT NULL REFERENCES mailbox(id) ON DELETE CASCADE,
  uid        INTEGER NOT NULL,
  reason     TEXT NOT NULL,
  PRIMARY KEY (mailbox_id, uid)
) WITHOUT ROWID;
