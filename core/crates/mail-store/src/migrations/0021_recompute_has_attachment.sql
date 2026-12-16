ALTER TABLE email ADD COLUMN attachment_verified INTEGER NOT NULL DEFAULT 0;

UPDATE email
SET has_attachment = CASE
    WHEN EXISTS (
        SELECT 1
        FROM email_body eb, json_each(eb.attachments_json) j
        WHERE eb.email_id = email.id
          AND lower(COALESCE(json_extract(j.value, '$.mime_type'), '')) NOT IN (
              'application/pgp-signature',
              'application/pkcs7-signature',
              'application/x-pkcs7-signature',
              'application/pgp-encrypted'
          )
    ) THEN 1
    ELSE 0
END,
    attachment_verified = 1
WHERE id IN (SELECT email_id FROM email_body);

UPDATE email
SET attachment_verified = 1
WHERE id NOT IN (SELECT email_id FROM email_body)
  AND has_attachment = 0;

UPDATE email
SET has_attachment = 0
WHERE id NOT IN (SELECT email_id FROM email_body)
  AND has_attachment = 1;

UPDATE mailbox_thread
SET has_attachment = COALESCE((
    SELECT MAX(e.has_attachment)
    FROM email e
    JOIN email_mailbox em ON em.email_id = e.id
    WHERE e.thread_id = mailbox_thread.thread_id
      AND em.mailbox_id = mailbox_thread.mailbox_id
), 0);
