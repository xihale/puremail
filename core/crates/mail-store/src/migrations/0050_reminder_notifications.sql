ALTER TABLE reminder ADD COLUMN notified_at INTEGER;

UPDATE reminder SET notified_at = surfaced_at WHERE surfaced_at IS NOT NULL;

CREATE INDEX reminder_unnotified ON reminder(notified_at, surfaced_at, remind_at);
CREATE INDEX pending_follow_up_remind_at ON pending_follow_up(remind_at);
