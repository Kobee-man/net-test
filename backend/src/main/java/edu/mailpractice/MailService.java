package edu.mailpractice;

import edu.mailpractice.Domain.*;
import jakarta.mail.*;
import jakarta.mail.internet.*;
import org.springframework.data.domain.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.io.*;
import java.time.*;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class MailService {
    private final Repositories.Accounts accounts;
    private final Repositories.Messages messages;
    private final Repositories.Entries entries;
    private final Repositories.Attachments attachments;
    private final Repositories.Drafts drafts;
    private final Repositories.AiAnalyses analyses;
    private final StorageService storage;
    private final AuthService auth;
    public MailService(Repositories.Accounts accounts, Repositories.Messages messages,
        Repositories.Entries entries, Repositories.Attachments attachments, Repositories.Drafts drafts,
        Repositories.AiAnalyses analyses, StorageService storage, AuthService auth) {
        this.accounts = accounts; this.messages = messages; this.entries = entries;
        this.attachments = attachments; this.drafts = drafts; this.analyses = analyses;
        this.storage = storage; this.auth = auth;
    }
    public Account recipient(String email) {
        return accounts.findByEmail(auth.address(email)).filter(a -> a.active && !a.banned)
            .orElseThrow(() -> ApiError.bad("收件账户不存在或已停用"));
    }
    @Transactional(rollbackFor = Exception.class)
    public void deliver(Long senderId, String sender, List<String> recipients, byte[] raw) throws Exception {
        deliverLocal(senderId, sender, recipients, raw, null);
    }
    @Transactional(rollbackFor = Exception.class)
    public void deliverLocal(Long senderId, String sender, List<String> recipients, byte[] raw, String key) throws Exception {
        accounts.lock(senderId).orElseThrow(ApiError::missing);
        if (key != null && messages.existsByDeliveryKey(key)) return;
        Account source = accounts.findById(senderId).filter(a -> a.active && !a.banned).orElseThrow(ApiError::missing);
        if (!source.email.equals(sender)) throw ApiError.bad("发件身份不匹配");
        List<Account> targets = recipients.stream().distinct().map(this::recipient).toList();
        MimeMessage mime = new MimeMessage(Session.getInstance(new Properties()), new ByteArrayInputStream(raw));
        Address[] headers = mime.getFrom();
        if (headers == null || headers.length != 1 || !(headers[0] instanceof InternetAddress from)
            || !sender.equalsIgnoreCase(from.getAddress())) throw ApiError.bad("From头与认证发件人不一致");
        Instant when = resolveMailDate(sentDate(mime), null);
        MailMessage m = ingest(senderId, sender, targets.stream().map(a -> a.email).collect(Collectors.joining(",")), mime, key, when);
        for (Account target : targets) addEntry(target.id, m.id, "INBOX", false, when);
        addEntry(senderId, m.id, "SENT", true, when);
        entries.flush(); attachments.flush();
    }
    @Transactional(rollbackFor = Exception.class)
    public boolean importExternal(Long uid, String recipients, byte[] raw, String key, boolean sent) throws Exception {
        return importExternal(uid, recipients, raw, key, sent, null);
    }
    /**
     * Stores one remote message. {@code internalDate} is the remote receipt time (IMAP INTERNALDATE) and is null when
     * the caller cannot supply one. Inbox ordering uses the returned timestamp, so it must never be the moment the
     * import ran — otherwise one batch gives every message the same time and the order is decided by import order.
     */
    @Transactional(rollbackFor = Exception.class)
    public boolean importExternal(Long uid, String recipients, byte[] raw, String key, boolean sent, Instant internalDate) throws Exception {
        accounts.lock(uid).filter(a -> a.active && !a.banned).orElseThrow(ApiError::missing);
        if (messages.existsByDeliveryKey(key)) return false;
        MimeMessage mime = new MimeMessage(Session.getInstance(new Properties()), new ByteArrayInputStream(raw));
        Address[] from = mime.getFrom();
        String sender = from != null && from.length > 0 && from[0] instanceof InternetAddress address ? address.getAddress() : "unknown@invalid";
        if (sender.length() > 254) throw ApiError.bad("外部发件地址过长");
        Instant when = resolveMailDate(sentDate(mime), internalDate);
        MailMessage m = ingest(uid, sender, recipients, mime, key, when);
        addEntry(uid, m.id, sent ? "SENT" : "INBOX", sent, when);
        entries.flush(); attachments.flush(); return true;
    }
    /**
     * The Date header first, because that is the timestamp the original mailbox and other clients show; the remote
     * receipt time is the fallback for messages that carry no usable header. A future timestamp would pin a message
     * above newer mail forever, so it is clamped to now.
     */
    static Instant resolveMailDate(Date header, Instant internalDate) {
        Instant now = Instant.now();
        Instant value = header != null ? header.toInstant() : internalDate != null ? internalDate : now;
        return value.isAfter(now.plus(Duration.ofDays(1))) ? now : value;
    }
    static Date sentDate(MimeMessage mime) {
        try { return mime.getSentDate(); } catch (Exception unparsable) { return null; }
    }
    private MailMessage ingest(Long owner, String sender, String recipients, MimeMessage mime, String key, Instant when) throws Exception {
        MailMessage m = new MailMessage(); m.sender = sender; m.recipients = recipients; m.deliveryKey = key;
        m.receivedAt = when;
        m.subject = mime.getSubject() == null ? "（无主题）" : mime.getSubject();
        if (m.subject.length() > 300) throw ApiError.bad("主题不能超过300字符");
        String[] replyHeader = mime.getHeader("In-Reply-To");
        m.inReplyTo = replyHeader == null ? null : replyHeader[0].substring(0, Math.min(1000, replyHeader[0].length()));
        String rfcId = mime.getMessageID();
        m.rfcMessageId = rfcId == null || rfcId.length() > 1000 ? "<" + m.id + "@" + auth.domain() + ">" : rfcId;
        ParsedMail parsed = new ParsedMail(); parsePart(mime, parsed, 0);
        m.body = parsed.text.toString();
        if (m.body.length() > 1_000_000) throw ApiError.bad("正文过长");
        m.preview = m.body.substring(0, Math.min(130, m.body.length())).replace('\n', ' ');
        messages.save(m);
        for (ParsedFile file : parsed.files) storage.store(owner, m.id, file.name, file.type, file.bytes);
        return m;
    }
    private void addEntry(Long uid, String messageId, String folder, boolean read, Instant when) {
        MailboxEntry e = new MailboxEntry(); e.accountId = uid; e.messageId = messageId;
        e.folder = folder; e.originalFolder = folder; e.isRead = read; e.createdAt = when; entries.save(e);
    }
    private void parsePart(Part part, ParsedMail result, int depth) throws Exception {
        if (depth > 12) throw ApiError.bad("MIME嵌套过深");
        if (result.files.size() >= 20) throw ApiError.bad("附件过多");
        if (Part.ATTACHMENT.equalsIgnoreCase(part.getDisposition()) || part.getFileName() != null) {
            byte[] content;
            try (InputStream input = part.getInputStream()) { content = input.readNBytes((int) StorageService.MAX_FILE + 1); }
            if (content.length > StorageService.MAX_FILE) throw ApiError.bad("单个附件不能超过10MB");
            result.files.add(new ParsedFile(part.getFileName(), part.getContentType(), content)); return;
        }
        if (part.isMimeType("multipart/alternative")) {
            Multipart multi = (Multipart) part.getContent();
            for (int i = 0; i < multi.getCount(); i++) if (multi.getBodyPart(i).isMimeType("text/plain")) {
                parsePart(multi.getBodyPart(i), result, depth + 1); return;
            }
            if (multi.getCount() > 0) parsePart(multi.getBodyPart(multi.getCount() - 1), result, depth + 1);
        } else if (part.isMimeType("multipart/*")) {
            Multipart multi = (Multipart) part.getContent();
            for (int i = 0; i < multi.getCount(); i++) parsePart(multi.getBodyPart(i), result, depth + 1);
        } else if (part.isMimeType("text/plain")) {
            result.text.append(part.getContent().toString()).append('\n');
        } else if (part.isMimeType("text/html")) {
            result.text.append(MailLinks.plainFromHtml(part.getContent().toString())).append('\n');
        }
    }
    private static class ParsedMail { final StringBuilder text = new StringBuilder(); final List<ParsedFile> files = new ArrayList<>(); }
    private record ParsedFile(String name, String type, byte[] bytes) {}

    public Map<String, Object> list(Long uid, String folder, String q, String sender, Instant after, Instant before, int page) {
        if (!Set.of("INBOX", "SENT", "TRASH", "STARRED").contains(folder)) throw ApiError.bad("未知文件夹");
        if (q.length() > 100 || sender.length() > 254) throw ApiError.bad("搜索条件过长");
        if (page < 0 || page > 1000) throw ApiError.bad("页码超出范围");
        Pageable paging = PageRequest.of(page, 25,
            Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id")));
        Page<MailboxEntry> result = !folder.equals("STARRED") && q.isEmpty() && sender.isEmpty() && after == null && before == null
            ? entries.findByAccountIdAndFolder(uid, folder, paging)
            : entries.search(uid, folder.equals("STARRED") ? null : folder,
            folder.equals("STARRED"), q, sender, after, before, paging);
        Map<String, Repositories.Messages.Summary> content = messages.findSummaryByIdIn(result.stream().map(e -> e.messageId).toList())
            .stream().collect(Collectors.toMap(Repositories.Messages.Summary::getId, m -> m));
        List<String> pageIds = result.stream().map(e -> e.messageId).toList();
        Map<String, String> risk = pageIds.isEmpty() ? Map.of()
            : analyses.findByAccountIdAndMessageIdIn(uid, pageIds).stream()
                .collect(Collectors.toMap(a -> a.messageId, a -> a.riskLevel));
        return Map.of("items", result.stream().map(e -> summary(e, content.get(e.messageId), risk.get(e.messageId))).toList(),
            "total", result.getTotalElements(), "pages", result.getTotalPages(), "page", result.getNumber());
    }
    private MailboxEntry own(Long uid, Long id) {
        return entries.findById(id).filter(e -> e.accountId.equals(uid)).orElseThrow(ApiError::missing);
    }
    @Transactional
    public Map<String, Object> detail(Long uid, Long id) {
        MailboxEntry e = own(uid, id); e.isRead = true; entries.save(e);
        MailMessage m = messages.findById(e.messageId).orElseThrow(ApiError::missing);
        Map<String, Object> data = view(e, m); data.put("body", m.body);
        data.put("attachments", attachments.findByMessageId(m.id).stream().map(storage::view).toList());
        data.put("inReplyTo", m.inReplyTo); data.put("rfcMessageId", m.rfcMessageId); return data;
    }
    @Transactional
    public void update(Long uid, Long id, Boolean read, Boolean starred, String action) {
        MailboxEntry e = own(uid, id);
        if (read != null) e.isRead = read; if (starred != null) e.starred = starred;
        if ("trash".equals(action) && !e.folder.equals("TRASH")) { e.previousFolder = e.folder; e.folder = "TRASH"; }
        if ("restore".equals(action) && e.folder.equals("TRASH")) e.folder = e.previousFolder == null ? "INBOX" : e.previousFolder;
        entries.save(e);
    }
    public Map<String, Object> counts(Long uid) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (String folder : List.of("INBOX", "SENT", "TRASH")) result.put(folder, 0L);
        for (var count : entries.folderCounts(uid)) result.put(count.getFolder(), count.getTotal());
        result.put("STARRED", entries.countByAccountIdAndStarredTrueAndFolderNot(uid, "TRASH"));
        result.put("unread", entries.countByAccountIdAndFolderAndIsReadFalse(uid, "INBOX"));
        result.put("DRAFTS", drafts.countByAccountId(uid)); return result;
    }
    private Map<String, Object> summary(MailboxEntry e, Repositories.Messages.Summary m, String riskLevel) {
        Map<String, Object> v = new LinkedHashMap<>(); v.put("id", e.id); v.put("messageId", m.getId());
        v.put("sender", m.getSender()); v.put("recipients", m.getRecipients()); v.put("subject", m.getSubject());
        v.put("preview", m.getPreview() == null ? "" : m.getPreview()); v.put("receivedAt", m.getReceivedAt());
        v.put("read", e.isRead); v.put("starred", e.starred); v.put("folder", e.folder);
        if (riskLevel != null) v.put("riskLevel", riskLevel);
        return v;
    }
    private Map<String, Object> view(MailboxEntry e, MailMessage m) {
        Map<String, Object> v = new LinkedHashMap<>(); v.put("id", e.id); v.put("messageId", m.id);
        v.put("sender", m.sender); v.put("recipients", m.recipients); v.put("subject", m.subject);
        v.put("preview", m.body.substring(0, Math.min(130, m.body.length())).replace('\n', ' '));
        v.put("receivedAt", m.receivedAt); v.put("read", e.isRead); v.put("starred", e.starred); v.put("folder", e.folder);
        return v;
    }
}
