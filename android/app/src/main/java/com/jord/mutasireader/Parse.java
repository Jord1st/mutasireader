package com.jord.mutasireader;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Semua urusan ngebaca teks DANA. */
public class Parse {
    static final Pattern AMOUNT = Pattern.compile("^([-+\u2212\u2013]?)\\s?Rp\\s?(\\d[\\d.]*)$");
    static final Pattern DATE = Pattern.compile("(\\d{1,2})\\s+([A-Za-z]{3})[A-Za-z]*\\s+(\\d{4})\\D+(\\d{1,2})[:.](\\d{2})");
    static final Pattern HEAD = Pattern.compile("Rp\\s?(\\d[\\d.]*)\\s+(dari|ke|kepada)\\s+(.+)$");
    static final Pattern PHONE = Pattern.compile("^0\\d[^A-Za-z]{4,}\\d{2}$");

    public static class Profil { public String nama, hp; public long saldo = -1, masuk = -1, keluar = -1; }

    public static class Row {
        public Screen.Node title;
        public String judul, dt, sig;
        public long amount, ts;
        public boolean keluar;
    }

    public static class Tx {
        public String key = "", id = "", tipe = "", nama = "", judul = "", waktu = "", tanggal = "", hari = "", sig = "";
        public long nominal, biaya, total, ts;
    }

    public static long digits(String s) {
        String d = s == null ? "" : s.replaceAll("\\D", "");
        if (d.isEmpty() || d.length() > 15) return -1;
        return Long.parseLong(d);
    }
    public static long amount(String s) {
        Matcher m = AMOUNT.matcher(s.trim());
        return m.matches() ? digits(m.group(2)) : -1;
    }

    /** Saldo di pojok kiri atas Beranda. null = disembunyiin / belum kebaca. */
    public static Long homeSaldo(Screen s) {
        for (int i = 0; i < s.nodes.size(); i++) {
            Screen.Node n = s.nodes.get(i);
            if (n.text.equals("Top Up")) break;
            if (n.text.equals("Rp") && i + 1 < s.nodes.size()) {
                String v = s.nodes.get(i + 1).text;
                return v.matches("\\d[\\d.]*") ? Long.valueOf(digits(v)) : null;
            }
            if (n.cy() < s.h * 0.2 && n.l < s.w * 0.3 && amount(n.text) >= 0) return amount(n.text);
        }
        return null;
    }

    static long amountAfter(Screen s, String label) {
        for (int i = 0; i < s.nodes.size(); i++)
            if (s.nodes.get(i).text.equals(label))
                for (int j = i + 1; j < Math.min(i + 4, s.nodes.size()); j++) {
                    long a = amount(s.nodes.get(j).text);
                    if (a >= 0) return a;
                }
        return -1;
    }

    public static Profil profil(Screen s) {
        Profil p = new Profil();
        for (int i = 0; i < s.nodes.size(); i++) {
            Screen.Node n = s.nodes.get(i);
            if (!PHONE.matcher(n.text).matches()) continue;
            p.hp = n.text;
            for (int j = i - 1; j >= 0; j--) {
                String c = s.nodes.get(j).text;
                if (c.equals("Personal") || c.equals("Bisnis")) break;
                if (c.matches("[\\p{L}][\\p{L} .,'\u2019-]*")) { p.nama = c; break; }
            }
            break;
        }
        p.saldo = amountAfter(s, "Saldo");
        p.masuk = amountAfter(s, "Uang Masuk");
        p.keluar = amountAfter(s, "Uang Keluar");
        return p;
    }

    public static String akunId(Profil p) {
        String n = p.nama == null ? "AKUN" : p.nama.toUpperCase(Locale.US).replaceAll("[^A-Z0-9]+", "_");
        return n + "_" + p.hp.replaceAll("\\D", "");
    }

