-- Persist vendor-agnostic bypass signals (see BypassSignals::bits) on emails and threads.
-- Bit 0: otp_code (1)
-- Bit 1: security_alert (2)
-- Bit 2: has_calendar (4)
-- Bit 3: human_correspondent (8)
-- Bit 4: user_replied_or_starred (16)
ALTER TABLE email ADD COLUMN bypass_signals INTEGER NOT NULL DEFAULT 0;
ALTER TABLE mailbox_thread ADD COLUMN bypass_signals INTEGER NOT NULL DEFAULT 0;

UPDATE email
SET bypass_signals = bypass_signals | 4
WHERE id IN (SELECT email_id FROM email_body WHERE calendar IS NOT NULL);

UPDATE mailbox_thread
SET bypass_signals = COALESCE((
    SELECT
        (CASE WHEN SUM((e.bypass_signals & 1) != 0) > 0 THEN 1 ELSE 0 END)
      | (CASE WHEN SUM((e.bypass_signals & 2) != 0) > 0 THEN 2 ELSE 0 END)
      | (CASE WHEN SUM((e.bypass_signals & 4) != 0) > 0 THEN 4 ELSE 0 END)
      | (CASE WHEN SUM((e.bypass_signals & 8) != 0) > 0 THEN 8 ELSE 0 END)
      | (CASE WHEN SUM(em.is_flagged) > 0 OR SUM(em.is_answered) > 0 THEN 16 ELSE 0 END)
    FROM email e
    JOIN email_mailbox em ON em.email_id = e.id
    WHERE e.thread_id = mailbox_thread.thread_id
      AND em.mailbox_id = mailbox_thread.mailbox_id
), 0);
