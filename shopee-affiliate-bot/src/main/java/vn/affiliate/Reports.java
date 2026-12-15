package vn.affiliate;

import java.math.BigDecimal;
import java.nio.file.*;
import java.text.NumberFormat;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.jdbc.core.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class Reports {
    private final Settings c;
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final Shopee shopee;
    private final Notifications notifications;

    Reports(Settings c, JdbcTemplate db, TransactionTemplate tx, Shopee shopee, Notifications notifications) {
        this.c=c;
        this.db=db;
        this.tx=tx;
        this.shopee=shopee;
        this.notifications=notifications;
    }

    boolean ready() {
        return ReportWorker.configured(c)
            || Files.isRegularFile(c.session()) && c.get("SESSION_ENCRYPTION_KEY").matches("(?i)[0-9a-f]{64}");
    }

    boolean run(String name, Long tick) {
        return run(name,tick,null);
    }
    boolean run(String name, Long tick, ReportPeriod period) {
        // Keep the advisory lock on one connection while committing run state separately.
        boolean ran = Boolean.TRUE.equals(db.execute((ConnectionCallback<Boolean>) connection -> {
            try (var statement = connection.createStatement()) {
                try (var rs = statement.executeQuery("SELECT pg_try_advisory_lock(65711204)")) {
                    if (!rs.next() || !rs.getBoolean(1)) return false;
                }
                try {
                    return collect(name,tick,period);
                } finally {
                    statement.execute("SELECT pg_advisory_unlock(65711204)");
                }
            }
        }));
        if (ran) notifications.deliver(false);
        return ran;
    }

    private boolean collect(String name, Long tick, ReportPeriod period) {
        String id = UUID.randomUUID().toString();
        long now = System.currentTimeMillis();
        db.update("UPDATE runs SET status='abandoned',finished_at=? WHERE status='running'",now);
        if (db.update("""
            INSERT INTO runs(id,schedule_name,scheduled_for,started_at,status)
            VALUES (?,?,?,?,'running') ON CONFLICT DO NOTHING
            """,id,name,tick,now) == 0) return false;
        var files = new ArrayList<Path>();
        try {
            FutureTask<Report> task = new FutureTask<>(period==null ? shopee::fetch : () -> shopee.fetch(period));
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
                db.update("UPDATE runs SET status='failed',error=?,finished_at=? WHERE id=?",reason,System.currentTimeMillis(),id);
                notifications.enqueue(id,"text",cause instanceof Shopee.LoginRequired ? reason
                    : "Không tạo được báo cáo Shopee. Xem lịch sử chạy.",false);
            });
            throw new IllegalStateException(reason);
        }
        return true;
    }

    void save(String id, Report report, List<Path> files, long now) {
        int fresh = 0;
        for (Order order : report.orders()) {
            Order previous = db.query("SELECT * FROM affiliate_orders WHERE order_id=?",
                (rs,i) -> new Order(rs.getString("order_id"),rs.getString("status"),rs.getString("ordered_at"),
                    rs.getBigDecimal("commission_vnd")),order.id()).stream().findFirst().orElse(null);
            if (previous == null) fresh++;
            Order item = order.merge(previous);
            db.update("""
                INSERT INTO affiliate_orders VALUES (?,?,?,?,?,?)
                ON CONFLICT(order_id) DO UPDATE SET status=excluded.status, ordered_at=excluded.ordered_at,
                commission_vnd=excluded.commission_vnd, last_seen_at=excluded.last_seen_at
                """,item.id(),item.status(),item.orderedAt(),item.commission(),now,now);
            if (!item.equals(previous)) db.update("INSERT INTO order_history VALUES (?,?,?,?,?,?)",
                item.id(),id,now,item.status(),item.orderedAt(),item.commission());
        }
        db.update("UPDATE runs SET status='succeeded',finished_at=?,source=?,order_count=?,new_order_count=? WHERE id=?",
            System.currentTimeMillis(),report.source(),report.orders().size(),fresh,id);
        notifications.enqueue(id,"text",summary(report,fresh,now),true);
        for (Path file : files) notifications.enqueue(id,"document",file.getFileName().toString(),true);
    }
    String summary(Report report, int fresh, long now) {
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
