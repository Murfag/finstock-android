package io.finstock.pilot;
import org.junit.Test;
import static org.junit.Assert.assertTrue;
public class ExcelTest {
    @Test public void workbook() throws Exception { assertTrue(ExcelProbe.roundTrip()); }
}
