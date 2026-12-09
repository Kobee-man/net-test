package edu.mailpractice;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.nio.file.*;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import static org.assertj.core.api.Assertions.assertThat;

/** Reproducible isolated SQL experiment, deliberately separate from the user's database. */
class SearchExperimentTest {
    @Test void compareIdenticalQueriesBeforeAndAfterMailboxIndex() throws Exception {
        List<Map<String, Object>> results = new ArrayList<>();
        for (int count : List.of(1000, 10000)) try (Connection c = DriverManager.getConnection("jdbc:h2:mem:benchmark" + count + ";QUERY_CACHE_SIZE=0")) {
            c.createStatement().execute("create table messages(id bigint primary key, subject varchar(200), body clob)");
            c.createStatement().execute("create table entries(id bigint primary key, account_id bigint, message_id bigint, folder varchar(16), created_at bigint)");
            c.setAutoCommit(false);
            try (PreparedStatement m = c.prepareStatement("insert into messages values(?,?,?)");
                PreparedStatement e = c.prepareStatement("insert into entries values(?,?,?,?,?)")) {
                for (int i = 0; i < count; i++) {
                    m.setInt(1,i); m.setString(2,"网络实践" + i); m.setString(3,"邮件正文 protocol " + (i % 7)); m.addBatch();
                    e.setInt(1,i); e.setInt(2,i % 20); e.setInt(3,i); e.setString(4,"INBOX"); e.setInt(5,i); e.addBatch();
                }
                m.executeBatch(); e.executeBatch(); c.commit();
            }
            c.setAutoCommit(true);
            String listing = "select e.id,m.subject from entries e join messages m on m.id=e.message_id where e.account_id=13 and e.folder='INBOX' order by e.created_at desc limit 25";
            String keyword = "select e.id,m.subject from entries e join messages m on m.id=e.message_id where e.account_id=13 and e.folder='INBOX' and m.body like '%protocol 3%' order by e.created_at desc limit 25";
            List<Long> baselineRows = rows(c, listing);
            List<Long> baselineKeywordRows = rows(c, keyword);
            Map<String,Object> baseline = measure(c, listing);
            Map<String,Object> keywordBaseline = measure(c, keyword);
            c.createStatement().execute("create index idx_mailbox_owner_folder_time on entries(account_id,folder,created_at)");
            assertThat(rows(c, listing)).isEqualTo(baselineRows);
            assertThat(rows(c, keyword)).isEqualTo(baselineKeywordRows);
            Map<String,Object> indexed = measure(c, listing);
            Map<String,Object> keywordIndexed = measure(c, keyword);
            results.add(Map.of("messages",count,"accounts",20,"selected_account",13,
                "listing_without_index",baseline,"listing_with_index",indexed,
                "keyword_without_index",keywordBaseline,"keyword_with_mailbox_index",keywordIndexed));
        }
        Map<String,Object> report = new LinkedHashMap<>();
        report.put("executed_at", Instant.now().toString()); report.put("database","H2 in-memory 2.3.232");
        report.put("java",System.getProperty("java.version")); report.put("warmup_iterations",10); report.put("measured_iterations",50);
        report.put("query_result_cache", "disabled (QUERY_CACHE_SIZE=0)");
        report.put("scope","Isolated JDBC SQL fixture; not HTTP end-to-end latency, MySQL or production throughput. Same query/results before and after index. LIKE still scans body in the selected mailbox.");
        report.put("datasets",results);
        Path output = Path.of("../docs/检索实验结果.json"); Files.createDirectories(output.getParent());
        new ObjectMapper().writerWithDefaultPrettyPrinter().writeValue(output.toFile(),report);
    }
    private static List<Long> rows(Connection c, String sql) throws SQLException {
        List<Long> ids = new ArrayList<>();
        try (Statement statement = c.createStatement(); ResultSet r = statement.executeQuery(sql)) {
            while(r.next()) { ids.add(r.getLong(1)); r.getString(2); }
        } return ids;
    }
    private static Map<String,Object> measure(Connection c, String sql) throws SQLException {
        for(int i=0;i<10;i++) rows(c,sql);
        double[] durations = new double[50]; List<Long> result = List.of();
        for(int i=0;i<durations.length;i++) { long start=System.nanoTime(); result=rows(c,sql); durations[i]=(System.nanoTime()-start)/1_000_000.0; }
        Arrays.sort(durations); String plan;
        try(Statement s=c.createStatement();ResultSet r=s.executeQuery("explain " + sql)) {r.next();plan=r.getString(1);}
        return Map.of("p50_ms",durations[25],"p95_ms",durations[47],"rows",result.size(),"sql",sql,"explain",plan);
    }
}
