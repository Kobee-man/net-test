package edu.mailpractice;

import com.fasterxml.jackson.databind.*;
import edu.mailpractice.Domain.*;
import jakarta.mail.*;
import jakarta.mail.internet.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.*;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
    "spring.datasource.url=jdbc:h2:mem:mailtest;DB_CLOSE_DELAY=-1", "spring.jpa.hibernate.ddl-auto=create-drop", "mail-system.smtp.port=0",
    "spring.jpa.properties.hibernate.session_factory.statement_inspector=edu.mailpractice.MailSystemIntegrationTest$SqlCapture"})
class MailSystemIntegrationTest {
    public static class SqlCapture implements org.hibernate.resource.jdbc.spi.StatementInspector {
        static final ThreadLocal<List<String>> SQL=ThreadLocal.withInitial(ArrayList::new);
        public String inspect(String sql) { SQL.get().add(sql); return sql; }
    }
    static final Path FILES;
    static { try { FILES = Files.createTempDirectory("mailpractice-test-"); } catch (IOException e) { throw new ExceptionInInitializerError(e); } }
    @DynamicPropertySource static void properties(DynamicPropertyRegistry registry) { registry.add("mail-system.storage", FILES::toString); }
    @LocalServerPort int port;
    @Autowired AuthService auth;
    @Autowired SmtpServer smtp;
    @Autowired MailService mail;
    @Autowired StorageService storage;
    @Autowired Repositories.Accounts accounts;
    @Autowired Repositories.Attachments attachments;
    @Autowired ObjectMapper json;
    @Autowired Repositories.Jobs jobs;
    @Autowired DeliveryService delivery;
    @Autowired SubmissionService submission;
    @Autowired DraftService drafts;
    final HttpClient http = HttpClient.newHttpClient();
    final String password = "Practice-Only-4826";
    Account user(String prefix) { return auth.create(prefix + UUID.randomUUID().toString().substring(0,8), prefix, password, "USER"); }

