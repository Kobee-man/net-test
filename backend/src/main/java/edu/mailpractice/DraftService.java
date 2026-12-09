package edu.mailpractice;

import edu.mailpractice.Domain.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Instant;
import java.util.*;

@Service
public class DraftService {
    private final Repositories.Drafts drafts;
    private final Repositories.Attachments attachments;
    private final StorageService storage;
    public DraftService(Repositories.Drafts drafts, Repositories.Attachments attachments, StorageService storage) {
        this.drafts = drafts; this.attachments = attachments; this.storage = storage;
    }
    public Draft own(Long uid, String id) { return drafts.findById(id).filter(d -> uid.equals(d.accountId)).orElseThrow(ApiError::missing); }
    public Map<String, Object> view(Draft d) {
        return Map.of("id", d.id, "recipients", d.recipients, "subject", d.subject, "body", d.body,
            "updatedAt", d.updatedAt, "attachments", attachments.findByDraftId(d.id).stream().map(storage::view).toList());
    }
    public List<Map<String, Object>> list(Long uid) { return drafts.findByAccountIdOrderByUpdatedAtDesc(uid).stream().map(this::view).toList(); }
    @Transactional
    public Map<String, Object> save(Long uid, String id, String recipients, String subject, String body, List<String> ids) {
        Draft d = id == null || id.isBlank() ? new Draft() : own(uid, id);
        d.accountId = uid; d.recipients = recipients; d.subject = subject; d.body = body; d.updatedAt = Instant.now();
        List<Attachment> selected = ids.stream().distinct().map(a -> storage.ownedPending(uid, a)).toList();
        if (selected.size()>10 || selected.stream().mapToLong(a -> a.fileSize).sum()>10*1024*1024)
            throw ApiError.bad("每封邮件最多10个附件，合计不超过10MB");
        for (Attachment a : selected) if (a.draftId != null && !a.draftId.equals(d.id)) throw ApiError.bad("附件已关联其他草稿");
        drafts.save(d);
        for (Attachment old : attachments.findByDraftId(d.id)) if (!ids.contains(old.id)) { old.draftId = null; attachments.save(old); }
        for (Attachment a : selected) { a.draftId = d.id; attachments.save(a); }
        return view(d);
    }
    @Transactional
    public void delete(Long uid, String id) {
        Draft d = own(uid, id);
        for (Attachment a : attachments.findByDraftId(d.id)) { a.draftId = null; attachments.save(a); }
        drafts.delete(d);
    }
    @Transactional
    public void finishSubmission(Long uid, String draftId, List<Attachment> files) {
        if (draftId != null && !draftId.isBlank()) delete(uid, draftId);
        // MIME ingest has created durable message-owned copies. Retire staging metadata/files.
        for (Attachment a : files) storage.deletePending(uid, a.id);
    }
}
