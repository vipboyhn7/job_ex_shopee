package vn.affiliate;

import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import jakarta.annotation.PreDestroy;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@ConditionalOnWebApplication
class Planner implements ApplicationRunner {
    private static final org.slf4j.Logger log = LoggerFactory.getLogger(Planner.class);
    private final JdbcTemplate db;
    private final Settings c;
    private final Reports reports;
    private final Notifications notifications;
    private final TransactionTemplate tx;
    private final ThreadPoolTaskScheduler timer = new ThreadPoolTaskScheduler();
    private final AtomicBoolean busy = new AtomicBoolean();
    private final Map<Schedule,ScheduledFuture<?>> jobs = new HashMap<>();
    private boolean closed;

    Planner(JdbcTemplate db, Settings c, Reports reports, Notifications notifications, TransactionTemplate tx) {
        this.db=db;
        this.c=c;
        this.reports=reports;
        this.notifications=notifications;
        this.tx=tx;
    }
    public void run(ApplicationArguments args) {
        tx.executeWithoutResult(s -> {
            if (db.update("INSERT INTO bot_meta VALUES ('initialized') ON CONFLICT DO NOTHING") == 1) {
                Schedule seed = new Schedule("default",c.get("DEFAULT_CRON","0 8,12,20 * * *"),c.zone().getId(),
                    c.number("DEFAULT_JITTER_SECONDS",30,0,3600),true);
                db.update("INSERT INTO schedules(name,cron,time_zone,jitter_seconds,enabled) VALUES (?,?,?,?,1) ON CONFLICT DO NOTHING",
                    seed.name(),seed.cron(),seed.zone(),seed.jitter());
            }
        });
        timer.setPoolSize(4);
        timer.setRemoveOnCancelPolicy(true);
        timer.setAwaitTerminationSeconds(30);
        timer.initialize();
        Duration interval = Duration.ofSeconds(c.number("SCHEDULE_POLL_SECONDS",15,1,3600));
        refresh();
        timer.scheduleWithFixedDelay(this::refresh,interval);
        timer.scheduleWithFixedDelay(() -> notifications.deliver(false),interval);
    }
    List<Schedule> all() {
        return db.query("SELECT * FROM schedules ORDER BY name",(rs,i) ->
            new Schedule(rs.getString("name"),rs.getString("cron"),rs.getString("time_zone"),
                rs.getInt("jitter_seconds"),rs.getInt("enabled")==1,rs.getInt("lookback_days")));
    }
    synchronized void refresh() {
        if (closed) return;
        var active = all().stream().filter(Schedule::enabled).toList();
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
                if (closed || !jobs.containsKey(schedule) || !all().contains(schedule)) return;
                jobs.put(schedule,plan(schedule));
            }
            if (reports.ready()) start(schedule.name(),tick.toEpochMilli(),schedule.periodAt(tick,c.zone()));
        },tick.plusMillis(delay));
    }
    boolean busy() { return busy.get(); }
    boolean start(String name, Long tick) {
        return start(name,tick,null);
    }
    boolean start(String name, Long tick, ReportPeriod period) {
        if (!reports.ready() || !busy.compareAndSet(false,true)) return false;
        timer.execute(() -> {
            try { reports.run(name,tick,period); }
            catch (Exception ex) { log.warn("Lỗi khi chạy báo cáo ({})",ex.getClass().getSimpleName()); }
            finally { busy.set(false); }
        });
        return true;
    }
    @PreDestroy
    synchronized void stop() {
        closed=true;
        jobs.values().forEach(job -> job.cancel(false));
        timer.shutdown();
    }
}
