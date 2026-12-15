package vn.affiliate.report;

import vn.affiliate.config.Settings;
import vn.affiliate.notification.Notifications;
import vn.affiliate.shopee.Shopee;
import vn.affiliate.shopee.Spreadsheets;

import lombok.RequiredArgsConstructor;
import java.math.BigDecimal;
import java.nio.file.*;
import java.text.NumberFormat;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@RequiredArgsConstructor
public class Reports {
    private final Settings c;
    private final ReportStore store;
    private final TransactionTemplate tx;
    private final ReportSource source;
    private final Notifications notifications;


    public boolean ready() {
        return source.ready();
    }

    public boolean run(String name, Long tick) {
        return run(name,tick,null);
    }
    public boolean run(String name, Long tick, ReportPeriod period) {
        return run(UUID.randomUUID().toString(), name, tick, period);
    }
    public boolean run(String id, String name, Long tick, ReportPeriod period) {
        boolean ran = store.withRunLock(() -> collect(id, name, tick, period));
        if (ran) notifications.deliver(false);
        return ran;
    }

    private boolean collect(String id, String name, Long tick, ReportPeriod period) {
        long now = System.currentTimeMillis();
        if (!store.begin(id, name, tick, now)) return false;
        var files = new ArrayList<Path>();
        try {
            FutureTask<Report> task = new FutureTask<>(() -> source.fetch(period));
            int seconds = c.number("BOT_RUN_TIMEOUT_SECONDS",600,10,7200);
            Thread.startVirtualThread(task);
            Report report;
            try { report = task.get(seconds,TimeUnit.SECONDS); }
            finally { task.cancel(true); }
            Files.createDirectories(c.reports());
            for (var ext : c.format().equals("both") ? List.of("csv","xlsx") : List.of(c.format())) {
                Path path = c.reports().resolve("shopee-conversion-"+now+"-"+id+"."+ext);
                files.add(path);
                Spreadsheets.write(path,report.orders());
            }
            tx.executeWithoutResult(status -> save(id,report,files,now));
        } catch (Exception e) {
            for (Path file : files) {
                try { Files.deleteIfExists(file); } catch (Exception ignored) {}
            }
            Throwable cause = e instanceof ExecutionException ? e.getCause() : e;
            String reason = cause instanceof TimeoutException ? "Quá thời gian lấy báo cáo." :
                cause instanceof IllegalStateException || cause instanceof IllegalArgumentException ?
                Objects.toString(cause.getMessage(),"Lỗi dữ liệu").lines().findFirst().orElse("Lỗi dữ liệu") :
                "Không lấy được báo cáo ("+cause.getClass().getSimpleName()+"). Kiểm tra cấu hình và phiên Shopee.";
            tx.executeWithoutResult(status -> {
                store.fail(id, reason, System.currentTimeMillis());
                notifications.enqueue(id,"text",cause instanceof ReportLoginRequired ? reason
                    : "Không tạo được báo cáo Shopee. Xem lịch sử chạy.");
            });
            throw new IllegalStateException(reason);
        }
        return true;
    }

    private void save(String id, Report report, List<Path> files, long now) {
        int fresh = store.saveOrders(id, report, now);
        var names = files.stream().map(file -> file.getFileName().toString()).toList();
        store.complete(id, report, fresh, System.currentTimeMillis(), String.join(",", names));
        notifications.enqueue(id, "text", summary(report,fresh,now));
        for (String name : names) notifications.enqueue(id, "document", name);
    }
    private String summary(Report report, int fresh, long now) {
        var orders = report.orders();
        var missing = orders.stream().filter(o -> o.commission() == null).count();
        var sum = orders.stream().map(Order::commission).filter(Objects::nonNull).reduce(BigDecimal.ZERO,BigDecimal::add);
        var format = NumberFormat.getNumberInstance(Locale.forLanguageTag("vi-VN"));
        format.setMaximumFractionDigits(40);
        String amount = missing > 0 && missing == orders.size() ? "Chưa có số liệu" : format.format(sum)+" ₫";
        return "Báo cáo chuyển đổi Shopee Affiliate\n"+
            Instant.ofEpochMilli(now).atZone(c.zone()).format(DateTimeFormatter.ofPattern("HH:mm dd/MM/yyyy VV"))+
            "\nKỳ báo cáo · "+report.range()+"\nTổng số đơn · "+orders.size()+"\nĐơn mới · "+fresh+
            "\nHoa hồng mọi trạng thái · "+amount+(missing > 0 ? "\nĐơn thiếu hoa hồng · "+missing : "");
    }
}
