package com.edward.pcremote;

import android.annotation.SuppressLint;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

/**
 * Win / Alt / Ctrl / Shift buttons you can hold: a quick tap does the button's normal thing,
 * touching it for 0.2 s holds the key (the button lights up) and it's pressed together with the next key
 * you press: hold Win, then tap R → Win+R. Tap a held key again to let go of it without using it.
 */
final class Hold {
    static final int MS = 200;
    private Hold() {}

    /** Every modifier button goes through here, so they all behave the same. */
    static void modifier(View v, int vk, float radiusDp, Runnable tap) {
        v.setTag(new Ui.ModTag(vk, radiusDp));
        attach(v, () -> {
            Conn c = Conn.get();
            if (c.isHeld(vk)) c.hold(vk, false); // tapping a held key lets go of it
            else tap.run();
        }, () -> Conn.get().hold(vk, true));
    }

    @SuppressLint("ClickableViewAccessibility")
    static void attach(View v, Runnable tap, Runnable hold) {
        Handler h = new Handler(Looper.getMainLooper());
        int slop = ViewConfiguration.get(v.getContext()).getScaledTouchSlop();
        boolean[] state = new boolean[2]; // [0] finger down on it, [1] hold already happened
        Runnable onHold = () -> {
            if (!state[0]) return;
            state[1] = true;
            Ui.haptic(v);
            hold.run();
        };
        v.setClickable(true);
        v.setOnTouchListener((view, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    state[0] = true;
                    state[1] = false;
                    view.drawableHotspotChanged(e.getX(), e.getY());
                    view.setPressed(true);
                    h.postDelayed(onHold, MS);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (state[0] && (e.getX() < -slop || e.getY() < -slop
                            || e.getX() > view.getWidth() + slop || e.getY() > view.getHeight() + slop)) {
                        state[0] = false;
                        h.removeCallbacks(onHold);
                        view.setPressed(false);
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    h.removeCallbacks(onHold);
                    view.setPressed(false);
                    if (state[0] && !state[1]) { Ui.haptic(view); tap.run(); }
                    state[0] = false;
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    h.removeCallbacks(onHold);
                    view.setPressed(false);
                    state[0] = false;
                    return true;
            }
            return true;
        });
    }
}
