package vn.affiliate.schedule;

import vn.affiliate.report.ReportPeriod;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;

import org.springframework.scheduling.support.CronExpression;

public record Schedule(String name, String cron, String zone, int jitter, boolean enabled, int lookbackDays) {
    public static final String DEFAULT_ZONE = "Asia/Ho_Chi_Minh";

    public Schedule(String name, String cron, String zone, int jitter, boolean enabled) {
        this(name,cron,zone,jitter,enabled,0);
    }

    public Schedule {
        if (name == null || name.isBlank() || name.length() > 80 || jitter < 0 || jitter > 3600)
            throw new IllegalArgumentException("Tên lịch hoặc độ trễ không hợp lệ.");
        if (lookbackDays < 0 || lookbackDays > 90)
            throw new IllegalArgumentException("Số ngày của kỳ báo cáo phải từ 0 đến 90.");
        if (parse(cron).next(ZonedDateTime.now(ZoneId.of(zone))) == null)
            throw new IllegalArgumentException("Lịch không có lần chạy tiếp theo.");
    }

    public static CronExpression parse(String expression) {
        String cron = expression.strip().replaceAll("\\s+", " ");
        return CronExpression.parse(cron.split(" ").length == 5 ? "0 " + cron : cron);
    }

    public Instant after(Instant now) {
        return parse(cron).next(now.atZone(ZoneId.of(zone))).toInstant();
    }

    public ReportPeriod periodAt(Instant tick, ZoneId reportZone) {
        if (lookbackDays==0) return null;
        var end = tick.atZone(reportZone).toLocalDate().minusDays(1);
        return new ReportPeriod(end.minusDays(lookbackDays-1),end);
    }

    public String label() {
        String[] parts = parse(cron).toString().split(" ");
        if (!parts[0].equals("0") || !parts[3].equals("*") || !parts[4].equals("*"))
            return cron;
        String suffix = parts[5].equals("*") ? "" : " · " + parts[5];
        if (parts[2].equals("*") && parts[1].startsWith("*/"))
            return "Mỗi " + parts[1].substring(2) + " phút" + suffix;
        if (parts[2].equals("*") && parts[1].equals("0"))
            return "Mỗi giờ" + suffix;
        if (!parts[2].matches("[0-9,]+") || !parts[1].matches("\\d+"))
            return cron;
        return String.join(" · ",
                Arrays.stream(parts[2].split(","))
                        .map(h -> "%02d:%02d".formatted(Integer.parseInt(h), Integer.parseInt(parts[1]))).toList())
                + suffix;
    }

    public String nextTime() {
        if (!enabled)
            return "Đã tạm dừng";
        return after(Instant.now()).atZone(ZoneId.of(zone)).format(DateTimeFormatter.ofPattern("HH:mm · dd/MM"));
    }
}
