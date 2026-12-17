package vn.affiliate.shopee;

import vn.affiliate.common.JsonValues;
import vn.affiliate.config.Settings;
import vn.affiliate.report.Report;
import vn.affiliate.report.ReportLoginRequired;
import vn.affiliate.report.ReportPeriod;

import com.google.gson.JsonParser;
import com.microsoft.playwright.*;
import com.microsoft.playwright.options.*;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import java.net.URI;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

@Component
@Slf4j
public class Shopee {
    private static final Pattern VERIFICATION_PATH =
        Pattern.compile("(?:^|/)(login|signin|sign-in|captcha|verify)(?:/|$)",Pattern.CASE_INSENSITIVE);
    private final Settings c;
    private final URI reportUrl;
    private final int timeout;
    private final Pattern api;

    public Shopee(Settings c) {
        this.c = c;
        reportUrl = c.url("SHOPEE_REPORT_URL","/report/conversion_report");
        timeout = 1000*c.number("SHOPEE_ACTION_TIMEOUT_SECONDS",25,1,300);
        api = Pattern.compile(c.get("SHOPEE_API_PATH_REGEX","(?:^/api/v3/report/list|(?:^|/)get_conversion_report)/?$"),Pattern.CASE_INSENSITIVE);
    }
    private Browser browser(Playwright pw, boolean headless) {
        boolean mac = System.getProperty("os.name").startsWith("Mac");
        String channel = mac ? c.get("SHOPEE_MAC_BROWSER_CHANNEL","chromium") : "chromium";
        if (!Set.of("chromium","chrome").contains(channel))
            throw new IllegalArgumentException("SHOPEE_MAC_BROWSER_CHANNEL phải là chromium hoặc chrome.");
        var browser = pw.chromium().launch(new BrowserType.LaunchOptions().setChannel(channel).setHeadless(headless)
            .setChromiumSandbox(c.flag("SHOPEE_CHROMIUM_SANDBOX",true)).setTimeout(timeout));
        log.info("Đã mở trình duyệt Shopee runId={} kênh={} phiênBản={} headless={}",
            MDC.get("runId"), channel, browser.version(), headless);
        return browser;
    }
    private Browser.NewContextOptions options() {
        return new Browser.NewContextOptions().setTimezoneId(c.zone().toString()).setLocale("vi-VN").setAcceptDownloads(true);
    }
    private Locator button(Page page, String regex) {
        return page.getByRole(AriaRole.BUTTON,new Page.GetByRoleOptions().setName(Pattern.compile(regex,Pattern.CASE_INSENSITIVE)));
    }
    private Locator exportButton(Page p) {
        String regex = "^(xuất( dữ liệu| báo cáo)?|export( data| report)?|download( report)?)$";
        return button(p,regex).or(p.getByRole(AriaRole.LINK,new Page.GetByRoleOptions().setName(Pattern.compile(regex,Pattern.CASE_INSENSITIVE)))).first();
    }
    private boolean isVerificationUrl(URI url) {
        String host = url.getHost();
        return host != null && (host.equals("shopee.vn") || host.endsWith(".shopee.vn"))
            && VERIFICATION_PATH.matcher(url.getPath()).find();
    }
    private void check(Page page) {
        var url = URI.create(page.url());
        if (!Settings.shopee(url) || isVerificationUrl(url)
            || page.locator("input[type=password]:visible").count() > 0) throw new ReportLoginRequired();
        if (!url.getPath().replaceFirst("/$","").equals(reportUrl.getPath().replaceFirst("/$","")))
            throw new IllegalStateException("Shopee chuyển hướng. Kiểm tra quyền Affiliate và SHOPEE_REPORT_URL.");
    }
    private void navigate(Page page, URI url) {
        var response = page.navigate(url.toString(),new Page.NavigateOptions().setWaitUntil(WaitUntilState.DOMCONTENTLOADED));
        if (response != null && (response.status()==401 || response.status()==403)) throw new ReportLoginRequired();
        if (response != null && !response.ok()) throw new IllegalStateException("Shopee trả về HTTP " + response.status());
    }
    private void open(Page page) {
        navigate(page,reportUrl);
        check(page);
    }
    public void capture() throws Exception {
        log.info("Bắt đầu đăng nhập Shopee.");
        String step = "kiểm tra khóa mã hóa phiên";
        try {
            c.required("SESSION_ENCRYPTION_KEY");
            step = "mở Chromium và trang đăng nhập";
            try (var pw = Playwright.create(); var browser = browser(pw,false); var ctx = browser.newContext(options())) {
                ctx.setDefaultTimeout(timeout);
                navigate(ctx.newPage(),c.url("SHOPEE_LOGIN_URL","/"));
                step = "chờ xác minh trong trình duyệt";
                log.info("Đang chờ bạn đăng nhập và xác minh trên Chromium.");
                System.out.println("Nhấn Enter tại đây sau khi hoàn tất.");
                if (System.in.read() == -1) throw new IllegalStateException("Cần chạy trong terminal tương tác.");
                step = "kiểm tra quyền mở báo cáo chuyển đổi";
                log.info("Đang kiểm tra phiên Shopee trên trang báo cáo chuyển đổi.");
                var page = ctx.newPage();
                open(page);
                var ready = c.get("SHOPEE_REPORT_READY_SELECTOR");
                var marker = !ready.isEmpty() ? page.locator(ready) :
                    exportButton(page).or(button(page,"^(tìm kiếm|search)$")).or(page.getByRole(AriaRole.HEADING,
                        new Page.GetByRoleOptions().setName(Pattern.compile("báo cáo chuyển đổi|conversion report",Pattern.CASE_INSENSITIVE)))).first();
                marker.waitFor();
                check(page);
                step = "mã hóa và lưu phiên";
                var state = ctx.storageState(new BrowserContext.StorageStateOptions().setIndexedDB(true));
                var json = JsonParser.parseString(state).getAsJsonObject();
                if (json.getAsJsonArray("cookies").isEmpty() && json.getAsJsonArray("origins").isEmpty())
                    throw new ReportLoginRequired();
                SessionFile.save(c,state);
            }
            log.info("Đăng nhập Shopee thành công. Đã lưu phiên mã hóa vào session.enc.");
        } catch (Exception e) {
            log.warn("Đăng nhập Shopee thất bại bước={} lỗi={}", step, e.getClass().getSimpleName());
            throw e;
        }
    }

