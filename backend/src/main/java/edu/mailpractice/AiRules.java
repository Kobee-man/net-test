package edu.mailpractice;

import edu.mailpractice.Domain.Attachment;
import edu.mailpractice.Domain.MailMessage;

import java.net.URI;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic, offline email risk and keyword heuristics.
 *
 * <p>Nothing here touches the network or a language model: these rules are the instant baseline shown
 * when a message is opened, the fallback when the model is not configured or unavailable, and the
 * evidence the agent is asked to verify. Every score is bounded and every reason is traceable to a
 * concrete rule, so a wrong verdict can be explained instead of guessed at.
 */
final class AiRules {
    private AiRules() {}

    static final int SUSPICIOUS_THRESHOLD = 22;
    static final int PHISHING_THRESHOLD = 60;
    static final int MAX_SCORE = 100;

    record Keyword(String term, int count, double weight) {}
    record Link(String url, String host, boolean https, List<String> flags) {}
    record Assessment(String riskLevel, int riskScore, String category, String summary,
                      List<String> reasons, List<Keyword> keywords) {}

    /** Local parts that institutions use; an external message claiming them deserves scrutiny. */
    private static final Set<String> SERVICE_LOCAL_PARTS = Set.of(
        "security", "secure", "admin", "administrator", "service", "support", "help", "helpdesk",
        "notice", "notify", "notification", "alert", "system", "official", "mail", "postmaster",
        "account", "accounts", "verify", "update", "billing", "bank", "pay", "payment", "hr", "it");

    private static final List<String> URGENCY = List.of(
        "立即", "紧急", "限时", "最后", "尽快", "马上", "今日内", "24小时内", "逾期", "否则",
        "务必", "速办", "倒计时", "最后通知", "过期", "抓紧");

    private static final List<String> CREDENTIAL = List.of(
        "密码", "验证码", "验证身份", "身份验证", "短信验证", "银行卡", "身份证", "支付密码",
        "登录密码", "账号密码", "输入账号", "填写信息", "扫码", "二维码", "点击链接", "点击下方",
        "访问链接", "解冻", "激活账户", "重新登录", "重置密码", "提供验证码", "确认账户");

    private static final List<String> FINANCE = List.of(
        "转账", "汇款", "退款", "中奖", "奖金", "红包", "返现", "刷单", "兼职", "保证金",
        "手续费", "投资", "理财", "收益", "贷款", "额度", "发票", "报销", "补贴", "佣金",
        "充值", "代付", "收款", "钱包", "加密货币");

    private static final List<String> THREAT = List.of(
        "冻结", "封停", "停用", "注销", "起诉", "法律", "公安", "法院", "监管", "异常",
        "违规", "黑名单", "清退", "限制使用", "追责", "封号");

    private static final List<String> MARKETING = List.of(
        "优惠", "促销", "折扣", "特价", "满减", "领取", "免费", "福利", "活动", "新品",
        "秒杀", "会员", "抽奖", "试用");

    private static final Set<String> SHORTENERS = Set.of(
        "bit.ly", "t.cn", "dwz.cn", "goo.gl", "tinyurl.com", "url.cn", "suo.im", "ow.ly",
        "is.gd", "buff.ly", "cutt.ly", "rb.gy", "shorturl.at");

    private static final Set<String> RISKY_TLDS = Set.of(
        "top", "xyz", "tk", "ml", "ga", "cf", "gq", "work", "click", "link", "buzz", "icu",
        "cyou", "shop", "vip", "win", "loan", "date");

    private static final Set<String> EXECUTABLE_EXTENSIONS = Set.of(
        "exe", "scr", "bat", "cmd", "com", "pif", "vbs", "js", "jse", "wsf", "hta", "jar",
        "msi", "ps1", "lnk", "reg", "iso", "img", "apk", "dll", "sh");

    private static final Set<String> MACRO_EXTENSIONS = Set.of("docm", "xlsm", "pptm", "dotm", "xlam");

    private static final Set<String> ARCHIVE_EXTENSIONS = Set.of("zip", "rar", "7z", "gz", "tar");

