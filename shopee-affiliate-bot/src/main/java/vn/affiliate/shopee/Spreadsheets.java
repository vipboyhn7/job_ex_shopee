package vn.affiliate.shopee;

import vn.affiliate.config.Settings;
import vn.affiliate.report.Report;

import com.google.gson.*;
import java.io.*;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.apache.commons.csv.*;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

public final class Spreadsheets {
    private static final List<String> SHOPEE_DASHBOARD_HEADERS = List.of(
        "Chi tiết đơn hàng", "Thông tin cửa hàng", "Thông tin sản phẩm", "Thông tin ưu đãi",
        "Giá trị đơn hàng", "Hoa hồng sản phẩm", "Hoa hồng đơn hàng");
    private static final List<String> SUMMARY_HEADERS = List.of("Kỳ báo cáo", "Tổng số đơn", "Trạng thái");
    private static final String NO_ORDERS = "Shopee không trả đơn trong kỳ này";
    private static final List<String> HEADERS = List.of("Mã đơn hàng","Trạng thái","Thời gian đặt hàng","Hoa hồng (VND)");

    private static final class Table implements Closeable {
        final StringWriter output = new StringWriter();
        final CSVPrinter csv;
        final OrderParser parser;
        List<String> columns;
        Table(Settings c) throws IOException {
            parser = new OrderParser(c,false);
            csv = csvPrinter(output);
        }
        void row(List<JsonElement> cells, List<String> original) throws IOException {
            if (columns == null) {
                var headers = cells.stream().map(cell -> OrderParser.key(Objects.toString(OrderParser.text(cell),""))).toList();
                if (parser.header(headers)) {
                    columns = headers;
                    printCsvRow(csv, original);
                }
                return;
            }
            printCsvRow(csv, original);
            if (cells.stream().allMatch(cell -> OrderParser.text(cell) == null)) return;
            var row = new JsonObject();
            for (int i = 0; i < columns.size(); i++) row.add(columns.get(i), i < cells.size() ? cells.get(i) : JsonNull.INSTANCE);
            parser.add(row);
        }

        Report report(String source, String range) {
            return new Report(source, parser.result(), range, output.toString());
        }

        @Override
        public void close() throws IOException { csv.close(); }
    }
    static Report read(Settings c, Path file, String type, String range) throws IOException {
        if (Files.size(file) > 50_000_000) throw new IOException("Tệp vượt 50 MB.");
        if (type.equals("csv")) {
            var bytes = Files.readAllBytes(file);
            boolean utf16 = bytes.length >= 2 && (bytes[0] == -1 && bytes[1] == -2 || bytes[0] == -2 && bytes[1] == -1);
            var charset = utf16 ? StandardCharsets.UTF_16 : StandardCharsets.UTF_8;
            String text = charset.newDecoder().decode(ByteBuffer.wrap(bytes)).toString().replaceFirst("^\uFEFF","");
            for (char delimiter : new char[]{',',';','\t'}) {
                var format = CSVFormat.DEFAULT.builder().setDelimiter(delimiter).get();
                try (var table = new Table(c); var source = CSVParser.parse(text,format)) {
                    try {
                        for (var record : source) {
                            var values = record.toList();
                            table.row(values.stream().<JsonElement>map(JsonPrimitive::new).toList(), values);
                        }
                    } catch (UncheckedIOException e) {
                        if (table.columns == null) continue;
                        throw e;
                    }
                    if (table.columns != null) return table.report(type,range);
                }
            }
        } else if (type.equals("xlsx")) {
            try (var in = Files.newInputStream(file); var book = new XSSFWorkbook(in)) {
                var formatter = new DataFormatter();
                formatter.setUseCachedValuesForFormulaCells(true);
                for (var sheet : book) {
                    try (var table = new Table(c)) {
                        for (var row : sheet) {
                            var cells = new ArrayList<JsonElement>();
                            var original = new ArrayList<String>();
                            int width = Math.max(row.getLastCellNum(), table.columns == null ? 0 : table.columns.size());
                            for (int i = 0; i < width; i++) {
                                Cell cell = row.getCell(i);
                                String displayed = formatter.formatCellValue(cell);
                                if (cell == null) cells.add(JsonNull.INSTANCE);
                                else if (cell.getCellType() == CellType.NUMERIC) {
                                    if (DateUtil.isCellDateFormatted(cell)) cells.add(new JsonPrimitive(cell.getLocalDateTimeCellValue().toString()));
                                    else {
                                        var n = BigDecimal.valueOf(cell.getNumericCellValue()).stripTrailingZeros();
                                        if (table.columns != null && i < table.columns.size() && table.parser.isOrderId(table.columns.get(i)) && n.abs().compareTo(BigDecimal.valueOf(9007199254740991L)) > 0)
                                            throw new IllegalArgumentException("Số quá dài trong Excel. Hãy xuất mã đơn dạng văn bản.");
                                        cells.add(new JsonPrimitive(new BigDecimal(n.toPlainString())));
                                        if ("General".equals(cell.getCellStyle().getDataFormatString()))
                                            displayed = n.toPlainString();
                                    }
                                } else cells.add(new JsonPrimitive(displayed));
                                original.add(displayed);
                            }
                            table.row(cells, original);
                        }
                        if (table.columns != null) return table.report(type,range);
                    }
                }
            }
        }
        throw new IOException("Không nhận diện được cột mã đơn và hoa hồng trong tệp CSV/XLSX.");
    }

