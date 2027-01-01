package com.fliptv.remote;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Vibrator;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.widget.Toast;

/**
 * A small remote that floats over other apps (the same way as 찰떡's bubble: a foreground service that adds a
 * TYPE_APPLICATION_OVERLAY window, drag to move, snap to the nearest side and keep the spot).
 * Tap opens the full remote. Long-press, or dragging it onto the X at the bottom, turns it off;
 * the remote's settings turn it on again. The dot shows whether the remote is connected to the TV.
 */
public class Bubble extends Service {
    static final String PREF = "bubble", STOP = "com.fliptv.remote.BUBBLE_OFF";
    static final int STATE_OFF = 0, STATE_ON = 1, STATE_UNKNOWN = 2;

    private static Bubble live;
    private static volatile int state = STATE_UNKNOWN;
    private static volatile boolean appInFront;

    private final Handler main = new Handler(Looper.getMainLooper());
    private WindowManager wm;
    private Face face;
    private Target target;
    private WindowManager.LayoutParams lp, tp;
    private SharedPreferences prefs;
    private float sx, sy;
    private int ox, oy;
    private boolean moving, held, overTarget;
    private final Runnable hold = new Runnable() { public void run() { held = true; off(true); } };
    /** Like 찰떡's bubble: after 3.2 s untouched it shrinks to 45 % toward the screen edge (the touch area stays full size). */
    static final float IDLE_SCALE = 0.45f;
    static final long SHRINK_AFTER_MS = 3200;
    private final Runnable shrink = new Runnable() { public void run() { if (face != null && !moving) size(IDLE_SCALE, 260); } };

    // ------------------------------------------------------------------ called by the remote screen
    static boolean allowed(Context c) { return Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(c); }
    static boolean wanted(Context c) { return c.getSharedPreferences("remote", MODE_PRIVATE).getBoolean(PREF, false); }

