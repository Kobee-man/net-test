# 协议与 API

## SMTP（基础本地提交配置）

监听127.0.0.1:2525。仅本系统 `campus.test` 地址，最多20个收件人、总MIME消息16MiB、单附件10MiB、正文100万字符、会话空闲30秒。8—16工作线程与32个排队连接；过载421。HELO/EHLO后认证；支持AUTH PLAIN/LOGIN（默认本地明文通道，无STARTTLS，不对公网开放）。

状态转移：

```mermaid
stateDiagram-v2
  [*] --> Connected: 220
  Connected --> Greeted: EHLO / HELO
  Greeted --> Authenticated: AUTH / 235
  Authenticated --> Envelope: MAIL FROM / 250
  Envelope --> Recipients: RCPT TO / 250
  Recipients --> Recipients: RCPT TO
  Recipients --> Data: DATA / 354
  Data --> Authenticated: CRLF点CRLF + 持久化 / 250
  Envelope --> Authenticated: RSET
  Recipients --> Authenticated: RSET
  Authenticated --> [*]: QUIT / 221
```

补充：EHLO/HELO重置认证和事务；RSET仅重置事务；DATA读取原始字节，按CRLF拆行并做点转义还原；支持同连接连续投递。MAIL发件人与认证账户、MIME From头一致；未知/停用/外域账户拒绝。无认证530、顺序错误503、语法错误501、未知命令502、身份伪造553、收件人错误550、消息太大552、无效邮件554、持久化故障451。部分超长行/不合法CRLF直接断开，不宣称完整RFC兼容。

文件与数据库事务：写入随机文件；事务回滚删除新增文件，数据库提交完成后SMTP线程才返回250。标准SMTP客户端可用账户密码。直接SMTP提交若响应丢失，需自行确认；Web已改为数据库持久任务，本地通过统一事务服务幂等投递，外部通过绑定的官方SMTP发送。详见《外部邮箱接入与可靠投递》。

## HTTP API

默认127.0.0.1:8080。除health和登录/注册，其余请求带 `Authorization: Bearer <token>`。会话令牌有效8小时，数据库仅存SHA-256摘要；注销、改密、停用撤销令牌。JSON错误为 `{ "message": "说明" }`。浏览器令牌保存在sessionStorage，不放在URL。

| 方法/路径（前缀/api） | 用途 |
|---|---|
| GET /health | 状态与邮箱域 |
| POST /auth/register | email、displayName、password；仅普通用户 |
| POST /auth/login | email、password；返回user/token |
| POST /auth/logout | 撤销当前会话 |
| GET/PATCH /me | 查看/修改displayName |
| POST /me/password | currentPassword、newPassword；撤销所有会话 |
| POST /me/close | password确认后停用本人 |
| GET /mail/counts | 本人文件夹数量与未读 |
| GET /mail | folder=INBOX/SENT/TRASH/STARRED，q、sender、after、before、page |
| GET/PATCH /mail/{entryId} | 阅读；read、starred、action=trash/restore |
| POST /mail/send | recipients、subject、body、attachmentIds、requestId、可选draftId/inReplyTo/bindingId；返回任务状态 |
| GET/POST /drafts | 本人草稿列表/保存（字段同邮件，可空收件人） |
| DELETE /drafts/{id} | 删除本人草稿 |
| POST /attachments | multipart字段file，创建本人暂存附件 |
| GET /attachments/{id} | 验证消息/暂存所属权限后下载 |
| DELETE /attachments/{id} | 删除本人尚未投递的附件 |
| GET/POST /contacts | 本人地址簿；GET可传q作前缀建议，最多8条 |
| PATCH/DELETE /contacts/{id} | 修改/删除本人联系人 |
| GET/POST /admin/accounts | 管理员列出/创建普通账户 |
| PATCH/DELETE /admin/accounts/{id} | 管理员修改姓名/停用账户 |

