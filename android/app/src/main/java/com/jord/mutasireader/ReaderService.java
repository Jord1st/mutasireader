package com.jord.mutasireader;

import android.accessibilityservice.AccessibilityService;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import org.json.JSONObject;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public class ReaderService extends AccessibilityService {

    public static volatile String lastCapture = "";
    public static volatile String lastInfo = "";

    private static final String TARGET_PKG = "id.dana";
    private static final String DB_URL =
        "https://mutasireader-jord-default-rtdb.asia-southeast1.firebasedatabase.app/debug.json";

    private long lastPost = 0;
    private String lastText = "";

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) return;
        CharSequence pkg = event.getPackageName();
        if (pkg == null || !TARGET_PKG.equals(pkg.toString())) return;

        long now = System.currentTimeMillis();
        if (now - lastPost < 2000) return;

        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return;

        StringBuilder sb = new StringBuilder();
        collect(root, sb);
        String text = sb.toString().trim();
        if (text.length() == 0) return;
        if (text.length() > 6000) text = text.substring(0, 6000);
        if (text.equals(lastText)) return;

        lastText = text;
        lastPost = now;
        String time = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date(now));
        lastCapture = text;
        lastInfo = time + " (pkg " + pkg + ")";
        post(now, text);
    }

    private void collect(AccessibilityNodeInfo node, StringBuilder sb) {
        if (node == null) return;
        CharSequence t = node.getText();
        if (t != null && t.toString().trim().length() > 0) {
            sb.append("\u2022 ").append(t.toString().trim());
            String id = node.getViewIdResourceName();
            if (id != null) sb.append("   [").append(id).append("]");
            sb.append("\n");
        } else {
            CharSequence cd = node.getContentDescription();
            if (cd != null && cd.toString().trim().length() > 0) {
                sb.append("\u2022 (desc) ").append(cd.toString().trim()).append("\n");
            }
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            collect(node.getChild(i), sb);
        }
    }

    private void post(final long ts, final String text) {
        new Thread(new Runnable() {
            public void run() {
                HttpURLConnection c = null;
                try {
                    JSONObject o = new JSONObject();
                    o.put("ts", ts);
                    o.put("text", text);
                    byte[] body = o.toString().getBytes("UTF-8");
                    URL u = new URL(DB_URL);
                    c = (HttpURLConnection) u.openConnection();
                    c.setRequestMethod("POST");
                    c.setDoOutput(true);
                    c.setConnectTimeout(8000);
                    c.setReadTimeout(8000);
                    c.setRequestProperty("Content-Type", "application/json");
                    OutputStream os = c.getOutputStream();
                    os.write(body);
                    os.close();
                    c.getResponseCode();
                } catch (Exception e) {
                    // abaikan untuk versi tes
                } finally {
                    if (c != null) c.disconnect();
                }
            }
        }).start();
    }

    @Override
    public void onInterrupt() { }
}
