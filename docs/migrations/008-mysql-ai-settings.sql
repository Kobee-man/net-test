-- 每个用户自带 AI 平台密钥（增量 008）。
-- 应用前先停止后端并备份数据库、附件与密钥；本脚本新增一张表，并给分析缓存补充 provider 列。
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

-- 引擎标识从单一平台名改为通用 AI；历史缓存保留。
UPDATE `mail_ai_analyses` SET `engine` = 'AI' WHERE `engine` = 'DEEPSEEK';
