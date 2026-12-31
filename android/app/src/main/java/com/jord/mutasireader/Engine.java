package com.jord.mutasireader;

import java.util.Calendar;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Urutan kerja: standby di Beranda -> Saya -> Aktivitas -> detail -> web -> Beranda. */
public class Engine {
    public interface Device {
        Screen snap();
        void click(Screen.Node n);
        void swipe(double y1, double y2, int ms);
        void back();
        void launch();
        void sleep(long ms) throws InterruptedException;
        long now();
        void log(String s);
        boolean locked();
    }
    public interface Cloud {
        String perintah() throws Exception;
        void status(String state, String pesan, String perintahId) throws Exception;
        void profil(String akun, Parse.Profil p) throws Exception;
        long lastTs(String akun) throws Exception;               // -1 = belum ada
        void setLastTs(String akun, long ts) throws Exception;
        List<Parse.Tx> since(String akun, long ts) throws Exception;
        void save(String akun, Parse.Tx t) throws Exception;
    }
    public static class Problem extends Exception { public Problem(String m) { super(m); } }

    static final long MENIT = 60000, MUNDUR = 10 * MENIT, HARI = 24 * 60 * MENIT;

    private final Device d;
    private final Cloud c;
    public volatile boolean stop = false;
    public volatile int saved = 0;

    private final Map<String, Integer> gagal = new HashMap<>();
    private String namaAkhir, hpAkhir;
    private Long base = null;       // saldo patokan
    private String cmdSeen = "", cmdActive = "";
    private boolean needScan = true;
    private int offCount = 0, emptyRetry = 0;
    private long lastBeat = 0, nextCheck = 0;
    private String state = "standby", pesan = "";

    public Engine(Device d, Cloud c) { this.d = d; this.c = c; }

    private void sleep(long ms) throws InterruptedException {
        if (stop) throw new InterruptedException();
        d.sleep(ms);
        if (stop) throw new InterruptedException();
    }
    private void status(String st, String p) {
        if (!p.isEmpty() && !p.equals(pesan)) d.log(p);
        state = st; pesan = p; lastBeat = 0; beat();
    }
    private void beat() {
        if (d.now() - lastBeat < 30000) return;
        lastBeat = d.now();
        try { c.status(state, pesan, cmdActive); } catch (Exception e) { d.log("Internet: " + e.getMessage()); }
    }

    public void run() {
        try { cmdSeen = c.perintah(); } catch (Exception e) { d.log("Internet: " + e.getMessage()); }
        try {
            while (!stop) {
                if (needScan) {
                    needScan = false;
                    try { scan(); }
                    catch (InterruptedException e) { throw e; }
                    catch (Exception e) {
                        base = null;    // menit berikutnya dicoba lagi
                        status("masalah", String.valueOf(e.getMessage()));
                    }
                    nextCheck = d.now() + MENIT;
                } else standby();
            }
        } catch (InterruptedException ignored) {
        }
    }

    private void standby() throws InterruptedException {
        while (d.now() < nextCheck) {
            sleep(Math.min(5000, Math.max(200, nextCheck - d.now())));
            beat();
            try {
                String p = c.perintah();
                if (!p.isEmpty() && !p.equals(cmdSeen)) {
                    cmdSeen = p; cmdActive = p; needScan = true;
                    d.log("Refresh dari web");
                    return;
                }
            } catch (Exception ignored) { }
        }
        nextCheck = d.now() + MENIT;
        try {
            Screen s = d.snap();
            if (!s.dana && !d.locked()) {
                if (++offCount < 3) { status("masalah", "DANA gak di depan"); return; }
            }
            offCount = 0;
            home();
            Long v = refreshSaldo();
            if (base == null || !v.equals(base)) {
                d.log(base == null ? "Scan ulang" : "Saldo berubah: " + base + " jadi " + v);
                needScan = true;
            } else if (!state.equals("standby")) status("standby", "");
        } catch (InterruptedException e) { throw e; }
        catch (Exception e) { status("masalah", String.valueOf(e.getMessage())); }
    }

    // ===== navigasi =====
    interface Cond { boolean ok(Screen s); }
    private Screen waitFor(long ms, Cond k) throws InterruptedException {
        long end = d.now() + ms;
        while (true) {
            Screen s = d.snap();
            if (k.ok(s)) return s;
            if (d.now() >= end) return null;
            sleep(300);
        }
    }

    private void home() throws Exception {
        int backs = 0, launches = 0;
        for (int i = 0; i < 20; i++) {
            if (d.locked()) throw new Problem("Layar HP terkunci");
            Screen s = d.snap();
            if (s.isHome()) return;
            if (!s.dana) {
                if (launches++ >= 2) throw new Problem("DANA gak mau kebuka");
                d.launch();
                waitFor(20000, x -> x.known() || x.needsLogin());
                continue;
            }
            if (s.needsLogin()) throw new Problem("DANA minta login atau PIN");
            if (!s.known()) {       // loading atau popup: tunggu dulu, baru back
                s = waitFor(5000, x -> x.known() || x.needsLogin() || !x.dana);
                if (s != null) continue;
                if (++backs > 4) throw new Problem("Nyangkut di layar DANA yang gak dikenal");
                d.back();
            } else if (s.tab("Beranda") != null) d.click(s.tab("Beranda"));
            else d.back();
            sleep(1000);
        }
        throw new Problem("Gak bisa balik ke Beranda");
    }

