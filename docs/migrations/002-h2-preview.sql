-- Offline H2 migration. Back up backend/data first. Fresh installs do not need this.
ALTER TABLE mail_messages ADD COLUMN IF NOT EXISTS preview VARCHAR(160);
UPDATE mail_messages SET preview = REPLACE(SUBSTRING(body,1,130), CHAR(10), ' ') WHERE preview IS NULL;
