package vn.affiliate.web;

import vn.affiliate.config.Settings;
import vn.affiliate.notification.NotificationOutbox;
import vn.affiliate.report.ReportPeriod;
import vn.affiliate.report.Reports;
import vn.affiliate.report.RunHistory;
import vn.affiliate.schedule.Planner;
import vn.affiliate.schedule.Schedule;
import vn.affiliate.schedule.ScheduleStore;
import vn.affiliate.shopee.Shopee;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import java.nio.file.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.*;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
@Slf4j
@ConditionalOnWebApplication
@RequiredArgsConstructor
public class Dashboard {
    private static final Map<String, String> RUN_STATES = Map.of(
        "running", "Đang chạy", "succeeded", "Thành công", "failed", "Thất bại", "cancelled", "Đã hủy", "abandoned", "Gián đoạn");
    private static final String EMPTY_REPORT = "Không có đơn trong kỳ báo cáo";
    private static final DateTimeFormatter RUN_TIME = DateTimeFormatter.ofPattern("HH:mm · dd/MM/yyyy");

    record RunView(String time, String scheduleName, String status, String label, Integer orderCount,
                   Integer newOrderCount, String error, List<String> links, String delivery) {}
    record RunProgress(String status, String label, String detail, List<String> files, boolean active) {}

    private final ScheduleStore scheduleStore;
    private final RunHistory runHistory;
    private final NotificationOutbox outbox;
    private final Planner planner;
    private final Reports reports;
    private final Settings c;

    @GetMapping("/login")
    String login() { return "login"; }

    @GetMapping("/")
    String dashboard(@RequestParam(required = false) UUID runId,
                     @RequestParam(defaultValue = "false") boolean download, Model model) {
        var schedules = scheduleStore.all();
        model.addAttribute("schedules",schedules);
        model.addAttribute("active",schedules.stream().filter(Schedule::enabled).count());
        model.addAttribute("ready",reports.ready());
        model.addAttribute("busy",planner.busy());
        model.addAttribute("zone",c.zone().getId());
        model.addAttribute("defaultScheduleZone",Schedule.DEFAULT_ZONE);
        model.addAttribute("format",c.format().equals("both") ? "CSV + Excel" : c.format().toUpperCase(Locale.ROOT));
        model.addAttribute("latestReportDay",LocalDate.now(c.zone()).minusDays(1));
        model.addAttribute("pending",outbox.pendingCount());
        model.addAttribute("manualRunId", runId);
        model.addAttribute("autoDownload", runId != null && download);
        model.addAttribute("downloadSelected", runId == null
            ? !Boolean.FALSE.equals(model.getAttribute("downloadPreference")) : download);
        loadHistory(model, null);
        return "dashboard";
    }

    @GetMapping("/history")
    public String history(@RequestParam(required = false) Long before,
                          @RequestParam(required = false) String beforeId, Model model) {
        if ((before == null) != (beforeId == null) || beforeId != null && beforeId.isBlank())
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        loadHistory(model, before == null ? null : new RunHistory.Cursor(before, beforeId));
        return "history :: page";
    }

    @GetMapping("/runs/{id}")
    @ResponseBody
    ResponseEntity<RunProgress> progress(@PathVariable UUID id) {
        String runId = id.toString();
        boolean active = planner.active(runId);
        var run = runHistory.find(runId).orElse(null);
        RunProgress progress;
        if (run == null) {
            progress = active ? new RunProgress("running", "Đang xuất báo cáo…", "", List.of(), true)
                : new RunProgress("failed", "Lượt chạy chưa bắt đầu.", "Bạn có thể bấm Chạy ngay để thử lại.", List.of(), false);
        } else if (run.status().equals("succeeded")) {
            String label = run.emptyReport() ? EMPTY_REPORT : "Đã xuất báo cáo";
            String detail = run.links().isEmpty() && !run.delivery().hasNotifications()
                ? "Lượt này chưa có tệp báo cáo." : run.delivery().label();
            progress = new RunProgress(run.status(), label, detail, run.links(), active);
        } else if (run.status().equals("running") && !active) {
            progress = new RunProgress("abandoned", "Lượt xuất bị gián đoạn.", "", List.of(), false);
        } else {
            String label = run.status().equals("running") ? "Đang xuất báo cáo…" : RUN_STATES.get(run.status());
            progress = new RunProgress(run.status(), label, run.error(), List.of(), active);
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(progress);
    }

    private void loadHistory(Model model, RunHistory.Cursor before) {
        var page = runHistory.page(before);
        if (page.next() != null) {
            model.addAttribute("nextBefore", page.next().startedAt());
            model.addAttribute("nextBeforeId", page.next().id());
        }
        var zone = c.zone();
        model.addAttribute("runs", page.entries().stream().map(run -> new RunView(
            RUN_TIME.format(Instant.ofEpochMilli(run.cursor().startedAt()).atZone(zone)), run.scheduleName(),
            run.status(), run.emptyReport() ? EMPTY_REPORT : RUN_STATES.get(run.status()),
            run.orderCount(), run.newOrderCount(), run.error(), run.links(),
            run.delivery().hasNotifications() || run.status().equals("succeeded") && !run.links().isEmpty()
                ? run.delivery().label() : null)).toList());
    }

    @PostMapping("/save")
    String save(@RequestParam String name, @RequestParam String cron, @RequestParam int jitter,
                @RequestParam(defaultValue=Schedule.DEFAULT_ZONE) String zone,
                @RequestParam(defaultValue="0") int lookbackDays,
                @RequestParam(defaultValue="false") boolean editing, RedirectAttributes flash) {
        try {
            var s = new Schedule(name.strip(),cron.strip(),zone.isBlank() ? Schedule.DEFAULT_ZONE : zone.strip(),
                jitter,true,lookbackDays);
            boolean saved = editing ? scheduleStore.update(s) : scheduleStore.insert(s);
            if (!saved) flash.addFlashAttribute("error",editing ? "Lịch đã bị xóa." : "Tên lịch đã tồn tại.");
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
            case "pause","resume" -> scheduleStore.setEnabled(name, action.equals("resume"));
            case "delete" -> scheduleStore.delete(name);
            default -> { return "redirect:/"; }
        }
        planner.refresh();
        flash.addFlashAttribute("message",action.equals("delete") ? "Đã xóa lịch." : "Đã cập nhật lịch.");
        return "redirect:/";
    }
    @PostMapping("/run")
    String run(@RequestParam(defaultValue="") String fromDate, @RequestParam(defaultValue="") String toDate,
               @RequestParam(defaultValue="false") boolean download,
               RedirectAttributes flash) {
        flash.addFlashAttribute("fromDate",fromDate);
        flash.addFlashAttribute("toDate",toDate);
        flash.addFlashAttribute("downloadPreference", download);
        try {
            var period = ReportPeriod.parse(fromDate,toDate,LocalDate.now(c.zone()).minusDays(1));
            String runId = planner.startManual(period);
            if (runId != null) {
                flash.addAttribute("runId", runId);
                flash.addAttribute("download", download);
            }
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
        log.info("Trang quản trị yêu cầu tải tệp báo cáo tênTệp={}", file);
        var type = MediaType.parseMediaType(file.endsWith(".csv") ? "text/csv;charset=UTF-8"
            : "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        return ResponseEntity.ok().contentType(type)
            .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(file).build().toString())
            .body(new FileSystemResource(path));
    }
}
