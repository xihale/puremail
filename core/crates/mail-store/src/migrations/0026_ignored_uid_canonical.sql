ALTER TABLE ignored_uid ADD COLUMN canonical_email_id INTEGER REFERENCES email(id) ON DELETE CASCADE;
CREATE INDEX ignored_uid_canonical ON ignored_uid(mailbox_id, canonical_email_id) WHERE canonical_email_id IS NOT NULL;
