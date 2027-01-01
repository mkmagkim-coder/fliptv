package com.fliptv.receiver;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.media.AudioManager;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Receives text commands over the LAN and performs them with accessibility powers. */
public class RemoteService extends AccessibilityService {
    public static final int TCP_PORT = 8765;
    public static final int UDP_PORT = 8766;
    static volatile RemoteService instance;
    static volatile String lastClient = "";
    private Adb adb;
    private AtvRemote atv;
    private volatile Danji danji;

    private final Handler main = new Handler(Looper.getMainLooper());
    private WindowManager wm;
    private Cursor cursor;
    private WindowManager.LayoutParams cursorLp;
    private View keepOn;
    private PowerManager.WakeLock screenLock;
    private WifiManager.MulticastLock mcLock;
    private ServerSocket server;
    private DatagramSocket udp;
    private volatile boolean running;
    private float cx = -1, cy = -1;
    // Android 12 and older have no injected D-pad: we keep our own selection and draw a frame around it.
    private AccessibilityNodeInfo vfocus;
    private boolean vReal;
    private Frame frame;
    private WindowManager.LayoutParams frameLp;
    private final Runnable hideFrame = new Runnable() { public void run() { if (frame != null) frame.setVisibility(View.GONE); } };
    private final Runnable hideCursor = new Runnable() { public void run() { if (cursor != null) cursor.setVisibility(View.GONE); } };

    @Override protected void onServiceConnected() {
        instance = this;
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        adb = new Adb(this);
        if (prefs(this).getBoolean("adb", false)) adb.start();
        atv = new AtvRemote(new AtvRemote.Store() {
            public java.io.File dir() { return getFilesDir(); }
            public boolean paired() { return prefs(RemoteService.this).getBoolean("atvPaired", false); }
            public void setPaired(boolean p) { prefs(RemoteService.this).edit().putBoolean("atvPaired", p).apply(); }
        });
        if (Build.VERSION.SDK_INT < 33) atv.start();
        danji = new Danji(this);
        running = true;
        try {
            WifiManager wifi = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            mcLock = wifi.createMulticastLock("fliptv");
            mcLock.setReferenceCounted(false);
            mcLock.acquire();
        } catch (Exception ignored) {}
        goForeground();
        addCursor();
        if (Build.VERSION.SDK_INT < 33) addFrame();
        applyKeepScreenOn();
        new Thread(new Runnable() { public void run() { tcpLoop(); } }, "fliptv-tcp").start();
        new Thread(new Runnable() { public void run() { udpLoop(); } }, "fliptv-udp").start();
        toast("플립TV 수신기 켜짐");
    }

