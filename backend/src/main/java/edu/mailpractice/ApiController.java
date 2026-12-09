package edu.mailpractice;

import edu.mailpractice.Domain.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.core.io.*;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.data.domain.PageRequest;
import java.time.*;
import java.util.*;

@RestController
@RequestMapping("/api")
public class ApiController {
    private final AuthService auth; private final MailService mail; private final SubmissionService submission;
    private final DraftService drafts; private final StorageService storage;
    private final DeliveryService delivery; private final ExternalMailboxService external;
    private final Repositories.Accounts accounts; private final Repositories.Contacts contacts; private final CaptchaService captcha;
    private final WebSecurity security; private final MailAiService ai; private final AiSettingsService aiSettings;
    public ApiController(AuthService auth, MailService mail, SubmissionService submission, DraftService drafts,
        StorageService storage, Repositories.Accounts accounts, Repositories.Contacts contacts,
        DeliveryService delivery, ExternalMailboxService external, CaptchaService captcha, WebSecurity security,
        MailAiService ai, AiSettingsService aiSettings) {
        this.auth = auth; this.mail = mail; this.submission = submission; this.drafts = drafts;
        this.storage = storage; this.accounts = accounts; this.contacts = contacts;
        this.delivery=delivery; this.external=external; this.captcha=captcha; this.security=security;
        this.ai=ai; this.aiSettings=aiSettings;
    }
    public record Register(@NotBlank @Size(max=254) String email, @NotBlank @Size(max=80) String displayName,
        @NotBlank @Size(max=72) String password, @NotBlank @Size(max=100) String captchaId,
        @NotBlank @Size(max=10) String captchaAnswer) {}
    public record Login(@NotBlank @Size(max=254) String email, @NotBlank @Size(max=72) String password,
        @NotBlank @Size(max=100) String captchaId, @NotBlank @Size(max=10) String captchaAnswer) {}
    public record AccountInput(@NotBlank @Size(max=254) String email, @NotBlank @Size(max=80) String displayName,
        @NotBlank @Size(max=72) String password) {}
    public record Profile(@NotBlank String displayName) {}
    public record Password(@NotBlank String currentPassword, @NotBlank String newPassword) {}
    public record MailInput(@NotNull @Size(max=6000) String recipients, @NotNull @Size(max=300) String subject,
        @NotNull @Size(max=1000000) String body, @NotNull @Size(max=10) List<String> attachmentIds,
        String draftId, String inReplyTo, String requestId, Long bindingId) {}
    public record MailPatch(Boolean read, Boolean starred, @Pattern(regexp="trash|restore") String action) {}
    public record ContactInput(@NotBlank @Size(max=80) String name, @NotBlank @Email @Size(max=254) String email) {}
    public record CloseAccount(@NotBlank String password) {}

