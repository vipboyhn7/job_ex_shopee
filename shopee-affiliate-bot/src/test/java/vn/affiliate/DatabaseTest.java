package vn.affiliate;

import java.nio.file.*;
import java.sql.DriverManager;
import java.math.BigDecimal;
import java.util.*;
import org.springframework.web.client.RestClient;
import org.springframework.http.*;
import org.springframework.test.web.client.MockRestServiceServer;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="BOT_INTEGRATION",matches="true")
class DatabaseTest {
    @TempDir Path dir;

    @Test void importsOnceAndPreservesHistoryAndOutbox() throws Exception {
        var settings = Settings.load();
        var url = "jdbc:postgresql://127.0.0.1:5438/affiliate";
        var user = settings.get("POSTGRES_USER","affiliate");
        var password = settings.required("POSTGRES_PASSWORD");
        var schema = "test_"+UUID.randomUUID().toString().replace("-","");
        var root = new JdbcTemplate(new DriverManagerDataSource(url,user,password));
        root.execute("CREATE SCHEMA "+schema);
        try {
            var ds = new DriverManagerDataSource(url+"?currentSchema="+schema,user,password);
            var db = new JdbcTemplate(ds);
            new ResourceDatabasePopulator(new ClassPathResource("schema.sql")).execute(ds);
            var tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
            var c = new Settings(Map.of("BOT_DATA_DIR",dir.toString(),"REPORT_FORMAT","both"));
            try (var sqlite = DriverManager.getConnection("jdbc:sqlite:"+dir.resolve("affiliate-bot.db"));
                 var st = sqlite.createStatement()) {
                st.execute("CREATE TABLE schedules(name,cron,time_zone,jitter_seconds,enabled)");
                st.execute("CREATE TABLE affiliate_orders(order_id,status,ordered_at,commission_vnd,first_seen_at,last_seen_at)");
                st.execute("CREATE TABLE runs(id,schedule_name,scheduled_for,started_at,finished_at,status,source,order_count,new_order_count,error)");
                st.execute("CREATE TABLE order_history(order_id,run_id,observed_at,status,ordered_at,commission_vnd)");
                st.execute("CREATE TABLE deliveries(id,run_id,kind,content,attempts,next_attempt_at,sent_at,last_error)");
                st.execute("INSERT INTO schedules VALUES('old','0 7 * * *','Asia/Ho_Chi_Minh',5,0)");
                st.execute("INSERT INTO affiliate_orders VALUES('old','pending',NULL,'10.25',123,123)");
                st.execute("INSERT INTO runs VALUES('r',NULL,NULL,123,124,'succeeded','csv',1,1,NULL)");
                st.execute("INSERT INTO order_history VALUES('old','r',123,'pending',NULL,'10.25')");
                st.execute("INSERT INTO deliveries VALUES(12,'r','text','old',1,123,125,NULL)");
            }
            var importer = new LegacyImport(db,c);
            Runnable migrate = () -> tx.executeWithoutResult(status -> {
                try { importer.execute(); }
                catch (RuntimeException e) { throw e; }
                catch (Exception e) { throw new AssertionError(e); }
            });
            migrate.run();
            assertThrows(IllegalStateException.class,migrate::run);
            var telegram = new Telegram(c,db,tx);
            var reports = new Reports(c,db,tx,new Shopee(c) {
                @Override Report fetch() {
                    return new Report("api",List.of(new Order("old","done",null,null),
                        new Order("new","done",null,new BigDecimal("123.45"))),"today");
                }
            },telegram) {
                @Override boolean ready() { return true; }
            };
            assertTrue(reports.run("old",1000L));
            assertFalse(reports.run("old",1000L));
            assertEquals(1,db.queryForObject("SELECT new_order_count FROM runs WHERE scheduled_for=1000",Integer.class));
            assertTrue(reports.run(null,null));
            assertEquals(3,db.queryForObject("SELECT count(*) FROM order_history",Integer.class));
            assertEquals(new BigDecimal("10.25"),db.queryForObject("SELECT commission_vnd FROM affiliate_orders WHERE order_id='old'",BigDecimal.class));
            assertEquals(6,db.queryForObject("SELECT count(*) FROM deliveries WHERE id>12 AND sent_at IS NULL",Integer.class));
            var builder = RestClient.builder();
            var mock = MockRestServiceServer.bindTo(builder).build();
            var testConfig = new Settings(Map.of("TELEGRAM_BOT_TOKEN","123:local","TELEGRAM_CHAT_ID","100","BOT_DATA_DIR",dir.toString()));
            var sender = new Telegram(testConfig,db,tx,builder.build());
            String telegramUrl = "https://api.telegram.org/bot123:local/";
            mock.expect(requestTo(telegramUrl+"sendMessage")).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS)
                .contentType(MediaType.APPLICATION_JSON).body("{\"ok\":false,\"error_code\":429,\"parameters\":{\"retry_after\":120}}"));
            for (int i=0; i<2; i++) {
                mock.expect(requestTo(telegramUrl+"sendMessage")).andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                    .andRespond(withSuccess("{\"ok\":true}",MediaType.APPLICATION_JSON));
                for (int j=0; j<2; j++) mock.expect(requestTo(telegramUrl+"sendDocument"))
                    .andExpect(content().contentTypeCompatibleWith(MediaType.MULTIPART_FORM_DATA))
                    .andRespond(withSuccess("{\"ok\":true}",MediaType.APPLICATION_JSON));
            }
            sender.deliver(false);
            assertTrue(db.queryForObject("SELECT next_attempt_at FROM deliveries WHERE id=13",Long.class)>System.currentTimeMillis()+100_000);
            sender.deliver(true);
            mock.verify();
            assertEquals(0,db.queryForObject("SELECT count(*) FROM deliveries WHERE sent_at IS NULL",Integer.class));

            for (int i=0; i<2; i++) {
                var planner = new Planner(db,c,reports,telegram,tx);
                try {
                    planner.run(null);
                    assertEquals(1,planner.all().size());
                    assertFalse(planner.all().getFirst().enabled());
                    if (i == 1) {
                        // Exercise the live refresh path without contacting Shopee.
                        db.update("INSERT INTO schedules VALUES ('fast','* * * * * *','Asia/Ho_Chi_Minh',0,1)");
                        planner.refresh();
                        long deadline = System.nanoTime()+5_000_000_000L;
                        while (db.queryForObject("SELECT COUNT(*) FROM runs WHERE schedule_name='fast' AND status='succeeded'",Integer.class) == 0
                                && System.nanoTime()<deadline) Thread.sleep(100);
                        db.update("UPDATE schedules SET enabled=0 WHERE name='fast'");
                        planner.refresh();
                        int n = db.queryForObject("SELECT COUNT(*) FROM runs WHERE schedule_name='fast'",Integer.class);
                        assertTrue(n>0);
                        Thread.sleep(1200);
                        assertEquals(n,db.queryForObject("SELECT COUNT(*) FROM runs WHERE schedule_name='fast'",Integer.class));
                    }
                } finally { planner.stop(); }
            }
        } finally { root.execute("DROP SCHEMA "+schema+" CASCADE"); }
    }
}
