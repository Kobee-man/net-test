package edu.mailpractice;

import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.slf4j.*;
import java.time.Instant;
import java.util.Set;
import java.util.concurrent.*;

/** Network work never occupies Spring's delivery scheduler thread or an unbounded queue. */
@Service
public class MailboxSyncScheduler {
    private static final Logger LOG=LoggerFactory.getLogger(MailboxSyncScheduler.class);
    private final Repositories.Bindings bindings;
    private final ExternalMailboxService external;
    private final boolean enabled;
    private final Set<Long> running=ConcurrentHashMap.newKeySet();
    private final ThreadPoolExecutor workers=new ThreadPoolExecutor(2,2,0,TimeUnit.SECONDS,new SynchronousQueue<>(),r -> {
        Thread thread=new Thread(r,"mailbox-sync"); thread.setDaemon(true); return thread;
    },new ThreadPoolExecutor.AbortPolicy());

    public MailboxSyncScheduler(Repositories.Bindings bindings,ExternalMailboxService external,
        @Value("${mail-system.sync.enabled:true}") boolean enabled) {
        this.bindings=bindings; this.external=external; this.enabled=enabled;
    }
    @Scheduled(fixedDelayString="${mail-system.sync.scan-delay-ms:5000}",initialDelayString="${mail-system.sync.initial-delay-ms:15000}")
    public void tick() {
        if (!enabled || workers.isShutdown()) return;
        for (var target:bindings.dueForSync(Instant.now(),PageRequest.of(0,20))) {
            if (!running.add(target.getId())) continue;
            try {
                workers.execute(() -> {
                    try { external.syncIfDue(target.getAccountId(),target.getId()); }
                    catch (ApiError error) {
                        // No provider exception, address, authorization code or MIME goes into logs.
                        if (error.status!=409 && error.status!=404) LOG.info("Mailbox sync {} deferred (HTTP {})",target.getId(),error.status);
                    } catch (Exception error) { LOG.warn("Mailbox sync {} deferred ({})",target.getId(),error.getClass().getSimpleName()); }
                    finally { running.remove(target.getId()); }
                });
            } catch (RejectedExecutionException full) { running.remove(target.getId()); break; }
        }
    }
    @PreDestroy public void close() { workers.shutdownNow(); }
}
