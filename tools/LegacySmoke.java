import java.io.FileInputStream;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;

// Read only the small synthetic file created by WorkbookInterop. No user files.
public final class LegacySmoke {
    public static void main(String[] args) throws Exception {
        try {
            read(args);
        } catch (LinkageError unsupported) {
            if (!"Dalvik".equals(System.getProperty("java.vm.name"))) throw unsupported;
            // Host classpath passed, but this library cannot be adopted unchanged on ART.
            System.out.println("::warning::INCOMPATIBLE POI HSSF on Android: " + unsupported);
            unsupported.printStackTrace(System.out);
        }
    }

    private static void read(String[] args) throws Exception {
        try (FileInputStream input = new FileInputStream(args[0]);
             HSSFWorkbook book = new HSSFWorkbook(input)) {
            var row = book.getSheet("Поступления").getRow(0);
            if (!"00000000000123456789".equals(row.getCell(0).getStringCellValue())
                 || row.getCell(1).getNumericCellValue() != 125.50
                 || !"=1+2".equals(row.getCell(2).getStringCellValue()))
                throw new AssertionError("Unexpected BIFF8 content");
            System.out.println("PASS: synthetic BIFF8 XLS -> POI HSSF");
        }
    }
}
