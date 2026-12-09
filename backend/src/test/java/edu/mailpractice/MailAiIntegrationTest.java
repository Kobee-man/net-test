package edu.mailpractice;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import edu.mailpractice.Domain.Account;
import edu.mailpractice.Domain.AiAnalysis;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * HTTP-level acceptance for the two AI extensions with the model key deliberately blank, so the test
 * proves the offline rule path and never touches the network.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
    "spring.datasource.url=jdbc:h2:mem:aitest;DB_CLOSE_DELAY=-1",
    "spring.jpa.hibernate.ddl-auto=create-drop", "mail-system.smtp.port=0",
    "mail-system.ai.api-key="})
class MailAiIntegrationTest {
    static final Path FILES;
    static { try { FILES = Files.createTempDirectory("mailpractice-ai-test-"); } catch (IOException e) { throw new ExceptionInInitializerError(e); } }
    @DynamicPropertySource static void properties(DynamicPropertyRegistry registry) { registry.add("mail-system.storage", FILES::toString); }

    @LocalServerPort int port;
    @Autowired AuthService auth;
    @Autowired MailService mail;
    @Autowired Repositories.AiAnalyses analyses;
    @Autowired ObjectMapper json;
    final HttpClient http = HttpClient.newHttpClient();
    final String password = "Practice-Only-4826";

    private Account user(String prefix) { return auth.create(prefix + UUID.randomUUID().toString().substring(0, 8), prefix, password, "USER"); }

    /** Imports an external phishing message, the realistic path for hostile mail. */
    private String phishingEntry(Account reader) throws Exception {
        jakarta.mail.internet.MimeMessage incoming = new jakarta.mail.internet.MimeMessage(
            jakarta.mail.Session.getInstance(new Properties()));
        incoming.setFrom("security@qq-service.top");
        incoming.setRecipients(jakarta.mail.Message.RecipientType.TO, reader.email);
        incoming.setSubject("【紧急】您的校园邮箱账户即将停用");
        incoming.setText("尊敬的用户：您的账户已被冻结，请立即点击 http://192.168.10.9/login 输入密码与验证码解冻，否则24小时内停用。");
        incoming.saveChanges();
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        incoming.writeTo(raw);
        assertThat(mail.importExternal(reader.id, reader.email, raw.toByteArray(),
            "ai-test-" + UUID.randomUUID(), false)).isTrue();
        return request("GET", "/mail", auth.newSession(reader), null, 200).path("items").get(0).path("id").asText();
    }

    @Test void ruleBaselineIsInstantPersistedAndSurfacedInTheList() throws Exception {
        Account reader = user("phireader");
        String token = auth.newSession(reader), entry = phishingEntry(reader);

        JsonNode initial = request("GET", "/mail/" + entry + "/ai", token, null, 200);
        assertThat(initial.path("analysis").isNull()).isTrue();
        assertThat(initial.path("aiConfigured").asBoolean()).isFalse();

        JsonNode baseline = request("POST", "/mail/" + entry + "/ai", token, Map.of("mode", "rules"), 200);
        JsonNode analysis = baseline.path("analysis");
        assertThat(analysis.path("riskLevel").asText()).isEqualTo("PHISHING");
        assertThat(analysis.path("riskScore").asInt()).isBetween(60, 100);
        assertThat(analysis.path("engine").asText()).isEqualTo("RULES");
        assertThat(analysis.path("reasons")).isNotEmpty();
        assertThat(analysis.path("reasons").get(0).asText()).isNotBlank();
        assertThat(analysis.path("keywords")).isNotEmpty();
        assertThat(baseline.path("trace")).isEmpty();

        JsonNode cached = request("GET", "/mail/" + entry + "/ai", token, null, 200).path("analysis");
        assertThat(cached.path("riskScore").asInt()).isEqualTo(analysis.path("riskScore").asInt());
        assertThat(cached.path("summary").asText()).isNotBlank();

        JsonNode item = request("GET", "/mail", token, null, 200).path("items").get(0);
        assertThat(item.path("riskLevel").asText()).isEqualTo("PHISHING");

        // Re-running updates the same row instead of accumulating duplicates (other tests share the context).
        request("POST", "/mail/" + entry + "/ai", token, Map.of("mode", "rules"), 200);
        assertThat(analyses.findAll().stream().filter(row -> reader.id.equals(row.accountId))).hasSize(1);

        AiAnalysis stored = analyses.findAll().stream()
            .filter(row -> reader.id.equals(row.accountId)).findFirst().orElseThrow();
        assertThat(stored.reasonsJson.length()).isLessThan(2000);
        assertThat(stored.summary.length()).isLessThanOrEqualTo(400);
    }

    @Test void agentFallsBackToRulesWhenNoKeyIsConfiguredAndNeverCallsOut() throws Exception {
        Account reader = user("agentreader");
        String token = auth.newSession(reader), entry = phishingEntry(reader);

        JsonNode result = request("POST", "/mail/" + entry + "/ai", token, Map.of("mode", "agent"), 200);
        assertThat(result.path("analysis").path("engine").asText()).isEqualTo("RULES");
        assertThat(result.path("analysis").path("note").asText()).contains("DEEPSEEK_API_KEY");
        assertThat(result.path("trace")).isEmpty();
        assertThat(result.path("aiConfigured").asBoolean()).isFalse();
    }

    @Test void analysisIsPrivateToTheMailboxOwnerAndRejectsUnknownModes() throws Exception {
        Account reader = user("privreader"), outsider = user("privoutside");
        String token = auth.newSession(reader), other = auth.newSession(outsider), entry = phishingEntry(reader);

        request("GET", "/mail/" + entry + "/ai", other, null, 404);
        request("POST", "/mail/" + entry + "/ai", other, Map.of("mode", "rules"), 404);
        request("POST", "/mail/" + entry + "/ai", token, Map.of("mode", "delete-everything"), 400);
        request("GET", "/mail/" + entry + "/ai", null, null, 401);
    }

    private URI uri(String path) { return URI.create("http://127.0.0.1:" + port + "/api" + path); }

    private JsonNode request(String method, String path, String token, Object body, int expected) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri(path)).header("Content-Type", "application/json");
        if (token != null) builder.header("Authorization", "Bearer " + token);
        builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
            : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        HttpResponse<String> response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertThat(response.statusCode()).withFailMessage("%s %s -> %s", method, path, response.body()).isEqualTo(expected);
        return json.readTree(response.body());
    }
}
