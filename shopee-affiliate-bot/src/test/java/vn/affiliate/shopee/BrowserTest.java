package vn.affiliate.shopee;

import vn.affiliate.config.Settings;
import vn.affiliate.report.ReportLoginRequired;
import vn.affiliate.report.ReportPeriod;

import com.microsoft.playwright.*;
import java.time.LocalDate;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="BOT_INTEGRATION",matches="true")
class BrowserTest {
    @Test void readsTheRequestedReportPeriod() throws Exception {
        try (var pw = Playwright.create(); var browser = pw.chromium().launch(new BrowserType.LaunchOptions().setChannel("chromium")); var ctx = browser.newContext()) {
            ctx.setDefaultTimeout(3500);
            var settings = new Settings(Map.of("SHOPEE_REPORT_SOURCE","api", "SHOPEE_FROM_SELECTOR","#from",
                "SHOPEE_TO_SELECTOR","#to", "SHOPEE_SEARCH_SELECTOR","#search"));
            var period = new ReportPeriod(LocalDate.of(2026,11,28),LocalDate.of(2026,12,2));
            long start = period.from().atStartOfDay(settings.zone()).toEpochSecond();
            long end = period.to().plusDays(1).atStartOfDay(settings.zone()).toEpochSecond()-1;
            String expected = "purchase_time_s=" + start + "&purchase_time_e=" + end;
            ctx.route("**/*", route -> {
                var url = route.request().url();
                if (url.contains("/api/v3/report/list")) {
                    String id = url.endsWith(expected) ? "SELECTED" : "WRONG-PERIOD";
                    route.fulfill(new Route.FulfillOptions().setContentType("application/json")
                        .setBody("{\"data\":{\"list\":[{\"order_id\":\""+id+"\",\"commission\":5}],\"total_count\":1}}"));
                } else route.fulfill(new Route.FulfillOptions().setContentType("text/html").setBody("""
                    <input id="from" type="date"><input id="to" type="date">
                    <button id="search">Tìm kiếm</button>
                    <script>
                    document.querySelector('#search').onclick = () => {
                      const time = (id, end) => Date.parse(document.querySelector(id).value +
                          (end ? 'T23:59:59+07:00' : 'T00:00:00+07:00')) / 1000;
                      fetch('/api/v3/report/list?purchase_time_s=0&purchase_time_e=0');
                      setTimeout(() => fetch('/api/v3/report/list?purchase_time_s=' + time('#from',false) +
                          '&purchase_time_e=' + time('#to',true)), 50);
                    };
                    </script>
                    """));
            });
            var report = new Shopee(settings).collect(ctx,period);
            assertEquals(period.label(),report.range());
            assertEquals("SELECTED",report.orders().getFirst().id());
        }
    }

    @Test void reportsVerificationRedirectWhileWaitingForReportApi() {
        try (var pw = Playwright.create(); var browser = pw.chromium().launch(new BrowserType.LaunchOptions().setChannel("chromium")); var ctx = browser.newContext()) {
            ctx.setDefaultTimeout(3500);
            ctx.route("https://affiliate.shopee.vn/report/conversion_report", route ->
                route.fulfill(new Route.FulfillOptions().setContentType("text/html")
                    .setBody("<script>setTimeout(() => location.href='https://shopee.vn/verify/traffic/error', 100)</script>")));
            ctx.route("https://shopee.vn/verify/traffic/error", route ->
                route.fulfill(new Route.FulfillOptions().setContentType("text/html").setBody("Xác minh")));

            var shopee = new Shopee(new Settings(Map.of("SHOPEE_REPORT_SOURCE", "api")));
            assertThrows(ReportLoginRequired.class, () -> shopee.collect(ctx));
        }
    }

    @Test void readsTheFullDashboardHeaderWhenTheApiReturnsNoOrders() throws Exception {
        try (var pw = Playwright.create(); var browser = pw.chromium()
                .launch(new BrowserType.LaunchOptions().setChannel("chromium"));
             var ctx = browser.newContext()) {
            ctx.setDefaultTimeout(3500);
            ctx.route("**/get_conversion_report", route ->
                route.fulfill(new Route.FulfillOptions().setContentType("application/json")
                    .setBody("{\"code\":0,\"data\":{\"list\":null,\"total_count\":0}}")));
            ctx.route("**/report/conversion_report", route ->
                route.fulfill(new Route.FulfillOptions().setContentType("text/html; charset=UTF-8").setBody("""
                    <table><thead><tr><th>Chi tiết đơn hàng</th></tr></thead></table>
                    <table><thead><tr>
                        <th style="visibility:hidden"><span class="ant-table-column-title">Chi tiết đơn hàng</span></th>
                        <th><span class="ant-table-column-title">Thông tin cửa hàng</span></th>
                        <th><span class="ant-table-column-title">Một cột mới trên Shopee</span></th>
                        <th><span class="ant-table-column-title">Hoa hồng đơn hàng</span><i>?</i></th>
                    </tr></thead></table>
                    <script>fetch('/get_conversion_report')</script>
                    """)));
            var report = new Shopee(new Settings(Map.of("SHOPEE_REPORT_SOURCE", "api"))).collect(ctx);
            assertTrue(report.orders().isEmpty());
            assertEquals("\uFEFFChi tiết đơn hàng,Thông tin cửa hàng,Một cột mới trên Shopee,Hoa hồng đơn hàng\r\n",
                report.csv());
        }
    }

    @Test void mockedDashboard() throws Exception {
        try (var pw = Playwright.create(); var browser = pw.chromium().launch(new BrowserType.LaunchOptions().setChannel("chromium")); var ctx = browser.newContext()) {
            ctx.setDefaultTimeout(3500);
            ctx.route("**/*", route -> {
                var url = route.request().url();
                if (url.contains("get_conversion_report")) {
                    boolean more = url.endsWith("1");
                    route.fulfill(new Route.FulfillOptions().setContentType("application/json")
                        .setBody("{\"data\":{\"list\":[{\"order_id\":\""+(more?"a":"b")+"\",\"commission\":5}],\"has_more\":"+more+"}}"));
                } else route.fulfill(new Route.FulfillOptions().setContentType("text/html").setBody("""
                    <a download="data.csv" href="data:text/csv,order_id,commission,sku%0Aabc,33,sku-original">Export</a>
                    <button onclick="fetch('/get_conversion_report?2')">Next Page</button>
                    <script>fetch('/get_conversion_report?1')</script>
                    """));
            });
            var csv = new Shopee(new Settings(Map.of())).collect(ctx);
            assertEquals("abc",csv.orders().getFirst().id());
            assertEquals("\uFEFForder_id,commission,sku\r\nabc,33,sku-original\r\n",csv.csv());
            var api = new Shopee(new Settings(Map.of("SHOPEE_REPORT_SOURCE","api"))).collect(ctx);
            assertEquals(2,api.orders().size());
            assertEquals("b",api.orders().getLast().id());
            assertEquals("\uFEFForder_id,commission\r\na,5\r\nb,5\r\n",api.csv());
        }
    }
}
