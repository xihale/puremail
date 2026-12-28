-- Per-account sync window (days; 0 = all mail) and per-mailbox background sync / alert toggles.
ALTER TABLE account ADD COLUMN sync_window_days INTEGER NOT NULL DEFAULT 30;
ALTER TABLE mailbox ADD COLUMN sync_in_background INTEGER NOT NULL DEFAULT 0;
ALTER TABLE mailbox ADD COLUMN notify_new_mail INTEGER NOT NULL DEFAULT 0;

UPDATE mailbox
SET sync_in_background = 1, notify_new_mail = 1
WHERE role = 'inbox';
