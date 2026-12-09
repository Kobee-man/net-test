package edu.mailpractice;

import edu.mailpractice.Domain.*;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.slf4j.*;
import java.time.*;
import java.util.*;

@Service
public class DeliveryService {
    private static final Logger LOG=LoggerFactory.getLogger(DeliveryService.class);
    private final Repositories.Jobs jobs;
    private final Repositories.Accounts accounts;
    private final ExternalMailboxService external;
    private final MailService mail;
    private final TransactionTemplate tx;
    public DeliveryService(Repositories.Jobs jobs, Repositories.Accounts accounts, ExternalMailboxService external,
                           MailService mail, PlatformTransactionManager manager) {
        this.jobs=jobs; this.accounts=accounts; this.external=external; this.mail=mail; tx=new TransactionTemplate(manager);
    }
    public Map<String,Object> view(Repositories.Jobs.JobSummary j) {
        Map<String,Object> result=new LinkedHashMap<>(Map.of("id",j.getId(),"requestId",j.getRequestId(),"recipients",j.getRecipients(),"subject",j.getSubject(),
            "status",j.getStatus(),"attempts",j.getAttempts(),"result",j.getResult()==null ? "" : j.getResult(),"createdAt",j.getCreatedAt(),"updatedAt",j.getUpdatedAt()));
        result.put("sender",j.getSender()); return result;
    }
    public List<Map<String,Object>> list(Long uid) { return jobs.findTop20SummaryByAccountIdOrderByCreatedAtDesc(uid).stream().map(this::view).toList(); }
    public Map<String,Object> own(Long uid,String id) { return view(jobs.findSummaryByIdAndAccountId(id,uid).orElseThrow(ApiError::missing)); }
    @Scheduled(fixedDelay=3000)
    public void retry() {
        for (String id : jobs.stale(Instant.now().minusSeconds(300))) tx.executeWithoutResult(s -> {
            DeliveryJob j=jobs.lock(id).orElseThrow(ApiError::missing);
            if (j.status.equals("SENDING") && j.updatedAt.isBefore(Instant.now().minusSeconds(300))) {
                j.status=j.external ? "UNKNOWN" : "QUEUED"; j.updatedAt=Instant.now(); j.result="进程中断后恢复：外部提交需人工确认，本地提交可安全重试"; jobs.save(j);
            }
        });
        for (String id : jobs.ready(Instant.now(),PageRequest.of(0,10))) {
            try { send(id); } catch (Exception error) { LOG.warn("Delivery task {} deferred ({})",id,error.getClass().getSimpleName()); }
        }
        for (String id : jobs.awaitingArchive(Instant.now(),PageRequest.of(0,10))) archive(id);
    }
    public void send(String id) {
        DeliveryJob j=tx.execute(s -> {
            DeliveryJob current=jobs.lock(id).orElseThrow(ApiError::missing);
            if (!current.status.equals("QUEUED") || current.nextAttemptAt.isAfter(Instant.now())) return null;
            current.status="SENDING"; current.attempts++; current.updatedAt=Instant.now(); return jobs.save(current);
        });
        if (j==null) return;
        try {
            Account user=accounts.findById(j.accountId).filter(a -> a.active && !a.banned).orElseThrow(() -> ApiError.bad("发件账户已停用"));
            if (j.external) {
                MailboxBinding b=external.senderBinding(j.accountId,j.sender).orElseThrow(() -> ApiError.bad("外部绑定已解除或变化"));
                external.send(b,j.mime);
                // Commit the provider acknowledgement BEFORE archiving; an archive failure never resends SMTP.
                finish(j.id,"ACCEPTED","官方SMTP已接受；不代表已进入收件箱");
                archive(j.id);
            } else {
                mail.deliverLocal(user.id,user.email,Arrays.asList(j.recipients.split(",")),j.mime,"job:"+j.id);
                finish(j.id,"DELIVERED","邮件已送达本系统收件箱");
            }
        } catch (ExternalMailboxService.DeliveryFailure failure) {
            if (failure.uncertain) finish(j.id,"UNKNOWN","提交后未确认结果，请到官方邮箱已发送/退信中核实，系统不会自动重发");
            else if (failure.permanent) finish(j.id,"FAILED","SMTP认证失败，请检查授权码并重新绑定");
            else defer(j,"连接SMTP失败，稍后自动重试");
        } catch (ApiError invalid) { finish(j.id,"FAILED",invalid.getMessage()); }
        catch (Exception error) {
            if (j.external) finish(j.id,"UNKNOWN","提交结果未能持久化，请到官方邮箱确认，系统不会自动重发");
            else defer(j,"本地投递暂未完成，稍后安全重试");
        }
    }
    private void archive(String id) {
        DeliveryJob job=jobs.findById(id).orElseThrow(ApiError::missing);
        if (!job.status.equals("ACCEPTED") || job.archived) return;
        try {
            mail.importExternal(job.accountId,job.recipients,job.mime,"sent:"+job.id,true);
            tx.executeWithoutResult(s -> { DeliveryJob current=jobs.lock(id).orElseThrow(ApiError::missing); current.archived=true;
                current.result="官方SMTP已接受；不代表已进入收件箱"; current.updatedAt=Instant.now(); jobs.save(current); });
        } catch (Exception error) {
            tx.executeWithoutResult(s -> { DeliveryJob current=jobs.lock(id).orElseThrow(ApiError::missing);
                current.result="官方SMTP已接受，本地归档稍后自动重试；请勿重复发送";
                current.nextAttemptAt=Instant.now().plusSeconds(30); current.updatedAt=Instant.now(); jobs.save(current); });
        }
    }
    private void defer(DeliveryJob j,String message) {
        if (j.attempts >= 5) { finish(j.id,"FAILED","自动重试5次仍未完成，请排查后新建发送请求"); return; }
        tx.executeWithoutResult(s -> {
            DeliveryJob current=jobs.lock(j.id).orElseThrow(ApiError::missing);
            current.status="QUEUED"; current.result=message; current.updatedAt=Instant.now();
            current.nextAttemptAt=Instant.now().plusSeconds(Math.min(3600,15L << Math.min(8,current.attempts))); jobs.save(current);
        });
    }
    private void finish(String id,String status,String result) {
        tx.executeWithoutResult(s -> { DeliveryJob j=jobs.lock(id).orElseThrow(ApiError::missing); j.status=status; j.result=result; j.updatedAt=Instant.now(); jobs.save(j); });
    }
}
