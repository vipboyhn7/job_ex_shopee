package vn.affiliate;

import java.nio.file.*;
import java.sql.DriverManager;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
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
import org.springframework.ui.ExtendedModelMap;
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
            var telegram = new Notifications(c,db,tx,new NotificationSettings(c,db),RestClient.create());
            var scheduledPeriod = new AtomicReference<ReportPeriod>();
            var reports = new Reports(c,db,tx,new Shopee(c) {
                @Override Report fetch() {
                    return new Report("api",List.of(new Order("old","done",null,null),
                        new Order("new","done",null,new BigDecimal("123.45"))),"today");
                }
                @Override Report fetch(ReportPeriod period) {
                    scheduledPeriod.set(period);
                    return fetch();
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
            var sender = new Notifications(testConfig,db,tx,new NotificationSettings(testConfig,db),builder.build());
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
                    assertEquals(0,planner.all().getFirst().lookbackDays());
                    if (i == 1) {
                        // Exercise the live refresh path without contacting Shopee.
                        db.update("INSERT INTO schedules VALUES ('fast','* * * * * *','Asia/Ho_Chi_Minh',0,1,7)");
                        planner.refresh();
                        long deadline = System.nanoTime()+5_000_000_000L;
                        while (db.queryForObject("SELECT COUNT(*) FROM runs WHERE schedule_name='fast' AND status='succeeded'",Integer.class) == 0
                                && System.nanoTime()<deadline) Thread.sleep(100);
                        db.update("UPDATE schedules SET enabled=0 WHERE name='fast'");
                        planner.refresh();
                        int n = db.queryForObject("SELECT COUNT(*) FROM runs WHERE schedule_name='fast'",Integer.class);
                        assertTrue(n>0);
                        assertNotNull(scheduledPeriod.get());
                        assertEquals(6,java.time.temporal.ChronoUnit.DAYS.between(scheduledPeriod.get().from(),scheduledPeriod.get().to()));
                        Thread.sleep(1200);
                        assertEquals(n,db.queryForObject("SELECT COUNT(*) FROM runs WHERE schedule_name='fast'",Integer.class));
                    }
                } finally { planner.stop(); }
            }

            var channelConfig = new Settings(Map.of("SESSION_ENCRYPTION_KEY","a".repeat(64),"BOT_DATA_DIR",dir.toString()));
            var channels = new NotificationSettings(channelConfig,db);
            var zalo = NotificationSettings.Channel.zalo;
            var messenger = NotificationSettings.Channel.messenger;
            var telegramChannel = NotificationSettings.Channel.telegram;
            channels.save(zalo,true,"local-chat","","123:local-zalo");
            channels.save(zalo,true,"local-chat","","");
            var savedToken = db.queryForObject("SELECT encrypted_token FROM notification_channels WHERE channel='zalo'",byte[].class);
            assertFalse(new String(savedToken,java.nio.charset.StandardCharsets.UTF_8).contains("123:local-zalo"));
            assertEquals("123:local-zalo",channels.destination(zalo).token());
            channels.save(telegramChannel,true,"100","","123:local");
            channels.save(messenger,true,"789","456","localMessenger");
            var channelBuilder = RestClient.builder();
            var channelMock = MockRestServiceServer.bindTo(channelBuilder).build();
            var notifications = new Notifications(channelConfig,db,tx,channels,channelBuilder.build());
            String runId = "channels";
            db.update("INSERT INTO runs(id,started_at,status) VALUES (?,0,'succeeded')",runId);
            notifications.enqueue(runId,"text","summary",true);
            notifications.enqueue(runId,"document","fixture.csv",true);
            Files.writeString(dir.resolve("reports/fixture.csv"),"id\n");
            assertEquals(5,db.queryForObject("SELECT count(*) FROM deliveries WHERE run_id=?",Integer.class,runId));
            channelMock.expect(requestTo(telegramUrl+"sendMessage")).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS)
                .contentType(MediaType.APPLICATION_JSON).body("{\"ok\":false,\"error_code\":429}"));
            channelMock.expect(requestTo("https://bot-api.zaloplatforms.com/bot123:local-zalo/sendMessage"))
                .andRespond(withSuccess("{\"ok\":true}",MediaType.APPLICATION_JSON));
            channelMock.expect(requestTo("https://bot-api.zaloplatforms.com/bot123:local-zalo/sendFile"))
                .andExpect(content().contentTypeCompatibleWith(MediaType.MULTIPART_FORM_DATA))
                .andRespond(withSuccess("{\"ok\":true}",MediaType.APPLICATION_JSON));
            channelMock.expect(requestTo("https://graph.facebook.com/v27.0/456/messages"))
                .andExpect(header(HttpHeaders.AUTHORIZATION,"Bearer localMessenger"))
                .andRespond(withSuccess("{\"message_id\":\"mock\"}",MediaType.APPLICATION_JSON));
            notifications.deliver(false);
            channelMock.verify();
            assertEquals(3,db.queryForObject("SELECT count(*) FROM deliveries WHERE run_id=? AND sent_at IS NOT NULL",Integer.class,runId));

            for (int i=0; i<25; i++) db.update("INSERT INTO runs(id,started_at,status) VALUES (?,100,'failed')","tie-%02d".formatted(i));
            var dashboard = new Dashboard(db,new Planner(db,c,reports,notifications,tx),reports,channels,c);
            var first = new ExtendedModelMap();
            // The supplied cursor precedes all rows with identical timestamps.
            dashboard.history(101L,"start",first);
            var firstRows = (List<?>)first.get("runs");
            assertEquals(10,firstRows.size());
            assertEquals("tie-15",first.get("nextBeforeId"));
            var second = new ExtendedModelMap();
            dashboard.history((Long)first.get("nextBefore"),(String)first.get("nextBeforeId"),second);
            assertEquals(10,((List<?>)second.get("runs")).size());
            assertEquals("tie-05",second.get("nextBeforeId"));
            assertTrue(Collections.disjoint(firstRows,(List<?>)second.get("runs")));
        } finally { root.execute("DROP SCHEMA "+schema+" CASCADE"); }
    }
}
