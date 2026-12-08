package com.edward.pcremote;

import android.annotation.SuppressLint;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.List;

/**
 * Full-screen touchpad.
 *  Top bar: back · "Mouse" · the laptop's Bluetooth speaker (tap to connect / disconnect).
 *  Media keys (+ PotPlayer's subtitle search while PotPlayer is open), then the PotPlayer subtitle row.
 *  Touchpad: tap = click · 2-finger tap = right-click · 3-finger tap = middle-click · 2 fingers = scroll ·
 *  hold = pick up (drag), tap again = drop.
 *  Shortcut strip, then the number pad (with F1–F12) or the arrow keys, and the bottom buttons
 *  [number pad] [arrow keys] [keyboard].
 * While the keyboard is open, everything except the touchpad steps aside so the pad stays big.
 */
public class TouchpadActivity extends BaseActivity {
    private static final String NUM = "num", ARROWS = "arrows";

    private KeyboardBar kb;
    private LinearLayout quick, media, subs, numpad, arrows, bottom;
    private IconKey numBtn, arrowBtn, ccBtn;
    private FrameLayout pad;
    private View bar;

    private PadTouch touch;
    private BtWidget bt;
    private boolean typing, potOpen;

    @SuppressLint("ClickableViewAccessibility")
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout c = Ui.screen(this, "Mouse", false);
        c.setPadding(Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10));
        LinearLayout root = (LinearLayout) c.getParent();
        LinearLayout topBar = Ui.bar(this);
        bar = topBar;
        kb = new KeyboardBar(this);
        root.addView(kb.inputView, 1, Ui.lp(-1, -2)); // what you type shows at the top

        // the laptop's Bluetooth speaker, on the right of the title bar (hidden if none are paired)
        bt = new BtWidget(this);
        LinearLayout.LayoutParams btl = new LinearLayout.LayoutParams(-2, Ui.dp(this, 40));
        btl.setMarginEnd(Ui.dp(this, 4));
        topBar.addView(bt.view, btl);

        // media keys (+ subtitle search while PotPlayer is open)
        media = Ui.hbox(this);
        mediaKey("prev", false, () -> conn.keysPlain(Keys.PREV)).setContentDescription("Previous");
        mediaKey("playpause", false, () -> conn.keysPlain(Keys.PLAY)).setContentDescription("Play / pause");
        mediaKey("next", false, () -> conn.keysPlain(Keys.NEXT)).setContentDescription("Next");
        mediaKey("voldown", true, () -> conn.keysPlain(Keys.VOLDOWN)).setContentDescription("Volume down");
        mediaKey("mute", false, () -> conn.keysPlain(Keys.MUTE)).setContentDescription("Mute");
        mediaKey("volup", true, () -> conn.keysPlain(Keys.VOLUP)).setContentDescription("Volume up");
        ccBtn = mediaKey("cc", false, this::subtitleSearch); // only while PotPlayer is open
        ccBtn.colors(Ui.CARD, Ui.ACCENT_LIGHT);
        ccBtn.setContentDescription("Search subtitles (PotPlayer)");
        ccBtn.setVisibility(View.GONE);
        spaceRow(media);
        LinearLayout.LayoutParams ml = new LinearLayout.LayoutParams(-1, Ui.dp(this, 48));
        ml.bottomMargin = Ui.dp(this, 8);
        c.addView(media, ml);

        // PotPlayer subtitle row (Settings → PotPlayer buttons)
        subs = Ui.hbox(this);
        subs.setVisibility(View.GONE);
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-1, Ui.dp(this, 44));
        sl.bottomMargin = Ui.dp(this, 8);
        c.addView(subs, sl);

        // the touchpad
        pad = new FrameLayout(this);
        pad.setBackground(Ui.round(this, Ui.CARD, 22));
        if (!Ui.night) pad.setElevation(Ui.dp(this, 1.5f));
        c.addView(pad, new LinearLayout.LayoutParams(-1, 0, 1));
        touch = new PadTouch(this, pad, this::showHolding);
        pad.setOnTouchListener((v, e) -> { touch.onTouch(e); return true; });

        // shortcut strip (Alt+Tab, Desktop, Copy…): ▲ shows them all
        quick = QuickKeys.row(this);
        c.addView(quick, Ui.lp(-1, -2));

        // number pad (with F1–F12) and arrow keys, folded away until their button is tapped
        numpad = buildNumpad();
        c.addView(numpad, Ui.lp(-1, -2));
        arrows = buildArrows();
        c.addView(arrows, Ui.lp(-1, -2));

        // bottom buttons: number pad · arrow keys · keyboard
        bottom = Ui.hbox(this);
        bottom.setPadding(0, Ui.dp(this, 10), 0, 0);
        numBtn = bottomKey("numpad", v -> setPanel(NUM.equals(panel()) ? "" : NUM));
        numBtn.setContentDescription("Number pad");
        arrowBtn = bottomKey("arrows", v -> setPanel(ARROWS.equals(panel()) ? "" : ARROWS));
        arrowBtn.setContentDescription("Arrow keys");
        IconKey kbBtn = bottomKey("keyboard", v -> kb.toggle());
        kbBtn.colors(Ui.ACCENT, Ui.WHITE);
        kbBtn.iconDp = 34;
        kbBtn.setContentDescription("Keyboard");
        c.addView(bottom, Ui.lp(-1, -2));

        root.addView(kb.keysView, Ui.lp(-1, -2)); // special keys sit just above the phone keyboard
        kb.setOnShown(this::typing);

        applyPanel();
        buildSubs();
        if (getIntent().getBooleanExtra("keyboard", false)) kb.show();
    }

    // ---------------- media + PotPlayer ----------------

    private IconKey mediaKey(String icon, boolean repeat, Runnable r) {
        IconKey k = new IconKey(this, icon, null);
        k.colors(Ui.CARD, Ui.TEXT);
        k.iconDp = 24;
        k.repeat = repeat;
        k.onTap = () -> { QuickKeys.releaseNow(); r.run(); };
        media.addView(k, new LinearLayout.LayoutParams(0, -1, 1));
        return k;
    }

    /** Gaps between the visible buttons of a row (hidden ones take no room, the rest share the width). */
    private void spaceRow(LinearLayout row) {
        View last = null;
        for (int i = 0; i < row.getChildCount(); i++) if (row.getChildAt(i).getVisibility() != View.GONE) last = row.getChildAt(i);
        for (int i = 0; i < row.getChildCount(); i++) {
            View v = row.getChildAt(i);
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) v.getLayoutParams();
            lp.setMarginEnd(v == last ? 0 : Ui.dp(this, 6));
            v.setLayoutParams(lp);
        }
    }

    private void subtitleSearch() { potKeys(Prefs.potSearch(this), "subtitle search"); }

    /** Sends a PotPlayer shortcut; the PC brings PotPlayer to the front first. */
    private void potKeys(String combo, String what) {
        List<Integer> vks = Keys.parse(combo);
        if (vks == null) { Ui.toast(this, "Set a shortcut for " + what + " in Settings → PotPlayer buttons"); return; }
        JSONArray a = new JSONArray();
        for (int v : vks) a.put(v);
        conn.send(Conn.msg("pot_keys", "vks", a));
    }

    private void buildSubs() {
        subs.removeAllViews();
        JSONArray btns = Prefs.potButtons(this);
        for (int i = 0; i < btns.length(); i++) {
            JSONObject o = btns.optJSONObject(i);
            if (o == null) continue;
            String label = o.optString("label"), keys = o.optString("keys");
            IconKey k = new IconKey(this, null, label.isEmpty() ? keys : label);
            k.colors(Ui.CARD2, Ui.ACCENT_LIGHT);
            k.textSp = 14;
            k.radiusDp = 12;
            k.onTap = () -> potKeys(keys, "\"" + label + "\"");
            subs.addView(k, new LinearLayout.LayoutParams(0, -1, 1));
        }
        spaceRow(subs);
        updatePot();
    }

    private void updatePot() {
        boolean open = potOpen && conn.isConnected();
        ccBtn.setVisibility(open ? View.VISIBLE : View.GONE);
        spaceRow(media);
        subs.setVisibility(open && !typing && Prefs.potRow(this) && subs.getChildCount() > 0 ? View.VISIBLE : View.GONE);
    }

    // ---------------- typing / holding ----------------

    /** While typing, only the touchpad stays (plus the typed text and special keys), so it keeps a usable size. */
    private void typing(boolean on) {
        typing = on;
        int vis = on ? View.GONE : View.VISIBLE;
        if (bar != null) bar.setVisibility(vis);
        media.setVisibility(vis);
        quick.setVisibility(vis);
        bottom.setVisibility(vis);
        applyPanel();
        updatePot();
    }

    /** The touchpad turns blue while something is picked up (tap to drop). */
    private void showHolding(boolean on) {
        pad.setBackground(Ui.round(this, on ? Ui.SELECTED : Ui.CARD, 22));
    }

    // ---------------- number pad / arrow keys ----------------

    private String panel() {
        String p = Prefs.sp(this).getString("pad_panel", null);
        if (p == null) p = Prefs.sp(this).getBoolean("numpad_open", false) ? NUM : ""; // from older versions
        return p;
    }

    private void setPanel(String p) {
        Prefs.put(this, "pad_panel", p);
        applyPanel();
    }

    private void applyPanel() {
        String p = panel();
        numpad.setVisibility(!typing && NUM.equals(p) ? View.VISIBLE : View.GONE);
        arrows.setVisibility(!typing && ARROWS.equals(p) ? View.VISIBLE : View.GONE);
        numBtn.colors(NUM.equals(p) ? Ui.ACCENT : Ui.CARD2, NUM.equals(p) ? Ui.WHITE : Ui.TEXT);
        arrowBtn.colors(ARROWS.equals(p) ? Ui.ACCENT : Ui.CARD2, ARROWS.equals(p) ? Ui.WHITE : Ui.TEXT);
    }

    private IconKey bottomKey(String icon, View.OnClickListener l) {
        IconKey k = new IconKey(this, icon, null);
        k.iconDp = 32;
        k.strokeDp = 2.4f;
        k.radiusDp = 16;
        k.onTap = () -> l.onClick(k);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Ui.dp(this, 56), 1);
        if (bottom.getChildCount() > 0) lp.setMarginStart(Ui.dp(this, 10));
        bottom.addView(k, lp);
        return k;
    }

    private LinearLayout buildNumpad() {
        LinearLayout box = Ui.vbox(this);
        box.setPadding(0, Ui.dp(this, 8), 0, 0);
        // F1–F12 in two rows of six
        for (int r = 0; r < 2; r++) {
            LinearLayout line = Ui.hbox(this);
            for (int i = 0; i < 6; i++) {
                int n = r * 6 + i + 1;
                TextView t = padKey("F" + n, 14, Ui.ACCENT_LIGHT, () -> conn.keys(Keys.F1 + n - 1));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Ui.dp(this, 38), 1);
                if (i < 5) lp.setMarginEnd(Ui.dp(this, 6));
                line.addView(t, lp);
            }
            LinearLayout.LayoutParams ll = Ui.lp(-1, -2);
            ll.bottomMargin = Ui.dp(this, 6);
            box.addView(line, ll);
        }
        String[][] rows = {{"7", "8", "9", "⌫"}, {"4", "5", "6", "−"}, {"1", "2", "3", "+"}, {"0", ".", "Tab", "↵"}};
        for (String[] r : rows) {
            LinearLayout line = Ui.hbox(this);
            for (int i = 0; i < r.length; i++) {
                String k = r[i];
                boolean side = i == 3 || k.equals("Tab") || k.equals(".");
                TextView t = padKey(k, k.length() > 1 ? 15 : 20, side ? Ui.ACCENT_LIGHT : Ui.TEXT, () -> numKey(k));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Ui.dp(this, 44), 1);
                if (i < r.length - 1) lp.setMarginEnd(Ui.dp(this, 6));
                line.addView(t, lp);
            }
            LinearLayout.LayoutParams ll = Ui.lp(-1, -2);
            ll.bottomMargin = Ui.dp(this, 6);
            box.addView(line, ll);
        }
        return box;
    }

    private TextView padKey(String label, float sp, int color, Runnable r) {
        TextView t = Ui.text(this, label, sp, color);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
        Ui.setBg(t, Ui.CARD2, 12);
        t.setOnClickListener(v -> { Ui.haptic(v); QuickKeys.releaseNow(); r.run(); });
        return t;
    }

    private void numKey(String k) {
        switch (k) {
            case "⌫": conn.keys(Keys.BACK); break;
            case "↵": conn.keys(Keys.ENTER); break;
            case "Tab": conn.keys(Keys.TAB); break;
            case "−": conn.text("-"); break;
            default: conn.text(k);
        }
    }

    /** ↑ ← ↓ → with Enter in the middle; arrows repeat while held. */
    private LinearLayout buildArrows() {
        LinearLayout box = Ui.vbox(this);
        box.setPadding(0, Ui.dp(this, 8), 0, 0);
        String[][] grid = {{null, "up", null}, {"left", "enter", "right"}, {null, "down", null}};
        for (String[] r : grid) {
            LinearLayout line = Ui.hbox(this);
            for (int i = 0; i < 3; i++) {
                String k = r[i];
                View v;
                if (k == null) v = new View(this);
                else {
                    IconKey key = new IconKey(this, k, null);
                    boolean enter = k.equals("enter");
                    key.colors(Ui.CARD2, enter ? Ui.ACCENT_LIGHT : Ui.TEXT);
                    key.radiusDp = 12;
                    key.iconDp = enter ? 26 : 30;
                    key.strokeDp = 2.6f;
                    key.repeat = !enter;
                    int vk = k.equals("up") ? Keys.UP : k.equals("down") ? Keys.DOWN : k.equals("left") ? Keys.LEFT : k.equals("right") ? Keys.RIGHT : Keys.ENTER;
                    key.onTap = () -> { QuickKeys.releaseNow(); conn.keys(vk); };
                    key.setContentDescription(enter ? "Enter" : k);
                    v = key;
                }
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Ui.dp(this, 52), 1);
                if (i < 2) lp.setMarginEnd(Ui.dp(this, 6));
                line.addView(v, lp);
            }
            LinearLayout.LayoutParams ll = Ui.lp(-1, -2);
            ll.bottomMargin = Ui.dp(this, 6);
            box.addView(line, ll);
        }
        return box;
    }

    // ---------------- lifecycle ----------------

    @Override protected void onResume() {
        super.onResume();
        QuickKeys.refresh(this, quick); // pick up changes from the editor
        bt.refresh();
        buildSubs();                     // pick up changes from Settings → PotPlayer buttons
        if (conn.isConnected()) conn.send(Conn.msg("pot_q"));
    }

    @Override protected void onPause() {
        QuickKeys.releaseNow();
        touch.release();
        super.onPause();
    }

    @Override public void onState(int st) {
        super.onState(st);
        bt.onState(st);
        if (st == Conn.CONNECTED) conn.send(Conn.msg("pot_q"));
        else potOpen = false;
        updatePot();
    }

    @Override public void onMessage(String t, JSONObject m) {
        super.onMessage(t, m);
        bt.onMessage(t, m);
        if (t.equals("pot")) { potOpen = m.optBoolean("on"); updatePot(); }
    }

    @Override public void onBackPressed() {
        if (kb.isShown()) kb.hide(); else super.onBackPressed();
    }
}
