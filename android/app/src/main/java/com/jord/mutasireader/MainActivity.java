package com.jord.mutasireader;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;

public class MainActivity extends Activity {
    private final Handler h = new Handler(Looper.getMainLooper());
    private Cloud cloud;
    private TextView status, info, log, err;
    private View boxLogin, boxMain;
    private Button go;
    private final Runnable tick = new Runnable() {
        public void run() { show(); h.postDelayed(this, 1500); }
    };

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_main);
        cloud = new Cloud(this);
        status = findViewById(R.id.status);
        info = findViewById(R.id.info);
        log = findViewById(R.id.log);
        err = findViewById(R.id.err);
        boxLogin = findViewById(R.id.boxLogin);
        boxMain = findViewById(R.id.boxMain);
        go = findViewById(R.id.btnScan);

        Button login = findViewById(R.id.btnLogin);
        login.setOnClickListener(v -> {
            String e = ((EditText) findViewById(R.id.email)).getText().toString().trim();
            EditText pw = findViewById(R.id.pass);
            String p = pw.getText().toString();
            if (e.isEmpty() || p.isEmpty()) { err.setText("Isi email dan password dulu."); return; }
            err.setText("Masuk...");
            login.setEnabled(false);
            new Thread(() -> {
                String m = "";
                try { cloud.login(e, p); } catch (Exception x) { m = "Gagal: " + x.getMessage(); }
                final String msg = m;
                h.post(() -> { login.setEnabled(true); err.setText(msg); if (msg.isEmpty()) pw.setText(""); show(); });
            }).start();
        });
        go.setOnClickListener(v -> {
            if (ReaderService.running()) ReaderService.halt();
            else if (!ReaderService.ready()) startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            else ReaderService.start();
            show();
        });
        findViewById(R.id.btnSettings).setOnClickListener(v -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        findViewById(R.id.btnLogout).setOnClickListener(v -> { ReaderService.halt(); cloud.logout(); show(); });
    }

    @Override protected void onResume() { super.onResume(); h.post(tick); }
    @Override protected void onPause() { super.onPause(); h.removeCallbacks(tick); }

    private void show() {
        boolean in = cloud.loggedIn(), ready = ReaderService.ready(), run = ReaderService.running();
        boxLogin.setVisibility(in ? View.GONE : View.VISIBLE);
        boxMain.setVisibility(in ? View.VISIBLE : View.GONE);
        if (!in) { status.setText("Login pakai akun yang sama kayak di website MR."); return; }
        status.setText(!ready ? "Aksesibilitas masih mati. Nyalain MutasiReader_Jord dulu."
                : run ? "Lagi jalan. Biarin DANA kebuka di depan." : "Siap. Pencet Mulai Scan.");
        go.setText(!ready ? "NYALAIN AKSESIBILITAS" : run ? "STOP" : "MULAI SCAN");
        info.setText("Terkirim sesi ini: " + ReaderService.saved() + "\nAkun: " + cloud.email());
        log.setText(ReaderService.dumpLog());
    }
}
