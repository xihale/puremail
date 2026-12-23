-- Unify persisted delivery cadence overrides into stream_rule using canonical StreamKey values,
-- and restrict stream_notification_state strictly to runtime burst window state.

-- 1. Migrate non-default delivery_mode overrides from stream_notification_state into stream_rule.
WITH normalized_legacy AS (
  SELECT
    account_id,
    CASE
      WHEN lower(trim(stream_key)) LIKE 'list:%' THEN
        lower(trim(stream_key))
      WHEN lower(trim(stream_key)) LIKE 'sender:unknown|%'
        OR lower(trim(stream_key)) = 'sender:unknown' THEN
        NULL
      WHEN lower(trim(stream_key)) LIKE 'sender:%'
        AND instr(lower(trim(stream_key)), '|stem:') > 0 THEN
        substr(lower(trim(stream_key)), 1, instr(lower(trim(stream_key)), '|') - 1)
          || '#'
          || substr(lower(trim(stream_key)), instr(lower(trim(stream_key)), '|stem:') + 6)
      WHEN lower(trim(stream_key)) LIKE 'sender:%'
        AND instr(lower(trim(stream_key)), '|') > 0 THEN
        substr(lower(trim(stream_key)), 1, instr(lower(trim(stream_key)), '|') - 1)
      WHEN lower(trim(stream_key)) LIKE 'stream:%'
        AND instr(substr(lower(trim(stream_key)), 8), ':') > 0 THEN
        'sender:'
          || substr(substr(lower(trim(stream_key)), 8), 1, instr(substr(lower(trim(stream_key)), 8), ':') - 1)
          || '#'
          || substr(substr(lower(trim(stream_key)), 8), instr(substr(lower(trim(stream_key)), 8), ':') + 1)
      WHEN lower(trim(stream_key)) LIKE 'stream:%' THEN
        'sender:' || substr(lower(trim(stream_key)), 8)
      ELSE
        lower(trim(stream_key))
    END AS canonical_key,
    CASE upper(trim(delivery_mode))
      WHEN 'INSTANT' THEN 'Instant'
      WHEN 'SCHEDULED_DIGEST' THEN 'ScheduledDigest'
      WHEN 'SILENT' THEN 'SilentInInbox'
      ELSE NULL
    END AS mapped_mode,
    CASE
      WHEN last_alerted_at > 0 THEN last_alerted_at
      WHEN window_started_at > 0 THEN window_started_at
      ELSE CAST(strftime('%s', 'now') AS INTEGER) * 1000
    END AS migrated_at
  FROM stream_notification_state
)
INSERT OR IGNORE INTO stream_rule (account_id, scope_kind, scope_value, delivery_mode, updated_at)
SELECT account_id, 'stream', canonical_key, mapped_mode, migrated_at
FROM normalized_legacy
WHERE canonical_key IS NOT NULL
  AND canonical_key != ''
  AND canonical_key != 'sender:'
  AND mapped_mode IS NOT NULL;

-- 2. Canonicalize any legacy stream_rule rows saved with the retired `stream:` prefix.
WITH legacy_rules AS (
  SELECT
    id,
    account_id,
    CASE
      WHEN instr(substr(lower(trim(scope_value)), 8), ':') > 0 THEN
        'sender:'
          || substr(substr(lower(trim(scope_value)), 8), 1, instr(substr(lower(trim(scope_value)), 8), ':') - 1)
          || '#'
          || substr(substr(lower(trim(scope_value)), 8), instr(substr(lower(trim(scope_value)), 8), ':') + 1)
      ELSE
        'sender:' || substr(lower(trim(scope_value)), 8)
    END AS canonical_key,
    delivery_mode,
    updated_at
  FROM stream_rule
  WHERE scope_kind = 'stream'
    AND lower(trim(scope_value)) LIKE 'stream:%'
)
INSERT OR IGNORE INTO stream_rule (account_id, scope_kind, scope_value, delivery_mode, updated_at)
SELECT account_id, 'stream', canonical_key, delivery_mode, updated_at
FROM legacy_rules
WHERE canonical_key != 'sender:';

DELETE FROM stream_rule
WHERE scope_kind = 'stream'
  AND lower(trim(scope_value)) LIKE 'stream:%';

-- 3. Rebuild stream_notification_state strictly for runtime burst window state (no delivery_mode).
CREATE TABLE stream_notification_state_new (
  account_id              TEXT NOT NULL REFERENCES account(id) ON DELETE CASCADE,
  stream_key              TEXT NOT NULL,
  window_started_at       INTEGER NOT NULL DEFAULT 0,
  last_alerted_at         INTEGER NOT NULL DEFAULT 0,
  burst_count             INTEGER NOT NULL DEFAULT 0,
  summary_notification_id INTEGER NOT NULL DEFAULT 0,
  recent_subjects_json    TEXT NOT NULL DEFAULT '[]',
  burst_email_ids_json    TEXT NOT NULL DEFAULT '[]',
  PRIMARY KEY (account_id, stream_key)
);

INSERT INTO stream_notification_state_new
  (account_id, stream_key, window_started_at, last_alerted_at, burst_count, summary_notification_id,
   recent_subjects_json, burst_email_ids_json)
SELECT account_id, stream_key, window_started_at, last_alerted_at, burst_count, summary_notification_id,
       recent_subjects_json, burst_email_ids_json
FROM stream_notification_state;

DROP TABLE stream_notification_state;
ALTER TABLE stream_notification_state_new RENAME TO stream_notification_state;
