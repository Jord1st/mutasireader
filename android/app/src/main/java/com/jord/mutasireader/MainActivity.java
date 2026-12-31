package com.jord.mutasireader;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.View;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.Switch;
import android.widget.TextView;

public class MainActivity extends Activity {

    private TextView status;
    private TextView log;
    private TextView count;
    private final Handler h = new Handler(Looper.getMainLooper());
    private Runnable ticker;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        status = findViewById(R.id.status);
        log = findViewById(R.id.log);
        count = findViewById(R.id.count);

        Button btnScan = findViewById(R.id.btnScan);
        btnScan.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                Intent i = getPackageManager().getLaunchIntentForPackage("id.dana");
                if (i != null) {
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    ReaderService.beginScan();
                    startActivity(i);
                } else {
                    status.setText("Aplikasi DANA tidak ditemukan di HP ini.");
                }
            }
        });

        Button btnSettings = findViewById(R.id.btnSettings);
        btnSettings.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            }
        });

        Switch swScan = findViewById(R.id.swScan);
        swScan.setChecked(ReaderService.scanning);
        swScan.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            public void onCheckedChanged(CompoundButton b, boolean on) { ReaderService.scanning = on; }
        });

        Switch swAuto = findViewById(R.id.swAuto);
        swAuto.setChecked(ReaderService.autoTap);
        swAuto.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            public void onCheckedChanged(CompoundButton b, boolean on) { ReaderService.autoTap = on; }
        });

        Button btnRefresh = findViewById(R.id.btnRefresh);
        btnRefresh.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { ReaderService.requestReset(); updateView(); }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateView();
        ticker = new Runnable() {
            public void run() { updateView(); h.postDelayed(this, 2000); }
        };
        h.postDelayed(ticker, 2000);
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (ticker != null) h.removeCallbacks(ticker);
    }

    private void updateView() {
        boolean on = isServiceEnabled();
        status.setText(on
                ? "Layanan AKTIF. Buka DANA > Aktivitas, biarin ngescan sendiri."
                : "Layanan BELUM aktif. Klik tombol di bawah, nyalakan MutasiReader_Jord.");
        count.setText("Transaksi terkirim: " + ReaderService.pushedCount);
        log.setText(ReaderService.dumpLog());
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
