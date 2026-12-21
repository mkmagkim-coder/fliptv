package com.fliptv.remote;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.Handler;
import android.os.Looper;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

/** Laptop-style touchpad: drag moves the TV cursor, tap clicks, hold long-clicks, two fingers scroll. */
public class Touchpad extends View {
    static final float SPEED = 2.6f;     // TV pixels per finger pixel
    private final Conn conn;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final Paint hint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float lastX, lastY, downX, downY, scrollAccY, scrollAccX;
    private long downAt;
    private boolean moved, twoFinger, longFired;
    private final Runnable longPress = new Runnable() { public void run() {
        if (!moved && !twoFinger) { longFired = true; performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); conn.send("longclick"); }
    }};

    public Touchpad(Context c, Conn conn) {
        super(c);
        this.conn = conn;
        hint.setColor(Color.argb(90, 255, 255, 255));
        hint.setTextAlign(Paint.Align.CENTER);
        hint.setTextSize(14 * c.getResources().getDisplayMetrics().scaledDensity);
    }

    @Override protected void onDraw(Canvas c) {
        c.drawText("터치패드", getWidth() / 2f, getHeight() / 2f, hint);
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        getParent().requestDisallowInterceptTouchEvent(true);   // keep the page from scrolling
        float slop = 10 * getResources().getDisplayMetrics().density;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                lastX = downX = e.getX(); lastY = downY = e.getY();
                downAt = System.currentTimeMillis();
                moved = false; twoFinger = false; longFired = false; scrollAccX = scrollAccY = 0;
                h.postDelayed(longPress, 600);
                return true;
            case MotionEvent.ACTION_POINTER_DOWN:
                twoFinger = true; h.removeCallbacks(longPress);
                lastX = avgX(e); lastY = avgY(e);
                return true;
            case MotionEvent.ACTION_MOVE: {
                float x = twoFinger ? avgX(e) : e.getX(), y = twoFinger ? avgY(e) : e.getY();
                float dx = x - lastX, dy = y - lastY;
                if (Math.abs(x - downX) > slop || Math.abs(y - downY) > slop) { moved = true; h.removeCallbacks(longPress); }
                if (twoFinger) {
                    scrollAccX += dx; scrollAccY += dy;
                    float step = 40 * getResources().getDisplayMetrics().density;
                    if (Math.abs(scrollAccY) > step || Math.abs(scrollAccX) > step) {
                        // finger down = content down (natural scrolling)
                        conn.send("scroll " + Math.round(-scrollAccX * 4) + " " + Math.round(-scrollAccY * 4));
                        scrollAccX = scrollAccY = 0;
                    }
                } else if (moved) {
                    conn.mouse(dx * SPEED, dy * SPEED);
                }
                lastX = x; lastY = y;
                return true;
            }
            case MotionEvent.ACTION_POINTER_UP:
                lastX = e.getX(e.getActionIndex() == 0 ? 1 : 0); lastY = e.getY(e.getActionIndex() == 0 ? 1 : 0);
                return true;
            case MotionEvent.ACTION_UP:
                h.removeCallbacks(longPress);
                if (!moved && !twoFinger && !longFired && System.currentTimeMillis() - downAt < 400) {
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                    conn.send("click");
                }
                return true;
            case MotionEvent.ACTION_CANCEL:
                h.removeCallbacks(longPress);
                return true;
        }
        return true;
    }

    private static float avgX(MotionEvent e) { float s = 0; for (int i = 0; i < e.getPointerCount(); i++) s += e.getX(i); return s / e.getPointerCount(); }
    private static float avgY(MotionEvent e) { float s = 0; for (int i = 0; i < e.getPointerCount(); i++) s += e.getY(i); return s / e.getPointerCount(); }
}
