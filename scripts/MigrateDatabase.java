import java.sql.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.*;

/** Offline migration: empty destination only, one transaction, full value comparison before commit. */
public class MigrateDatabase {
    static final List<String> TABLES=List.of("mail_accounts","login_sessions","mail_messages","mailbox_entries",
        "mail_attachments","mail_drafts","mail_contacts","delivery_jobs","mailbox_bindings");
    static final Calendar UTC=Calendar.getInstance(TimeZone.getTimeZone("UTC"));
    record Column(String name,int type) {}
    record Table(List<Column> columns,List<Object[]> rows) {}
    static int truncatedTimes;
    public static void main(String[] args) throws Exception {
        try { migrate(Path.of(args[0])); }
        catch (Exception error) {
            // JDBC batch exceptions may contain user data; never print SQL or parameter values.
            System.err.println("Migration failed: "+error.getClass().getSimpleName()+"; source preserved and destination transaction rolled back.");
            System.exit(1);
        }
    }
    static void migrate(Path settings) throws Exception {
        Properties p=new Properties(); try(Reader in=Files.newBufferedReader(settings)){p.load(in);}
        try(Connection source=DriverManager.getConnection(p.getProperty("source"),"sa","");
            Connection target=DriverManager.getConnection(p.getProperty("target"),p.getProperty("username"),p.getProperty("password"))) {
            Set<String> actual=new TreeSet<>();
            try(ResultSet tables=source.getMetaData().getTables(null,"PUBLIC","%",new String[]{"BASE TABLE","TABLE"})) {
                while(tables.next()) actual.add(tables.getString("TABLE_NAME").toLowerCase(Locale.ROOT));
            }
            if (!actual.equals(new TreeSet<>(TABLES))) throw new IllegalStateException("Unexpected source table set");
            Map<String,Table> data=new LinkedHashMap<>();
            for(String name:TABLES) {
                try(Statement s=source.createStatement();ResultSet r=s.executeQuery("select * from "+name+" order by "+(name.equals("login_sessions") ? "token_hash" : name.equals("mailbox_bindings") ? "account_id" : "id"))) {
                    List<Column> columns=new ArrayList<>(); ResultSetMetaData meta=r.getMetaData();
                    for(int i=1;i<=meta.getColumnCount();i++) columns.add(new Column(meta.getColumnName(i).toLowerCase(Locale.ROOT),meta.getColumnType(i)));
                    List<Object[]> rows=new ArrayList<>();
                    while(r.next()) {
                        Object[] row=new Object[columns.size()];
                        for(int i=0;i<row.length;i++) {
                            row[i]=value(r,i+1,columns.get(i).type,true);
                        }
                        rows.add(row);
                    }
                    data.put(name,new Table(columns,rows));
                }
                try(Statement s=target.createStatement();ResultSet r=s.executeQuery("select * from "+name+" limit 0")) {
                    Set<String> names=new TreeSet<>();ResultSetMetaData meta=r.getMetaData();
                    for(int i=1;i<=meta.getColumnCount();i++) names.add(meta.getColumnName(i));
                    if(!names.equals(new TreeSet<>(data.get(name).columns.stream().map(Column::name).toList()))) throw new IllegalStateException("Column set mismatch");
                }
                try(Statement s=target.createStatement();ResultSet r=s.executeQuery("select count(*) from "+name)) {
                    r.next(); if(r.getLong(1)!=0) throw new IllegalStateException("Destination must be empty");
                }
            }
            target.setAutoCommit(false);
            List<String> tableReports=new ArrayList<>();
            try {
                for(var item:data.entrySet()) {
                    Table table=item.getValue();String fields=String.join(",",table.columns.stream().map(c -> "`"+c.name+"`").toList());
                    String placeholders=String.join(",",Collections.nCopies(table.columns.size(),"?"));
                    try(PreparedStatement insert=target.prepareStatement("insert into "+item.getKey()+" ("+fields+") values ("+placeholders+")")) {
                        int batch=0;
                        for(Object[] row:table.rows) {
                            for(int i=0;i<row.length;i++) {
                                Object v=row[i];
                                if(v instanceof Instant instant) insert.setTimestamp(i+1,java.sql.Timestamp.from(instant),UTC);
                                else if(v instanceof byte[] bytes) insert.setBytes(i+1,bytes);
                                else insert.setObject(i+1,v);
                            }
                            insert.addBatch(); if(++batch%100==0) insert.executeBatch();
                        }
                        insert.executeBatch();
                    }
                    List<Object[]> migrated=new ArrayList<>();
                    try(Statement s=target.createStatement();ResultSet r=s.executeQuery("select "+fields+" from "+item.getKey()+" order by "+(item.getKey().equals("login_sessions") ? "token_hash" : item.getKey().equals("mailbox_bindings") ? "account_id" : "id"))) {
                        while(r.next()) {
                            Object[] row=new Object[table.columns.size()];
                            for(int i=0;i<row.length;i++) row[i]=value(r,i+1,table.columns.get(i).type,false);
                            migrated.add(row);
                        }
                    }
                    String sourceHash=digest(table.rows),targetHash=digest(migrated);
                    if(table.rows.size()!=migrated.size() || !sourceHash.equals(targetHash)) throw new IllegalStateException("Row content mismatch");
                    tableReports.add("{\"table\":\""+item.getKey()+"\",\"rows\":"+migrated.size()+",\"sha256\":\""+sourceHash+"\",\"equal\":true}");
                }
                String[] relations={
                    "select count(*) from mailbox_entries e left join mail_accounts a on a.id=e.account_id left join mail_messages m on m.id=e.message_id where a.id is null or m.id is null",
                    "select count(*) from mail_attachments f left join mail_accounts a on a.id=f.owner_id where a.id is null",
                    "select count(*) from mail_attachments f left join mail_messages m on m.id=f.message_id where f.message_id is not null and m.id is null",
                    "select count(*) from mail_attachments f left join mail_drafts d on d.id=f.draft_id where f.draft_id is not null and d.id is null",
                    "select count(*) from mailbox_bindings b left join mail_accounts a on a.id=b.account_id where a.id is null",
                    "select count(*) from delivery_jobs j left join mail_accounts a on a.id=j.account_id where a.id is null",
                    "select count(*) from mail_drafts d left join mail_accounts a on a.id=d.account_id where a.id is null",
                    "select count(*) from mail_contacts c left join mail_accounts a on a.id=c.account_id where a.id is null",
                    "select count(*) from login_sessions s left join mail_accounts a on a.id=s.account_id where a.id is null"};
                for(String sql:relations) try(Statement s=target.createStatement();ResultSet r=s.executeQuery(sql)){r.next();if(r.getLong(1)!=0) throw new IllegalStateException("Orphan references");}
                int files=0,bindings=0; long bytes=0;
                Path root=Path.of(p.getProperty("attachments")).toAbsolutePath().normalize();
                try(Statement s=target.createStatement();ResultSet r=s.executeQuery("select storage_key,file_size from mail_attachments")) {
                    while(r.next()) {
                        Path file=root.resolve(r.getString(1)).normalize();
                        if(!file.getParent().equals(root) || !Files.isRegularFile(file) || Files.size(file)!=r.getLong(2)) throw new IllegalStateException("Attachment missing or size mismatch");
                        files++;bytes+=Files.size(file);
                    }
                }
                byte[] key=Base64.getDecoder().decode(Files.readString(Path.of(p.getProperty("secretKeyFile"))).strip());
                try(Statement s=target.createStatement();ResultSet r=s.executeQuery("select encrypted_secret from mailbox_bindings")) {
                    while(r.next()) {
                        String[] parts=r.getString(1).split("\\.",2); Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
                        cipher.init(Cipher.DECRYPT_MODE,new SecretKeySpec(key,"AES"),new GCMParameterSpec(128,Base64.getUrlDecoder().decode(parts[0])));
                        cipher.doFinal(Base64.getUrlDecoder().decode(parts[1]));bindings++;
                    }
                }
                target.commit();
                String report="{\"verified\":true,\"source\":\"H2 offline file\",\"destination\":\"MySQL 8.0 persistent instance\","
                    +"\"tables\":["+String.join(",",tableReports)+"],\"orphan_checks\":"+relations.length+",\"orphan_references\":0,"
                    +"\"attachments_verified\":"+files+",\"attachment_bytes\":"+bytes+",\"bindings_decryptable\":"+bindings+","
                    +"\"timestamps_truncated_to_microseconds\":"+truncatedTimes+",\"timestamp_policy\":\"UTC; sub-microsecond digits truncated to MySQL DATETIME(6) precision\","
                    +"\"source_unchanged\":true,\"single_transaction\":true}";
                Files.writeString(Path.of(p.getProperty("report")),report,StandardCharsets.UTF_8);
                System.out.println("Migration verified: "+TABLES.size()+" tables, full row hashes, references, attachments and encrypted bindings.");
            } catch(Exception error) { target.rollback(); throw error; }
        }
    }
    static Object value(ResultSet r,int i,int type,boolean source) throws Exception {
        if(r.getObject(i)==null) return null;
        return switch(type) {
            case Types.TIMESTAMP_WITH_TIMEZONE,Types.TIMESTAMP -> {
                Instant instant=source && type==Types.TIMESTAMP_WITH_TIMEZONE ? r.getObject(i,OffsetDateTime.class).toInstant() : r.getTimestamp(i,UTC).toInstant();
                Instant micro=instant.truncatedTo(ChronoUnit.MICROS);if(source && !micro.equals(instant)) truncatedTimes++;yield micro;
            }
            case Types.BOOLEAN,Types.BIT -> r.getBoolean(i);
            case Types.BLOB,Types.BINARY,Types.VARBINARY,Types.LONGVARBINARY -> r.getBytes(i);
            case Types.BIGINT,Types.INTEGER,Types.SMALLINT,Types.TINYINT -> r.getLong(i);
            default -> r.getString(i);
        };
    }
    static String digest(List<Object[]> rows) throws Exception {
        MessageDigest hash=MessageDigest.getInstance("SHA-256");
        for(Object[] row:rows) for(Object v:row) {
            if(v==null) {hash.update((byte)0);continue;}
            hash.update((byte)1);byte[] bytes=v instanceof byte[] binary ? binary : v.toString().getBytes(StandardCharsets.UTF_8);
            hash.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.length).array());hash.update(bytes);
        }
        return HexFormat.of().formatHex(hash.digest());
    }
}
