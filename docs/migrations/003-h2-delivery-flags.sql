-- Upgrade interim development queue/binding tables after a stopped, backed-up database.
ALTER TABLE delivery_jobs ADD COLUMN IF NOT EXISTS archived BOOLEAN DEFAULT FALSE NOT NULL;
ALTER TABLE mailbox_bindings ADD COLUMN IF NOT EXISTS smtp_implicit_tls BOOLEAN DEFAULT TRUE NOT NULL;
