package edu.mailpractice;

import org.junit.jupiter.api.Test;
import javax.imageio.ImageIO;
import java.io.ByteArrayInputStream;
import java.util.Base64;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.time.*;
import static org.assertj.core.api.Assertions.*;

class CaptchaServiceTest {
    static final class MutableClock extends Clock {
        Instant current; MutableClock(Instant current) { this.current = current; }
        public ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(ZoneId zone) { return this; }
        public Instant instant() { return current; }
    }
    @Test void imageDoesNotContainAnswerAndChallengeIsOneUse() throws Exception {
        CaptchaService service = new CaptchaService(Clock.systemUTC(), () -> "ABCDE");
        CaptchaService.ChallengeView challenge = service.issue();
        assertThat(challenge.image()).startsWith("data:image/png;base64,");
        assertThat(challenge.image()).doesNotContain("ABCDE");
        var pixels = ImageIO.read(new ByteArrayInputStream(Base64.getDecoder().decode(challenge.image().split(",", 2)[1])));
        assertThat(pixels.getWidth()).isEqualTo(220);
        assertThat(pixels.getHeight()).isEqualTo(70);
        service.verify(challenge.id(), "abcde");
        assertThatThrownBy(() -> service.verify(challenge.id(), "ABCDE"))
            .isInstanceOf(ApiError.class).hasMessageContaining("失效");
    }

    @Test void concurrentReplayOnlySucceedsOnce() throws Exception {
        CaptchaService service = new CaptchaService(Clock.systemUTC(), () -> "ABCDE");
        String id = service.issue().id();
        AtomicInteger successes = new AtomicInteger();
        try (var pool = Executors.newFixedThreadPool(8)) {
            var tasks = new java.util.ArrayList<Callable<Void>>();
            for (int i = 0; i < 20; i++) tasks.add(() -> {
                try { service.verify(id, "ABCDE"); successes.incrementAndGet(); } catch (ApiError ignored) { }
                return null;
            });
            for (var future : pool.invokeAll(tasks)) future.get();
        }
        assertThat(successes.get()).isEqualTo(1);
    }

    @Test void wrongAnswersExpireTheChallengeAfterFiveAttempts() {
        CaptchaService service = new CaptchaService(Clock.systemUTC(), () -> "ABCDE");
        CaptchaService.ChallengeView challenge = service.issue();
        for (int i = 0; i < 5; i++)
            assertThatThrownBy(() -> service.verify(challenge.id(), "ZZZZZ")).isInstanceOf(ApiError.class);
        assertThatThrownBy(() -> service.verify(challenge.id(), "ABCDE"))
            .isInstanceOf(ApiError.class).hasMessageContaining("失效");
    }

    @Test void expiredChallengeCannotBeUsed() {
        Instant now = Instant.parse("2026-11-22T00:00:00Z");
        MutableClock clock = new MutableClock(now);
        CaptchaService service = new CaptchaService(clock, () -> "ABCDE");
        CaptchaService.ChallengeView challenge = service.issue();
        clock.current = now.plusSeconds(181);
        assertThatThrownBy(() -> service.verify(challenge.id(), "ABCDE")).isInstanceOf(ApiError.class);
    }
}