    @Test void namedLinksAndAttachmentsSurviveDraftMimeSubmissionAndDownloadWithOwnership() throws Exception {
        Account a=user("linksender"),b=user("linkreader"),outsider=user("linkoutsider");
        byte[] bytes="text attachment\nLF must stay LF\n".getBytes(StandardCharsets.UTF_8);
        Attachment file=storage.store(a.id,null,"中文附件.txt","text/plain",bytes);
        Attachment removed=storage.store(a.id,null,"移除.txt","text/plain",new byte[]{1,2});
        String body="查看[课程主页](https://example.org/course?a=1&b=2)\n直接网址 https://example.net/path\n<script>不能执行</script>";
        Map<String,Object> draft=drafts.save(a.id,null,b.email,"附件与链接",body,List.of(file.id,removed.id));
        storage.deletePending(a.id,removed.id);
        assertThat(Files.exists(storage.path(removed))).isFalse();
        assertThatThrownBy(() -> storage.accessible(a.id,removed.id)).isInstanceOf(ApiError.class);
        assertThatThrownBy(() -> storage.accessible(outsider.id,file.id)).isInstanceOf(ApiError.class);
        DeliveryJob job=submission.queue(a,UUID.randomUUID().toString(),b.email,"附件与链接",body,List.of(file.id),(String)draft.get("id"),null);
        MimeMessage mime=new MimeMessage(Session.getInstance(new Properties()),new ByteArrayInputStream(job.mime));
        Multipart mixed=(Multipart)mime.getContent(); Multipart alternative=(Multipart)mixed.getBodyPart(0).getContent();
        assertThat(alternative.getBodyPart(0).isMimeType("text/plain")).isTrue();
        assertThat(alternative.getBodyPart(0).getContent().toString().replace("\r\n","\n")).contains(body);
        var html=org.jsoup.Jsoup.parse(alternative.getBodyPart(1).getContent().toString());
        assertThat(html.select("a")).hasSize(2); assertThat(html.select("script")).isEmpty();
        assertThat(html.select("a").get(0).text()).isEqualTo("课程主页");
        assertThat(mixed.getBodyPart(1).getInputStream().readAllBytes()).containsExactly(bytes);
        assertThat(mixed.getBodyPart(1).getHeader("Content-Transfer-Encoding")[0]).isEqualTo("base64");
        delivery.send(job.id); assertThat(jobs.findById(job.id).orElseThrow().status).isEqualTo("DELIVERED");
        var summary=(Map<?,?>)((List<?>)mail.list(b.id,"INBOX","","",null,null,0).get("items")).get(0);
        var detail=mail.detail(b.id,(Long)summary.get("id")); assertThat(detail.get("body").toString().replace("\r\n","\n")).contains(body);
        var received=(Map<?,?>)((List<?>)detail.get("attachments")).get(0);
        Attachment saved=storage.accessible(b.id,(String)received.get("id"));
        assertThat(storage.bytes(saved)).containsExactly(bytes);
        assertThatThrownBy(() -> storage.accessible(outsider.id,saved.id)).isInstanceOf(ApiError.class);
        assertThat(drafts.list(a.id)).isEmpty();
    }
    @Test void htmlOnlyIncomingMailKeepsLinksAndAttachmentsWithoutActiveHtml() throws Exception {
        Account a=user("htmlsender"),b=user("htmlreader");
        MimeMessage incoming=new MimeMessage(Session.getInstance(new Properties())); incoming.setFrom(a.email); incoming.setRecipients(Message.RecipientType.TO,b.email); incoming.setSubject("HTML来信");
        MimeMultipart mixed=new MimeMultipart(); MimeBodyPart html=new MimeBodyPart();
        html.setContent("<p>查看<a href='https://example.org/doc?a=1&amp;b=2'>资料</a></p><script>alert(1)</script><img src='https://tracking.invalid/pixel'><a href='javascript:alert(1)'>不可点击</a>","text/html; charset=UTF-8");mixed.addBodyPart(html);
        MimeBodyPart file=new MimeBodyPart(); file.setText("附件仍保留","UTF-8");file.setFileName("说明.txt");file.setDisposition(Part.ATTACHMENT);mixed.addBodyPart(file);incoming.setContent(mixed);incoming.saveChanges();
        ByteArrayOutputStream out=new ByteArrayOutputStream();incoming.writeTo(out);mail.deliver(a.id,a.email,List.of(b.email),out.toByteArray());
        var summary=(Map<?,?>)((List<?>)mail.list(b.id,"INBOX","","",null,null,0).get("items")).get(0);
        var detail=mail.detail(b.id,(Long)summary.get("id"));
        assertThat(detail.get("body").toString()).contains("[资料](https://example.org/doc?a=1&b=2)").doesNotContain("<script>","alert(1)","tracking.invalid","javascript:");
        assertThat((List<?>)detail.get("attachments")).hasSize(1);
    }
    @Test void draftsEnforceTotalAttachmentSizeAndCountBeforeSaving() throws Exception {
        Account user=user("draftlimits"); var files=new ArrayList<String>();
        for (int i=0;i<11;i++) files.add(storage.store(user.id,null,"small"+i+".txt","text/plain",new byte[]{1}).id);
        assertThatThrownBy(() -> drafts.save(user.id,null,"","","",files)).isInstanceOf(ApiError.class);
        Attachment big=storage.store(user.id,null,"tenmb.bin","application/octet-stream",new byte[(int)StorageService.MAX_FILE]);
        assertThatThrownBy(() -> drafts.save(user.id,null,"","","",List.of(big.id,files.get(0)))).isInstanceOf(ApiError.class);
        assertThat(drafts.list(user.id)).isEmpty();
    }

    @Test void independentSmtpClientDeliversChineseAndDotLinesToMultipleRecipients() throws Exception {
        Account a = user("sender"), b = user("reader"), c = user("copy");
        Properties props = new Properties(); props.setProperty("mail.smtp.auth", "true");
        Session session = Session.getInstance(props);
        MimeMessage m = new MimeMessage(session); m.setFrom(a.email);
        m.setRecipients(Message.RecipientType.TO, b.email + "," + c.email);
        m.setSubject("中文协议测试", "UTF-8"); m.setText("正文第一行\r\n.\r\n..开头\r\n最后一行", "UTF-8"); m.saveChanges();
        try (Transport transport = session.getTransport("smtp")) {
            transport.connect("127.0.0.1", smtp.port(), a.email, password); transport.sendMessage(m, m.getAllRecipients());
        }
        JsonNode inbox = request("GET", "/mail", auth.newSession(b), null, 200);
        assertThat(inbox.path("total").asInt()).isEqualTo(1);
        JsonNode detail = request("GET", "/mail/" + inbox.path("items").get(0).path("id").asLong(), auth.newSession(b), null, 200);
        assertThat(detail.path("body").asText()).contains(".\r\n..开头");
        assertThat(detail.path("subject").asText()).isEqualTo("中文协议测试");
        assertThat(mail.counts(c.id).get("INBOX")).isEqualTo(1L);
        assertThat(mail.counts(a.id).get("SENT")).isEqualTo(1L);
    }

