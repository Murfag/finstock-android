import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.dhatim.fastexcel.reader.ReadableWorkbook;

// Independent read-only verification of the synthetic Room export and report.
public final class CompareExports {
    private static void require(boolean valid, String at) {
        if (!valid) throw new AssertionError(at);
    }

    private static void compare(Path path, int size) throws Exception {
        require(Files.size(path) < 16 * 1024 * 1024, "Use only the small synthetic fixtures");
        byte[] source = Files.readAllBytes(path);
        int cells = 0, amounts = 0, blanks = 0;
        try (var poi = WorkbookFactory.create(new ByteArrayInputStream(source));
             var fast = new ReadableWorkbook(new ByteArrayInputStream(source))) {
            var tabs = fast.getSheets().toList();
            require(tabs.size() == size && poi.getNumberOfSheets() == size, "Sheet count");
            for (int i = 0; i < tabs.size(); i++) {
                var tab = tabs.get(i);
                var sheet = poi.getSheetAt(i);
                String at = "Sheet " + (i + 1);
                require(sheet.getSheetName().equals(tab.getName()), at);
                var rows = tab.read();
                require(rows.size() == sheet.getPhysicalNumberOfRows(), at + " row count");
                for (int j = 0; j < rows.size(); j++) {
                    var r = rows.get(j);
                    var row = sheet.getRow(j);
                    String mark = at + " row " + (j + 1);
                    require(row != null && r.getRowNum() == j + 1, mark);
                    require(row.getLastCellNum() == r.getCellCount(), mark + " width");
                    for (int k = 0; k < r.getCellCount(); k++) {
                        var a = row.getCell(k);
                        var b = r.getCell(k);
                        String loc = mark + " column " + (k + 1);
                        switch (a.getCellType()) {
                            case STRING -> {
                                require(b != null && b.getType().name().equals("STRING"), loc + " text type");
                                require(a.getStringCellValue().equals(b.getText()), loc + " text");
                            }
                            case NUMERIC -> {
                                require(b != null && b.getType().name().equals("NUMBER"), loc + " amount type");
                                require(BigDecimal.valueOf(a.getNumericCellValue())
                                    .compareTo(r.getCellAsNumber(k).orElseThrow()) == 0, loc + " amount");
                                amounts++;
                            }
                            case BLANK -> {
                                require(b == null || b.getValue() == null, loc + " missing");
                                blanks++;
                            }
                            default -> throw new AssertionError(loc + " unexpected cell type");
                        }
                        cells++;
                    }
                }
            }
        }
        require(size == 52 ? amounts == 0 : amounts > 0, "Incorrect money type");
        System.out.printf("Verified %d sheets, %d cells, %d blank, %d numeric%n", size, cells, blanks, amounts);
    }

    public static void main(String[] args) throws Exception {
        require(args.length == 1 && !args[0].isBlank(), "Set FINSTOCK_TEST_XLSX to synthetic sample only");
        compare(Path.of(args[0]), 52);
        compare(Path.of(args[0] + ".report.xlsx"), 23);
    }
}
