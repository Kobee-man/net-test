package edu.mailpractice;

import jakarta.servlet.http.*;
import org.springframework.context.annotation.Configuration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.servlet.*;
import org.springframework.web.servlet.config.annotation.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

@Configuration
public class WebSecurity implements WebMvcConfigurer {
    private final AuthService auth;
    private final Map<String, ArrayDeque<Long>> attempts = new ConcurrentHashMap<>();
    @Value("${mail-system.security.trust-loopback-proxy:false}") private boolean trustProxy;
    private long nextCleanup;
    public WebSecurity(AuthService auth) { this.auth = auth; }
    void checkLoginAccount(String email) {
        limit("login-account:" + AuthService.hash(email.strip().toLowerCase(Locale.ROOT)), 10, 60_000, "此账户尝试频繁，请稍后重试");
    }
    @Override public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new HandlerInterceptor() {
            @Override public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
                response.setHeader("X-Content-Type-Options", "nosniff"); response.setHeader("Cache-Control", "no-store");
                String path = request.getRequestURI();
                String ip = clientIp(request);
                if (Set.of("/api/auth/login", "/api/auth/register").contains(path)) {
                    limit(ip + ":auth", 10, 60_000, "认证请求频繁，请一分钟后重试");
                    return true;
                }
                if (path.equals("/api/auth/captcha")) {
                    limit(ip + ":captcha", 20, 60_000, "验证码请求频繁，请稍后重试");
                    return true;
                }
                if (path.equals("/api/health")) return true;
                String header = request.getHeader("Authorization");
                if (header == null || !header.startsWith("Bearer ")) throw new ApiError(401, "请先登录");
                String token = header.substring(7);
                var account = auth.authenticate(token);
                request.setAttribute("account", account);
                if (!request.getMethod().equals("GET") && !request.getMethod().equals("HEAD")) {
                    limit("account:" + account.id + ":write", 120, 60_000, "操作频繁，请稍后重试");
                    if (path.equals("/attachments") || path.equals("/api/attachments"))
                        limit("account:" + account.id + ":upload", 30, 60_000, "上传频繁，请稍后重试");
                    if (path.equals("/api/mail/send"))
                        limit("account:" + account.id + ":send", 20, 60_000, "发信频繁，请稍后重试");
                    if (path.matches("/api/mail/\\d+/ai"))
                        limit("account:" + account.id + ":ai", 30, 60_000, "AI 分析请求频繁，请稍后重试");
                    if (path.equals("/api/ai/settings"))
                        limit("account:" + account.id + ":ai-key", 10, 60_000, "密钥设置操作频繁，请稍后重试");
                }
                request.setAttribute("token", token); return true;
            }
        }).addPathPatterns("/api/**");
    }
    private synchronized void limit(String key, int max, long window, String message) {
        long now = System.currentTimeMillis();
        if (now >= nextCleanup) {
            attempts.entrySet().removeIf(e -> e.getValue().isEmpty() || e.getValue().getLast() <= now - window);
            nextCleanup = now + 60_000;
        }
        if (!attempts.containsKey(key) && attempts.size() >= 20000)
            throw new ApiError(429, "请求繁忙，请稍后重试");
        ArrayDeque<Long> recent = attempts.computeIfAbsent(key, ignored -> new ArrayDeque<>());
        synchronized (recent) {
            while (!recent.isEmpty() && recent.getFirst() < now - window) recent.removeFirst();
            if (recent.size() >= max) throw new ApiError(429, message);
            recent.addLast(now);
        }
    }
    private String clientIp(HttpServletRequest request) {
        String remote = request.getRemoteAddr();
        if (trustProxy && remote != null && (remote.equals("127.0.0.1") || remote.equals("::1") || remote.equals("0:0:0:0:0:0:0:1"))) {
            String forwarded = request.getHeader("X-Real-IP");
            if (forwarded != null && forwarded.matches("[0-9a-fA-F:.]{3,45}")) return forwarded;
        }
        return remote == null ? "unknown" : remote;
    }
}
