package com.edward.pcremote;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;

/**
 * Laptop touchpad gestures, shared by the Mouse screen and the pad on the TV remote.
 * Tap = click · 2-finger tap = right-click · 3-finger tap = middle-click · 2 fingers = scroll
 * Tap and hold = pick up (drag) · tap again = drop.
 */
final class PadTouch {
    /** Told after a normal one-finger tap (left click) was sent. */
    Runnable onLeftTap;

    interface HoldListener { void onHolding(boolean on); }

    private final Context ctx;
    private final View pad;
    private final HoldListener hl;
    private float lastX, lastY, remX, remY, scrollRem, scrollRemX, travel;
    private long downTime, lastT;
    private int maxFingers;
    private boolean holding;   // left button held down (picked up), waiting for a tap to drop
    private boolean heldThisTouch;
    private final float density;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final Runnable longPress;

    PadTouch(Context c, View pad, HoldListener hl) {
        this.ctx = c; this.pad = pad; this.hl = hl;
        density = c.getResources().getDisplayMetrics().density;
        longPress = () -> {
            holding = true;
            heldThisTouch = true;
            Ui.haptic(pad);
            Conn.get().click("l", "down");
            hl.onHolding(true);
        };
    }

    /** Let go of anything picked up (call when the pad is hidden). */
    void release() {
        h.removeCallbacks(longPress);
        if (holding) { Conn.get().click("l", "up"); holding = false; hl.onHolding(false); }
    }

    private float speed() { return 0.6f + Prefs.mouseSpeed(ctx) / 40f; }

    void onTouch(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                Conn.get().touching();
                if (!Conn.get().isWifi()) pad.requestUnbufferedDispatch(e); // finger movements arrive at once, not once per screen refresh
                QuickKeys.releaseNow(); // touching the pad picks the window when Alt+Tab-ing
                lastX = e.getX(); lastY = e.getY();
                lastT = e.getEventTime();
                downTime = System.currentTimeMillis();
                maxFingers = 1; travel = 0; heldThisTouch = false;
                remX = remY = scrollRem = scrollRemX = 0;
                if (!holding) h.postDelayed(longPress, 450);
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
                maxFingers = Math.max(maxFingers, e.getPointerCount());
                h.removeCallbacks(longPress);
                lastX = avgX(e, -1); lastY = avgY(e, -1);
                break;
            case MotionEvent.ACTION_POINTER_UP: {
                int gone = e.getActionIndex();
                lastX = avgX(e, gone); lastY = avgY(e, gone);
                break;
            }
            case MotionEvent.ACTION_MOVE: {
                float x = avgX(e, -1), y = avgY(e, -1);
                float dx = (x - lastX) / density, dy = (y - lastY) / density;
                lastX = x; lastY = y;
                long gap = Math.max(2, Math.min(40, e.getEventTime() - lastT));
                lastT = e.getEventTime();
                travel += Math.abs(dx) + Math.abs(dy);
                if (travel > 4f) h.removeCallbacks(longPress);
                if (e.getPointerCount() >= 2) {
                    float s = (0.5f + Prefs.scrollSpeed(ctx) / 50f) * 6f;
                    if (Prefs.invertScroll(ctx)) s = -s;
                    scrollRem += dy * s;
                    scrollRemX += -dx * s;
                    int sy = (int) scrollRem, sx = (int) scrollRemX;
                    scrollRem -= sy; scrollRemX -= sx;
                    if (sy != 0 || sx != 0) Conn.get().scroll(sy, Math.abs(sx) > Math.abs(sy) * 2 ? sx : 0);
                } else {
                    float v = (float) Math.hypot(dx, dy);
                    if (!Conn.get().isWifi()) v *= 8.3f / gap; // movements come more often there: same feel as before
                    float accel = 1f + Math.min(v, 30f) * 0.09f; // quick flicks travel further
                    remX += dx * speed() * accel * 1.6f;
                    remY += dy * speed() * accel * 1.6f;
                    int mx = (int) remX, my = (int) remY;
                    remX -= mx; remY -= my;
                    Conn.get().move(mx, my);
                }
                break;
            }
            case MotionEvent.ACTION_UP: {
                h.removeCallbacks(longPress);
                long dt = System.currentTimeMillis() - downTime;
                boolean tap = travel < 4f && dt < 300;
                if (holding && !heldThisTouch) {
                    if (tap) { Conn.get().click("l", "up"); holding = false; hl.onHolding(false); Ui.haptic(pad); }
                } else if (!holding && tap) {
                    Conn.get().click(maxFingers >= 3 ? "m" : maxFingers == 2 ? "r" : "l", "click");
                    Ui.haptic(pad);
                    if (maxFingers == 1 && onLeftTap != null) onLeftTap.run();
                }
                break;
            }
            case MotionEvent.ACTION_CANCEL:
                h.removeCallbacks(longPress);
                break;
        }
    }

    /** Average finger position, optionally ignoring the finger that is lifting. */
    private static float avgX(MotionEvent e, int skip) {
        float s = 0; int n = 0;
        for (int i = 0; i < e.getPointerCount(); i++) if (i != skip) { s += e.getX(i); n++; }
        return n == 0 ? e.getX() : s / n;
    }
    private static float avgY(MotionEvent e, int skip) {
        float s = 0; int n = 0;
        for (int i = 0; i < e.getPointerCount(); i++) if (i != skip) { s += e.getY(i); n++; }
        return n == 0 ? e.getY() : s / n;
    }

}
