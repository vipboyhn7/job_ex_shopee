package vn.affiliate.shopee;

import vn.affiliate.config.Settings;
import vn.affiliate.report.Order;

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
    private static final List<String> HEADERS = List.of("Mã đơn hàng","Trạng thái","Thời gian đặt hàng","Hoa hồng (VND)");

    private static final class Table {
        final OrderParser parser;
        List<String> columns;
        Table(Settings c) { parser = new OrderParser(c,false); }
        void row(List<JsonElement> cells) {
            if (columns == null) {
                var headers = cells.stream().map(cell -> OrderParser.key(Objects.toString(OrderParser.text(cell),""))).toList();
                if (parser.header(headers)) columns = headers;
                return;
            }
            if (cells.stream().allMatch(cell -> OrderParser.text(cell) == null)) return;
            var row = new JsonObject();
            for (int i = 0; i < columns.size(); i++) row.add(columns.get(i), i < cells.size() ? cells.get(i) : JsonNull.INSTANCE);
            parser.add(row);
        }
    }
    public static List<Order> read(Settings c, Path file, String type) throws IOException {
        if (Files.size(file) > 50_000_000) throw new IOException("Tệp vượt 50 MB.");
        if (type.equals("csv")) {
            var bytes = Files.readAllBytes(file);
            boolean utf16 = bytes.length >= 2 && (bytes[0] == -1 && bytes[1] == -2 || bytes[0] == -2 && bytes[1] == -1);
            var charset = utf16 ? StandardCharsets.UTF_16 : StandardCharsets.UTF_8;
            String text = charset.newDecoder().decode(ByteBuffer.wrap(bytes)).toString().replaceFirst("^\uFEFF","");
            for (char delimiter : new char[]{',',';','\t'}) {
                var table = new Table(c);
                var format = CSVFormat.DEFAULT.builder().setDelimiter(delimiter).get();
                try (var csv = CSVParser.parse(text,format)) {
                    for (var record : csv) table.row(record.stream().<JsonElement>map(JsonPrimitive::new).toList());
                } catch (UncheckedIOException e) {
                    if (table.columns == null) continue;
                    throw e;
                }
                if (table.columns != null) return table.parser.result();
            }
        } else if (type.equals("xlsx")) {
            try (var in = Files.newInputStream(file); var book = new XSSFWorkbook(in)) {
                var formatter = new DataFormatter();
                for (var sheet : book) {
                    var table = new Table(c);
                    for (var row : sheet) {
                        var cells = new ArrayList<JsonElement>();
                        for (int i=0; i<row.getLastCellNum(); i++) {
                            Cell cell = row.getCell(i);
                            if (cell == null) cells.add(JsonNull.INSTANCE);
                            else if (cell.getCellType() == CellType.NUMERIC) {
                                if (DateUtil.isCellDateFormatted(cell)) cells.add(new JsonPrimitive(cell.getLocalDateTimeCellValue().toString()));
                                else {
                                    var n = BigDecimal.valueOf(cell.getNumericCellValue()).stripTrailingZeros();
                                    if (table.columns != null && i < table.columns.size() && table.parser.isOrderId(table.columns.get(i)) && n.abs().compareTo(BigDecimal.valueOf(9007199254740991L)) > 0)
                                        throw new IllegalArgumentException("Số quá dài trong Excel. Hãy xuất mã đơn dạng văn bản.");
                                    cells.add(new JsonPrimitive(new BigDecimal(n.toPlainString())));
                                }
                            } else cells.add(new JsonPrimitive(formatter.formatCellValue(cell)));
                        }
                        table.row(cells);
                    }
                    if (table.columns != null) return table.parser.result();
                }
            }
        }
        throw new IOException("Không nhận diện được cột mã đơn và hoa hồng trong tệp CSV/XLSX.");
    }

    private static String safe(String text) {
        if (text == null) return "";
        return text.matches("(?s)^[\\s\uFEFF]*[=+@-].*|^[\\t\\r\\n].*") ? "'" + text : text;
    }
    public static void write(Path path, List<Order> orders) throws IOException {
        if (path.toString().endsWith(".csv")) {
            try (var writer = Files.newBufferedWriter(path)) {
                writer.write('\uFEFF');
                try (var csv = new CSVPrinter(writer,CSVFormat.DEFAULT)) {
                    csv.printRecord(HEADERS);
                    for (var o : orders) csv.printRecord(safe(o.id()),safe(o.status()),safe(o.orderedAt()),
                        o.commission() == null ? "" : o.commission().toPlainString());
                }
            }
        } else {
            try (var book = new XSSFWorkbook(); var out = Files.newOutputStream(path)) {
                var sheet = book.createSheet("Chuyển đổi");
                sheet.createFreezePane(0,1);
                var row = sheet.createRow(0);
                for (int i=0; i<HEADERS.size(); i++) {
                    row.createCell(i).setCellValue(HEADERS.get(i));
                    sheet.setColumnWidth(i, 27*256);
                }
                int index = 0;
                for (var o : orders) {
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
}
