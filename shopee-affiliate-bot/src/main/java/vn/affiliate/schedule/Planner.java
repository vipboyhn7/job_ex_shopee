package vn.affiliate.schedule;

import vn.affiliate.config.Settings;
import vn.affiliate.notification.Notifications;
import vn.affiliate.report.ReportPeriod;
import vn.affiliate.report.Reports;

import lombok.RequiredArgsConstructor;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import jakarta.annotation.PreDestroy;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.stereotype.Service;

@Service
@ConditionalOnWebApplication
@RequiredArgsConstructor
public class Planner implements ApplicationRunner {
    private static final org.slf4j.Logger log = LoggerFactory.getLogger(Planner.class);
    private final ScheduleStore schedules;
    private final Settings c;
    private final Reports reports;
    private final Notifications notifications;
    private final ThreadPoolTaskScheduler timer = new ThreadPoolTaskScheduler();
    private final AtomicReference<String> activeRun = new AtomicReference<>();
    private final Map<Schedule,ScheduledFuture<?>> jobs = new HashMap<>();
    private boolean closed;

    public void run(ApplicationArguments args) {
        schedules.initialize(() -> new Schedule("default", c.get("DEFAULT_CRON", "0 8,12,20 * * *"), c.zone().getId(),
            c.number("DEFAULT_JITTER_SECONDS", 30, 0, 3600), true));
        timer.setPoolSize(4);
        timer.setRemoveOnCancelPolicy(true);
        timer.setAwaitTerminationSeconds(30);
        timer.initialize();
        Duration interval = Duration.ofSeconds(c.number("SCHEDULE_POLL_SECONDS",15,1,3600));
        refresh();
        timer.scheduleWithFixedDelay(this::refresh,interval);
        timer.scheduleWithFixedDelay(() -> notifications.deliver(false),interval);
    }
    public synchronized void refresh() {
        if (closed) return;
        var active = schedules.all().stream().filter(Schedule::enabled).toList();
        jobs.entrySet().removeIf(e -> {
            if (active.contains(e.getKey()) && !e.getValue().isDone()) return false;
            e.getValue().cancel(false);
            return true;
        });
        for (var schedule : active) jobs.computeIfAbsent(schedule,this::plan);
    }
    private ScheduledFuture<?> plan(Schedule schedule) {
        Instant tick = schedule.after(Instant.now());
        long delay = ThreadLocalRandom.current().nextLong(schedule.jitter()*1000L+1);
        return timer.schedule(() -> {
            synchronized (this) {
                if (closed || !jobs.containsKey(schedule) || !schedules.all().contains(schedule)) return;
                jobs.put(schedule,plan(schedule));
            }
            if (reports.ready()) start(schedule.name(),tick.toEpochMilli(),schedule.periodAt(tick,c.zone()));
            else log.warn("Bỏ qua lịch báo cáo lịch={}. Chưa có phiên Shopee sẵn sàng.", schedule.name());
        },tick.plusMillis(delay));
    }
    public boolean busy() { return activeRun.get() != null; }
    public boolean active(String id) { return id.equals(activeRun.get()); }
    public String startManual(ReportPeriod period) {
        return start(null, null, period);
    }
    private String start(String name, Long tick, ReportPeriod period) {
        String id = UUID.randomUUID().toString();
        if (!reports.ready() || !activeRun.compareAndSet(null, id)) return null;
        try {
            timer.execute(() -> {
                try { reports.run(id, name, tick, period); }
                catch (Exception ex) { log.warn("Không hoàn tất lượt báo cáo runId={} lỗi={}", id, ex.getClass().getSimpleName()); }
                finally { activeRun.compareAndSet(id, null); }
            });
            return id;
        } catch (RejectedExecutionException e) {
            activeRun.compareAndSet(id, null);
            return null;
        }
    }
    @PreDestroy
    public synchronized void stop() {
        closed=true;
        jobs.values().forEach(job -> job.cancel(false));
        timer.shutdown();
    }
}