    private Long refreshSaldo() throws Exception {
        d.swipe(0.35, 0.80, 500);
        sleep(4000);
        Long prev = null;
        for (int i = 0; i < 6; i++) {
            Screen s = d.snap();
            Long v = s.isHome() ? Parse.homeSaldo(s) : null;
            if (v != null && v.equals(prev)) return v;
            prev = v;
            sleep(1000);
        }
        throw new Problem("Saldo gak kebaca: disembunyiin atau sinyal jelek");
    }

    // ===== scan =====
    private void scan() throws Exception {
        int before = saved;
        Long old = base;
        status("scan", "Buka Beranda");
        home();
        Long saldo = refreshSaldo();

        status("scan", "Baca profil");
        Parse.Profil p = bacaProfil();
        if (p == null) {                    // sekali lagi dari Beranda
            d.log("Profil belum kebaca, coba sekali lagi");
            home();
            p = bacaProfil();
        }
        Screen s = d.snap();
        if (p == null) {
            StringBuilder b = new StringBuilder("Isi layar: ");
            for (Screen.Node n : s.nodes) if (b.length() < 900) b.append(n.text.replace('\n', ' ')).append(" | ");
            d.log(b.toString());            // cuma di log HP, gak dikirim ke web
            throw new Problem(s.needsLogin() ? "DANA minta login atau PIN"
                    : !s.dana ? "DANA ketutup pas baca profil"
                    : s.isHome() ? "Tab Saya gak kebuka"
                    : s.isSaya() ? "Nomor HP di halaman Saya gak kebaca"
                    : "Halaman Saya gak dikenal atau ketutup popup");
        }
        String akun = Parse.akunId(p);
        namaAkhir = p.nama; hpAkhir = p.hp;
        p.saldo = saldo;
        c.profil(akun, p);

        status("scan", "Buka Aktivitas");
        s = null;
        for (int i = 0; i < 3 && s == null; i++) {
            Screen.Node tab = d.snap().tab("Aktivitas");
            if (tab != null) d.click(tab);
            s = waitFor(5000, Screen::isAktivitas);
        }
        if (s == null) throw new Problem("Aktivitas gak kebuka");
        sleep(800);
        d.swipe(0.35, 0.80, 500);
        sleep(2500);
        waitFor(6000, x -> x.isAktivitas() && !Parse.rows(x).isEmpty());
        readList(akun);
        home();

        if (saved == before && old != null && !old.equals(saldo) && emptyRetry < 2) {
            emptyRetry++; base = null;      // saldo berubah tapi daftarnya belum muncul
        } else { emptyRetry = 0; base = saldo; }
        status("standby", "Selesai, " + (saved - before) + " transaksi baru");
        cmdActive = cmdSeen;
    }

    /** Identitas akun wajib (nomor HP, atau nama yang sama kayak scan terakhir). Saldo dan uang masuk/keluar ditunggu, tapi gak wajib. */
    private Parse.Profil kenal(Screen x) {
        if (!x.dana || x.isHome() || x.isAktivitas() || x.isDetail()) return null;
        Parse.Profil p = Parse.profil(x);
        if (p.hp == null && hpAkhir != null && namaAkhir != null && x.isSaya() && x.has(namaAkhir)) {
            p.hp = hpAkhir; p.nama = namaAkhir;
        }
        return p.hp == null || !(x.isSaya() || x.tab("Saya") != null) ? null : p;
    }
    private Parse.Profil bacaProfil() throws InterruptedException {
        for (int i = 0; i < 4; i++) {
            Screen s = d.snap();
            if (s.needsLogin()) return null;
            Screen.Node tab = s.tab("Saya");
            if (tab != null) d.click(tab);
            if (waitFor(5000, x -> kenal(x) != null) != null) {
                Screen full = waitFor(6000, x -> {
                    Parse.Profil q = kenal(x);
                    return q != null && q.saldo >= 0 && q.masuk >= 0 && q.keluar >= 0;
                });
                sleep(700);                 // angka kadang ganti sesaat setelah muncul
                Parse.Profil q = kenal(d.snap());
                if (q != null) return q;
                if (full != null) return kenal(full);
            } else if (d.snap().isSaya()) { // mungkin halamannya lagi kegeser ke bawah
                d.swipe(0.35, 0.80, 500);
                sleep(1500);
            }
        }
        return null;
    }

