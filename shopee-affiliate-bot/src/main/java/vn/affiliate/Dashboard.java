package vn.affiliate;

import java.nio.file.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
@ConditionalOnWebApplication
class Dashboard {
    private static final int HISTORY_PAGE_SIZE = 10;
    private final JdbcTemplate db;
    private final Planner planner;
    private final Reports reports;
    private final NotificationSettings notificationSettings;
    private final Settings c;

    Dashboard(JdbcTemplate db, Planner planner, Reports reports, NotificationSettings notificationSettings, Settings c) {
        this.db=db;
        this.planner=planner;
        this.reports=reports;
        this.notificationSettings=notificationSettings;
        this.c=c;
    }
    @Bean
    InMemoryUserDetailsManager users() {
        var password = c.required("ADMIN_PASSWORD");
        if (password.length()<12) throw new IllegalArgumentException("ADMIN_PASSWORD cần ít nhất 12 ký tự.");
        return new InMemoryUserDetailsManager(User.withUsername(c.get("ADMIN_USER","admin"))
            .password("{bcrypt}"+new BCryptPasswordEncoder().encode(password)).roles("ADMIN").build());
    }
    @Bean
    SecurityFilterChain security(HttpSecurity http) throws Exception {
        return http.authorizeHttpRequests(auth -> auth.requestMatchers("/app.css","/webjars/**","/login").permitAll()
                .anyRequest().hasRole("ADMIN"))
            .formLogin(form -> form.loginPage("/login").defaultSuccessUrl("/",true))
            .logout(out -> out.logoutSuccessUrl("/login?logout")).build();
    }
    @GetMapping("/login")
    String login() { return "login"; }

    @GetMapping("/")
    String dashboard(Model model) {
        var schedules = planner.all();
        model.addAttribute("schedules",schedules);
        model.addAttribute("active",schedules.stream().filter(Schedule::enabled).count());
        model.addAttribute("ready",reports.ready());
        model.addAttribute("busy",planner.busy());
        model.addAttribute("zone",c.zone().getId());
        model.addAttribute("defaultScheduleZone",Schedule.DEFAULT_ZONE);
        model.addAttribute("format",c.format().equals("both") ? "CSV + Excel" : c.format().toUpperCase(Locale.ROOT));
        model.addAttribute("latestReportDay",LocalDate.now(c.zone()).minusDays(1));
        model.addAttribute("pending",db.queryForObject("SELECT count(*) FROM deliveries WHERE sent_at IS NULL",Long.class));
        loadHistory(model,null,null);
        return "dashboard";
    }

