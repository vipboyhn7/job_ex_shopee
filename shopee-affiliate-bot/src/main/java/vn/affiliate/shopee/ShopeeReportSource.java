package vn.affiliate.shopee;

import vn.affiliate.config.Settings;
import vn.affiliate.report.Report;
import vn.affiliate.report.ReportPeriod;
import vn.affiliate.report.ReportSource;

import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import java.nio.file.Files;
import org.springframework.stereotype.Component;

@Component
@Slf4j
@RequiredArgsConstructor
public class ShopeeReportSource implements ReportSource {
    private final Settings settings;
    private final Shopee browser;


    @PostConstruct
    void logConfiguration() {
        if (ReportWorker.configured(settings)) {
            log.info("Nguồn báo cáo đã cấu hình dùng Mac worker.");
        } else {
            log.info("Nguồn báo cáo dùng Chromium cục bộ. Tệp phiên={} sẵnSàng={}",
                settings.session(), ready());
        }
    }

    @Override
    public boolean ready() {
        return ReportWorker.configured(settings)
            || Files.isRegularFile(settings.session()) && settings.get("SESSION_ENCRYPTION_KEY").matches("(?i)[0-9a-f]{64}");
    }

    @Override
    public Report fetch(ReportPeriod period) throws Exception {
        if (ReportWorker.configured(settings)) {
            log.info("Gửi yêu cầu lấy báo cáo tới Mac worker runId={}", MDC.get("runId"));
            return ReportWorker.fetch(settings, period);
        }
        boolean headless = settings.flag("SHOPEE_HEADLESS", true);
        log.info("Lấy báo cáo bằng Chromium cục bộ runId={} headless={}", MDC.get("runId"), headless);
        return browser.fetch(headless, period);
    }
}
