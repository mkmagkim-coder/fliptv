package com.fliptv.remote;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

/** Small hand-drawn views for the remote: line icons, the search radar and the listening bars. */
final class Ui {
    private Ui() {}

    // colours from the approved design (navy + yellow)
    static final int BG = 0xFF0E1530, CARD = 0xFF18213F, CARD2 = 0xFF2A3560, LINE = 0xFF26305A;
    static final int TEXT = 0xFFE8ECF8, SUB = 0xFF9AA6C8, ICON = 0xFFC9D1EA;
    static final int ACCENT = 0xFFFFC23D, INK = 0xFF1A1400, GREEN = 0xFF5BE49B, WARN = 0xFFFF9E7A;

    /** A 24x24 line icon, scaled to the view. */
    static class Icon extends View {
        final String name;
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Path path = new Path();
        int color;

        Icon(Context c, String name, int color) {
            super(c);
            this.name = name; this.color = color;
            p.setStrokeCap(Paint.Cap.ROUND); p.setStrokeJoin(Paint.Join.ROUND);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        void setColor(int c) { color = c; invalidate(); }

        @Override protected void onDraw(Canvas c) {
            float s = Math.min(getWidth(), getHeight()) / 24f;
            c.save();
            c.translate((getWidth() - 24 * s) / 2f, (getHeight() - 24 * s) / 2f);
            c.scale(s, s);
            p.setColor(color); p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(2.2f);
            path.reset();
            switch (name) {
                case "up": line(6, 15, 12, 9, 18, 15); break;
                case "down": case "chevron": line(6, 9, 12, 15, 18, 9); break;
                case "left": line(15, 6, 9, 12, 15, 18); break;
                case "right": line(9, 6, 15, 12, 9, 18); break;
                case "back":
                    line(9, 14, 4, 9, 9, 4);
                    path.moveTo(4, 9); path.lineTo(15, 9);
                    path.arcTo(new RectF(10, 9, 20, 19), -90, 180, false);
                    path.lineTo(12, 19);
                    break;
                case "home": line(3, 11, 12, 4, 21, 11, 21, 20, 15, 20, 15, 14, 9, 14, 9, 20, 3, 20); path.close(); break;
                case "recents": path.addRoundRect(new RectF(4, 7, 20, 20), 2, 2, Path.Direction.CW); line(8, 3.5f, 16, 3.5f); break;
                case "mute": line(11, 5, 6, 9, 3, 9, 3, 15, 6, 15, 11, 19); path.close(); line(16, 9, 22, 15); line(22, 9, 16, 15); break;
                case "mic":
                    path.addRoundRect(new RectF(9, 3, 15, 14), 3, 3, Path.Direction.CW);
                    path.moveTo(5, 11); path.arcTo(new RectF(5, 4, 19, 18), 180, -180, false);
                    line(12, 18, 12, 21);
                    break;
                case "gear":
                    path.addCircle(12, 12, 3, Path.Direction.CW);
                    path.addCircle(12, 12, 7, Path.Direction.CW);
                    for (int i = 0; i < 8; i++) {
                        double a = Math.PI / 4 * i;
                        line((float) (12 + 7 * Math.cos(a)), (float) (12 + 7 * Math.sin(a)), (float) (12 + 9.6 * Math.cos(a)), (float) (12 + 9.6 * Math.sin(a)));
                    }
                    break;
                case "wifi":
                    path.addArc(new RectF(2, 6, 22, 26), 225, 90);
                    path.addArc(new RectF(6.5f, 11, 17.5f, 22), 225, 90);
                    path.addCircle(12, 19.5f, 0.6f, Path.Direction.CW);
                    break;
                case "tv": path.addRoundRect(new RectF(2, 4, 22, 17), 2, 2, Path.Direction.CW); line(8, 21, 16, 21); break;
                case "phone": path.addRoundRect(new RectF(7, 2, 17, 22), 2, 2, Path.Direction.CW); line(11, 18.5f, 13, 18.5f); break;
                case "check": p.setStrokeWidth(2.6f); line(5, 12, 10, 17, 19, 7); break;
                case "clock": path.addCircle(12, 12, 8, Path.Direction.CW); line(12, 8, 12, 12, 15, 14); break;
                case "warn": path.addCircle(12, 12, 8, Path.Direction.CW); line(12, 8, 12, 12.5f); line(12, 16, 12, 16.2f); break;
                case "play":
                    p.setStyle(Paint.Style.FILL);
                    line(6, 4, 15, 12, 6, 20); path.close();
                    path.addRoundRect(new RectF(16, 5, 19, 19), 1, 1, Path.Direction.CW);
                    break;
            }
            c.drawPath(path, p);
            c.restore();
        }

        private void line(float... xy) {
            path.moveTo(xy[0], xy[1]);
            for (int i = 2; i + 1 < xy.length; i += 2) path.lineTo(xy[i], xy[i + 1]);
        }
    }

