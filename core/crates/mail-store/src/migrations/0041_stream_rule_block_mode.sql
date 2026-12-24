-- Allow 'Block' delivery_mode in stream_rule for persistent blocked-sender rules.
CREATE TABLE stream_rule_new (
  id            INTEGER PRIMARY KEY,
  account_id    TEXT REFERENCES account(id) ON DELETE CASCADE,
  scope_kind    TEXT NOT NULL CHECK (scope_kind IN ('stream', 'sender', 'domain', 'category')),
  scope_value   TEXT NOT NULL,
  delivery_mode TEXT NOT NULL CHECK (delivery_mode IN ('Instant', 'BurstCoalesced', 'ScheduledDigest', 'SilentInInbox', 'Block')),
  updated_at    INTEGER NOT NULL
);

INSERT INTO stream_rule_new (id, account_id, scope_kind, scope_value, delivery_mode, updated_at)
SELECT id, account_id, scope_kind, scope_value, delivery_mode, updated_at
FROM stream_rule;

DROP TABLE stream_rule;
ALTER TABLE stream_rule_new RENAME TO stream_rule;

CREATE UNIQUE INDEX stream_rule_unique_scope
  ON stream_rule(COALESCE(account_id, ''), scope_kind, scope_value);

CREATE INDEX stream_rule_by_account
  ON stream_rule(account_id, updated_at DESC);