列表每页25条，时间与id降序，page限制0—10000；日期按北京时间的零点，before不含当天。主题/发件人关键字不区分大小写，正文大小写行为由数据库LIKE决定（H2默认区分）。搜索是包含查询，没有宣称全文检索优化。所有读取/修改以个人邮箱条目或联系人所属用户约束。

发件箱呈现已归档记录，进度在账户设置查询。POST已入队不等于送达；稳定requestId重试返回原任务，内容变化但ID相同返回409。未入队的校验错误保留编辑器。入队后正文/附件保存在任务MIME快照中，原草稿与暂存副本清理。


## 新增外部邮箱与投递接口

| 方法/路径（前缀/api） | 用途 |
|---|---|
| GET /mailbox-binding | 本人当前绑定摘要（兼容接口）；未绑定返回{}，不返回密钥/授权码 |
| POST /mailbox-binding | 兼容新增绑定接口；provider=qq/163/gmail、email、secret；官方TLS服务器，验证SMTP/IMAP后保存 |
| PUT /mailbox-binding | 修改本人当前绑定地址/授权码，字段同POST；先验证成功再替换，失败保留旧绑定；同邮箱保留同步进度，换邮箱重置进度 |
| DELETE /mailbox-binding | 删除本人当前绑定，剩余最早项成为当前 |
| POST /mailbox-binding/sync | 同步当前绑定INBOX（一次取完积压），返回imported、skipped、more、remaining和binding |
| GET /mailbox-bindings | 本人全部绑定摘要数组，含id/active/email/同步进度，不返回授权码或密文 |
| POST /mailbox-bindings | 新增一项；与单数POST相同验证，第一项自动当前，最多20项，同地址409 |
| PUT /mailbox-bindings/{id} | 验证后修改本人指定绑定；同地址保留进度，换地址重置；失败保留/并发冲突409 |
| POST /mailbox-bindings/{id}/activate | 切换当前绑定，账户锁内保证恰好一个当前项 |
| DELETE /mailbox-bindings/{id} | 仅删除本人指定项，当前项删除后选择剩余最早项，历史邮件保留 |
| POST /mailbox-bindings/{id}/sync | 同步本人指定项；一次取完积压，单轮受消息数/时间预算限制，未收完时more=true并给出remaining；每项独立进度，同项同步互斥；越权404 |
| GET /deliveries | 本人最近20条摘要，不返回MIME |
| GET /deliveries/{id} | 本人任务状态，越权404 |

外部地址须完整有效，本地短账户名会补域。最多20个目标，拒绝本地/外部混合批次；外部From使用本人绑定地址。requestId为8—80位字母/数字/下划线/连字符。旧客户端缺少requestId时生成新ID，该兼容路径不能实现HTTP重试幂等。状态为QUEUED/SENDING/DELIVERED/ACCEPTED/UNKNOWN/FAILED，定义及恢复见外部邮箱文档。

外发可带bindingId，服务端验证归属；未传则使用当前绑定。请求指纹包含显式bindingId，换发件项必须用新requestId；不传bindingId的旧请求保持原指纹兼容。任务sender持久化后不随当前项切换改变，发送时按同账户sender地址查询绑定；地址已解除/改变时失败而不使用其他绑定。任务摘要增加sender。站内目标始终使用本站sender。导入邮件仍汇总到本站账户。详情见《多邮箱切换与站内互发》。

## 自动同步接口

`PATCH /api/mailbox-bindings/{id}/auto-sync`，JSON `{ "enabled": true }` 或false，需本人会话；跨账户404、缺少enabled或null返回400。返回安全绑定摘要。暂停停止后续自动尝试，在途任务完成；手动同步仍可调用。恢复清零失败计数并安排下一基础间隔后的尝试。

绑定摘要新增autoSyncEnabled、autoSyncAvailable（全局配置）、syncIntervalSeconds、syncFailures、nextSyncAt、lastSyncAttemptAt、syncing；时间无值返回空串，保留原lastSyncAt/syncResult/lastUid。计划状态存MySQL，当前执行标志仅当前实例内存。自动扫描所有到期未暂停且账户有效的绑定，不局限于当前发件项，详情见《定时同步与自动刷新》。