    /** Wi-Fi badge with a ring that grows outward while searching. */
    static class Radar extends View {
        final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG), still = new Paint(Paint.ANTI_ALIAS_FLAG), badge = new Paint(Paint.ANTI_ALIAS_FLAG);
        final ValueAnimator anim = ValueAnimator.ofFloat(0.4f, 1f);
        float t = 1f;
        boolean on;
        final float d;

        Radar(Context c) {
            super(c);
            d = c.getResources().getDisplayMetrics().density;
            ring.setStyle(Paint.Style.STROKE); ring.setStrokeWidth(2 * d); ring.setColor(ACCENT);
            still.setStyle(Paint.Style.STROKE); still.setStrokeWidth(d); still.setColor(CARD2);
            badge.setColor(CARD);
            anim.setDuration(2400); anim.setRepeatCount(ValueAnimator.INFINITE);
            anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                public void onAnimationUpdate(ValueAnimator a) { t = (Float) a.getAnimatedValue(); invalidate(); }
            });
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        void start() { on = true; if (!anim.isStarted()) anim.start(); }
        void stop() { on = false; anim.cancel(); t = 1f; invalidate(); }

        @Override protected void onDraw(Canvas c) {
            float cx = getWidth() / 2f, cy = getHeight() / 2f, max = Math.min(cx, cy) - 2 * d;
            if (on) { ring.setAlpha((int) (230 * (1 - t) + 25)); c.drawCircle(cx, cy, max * t, ring); }
            c.drawCircle(cx, cy, max * 0.68f, still);
            c.drawCircle(cx, cy, 42 * d, badge);
            ring.setAlpha(255);
            c.drawCircle(cx, cy, 42 * d, ring);
        }
    }

    /** Five yellow bars that bounce while the agent works. */
    static class Bars extends View {
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        final ValueAnimator anim = ValueAnimator.ofFloat(0f, (float) (Math.PI * 2));
        float phase;
        final float d;
        static final float[] H = {28, 48, 56, 40, 24};

        Bars(Context c) {
            super(c);
            d = c.getResources().getDisplayMetrics().density;
            p.setColor(ACCENT);
            anim.setDuration(1400); anim.setRepeatCount(ValueAnimator.INFINITE);
            anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                public void onAnimationUpdate(ValueAnimator a) { phase = (Float) a.getAnimatedValue(); invalidate(); }
            });
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        void start() { if (!anim.isStarted()) anim.start(); }
        void stop() { anim.cancel(); phase = 0; invalidate(); }

        @Override protected void onDraw(Canvas c) {
            float w = 6 * d, gap = 6 * d, total = 5 * w + 4 * gap;
            float x = (getWidth() - total) / 2f, cy = getHeight() / 2f;
            boolean moving = anim.isRunning();
            for (int i = 0; i < 5; i++) {
                float k = moving ? (float) (0.6 + 0.4 * Math.sin(phase + i * 0.9)) : 1f;
                float h = H[i] * d * k;
                c.drawRoundRect(new RectF(x, cy - h / 2, x + w, cy + h / 2), w / 2, w / 2, p);
                x += w + gap;
            }
        }
    }
}
