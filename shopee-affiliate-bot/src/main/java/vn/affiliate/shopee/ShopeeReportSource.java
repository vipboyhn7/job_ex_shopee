package vn.affiliate.shopee;

import vn.affiliate.config.Settings;
import vn.affiliate.report.Report;
import vn.affiliate.report.ReportPeriod;
import vn.affiliate.report.ReportSource;

import lombok.RequiredArgsConstructor;
import java.nio.file.Files;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class ShopeeReportSource implements ReportSource {
    private final Settings settings;
    private final Shopee browser;


    @Override
    public boolean ready() {
        return ReportWorker.configured(settings)
            || Files.isRegularFile(settings.session()) && settings.get("SESSION_ENCRYPTION_KEY").matches("(?i)[0-9a-f]{64}");
    }

    @Override
    public Report fetch(ReportPeriod period) throws Exception {
        if (ReportWorker.configured(settings)) return ReportWorker.fetch(settings, period);
        return browser.fetch(settings.flag("SHOPEE_HEADLESS", true), period);
    }
}