    @Test void smtpRejectsWrongSequenceForgeryUnknownRecipientsAndResetsTransactions() throws Exception {
        Account a = user("protocol"), b = user("target");
        try (Socket socket = new Socket("127.0.0.1", smtp.port())) {
            socket.setSoTimeout(3000);
            BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
            OutputStream out = socket.getOutputStream(); assertThat(in.readLine()).startsWith("220");
            command(out, in, "DATA", "503"); command(out, in, "MAIL FROM:<" + a.email + ">", "503");
            command(out, in, "HELO test", "250"); command(out, in, "MAIL FROM:<" + a.email + ">", "530");
            String plain = Base64.getEncoder().encodeToString(("\0" + a.email + "\0" + password).getBytes(StandardCharsets.UTF_8));
            command(out, in, "AUTH PLAIN " + plain, "235");
            command(out, in, "MAIL FROM:<" + b.email + ">", "553");
            command(out, in, "MAIL FROM:<" + a.email + ">", "250");
            command(out, in, "RCPT TO:<nobody@campus.test>", "550");
            command(out, in, "RCPT TO:<" + b.email + ">", "250"); command(out, in, "RSET", "250"); command(out, in, "DATA", "503");
            for (int i = 0; i < 2; i++) {
                command(out, in, "MAIL FROM:<" + a.email + ">", "250");
                command(out, in, "RCPT TO:<" + b.email + ">", "250"); command(out, in, "DATA", "354");
                command(out, in, "From: " + a.email + "\r\nTo: " + b.email + "\r\nSubject: sequential\r\n\r\nbody\r\n.", "250");
            }
            command(out, in, "QUIT", "221");
        }
        assertThat(mail.counts(b.id).get("INBOX")).isEqualTo(2L);
    }

