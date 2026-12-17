package vn.affiliate.report;

import java.util.List;

public record Report(String source, List<Order> orders, String range, String csv) {}
