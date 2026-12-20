package com.edward.pcremote;

import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;

/**
 * The touchpad when it controls the TV over Wi-Fi. The TV only takes arrow keys, so finger movement is turned
 * into arrows at a steady pace (no backlog: when you stop, it stops).
 *  Normal: swipe = one arrow per step; swipe and hold still = keeps going that way · tap = OK · 2-finger tap = Back.
 *  Cursor (the TV browser's pointer, toggled with KEY_LEFTMOUSEKEYS): slide = move it, faster slides go further.
 */
final class TvPad {
    private final View pad;
    private final float dp;
    private final TvConn tv = TvConn.get();
    private final Handler h = new Handler(Looper.getMainLooper());
    boolean cursor;

    private float sx, sy, ax, ay, lx, ly, px, py;
    private long downAt, lastT;
    private int fingers;
    private boolean moved;
    private String holdKey;
    private Runnable hold, tick;

    TvPad(View pad) {
        this.pad = pad;
        this.dp = pad.getResources().getDisplayMetrics().density;
    }

    void release() {
        h.removeCallbacksAndMessages(null);
        hold = tick = null;
        holdKey = null;
        px = py = 0;
    }

    void onTouch(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                release();
                sx = ax = lx = e.getX(); sy = ay = ly = e.getY();
                downAt = lastT = System.currentTimeMillis();
                fingers = 1;
                moved = false;
                if (cursor) startTick();
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
                fingers = Math.max(fingers, e.getPointerCount());
                break;
            case MotionEvent.ACTION_MOVE:
                if (e.getPointerCount() > 1) break;
                if (Math.hypot(e.getX() - sx, e.getY() - sy) > 10 * dp) moved = true;
                if (cursor) cursorMove(e); else navMove(e);
                break;
            case MotionEvent.ACTION_UP: {
                boolean tap = !moved && System.currentTimeMillis() - downAt < 350;
                release();
                if (tap) { Ui.haptic(pad); tv.key(fingers >= 2 ? "KEY_RETURNS" : "KEY_OK"); }
                break;
            }
            case MotionEvent.ACTION_CANCEL:
                release();
                break;
        }
    }

    // ---------------- normal: swipes are arrows ----------------

    private void navMove(MotionEvent e) {
        float step = 34 * dp;
        float dx = e.getX() - ax, dy = e.getY() - ay;
        String k = null;
        if (Math.abs(dx) >= step && Math.abs(dx) >= Math.abs(dy)) k = dx > 0 ? "KEY_RIGHT" : "KEY_LEFT";
        else if (Math.abs(dy) >= step) k = dy > 0 ? "KEY_DOWN" : "KEY_UP";
        if (k == null) return;
        tv.key(k);
        Ui.haptic(pad);
        ax = e.getX(); ay = e.getY();
        // hold the finger still after a swipe and it keeps going that way, like holding an arrow key
        holdKey = k;
        if (hold != null) h.removeCallbacks(hold);
        hold = new Runnable() {
            @Override public void run() {
                if (holdKey == null) return;
                tv.key(holdKey);
                h.postDelayed(this, 150);
            }
        };
        h.postDelayed(hold, 450);
    }

    // ---------------- cursor: steady stream of small steps ----------------

    private void cursorMove(MotionEvent e) {
        long now = System.currentTimeMillis();
        float dx = (e.getX() - lx) / dp, dy = (e.getY() - ly) / dp;
        float speed = (float) Math.hypot(dx, dy) / Math.max(1, now - lastT); // dp per ms
        float gain = 1f + Math.min(2f, speed * 1.4f);                       // faster slides go further
        lx = e.getX(); ly = e.getY(); lastT = now;
        px += dx * gain;
        py += dy * gain;
        float cap = STEP * 3; // never queue more than a few steps, so the pointer stops when you do
        px = Math.max(-cap, Math.min(cap, px));
        py = Math.max(-cap, Math.min(cap, py));
    }

    private static final float STEP = 7f; // dp of finger travel per arrow
    private static final int TICK_MS = 35;

    private void startTick() {
        tick = new Runnable() {
            @Override public void run() {
                int nx = Math.min(2, (int) (Math.abs(px) / STEP)), ny = Math.min(2, (int) (Math.abs(py) / STEP));
                for (int i = 0; i < nx; i++) tv.key(px > 0 ? "KEY_RIGHT" : "KEY_LEFT");
                for (int i = 0; i < ny; i++) tv.key(py > 0 ? "KEY_DOWN" : "KEY_UP");
                px -= Math.signum(px) * nx * STEP;
                py -= Math.signum(py) * ny * STEP;
                if (tick == this) h.postDelayed(this, TICK_MS);
            }
        };
        h.postDelayed(tick, TICK_MS);
    }
}
