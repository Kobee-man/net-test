package edu.mailpractice;

import edu.mailpractice.Domain.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;

@Service
public class AuthService implements ApplicationRunner {
    private final Repositories.Accounts accounts;
    private final Repositories.Sessions sessions;
    private final BCryptPasswordEncoder passwords = new BCryptPasswordEncoder(10);
    private final SecureRandom random = new SecureRandom();
    private final java.util.concurrent.Semaphore passwordChecks = new java.util.concurrent.Semaphore(4);
    private final String dummyHash = passwords.encode("constant-time-login-fallback");
    private final String domain;
    private final String adminEmail;
    private final String adminPassword;
    @Value("${MAIL_SUPER_ADMIN_EMAIL:}") private String superAdminEmail = "";
    @Value("${MAIL_SUPER_ADMIN_PASSWORD:}") private String superAdminPassword = "";

    public AuthService(Repositories.Accounts accounts, Repositories.Sessions sessions,
        @Value("${mail-system.domain}") String domain,
        @Value("${MAIL_ADMIN_EMAIL:}") String adminEmail,
        @Value("${MAIL_ADMIN_PASSWORD:}") String adminPassword) {
        this.accounts = accounts; this.sessions = sessions; this.domain = domain;
        this.adminEmail = adminEmail; this.adminPassword = adminPassword;
    }
    public String domain() { return domain; }

    public String address(String input) {
        if (input == null) throw ApiError.bad("请输入邮箱地址");
        String value = input.strip().toLowerCase(Locale.ROOT);
        if (!value.contains("@")) value += "@" + domain;
        if (value.length() > 254 || !Pattern.matches("[a-z0-9][a-z0-9._+-]{0,63}@" + Pattern.quote(domain), value))
            throw ApiError.bad("请使用本系统邮箱地址（@" + domain + "）");
        return value;
    }
    public void validatePassword(String value) {
        if (value == null || value.length() < 8 || value.getBytes(StandardCharsets.UTF_8).length > 72)
            throw ApiError.bad("密码至少8个字符，UTF-8编码不超过72字节");
    }
    public Account create(String email, String name, String password, String role) {
        String normalized = address(email); validatePassword(password);
        if (accounts.findByEmail(normalized).isPresent()) throw new ApiError(409, "邮箱地址已被使用");
        Account account = new Account(); account.email = normalized;
        account.displayName = displayName(name); account.passwordHash = passwords.encode(password);
        account.role = role;
        return accounts.save(account);
    }
    public String displayName(String name) {
        if (name == null || name.isBlank() || name.strip().length() > 80) throw ApiError.bad("姓名为1—80个字符");
        return name.strip();
    }
    public Account passwordLogin(String email, String password) {
        if (password == null || password.getBytes(StandardCharsets.UTF_8).length > 72)
            throw new ApiError(401, "邮箱或密码不正确，或账户已停用");
        if (!passwordChecks.tryAcquire()) throw new ApiError(429, "认证繁忙，请稍后重试");
        try {
        Account account = accounts.findByEmail(address(email)).orElse(null);
        boolean matched = passwords.matches(password == null ? "" : password, account == null ? dummyHash : account.passwordHash);
        if (account == null || !matched || !account.active || account.banned) throw new ApiError(401, "邮箱或密码不正确，或账户已停用");
        return account;
        } finally { passwordChecks.release(); }
    }
    @Transactional
    public String newSession(Account account) {
        account = accounts.lock(account.id).filter(a -> a.active && !a.banned)
            .orElseThrow(() -> new ApiError(401, "账户已停用或封禁"));
        byte[] bytes = new byte[32]; random.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        LoginSession session = new LoginSession(); session.tokenHash = hash(token);
        session.accountId = account.id; session.expiresAt = Instant.now().plusSeconds(28800);
        sessions.save(session); return token;
    }
    public Account authenticate(String token) {
        if (token == null || token.length() > 200) throw new ApiError(401, "请先登录");
        LoginSession session = sessions.findById(hash(token)).orElseThrow(() -> new ApiError(401, "登录已失效"));
        if (session.expiresAt.isBefore(Instant.now())) throw new ApiError(401, "登录已过期");
        return accounts.findById(session.accountId).filter(a -> a.active && !a.banned)
            .orElseThrow(() -> new ApiError(401, "账户已停用"));
    }
    public Account smtpAuthenticate(String email, String secret) {
        String normalized = address(email);
        try {
            Account user = authenticate(secret);
            if (user.email.equals(normalized)) return user;
        } catch (ApiError ignored) { /* Standard SMTP clients use account passwords. */ }
        return passwordLogin(normalized, secret);
    }
    public void logout(String token) { sessions.deleteById(hash(token)); }
    @Transactional
    public void changePassword(Account user, String current, String next) {
        passwordLogin(user.email, current); validatePassword(next);
        user = accounts.lock(user.id).filter(a -> a.active && !a.banned)
            .orElseThrow(() -> new ApiError(401, "账户已停用或封禁"));
        user.passwordHash = passwords.encode(next); accounts.save(user); sessions.deleteByAccountId(user.id);
    }
    @Transactional
    public Account changeName(Account actor, Long id, String name) {
        if (!actor.id.equals(id) && !"ADMIN".equals(actor.role)) throw new ApiError(403, "无权修改账户");
        Account target = accounts.lock(id).orElseThrow(ApiError::missing);
        if (!actor.id.equals(id) && "SUPER_ADMIN".equals(target.role)) throw new ApiError(403, "此接口不能修改超管");
        if (actor.id.equals(id) && (!target.active || target.banned)) throw new ApiError(401, "账户已停用或封禁");
        target.displayName = displayName(name); return accounts.save(target);
    }
    @Transactional
    public void deactivate(Account user) {
        user = accounts.lock(user.id).orElseThrow(ApiError::missing);
        if ("SUPER_ADMIN".equals(user.role)) throw new ApiError(403, "超管账户不能通过停用接口关闭");
        user.active = false; accounts.save(user); sessions.deleteByAccountId(user.id);
    }
    public Map<String, Object> view(Account a) {
        return Map.of("id", a.id, "email", a.email, "displayName", a.displayName, "role", a.role, "active", a.active, "banned", a.banned);
    }
    static String hash(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
    @Override public void run(ApplicationArguments arguments) {
        // Bootstrap creates only a new dedicated identity; never silently promote or reset an existing user.
        if (!superAdminEmail.isBlank()) {
            var existing = accounts.findByEmail(address(superAdminEmail));
            if (existing.isEmpty()) create(superAdminEmail, "超级管理员", superAdminPassword, "SUPER_ADMIN");
            else if (!"SUPER_ADMIN".equals(existing.get().role))
                throw new IllegalStateException("Super-admin bootstrap address already belongs to another role");
        }
        if (!adminEmail.isBlank() && accounts.findByEmail(address(adminEmail)).isEmpty())
            create(adminEmail, "系统管理员", adminPassword, "ADMIN");
    }
}
