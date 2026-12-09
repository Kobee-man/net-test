
/*!40101 SET @OLD_CHARACTER_SET_CLIENT=@@CHARACTER_SET_CLIENT */;
/*!40101 SET @OLD_CHARACTER_SET_RESULTS=@@CHARACTER_SET_RESULTS */;
/*!40101 SET @OLD_COLLATION_CONNECTION=@@COLLATION_CONNECTION */;
/*!50503 SET NAMES utf8mb4 */;
/*!40103 SET @OLD_TIME_ZONE=@@TIME_ZONE */;
/*!40103 SET TIME_ZONE='+00:00' */;
/*!40014 SET @OLD_UNIQUE_CHECKS=@@UNIQUE_CHECKS, UNIQUE_CHECKS=0 */;
/*!40014 SET @OLD_FOREIGN_KEY_CHECKS=@@FOREIGN_KEY_CHECKS, FOREIGN_KEY_CHECKS=0 */;
/*!40101 SET @OLD_SQL_MODE=@@SQL_MODE, SQL_MODE='NO_AUTO_VALUE_ON_ZERO' */;
/*!40111 SET @OLD_SQL_NOTES=@@SQL_NOTES, SQL_NOTES=0 */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `delivery_jobs` (
  `id` varchar(36) COLLATE utf8mb4_0900_bin NOT NULL,
  `account_id` bigint DEFAULT NULL,
  `archived` bit(1) NOT NULL DEFAULT b'0',
  `attempts` int NOT NULL,
  `created_at` datetime(6) DEFAULT NULL,
  `external` bit(1) NOT NULL,
  `mime` longblob,
  `next_attempt_at` datetime(6) DEFAULT NULL,
  `payload_hash` varchar(64) COLLATE utf8mb4_0900_bin DEFAULT NULL,
  `recipients` varchar(6000) COLLATE utf8mb4_0900_bin DEFAULT NULL,
  `request_id` varchar(80) COLLATE utf8mb4_0900_bin DEFAULT NULL,
  `result` varchar(300) COLLATE utf8mb4_0900_bin DEFAULT NULL,
  `sender` varchar(254) COLLATE utf8mb4_0900_bin DEFAULT NULL,
  `status` varchar(255) COLLATE utf8mb4_0900_bin DEFAULT NULL,
  `subject` varchar(300) COLLATE utf8mb4_0900_bin DEFAULT NULL,
  `updated_at` datetime(6) DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `UKcfdnhww6oy4vguvikqhlb6m4h` (`account_id`,`request_id`),
  KEY `IDX77vevp2ds5c9twg9w3b73xopw` (`status`,`next_attempt_at`),
  KEY `IDX25uramxix8i95e8x0u0ivgcpb` (`account_id`,`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `login_sessions` (
  `token_hash` varchar(64) COLLATE utf8mb4_0900_bin NOT NULL,
  `account_id` bigint DEFAULT NULL,
  `expires_at` datetime(6) DEFAULT NULL,
  PRIMARY KEY (`token_hash`),
  KEY `IDXfdydbvpskhvofa41rwsukcrm2` (`account_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `mail_accounts` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `active` bit(1) NOT NULL,
  `created_at` datetime(6) DEFAULT NULL,
  `display_name` varchar(80) COLLATE utf8mb4_0900_bin NOT NULL,
  `email` varchar(254) COLLATE utf8mb4_0900_bin NOT NULL,
  `password_hash` varchar(100) COLLATE utf8mb4_0900_bin NOT NULL,
  `role` varchar(255) COLLATE utf8mb4_0900_bin DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `UK9sdj3vmd0d13ylqbypl61kdgx` (`email`)
) ENGINE=InnoDB AUTO_INCREMENT=257 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `mail_attachments` (
  `id` varchar(36) COLLATE utf8mb4_0900_bin NOT NULL,
  `created_at` datetime(6) DEFAULT NULL,
  `draft_id` varchar(36) COLLATE utf8mb4_0900_bin DEFAULT NULL,
  `file_size` bigint NOT NULL,
  `filename` varchar(200) COLLATE utf8mb4_0900_bin DEFAULT NULL,
  `media_type` varchar(150) COLLATE utf8mb4_0900_bin DEFAULT NULL,
  `message_id` varchar(36) COLLATE utf8mb4_0900_bin DEFAULT NULL,
  `owner_id` bigint DEFAULT NULL,
  `storage_key` varchar(36) COLLATE utf8mb4_0900_bin DEFAULT NULL,
  PRIMARY KEY (`id`),
  KEY `IDXescw1dt7p46xv2xba4mxos0hy` (`message_id`),
  KEY `IDX4lg04cujs8v7hq0y4rwckndgb` (`owner_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `mail_contacts` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `account_id` bigint DEFAULT NULL,
  `email` varchar(254) COLLATE utf8mb4_0900_bin DEFAULT NULL,
  `name` varchar(80) COLLATE utf8mb4_0900_bin DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `UKmvlkfam52o6dvpi82cggrq8o5` (`account_id`,`email`),
  KEY `IDXmvlkfam52o6dvpi82cggrq8o5` (`account_id`,`email`)
) ENGINE=InnoDB AUTO_INCREMENT=229 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `mail_drafts` (
  `id` varchar(36) COLLATE utf8mb4_0900_bin NOT NULL,
  `account_id` bigint DEFAULT NULL,
  `body` longtext COLLATE utf8mb4_0900_bin,
  `recipients` varchar(6000) COLLATE utf8mb4_0900_bin DEFAULT NULL,
  `subject` varchar(300) COLLATE utf8mb4_0900_bin DEFAULT NULL,
  `updated_at` datetime(6) DEFAULT NULL,
  PRIMARY KEY (`id`),
  KEY `IDXkp9le8s0b5eoii2lvwsy09dsg` (`account_id`,`updated_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `mail_messages` (
  `id` varchar(36) COLLATE utf8mb4_0900_bin NOT NULL,
  `body` longtext COLLATE utf8mb4_0900_bin,
  `delivery_key` varchar(254) COLLATE utf8mb4_0900_bin DEFAULT NULL,
  `in_reply_to` varchar(1000) COLLATE utf8mb4_0900_bin DEFAULT NULL,
  `preview` varchar(160) COLLATE utf8mb4_0900_bin DEFAULT NULL,
  `received_at` datetime(6) DEFAULT NULL,
  `recipients` varchar(6000) COLLATE utf8mb4_0900_bin NOT NULL,
  `rfc_message_id` varchar(1000) COLLATE utf8mb4_0900_bin DEFAULT NULL,
  `sender` varchar(254) COLLATE utf8mb4_0900_bin NOT NULL,
  `subject` varchar(300) COLLATE utf8mb4_0900_bin DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `UKetten073qn7mbtkwum9h8m7o0` (`delivery_key`),
  KEY `IDX92x6w08j0wfsbavuoox4nb1w2` (`sender`,`received_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `mailbox_bindings` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `account_id` bigint NOT NULL,
  `email` varchar(254) COLLATE utf8mb4_0900_bin DEFAULT NULL,
  `encrypted_secret` varchar(1000) COLLATE utf8mb4_0900_bin DEFAULT NULL,
  `imap_host` varchar(255) COLLATE utf8mb4_0900_bin DEFAULT NULL,
  `imap_port` int NOT NULL,
  `last_sync_at` datetime(6) DEFAULT NULL,
  `last_uid` bigint NOT NULL,
  `provider` varchar(255) COLLATE utf8mb4_0900_bin DEFAULT NULL,
  `smtp_host` varchar(255) COLLATE utf8mb4_0900_bin DEFAULT NULL,
  `smtp_implicit_tls` bit(1) NOT NULL DEFAULT b'1',
  `smtp_port` int NOT NULL,
  `sync_result` varchar(300) COLLATE utf8mb4_0900_bin DEFAULT NULL,
  `uid_validity` varchar(255) COLLATE utf8mb4_0900_bin DEFAULT NULL,
  `active` bit(1) NOT NULL DEFAULT b'1',
  `auto_sync_enabled` bit(1) NOT NULL DEFAULT b'1',
  `next_sync_at` datetime(6) DEFAULT NULL,
  `last_sync_attempt_at` datetime(6) DEFAULT NULL,
  `sync_failures` int NOT NULL DEFAULT '0',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_binding_owner_email` (`account_id`,`email`),
  KEY `idx_binding_owner_active` (`account_id`,`active`),
  KEY `idx_binding_sync_due` (`auto_sync_enabled`,`next_sync_at`,`id`)
) ENGINE=InnoDB AUTO_INCREMENT=4 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `mailbox_entries` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `account_id` bigint DEFAULT NULL,
  `created_at` datetime(6) DEFAULT NULL,
  `folder` varchar(16) COLLATE utf8mb4_0900_bin DEFAULT NULL,
  `is_read` bit(1) NOT NULL,
  `message_id` varchar(36) COLLATE utf8mb4_0900_bin DEFAULT NULL,
  `original_folder` varchar(16) COLLATE utf8mb4_0900_bin DEFAULT NULL,
  `previous_folder` varchar(16) COLLATE utf8mb4_0900_bin DEFAULT NULL,
  `starred` bit(1) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `UKbdoci4ss42vg57kuit5lsd2p2` (`account_id`,`message_id`,`original_folder`),
  KEY `idx_mailbox_owner_folder_time_id` (`account_id`,`folder`,`created_at`,`id`)
) ENGINE=InnoDB AUTO_INCREMENT=504 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40103 SET TIME_ZONE=@OLD_TIME_ZONE */;

/*!40101 SET SQL_MODE=@OLD_SQL_MODE */;
/*!40014 SET FOREIGN_KEY_CHECKS=@OLD_FOREIGN_KEY_CHECKS */;
/*!40014 SET UNIQUE_CHECKS=@OLD_UNIQUE_CHECKS */;
/*!40101 SET CHARACTER_SET_CLIENT=@OLD_CHARACTER_SET_CLIENT */;
/*!40101 SET CHARACTER_SET_RESULTS=@OLD_CHARACTER_SET_RESULTS */;
/*!40101 SET COLLATION_CONNECTION=@OLD_COLLATION_CONNECTION */;
/*!40111 SET SQL_NOTES=@OLD_SQL_NOTES */;


-- 006: super-admin monitoring, independent ban state and audit log.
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

-- 007: AI-assisted phishing/spam assessment and keyword extraction cache.
-- Apply docs/migrations/007-mysql-ai-analysis.sql to an existing instance; this copy describes a fresh install.
CREATE TABLE `mail_ai_analyses` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `account_id` BIGINT NOT NULL,
  `message_id` VARCHAR(36) COLLATE utf8mb4_0900_bin NOT NULL,
  `risk_level` VARCHAR(16) COLLATE utf8mb4_0900_bin NOT NULL,
  `risk_score` INT NOT NULL DEFAULT 0,
  `category` VARCHAR(40) COLLATE utf8mb4_0900_bin DEFAULT NULL,
  `summary` VARCHAR(400) COLLATE utf8mb4_0900_bin DEFAULT NULL,
  `reasons_json` LONGTEXT COLLATE utf8mb4_0900_bin,
  `keywords_json` LONGTEXT COLLATE utf8mb4_0900_bin,
  `engine` VARCHAR(16) COLLATE utf8mb4_0900_bin NOT NULL,
  `model` VARCHAR(60) COLLATE utf8mb4_0900_bin DEFAULT NULL,
  `note` VARCHAR(200) COLLATE utf8mb4_0900_bin DEFAULT NULL,
  `created_at` DATETIME(6) DEFAULT NULL,
  `updated_at` DATETIME(6) DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_ai_owner_message` (`account_id`,`message_id`),
  KEY `idx_ai_created` (`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

-- 008: per-user AI provider keys (bring your own key) and provider label on cached analyses.
-- Apply docs/migrations/008-mysql-ai-settings.sql to an existing instance.
CREATE TABLE `mail_ai_settings` (
  `account_id` BIGINT NOT NULL,
  `provider` VARCHAR(24) COLLATE utf8mb4_0900_bin NOT NULL,
  `model` VARCHAR(100) COLLATE utf8mb4_0900_bin NOT NULL,
  `encrypted_key` VARCHAR(2000) COLLATE utf8mb4_0900_bin NOT NULL,
  `key_hint` VARCHAR(8) COLLATE utf8mb4_0900_bin NOT NULL,
  `created_at` DATETIME(6) DEFAULT NULL,
  `updated_at` DATETIME(6) DEFAULT NULL,
  `verified_at` DATETIME(6) DEFAULT NULL,
  PRIMARY KEY (`account_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;
ALTER TABLE `mail_ai_analyses`
  ADD COLUMN `provider` VARCHAR(24) COLLATE utf8mb4_0900_bin DEFAULT NULL AFTER `engine`;
UPDATE `mail_ai_analyses` SET `engine` = 'AI' WHERE `engine` = 'DEEPSEEK';
