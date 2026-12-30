public class ExcelSmoke {
    public static void main(String[] args) throws Exception {
        System.out.println("Android API " + android.os.Build.VERSION.SDK_INT);
        Class<?> probe = Class.forName("io.finstock.pilot.ExcelProbe");
        Object result = probe.getMethod("roundTrip").invoke(null);
        System.out.println("FinStock FastExcel round trip: " + result);
        if (!Boolean.TRUE.equals(result)) throw new AssertionError("Round trip failed");
    }
}
