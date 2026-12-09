-- One-time migration for the interim development schema from this execution.
-- Run offline against H2 only after backing up backend/data. New installations do not need it.
ALTER TABLE mailbox_entries DROP CONSTRAINT IF EXISTS UKbaljqnxu5l77s5s5vxt4q8crf;
ALTER TABLE mailbox_entries ADD COLUMN IF NOT EXISTS original_folder VARCHAR(16);
UPDATE mailbox_entries SET original_folder = CASE WHEN folder = 'TRASH' THEN COALESCE(previous_folder, 'INBOX') ELSE folder END WHERE original_folder IS NULL;
ALTER TABLE mailbox_entries ADD CONSTRAINT IF NOT EXISTS uq_mail_entry_origin UNIQUE(account_id, message_id, original_folder);