    public static Calendar date(String s) {
        Matcher m = DATE.matcher(s);
        if (!m.find()) return null;
        String mon = m.group(2).toLowerCase(Locale.US);
        String[][] ms = {{"jan"},{"feb"},{"mar"},{"apr"},{"mei","may"},{"jun"},{"jul"},{"agu","agt","aug"},
                {"sep"},{"okt","oct"},{"nov"},{"des","dec"}};
        for (int i = 0; i < 12; i++) for (String x : ms[i]) if (x.equals(mon)) {
            Calendar c = Calendar.getInstance();
            c.clear();
            c.set(Integer.parseInt(m.group(3)), i, Integer.parseInt(m.group(1)),
                    Integer.parseInt(m.group(4)), Integer.parseInt(m.group(5)), 0);
            return c;
        }
        return null;
    }
    public static String hari(Calendar c) {
        return String.format(Locale.US, "%04d-%02d-%02d", c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH));
    }

    /** Baris transaksi di Aktivitas, dikenali dari posisi: judul di atas tanggal, nominal di kanan. */
    public static List<Row> rows(Screen s) {
        List<Row> out = new ArrayList<>();
        for (Screen.Node d : s.nodes) {
            if (d.cy() < s.h * 0.15) continue;
            Calendar c = date(d.text);
            if (c == null) continue;
            Screen.Node title = null, amt = null;
            for (Screen.Node n : s.nodes) {
                if (n == d) continue;
                if (Math.abs(n.l - d.l) < s.w * 0.05 && n.cy() < d.cy() && d.cy() - n.cy() < s.h * 0.06
                        && date(n.text) == null && (title == null || n.cy() > title.cy())) title = n;
            }
            if (title == null || title.b - title.t < 8) continue;
            for (Screen.Node n : s.nodes)
                if (n.cx() > s.w * 0.5 && n.cy() > title.t - s.h * 0.012 && n.cy() < d.b + s.h * 0.012
                        && amount(n.text) >= 0) { amt = n; break; }
            if (amt == null) continue;
            Row r = new Row();
            r.title = title; r.judul = title.text; r.dt = d.text; r.ts = c.getTimeInMillis();
            r.amount = amount(amt.text);
            Matcher m = AMOUNT.matcher(amt.text.trim());
            r.keluar = m.matches() && !m.group(1).isEmpty() && !m.group(1).equals("+");
            r.sig = r.judul + "|" + (r.keluar ? "-" : "") + r.amount + "|" + r.ts;
            out.add(r);
        }
        return out;
    }

    public static Screen.Node totalNode(Screen s) {
        for (Screen.Node n : s.nodes)
            if (n.text.startsWith("Total ") && amountAfter(s, n.text) >= 0) return n;
        return null;
    }
    public static Matcher headline(Screen s) {
        for (Screen.Node n : s.nodes) {
            Matcher m = HEAD.matcher(n.text);
            if (m.find()) return m;
        }
        return null;
    }
    public static String txId(Screen s) {
        for (int i = 0; i < s.nodes.size(); i++)
            if (s.nodes.get(i).text.startsWith("ID Transaksi"))
                for (int j = i; j < Math.min(i + 4, s.nodes.size()); j++) {
                    String v = s.nodes.get(j).text.replace("ID Transaksi", "").replaceAll("\\s", "");
                    if (v.matches("\\d{12,}")) return v;
                }
        return null;
    }
    /** Judul lipatan, bukan judul halaman yang tulisannya sama persis. */
    public static Screen.Node detailSection(Screen s) { return s.exact("Detail Transaksi", 0.2, 1); }

    public static Tx tx(Row r, Screen s) {
        Tx x = new Tx();
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(r.ts);
        x.ts = r.ts; x.sig = r.sig; x.judul = r.judul; x.tanggal = r.dt; x.hari = hari(c);
        x.waktu = String.format(Locale.US, "%02d:%02d", c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE));
        x.tipe = r.keluar ? "keluar" : "masuk";
        x.nama = r.judul; x.nominal = r.amount; x.total = r.amount;
        if (s == null) return x;
        Matcher m = headline(s);
        long head = -1;
        if (m != null) { head = digits(m.group(1)); x.nama = m.group(3).trim(); }
        Screen.Node tn = totalNode(s);
        if (tn != null) x.total = amountAfter(s, tn.text);
        long kirim = amountAfter(s, "Jumlah Kirim"), fee = amountAfter(s, "Biaya Transaksi");
        x.nominal = kirim >= 0 ? kirim : head >= 0 ? head : x.total;
        x.biaya = fee >= 0 ? fee : Math.abs(x.nominal - x.total);
        String id = txId(s);
        if (id != null) x.id = id;
        return x;
    }
}
