package vn.affiliate;

import com.microsoft.playwright.*;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="BOT_INTEGRATION",matches="true")
class BrowserTest {
    @Test void reportsVerificationRedirectWhileWaitingForReportApi() {
        try (var pw = Playwright.create(); var browser = pw.chromium().launch(); var ctx = browser.newContext()) {
            ctx.setDefaultTimeout(3500);
            ctx.route("https://affiliate.shopee.vn/report/conversion_report", route ->
                route.fulfill(new Route.FulfillOptions().setContentType("text/html")
                    .setBody("<script>setTimeout(() => location.href='https://shopee.vn/verify/traffic/error', 100)</script>")));
            ctx.route("https://shopee.vn/verify/traffic/error", route ->
                route.fulfill(new Route.FulfillOptions().setContentType("text/html").setBody("Xác minh")));

            var shopee = new Shopee(new Settings(Map.of("SHOPEE_REPORT_SOURCE", "api")));
            assertThrows(Shopee.LoginRequired.class, () -> shopee.collect(ctx));
        }
    }

    @Test void mockedDashboard() throws Exception {
        try (var pw = Playwright.create(); var browser = pw.chromium().launch(); var ctx = browser.newContext()) {
            ctx.setDefaultTimeout(3500);
            ctx.route("**/*", route -> {
                var url = route.request().url();
                if (url.contains("get_conversion_report")) {
                    boolean more = url.endsWith("1");
                    route.fulfill(new Route.FulfillOptions().setContentType("application/json")
                        .setBody("{\"data\":{\"list\":[{\"order_id\":\""+(more?"a":"b")+"\",\"commission\":5}],\"has_more\":"+more+"}}"));
                } else route.fulfill(new Route.FulfillOptions().setContentType("text/html").setBody("""
                    <a download="data.csv" href="data:text/csv,order_id,commission%0Aabc,33">Export</a>
                    <button onclick="fetch('/get_conversion_report?2')">Next Page</button>
                    <script>fetch('/get_conversion_report?1')</script>
                    """));
            });
            var csv = new Shopee(new Settings(Map.of())).collect(ctx);
            assertEquals("abc",csv.orders().getFirst().id());
            var api = new Shopee(new Settings(Map.of("SHOPEE_REPORT_SOURCE","api"))).collect(ctx);
            assertEquals(2,api.orders().size());
            assertEquals("b",api.orders().getLast().id());
        }
    }
}
