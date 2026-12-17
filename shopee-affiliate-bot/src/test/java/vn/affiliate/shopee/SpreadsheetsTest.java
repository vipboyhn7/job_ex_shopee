package vn.affiliate.shopee;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.apache.commons.csv.CSVFormat;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import vn.affiliate.config.Settings;
import vn.affiliate.report.Order;
import vn.affiliate.report.Report;

import static org.junit.jupiter.api.Assertions.*;

class SpreadsheetsTest {
    @TempDir Path dir;
    private final Settings settings = new Settings(Map.of());

    @Test void preservesHeadersAndProductLinesInCsvWhileAggregatingOrders() throws Exception {
        var source = dir.resolve("original.csv");
        Files.writeString(source, """
            Thông tin báo cáo
            Mã đơn;Trạng thái;Hoa hồng sản phẩm (₫);Sản phẩm;SKU;Ghi chú
            0012345678912345678912345;=TEST;1.200,50;"Áo; xanh";00001;
            0012345678912345678912345;=TEST;300;Quần;00002;-100
            """);
        var report = Spreadsheets.read(settings, source, "csv", "today");
        assertEquals(List.of(new Order("0012345678912345678912345", "=TEST", null, new BigDecimal("1500.50"))),
            report.orders());

        var attachment = dir.resolve("attachment.csv");
        Spreadsheets.write(attachment, report);
        assertEquals(List.of(
            List.of("Mã đơn", "Trạng thái", "Hoa hồng sản phẩm (₫)", "Sản phẩm", "SKU", "Ghi chú"),
            List.of("0012345678912345678912345", "'=TEST", "1.200,50", "Áo; xanh", "00001", ""),
            List.of("0012345678912345678912345", "'=TEST", "300", "Quần", "00002", "-100")),
            rows(Files.readString(attachment)));
    }

    @Test void readsAllColumnsFromReportSheetInExcelExport() throws Exception {
        var source = dir.resolve("original.xlsx");
        try (var workbook = new XSSFWorkbook(); var output = Files.newOutputStream(source)) {
            workbook.createSheet("Thông tin").createRow(0).createCell(0).setCellValue("Báo cáo");
            var sheet = workbook.createSheet("Đơn hàng");
            var header = sheet.createRow(0);
            header.createCell(0).setCellValue("Mã đơn");
            header.createCell(1).setCellValue("Hoa hồng (VND)");
            header.createCell(2).setCellValue("SKU");
            header.createCell(3).setCellValue("Ghi chú");
            var row = sheet.createRow(1);
            row.createCell(0).setCellValue("00123");
            row.createCell(1).setCellValue(31.75);
            var skuStyle = workbook.createCellStyle();
            skuStyle.setDataFormat(workbook.createDataFormat().getFormat("00000"));
            row.createCell(2).setCellValue(7);
            row.getCell(2).setCellStyle(skuStyle);
            workbook.write(output);
        }

        var report = Spreadsheets.read(settings, source, "xlsx", "today");
        assertEquals(List.of(
            List.of("Mã đơn", "Hoa hồng (VND)", "SKU", "Ghi chú"),
            List.of("00123", "31.75", "00007", "")), rows(report.csv()));
        var output = dir.resolve("attachment.xlsx");
        Spreadsheets.write(output, report);
        assertEquals(report.orders(), Spreadsheets.read(settings, output, "xlsx", "today").orders());
    }

    @Test void apiCsvKeepsNewFieldsFromLaterPagesAndNestedValues() throws Exception {
        var api = new ApiPages(settings);
        assertTrue(api.add(ApiPages.decode("""
            {"data":{"has_more":true,"list":[{"order_id":123456789123456789123456,"commission":5,
             "items":[{"sku":"00001","commission":5}]}]}}
            """), null));
        assertFalse(api.add(ApiPages.decode("""
            {"data":{"has_more":false,"list":[{"order_id":"b","commission":7,"campaign":"X","items":[]}]}}
            """), null));
        assertEquals(List.of(
            List.of("order_id", "commission", "items", "campaign"),
            List.of("123456789123456789123456", "5", "[{\"sku\":\"00001\",\"commission\":5}]", ""),
            List.of("b", "7", "[]", "X")), rows(api.csv(List.of())));
    }

    @Test void preservesHeadersForEmptyShopeeExportAndRejectsOldWorkerCsv() throws Exception {
        var source = dir.resolve("original.csv");
        Files.writeString(source, "Mã đơn,Hoa hồng (VND),SKU\n");
        var saved = dir.resolve("empty-export.csv");
        Spreadsheets.write(saved, Spreadsheets.read(settings, source, "csv", "today"));
        assertEquals(List.of(List.of("Mã đơn", "Hoa hồng (VND)", "SKU")), rows(Files.readString(saved)));
        var output = dir.resolve("old-worker.csv");
        assertThrows(IllegalStateException.class,
            () -> Spreadsheets.write(output, new Report("csv", List.of(), "today", null)));
        assertFalse(Files.exists(output));
    }

    @Test void writesOrderHeadersAndAnExcelSummaryForAnEmptyApiReport() throws Exception {
        var report = new Report("api", List.of(), "2026-11-10 đến 2026-12-16", "\uFEFF");
        var csv = dir.resolve("empty.csv");
        Spreadsheets.write(csv, report);
        assertEquals(List.of(List.of("Chi tiết đơn hàng", "Thông tin cửa hàng", "Thông tin sản phẩm",
            "Thông tin ưu đãi", "Giá trị đơn hàng", "Hoa hồng sản phẩm", "Hoa hồng đơn hàng")), rows(Files.readString(csv)));

        var xlsx = dir.resolve("empty.xlsx");
        Spreadsheets.write(xlsx, report);
        try (var in = Files.newInputStream(xlsx); var workbook = new XSSFWorkbook(in)) {
            var summary = workbook.getSheetAt(0);
            assertEquals("Tóm tắt", summary.getSheetName());
            assertEquals(report.range(), summary.getRow(1).getCell(0).getStringCellValue());
            assertEquals(0, summary.getRow(1).getCell(1).getNumericCellValue());
        }
    }

    private List<List<String>> rows(String csv) throws Exception {
        try (var parser = CSVFormat.DEFAULT.parse(new java.io.StringReader(csv.substring(1)))) {
            return parser.getRecords().stream().map(record -> record.toList()).toList();
        }
    }
}
