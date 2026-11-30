package com.edward.pcremote;

import android.annotation.SuppressLint;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Full-screen touchpad. Keyboard pops up from the ⌨ button.
 * Tap = click · 2-finger tap = right-click · 3-finger tap = middle-click · 2 fingers = scroll
 * Tap and hold = pick up (drag) · tap again = drop.
 */
public class TouchpadActivity extends BaseActivity implements SensorEventListener {
    private static final String HINT = "Tap = click  ·  2-finger tap = right-click\n2 fingers = scroll  ·  Hold = pick up, tap again = drop";

    private KeyboardBar kb;
    private android.widget.HorizontalScrollView quick;
    private TextView airBtn, hint;
    private FrameLayout pad;
    private boolean air;
    private SensorManager sm;
    private Sensor gyro;
    private long lastGyroTs;
    private float airRemX, airRemY;

    private PadTouch touch;
    private BtWidget bt;

    @SuppressLint("ClickableViewAccessibility")
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout c = Ui.screen(this, "Mouse", false);
        c.setPadding(Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10));
        LinearLayout root = (LinearLayout) c.getParent();
        kb = new KeyboardBar(this);
        root.addView(kb.inputView, 1, Ui.lp(-1, -2)); // what you type shows at the top

        // the laptop's Bluetooth speakers / headphones (hidden if none are paired)
        bt = new BtWidget(this, Ui.CARD);
        LinearLayout.LayoutParams btl = Ui.lp(-1, -2);
        btl.bottomMargin = Ui.dp(this, 10);
        c.addView(bt.view, btl);

        pad = new FrameLayout(this);
        pad.setBackground(Ui.round(this, Ui.CARD, 22));
        if (!Ui.night) pad.setElevation(Ui.dp(this, 1.5f));
        hint = Ui.text(this, HINT, 13, Ui.MUTED);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(0, 0, 0, Ui.dp(this, 16));
        pad.addView(hint, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        c.addView(pad, new LinearLayout.LayoutParams(-1, 0, 1));
        touch = new PadTouch(this, pad, this::showHolding);
        pad.setOnTouchListener((v, e) -> { touch.onTouch(e); return true; });

        // always-visible quick keys (Alt+Tab, Alt+F4, Win…)
        quick = QuickKeys.row(this);
        c.addView(quick, Ui.lp(-1, -2));

        // bottom buttons
        LinearLayout bottom = Ui.hbox(this);
        bottom.setPadding(0, Ui.dp(this, 10), 0, 0);
        airBtn = Ui.button(this, "✈  Air mouse", Ui.CARD2, v -> setAir(!air));
        TextView kbBtn = Ui.button(this, "⌨  Keyboard", Ui.ACCENT, v -> kb.toggle());
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(0, Ui.dp(this, 56), 1);
        bl.setMarginEnd(Ui.dp(this, 10));
        bottom.addView(airBtn, bl);
        bottom.addView(kbBtn, new LinearLayout.LayoutParams(0, Ui.dp(this, 56), 1));
        c.addView(bottom, Ui.lp(-1, -2));

        root.addView(kb.keysView, Ui.lp(-1, -2)); // special keys sit just above the phone keyboard

        sm = (SensorManager) getSystemService(SENSOR_SERVICE);
        gyro = sm == null ? null : sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE);
        if (gyro == null) airBtn.setAlpha(0.4f);

        if (getIntent().getBooleanExtra("keyboard", false)) kb.show();
    }

    private void showHolding(boolean on) {
        hint.setText(on ? "Holding · move to drag · tap to drop" : HINT);
        hint.setTextColor(on ? Ui.ACCENT_LIGHT : Ui.MUTED);
    }

    // ---------------- air mouse ----------------

    private void setAir(boolean on) {
        if (on && gyro == null) { Ui.toast(this, "This phone has no gyroscope for air mouse"); return; }
        air = on;
        airBtn.setText(on ? "✈  Air mouse ON" : "✈  Air mouse");
        Ui.setBg(airBtn, on ? Ui.ACCENT : Ui.CARD2, 14);
        airBtn.setTextColor(on ? Ui.WHITE : Ui.TEXT);
        if (on) {
            lastGyroTs = 0;
            sm.registerListener(this, gyro, SensorManager.SENSOR_DELAY_FASTEST);
            Ui.toast(this, "Point and move the phone. Tap the pad to click.");
        } else sm.unregisterListener(this);
    }

    @Override public void onSensorChanged(SensorEvent ev) {
        if (lastGyroTs == 0) { lastGyroTs = ev.timestamp; return; }
        float dt = (ev.timestamp - lastGyroTs) / 1e9f;
        lastGyroTs = ev.timestamp;
        if (dt <= 0 || dt > 0.1f) return;
        float gx = ev.values[0], gz = ev.values[2];
        if (Math.abs(gx) < 0.02f) gx = 0;
        if (Math.abs(gz) < 0.02f) gz = 0;
        float k = 600f + Prefs.airSpeed(this) * 24f; // pixels per radian
        airRemX += -gz * dt * k;
        airRemY += -gx * dt * k;
        int mx = (int) airRemX, my = (int) airRemY;
        airRemX -= mx; airRemY -= my;
        conn.move(mx, my);
    }

    @Override public void onAccuracyChanged(Sensor s, int a) {}

    @Override protected void onResume() {
        super.onResume();
        QuickKeys.fill(this, (LinearLayout) quick.getChildAt(0)); // pick up changes from the editor
        bt.refresh();
    }

    @Override protected void onPause() {
        QuickKeys.releaseNow();
        if (air) setAir(false);
        touch.release();
        super.onPause();
    }

    @Override public void onState(int st) {
        super.onState(st);
        bt.onState(st);
    }

    @Override public void onMessage(String t, org.json.JSONObject m) {
        super.onMessage(t, m);
        bt.onMessage(t, m);
    }

    @Override public void onBackPressed() {
        if (kb.isShown()) kb.hide(); else super.onBackPressed();
    }
}
