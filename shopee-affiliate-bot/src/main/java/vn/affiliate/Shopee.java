package vn.affiliate;

import com.google.gson.JsonParser;
import com.microsoft.playwright.*;
import com.microsoft.playwright.options.*;
import java.net.URI;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

record Report(String source, List<Order> orders, String range) {}

@Component
class Shopee {
    private static final Pattern VERIFICATION_PATH =
        Pattern.compile("(?:^|/)(login|signin|sign-in|captcha|verify)(?:/|$)",Pattern.CASE_INSENSITIVE);
    private final Settings c;
    private final URI reportUrl;
    private final int timeout;
    private final Pattern api;

    Shopee(Settings c) {
        this.c = c;
        reportUrl = c.url("SHOPEE_REPORT_URL","/report/conversion_report");
        timeout = 1000*c.number("SHOPEE_ACTION_TIMEOUT_SECONDS",25,1,300);
        api = Pattern.compile(c.get("SHOPEE_API_PATH_REGEX","(?:^|/)get_conversion_report/?$"),Pattern.CASE_INSENSITIVE);
    }
    static class LoginRequired extends IllegalStateException {
        LoginRequired() { super("Shopee yêu cầu đăng nhập hoặc xác minh để mở Báo cáo chuyển đổi. Kiểm tra trong trình duyệt và lưu lại phiên bằng ./login.sh."); }
    }
    private Browser browser(Playwright pw, boolean headless) {
        return pw.chromium().launch(new BrowserType.LaunchOptions().setHeadless(headless)
            .setChromiumSandbox(c.flag("SHOPEE_CHROMIUM_SANDBOX",true)).setTimeout(timeout));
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
            || page.locator("input[type=password]:visible").count() > 0) throw new LoginRequired();
        if (!url.getPath().replaceFirst("/$","").equals(reportUrl.getPath().replaceFirst("/$","")))
            throw new IllegalStateException("Shopee chuyển hướng. Kiểm tra quyền Affiliate và SHOPEE_REPORT_URL.");
    }
    private void navigate(Page page, URI url) {
        var response = page.navigate(url.toString(),new Page.NavigateOptions().setWaitUntil(WaitUntilState.DOMCONTENTLOADED));
        if (response != null && (response.status()==401 || response.status()==403)) throw new LoginRequired();
        if (response != null && !response.ok()) throw new IllegalStateException("Shopee trả về HTTP " + response.status());
    }
    private void open(Page page) {
        navigate(page,reportUrl);
        check(page);
    }
    void capture() throws Exception {
        c.required("SESSION_ENCRYPTION_KEY");
        try (var pw = Playwright.create(); var browser = browser(pw,false); var ctx = browser.newContext(options())) {
            ctx.setDefaultTimeout(timeout);
            navigate(ctx.newPage(),c.url("SHOPEE_LOGIN_URL","/"));
            System.out.println("Đăng nhập và xác minh trong Chromium. Nhấn Enter tại đây khi hoàn tất.");
            if (System.in.read() == -1) throw new IllegalStateException("Cần chạy trong terminal tương tác.");
            var page = ctx.newPage();
            open(page);
            var ready = c.get("SHOPEE_REPORT_READY_SELECTOR");
            var marker = !ready.isEmpty() ? page.locator(ready) :
                exportButton(page).or(button(page,"^(tìm kiếm|search)$")).or(page.getByRole(AriaRole.HEADING,
                    new Page.GetByRoleOptions().setName(Pattern.compile("báo cáo chuyển đổi|conversion report",Pattern.CASE_INSENSITIVE)))).first();
            marker.waitFor();
            check(page);
            var state = ctx.storageState(new BrowserContext.StorageStateOptions().setIndexedDB(true));
            var json = JsonParser.parseString(state).getAsJsonObject();
            if (json.getAsJsonArray("cookies").isEmpty() && json.getAsJsonArray("origins").isEmpty())
                throw new LoginRequired();
            SessionFile.save(c,state);
            System.out.println("Đã lưu phiên đã mã hóa trong " + c.session());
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
            return operation.equals(OrderParser.text(ApiPages.path(JsonParser.parseString(r.request().postData()),"operationName")));
        } catch (RuntimeException ignored) { return false; }
    }
    private String response(Page page, Runnable action) {
        var r = page.waitForResponse(candidate -> matches(candidate) || isVerificationNavigation(page,candidate),action);
        if (isVerificationNavigation(page,r) || r.status()==401 || r.status()==403) throw new LoginRequired();
        check(page);
        if (!r.ok()) throw new IllegalStateException("API Shopee trả về HTTP " + r.status());
        var body = r.text();
        check(page);
        return body;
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
    Report fetch() throws Exception {
        if (ReportWorker.configured(c)) return ReportWorker.fetch(c);
        return fetch(c.flag("SHOPEE_HEADLESS",true));
    }
    Report fetch(boolean headless) throws Exception {
        String state = SessionFile.read(c);
        try (var pw = Playwright.create(); var browser = browser(pw,headless);
             var ctx = browser.newContext(options().setStorageState(state))) {
            ctx.setDefaultTimeout(timeout);
            return collect(ctx);
        }
    }
    Report collect(BrowserContext ctx) throws Exception {
        String mode = c.get("SHOPEE_REPORT_SOURCE","auto");
        if (!Set.of("auto","export","api").contains(mode)) throw new IllegalArgumentException("Kiểm tra SHOPEE_REPORT_SOURCE.");
        if (!mode.equals("api")) {
            try (var page = ctx.newPage()) { return collectPage(page,false); }
            catch (Exception e) {
                if (!mode.equals("auto") || e instanceof LoginRequired || Thread.currentThread().isInterrupted()) throw e;
                System.err.println("Không đọc được bản xuất. Đang thử API báo cáo.");
            }
        }
        try (var page = ctx.newPage()) { return collectPage(page,true); }
    }
    private Report collectPage(Page p, boolean viaApi) throws Exception {
        try {
            return readReport(p,viaApi);
        } catch (PlaywrightException e) {
            // A navigation can discard a pending API response or download.
            if (isVerificationUrl(URI.create(p.url()))) throw new LoginRequired();
            throw e;
        }
    }
    private Report readReport(Page p, boolean viaApi) throws Exception {
        int days = c.number("SHOPEE_LOOKBACK_DAYS",0,0,90);
        String search = days > 0 ? c.required("SHOPEE_SEARCH_SELECTOR") : c.get("SHOPEE_SEARCH_SELECTOR");
        String busy = c.get("SHOPEE_REPORT_BUSY_SELECTOR");
        String range = "Bộ lọc mặc định trên Shopee";
        Runnable action = () -> open(p);
        if (!search.isEmpty()) {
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
            var pages = new ApiPages(c);
            var next = c.get("SHOPEE_NEXT_SELECTOR").isEmpty() ? button(p,"^(next( page)?|trang (kế tiếp|tiếp theo))$")
                .or(p.locator("[aria-label='Next Page'],[title='Next Page']")).first() : p.locator(c.get("SHOPEE_NEXT_SELECTOR"));
            while (pages.add(ApiPages.decode(response(p,action)),next)) {
                if (next.isDisabled()) throw new IllegalStateException("Không mở được trang tiếp theo.");
                action = next::click;
            }
            return new Report("api",pages.orders(),range);
        }
        if (!search.isEmpty() && busy.isEmpty()) ApiPages.decode(response(p,action));
        else action.run();
        if (!busy.isEmpty()) p.locator(busy).waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.HIDDEN));
        int wait = 1000*c.number("SHOPEE_EXPORT_TIMEOUT_SECONDS",90,1,600);
        var download = p.waitForDownload(new Page.WaitForDownloadOptions().setTimeout(wait), () -> {
            String selector = c.get("SHOPEE_EXPORT_SELECTOR");
            (selector.isEmpty() ? exportButton(p) : p.locator(selector)).click();
            for (String key : List.of("SHOPEE_EXPORT_CONFIRM_SELECTOR","SHOPEE_EXPORT_DOWNLOAD_SELECTOR"))
                if (!c.get(key).isEmpty()) p.locator(c.get(key)).click(new Locator.ClickOptions().setTimeout(wait));
        });
        check(p);
        var name = download.suggestedFilename();
        String ext = name.substring(name.lastIndexOf('.')+1).toLowerCase(Locale.ROOT);
        return new Report(ext,Spreadsheets.read(c,download.path(),ext),range);
    }
}
