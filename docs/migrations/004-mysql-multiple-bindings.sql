-- MySQL 8 only; app must be stopped. Back up before applying ONCE.
-- Prefer scripts/upgrade-multi-bindings.py for ownership/backup/hash checks.
ALTER TABLE mailbox_bindings
    DROP PRIMARY KEY,
    ADD COLUMN id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY FIRST,
    ADD COLUMN active BIT(1) NOT NULL DEFAULT b'1',
    ADD UNIQUE KEY uk_binding_owner_email (account_id,email),
    ADD KEY idx_binding_owner_active (account_id,active);