    /** Start the bubble if it is turned on and allowed; it stays hidden while the full remote is on screen. */
    static void sync(Context c) {
        if (!wanted(c) || !allowed(c)) return;
        Intent i = new Intent(c, Bubble.class);
        try {
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i); else c.startService(i);
        } catch (RuntimeException ignored) {}
    }

    static void setOn(Context c, boolean on) {
        c.getSharedPreferences("remote", MODE_PRIVATE).edit().putBoolean(PREF, on).apply();
        if (on) sync(c);
        else try { c.stopService(new Intent(c, Bubble.class)); } catch (RuntimeException ignored) {}
    }

    static void front(boolean inFront) {
        appInFront = inFront;
        final Bubble b = live;
        if (b != null) b.main.post(new Runnable() { public void run() { b.show(); } });
    }

    static void status(int s) {
        state = s;
        final Bubble b = live;
        if (b != null) b.main.post(new Runnable() { public void run() { if (b.face != null) b.face.invalidate(); } });
    }

    // ------------------------------------------------------------------ service
    @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent i, int flags, int id) {
        // always first: a service started with startForegroundService must call this even when it stops at once
        try { startForeground(71, notification()); } catch (RuntimeException ignored) {}
        if (i != null && STOP.equals(i.getAction())) { off(false); return START_NOT_STICKY; }
        if (!allowed(this) || !wanted(this)) { stopForeground(true); stopSelf(); return START_NOT_STICKY; }
        if (face == null) {
            try { add(); } catch (RuntimeException e) { stopSelf(); return START_NOT_STICKY; }
        }
        live = this;
        show();
        return START_STICKY;
    }

    @Override public void onDestroy() {
        if (live == this) live = null;
        main.removeCallbacksAndMessages(null);
        hideTarget();
        if (face != null) try { wm.removeViewImmediate(face); } catch (RuntimeException ignored) {}
        face = null;
        super.onDestroy();
    }

    private Notification notification() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel("bubble", "리모컨 버블", NotificationManager.IMPORTANCE_MIN);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
            b = new Notification.Builder(this, "bubble");
        } else b = new Notification.Builder(this);
        PendingIntent open = PendingIntent.getActivity(this, 1, new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 2, new Intent(this, Bubble.class).setAction(STOP), PendingIntent.FLAG_IMMUTABLE);
        int icon = getApplicationInfo().icon != 0 ? getApplicationInfo().icon : android.R.drawable.sym_def_app_icon;
        return b.setSmallIcon(icon).setContentTitle("플립 리모컨 버블")
                .setContentText("버블을 누르면 리모컨이 열려요").setContentIntent(open).setOngoing(true)
                .addAction(new Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this, icon), "버블 끄기", stop).build()).build();
    }

    // ------------------------------------------------------------------ window
    private int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private static int overlayType() {
        return Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY : WindowManager.LayoutParams.TYPE_PHONE;
    }

    /** room the bubble can move in: [maxX, maxY] */
    private int[] room() {
        DisplayMetrics m = getResources().getDisplayMetrics();
        return new int[]{Math.max(0, m.widthPixels - lp.width), Math.max(0, m.heightPixels - lp.height)};
    }

    private void add() {
        wm = getSystemService(WindowManager.class);
        prefs = getSharedPreferences("remote", MODE_PRIVATE);
        face = new Face(this);
        face.setContentDescription("플립 리모컨 열기");
        int size = dp(64);
        lp = new WindowManager.LayoutParams(size, size, overlayType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.LEFT;
        lp.setTitle("플립 리모컨 버블");
        place();
        pivot();
        face.setOnTouchListener(new View.OnTouchListener() { public boolean onTouch(View v, MotionEvent e) { return touch(e); } });
        wm.addView(face, lp);
        rest();
    }

    /** First time: bottom-left, where the user wanted it. After that: the side and height they last left it at. */
    private void place() {
        int[] r = room();
        boolean left = prefs.getFloat("bubble_x", 0f) < .5f;
        lp.x = left ? 0 : r[0];
        lp.y = Math.round(r[1] * prefs.getFloat("bubble_y", 0.80f));
        face.left = left;
    }

    private void show() {
        if (face == null) return;
        boolean was = face.getVisibility() == View.VISIBLE;
        face.setVisibility(appInFront ? View.GONE : View.VISIBLE);
        if (appInFront) { hideTarget(); main.removeCallbacks(shrink); }
        else if (!was) {   // just came back after the remote closed: full size for a moment, then small
            face.animate().cancel(); face.setScaleX(1f); face.setScaleY(1f); rest();
        }
    }

    private void rest() { main.removeCallbacks(shrink); main.postDelayed(shrink, SHRINK_AFTER_MS); }

    private void size(float scale, long ms) {
        face.animate().cancel();
        face.animate().scaleX(scale).scaleY(scale).setDuration(ms).start();
    }

    /** Shrink toward the edge the bubble sits on, so the small bubble stays tucked at the side. */
    private void pivot() {
        face.setPivotX(face.left ? dp(3) : lp.width - dp(3));
        face.setPivotY(lp.height / 2f);
    }

    /** The screen turned or changed size: put the bubble back on its side at the same height share. */
    @Override public void onConfigurationChanged(android.content.res.Configuration c) {
        super.onConfigurationChanged(c);
        if (face == null || moving) return;
        place(); pivot(); update(); face.invalidate();
    }

    private boolean touch(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                sx = e.getRawX(); sy = e.getRawY(); ox = lp.x; oy = lp.y; moving = false; held = false;
                main.removeCallbacks(shrink);
                size(1f, 130); face.press(true);
                main.postDelayed(hold, ViewConfiguration.getLongPressTimeout() + 250);
                return true;
            case MotionEvent.ACTION_MOVE: {
                if (held) return true;
                float dx = e.getRawX() - sx, dy = e.getRawY() - sy;
                int slop = ViewConfiguration.get(this).getScaledTouchSlop();
                if (!moving && Math.abs(dx) <= slop && Math.abs(dy) <= slop) return true;
                if (!moving) { moving = true; main.removeCallbacks(hold); showTarget(); }
                int[] r = room();
                boolean over = overTarget(e.getRawX(), e.getRawY());
                if (over) {   // pull the bubble onto the X so it is plain that letting go turns it off
                    DisplayMetrics m = getResources().getDisplayMetrics();
                    lp.x = Math.max(0, Math.min(r[0], (m.widthPixels - lp.width) / 2));
                    lp.y = Math.max(0, Math.min(r[1], m.heightPixels - dp(56) - dp(36) - lp.height / 2));
                } else {
                    lp.x = Math.max(0, Math.min(r[0], ox + Math.round(dx)));
                    lp.y = Math.max(0, Math.min(r[1], oy + Math.round(dy)));
                }
                update();
                if (over != overTarget) { overTarget = over; if (target != null) target.hot(over); if (over) buzz(20); }
                return true;
            }
            case MotionEvent.ACTION_UP:
                main.removeCallbacks(hold);
                face.press(false);
                if (held) return true;
                if (moving) {
                    moving = false;
                    boolean drop = overTarget;
                    hideTarget();
                    if (drop) { off(true); return true; }
                    int[] r = room();
                    boolean left = lp.x * 2 < r[0];
                    lp.x = left ? 0 : r[0];
                    face.left = left; pivot(); face.invalidate();
                    update();
                    prefs.edit().putFloat("bubble_x", left ? 0f : 1f).putFloat("bubble_y", (float) lp.y / Math.max(1, r[1])).apply();
                } else open();
                rest();
                return true;
            case MotionEvent.ACTION_CANCEL:
                main.removeCallbacks(hold); face.press(false); moving = false; hideTarget(); rest();
                return true;
        }
        return true;
    }

    private void update() { try { wm.updateViewLayout(face, lp); } catch (RuntimeException ignored) {} }

    private void open() {
        buzz(12);
        try {
            startActivity(new Intent(this, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
        } catch (RuntimeException e) { Toast.makeText(this, "플립 리모컨 앱을 직접 열어 주세요", Toast.LENGTH_SHORT).show(); }
    }

    /** Turn the bubble off for good (until the remote's settings turn it on again). */
    private void off(boolean byHand) {
        if (byHand) buzz(40);
        getSharedPreferences("remote", MODE_PRIVATE).edit().putBoolean(PREF, false).apply();
        if (byHand) Toast.makeText(this, "버블을 껐어요. 리모컨 설정에서 다시 켤 수 있어요", Toast.LENGTH_LONG).show();
        stopForeground(true);
        stopSelf();
    }

    // ------------------------------------------------------------------ the X to drop it on
    private void showTarget() {
        if (target != null) return;
        target = new Target(this);
        int size = dp(72);
        tp = new WindowManager.LayoutParams(size, size, overlayType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT);
        tp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        tp.y = dp(56);
        tp.setTitle("버블 끄는 자리");
        try { wm.addView(target, tp); } catch (RuntimeException e) { target = null; }
    }

    private void hideTarget() {
        overTarget = false;
        if (target == null) return;
        try { wm.removeViewImmediate(target); } catch (RuntimeException ignored) {}
        target = null;
    }

    private boolean overTarget(float rawX, float rawY) {
        DisplayMetrics m = getResources().getDisplayMetrics();
        float cx = m.widthPixels / 2f, cy = m.heightPixels - dp(56) - dp(36);
        float dx = rawX - cx, dy = rawY - cy;
        return dx * dx + dy * dy < dp(64) * (float) dp(64);
    }

    private void buzz(long ms) {
        try { Vibrator v = getSystemService(Vibrator.class); if (v != null) v.vibrate(ms); } catch (RuntimeException ignored) {}
    }

    // ------------------------------------------------------------------ drawing
    /** The bubble: a navy circle with the app's remote drawn on it, and a dot for the TV connection. */
    static class Face extends View {
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        final RectF r = new RectF();
        boolean left = true, pressed;   // left: sits on the left edge
        int shownState = -1;   // for screenshots; -1 = live state

        Face(Context c) { super(c); }

        void press(boolean on) { pressed = on; invalidate(); }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), d = getResources().getDisplayMetrics().density;
            float rad = 26 * d * (pressed ? 0.94f : 1f), cx = w / 2f, cy = h / 2f;
            // soft shadow
            p.setStyle(Paint.Style.FILL);
            p.setColor(0x33000000); c.drawCircle(cx, cy + 2 * d, rad + 1.5f * d, p);
            p.setColor(Ui.BG); c.drawCircle(cx, cy, rad, p);
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1.5f * d); p.setColor(Ui.LINE);
            c.drawCircle(cx, cy, rad - 0.75f * d, p);
            // the remote
            p.setStyle(Paint.Style.FILL); p.setColor(0xFFEEF2FF);
            r.set(cx - 7.5f * d, cy - 15 * d, cx + 7.5f * d, cy + 15 * d);
            c.drawRoundRect(r, 7.5f * d, 7.5f * d, p);
            p.setColor(Ui.BG); c.drawCircle(cx, cy - 7.5f * d, 4.6f * d, p);
            p.setColor(Ui.ACCENT); c.drawCircle(cx, cy - 7.5f * d, 2.6f * d, p);
            p.setColor(Ui.BG);
            for (int i = 0; i < 3; i++) c.drawCircle(cx, cy + (1.5f + i * 4.5f) * d, 1.5f * d, p);
            // connection dot, on the side away from the screen edge
            int s = shownState >= 0 ? shownState : state;
            int dotColor = s == STATE_ON ? Ui.GREEN : s == STATE_OFF ? Ui.WARN : 0xFF8A93B0;
            float dx = left ? cx + rad * 0.70f : cx - rad * 0.70f, dy = cy + rad * 0.70f;
            p.setColor(Ui.BG); c.drawCircle(dx, dy, 6.5f * d, p);
            p.setColor(dotColor); c.drawCircle(dx, dy, 4.5f * d, p);
        }
    }

    /** The place to drop the bubble to turn it off. */
    static class Target extends View {
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        boolean hot;

        Target(Context c) { super(c); }

        void hot(boolean on) { hot = on; invalidate(); }

        @Override protected void onDraw(Canvas c) {
            float d = getResources().getDisplayMetrics().density, cx = getWidth() / 2f, cy = getHeight() / 2f;
            float rad = (hot ? 34 : 28) * d;
            p.setStyle(Paint.Style.FILL);
            p.setColor(hot ? 0xF2E5484D : 0xCC18213F); c.drawCircle(cx, cy, rad, p);
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(2 * d); p.setColor(hot ? 0xFFFFFFFF : 0xFF9AA6C8);
            c.drawCircle(cx, cy, rad - d, p);
            p.setStrokeWidth(3 * d); p.setStrokeCap(Paint.Cap.ROUND); p.setColor(0xFFFFFFFF);
            float k = 8 * d;
            c.drawLine(cx - k, cy - k, cx + k, cy + k, p);
            c.drawLine(cx + k, cy - k, cx - k, cy + k, p);
        }
    }
}
