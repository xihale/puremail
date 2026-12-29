-- Denormalize unthreaded sort and scope columns onto email_mailbox with targeted indexes.
ALTER TABLE email_mailbox ADD COLUMN effective_ts INTEGER NOT NULL DEFAULT 0;
ALTER TABLE email_mailbox ADD COLUMN unified INTEGER NOT NULL DEFAULT 0;
ALTER TABLE email_mailbox ADD COLUMN is_muted INTEGER NOT NULL DEFAULT 0;
ALTER TABLE email_mailbox ADD COLUMN is_snoozed INTEGER NOT NULL DEFAULT 0;
ALTER TABLE email_mailbox ADD COLUMN pinned_at INTEGER;

UPDATE email_mailbox
SET
  effective_ts = COALESCE(
    (SELECT max(e.received_at, COALESCE(CASE WHEN r.surfaced_at IS NOT NULL THEN r.remind_at END, 0))
     FROM email e
     LEFT JOIN reminder r ON r.email_id = e.id
     WHERE e.id = email_mailbox.email_id),
    0
  ),
  unified = COALESCE(
    (SELECT m.role = 'inbox' FROM mailbox m WHERE m.id = email_mailbox.mailbox_id),
    0
  ),
  is_muted = COALESCE(
    (SELECT t.is_muted
     FROM email e
     JOIN thread t ON t.id = e.thread_id
     WHERE e.id = email_mailbox.email_id),
    0
  ),
  is_snoozed = COALESCE(
    (SELECT CASE WHEN r.surfaced_at IS NULL THEN 1 ELSE 0 END
     FROM reminder r
     WHERE r.email_id = email_mailbox.email_id),
    0
  ),
  pinned_at = CASE
    WHEN email_mailbox.is_pinned != 0 THEN COALESCE(
      (SELECT mt.pinned_at
       FROM mailbox_thread mt
       JOIN email e ON e.id = email_mailbox.email_id
       WHERE mt.mailbox_id = email_mailbox.mailbox_id
         AND mt.thread_id = e.thread_id),
      (SELECT e.received_at FROM email e WHERE e.id = email_mailbox.email_id)
    )
    ELSE NULL
  END;

CREATE INDEX IF NOT EXISTS email_mailbox_unified_inbox_idx
  ON email_mailbox (effective_ts DESC, email_id DESC)
  WHERE unified = 1 AND is_snoozed = 0 AND is_muted = 0;

CREATE INDEX IF NOT EXISTS email_mailbox_by_date_idx
  ON email_mailbox (mailbox_id, effective_ts DESC, email_id DESC)
  WHERE is_muted = 0;

CREATE INDEX IF NOT EXISTS email_mailbox_by_effective_ts_idx
  ON email_mailbox (effective_ts DESC, email_id DESC);

CREATE INDEX IF NOT EXISTS email_mailbox_flagged_by_date_idx
  ON email_mailbox (effective_ts DESC, email_id DESC)
  WHERE is_flagged = 1;

CREATE INDEX IF NOT EXISTS email_mailbox_muted_by_date_idx
  ON email_mailbox (effective_ts DESC, email_id DESC)
  WHERE is_muted = 1;

CREATE INDEX IF NOT EXISTS email_mailbox_unified_pinned_idx
  ON email_mailbox (pinned_at DESC, email_id DESC)
  WHERE unified = 1 AND is_pinned = 1 AND is_snoozed = 0 AND is_muted = 0;

CREATE INDEX IF NOT EXISTS email_mailbox_mailbox_pinned_idx
  ON email_mailbox (mailbox_id, pinned_at DESC, email_id DESC)
  WHERE unified = 1 AND is_pinned = 1 AND is_muted = 0;

CREATE INDEX IF NOT EXISTS email_mailbox_dedup_idx
  ON email_mailbox (email_id, unified DESC, mailbox_id DESC);
