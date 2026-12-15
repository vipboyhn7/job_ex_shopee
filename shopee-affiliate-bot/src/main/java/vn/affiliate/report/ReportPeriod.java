package vn.affiliate.report;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;

public record ReportPeriod(LocalDate from, LocalDate to) {
    public static ReportPeriod parse(String from, String to, LocalDate latest) {
        if (from.isBlank() && to.isBlank()) return null;
        if (from.isBlank() || to.isBlank()) throw new IllegalArgumentException("Chọn cả Từ ngày và Đến ngày.");
        LocalDate start, end;
        try {
            start = LocalDate.parse(from);
            end = LocalDate.parse(to);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("Kiểm tra ngày bắt đầu và ngày kết thúc.");
        }
        if (start.isAfter(end)) throw new IllegalArgumentException("Từ ngày phải trước hoặc bằng Đến ngày.");
        if (end.isAfter(latest)) throw new IllegalArgumentException("Đến ngày chỉ được chọn đến hết hôm qua.");
        if (ChronoUnit.DAYS.between(start,end) >= 90) throw new IllegalArgumentException("Chọn kỳ báo cáo tối đa 90 ngày.");
        return new ReportPeriod(start,end);
    }

    public String label() { return from + " đến " + to; }
}