    @Test void webSubmissionAttachmentOwnershipDraftsAndMailboxIsolation() throws Exception {
        Account a = user("web"), b = user("inbox"), c = user("outsider");
        String ta = auth.newSession(a), tb = auth.newSession(b), tc = auth.newSession(c);
        byte[] content = "附件校验内容\n".getBytes(StandardCharsets.UTF_8);
        Attachment file = storage.store(a.id, null, "实验说明.txt", "text/plain", content);
        Map<String, Object> input = new LinkedHashMap<>(Map.of("recipients", b.email, "subject", "网络实践草稿",
            "body", "中文邮件正文", "attachmentIds", List.of(file.id)));
        JsonNode draft = request("POST", "/drafts", ta, input, 200); input.put("draftId", draft.path("id").asText());
        assertThat(request("GET", "/drafts", ta, null, 200).size()).isEqualTo(1);
        request("GET", "/attachments/" + file.id, tc, null, 404);
        request("POST", "/mail/send", ta, input, 200);
        assertThat(request("GET", "/drafts", ta, null, 200).size()).isZero();
        JsonNode bi = request("GET", "/mail", tb, null, 200).path("items").get(0);
        String id = bi.path("id").asText();
        request("GET", "/mail/" + id, tc, null, 404);
        JsonNode detail = request("GET", "/mail/" + id, tb, null, 200);
        String attachmentId = detail.path("attachments").get(0).path("id").asText();
        String replyId = detail.path("rfcMessageId").asText();
        request("POST", "/mail/send", tb, Map.of("recipients", a.email, "subject", "回复：网络实践草稿", "body", "收到",
            "attachmentIds", List.of(), "inReplyTo", replyId), 200);
        JsonNode responseInbox = request("GET", "/mail", ta, null, 200).path("items").get(0);
        assertThat(request("GET", "/mail/" + responseInbox.path("id").asLong(), ta, null, 200).path("inReplyTo").asText()).isEqualTo(replyId);
        HttpResponse<byte[]> download = http.send(HttpRequest.newBuilder(uri("/attachments/" + attachmentId))
            .header("Authorization", "Bearer " + tb).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
        assertThat(download.statusCode()).isEqualTo(200); assertThat(download.body()).isEqualTo(content);
        request("GET", "/attachments/" + attachmentId, tc, null, 404);
        String senderEntry = request("GET", "/mail?folder=SENT", ta, null, 200).path("items").get(0).path("id").asText();
        request("PATCH", "/mail/" + senderEntry, ta, Map.of("action", "trash"), 200);
        assertThat(request("GET", "/mail", tb, null, 200).path("total").asInt()).isEqualTo(1);
        request("PATCH", "/mail/" + id, tb, Map.of("starred", true), 200);
        assertThat(request("GET", "/mail?folder=STARRED&q=" + URLEncoder.encode("中文", StandardCharsets.UTF_8), tb, null, 200).path("total").asInt()).isEqualTo(1);
        assertThat(request("GET", "/mail?q=" + URLEncoder.encode("中文", StandardCharsets.UTF_8), tc, null, 200).path("total").asInt()).isZero();
    }

    @Test void contactsArePrivateAndSessionsRevokeAfterPasswordChange() throws Exception {
        Account a = user("contact"), b = user("private"); String ta = auth.newSession(a), tb = auth.newSession(b);
        JsonNode contact = request("POST", "/contacts", ta, Map.of("name", "陈宁", "email", b.email), 200);
        assertThat(request("GET", "/contacts?q=" + URLEncoder.encode("陈", StandardCharsets.UTF_8), ta, null, 200).size()).isEqualTo(1);
        assertThat(request("GET", "/contacts", tb, null, 200).size()).isZero();
        request("DELETE", "/contacts/" + contact.path("id").asText(), tb, null, 404);
        request("POST", "/me/password", ta, Map.of("currentPassword", password, "newPassword", "Changed-Password-4826"), 200);
        request("GET", "/me", ta, null, 401);
        assertThat(auth.passwordLogin(a.email, "Changed-Password-4826").id).isEqualTo(a.id);
        assertThat(accounts.findById(a.id).orElseThrow().passwordHash).startsWith("$2a$").doesNotContain(password);
    }
    @Test void fileWriteFailureRollsBackMailAndDoesNotAcknowledgeSuccess() throws Exception {
        Account a = user("failure"), b = user("rollback");
        MimeMessage message = new MimeMessage(Session.getInstance(new Properties()));
        message.setFrom(a.email); message.setRecipients(Message.RecipientType.TO, b.email);
        message.setSubject("rollback"); MimeMultipart parts = new MimeMultipart();
        MimeBodyPart text = new MimeBodyPart(); text.setText("body"); parts.addBodyPart(text);
        MimeBodyPart file = new MimeBodyPart(); file.setFileName("proof.txt"); file.setText("attachment");
        file.setDisposition(Part.ATTACHMENT); parts.addBodyPart(file); message.setContent(parts); message.saveChanges();
        ByteArrayOutputStream raw = new ByteArrayOutputStream(); message.writeTo(raw);
        Path moved = FILES.resolveSibling(FILES.getFileName() + "-temporarily-moved");
        Files.move(FILES, moved); Files.createFile(FILES);
        try {
            assertThatThrownBy(() -> mail.deliver(a.id, a.email, List.of(b.email), raw.toByteArray())).isInstanceOf(IOException.class);
        } finally { Files.delete(FILES); Files.move(moved, FILES); }
        assertThat(mail.counts(a.id).get("SENT")).isEqualTo(0L);
        assertThat(mail.counts(b.id).get("INBOX")).isEqualTo(0L);
    }
    @Test void ordinaryAccountCannotManageOtherAccountsAndLogoutRevokesToken() throws Exception {
        Account a = user("permissions"); String token = auth.newSession(a);
        request("GET", "/admin/accounts", token, null, 403);
        request("POST", "/auth/logout", token, Map.of(), 200);
        request("GET", "/me", token, null, 401);
        request("GET", "/mail", null, null, 401);
    }
    @Test void selfAddressedMailCanTrashBothInboxAndSentEntriesIndependently() throws Exception {
        Account self = user("self"); String token = auth.newSession(self);
        request("POST", "/mail/send", token, Map.of("recipients", self.email, "subject", "self", "body", "self", "attachmentIds", List.of()), 200);
        String inboxId = request("GET", "/mail", token, null, 200).path("items").get(0).path("id").asText();
        String sentId = request("GET", "/mail?folder=SENT", token, null, 200).path("items").get(0).path("id").asText();
        request("PATCH", "/mail/" + inboxId, token, Map.of("action", "trash"), 200);
        request("PATCH", "/mail/" + sentId, token, Map.of("action", "trash"), 200);
        assertThat(request("GET", "/mail?folder=TRASH", token, null, 200).path("total").asInt()).isEqualTo(2);
        request("PATCH", "/mail/" + inboxId, token, Map.of("action", "restore"), 200);
        assertThat(request("GET", "/mail", token, null, 200).path("total").asInt()).isEqualTo(1);
    }
    @Test void repeatedRequestAndCrashAfterCommitNeverDuplicateLocalDelivery() throws Exception {
        Account a=user("retry"), b=user("target"); String token=auth.newSession(a);
        Map<String,Object> input=new HashMap<>(Map.of("recipients",b.email,"subject","可靠投递","body","内容","attachmentIds",List.of(),"requestId",UUID.randomUUID().toString()));
        JsonNode first=request("POST","/mail/send",token,input,200);
        JsonNode replay=request("POST","/mail/send",token,input,200);
        assertThat(replay.path("id")).isEqualTo(first.path("id"));
        assertThat(mail.counts(b.id).get("INBOX")).isEqualTo(1L);
        input.put("body","更改内容"); request("POST","/mail/send",token,input,409);
        DeliveryJob job=jobs.findById(first.path("id").asText()).orElseThrow();
        // Simulate loss of acknowledgement after the local inbox transaction committed.
        job.status="SENDING"; job.updatedAt=java.time.Instant.now().minusSeconds(600); jobs.save(job);
        delivery.retry();
        assertThat(jobs.findById(job.id).orElseThrow().status).isEqualTo("DELIVERED");
        assertThat(mail.counts(b.id).get("INBOX")).isEqualTo(1L);
        request("GET","/deliveries/"+job.id,auth.newSession(b),null,404);
    }
    @Test void externalUncertainCrashIsNeverAutomaticallyResent() throws Exception {
        Account a=user("uncertain"); DeliveryJob j=new DeliveryJob(); j.accountId=a.id; j.external=true;
        j.requestId=UUID.randomUUID().toString(); j.subject="uncertain"; j.recipients="no-send@example.org";
        j.status="SENDING"; j.updatedAt=java.time.Instant.now().minusSeconds(600); jobs.save(j);
        delivery.retry(); assertThat(jobs.findById(j.id).orElseThrow().status).isEqualTo("UNKNOWN");
        delivery.retry(); assertThat(jobs.findById(j.id).orElseThrow().attempts).isZero();
    }
    @Test void listAndCountsUseBoundedSummaryQueriesWithoutLoadingBodies() throws Exception {
        Account a=user("projection"), b=user("summary");
        DeliveryJob j=submission.queue(a,UUID.randomUUID().toString(),b.email,"摘要测试","正文".repeat(10000),List.of(),null,null);
        delivery.send(j.id); SqlCapture.SQL.get().clear();
        var listed=mail.list(b.id,"INBOX","","",null,null,0);
        assertThat(listed.get("total")).isEqualTo(1L);
        List<String> listing=List.copyOf(SqlCapture.SQL.get());
        // entries + summary projection + one cached AI-risk lookup for the visible page; body stays unread.
        assertThat(listing).hasSizeLessThanOrEqualTo(3);
        assertThat(listing).noneMatch(s -> s.contains(".body"));
        SqlCapture.SQL.get().clear(); mail.counts(b.id);
        assertThat(SqlCapture.SQL.get()).hasSize(4).allMatch(s -> s.contains("count("));
        var countSql=List.copyOf(SqlCapture.SQL.get());
        SqlCapture.SQL.get().clear(); delivery.list(a.id);
        assertThat(SqlCapture.SQL.get()).noneMatch(s -> s.contains(".mime"));
        Path report=Path.of("../docs/查询优化验证.json");
        json.writerWithDefaultPrettyPrinter().writeValue(report.toFile(),Map.of("verified",true,"database","H2 ORM integration",
            "listing_excludes_body",true,"listing_statements",listing,"count_statements",countSql,"delivery_list_excludes_mime",true,
            "scope","SQL shape and bounded query count; not a throughput benchmark"));
    }
    private URI uri(String path) { return URI.create("http://127.0.0.1:" + port + "/api" + path); }
    private JsonNode request(String method, String path, String token, Object body, int expected) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri(path)).header("Content-Type", "application/json");
        if (token != null) builder.header("Authorization", "Bearer " + token);
        builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        HttpResponse<String> response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertThat(response.statusCode()).withFailMessage("%s %s -> %s", method, path, response.body()).isEqualTo(expected);
        return json.readTree(response.body());
    }
    private void command(OutputStream out, BufferedReader in, String line, String code) throws Exception {
        out.write((line + "\r\n").getBytes(StandardCharsets.US_ASCII)); out.flush(); assertThat(in.readLine()).startsWith(code);
    }
}
