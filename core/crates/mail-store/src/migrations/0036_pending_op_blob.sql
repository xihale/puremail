CREATE TABLE pending_op_blob (
  op_id INTEGER PRIMARY KEY REFERENCES pending_op(id) ON DELETE CASCADE,
  raw   BLOB NOT NULL
);

INSERT INTO pending_op_blob (op_id, raw)
SELECT id, CAST(json_extract(payload, '$.raw') AS BLOB)
FROM pending_op
WHERE kind IN ('send', 'append_sent', 'append_draft')
  AND json_valid(payload)
  AND json_type(payload, '$.raw') = 'text'
  AND length(json_extract(payload, '$.raw')) > 0;

UPDATE pending_op
SET payload = json_remove(payload, '$.raw')
WHERE id IN (SELECT op_id FROM pending_op_blob);
