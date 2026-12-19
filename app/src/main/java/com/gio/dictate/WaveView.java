package com.gio.dictate;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

/**
 * The banner across the top of the keyboard. While you talk it scrolls a live sound wave built
 * from the mic level. While the app is working it shows a moving pulse so you can see it is alive.
 */
final class WaveView extends View {
    static final int IDLE = 0, LIVE = 1, WORKING = 2;
    private static final int SLOTS = 160;

    private final float[] levels = new float[SLOTS]; // newest at the end
    private int count;
    private float target, shown;
    private int mode = IDLE;
    private int color = 0xFF2FBF71;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private final float dp;
    private long lastPush;

    WaveView(Context c) {
        super(c);
        dp = c.getResources().getDisplayMetrics().density;
    }

    void setMode(int m, int c) {
        if (m == LIVE && mode != LIVE) { count = 0; shown = 0; target = 0; }
        mode = m;
        color = c;
        invalidate();
    }

    /** Called from the recording thread with a 0..1 loudness for the last few milliseconds. */
    void push(float level) {
        synchronized (levels) {
            System.arraycopy(levels, 1, levels, 0, SLOTS - 1);
            levels[SLOTS - 1] = level;
            if (count < SLOTS) count++;
            target = level;
            lastPush = System.currentTimeMillis();
        }
        postInvalidate();
    }

    @Override
    protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        if (w == 0 || h == 0) return;
        float bar = 3 * dp, gap = 2.2f * dp, step = bar + gap, mid = h / 2f;
        float maxH = h * 0.92f, minH = 2.5f * dp;
        int n = (int) (w / step);
        float left = (w - n * step + gap) / 2f;
        long now = System.currentTimeMillis();
        paint.setColor(color);

        if (mode == LIVE) {
            float[] snap = new float[SLOTS];
            int have;
            synchronized (levels) {
                System.arraycopy(levels, 0, snap, 0, SLOTS);
                have = count;
            }
            shown += (target - shown) * 0.35f;
            // each bar on screen maps to one recent reading, newest on the right
            for (int i = 0; i < n; i++) {
                int idx = SLOTS - n + i;
                float lv = idx >= 0 && idx >= SLOTS - have ? snap[idx] : 0f;
                if (i == n - 1) lv = Math.max(lv, shown);
                // fade the oldest bars on the left so the wave looks like it flows in
                float fade = 0.35f + 0.65f * i / Math.max(1, n - 1);
                float bh = Math.max(minH, lv * maxH);
                paint.setAlpha((int) (255 * fade));
                r.set(left + i * step, mid - bh / 2, left + i * step + bar, mid + bh / 2);
                c.drawRoundRect(r, bar / 2, bar / 2, paint);
            }
            if (now - lastPush < 1000) postInvalidateOnAnimation();
        } else if (mode == WORKING) {
            // a soft pulse that travels left to right, so it never looks frozen
            double t = now / 1000.0;
            float centre = (float) ((t * 0.55) % 1.0) * (n + 20) - 10;
            for (int i = 0; i < n; i++) {
                float d = Math.abs(i - centre);
                float bump = (float) Math.exp(-d * d / 40.0);
                float wobble = 0.08f + 0.06f * (float) Math.sin(t * 6 + i * 0.5);
                float bh = Math.max(minH, (wobble + 0.55f * bump) * maxH);
                paint.setAlpha((int) (255 * (0.35f + 0.65f * bump)));
                r.set(left + i * step, mid - bh / 2, left + i * step + bar, mid + bh / 2);
                c.drawRoundRect(r, bar / 2, bar / 2, paint);
            }
            postInvalidateOnAnimation();
        } else {
            // resting: a calm, low line of dots
            paint.setAlpha(70);
            for (int i = 0; i < n; i++) {
                r.set(left + i * step, mid - minH / 2, left + i * step + bar, mid + minH / 2);
                c.drawRoundRect(r, bar / 2, bar / 2, paint);
            }
        }
    }
}