    private static final Pattern URLS = Pattern.compile(
        "(?i)(?:https?://|www\\.)[^\\s<>\"'\\[\\]（）。，；！？、]+");
    private static final Pattern MD_LINK = Pattern.compile(
        "\\[([^\\[\\]\\r\\n]{1,200})\\]\\([^\\s<>\\[\\]]{1,2048}\\)");
    private static final Pattern HAN_RUN = Pattern.compile("[\\u4e00-\\u9fff]+");
    private static final Pattern LATIN = Pattern.compile("[A-Za-z][A-Za-z0-9_+.-]{2,30}");
    private static final Pattern IPV4 = Pattern.compile("\\d{1,3}(\\.\\d{1,3}){3}");
    private static final Pattern PARTICLE_SPLIT = Pattern.compile("[的了是在和与及或您我你们这那就都也很还]");

    /** Topic and security vocabulary: matches are strong keyword candidates and drive the risk reasons. */
    private static final List<String> LEXICON = List.of(
        "密码", "验证码", "账号", "账户", "登录", "注册", "身份", "认证", "安全", "风险", "冻结",
        "解冻", "停用", "激活", "异常", "诈骗", "钓鱼", "木马", "病毒", "链接", "附件", "短信",
        "扫码", "二维码", "转账", "汇款", "退款", "支付", "银行卡", "余额", "红包", "中奖", "奖金",
        "返现", "优惠券", "折扣", "发票", "报销", "工资", "补贴", "投资", "理财", "贷款", "保证金",
        "手续费", "刷单", "兼职", "佣金", "会议", "项目", "需求", "方案", "合同", "报价", "客户",
        "汇报", "报告", "总结", "计划", "进度", "截止", "提交", "评审", "验收", "测试", "部署",
        "上线", "故障", "维护", "课程", "作业", "实验", "考试", "成绩", "论文", "答辩", "学分",
        "选课", "小组", "讨论", "预习", "复习", "教材", "奖学金", "实习", "社团", "活动", "通知",
        "公告", "提醒", "日程", "报名", "签到", "延期", "安排", "数据库", "服务器", "网络",
        "系统", "接口", "代码", "程序", "算法", "数据", "备份", "配置", "权限", "日志", "邮箱",
        "邮件", "主题", "正文", "附件");

    private static final Set<String> STOP_TERMS = Set.of(
        "我们", "你们", "他们", "这个", "那个", "这些", "那些", "可以", "已经", "因为", "所以",
        "但是", "如果", "然后", "现在", "今天", "明天", "昨天", "大家", "您好", "你好", "谢谢",
        "感谢", "注意", "以下", "以上", "关于", "进行", "通过", "需要", "没有", "什么", "怎么",
        "自己", "以及", "或者", "而且", "还有", "就是", "不是", "一个", "一下", "时候", "问题",
        "情况", "内容", "方式", "要求", "工作", "时间", "学校", "同学", "老师", "尊敬", "亲爱");

    private static final Set<String> STOP_EN = Set.of(
        "the", "and", "for", "you", "your", "with", "this", "that", "from", "are", "was", "were",
        "have", "has", "had", "will", "would", "can", "could", "should", "not", "but", "all",
        "any", "our", "out", "get", "got", "please", "dear", "hello", "thanks", "thank", "mail",
        "email", "http", "https", "www", "com", "campus", "test", "html", "body", "subject");

