-- Stop the application and back up database, files and keys before applying.
-- Existing account activity/role and all historical mail columns are preserved.
ALTER TABLE mail_accounts
  ADD COLUMN banned BIT(1) NOT NULL DEFAULT b'0',
  ADD COLUMN ban_reason VARCHAR(300) COLLATE utf8mb4_0900_bin DEFAULT NULL,
  ADD INDEX idx_account_created (created_at);
CREATE TABLE admin_audits (
  id BIGINT NOT NULL AUTO_INCREMENT,
  actor_id BIGINT NOT NULL,
  actor_email VARCHAR(254) COLLATE utf8mb4_0900_bin NOT NULL,
  action VARCHAR(32) COLLATE utf8mb4_0900_bin NOT NULL,
  target VARCHAR(80) COLLATE utf8mb4_0900_bin NOT NULL,
  reason VARCHAR(300) COLLATE utf8mb4_0900_bin NOT NULL,
  change_summary VARCHAR(80) COLLATE utf8mb4_0900_bin NOT NULL,
  created_at DATETIME(6) DEFAULT NULL,
  PRIMARY KEY (id), KEY idx_audit_time_id (created_at,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;
ALTER TABLE mail_messages ADD INDEX idx_message_received (received_at);
ALTER TABLE delivery_jobs ADD INDEX idx_job_created (created_at);
ALTER TABLE mailbox_entries ADD INDEX idx_mailbox_folder_time_id (folder,created_at,id);
