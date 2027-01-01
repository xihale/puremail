-- Denormalize sender_sort_key onto mailbox_thread and email_mailbox and add indexes
-- for SenderAsc and two-phase UnreadFirst / StarredFirst inbox sort queries.
ALTER TABLE mailbox_thread ADD COLUMN sender_sort_key TEXT NOT NULL DEFAULT '';
ALTER TABLE email_mailbox ADD COLUMN sender_sort_key TEXT NOT NULL DEFAULT '';

UPDATE email_mailbox
SET sender_sort_key = COALESCE(
  (SELECT lower(COALESCE(
      NULLIF(trim(json_extract(e.from_json, '$[0].name')), ''),
      NULLIF(trim(json_extract(e.from_json, '$[0].email')), ''),
      ''
    ))
   FROM email e
   WHERE e.id = email_mailbox.email_id),
  ''
);

UPDATE mailbox_thread
SET sender_sort_key = COALESCE(
  (SELECT lower(COALESCE(
      NULLIF(trim(json_extract(e.from_json, '$[0].name')), ''),
      NULLIF(trim(json_extract(e.from_json, '$[0].email')), ''),
      ''
    ))
   FROM email e
   WHERE e.id = mailbox_thread.latest_email_id),
  ''
);

-- Keep last_received_at ascending so reverse scans match ORDER BY last_received_at DESC, rowid DESC.
CREATE INDEX IF NOT EXISTS mailbox_thread_unified_flagged
  ON mailbox_thread (unified, last_received_at)
  WHERE is_flagged = 1;

CREATE INDEX IF NOT EXISTS mailbox_thread_mailbox_flagged
  ON mailbox_thread (mailbox_id, last_received_at)
  WHERE is_flagged = 1;

-- Reverse scans on (sender_sort_key DESC, last_received_at ASC) yield
-- ORDER BY sender_sort_key ASC, last_received_at DESC, rowid DESC without a temp B-tree.
CREATE INDEX IF NOT EXISTS mailbox_thread_unified_sender
  ON mailbox_thread (unified, sender_sort_key DESC, last_received_at ASC);

CREATE INDEX IF NOT EXISTS mailbox_thread_mailbox_sender
  ON mailbox_thread (mailbox_id, sender_sort_key DESC, last_received_at ASC);

-- Unthreaded partial and composite indexes matching ORDER BY effective_ts DESC, email_id DESC
-- and ORDER BY sender_sort_key ASC, effective_ts DESC, email_id DESC.
CREATE INDEX IF NOT EXISTS email_mailbox_unified_unread_idx
  ON email_mailbox (effective_ts DESC, email_id DESC)
  WHERE unified = 1 AND is_snoozed = 0 AND is_muted = 0 AND is_seen = 0;

CREATE INDEX IF NOT EXISTS email_mailbox_mailbox_unread_idx
  ON email_mailbox (mailbox_id, effective_ts DESC, email_id DESC)
  WHERE is_muted = 0 AND is_seen = 0;

CREATE INDEX IF NOT EXISTS email_mailbox_unified_flagged_idx
  ON email_mailbox (effective_ts DESC, email_id DESC)
  WHERE unified = 1 AND is_snoozed = 0 AND is_muted = 0 AND is_flagged = 1;

CREATE INDEX IF NOT EXISTS email_mailbox_mailbox_flagged_idx
  ON email_mailbox (mailbox_id, effective_ts DESC, email_id DESC)
  WHERE is_muted = 0 AND is_flagged = 1;

CREATE INDEX IF NOT EXISTS email_mailbox_unified_sender_idx
  ON email_mailbox (sender_sort_key ASC, effective_ts DESC, email_id DESC)
  WHERE unified = 1 AND is_snoozed = 0 AND is_muted = 0;

CREATE INDEX IF NOT EXISTS email_mailbox_mailbox_sender_idx
  ON email_mailbox (mailbox_id, sender_sort_key ASC, effective_ts DESC, email_id DESC)
  WHERE is_muted = 0;