    @GetMapping("/history")
    String history(@RequestParam Long before, @RequestParam String beforeId, Model model) {
        if (beforeId.isBlank()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        loadHistory(model,before,beforeId);
        return "history :: page";
    }

    private void loadHistory(Model model, Long before, String beforeId) {
        String sql = """
            SELECT r.*, (SELECT string_agg(DISTINCT content,',' ORDER BY content) FROM deliveries
              WHERE run_id=r.id AND kind='document') AS files FROM runs r
            """ + (before==null ? "" : "WHERE (started_at,id) < (?,?)\n")
            + "ORDER BY started_at DESC,id DESC LIMIT ?";
        var rows = before==null ? db.queryForList(sql,HISTORY_PAGE_SIZE+1)
            : db.queryForList(sql,before,beforeId,HISTORY_PAGE_SIZE+1);
        var runs = rows.subList(0,Math.min(rows.size(),HISTORY_PAGE_SIZE));
        if (rows.size() > HISTORY_PAGE_SIZE) {
            var cursor = runs.getLast();
            model.addAttribute("nextBefore",cursor.get("started_at"));
            model.addAttribute("nextBeforeId",cursor.get("id"));
        }
        var states = Map.of("running","Đang chạy","succeeded","Thành công","failed","Thất bại","cancelled","Đã hủy","abandoned","Gián đoạn");
        for (var row : runs) {
            row.put("time",Instant.ofEpochMilli((long)row.get("started_at")).atZone(c.zone()).format(DateTimeFormatter.ofPattern("HH:mm · dd/MM/yyyy")));
            row.put("label",states.get(row.get("status")));
            row.put("links",row.get("files") == null ? List.of() : Arrays.asList(row.get("files").toString().split(",")));
        }
        model.addAttribute("runs",runs);
    }
    @GetMapping("/notifications")
    String notifications(Model model) {
        model.addAttribute("channels",notificationSettings.views());
        return "notifications";
    }

    @PostMapping("/notifications/{channel}")
    String saveNotification(@PathVariable NotificationSettings.Channel channel,
                            @RequestParam(defaultValue="false") boolean enabled,
                            @RequestParam(defaultValue="") String recipient,
                            @RequestParam(defaultValue="") String pageId,
                            @RequestParam(defaultValue="") String token, RedirectAttributes flash) {
        try {
            notificationSettings.save(channel,enabled,recipient,pageId,token);
            flash.addFlashAttribute("message","Đã lưu cấu hình " + channel.label + ".");
        } catch (IllegalArgumentException | IllegalStateException e) {
            flash.addFlashAttribute("error",e.getMessage());
        }
        return "redirect:/notifications";
    }
    @PostMapping("/save")
    String save(@RequestParam String name, @RequestParam String cron, @RequestParam int jitter,
                @RequestParam(defaultValue=Schedule.DEFAULT_ZONE) String zone,
                @RequestParam(defaultValue="0") int lookbackDays,
                @RequestParam(defaultValue="false") boolean editing, RedirectAttributes flash) {
        try {
            var s = new Schedule(name.strip(),cron.strip(),zone.isBlank() ? Schedule.DEFAULT_ZONE : zone.strip(),
                jitter,true,lookbackDays);
            int changed = editing
                ? db.update("UPDATE schedules SET cron=?,time_zone=?,jitter_seconds=?,lookback_days=? WHERE name=?",
                    s.cron(),s.zone(),s.jitter(),s.lookbackDays(),s.name())
                : db.update("INSERT INTO schedules(name,cron,time_zone,jitter_seconds,enabled,lookback_days) VALUES (?,?,?,?,1,?) ON CONFLICT DO NOTHING",
                    s.name(),s.cron(),s.zone(),s.jitter(),s.lookbackDays());
            if (changed==0) flash.addFlashAttribute("error",editing ? "Lịch đã bị xóa." : "Tên lịch đã tồn tại.");
            else {
                planner.refresh();
                flash.addFlashAttribute("message","Đã lưu lịch "+s.name()+".");
            }
        } catch (IllegalArgumentException | DateTimeException e) {
            flash.addFlashAttribute("error","Kiểm tra tên lịch, thời gian, múi giờ, độ trễ và số ngày của kỳ báo cáo.");
        }
        return "redirect:/";
    }
    @PostMapping("/change")
    String change(@RequestParam String name, @RequestParam String action, RedirectAttributes flash) {
        switch (action) {
            case "pause","resume" -> db.update("UPDATE schedules SET enabled=? WHERE name=?",action.equals("resume")?1:0,name);
            case "delete" -> db.update("DELETE FROM schedules WHERE name=?",name);
            default -> { return "redirect:/"; }
        }
        planner.refresh();
        flash.addFlashAttribute("message",action.equals("delete") ? "Đã xóa lịch." : "Đã cập nhật lịch.");
        return "redirect:/";
    }
    @PostMapping("/run")
    String run(@RequestParam(defaultValue="") String fromDate, @RequestParam(defaultValue="") String toDate,
               RedirectAttributes flash) {
        flash.addFlashAttribute("fromDate",fromDate);
        flash.addFlashAttribute("toDate",toDate);
        try {
            var period = ReportPeriod.parse(fromDate,toDate,LocalDate.now(c.zone()).minusDays(1));
            if (planner.start(null,null,period)) flash.addFlashAttribute("message",period==null
                ? "Đã yêu cầu chạy báo cáo." : "Đã yêu cầu chạy báo cáo kỳ " + period.label() + ".");
            else flash.addFlashAttribute("error",reports.ready() ? "Bot đang bận." : "Cần đăng nhập Shopee trước.");
        } catch (IllegalArgumentException e) {
            flash.addFlashAttribute("error",e.getMessage());
        }
        return "redirect:/";
    }
    @GetMapping("/reports/{file}")
    ResponseEntity<FileSystemResource> download(@PathVariable String file) {
        var path = c.reports().resolve(file);
        if (!file.matches("[a-zA-Z0-9._-]+\\.(csv|xlsx)") || !Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS))
            return ResponseEntity.notFound().build();
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION,"attachment; filename=\""+file+"\"")
            .body(new FileSystemResource(path));
    }
}