    /** A whole-message assessment: score, level, category, human-readable reasons and keywords. */
    static Assessment assess(MailMessage message, List<Attachment> files, String localDomain) {
        String subject = message == null || message.subject == null ? "" : message.subject;
        String body = message == null || message.body == null ? "" : message.body;
        String sender = message == null || message.sender == null ? "" : message.sender;
        String domain = senderDomain(sender);
        boolean local = !localDomain.isBlank() && domain.equalsIgnoreCase(localDomain.strip());
        String localPart = localPart(sender);

        LinkedHashMap<String, Integer> reasons = new LinkedHashMap<>();
        Map<String, Integer> categories = new LinkedHashMap<>();
        int score = 0;

        if (!local && SERVICE_LOCAL_PARTS.contains(localPart))
            score += add(reasons, categories, "冒充身份", 8, "发件地址使用 security/admin/support 一类机构服务名称");
        if (!local && IPV4.matcher(domain).matches())
            score += add(reasons, categories, "冒充身份", 25, "发件人域名是 IP 地址，不是正常机构域名");

        String text = subject + "\n" + body;
        int urgency = hits(text, URGENCY);
        if (urgency > 0)
            score += add(reasons, categories, "紧迫胁迫", Math.min(15, 3 * urgency),
                "出现 " + urgency + " 处催促/限时用语（如“立即”“否则”）");
        int credential = hits(text, CREDENTIAL);
        if (credential > 0)
            score += add(reasons, categories, "钓鱼链接", Math.min(24, 6 * credential),
                "出现 " + credential + " 处索要密码、验证码或要求点击登录的用语");
        int finance = hits(text, FINANCE);
        if (finance > 0)
            score += add(reasons, categories, "财务诈骗", Math.min(20, 5 * finance),
                "出现 " + finance + " 处转账、退款、中奖或兼职佣金等资金相关用语");
        int threat = hits(text, THREAT);
        if (threat > 0)
            score += add(reasons, categories, "紧迫胁迫", Math.min(12, 3 * threat),
                "出现 " + threat + " 处冻结、停用或法律追责等威胁用语");
        int marketing = hits(text, MARKETING);
        if (marketing > 0)
            score += add(reasons, categories, "营销推广", Math.min(8, 2 * marketing),
                "出现 " + marketing + " 处促销、领取或免费福利等营销用语");

        List<Link> links = links(body);
        int linkScore = 0;
        LinkedHashSet<String> linkFlags = new LinkedHashSet<>();
        for (Link link : links) {
            for (String flag : link.flags()) {
                linkFlags.add(flag);
                linkScore += linkWeight(flag);
            }
        }
        if (!linkFlags.isEmpty()) {
            linkScore = Math.min(35, linkScore);
            score += add(reasons, categories, "钓鱼链接", linkScore,
                "链接存在风险特征：" + String.join("、", linkFlags));
        }
        if (links.size() > 6)
            score += add(reasons, categories, "钓鱼链接", 5, "正文包含 " + links.size() + " 个网址，明显多于日常邮件");

        boolean dangerousFile = false, macroFile = false, archiveFile = false;
        if (files != null) {
            for (Attachment file : files) {
                String name = file.filename == null ? "" : file.filename.strip().toLowerCase(Locale.ROOT);
                if (isDoubleExtension(name) || EXECUTABLE_EXTENSIONS.contains(extension(name))) dangerousFile = true;
                else if (MACRO_EXTENSIONS.contains(extension(name))) macroFile = true;
                else if (ARCHIVE_EXTENSIONS.contains(extension(name))) archiveFile = true;
            }
        }
        if (dangerousFile) score += add(reasons, categories, "恶意附件", 30, "附件是可执行文件或伪装成文档的可执行文件");
        if (macroFile) score += add(reasons, categories, "恶意附件", 12, "附件是启用宏的 Office 文档");
        if (archiveFile) score += add(reasons, categories, "恶意附件", 6, "附件是压缩包，内容需要另行确认");

        if (subject.isBlank()) score += add(reasons, categories, "正常通信", 2, "邮件没有主题");
        if (local) {
            score = Math.max(0, score - 20);
            reasons.put("发件人是本站 " + localDomain + " 账号（本地邮件减 20 分）", -20);
        }

        score = Math.max(0, Math.min(MAX_SCORE, score));
        String level = score >= PHISHING_THRESHOLD ? "PHISHING" : score >= SUSPICIOUS_THRESHOLD ? "SUSPICIOUS" : "SAFE";
        String category = categories.isEmpty() ? "正常通信" : categories.entrySet().stream()
            .max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse("正常通信");
        List<String> ordered = reasons.entrySet().stream()
            .filter(entry -> entry.getValue() != 0)
            .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
            .map(Map.Entry::getKey).limit(6).toList();
        if (ordered.isEmpty()) ordered = List.of("未命中本地钓鱼、诈骗或恶意附件规则");
        String summary = summary(level, score, category, reasons);
        return new Assessment(level, score, category, summary, ordered, keywords(subject, body, 8));
    }

