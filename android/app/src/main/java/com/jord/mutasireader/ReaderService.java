package com.jord.mutasireader;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;

/** Penghubung Android <-> Engine. Urutan scan ada di Engine.java, cara baca teks di Parse.java. */
public class ReaderService extends AccessibilityService implements Engine.Device {
    private static final String PKG = "id.dana";
    private static volatile ReaderService self;
    private static final ArrayDeque<String> LOG = new ArrayDeque<>();

    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile Engine engine;
    private volatile Thread worker;
    private View keepOn;

    public static boolean ready() { return self != null; }
    public static boolean running() { ReaderService s = self; return s != null && s.engine != null; }
    public static int saved() { ReaderService s = self; Engine e = s == null ? null : s.engine; return e == null ? 0 : e.saved; }
    public static void start() { ReaderService s = self; if (s != null) s.begin(); }
    public static void halt() { ReaderService s = self; if (s != null) s.end(); }
    public static String dumpLog() {
        synchronized (LOG) {
            StringBuilder b = new StringBuilder();
            for (String x : LOG) b.append(x).append("\n");
            return b.length() == 0 ? "Belum ada aktivitas." : b.toString();
        }
    }

    @Override protected void onServiceConnected() { self = this; }
    @Override public boolean onUnbind(Intent i) { end(); self = null; return super.onUnbind(i); }
    @Override public void onDestroy() { end(); self = null; super.onDestroy(); }
    @Override public void onAccessibilityEvent(AccessibilityEvent e) { }
    @Override public void onInterrupt() { }

    private synchronized void begin() {
        if (engine != null) return;
        final Cloud cloud = new Cloud(this);
        final Engine e = new Engine(this, cloud);
        engine = e;
        log("Mulai");
        showKeepOn(true);
        worker = new Thread(() -> {
            try { e.run(); }
            catch (Throwable t) { log("Error: " + t); }
            synchronized (ReaderService.this) {
                if (engine == e) { engine = null; main.post(() -> showKeepOn(false)); }
            }
            log("Berhenti");
            try { cloud.status("stop", "", ""); } catch (Exception ignored) { }
        }, "scan");
        worker.start();
    }
    private synchronized void end() {
        Engine e = engine;
        if (e == null) return;
        e.stop = true;
        if (worker != null) worker.interrupt();
    }

    /** Titik 1 piksel transparan yang bikin layar gak mati selama MR jalan. */
    private void showKeepOn(boolean on) {
        WindowManager wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        try {
            if (on && keepOn == null) {
                View v = new View(this);
                wm.addView(v, new WindowManager.LayoutParams(1, 1, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                                | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON, PixelFormat.TRANSLUCENT));
                keepOn = v;
            } else if (!on && keepOn != null) { wm.removeView(keepOn); keepOn = null; }
        } catch (Exception ex) { log("Layar bisa mati sendiri: " + ex.getMessage()); }
    }

    // ===== Engine.Device =====
    private Point size() {
        Point p = new Point();
        ((WindowManager) getSystemService(Context.WINDOW_SERVICE)).getDefaultDisplay().getRealSize(p);
        return p;
    }
    @Override public Screen snap() {
        Screen s = new Screen();
        Point p = size();
        s.w = p.x; s.h = p.y;
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null || root.getPackageName() == null) return s;
        String pkg = root.getPackageName().toString();
        s.dana = pkg.equals(PKG);
        s.ownApp = pkg.equals(getPackageName());
        if (s.dana) collect(root, s, 0);    // aplikasi lain gak dibaca isinya
        return s;
    }
    private void collect(AccessibilityNodeInfo n, Screen s, int depth) {
        if (n == null || depth > 60 || !n.isVisibleToUser()) return;
        CharSequence t = n.getText();
        if (t != null) {
            String x = t.toString().replace('\u00a0', ' ').trim();
            if (!x.isEmpty()) {
                Rect r = new Rect();
                n.getBoundsInScreen(r);
                s.nodes.add(new Screen.Node(x, r.left, r.top, r.right, r.bottom, n));
            }
        }
        for (int i = 0; i < n.getChildCount(); i++) collect(n.getChild(i), s, depth + 1);
    }
    @Override public void click(Screen.Node k) {
        AccessibilityNodeInfo n = (AccessibilityNodeInfo) k.ref;
        int max = size().y / 4;
        for (int i = 0; n != null && i < 7; i++, n = n.getParent()) {
            Rect r = new Rect();
            n.getBoundsInScreen(r);
            if (r.height() > max) break;
            if (n.isClickable()) { if (n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return; break; }
        }
        Path p = new Path();
        p.moveTo(k.cx(), k.cy());
        gesture(p, 60);
    }
    @Override public void swipe(double y1, double y2, int ms) {
        Point s = size();
        Path p = new Path();
        p.moveTo(s.x / 2f, (float) (s.y * y1));
        p.lineTo(s.x / 2f, (float) (s.y * y2));
        gesture(p, ms);
    }
    private void gesture(Path p, int ms) {
        dispatchGesture(new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(p, 0, ms)).build(), null, null);
    }
    @Override public void back() { performGlobalAction(GLOBAL_ACTION_BACK); }
    @Override public void launch() {
        Intent i = getPackageManager().getLaunchIntentForPackage(PKG);
        if (i == null) { log("DANA gak ada di HP ini"); return; }
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(i);
    }
    @Override public void sleep(long ms) throws InterruptedException { Thread.sleep(ms); }
    @Override public long now() { return System.currentTimeMillis(); }
    @Override public boolean locked() {
        KeyguardManager k = (KeyguardManager) getSystemService(Context.KEYGUARD_SERVICE);
        return k != null && k.isKeyguardLocked();
    }
    @Override public void log(String s) {
        synchronized (LOG) {
            LOG.addFirst(new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date()) + "  " + s);
            while (LOG.size() > 40) LOG.removeLast();
        }
    }
}