    @GetMapping("/health") public Object health() { return Map.of("status", "ok", "domain", auth.domain()); }
    @GetMapping("/auth/captcha") public Object captcha() { return captcha.issue(); }
    @PostMapping("/auth/register") public Object register(@Valid @RequestBody Register body) {
        captcha.verify(body.captchaId, body.captchaAnswer);
        Account user = auth.create(body.email, body.displayName, body.password, "USER");
        return Map.of("user", auth.view(user), "token", auth.newSession(user));
    }
    @PostMapping("/auth/login") public Object login(@Valid @RequestBody Login body) {
        captcha.verify(body.captchaId, body.captchaAnswer);
        security.checkLoginAccount(auth.address(body.email));
        Account user = auth.passwordLogin(body.email, body.password);
        return Map.of("user", auth.view(user), "token", auth.newSession(user));
    }
    @PostMapping("/auth/logout") public Object logout(@RequestAttribute String token) { auth.logout(token); return ok(); }
    @GetMapping("/me") public Object me(@RequestAttribute Account account) { return auth.view(account); }
    @PatchMapping("/me") public Object profile(@RequestAttribute Account account, @Valid @RequestBody Profile body) {
        return auth.view(auth.changeName(account, account.id, body.displayName));
    }
    @PostMapping("/me/password") public Object password(@RequestAttribute Account account, @Valid @RequestBody Password body) {
        auth.changePassword(account, body.currentPassword, body.newPassword); return ok();
    }
    @PostMapping("/me/close") public Object close(@RequestAttribute Account account, @Valid @RequestBody CloseAccount body) {
        auth.passwordLogin(account.email, body.password); auth.deactivate(account); return ok();
    }
    @GetMapping("/mail/counts") public Object counts(@RequestAttribute Account account) { return mail.counts(account.id); }
    @GetMapping("/mail") public Object list(@RequestAttribute Account account,
        @RequestParam(defaultValue="INBOX") String folder, @RequestParam(defaultValue="") String q,
        @RequestParam(defaultValue="") String sender, @RequestParam(required=false) String after,
        @RequestParam(required=false) String before, @RequestParam(defaultValue="0") int page) {
        return mail.list(account.id, folder, q, sender, date(after), date(before), page);
    }
    @GetMapping("/mail/{id}") public Object detail(@RequestAttribute Account account, @PathVariable Long id) { return mail.detail(account.id, id); }
    @PatchMapping("/mail/{id}") public Object patch(@RequestAttribute Account account, @PathVariable Long id, @Valid @RequestBody MailPatch body) {
        mail.update(account.id, id, body.read, body.starred, body.action); return ok();
    }
    @PostMapping("/mail/send") public Object send(@RequestAttribute Account account, @RequestAttribute String token,
        @Valid @RequestBody MailInput body) throws Exception {
        DeliveryJob job=submission.queue(account, body.requestId == null ? UUID.randomUUID().toString() : body.requestId,
            body.recipients, body.subject, body.body, body.attachmentIds, body.draftId, body.inReplyTo, body.bindingId);
        delivery.send(job.id); return delivery.own(account.id,job.id);
    }
    public record AiRequest(@Pattern(regexp = "rules|agent") String mode) {}
    @GetMapping("/mail/{id}/ai") public Object aiView(@RequestAttribute Account account, @PathVariable Long id) {
        return ai.view(account.id, id);
    }
    @PostMapping("/mail/{id}/ai") public Object aiAnalyze(@RequestAttribute Account account, @PathVariable Long id,
        @Valid @RequestBody(required = false) AiRequest body) {
        return ai.analyze(account.id, id, body == null || body.mode() == null ? "rules" : body.mode());
    }
    public record AiKeyInput(@NotBlank @Size(max=24) String provider, @Size(max=100) String model,
        @Size(max=512) String apiKey) {}
    @GetMapping("/ai/settings") public Object aiSettingsView(@RequestAttribute Account account) {
        return aiSettings.view(account.id);
    }
    @PutMapping("/ai/settings") public Object aiSettingsSave(@RequestAttribute Account account,
        @Valid @RequestBody AiKeyInput body) {
        return aiSettings.save(account.id, body.provider(), body.model(), body.apiKey());
    }
    @DeleteMapping("/ai/settings") public Object aiSettingsDelete(@RequestAttribute Account account) {
        return aiSettings.remove(account.id);
    }
    @GetMapping("/deliveries") public Object deliveries(@RequestAttribute Account account) { return delivery.list(account.id); }
    @GetMapping("/deliveries/{id}") public Object delivery(@RequestAttribute Account account, @PathVariable String id) { return delivery.own(account.id,id); }
    @GetMapping("/mailbox-binding") public Object binding(@RequestAttribute Account account) { return external.binding(account.id).map(external::view).orElse(Map.of()); }
    @PostMapping("/mailbox-binding") public Object bind(@RequestAttribute Account account, @RequestBody ExternalMailboxService.BindingInput input) { return external.bind(account,input); }
    @PutMapping("/mailbox-binding") public Object replaceBinding(@RequestAttribute Account account, @RequestBody ExternalMailboxService.BindingInput input) { return external.replace(account,input); }
    @DeleteMapping("/mailbox-binding") public Object unbind(@RequestAttribute Account account) { external.unbind(account.id); return ok(); }
    @PostMapping("/mailbox-binding/sync") public Object sync(@RequestAttribute Account account) { return external.sync(account); }
    @GetMapping("/mailbox-bindings") public Object bindings(@RequestAttribute Account account) { return external.list(account.id); }
    @PostMapping("/mailbox-bindings") public Object addBinding(@RequestAttribute Account account, @RequestBody ExternalMailboxService.BindingInput input) { return external.bind(account,input); }
    @PutMapping("/mailbox-bindings/{id}") public Object editBinding(@RequestAttribute Account account, @PathVariable Long id, @RequestBody ExternalMailboxService.BindingInput input) { return external.replace(account,id,input); }
    @PostMapping("/mailbox-bindings/{id}/activate") public Object activateBinding(@RequestAttribute Account account, @PathVariable Long id) { return external.activate(account.id,id); }
    @DeleteMapping("/mailbox-bindings/{id}") public Object removeBinding(@RequestAttribute Account account, @PathVariable Long id) { external.unbind(account.id,id); return ok(); }
    @PostMapping("/mailbox-bindings/{id}/sync") public Object syncBinding(@RequestAttribute Account account, @PathVariable Long id) { return external.sync(account,id); }
    public record SyncPreference(@NotNull Boolean enabled) {}
    @PatchMapping("/mailbox-bindings/{id}/auto-sync") public Object autoSync(@RequestAttribute Account account,
        @PathVariable Long id, @Valid @RequestBody SyncPreference input) { return external.autoSync(account.id,id,input.enabled); }
    @GetMapping("/drafts") public Object draftList(@RequestAttribute Account account) { return drafts.list(account.id); }
    @PostMapping("/drafts") public Object saveDraft(@RequestAttribute Account account, @Valid @RequestBody MailInput body) {
        return drafts.save(account.id, body.draftId, body.recipients, body.subject, body.body, body.attachmentIds);
    }
    @DeleteMapping("/drafts/{id}") public Object deleteDraft(@RequestAttribute Account account, @PathVariable String id) {
        drafts.delete(account.id, id); return ok();
    }
    @PostMapping("/attachments") public Object upload(@RequestAttribute Account account, @RequestParam MultipartFile file) throws Exception {
        return storage.view(storage.store(account.id, null, file.getOriginalFilename(), file.getContentType(), file.getBytes()));
    }
    @DeleteMapping("/attachments/{id}") public Object deleteAttachment(@RequestAttribute Account account, @PathVariable String id) {
        storage.deletePending(account.id, id); return ok();
    }
    @GetMapping("/attachments/{id}") public ResponseEntity<Resource> download(@RequestAttribute Account account, @PathVariable String id) {
        Attachment a = storage.accessible(account.id, id);
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_OCTET_STREAM).contentLength(a.fileSize)
            .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(a.filename, java.nio.charset.StandardCharsets.UTF_8).build().toString())
            .body(new FileSystemResource(storage.path(a)));
    }
    @GetMapping("/contacts") public Object contactList(@RequestAttribute Account account, @RequestParam(required=false) String q) {
        if (q != null && q.length() > 100) throw ApiError.bad("搜索过长");
        return (q == null ? contacts.findByAccountIdOrderByNameAsc(account.id) : contacts.suggest(account.id, q, PageRequest.of(0, 8)))
            .stream().map(this::contactView).toList();
    }
    @PostMapping("/contacts") public Object newContact(@RequestAttribute Account account, @Valid @RequestBody ContactInput body) {
        Contact c = new Contact(); c.accountId = account.id; c.name = body.name.strip(); c.email = body.email.toLowerCase(Locale.ROOT);
        return contactView(contacts.save(c));
    }
    @PatchMapping("/contacts/{id}") public Object editContact(@RequestAttribute Account account, @PathVariable Long id, @Valid @RequestBody ContactInput body) {
        Contact c = ownContact(account.id, id); c.name = body.name.strip(); c.email = body.email.toLowerCase(Locale.ROOT);
        return contactView(contacts.save(c));
    }
    @DeleteMapping("/contacts/{id}") public Object deleteContact(@RequestAttribute Account account, @PathVariable Long id) {
        contacts.delete(ownContact(account.id, id)); return ok();
    }
    @GetMapping("/admin/accounts") public Object adminList(@RequestAttribute Account account) {
        admin(account); return accounts.findAllByOrderByIdAsc().stream().map(auth::view).toList();
    }
    @PostMapping("/admin/accounts") public Object adminCreate(@RequestAttribute Account account, @Valid @RequestBody AccountInput body) {
        admin(account); return auth.view(auth.create(body.email, body.displayName, body.password, "USER"));
    }
    @PatchMapping("/admin/accounts/{id}") public Object adminEdit(@RequestAttribute Account account, @PathVariable Long id, @Valid @RequestBody Profile body) {
        admin(account); Account target = accounts.findById(id).orElseThrow(ApiError::missing);
        if ("SUPER_ADMIN".equals(target.role)) throw new ApiError(403, "此接口不能修改超管");
        return auth.view(auth.changeName(account, id, body.displayName));
    }
    @DeleteMapping("/admin/accounts/{id}") public Object adminDelete(@RequestAttribute Account account, @PathVariable Long id) {
        admin(account); Account target = accounts.findById(id).orElseThrow(ApiError::missing);
        if (target.id.equals(account.id)) throw ApiError.bad("请勿通过管理接口停用自己"); auth.deactivate(target); return ok();
    }
    private Contact ownContact(Long uid, Long id) { return contacts.findById(id).filter(c -> uid.equals(c.accountId)).orElseThrow(ApiError::missing); }
    private Map<String, Object> contactView(Contact c) { return Map.of("id", c.id, "name", c.name, "email", c.email); }
    private void admin(Account account) { if (!account.role.equals("ADMIN")) throw new ApiError(403, "需要管理员权限"); }
    private Instant date(String value) {
        if (value == null || value.isBlank()) return null;
        return LocalDate.parse(value).atStartOfDay(ZoneId.of("Asia/Shanghai")).toInstant();
    }
    private Map<String, Object> ok() { return Map.of("ok", true); }
}
