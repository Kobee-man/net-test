package edu.mailpractice;

import edu.mailpractice.Domain.*;
import jakarta.mail.*;
import jakarta.mail.internet.*;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import java.io.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

@Service
public class ExternalMailboxService {
    /** Messages fetched per IMAP round trip; the run keeps fetching until the backlog is drained. */
    static final int FETCH_BATCH=200;
    /** One remote message above this size cannot be stored; it is skipped instead of blocking the mailbox. */
    static final long MAX_MESSAGE_BYTES=16L*1024*1024;
    private final Repositories.Bindings bindings;
    private final Repositories.Accounts accounts;
    private final SecretBox secrets;
    private final AuthService auth;
    private final MailService mail;
    private final TransactionTemplate tx;
    @Value("${mail-system.sync.interval-seconds:60}") private long configuredSyncInterval;
    @Value("${mail-system.sync.enabled:true}") private boolean automaticSyncAvailable;
    @Value("${mail-system.sync.max-messages-per-run:1000}") private int configuredMaxMessages;
    @Value("${mail-system.sync.run-budget-seconds:60}") private long configuredRunBudget;
    long syncIntervalSeconds() { return Math.max(30,Math.min(3600,configuredSyncInterval)); }
    int maxMessagesPerRun() { return Math.max(FETCH_BATCH,Math.min(20000,configuredMaxMessages)); }
    long runBudgetSeconds() { return Math.max(10,Math.min(600,configuredRunBudget)); }
    public ExternalMailboxService(Repositories.Bindings bindings, Repositories.Accounts accounts, SecretBox secrets,
            AuthService auth, MailService mail, PlatformTransactionManager manager) {
        this.bindings=bindings; this.accounts=accounts; this.secrets=secrets; this.auth=auth; this.mail=mail;
        tx = new TransactionTemplate(manager);
    }
    public record BindingInput(String provider, String email, String secret, String smtpHost, Integer smtpPort, String imapHost, Integer imapPort) {}
    public List<Map<String,Object>> list(Long uid) {
        return bindings.findByAccountIdOrderByIdAsc(uid).stream().map(this::view).toList();
    }
    public Map<String,Object> bind(Account user, BindingInput input) { return saveBinding(user,input,null); }
    public Map<String,Object> replace(Account user, BindingInput input) {
        return replace(user,binding(user.id).orElseThrow(() -> new ApiError(409,"原绑定已解除，请刷新后重新绑定")).id,input);
    }
    public Map<String,Object> replace(Account user, Long id, BindingInput input) { return saveBinding(user,input,id); }
    public MailboxBinding own(Long uid, Long id) { return bindings.findByIdAndAccountId(id,uid).orElseThrow(ApiError::missing); }
    private Map<String,Object> saveBinding(Account user, BindingInput input, Long id) {
        MailboxBinding previous=id==null ? null : own(user.id,id);
        if (input == null || input.email() == null || input.secret() == null || input.secret().isBlank() || input.secret().length() > 500)
            throw ApiError.bad("请填写外部邮箱和授权码/应用专用密码");
        String provider = input.provider() == null ? "" : input.provider().toLowerCase(Locale.ROOT);
        String email = address(input.email());
        if (email.endsWith("@" + auth.domain())) throw ApiError.bad("绑定地址必须是外部邮箱");
        MailboxBinding b = new MailboxBinding(); b.accountId=user.id; b.provider=provider; b.email=email;
        b.encryptedSecret=secrets.seal(input.secret());
        // Official presets prevent entering a password against an unintended server.
        switch (provider) {
            case "qq" -> { requireDomain(email, "qq.com", "foxmail.com"); b.smtpHost="smtp.qq.com"; b.imapHost="imap.qq.com"; }
            case "163" -> { requireDomain(email, "163.com"); b.smtpHost="smtp.163.com"; b.imapHost="imap.163.com"; }
            case "gmail" -> { requireDomain(email, "gmail.com", "googlemail.com"); b.smtpHost="smtp.gmail.com"; b.imapHost="imap.gmail.com"; }
            default -> throw ApiError.bad("请选择QQ、163或Gmail邮箱");
        }
        b.smtpPort=465; b.imapPort=993;
        if (bindings.findByAccountIdAndEmail(user.id,email).filter(v -> !v.id.equals(id)).isPresent())
            throw new ApiError(409,"该邮箱已绑定，请修改已有绑定");
        if (id==null && bindings.countByAccountId(user.id)>=20) throw ApiError.bad("每个账户最多绑定20个邮箱");
        verifyBinding(b);
        b.syncResult="绑定验证成功，尚未同步";
        Long savedId=tx.execute(s -> {
            accounts.lock(user.id).filter(a -> a.active && !a.banned).orElseThrow(ApiError::missing);
            MailboxBinding current=id==null ? null : bindings.findByIdAndAccountId(id,user.id).orElse(null);
            if ((previous==null && current!=null) || (previous!=null && (current==null || !current.encryptedSecret.equals(previous.encryptedSecret))))
                throw new ApiError(409,"邮箱绑定已变化，请刷新后再操作");
            if (bindings.findByAccountIdAndEmail(user.id,email).filter(v -> !v.id.equals(id)).isPresent())
                throw new ApiError(409,"该邮箱已绑定，请修改已有绑定");
            if (id==null && bindings.countByAccountId(user.id)>=20) throw ApiError.bad("每个账户最多绑定20个邮箱");
            if (current!=null) {
                if (current.email.equals(b.email) && current.provider.equals(b.provider)) {
                    current.smtpHost=b.smtpHost; current.smtpPort=b.smtpPort; current.imapHost=b.imapHost; current.imapPort=b.imapPort;
                    current.smtpImplicitTls=b.smtpImplicitTls; current.encryptedSecret=b.encryptedSecret;
                    current.syncResult="授权信息已更新，同步进度保留";
                } else {
                    current.provider=b.provider; current.email=b.email; current.encryptedSecret=b.encryptedSecret;
                    current.smtpHost=b.smtpHost; current.smtpPort=b.smtpPort; current.imapHost=b.imapHost; current.imapPort=b.imapPort;
                    current.smtpImplicitTls=b.smtpImplicitTls; current.lastUid=0; current.uidValidity=null;
                    current.lastSyncAt=null; current.syncResult=b.syncResult;
                }
                current.syncFailures=0; current.nextSyncAt=current.autoSyncEnabled ? Instant.now().plusSeconds(syncIntervalSeconds()) : null;
                return bindings.save(current).id;
            } else {
                b.active=bindings.countByAccountId(user.id)==0;
                b.nextSyncAt=Instant.now().plusSeconds(syncIntervalSeconds());
                return bindings.save(b).id;
            }
        });
        return view(own(user.id,savedId));
    }
    void verifyBinding(MailboxBinding b) {
        try (Transport t = smtpSession(b).getTransport("smtp")) { t.connect(b.smtpHost,b.smtpPort,b.email,secrets.open(b.encryptedSecret)); }
        catch (MessagingException error) { throw new ApiError(502,"SMTP验证失败，请检查网络、服务开关和授权码"); }
        try (Store store = imapStore(b)) { store.connect(b.imapHost,b.imapPort,b.email,secrets.open(b.encryptedSecret)); identify(store,b); }
        catch (MessagingException error) { throw new ApiError(502,"IMAP验证失败，请检查网络、服务开关和授权码"); }
    }
    static String address(String input) {
        try {
            if (input == null || input.length() > 254 || input.contains("\r") || input.contains("\n")) throw new Exception();
            InternetAddress a = new InternetAddress(input.strip(), true); a.validate();
            if (!a.getAddress().contains("@") || a.getPersonal() != null) throw new Exception();
            return a.getAddress().toLowerCase(Locale.ROOT);
        } catch (Exception error) { throw ApiError.bad("邮箱地址格式不正确"); }
    }
    private void requireDomain(String email, String... domains) {
        if (Arrays.stream(domains).noneMatch(d -> email.endsWith("@"+d))) throw ApiError.bad("邮箱地址与所选服务商不匹配");
    }
    public Map<String,Object> view(MailboxBinding b) {
        return Map.ofEntries(Map.entry("id",b.id),Map.entry("active",b.active),Map.entry("provider",b.provider),Map.entry("email",b.email),
            Map.entry("smtpHost",b.smtpHost),Map.entry("smtpPort",b.smtpPort),Map.entry("imapHost",b.imapHost),Map.entry("imapPort",b.imapPort),
            Map.entry("lastSyncAt",b.lastSyncAt==null ? "" : b.lastSyncAt),Map.entry("syncResult",b.syncResult==null ? "" : b.syncResult),Map.entry("lastUid",b.lastUid),
            Map.entry("autoSyncEnabled",b.autoSyncEnabled),Map.entry("autoSyncAvailable",automaticSyncAvailable),
            Map.entry("syncIntervalSeconds",syncIntervalSeconds()),Map.entry("syncFailures",b.syncFailures),
            Map.entry("nextSyncAt",b.nextSyncAt==null ? "" : b.nextSyncAt),
            Map.entry("lastSyncAttemptAt",b.lastSyncAttemptAt==null ? "" : b.lastSyncAttemptAt),Map.entry("syncing",syncing.containsKey(b.id)));
    }
    public Map<String,Object> autoSync(Long uid,Long id,boolean enabled) {
        return tx.execute(s -> {
            accounts.lock(uid).filter(a -> a.active && !a.banned).orElseThrow(ApiError::missing);
            MailboxBinding b=own(uid,id); b.autoSyncEnabled=enabled; b.syncFailures=0;
            b.nextSyncAt=enabled ? Instant.now().plusSeconds(syncIntervalSeconds()) : null;
            return view(bindings.save(b));
        });
    }
    public Optional<MailboxBinding> binding(Long uid) { return bindings.findByAccountIdAndActiveTrue(uid); }
    public Optional<MailboxBinding> senderBinding(Long uid, String email) { return bindings.findByAccountIdAndEmail(uid,email); }
    public Map<String,Object> activate(Long uid, Long id) {
        return tx.execute(s -> {
            accounts.lock(uid).filter(a -> a.active && !a.banned).orElseThrow(ApiError::missing);
            MailboxBinding target=own(uid,id);
            for (MailboxBinding b:bindings.findByAccountIdOrderByIdAsc(uid)) { b.active=b.id.equals(target.id); bindings.save(b); }
            return view(target);
        });
    }
    public void unbind(Long uid) { binding(uid).ifPresent(b -> unbind(uid,b.id)); }
    public void unbind(Long uid, Long id) {
        tx.executeWithoutResult(s -> {
            accounts.lock(uid).orElseThrow(ApiError::missing);
            MailboxBinding b=own(uid,id); bindings.delete(b); bindings.flush();
            if (b.active) {
                List<MailboxBinding> remaining=bindings.findByAccountIdOrderByIdAsc(uid);
                if (!remaining.isEmpty()) { remaining.get(0).active=true; bindings.save(remaining.get(0)); }
            }
        });
    }
    static Properties tlsProperties(String protocol, boolean implicit) {
        Properties p = new Properties(); String prefix="mail."+protocol+".";
        p.setProperty(prefix+"ssl.enable",Boolean.toString(implicit));
        p.setProperty(prefix+"ssl.checkserveridentity","true");
        p.setProperty(prefix+"ssl.protocols","TLSv1.2 TLSv1.3");
        p.setProperty(prefix+"connectiontimeout","8000"); p.setProperty(prefix+"timeout","30000"); p.setProperty(prefix+"writetimeout","30000");
        if (!implicit) { p.setProperty(prefix+"starttls.enable","true"); p.setProperty(prefix+"starttls.required","true"); }
        return p;
    }
    Session smtpSession(MailboxBinding b) {
        Properties p=tlsProperties("smtp",b.smtpImplicitTls); p.setProperty("mail.smtp.auth","true");
        p.setProperty("mail.smtp.sendpartial","false"); p.setProperty("mail.smtp.quitwait","false");
        return Session.getInstance(p);
    }
    Store imapStore(MailboxBinding b) throws MessagingException {
        Properties p=tlsProperties("imaps",true); p.setProperty("mail.imaps.peek","true");
        return Session.getInstance(p).getStore("imaps");
    }
    public static class DeliveryFailure extends Exception {
        final boolean uncertain, permanent;
        DeliveryFailure(boolean uncertain, boolean permanent, Exception cause) { super(cause); this.uncertain=uncertain; this.permanent=permanent; }
    }
    public void send(MailboxBinding b, byte[] raw) throws DeliveryFailure {
        boolean submitted=false;
        try (Transport t=smtpSession(b).getTransport("smtp")) {
            MimeMessage message=new MimeMessage(smtpSession(b),new ByteArrayInputStream(raw));
            t.connect(b.smtpHost,b.smtpPort,b.email,secrets.open(b.encryptedSecret));
            submitted=true; t.sendMessage(message,message.getAllRecipients());
        } catch (Exception error) { throw new DeliveryFailure(submitted,error instanceof AuthenticationFailedException,error); }
    }
    private final java.util.concurrent.ConcurrentHashMap<Long,Boolean> syncing=new java.util.concurrent.ConcurrentHashMap<>();
    public Map<String,Object> sync(Account user) {
        return sync(user,binding(user.id).orElseThrow(() -> ApiError.bad("请先绑定外部邮箱")).id);
    }
    public Map<String,Object> sync(Account user, Long id) {
        return sync(user.id,id,false);
    }
    public void syncIfDue(Long uid,Long id) { sync(uid,id,true); }
    private Map<String,Object> sync(Long uid,Long id,boolean automatic) {
        own(uid,id); // Ownership check precedes busy status to avoid cross-account disclosure.
        if (syncing.putIfAbsent(id,true)!=null) throw new ApiError(409,"此邮箱正在同步，请稍后刷新");
        try {
            MailboxBinding b=tx.execute(s -> {
                accounts.lock(uid).filter(a -> a.active && !a.banned).orElseThrow(ApiError::missing);
                MailboxBinding current=own(uid,id);
                Instant now=Instant.now();
                if (automatic && (!current.autoSyncEnabled || (current.nextSyncAt!=null && current.nextSyncAt.isAfter(now)))) return null;
                current.lastSyncAttemptAt=now;
                // On process restart a previously running attempt becomes eligible again after this interval.
                current.nextSyncAt=current.autoSyncEnabled ? now.plusSeconds(syncIntervalSeconds()) : null;
                return bindings.save(current);
            });
            if (b==null) return Map.of();
            SyncOutcome outcome;
            try { outcome=syncMailbox(b); }
            catch (Exception error) {
                finishSync(b,false);
                if (error instanceof ApiError api) throw api;
                throw new ApiError(502,"IMAP同步中断，稍后可重试");
            }
            finishSync(b,true);
            return Map.of("imported",outcome.imported(),"skipped",outcome.skipped(),"more",outcome.more(),
                "remaining",outcome.remaining(),"binding",view(own(uid,id)));
        } finally { syncing.remove(id); }
    }
    /** What one sync run did, so the caller and the status text can report both progress and leftovers. */
    record SyncOutcome(int imported,int skipped,boolean more,long remaining) {}
    private void finishSync(MailboxBinding expected,boolean success) {
        tx.executeWithoutResult(s -> {
            accounts.lock(expected.accountId).orElseThrow(ApiError::missing);
            bindings.findByIdAndAccountId(expected.id,expected.accountId)
                .filter(b -> b.encryptedSecret.equals(expected.encryptedSecret)).ifPresent(b -> {
                    b.syncFailures=success ? 0 : Math.min(30,b.syncFailures+1);
                    long delay=success ? syncIntervalSeconds() : Math.min(1800,syncIntervalSeconds()*(1L << Math.min(10,b.syncFailures-1)));
                    b.nextSyncAt=b.autoSyncEnabled ? Instant.now().plusSeconds(delay) : null;
                    if (!success) b.syncResult="同步中断，已导入内容保留；请检查网络、授权码或邮件大小";
                    bindings.save(b);
                });
        });
    }
    /**
     * Drains the whole inbox backlog in one call instead of stopping after a single fixed batch, so "同步收件箱"
     * actually finishes the mailbox. The run is still bounded by a message ceiling and a time budget; when either is
     * reached the remaining count is reported and the scheduler continues on the next tick. Messages that cannot be
     * stored at all (over the size limit, unparsable MIME, rejected content) are counted as skipped and the cursor
     * moves past them: one such message must never freeze every later message. Timestamps come from the mail itself
     * (the Date header, then the remote receipt time), never from the moment this import ran.
     */
    private SyncOutcome syncMailbox(MailboxBinding b) {
        SyncRun run=new SyncRun();
        try (Store store=imapStore(b)) {
            store.connect(b.imapHost,b.imapPort,b.email,secrets.open(b.encryptedSecret));
            identify(store,b);
            Folder inbox=store.getFolder("INBOX"); inbox.open(Folder.READ_ONLY);
            try {
                UIDFolder uids=(UIDFolder) inbox; String validity=Long.toString(uids.getUIDValidity());
                long cursor=validity.equals(b.uidValidity) ? b.lastUid : 0;
                long latest=uids.getUIDNext()-1;
                if (latest < 0) latest=inbox.getMessageCount()==0 ? 0 : uids.getUID(inbox.getMessage(inbox.getMessageCount()));
                long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(runBudgetSeconds());
                int ceiling=maxMessagesPerRun();
                while (cursor < latest && !run.spent(deadline,ceiling)) {
                    long end=Math.min(cursor+FETCH_BATCH,latest);
                    Message[] batch=sortedByUid(uids,uids.getMessagesByUID(cursor+1,end));
                    long reached=cursor; boolean complete=true;
                    for (Message message : batch) {
                        if (run.spent(deadline,ceiling)) { complete=false; break; }
                        long uid=uids.getUID(message);
                        run.processed++;
                        if (!message.isExpunged()) importOne(b,validity,uid,message,run);
                        reached=uid;
                        checkpoint(b,validity,reached,progressText(run));
                    }
                    // A whole batch of UID gaps exists nowhere on the server, so the cursor may jump to its end.
                    cursor=complete ? end : reached;
                    if (complete) checkpoint(b,validity,cursor,progressText(run));
                }
                long remaining=Math.max(0,latest-cursor);
                checkpoint(b,validity,cursor,summaryText(run,remaining));
                return new SyncOutcome(run.imported,run.skipped,remaining>0,remaining);
            } finally { inbox.close(false); }
        } catch (Exception error) {
            throw new ApiError(502,"IMAP同步中断；已导入邮件保留，请检查网络或邮件大小后继续");
        }
    }
    /** Counters for one run; {@code processed} bounds the work when a mailbox holds a very large backlog. */
    private static final class SyncRun {
        int imported,skipped,processed;
        boolean spent(long deadline,int ceiling) { return processed>=ceiling || System.nanoTime()-deadline>0; }
    }
    /** A message that cannot be stored at all: permanent for that message, so the cursor may advance past it. */
    private static final class TooLarge extends IOException { TooLarge() { super("MIME too large"); } }
    private void importOne(MailboxBinding b,String validity,long uid,Message message,SyncRun run) throws MessagingException {
        String key="imap:"+AuthService.hash(b.accountId+":"+b.email+":"+validity+":"+uid);
        try {
            byte[] raw=readMessage(message);
            if (mail.importExternal(b.accountId,b.email,raw,key,false,mailDate(message))) run.imported++;
        } catch (TooLarge tooLarge) { run.skipped++; }
        catch (ApiError rejected) {
            // 404/409 mean the account or the binding changed; stopping is safer than skipping the whole mailbox.
            if (rejected.status==404 || rejected.status==409) throw rejected;
            run.skipped++;
        } catch (MessagingException broken) { throw broken; }
        catch (IOException broken) { throw new MessagingException("读取远程邮件失败",broken); }
        catch (Exception broken) { throw new MessagingException("解析远程邮件失败",broken); }
    }
    private static byte[] readMessage(Message message) throws MessagingException, IOException {
        long size=message.getSize();
        if (size>MAX_MESSAGE_BYTES) throw new TooLarge();
        ByteArrayOutputStream out=new ByteArrayOutputStream(size>0 ? (int)Math.min(size,1<<20) : 8192);
        OutputStream bounded=new FilterOutputStream(out) {
            long written;
            @Override public void write(int value) throws IOException { if (++written > MAX_MESSAGE_BYTES) throw new TooLarge(); out.write(value); }
            @Override public void write(byte[] bytes,int offset,int length) throws IOException {
                if ((written+=length) > MAX_MESSAGE_BYTES) throw new TooLarge();
                out.write(bytes,offset,length);
            }
        };
        message.writeTo(bounded);
        return out.toByteArray();
    }
    /** Remote receipt time first (IMAP INTERNALDATE); the Date header is only a fallback. */
    private static Instant mailDate(Message message) {
        try { Date received=message.getReceivedDate(); if (received!=null) return received.toInstant(); }
        catch (Exception unparsable) { }
        try { Date sent=message.getSentDate(); if (sent!=null) return sent.toInstant(); }
        catch (Exception unparsable) { }
        return null;
    }
    private static Message[] sortedByUid(UIDFolder uids,Message[] batch) {
        Arrays.sort(batch,Comparator.comparingLong(m -> { try { return uids.getUID(m); } catch (MessagingException e) { throw new IllegalStateException(e); } }));
        return batch;
    }
    private static String progressText(SyncRun run) {
        StringBuilder text=new StringBuilder("同步进行中：已导入 ").append(run.imported).append(" 封");
        if (run.skipped>0) text.append("，跳过 ").append(run.skipped).append(" 封");
        return text.toString();
    }
    private static String summaryText(SyncRun run,long remaining) {
        if (remaining>0) return "本次导入 "+run.imported+" 封"+(run.skipped>0 ? "，跳过 "+run.skipped+" 封" : "")
            +"；还有 "+remaining+" 封待导入，将继续同步";
        if (run.imported==0 && run.skipped==0) return "收件箱已同步，无新邮件";
        return "收件箱已同步完成，本次导入 "+run.imported+" 封"+(run.skipped>0 ? "，跳过 "+run.skipped+" 封（超过16MB或无法解析）" : "");
    }
    private void identify(Store store,MailboxBinding b) throws MessagingException {
        if ("163".equals(b.provider) && store instanceof org.eclipse.angus.mail.imap.IMAPStore imap && imap.hasCapability("ID"))
            imap.id(Map.of("name","MailPractice","version","0.1.0","vendor","Network System Practice"));
    }
    private void checkpoint(MailboxBinding expected,String validity,long uid,String result) {
        tx.executeWithoutResult(s -> {
            accounts.lock(expected.accountId).orElseThrow(ApiError::missing);
            MailboxBinding current=bindings.findByIdAndAccountId(expected.id,expected.accountId).orElseThrow(ApiError::missing);
            if (!current.encryptedSecret.equals(expected.encryptedSecret)) throw new ApiError(409,"邮箱绑定已变化，请重新同步");
            current.lastUid=uid; current.uidValidity=validity; current.lastSyncAt=Instant.now(); current.syncResult=result; bindings.save(current);
        });
    }
}
