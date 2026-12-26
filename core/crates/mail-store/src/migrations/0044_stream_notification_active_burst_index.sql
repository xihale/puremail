-- Partial index for active stream notification bursts (eliminates full table scans on triage).
CREATE INDEX IF NOT EXISTS stream_notification_state_active_burst
  ON stream_notification_state(summary_notification_id, account_id, stream_key)
  WHERE summary_notification_id > 0 AND burst_email_ids_json != '[]';
