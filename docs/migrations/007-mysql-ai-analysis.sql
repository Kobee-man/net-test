-- AI 辅助研判与关键词提取（增量 007）。
-- 应用前先停止后端并备份数据库、附件与密钥；本脚本只新增一张表，不修改既有 10 张表。
-- 每个 (account_id, message_id) 唯一，缓存该用户对该邮件的结论；正文与密钥不会写入本表。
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
