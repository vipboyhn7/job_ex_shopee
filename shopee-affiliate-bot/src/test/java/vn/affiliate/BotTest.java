package vn.affiliate;

import vn.affiliate.config.Settings;
import vn.affiliate.report.Order;
import vn.affiliate.report.Report;
import vn.affiliate.report.ReportPeriod;
import vn.affiliate.schedule.Schedule;
import vn.affiliate.shopee.ApiPages;
import vn.affiliate.shopee.OrderParser;
import vn.affiliate.shopee.ReportWorker;
import vn.affiliate.shopee.SessionFile;
import vn.affiliate.shopee.Shopee;
import vn.affiliate.shopee.ShopeeReportSource;
import vn.affiliate.shopee.Spreadsheets;

import com.google.gson.JsonParser;
import java.math.BigDecimal;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class BotTest {
    @TempDir Path dir;
    Settings c = new Settings(Map.of());

    @Test void acceptsBothCronFormatsInVietnamTime() {
        var start = Instant.parse("2026-12-13T23:00:00Z");
        for (String cron : List.of("0 8,12,20 * * *","0 0 8,12,20 * * *")) {
            var schedule = new Schedule("default",cron,"Asia/Ho_Chi_Minh",0,true);
            assertEquals(Instant.parse("2026-12-14T01:00:00Z"),schedule.after(start));
            assertEquals("08:00 · 12:00 · 20:00",schedule.label());
        }
        assertThrows(IllegalArgumentException.class,()->Schedule.parse("0 24 * * *"));
    }
    @Test void readsNodeSessionAndRejectsTampering() throws Exception {
        Settings config = new Settings(Map.of("BOT_DATA_DIR",dir.toString(),"SESSION_ENCRYPTION_KEY","7b".repeat(32)));
        var data = Base64.getDecoder().decode("U0hPUEVFLVNFU1NJT04tdjEK2LI4HHKpnP9JFl70ZLhbNIal+JFx6YBu8qknhYJtd36wYtjEqHXH4/q6J0jINrQ6C5iRPQlE1w==");
        Files.write(config.session(),data);
        assertEquals("{\"cookies\":[],\"origins\":[]}",SessionFile.read(config));
        SessionFile.save(config,"test");
        assertEquals("test",SessionFile.read(config));
        data[30]^=1;
        Files.write(config.session(),data);
        assertThrows(javax.crypto.AEADBadTagException.class,()->SessionFile.read(config));
    }
    @Test void exportRoundTrip() throws Exception {
        var orders = List.of(new Order("0012345678912345678912345","Đã giao","2026-12-14",new BigDecimal("31.75")));
        for (String ext : List.of("csv","xlsx")) {
            var path = dir.resolve("orders."+ext);
            Spreadsheets.write(path,orders);
            assertEquals(orders,Spreadsheets.read(c,path,ext));
        }
    }
    @Test void vietnameseCsvAndFormulaProtection() throws Exception {
        Path path = dir.resolve("example.csv");
        Files.writeString(path,"Thông tin\nMã đơn;Trạng thái;Hoa hồng sản phẩm (₫)\n123;=TEST;1.200,50\n123;=TEST;300\n");
        var orders = Spreadsheets.read(c,path,"csv");
        assertEquals(new BigDecimal("1500.50"),orders.getFirst().commission());
        Spreadsheets.write(path,orders);
        assertTrue(Files.readString(path).contains("'=TEST"));
    }
    @Test void nestedOrdersKeepPrecisionAndIgnoreConversionTotal() {
        var parser = new OrderParser(new Settings(Map.of("SHOPEE_API_AMOUNT_DIVISOR","100")),true);
        parser.add(JsonParser.parseString("""
            {"totalCommission":90000,"orders":[
              {"orderId":123456789123456789123456,"items":[{"commission":123},{"commission":23}]},
              {"orderId":"B","orderCommission":300,"items":[{"commission":999}]},
              {"orderId":"C","items":[{"commission":1},{}]}]}
            """));
        var orders = parser.result();
        assertEquals("123456789123456789123456",orders.getFirst().id());
        assertEquals(new BigDecimal("1.46"),orders.getFirst().commission());
        assertEquals(new BigDecimal("3"),orders.get(1).commission());
        assertNull(orders.getLast().commission());
    }
    @Test void rejectsApiErrorUnknownAndDuplicatePages() {
        var api = new ApiPages(c);
        var page = ApiPages.decode("{\"data\":{\"orders\":[],\"has_more\":false}}");
        assertFalse(api.add(page,null));
        assertThrows(IllegalStateException.class,()->api.add(page,null));
        assertThrows(IllegalStateException.class,()->ApiPages.decode("{\"error\":5}"));
        assertThrows(IllegalStateException.class,()->new ApiPages(c).add(ApiPages.decode("[]"),null));
    }
    @Test void acceptsNullConversionListOnlyForConfirmedEmptySuccess() {
        var empty = ApiPages.decode("{\"code\":0,\"data\":{\"total_count\":0,\"list\":null}}");
        var api = new ApiPages(c);
        assertFalse(api.add(empty,null));
        assertTrue(api.orders().isEmpty());
        var configured = new ApiPages(new Settings(Map.of("SHOPEE_API_ROWS_PATH", "data.list")));
        assertFalse(configured.add(empty,null));
        for (var body : List.of(
            "{\"code\":0,\"data\":{\"total_count\":2,\"list\":null}}",
            "{\"code\":1,\"data\":{\"total_count\":0,\"list\":null}}")) {
            assertThrows(IllegalArgumentException.class,()->new ApiPages(c).add(ApiPages.decode(body),null));
        }
    }
    @Test void rejectsOffsiteLogin() {
        assertThrows(IllegalArgumentException.class,()->c.url("SHOPEE_LOGIN_URL","https://example.org/"));
    }
    @Test void exportsOrdersReceivedFromMacWorker() throws Exception {
        String token = "a".repeat(64);
        var order = new Order("TEST-20261201", "confirmed", "2026-12-01", new BigDecimal("12500.50"));
        var date = LocalDate.now(c.zone()).minusDays(1);
        var period = new ReportPeriod(date.minusDays(6),date);
        var source = new Report("api", List.of(order),period.label());
        var server = ReportWorker.start(0,token,10,c.zone(),received -> {
            assertEquals(period,received);
            return source;
        });
        try {
            var url = "http://127.0.0.1:" + server.getAddress().getPort();
            var settings = new Settings(Map.of("BOT_REPORT_WORKER_URL", url, "BOT_REPORT_WORKER_TOKEN", token));
            var report = new ShopeeReportSource(settings, new Shopee(settings)).fetch(period);
            assertEquals(source,report);
            var csv = dir.resolve("worker.csv");
            Spreadsheets.write(csv,report.orders());
            var saved = Spreadsheets.read(c,csv,"csv").getFirst();
            assertEquals(order.id(),saved.id());
            assertEquals(0,order.commission().compareTo(saved.commission()));
            var badToken = new Settings(Map.of("BOT_REPORT_WORKER_URL", url, "BOT_REPORT_WORKER_TOKEN", "b".repeat(64)));
            assertThrows(IllegalStateException.class,() -> ReportWorker.fetch(badToken,period));
        } finally {
            server.stop(0);
        }
    }
    @Test void validatesManualReportPeriods() {
        var latest = LocalDate.of(2026,12,14);
        assertNull(ReportPeriod.parse("","",latest));
        assertEquals(new ReportPeriod(latest.minusDays(89),latest),
            ReportPeriod.parse(latest.minusDays(89).toString(),latest.toString(),latest));
        assertThrows(IllegalArgumentException.class,() -> ReportPeriod.parse("2026-12-13","",latest));
        assertThrows(IllegalArgumentException.class,() -> ReportPeriod.parse("2026-12-10","2026-12-09",latest));
        assertThrows(IllegalArgumentException.class,() -> ReportPeriod.parse("2026-12-13","2026-12-15",latest));
        assertThrows(IllegalArgumentException.class,() -> ReportPeriod.parse(latest.minusDays(90).toString(),latest.toString(),latest));
    }
    @Test void scheduledPeriodUsesTheLocalDayOfTheTick() {
        var tick = Instant.parse("2026-12-15T16:59:00Z");
        var zone = ZoneId.of("Asia/Ho_Chi_Minh");
        var rolling = new Schedule("last-week","0 8 * * *",zone.getId(),120,true,7);
        assertEquals(new ReportPeriod(LocalDate.of(2026,12,8),LocalDate.of(2026,12,14)),rolling.periodAt(tick,zone));
        assertNull(new Schedule("default","0 8 * * *",zone.getId(),120,true).periodAt(tick,zone));
        assertThrows(IllegalArgumentException.class,() -> new Schedule("long","0 8 * * *",zone.getId(),0,true,91));
    }
}
