package com.jord.mutasireader;

import android.accessibilityservice.AccessibilityService;
import android.os.Handler;
import android.os.Looper;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import org.json.JSONObject;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;

public class ReaderService extends AccessibilityService {

    // ==== status yang dibaca MainActivity ====
    public static volatile boolean scanning = true;     // master on/off
    public static volatile boolean autoTap = true;      // auto buka transaksi
    public static volatile String lastInfo = "";
    public static volatile String lastCapture = "";
    public static volatile int pushedCount = 0;

    private static final String PKG = "id.dana";
    private static final String DB =
        "https://mutasireader-jord-default-rtdb.asia-southeast1.firebasedatabase.app";

    private long lastHandle = 0;
    private long lastAct = 0;
    private long lastBeat = 0;
    private final HashSet<String> doneIds = new HashSet<>();
    private final HashSet<String> tappedSigs = new HashSet<>();
    private final Handler main = new Handler(Looper.getMainLooper());

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (!scanning || event == null) return;
        CharSequence p = event.getPackageName();
        if (p == null || !PKG.equals(p.toString())) return;

        long now = System.currentTimeMillis();
        if (now - lastHandle < 900) return;
        lastHandle = now;

        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return;

        List<String> texts = new ArrayList<>();
        collectText(root, texts);

        heartbeat(now, texts);

