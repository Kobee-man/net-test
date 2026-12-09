# GitHub 参考与复用记录

2026-11-18 已阅读范围见根目录《邮件系统选题计划》。当前没有复制任何完整开源项目作为底座。

| 来源 | 参考点 | 实际采用 | 许可证/说明 |
|---|---|---|---|
| https://github.com/apache/james-project | MAIL状态检查、协议与投递分层 | 自主实现相应行为，不复制源码 | Apache-2.0 |
| https://github.com/davidmoten/subethasmtp | DATA结束符、点转义、RSET会话重置 | 自主实现状态机与收信处理，不作为运行依赖 | 实际LICENSE.txt为Apache-2.0 |
| https://github.com/eclipse-ee4j/angus-mail | Jakarta Mail、SMTP发送、MIME处理 | Maven依赖 angus-mail 2.0.3 | 按发布包实际许可证，主要为EPL-2.0 |
| https://github.com/greenmail-mail-test/greenmail | 邮件集成测试思路 | 测试依赖GreenMail 2.1.3验证SMTPS/IMAPS；自研服务器用独立客户端测试 | Apache-2.0 |
| https://github.com/roundcube/roundcubemail | 文件夹/联系人/阅读交互 | 参考功能组织，不复制PHP/JS源码或素材 | GPL-3.0系列及例外 |
| https://github.com/axllent/mailpit | SMTP接收与网页观察、搜索 | 参考调试思路，不替代本项目协议服务 | MIT |
| https://github.com/maildev/maildev | SMTP+Web配置与持久化 | 参考工程边界 | MIT |
| https://github.com/docker-mailserver/docker-mailserver | 完整邮件服务部署 | 扩展设计参考，不引入Docker运行要求 | MIT |

实际依赖版本以 backend/pom.xml、frontend/package-lock.json 为准；运行与测试结果必须以本项目真实记录为准。

重点仓库调研版本快照已保存为github-reference-snapshot.json，包含分支、完整commit及链接。这是研究时点快照，不代表本项目把这些commit作为运行依赖；实际运行引入Angus Mail 2.0.3；GreenMail 2.1.3仅测试作用域。

附件/超链接阶段新增Maven依赖：org.jsoup:jsoup:1.21.2，项目 https://github.com/jhy/jsoup ，MIT许可证。实际使用Jsoup.parse与DOM文本读取，将HTML-only来信的锚点转成允许链接的纯文本表示；不将其输出当作可直接执行HTML，不复制仓库源码。Angus负责multipart/mixed+alternative和附件MIME，GreenMail继续仅测试作用域。