## 附件与正文链接更新

超管用户详情新增：`GET /api/super-admin/users/{id}`，仅SUPER_ADMIN可用；返回account/usage/bindings/folders/deliveryStatuses，包含实际邮箱、SMTP/IMAP配置和同步状态，不返回密码、授权码、密文或令牌。未登录401、普通USER/ADMIN403、无效ID400、不存在404。完整范围见《超管用户详情》。

现有附件HTTP接口保持不变：POST multipart上传，GET鉴权下载，DELETE本人暂存附件；下载Content-Disposition为attachment。预览使用同一鉴权GET读取Blob，不创建公开预览URL。前端只对已验证文件头的PNG/JPEG/GIF/WebP生成图片Blob，其余允许的小UTF-8文本按转义文本展示。草稿POST补齐最多10个附件/总量10MB服务端验证。

body仍为文本，支持[链接文字](http(s)地址)及裸http(s)/单地址mailto；不会改变数据库字段或原有请求指纹。新发MIME为mixed嵌套alternative（text/plain与转义生成的text/html），附件仍为独立part。HTML-only新来信用jsoup转换为文本与允许链接，收到HTML不直接返回/执行为网页。既有旧邮件不回填丢失的href；查看《附件与超链接使用说明》。

## AI 研判与密钥接口（2026-12-09 增量）

| 方法/路径（前缀/api） | 用途 |
|---|---|
| GET /mail/{entryId}/ai | 读取本人对某封邮件的缓存结论：`{analysis, aiConfigured, provider, providerLabel, model, maskedKey, agentRemaining}`；未分析过时 `analysis` 为 null |
| POST /mail/{entryId}/ai | 请求体 `{"mode":"rules"}` 或 `{"mode":"agent"}`；生成/更新缓存并返回同样结构，另含 `trace`（本次 agent 调用过的工具名） |
| GET /ai/settings | 当前用户的密钥状态与平台目录：`{configured, provider, providerLabel, model, maskedKey, updatedAt, verifiedAt, verifyOnSave, providers[]}` |
| PUT /ai/settings | JSON `{provider, model, apiKey}`；空 `apiKey` 表示沿用已保存密钥；保存前做一次最小验证 |
| DELETE /ai/settings | 删除本人密钥，AI 深度研判立即停用 |

`analysis` 含 messageId、riskLevel（SAFE/SUSPICIOUS/PHISHING）、riskScore（0–100）、category、summary、reasons[]、keywords[{term,count,weight}]、engine（RULES/AI）、provider、providerLabel、model、note、createdAt、updatedAt。所有字段有长度与数量上限；`note` 记录降级原因（供应商超时、限流、保守上调等），不包含密钥或邮件正文。

密钥：平台必须是 `AiProviders` 目录中的 7 个之一（DeepSeek、Moonshot、智谱、百炼、硅基流动、OpenRouter、OpenAI），接口地址固定，模型名可改；保存时用该密钥调用一次平台验证，失败返回 400 且不写入。密钥 AES-GCM 加密入库，响应只含后四位掩码，任何接口都不返回明文。

权限与错误：仅能分析本人收件箱条目，跨账户404；未登录401；`mode` 非 rules/agent 返回400；未配置密钥时 `mode=agent` 返回400并提示去“账户设置 → AI 服务密钥”；未知平台或非法模型名400；限流：密钥设置10次/分钟、AI 分析30次/分钟/账户（429），深度研判另有每账户每小时40次上限（429）。`rules` 模式不联网；`agent` 模式只在用户已配置密钥时调用其平台，失败自动回退规则并返回 `engine=RULES` 与 `note`。列表接口在已分析邮件上额外返回 `riskLevel`，未分析则不带该字段。

评分规则、agent 工具与提示词约束见《AI辅助研判与关键词》。
