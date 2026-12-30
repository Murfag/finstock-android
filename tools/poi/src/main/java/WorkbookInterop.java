import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.ss.usermodel.*;
import org.dhatim.fastexcel.reader.ReadableWorkbook;

// JVM format comparison. Optional synthetic file under build/legacy for the emulator.
public final class WorkbookInterop {
    private static final String SHEET = "Поступления";
    private static final String CODE = "00000000000123456789";
    private static final String NOTE = "=1+2";
    private static final BigDecimal AMOUNT = new BigDecimal("125.50");

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("Workbook changed a value, type or sheet");
    }

    private static byte[] fromPoi(Workbook source) throws Exception {
        var bytes = new ByteArrayOutputStream();
        try (source) {
            var row = source.createSheet(SHEET).createRow(0);
            row.createCell(0).setCellValue(CODE);
            row.createCell(1).setCellValue(AMOUNT.doubleValue());
            row.createCell(2).setCellValue(NOTE);
            source.write(bytes);
        }
        return bytes.toByteArray();
    }

    private static byte[] fromFast() throws Exception {
        var bytes = new ByteArrayOutputStream();
        try (var source = new org.dhatim.fastexcel.Workbook(bytes, "FinStock", "1.0")) {
            var sheet = source.newWorksheet(SHEET);
            sheet.value(0, 0, CODE);
            sheet.value(0, 1, AMOUNT);
            sheet.value(0, 2, NOTE);
        }
        return bytes.toByteArray();
    }

    private static void readPoi(byte[] bytes, boolean legacy) throws Exception {
        try (var book = WorkbookFactory.create(new ByteArrayInputStream(bytes))) {
            check((book instanceof HSSFWorkbook) == legacy);
            var row = book.getSheet(SHEET).getRow(0);
            check(CODE.equals(row.getCell(0).getStringCellValue()));
            check(row.getCell(1).getCellType() == CellType.NUMERIC);
            check(AMOUNT.compareTo(BigDecimal.valueOf(row.getCell(1).getNumericCellValue())) == 0);
            check(row.getCell(2).getCellType() == CellType.STRING);
            check(NOTE.equals(row.getCell(2).getStringCellValue()));
        }
    }

    public static void main(String[] args) throws Exception {
        byte[] legacy = fromPoi(new HSSFWorkbook());
        readPoi(legacy, true);
        if (args.length == 1 && "fixture".equals(args[0]))
            java.nio.file.Files.write(java.nio.file.Path.of("build/legacy/sample.xls"), legacy);
        System.out.println("PASS: POI XLS -> POI");
        readPoi(fromFast(), false);
        System.out.println("PASS: FastExcel XLSX -> POI");
        try (var input = new ReadableWorkbook(new ByteArrayInputStream(fromPoi(new XSSFWorkbook())))) {
            var sheet = input.getFirstSheet();
            check(SHEET.equals(sheet.getName()));
            var row = sheet.read().get(0);
            check(CODE.equals(row.getCellText(0)));
            check(AMOUNT.compareTo(row.getCellAsNumber(1).orElseThrow()) == 0);
            check(NOTE.equals(row.getCellText(2)));
        }
        System.out.println("PASS: POI XLSX -> FastExcel");
    }
}
