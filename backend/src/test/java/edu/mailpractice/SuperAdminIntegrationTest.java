package edu.mailpractice;

import edu.mailpractice.Domain.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.http.MediaType;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties={"spring.datasource.url=jdbc:h2:mem:superadmin;DB_CLOSE_DELAY=-1",
    "spring.jpa.hibernate.ddl-auto=create-drop","mail-system.smtp.port=0",
    "mail-system.storage=${java.io.tmpdir}/mail-superadmin-files"})
@AutoConfigureMockMvc
class SuperAdminIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired AuthService auth;
    @Autowired SuperAdminService service;
    @Autowired MailService mail;
    @Autowired Repositories.Accounts accounts;
    @Autowired Repositories.Entries entries;
    @Autowired Repositories.Messages messages;
    @Autowired Repositories.Attachments attachments;
    @Autowired Repositories.Bindings bindings;
    @Autowired Repositories.Sessions sessions;
    @Autowired Repositories.Audits audits;
    private final String password="Synthetic-test-4892";
    Account account(String role) { return auth.create("sa-"+UUID.randomUUID().toString().substring(0,8),"测试用户",password,role); }
    String token(Account a) { return "Bearer "+auth.newSession(a); }

    @Test void allEndpointsRejectOrdinaryUsersAndLegacyAdmins() throws Exception {
        mvc.perform(get("/api/super-admin/overview")).andExpect(status().isUnauthorized());
        for(String role:List.of("USER","ADMIN")) {
            String header=token(account(role));
            for(String path:List.of("overview","users","users/1","mails","audit"))
                mvc.perform(get("/api/super-admin/"+path).header("Authorization",header)).andExpect(status().isForbidden());
            mvc.perform(patch("/api/super-admin/users/1/ban").header("Authorization",header)
                .contentType(MediaType.APPLICATION_JSON).content("{\"banned\":true,\"reason\":\"越权测试\"}")).andExpect(status().isForbidden());
            mvc.perform(post("/api/super-admin/mails/1/restore").header("Authorization",header)
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"越权测试\"}")).andExpect(status().isForbidden());
        }
    }
    @Test void userDetailShowsOnlyOwnedBindingsAndSafeMetadataWithoutCredentials() throws Exception {
        Account root=account("SUPER_ADMIN"), user=account("USER"), other=account("USER");
        MailboxBinding first=new MailboxBinding(); first.accountId=user.id; first.email="synthetic-smtp@qq.com";
        first.provider="qq"; first.smtpHost="smtp.qq.com"; first.smtpPort=465; first.imapHost="imap.qq.com"; first.imapPort=993;
        first.encryptedSecret="NEVER-EXPOSE-ENCRYPTED-CREDENTIAL"; first.syncResult="同步完成"; bindings.save(first);
        MailboxBinding second=new MailboxBinding(); second.accountId=user.id; second.email="synthetic-backup@163.com";
        second.provider="163"; second.active=false; second.autoSyncEnabled=false; second.smtpHost="smtp.163.com";
        second.smtpPort=587; second.smtpImplicitTls=false; second.imapHost="imap.163.com"; second.imapPort=993;
        second.syncFailures=2; bindings.save(second);
        MailboxBinding foreign=new MailboxBinding(); foreign.accountId=other.id; foreign.email="OTHER-USER-PRIVATE@example.com"; bindings.save(foreign);
        Attachment file=new Attachment(); file.ownerId=user.id; file.fileSize=2048; file.filename="synthetic.txt"; attachments.save(file);
        MailMessage message=new MailMessage(); message.sender=user.email; message.recipients=root.email; message.body="NEVER-EXPOSE-MAIL-BODY";
        messages.save(message); copy(user,message,"INBOX");
        String header=token(root), url="/api/super-admin/users/"+user.id;
        String body=mvc.perform(get(url).header("Authorization",header)).andExpect(status().isOk())
            .andExpect(jsonPath("$.account.email").value(user.email))
            .andExpect(jsonPath("$.bindings.length()").value(2))
            .andExpect(jsonPath("$.bindings[0].email").value(first.email))
            .andExpect(jsonPath("$.bindings[0].smtp_host").value("smtp.qq.com"))
            .andExpect(jsonPath("$.bindings[0].smtp_port").value(465))
            .andExpect(jsonPath("$.bindings[1].active").value(false))
            .andExpect(jsonPath("$.bindings[1].smtp_implicit_tls").value(false))
            .andExpect(jsonPath("$.bindings[1].sync_failures").value(2))
            .andExpect(jsonPath("$.usage.mailboxCopies").value(1))
            .andExpect(jsonPath("$.usage.attachmentBytes").value(2048))
            .andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain("password", "encrypted", "secret", "token", "OTHER-USER-PRIVATE", "NEVER-EXPOSE", user.passwordHash);
        mvc.perform(get(url)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/super-admin/users/"+other.id).header("Authorization",header))
            .andExpect(status().isOk()).andExpect(jsonPath("$.usage.attachmentBytes").value(0));
        Account empty=account("USER");
        mvc.perform(get("/api/super-admin/users/"+empty.id).header("Authorization",header))
            .andExpect(status().isOk()).andExpect(jsonPath("$.bindings").isEmpty())
            .andExpect(jsonPath("$.usage.mailboxCopies").value(0));
        mvc.perform(get("/api/super-admin/users/9223372036854775807").header("Authorization",header)).andExpect(status().isNotFound());
        mvc.perform(get("/api/super-admin/users/0").header("Authorization",header)).andExpect(status().isBadRequest());
        mvc.perform(get("/api/super-admin/users/-1").header("Authorization",header)).andExpect(status().isBadRequest());
    }
    @Test void banRevokesAllSessionsBlocksPasswordSmtpRecipientAndSyncThenUnbanRequiresNewLogin() throws Exception {
        Account root=account("SUPER_ADMIN"), user=account("USER");
        String old=auth.newSession(user), second=auth.newSession(user), admin=token(root);
        MailboxBinding b=new MailboxBinding(); b.accountId=user.id; b.email="synthetic@example.com"; bindings.save(b);
        assertThat(bindings.dueForSync(java.time.Instant.now(),org.springframework.data.domain.PageRequest.of(0,100))).anyMatch(t -> t.getAccountId().equals(user.id));
        mvc.perform(patch("/api/super-admin/users/"+user.id+"/ban").header("Authorization",admin)
            .contentType(MediaType.APPLICATION_JSON).content("{\"banned\":true,\"reason\":\"模拟滥发\"}")).andExpect(status().isOk());
        assertThat(accounts.findById(user.id).orElseThrow().banned).isTrue();
        assertThatThrownBy(() -> auth.authenticate(old)).isInstanceOf(ApiError.class);
        assertThatThrownBy(() -> auth.authenticate(second)).isInstanceOf(ApiError.class);
        assertThatThrownBy(() -> auth.passwordLogin(user.email,password)).isInstanceOf(ApiError.class);
        assertThatThrownBy(() -> auth.smtpAuthenticate(user.email,password)).isInstanceOf(ApiError.class);
        assertThatThrownBy(() -> mail.recipient(user.email)).isInstanceOf(ApiError.class);
        assertThat(bindings.dueForSync(java.time.Instant.now(),org.springframework.data.domain.PageRequest.of(0,100))).noneMatch(t -> t.getAccountId().equals(user.id));
        service.ban(root,user.id,false,"申诉核实");
        assertThat(auth.passwordLogin(user.email,password).id).isEqualTo(user.id);
        assertThatThrownBy(() -> auth.authenticate(old)).isInstanceOf(ApiError.class);
        assertThat(audits.findAll()).anyMatch(a -> a.action.equals("BAN") && a.target.equals("account:"+user.id));
    }
    @Test void superadminsAreProtectedThroughNewAndLegacyRoutes() throws Exception {
        Account root=account("SUPER_ADMIN"), other=account("SUPER_ADMIN"), legacy=account("ADMIN");
        assertThatThrownBy(() -> service.ban(root,root.id,true,"错误操作")).isInstanceOf(ApiError.class);
        assertThatThrownBy(() -> service.ban(root,other.id,true,"错误操作")).isInstanceOf(ApiError.class);
        String header=token(legacy);
        mvc.perform(delete("/api/admin/accounts/"+root.id).header("Authorization",header)).andExpect(status().isForbidden());
        mvc.perform(patch("/api/admin/accounts/"+root.id).header("Authorization",header).contentType(MediaType.APPLICATION_JSON)
            .content("{\"displayName\":\"冒充修改\"}")).andExpect(status().isForbidden());
        mvc.perform(post("/api/me/close").header("Authorization",token(root)).contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsBytes(Map.of("password",password)))).andExpect(status().isForbidden());
        assertThat(accounts.findById(root.id).orElseThrow().active).isTrue();
    }
    @Test void unbanDoesNotReactivateSelfDeactivatedUserAndRequiresReason() throws Exception {
        Account root=account("SUPER_ADMIN"), user=account("USER");
        auth.deactivate(user); service.ban(root,user.id,true,"待核查"); service.ban(root,user.id,false,"核查完毕");
        assertThat(accounts.findById(user.id).orElseThrow().active).isFalse();
        assertThatThrownBy(() -> auth.passwordLogin(user.email,password)).isInstanceOf(ApiError.class);
        mvc.perform(patch("/api/super-admin/users/"+user.id+"/ban").header("Authorization",token(root))
            .contentType(MediaType.APPLICATION_JSON).content("{\"banned\":true,\"reason\":\" \"}")).andExpect(status().isBadRequest());
    }
    MailboxEntry copy(Account owner, MailMessage message, String original) {
        MailboxEntry e=new MailboxEntry(); e.accountId=owner.id; e.messageId=message.id; e.folder="TRASH"; e.originalFolder=original;
        e.previousFolder=original; e.starred=true; return entries.save(e);
    }
    @Test void restorePreservesContentAndOtherCopiesAndIsAuditedOnlyOnce() throws Exception {
        Account root=account("SUPER_ADMIN"), a=account("USER"), b=account("USER");
        MailMessage m=new MailMessage(); m.sender=a.email; m.recipients=b.email; m.subject="可恢复主题"; m.body="PRIVATE-BODY"; messages.save(m);
        MailboxEntry sent=copy(a,m,"SENT"), received=copy(b,m,"INBOX");
        String url="/api/super-admin/mails/"+sent.id+"/restore", header=token(root), body="{\"reason\":\"用户申请恢复\"}";
        long before=audits.count();
        mvc.perform(post(url).header("Authorization",header).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isOk());
        MailboxEntry restored=entries.findById(sent.id).orElseThrow();
        assertThat(restored.folder).isEqualTo("SENT"); assertThat(restored.starred).isTrue(); assertThat(restored.isRead).isFalse();
        assertThat(entries.findById(received.id).orElseThrow().folder).isEqualTo("TRASH");
        assertThat(messages.findById(m.id).orElseThrow().body).isEqualTo("PRIVATE-BODY");
        mvc.perform(post(url).header("Authorization",header).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isConflict());
        assertThat(audits.count()).isEqualTo(before+1);
        received.previousFolder="TRASH"; entries.save(received); service.restore(root,received.id,"修复异常历史位置");
        assertThat(entries.findById(received.id).orElseThrow().folder).isEqualTo("INBOX");
    }
    @Test void metricsMetadataSearchPagingAndSensitiveFieldExclusion() throws Exception {
        Account root=account("SUPER_ADMIN"), u=account("USER"); String header=token(root);
        Attachment file=new Attachment(); file.ownerId=u.id; file.filename="synthetic.txt"; file.fileSize=1234567; attachments.save(file);
        MailMessage m=new MailMessage(); m.sender=u.email; m.recipients=root.email; m.subject="unique-"+u.id; m.body="NEVER-EXPOSE-BODY"; messages.save(m); copy(u,m,"INBOX");
        var overview=mvc.perform(get("/api/super-admin/overview?days=30").header("Authorization",header)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        var value=json.readTree(overview); assertThat(value.path("trend").size()).isEqualTo(30);
        assertThat(value.path("totals").path("attachmentBytes").asLong()).isGreaterThanOrEqualTo(1234567);
        var users=mvc.perform(get("/api/super-admin/users").param("q",u.email).header("Authorization",header)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(json.readTree(users).path("total").asInt()).isEqualTo(1);
        assertThat(json.readTree(users).path("items").get(0).path("attachment_bytes").asLong()).isEqualTo(1234567);
        assertThat(users).doesNotContain("password", "encrypted", "token");
        var mails=mvc.perform(get("/api/super-admin/mails").param("owner",u.id.toString()).header("Authorization",header)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(json.readTree(mails).path("total").asInt()).isEqualTo(1); assertThat(mails).doesNotContain("NEVER-EXPOSE-BODY", "body");
        mvc.perform(get("/api/super-admin/users").param("q","' OR 1=1 --").header("Authorization",header)).andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
        mvc.perform(get("/api/super-admin/mails").param("q","%").header("Authorization",header)).andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
        mvc.perform(get("/api/super-admin/users?page=-1").header("Authorization",header)).andExpect(status().isBadRequest());
        mvc.perform(get("/api/super-admin/overview?days=9999").header("Authorization",header)).andExpect(status().isBadRequest());
    }
    @Test void staleAccountSnapshotsCannotUndoBansOrIssueSessions() {
        Account root=account("SUPER_ADMIN"), user=account("USER"), legacy=account("ADMIN");
        service.ban(root,user.id,true,"并发状态核查");
        assertThatThrownBy(() -> auth.newSession(user)).isInstanceOf(ApiError.class);
        assertThatThrownBy(() -> auth.changeName(user,user.id,"过期快照修改")).isInstanceOf(ApiError.class);
        assertThatThrownBy(() -> auth.changePassword(user,password,"Next-Synthetic-9271")).isInstanceOf(ApiError.class);
        auth.changeName(legacy,user.id,"管理员改名");
        assertThat(accounts.findById(user.id).orElseThrow().banned).isTrue();
        auth.deactivate(user);
        var current=accounts.findById(user.id).orElseThrow();
        assertThat(current.banned).isTrue(); assertThat(current.active).isFalse();
    }
}
