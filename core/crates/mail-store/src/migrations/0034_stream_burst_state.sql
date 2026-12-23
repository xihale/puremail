-- Persist recent burst subject lines and active burst email IDs for coalesced stream cards.

ALTER TABLE stream_notification_state
  ADD COLUMN recent_subjects_json TEXT NOT NULL DEFAULT '[]';

ALTER TABLE stream_notification_state
  ADD COLUMN burst_email_ids_json TEXT NOT NULL DEFAULT '[]';
