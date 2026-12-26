-- Drop duplicate and unused secondary indexes on `email`:
-- - `email_signals_unknown` (0009) duplicates `email_unknown_signals` (0022) on email(id) WHERE signals IS NULL.
-- - `email_by_sender` (0006) is superseded by `email_by_effective_sender` (0034).
-- - `email_unseen_by_account` (0022) on email.is_seen = 0 is unused because NEW_MAIL filters email_mailbox.is_seen = 0.

DROP INDEX IF EXISTS email_signals_unknown;
DROP INDEX IF EXISTS email_by_sender;
DROP INDEX IF EXISTS email_unseen_by_account;
