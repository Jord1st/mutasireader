package com.jord.mutasireader;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Intent;
import android.graphics.Path;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;

public class ReaderService extends AccessibilityService {

    public static volatile boolean scanning = true;     // layanan baca aktif
    public static volatile boolean autoTap = false;     // (lama) auto-tap list; default mati
    public static volatile int pushedCount = 0;
    public static volatile boolean resetRequested = false;
    public static volatile boolean beginScanRequested = false;

    public static void requestReset() { resetRequested = true; }
    public static void beginScan() { beginScanRequested = true; }

    private static final ArrayDeque<String> LOG = new ArrayDeque<>();
    public static String dumpLog() {
        synchronized (LOG) {
            StringBuilder b = new StringBuilder();
            for (String s : LOG) b.append(s).append("\n");
            return b.length() == 0 ? "Belum ada aktivitas." : b.toString();
        }
    }
    private void log(String s) {
        synchronized (LOG) {
            LOG.addFirst(new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date()) + "  " + s);
            while (LOG.size() > 12) LOG.removeLast();
        }
    }

    // ===== state machine Mulai Scan =====
    private static final int ST_IDLE = 0, ST_GO_SAYA = 1, ST_READ_SAYA = 2,
            ST_GO_AKT = 3, ST_REFRESH = 4, ST_SCAN = 5, ST_DETAIL = 6;
    private int state = ST_IDLE;
    private boolean scanActive = false;
    private long lastTxnTs = 0;

    private static final String PKG = "id.dana";
    private static final String DB =
        "https://mutasireader-jord-default-rtdb.asia-southeast1.firebasedatabase.app";

    private long lastHandle = 0;
    private long lastAct = 0;
    private long lastBeat = 0;
    private boolean expandTried = false;
    private boolean savedDetail = false;
    private long detailStart = 0;
    private final HashSet<String> doneKeys = new HashSet<>();
    private final HashSet<String> tappedSigs = new HashSet<>();
    private final Handler main = new Handler(Looper.getMainLooper());

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (!scanning || event == null) return;

        if (beginScanRequested) {
            beginScanRequested = false;
            scanActive = true;
            state = ST_GO_SAYA;
            doneKeys.clear();
            tappedSigs.clear();
            expandTried = false; savedDetail = false;
            synchronized (LOG) { LOG.clear(); }
            log("MULAI SCAN");
            fetchLastTs();
        }

        CharSequence p = event.getPackageName();
        if (p == null || !PKG.equals(p.toString())) return;

        if (resetRequested) {
            doneKeys.clear(); tappedSigs.clear();
            expandTried = false; savedDetail = false;
            pushedCount = 0; lastTxnTs = 0;
            synchronized (LOG) { LOG.clear(); }
            resetRequested = false;
            log("RESET");
        }

        long now = System.currentTimeMillis();
        if (now - lastHandle < 650) return;
        lastHandle = now;

        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return;

        List<String> texts = new ArrayList<>();
        collectText(root, texts);
        heartbeat(now, texts);

        if (scanActive) { orchestrate(root, texts, now); return; }

        // mode pasif (manual): kalau lagi di detail, baca
        if (isDetail(texts)) handleDetail(root, texts, now);
        else { expandTried = false; savedDetail = false; }
    }

    // ================= ORKESTRASI =================
    private void orchestrate(AccessibilityNodeInfo root, List<String> t, long now) {
        if (now - lastAct < 900 && state != ST_DETAIL) return;

        switch (state) {
            case ST_GO_SAYA:
                if (isSaya(t)) { state = ST_READ_SAYA; return; }
                tapTab(root, "Saya"); lastAct = now; log("ke Saya"); break;

            case ST_READ_SAYA:
                if (!isSaya(t)) { tapTab(root, "Saya"); lastAct = now; return; }
                readSaya(t, now);
                tapTab(root, "Aktivitas"); lastAct = now; state = ST_GO_AKT; log("profil kebaca, ke Aktivitas");
                break;

            case ST_GO_AKT:
                if (isList(t)) { state = ST_REFRESH; return; }
                tapTab(root, "Aktivitas"); lastAct = now; break;

            case ST_REFRESH:
                swipeRefresh(); lastAct = now; state = ST_SCAN; log("refresh");
                break;

            case ST_SCAN: {
                if (!isList(t)) return;
                expandTried = false; savedDetail = false;
                AccessibilityNodeInfo row = findNewRow(root);
                if (row == null) {
                    log("scan selesai (" + pushedCount + " transaksi)");
                    scanActive = false; state = ST_IDLE;
                    backToApp();
                    return;
                }
                AccessibilityNodeInfo anc = clickableAncestor(row);
                tappedSigs.add(rowSig(anc));
                boolean ok = false;
                if (anc != null && anc.isClickable()) ok = anc.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                if (!ok) tapNode(anc != null ? anc : row);
                lastAct = now; state = ST_DETAIL;
                log("buka: " + firstText(row));
                break;
            }

            case ST_DETAIL:
                if (isDetail(t)) {
                    handleDetail(root, t, now);
                    if (savedDetail) state = ST_SCAN;   // balik dicek pas list muncul
                } else if (isList(t)) {
                    state = ST_SCAN; // udah balik ke list
                }
                break;
        }
    }

    private void backToApp() {
        try {
            Intent i = new Intent(this, MainActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            startActivity(i);
        } catch (Exception ignored) {}
    }

    private boolean isSaya(List<String> t) {
        return has(t, "QR SAYA") || has(t, "Proteksi Xtra") || (has(t, "Personal") && has(t, "Bisnis"));
    }

    private void readSaya(List<String> t, long now) {
        String nama = findName(t);
        long saldo = rp(valueAfter(t, "Saldo"));
        long um = rp(valueAfter(t, "Uang Masuk"));
        long uk = rp(valueAfter(t, "Uang Keluar"));
        if (nama != null) put(DB + "/akun/nama.json", "\"" + nama.replace("\"", "") + "\"");
        put(DB + "/akun/saldo.json", Long.toString(saldo));
        put(DB + "/akun/limitMasuk.json", Long.toString(um));
        put(DB + "/akun/limitKeluar.json", Long.toString(uk));
        put(DB + "/akun/lastSeen.json", Long.toString(now));
        log("profil: " + nama + " saldo" + saldo);
    }

    private String findName(List<String> t) {
        String[] bl = {"QR SAYA", "PREMIUM", "PERSONAL", "BISNIS", "MASIH AKTIF", "UBAH NOMOR",
                "PROTEKSI XTRA", "DANA", "SALDO", "UANG MASUK", "UANG KELUAR"};
        for (String s : t) {
            String u = s.trim();
            if (u.length() >= 4 && u.contains(" ") && u.equals(u.toUpperCase(Locale.US))
                    && u.matches("[A-Z .']{4,}")) {
                boolean bad = false;
                for (String b : bl) if (u.contains(b)) { bad = true; break; }
                if (!bad) return u;
            }
        }
        return null;
    }

    // ================= DETAIL =================
    private void handleDetail(AccessibilityNodeInfo root, List<String> t, long now) {
        if (savedDetail) return;

        if (!expandTried) {
            clickByText(root, "Total Terima", "Total Bayar", "Total Pembayaran");
            clickByText(root, "Detail Transaksi");
            expandTried = true; detailStart = now; lastAct = now;
            log("expand");
            return;
        }

        boolean hasId = has(t, "ID Transaksi");
        if (!hasId && now - detailStart < 2500) return;

        String id = hasId ? valueAfter(t, "ID Transaksi") : null;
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

        if (nama == null && total == 0) { savedDetail = true; log("data kosong"); goBack(now); return; }

        boolean realId = id != null && id.length() >= 6;
        String key = realId ? id : sanitize("k" + ts + "_" + nominal + "_" + (nama == null ? "x" : nama));

        if (doneKeys.contains(key)) { savedDetail = true; goBack(now); return; }

        try {
            JSONObject o = new JSONObject();
            o.put("id", realId ? id : "-");
            o.put("tipe", masuk ? "masuk" : "keluar");
            o.put("nama", nama == null ? "-" : nama);
            o.put("nominal", nominal);
            o.put("biaya", biaya);
            o.put("total", total);
            o.put("waktu", waktu == null ? "" : waktu);
            o.put("tanggal", dt == null ? "" : dt);
            o.put("ts", ts);
            put(DB + "/mutasi/" + enc(key) + ".json", o.toString());
            doneKeys.add(key);
            pushedCount++;
            if (ts > lastTxnTs) { lastTxnTs = ts; put(DB + "/akun/lastTxnTs.json", Long.toString(ts)); }
            log("SIMPAN " + (masuk ? "masuk " : "keluar ") + nama + " Rp" + nominal
                    + (biaya > 0 ? " fee" + biaya : "") + (realId ? "" : " (no id)"));
        } catch (Exception e) {
            log("gagal parse");
        }
        savedDetail = true;
        goBack(now);
    }

    private void goBack(long now) {
        main.postDelayed(new Runnable() {
            public void run() { performGlobalAction(GLOBAL_ACTION_BACK); }
        }, 550);
        lastAct = now;
    }

    // cari baris transaksi yang lebih baru dari garis batas & belum dibuka
    private AccessibilityNodeInfo findNewRow(AccessibilityNodeInfo node) {
        return findNewRowRec(node);
    }
    private AccessibilityNodeInfo findNewRowRec(AccessibilityNodeInfo node) {
        if (node == null) return null;
        CharSequence tx = node.getText();
        if (tx != null) {
            String s = tx.toString().trim();
            if (s.equals("Terima Uang") || s.equals("Kirim Uang") || s.equals("Top Up")
                    || s.startsWith("Terima transfer") || s.startsWith("Bayar")) {
                AccessibilityNodeInfo anc = clickableAncestor(node);
                String sig = rowSig(anc);
                if (!tappedSigs.contains(sig)) {
                    long ts = parseTs(findDateTimeIn(anc), 0);
                    if (lastTxnTs == 0 || ts == 0 || ts > lastTxnTs) return node;
                }
            }
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo r = findNewRowRec(node.getChild(i));
            if (r != null) return r;
        }
        return null;
    }

    private String findDateTimeIn(AccessibilityNodeInfo n) {
        List<String> t = new ArrayList<>();
        collectText(n, t);
        return findDateTime(t);
    }

    // ================= gesture =================
    private boolean tapNode(AccessibilityNodeInfo n) {
        try {
            Rect r = new Rect();
            n.getBoundsInScreen(r);
            if (r.width() <= 0 || r.height() <= 0) return false;
            Path path = new Path();
            path.moveTo(r.centerX(), r.centerY());
            GestureDescription gd = new GestureDescription.Builder()
                    .addStroke(new GestureDescription.StrokeDescription(path, 0, 60)).build();
            return dispatchGesture(gd, null, null);
        } catch (Exception e) { return false; }
    }

    private void swipeRefresh() {
        try {
            DisplayMetrics dm = getResources().getDisplayMetrics();
            float x = dm.widthPixels / 2f;
            Path path = new Path();
            path.moveTo(x, dm.heightPixels * 0.35f);
            path.lineTo(x, dm.heightPixels * 0.80f);
            GestureDescription gd = new GestureDescription.Builder()
                    .addStroke(new GestureDescription.StrokeDescription(path, 0, 400)).build();
            dispatchGesture(gd, null, null);
        } catch (Exception ignored) {}
    }

    private void tapTab(AccessibilityNodeInfo root, String label) {
        AccessibilityNodeInfo n = findByText(root, label);
        if (n != null) {
            AccessibilityNodeInfo c = clickableAncestor(n);
            boolean ok = false;
            if (c != null && c.isClickable()) ok = c.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            if (!ok) tapNode(c != null ? c : n);
        }
    }

    private AccessibilityNodeInfo clickableAncestor(AccessibilityNodeInfo n) {
        AccessibilityNodeInfo cur = n;
        int up = 0;
        while (cur != null && up < 7) {
            if (cur.isClickable()) return cur;
            cur = cur.getParent();
            up++;
        }
        return n != null && n.getParent() != null ? n.getParent() : n;
    }

    private String rowSig(AccessibilityNodeInfo n) {
        if (n == null) return "";
        List<String> t = new ArrayList<>();
        collectText(n, t);
        StringBuilder sb = new StringBuilder();
        for (String s : t) sb.append(s).append("|");
        return sb.toString();
    }

    private String firstText(AccessibilityNodeInfo n) {
        List<String> t = new ArrayList<>();
        collectText(n, t);
        return t.isEmpty() ? "?" : t.get(0);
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

    // ================= heartbeat =================
    private void heartbeat(long now, List<String> t) {
        if (now - lastBeat < 25000) return;
        lastBeat = now;
        put(DB + "/akun/lastSeen.json", Long.toString(now));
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
                for (int j = i; j < Math.min(i + 4, t.size()); j++) {
                    String s = t.get(j);
                    if (j == i) {
                        String after = s.substring(s.indexOf(label) + label.length()).trim();
                        if (after.length() > 0 && !after.equals(":")) return clean(after);
                    } else if (s.length() > 0) return clean(s);
                }
            }
        }
        return null;
    }
    private String clean(String s) { return s.replace(":", "").trim(); }
    private long rp(String s) {
        if (s == null) return 0;
        String d = s.replaceAll("[^0-9]", "");
        if (d.length() == 0) return 0;
        try { return Long.parseLong(d); } catch (Exception e) { return 0; }
    }
    private String findHeadline(List<String> t) {
        for (String s : t) {
            if (s.startsWith("Terima transfer") || s.startsWith("Kirim") || s.startsWith("Transfer")
                    || s.contains(" dari ") || s.contains(" ke ")) return s;
        }
        return null;
    }
    private String extractName(String h) {
        if (h == null) return null;
        int i = h.lastIndexOf(" dari ");
        if (i >= 0) return h.substring(i + 6).trim();
        i = h.lastIndexOf(" ke ");
        if (i >= 0) return h.substring(i + 4).trim();
        return null;
    }
    private boolean isMasuk(String h, List<String> t) {
        String s = h == null ? "" : h.toLowerCase(Locale.US);
        if (s.contains("terima") || s.contains("dari")) return true;
        if (s.contains("kirim") || s.contains("bayar") || s.contains("tarik") || s.contains(" ke ")) return false;
        return has(t, "Total Terima");
    }
    private long amountIn(String s) {
        if (s == null) return 0;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("Rp\\s?([0-9.]+)").matcher(s);
        if (m.find()) return rp(m.group(1));
        return 0;
    }
    private String findDateTime(List<String> t) {
        for (String s : t) if (s.contains("\u2022") && s.matches(".*\\d{1,2}:\\d{2}.*")) return s;
        for (String s : t) if (s.matches(".*\\d{1,2}:\\d{2}.*")) return s;
        return null;
    }
    private String timePart(String dt) {
        if (dt == null) return null;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d{1,2}:\\d{2})").matcher(dt);
        return m.find() ? m.group(1) : null;
    }
    private long parseTs(String dt, long fallback) {
        if (dt == null) return fallback;
        try {
            String[] mo = {"jan","feb","mar","apr","mei","jun","jul","agu","sep","okt","nov","des"};
            String low = dt.toLowerCase(Locale.US);
            java.util.regex.Matcher md = java.util.regex.Pattern.compile("(\\d{1,2})\\s+([a-z]{3})[a-z]*\\s+(\\d{4})").matcher(low);
            java.util.regex.Matcher mt = java.util.regex.Pattern.compile("(\\d{1,2}):(\\d{2})").matcher(low);
            if (md.find() && mt.find()) {
                int day = Integer.parseInt(md.group(1));
                int mon = 0;
                for (int i = 0; i < 12; i++) if (md.group(2).startsWith(mo[i])) { mon = i; break; }
                int year = Integer.parseInt(md.group(3));
                Calendar c = Calendar.getInstance();
                c.set(year, mon, day, Integer.parseInt(mt.group(1)), Integer.parseInt(mt.group(2)), 0);
                c.set(Calendar.MILLISECOND, 0);
                return c.getTimeInMillis();
            }
        } catch (Exception ignored) {}
        return fallback;
    }
    private void clickByText(AccessibilityNodeInfo root, String... labels) {
        AccessibilityNodeInfo n = findByText(root, labels);
        if (n != null) {
            AccessibilityNodeInfo c = clickableAncestor(n);
            boolean ok = false;
            if (c != null && c.isClickable()) ok = c.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            if (!ok) tapNode(c != null ? c : n);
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
    private String enc(String s) {
        try { return URLEncoder.encode(s, "UTF-8"); } catch (Exception e) { return s; }
    }
    private String sanitize(String s) { return s.replaceAll("[^A-Za-z0-9_]", ""); }

    // ================= HTTP =================
    private void fetchLastTs() {
        new Thread(new Runnable() {
            public void run() {
                HttpURLConnection c = null;
                try {
                    c = (HttpURLConnection) new URL(DB + "/akun/lastTxnTs.json").openConnection();
                    c.setConnectTimeout(8000); c.setReadTimeout(8000);
                    BufferedReader br = new BufferedReader(new InputStreamReader(c.getInputStream()));
                    String line = br.readLine(); br.close();
                    if (line != null && !line.equals("null")) {
                        lastTxnTs = Long.parseLong(line.replaceAll("[^0-9]", ""));
                        log("garis batas: " + new SimpleDateFormat("dd/MM HH:mm", Locale.US).format(new Date(lastTxnTs)));
                    }
                } catch (Exception ignored) {
                } finally { if (c != null) c.disconnect(); }
            }
        }).start();
    }

    private void put(String url, String body) {
        final String u = url, b = body;
        new Thread(new Runnable() {
            public void run() {
                HttpURLConnection c = null;
                try {
                    c = (HttpURLConnection) new URL(u).openConnection();
                    c.setRequestMethod("PUT");
                    c.setDoOutput(true);
                    c.setConnectTimeout(8000); c.setReadTimeout(8000);
                    c.setRequestProperty("Content-Type", "application/json");
                    OutputStream os = c.getOutputStream();
                    os.write(b.getBytes("UTF-8"));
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