    /** A foreground notification keeps memory managers (e.g. TCL TGuard) from killing the receiver. */
    private void goForeground() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            NotificationChannel ch = new NotificationChannel("fliptv", "플립TV 수신기", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
            PendingIntent pi = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
            Notification n = new Notification.Builder(this, "fliptv")
                    .setSmallIcon(R.drawable.icon).setContentTitle("플립TV 수신기 켜짐")
                    .setContentText("리모컨 명령을 기다리는 중").setContentIntent(pi).setOngoing(true).build();
            startForeground(1, n);
        } catch (Exception ignored) {}
    }

    @Override public int onStartCommand(Intent i, int flags, int id) { return START_STICKY; }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {
        Danji d = danji;
        if (d != null && event != null && Danji.PKG.contentEquals(String.valueOf(event.getPackageName()))) d.check();
        if (event != null && event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && frame != null) {
            main.removeCallbacks(hideFrame); main.post(hideFrame);
        }
    }
    @Override public void onInterrupt() {}

    @Override public void onDestroy() {
        running = false;
        instance = null;
        try { if (server != null) server.close(); } catch (Exception ignored) {}
        try { if (udp != null) udp.close(); } catch (Exception ignored) {}
        try { if (mcLock != null) mcLock.release(); } catch (Exception ignored) {}
        try { if (screenLock != null && screenLock.isHeld()) screenLock.release(); } catch (Exception ignored) {}
        try { if (cursor != null) wm.removeView(cursor); } catch (Exception ignored) {}
        try { if (frame != null) wm.removeView(frame); } catch (Exception ignored) {}
        try { if (adb != null) adb.stop(); } catch (Exception ignored) {}
        try { if (atv != null) atv.stop(); } catch (Exception ignored) {}
        try { if (danji != null) danji.stop(); } catch (Exception ignored) {}
        try { if (keepOn != null) wm.removeView(keepOn); } catch (Exception ignored) {}
        super.onDestroy();
    }

    // ---------------------------------------------------------------- settings
    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("fliptv", MODE_PRIVATE); }

    void applyKeepScreenOn() {
        final boolean on = prefs(this).getBoolean("keepOn", true);
        main.post(new Runnable() { public void run() {
            try {
                if (on && keepOn == null) {
                    keepOn = new View(RemoteService.this);
                    WindowManager.LayoutParams lp = new WindowManager.LayoutParams(1, 1,
                            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                                    | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                            PixelFormat.TRANSLUCENT);
                    lp.gravity = Gravity.TOP | Gravity.LEFT;
                    wm.addView(keepOn, lp);
                } else if (!on && keepOn != null) {
                    wm.removeView(keepOn); keepOn = null;
                }
            } catch (Exception ignored) {}
        }});
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (on) {
                if (screenLock == null) {
                    screenLock = pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP, "fliptv:screen");
                    screenLock.setReferenceCounted(false);
                }
                if (!screenLock.isHeld()) screenLock.acquire();
            } else if (screenLock != null && screenLock.isHeld()) {
                screenLock.release();
            }
        } catch (Exception ignored) {}
    }

    private void wakeIfOff() {
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (!pm.isInteractive()) {
                PowerManager.WakeLock w = pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP, "fliptv:wake");
                w.acquire(3000);
            }
        } catch (Exception ignored) {}
    }

    // ---------------------------------------------------------------- network
    private void tcpLoop() {
        while (running) {
            try {
                server = new ServerSocket();
                server.setReuseAddress(true);
                server.bind(new InetSocketAddress(TCP_PORT));
                while (running) {
                    final Socket s = server.accept();
                    new Thread(new Runnable() { public void run() { serve(s); } }, "fliptv-client").start();
                }
            } catch (Exception e) {
                try { if (server != null) server.close(); } catch (Exception ignored) {}
                if (running) sleep(1000);
            }
        }
    }

    private void udpLoop() {
        while (running) {
            try {
                udp = new DatagramSocket(null);
                udp.setReuseAddress(true);
                udp.setBroadcast(true);
                udp.bind(new InetSocketAddress(UDP_PORT));
                byte[] buf = new byte[256];
                while (running) {
                    DatagramPacket p = new DatagramPacket(buf, buf.length);
                    udp.receive(p);
                    String msg = new String(p.getData(), 0, p.getLength(), "UTF-8").trim();
                    if (msg.startsWith("FLIPTV?")) {
                        byte[] out = ("FLIPTV " + TCP_PORT + " " + deviceName()).getBytes("UTF-8");
                        udp.send(new DatagramPacket(out, out.length, p.getAddress(), p.getPort()));
                    }
                }
            } catch (Exception e) {
                try { if (udp != null) udp.close(); } catch (Exception ignored) {}
                if (running) sleep(1000);
            }
        }
    }

    private String versionName() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (Exception e) { return "?"; }
    }

    static String deviceName() { return Build.MANUFACTURER + " " + Build.MODEL; }

    private void serve(Socket s) {
        try {
            s.setTcpNoDelay(true);
            lastClient = s.getInetAddress().getHostAddress();
            BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), "UTF-8"));
            OutputStream out = s.getOutputStream();
            String line;
            while ((line = in.readLine()) != null) {
                String reply;
                try { reply = handle(line); } catch (Exception e) { reply = "err " + e.getClass().getSimpleName() + ": " + e.getMessage(); }
                out.write((reply + "\n").getBytes("UTF-8"));
                out.flush();
            }
        } catch (Exception ignored) {
        } finally { try { s.close(); } catch (Exception ignored) {} }
    }

    // ---------------------------------------------------------------- commands
    /** One line in, one reply out ("ok", "err ...", or a multi-line block ending in "end"). */
    String handle(String line) throws Exception {
        // 단지 on the TV takes the line first, untrimmed ("append 안녕 " keeps its space)
        Danji d = danji;
        if (d != null) { String r = d.send(line); if (r != null) return r; }
        line = line.trim();
        if (line.isEmpty()) return "ok";
        int sp = line.indexOf(' ');
        String cmd = (sp < 0 ? line : line.substring(0, sp)).toLowerCase(Locale.ROOT);
        String arg = sp < 0 ? "" : line.substring(sp + 1).trim();
        if (!cmd.equals("ping") && !cmd.equals("mouse")) wakeIfOff();
        switch (cmd) {
            case "ping": return "pong " + deviceName();
            case "key": return key(arg);
            case "mouse": { String[] a = arg.split(" "); moveCursor(Float.parseFloat(a[0]), Float.parseFloat(a[1])); return "ok"; }
            case "click": return tapAt(cursorX(), cursorY(), 60);
            case "longclick": return tapAt(cursorX(), cursorY(), 800);
            case "tap": { String[] a = arg.split(" "); DisplayMetrics m = metrics();
                return tapAt(Float.parseFloat(a[0]) / 1000f * m.widthPixels, Float.parseFloat(a[1]) / 1000f * m.heightPixels, 60); }
            case "scroll": { String[] a = arg.split(" "); return scroll(Float.parseFloat(a[0]), Float.parseFloat(a[1])); }
            case "swipe": return swipeDir(arg);
            case "text": return setText(arg, false);
            case "append": return setText(arg, true);
            case "backspace": return backspace();
            case "enter": return enter();
            case "vol": return volume(arg);
            case "media": return media(arg);
            case "launch": return launch(arg);
            case "front": return "ok " + frontPackage();
            case "tube": return tube(arg);
            case "youtube": return youtube(arg, true);
            case "ytsearch": return youtube(arg, false);
            case "url": return openUrl(arg);
            case "apps": return apps();
            case "screen": return screen();
            case "clicktext": return clickText(arg);
            case "cursor": onMain(new Runnable() { public void run() { centerCursor(); } }); return "ok";
            case "wake": return "ok";
            case "info": return "ok sdk=" + Build.VERSION.SDK_INT + " adb=" + adb.state + " atv=" + atv.state
                    + " ime=" + imeState() + " keys=" + keyWay() + " version=" + versionName();
            case "atv": return atvCmd(arg);
            case "rawkey": return rawKey(arg);
            case "ime": return imeCmd(arg);
            case "adb": return adbCmd(arg);
            default: return "err unknown command";
        }
    }

    private String key(String k) {
        int a;
        switch (k) {
            case "up": a = 16; break;            // GLOBAL_ACTION_DPAD_UP (API 33)
            case "down": a = 17; break;
            case "left": a = 18; break;
            case "right": a = 19; break;
            case "ok": case "center": a = 20; break;
            case "back": a = GLOBAL_ACTION_BACK; break;
            case "home": a = GLOBAL_ACTION_HOME; break;
            case "recents": a = GLOBAL_ACTION_RECENTS; break;
            case "notifications": a = GLOBAL_ACTION_NOTIFICATIONS; break;
            case "quick": a = GLOBAL_ACTION_QUICK_SETTINGS; break;
            case "power": a = GLOBAL_ACTION_POWER_DIALOG; break;
            case "lock": a = 8; break;           // GLOBAL_ACTION_LOCK_SCREEN
            default: return "err unknown key";
        }
        if (Build.VERSION.SDK_INT < 33) {
            int code = keyCode(k);
            if (code > 0 && realKey(code, code >= 19 && code <= 23)) return "ok";
        }
        if (a >= 16 && a <= 20 && Build.VERSION.SDK_INT < 33) return dpadFallback(k);
        return performGlobalAction(a) ? "ok" : "err action refused";
    }

    /** Android key codes for the keys the D-pad fallback can't press. */
    private static int keyCode(String k) {
        switch (k) {
            case "up": return 19; case "down": return 20; case "left": return 21; case "right": return 22;
            case "ok": case "center": return 23; case "back": return 4; case "home": return 3; case "recents": return 187;
            default: return 0;
        }
    }

    /**
     * Android 12 and older have no accessibility key presses. Real keys come from, in order:
     * the TV's network debugging (adb), the TV's own remote service (atv, paired once with a code),
     * or our keyboard (ime) for keys that go to the app in front (D-pad, OK, Enter, Delete).
     */
    private boolean realKey(int code, boolean appKey) {
        // Our keyboard answers at once; debugging starts a program per key (about half a second),
        // so arrows and OK use the keyboard whenever it is the TV's current keyboard.
        if (appKey && KeyIme.key(code)) return true;
        if (adb.ready()) { adb.run("input keyevent " + code); return true; }
        if (atv.ready() && atv.key(code)) return true;
        return false;
    }

    private String keyWay() {
        if (Build.VERSION.SDK_INT >= 33) return "system";
        if (KeyIme.ready()) return "ime";
        if (adb.ready()) return "adb";
        if (atv.ready()) return "atv";
        return "fallback";
    }

    private String imeState() {
        if (KeyIme.ready()) return "ready";
        try {
            String cur = android.provider.Settings.Secure.getString(getContentResolver(), android.provider.Settings.Secure.DEFAULT_INPUT_METHOD);
            if (cur != null && cur.startsWith(getPackageName() + "/")) return "selected";
            String on = android.provider.Settings.Secure.getString(getContentResolver(), android.provider.Settings.Secure.ENABLED_INPUT_METHODS);
            if (on != null && on.contains(getPackageName() + "/")) return "enabled";
        } catch (Exception ignored) {}
        return "off";
    }

    /** "ime status|setup": our keyboard; setup opens the TV's keyboard settings. */
    private String imeCmd(String arg) {
        if (arg.equals("setup")) {
            try {
                Intent i = new Intent(android.provider.Settings.ACTION_INPUT_METHOD_SETTINGS);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
            } catch (Exception e) {
                Intent i = new Intent(android.provider.Settings.ACTION_SETTINGS);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
            }
            return "ok " + imeState();
        }
        return "ok " + imeState();
    }

    /**
     * Test command for comparing key styles (e.g. SmartTube's pause on OK):
     * "rawkey adb keyboard|dpad|gamepad <code>", "rawkey ime <code> [holdMs] [dpad]", "rawkey atv <code>".
     */
    private String rawKey(String arg) {
        String[] a = arg.trim().split("\\s+");
        try {
            if (a.length >= 3 && a[0].equals("adb")) {
                if (!a[1].matches("keyboard|dpad|gamepad")) return "err source";
                int code = Integer.parseInt(a[2]);
                if (code < 1 || code > 400 || !adb.ready()) return "err";
                adb.run("input " + a[1] + " keyevent " + code);
                return "ok";
            }
            if (a.length >= 2 && a[0].equals("ime")) {
                int code = Integer.parseInt(a[1]);
                int hold = a.length >= 3 ? Math.max(0, Math.min(1000, Integer.parseInt(a[2]))) : 0;
                int src = a.length >= 4 && a[3].equals("dpad") ? android.view.InputDevice.SOURCE_DPAD
                        : a.length >= 4 && a[3].equals("keyboard") ? android.view.InputDevice.SOURCE_KEYBOARD : 0;
                return code > 0 && code <= 400 && KeyIme.key(code, src, hold) ? "ok" : "err";
            }
            if (a.length >= 2 && a[0].equals("atv")) {
                int code = Integer.parseInt(a[1]);
                return code > 0 && code <= 400 && atv.key(code) ? "ok" : "err";
            }
        } catch (NumberFormatException e) { return "err number"; }
        return "err usage";
    }

    /** "atv pair|code XXXXXX|on|off|status": the TV's own remote service (Google TV remote). */
    private String atvCmd(String arg) {
        String[] a = arg.split(" ", 2);
        switch (a[0]) {
            case "pair": atv.pair(); return "ok pairing";
            case "code": if (a.length < 2) return "err code"; atv.code(a[1]); return "ok checking";
            case "on": atv.start(); return "ok " + atv.state;
            case "off": atv.stop(); return "ok off";
            case "forget": atv.stop(); prefs(this).edit().putBoolean("atvPaired", false).apply(); return "ok off";
            case "log": return atv.logText() + "end";
            default: return "ok " + atv.state;
        }
    }

    /** "adb on|off|status": the TV's own network debugging, used for real keys and touches. */
    private String adbCmd(String arg) {
        switch (arg) {
            case "on": prefs(this).edit().putBoolean("adb", true).apply(); adb.start(); return "ok " + adb.state;
            case "off": prefs(this).edit().putBoolean("adb", false).apply(); adb.stop(); return "ok off";
            default: return "ok " + adb.state;
        }
    }

    /**
     * Android 12 and older (e.g. Android 11 TVs): there is no way to inject a D-pad key, so we move the
     * selection ourselves. We ask the app to focus the item (its own highlight shows when that works),
     * and always draw our own yellow frame so the selection is visible even when it doesn't.
     */
    private String dpadFallback(String k) {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return "err no window";
        AccessibilityNodeInfo f = currentSelection(root);
        if (f == null) {   // nothing selected yet: first press selects the item nearest the cursor
            AccessibilityNodeInfo n = nearest(candidates(root), cursorX(), cursorY());
            if (n == null) return "err nothing to select";
            select(n);
            return "ok";
        }
        if (k.equals("ok") || k.equals("center")) return clickNode(f) ? "ok" : "err click failed";
        int dir = k.equals("up") ? View.FOCUS_UP : k.equals("down") ? View.FOCUS_DOWN : k.equals("left") ? View.FOCUS_LEFT : View.FOCUS_RIGHT;
        Rect cur = new Rect(); f.getBoundsInScreen(cur);
        AccessibilityNodeInfo n = null;
        try { n = f.focusSearch(dir); } catch (Exception ignored) {}
        if (n != null && (!n.isVisibleToUser() || n.equals(f))) n = null;   // the app's own answer, as a real remote would get
        if (n == null) n = best(candidates(root), cur, k);
        if (n == null) {   // at the edge of what's on screen: scroll the list, then look again
            if (scrollFor(f, root, k)) {
                sleep(400);
                root = getRootInActiveWindow();
                if (root == null) return "err no window";
                Rect ref = cur;
                if (f.refresh() && f.isVisibleToUser()) { ref = new Rect(); f.getBoundsInScreen(ref); }
                n = best(candidates(root), ref, k);
                if (n == null) n = nearest(candidates(root), ref.exactCenterX(), ref.exactCenterY());
            }
        }
        if (n == null) { flashFrame(cur); return "err edge"; }
        select(n);
        return "ok";
    }

    /** What the D-pad should move from: the app's own focus if our focusing works there, else our selection. */
    private AccessibilityNodeInfo currentSelection(AccessibilityNodeInfo root) {
        AccessibilityNodeInfo input = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        if (input != null && (!input.isVisibleToUser() || input.equals(root))) input = null;
        AccessibilityNodeInfo v = vfocus;
        if (v != null && !(v.refresh() && v.isVisibleToUser() && v.getWindowId() == root.getWindowId())) { v = null; vfocus = null; }
        if (v != null && (!vReal || input == null)) return v;
        if (input != null) return input;
        AccessibilityNodeInfo a = root.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY);
        return a != null && a.isVisibleToUser() ? a : null;
    }

    /** Items you could select: visible, enabled, focusable or clickable, not the size of the whole screen. */
    private List<AccessibilityNodeInfo> candidates(AccessibilityNodeInfo root) {
        List<AccessibilityNodeInfo> all = new ArrayList<>();
        collect(root, all, 0);
        DisplayMetrics m = metrics();
        long screen = (long) m.widthPixels * m.heightPixels;
        java.util.HashSet<AccessibilityNodeInfo> set = new java.util.HashSet<>();
        Rect r = new Rect();
        for (AccessibilityNodeInfo n : all) {
            if (!n.isVisibleToUser() || !n.isEnabled()) continue;
            if (!(n.isFocusable() || n.isClickable() || n.isLongClickable())) continue;
            n.getBoundsInScreen(r);
            if (r.width() < 8 || r.height() < 8) continue;
            if ((long) r.width() * r.height() > screen * 0.6) continue;
            set.add(n);
        }
        List<AccessibilityNodeInfo> out = new ArrayList<>();
        for (AccessibilityNodeInfo n : set) {   // keep the outer item when a card holds clickable parts
            boolean inner = false;
            AccessibilityNodeInfo p = n.getParent();
            for (int i = 0; p != null && i < 8; i++) { if (set.contains(p)) { inner = true; break; } p = p.getParent(); }
            if (!inner) out.add(n);
        }
        return out;
    }

    private static boolean inDirection(Rect cur, AccessibilityNodeInfo n, String k) {
        Rect c = new Rect(); n.getBoundsInScreen(c);
        int slop = 4;
        switch (k) {
            case "up": return c.centerY() < cur.top + slop && c.bottom <= cur.centerY();
            case "down": return c.centerY() > cur.bottom - slop && c.top >= cur.centerY();
            case "left": return c.centerX() < cur.left + slop && c.right <= cur.centerX();
            default: return c.centerX() > cur.right - slop && c.left >= cur.centerX();
        }
    }

    /** Same idea as Android's own FocusFinder: closest along the direction, lined-up items first. */
    private static AccessibilityNodeInfo best(List<AccessibilityNodeInfo> cands, Rect cur, String k) {
        AccessibilityNodeInfo best = null; double bestScore = Double.MAX_VALUE;
        Rect c = new Rect();
        boolean vertical = k.equals("up") || k.equals("down");
        for (AccessibilityNodeInfo n : cands) {
            n.getBoundsInScreen(c);
            if (c.equals(cur) || !inDirection(cur, n, k)) continue;
            double major;
            switch (k) {
                case "up": major = cur.top - c.bottom; break;
                case "down": major = c.top - cur.bottom; break;
                case "left": major = cur.left - c.right; break;
                default: major = c.left - cur.right;
            }
            major = Math.max(0, major);
            boolean beam = vertical ? (c.right > cur.left && c.left < cur.right) : (c.bottom > cur.top && c.top < cur.bottom);
            double minor = beam ? 0 : vertical ? Math.abs(c.centerX() - cur.centerX()) : Math.abs(c.centerY() - cur.centerY());
            double score = 13 * major * major + minor * minor + (beam ? 0 : 1e7);
            if (score < bestScore) { bestScore = score; best = n; }
        }
        return best;
    }

    private static AccessibilityNodeInfo nearest(List<AccessibilityNodeInfo> cands, float x, float y) {
        AccessibilityNodeInfo best = null; double bd = Double.MAX_VALUE;
        Rect r = new Rect();
        for (AccessibilityNodeInfo n : cands) {
            n.getBoundsInScreen(r);
            double dx = x < r.left ? r.left - x : x > r.right ? x - r.right : 0;
            double dy = y < r.top ? r.top - y : y > r.bottom ? y - r.bottom : 0;
            double d = dx * dx + dy * dy;
            if (d < bd) { bd = d; best = n; }
        }
        return best;
    }

    /** Scroll the list that holds the selection (or the biggest list on screen) one step toward k. */
    private boolean scrollFor(AccessibilityNodeInfo f, AccessibilityNodeInfo root, String k) {
        AccessibilityNodeInfo s = f;
        for (int i = 0; s != null && i < 15 && !s.isScrollable(); i++) s = s.getParent();
        if (s == null || !s.isScrollable()) {
            List<AccessibilityNodeInfo> all = new ArrayList<>(); collect(root, all, 0);
            Rect r = new Rect(); long big = 0; s = null;
            for (AccessibilityNodeInfo c : all) if (c.isScrollable() && c.isVisibleToUser()) {
                c.getBoundsInScreen(r); long a = (long) r.width() * r.height(); if (a > big) { big = a; s = c; }
            }
        }
        if (s == null) return false;
        AccessibilityNodeInfo.AccessibilityAction a;
        switch (k) {
            case "down": a = AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN; break;
            case "up": a = AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP; break;
            case "right": a = AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT; break;
            default: a = AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT;
        }
        if (s.performAction(a.getId())) return true;
        return s.performAction(k.equals("down") || k.equals("right") ? AccessibilityNodeInfo.ACTION_SCROLL_FORWARD : AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD);
    }

    /** Make n the selection: ask the app to focus it, bring it on screen, frame it, park the cursor on it. */
    private void select(AccessibilityNodeInfo n) {
        vfocus = n;
        boolean took = n.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
        Rect r = new Rect(); n.getBoundsInScreen(r);
        DisplayMetrics m = metrics();
        if (r.top < 0 || r.left < 0 || r.bottom > m.heightPixels || r.right > m.widthPixels) {
            n.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.getId());
            sleep(250);
        }
        vReal = took && n.refresh() && n.isFocused();
        n.getBoundsInScreen(r);
        cx = clamp(r.exactCenterX(), 0, m.widthPixels - 1);
        cy = clamp(r.exactCenterY(), 0, m.heightPixels - 1);
        showFrame(r, vReal ? 2500 : 20000);
    }

    private void flashFrame(Rect r) { showFrame(r, 800); }

    private void addFrame() {
        main.post(new Runnable() { public void run() {
            try {
                frame = new Frame(RemoteService.this);
                frameLp = new WindowManager.LayoutParams(1, 1,
                        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                        PixelFormat.TRANSLUCENT);
                frameLp.gravity = Gravity.TOP | Gravity.LEFT;
                if (Build.VERSION.SDK_INT >= 28) frameLp.layoutInDisplayCutoutMode = 1;
                frame.setVisibility(View.GONE);
                wm.addView(frame, frameLp);
            } catch (Exception ignored) { frame = null; }
        }});
    }

    private void showFrame(final Rect r, final long ms) {
        onMain(new Runnable() { public void run() {
            if (frame == null) return;
            int pad = (int) (6 * getResources().getDisplayMetrics().density);
            frameLp.x = r.left - pad; frameLp.y = r.top - pad;
            frameLp.width = r.width() + pad * 2; frameLp.height = r.height() + pad * 2;
            try { wm.updateViewLayout(frame, frameLp); } catch (Exception ignored) {}
            frame.setVisibility(View.VISIBLE);
            frame.invalidate();
            main.removeCallbacks(hideFrame);
            main.postDelayed(hideFrame, ms);
            if (cursor != null) { main.removeCallbacks(hideCursor); cursor.setVisibility(View.GONE); }
        }});
    }

    // ----- cursor / gestures
    DisplayMetrics metrics() { DisplayMetrics m = new DisplayMetrics(); wm.getDefaultDisplay().getRealMetrics(m); return m; }
    float cursorX() { if (cx < 0) centerCursorPos(); return cx; }
    float cursorY() { if (cy < 0) centerCursorPos(); return cy; }
    void centerCursorPos() { DisplayMetrics m = metrics(); cx = m.widthPixels / 2f; cy = m.heightPixels / 2f; }
    void centerCursor() { centerCursorPos(); showCursor(); }

    private void addCursor() {
        main.post(new Runnable() { public void run() {
            try {
                cursor = new Cursor(RemoteService.this);
                int size = (int) (36 * getResources().getDisplayMetrics().density);
                cursorLp = new WindowManager.LayoutParams(size, size,
                        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                        PixelFormat.TRANSLUCENT);
                cursorLp.gravity = Gravity.TOP | Gravity.LEFT;
                if (Build.VERSION.SDK_INT >= 28) cursorLp.layoutInDisplayCutoutMode = 1;   // SHORT_EDGES: same coordinates as taps
                cursor.setVisibility(View.GONE);
                wm.addView(cursor, cursorLp);
            } catch (Exception ignored) { cursor = null; }
        }});
    }

    private void moveCursor(final float dx, final float dy) {
        onMain(new Runnable() { public void run() {
            DisplayMetrics m = metrics();
            if (cx < 0) centerCursorPos();
            cx = Math.max(0, Math.min(m.widthPixels - 1, cx + dx));
            cy = Math.max(0, Math.min(m.heightPixels - 1, cy + dy));
            showCursor();
        }});
    }

    private void showCursor() {
        if (cursor == null) return;
        cursorLp.x = (int) cx - cursorLp.width / 2; cursorLp.y = (int) cy - cursorLp.height / 2;
        try { wm.updateViewLayout(cursor, cursorLp); } catch (Exception ignored) {}
        cursor.setVisibility(View.VISIBLE);
        main.removeCallbacks(hideCursor);
        main.postDelayed(hideCursor, 6000);
    }

    private String tapAt(float x, float y, long ms) {
        Path p = new Path();
        p.moveTo(x, y);
        if (gesture(p, ms)) return "ok";
        // Pressing the item under the cursor is instant; a debugging tap starts a program on the TV
        // (about half a second), so it is only used where no small clickable item is under the cursor.
        if (pressNodeAt(x, y, ms >= 500)) return "ok";
        if (adb.ready()) {
            int ix = Math.round(x), iy = Math.round(y);
            adb.run(ms >= 500 ? "input swipe " + ix + " " + iy + " " + ix + " " + iy + " " + ms : "input tap " + ix + " " + iy);
            return "ok";
        }
        // Some TVs refuse injected touches: press the on-screen item under the point instead.
        AccessibilityNodeInfo n = nodeAt((int) x, (int) y, false);
        if (n == null) return "err nothing under cursor";
        int act = ms >= 500 ? AccessibilityNodeInfo.ACTION_LONG_CLICK : AccessibilityNodeInfo.ACTION_CLICK;
        for (AccessibilityNodeInfo t = n; t != null; t = t.getParent()) {
            if ((act == AccessibilityNodeInfo.ACTION_CLICK ? t.isClickable() : t.isLongClickable()) && t.performAction(act)) return "ok";
        }
        n.performAction(AccessibilityNodeInfo.ACTION_FOCUS);   // last resort: focus it, then press OK
        if (Build.VERSION.SDK_INT < 33) return realKey(23, true) ? "ok" : "err click refused";
        return performGlobalAction(20) ? "ok" : "err click refused";
    }

    /**
     * Clicks (or long-clicks) the clickable item under (x,y). Gives up on items bigger than half the
     * screen (a video surface, a whole page), where a real tap is the safer match for what the user means.
     */
    private boolean pressNodeAt(float x, float y, boolean longPress) {
        AccessibilityNodeInfo n = nodeAt((int) x, (int) y, false);
        if (n == null) return false;
        DisplayMetrics m = metrics();
        long screen = (long) m.widthPixels * m.heightPixels;
        Rect r = new Rect();
        for (AccessibilityNodeInfo t = n; t != null; t = t.getParent()) {
            if (!(longPress ? t.isLongClickable() : t.isClickable()) || !t.isEnabled()) continue;
            t.getBoundsInScreen(r);
            if ((long) r.width() * r.height() * 2 > screen) return false;
            return t.performAction(longPress ? AccessibilityNodeInfo.ACTION_LONG_CLICK : AccessibilityNodeInfo.ACTION_CLICK);
        }
        return false;
    }

    /** Smallest visible node whose bounds hold (x,y), across all windows; scrollableOnly picks scroll containers. */
    private AccessibilityNodeInfo nodeAt(int x, int y, boolean scrollableOnly) {
        List<AccessibilityNodeInfo> roots = new ArrayList<>();
        try { for (android.view.accessibility.AccessibilityWindowInfo w : getWindows()) if (w.getRoot() != null) roots.add(w.getRoot()); } catch (Exception ignored) {}
        if (roots.isEmpty() && getRootInActiveWindow() != null) roots.add(getRootInActiveWindow());
        AccessibilityNodeInfo best = null; long bestArea = Long.MAX_VALUE;
        Rect r = new Rect();
        for (AccessibilityNodeInfo root : roots) {
            List<AccessibilityNodeInfo> all = new ArrayList<>();
            collect(root, all, 0);
            for (AccessibilityNodeInfo n : all) {
                if (!n.isVisibleToUser() || (scrollableOnly && !n.isScrollable())) continue;
                if (n.getPackageName() != null && getPackageName().contentEquals(n.getPackageName())) continue;   // our cursor
                n.getBoundsInScreen(r);
                if (!r.contains(x, y)) continue;
                long area = (long) r.width() * r.height();
                if (area > 0 && area < bestArea) { bestArea = area; best = n; }
            }
        }
        return best;
    }

    /** Scroll fallback: accessibility scroll action on the container under the point, else D-pad. */
    private String scrollAction(int x, int y, String dir) {
        AccessibilityNodeInfo n = nodeAt(x, y, true);
        if (n == null) {   // no container under the cursor: take the biggest scrollable on screen
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root != null) {
                List<AccessibilityNodeInfo> all = new ArrayList<>(); collect(root, all, 0);
                Rect r = new Rect(); long big = 0;
                for (AccessibilityNodeInfo c : all) if (c.isScrollable() && c.isVisibleToUser()) {
                    c.getBoundsInScreen(r); long a = (long) r.width() * r.height(); if (a > big) { big = a; n = c; }
                }
            }
        }
        if (n != null) {
            AccessibilityNodeInfo.AccessibilityAction a;
            switch (dir) {
                case "down": a = AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN; break;
                case "up": a = AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP; break;
                case "right": a = AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT; break;
                default: a = AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT;
            }
            if (n.performAction(a.getId())) return "ok";
            int simple = dir.equals("down") || dir.equals("right") ? AccessibilityNodeInfo.ACTION_SCROLL_FORWARD : AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD;
            if (n.performAction(simple)) return "ok";
        }
        if (Build.VERSION.SDK_INT < 33) { String r = "ok"; for (int i = 0; i < 3; i++) r = key(dir); return r; }
        int key = dir.equals("down") ? 17 : dir.equals("up") ? 16 : dir.equals("right") ? 19 : 18;
        boolean ok = true;
        for (int i = 0; i < 3; i++) ok &= performGlobalAction(key);
        return ok ? "ok" : "err scroll refused";
    }

    private String scroll(float dx, float dy) {
        DisplayMetrics m = metrics();
        float x = cx < 0 ? m.widthPixels / 2f : cx, y = cy < 0 ? m.heightPixels / 2f : cy;
        // finger moves opposite to content: dy>0 means "scroll content down" (finger up)
        float ex = clamp(x - dx, 1, m.widthPixels - 2), ey = clamp(y - dy, 1, m.heightPixels - 2);
        Path p = new Path(); p.moveTo(x, y); p.lineTo(ex, ey);
        if (gesture(p, 250)) return "ok";
        if (adb.ready()) { adb.run("input swipe " + Math.round(x) + " " + Math.round(y) + " " + Math.round(ex) + " " + Math.round(ey) + " 250"); return "ok"; }
        String dir = Math.abs(dy) >= Math.abs(dx) ? (dy > 0 ? "down" : "up") : (dx > 0 ? "right" : "left");
        return scrollAction((int) x, (int) y, dir);
    }

    private String swipeDir(String d) {
        DisplayMetrics m = metrics();
        float w = m.widthPixels, h = m.heightPixels;
        Path p = new Path();
        switch (d) {   // direction the content moves toward the viewer's intent: "down" = see lower content
            case "down": p.moveTo(w / 2, h * 0.75f); p.lineTo(w / 2, h * 0.25f); break;
            case "up": p.moveTo(w / 2, h * 0.25f); p.lineTo(w / 2, h * 0.75f); break;
            case "right": p.moveTo(w * 0.8f, h / 2); p.lineTo(w * 0.2f, h / 2); break;
            case "left": p.moveTo(w * 0.2f, h / 2); p.lineTo(w * 0.8f, h / 2); break;
            default: return "err direction";
        }
        if (gesture(p, 300)) return "ok";
        if (adb.ready()) {
            int cx2 = (int) (w / 2), cy2 = (int) (h / 2), dx = (int) (w * 0.3f), dy = (int) (h * 0.25f);
            int[] e = d.equals("down") ? new int[]{cx2, cy2 + dy, cx2, cy2 - dy} : d.equals("up") ? new int[]{cx2, cy2 - dy, cx2, cy2 + dy}
                    : d.equals("right") ? new int[]{cx2 + dx, cy2, cx2 - dx, cy2} : new int[]{cx2 - dx, cy2, cx2 + dx, cy2};
            adb.run("input swipe " + e[0] + " " + e[1] + " " + e[2] + " " + e[3] + " 300");
            return "ok";
        }
        return scrollAction((int) (w / 2), (int) (h / 2), d);
    }

    static float clamp(float v, float lo, float hi) { return Math.max(lo, Math.min(hi, v)); }

    private volatile boolean gestureSilent;

    private boolean gesture(Path p, long ms) {
        if (gestureSilent) return false;
        GestureDescription g = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(p, 0, Math.max(1, ms))).build();
        final boolean[] ok = {false};
        final CountDownLatch done = new CountDownLatch(1);
        boolean sent = dispatchGesture(g, new GestureResultCallback() {
            @Override public void onCompleted(GestureDescription d) { ok[0] = true; done.countDown(); }
            @Override public void onCancelled(GestureDescription d) { done.countDown(); }
        }, main);
        if (!sent) return false;
        boolean answered = false;
        try { answered = done.await(ms + 1500, TimeUnit.MILLISECONDS); } catch (InterruptedException ignored) {}
        if (!answered) gestureSilent = true;   // this TV takes gestures but never runs them: stop waiting on them
        return ok[0];
    }

    // ----- text
    private AccessibilityNodeInfo focusedEditable() {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return null;
        AccessibilityNodeInfo f = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        if (f != null && f.isEditable()) return f;
        // no focused field: take the first editable field on screen
        List<AccessibilityNodeInfo> all = new ArrayList<>();
        collect(root, all, 0);
        for (AccessibilityNodeInfo n : all) if (n.isEditable() && n.isVisibleToUser()) return n;
        return null;
    }

    private String setText(String s, boolean append) {
        AccessibilityNodeInfo n = focusedEditable();
        if (n == null) return KeyIme.text(s, append) ? "ok" : "err no text field";   // fields some apps hide
        if (!n.isFocused()) n.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        String cur = currentText(n);
        Bundle b = new Bundle();
        b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, append ? cur + s : s);
        return n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b) ? "ok" : "err set text refused";
    }

    private static String currentText(AccessibilityNodeInfo n) {
        CharSequence t = n.getText();
        if (t == null) return "";
        if (n.isShowingHintText()) return "";
        return t.toString();
    }

    private String backspace() {
        AccessibilityNodeInfo n = focusedEditable();
        if (n == null) return KeyIme.key(67) ? "ok" : "err no text field";
        String cur = currentText(n);
        if (cur.isEmpty()) return "ok";
        int cut = cur.offsetByCodePoints(cur.length(), -1);
        Bundle b = new Bundle();
        b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, cur.substring(0, cut));
        return n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b) ? "ok" : "err";
    }

    private String enter() {
        AccessibilityNodeInfo n = focusedEditable();
        if (n != null && Build.VERSION.SDK_INT >= 30
                && n.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId())) return "ok";
        if (Build.VERSION.SDK_INT < 33) return realKey(n != null ? 66 : 23, true) ? "ok" : key("ok");
        return performGlobalAction(20) ? "ok" : "err";   // fall back to D-pad center
    }

    // ----- audio
    private String volume(String d) {
        AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
        int dir;
        switch (d) {
            case "up": dir = AudioManager.ADJUST_RAISE; break;
            case "down": dir = AudioManager.ADJUST_LOWER; break;
            case "mute": dir = AudioManager.ADJUST_TOGGLE_MUTE; break;
            default: return "err";
        }
        am.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, AudioManager.FLAG_SHOW_UI);
        return "ok";
    }

    private String media(String k) {
        int code;
        switch (k) {
            case "playpause": code = KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE; break;
            case "play": code = KeyEvent.KEYCODE_MEDIA_PLAY; break;
            case "pause": code = KeyEvent.KEYCODE_MEDIA_PAUSE; break;
            case "next": code = KeyEvent.KEYCODE_MEDIA_NEXT; break;
            case "prev": code = KeyEvent.KEYCODE_MEDIA_PREVIOUS; break;
            case "stop": code = KeyEvent.KEYCODE_MEDIA_STOP; break;
            case "ff": code = KeyEvent.KEYCODE_MEDIA_FAST_FORWARD; break;
            case "rew": code = KeyEvent.KEYCODE_MEDIA_REWIND; break;
            default: return "err";
        }
        AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
        am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, code));
        am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, code));
        return "ok";
    }

    // ----- apps
    private String launch(String pkg) {
        Intent i = getPackageManager().getLaunchIntentForPackage(pkg);
        if (i == null) i = getPackageManager().getLeanbackLaunchIntentForPackage(pkg);
        if (i == null) return "err not installed: " + pkg;
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        startActivity(i);
        return "ok";
    }

    // ----- SmartTube buttons
    /** Package of the app in front ("" when unknown). */
    private String frontPackage() {
        try {
            AccessibilityNodeInfo r = getRootInActiveWindow();
            if (r != null && r.getPackageName() != null) return r.getPackageName().toString();
            for (android.view.accessibility.AccessibilityWindowInfo w : getWindows()) {
                if (w.getType() != android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION) continue;
                AccessibilityNodeInfo wr = w.getRoot();
                if (wr != null && wr.getPackageName() != null) return wr.getPackageName().toString();
            }
        } catch (Exception ignored) {}
        return "";
    }

    static boolean isTube(String pkg) { for (String t : TUBES) if (t.equals(pkg)) return true; return false; }

    /**
     * "tube slower|faster|chapter|chapter force" while SmartTube is in front.
     * slower/faster press the number keys 1/3 (SmartTube: 일반 > 키 다시 매핑 > "Numbers 3/1 -> Speed Up/Down").
     * chapter presses Up (SmartTube: 일반 > 키 다시 매핑 > "위쪽 버튼으로 다음 에피소드"); SmartTube jumps to the
     * video's end when it has no chapters, so without "force" it first looks for the 챕터 row and asks back.
     */
    private String tube(String arg) {
        String pkg = frontPackage();
        if (!isTube(pkg)) return "err 스마트튜브가 앞에 떠 있지 않아요";
        String a = arg.trim().toLowerCase(Locale.ROOT);
        if (a.equals("slower") || a.equals("faster")) {
            int code = a.equals("faster") ? KeyEvent.KEYCODE_3 : KeyEvent.KEYCODE_1;
            if (Build.VERSION.SDK_INT < 33 && KeyIme.key(code)) return "ok";
            if (adb != null && adb.ready()) { adb.run("input keyevent " + code); return "ok"; }
            if (Build.VERSION.SDK_INT < 33 && atv != null && atv.ready() && atv.key(code)) return "ok";
            return Build.VERSION.SDK_INT >= 33
                    ? "err 이 기기(안드로이드 13 이상)는 숫자 키를 보낼 수 없어 속도를 못 바꿔요"
                    : "err TV 키보드를 '플립TV 키 입력'으로 바꿔야 속도를 바꿀 수 있어요";
        }
        if (a.equals("chapter") || a.equals("chapter force")) {
            if (!a.endsWith("force") && !hasChapters()) return "ask 이 영상에서 챕터를 못 찾았어요";
            return key("up");
        }
        return "err unknown tube action";
    }

    /** True when SmartTube's player shows a 챕터 (Chapters) row or chapter list anywhere in its windows. */
    private boolean hasChapters() {
        List<AccessibilityNodeInfo> roots = new ArrayList<>();
        try { for (android.view.accessibility.AccessibilityWindowInfo w : getWindows()) if (w.getRoot() != null) roots.add(w.getRoot()); } catch (Exception ignored) {}
        if (roots.isEmpty() && getRootInActiveWindow() != null) roots.add(getRootInActiveWindow());
        for (AccessibilityNodeInfo r : roots) {
            if (r.getPackageName() == null || !isTube(r.getPackageName().toString())) continue;
            if (chapterNode(r, 0, new int[]{0})) return true;
        }
        return false;
    }

    /** Walks SmartTube's screen (up to 800 items) for a label that reads exactly 챕터 / Chapters. */
    private static boolean chapterNode(AccessibilityNodeInfo n, int depth, int[] seen) {
        if (n == null || depth > 40 || ++seen[0] > 800) return false;
        CharSequence t = n.getText();
        if (t != null) { String x = t.toString().trim(); if (x.equals("챕터") || x.equalsIgnoreCase("Chapters")) return true; }
        for (int i = 0; i < n.getChildCount(); i++) if (chapterNode(n.getChild(i), depth + 1, seen)) return true;
        return false;
    }

    /** SmartTube builds, newest first (same list the 단지 app uses). Their start screen takes youtube://search. */
    static final String[] TUBES = {"org.smarttube.stable", "org.smarttube.beta", "app.smarttube.fdroid",
            "com.teamsmart.videomanager.tv", "com.liskovsoft.smarttubetv.beta", "com.liskovsoft.smarttubetv"};
    static final String TUBE_DOOR = "com.liskovsoft.smartyoutubetv2.tv.ui.main.SplashActivity";
    static final String[] YOUTUBES = {"com.google.android.youtube.tv", "com.google.android.youtube"};

    /**
     * "youtube <words>": finds the words in SmartTube and plays the first video ("틀어 줘").
     * "ytsearch <words>": the same search, stopping at the results ("찾아 줘").
     * Without SmartTube the official YouTube app shows the results (it can't be told to play);
     * with neither, the reply says so instead of opening a web browser.
     */
    private String youtube(String q, boolean play) {
        if (q.isEmpty()) return "err 무엇을 찾을지 비어 있어요";
        PackageManager pm = getPackageManager();
        Uri u = Uri.parse("youtube://search?query=" + Uri.encode(q) + (play ? "&method=play" : ""));
        for (String pkg : TUBES) {
            if (!installed(pm, pkg)) continue;
            Intent door = new Intent(Intent.ACTION_VIEW, u).setComponent(new android.content.ComponentName(pkg, TUBE_DOOR));
            Intent any = new Intent(Intent.ACTION_VIEW, u).setPackage(pkg);
            for (Intent i : new Intent[]{door, any}) {
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                try { startActivity(i); return "ok smarttube"; } catch (ActivityNotFoundException | SecurityException ignored) {}
            }
        }
        for (String pkg : YOUTUBES) {
            if (!installed(pm, pkg)) continue;
            Intent i = new Intent(Intent.ACTION_SEARCH).setPackage(pkg).putExtra("query", q).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try { startActivity(i); return "ok youtube search"; } catch (ActivityNotFoundException | SecurityException ignored) {}
        }
        return "err 스마트튜브와 유튜브 앱이 둘 다 없어요";
    }

    private static boolean installed(PackageManager pm, String pkg) {
        try { pm.getPackageInfo(pkg, 0); return true; } catch (PackageManager.NameNotFoundException e) { return false; }
    }

    private String openUrl(String u) {
        Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(u));
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try { startActivity(i); return "ok"; } catch (ActivityNotFoundException e) { return "err no app for url"; }
    }

    private String apps() {
        PackageManager pm = getPackageManager();
        Intent q = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> list = pm.queryIntentActivities(q, 0);
        StringBuilder sb = new StringBuilder();
        java.util.HashSet<String> seen = new java.util.HashSet<>();
        for (ResolveInfo r : list) {
            String pkg = r.activityInfo.packageName;
            if (!seen.add(pkg) || pkg.equals(getPackageName())) continue;
            String label = String.valueOf(r.loadLabel(pm)).replace('\t', ' ').replace('\n', ' ');
            sb.append(label).append('\t').append(pkg).append('\n');
        }
        return sb.append("end").toString();
    }

    // ----- screen reading
    private void collect(AccessibilityNodeInfo n, List<AccessibilityNodeInfo> out, int depth) {
        if (n == null || depth > 40 || out.size() > 1500) return;
        out.add(n);
        for (int i = 0; i < n.getChildCount(); i++) collect(n.getChild(i), out, depth + 1);
    }

    private static String label(AccessibilityNodeInfo n) {
        CharSequence t = n.getText();
        if (t == null || t.length() == 0) t = n.getContentDescription();
        if (t == null) return "";
        return t.toString().replace('\n', ' ').replace('\t', ' ').trim();
    }

    private String screen() {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return "app: ?\nend";
        List<AccessibilityNodeInfo> all = new ArrayList<>();
        collect(root, all, 0);
        final List<Object[]> rows = new ArrayList<>();
        Rect r = new Rect();
        for (AccessibilityNodeInfo n : all) {
            String l = label(n);
            if (l.isEmpty() || !n.isVisibleToUser()) continue;
            n.getBoundsInScreen(r);
            boolean click = n.isClickable() || clickableParent(n) != null;
            if (l.length() > 80) l = l.substring(0, 80) + "…";
            rows.add(new Object[]{r.top, r.left, (click ? "[c] " : "") + (n.isEditable() ? "[입력칸] " : "") + (n.isFocused() ? "[선택됨] " : "") + l});
        }
        Collections.sort(rows, new Comparator<Object[]>() { public int compare(Object[] a, Object[] b) {
            int c = Integer.compare((Integer) a[0], (Integer) b[0]);
            return c != 0 ? c : Integer.compare((Integer) a[1], (Integer) b[1]);
        }});
        StringBuilder sb = new StringBuilder("app: ").append(root.getPackageName()).append('\n');
        int count = 0;
        for (Object[] row : rows) { if (count++ >= 70) break; sb.append(row[2]).append('\n'); }
        return sb.append("end").toString();
    }

    private static AccessibilityNodeInfo clickableParent(AccessibilityNodeInfo n) {
        AccessibilityNodeInfo p = n.getParent();
        for (int i = 0; p != null && i < 6; i++) { if (p.isClickable()) return p; p = p.getParent(); }
        return null;
    }

    private boolean clickNode(AccessibilityNodeInfo n) {
        AccessibilityNodeInfo target = n.isClickable() ? n : clickableParent(n);
        if (target != null && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true;
        Rect r = new Rect();
        n.getBoundsInScreen(r);
        return tapAt(r.exactCenterX(), r.exactCenterY(), 60).equals("ok");
    }

    private String clickText(String want) {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return "err no window";
        String w = want.toLowerCase(Locale.ROOT).trim();
        List<AccessibilityNodeInfo> all = new ArrayList<>();
        collect(root, all, 0);
        AccessibilityNodeInfo best = null;
        for (AccessibilityNodeInfo n : all) {        // exact match first, then contains
            if (n.isVisibleToUser() && label(n).toLowerCase(Locale.ROOT).equals(w)) { best = n; break; }
        }
        if (best == null) for (AccessibilityNodeInfo n : all) {
            if (n.isVisibleToUser() && label(n).toLowerCase(Locale.ROOT).contains(w)) { best = n; break; }
        }
        if (best == null) return "err not found: " + want;
        return clickNode(best) ? "ok" : "err click failed";
    }

    // ---------------------------------------------------------------- utils
    private void onMain(final Runnable r) {
        if (Looper.myLooper() == Looper.getMainLooper()) { r.run(); return; }
        final CountDownLatch l = new CountDownLatch(1);
        main.post(new Runnable() { public void run() { try { r.run(); } finally { l.countDown(); } } });
        try { l.await(2, TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
    }

    private void toast(final String s) {
        main.post(new Runnable() { public void run() { Toast.makeText(RemoteService.this, s, Toast.LENGTH_SHORT).show(); } });
    }

    private static void sleep(long ms) { try { Thread.sleep(ms); } catch (InterruptedException ignored) {} }

    /** Yellow rounded frame drawn around the selected item on Android 12 and older. */
    static class Frame extends View {
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        final float d;
        Frame(Context c) {
            super(c);
            d = c.getResources().getDisplayMetrics().density;
            p.setStyle(Paint.Style.STROKE); p.setColor(0xFFFFC107); p.setStrokeWidth(4 * d);
            p.setShadowLayer(6, 0, 0, 0xFF000000);
            setLayerType(LAYER_TYPE_SOFTWARE, null);
        }
        @Override protected void onDraw(Canvas c) {
            float h = 3 * d;
            c.drawRoundRect(h, h, getWidth() - h, getHeight() - h, 10 * d, 10 * d, p);
        }
    }

    /** A simple ring-and-dot mouse pointer. */
    static class Cursor extends View {
        final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG), dot = new Paint(Paint.ANTI_ALIAS_FLAG);
        Cursor(Context c) {
            super(c);
            ring.setStyle(Paint.Style.STROKE); ring.setColor(0xFFFFFFFF);
            ring.setStrokeWidth(4 * c.getResources().getDisplayMetrics().density);
            ring.setShadowLayer(6, 0, 0, 0xFF000000);
            dot.setColor(0xFFFFC107);
            setLayerType(LAYER_TYPE_SOFTWARE, null);
        }
        @Override protected void onDraw(Canvas c) {
            float r = getWidth() / 2f;
            c.drawCircle(r, r, r * 0.6f, ring);
            c.drawCircle(r, r, r * 0.2f, dot);
        }
    }
}
