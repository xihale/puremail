-- Store RFC List-Id / Mailing-List header on email for read-time virtual burst bundle projection.
-- Leaves mailbox_thread strictly 1:1 with RFC thread_id.
ALTER TABLE email ADD COLUMN list_id TEXT;
