package vn.affiliate.notification;

import vn.affiliate.Application;
import vn.affiliate.config.Settings;
import vn.affiliate.migration.LegacyImport;
import vn.affiliate.report.Order;
import vn.affiliate.report.Report;
import vn.affiliate.report.ReportPeriod;
import vn.affiliate.report.ReportSource;
import vn.affiliate.report.ReportStore;
import vn.affiliate.report.Reports;
import vn.affiliate.report.RunHistory;
import vn.affiliate.schedule.Planner;
import vn.affiliate.schedule.ScheduleStore;
import vn.affiliate.web.Dashboard;

import java.nio.file.*;
import java.sql.DriverManager;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.web.client.RestClient;
import org.springframework.http.*;
import org.springframework.test.web.client.MockRestServiceServer;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import vn.affiliate.persistence.repository.NotificationChannelRepository;
import vn.affiliate.persistence.repository.DeliveryRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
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
        try (var context = new SpringApplicationBuilder(Application.class).web(WebApplicationType.NONE)
                 .run("--spring.datasource.url=" + url + "?currentSchema=" + schema,
                      "--spring.datasource.username=" + user, "--spring.datasource.password=" + password)) {
            var db = context.getBean(JdbcTemplate.class);
            var tx = context.getBean(TransactionTemplate.class);
            var outbox = context.getBean(NotificationOutbox.class);
            var channelRepository = context.getBean(NotificationChannelRepository.class);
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
            var telegram = notifications(c, outbox, tx, channelSettings(c, channelRepository), RestClient.create());
            var scheduledPeriod = new AtomicReference<ReportPeriod>();
            var reports = new Reports(c, context.getBean(ReportStore.class), tx, new ReportSource() {
                @Override public boolean ready() { return true; }

                @Override public Report fetch(ReportPeriod period) {
                    scheduledPeriod.set(period);
                    return new Report("api", List.of(new Order("old", "done", null, null),
                        new Order("new", "done", null, new BigDecimal("123.450001"))), "today",
                        "order_id,status,commission,product\r\nold,done,,A\r\nnew,done,123.450001,B\r\n");
                }
            }, telegram);
            try (var connection = Objects.requireNonNull(db.getDataSource()).getConnection();
                 var lock = connection.createStatement()) {
                lock.execute("SELECT pg_advisory_lock(65711204)");
                try {
                    assertFalse(reports.run("old", 1000L));
                } finally {
                    lock.execute("SELECT pg_advisory_unlock(65711204)");
                }
            }
            assertTrue(reports.run("old",1000L));
            assertFalse(reports.run("old",1000L));
            assertEquals(1,db.queryForObject("SELECT new_order_count FROM runs WHERE scheduled_for=1000",Integer.class));
            assertTrue(reports.run(null,null));
            assertEquals(3,db.queryForObject("SELECT count(*) FROM order_history",Integer.class));
            assertEquals(new BigDecimal("10.25"),db.queryForObject("SELECT commission_vnd FROM affiliate_orders WHERE order_id='old'",BigDecimal.class));
            assertEquals(new BigDecimal("123.450001"), db.queryForObject("SELECT commission_vnd FROM affiliate_orders WHERE order_id='new'", BigDecimal.class));
            assertEquals(0,outbox.pendingCount());
            assertEquals(0,db.queryForObject("SELECT count(*) FROM deliveries WHERE id>12",Integer.class));
            var history = context.getBean(RunHistory.class);
            var reportsWithoutChannels = history.page(null).entries().stream().filter(run -> run.links().size() == 2).toList();
            assertEquals(2, reportsWithoutChannels.size());
            assertTrue(reportsWithoutChannels.stream().noneMatch(run -> run.delivery().hasNotifications()));
            var builder = RestClient.builder();
            var mock = MockRestServiceServer.bindTo(builder).build();
            var testConfig = new Settings(Map.of("TELEGRAM_BOT_TOKEN","123:local","TELEGRAM_CHAT_ID","100","BOT_DATA_DIR",dir.toString()));
            var sender = notifications(testConfig, outbox, tx, channelSettings(testConfig, channelRepository), builder.build());
            String telegramUrl = "https://api.telegram.org/bot123:local/";
            mock.expect(requestTo(telegramUrl+"sendMessage")).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS)
                .contentType(MediaType.APPLICATION_JSON).body("{\"ok\":false,\"error_code\":429,\"parameters\":{\"retry_after\":120}}"));
            for (var run : reportsWithoutChannels) {
                sender.enqueue(run.cursor().id(), "text", "summary");
                for (var link : run.links()) sender.enqueue(run.cursor().id(), "document", link);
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

            outbox.enqueue("r", "text", "lock fixture", NotificationSettings.Channel.telegram, "100");
            var deliveryRepository = context.getBean(DeliveryRepository.class);
            try (var otherWorker = Executors.newVirtualThreadPerTaskExecutor()) {
                tx.executeWithoutResult(status -> {
                    var locked = deliveryRepository.lockNext("telegram", "100", Long.MAX_VALUE).orElseThrow();
                    var skipped = CompletableFuture.supplyAsync(() -> tx.execute(other ->
                        deliveryRepository.lockNext("telegram", "100", Long.MAX_VALUE).isEmpty()), otherWorker);
                    assertTrue(skipped.orTimeout(5, TimeUnit.SECONDS).join());
                    locked.markSent(System.currentTimeMillis());
                });
            }
            assertEquals(0, outbox.pendingCount());

            var emptyReport = new Reports(c, context.getBean(ReportStore.class), tx, new ReportSource() {
                @Override public boolean ready() { return true; }

                @Override public Report fetch(ReportPeriod period) {
                    return new Report("api", List.of(), "today", "\uFEFF");
                }
            }, sender);
            String emptyId = UUID.randomUUID().toString();
            mock.reset();
            mock.expect(requestTo(telegramUrl+"sendMessage"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Shopee không trả đơn trong kỳ này")))
                .andRespond(withSuccess("{\"ok\":true}",MediaType.APPLICATION_JSON));
            for (int i = 0; i < 2; i++) {
                mock.expect(requestTo(telegramUrl+"sendDocument"))
                    .andExpect(content().contentTypeCompatibleWith(MediaType.MULTIPART_FORM_DATA))
                    .andRespond(withSuccess("{\"ok\":true}",MediaType.APPLICATION_JSON));
            }
            assertTrue(emptyReport.run(emptyId,null,null,null));
            mock.verify();
            var emptyResult = history.find(emptyId).orElseThrow();
            assertTrue(emptyResult.emptyReport());
            assertEquals(2, emptyResult.links().size());
            String emptyCsv = emptyResult.links().stream().filter(link -> link.endsWith(".csv")).findFirst().orElseThrow();
            assertEquals("\uFEFFChi tiết đơn hàng,Thông tin cửa hàng,Thông tin sản phẩm,Thông tin ưu đãi,Giá trị đơn hàng,Hoa hồng sản phẩm,Hoa hồng đơn hàng\r\n",
                Files.readString(c.reports().resolve(emptyCsv)));
            assertEquals(List.of("text","document","document"), db.queryForList(
                "SELECT kind FROM deliveries WHERE run_id=? AND sent_at IS NOT NULL ORDER BY id", String.class,emptyId));

            var scheduleStore = context.getBean(ScheduleStore.class);
            for (int i=0; i<2; i++) {
                var planner = new Planner(scheduleStore, c, reports, telegram);
                try {
                    planner.run(null);
                    assertEquals(1,scheduleStore.all().size());
                    assertFalse(scheduleStore.all().getFirst().enabled());
                    assertEquals(0,scheduleStore.all().getFirst().lookbackDays());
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
            var channels = channelSettings(channelConfig, channelRepository);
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
            var notifications = notifications(channelConfig, outbox, tx, channels, channelBuilder.build());
            String runId = "channels";
            db.update("INSERT INTO runs(id,started_at,status) VALUES (?,0,'succeeded')",runId);
            notifications.enqueue(runId,"text","summary");
            notifications.enqueue(runId,"document","fixture.csv");
            Files.writeString(dir.resolve("reports/fixture.csv"),"id\n");
            assertEquals(5,db.queryForObject("SELECT count(*) FROM deliveries WHERE run_id=?",Integer.class,runId));
            channelMock.expect(requestTo(telegramUrl+"sendMessage")).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS)
                .contentType(MediaType.APPLICATION_JSON).body("""
                    {"ok":false,"error_code":429,"parameters":{"retry_after":"invalid"}}
                    """));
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
            assertEquals(1, db.queryForObject("SELECT count(*) FROM deliveries WHERE last_error='Telegram trả lỗi 429'", Integer.class));
            assertEquals(3, history.find(runId).orElseThrow().delivery().sent());
            assertEquals(1, history.find(runId).orElseThrow().delivery().retry());

            for (int i=0; i<25; i++) db.update("INSERT INTO runs(id,started_at,status) VALUES (?,100,'failed')","tie-%02d".formatted(i));
            var dashboard = new Dashboard(scheduleStore, history, outbox,
                new Planner(scheduleStore, c, reports, notifications), reports, c);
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
            var firstPage = history.page(new RunHistory.Cursor(101, "start"));
            var secondPage = history.page(firstPage.next());
            assertTrue(Collections.disjoint(firstPage.entries().stream().map(RunHistory.Entry::cursor).toList(),
                secondPage.entries().stream().map(RunHistory.Entry::cursor).toList()));
        } finally { root.execute("DROP SCHEMA "+schema+" CASCADE"); }
    }

    private static NotificationSettings channelSettings(Settings settings, NotificationChannelRepository repository) {
        return new NotificationSettings(settings, repository, new NotificationTokenCipher(settings));
    }

    private static Notifications notifications(Settings settings, NotificationOutbox outbox, TransactionTemplate tx,
                                               NotificationSettings channels, RestClient client) {
        return new Notifications(outbox, tx, channels, List.of(
            NotificationConfiguration.telegramSender(client, settings),
            NotificationConfiguration.zaloSender(client, settings),
            NotificationConfiguration.messengerSender(client)));
    }
}