    // Keep numeric values intact and neutralize strings Excel could interpret as formulas.
    private static String safe(String text) {
        if (text.matches("(?s)^[\\s\\uFEFF]*[=+@-].*|^[\\t\\r\\n].*")
                && !text.matches("[+-]\\d+(?:\\.\\d+)?(?:[Ee][+-]?\\d+)?")) {
            return "'" + text;
        }
        return text;
    }

    static CSVPrinter csvPrinter(Writer output) throws IOException {
        output.write('\uFEFF');
        return new CSVPrinter(output, CSVFormat.DEFAULT);
    }

    static void printCsvRow(CSVPrinter csv, Collection<String> cells) throws IOException {
        csv.printRecord(cells.stream().map(Spreadsheets::safe).toList());
    }

    public static void write(Path path, Report report) throws IOException {
        if (path.toString().endsWith(".csv")) {
            if (report.csv() == null)
                throw new IllegalStateException("Worker Mac chưa trả CSV đầy đủ. Cập nhật bằng ./install-mac-worker.sh.");
            if (report.orders().isEmpty() && (report.csv().equals("\uFEFF") || report.csv().isBlank())) {
                try (var writer = Files.newBufferedWriter(path); var csv = csvPrinter(writer)) {
                    printCsvRow(csv, SHOPEE_DASHBOARD_HEADERS);
                }
            } else {
                Files.writeString(path, report.csv());
            }
        } else {
            try (var book = new XSSFWorkbook(); var out = Files.newOutputStream(path)) {
                if (report.orders().isEmpty()) writeEmptySummary(book, report.range());
                var sheet = book.createSheet("Chuyển đổi");
                sheet.createFreezePane(0,1);
                var row = sheet.createRow(0);
                for (int i=0; i<HEADERS.size(); i++) {
                    row.createCell(i).setCellValue(HEADERS.get(i));
                    sheet.setColumnWidth(i, 27*256);
                }
                int index = 0;
                for (var o : report.orders()) {
                    row = sheet.createRow(++index);
                    row.createCell(0).setCellValue(o.id());
                    row.createCell(1).setCellValue(o.status());
                    row.createCell(2).setCellValue(o.orderedAt());
                    if (o.commission() != null) row.createCell(3).setCellValue(o.commission().doubleValue());
                }
                book.write(out);
            }
        }
    }

    private static void writeEmptySummary(XSSFWorkbook book, String range) {
        var summary = book.createSheet("Tóm tắt");
        var headers = summary.createRow(0);
        for (int column = 0; column < SUMMARY_HEADERS.size(); column++) {
            headers.createCell(column).setCellValue(SUMMARY_HEADERS.get(column));
            summary.setColumnWidth(column, 36 * 256);
        }
        var row = summary.createRow(1);
        row.createCell(0).setCellValue(range);
        row.createCell(1).setCellValue(0);
        row.createCell(2).setCellValue(NO_ORDERS);
    }
}
