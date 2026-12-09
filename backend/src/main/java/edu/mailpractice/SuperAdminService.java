package edu.mailpractice;

import edu.mailpractice.Domain.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;

/** Aggregate and metadata queries deliberately exclude message bodies, MIME, credentials and tokens. */
@Service
@Transactional(readOnly=true)
public class SuperAdminService {
    private final JdbcTemplate db;
    private final NamedParameterJdbcTemplate named;
    private final Repositories.Accounts accounts;
    private final Repositories.Entries entries;
    private final Repositories.Sessions sessions;
    private final Repositories.Audits audits;
    public SuperAdminService(JdbcTemplate db, Repositories.Accounts accounts, Repositories.Entries entries,
                             Repositories.Sessions sessions, Repositories.Audits audits) {
        this.db=db; this.named=new NamedParameterJdbcTemplate(db); this.accounts=accounts;
        this.entries=entries; this.sessions=sessions; this.audits=audits;
    }
    private void require(Account actor) {
        if (!"SUPER_ADMIN".equals(actor.role) || !actor.active || actor.banned)
            throw new ApiError(403, "需要超级管理员权限");
    }
    private long number(String sql, Object... params) { return db.queryForObject(sql, Long.class, params); }
    private List<Map<String,Object>> rows(String sql, Object... params) {
        return db.query(sql, (rs, i) -> {
            Map<String,Object> row=new LinkedHashMap<>();
            for (int c=1;c<=rs.getMetaData().getColumnCount();c++) {
                Object value=rs.getObject(c);
                if (value instanceof Timestamp t) value=t.toInstant().toString();
                row.put(rs.getMetaData().getColumnLabel(c).toLowerCase(Locale.ROOT), value);
            }
            return row;
        }, params);
    }
    public Map<String,Object> overview(Account actor, int days) {
        require(actor);
        if (days!=7 && days!=30) throw ApiError.bad("趋势范围仅支持7或30天");
        LocalDate today=LocalDate.now(ZoneOffset.UTC), start=today.minusDays(days-1);
        Timestamp since=Timestamp.from(start.atStartOfDay(ZoneOffset.UTC).toInstant());
        Map<String,Object> totals=new LinkedHashMap<>();
        totals.put("users", number("select count(*) from mail_accounts"));
        totals.put("enabledUsers", number("select count(*) from mail_accounts where active=true and banned=false"));
        totals.put("bannedUsers", number("select count(*) from mail_accounts where banned=true"));
        totals.put("messages", number("select count(*) from mail_messages"));
        totals.put("mailboxCopies", number("select count(*) from mailbox_entries"));
        totals.put("trash", number("select count(*) from mailbox_entries where folder='TRASH'"));
        totals.put("bindings", number("select count(*) from mailbox_bindings"));
        totals.put("attachments", number("select count(*) from mail_attachments"));
        totals.put("attachmentBytes", number("select coalesce(sum(file_size),0) from mail_attachments"));
        totals.put("drafts", number("select count(*) from mail_drafts"));
        List<Map<String,Object>> trend=new ArrayList<>();
        Map<String,Long> users=daily("mail_accounts", "created_at", since), messages=daily("mail_messages", "received_at", since),
            jobs=daily("delivery_jobs", "created_at", since);
        for(int i=0;i<days;i++) {
            String day=start.plusDays(i).toString();
            trend.add(Map.of("date",day,"users",users.getOrDefault(day,0L),"messages",messages.getOrDefault(day,0L),"submissions",jobs.getOrDefault(day,0L)));
        }
        return Map.of("totals",totals,"trend",trend,"timezone","UTC","updatedAt",Instant.now().toString(),
            "folders",rows("select folder as label,count(*) as total from mailbox_entries group by folder order by total desc"),
            "deliveryStatuses",rows("select status as label,count(*) as total from delivery_jobs group by status order by total desc"),
            "topStorage", rows("select a.email as label,sum(f.file_size) as total from mail_attachments f join mail_accounts a on a.id=f.owner_id group by a.id,a.email order by total desc,a.id limit 8"));
    }
    private Map<String,Long> daily(String table, String column, Timestamp since) {
        // Identifiers are private constants from overview(); all request values use bound parameters.
        Map<String,Long> result=new HashMap<>();
        db.query("select cast("+column+" as date) as bucket_date,count(*) as total from "+table+" where "+column+">=? group by cast("+column+" as date)",
            rs -> { result.put(rs.getDate("bucket_date").toLocalDate().toString(),rs.getLong("total")); },since);
        return result;
    }
    private String pattern(String q) {
        if(q==null || q.length()>100) throw ApiError.bad("搜索限100字符");
        return "%"+q.strip().toLowerCase(Locale.ROOT).replace("!","!!").replace("%","!%").replace("_","!_")+"%";
    }
    private int offset(int page) {
        if(page<0 || page>10000) throw ApiError.bad("页码超出范围");
        return page*25;
    }
    private Map<String,Object> page(List<Map<String,Object>> items, long total, int page) {
        return Map.of("items",items,"total",total,"page",page,"pages",(total+24)/25);
    }
    public Map<String,Object> users(Account actor, String q, int page) {
        require(actor); String like=pattern(q); int offset=offset(page);
        String where=" where lower(email) like ? escape '!' or lower(display_name) like ? escape '!'";
        var items=rows("select id,email,display_name,role,active,banned,ban_reason,created_at from mail_accounts"+where+" order by id desc limit 25 offset ?",like,like,offset);
        if(!items.isEmpty()) {
            var ids=items.stream().map(r -> ((Number)r.get("id")).longValue()).toList();
            for(var item:items) { item.put("mail_count",0L); item.put("attachment_bytes",0L); item.put("binding_count",0L); }
            addUsage(items,ids,"select account_id as owner,count(*) as amount from mailbox_entries where account_id in (:ids) group by account_id","mail_count");
            addUsage(items,ids,"select owner_id as owner,sum(file_size) as amount from mail_attachments where owner_id in (:ids) group by owner_id","attachment_bytes");
            addUsage(items,ids,"select account_id as owner,count(*) as amount from mailbox_bindings where account_id in (:ids) group by account_id","binding_count");
        }
        return page(items,number("select count(*) from mail_accounts"+where,like,like),page);
    }
    private void addUsage(List<Map<String,Object>> items, List<Long> ids, String sql, String field) {
        named.query(sql,Map.of("ids",ids),rs -> {
            long owner=rs.getLong("owner"), amount=rs.getLong("amount");
            items.stream().filter(r -> ((Number)r.get("id")).longValue()==owner).findFirst().ifPresent(r -> r.put(field,amount));
        });
    }
    public Map<String,Object> userDetail(Account actor, Long id) {
        require(actor);
        if (id==null || id<=0) throw ApiError.bad("用户ID必须为正整数");
        var users=rows("select id,email,display_name,role,active,banned,ban_reason,created_at from mail_accounts where id=?",id);
        if(users.isEmpty()) throw ApiError.missing();
        // Explicit projection: do not load/decrypt password hashes or external mailbox credentials.
        var bindings=rows("select id,email,provider,active,smtp_host,smtp_port,smtp_implicit_tls,imap_host,imap_port,"+
            "auto_sync_enabled,last_sync_at,last_sync_attempt_at,next_sync_at,sync_failures,sync_result "+
            "from mailbox_bindings where account_id=? order by id",id);
        var files=rows("select count(*) as total,coalesce(sum(file_size),0) as bytes from mail_attachments where owner_id=?",id).getFirst();
        return Map.of("account",users.getFirst(),"bindings",bindings,
            "usage",Map.of("mailboxCopies",number("select count(*) from mailbox_entries where account_id=?",id),
                "drafts",number("select count(*) from mail_drafts where account_id=?",id),
                "attachments",files.get("total"),"attachmentBytes",files.get("bytes"),"bindings",bindings.size()),
            "folders",rows("select folder as label,count(*) as total from mailbox_entries where account_id=? group by folder order by folder",id),
            "deliveryStatuses",rows("select status as label,count(*) as total from delivery_jobs where account_id=? group by status order by status",id));
    }
    public Map<String,Object> mails(Account actor, String q, String folder, Long owner, int page) {
        require(actor); String like=pattern(q); int offset=offset(page);
        if(!Set.of("","INBOX","SENT","TRASH").contains(folder)) throw ApiError.bad("不支持的文件夹");
        String from=" from mailbox_entries e join mail_messages m on m.id=e.message_id join mail_accounts a on a.id=e.account_id";
        String where=" where (lower(m.subject) like ? escape '!' or lower(m.sender) like ? escape '!' or lower(a.email) like ? escape '!')"
            +" and (?='' or e.folder=?) and (? is null or e.account_id=?)";
        var items=rows("select e.id,e.account_id,a.email as owner_email,e.folder,e.original_folder,e.created_at,m.id as message_id,m.sender,m.subject"+from+where+" order by e.created_at desc,e.id desc limit 25 offset ?",like,like,like,folder,folder,owner,owner,offset);
        return page(items,number("select count(*)"+from+where,like,like,like,folder,folder,owner,owner),page);
    }
    public Map<String,Object> audit(Account actor, int page) {
        require(actor); int offset=offset(page);
        return page(rows("select id,actor_email,action,target,reason,change_summary,created_at from admin_audits order by created_at desc,id desc limit 25 offset ?",offset),number("select count(*) from admin_audits"),page);
    }
    private String reason(String value) {
        if(value==null || value.isBlank() || value.strip().length()>300) throw ApiError.bad("请填写1至300字操作原因");
        return value.strip();
    }
    private void record(Account actor, String action, String target, String reason, String change) {
        AdminAudit event=new AdminAudit(); event.actorId=actor.id; event.actorEmail=actor.email;
        event.action=action; event.target=target; event.reason=reason; event.changeSummary=change; audits.save(event);
    }
    @Transactional
    public void ban(Account actor, Long id, boolean banned, String reason) {
        require(actor); reason=reason(reason);
        Account target=accounts.lock(id).orElseThrow(ApiError::missing);
        if(target.id.equals(actor.id) || "SUPER_ADMIN".equals(target.role)) throw new ApiError(403,"不能封禁自己或其他超管");
        if(target.banned==banned) throw new ApiError(409,"账户状态已改变，请刷新后重试");
        target.banned=banned; target.banReason=banned ? reason : null;
        accounts.save(target); sessions.deleteByAccountId(target.id);
        record(actor,banned?"BAN":"UNBAN","account:"+id,reason,banned?"banned=false → true":"banned=true → false");
    }
    @Transactional
    public void restore(Account actor, Long id, String reason) {
        require(actor); reason=reason(reason);
        MailboxEntry entry=entries.lock(id).orElseThrow(ApiError::missing);
        if(!"TRASH".equals(entry.folder)) throw new ApiError(409,"邮件已不在回收箱，请刷新后重试");
        String destination=Set.of("INBOX","SENT").contains(Objects.toString(entry.previousFolder,"")) ? entry.previousFolder
            : "SENT".equals(entry.originalFolder) ? "SENT" : "INBOX";
        entry.folder=destination; entries.save(entry);
        record(actor,"RESTORE","entry:"+id+"/owner:"+entry.accountId,reason,"TRASH → "+destination);
    }
}
