package edu.mailpractice;

import com.icegreen.greenmail.util.*;
import com.icegreen.greenmail.user.GreenMailUser;
import edu.mailpractice.Domain.*;
import jakarta.mail.*;
import jakarta.mail.internet.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import javax.net.ssl.*;
import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.time.Instant;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(properties={"spring.datasource.url=jdbc:h2:mem:externaltest;DB_CLOSE_DELAY=-1",
    "spring.jpa.hibernate.ddl-auto=create-drop","mail-system.smtp.port=0","server.port=0"})
class ExternalMailboxIntegrationTest {
    static final Path WORK;
    static { try { WORK=Files.createTempDirectory("mail-external-test-"); } catch (IOException e) { throw new ExceptionInInitializerError(e); } }
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r) {
        r.add("mail-system.storage",() -> WORK.resolve("files").toString());
        r.add("mail-system.secret-key-file",() -> WORK.resolve("secret.key").toString());
    }
    @Autowired ExternalMailboxService external;
    @Autowired SecretBox secrets;
    @Autowired AuthService auth;
    @Autowired MailService mail;
    @Autowired SubmissionService submission;
    @Autowired DeliveryService delivery;
    @Autowired Repositories.Jobs jobs;
    @Autowired Repositories.Bindings bindings;
    @Autowired StorageService storage;
    GreenMail green;
    SSLContext original;
    String password="Only-local-test-8924";

    @BeforeEach void startTlsServerWithTrustedLocalCertificate() throws Exception {
        Path keys=WORK.resolve("test.p12");
        if (!Files.exists(keys)) {
            Path keytool=Path.of(System.getProperty("java.home"),"bin","keytool.exe");
            Process process=new ProcessBuilder(keytool.toString(),"-genkeypair","-alias","local","-keyalg","RSA","-keysize","2048",
                "-storetype","PKCS12","-keystore",keys.toString(),"-storepass",password,"-keypass",password,
                "-dname","CN=localhost","-ext","SAN=dns:localhost","-validity","2","-noprompt").redirectErrorStream(true).start();
            process.getInputStream().transferTo(OutputStream.nullOutputStream()); assertThat(process.waitFor()).isZero();
        }
        System.setProperty("greenmail.tls.keystore.file",keys.toString()); System.setProperty("greenmail.tls.keystore.password",password);
        KeyStore store=KeyStore.getInstance("PKCS12"); try (InputStream in=Files.newInputStream(keys)) { store.load(in,password.toCharArray()); }
        TrustManagerFactory trust=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()); trust.init(store);
        original=SSLContext.getDefault(); SSLContext context=SSLContext.getInstance("TLS"); context.init(null,trust.getTrustManagers(),new SecureRandom()); SSLContext.setDefault(context);
        green=new GreenMail(new ServerSetup[]{new ServerSetup(0,"127.0.0.1","smtps"),new ServerSetup(0,"127.0.0.1","imaps")}); green.start();
    }
    @AfterEach void stop() throws Exception {
        if (green!=null) green.stop(); if (original!=null) SSLContext.setDefault(original);
        System.clearProperty("greenmail.tls.keystore.file"); System.clearProperty("greenmail.tls.keystore.password");
    }
    MailboxBinding testBinding(Account user, String email) {
        MailboxBinding b=new MailboxBinding(); b.accountId=user.id; b.provider="test"; b.email=email; b.encryptedSecret=secrets.seal(password);
        b.smtpHost="localhost"; b.smtpPort=green.getSmtps().getPort(); b.imapHost="localhost"; b.imapPort=green.getImaps().getPort();
        return bindings.save(b);
    }
    Account user() { return auth.create("external"+UUID.randomUUID().toString().substring(0,8),"外部测试",password,"USER"); }
    @Test void smtpsSendAndImapsImportAreIdempotentAndKeepRemoteUnread() throws Exception {
        Account user=user(); GreenMailUser sender=green.setUser("bound@example.org","bound@example.org",password);
        green.setUser("reader@example.org","reader@example.org",password); testBinding(user,"bound@example.org");
        try (Transport transport=external.smtpSession(external.binding(user.id).orElseThrow()).getTransport("smtp")) {
            transport.connect("localhost",green.getSmtps().getPort(),"bound@example.org",password);
        }
        DeliveryJob job=submission.queue(user,UUID.randomUUID().toString(),"reader@example.org","中文外部测试","TLS邮件内容 [项目主页](https://example.org/project?a=1&b=2)",List.of(),null,null);
        delivery.send(job.id); assertThat(jobs.findById(job.id).orElseThrow().status).isEqualTo("ACCEPTED");
        assertThat(green.waitForIncomingEmail(5000,1)).isTrue();
        assertThat(green.getReceivedMessages()[0].getFrom()[0].toString()).contains("bound@example.org");
        Multipart sentMixed=(Multipart)green.getReceivedMessages()[0].getContent();
        Multipart sentAlternative=(Multipart)sentMixed.getBodyPart(0).getContent();
        var sentHtml=org.jsoup.Jsoup.parse(sentAlternative.getBodyPart(1).getContent().toString());
        assertThat(sentHtml.select("a").first().attr("href")).isEqualTo("https://example.org/project?a=1&b=2");
        assertThat(mail.counts(user.id).get("SENT")).isEqualTo(1L);
        MimeMessage incoming=new MimeMessage(Session.getInstance(new Properties())); incoming.setFrom("friend@example.org");
        incoming.setRecipients(Message.RecipientType.TO,"bound@example.org"); incoming.setSubject("外部回复","UTF-8");
        MimeMultipart parts=new MimeMultipart(); MimeBodyPart text=new MimeBodyPart(); text.setText("远程回复正文","UTF-8"); parts.addBodyPart(text);
        MimeBodyPart file=new MimeBodyPart(); file.setDataHandler(new jakarta.activation.DataHandler(new jakarta.mail.util.ByteArrayDataSource(new byte[]{0,1,2,(byte)255},"application/octet-stream")));
        file.setFileName("中文附件.bin"); parts.addBodyPart(file); incoming.setContent(parts); incoming.saveChanges(); sender.deliver(incoming);
        assertThat(external.sync(user).get("imported")).isEqualTo(1);
        assertThat(external.sync(user).get("imported")).isEqualTo(0);
        var list=mail.list(user.id,"INBOX","","",null,null,0); assertThat(list.get("total")).isEqualTo(1L);
        var entry=(Map<?,?>)((List<?>)list.get("items")).get(0);
        var detail=mail.detail(user.id,(Long)entry.get("id")); assertThat(detail.get("body").toString()).contains("远程回复正文");
        assertThat((List<?>)detail.get("attachments")).hasSize(1);
        try (Store remote=external.imapStore(external.binding(user.id).orElseThrow())) {
            remote.connect("localhost",green.getImaps().getPort(),"bound@example.org",password); Folder inbox=remote.getFolder("INBOX"); inbox.open(Folder.READ_ONLY);
            assertThat(inbox.getMessage(1).isSet(Flags.Flag.SEEN)).isFalse(); inbox.close(false);
        }
    }
    @Test void emptyImapInboxAndEncryptedSecretsWorkWithoutLeakingSecrets() throws Exception {
        Account user=user(); green.setUser("empty@example.org","empty@example.org",password); MailboxBinding b=testBinding(user,"empty@example.org");
        assertThat(external.sync(user).get("imported")).isEqualTo(0);
        assertThat(external.view(b).toString()).doesNotContain(password,b.encryptedSecret);
        assertThat(secrets.open(b.encryptedSecret)).isEqualTo(password);
        String damaged=b.encryptedSecret.substring(0,b.encryptedSecret.length()-3)+"AAA";
        assertThatThrownBy(() -> secrets.open(damaged)).isInstanceOf(ApiError.class);
        Properties p=ExternalMailboxService.tlsProperties("smtp",false); assertThat(p.getProperty("mail.smtp.starttls.required")).isEqualTo("true");
        assertThat(p.getProperty("mail.smtp.ssl.checkserveridentity")).isEqualTo("true");
    }
    @Test void trustedCertificateWithWrongHostnameIsRejectedBeforeSubmission() throws Exception {
        Account user=user(); green.setUser("certificate@example.org","certificate@example.org",password);
        MailboxBinding b=testBinding(user,"certificate@example.org"); b.smtpHost="127.0.0.1";
        MimeMessage m=new MimeMessage(Session.getInstance(new Properties())); m.setFrom(b.email); m.setRecipients(Message.RecipientType.TO,b.email); m.setText("must not send"); m.saveChanges();
        ByteArrayOutputStream out=new ByteArrayOutputStream(); m.writeTo(out);
        assertThatThrownBy(() -> external.send(b,out.toByteArray())).isInstanceOfSatisfying(ExternalMailboxService.DeliveryFailure.class,f -> assertThat(f.uncertain).isFalse());
        assertThat(green.getReceivedMessages()).isEmpty();
    }
    @Test void archiveFailureRetriesOnlyLocalArchiveAndNeverResendsSmtp() throws Exception {
        Account user=user(); green.setUser("archive@example.org","archive@example.org",password);
        green.setUser("destination@example.org","destination@example.org",password); testBinding(user,"archive@example.org");
        Attachment file=storage.store(user.id,null,"archive.bin","application/octet-stream",new byte[]{1,2,3});
        DeliveryJob job=submission.queue(user,UUID.randomUUID().toString(),"destination@example.org","归档故障","正文",List.of(file.id),null,null);
        Path dir=WORK.resolve("files"), moved=WORK.resolve("files-moved"); Files.move(dir,moved); Files.createFile(dir);
        try { delivery.send(job.id); } finally { Files.delete(dir); Files.move(moved,dir); }
        DeliveryJob accepted=jobs.findById(job.id).orElseThrow(); assertThat(accepted.status).isEqualTo("ACCEPTED"); assertThat(accepted.archived).isFalse();
        accepted.nextAttemptAt=java.time.Instant.now(); jobs.save(accepted); delivery.retry();
        assertThat(jobs.findById(job.id).orElseThrow().archived).isTrue();
        assertThat(green.getReceivedMessages()).hasSize(1); assertThat(mail.counts(user.id).get("SENT")).isEqualTo(1L);
    }
    @Test void queuedSenderSurvivesSwitchAndExplicitSelectionUsesItsOwnTlsMailbox() throws Exception {
        Account user=user(); green.setUser("first@example.org","first@example.org",password);
        green.setUser("second@example.org","second@example.org",password);
        green.setUser("target@example.org","target@example.org",password);
        MailboxBinding first=testBinding(user,"first@example.org");
        MailboxBinding second=testBinding(user,"second@example.org"); second.active=false; bindings.save(second);
        String request=UUID.randomUUID().toString();
        DeliveryJob queued=submission.queue(user,request,"target@example.org","切换前入队","第一邮箱",List.of(),null,null,first.id);
        external.activate(user.id,second.id); delivery.send(queued.id);
        assertThat(jobs.findById(queued.id).orElseThrow().status).isEqualTo("ACCEPTED");
        assertThat(green.getReceivedMessages()[0].getFrom()[0].toString()).contains(first.email);
        assertThat(submission.queue(user,request,"target@example.org","切换前入队","第一邮箱",List.of(),null,null,first.id).id).isEqualTo(queued.id);
        assertThatThrownBy(() -> submission.queue(user,request,"target@example.org","切换前入队","第一邮箱",List.of(),null,null,second.id)).isInstanceOf(ApiError.class);
        DeliveryJob selected=submission.queue(user,UUID.randomUUID().toString(),"target@example.org","显式选择第一邮箱","选择优先于当前邮箱",List.of(),null,null,first.id);
        delivery.send(selected.id);
        assertThat(green.getReceivedMessages()[1].getFrom()[0].toString()).contains(first.email);
        DeliveryJob current=submission.queue(user,UUID.randomUUID().toString(),"target@example.org","默认第二邮箱","第二邮箱",List.of(),null,null);
        delivery.send(current.id);
        assertThat(green.getReceivedMessages()[2].getFrom()[0].toString()).contains(second.email);
        Account other=user();
        assertThatThrownBy(() -> submission.queue(other,UUID.randomUUID().toString(),"target@example.org","越权","禁止",List.of(),null,null,first.id)).isInstanceOf(ApiError.class);
        // Same remote UID on different mailboxes must import independently.
        for (String address:List.of(first.email,second.email)) {
            MimeMessage incoming=new MimeMessage(Session.getInstance(new Properties())); incoming.setFrom("target@example.org");
            incoming.setRecipients(Message.RecipientType.TO,address); incoming.setSubject(address); incoming.setText("各邮箱独立进度"); incoming.saveChanges();
            green.getManagers().getUserManager().getUser(address).deliver(incoming);
        }
        assertThat(external.sync(user,first.id).get("imported")).isEqualTo(1);
        assertThat(external.sync(user,second.id).get("imported")).isEqualTo(1);
        assertThat(external.sync(user,first.id).get("imported")).isEqualTo(0);
        assertThat(external.sync(user,second.id).get("imported")).isEqualTo(0);
        assertThat(mail.counts(user.id).get("INBOX")).isEqualTo(2L);
    }
    @Test void dueAutomaticSyncImportsTlsMailAndResetsBackoffWithoutManualAction() throws Exception {
        Account user=user(); var remote=green.setUser("scheduled@example.org","scheduled@example.org",password);
        MailboxBinding b=testBinding(user,"scheduled@example.org"); b.syncFailures=3; b.nextSyncAt=java.time.Instant.now().minusSeconds(1); bindings.save(b);
        assertThat(bindings.dueForSync(java.time.Instant.now(),org.springframework.data.domain.PageRequest.of(0,100)))
            .anyMatch(t -> t.getId().equals(b.id));
        MimeMessage incoming=new MimeMessage(Session.getInstance(new Properties())); incoming.setFrom("friend@example.org");
        incoming.setRecipients(Message.RecipientType.TO,b.email); incoming.setSubject("自动导入中文","UTF-8"); incoming.setText("无需点击同步","UTF-8"); incoming.saveChanges(); remote.deliver(incoming);
        external.syncIfDue(user.id,b.id);
        MailboxBinding saved=bindings.findById(b.id).orElseThrow();
        assertThat(saved.syncFailures).isZero(); assertThat(saved.lastSyncAt).isNotNull(); assertThat(saved.lastSyncAttemptAt).isNotNull();
        assertThat(saved.nextSyncAt).isAfter(java.time.Instant.now().plusSeconds(50));
        assertThat(mail.counts(user.id).get("INBOX")).isEqualTo(1L);
        external.syncIfDue(user.id,b.id); assertThat(mail.counts(user.id).get("INBOX")).isEqualTo(1L);
        external.autoSync(user.id,b.id,false);
        assertThat(bindings.dueForSync(java.time.Instant.now().plusSeconds(3600),org.springframework.data.domain.PageRequest.of(0,100)))
            .noneMatch(t -> t.getId().equals(b.id));
        external.autoSync(user.id,b.id,true); auth.deactivate(user);
        assertThat(bindings.dueForSync(java.time.Instant.now().plusSeconds(3600),org.springframework.data.domain.PageRequest.of(0,100)))
            .noneMatch(t -> t.getId().equals(b.id));
    }
    void deliver(GreenMailUser mailbox,String from,String subject,String body,Instant date) throws Exception {
        MimeMessage incoming=new MimeMessage(Session.getInstance(new Properties())); incoming.setFrom(from);
        incoming.setRecipients(Message.RecipientType.TO,mailbox.getEmail());
        incoming.setSubject(subject,"UTF-8"); incoming.setText(body,"UTF-8");
        incoming.setSentDate(java.util.Date.from(date)); incoming.saveChanges(); mailbox.deliver(incoming);
    }
    @Test void importedMailKeepsItsOwnTimestampAndSortsNewestFirstInsteadOfImportOrder() throws Exception {
        Account user=user(); GreenMailUser remote=green.setUser("dated@example.org","dated@example.org",password);
        testBinding(user,"dated@example.org");
        Instant newest=Instant.now().minus(1,java.time.temporal.ChronoUnit.DAYS);
        Instant middle=Instant.now().minus(3,java.time.temporal.ChronoUnit.DAYS);
        Instant oldest=Instant.now().minus(9,java.time.temporal.ChronoUnit.DAYS);
        // Delivery order deliberately disagrees with mail time order: import order must not decide the listing.
        deliver(remote,"friend@example.org","最新一封","正文",newest);
        deliver(remote,"friend@example.org","最旧一封","正文",oldest);
        deliver(remote,"friend@example.org","居中一封","正文",middle);
        Map<String,Object> result=external.sync(user);
        assertThat(result.get("imported")).isEqualTo(3); assertThat(result.get("more")).isEqualTo(false);
        List<?> items=(List<?>)((Map<?,?>)mail.list(user.id,"INBOX","","",null,null,0)).get("items");
        List<String> subjects=items.stream().map(item -> ((Map<?,?>)item).get("subject").toString()).toList();
        assertThat(subjects).containsExactly("最新一封","居中一封","最旧一封");
        Instant stored=(Instant)((Map<?,?>)mail.detail(user.id,(Long)((Map<?,?>)items.get(2)).get("id"))).get("receivedAt");
        assertThat(stored).isCloseTo(oldest,within(1,java.time.temporal.ChronoUnit.SECONDS));
    }
    @Test void oneSyncRunImportsAWholeBacklogLargerThanASingleFetchBatch() throws Exception {
        Account user=user(); GreenMailUser remote=green.setUser("backlog@example.org","backlog@example.org",password);
        testBinding(user,"backlog@example.org");
        int total=ExternalMailboxService.FETCH_BATCH+5;
        Instant base=Instant.now().minus(30,java.time.temporal.ChronoUnit.DAYS);
        for (int i=0;i<total;i++) deliver(remote,"friend@example.org","积压"+i,"正文"+i,base.plus(i,java.time.temporal.ChronoUnit.MINUTES));
        Map<String,Object> result=external.sync(user);
        assertThat(result.get("imported")).isEqualTo(total);
        assertThat(result.get("more")).isEqualTo(false); assertThat(result.get("remaining")).isEqualTo(0L);
        assertThat(mail.counts(user.id).get("INBOX")).isEqualTo((long)total);
        assertThat(external.sync(user).get("imported")).isEqualTo(0);
    }
    @Test void messageThatCannotBeStoredIsSkippedWithoutBlockingEveryLaterMessage() throws Exception {
        Account user=user(); GreenMailUser remote=green.setUser("poison@example.org","poison@example.org",password);
        testBinding(user,"poison@example.org");
        Instant base=Instant.now().minus(2,java.time.temporal.ChronoUnit.DAYS);
        deliver(remote,"friend@example.org","正常一","正文",base);
        // A 400-character subject is rejected by the store, which used to abort the run and freeze the cursor.
        deliver(remote,"friend@example.org","长".repeat(400),"正文",base.plus(1,java.time.temporal.ChronoUnit.MINUTES));
        deliver(remote,"friend@example.org","正常二","正文",base.plus(2,java.time.temporal.ChronoUnit.MINUTES));
        Map<String,Object> result=external.sync(user);
        assertThat(result.get("imported")).isEqualTo(2); assertThat(result.get("skipped")).isEqualTo(1);
        assertThat(mail.counts(user.id).get("INBOX")).isEqualTo(2L);
        assertThat(external.sync(user).get("imported")).isEqualTo(0);
        assertThat(mail.counts(user.id).get("INBOX")).isEqualTo(2L);
    }
}