    private boolean matches(Response r) {
        var url = URI.create(r.url());
        if (!Settings.shopee(url) || !api.matcher(url.getPath()).find()
            || !Set.of("xhr","fetch").contains(r.request().resourceType())) return false;
        var operation = c.get("SHOPEE_API_OPERATION");
        if (operation.isEmpty() || Arrays.asList(Objects.toString(url.getQuery(),"").split("&")).contains("operationName="+operation))
            return true;
        try {
            return operation.equals(OrderParser.text(JsonValues.path(JsonParser.parseString(r.request().postData()),"operationName")));
        } catch (RuntimeException ignored) { return false; }
    }
    private String response(Page page, Runnable action, ReportPeriod period) {
        var r = page.waitForResponse(candidate -> matches(candidate) && matchesPeriod(candidate,period)
            || isVerificationNavigation(page,candidate),action);
        if (isVerificationNavigation(page,r) || r.status()==401 || r.status()==403) throw new ReportLoginRequired();
        check(page);
        if (!r.ok()) throw new IllegalStateException("API Shopee trả về HTTP " + r.status());
        var body = r.text();
        check(page);
        return body;
    }
    private boolean matchesPeriod(Response candidate, ReportPeriod period) {
        var url = URI.create(candidate.url());
        if (period==null || !url.getPath().matches("/api/v3/report/list/?")) return true;
        var query = Arrays.asList(Objects.toString(url.getRawQuery(),"").split("&"));
        long start = period.from().atStartOfDay(c.zone()).toEpochSecond();
        long end = period.to().plusDays(1).atStartOfDay(c.zone()).toEpochSecond() - 1;
        return query.contains("purchase_time_s=" + start) && query.contains("purchase_time_e=" + end);
    }
    private boolean isVerificationNavigation(Page page, Response response) {
        return isVerificationUrl(URI.create(response.url())) && response.request().isNavigationRequest()
            && response.frame().equals(page.mainFrame());
    }
    private void fill(Page page, String key, LocalDate day) {
        var input = page.locator(c.required(key));
        var value = !"date".equals(input.getAttribute("type")) && "DD/MM/YYYY".equals(c.get("SHOPEE_DATE_FORMAT"))
            ? day.format(DateTimeFormatter.ofPattern("dd/MM/yyyy")) : day.toString();
        input.fill(value);
        input.blur();
    }
    Report fetch(boolean headless, ReportPeriod period) throws Exception {
        log.debug("Đọc phiên đăng nhập Shopee runId={}", MDC.get("runId"));
        String state = SessionFile.read(c);
        try (var pw = Playwright.create(); var browser = browser(pw,headless);
             var ctx = browser.newContext(options().setStorageState(state))) {
            ctx.setDefaultTimeout(timeout);
            return collect(ctx,period);
        }
    }
    Report collect(BrowserContext ctx) throws Exception {
        return collect(ctx,null);
    }
    Report collect(BrowserContext ctx, ReportPeriod period) throws Exception {
        String mode = c.get("SHOPEE_REPORT_SOURCE","auto");
        if (!Set.of("auto","export","api").contains(mode)) throw new IllegalArgumentException("Kiểm tra SHOPEE_REPORT_SOURCE.");
        String runId = MDC.get("runId");
        log.info("Mở báo cáo chuyển đổi Shopee runId={} chếĐộ={}", runId, mode);
        if (!mode.equals("api")) {
            try (var page = ctx.newPage()) { return collectPage(page,false,period); }
            catch (Exception e) {
                if (!mode.equals("auto") || e instanceof ReportLoginRequired || Thread.currentThread().isInterrupted()) throw e;
                log.warn("Không lấy được tệp xuất Shopee runId={} lỗi={}. Đang thử API báo cáo.",
                    runId, e.getClass().getSimpleName());
            }
        }
        try (var page = ctx.newPage()) { return collectPage(page,true,period); }
    }
    private Report collectPage(Page p, boolean viaApi, ReportPeriod period) throws Exception {
        try {
            return readReport(p,viaApi,period);
        } catch (PlaywrightException e) {
            // A navigation can discard a pending API response or download.
            if (isVerificationUrl(URI.create(p.url()))) throw new ReportLoginRequired();
            throw e;
        }
    }
    private Report readReport(Page p, boolean viaApi, ReportPeriod period) throws Exception {
        int days = period==null ? c.number("SHOPEE_LOOKBACK_DAYS",0,0,90) : 0;
        String search = days > 0 ? c.required("SHOPEE_SEARCH_SELECTOR") : c.get("SHOPEE_SEARCH_SELECTOR");
        String busy = c.get("SHOPEE_REPORT_BUSY_SELECTOR");
        String range = "Bộ lọc mặc định trên Shopee";
        Runnable action = () -> open(p);
        if (period != null) {
            open(p);
            applyPeriod(p,period);
            range = period.label();
            var searchButton = search.isEmpty() ? button(p,"^(tìm kiếm|search)$") : p.locator(search);
            action = searchButton::click;
        } else if (!search.isEmpty()) {
            open(p);
            if (days > 0) {
                LocalDate to = LocalDate.now(c.zone()), from = to.minusDays(days-1);
                fill(p,"SHOPEE_FROM_SELECTOR",from);
                fill(p,"SHOPEE_TO_SELECTOR",to);
                range = from+" đến "+to;
            }
            action = () -> p.locator(search).click();
        }
        if (viaApi) {
            log.info("Đọc các trang API Shopee runId={} kỳ={}", MDC.get("runId"), range);
            var pages = new ApiPages(c);
            var next = c.get("SHOPEE_NEXT_SELECTOR").isEmpty() ? button(p,"^(next( page)?|trang (kế tiếp|tiếp theo))$")
                .or(p.locator("[aria-label='Next Page'],[title='Next Page']")).first() : p.locator(c.get("SHOPEE_NEXT_SELECTOR"));
            while (pages.add(ApiPages.decode(response(p,action,period)),next)) {
                if (next.isDisabled()) throw new IllegalStateException("Không mở được trang tiếp theo.");
                action = next::click;
            }
            var orders = pages.orders();
            List<String> emptyHeaders = orders.isEmpty() ? readReportHeaders(p) : List.of();
            return new Report("api",orders,range,pages.csv(emptyHeaders));
        }
        if (period != null || !search.isEmpty() && busy.isEmpty()) ApiPages.decode(response(p,action,period));
        else action.run();
        if (!busy.isEmpty()) p.locator(busy).waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.HIDDEN));
        int wait = 1000*c.number("SHOPEE_EXPORT_TIMEOUT_SECONDS",90,1,600);
        log.info("Chờ tải tệp xuất Shopee runId={} kỳ={}", MDC.get("runId"), range);
        var download = p.waitForDownload(new Page.WaitForDownloadOptions().setTimeout(wait), () -> {
            String selector = c.get("SHOPEE_EXPORT_SELECTOR");
            (selector.isEmpty() ? exportButton(p) : p.locator(selector)).click();
            for (String key : List.of("SHOPEE_EXPORT_CONFIRM_SELECTOR","SHOPEE_EXPORT_DOWNLOAD_SELECTOR"))
                if (!c.get(key).isEmpty()) p.locator(c.get(key)).click(new Locator.ClickOptions().setTimeout(wait));
        });
        check(p);
        var name = download.suggestedFilename();
        String ext = name.substring(name.lastIndexOf('.')+1).toLowerCase(Locale.ROOT);
        log.info("Đã tải tệp xuất Shopee runId={}. Đang đọc dữ liệu.", MDC.get("runId"));
        return Spreadsheets.read(c,download.path(),ext,range);
    }

    private List<String> readReportHeaders(Page page) {
        var headerRows = page.locator("thead tr").filter(new Locator.FilterOptions()
            .setHasText(Pattern.compile("chi tiết đơn hàng|order details", Pattern.CASE_INSENSITIVE)));
        try {
            headerRows.first().waitFor(new Locator.WaitForOptions()
                .setState(WaitForSelectorState.ATTACHED).setTimeout(Math.min(timeout, 4000)));
        } catch (TimeoutError e) {
            log.debug("Không thấy hàng tiêu đề Shopee runId={}. Sẽ dùng tiêu đề dự phòng.", MDC.get("runId"));
            return List.of();
        }

        // Ant Design renders a shorter duplicate header for pinned columns.
        // Read textContent so the label in the full row is included even if its cell is hidden.
        List<String> headers = headerRows.all().stream()
            .map(row -> row.locator(":scope > th").all().stream()
                .map(cell -> {
                    var title = cell.locator(".ant-table-column-title");
                    String text = title.count() > 0 ? title.first().textContent() : cell.textContent();
                    return Objects.toString(text, "").replaceAll("(?U)\\s+", " ").strip();
                })
                .filter(text -> !text.isEmpty()).toList())
            .max(Comparator.comparingInt(List::size))
            .orElse(List.of());
        log.info("Đọc tiêu đề bảng Shopee runId={} sốCột={}", MDC.get("runId"), headers.size());
        return headers;
    }

    private void applyPeriod(Page page, ReportPeriod period) {
        if (!c.get("SHOPEE_FROM_SELECTOR").isEmpty() || !c.get("SHOPEE_TO_SELECTOR").isEmpty()) {
            fill(page,"SHOPEE_FROM_SELECTOR",period.from());
            fill(page,"SHOPEE_TO_SELECTOR",period.to());
            return;
        }
        var from = page.getByPlaceholder("Ngày bắt đầu",new Page.GetByPlaceholderOptions().setExact(true));
        var to = page.getByPlaceholder("Ngày kết thúc",new Page.GetByPlaceholderOptions().setExact(true));
        from.click();
        pickDate(page,period.from());
        pickDate(page,period.to());
        var display = DateTimeFormatter.ofPattern("dd-MM-uuuu");
        if (!from.inputValue().equals(period.from().format(display)) || !to.inputValue().equals(period.to().format(display)))
            throw new IllegalStateException("Shopee chưa áp dụng đúng kỳ đã chọn.");
    }

    private void pickDate(Page page, LocalDate day) {
        var panels = page.locator(".ant-calendar-range-part:visible");
        panels.first().waitFor();
        String title = day.getDayOfMonth() + " tháng " + day.getMonthValue() + " năm " + day.getYear();
        var cell = panels.locator("td[title='" + title + "']:not(.ant-calendar-last-month-cell):not(.ant-calendar-next-month-btn-day)");
        var month = YearMonth.from(day);
        for (int moves = 0; moves < 12; moves++) {
            if (cell.count() == 1) {
                if (cell.and(page.locator(".ant-calendar-disabled-cell")).count() > 0) break;
                cell.locator(".ant-calendar-date").click();
                return;
            }
            var left = panels.first();
            var right = panels.last();
            Locator arrow;
            if (month.isBefore(shownMonth(left))) arrow = left.locator(".ant-calendar-prev-month-btn");
            else if (month.isAfter(shownMonth(right))) arrow = right.locator(".ant-calendar-next-month-btn");
            else arrow = left.locator(".ant-calendar-next-month-btn");
            if (!arrow.isVisible()) break;
            arrow.click();
        }
        throw new IllegalArgumentException("Shopee không cho chọn ngày " + day + ". Hãy chọn kỳ khác.");
    }

    private YearMonth shownMonth(Locator panel) {
        int year = Integer.parseInt(panel.locator(".ant-calendar-year-select").innerText().strip());
        int month = Integer.parseInt(panel.locator(".ant-calendar-month-select").innerText().replaceAll("\\D", ""));
        return YearMonth.of(year,month);
    }
}
