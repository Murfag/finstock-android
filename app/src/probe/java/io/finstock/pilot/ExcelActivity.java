package io.finstock.pilot;

import android.app.Activity;
import android.os.Bundle;
import android.util.Log;
import android.widget.TextView;

/** Opt-in test build. No files, permissions or external input. */
public class ExcelActivity extends Activity {
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        TextView status = new TextView(this);
        status.setText("Проверка XLSX…");
        setContentView(status);
        new Thread(() -> {
            try {
                if (!ExcelProbe.roundTrip()) throw new IllegalStateException("Mismatch");
                Log.i("FinStockXlsx", "PASS");
                runOnUiThread(() -> status.setText("XLSX · данные совпали"));
            } catch (Exception | LinkageError error) {
                Log.e("FinStockXlsx", "FAIL", error);
                runOnUiThread(() -> status.setText(error.getClass().getName()));
            }
        }).start();
    }
}
