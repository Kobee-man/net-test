package edu.mailpractice;

import edu.mailpractice.Domain.*;
import jakarta.activation.DataHandler;
import jakarta.mail.*;
import jakarta.mail.internet.*;
import jakarta.mail.util.ByteArrayDataSource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.util.*;

@Service
public class SubmissionService {
    private final SmtpServer smtp;
    private final MailService mail;
    private final StorageService storage;
    private final DraftService drafts;
    private final Repositories.Jobs jobs;
    private final Repositories.Accounts accounts;
    private final ExternalMailboxService external;
    private final ObjectMapper json;
    public SubmissionService(SmtpServer smtp, MailService mail, StorageService storage, DraftService drafts,
        Repositories.Jobs jobs, Repositories.Accounts accounts, ExternalMailboxService external, ObjectMapper json) {
        this.smtp = smtp; this.mail = mail; this.storage = storage; this.drafts = drafts;
        this.jobs=jobs; this.accounts=accounts; this.external=external; this.json=json;
    }
    @Transactional(rollbackFor=Exception.class)
    public DeliveryJob queue(Account user, String requestId, String recipients, String subject, String body,
        List<String> attachmentIds, String draftId, String inReplyTo) throws Exception {
        return queue(user,requestId,recipients,subject,body,attachmentIds,draftId,inReplyTo,null);
    }
    @Transactional(rollbackFor=Exception.class)
    public DeliveryJob queue(Account user, String requestId, String recipients, String subject, String body,
        List<String> attachmentIds, String draftId, String inReplyTo, Long bindingId) throws Exception {
        if (requestId == null || !requestId.matches("[A-Za-z0-9_-]{8,80}")) throw ApiError.bad("发送请求需要8—80位唯一requestId");
        accounts.lock(user.id).filter(a -> a.active && !a.banned).orElseThrow(ApiError::missing);
        List<Object> fingerprintFields=new ArrayList<>(Arrays.asList(recipients,subject,body,attachmentIds,draftId,inReplyTo));
        if (bindingId!=null) fingerprintFields.add(bindingId);
        String fingerprint=AuthService.hash(json.writeValueAsString(fingerprintFields));
        Optional<DeliveryJob> old=jobs.findByAccountIdAndRequestId(user.id,requestId);
        if (old.isPresent()) {
            if (!old.get().payloadHash.equals(fingerprint)) throw new ApiError(409,"同一请求号不能用于不同内容");
            return old.get();
        }
        List<String> targets = Arrays.stream(recipients.split("[,;，；\\s]+")).filter(s -> !s.isBlank())
            .map(s -> s.contains("@") ? ExternalMailboxService.address(s) : mail.recipient(s).email).distinct().toList();
        if (targets.isEmpty() || targets.size() > 20) throw ApiError.bad("请填写1—20个收件地址");
        boolean remote=targets.stream().anyMatch(s -> !s.endsWith("@"+user.email.split("@")[1]));
        if (remote && targets.stream().anyMatch(s -> s.endsWith("@"+user.email.split("@")[1]))) throw ApiError.bad("请将本地与外部收件人分开发送");
        if (!remote) targets.forEach(mail::recipient);
        String from=remote ? (bindingId==null ? external.binding(user.id).orElseThrow(() -> ApiError.bad("请先在账户设置绑定外部邮箱")) : external.own(user.id,bindingId)).email : user.email;
        if (draftId != null && !draftId.isBlank()) drafts.own(user.id, draftId);
        List<Attachment> files = attachmentIds.stream().distinct().map(id -> storage.ownedPending(user.id, id)).toList();
        for (Attachment file : files) if (file.draftId != null && !file.draftId.equals(draftId))
            throw ApiError.bad("附件关联其他草稿，请从原草稿发送或重新上传");
        if (files.size() > 10 || files.stream().mapToLong(a -> a.fileSize).sum() > 10 * 1024 * 1024)
            throw ApiError.bad("每封邮件最多10个附件，合计不超过10MB");
        Properties properties = new Properties();
        properties.setProperty("mail.smtp.localhost", "localhost");
        properties.setProperty("mail.smtp.host", "127.0.0.1"); properties.setProperty("mail.smtp.port", Integer.toString(smtp.port()));
        properties.setProperty("mail.smtp.auth", "true"); properties.setProperty("mail.smtp.auth.mechanisms", "PLAIN LOGIN");
        properties.setProperty("mail.smtp.connectiontimeout", "5000"); properties.setProperty("mail.smtp.timeout", "60000");
        properties.setProperty("mail.smtp.writetimeout", "60000");
        Session session = Session.getInstance(properties);
        MimeMessage message = new MimeMessage(session);
        message.setFrom(new InternetAddress(from, user.displayName, "UTF-8"));
        for (String target : targets) message.addRecipient(Message.RecipientType.TO, new InternetAddress(target));
        message.setSubject(subject.isBlank() ? "（无主题）" : subject, "UTF-8");
        if (inReplyTo != null && !inReplyTo.isBlank()) {
            if (inReplyTo.length() > 1000 || !inReplyTo.matches("<[^\\s<>]+@[^\\s<>]+>")) throw ApiError.bad("回复标识格式不正确");
            message.setHeader("In-Reply-To", inReplyTo);
        }
        MimeMultipart alternative=new MimeMultipart("alternative");
        MimeBodyPart text=new MimeBodyPart(); text.setText(body,"UTF-8"); alternative.addBodyPart(text);
        MimeBodyPart html=new MimeBodyPart(); html.setContent(MailLinks.html(body),"text/html; charset=UTF-8"); alternative.addBodyPart(html);
        MimeBodyPart content=new MimeBodyPart(); content.setContent(alternative);
        MimeMultipart parts = new MimeMultipart(); parts.addBodyPart(content);
        for (Attachment a : files) {
            MimeBodyPart file = new MimeBodyPart(); file.setDataHandler(new DataHandler(new ByteArrayDataSource(storage.bytes(a), a.mediaType)));
            // text/* defaults to 7bit/quoted-printable, which can canonicalize LF to CRLF.
            // Attachments are opaque bytes, so force base64 for every content type.
            file.setHeader("Content-Transfer-Encoding","base64");
            file.setFileName(a.filename); file.setDisposition(Part.ATTACHMENT); parts.addBodyPart(file);
        }
        DeliveryJob job=new DeliveryJob();
        message.setContent(parts); message.setSentDate(new Date()); message.saveChanges();
        message.setHeader("Message-ID","<"+job.id+"@"+from.split("@")[1]+">");
        ByteArrayOutputStream out=new ByteArrayOutputStream(); message.writeTo(out);
        if (out.size() > SmtpServer.MAX_MESSAGE) throw ApiError.bad("编码后的邮件超过16MB，请减少正文或附件");
        job.accountId=user.id; job.requestId=requestId; job.payloadHash=fingerprint;
        job.recipients=String.join(",",targets); job.subject=message.getSubject(); job.mime=out.toByteArray(); job.external=remote; job.sender=from;
        jobs.saveAndFlush(job);
        drafts.finishSubmission(user.id, draftId, files);
        return job;
    }
}
