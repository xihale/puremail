-- Add FTS5 prefix indexes for 2-5 character prefixes and partial search_key indexes for
-- structured search flags.
DROP TRIGGER IF EXISTS email_after_delete;
DROP TABLE IF EXISTS email_fts;

CREATE VIRTUAL TABLE email_fts USING fts5(
  subject, participants, body,
  content = '', contentless_delete = 1,
  prefix = '2 3 4 5',
  tokenize = 'unicode61 remove_diacritics 2'
);

INSERT INTO email_fts (rowid, subject, participants, body)
SELECT
  e.search_key,
  e.subject,
  (SELECT group_concat(part, ' ') FROM (
     SELECT json_extract(value, '$.name') AS part FROM json_each(e.from_json)
     UNION ALL SELECT json_extract(value, '$.email') FROM json_each(e.from_json)
     UNION ALL SELECT json_extract(value, '$.name') FROM json_each(e.to_json)
     UNION ALL SELECT json_extract(value, '$.email') FROM json_each(e.to_json)
     UNION ALL SELECT json_extract(value, '$.name') FROM json_each(e.cc_json)
     UNION ALL SELECT json_extract(value, '$.email') FROM json_each(e.cc_json)
   ) WHERE part IS NOT NULL),
  COALESCE(substr(b.text, 1, 20000), e.preview)
FROM email e LEFT JOIN email_body b ON b.email_id = e.id
WHERE e.search_key IS NOT NULL;

CREATE TRIGGER email_after_delete AFTER DELETE ON email BEGIN
  DELETE FROM email_fts WHERE rowid = old.search_key;
END;

DELETE FROM store_setting WHERE key = 'search_text';

CREATE INDEX IF NOT EXISTS email_flagged_by_search_key
  ON email(search_key DESC)
  WHERE is_flagged = 1;

CREATE INDEX IF NOT EXISTS email_attachment_by_search_key
  ON email(search_key DESC)
  WHERE has_attachment = 1;

CREATE INDEX IF NOT EXISTS email_unread_by_search_key
  ON email(search_key DESC)
  WHERE is_seen = 0;
