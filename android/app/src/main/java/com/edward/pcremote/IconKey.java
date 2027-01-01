package com.edward.pcremote;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;

/**
 * A rounded-rectangle button with a crisp drawn icon (see {@link TvViews#drawIcon}) or a short label.
 * Fires on touch-down so it feels instant; with {@link #repeat} it keeps firing while held (arrows, volume).
 */
@SuppressLint("ViewConstructor")
final class IconKey extends View {
    String icon, text;
    int fill = Ui.CARD2, fillDown = pressedOf(Ui.CARD2), ink = Ui.TEXT;
    float iconDp = 26, radiusDp = 14, textSp = 14, strokeDp = 2.2f;
    boolean repeat;
    /** Fire when the finger lifts (inside the button) instead of on touch-down: for Back and similar. */
    boolean fireOnUp;
    Runnable onTap;
    /** Held for a moment (use with {@link #fireOnUp}, so holding doesn't also tap). */
    Runnable onHold;
    /** Draw a circle in the middle instead of filling the whole button. */
    boolean circle;
    /** A picture to show instead of the icon or text. */
    android.graphics.Bitmap img;

    private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG), tp = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pic = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private Paint fg;
    private final RectF box = new RectF();
    private final Handler h = new Handler(Looper.getMainLooper());
    private Runnable rep;
    private final Runnable hold = () -> {
        setPressed(false); // so lifting the finger doesn't tap as well
        invalidate();
        Ui.haptic(this);
        onHold.run();
    };

    IconKey(Context c, String icon, String text) {
        super(c);
        this.icon = icon;
        this.text = text;
        tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tp.setTextAlign(Paint.Align.CENTER);
        setClickable(true);
        if (text != null) setContentDescription(text);
    }

    /** A slightly darker (light mode) or lighter (night) shade for the pressed look. */
    static int pressedOf(int c) {
        float f = Ui.night ? 1.35f : 0.88f;
        int r = Math.min(255, Math.round(((c >> 16) & 0xFF) * f + (Ui.night ? 12 : 0)));
        int g = Math.min(255, Math.round(((c >> 8) & 0xFF) * f + (Ui.night ? 12 : 0)));
        int b = Math.min(255, Math.round((c & 0xFF) * f + (Ui.night ? 12 : 0)));
        return (c & 0xFF000000) == 0 ? (Ui.night ? 0x33FFFFFF : 0x1A000000) : (0xFF000000 | (r << 16) | (g << 8) | b);
    }

    /** Sets the colours in one go: background, pressed background and icon/text colour. */
    IconKey colors(int fill, int ink) {
        this.fill = fill;
        this.fillDown = pressedOf(fill);
        this.ink = ink;
        invalidate();
        return this;
    }

    @Override protected void onDraw(Canvas c) {
        float w = getWidth(), hh = getHeight();
        bg.setColor(isPressed() ? fillDown : fill);
        float r = Math.min(Ui.dp(getContext(), radiusDp), Math.min(w, hh) / 2f);
        box.set(0, 0, w, hh);
        if (circle) {
            r = Math.min(w, hh) / 2f;
            box.set(w / 2f - r, hh / 2f - r, w / 2f + r, hh / 2f + r);
        }
        if ((bg.getColor() >>> 24) > 0) c.drawRoundRect(box, r, r, bg);
        if (img != null) {
            float s = Math.min(w, hh) * 0.29f;
            c.drawBitmap(img, null, new RectF(w / 2f - s, hh / 2f - s, w / 2f + s, hh / 2f + s), pic);
        } else if (icon != null) {
            if (fg == null) fg = TvViews.strokePaint(getContext(), ink, strokeDp);
            fg.setColor(ink);
            float s = Math.min(Ui.dp(getContext(), iconDp), Math.min(w, hh) * 0.8f);
            TvViews.drawIcon(c, icon, w / 2f, hh / 2f, s, fg);
        } else if (text != null) {
            tp.setColor(ink);
            float size = Ui.dp(getContext(), textSp);
            tp.setTextSize(size);
            float max = w - Ui.dp(getContext(), 10);
            while (size > Ui.dp(getContext(), 9) && tp.measureText(text) > max) { size -= 1; tp.setTextSize(size); }
            c.drawText(text, w / 2f, hh / 2f - (tp.descent() + tp.ascent()) / 2f, tp);
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                setPressed(true);
                invalidate();
                if (onHold != null) h.postDelayed(hold, 450);
                if (onTap != null && !fireOnUp) {
                    Ui.haptic(this);
                    onTap.run();
                    if (repeat) {
                        rep = new Runnable() { @Override public void run() { if (onTap != null) onTap.run(); h.postDelayed(this, 90); } };
                        h.postDelayed(rep, 400);
                    }
                }
                return true;
            case MotionEvent.ACTION_UP:
                if (fireOnUp && onTap != null && isPressed() && e.getX() >= 0 && e.getY() >= 0 && e.getX() <= getWidth() && e.getY() <= getHeight()) {
                    Ui.haptic(this);
                    onTap.run();
                }
                // fall through
            case MotionEvent.ACTION_CANCEL:
                setPressed(false);
                invalidate();
                stop();
                return true;
        }
        return true;
    }

    private void stop() {
        if (rep != null) h.removeCallbacks(rep);
        rep = null;
        h.removeCallbacks(hold);
    }

    @Override protected void onDetachedFromWindow() {
        stop();
        super.onDetachedFromWindow();
    }

    @Override public void setVisibility(int v) {
        if (v != VISIBLE) stop();
        super.setVisibility(v);
    }
}
