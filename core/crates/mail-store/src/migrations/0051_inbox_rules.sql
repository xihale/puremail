CREATE TABLE IF NOT EXISTS inbox_rule (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    name TEXT NOT NULL,
    account_id TEXT REFERENCES account(id) ON DELETE CASCADE,
    priority INTEGER NOT NULL DEFAULT 0,
    enabled INTEGER NOT NULL DEFAULT 1,
    match_mode TEXT NOT NULL CHECK (match_mode IN ('all', 'any')),
    stop_processing INTEGER NOT NULL DEFAULT 0,
    conditions_json TEXT NOT NULL,
    actions_json TEXT NOT NULL,
    created_at INTEGER NOT NULL,
    updated_at INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS inbox_rule_priority_idx
    ON inbox_rule(priority ASC, id ASC);

CREATE INDEX IF NOT EXISTS inbox_rule_account_idx
    ON inbox_rule(account_id);