        if (isDetail(texts)) {
            handleDetail(root, texts, now);
        } else if (isList(texts)) {
            handleList(root, texts, now);
        }
    }

    // ================= deteksi layar =================
    private boolean isDetail(List<String> t) {
        return has(t, "Detail Transaksi") &&
               (has(t, "Total Terima") || has(t, "Total Bayar") || has(t, "Total Pembayaran"));
    }

    private boolean isList(List<String> t) {
        boolean head = has(t, "Aktivitas") || has(t, "Statement") || has(t, "Bulan Ini");
        boolean row = has(t, "Terima Uang") || has(t, "Kirim Uang") || has(t, "Top Up") || has(t, "Terima transfer");
        return head && row;
    }

    // ================= halaman DETAIL =================
    private void handleDetail(AccessibilityNodeInfo root, List<String> t, long now) {
        // pastikan bagian yang bisa di-expand udah kebuka
        boolean needExpand = !has(t, "ID Transaksi");
        boolean needFee = (has(t, "Total Terima") || has(t, "Total Bayar"))
                && !has(t, "Biaya Transaksi") && !has(t, "Jumlah Kirim");

        if (now - lastAct > 1200 && (needExpand || needFee)) {
            if (needFee) clickByText(root, "Total Terima", "Total Bayar", "Total Pembayaran");
            if (needExpand) clickByText(root, "Detail Transaksi");
            lastAct = now;
            lastInfo = sdf(now) + " buka detail…";
            return;
        }

        if (needExpand) return; // belum kebuka, tunggu event berikutnya

        String id = valueAfter(t, "ID Transaksi");
        if (id == null || id.length() < 6) return;
        if (doneIds.contains(id)) { goBack(now); return; }

        // ---- ambil field ----
        String headline = findHeadline(t);
        String nama = extractName(headline);
        boolean masuk = isMasuk(headline, t);

        long jumlahKirim = rp(valueAfter(t, "Jumlah Kirim"));
        long biaya = rp(valueAfter(t, "Biaya Transaksi"));
        long total = rp(valueAfter(t, "Total Terima"));
        if (total == 0) total = rp(valueAfter(t, "Total Bayar"));
        if (total == 0) total = rp(valueAfter(t, "Total Pembayaran"));
        long nominal = jumlahKirim > 0 ? jumlahKirim : amountIn(headline);
        if (nominal == 0) nominal = total;
        if (total == 0) total = nominal;

        String dt = findDateTime(t);
        String waktu = timePart(dt);
        long ts = parseTs(dt, now);

        try {
            JSONObject o = new JSONObject();
            o.put("id", id);
            o.put("tipe", masuk ? "masuk" : "keluar");
            o.put("nama", nama == null ? "-" : nama);
            o.put("nominal", nominal);
            o.put("biaya", biaya);
            o.put("total", total);
            o.put("waktu", waktu == null ? "" : waktu);
            o.put("tanggal", dt == null ? "" : dt);
            o.put("ts", ts);
            put(DB + "/mutasi/" + enc(id) + ".json", o.toString());
            doneIds.add(id);
            pushedCount++;
            lastCapture = (masuk ? "MASUK " : "KELUAR ") + nama + " Rp" + nominal
                    + (biaya > 0 ? " (fee " + biaya + ")" : "") + " #" + id;
            lastInfo = sdf(now) + " tersimpan: " + nama + " Rp" + nominal;
        } catch (Exception e) {
            lastInfo = sdf(now) + " gagal parse";
        }

        goBack(now);
    }

    private void goBack(long now) {
        main.postDelayed(new Runnable() {
            public void run() { performGlobalAction(GLOBAL_ACTION_BACK); }
        }, 500);
        lastAct = now;
    }

    // ================= halaman LIST =================
    private void handleList(AccessibilityNodeInfo root, List<String> t, long now) {
        if (!autoTap) return;
        if (now - lastAct < 1500) return;

        AccessibilityNodeInfo row = findUntappedRow(root);
        if (row != null) {
            String sig = rowSig(row);
            tappedSigs.add(sig);
            AccessibilityNodeInfo click = clickableAncestor(row);
            if (click != null) {
                click.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                lastAct = now;
                lastInfo = sdf(now) + " buka transaksi…";
            }
        }
    }

    private AccessibilityNodeInfo findUntappedRow(AccessibilityNodeInfo node) {
        if (node == null) return null;
        CharSequence tx = node.getText();
        if (tx != null) {
            String s = tx.toString().trim();
            if (s.equals("Terima Uang") || s.equals("Kirim Uang") || s.equals("Top Up")
                    || s.startsWith("Terima transfer") || s.startsWith("Bayar")) {
                AccessibilityNodeInfo anc = clickableAncestor(node);
                if (anc != null) {
                    String sig = rowSig(anc);
                    if (!tappedSigs.contains(sig)) return node;
                }
            }
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo r = findUntappedRow(node.getChild(i));
            if (r != null) return r;
        }
        return null;
    }

    private AccessibilityNodeInfo clickableAncestor(AccessibilityNodeInfo n) {
        AccessibilityNodeInfo cur = n;
        int up = 0;
        while (cur != null && up < 6) {
            if (cur.isClickable()) return cur;
            cur = cur.getParent();
            up++;
        }
        return n;
    }

    private String rowSig(AccessibilityNodeInfo n) {
        List<String> t = new ArrayList<>();
        collectText(n, t);
        StringBuilder sb = new StringBuilder();
        for (String s : t) sb.append(s).append("|");
        return sb.toString();
    }

    // ================= heartbeat ke /akun =================
    private void heartbeat(long now, List<String> t) {
        if (now - lastBeat < 20000) return;
        lastBeat = now;
        put(DB + "/akun/lastSeen.json", Long.toString(now));
        long lm = rp(valueAfter(t, "Uang Masuk"));
        long lk = rp(valueAfter(t, "Uang Keluar"));
        if (lm > 0) put(DB + "/akun/limitMasuk.json", Long.toString(lm));
        if (lk > 0) put(DB + "/akun/limitKeluar.json", Long.toString(lk));
    }

    // ================= util teks =================
    private void collectText(AccessibilityNodeInfo node, List<String> out) {
        if (node == null) return;
        CharSequence t = node.getText();
        if (t != null && t.toString().trim().length() > 0) out.add(t.toString().trim());
        for (int i = 0; i < node.getChildCount(); i++) collectText(node.getChild(i), out);
    }

    private boolean has(List<String> t, String key) {
        for (String s : t) if (s.contains(key)) return true;
        return false;
    }

    private String valueAfter(List<String> t, String label) {
        for (int i = 0; i < t.size(); i++) {
            if (t.get(i).contains(label)) {
                // nilai biasanya di elemen yang sama atau sesudahnya
                for (int j = i; j < Math.min(i + 4, t.size()); j++) {
                    String s = t.get(j);
                    if (j == i) {
                        // kalau label & nilai jadi satu string
                        String after = s.substring(s.indexOf(label) + label.length()).trim();
                        if (after.length() > 0 && !after.equals(":")) return clean(after);
                    } else {
                        if (s.length() > 0) return clean(s);
                    }
                }
            }
        }
        return null;
    }

    private String clean(String s) {
        return s.replace(":", "").trim();
    }

    private long rp(String s) {
        if (s == null) return 0;
        String digits = s.replaceAll("[^0-9]", "");
        if (digits.length() == 0) return 0;
        try { return Long.parseLong(digits); } catch (Exception e) { return 0; }
    }

    private String findHeadline(List<String> t) {
        for (String s : t) {
            if (s.startsWith("Terima transfer") || s.startsWith("Kirim") || s.startsWith("Transfer")
                    || s.contains(" dari ") || s.contains(" ke ")) return s;
        }
        return null;
    }

    private String extractName(String headline) {
        if (headline == null) return null;
        int i = headline.lastIndexOf(" dari ");
        if (i >= 0) return headline.substring(i + 6).trim();
        i = headline.lastIndexOf(" ke ");
        if (i >= 0) return headline.substring(i + 4).trim();
        return null;
    }

    private boolean isMasuk(String headline, List<String> t) {
        String h = headline == null ? "" : headline.toLowerCase(Locale.US);
        if (h.contains("terima") || h.contains("dari")) return true;
        if (h.contains("kirim") || h.contains("bayar") || h.contains("tarik") || h.contains(" ke ")) return false;
        return has(t, "Total Terima");
    }

    private long amountIn(String s) {
        if (s == null) return 0;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("Rp\\s?([0-9.]+)").matcher(s);
        if (m.find()) return rp(m.group(1));
        return 0;
    }

    private String findDateTime(List<String> t) {
        for (String s : t) {
            if (s.contains("\u2022") && s.matches(".*\\d{1,2}:\\d{2}.*")) return s;
        }
        for (String s : t) if (s.matches(".*\\d{1,2}:\\d{2}.*")) return s;
        return null;
    }

    private String timePart(String dt) {
        if (dt == null) return null;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d{1,2}:\\d{2})").matcher(dt);
        if (m.find()) return m.group(1);
        return null;
    }

    private long parseTs(String dt, long fallback) {
        if (dt == null) return fallback;
        try {
            String[] months = {"jan","feb","mar","apr","mei","jun","jul","agu","sep","okt","nov","des"};
            String low = dt.toLowerCase(Locale.US);
            java.util.regex.Matcher md = java.util.regex.Pattern.compile("(\\d{1,2})\\s+([a-z]{3})[a-z]*\\s+(\\d{4})").matcher(low);
            java.util.regex.Matcher mt = java.util.regex.Pattern.compile("(\\d{1,2}):(\\d{2})").matcher(low);
            if (md.find() && mt.find()) {
                int day = Integer.parseInt(md.group(1));
                int mon = 0;
                for (int i = 0; i < 12; i++) if (md.group(2).startsWith(months[i])) { mon = i; break; }
                int year = Integer.parseInt(md.group(3));
                int hh = Integer.parseInt(mt.group(1));
                int mm = Integer.parseInt(mt.group(2));
                Calendar c = Calendar.getInstance();
                c.set(year, mon, day, hh, mm, 0);
                return c.getTimeInMillis();
            }
        } catch (Exception ignored) {}
        return fallback;
    }

    private void clickByText(AccessibilityNodeInfo root, String... labels) {
        AccessibilityNodeInfo n = findByText(root, labels);
        if (n != null) {
            AccessibilityNodeInfo c = clickableAncestor(n);
            if (c != null) c.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        }
    }

    private AccessibilityNodeInfo findByText(AccessibilityNodeInfo node, String... labels) {
        if (node == null) return null;
        CharSequence t = node.getText();
        if (t != null) {
            String s = t.toString().trim();
            for (String l : labels) if (s.equals(l)) return node;
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo r = findByText(node.getChild(i), labels);
            if (r != null) return r;
        }
        return null;
    }

    private String sdf(long now) {
        return new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date(now));
    }

    private String enc(String s) {
        try { return URLEncoder.encode(s, "UTF-8"); } catch (Exception e) { return s; }
    }

    // ================= HTTP =================
    private void put(String url, String body) { send("PUT", url, body); }

    private void send(final String method, final String url, final String body) {
        new Thread(new Runnable() {
            public void run() {
                HttpURLConnection c = null;
                try {
                    URL u = new URL(url);
                    c = (HttpURLConnection) u.openConnection();
                    c.setRequestMethod(method);
                    c.setDoOutput(true);
                    c.setConnectTimeout(8000);
                    c.setReadTimeout(8000);
                    c.setRequestProperty("Content-Type", "application/json");
                    OutputStream os = c.getOutputStream();
                    os.write(body.getBytes("UTF-8"));
                    os.close();
                    c.getResponseCode();
                } catch (Exception ignored) {
                } finally { if (c != null) c.disconnect(); }
            }
        }).start();
    }

    @Override
    public void onInterrupt() { }
}
