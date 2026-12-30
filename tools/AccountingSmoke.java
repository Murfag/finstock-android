public class AccountingSmoke {
    public static void main(String[] args) throws Exception {
        System.out.println("Android API " + android.os.Build.VERSION.SDK_INT);
        Class<?> engine = Class.forName("io.finstock.pilot.AccountingKt");
        Object report = engine.getMethod("example").invoke(null);
        String[] fields = {"getBusiness","getPersonal","getInventory","getBeforeTax","getNet"};
        long[] expected = {4950000L, 1150000L, 200000L, 320000L, 300000L};
        for (int i = 0; i < fields.length; i++) {
            Long actual = (Long) report.getClass().getMethod(fields[i]).invoke(report);
            if (actual != expected[i]) throw new AssertionError(fields[i]);
        }
        System.out.println("FinStock synthetic accounting: PASS");
    }
}
