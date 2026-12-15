package vn.affiliate.report;

public interface ReportSource {
    boolean ready();

    Report fetch(ReportPeriod period) throws Exception;
}