    /** A conservative one-line verdict; deliberately says "rule baseline", not "model judgement". */
    private static String summary(String level, int score, String category, Map<String, Integer> reasons) {
        if ("PHISHING".equals(level)) {
            String top = reasons.entrySet().stream().filter(e -> e.getValue() > 0)
                .max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse(category);
            return "本地规则判定为疑似钓鱼/诈骗（" + category + "），主要依据：" + top + "。请勿点击链接或提供账号信息。";
        }
        if ("SUSPICIOUS".equals(level))
            return "本地规则发现可疑特征（" + category + "），建议核对发件人与链接后再操作。";
        return "本地规则未发现明显的钓鱼、诈骗或恶意附件特征，仍请留意索要密码或转账的内容。";
    }

    private static int add(Map<String, Integer> reasons, Map<String, Integer> categories,
                           String category, int points, String reason) {
        reasons.merge(reason, points, Integer::sum);
        categories.merge(category, points, Integer::sum);
        return points;
    }

    private static int hits(String text, List<String> terms) {
        int count = 0;
        for (String term : terms) count += countOccurrences(text, term);
        return count;
    }

    private static int countOccurrences(String text, String term) {
        int count = 0, from = 0;
        while ((from = text.indexOf(term, from)) >= 0) { count++; from += term.length(); }
        return count;
    }

    private static int linkWeight(String flag) {
        return switch (flag) {
            case "使用IP地址" -> 22;
            case "国际化域名" -> 18;
            case "带用户信息" -> 16;
            case "短链接" -> 12;
            case "疑似仿冒域名" -> 12;
            case "可疑顶级域" -> 8;
            case "未使用HTTPS" -> 6;
            default -> 0;
        };
    }

    /** URLs found in the stored plain-text body; bounded and never fetched. */
    static List<Link> links(String body) {
        if (body == null || body.isBlank()) return List.of();
        List<Link> result = new ArrayList<>();
        Matcher matcher = URLS.matcher(body);
        while (matcher.find() && result.size() < 20) {
            String raw = matcher.group();
            while (!raw.isEmpty() && ".,;:!?)}]'\"」。，；：！？）】".indexOf(raw.charAt(raw.length() - 1)) >= 0)
                raw = raw.substring(0, raw.length() - 1);
            result.add(inspect(raw));
        }
        return result;
    }

    static Link inspect(String url) {
        String normalized = url.matches("(?i)^www\\..*") ? "https://" + url : url;
        List<String> flags = new ArrayList<>();
        boolean https = normalized.toLowerCase(Locale.ROOT).startsWith("https://");
        String host = "";
        try {
            URI uri = new URI(normalized);
            host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
            if (uri.getRawUserInfo() != null) flags.add("带用户信息");
        } catch (Exception invalid) {
            return new Link(url, "", https, List.of("无法解析"));
        }
        if (host.isBlank()) return new Link(url, host, https, List.of("无法解析"));
        String bare = host.startsWith("www.") ? host.substring(4) : host;
        if (IPV4.matcher(host).matches() || host.startsWith("[") || host.matches("[0-9a-f:]+\\.[0-9a-f:.]+"))
            flags.add("使用IP地址");
        if (host.contains("xn--")) flags.add("国际化域名");
        if (!https) flags.add("未使用HTTPS");
        if (SHORTENERS.contains(bare)) flags.add("短链接");
        String tld = bare.contains(".") ? bare.substring(bare.lastIndexOf('.') + 1) : "";
        if (RISKY_TLDS.contains(tld)) flags.add("可疑顶级域");
        if (lookalike(host)) flags.add("疑似仿冒域名");
        return new Link(url, host, https, flags);
    }

    private static boolean lookalike(String host) {
        String first = host.contains(".") ? host.substring(0, host.indexOf('.')) : host;
        if (first.length() < 5) return false;
        boolean word = first.contains("login") || first.contains("verify") || first.contains("secure")
            || first.contains("account") || first.contains("update") || first.contains("signin")
            || first.contains("auth") || first.contains("bank") || first.contains("wallet");
        boolean noisy = first.contains("-") || first.chars().anyMatch(Character::isDigit);
        return word && noisy;
    }

    static boolean isDoubleExtension(String name) {
        return name.matches(".*\\.(pdf|docx?|xlsx?|pptx?|jpe?g|png|gif|txt|csv)\\.(exe|scr|js|jse|vbs|bat|cmd|com|pif|jar|msi|hta|lnk|ps1|reg|iso|apk)");
    }

