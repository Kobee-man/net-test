package edu.mailpractice;

import edu.mailpractice.Domain.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.*;
import org.springframework.transaction.annotation.Transactional;
import java.io.*;
import java.nio.file.*;
import java.util.*;

@Service
public class StorageService {
    public static final long MAX_FILE = 10 * 1024 * 1024;
    private final Path root;
    private final Repositories.Attachments attachments;
    private final Repositories.Entries entries;

    public StorageService(@Value("${mail-system.storage}") String location,
        Repositories.Attachments attachments, Repositories.Entries entries) throws IOException {
        root = Path.of(location).toAbsolutePath().normalize(); Files.createDirectories(root);
        this.attachments = attachments; this.entries = entries;
    }
    @Transactional(rollbackFor = Exception.class)
    public Attachment store(Long ownerId, String messageId, String filename, String mediaType, byte[] bytes) throws IOException {
        if (bytes.length > MAX_FILE) throw ApiError.bad("单个附件不能超过10MB");
        Attachment a = new Attachment(); a.ownerId = ownerId; a.messageId = messageId;
        a.filename = cleanName(filename); a.fileSize = bytes.length;
        a.mediaType = mediaType == null || mediaType.length() > 150 ? "application/octet-stream" : mediaType;
        a.storageKey = UUID.randomUUID().toString(); Path file = path(a);
        Files.write(file, bytes, StandardOpenOption.CREATE_NEW);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCompletion(int status) {
                    if (status != STATUS_COMMITTED) try { Files.deleteIfExists(file); } catch (IOException ignored) { }
                }
            });
        }
        try { return attachments.save(a); }
        catch (RuntimeException error) { Files.deleteIfExists(file); throw error; }
    }
    public Attachment ownedPending(Long uid, String id) {
        Attachment a = attachments.findById(id).orElseThrow(ApiError::missing);
        if (!uid.equals(a.ownerId) || a.messageId != null) throw ApiError.missing();
        return a;
    }
    public Attachment accessible(Long uid, String id) {
        Attachment a = attachments.findById(id).orElseThrow(ApiError::missing);
        boolean allowed = a.messageId == null ? uid.equals(a.ownerId) : entries.existsByAccountIdAndMessageId(uid, a.messageId);
        if (!allowed) throw ApiError.missing(); return a;
    }
    public Path path(Attachment a) {
        Path resolved = root.resolve(a.storageKey).normalize();
        if (!resolved.getParent().equals(root)) throw ApiError.missing();
        return resolved;
    }
    public byte[] bytes(Attachment a) throws IOException { return Files.readAllBytes(path(a)); }
    @Transactional
    public void deletePending(Long uid, String id) {
        Attachment a = ownedPending(uid, id); attachments.delete(a);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() { try { Files.deleteIfExists(path(a)); } catch (IOException ignored) { } }
        });
    }
    public Map<String, Object> view(Attachment a) {
        return Map.of("id", a.id, "filename", a.filename, "size", a.fileSize, "mediaType", a.mediaType);
    }
    private String cleanName(String filename) {
        String value = filename == null ? "attachment.bin" : filename.replaceAll("[\\\\/\\r\\n\\x00-\\x1f]", "_");
        return value.substring(0, Math.min(180, value.length()));
    }
}
