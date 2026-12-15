package vn.affiliate.report;

import vn.affiliate.shopee.Shopee;

public final class ReportLoginRequired extends IllegalStateException {
    public ReportLoginRequired() {
        super("Shopee yêu cầu đăng nhập hoặc xác minh để mở Báo cáo chuyển đổi. Kiểm tra trong trình duyệt và lưu lại phiên bằng ./login.sh.");
    }
}
