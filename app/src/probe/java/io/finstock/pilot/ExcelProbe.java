package io.finstock.pilot;

import org.dhatim.fastexcel.Workbook;
import org.dhatim.fastexcel.Worksheet;
import org.dhatim.fastexcel.reader.ReadableWorkbook;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;

public final class ExcelProbe {
    public static boolean roundTrip() throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (Workbook book = new Workbook(output, "FinStock", "1.0")) {
            Worksheet sheet = book.newWorksheet("Остатки");
            sheet.value(0, 0, "Рулон");
            sheet.value(0, 1, new BigDecimal("125.50"));
            sheet.value(1, 0, "Карта");
            sheet.value(1, 1, 11500);
        }
        try (ReadableWorkbook input = new ReadableWorkbook(new ByteArrayInputStream(output.toByteArray()))) {
            var rows = input.getFirstSheet().read();
            return rows.size() == 2 && "Рулон".equals(rows.get(0).getCellText(0))
                && new BigDecimal("125.50").compareTo(rows.get(0).getCellAsNumber(1).orElseThrow()) == 0
                && "Карта".equals(rows.get(1).getCellText(0))
                && rows.get(1).getCellAsNumber(1).orElseThrow().intValueExact() == 11500;
        }
    }
}
