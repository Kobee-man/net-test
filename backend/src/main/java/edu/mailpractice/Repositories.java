package edu.mailpractice;

import edu.mailpractice.Domain.*;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.domain.*;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.data.repository.query.Param;
import java.time.Instant;
import java.util.*;

@Configuration
@EnableJpaRepositories(considerNestedRepositories = true)
public class Repositories {
    public interface Accounts extends JpaRepository<Account, Long> {
        @Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
        @Query("select a from Account a where a.id = :id")
        Optional<Account> lock(@Param("id") Long id);
        Optional<Account> findByEmail(String email);
        List<Account> findAllByOrderByIdAsc();
    }
    public interface Audits extends JpaRepository<AdminAudit, Long> {}
    public interface Sessions extends JpaRepository<LoginSession, String> {
        void deleteByAccountId(Long id);
    }
    public interface Messages extends JpaRepository<MailMessage, String> {
        boolean existsByDeliveryKey(String key);
        interface Summary { String getId(); String getSender(); String getRecipients(); String getSubject(); String getPreview(); Instant getReceivedAt(); }
        List<Summary> findSummaryByIdIn(Collection<String> ids);
    }
    public interface Jobs extends JpaRepository<DeliveryJob, String> {
        Optional<DeliveryJob> findByAccountIdAndRequestId(Long uid, String requestId);
        interface JobSummary {
            String getId(); String getRequestId(); String getRecipients(); String getSubject(); String getStatus(); String getSender();
            int getAttempts(); String getResult(); Instant getCreatedAt(); Instant getUpdatedAt();
        }
        List<JobSummary> findTop20SummaryByAccountIdOrderByCreatedAtDesc(Long uid);
        Optional<JobSummary> findSummaryByIdAndAccountId(String id, Long uid);
        @Query("select j.id from DeliveryJob j where j.status='QUEUED' and j.nextAttemptAt <= :now order by j.nextAttemptAt")
        List<String> ready(@Param("now") Instant now, Pageable limit);
        @Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
        @Query("select j from DeliveryJob j where j.id=:id")
        Optional<DeliveryJob> lock(@Param("id") String id);
        @Query("select j.id from DeliveryJob j where j.status='SENDING' and j.updatedAt < :cutoff")
        List<String> stale(@Param("cutoff") Instant cutoff);
        @Query("select j.id from DeliveryJob j where j.status='ACCEPTED' and j.archived=false and j.nextAttemptAt<=:now order by j.nextAttemptAt")
        List<String> awaitingArchive(@Param("now") Instant now, Pageable limit);
    }
    public interface Bindings extends JpaRepository<MailboxBinding, Long> {
        List<MailboxBinding> findByAccountIdOrderByIdAsc(Long uid);
        Optional<MailboxBinding> findByIdAndAccountId(Long id, Long uid);
        Optional<MailboxBinding> findByAccountIdAndActiveTrue(Long uid);
        Optional<MailboxBinding> findByAccountIdAndEmail(Long uid, String email);
        long countByAccountId(Long uid);
        interface SyncTarget { Long getId(); Long getAccountId(); }
        @Query("select b.id as id, b.accountId as accountId from MailboxBinding b join Account a on a.id=b.accountId " +
            "where a.active=true and a.banned=false and b.autoSyncEnabled=true and (b.nextSyncAt is null or b.nextSyncAt<=:now) " +
            "order by b.nextSyncAt,b.id")
        List<SyncTarget> dueForSync(@Param("now") Instant now, Pageable limit);
    }
    public interface Entries extends JpaRepository<MailboxEntry, Long> {
        @Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
        @Query("select e from MailboxEntry e where e.id=:id")
        Optional<MailboxEntry> lock(@Param("id") Long id);
        boolean existsByAccountIdAndMessageId(Long accountId, String messageId);
        List<MailboxEntry> findByAccountId(Long accountId);
        interface FolderCount { String getFolder(); long getTotal(); }
        @Query("select e.folder as folder, count(e) as total from MailboxEntry e where e.accountId=:uid group by e.folder")
        List<FolderCount> folderCounts(@Param("uid") Long uid);
        long countByAccountIdAndFolderAndIsReadFalse(Long uid, String folder);
        long countByAccountIdAndStarredTrueAndFolderNot(Long uid, String folder);
        Page<MailboxEntry> findByAccountIdAndFolder(Long uid, String folder, Pageable page);

        @Query("select e from MailboxEntry e join MailMessage m on m.id = e.messageId " +
            "where e.accountId = :uid and (:folder is null or e.folder = :folder) " +
            "and (:starred = false or (e.starred = true and e.folder <> 'TRASH')) " +
            "and (:q = '' or lower(m.subject) like lower(concat('%', :q, '%')) " +
            "or m.body like concat('%', :q, '%') " +
            "or lower(m.sender) like lower(concat('%', :q, '%'))) " +
            "and (:sender = '' or m.sender = :sender) " +
            "and (:afterTime is null or e.createdAt >= :afterTime) " +
            "and (:beforeTime is null or e.createdAt < :beforeTime)")
        Page<MailboxEntry> search(@Param("uid") Long uid, @Param("folder") String folder,
            @Param("starred") boolean starred, @Param("q") String q, @Param("sender") String sender,
            @Param("afterTime") Instant afterTime, @Param("beforeTime") Instant beforeTime, Pageable pageable);
    }
    public interface Attachments extends JpaRepository<Attachment, String> {
        List<Attachment> findByMessageId(String messageId);
        List<Attachment> findByDraftId(String draftId);
    }
    public interface Drafts extends JpaRepository<Draft, String> {
        long countByAccountId(Long uid);
        List<Draft> findByAccountIdOrderByUpdatedAtDesc(Long accountId);
    }
    public interface Contacts extends JpaRepository<Contact, Long> {
        List<Contact> findByAccountIdOrderByNameAsc(Long accountId);
        @Query("select c from Contact c where c.accountId = :uid and " +
            "(lower(c.name) like lower(concat(:q, '%')) or lower(c.email) like lower(concat(:q, '%')))")
        List<Contact> suggest(@Param("uid") Long uid, @Param("q") String q, Pageable pageable);
    }
    public interface AiAnalyses extends JpaRepository<AiAnalysis, Long> {
        Optional<AiAnalysis> findByAccountIdAndMessageId(Long accountId, String messageId);
        List<AiAnalysis> findByAccountIdAndMessageIdIn(Long accountId, Collection<String> messageIds);
    }
    public interface AiSettings extends JpaRepository<AiSetting, Long> {}
}
