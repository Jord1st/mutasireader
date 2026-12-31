package com.jord.mutasireader;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;

public class MainActivity extends Activity {

    private TextView status;
    private TextView log;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        status = findViewById(R.id.status);
        log = findViewById(R.id.log);

        Button btnSettings = findViewById(R.id.btnSettings);
        btnSettings.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            }
        });

        Button btnRefresh = findViewById(R.id.btnRefresh);
        btnRefresh.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { updateView(); }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateView();
    }

    private void updateView() {
        boolean on = isServiceEnabled();
        status.setText(on
                ? "Layanan AKTIF. Buka DANA, masuk Aktivitas, lalu balik ke sini dan klik Refresh."
                : "Layanan BELUM aktif. Klik tombol di bawah, nyalakan MutasiReader_Jord.");

        String cap = ReaderService.lastCapture;
        if (cap == null || cap.length() == 0) {
            log.setText("Belum ada yang kebaca dari DANA.\n\n"
                    + "Langkah:\n"
                    + "1. Nyalakan layanan (tombol atas)\n"
                    + "2. Buka aplikasi DANA, masuk menu Aktivitas\n"
                    + "3. Balik ke sini, klik Refresh log");
        } else {
            log.setText("Terakhir baca: " + ReaderService.lastInfo + "\n\n" + cap);
        }
    }

    private boolean isServiceEnabled() {
        String flat = Settings.Secure.getString(getContentResolver(),
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        if (TextUtils.isEmpty(flat)) return false;
        String n1 = getPackageName() + "/" + ReaderService.class.getName();
        String n2 = getPackageName() + "/.ReaderService";
        return flat.contains(n1) || flat.contains(n2);
    }
}
