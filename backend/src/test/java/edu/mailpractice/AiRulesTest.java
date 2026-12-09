package edu.mailpractice;

import edu.mailpractice.Domain.Attachment;
import edu.mailpractice.Domain.MailMessage;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Offline rule baseline and keyword extraction: deterministic, bounded, no network or model. */
class AiRulesTest {
    private static final String DOMAIN = "campus.test";

    private static MailMessage mail(String sender, String subject, String body) {
        MailMessage message = new MailMessage();
        message.sender = sender; message.recipients = "reader@campus.test";
        message.subject = subject; message.body = body;
        return message;
    }

    private static Attachment file(String name) {
        Attachment attachment = new Attachment();
        attachment.filename = name; attachment.mediaType = "application/octet-stream"; attachment.fileSize = 12;
        return attachment;
    }

    @Test void strongPhishingIndicatorsScoreAsPhishingWithTraceableReasons() {
        MailMessage message = mail("security@qq-service.top", "【紧急】您的校园邮箱账户即将停用",
            "尊敬的用户：您的账户已被冻结，请立即点击 http://192.168.10.9/login 输入密码与验证码解冻，否则24小时内停用。");
        AiRules.Assessment result = AiRules.assess(message, List.of(file("invoice.pdf.exe")), DOMAIN);

        assertThat(result.riskLevel()).isEqualTo("PHISHING");
        assertThat(result.riskScore()).isBetween(60, 100);
        assertThat(result.reasons()).isNotEmpty().hasSizeLessThanOrEqualTo(6);
        assertThat(result.reasons().toString())
            .contains("可执行文件").contains("链接存在风险特征").contains("密码、验证码");
        assertThat(result.keywords()).extracting(AiRules.Keyword::term).contains("验证码", "冻结");
    }

    @Test void ordinaryLocalMailScoresSafe() {
        MailMessage message = mail("alice@campus.test", "周三小组会议",
            "大家好，周三下午三点在实验楼302讨论课程设计，请带上笔记本。谢谢！");
        AiRules.Assessment result = AiRules.assess(message, List.of(), DOMAIN);

        assertThat(result.riskLevel()).isEqualTo("SAFE");
        assertThat(result.riskScore()).isZero();
        assertThat(result.category()).isEqualTo("正常通信");
        assertThat(result.keywords()).extracting(AiRules.Keyword::term).contains("课程");
    }

    @Test void executableAndDisguisedAttachmentsRaiseRiskWithoutBeingCalledPhishing() {
        AiRules.Assessment doubleExtension = AiRules.assess(
            mail("sender@example.com", "资料", "请查收附件"), List.of(file("report.pdf.exe")), DOMAIN);
        AiRules.Assessment macro = AiRules.assess(
            mail("sender@example.com", "资料", "请查收附件"), List.of(file("budget.xlsm")), DOMAIN);

        assertThat(doubleExtension.riskLevel()).isEqualTo("SUSPICIOUS");
        assertThat(doubleExtension.reasons().toString()).contains("可执行文件");
        assertThat(macro.riskScore()).isGreaterThan(0);
        assertThat(macro.reasons().toString()).contains("启用宏");
    }

    @Test void linkInspectionFlagsIpPunycodeShortenerAndPlainHttp() {
        assertThat(AiRules.inspect("http://192.168.1.5/login").flags()).contains("使用IP地址", "未使用HTTPS");
        assertThat(AiRules.inspect("https://xn--80ak6aa92e.com/pay").flags()).contains("国际化域名");
        assertThat(AiRules.inspect("https://bit.ly/abc").flags()).contains("短链接");
        assertThat(AiRules.inspect("https://login-verify-9821.example.com/").flags()).contains("疑似仿冒域名");
        assertThat(AiRules.inspect("https://campus.test/course").flags()).isEmpty();
    }

    @Test void keywordsAreRankedDeduplicatedAndBounded() {
        List<AiRules.Keyword> keywords = AiRules.keywords("数据库迁移计划",
            "数据库 备份 计划。数据库 备份 恢复；migration plan migration plan。", 5);

        assertThat(keywords).hasSizeLessThanOrEqualTo(5);
        assertThat(keywords).extracting(AiRules.Keyword::term).contains("数据库", "备份", "migration");
        assertThat(keywords).extracting(AiRules.Keyword::term).doesNotHaveDuplicates();
        assertThat(keywords).allMatch(keyword -> !keyword.term().isBlank() && keyword.weight() > 0);
        assertThat(keywords.get(0).term()).isEqualTo("数据库");
    }

    @Test void oversizedBodyIsStillAssessedWithinSeconds() {
        StringBuilder body = new StringBuilder("正常项目通知 ".repeat(90_000));
        body.append(" 请立即点击 http://10.0.0.7/pay 输入密码");
        long started = System.nanoTime();
        AiRules.Assessment result = AiRules.assess(mail("notice@example.com", "通知", body.toString()), List.of(), DOMAIN);
        long millis = (System.nanoTime() - started) / 1_000_000;

        assertThat(result.riskScore()).isBetween(0, 100);
        assertThat(millis).isLessThan(3000);
        assertThat(AiRules.links(body.toString())).hasSize(1);
    }

    @Test void keywordCountsAndWeightsStayPositiveForEmptyInput() {
        assertThat(AiRules.keywords("", "", 8)).isEmpty();
        assertThat(AiRules.keywords(null, null, 8)).isEmpty();
        List<AiRules.Keyword> limited = AiRules.keywords("密码 密码 验证码 验证码 账户", "密码 验证码", 3);
        assertThat(limited).hasSizeLessThanOrEqualTo(3);
        assertThat(new ArrayList<>(limited)).allMatch(keyword -> keyword.weight() > 0);
    }
}
