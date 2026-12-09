package edu.mailpractice;

import edu.mailpractice.Domain.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.http.MediaType;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:securitytest;DB_CLOSE_DELAY=-1",
    "spring.jpa.hibernate.ddl-auto=create-drop", "mail-system.smtp.port=0",
    "mail-system.storage=${java.io.tmpdir}/mail-security-files"})
@AutoConfigureMockMvc
class SecurityIntegrationTest {
    @TestConfiguration
    static class Fixtures {
        @Bean @Primary CaptchaService deterministicCaptcha() {
            return new CaptchaService(Clock.systemUTC(), () -> "ABCDE");
        }
    }
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired AuthService auth;
    @Autowired MailService mail;
    @Autowired SubmissionService submission;
    @Autowired DeliveryService delivery;
    @Autowired Repositories.Accounts accounts;
    @Autowired Repositories.Messages messages;
    final String password = "Security-Test-4826";

    Map<String,Object> challenge() throws Exception {
        var response = mvc.perform(get("/api/auth/captcha").with(r -> { r.setRemoteAddr("192.0.2.10"); return r; }))
            .andExpect(status().isOk()).andReturn().getResponse();
        var value = json.readTree(response.getContentAsString());
        return new HashMap<>(Map.of("captchaId", value.path("id").asText(), "captchaAnswer", "ABCDE"));
    }
    String payload(String email) throws Exception {
        var values = challenge(); values.put("email", email); values.put("password", password);
        return json.writeValueAsString(values);
    }
    @Test void loginAndRegistrationRequireValidOneUseCaptcha() throws Exception {
        String email = "security" + UUID.randomUUID().toString().substring(0, 8);
        var missing = new HashMap<String,Object>(Map.of("email",email,"password",password,"displayName","安全测试"));
        mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(missing)))
            .andExpect(status().isBadRequest());
        var values = challenge(); values.putAll(missing); values.put("captchaAnswer","ZZZZZ");
        mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(values)))
            .andExpect(status().isBadRequest());
        assertThat(accounts.findByEmail(email + "@campus.test")).isEmpty();
        values.put("captchaAnswer","ABCDE");
        mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(values)))
            .andExpect(status().isOk());
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(values)))
            .andExpect(status().isBadRequest());
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(payload(email)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.token").isNotEmpty());
    }
    @Test void ipLimitsCannotBeEvadedWithForwardedHeaders() throws Exception {
        for (int i = 0; i < 20; i++) mvc.perform(get("/api/auth/captcha")
            .header("X-Real-IP", "203.0.113." + i).header("X-Forwarded-For", "203.0.113." + i)
            .with(r -> { r.setRemoteAddr("198.51.100.21"); return r; })).andExpect(status().isOk());
        mvc.perform(get("/api/auth/captcha").header("X-Real-IP", "203.0.113.250")
            .with(r -> { r.setRemoteAddr("198.51.100.21"); return r; })).andExpect(status().isTooManyRequests());
        mvc.perform(get("/api/auth/captcha").with(r -> { r.setRemoteAddr("198.51.100.22"); return r; }))
            .andExpect(status().isOk());
    }
    @Test void authRateLimitRunsBeforePasswordWork() throws Exception {
        for (int i = 0; i < 10; i++) mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
            .content("{}").with(r -> { r.setRemoteAddr("198.51.100.30"); return r; }))
            .andExpect(status().isBadRequest());
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content("{}")
            .with(r -> { r.setRemoteAddr("198.51.100.30"); return r; })).andExpect(status().isTooManyRequests());
    }
    @Test void maliciousSearchIsBoundAsDataAndCannotChangeTables() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        Account a = auth.create("sqli-a"+suffix,"甲",password,"USER");
        Account b = auth.create("sqli-b"+suffix,"乙",password,"USER");
        Account outsider = auth.create("sqli-c"+suffix,"丙",password,"USER");
        var task = submission.queue(a,UUID.randomUUID().toString(),b.email,"安全测试","正文",List.of(),null,null);
        delivery.send(task.id);
        long accountCount = accounts.count(), messageCount = messages.count();
        String token = auth.newSession(b);
        for (String attack : List.of("' OR 1=1 --", "';DROP TABLE mail_accounts;--", "' UNION SELECT password_hash FROM mail_accounts --")) {
            mvc.perform(get("/api/mail").param("q",attack).header("Authorization","Bearer "+token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
            mvc.perform(get("/api/contacts").param("q",attack).header("Authorization","Bearer "+token))
                .andExpect(status().isOk()).andExpect(content().json("[]"));
        }
        mvc.perform(get("/api/mail").header("Authorization","Bearer "+auth.newSession(outsider)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
        for (String page : List.of("-1","1001","1 OR 1=1")) mvc.perform(get("/api/mail").param("page",page)
            .header("Authorization","Bearer "+token)).andExpect(status().isBadRequest());
        mvc.perform(get("/api/mail").param("q","x".repeat(101)).header("Authorization","Bearer "+token))
            .andExpect(status().isBadRequest());
        assertThat(accounts.count()).isEqualTo(accountCount);
        assertThat(messages.count()).isEqualTo(messageCount);
        assertThat(mail.list(b.id,"INBOX","","",null,null,0).get("total")).isEqualTo(1L);
    }
}
