package com.gio.dictate;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.View;

/** Drawn over the keys: the letter under the finger, the choices while holding a key, and the swipe line. */
final class Overlay extends View {
    private static final int BUBBLE = 0xFF3A3A41, CHOSEN = 0xFF1B1E29, EDGE = 0xFF0E1016, LIGHT = 0xFFFFFFFF, GREEN = 0xFF2FBF71;
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), ink = new Paint(Paint.ANTI_ALIAS_FLAG), line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF box = new RectF();
    private final Path trail = new Path();
    private final float dp;

    private String bubble;
    private float bubbleX, bubbleTop, bubbleW, bubbleH;
    String[] choices;
    int chosen;
    boolean wide; // one big block over the key itself
    private float left, top, cell, tall;
    private boolean drawing;

    Overlay(Context c) {
        super(c);
        dp = c.getResources().getDisplayMetrics().density;
        ink.setTextAlign(Paint.Align.CENTER);
        ink.setTypeface(Typeface.DEFAULT);
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeWidth(6 * dp);
        line.setStrokeCap(Paint.Cap.ROUND);
        line.setStrokeJoin(Paint.Join.ROUND);
        line.setColor(0xB02FBF71);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    /** Follows the size of the keys and never asks for room, or the keyboard would fill the screen. */
    @Override
    protected void onMeasure(int w, int h) {
        setMeasuredDimension(MeasureSpec.getSize(w), MeasureSpec.getMode(h) == MeasureSpec.EXACTLY ? MeasureSpec.getSize(h) : 0);
    }

    /** keyTop is where the key begins. The bubble sits on top of it, or as high as there is room. */
    void bubble(String letter, float cx, float keyTop, float keyW, float keyH) {
        bubble = letter;
        bubbleW = Math.max(keyW * 1.25f, 40 * dp);
        bubbleH = Math.min(keyH, 52 * dp);
        bubbleX = Math.max(bubbleW / 2, Math.min(getWidth() - bubbleW / 2, cx));
        bubbleTop = Math.max(0, keyTop - bubbleH);
        invalidate();
    }

    /** first is the one chosen when the finger does not move. */
    void choose(String[] list, int first, float cx, float keyTop, float keyH) {
        bubble = null;
        choices = list;
        chosen = first;
        wide = false;
        cell = Math.min(42 * dp, getWidth() / (float) list.length);
        tall = Math.min(keyH, 50 * dp);
        left = Math.max(2 * dp, Math.min(getWidth() - cell * list.length - 2 * dp, cx - cell * (first + 0.5f)));
        top = Math.max(0, keyTop - tall - 2 * dp);
        invalidate();
    }

    /** Big signs in a block over the key and the row above it, with the sign at "under" right over the key. */
    void chooseWide(String[] list, int under, Rect key) {
        bubble = null;
        choices = list;
        chosen = 0;
        wide = true;
        cell = 40 * dp;
        left = Math.max(2 * dp, Math.min(getWidth() - cell * list.length - 2 * dp, key.exactCenterX() - cell * (under + 0.5f)));
        top = Math.max(0, key.top - key.height());
        tall = key.bottom - top;
        invalidate();
    }

    /** The choice at this place, or the nearest one. */
    int at(float x) { return Math.max(0, Math.min(choices.length - 1, (int) Math.floor((x - left) / cell))); }

    float cell() { return cell; }

    void choice(int i) {
        if (choices == null || i == chosen) return;
        chosen = i;
        invalidate();
    }

    void trailFrom(float x, float y) {
        bubble = null;
        trail.reset();
        trail.moveTo(x, y);
        drawing = true;
    }

    void trailTo(float x, float y) {
        trail.lineTo(x, y);
        invalidate();
    }

    void clear() {
        bubble = null;
        choices = null;
        drawing = false;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas c) {
        if (drawing) c.drawPath(trail, line);
        if (bubble != null) {
            fill.setColor(BUBBLE);
            box.set(bubbleX - bubbleW / 2, bubbleTop, bubbleX + bubbleW / 2, bubbleTop + bubbleH);
            c.drawRoundRect(box, 10 * dp, 10 * dp, fill);
            word(c, bubble, bubbleX, bubbleTop + bubbleH / 2, 28, LIGHT);
        }
        if (choices != null) {
            float r = 6 * dp;
            box.set(left - dp, top - dp, left + cell * choices.length + dp, top + tall + dp);
            fill.setColor(EDGE);
            c.drawRoundRect(box, r + dp, r + dp, fill);
            box.inset(dp, dp);
            fill.setColor(BUBBLE);
            c.drawRoundRect(box, r, r, fill);
            for (int i = 0; i < choices.length; i++) {
                float x = left + cell * (i + 0.5f);
                if (i == chosen) {
                    fill.setColor(CHOSEN);
                    box.set(x - cell / 2, top, x + cell / 2, top + tall);
                    c.drawRoundRect(box, r, r, fill);
                }
                word(c, choices[i], x, top + tall * (wide ? 0.36f : 0.5f), wide ? 30 : 22, i == chosen ? GREEN : LIGHT);
            }
        }
    }

    private void word(Canvas c, String s, float x, float middle, int size, int color) {
        ink.setTextSize(size * dp);
        ink.setColor(color);
        c.drawText(s, x, middle - (ink.ascent() + ink.descent()) / 2, ink);
    }
}
