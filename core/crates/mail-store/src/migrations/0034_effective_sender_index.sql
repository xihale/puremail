CREATE INDEX IF NOT EXISTS email_by_effective_sender
  ON email(lower(COALESCE(NULLIF(trim(original_sender), ''), sender)));