    static String extension(String name) {
        int dot = name.lastIndexOf('.');
        return dot < 0 || dot == name.length() - 1 ? "" : name.substring(dot + 1);
    }

    /**
     * Keyword extraction: domain vocabulary first, then Latin terms, then repeated Chinese n-grams.
     * Every candidate is counted in the stored text only; no external dictionary service is called.
     */
    static List<Keyword> keywords(String subject, String body, int limit) {
        int max = Math.max(1, Math.min(12, limit));
        String raw = (subject == null ? "" : subject) + "\n" + (body == null ? "" : body);
        String text = MD_LINK.matcher(raw).replaceAll("$1");
        text = URLS.matcher(text).replaceAll(" ");

        LinkedHashMap<String, Keyword> found = new LinkedHashMap<>();
        for (String term : LEXICON) {
            int count = countOccurrences(text, term);
            if (count > 0) merge(found, new Keyword(term, count, (4 + term.length()) * (1 + 0.6 * (count - 1))));
        }

        Map<String, Integer> latinCounts = new LinkedHashMap<>();
        Map<String, String> latinDisplay = new LinkedHashMap<>();
        Matcher latin = LATIN.matcher(text);
        while (latin.find()) {
            String token = latin.group();
            String key = token.toLowerCase(Locale.ROOT);
            if (STOP_EN.contains(key) || key.matches("[0-9a-f]{8,}")) continue;
            latinCounts.merge(key, 1, Integer::sum);
            latinDisplay.putIfAbsent(key, token);
        }
        for (Map.Entry<String, Integer> entry : latinCounts.entrySet()) {
            String display = latinDisplay.get(entry.getKey());
            double weight = (1 + Math.min(8, entry.getKey().length())) * (1 + 0.5 * (entry.getValue() - 1));
            merge(found, new Keyword(display, entry.getValue(), weight));
        }

        if (found.size() < max) {
            Map<String, Integer> grams = new LinkedHashMap<>();
            Matcher runs = HAN_RUN.matcher(text);
            while (runs.find()) {
                String run = runs.group();
                for (String segment : PARTICLE_SPLIT.split(run)) {
                    if (segment.length() < 2) continue;
                    if (segment.length() <= 6) grams.merge(segment, 1, Integer::sum);
                    for (int size = 2; size <= 4; size++)
                        for (int start = 0; start + size <= segment.length(); start++)
                            grams.merge(segment.substring(start, start + size), 1, Integer::sum);
                }
            }
            grams.entrySet().stream()
                .filter(entry -> entry.getKey().length() >= 2 && entry.getValue() >= 2)
                .filter(entry -> !STOP_TERMS.contains(entry.getKey()))
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                .limit(40)
                .forEach(entry -> merge(found, new Keyword(entry.getKey(), entry.getValue(),
                    (entry.getKey().length() - 1) * (1 + 0.5 * (entry.getValue() - 1)))));
        }

        List<Keyword> ranked = new ArrayList<>(found.values());
        ranked.sort(Comparator.comparingDouble(Keyword::weight).reversed()
            .thenComparing(Comparator.comparingInt((Keyword keyword) -> keyword.term().length()).reversed()));
        List<Keyword> result = new ArrayList<>();
        for (Keyword candidate : ranked) {
            if (result.size() >= max) break;
            boolean covered = result.stream().anyMatch(kept -> kept.term().contains(candidate.term()));
            if (!covered) result.add(candidate);
        }
        return result;
    }

    private static void merge(Map<String, Keyword> found, Keyword keyword) {
        found.merge(keyword.term(), keyword, (left, right) -> left.weight() >= right.weight() ? left : right);
    }

    static String senderDomain(String sender) {
        if (sender == null) return "";
        int at = sender.lastIndexOf('@');
        return at < 0 || at == sender.length() - 1 ? "" : sender.substring(at + 1).strip().toLowerCase(Locale.ROOT);
    }

    static String localPart(String sender) {
        if (sender == null) return "";
        int at = sender.lastIndexOf('@');
        return at <= 0 ? sender.strip().toLowerCase(Locale.ROOT) : sender.substring(0, at).strip().toLowerCase(Locale.ROOT);
    }
}
