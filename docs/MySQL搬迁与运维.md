# MySQL全量搬迁与运维

2026-11-18，按用户“全体搬迁至mysql”的要求实施。当前全部业务数据已从H2迁移至MySQL，原H2文件保留作为迁移时点的回退资料。

## 当前部署

- MySQL 8.0.45，项目专用持久化实例，数据库`mail_system`。
- 地址`127.0.0.1:55432`，应用用户名`mail_app`，只授予该库SELECT/INSERT/UPDATE/DELETE权限。（2026-12-09：原 54606 落入 Windows 动态端口保留区导致无法绑定，仅修改端口，数据目录与账号未变；实际端口始终以 `data/mysql-runtime.json` 为准。）
- 数据目录和随机口令保存在本机`data/mysql-runtime.json`；文件只允许当前Windows账户访问，不在Git中提交，不把口令写进聊天或报告。
- 服务端数据目录位于`%LOCALAPPDATA%/MailPractice/mysql-<实例ID>/db`，使用ASCII路径；不是临时测试实例，重启应用不会重新初始化数据库。
- 现有MySQL80继续使用原3306端口，本次没有访问、停用或修改该实例。
- 附件仍为`backend/data/attachments`磁盘文件，MySQL保存全部附件元数据；绑定加密密钥仍为`backend/data/mail-secret.key`，因此QQ绑定无需重新输入授权码。
- 默认配置已改为MySQL，运行JAR不再包含H2驱动。H2仅用于隔离自动化测试和离线读取旧迁移源，运行失败不会自动退回旧H2。
- 日常使用`ddl-auto=validate`，只检查结构，不自动修改数据库；后续结构变更需显式迁移SQL及备份。

## 全量迁移范围

| 表 | 迁移时行数 |
|---|---:|
| mail_accounts | 41 |
| login_sessions | 42 |
| mail_messages | 267 |
| mailbox_entries | 335 |
| mail_attachments | 23 |
| mail_drafts | 14 |
| mail_contacts | 11 |
| delivery_jobs | 38 |
| mailbox_bindings | 1 |

以上为停服快照时数量，迁移后的测试和实际操作会继续新增数据。密码哈希、会话令牌摘要、原ID、完整MIME、邮箱状态、授权码密文和IMAP检查点均保留，不新建替代账户或重置用户密码。

## 迁移和验证方法

先停服，再把整个`backend/data`和MySQL私有配置备份至`data/migration-backup-20261118-164512`。首次尝试仅因Java Timestamp导入歧义而在编译阶段终止，未写入数据；修正后只向已建结构但全部为空的目标库继续迁移，禁止覆盖含数据的目标。

离线迁移脚本以只读方式打开H2，用参数化批量写入完成全部9表的单次事务。每表按主键排序、全字段规范化后比较SHA-256，验证通过才提交；每次写入均保留ID，自增值由MySQL按导入后的最大ID继续增长。

MySQL字符集utf8mb4，排序规则utf8mb4_0900_bin，避免请求号、消息ID、令牌摘要等被不区分大小写的排序规则合并。时间统一UTC；MySQL DATETIME(6)仅支持微秒，脚本显式截断更低位并记录数量，此次实际截断0个值。

验证覆盖全部23个附件的大小和SHA-256、9项数据关联检查（0个孤儿引用），并使用原密钥成功校验1个真实外部邮箱绑定密文。校验只在内存中解密确认，不记录授权码。原H2文件的SHA-256前后一致，原附件未改动。

迁移后用原有会话读取原邮件和附件，通过原requestId重放检查；浏览器验证注册、联系人、草稿、发送、回复转发、附件、搜索、回收恢复、账户设置和移动端。数据库关停/重启验证对全部表重新计算摘要，确认数据持久化。具体原始结果见迁移/重启JSON和测试文档。另已把最新备份恢复到同实例的新数据库，9表全内容摘要、附件SHA-256和密钥均一致，原运行库不受影响。

## 日常启停

在项目根目录执行：

```powershell
.\scripts\start.ps1 -SkipBuild
.\scripts\stop.ps1
```

start会先检查依赖、配置与端口，再核验并按需启动项目MySQL，把私有配置注入应用进程。stop默认只停止本项目Web/API/SMTP；增加-IncludeDatabase或使用根目录停止.cmd可连同项目数据库一起关闭。默认保留MySQL时便于本机数据库工具访问。也可先stop应用，再运行：

