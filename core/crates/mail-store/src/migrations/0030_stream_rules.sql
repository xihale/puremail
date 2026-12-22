-- Unified delivery cadence rules across stream, sender, domain, and category scopes.
CREATE TABLE stream_rule (
  id            INTEGER PRIMARY KEY,
  account_id    TEXT REFERENCES account(id) ON DELETE CASCADE,
  scope_kind    TEXT NOT NULL CHECK (scope_kind IN ('stream', 'sender', 'domain', 'category')),
  scope_value   TEXT NOT NULL,
  delivery_mode TEXT NOT NULL CHECK (delivery_mode IN ('Instant', 'BurstCoalesced', 'ScheduledDigest', 'SilentInInbox')),
  updated_at    INTEGER NOT NULL
);

CREATE UNIQUE INDEX stream_rule_unique_scope
  ON stream_rule(COALESCE(account_id, ''), scope_kind, scope_value);

CREATE INDEX stream_rule_by_account
  ON stream_rule(account_id, updated_at DESC);
