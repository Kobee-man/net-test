-- MySQL 8; app stopped, backup first; apply ONCE using upgrade-scheduled-sync.py.
ALTER TABLE mailbox_bindings
    ADD COLUMN auto_sync_enabled BIT(1) NOT NULL DEFAULT b'1',
    ADD COLUMN next_sync_at DATETIME(6) DEFAULT NULL,
    ADD COLUMN last_sync_attempt_at DATETIME(6) DEFAULT NULL,
    ADD COLUMN sync_failures INT NOT NULL DEFAULT 0,
    ADD KEY idx_binding_sync_due (auto_sync_enabled,next_sync_at,id);
