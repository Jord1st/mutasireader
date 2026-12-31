package com.jord.mutasireader;

import java.util.ArrayList;
import java.util.List;

/** Salinan isi layar DANA: teks + posisi. Tanpa kelas Android supaya bisa dites di komputer. */
public class Screen {
    public static class Node {
        public String text;
        public int l, t, r, b;
        public Object ref;
        public Node(String text, int l, int t, int r, int b, Object ref) {
            this.text = text; this.l = l; this.t = t; this.r = r; this.b = b; this.ref = ref;
        }
        public int cy() { return (t + b) / 2; }
        public int cx() { return (l + r) / 2; }
    }

    public boolean dana;          // DANA lagi di depan?
    public boolean ownApp;        // MutasiReader lagi di depan?
    public int w = 1080, h = 2400;
    public final List<Node> nodes = new ArrayList<>();

    public Node exact(String s, double minY, double maxY) {
        for (Node n : nodes)
            if (n.text.equals(s) && n.cy() >= h * minY && n.cy() <= h * maxY) return n;
        return null;
    }
    public boolean has(String s) { return exact(s, 0, 1) != null; }
    public boolean contains(String s) {
        for (Node n : nodes) if (n.text.contains(s)) return true;
        return false;
    }

    public boolean isDetail() { return dana && exact("Detail Transaksi", 0, 0.2) != null; }
    public boolean isAktivitas() { return dana && exact("Aktivitas", 0, 0.2) != null; }
    public boolean isSaya() { return dana && (has("QR SAYA") || (has("Personal") && has("Bisnis"))); }
    public boolean isHome() { return dana && has("Top Up") && has("Minta") && has("Kirim"); }
    public Node tab(String label) { return dana ? exact(label, 0.75, 1) : null; }
    public boolean known() { return isDetail() || isAktivitas() || isSaya() || isHome() || tab("Beranda") != null; }
    public boolean needsLogin() {
        if (!dana || known()) return false;
        for (Node n : nodes) {
            String s = n.text;
            if (s.matches("(?is).*\\bPIN\\b.*") || s.matches("(?is).*(nomor (hp|ponsel|telepon)|kode otp|verifikasi wajah).*"))
                return true;
        }
        return false;
    }
}
