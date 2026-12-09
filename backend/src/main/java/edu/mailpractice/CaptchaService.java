package edu.mailpractice;

import org.springframework.stereotype.Service;
import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.Clock;
import java.util.*;
import java.util.function.Supplier;

/** Bounded, short-lived, one-use challenges. PNG contains no answer metadata. */
@Service
public class CaptchaService {
    private static final String ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ";
    private final SecureRandom random = new SecureRandom();
    private final Map<String, Challenge> challenges = new HashMap<>();
    private final Clock clock;
    private final Supplier<String> answers;
    public record ChallengeView(String id, String image, long expiresAt) {}
    private static final class Challenge {
        final byte[] digest; final long expiresAt; int failures;
        Challenge(byte[] digest, long expiresAt) { this.digest = digest; this.expiresAt = expiresAt; }
    }
    public CaptchaService() { this.clock = Clock.systemUTC(); this.answers = this::randomAnswer; }
    // Tests inject a generator from test sources; no production bypass setting or endpoint.
    CaptchaService(Clock clock, Supplier<String> answers) { this.clock = clock; this.answers = answers; }
    public synchronized ChallengeView issue() {
        long now = clock.millis();
        challenges.values().removeIf(challenge -> challenge.expiresAt <= now);
        if (challenges.size() >= 5000) throw new ApiError(429, "验证请求繁忙，请稍后重试");
        String answer = answers.get();
        byte[] bytes = new byte[24]; random.nextBytes(bytes);
        String id = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        String image = png(answer);
        long expires = now + 180_000;
        challenges.put(id, new Challenge(digest(id, answer), expires));
        return new ChallengeView(id, image, expires);
    }
    public synchronized void verify(String id, String answer) {
        if (id == null || id.length() > 100 || answer == null || answer.length() > 10)
            throw ApiError.bad("验证码无效，请刷新后重试");
        Challenge challenge = challenges.get(id);
        if (challenge == null || challenge.expiresAt <= clock.millis()) {
            challenges.remove(id);
            throw ApiError.bad("验证码已失效，请刷新后重试");
        }
        if (MessageDigest.isEqual(challenge.digest, digest(id, answer.strip().toUpperCase(Locale.ROOT)))) {
            challenges.remove(id); return;
        }
        if (++challenge.failures >= 5) challenges.remove(id);
        throw ApiError.bad("验证码不正确，请重新输入");
    }
    private String randomAnswer() {
        StringBuilder value = new StringBuilder(5);
        for (int i = 0; i < 5; i++) value.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
        return value.toString();
    }
    private byte[] digest(String id, String answer) {
        try { return MessageDigest.getInstance("SHA-256").digest((id + ":" + answer).getBytes(StandardCharsets.UTF_8)); }
        catch (NoSuchAlgorithmException error) { throw new IllegalStateException(error); }
    }
    private String png(String answer) {
        BufferedImage image = new BufferedImage(220, 70, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            graphics.setColor(new Color(241, 243, 237)); graphics.fillRect(0, 0, 220, 70);
            graphics.setColor(new Color(160, 176, 163));
            for (int i = 0; i < 7; i++) graphics.drawLine(random.nextInt(220), random.nextInt(70), random.nextInt(220), random.nextInt(70));
            graphics.setFont(new Font("SansSerif", Font.BOLD, 31));
            for (int i = 0; i < answer.length(); i++) {
                AffineTransform original = graphics.getTransform();
                graphics.translate(25 + i * 36, 48 + random.nextInt(7));
                graphics.rotate((random.nextDouble() - .5) * .4);
                graphics.setColor(new Color(42 + random.nextInt(30), 62 + random.nextInt(30), 48 + random.nextInt(30)));
                graphics.drawString(String.valueOf(answer.charAt(i)), 0, 0);
                graphics.setTransform(original);
            }
            for (int i = 0; i < 30; i++) {
                graphics.setColor(new Color(150, 156, 140)); graphics.fillOval(random.nextInt(220), random.nextInt(70), 2, 2);
            }
        } finally { graphics.dispose(); }
        try {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            if (!ImageIO.write(image, "png", output)) throw new IOException("PNG writer unavailable");
            return "data:image/png;base64," + Base64.getEncoder().encodeToString(output.toByteArray());
        } catch (IOException error) { throw new IllegalStateException("验证码生成失败", error); }
    }
}
