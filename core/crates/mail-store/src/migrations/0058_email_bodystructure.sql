CREATE TABLE email_bodystructure (
  email_id   INTEGER PRIMARY KEY REFERENCES email(id) ON DELETE CASCADE,
  parts_json TEXT NOT NULL
);
