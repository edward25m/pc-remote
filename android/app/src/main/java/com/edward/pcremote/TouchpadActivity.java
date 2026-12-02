package com.edward.pcremote;

import android.annotation.SuppressLint;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Full-screen touchpad. Keyboard pops up from the ⌨ button, a number pad from the 🔢 button.
 * Tap = click · 2-finger tap = right-click · 3-finger tap = middle-click · 2 fingers = scroll
 * Tap and hold = pick up (drag) · tap again = drop.
 * While the keyboard is open, everything except the touchpad steps aside so the pad stays big.
 */
public class TouchpadActivity extends BaseActivity {
    private static final String HINT = "Tap = click  ·  2-finger tap = right-click\n2 fingers = scroll  ·  Hold = pick up, tap again = drop";

    private KeyboardBar kb;
    private LinearLayout quick, numpad, bottom;
    private TextView numBtn, hint;
    private FrameLayout pad;
    private View bar;

    private PadTouch touch;
    private BtWidget bt;

    @SuppressLint("ClickableViewAccessibility")
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout c = Ui.screen(this, "Mouse", false);
        c.setPadding(Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10));
        LinearLayout root = (LinearLayout) c.getParent();
        bar = Ui.bar(this);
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

        // shortcut strip (Alt+Tab, Desktop, Copy…): ▲ shows them all
        quick = QuickKeys.row(this);
        c.addView(quick, Ui.lp(-1, -2));

        // number pad (folded away until 🔢 is tapped)
        numpad = buildNumpad();
        numpad.setVisibility(Prefs.sp(this).getBoolean("numpad_open", false) ? View.VISIBLE : View.GONE);
        c.addView(numpad, Ui.lp(-1, -2));

        // bottom buttons
        bottom = Ui.hbox(this);
        bottom.setPadding(0, Ui.dp(this, 10), 0, 0);
        numBtn = Ui.button(this, "🔢  Numpad", Ui.CARD2, v -> setNumpad(numpad.getVisibility() != View.VISIBLE));
        TextView kbBtn = Ui.button(this, "⌨  Keyboard", Ui.ACCENT, v -> kb.toggle());
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(0, Ui.dp(this, 56), 1);
        bl.setMarginEnd(Ui.dp(this, 10));
        bottom.addView(numBtn, bl);
        bottom.addView(kbBtn, new LinearLayout.LayoutParams(0, Ui.dp(this, 56), 1));
        c.addView(bottom, Ui.lp(-1, -2));
        styleNumBtn();

        root.addView(kb.keysView, Ui.lp(-1, -2)); // special keys sit just above the phone keyboard
        kb.setOnShown(this::typing);

        if (getIntent().getBooleanExtra("keyboard", false)) kb.show();
    }

    /** While typing, only the touchpad stays (plus the typed text and special keys), so it keeps a usable size. */
    private void typing(boolean on) {
        int vis = on ? View.GONE : View.VISIBLE;
        if (bar != null) bar.setVisibility(vis);
        quick.setVisibility(vis);
        bottom.setVisibility(vis);
        bt.setHidden(on);
        numpad.setVisibility(on || !Prefs.sp(this).getBoolean("numpad_open", false) ? View.GONE : View.VISIBLE);
        hint.setVisibility(vis);
    }

    private void showHolding(boolean on) {
        hint.setText(on ? "Holding · move to drag · tap to drop" : HINT);
        hint.setTextColor(on ? Ui.ACCENT_LIGHT : Ui.MUTED);
    }

    // ---------------- number pad ----------------

    private void setNumpad(boolean on) {
        Prefs.put(this, "numpad_open", on);
        numpad.setVisibility(on ? View.VISIBLE : View.GONE);
        styleNumBtn();
    }

    private void styleNumBtn() {
        boolean on = numpad.getVisibility() == View.VISIBLE;
        Ui.setBg(numBtn, on ? Ui.ACCENT : Ui.CARD2, 14);
        numBtn.setTextColor(on ? Ui.WHITE : Ui.TEXT);
    }

    private LinearLayout buildNumpad() {
        String[][] rows = {{"7", "8", "9", "⌫"}, {"4", "5", "6", "−"}, {"1", "2", "3", "+"}, {"0", ".", "Tab", "↵"}};
        LinearLayout box = Ui.vbox(this);
        box.setPadding(0, Ui.dp(this, 8), 0, 0);
        for (String[] r : rows) {
            LinearLayout line = Ui.hbox(this);
            for (int i = 0; i < r.length; i++) {
                String k = r[i];
                boolean side = i == 3 || k.equals("Tab") || k.equals(".");
                TextView t = Ui.text(this, k, k.length() > 1 ? 15 : 20, side ? Ui.ACCENT_LIGHT : Ui.TEXT);
                t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                t.setGravity(Gravity.CENTER);
                Ui.setBg(t, Ui.CARD2, 12);
                t.setOnClickListener(v -> { Ui.haptic(v); numKey(k); });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Ui.dp(this, 46), 1);
                if (i < r.length - 1) lp.setMarginEnd(Ui.dp(this, 6));
                line.addView(t, lp);
            }
            LinearLayout.LayoutParams ll = Ui.lp(-1, -2);
            ll.bottomMargin = Ui.dp(this, 6);
            box.addView(line, ll);
        }
        return box;
    }

    private void numKey(String k) {
        QuickKeys.releaseNow();
        switch (k) {
            case "⌫": conn.keys(Keys.BACK); break;
            case "↵": conn.keys(Keys.ENTER); break;
            case "Tab": conn.keys(Keys.TAB); break;
            case "−": conn.text("-"); break;
            default: conn.text(k);
        }
    }

    // ---------------- lifecycle ----------------

    @Override protected void onResume() {
        super.onResume();
        QuickKeys.refresh(this, quick); // pick up changes from the editor
        bt.refresh();
    }

    @Override protected void onPause() {
        QuickKeys.releaseNow();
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