```powershell
python scripts/mysql-runtime.py status
python scripts/mysql-runtime.py stop
```

脚本先用凭据和真实datadir核验实例，再发送MySQL SHUTDOWN，不按端口直接杀进程。下次start会启动同一数据目录。开机后需执行start，当前不另注册Windows服务。

## 数据库工具连接

Navicat、DBeaver或MySQL Workbench使用主机`127.0.0.1`、端口`55432`（以`data/mysql-runtime.json`为准）、数据库`mail_system`、用户名`mail_app`。密码在本机私有配置的`password`字段中；仅在本机查看和填写，不复制到聊天、截图或报告。应用用户无建表/删表权限，数据库结构维护使用私有root凭据并在备份后单独执行。

连接仅开放本机。当前回环MySQL连接使用本机随机凭据和非TLS连接；如数据库部署到另一台主机，应改为验证证书的TLS连接。外部QQ SMTP/IMAP仍强制TLS，与本机数据库连接配置无关。

## 备份

```powershell
.\scripts\stop.ps1
python scripts/mysql-runtime.py backup
.\scripts\start.ps1 -SkipBuild
```

备份输出到`data/mysql-backups/<时间>/`：事务一致SQL转储（含二进制MIME的hex）、整个附件目录、绑定密钥、MySQL私有配置及my.ini。备份目录权限仅当前用户可用，因包含敏感数据不得提交Git。本机恢复演练可在应用停服后运行python scripts/mysql-backup-verify.py，脚本创建新的随机库进行验证并保留，不覆盖运行库。正式异机恢复时仍需创建隔离空库，导入SQL并恢复附件和密钥，再更新连接配置；未做异机恢复演练。

本机数据库文件、附件、备份及密钥不可以只复制其中一项，也不要删除data目录来“重置”服务。

## 回退边界

原H2与迁移前完整备份都保留。迁移后的新邮件/修改只写入MySQL，直接切回旧H2会丢失迁移后的新增变化。若必须回退，先停服、备份当前MySQL，单独导出迁移后的增量并验证后再切换；旧H2不是实时镜像。当前JAR已移除运行时H2驱动，旧版运行需使用相应旧构建和配置，不能只改URL。

## 相关工具和结果

- `scripts/mysql-runtime.py`：初始化、启动、状态、停止和备份，仅管理本项目实例。
- `scripts/migrate-to-mysql.py`和`MigrateDatabase.java`：一次性只读H2→空MySQL迁移；目标含数据时拒绝。
- `scripts/mysql-persistence-check.py`：应用停服后，验证整个MySQL重启前后9表摘要一致。
- `scripts/mysql-backup-verify.py`及`docs/MySQL备份恢复验证.json`：备份恢复至新库、逐表摘要与附件/密钥核对。
- `docs/MySQL迁移结果.json`、`docs/MySQL重启验证.json`、`docs/MySQL运行配置验证.json`：迁移、持久化、权限和执行计划证据。
- `docs/执行日志.md`：实施步骤、失败修正与最终验收。

## 多绑定表结构升级

现有运行库已完成004升级，mailbox_bindings改为独立id主键、(account_id,email)唯一、active当前标志；原字段和其他表摘要完全一致。不要重复执行升级。对应脚本scripts/upgrade-multi-bindings.py会先停服检查与备份，再运行docs/migrations/004-mysql-multiple-bindings.sql。新实例初始化直接使用最新mysql-schema.sql。备份恢复校验与重启校验已按新id排序适配；历史H2迁移工具仅保留作旧版本迁移记录，不能直接向新多绑定结构迁移。

## 定时同步结构与运行

005增加自动开关、下次时间、上次尝试与连续失败计数和到期索引。当前工作区已由upgrade-scheduled-sync.py停服备份后升级，原绑定字段及其他表摘要不变；不要重复执行。新实例直接使用最新mysql-schema.sql。自动计划/暂停状态位于MySQL，stop停止后端即停止扫描，start恢复到期任务；只关闭网页不停止后台同步。全局MAIL_AUTO_SYNC_ENABLED、基础MAIL_AUTO_SYNC_INTERVAL_SECONDS及服务边界见《定时同步与自动刷新》。
