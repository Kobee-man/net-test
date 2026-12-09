package edu.mailpractice;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

/** Persistent mail content and per-user state deliberately live in separate tables. */
public final class Domain {
    private Domain() {}

    @Entity(name = "Account") @Table(name = "mail_accounts", indexes=@Index(name="idx_account_created", columnList="createdAt"))
    public static class Account {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY) public Long id;
        @Column(nullable = false, unique = true, length = 254) public String email;
        @Column(nullable = false, length = 80) public String displayName;
        @Column(nullable = false, length = 100) public String passwordHash;
        public String role = "USER";
        public boolean active = true;
        @org.hibernate.annotations.ColumnDefault("false") public boolean banned;
        @Column(length = 300) public String banReason;
        public Instant createdAt = Instant.now();
    }

    @Entity(name = "LoginSession") @Table(name = "login_sessions", indexes = @Index(columnList = "accountId"))
    public static class LoginSession {
        @Id @Column(length = 64) public String tokenHash;
        public Long accountId;
        public Instant expiresAt;
    }

    @Entity(name = "MailMessage") @Table(name = "mail_messages", indexes = {@Index(columnList = "sender,receivedAt"), @Index(name="idx_message_received", columnList="receivedAt")})
    public static class MailMessage {
        @Id @Column(length = 36) public String id = UUID.randomUUID().toString();
        @Column(nullable = false, length = 254) public String sender;
        @Column(nullable = false, length = 6000) public String recipients;
        @Column(length = 300) public String subject;
        @Lob public String body;
        @Column(length = 160) public String preview;
        @Column(length = 254, unique = true) public String deliveryKey;
        @Column(length = 1000) public String inReplyTo;
        @Column(length = 1000) public String rfcMessageId;
        public Instant receivedAt = Instant.now();
    }

    @Entity(name = "DeliveryJob") @Table(name = "delivery_jobs", uniqueConstraints = @UniqueConstraint(columnNames = {"accountId", "requestId"}),
        indexes = {@Index(columnList = "status,nextAttemptAt"), @Index(columnList = "accountId,createdAt"), @Index(name="idx_job_created", columnList="createdAt")})
    public static class DeliveryJob {
        @Id @Column(length=36) public String id = UUID.randomUUID().toString();
        public Long accountId;
        @Column(length=80) public String requestId;
        @Column(length=64) public String payloadHash;
        @Column(length=6000) public String recipients;
        @Column(length=300) public String subject;
        @Lob @Column(columnDefinition="LONGBLOB") public byte[] mime;
        public boolean external;
        @org.hibernate.annotations.ColumnDefault("false") public boolean archived;
        @Column(length=254) public String sender;
        public String status = "QUEUED";
        public int attempts;
        @Column(length=300) public String result;
        public Instant createdAt = Instant.now();
        public Instant nextAttemptAt = Instant.now();
        public Instant updatedAt = Instant.now();
    }

    @Entity(name = "MailboxBinding") @Table(name = "mailbox_bindings",
        uniqueConstraints = @UniqueConstraint(name="uk_binding_owner_email", columnNames={"accountId","email"}),
        indexes = {@Index(name="idx_binding_owner_active", columnList="accountId,active"),
            @Index(name="idx_binding_sync_due", columnList="autoSyncEnabled,nextSyncAt,id")})
    public static class MailboxBinding {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY) public Long id;
        @Column(nullable=false) public Long accountId;
        public boolean active = true;
        public String provider;
        @Column(length=254) public String email;
        @Column(length=1000) public String encryptedSecret;
        public String smtpHost;
        public int smtpPort;
        @org.hibernate.annotations.ColumnDefault("true") public boolean smtpImplicitTls = true;
        public String imapHost;
        public int imapPort;
        public Instant lastSyncAt;
        @Column(length=300) public String syncResult;
        public String uidValidity;
        public long lastUid;
        @org.hibernate.annotations.ColumnDefault("true") public boolean autoSyncEnabled = true;
        public Instant nextSyncAt;
        public Instant lastSyncAttemptAt;
        @org.hibernate.annotations.ColumnDefault("0") public int syncFailures;
    }

    @Entity(name = "MailboxEntry") @Table(name = "mailbox_entries",
        uniqueConstraints = @UniqueConstraint(columnNames = {"accountId", "messageId", "originalFolder"}),
        indexes = {@Index(name = "idx_mailbox_owner_folder_time_id", columnList = "accountId,folder,createdAt,id"), @Index(name="idx_mailbox_folder_time_id", columnList="folder,createdAt,id")})
    public static class MailboxEntry {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY) public Long id;
        public Long accountId;
        @Column(length = 36) public String messageId;
        @Column(length = 16) public String folder;
        @Column(length = 16) public String originalFolder;
        @Column(length = 16) public String previousFolder;
        public boolean isRead;
        public boolean starred;
        public Instant createdAt = Instant.now();
    }

    @Entity(name = "Attachment") @Table(name = "mail_attachments", indexes = {
        @Index(columnList = "messageId"), @Index(columnList = "ownerId")})
    public static class Attachment {
        @Id @Column(length = 36) public String id = UUID.randomUUID().toString();
        public Long ownerId;
        @Column(length = 36) public String messageId;
        @Column(length = 36) public String draftId;
        @Column(length = 200) public String filename;
        @Column(length = 150) public String mediaType;
        public long fileSize;
        @Column(length = 36) public String storageKey;
        public Instant createdAt = Instant.now();
    }

    @Entity(name = "Draft") @Table(name = "mail_drafts", indexes = @Index(columnList = "accountId,updatedAt"))
    public static class Draft {
        @Id @Column(length = 36) public String id = UUID.randomUUID().toString();
        public Long accountId;
        @Column(length = 6000) public String recipients = "";
        @Column(length = 300) public String subject = "";
        @Lob public String body = "";
        public Instant updatedAt = Instant.now();
    }

    @Entity(name = "AdminAudit") @Table(name = "admin_audits", indexes = @Index(name="idx_audit_time_id", columnList="createdAt,id"))
    public static class AdminAudit {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY) public Long id;
        @Column(nullable=false) public Long actorId;
        @Column(nullable=false, length=254) public String actorEmail;
        @Column(nullable=false, length=32) public String action;
        @Column(nullable=false, length=80) public String target;
        @Column(nullable=false, length=300) public String reason;
        @Column(nullable=false, length=80) public String changeSummary;
        public Instant createdAt = Instant.now();
    }

    @Entity(name = "Contact") @Table(name = "mail_contacts",
        uniqueConstraints = @UniqueConstraint(columnNames = {"accountId", "email"}),
        indexes = @Index(columnList = "accountId,email"))
    public static class Contact {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY) public Long id;
        public Long accountId;
        @Column(length = 80) public String name;
        @Column(length = 254) public String email;
    }

    /** Cached per-user analysis of one message; the message body itself is never copied here. */
    @Entity(name = "AiAnalysis") @Table(name = "mail_ai_analyses",
        uniqueConstraints = @UniqueConstraint(name = "uk_ai_owner_message", columnNames = {"accountId", "messageId"}),
        indexes = {@Index(name = "idx_ai_owner_message", columnList = "accountId,messageId"),
            @Index(name = "idx_ai_created", columnList = "createdAt")})
    public static class AiAnalysis {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY) public Long id;
        @Column(nullable = false) public Long accountId;
        @Column(nullable = false, length = 36) public String messageId;
        @Column(nullable = false, length = 16) public String riskLevel = "SAFE";
        public int riskScore;
        @Column(length = 40) public String category;
        @Column(length = 400) public String summary;
        @Lob public String reasonsJson;
        @Lob public String keywordsJson;
        @Column(nullable = false, length = 16) public String engine = "RULES";
        @Column(length = 24) public String provider;
        @Column(length = 60) public String model;
        @Column(length = 200) public String note;
        public Instant createdAt = Instant.now();
        public Instant updatedAt = Instant.now();
    }

    /** One user's own AI provider key, encrypted with the project secret; never returned in clear. */
    @Entity(name = "AiSetting") @Table(name = "mail_ai_settings")
    public static class AiSetting {
        @Id public Long accountId;
        @Column(nullable = false, length = 24) public String provider;
        @Column(nullable = false, length = 100) public String model;
        @Column(nullable = false, length = 2000) public String encryptedKey;
        @Column(nullable = false, length = 8) public String keyHint;
        public Instant createdAt = Instant.now();
        public Instant updatedAt = Instant.now();
        public Instant verifiedAt;
    }
}
