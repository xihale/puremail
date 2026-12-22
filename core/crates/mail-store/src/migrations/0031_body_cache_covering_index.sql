DROP INDEX IF EXISTS email_body_lru;
CREATE INDEX email_body_lru ON email_body(last_accessed_at, byte_size);