    private void readList(String akun) throws Exception {
        long last = c.lastTs(akun);
        long limit = last < 0 ? d.now() - HARI : last - MUNDUR;
        Map<String, Integer> known = new HashMap<>();
        Set<String> keys = new HashSet<>();
        for (Parse.Tx t : c.since(akun, limit)) {
            keys.add(t.key);
            known.merge(t.sig, 1, Integer::sum);
        }
        long newest = last;
        String prevBottom = null, prevPage = null;
        for (int page = 0; page < 60; page++) {
            List<Parse.Row> rows = Parse.rows(snapList());
            String fp = "";
            boolean old = false;
            for (Parse.Row r : rows) {
                fp += r.sig + ";";
                if (r.ts < limit) old = true; else newest = Math.max(newest, r.ts);
            }
            if (rows.isEmpty()) break;
            String top = rows.get(0).sig;
            boolean force = top.equals(prevBottom) && known.getOrDefault(top, 0) >= 2;
            boolean same = fp.equals(prevPage);
            if (same && !force) break;      // udah mentok bawah
            int savedPage = saved;
            Set<String> tried = new HashSet<>();
            while (true) {
                rows = Parse.rows(snapList());
                Map<String, Integer> total = new HashMap<>(), seen = new HashMap<>();
                for (Parse.Row r : rows) total.merge(r.sig, 1, Integer::sum);
                Parse.Row pick = null;
                for (Parse.Row r : rows) {
                    int idx = seen.merge(r.sig, 1, Integer::sum) - 1;
                    if (r.ts < limit || tried.contains(r.sig + "#" + idx)) continue;
                    if (total.get(r.sig) > known.getOrDefault(r.sig, 0) || (force && r.sig.equals(top))) {
                        pick = r; tried.add(r.sig + "#" + idx); break;
                    }
                }
                if (pick == null) break;
                beat();
                Parse.Tx t = open(pick);
                if (t.id.isEmpty()) {
                    int n = 1;
                    String b = "x" + Integer.toHexString(pick.sig.hashCode()) + "_" + pick.ts + "_";
                    while (keys.contains(b + n)) n++;
                    t.key = b + n;
                } else t.key = t.id;
                if (keys.contains(t.key)) continue;
                save(akun, t);
                keys.add(t.key);
                known.merge(t.sig, 1, Integer::sum);
            }
            if (old || rows.isEmpty() || (same && saved == savedPage)) break;
            prevPage = fp;
            prevBottom = rows.get(rows.size() - 1).sig;
            d.swipe(0.75, 0.40, 900);
            sleep(1200);
        }
        if (newest > last) c.setLastTs(akun, newest);
    }

    private Screen snapList() throws Exception {
        Screen s = waitFor(6000, Screen::isAktivitas);
        if (s == null) throw new Problem("Keluar dari Aktivitas di tengah scan");
        return s;
    }

    private void save(String akun, Parse.Tx t) throws Exception {
        for (int i = 0; ; i++) {
            try { c.save(akun, t); break; }
            catch (Exception e) {
                if (i >= 2) throw new Problem("Gagal kirim ke web: " + e.getMessage());
                sleep(2000);
            }
        }
        saved++;
        d.log("Tersimpan: " + t.tipe + " " + t.nama + " Rp" + t.nominal + (t.id.isEmpty() ? " (ID gak kebaca)" : ""));
    }

    private Parse.Tx open(Parse.Row r) throws Exception {
        status("scan", "Baca " + r.judul + " " + r.dt);
        // udah 2x gagal dibuka: simpan dari daftar aja, biar yang lain gak ketahan
        if (gagal.getOrDefault(r.sig, 0) >= 2) return Parse.tx(r, null);
        d.click(r.title);
        Screen s = waitFor(7000, x -> x.isDetail() && Parse.totalNode(x) != null);
        if (s == null) {
            s = d.snap();
            if (s.needsLogin()) throw new Problem("DANA minta login atau PIN");
            if (s.isAktivitas()) { gagal.merge(r.sig, 1, Integer::sum); throw new Problem("Transaksi gak mau kebuka"); }
            if (s.isDetail()) { d.back(); sleep(800); return Parse.tx(r, null); }
            throw new Problem("Layar gak dikenal pas buka transaksi");
        }
        sleep(400);
        s = d.snap();
        Calendar when = null;
        for (Screen.Node n : s.nodes) if ((when = Parse.date(n.text)) != null) break;
        if (when != null && when.getTimeInMillis() != r.ts) {
            gagal.merge(r.sig, 1, Integer::sum);
            throw new Problem("Salah buka transaksi, diulang");
        }
        Parse.Tx t = Parse.tx(r, s);
        if (t.nominal != t.total && Parse.amountAfter(s, "Biaya Transaksi") < 0 && Parse.totalNode(s) != null) {
            d.click(Parse.totalNode(s));
            Screen f = waitFor(2000, x -> Parse.amountAfter(x, "Biaya Transaksi") >= 0);
            if (f != null) t = Parse.tx(r, f);
        }
        for (int i = 0; i < 2 && t.id.isEmpty(); i++) {
            Screen.Node sec = Parse.detailSection(d.snap());
            if (sec == null) break;
            d.click(sec);
            Screen f = waitFor(2500, x -> Parse.txId(x) != null);
            if (f != null) t.id = Parse.txId(f);
        }
        d.back();
        sleep(700);
        return t;
    }
}
